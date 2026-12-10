// ifbbb v2 crypto — REFERENCE implementation (see SPEC.md "Security v2").
// Ed25519 signatures + X25519 multi-recipient encryption, AES-256-GCM, HKDF-SHA256.
import crypto from 'node:crypto';

export const b64u = (buf) => Buffer.from(buf).toString('base64url');
export const unb64u = (s) => Buffer.from(s, 'base64url');

/** kid = hex of first 8 bytes of SHA-256(raw 32-byte public key) */
export const kidOf = (rawPub) => crypto.createHash('sha256').update(unb64uIf(rawPub)).digest().subarray(0, 8).toString('hex');
function unb64uIf(x) { return typeof x === 'string' ? unb64u(x) : Buffer.from(x); }

/** fingerprint = lowercase hex SHA-256 of the raw 32-byte Ed25519 device SIGN public key (64 hex chars). */
export const fingerprintOf = (rawPub) => crypto.createHash('sha256').update(unb64uIf(rawPub)).digest('hex');
/** Normalize user input: case-insensitive, every non-hex char stripped, must be exactly 64 hex. Returns null if invalid. */
export function normFingerprint(input) {
  const h = String(input ?? '').toLowerCase().replace(/[^0-9a-f]/g, '');
  return h.length === 64 ? h : null;
}

const edPriv = (d, x) => crypto.createPrivateKey({ key: { kty: 'OKP', crv: 'Ed25519', d, x }, format: 'jwk' });
const edPub = (x) => crypto.createPublicKey({ key: { kty: 'OKP', crv: 'Ed25519', x }, format: 'jwk' });
const xPriv = (d, x) => crypto.createPrivateKey({ key: { kty: 'OKP', crv: 'X25519', d, x }, format: 'jwk' });
const xPub = (x) => crypto.createPublicKey({ key: { kty: 'OKP', crv: 'X25519', x }, format: 'jwk' });

/** Raw keys as base64url strings: {priv, pub}. */
export function genEd25519() {
  const { privateKey } = crypto.generateKeyPairSync('ed25519');
  const j = privateKey.export({ format: 'jwk' });
  return { priv: j.d, pub: j.x };
}
export function genX25519() {
  const { privateKey } = crypto.generateKeyPairSync('x25519');
  const j = privateKey.export({ format: 'jwk' });
  return { priv: j.d, pub: j.x };
}
export function edPubFromPriv(priv) {
  return crypto.createPublicKey(crypto.createPrivateKey({ key: { kty: 'OKP', crv: 'Ed25519', d: priv, x: '' }, format: 'jwk' })).export({ format: 'jwk' }).x;
}
export function xPubFromPriv(priv) {
  return crypto.createPublicKey(crypto.createPrivateKey({ key: { kty: 'OKP', crv: 'X25519', d: priv, x: '' }, format: 'jwk' })).export({ format: 'jwk' }).x;
}

export function sign(edPrivB64, edPubB64, bytes) {
  return b64u(crypto.sign(null, Buffer.from(bytes), edPriv(edPrivB64, edPubB64)));
}
export function verify(edPubB64, bytes, sigB64) {
  try { return crypto.verify(null, Buffer.from(bytes), edPub(edPubB64), unb64u(sigB64)); } catch { return false; }
}

const AAD = Buffer.from('ifbbb2');
function gcmEnc(key, iv, pt, aad) {
  const c = crypto.createCipheriv('aes-256-gcm', key, iv); c.setAAD(aad);
  return Buffer.concat([c.update(pt), c.final(), c.getAuthTag()]);
}
function gcmDec(key, iv, ctTag, aad) {
  const d = crypto.createDecipheriv('aes-256-gcm', key, iv); d.setAAD(aad);
  d.setAuthTag(ctTag.subarray(ctTag.length - 16));
  return Buffer.concat([d.update(ctTag.subarray(0, ctTag.length - 16)), d.final()]);
}
function kek(sharedSecret, epkRaw, rcptRaw) {
  return Buffer.from(crypto.hkdfSync('sha256', sharedSecret, Buffer.concat([epkRaw, rcptRaw]), Buffer.from('ifbbb2-wrap'), 32));
}

/**
 * Seal: encrypt `obj` (JSON) to every X25519 recipient pub and sign with the signer's Ed25519 key.
 * signer = {priv, pub} (Ed25519, base64url raw). recipients = [xPubB64...].
 * opts.fixed (tests only) = {K, iv, eph:[{priv,pub}], riv:[...]} for deterministic vectors.
 * Wire: "E2." + b64u(JSON body) + "." + b64u(sig)   where sig = Ed25519 over ASCII of "E2." + b64u(JSON body)
 * body = {"v":2,"kid":signerKid,"iv":b64u,"ct":b64u(ct||tag),"rcpt":[{"kid","epk","iv","wk"}]}
 */
export function seal(obj, signer, recipients, opts = {}) {
  const f = opts.fixed || {};
  const K = f.K ? unb64u(f.K) : crypto.randomBytes(32);
  const iv = f.iv ? unb64u(f.iv) : crypto.randomBytes(12);
  const ct = gcmEnc(K, iv, Buffer.from(JSON.stringify(obj), 'utf8'), AAD);
  const rcpt = [...new Set(recipients)].map((R, i) => {
    const e = f.eph?.[i] || genX25519();
    const Rraw = unb64u(R), Eraw = unb64u(e.pub);
    const s = crypto.diffieHellman({ privateKey: xPriv(e.priv, e.pub), publicKey: xPub(R) });
    const riv = f.riv?.[i] ? unb64u(f.riv[i]) : crypto.randomBytes(12);
    const wk = gcmEnc(kek(s, Eraw, Rraw), riv, K, AAD);
    return { kid: kidOf(Rraw), epk: e.pub, iv: b64u(riv), wk: b64u(wk) };
  });
  const body = { v: 2, kid: kidOf(unb64u(signer.pub)), iv: b64u(iv), ct: b64u(ct), rcpt };
  const head = 'E2.' + b64u(Buffer.from(JSON.stringify(body), 'utf8'));
  return head + '.' + sign(signer.priv, signer.pub, Buffer.from(head, 'ascii'));
}

/** Parse without verifying. Returns {head, body, sig} or null. */
export function parse(wire) {
  if (typeof wire !== 'string' || !wire.startsWith('E2.')) return null;
  const last = wire.lastIndexOf('.');
  if (last <= 3) return null;
  const head = wire.slice(0, last), sig = wire.slice(last + 1);
  try { return { head, sig, body: JSON.parse(unb64u(head.slice(3)).toString('utf8')) }; } catch { return null; }
}

/**
 * Open: verify the signature against trusted signers, then decrypt with my X25519 key.
 * trusted = {kid: edPubB64} map. me = {priv, pub} X25519.
 * Returns {ok:true, obj, signerKid} or {ok:false, reason}.
 */
export function open(wire, trusted, me) {
  const p = parse(wire);
  if (!p) return { ok: false, reason: 'format' };
  const { body } = p;
  if (body.v !== 2) return { ok: false, reason: 'version' };
  const signerPub = trusted[body.kid];
  if (!signerPub) return { ok: false, reason: 'untrusted-signer' };
  if (kidOf(unb64u(signerPub)) !== body.kid) return { ok: false, reason: 'kid-mismatch' };
  if (!verify(signerPub, Buffer.from(p.head, 'ascii'), p.sig)) return { ok: false, reason: 'bad-signature' };
  const myKid = kidOf(unb64u(me.pub));
  const r = (body.rcpt || []).find((x) => x.kid === myKid);
  if (!r) return { ok: false, reason: 'not-recipient' };
  try {
    const s = crypto.diffieHellman({ privateKey: xPriv(me.priv, me.pub), publicKey: xPub(r.epk) });
    const K = gcmDec(kek(s, unb64u(r.epk), unb64u(me.pub)), unb64u(r.iv), unb64u(r.wk), AAD);
    const obj = JSON.parse(gcmDec(K, unb64u(body.iv), unb64u(body.ct), AAD).toString('utf8'));
    return { ok: true, obj, signerKid: body.kid };
  } catch { return { ok: false, reason: 'decrypt' }; }
}

/** Self-signed plain message (registration etc.): "S2." + b64u(JSON) + "." + b64u(sig by obj.sign key). */
export function selfSigned(obj, signer) {
  const head = 'S2.' + b64u(Buffer.from(JSON.stringify(obj), 'utf8'));
  return head + '.' + sign(signer.priv, signer.pub, Buffer.from(head, 'ascii'));
}
/** Verify a self-signed message: signature must verify with obj.sign (the key it carries). */
export function openSelfSigned(wire) {
  if (typeof wire !== 'string' || !wire.startsWith('S2.')) return null;
  const last = wire.lastIndexOf('.');
  const head = wire.slice(0, last), sig = wire.slice(last + 1);
  try {
    const obj = JSON.parse(unb64u(head.slice(3)).toString('utf8'));
    if (!obj.sign || !verify(obj.sign, Buffer.from(head, 'ascii'), sig)) return null;
    return obj;
  } catch { return null; }
}
