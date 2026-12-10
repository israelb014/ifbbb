export function uuid(): string {
  const c = globalThis.crypto as Crypto;
  if (c && typeof (c as any).randomUUID === 'function') return (c as any).randomUUID();
  const b = new Uint8Array(16);
  c.getRandomValues(b);
  b[6] = (b[6] & 0x0f) | 0x40; b[8] = (b[8] & 0x3f) | 0x80;
  const h = [...b].map((x) => x.toString(16).padStart(2, '0')).join('');
  return `${h.slice(0, 8)}-${h.slice(8, 12)}-${h.slice(12, 16)}-${h.slice(16, 20)}-${h.slice(20)}`;
}

export const isTauri = () => typeof window !== 'undefined' && !!(window as any).__TAURI_INTERNALS__;
export const fromName = () => (isTauri() ? 'desktop' : 'web');
export const VERSION: string = (import.meta.env.VITE_IFBBB_VERSION as string) || 'dev';

const rtf = new Intl.RelativeTimeFormat('he', { numeric: 'auto' });
export function relTime(ts: number | null | undefined): string {
  if (!ts) return 'עוד לא רץ';
  const d = (ts - Date.now()) / 1000;
  const a = Math.abs(d);
  if (a < 45) return 'עכשיו';
  if (a < 3600) return rtf.format(Math.round(d / 60), 'minute');
  if (a < 86400) return rtf.format(Math.round(d / 3600), 'hour');
  if (a < 86400 * 7) return rtf.format(Math.round(d / 86400), 'day');
  return new Date(ts).toLocaleDateString('he-IL', { day: 'numeric', month: 'short' });
}
export function clock(ts: number): string {
  return new Date(ts).toLocaleTimeString('he-IL', { hour: '2-digit', minute: '2-digit', hour12: false });
}
export function dayLabel(ts: number): string {
  const d = new Date(ts); const now = new Date();
  const start = (x: Date) => new Date(x.getFullYear(), x.getMonth(), x.getDate()).getTime();
  const diff = Math.round((start(now) - start(d)) / 86400000);
  if (diff === 0) return 'היום';
  if (diff === 1) return 'אתמול';
  return d.toLocaleDateString('he-IL', { weekday: 'long', day: 'numeric', month: 'long' });
}
