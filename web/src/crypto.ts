// AES-256-GCM per SPEC: "E1." + base64url_nopad(iv(12) || ciphertext || tag(16)). Plaintext = UTF-8 JSON.

const te = new TextEncoder();
const td = new TextDecoder();

function subtle(): SubtleCrypto {
  const c = (globalThis as any).crypto as Crypto | undefined;
  if (!c || !c.subtle) throw new Error('WebCrypto unavailable');
  return c.subtle;
}

export function b64urlEncode(bytes: Uint8Array): string {
  let s = '';
  for (let i = 0; i < bytes.length; i += 0x8000) s += String.fromCharCode(...bytes.subarray(i, i + 0x8000));
  return btoa(s).replace(/\+/g, '-').replace(/\//g, '_').replace(/=+$/, '');
}

export function b64urlDecode(str: string): Uint8Array {
  let s = str.replace(/-/g, '+').replace(/_/g, '/').replace(/\s+/g, '');
  while (s.length % 4) s += '=';
  const bin = atob(s);
  const out = new Uint8Array(bin.length);
  for (let i = 0; i < bin.length; i++) out[i] = bin.charCodeAt(i);
  return out;
}

export function hexToBytes(hex: string): Uint8Array {
  if (!/^[0-9a-fA-F]{64}$/.test(hex)) throw new Error('bad key');
  const out = new Uint8Array(32);
  for (let i = 0; i < 32; i++) out[i] = parseInt(hex.substr(i * 2, 2), 16);
  return out;
}

const keyCache = new Map<string, Promise<CryptoKey>>();
export function importKey(hex: string): Promise<CryptoKey> {
  let k = keyCache.get(hex);
  if (!k) {
    k = subtle().importKey('raw', hexToBytes(hex) as BufferSource, { name: 'AES-GCM' }, false, ['encrypt', 'decrypt']);
    keyCache.set(hex, k);
  }
  return k;
}

export function isEncrypted(s: string | undefined | null): boolean {
  return typeof s === 'string' && s.trim().startsWith('E1.');
}

export async function encryptJson(hexKey: string, obj: unknown): Promise<string> {
  const key = await importKey(hexKey);
  const iv = new Uint8Array(12);
  globalThis.crypto.getRandomValues(iv);
  const ct = new Uint8Array(await subtle().encrypt({ name: 'AES-GCM', iv: iv as BufferSource, tagLength: 128 }, key, te.encode(JSON.stringify(obj)) as BufferSource));
  const all = new Uint8Array(12 + ct.length);
  all.set(iv, 0);
  all.set(ct, 12);
  return 'E1.' + b64urlEncode(all);
}

export async function decryptString(hexKey: string, wire: string): Promise<string> {
  const s = wire.trim();
  if (!s.startsWith('E1.')) throw new Error('not E1');
  const raw = b64urlDecode(s.slice(3));
  if (raw.length < 12 + 16) throw new Error('short');
  const key = await importKey(hexKey);
  const pt = await subtle().decrypt({ name: 'AES-GCM', iv: raw.slice(0, 12) as BufferSource, tagLength: 128 }, key, raw.slice(12) as BufferSource);
  return td.decode(pt);
}

export async function decryptJson<T = any>(hexKey: string, wire: string): Promise<T> {
  return JSON.parse(await decryptString(hexKey, wire)) as T;
}

/** Returns null instead of throwing (wrong key, corrupted, not E1). */
export async function tryDecrypt<T = any>(hexKey: string, wire: string): Promise<T | null> {
  try { return await decryptJson<T>(hexKey, wire); } catch { return null; }
}
