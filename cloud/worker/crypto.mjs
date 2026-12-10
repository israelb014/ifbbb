// E1 encryption — identical to Android / web: AES-256-GCM, 12-byte IV, 128-bit tag,
// wire = "E1." + base64url_nopad(iv || ciphertext || tag), plaintext = UTF-8 JSON.
import { createCipheriv, createDecipheriv, randomBytes } from 'node:crypto';

export function keyFromHex(hex) {
  const h = String(hex || '').trim();
  if (!/^[0-9a-fA-F]{64}$/.test(h)) throw new Error('IFBBB_KEY must be 64 hex chars');
  return Buffer.from(h, 'hex');
}

export function b64urlEncode(buf) {
  return Buffer.from(buf).toString('base64').replace(/\+/g, '-').replace(/\//g, '_').replace(/=+$/, '');
}

export function b64urlDecode(s) {
  const b = String(s).replace(/-/g, '+').replace(/_/g, '/');
  return Buffer.from(b + '='.repeat((4 - (b.length % 4)) % 4), 'base64');
}

export function encryptString(key, plaintext, iv = randomBytes(12)) {
  const c = createCipheriv('aes-256-gcm', key, iv);
  const ct = Buffer.concat([c.update(Buffer.from(plaintext, 'utf8')), c.final()]);
  return 'E1.' + b64urlEncode(Buffer.concat([iv, ct, c.getAuthTag()]));
}

export function decryptString(key, wire) {
  const s = String(wire || '').trim();
  if (!s.startsWith('E1.')) throw new Error('not E1');
  const raw = b64urlDecode(s.slice(3));
  if (raw.length < 12 + 16) throw new Error('E1 too short');
  const iv = raw.subarray(0, 12);
  const tag = raw.subarray(raw.length - 16);
  const ct = raw.subarray(12, raw.length - 16);
  const d = createDecipheriv('aes-256-gcm', key, iv);
  d.setAuthTag(tag);
  return Buffer.concat([d.update(ct), d.final()]).toString('utf8');
}

export const encryptJson = (key, obj, iv) => encryptString(key, JSON.stringify(obj), iv);
export const decryptJson = (key, wire) => JSON.parse(decryptString(key, wire));
