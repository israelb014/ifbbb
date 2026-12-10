// Cloud trigger evaluators. Each: async (params, st, ctx) => array of ingredient objects (one per fire).
// `st` is the rule's mutable state object; ctx = {now, signal, hebcal:{items,intervals}|null}.
import * as cheerio from 'cheerio';
import {
  il, addDays, isoWeek, parseDays, inDailyWindow, parsePrice, formatNum, trimText, sha256,
  fetchText, fetchJson, fetchRetry, BROWSER_UA, HttpError, pad2,
} from './util.mjs';
import { parseFeed } from './feeds.mjs';
import { hebcalShouldFire, hebcalIngredients } from './hebcal.mjs';

const FO = (ctx) => ({ timeoutMs: 10_000, retries: 2, signal: ctx.signal });
const browserHeaders = {
  'user-agent': BROWSER_UA,
  accept: 'text/html,application/xhtml+xml,application/xml;q=0.9,*/*;q=0.8',
  'accept-language': 'he-IL,he;q=0.9,en-US;q=0.8,en;q=0.7',
};

export class TriggerError extends Error {} // user-facing Hebrew message

// ---------- weather ----------
const WMO = {
  0: 'בהיר', 1: 'בהיר בעיקר', 2: 'מעונן חלקית', 3: 'מעונן',
  45: 'ערפל', 48: 'ערפל קפוא',
  51: 'טפטוף קל', 53: 'טפטוף', 55: 'טפטוף כבד', 56: 'טפטוף קפוא', 57: 'טפטוף קפוא כבד',
  61: 'גשם קל', 63: 'גשם', 65: 'גשם כבד', 66: 'גשם קפוא', 67: 'גשם קפוא כבד',
  71: 'שלג קל', 73: 'שלג', 75: 'שלג כבד', 77: 'גרגרי שלג',
  80: 'ממטרים קלים', 81: 'ממטרים', 82: 'ממטרים עזים',
  85: 'ממטרי שלג', 86: 'ממטרי שלג כבדים',
  95: 'סופת רעמים', 96: 'סופת רעמים עם ברד', 99: 'סופת רעמים עם ברד כבד',
};
export const wmoHebrew = (c) => WMO[c] ?? 'לא ידוע';

export function parsePlace(s) {
  const parts = String(s || '31.92624,34.8635,0,רמלה').split(',');
  const lat = parseFloat(parts[0]), lon = parseFloat(parts[1]);
  if (!Number.isFinite(lat) || !Number.isFinite(lon)) throw new TriggerError('מיקום לא תקין');
  return { lat, lon, label: parts.slice(3).join(',').trim() || `${lat.toFixed(3)},${lon.toFixed(3)}` };
}

export async function fetchTomorrowWeather(place, nowMs, ctx) {
  const url = `https://api.open-meteo.com/v1/forecast?latitude=${place.lat}&longitude=${place.lon}` +
    '&daily=temperature_2m_max,temperature_2m_min,precipitation_sum,precipitation_probability_max,weathercode' +
    '&timezone=Asia%2FJerusalem&forecast_days=5';
  const j = await fetchJson(url, {}, FO(ctx));
  const tomorrow = addDays(il(nowMs).date, 1);
  const i = (j.daily?.time || []).indexOf(tomorrow);
  if (i < 0) throw new TriggerError('אין תחזית למחר');
  const d = j.daily;
  return {
    date: tomorrow,
    max: d.temperature_2m_max[i], min: d.temperature_2m_min[i],
    rain: d.precipitation_sum[i] ?? 0, chance: d.precipitation_probability_max[i] ?? 0,
    code: d.weathercode[i],
  };
}

async function weather(p, st, ctx) {
  const today = il(ctx.now).date;
  if (st.lastDate === today || !inDailyWindow(ctx.now, p.time || '20:00')) return [];
  const place = parsePlace(p.place);
  const w = await fetchTomorrowWeather(place, ctx.now, ctx);
  st.lastDate = today;
  const mode = p.mode || 'rain_tomorrow';
  const th = parseFloat(p.threshold);
  let hit = false;
  if (mode === 'rain_tomorrow') hit = w.rain >= 0.5 || w.chance >= 50;
  else if (mode === 'temp_above') hit = Number.isFinite(th) && w.max > th;
  else if (mode === 'temp_below') hit = Number.isFinite(th) && w.min < th;
  if (!hit) return [];
  const [y, m, d] = w.date.split('-');
  return [{
    temperature: String(Math.round(mode === 'temp_below' ? w.min : w.max)),
    max: String(Math.round(w.max)), min: String(Math.round(w.min)),
    rain: formatNum(w.rain, 1), rain_chance: String(Math.round(w.chance)),
    description: wmoHebrew(w.code), date: `${d}/${m}/${y}`, place: place.label,
  }];
}

// ---------- feeds (rss + youtube) ----------
const SEEN_CAP = 300;
const idHash = (s) => sha256(s).slice(0, 16);

function newFeedItems(feed, st) {
  const hashes = feed.items.map((it) => idHash(it.id));
  if (!Array.isArray(st.seen)) { // first run: record only
    st.seen = hashes.slice(0, SEEN_CAP);
    return [];
  }
  const seen = new Set(st.seen);
  let fresh = feed.items.filter((it, i) => !seen.has(hashes[i]));
  if (!fresh.length) return [];
  // oldest first: by date when all have one, else reverse document order (feeds list newest first)
  if (fresh.every((it) => it.dateMs != null)) fresh.sort((a, b) => a.dateMs - b.dateMs);
  else fresh.reverse();
  let fire, mark;
  if (fresh.length > 10) { // flood (feed replaced?) — fire the 3 newest, mark everything seen
    fire = fresh.slice(-3);
    mark = fresh;
  } else {
    fire = fresh.slice(0, 3);
    mark = fire;
  }
  st.seen = [...mark.map((it) => idHash(it.id)).reverse(), ...st.seen].slice(0, SEEN_CAP);
  return fire;
}

async function rss(p, st, ctx) {
  const url = String(p.url || '').trim();
  if (!/^https?:\/\//i.test(url)) throw new TriggerError('כתובת פיד לא תקינה');
  const xml = await fetchText(url, { headers: { ...browserHeaders, accept: 'application/rss+xml, application/atom+xml, application/xml;q=0.9, */*;q=0.8' } }, FO(ctx));
  let feed;
  try { feed = parseFeed(xml); } catch { throw new TriggerError('הפיד לא נקרא (XML לא תקין)'); }
  if (!feed.items.length && !/<(rss|feed|rdf)/i.test(xml)) throw new TriggerError('הכתובת אינה פיד RSS');
  return newFeedItems(feed, st).map((it) => ({
    title: it.title, link: it.link, summary: it.summary, feed: feed.title, image: it.image,
  }));
}

export async function resolveYoutubeChannel(input, ctx) {
  const s = String(input || '').trim();
  let m = /(?:^|\/channel\/)(UC[\w-]{22})(?:[/?#]|$)/.exec(s);
  if (m) return m[1];
  let url = s;
  if (/^@[\w.-]+$/.test(s)) url = `https://www.youtube.com/${s}`;
  else if (!/^https?:\/\//i.test(s)) url = `https://www.youtube.com/@${s.replace(/^@/, '')}`;
  const html = await fetchText(url, { headers: { ...browserHeaders, cookie: 'CONSENT=YES+1; SOCS=CAI' } }, FO(ctx));
  m = /<link rel="canonical" href="https:\/\/www\.youtube\.com\/channel\/(UC[\w-]{22})"/.exec(html) ||
    /"externalId":"(UC[\w-]{22})"/.exec(html) ||
    /"channelId":"(UC[\w-]{22})"/.exec(html) ||
    /<meta itemprop="(?:channelId|identifier)" content="(UC[\w-]{22})"/.exec(html);
  if (!m) throw new TriggerError('לא נמצא מזהה ערוץ יוטיוב');
  return m[1];
}

async function youtube(p, st, ctx) {
  const input = String(p.channel || '').trim();
  if (!input) throw new TriggerError('חסר ערוץ');
  if (!st.channelId || st.channelInput !== input) {
    st.channelId = await resolveYoutubeChannel(input, ctx);
    st.channelInput = input;
  }
  const xml = await fetchText(`https://www.youtube.com/feeds/videos.xml?channel_id=${st.channelId}`, { headers: browserHeaders }, FO(ctx));
  const feed = parseFeed(xml);
  return newFeedItems(feed, st).map((it) => ({
    title: it.title, link: it.link, feed: feed.title, image: it.image, summary: it.summary,
  }));
}

// ---------- web pages ----------
export async function pageText(url, selector, ctx) {
  if (!/^https?:\/\//i.test(String(url || ''))) throw new TriggerError('כתובת לא תקינה');
  const html = await fetchText(url, { headers: browserHeaders }, FO(ctx));
  const $ = cheerio.load(html);
  $('script,style,noscript,template,svg').remove();
  let text;
  const sel = String(selector || '').trim();
  if (sel) {
    let els;
    try { els = $(sel); } catch { throw new TriggerError('CSS selector לא תקין'); }
    if (!els.length) throw new TriggerError('ה־selector לא נמצא בדף');
    text = els.map((_, e) => $(e).text()).get().join(' ');
  } else {
    text = $('body').length ? $('body').text() : $.root().text();
  }
  return text.replace(/\s+/g, ' ').trim();
}

async function site_changed(p, st, ctx) {
  const text = await pageText(p.url, p.selector, ctx);
  const h = sha256(text);
  const prev = st.hash;
  st.hash = h;
  if (!prev || prev === h) return [];
  return [{ url: p.url, text: trimText(text, 500) }];
}

async function price_drop(p, st, ctx) {
  const below = parsePrice(p.below);
  if (below == null) throw new TriggerError('סכום יעד לא תקין');
  const text = await pageText(p.url, p.selector, ctx);
  const price = parsePrice(text);
  if (price == null) throw new TriggerError('לא נמצא מחיר בטקסט');
  const side = price < below ? 'below' : 'above';
  const prev = st.side;
  st.side = side;
  st.price = price;
  if (side === 'below' && prev !== 'below') return [{ price: formatNum(price, 2), url: p.url }];
  return [];
}

// ---------- hebcal ----------
async function hebcal(p, st, ctx) {
  if (!ctx.hebcal) throw new TriggerError('Hebcal לא זמין כרגע');
  const cat = p.event === 'havdalah' ? 'havdalah' : 'candles';
  const minutes = parseFloat(p.minutes) || 0;
  const fired = Array.isArray(st.fired) ? st.fired : [];
  const out = [];
  for (const ev of ctx.hebcal.items) {
    if (ev.category !== cat || ev.ms == null) continue;
    const key = `${ev.date}T${il(ev.ms).time}`;
    if (fired.includes(key)) continue;
    if (!hebcalShouldFire(ctx.now, ev.ms, minutes, ctx.hebcal.intervals)) continue;
    fired.push(key);
    out.push(hebcalIngredients(ev, ctx.hebcal.items));
  }
  st.fired = fired.slice(-10);
  return out.slice(0, 1);
}

// ---------- epic ----------
export async function fetchEpicFree(nowMs, ctx) {
  const j = await fetchJson('https://store-site-backend-static-ipv4.ak.epicgames.com/freeGamesPromotions?locale=en-US&country=IL&allowCountries=IL', {}, FO(ctx));
  const els = j?.data?.Catalog?.searchStore?.elements || [];
  const games = [];
  for (const e of els) {
    const offers = (e.promotions?.promotionalOffers || []).flatMap((o) => o.promotionalOffers || []);
    const live = offers.find((o) => o.discountSetting?.discountPercentage === 0 &&
      Date.parse(o.startDate) <= nowMs && nowMs < Date.parse(o.endDate));
    if (!live) continue;
    const img = (e.keyImages || []).find((k) => k.type === 'OfferImageWide') ||
      (e.keyImages || []).find((k) => k.type === 'Thumbnail') || (e.keyImages || [])[0];
    const slug = (e.offerMappings || []).find((m) => m.pageSlug)?.pageSlug ||
      (e.catalogNs?.mappings || []).find((m) => m.pageSlug)?.pageSlug ||
      (e.productSlug && e.productSlug !== '[]' ? String(e.productSlug).replace(/\/home$/, '') : '') || e.urlSlug || '';
    games.push({ title: e.title, image: img?.url || '', end: Date.parse(live.endDate), slug });
  }
  return games;
}

async function epic_free(p, st, ctx) {
  const now = il(ctx.now);
  if (now.weekday !== (parseInt(p.day, 10) || 5)) return [];
  const week = isoWeek(now.date);
  if (st.lastWeek === week || !inDailyWindow(ctx.now, p.time || '19:00')) return [];
  const games = await fetchEpicFree(ctx.now, ctx);
  st.lastWeek = week;
  if (!games.length) return [];
  const g = games[0];
  const e = il(g.end);
  return [{
    title: games.map((x) => x.title).join(' · '),
    image: g.image,
    until: `${pad2(e.d)}/${pad2(e.m)} ${e.time}`,
    link: g.slug ? `https://store.epicgames.com/p/${g.slug}` : 'https://store.epicgames.com/free-games',
    count: String(games.length),
  }];
}

// ---------- fx ----------
export async function fetchRate(cur, ctx) {
  const c = cur === 'EUR' ? 'EUR' : 'USD';
  try {
    const j = await fetchJson(`https://api.frankfurter.app/latest?from=${c}&to=ILS`, {}, FO(ctx));
    if (typeof j?.rates?.ILS === 'number') return j.rates.ILS;
    throw new Error('no rate');
  } catch (e) {
    const j = await fetchJson(`https://open.er-api.com/v6/latest/${c}`, {}, FO(ctx));
    if (typeof j?.rates?.ILS === 'number') return j.rates.ILS;
    throw new TriggerError('שער המטבע לא זמין');
  }
}

async function fx(p, st, ctx) {
  const cur = p.currency === 'EUR' ? 'EUR' : 'USD';
  const target = parsePrice(p.value);
  if (target == null) throw new TriggerError('שער יעד לא תקין');
  const rate = await fetchRate(cur, ctx);
  const op = p.op === 'above' ? 'above' : 'below';
  const onTarget = op === 'above' ? rate > target : rate < target;
  const prev = st.onTarget;
  st.onTarget = onTarget;
  st.rate = rate;
  if (onTarget && prev !== true) return [{ rate: formatNum(rate, 3), currency: cur === 'EUR' ? 'אירו' : 'דולר' }];
  return [];
}

// ---------- github ----------
export async function fetchLatestRelease(repo, ctx) {
  const r = String(repo || '').trim().replace(/^https?:\/\/github\.com\//i, '').replace(/\/+$/, '').replace(/\.git$/, '');
  if (!/^[\w.-]+\/[\w.-]+$/.test(r)) throw new TriggerError('ריפו לא תקין (owner/repo)');
  const headers = { accept: 'application/vnd.github+json', 'user-agent': 'ifbbb-cloud', 'x-github-api-version': '2022-11-28' };
  if (process.env.GITHUB_TOKEN) headers.authorization = `Bearer ${process.env.GITHUB_TOKEN}`;
  try {
    const res = await fetchRetry(`https://api.github.com/repos/${r}/releases/latest`, { headers }, FO(ctx));
    const j = await res.json();
    return { repo: r, tag: j.tag_name, name: j.name || j.tag_name, link: j.html_url };
  } catch (e) {
    if (e instanceof HttpError && e.status === 404) return { repo: r, tag: null };
    throw e;
  }
}

async function github_release(p, st, ctx) {
  const rel = await fetchLatestRelease(p.repo, ctx);
  const prev = st.tag;
  st.tag = rel.tag;
  if (prev === undefined || !rel.tag || prev === rel.tag) return [];
  return [{ tag: rel.tag, name: rel.name || '', link: rel.link || '', repo: rel.repo }];
}

// ---------- cloud schedule ----------
async function cloud_schedule(p, st, ctx) {
  const now = il(ctx.now);
  if (p.freq === 'weekly') {
    const days = parseDays(p.days) || [1];
    if (!days.includes(now.weekday)) return [];
  }
  if (st.lastDate === now.date || !inDailyWindow(ctx.now, p.time || '08:00')) return [];
  st.lastDate = now.date;
  return [{ time: now.time, date: now.dmy }];
}

export const TRIGGERS = { weather, rss, youtube, site_changed, price_drop, hebcal, epic_free, fx, github_release, cloud_schedule };
