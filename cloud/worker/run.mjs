// ifbbb cloud worker — one run. Usage: node cloud/worker/run.mjs
// env: IFBBB_KEY, IFBBB_RULES_TOPIC, IFBBB_EVENTS_TOPIC, [NTFY_BASE], [CLOUD_DIR], [DRY_RUN=1], [NOW=ms|ISO], [GITHUB_TOKEN]
import { readFile, writeFile, rename } from 'node:fs/promises';
import { existsSync, readFileSync } from 'node:fs';
import path from 'node:path';
import { fileURLToPath, pathToFileURL } from 'node:url';
import { keyFromHex, encryptJson, decryptJson } from './crypto.mjs';
import { poll, publishPlain, publishEncrypted } from './ntfy.mjs';
import { fetchHebcal, holyIntervals, isHoly } from './hebcal.mjs';
import { TRIGGERS, TriggerError } from './triggers.mjs';
import { checkConditions, fill, sha256, uuid, withTimeout, HttpError, HOUR, fetchText, il } from './util.mjs';

const HERE = path.dirname(fileURLToPath(import.meta.url));
export const DEFAULT_CLOUD_DIR = path.resolve(HERE, '..');
const RULE_TIMEOUT_MS = 25_000;
const HISTORY_CAP = 500;
const ERROR_QUIET_MS = 6 * HOUR;

// ---------- catalog ----------
let catalogCache;
export function catalog() {
  if (catalogCache) return catalogCache;
  const p = process.env.CATALOG_PATH || path.resolve(HERE, '../../shared/catalog.json');
  try {
    catalogCache = JSON.parse(readFileSync(p, 'utf8'));
  } catch {
    catalogCache = { triggers: [], actions: [] };
  }
  return catalogCache;
}
export const triggerLabel = (id) => catalog().triggers.find((t) => t.id === id)?.label || id;
export const actionLabel = (id) => catalog().actions.find((a) => a.id === id)?.label || id;
export function isCloudTrigger(id) {
  const t = catalog().triggers.find((x) => x.id === id);
  return t ? t.where === 'cloud' : id in TRIGGERS;
}

// ---------- files ----------
export async function loadEnc(dir, name, key) {
  const f = path.join(dir, name);
  if (!existsSync(f)) return null;
  const txt = (await readFile(f, 'utf8')).trim();
  if (!txt) return null;
  try {
    return decryptJson(key, txt);
  } catch (e) {
    throw new Error(`cannot decrypt ${name} (wrong IFBBB_KEY?)`);
  }
}

async function saveEnc(dir, name, key, obj) {
  const f = path.join(dir, name);
  await writeFile(f + '.tmp', encryptJson(key, obj) + '\n');
  await rename(f + '.tmp', f);
}

/** ntfy turns bodies > 4 KB into attachments — read those too. */
export async function messageBody(ev) {
  const m = String(ev.message || '');
  if (m.startsWith('E1.')) return m;
  if (ev.attachment?.url && (ev.attachment.size || 0) < 2_000_000) {
    try {
      const t = (await fetchText(ev.attachment.url, {}, { timeoutMs: 15_000, retries: 1 })).trim();
      if (t.startsWith('E1.')) return t;
    } catch { /* expired attachment */ }
  }
  return m;
}

/**
 * Decrypt all new E1 messages of a topic. ntfy's since=<id> is unreliable when several messages share
 * the same second (and ntfy.sh writes its cache in batches), so we poll since=<newest time - 120 s>
 * (inclusive) and skip the ids already seen in that overlap window.
 * cursor = {t: unix seconds of newest seen message, ids: [ids seen in (t-120 .. t)]}.
 * Returns {msgs:[{ev,obj}], cursor, lastId, bad}.
 */
async function readTopic(topic, cursor, key, log) {
  const OVERLAP = 120;
  const evs = await poll(topic, cursor?.t ? String(cursor.t - OVERLAP) : 'all');
  const seen = new Set(cursor?.ids || []);
  const fresh = evs.filter((ev) => !cursor?.t || (ev.time >= cursor.t - OVERLAP && !seen.has(ev.id)));
  const msgs = [];
  let bad = 0;
  for (const ev of fresh) {
    const body = await messageBody(ev);
    if (!body.startsWith('E1.')) continue; // plain readable push
    try {
      msgs.push({ ev, obj: decryptJson(key, body) });
    } catch {
      bad++;
    }
  }
  if (bad) log(`  ${bad} undecryptable message(s) on topic`);
  let next = cursor || null;
  if (fresh.length) {
    const t = Math.max(...evs.map((e) => e.time));
    next = { t, ids: evs.filter((e) => e.time >= t - OVERLAP).map((e) => e.id).sort() };
  }
  return { msgs, cursor: next, lastId: fresh.length ? fresh[fresh.length - 1].id : null, bad };
}

// ---------- errors ----------
export function errorText(e) {
  if (e instanceof TriggerError) return e.message;
  if (e instanceof HttpError) {
    let host = '';
    try { host = new URL(e.url).host; } catch { /* */ }
    return `השרת החזיר שגיאה ${e.status}${host ? ` (${host})` : ''}`;
  }
  const msg = String(e?.message || e);
  if (/timeout|aborted/i.test(msg)) return 'תם הזמן — האתר לא ענה בזמן';
  if (/fetch failed|ENOTFOUND|ECONNREFUSED|ECONNRESET|EAI_AGAIN|network/i.test(msg + (e?.cause?.code || ''))) return 'שגיאת רשת — האתר לא זמין';
  return `שגיאה: ${msg.slice(0, 200)}`;
}

export function makeEntry(rule, { ok = true, error = null, test = false, now }) {
  return {
    id: uuid(), ts: now,
    ruleId: rule ? rule.id : '', ruleName: rule ? rule.name || '' : 'ענן',
    device: 'cloud',
    trigger: rule ? rule.trigger?.type || '' : '',
    triggerLabel: rule ? triggerLabel(rule.trigger?.type) : '',
    actions: rule ? (rule.actions || []).map((a) => actionLabel(a.type)) : [],
    ok, error, test,
  };
}

// ---------- main run ----------
export async function runOnce(opts = {}) {
  const env = process.env;
  const cloudDir = path.resolve(opts.cloudDir || env.CLOUD_DIR || DEFAULT_CLOUD_DIR);
  const key = keyFromHex(opts.key || env.IFBBB_KEY);
  const rulesTopic = opts.rulesTopic || env.IFBBB_RULES_TOPIC;
  const eventsTopic = opts.eventsTopic || env.IFBBB_EVENTS_TOPIC;
  if (!rulesTopic || !eventsTopic) throw new Error('IFBBB_RULES_TOPIC and IFBBB_EVENTS_TOPIC are required');
  const dryRun = opts.dryRun ?? /^(1|true|yes)$/i.test(env.DRY_RUN || '');
  const nowEnv = opts.now ?? env.NOW;
  const now = nowEnv ? (/^\d+$/.test(String(nowEnv)) ? Number(nowEnv) : Date.parse(nowEnv)) : Date.now();
  if (!Number.isFinite(now)) throw new Error('bad NOW');
  const log = opts.log || ((...a) => console.log(...a));
  const p = il(now);
  log(`ifbbb cloud run ${p.date} ${p.time} Israel${dryRun ? ' (DRY_RUN)' : ''}`);

  // 1. load
  const rulesFile = await loadEnc(cloudDir, 'rules.enc', key);
  const stateFile = await loadEnc(cloudDir, 'state.enc', key);
  const historyFile = await loadEnc(cloudDir, 'history.enc', key);
  let rulesSet = rulesFile || { v: 1, type: 'rules', ts: 0, rules: [], buttons: [] };
  const state = stateFile ? structuredClone(stateFile) : { lastRulesMsgId: null, lastEventsMsgId: null, rules: {} };
  state.rules ||= {};
  state.cursors ||= { rules: null, events: null };
  const history = historyFile?.entries ? [...historyFile.entries] : [];
  const newEntries = []; // our own entries (also published)
  let undecryptable = 0;

  // 2. rules topic
  try {
    const r = await readTopic(rulesTopic, state.cursors.rules, key, log);
    undecryptable += r.bad;
    let best = null;
    for (const { obj } of r.msgs) {
      if (obj?.type === 'rules' && Array.isArray(obj.rules) && Number(obj.ts) > (best?.ts || 0)) best = obj;
    }
    if (best && Number(best.ts) > Number(rulesSet.ts || 0)) {
      rulesSet = { v: 1, type: 'rules', ts: Number(best.ts), from: best.from, rules: best.rules, buttons: best.buttons || [] };
      log(`  adopted rules set ts=${best.ts} from=${best.from} (${best.rules.length} rules)`);
    }
    state.cursors.rules = r.cursor;
    if (r.lastId) state.lastRulesMsgId = r.lastId;
  } catch (e) {
    log(`  rules topic read failed: ${e.message}`);
  }

  // 3. events topic → history
  try {
    const r = await readTopic(eventsTopic, state.cursors.events, key, log);
    undecryptable += r.bad;
    for (const { obj } of r.msgs) {
      if (obj?.type === 'history' && obj.entry?.id) history.push(obj.entry);
    }
    state.cursors.events = r.cursor;
    if (r.lastId) state.lastEventsMsgId = r.lastId;
  } catch (e) {
    log(`  events topic read failed: ${e.message}`);
  }
  if (undecryptable) {
    newEntries.push(makeEntry(null, { ok: false, error: `התקבלו ${undecryptable} הודעות שלא ניתן לפענח (מפתח שונה?)`, now }));
  }

  // 6. Shabbat / Yom Tov guard
  let hebItems = null;
  try {
    hebItems = await fetchHebcal(now);
  } catch (e) {
    log(`  hebcal unreachable (${e.message}) — using Friday 15:00–Saturday 20:00 fallback`);
  }
  const holy = isHoly(now, hebItems);
  const ctxBase = { now, hebcal: hebItems ? { items: hebItems, intervals: holyIntervals(hebItems) } : null };

  const fires = []; // for reporting
  const publishQueue = [];
  if (holy) {
    log('  Shabbat/Yom Tov — skipping all rule evaluation and publishing');
  } else {
    // 4. evaluate rules
    const rules = (rulesSet.rules || []).filter((r) => r && r.id && r.enabled !== false && r.trigger &&
      TRIGGERS[r.trigger.type] && isCloudTrigger(r.trigger.type));
    const results = await Promise.allSettled(rules.map((rule) =>
      withTimeout((signal) => evalRule(rule, state.rules[rule.id], { ...ctxBase, signal }), RULE_TIMEOUT_MS)));
    results.forEach((res, i) => {
      const rule = rules[i];
      const prev = state.rules[rule.id] || {};
      if (res.status === 'fulfilled') {
        const { st, fired } = res.value;
        if (st.errors) {
          for (const [m, at] of Object.entries(st.errors)) if (now - at >= ERROR_QUIET_MS) delete st.errors[m];
          if (!Object.keys(st.errors).length) delete st.errors;
        }
        for (const ing of fired) {
          st.lastFiredAt = now;
          fires.push({ rule, ing });
        }
        state.rules[rule.id] = st;
      } else {
        const msg = errorText(res.reason);
        log(`  rule "${rule.name}" (${rule.trigger.type}) error: ${msg}`);
        const st = { ...prev };
        const errs = { ...(st.errors || {}) };
        for (const [m, at] of Object.entries(errs)) if (now - at >= ERROR_QUIET_MS) delete errs[m];
        if (!errs[msg]) {
          errs[msg] = now;
          newEntries.push(makeEntry(rule, { ok: false, error: msg, now }));
        }
        st.errors = errs;
        if (!Object.keys(errs).length) delete st.errors;
        state.rules[rule.id] = st;
      }
    });

    // 5. actions
    for (const { rule, ing } of fires) {
      log(`  FIRE "${rule.name}" (${rule.trigger.type}) ${JSON.stringify(ing)}`);
      publishQueue.push(doFire(rule, ing, { now, key, eventsTopic, dryRun, log }).then((entry) => newEntries.push(entry)));
    }
    await Promise.allSettled(publishQueue);
  }

  // prune state of rules that no longer exist
  const ids = new Set((rulesSet.rules || []).map((r) => r.id));
  for (const id of Object.keys(state.rules)) if (!ids.has(id)) delete state.rules[id];

  // publish error/undecryptable history entries (fire entries were published inside doFire)
  for (const e of newEntries.filter((x) => !x.ok && !x._published)) {
    if (holy) break; // nothing is published during Shabbat
    if (!dryRun) {
      await publishEncrypted(eventsTopic, key, { type: 'history', id: uuid(), ts: now, entry: e })
        .catch((err) => log(`  publish history failed: ${err.message}`));
    }
  }
  const ownEntries = holy ? [] : newEntries.map(({ _published, ...e }) => e);

  // history merge
  const seen = new Set();
  const merged = [...ownEntries, ...history]
    .filter((e) => e && e.id && !seen.has(e.id) && seen.add(e.id))
    .sort((a, b) => (b.ts || 0) - (a.ts || 0))
    .slice(0, HISTORY_CAP);

  // 7. write changed files
  const changed = [];
  const writeIfChanged = async (name, oldObj, newObj) => {
    if (oldObj && JSON.stringify(oldObj) === JSON.stringify(newObj)) return;
    if (!oldObj && name === 'history.enc' && !newObj.entries.length) return;
    changed.push(name);
    if (!dryRun) await saveEnc(cloudDir, name, key, newObj);
  };
  await writeIfChanged('rules.enc', rulesFile, rulesSet);
  await writeIfChanged('state.enc', stateFile, state);
  await writeIfChanged('history.enc', historyFile, { entries: merged });
  log(`  done: ${fires.length} fire(s), ${ownEntries.filter((e) => !e.ok).length} error(s), changed: ${changed.join(', ') || 'nothing'}${dryRun ? ' (not written)' : ''}`);
  return { holy, fires, entries: ownEntries, changed, state, rulesSet };
}

async function evalRule(rule, prevState, ctx) {
  const params = rule.trigger.params || {};
  const sig = sha256(JSON.stringify([rule.trigger.type, params])).slice(0, 16);
  let st = structuredClone(prevState || {});
  if (st.sig !== sig) st = { sig, ...(st.lastFiredAt ? { lastFiredAt: st.lastFiredAt } : {}) }; // params changed → fresh
  delete st.errors; // re-added from prevState below if needed
  const out = await TRIGGERS[rule.trigger.type](params, st, ctx);
  if (prevState?.errors) st.errors = prevState.errors;
  const fired = [];
  let last = st.lastFiredAt;
  for (const ing of out) {
    const blocked = checkConditions(rule.conditions, ctx.now, last);
    if (blocked) continue; // trigger consumed, actions skipped (conditions not met)
    last = ctx.now;
    fired.push(Object.fromEntries(Object.entries(ing).map(([k, v]) => [k, v == null ? '' : String(v)])));
  }
  return { st, fired };
}

async function doFire(rule, ing, { now, key, eventsTopic, dryRun, log }) {
  const actions = Array.isArray(rule.actions) ? rule.actions : [];
  const errors = [];
  if (!dryRun) {
    for (const a of actions.filter((x) => x.type === 'ntfy_push')) {
      const pr = a.params || {};
      const title = fill(pr.title, ing).trim();
      const text = fill(pr.text, ing).trim() || title || rule.name || 'ifbbb';
      const attach = fill(pr.image, ing).trim();
      const click = fill(pr.link, ing).trim();
      try {
        await publishPlain(eventsTopic, text, {
          title: title || rule.name, tags: 'ifbbb,cloud',
          attach: /^https?:\/\//i.test(attach) ? attach : '', click: /^https?:\/\//i.test(click) ? click : '',
        });
      } catch (e) {
        errors.push('פוש נכשל: ' + errorText(e));
      }
    }
    const rest = actions.filter((x) => x.type !== 'ntfy_push');
    if (rest.length) {
      try {
        await publishEncrypted(eventsTopic, key, {
          type: 'fire', id: uuid(), ts: now, ruleId: rule.id, ruleName: rule.name || '',
          trigger: rule.trigger.type, ingredients: ing, actions: rest,
        });
      } catch (e) {
        errors.push('שליחה לטלפון נכשלה: ' + errorText(e));
      }
    }
  }
  const entry = makeEntry(rule, { ok: !errors.length, error: errors.length ? errors.join(' · ') : null, now });
  if (!dryRun) {
    try {
      await publishEncrypted(eventsTopic, key, { type: 'history', id: uuid(), ts: now, entry });
    } catch (e) {
      log(`  publish history failed: ${e.message}`);
    }
  }
  entry._published = true;
  return entry;
}

const isMain = process.argv[1] && import.meta.url === pathToFileURL(path.resolve(process.argv[1])).href;
if (isMain) {
  runOnce().catch((e) => {
    console.error('FATAL:', e.message);
    process.exit(1);
  });
}
