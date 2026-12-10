// ifbbb cloud worker — one run. Usage: node cloud/worker/run.mjs
// env: CLOUD_SIGN_PRIV, CLOUD_ENC_PRIV (base64url raw), IFBBB_RULES_TOPIC, IFBBB_EVENTS_TOPIC,
//      [NTFY_BASE], [CLOUD_DIR], [DRY_RUN=1], [NOW=ms|ISO], [GITHUB_TOKEN],
//      [CLOUD_KEYS_PATH | CLOUD_SIGN_PUB + CLOUD_ENC_PUB] (expected public keys; default shared/cloud-keys.json)
// Security model: SPEC.md "Security v2".
import { readFileSync } from 'node:fs';
import path from 'node:path';
import { fileURLToPath, pathToFileURL } from 'node:url';
import { seal, open, openSelfSigned, kidOf, fingerprintOf } from './crypto2.mjs';
import { poll, publishPlain, publishRaw } from './ntfy.mjs';
import { fetchHebcal, holyIntervals, isHoly } from './hebcal.mjs';
import { TRIGGERS, TriggerError } from './triggers.mjs';
import { checkConditions, fill, sha256, uuid, withTimeout, HttpError, HOUR, fetchText, il } from './util.mjs';
import {
  loadCloudKeys, loadWorld, saveWorld, isKey, trustedSigners, recipients, emptyRules, infoEntry,
} from './store.mjs';

const HERE = path.dirname(fileURLToPath(import.meta.url));
export const DEFAULT_CLOUD_DIR = path.resolve(HERE, '..');
const RULE_TIMEOUT_MS = 25_000;
const HISTORY_CAP = 500;
const ERROR_QUIET_MS = 6 * HOUR;
export const FOREIGN_REGISTER_ERROR = 'ניסיון רישום מכשיר נוסף נדחה';
export const RESET_DONE_TEXT = 'הזיווג אופס';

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

// ---------- topics ----------
const isWire = (t) => t.startsWith('E2.') || t.startsWith('S2.');

/** ntfy turns bodies > 4 KB into attachments — read those too. */
export async function messageBody(ev) {
  const m = String(ev.message || '');
  if (isWire(m)) return m;
  if (ev.attachment?.url && (ev.attachment.size || 0) < 2_000_000) {
    try {
      const t = (await fetchText(ev.attachment.url, {}, { timeoutMs: 15_000, retries: 1 })).trim();
      if (isWire(t)) return t;
    } catch { /* expired attachment */ }
  }
  return m;
}

/**
 * All new messages of a topic (raw bodies). ntfy's since=<id> is unreliable when several messages share
 * the same second (and ntfy.sh writes its cache in batches), so we poll since=<newest time - 120 s>
 * (inclusive) and skip the ids already seen in that overlap window.
 * cursor = {t: unix seconds of newest seen message, ids: [ids seen in (t-120 .. t)]}.
 * Returns {items:[{ev, body}], cursor}.
 */
export async function readTopic(topic, cursor) {
  const OVERLAP = 120;
  const evs = await poll(topic, cursor?.t ? String(cursor.t - OVERLAP) : 'all');
  const seen = new Set(cursor?.ids || []);
  const fresh = evs.filter((ev) => !cursor?.t || (ev.time >= cursor.t - OVERLAP && !seen.has(ev.id)));
  const items = [];
  for (const ev of fresh) items.push({ ev, body: await messageBody(ev) });
  let next = cursor || null;
  if (fresh.length) {
    const t = Math.max(...evs.map((e) => e.time));
    next = { t, ids: evs.filter((e) => e.time >= t - OVERLAP).map((e) => e.id).sort() };
  }
  return { items, cursor: next };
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

// ---------- rules topic ----------
/**
 * Apply the rules-topic messages (in ntfy order) to the world. Handles register (TOFU, or only the pinned fingerprint
 * after reset-pairing), webs (device only), rules (device / active web), unregister (device only).
 * Everything else (incl. the removed reset_request / reset_confirm) is ignored silently.
 * Returns stats; pushes history entries into `entries`.
 */
export function applyRulesMessages(world, items, { now, log = () => {}, entries = [] }) {
  const st = { v1: 0, plain: 0, rejected: 0, adopted: false, registered: false, unregistered: false, reset: false };
  const list = items.map((x, i) => ({ ...x, i, s2: x.body.startsWith('S2.') ? openSelfSigned(x.body) : null }));
  list.sort((a, b) => (a.ev.time || 0) - (b.ev.time || 0) || a.i - b.i);
  const validReg = (o) => o && o.type === 'register' && isKey(o.sign) && isKey(o.enc) && Number.isFinite(o.ts);
  for (let n = 0; n < list.length; n++) {
    const { body, ev } = list[n];
    if (body.startsWith('S2.')) {
      const o = list[n].s2;
      if (!o) { st.rejected++; log('  rejected S2 message: bad self-signature'); continue; }
      if (validReg(o)) {
        if (world.device) {
          if (kidOf(o.sign) !== world.device.kid) foreign(world, kidOf(o.sign), { now, log, entries });
        } else if (world.expected) {
          // after reset-pairing: ONLY the pinned fingerprint may register
          if (fingerprintOf(o.sign) === world.expected.fingerprint) {
            world.device = { sign: o.sign, enc: o.enc, kid: kidOf(o.sign), registeredAt: now, regTs: o.ts };
            world.expected = null;
            st.registered = true;
            st.reset = true;
            log(`  device registered (pinned fingerprint matched): kid ${world.device.kid}`);
            entries.push(infoEntry(RESET_DONE_TEXT, { now, uuid }));
          } else {
            foreign(world, kidOf(o.sign), { now, log, entries });
          }
        } else {
          // trust on first use: earliest by ntfy time, then ts
          let best = list[n];
          for (let k = n + 1; k < list.length && (list[k].ev.time || 0) === (ev.time || 0); k++) {
            if (validReg(list[k].s2) && list[k].s2.ts < best.s2.ts) best = list[k];
          }
          const b = best.s2;
          world.device = { sign: b.sign, enc: b.enc, kid: kidOf(b.sign), registeredAt: now, regTs: b.ts };
          st.registered = true;
          log(`  device registered: kid ${world.device.kid}`);
          if (best !== list[n] && kidOf(o.sign) !== world.device.kid) foreign(world, kidOf(o.sign), { now, log, entries });
        }
      }
      continue; // any other S2 (e.g. the removed reset_request / reset_confirm): ignored, nothing logged
    }
    if (body.startsWith('E2.')) {
      const r = open(body, trustedSigners(world), world.keys.enc);
      if (!r.ok) { st.rejected++; log(`  rejected E2 message: ${r.reason}`); continue; }
      const o = r.obj || {};
      const fromDevice = !!world.device && r.signerKid === world.device.kid;
      if (o.type === 'rules') {
        if (!Array.isArray(o.rules) || !Number.isFinite(Number(o.ts))) { st.rejected++; continue; }
        if (Number(o.ts) > Number(world.rulesSet.ts || 0)) {
          world.rulesSet = {
            v: 2, type: 'rules', id: o.id || null, ts: Number(o.ts), from: o.from || null,
            rules: o.rules, buttons: Array.isArray(o.buttons) ? o.buttons : [], signer: r.signerKid,
          };
          st.adopted = true;
          log(`  adopted rules set ts=${o.ts} from=${o.from} signer=${r.signerKid} (${o.rules.length} rules)`);
        }
      } else if (o.type === 'webs') {
        if (!fromDevice) { st.rejected++; log('  rejected webs message: not signed by the device'); continue; }
        if (!Array.isArray(o.webs) || !(Number(o.ts) > Number(world.webs?.ts || 0))) continue;
        const webs = o.webs.filter((w) => w && isKey(w.sign) && isKey(w.enc)).map((w) => ({
          kid: kidOf(w.sign), sign: w.sign, enc: w.enc, name: String(w.name || ''), addedAt: Number(w.addedAt) || 0, revoked: !!w.revoked,
        }));
        world.webs = { v: 2, id: o.id || null, ts: Number(o.ts), webs };
        log(`  webs list ts=${o.ts}: ${webs.filter((w) => !w.revoked).length} active, ${webs.filter((w) => w.revoked).length} revoked`);
      } else if (o.type === 'unregister') {
        if (!fromDevice) { st.rejected++; log('  rejected unregister: not signed by the device'); continue; }
        if (!(Number(o.ts) > Number(world.device.regTs || 0))) { st.rejected++; log('  rejected unregister: older than the registration'); continue; }
        log(`  device ${world.device.kid} unregistered — device.pub and webs.json removed, rules cleared`);
        world.device = null;
        world.webs = null;
        world.expected = null;
        world.rulesSet = emptyRules();
        world.state.rules = {};
        world.state.foreignKids = [];
        st.unregistered = true;
      }
      continue;
    }
    if (body.startsWith('E1.')) st.v1++;
    else st.plain++;
  }
  if (st.v1) log(`  ignored ${st.v1} v1 (E1) message(s)`);
  return st;
}

function foreign(world, kid, { now, log, entries }) {
  log(`  register from another key ignored: kid ${kid}`);
  if (world.state.foreignKids.includes(kid)) return;
  world.state.foreignKids = [...world.state.foreignKids, kid].slice(-50);
  entries.push(infoEntry(FOREIGN_REGISTER_ERROR, { ok: false, now, uuid }));
}

// ---------- main run ----------
export async function runOnce(opts = {}) {
  const env = process.env;
  const cloudDir = path.resolve(opts.cloudDir || env.CLOUD_DIR || DEFAULT_CLOUD_DIR);
  const keys = opts.keys || loadCloudKeys(env);
  const rulesTopic = opts.rulesTopic || env.IFBBB_RULES_TOPIC;
  const eventsTopic = opts.eventsTopic || env.IFBBB_EVENTS_TOPIC;
  if (!rulesTopic || !eventsTopic) throw new Error('IFBBB_RULES_TOPIC and IFBBB_EVENTS_TOPIC are required');
  const dryRun = opts.dryRun ?? /^(1|true|yes)$/i.test(env.DRY_RUN || '');
  const nowEnv = opts.now ?? env.NOW;
  const now = nowEnv ? (/^\d+$/.test(String(nowEnv)) ? Number(nowEnv) : Date.parse(nowEnv)) : Date.now();
  if (!Number.isFinite(now)) throw new Error('bad NOW');
  const log = opts.log || ((...a) => console.log(...a));
  const p = il(now);
  log(`ifbbb cloud run ${p.date} ${p.time} Israel${dryRun ? ' (DRY_RUN)' : ''} — cloud sign kid ${keys.signKid}`);

  // 1. load (a v2 file that fails to verify/decrypt throws → exit 1; missing / v1 = empty)
  const world = await loadWorld(cloudDir, keys);
  const { state } = world;
  const history = world.history;
  const newEntries = []; // our own entries (also published)

  // 2. rules topic
  let rulesStats = null;
  try {
    // A newly pinned device (reset-pairing) may have published its register BEFORE the reset ran, and an
    // earlier run may already have moved the cursor past it → rescan the whole ntfy cache (~12 h) once.
    let cursor = state.cursors.rules;
    if (!world.device && world.expected && state.rescanFor !== world.expected.setAt) {
      log('  pinned device pending — rescanning the rules topic cache (since=all)');
      cursor = null;
    }
    const rescanFor = world.expected?.setAt;
    const r = await readTopic(rulesTopic, cursor);
    rulesStats = applyRulesMessages(world, r.items, { now, log, entries: newEntries });
    state.cursors.rules = r.cursor;
    if (world.device) delete state.rescanFor;
    else if (world.expected && rescanFor === world.expected.setAt) state.rescanFor = rescanFor;
  } catch (e) {
    log(`  rules topic read failed: ${e.message}`);
  }
  if (!world.device) log(world.expected ? `  waiting for the pinned device (fingerprint ${world.expected.fingerprint}) — nothing to evaluate` : '  no device registered yet — nothing to evaluate');

  // 3. events topic → history (signed by cloud / device / active web, cloud is a recipient)
  try {
    const r = await readTopic(eventsTopic, state.cursors.events);
    const trusted = trustedSigners(world, { cloud: true });
    let rejected = 0;
    for (const { body } of r.items) {
      if (!body.startsWith('E2.')) continue;
      const o = open(body, trusted, keys.enc);
      if (!o.ok) { if (o.reason !== 'not-recipient') rejected++; continue; }
      if (o.obj?.type === 'history' && o.obj.entry?.id) history.push(o.obj.entry);
    }
    if (rejected) log(`  ${rejected} event message(s) rejected (untrusted signer / bad signature)`);
    state.cursors.events = r.cursor;
  } catch (e) {
    log(`  events topic read failed: ${e.message}`);
  }

  // 6. Shabbat / Yom Tov guard
  let hebItems = null;
  try {
    hebItems = opts.hebcalItems !== undefined ? opts.hebcalItems : await fetchHebcal(now);
  } catch (e) {
    log(`  hebcal unreachable (${e.message}) — using Friday 15:00–Saturday 20:00 fallback`);
  }
  const holy = isHoly(now, hebItems);
  const ctxBase = { now, hebcal: hebItems ? { items: hebItems, intervals: holyIntervals(hebItems) } : null };

  const fires = []; // for reporting
  const publishQueue = [];
  const pub = { now, keys, world, eventsTopic, dryRun, log };
  if (holy) {
    log('  Shabbat/Yom Tov — skipping all rule evaluation and publishing');
  } else if (world.device) {
    // 4. evaluate rules
    const rules = (world.rulesSet.rules || []).filter((r) => r && r.id && r.enabled !== false && r.trigger &&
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
      publishQueue.push(doFire(rule, ing, pub).then((entry) => newEntries.push(entry)));
    }
    await Promise.allSettled(publishQueue);
  }

  // prune state of rules that no longer exist
  const ids = new Set((world.rulesSet.rules || []).map((r) => r.id));
  for (const id of Object.keys(state.rules)) if (!ids.has(id)) delete state.rules[id];

  // publish non-fire history entries (errors, reset) — fire entries were published inside doFire
  if (!holy) {
    for (const e of newEntries.filter((x) => !x._published)) await publishHistory(e, pub);
  }
  const ownEntries = holy ? newEntries.filter((e) => !e._published).map(({ _published, ...e }) => e) : newEntries.map(({ _published, ...e }) => e);

  // history merge
  const seen = new Set();
  const merged = [...ownEntries, ...history]
    .filter((e) => e && e.id && !seen.has(e.id) && seen.add(e.id))
    .sort((a, b) => (b.ts || 0) - (a.ts || 0))
    .slice(0, HISTORY_CAP);

  // 7. write changed files
  const changed = await saveWorld(world, { dryRun, historyEntries: merged });
  log(`  done: ${fires.length} fire(s), ${ownEntries.filter((e) => !e.ok).length} error(s), changed: ${changed.join(', ') || 'nothing'}${dryRun ? ' (not written)' : ''}`);
  return { holy, fires, entries: ownEntries, changed, state, rulesSet: world.rulesSet, device: world.device, webs: world.webs, rulesStats };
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

/** history event: E2 signed by cloud, recipients cloud + device + active webs. */
async function publishHistory(entry, { now, keys, world, eventsTopic, dryRun, log }) {
  if (dryRun || !world.device) return;
  const wire = seal({ type: 'history', id: uuid(), ts: now, entry }, keys.sign, recipients(world, { cloud: true }));
  await publishRaw(eventsTopic, wire).catch((e) => log(`  publish history failed: ${e.message}`));
}

async function doFire(rule, ing, pub) {
  const { now, keys, world, eventsTopic, dryRun } = pub;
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
        // fire: E2 signed by cloud, recipients device + active webs
        const wire = seal({
          type: 'fire', id: uuid(), ts: now, ruleId: rule.id, ruleName: rule.name || '',
          trigger: rule.trigger.type, ingredients: ing, actions: rest,
        }, keys.sign, recipients(world));
        await publishRaw(eventsTopic, wire);
      } catch (e) {
        errors.push('שליחה לטלפון נכשלה: ' + errorText(e));
      }
    }
  }
  const entry = makeEntry(rule, { ok: !errors.length, error: errors.length ? errors.join(' · ') : null, now });
  await publishHistory(entry, pub);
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
