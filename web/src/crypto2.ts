// ifbbb Security v2 crypto (SPEC.md "Security v2"), wire-compatible with cloud/worker/crypto2.mjs.
// Pure JS (@noble/*) so it works where WebCrypto lacks Ed25519/X25519 (WebKitGTK in the Linux Tauri build).
// AES-256-GCM also via @noble/ciphers so the whole module is synchronous and consistent everywhere.
import { ed25519, x25519 } from '@noble/curves/ed25519';
import { hkdf } from '@noble/hashes/hkdf';
import { sha256 } from '@noble/hashes/sha2';
import { gcm } from '@noble/ciphers/aes';
import { randomBytes } from '@noble/ciphers/webcrypto';

const te = new TextEncoder();
const td = new TextDecoder();
const AAD = te.encode('ifbbb2');
const WRAP_INFO = te.encode('ifbbb2-wrap');

export interface KeyPair { priv: string; pub: string }
/** kid -> Ed25519 public key (base64url raw) */
export type Trusted = Record<string, string>;
export type OpenReason = 'format' | 'version' | 'untrusted-signer' | 'kid-mismatch' | 'bad-signature' | 'not-recipient' | 'decrypt';
export type OpenResult<T = any> = { ok: true; obj: T; signerKid: string } | { ok: false; reason: OpenReason };

export function b64u(bytes: Uint8Array): string {
  let s = '';
  for (let i = 0; i < bytes.length; i += 0x8000) s += String.fromCharCode(...bytes.subarray(i, i + 0x8000));
  return btoa(s).replace(/\+/g, '-').replace(/\//g, '_').replace(/=+$/, '');
}

export function unb64u(str: string): Uint8Array {
  if (typeof str !== 'string' || !/^[A-Za-z0-9_-]*$/.test(str)) throw new Error('bad base64url');
  let s = str.replace(/-/g, '+').replace(/_/g, '/');
  while (s.length % 4) s += '=';
  const bin = atob(s);
  const out = new Uint8Array(bin.length);
  for (let i = 0; i < bin.length; i++) out[i] = bin.charCodeAt(i);
  return out;
}

const raw32 = (x: string | Uint8Array): Uint8Array => {
  const b = typeof x === 'string' ? unb64u(x) : x;
  if (b.length !== 32) throw new Error('bad key length');
  return b;
};
const concat = (a: Uint8Array, b: Uint8Array) => { const o = new Uint8Array(a.length + b.length); o.set(a); o.set(b, a.length); return o; };
const hex = (b: Uint8Array) => Array.from(b, (x) => x.toString(16).padStart(2, '0')).join('');

/** kid = hex(first 8 bytes of SHA-256(raw 32-byte public key)) */
export function kidOf(pub: string | Uint8Array): string {
  return hex(sha256(typeof pub === 'string' ? unb64u(pub) : pub).subarray(0, 8));
}

export const edPubFromPriv = (priv: string) => b64u(ed25519.getPublicKey(raw32(priv)));
export const xPubFromPriv = (priv: string) => b64u(x25519.getPublicKey(raw32(priv)));
export function genEd25519(): KeyPair { const p = randomBytes(32); return { priv: b64u(p), pub: b64u(ed25519.getPublicKey(p)) }; }
export function genX25519(): KeyPair { const p = randomBytes(32); return { priv: b64u(p), pub: b64u(x25519.getPublicKey(p)) }; }

export const signBytes = (priv: string, bytes: Uint8Array) => b64u(ed25519.sign(bytes, raw32(priv)));
export function verifyBytes(pub: string, bytes: Uint8Array, sig: string): boolean {
  try { return ed25519.verify(unb64u(sig), bytes, raw32(pub), { zip215: false }); } catch { return false; }
}

function gcmEnc(key: Uint8Array, iv: Uint8Array, pt: Uint8Array): Uint8Array { return gcm(key, iv, AAD).encrypt(pt); }
function gcmDec(key: Uint8Array, iv: Uint8Array, ctTag: Uint8Array): Uint8Array { return gcm(key, iv, AAD).decrypt(ctTag); }
function kek(shared: Uint8Array, epk: Uint8Array, rcpt: Uint8Array): Uint8Array { return hkdf(sha256, shared, concat(epk, rcpt), WRAP_INFO, 32); }

/** Seal `obj` to X25519 recipient pubs, signed with Ed25519 `signer`. */
export function seal(obj: unknown, signer: KeyPair, recipients: string[]): string {
  const K = randomBytes(32);
  const iv = randomBytes(12);
  const ct = gcmEnc(K, iv, te.encode(JSON.stringify(obj)));
  const rcpt = [...new Set(recipients)].map((R) => {
    const Rraw = raw32(R);
    const e = randomBytes(32);
    const epk = x25519.getPublicKey(e);
    const s = x25519.getSharedSecret(e, Rraw);
    const riv = randomBytes(12);
    const wk = gcmEnc(kek(s, epk, Rraw), riv, K);
    return { kid: kidOf(Rraw), epk: b64u(epk), iv: b64u(riv), wk: b64u(wk) };
  });
  const body = { v: 2, kid: kidOf(signer.pub), iv: b64u(iv), ct: b64u(ct), rcpt };
  const head = 'E2.' + b64u(te.encode(JSON.stringify(body)));
  return head + '.' + signBytes(signer.priv, te.encode(head));
}

export function parse(wire: unknown): { head: string; sig: string; body: any } | null {
  if (typeof wire !== 'string' || !wire.startsWith('E2.')) return null;
  const last = wire.lastIndexOf('.');
  if (last <= 3) return null;
  const head = wire.slice(0, last), sig = wire.slice(last + 1);
  try {
    const body = JSON.parse(td.decode(unb64u(head.slice(3))));
    return body && typeof body === 'object' ? { head, sig, body } : null;
  } catch { return null; }
}

/** Verify signature against `trusted` FIRST, then decrypt with my X25519 keypair. */
export function open<T = any>(wire: unknown, trusted: Trusted, me: KeyPair): OpenResult<T> {
  const p = parse(typeof wire === 'string' ? wire.trim() : wire);
  if (!p) return { ok: false, reason: 'format' };
  const { body } = p;
  if (body.v !== 2) return { ok: false, reason: 'version' };
  const signerPub = Object.prototype.hasOwnProperty.call(trusted, body.kid) ? trusted[body.kid] : undefined;
  if (!signerPub) return { ok: false, reason: 'untrusted-signer' };
  try { if (kidOf(signerPub) !== body.kid) return { ok: false, reason: 'kid-mismatch' }; } catch { return { ok: false, reason: 'kid-mismatch' }; }
  if (!verifyBytes(signerPub, te.encode(p.head), p.sig)) return { ok: false, reason: 'bad-signature' };
  const myKid = kidOf(me.pub);
  const r = Array.isArray(body.rcpt) ? body.rcpt.find((x: any) => x && x.kid === myKid) : undefined;
  if (!r) return { ok: false, reason: 'not-recipient' };
  try {
    const epk = raw32(r.epk);
    const s = x25519.getSharedSecret(raw32(me.priv), epk);
    const K = gcmDec(kek(s, epk, raw32(me.pub)), unb64u(r.iv), unb64u(r.wk));
    const obj = JSON.parse(td.decode(gcmDec(K, unb64u(body.iv), unb64u(body.ct))));
    return { ok: true, obj, signerKid: body.kid };
  } catch { return { ok: false, reason: 'decrypt' }; }
}

/** Self-signed plain message: "S2." + b64u(JSON) + "." + sig (key = obj.sign). */
export function selfSigned(obj: { sign: string } & Record<string, unknown>, signer: KeyPair): string {
  const head = 'S2.' + b64u(te.encode(JSON.stringify(obj)));
  return head + '.' + signBytes(signer.priv, te.encode(head));
}
export function openSelfSigned<T = any>(wire: unknown): T | null {
  if (typeof wire !== 'string' || !wire.startsWith('S2.')) return null;
  const last = wire.lastIndexOf('.');
  if (last <= 3) return null;
  const head = wire.slice(0, last), sig = wire.slice(last + 1);
  try {
    const obj = JSON.parse(td.decode(unb64u(head.slice(3))));
    if (!obj || typeof obj.sign !== 'string' || !verifyBytes(obj.sign, te.encode(head), sig)) return null;
    return obj as T;
  } catch { return null; }
}

/** E2 or S2 wire string (anything else on ntfy is a plain readable push). */
export const isSecure = (s: unknown): s is string => typeof s === 'string' && /^(E2|S2)\./.test(s.trim());
export const isSealed = (s: unknown): s is string => typeof s === 'string' && s.trim().startsWith('E2.');
