// Hebcal (Ramla, geonameid 293768): candle lighting / havdalah times, Shabbat + Yom Tov guard.
import { il, addDays, fetchJson, HOUR, MIN } from './util.mjs';

const GEO = '293768';

/** Fetch candles/havdalah/parasha/holiday items from (now-4d) to (now+9d). Returns normalized items or throws. */
export async function fetchHebcal(nowMs, signal) {
  const today = il(nowMs).date;
  const url = `https://www.hebcal.com/hebcal?v=1&cfg=json&geonameid=${GEO}&M=on&c=on&s=on&maj=on&min=on&mod=on` +
    `&start=${addDays(today, -4)}&end=${addDays(today, 9)}`;
  let data;
  try {
    data = await fetchJson(url, {}, { timeoutMs: 10_000, retries: 2, signal });
  } catch (e) {
    // spec URL as a second chance (covers only the current/upcoming Shabbat)
    data = await fetchJson(`https://www.hebcal.com/shabbat?cfg=json&geonameid=${GEO}&M=on`, {}, { timeoutMs: 10_000, retries: 1, signal });
  }
  if (!data || !Array.isArray(data.items)) throw new Error('hebcal: bad response');
  return normalize(data.items);
}

export function normalize(items) {
  return items.map((it) => {
    const hasTime = /T\d\d:\d\d/.test(it.date || '');
    return {
      category: it.category,
      title: it.title,
      hebrew: it.hebrew || it.title,
      date: String(it.date || '').slice(0, 10),
      ms: hasTime ? Date.parse(it.date) : null,
      yomtov: !!it.yomtov,
      memo: it.memo || '',
    };
  });
}

/** Intervals [start, end) from the first candle lighting to the next havdalah (Shabbat and Yom Tov, merged). */
export function holyIntervals(items) {
  const ev = items.filter((i) => i.ms != null && (i.category === 'candles' || i.category === 'havdalah'))
    .sort((a, b) => a.ms - b.ms);
  const out = [];
  let open = null;
  for (const e of ev) {
    if (e.category === 'candles') {
      if (open == null) open = e.ms;
    } else if (open != null) {
      out.push({ start: open, end: e.ms });
      open = null;
    } else {
      // havdalah whose candle lighting is before the fetched range
      out.push({ start: e.ms - 26 * HOUR, end: e.ms });
    }
  }
  if (open != null) out.push({ start: open, end: open + 50 * HOUR }); // havdalah beyond range
  return out;
}

/** Fallback when Hebcal is unreachable: Friday 15:00 – Saturday 20:00 Israel time. */
export function fallbackShabbat(nowMs) {
  const p = il(nowMs);
  if (p.weekday === 6 && p.minutes >= 15 * 60) return true;
  if (p.weekday === 7 && p.minutes < 20 * 60) return true;
  return false;
}

/** Is it Shabbat / Yom Tov now? items=null → fallback rule. */
export function isHoly(nowMs, items) {
  if (!items) return fallbackShabbat(nowMs);
  return holyIntervals(items).some((iv) => nowMs >= iv.start && nowMs < iv.end);
}

/**
 * Hebcal trigger window. target = event - minutes.
 * Fires when now ∈ [target, target+60min) and now <= event+10min,
 * or (Shabbat exception) when target fell inside a Shabbat/Yom Tov interval that ended at havdalah H
 * and now ∈ [H, H+90min).
 */
export function hebcalShouldFire(nowMs, eventMs, minutes, intervals) {
  const target = eventMs - (Number(minutes) || 0) * MIN;
  if (nowMs >= target && nowMs < target + 60 * MIN && nowMs <= eventMs + 10 * MIN) return true;
  for (const iv of intervals || []) {
    if (target >= iv.start && target <= iv.end && nowMs >= iv.end && nowMs < iv.end + 90 * MIN) return true;
  }
  return false;
}

/** Ingredients for a candles/havdalah item. */
export function hebcalIngredients(ev, items) {
  const near = (d, offs) => offs.map((o) => addDays(d, o));
  const parDays = ev.category === 'candles' ? near(ev.date, [1, 0]) : near(ev.date, [0, -1]);
  const par = items.find((i) => i.category === 'parashat' && parDays.includes(i.date));
  const holDays = ev.category === 'candles' ? near(ev.date, [1, 0]) : near(ev.date, [0]);
  const hols = items.filter((i) => i.category === 'holiday' && i.ms == null && holDays.includes(i.date));
  hols.sort((a, b) => (b.yomtov - a.yomtov) || (holDays.indexOf(a.date) - holDays.indexOf(b.date)));
  const time = il(ev.ms).time;
  return {
    time,
    title: `${ev.hebrew} ${time}`,
    parasha: par ? par.hebrew : '',
    holiday: hols[0] ? hols[0].hebrew : '',
  };
}
