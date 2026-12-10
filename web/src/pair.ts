// Pairing code v2 (SPEC "Security v2"): "IFBBB2-" + b64u(JSON {r,e,n,ws,wsp,we,wep,ds,de}).
import { b64u, edPubFromPriv, kidOf, unb64u, xPubFromPriv, type KeyPair, type Trusted } from './crypto2';
import { CLOUD, type CloudKeys } from './cloudkeys';

export interface Pair {
  r: string; e: string; n: string;
  ws: string; wsp: string; we: string; wep: string;
  ds: string; de: string;
}

/** Everything the protocol needs, derived from a pair + the build's cloud keys. */
export interface Ctx {
  pair: Pair;
  cloud: CloudKeys;
  /** web Ed25519 keypair (signs everything this web publishes) */
  signer: KeyPair;
  /** web X25519 keypair (opens messages addressed to this web) */
  me: KeyPair;
  webKid: string;
  deviceKid: string;
  cloudKid: string;
  /** trusted signers: cloud (build), device (code), this web */
  trusted: Trusted;
  /** recipients for `rules`: cloud + device + this web (other webs' enc keys are unknown here) */
  rulesRecipients: string[];
}

export const LS = 'ifbbb.pair2';
export const LS_OLD = 'ifbbb.pair';
const PREFIX = 'IFBBB2-';
const TOPIC_RE = /^[A-Za-z0-9_-]{1,64}$/;
export const OLD_CODE_ERR = 'קוד ישן — צור קוד חדש באפליקציה בטלפון';

function isKey(s: unknown): s is string {
  if (typeof s !== 'string') return false;
  try { return unb64u(s).length === 32; } catch { return false; }
}

export function decodePairCode(code: string): Pair {
  const c = (code || '').replace(/\s+/g, '');
  const up = c.toUpperCase();
  if (up.startsWith('IFBBB1-')) throw new Error(OLD_CODE_ERR);
  if (!up.startsWith(PREFIX)) throw new Error('הקוד צריך להתחיל ב־IFBBB2-');
  let o: any;
  try { o = JSON.parse(new TextDecoder().decode(unb64u(c.slice(PREFIX.length)))); } catch { throw new Error('הקוד פגום — העתק אותו שוב מהטלפון'); }
  if (!o || typeof o !== 'object') throw new Error('הקוד פגום — העתק אותו שוב מהטלפון');
  if (typeof o.r !== 'string' || !TOPIC_RE.test(o.r)) throw new Error('ערוץ היישומונים בקוד לא תקין');
  if (typeof o.e !== 'string' || !TOPIC_RE.test(o.e)) throw new Error('ערוץ האירועים בקוד לא תקין');
  for (const k of ['ws', 'wsp', 'we', 'wep', 'ds', 'de']) if (!isKey(o[k])) throw new Error('המפתחות בקוד לא תקינים — צור קוד חדש בטלפון');
  // the private keys must match the public keys carried next to them
  if (edPubFromPriv(o.ws) !== o.wsp || xPubFromPriv(o.we) !== o.wep) throw new Error('המפתחות בקוד לא תקינים — צור קוד חדש בטלפון');
  const n = typeof o.n === 'string' && o.n.trim() ? o.n.trim().slice(0, 60) : 'מחשב';
  return { r: o.r, e: o.e, n, ws: o.ws, wsp: o.wsp, we: o.we, wep: o.wep, ds: o.ds, de: o.de };
}

export function encodePairCode(p: Pair): string {
  return PREFIX + b64u(new TextEncoder().encode(JSON.stringify(p)));
}

export function makeCtx(pair: Pair, cloud: CloudKeys = CLOUD): Ctx {
  const webKid = kidOf(pair.wsp), deviceKid = kidOf(pair.ds), cloudKid = kidOf(cloud.sign);
  return {
    pair, cloud,
    signer: { priv: pair.ws, pub: pair.wsp },
    me: { priv: pair.we, pub: pair.wep },
    webKid, deviceKid, cloudKid,
    trusted: { [cloudKid]: cloud.sign, [deviceKid]: pair.ds, [webKid]: pair.wsp },
    rulesRecipients: [cloud.enc, pair.de, pair.wep],
  };
}

/** Drops any v1 pairing. Returns true if an old v1 pairing was present. */
export function dropOldPair(): boolean {
  try {
    const had = localStorage.getItem(LS_OLD) !== null;
    localStorage.removeItem(LS_OLD);
    return had;
  } catch { return false; }
}

export function loadPair(): Pair | null {
  dropOldPair();
  try {
    const c = localStorage.getItem(LS);
    return c ? decodePairCode(c) : null;
  } catch { return null; }
}

export function savePair(code: string): Pair {
  const p = decodePairCode(code);
  localStorage.setItem(LS, code.replace(/\s+/g, ''));
  localStorage.removeItem(LS_OLD);
  return p;
}

export function clearPair() {
  localStorage.removeItem(LS);
  localStorage.removeItem(LS_OLD);
  for (const k of Object.keys(localStorage)) if (k.startsWith('ifbbb.cache.')) localStorage.removeItem(k);
}
