import { b64urlDecode, b64urlEncode } from './crypto';

export interface Pair { k: string; r: string; e: string }
const LS = 'ifbbb.pair';
const PREFIX = 'IFBBB1-';
const TOPIC_RE = /^[A-Za-z0-9_-]{1,64}$/;

export function decodePairCode(code: string): Pair {
  const c = code.replace(/\s+/g, '');
  if (!c.toUpperCase().startsWith(PREFIX)) throw new Error('הקוד צריך להתחיל ב־IFBBB1-');
  let obj: any;
  try {
    obj = JSON.parse(new TextDecoder().decode(b64urlDecode(c.slice(PREFIX.length))));
  } catch {
    throw new Error('הקוד פגום — העתק אותו שוב מהטלפון');
  }
  if (!obj || typeof obj.k !== 'string' || !/^[0-9a-fA-F]{64}$/.test(obj.k)) throw new Error('מפתח ההצפנה בקוד לא תקין');
  if (typeof obj.r !== 'string' || !TOPIC_RE.test(obj.r)) throw new Error('ערוץ היישומונים בקוד לא תקין');
  if (typeof obj.e !== 'string' || !TOPIC_RE.test(obj.e)) throw new Error('ערוץ האירועים בקוד לא תקין');
  return { k: obj.k.toLowerCase(), r: obj.r, e: obj.e };
}

export function encodePairCode(p: Pair): string {
  return PREFIX + b64urlEncode(new TextEncoder().encode(JSON.stringify(p)));
}

export function loadPair(): Pair | null {
  try {
    const c = localStorage.getItem(LS);
    return c ? decodePairCode(c) : null;
  } catch { return null; }
}

export function savePair(code: string): Pair {
  const p = decodePairCode(code);
  localStorage.setItem(LS, code.replace(/\s+/g, ''));
  return p;
}

export function clearPair() {
  localStorage.removeItem(LS);
  for (const k of Object.keys(localStorage)) if (k.startsWith('ifbbb.cache.')) localStorage.removeItem(k);
}
