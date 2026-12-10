// Self test: node cloud/worker/selftest.mjs [--unit] [--live]
// (a) unit checks (crypto, fill, conditions, prices, windows, hebcal logic) — offline
// (b) live smoke against the real APIs for each trigger type (fetch + parse, nothing is published)
import { keyFromHex, encryptString, decryptString, encryptJson, decryptJson } from './crypto.mjs';
import { fill, checkConditions, parsePrice, ilToMs, il, inDailyWindow, isoWeek, MIN } from './util.mjs';
import { normalize, holyIntervals, isHoly, fallbackShabbat, hebcalShouldFire, hebcalIngredients, fetchHebcal } from './hebcal.mjs';
import { parseFeed } from './feeds.mjs';
import {
  TRIGGERS, fetchTomorrowWeather, parsePlace, wmoHebrew, resolveYoutubeChannel, pageText,
  fetchEpicFree, fetchRate, fetchLatestRelease,
} from './triggers.mjs';
import { triggerLabel, actionLabel, errorText } from './run.mjs';

const args = process.argv.slice(2);
const doUnit = !args.includes('--live') || args.includes('--unit');
const doLive = !args.includes('--unit') || args.includes('--live');
let pass = 0, fail = 0;
const ok = (cond, name, extra = '') => {
  if (cond) pass++;
  else fail++;
  console.log(`${cond ? 'PASS' : 'FAIL'}  ${name}${extra ? '  ' + extra : ''}`);
};
const eq = (a, b, name) => ok(JSON.stringify(a) === JSON.stringify(b), name, JSON.stringify(a) === JSON.stringify(b) ? '' : `got ${JSON.stringify(a)} want ${JSON.stringify(b)}`);
const T = (date, time) => ilToMs(date, time);

if (doUnit) {
  console.log('== unit ==');
  // crypto
  const k = Buffer.from([...Array(32).keys()]);
  const iv = Buffer.from([...Array(12).keys()]);
  // vector cross-checked with Python `cryptography` AESGCM
  const VEC = 'E1.AAECAwQFBgcICQoLPCC-fqmJrTm3Y0AiZnWv-FRLpUl0MFQNJqK2brk3TPgHTfg0';
  eq(encryptString(k, '{"hello":"שלום"}', iv), VEC, 'crypto vector encrypt');
  eq(decryptString(k, VEC), '{"hello":"שלום"}', 'crypto vector decrypt');
  const rk = keyFromHex('ab'.repeat(32));
  const obj = { a: 1, t: 'עברית ✓', n: [1, 2] };
  eq(decryptJson(rk, encryptJson(rk, obj)), obj, 'crypto round trip');
  let threw = false;
  try { decryptJson(k, encryptJson(rk, obj)); } catch { threw = true; }
  ok(threw, 'crypto wrong key rejected');
  ok(!/[+/=]/.test(encryptJson(rk, obj)), 'crypto base64url no pad');

  // fill
  eq(fill('גשם {{rain_chance}}% · {{ min }}°–{{max}}° {{nope}}!', { rain_chance: '70', min: '9', max: '15' }), 'גשם 70% · 9°–15° !', 'fill ingredients');

  // conditions
  const thu12 = T('2026-12-10', '12:00');
  eq(checkConditions({}, thu12, null), null, 'cond empty');
  eq(checkConditions({ hoursFrom: '08:00', hoursTo: '22:00' }, thu12, null), null, 'cond hours inside');
  eq(checkConditions({ hoursFrom: '22:00', hoursTo: '06:00' }, thu12, null), 'hours', 'cond overnight outside');
  eq(checkConditions({ hoursFrom: '22:00', hoursTo: '06:00' }, T('2026-12-10', '23:30'), null), null, 'cond overnight 23:30');
  eq(checkConditions({ hoursFrom: '22:00', hoursTo: '06:00' }, T('2026-12-10', '05:59'), null), null, 'cond overnight 05:59');
  eq(checkConditions({ weekdays: [5] }, thu12, null), null, 'cond weekday Thursday=5');
  eq(checkConditions({ weekdays: '1,2' }, thu12, null), 'weekdays', 'cond weekday string');
  eq(checkConditions({ cooldownMin: '30' }, thu12, thu12 - 10 * MIN), 'cooldown', 'cond cooldown active');
  eq(checkConditions({ cooldownMin: '30' }, thu12, thu12 - 31 * MIN), null, 'cond cooldown over');

  // time helpers
  eq(il(T('2026-07-01', '20:00')).time, '20:00', 'ilToMs summer (IDT)');
  eq(il(T('2026-12-10', '20:00')).time, '20:00', 'ilToMs winter (IST)');
  eq(il(T('2026-12-12', '10:00')).weekday, 7, 'weekday Saturday=7');
  eq(isoWeek('2026-12-10'), '2026-W50', 'iso week');
  ok(inDailyWindow(T('2026-12-10', '20:00'), '20:00'), 'window at target');
  ok(inDailyWindow(T('2026-12-10', '20:59'), '20:00'), 'window +59');
  ok(!inDailyWindow(T('2026-12-10', '21:00'), '20:00'), 'window +60 closed');
  ok(!inDailyWindow(T('2026-12-10', '19:59'), '20:00'), 'window before');

  // prices
  const prices = [['₪1,299.90', 1299.9], ['1.299,90 €', 1299.9], ['1 299,50 ₪', 1299.5], ['מחיר: 89 ₪', 89], ['12,5', 12.5],
    ['$1,299', 1299], ['3.5', 3.5], ['£51.77', 51.77], ['89 2 items', 89], ['אין', null], ['1.234.567', 1234567]];
  for (const [s, v] of prices) eq(parsePrice(s), v, `price "${s}"`);

  // hebcal logic (real Ramla data for Chanukah Shabbat 2026-12-11/12)
  const items = normalize([
    { title: 'Candle lighting: 16:16', date: '2026-12-11T16:16:00+02:00', category: 'candles', hebrew: 'הדלקת נרות' },
    { title: 'Parashat Miketz', date: '2026-12-12', category: 'parashat', hebrew: 'פרשת מקץ' },
    { title: 'Chanukah: 8th Day', date: '2026-12-12', category: 'holiday', hebrew: 'חנוכה: יום ח׳' },
    { title: 'Havdalah: 17:17', date: '2026-12-12T17:17:00+02:00', category: 'havdalah', hebrew: 'הבדלה' },
    { title: 'Erev Pesach', date: '2027-04-21', category: 'holiday', hebrew: 'ערב פסח' },
    { title: 'Candle lighting', date: '2027-04-21T18:53:00+03:00', category: 'candles', hebrew: 'הדלקת נרות' },
    { title: 'Pesach I', date: '2027-04-22', category: 'holiday', hebrew: 'פסח א׳', yomtov: true },
    { title: 'Havdalah', date: '2027-04-22T19:52:00+03:00', category: 'havdalah', hebrew: 'הבדלה' },
  ]);
  const iv2 = holyIntervals(items);
  eq(iv2.length, 2, 'hebcal intervals');
  ok(!isHoly(T('2026-12-11', '16:15'), items), 'guard: Fri 16:15 not Shabbat');
  ok(isHoly(T('2026-12-11', '16:16'), items), 'guard: Fri 16:16 Shabbat');
  ok(isHoly(T('2026-12-12', '17:16'), items), 'guard: Sat 17:16 Shabbat');
  ok(!isHoly(T('2026-12-12', '17:17'), items), 'guard: Sat 17:17 after havdalah');
  ok(isHoly(T('2027-04-22', '12:00'), items), 'guard: Yom Tov (Pesach)');
  ok(!isHoly(T('2027-04-22', '19:53'), items), 'guard: after Yom Tov');
  ok(fallbackShabbat(T('2026-12-11', '15:00')) && !fallbackShabbat(T('2026-12-11', '14:59')), 'fallback Fri 15:00');
  ok(fallbackShabbat(T('2026-12-12', '19:59')) && !fallbackShabbat(T('2026-12-12', '20:00')), 'fallback Sat 20:00');
  const C = Date.parse('2026-12-11T16:16:00+02:00'), H = Date.parse('2026-12-12T17:17:00+02:00');
  ok(!hebcalShouldFire(T('2026-12-11', '15:10'), C, 60, iv2), 'candles-60 at 15:10 no');
  ok(hebcalShouldFire(T('2026-12-11', '15:16'), C, 60, iv2), 'candles-60 at 15:16 yes');
  ok(hebcalShouldFire(T('2026-12-11', '16:10'), C, 60, iv2), 'candles-60 at 16:10 yes (late run)');
  ok(!hebcalShouldFire(T('2026-12-11', '16:17'), C, 60, iv2), 'candles-60 at 16:17 no (window over)');
  ok(hebcalShouldFire(T('2026-12-11', '16:20'), C, 0, iv2), 'candles-0 at 16:20 yes (≤10 min late)');
  ok(!hebcalShouldFire(T('2026-12-11', '16:30'), C, 0, iv2), 'candles-0 at 16:30 no (>10 min past)');
  ok(hebcalShouldFire(T('2026-12-12', '17:20'), H, 0, iv2), 'havdalah-0 at 17:20 yes');
  ok(hebcalShouldFire(T('2026-12-12', '17:45'), H, 0, iv2), 'havdalah-0 at 17:45 yes (Shabbat exception, 90 min)');
  ok(!hebcalShouldFire(T('2026-12-12', '18:50'), H, 0, iv2), 'havdalah-0 at 18:50 no');
  ok(hebcalShouldFire(T('2026-12-12', '17:25'), H, 30, iv2), 'havdalah-30 (target in Shabbat) fires after havdalah');
  const ingC = hebcalIngredients(items.find((i) => i.category === 'candles'), items);
  eq(ingC, { time: '16:16', title: 'הדלקת נרות 16:16', parasha: 'פרשת מקץ', holiday: 'חנוכה: יום ח׳' }, 'hebcal ingredients candles');
  const ingP = hebcalIngredients(items.filter((i) => i.category === 'candles')[1], items);
  eq([ingP.time, ingP.holiday, ingP.parasha], ['18:53', 'פסח א׳', ''], 'hebcal ingredients Yom Tov');

  // hebcal trigger once-per-event
  {
    const st = {};
    const ctx = { now: T('2026-12-11', '15:20'), hebcal: { items, intervals: iv2 } };
    const a = await TRIGGERS.hebcal({ event: 'candles', minutes: '60' }, st, ctx);
    const b = await TRIGGERS.hebcal({ event: 'candles', minutes: '60' }, st, { ...ctx, now: ctx.now + 5 * MIN });
    eq([a.length, b.length], [1, 0], 'hebcal trigger fires once per event');
  }
  // cloud_schedule
  {
    const st = {};
    const p = { freq: 'weekly', days: '5', time: '08:00' };
    const r1 = await TRIGGERS.cloud_schedule(p, st, { now: T('2026-12-10', '07:59') });
    const r2 = await TRIGGERS.cloud_schedule(p, st, { now: T('2026-12-10', '08:07') });
    const r3 = await TRIGGERS.cloud_schedule(p, st, { now: T('2026-12-10', '08:12') });
    const r4 = await TRIGGERS.cloud_schedule(p, {}, { now: T('2026-12-11', '08:07') });
    eq([r1.length, r2.length, r3.length, r4.length], [0, 1, 0, 0], 'cloud_schedule weekly once per day');
    eq(r2[0], { time: '08:07', date: '10/12/2026' }, 'cloud_schedule ingredients');
  }
  // feeds parsing
  {
    const rssXml = `<?xml version="1.0"?><rss xmlns:media="http://search.yahoo.com/mrss/"><channel><title>פיד</title>
      <item><title>שני</title><link>https://x/2</link><guid>2</guid><description><![CDATA[<p>שלום <b>עולם</b></p><img src="https://x/i2.jpg">]]></description></item>
      <item><title>ראשון</title><link>https://x/1</link><guid>1</guid><media:thumbnail url="https://x/t1.jpg"/></item></channel></rss>`;
    const f = parseFeed(rssXml);
    eq([f.title, f.items.length, f.items[0].summary, f.items[0].image, f.items[1].image], ['פיד', 2, 'שלום עולם', 'https://x/i2.jpg', 'https://x/t1.jpg'], 'rss parse');
    const atom = `<feed xmlns="http://www.w3.org/2005/Atom"><title>A</title><entry><id>e1</id><title>T1</title><link rel="alternate" href="https://a/1"/><summary>S</summary><updated>2026-01-01T00:00:00Z</updated></entry></feed>`;
    const fa = parseFeed(atom);
    eq([fa.title, fa.items[0].link, fa.items[0].id], ['A', 'https://a/1', 'e1'], 'atom parse');
  }
  // labels
  eq([triggerLabel('weather'), actionLabel('ntfy_push')], ['מזג אוויר', 'שלח פוש למכשירים שלי'], 'catalog labels');
  eq(wmoHebrew(61), 'גשם קל', 'wmo hebrew');
  ok(errorText(new Error('timeout')).includes('תם הזמן'), 'error text');
}

if (doLive) {
  console.log('\n== live smoke (DRY_RUN: nothing published) ==');
  const now = Date.now();
  const ctx = { now };
  const live = async (name, fn) => {
    try {
      const v = await fn();
      ok(true, `live ${name}`, typeof v === 'string' ? v : JSON.stringify(v));
    } catch (e) {
      ok(false, `live ${name}`, `${e.message} | ${errorText(e)}`);
    }
  };
  await live('weather (Open-Meteo, Ramla tomorrow)', async () => {
    const w = await fetchTomorrowWeather(parsePlace('31.92624,34.8635,0,רמלה'), now, ctx);
    return { ...w, description: wmoHebrew(w.code) };
  });
  const feedState = async (fn, p) => {
    const st = {};
    await fn(p, st, ctx); // first run: records only
    const first = st.seen.length;
    st.seen = st.seen.slice(2); // pretend the 2 newest were never seen
    const fired = await fn(p, st, ctx);
    if (fired.length < 1) throw new Error('expected new items after forgetting 2');
    return { items: first, fired: fired.length, sample: fired[fired.length - 1] };
  };
  await live('rss (ynet)', () => feedState(TRIGGERS.rss, { url: 'https://www.ynet.co.il/Integration/StoryRss2.xml' }));
  await live('rss atom (github releases.atom)', () => feedState(TRIGGERS.rss, { url: 'https://github.com/nodejs/node/releases.atom' }));
  await live('youtube resolve @GoogleDevelopers', () => resolveYoutubeChannel('https://www.youtube.com/@GoogleDevelopers', ctx));
  await live('youtube resolve bare UC id', () => resolveYoutubeChannel('UC_x5XG1OV2P6uZZ5FSM9Ttw', ctx));
  await live('youtube feed', () => feedState(TRIGGERS.youtube, { channel: 'https://www.youtube.com/@GoogleDevelopers' }));
  await live('site_changed (example.com p)', async () => {
    const st = {};
    const a = await TRIGGERS.site_changed({ url: 'https://example.com/', selector: 'p' }, st, ctx);
    st.hash = 'x';
    const b = await TRIGGERS.site_changed({ url: 'https://example.com/', selector: 'p' }, st, ctx);
    return { firstRunFires: a.length, changedFires: b.length, text: b[0]?.text };
  });
  await live('site_changed whole body', async () => (await pageText('https://example.com/', '', ctx)).slice(0, 80));
  await live('price_drop (books.toscrape .price_color)', async () => {
    const p = { url: 'https://books.toscrape.com/catalogue/a-light-in-the-attic_1000/index.html', selector: '.product_main .price_color', below: '100' };
    const st = {};
    const a = await TRIGGERS.price_drop(p, st, ctx);
    const b = await TRIGGERS.price_drop(p, st, ctx);
    return { price: st.price, firstRun: a, secondRunFires: b.length };
  });
  await live('hebcal (Ramla)', async () => {
    const items = await fetchHebcal(now);
    const iv = holyIntervals(items);
    const next = items.filter((i) => (i.category === 'candles' || i.category === 'havdalah') && i.ms > now)
      .map((i) => ({ cat: i.category, at: `${il(i.ms).date} ${il(i.ms).time}`, ...hebcalIngredients(i, items) }));
    return { holyNow: isHoly(now, items), intervals: iv.length, upcoming: next.slice(0, 2) };
  });
  await live('epic_free', async () => {
    const g = await fetchEpicFree(now, ctx);
    return g.map((x) => ({ title: x.title, until: `${il(x.end).date} ${il(x.end).time}`, link: `https://store.epicgames.com/p/${x.slug}`, image: x.image.slice(0, 60) }));
  });
  await live('epic_free trigger (forced day/time)', async () => {
    const p = il(now);
    const r = await TRIGGERS.epic_free({ day: String(p.weekday), time: p.time }, {}, ctx);
    return r[0] || 'no games';
  });
  await live('fx USD', async () => fetchRate('USD', ctx));
  await live('fx EUR', async () => fetchRate('EUR', ctx));
  await live('fx trigger first run', async () => {
    const st = {};
    const a = await TRIGGERS.fx({ currency: 'USD', op: 'above', value: '1' }, st, ctx);
    const b = await TRIGGERS.fx({ currency: 'USD', op: 'above', value: '1' }, st, ctx);
    return { firstRunFires: a, secondRunFires: b.length };
  });
  await live('github_release nodejs/node', () => fetchLatestRelease('nodejs/node', ctx));
  await live('github_release israelb014/ifbbb', () => fetchLatestRelease('israelb014/ifbbb', ctx));
  await live('cloud_schedule (now)', async () => TRIGGERS.cloud_schedule({ freq: 'daily', time: il(now).time }, {}, ctx));
}

console.log(`\n${pass} passed, ${fail} failed`);
process.exit(fail ? 1 : 0);
