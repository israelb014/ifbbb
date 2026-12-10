// Shared helpers: Israel time, fetch with timeout/retries, ingredient fill, conditions, price parsing.
import { createHash, randomUUID } from 'node:crypto';

export const TZ = 'Asia/Jerusalem';
export const MIN = 60_000;
export const HOUR = 60 * MIN;
export const DAY = 24 * HOUR;
export const BROWSER_UA =
  'Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0 Safari/537.36';

export const sha256 = (s) => createHash('sha256').update(String(s)).digest('hex');
export const uuid = () => randomUUID();
export const pad2 = (n) => String(n).padStart(2, '0');

const fmt = new Intl.DateTimeFormat('en-GB', {
  timeZone: TZ, year: 'numeric', month: '2-digit', day: '2-digit',
  hour: '2-digit', minute: '2-digit', second: '2-digit', hourCycle: 'h23', weekday: 'short',
});
const WD = { Sun: 1, Mon: 2, Tue: 3, Wed: 4, Thu: 5, Fri: 6, Sat: 7 };

/** Israel wall-clock parts of a UTC ms timestamp. weekday: 1=Sunday..7=Saturday. */
export function il(ms) {
  const p = {};
  for (const { type, value } of fmt.formatToParts(new Date(ms))) p[type] = value;
  const y = +p.year, m = +p.month, d = +p.day, hh = +p.hour % 24, mm = +p.minute, ss = +p.second;
  return {
    y, m, d, hh, mm, ss, weekday: WD[p.weekday],
    date: `${y}-${pad2(m)}-${pad2(d)}`,
    time: `${pad2(hh)}:${pad2(mm)}`,
    minutes: hh * 60 + mm,
    dmy: `${pad2(d)}/${pad2(m)}/${y}`,
  };
}

/** UTC ms for an Israel wall-clock date ("YYYY-MM-DD") and time ("HH:mm"). */
export function ilToMs(date, time = '00:00') {
  const [y, m, d] = date.split('-').map(Number);
  const [hh, mm] = String(time).split(':').map(Number);
  const wall = Date.UTC(y, m - 1, d, hh || 0, mm || 0);
  let guess = wall - 2 * HOUR;
  for (let i = 0; i < 3; i++) {
    const p = il(guess);
    const asUtc = Date.UTC(p.y, p.m - 1, p.d, p.hh, p.mm, p.ss);
    guess += wall - asUtc;
  }
  return guess;
}

/** Israel date string shifted by n days. */
export function addDays(date, n) {
  const [y, m, d] = date.split('-').map(Number);
  const t = new Date(Date.UTC(y, m - 1, d + n));
  return `${t.getUTCFullYear()}-${pad2(t.getUTCMonth() + 1)}-${pad2(t.getUTCDate())}`;
}

/** ISO week key (e.g. "2026-W50") of an Israel date string. */
export function isoWeek(date) {
  const [y, m, d] = date.split('-').map(Number);
  const t = new Date(Date.UTC(y, m - 1, d));
  const day = t.getUTCDay() || 7;
  t.setUTCDate(t.getUTCDate() + 4 - day);
  const y0 = new Date(Date.UTC(t.getUTCFullYear(), 0, 1));
  const w = Math.ceil(((t - y0) / DAY + 1) / 7);
  return `${t.getUTCFullYear()}-W${pad2(w)}`;
}

export function parseHHmm(s) {
  const m = /^(\d{1,2}):(\d{2})$/.exec(String(s || '').trim());
  if (!m) return null;
  const h = +m[1], mi = +m[2];
  if (h > 23 || mi > 59) return null;
  return h * 60 + mi;
}

/** "1,2,3" | [1,2,3] | null → array of ints 1..7, or null when empty/missing. */
export function parseDays(v) {
  if (v == null || v === '') return null;
  const arr = Array.isArray(v) ? v : String(v).split(',');
  const out = arr.map((x) => parseInt(x, 10)).filter((n) => n >= 1 && n <= 7);
  return out.length ? out : null;
}

/** Replace {{key}} with ingredient values; unknown → "". */
export function fill(text, ing = {}) {
  return String(text ?? '').replace(/\{\{\s*([\w.-]+)\s*\}\}/g, (_, k) =>
    ing[k] == null ? '' : String(ing[k]));
}

/** Cloud conditions (hoursFrom/hoursTo overnight-capable, weekdays, cooldownMin). Returns null if OK, else reason. */
export function checkConditions(cond, nowMs, lastFiredAt) {
  const c = cond || {};
  const p = il(nowMs);
  const from = parseHHmm(c.hoursFrom), to = parseHHmm(c.hoursTo);
  if (from != null && to != null && from !== to) {
    const inside = from < to ? p.minutes >= from && p.minutes < to : p.minutes >= from || p.minutes < to;
    if (!inside) return 'hours';
  } else if (from != null && to == null) {
    if (p.minutes < from) return 'hours';
  } else if (to != null && from == null) {
    if (p.minutes >= to) return 'hours';
  }
  const days = parseDays(c.weekdays);
  if (days && !days.includes(p.weekday)) return 'weekdays';
  const cd = parseFloat(c.cooldownMin);
  if (cd > 0 && lastFiredAt && nowMs - lastFiredAt < cd * MIN) return 'cooldown';
  return null;
}

/**
 * "Fire on the first run at/after target time, window 60 min, once per day".
 * Returns true when now is within [target, target+windowMin).
 */
export function inDailyWindow(nowMs, hhmm, windowMin = 60) {
  const t = parseHHmm(hhmm);
  if (t == null) return false;
  const target = ilToMs(il(nowMs).date, hhmm);
  return nowMs >= target && nowMs < target + windowMin * MIN;
}

/** Parse a price out of arbitrary text: "₪1,299.90", "1.299,90 €", "1 299", "12,5". */
export function parsePrice(text) {
  const s = String(text ?? '').replace(/[   ]/g, ' ');
  const m = /\d{1,3}(?:[ ']\d{3})+(?:[.,]\d+)?|\d[\d.,]*\d|\d/.exec(s);
  if (!m) return null;
  let n = m[0].replace(/[' ]/g, '');
  const lastDot = n.lastIndexOf('.'), lastComma = n.lastIndexOf(',');
  if (lastDot >= 0 && lastComma >= 0) {
    const dec = lastDot > lastComma ? '.' : ',';
    const th = dec === '.' ? ',' : '.';
    n = n.split(th).join('').replace(dec, '.');
  } else if (lastDot >= 0 || lastComma >= 0) {
    const sep = lastDot >= 0 ? '.' : ',';
    const parts = n.split(sep);
    if (parts.length > 2 || (parts.length === 2 && parts[1].length === 3)) n = parts.join('');
    else n = parts.join('.');
  }
  const v = parseFloat(n);
  return Number.isFinite(v) ? v : null;
}

export function formatNum(v, maxFrac = 2) {
  return Number(v).toLocaleString('en-US', { maximumFractionDigits: maxFrac, useGrouping: false });
}

export const trimText = (s, n) => {
  const t = String(s ?? '').replace(/\s+/g, ' ').trim();
  return t.length > n ? t.slice(0, n - 1).trimEnd() + '…' : t;
};

export const sleep = (ms) => new Promise((r) => setTimeout(r, ms));

export class HttpError extends Error {
  constructor(status, url) {
    super(`HTTP ${status}`);
    this.status = status;
    this.url = url;
  }
}

/** fetch with timeout + retries (backoff). 4xx (except 408/429) are not retried. */
export async function fetchRetry(url, opts = {}, { timeoutMs = 10_000, retries = 2, signal } = {}) {
  let lastErr;
  for (let attempt = 0; attempt <= retries; attempt++) {
    if (signal?.aborted) throw new Error('timeout');
    const ac = new AbortController();
    const t = setTimeout(() => ac.abort(), timeoutMs);
    const onAbort = () => ac.abort();
    signal?.addEventListener('abort', onAbort);
    try {
      const res = await fetch(url, { ...opts, signal: ac.signal, redirect: 'follow' });
      if (!res.ok) {
        const err = new HttpError(res.status, url);
        if (res.status >= 400 && res.status < 500 && res.status !== 408 && res.status !== 429) {
          err.final = true;
          throw err;
        }
        throw err;
      }
      return res;
    } catch (e) {
      lastErr = e?.name === 'AbortError' ? new Error('timeout') : e;
      if (e?.final || signal?.aborted) throw lastErr;
    } finally {
      clearTimeout(t);
      signal?.removeEventListener('abort', onAbort);
    }
    if (attempt < retries) await sleep(1000 * 2 ** attempt);
  }
  throw lastErr;
}

export async function fetchText(url, opts, fo) {
  return (await fetchRetry(url, opts, fo)).text();
}

export async function fetchJson(url, opts, fo) {
  const res = await fetchRetry(url, { ...opts, headers: { accept: 'application/json', ...(opts?.headers || {}) } }, fo);
  return res.json();
}

/** Run a promise-returning fn with a hard timeout. */
export function withTimeout(fn, ms) {
  const ac = new AbortController();
  let timer;
  return Promise.race([
    Promise.resolve().then(() => fn(ac.signal)),
    new Promise((_, rej) => {
      timer = setTimeout(() => {
        ac.abort();
        rej(new Error('timeout'));
      }, ms);
    }),
  ]).finally(() => clearTimeout(timer));
}
