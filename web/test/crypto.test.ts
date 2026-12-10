import { test, expect, beforeAll } from 'vitest';
import { webcrypto, createCipheriv, createDecipheriv, randomBytes } from 'node:crypto';
import { decryptJson, encryptJson, isEncrypted } from '../src/crypto';
import { decodePairCode, encodePairCode } from '../src/pair';

beforeAll(() => {
  if (!(globalThis as any).crypto) (globalThis as any).crypto = webcrypto;
});

function nodeEncrypt(hex: string, obj: unknown): string {
  const iv = randomBytes(12);
  const c = createCipheriv('aes-256-gcm', Buffer.from(hex, 'hex'), iv);
  const ct = Buffer.concat([c.update(JSON.stringify(obj), 'utf8'), c.final()]);
  return 'E1.' + Buffer.concat([iv, ct, c.getAuthTag()]).toString('base64url');
}

const KEY = '000102030405060708090a0b0c0d0e0f101112131415161718191a1b1c1d1e1f';

// Fixed vector, produced by Node crypto (aes-256-gcm) with KEY above and iv = 0xa0..0xab
const VECTOR = 'E1.oKGio6SlpqeoqaqrnToKD3_6Lp0WHPe2JUDirAXAPGOwm2AY7ywct1OJG26mE2XFjfX66sNLkR-UWP78AiYAnJWNM2aG5_2DcWFS';
const VECTOR_PLAIN = { v: 1, type: 'rules', ts: 1, note: 'שלום' };

test('decrypts a fixed Node-generated vector', async () => {
  expect(await decryptJson(KEY, VECTOR)).toEqual(VECTOR_PLAIN);
});

test('decrypts a fresh Node-generated message', async () => {
  const msg = { type: 'history', id: 'x', ts: 5, entry: { ruleName: 'בדיקה', ok: true } };
  const wire = nodeEncrypt(KEY, msg);
  expect(isEncrypted(wire)).toBe(true);
  expect(await decryptJson(KEY, wire)).toEqual(msg);
});

test('Node decrypts what WebCrypto encrypted', async () => {
  const wire = await encryptJson(KEY, { a: 'ב', n: 3 });
  const raw = Buffer.from(wire.slice(3), 'base64url');
  const d = createDecipheriv('aes-256-gcm', Buffer.from(KEY, 'hex'), raw.subarray(0, 12));
  d.setAuthTag(raw.subarray(raw.length - 16));
  const pt = Buffer.concat([d.update(raw.subarray(12, raw.length - 16)), d.final()]).toString('utf8');
  expect(JSON.parse(pt)).toEqual({ a: 'ב', n: 3 });
  expect(wire).not.toMatch(/=/);
});

test('wrong key fails', async () => {
  const wire = nodeEncrypt(KEY, { a: 1 });
  await expect(decryptJson('ff'.repeat(32), wire)).rejects.toBeTruthy();
});

test('pairing code round trip', () => {
  const p = { k: KEY, r: 'ifbbb-r-abc', e: 'ifbbb-e-def' };
  const code = encodePairCode(p);
  expect(code.startsWith('IFBBB1-')).toBe(true);
  expect(decodePairCode(code)).toEqual(p);
  expect(() => decodePairCode('IFBBB1-xxx')).toThrow();
});
