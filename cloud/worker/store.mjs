// ifbbb v2 cloud store: cloud keys, plaintext public files (device.pub, webs.json) and the
// cloud-sealed files (rules.enc, state.enc, history.enc). See SPEC.md "Security v2".
import { readFile, writeFile, rename, rm } from 'node:fs/promises';
import { existsSync, readFileSync } from 'node:fs';
import path from 'node:path';
import { fileURLToPath } from 'node:url';
import { edPubFromPriv, xPubFromPriv, kidOf, unb64u, seal, open, parse, normFingerprint } from './crypto2.mjs';

const HERE = path.dirname(fileURLToPath(import.meta.url));
export const DEFAULT_KEYS_PATH = path.resolve(HERE, '../../shared/cloud-keys.json');
export const EXPECTED_FILE = 'expected-device.json';

/** base64url raw 32-byte key? */
export function isKey(s) {
  return typeof s === 'string' && /^[A-Za-z0-9_-]{43}$/.test(s) && unb64u(s).length === 32;
}

/** Expected cloud PUBLIC keys: env CLOUD_SIGN_PUB + CLOUD_ENC_PUB, else CLOUD_KEYS_PATH, else shared/cloud-keys.json. */
export function expectedCloudPubs(env = process.env) {
  if (env.CLOUD_SIGN_PUB && env.CLOUD_ENC_PUB) return { sign: env.CLOUD_SIGN_PUB.trim(), enc: env.CLOUD_ENC_PUB.trim(), source: 'env' };
  const p = env.CLOUD_KEYS_PATH || DEFAULT_KEYS_PATH;
  const j = JSON.parse(readFileSync(p, 'utf8'));
  return { sign: j.sign, enc: j.enc, source: p };
}

/**
 * Cloud keys from env CLOUD_SIGN_PRIV / CLOUD_ENC_PRIV (base64url raw). Public keys are derived and must match
 * the expected public keys (see expectedCloudPubs) — protects against running with the wrong secrets.
 */
export function loadCloudKeys(env = process.env) {
  const sp = String(env.CLOUD_SIGN_PRIV || '').trim(), ep = String(env.CLOUD_ENC_PRIV || '').trim();
  if (!sp || !ep) throw new Error('CLOUD_SIGN_PRIV and CLOUD_ENC_PRIV are required');
  if (!isKey(sp) || !isKey(ep)) throw new Error('CLOUD_SIGN_PRIV / CLOUD_ENC_PRIV must be base64url raw 32-byte keys');
  let signPub, encPub;
  try {
    signPub = edPubFromPriv(sp);
    encPub = xPubFromPriv(ep);
  } catch {
    throw new Error('CLOUD_SIGN_PRIV / CLOUD_ENC_PRIV are not valid keys');
  }
  const exp = expectedCloudPubs(env);
  if (exp.sign !== signPub) throw new Error(`CLOUD_SIGN_PRIV does not match the expected public signing key (${exp.source})`);
  if (exp.enc !== encPub) throw new Error(`CLOUD_ENC_PRIV does not match the expected public encryption key (${exp.source})`);
  return makeKeys({ priv: sp, pub: signPub }, { priv: ep, pub: encPub });
}
export function makeKeys(sign, enc) {
  return { sign, enc, signKid: kidOf(sign.pub), encKid: kidOf(enc.pub) };
}

// ---------- files ----------
async function readJsonFile(f) {
  if (!existsSync(f)) return null;
  const txt = (await readFile(f, 'utf8')).trim();
  if (!txt) return null;
  try {
    return JSON.parse(txt);
  } catch {
    throw new Error(`${path.basename(f)} is not valid JSON`);
  }
}

/**
 * Sealed cloud file. Missing / empty / v1 (E1.) → {obj:null}. v2 that does not verify+decrypt with the cloud keys → throws
 * (fatal: never overwrite with the wrong keys). Returns {obj, exists, v1, rcpt:[kids]}.
 */
export async function loadSealed(dir, name, keys) {
  const f = path.join(dir, name);
  if (!existsSync(f)) return { obj: null, exists: false, v1: false, rcpt: [] };
  const txt = (await readFile(f, 'utf8')).trim();
  if (!txt) return { obj: null, exists: true, v1: true, rcpt: [] };
  if (txt.startsWith('E1.')) return { obj: null, exists: true, v1: true, rcpt: [] };
  if (!txt.startsWith('E2.')) throw new Error(`${name}: unknown format`);
  const r = open(txt, { [keys.signKid]: keys.sign.pub }, keys.enc);
  if (!r.ok) throw new Error(`cannot open ${name} (${r.reason}) — wrong CLOUD_*_PRIV?`);
  const rcpt = (parse(txt).body.rcpt || []).map((x) => x.kid).sort();
  return { obj: r.obj, exists: true, v1: false, rcpt };
}

async function atomicWrite(f, text) {
  await writeFile(f + '.tmp', text);
  await rename(f + '.tmp', f);
}

export const activeWebs = (w) => (w?.webs || []).filter((x) => x && !x.revoked && isKey(x.sign) && isKey(x.enc));

/** Trusted signer map for rules: registered device + active webs. */
export function trustedSigners(world, { cloud = false } = {}) {
  const t = {};
  if (cloud) t[world.keys.signKid] = world.keys.sign.pub;
  if (world.device) t[world.device.kid] = world.device.sign;
  for (const w of activeWebs(world.webs)) t[kidOf(w.sign)] = w.sign;
  return t;
}
/** X25519 recipients: device + active webs (+ cloud when cloud=true). */
export function recipients(world, { cloud = false } = {}) {
  const r = [];
  if (cloud) r.push(world.keys.enc.pub);
  if (world.device) r.push(world.device.enc);
  for (const w of activeWebs(world.webs)) r.push(w.enc);
  return [...new Set(r)];
}

export const emptyRules = () => ({ v: 2, type: 'rules', id: null, ts: 0, from: null, rules: [], buttons: [] });
export const emptyState = () => ({ cursors: { rules: null, events: null }, rules: {}, foreignKids: [] });

/** Load everything into a mutable "world". */
export async function loadWorld(cloudDir, keys) {
  const device = await readJsonFile(path.join(cloudDir, 'device.pub'));
  if (device && (!isKey(device.sign) || !isKey(device.enc) || device.kid !== kidOf(device.sign))) throw new Error('device.pub is invalid');
  const webs = await readJsonFile(path.join(cloudDir, 'webs.json'));
  // expected-device.json (written by reset-pairing.mjs): {"fingerprint":"<64 hex>","setAt":ms}
  const expected = await readJsonFile(path.join(cloudDir, EXPECTED_FILE));
  if (expected && (normFingerprint(expected.fingerprint) !== expected.fingerprint || !Number.isFinite(expected.setAt))) {
    throw new Error(`${EXPECTED_FILE} is invalid`);
  }
  const rules = await loadSealed(cloudDir, 'rules.enc', keys);
  const state = await loadSealed(cloudDir, 'state.enc', keys);
  const history = await loadSealed(cloudDir, 'history.enc', keys);
  const st = state.obj && state.obj.v === 2 ? structuredClone(state.obj) : emptyState();
  st.cursors ||= { rules: null, events: null };
  st.rules ||= {};
  st.foreignKids ||= [];
  delete st.pendingReset; // code-based reset was removed (never trusted again)
  return {
    cloudDir, keys, device, webs, expected,
    rulesSet: rules.obj?.type === 'rules' ? structuredClone(rules.obj) : emptyRules(),
    state: st,
    history: Array.isArray(history.obj?.entries) ? [...history.obj.entries] : [],
    orig: { device, webs, expected, rules, state, history },
  };
}

/** Write what changed. Returns the list of changed file names. */
export async function saveWorld(world, { dryRun = false, historyEntries } = {}) {
  const dir = world.cloudDir, changed = [], o = world.orig;
  const plain = async (name, before, now) => {
    if (JSON.stringify(before ?? null) === JSON.stringify(now ?? null)) return;
    changed.push(name);
    if (dryRun) return;
    const f = path.join(dir, name);
    if (now == null) await rm(f, { force: true });
    else await atomicWrite(f, JSON.stringify(now, null, 1) + '\n');
  };
  await plain('device.pub', o.device, world.device);
  await plain('webs.json', o.webs, world.webs);
  await plain(EXPECTED_FILE, o.expected, world.expected);

  const all = recipients(world, { cloud: true });
  const sealed = async (name, meta, obj, rcpts, { skipEmpty = false } = {}) => {
    const kids = rcpts.map(kidOf).sort();
    const same = meta.obj && !meta.v1 && JSON.stringify(meta.obj) === JSON.stringify(obj) && JSON.stringify(meta.rcpt) === JSON.stringify(kids);
    if (same) return;
    if (!meta.exists && skipEmpty) return;
    changed.push(name);
    if (!dryRun) await atomicWrite(path.join(dir, name), seal(obj, world.keys.sign, rcpts) + '\n');
  };
  await sealed('rules.enc', o.rules, world.rulesSet, all);
  await sealed('state.enc', o.state, { v: 2, ...world.state }, [world.keys.enc.pub]);
  const entries = historyEntries || world.history;
  await sealed('history.enc', o.history, { entries }, all, { skipEmpty: !entries.length });
  return changed;
}

/** History entry for cloud events not tied to a rule. */
export function infoEntry(text, { ok = true, now, uuid }) {
  return {
    id: uuid(), ts: now, ruleId: '', ruleName: 'ענן', device: 'cloud', trigger: '', triggerLabel: ok ? text : '',
    actions: [], ok, error: ok ? null : text, test: false,
  };
}
