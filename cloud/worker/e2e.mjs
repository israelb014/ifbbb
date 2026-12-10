// End-to-end test against real ntfy topics.
// Usage: node cloud/worker/e2e.mjs [minutes=15] [--local-run]
// env: IFBBB_KEY, IFBBB_RULES_TOPIC, IFBBB_EVENTS_TOPIC, [NTFY_BASE], [CLOUD_DIR]
// 1) publishes the CURRENT rules set + one test cloud rule (cloud_schedule daily at now-1 min, ntfy_push + notify)
// 2) polls the events topic for the encrypted "fire" event and the plain push of that rule
//    (--local-run: runs the worker logic in-process instead of waiting for the GitHub cron)
// 3) publishes the rules set again WITHOUT the test rule
import { randomBytes } from 'node:crypto';
import { keyFromHex, decryptJson } from './crypto.mjs';
import { poll, publishEncrypted } from './ntfy.mjs';
import { runOnce, loadEnc, messageBody, DEFAULT_CLOUD_DIR } from './run.mjs';
import { fetchHebcal, isHoly } from './hebcal.mjs';
import { il, ilToMs, sleep, MIN } from './util.mjs';

const args = process.argv.slice(2);
const localRun = args.includes('--local-run');
const minutes = Number(args.find((a) => /^\d+(\.\d+)?$/.test(a)) || 15);
const key = keyFromHex(process.env.IFBBB_KEY);
const rulesTopic = process.env.IFBBB_RULES_TOPIC;
const eventsTopic = process.env.IFBBB_EVENTS_TOPIC;
const cloudDir = process.env.CLOUD_DIR || DEFAULT_CLOUD_DIR;
if (!rulesTopic || !eventsTopic) {
  console.error('IFBBB_RULES_TOPIC and IFBBB_EVENTS_TOPIC are required');
  process.exit(2);
}
const TITLE = 'ifbbb בדיקת ענן';

async function currentRulesSet() {
  let best = (await loadEnc(cloudDir, 'rules.enc', key)) || { v: 1, type: 'rules', ts: 0, rules: [], buttons: [] };
  for (const ev of await poll(rulesTopic, 'all')) {
    const body = await messageBody(ev);
    if (!body.startsWith('E1.')) continue;
    try {
      const o = decryptJson(key, body);
      if (o?.type === 'rules' && Array.isArray(o.rules) && Number(o.ts) > Number(best.ts || 0)) best = o;
    } catch { /* not ours */ }
  }
  return best;
}

const localWorker = async (label) => {
  console.log(`-- local worker run (${label})`);
  await runOnce({ log: (...a) => console.log('   ', ...a) });
};

async function main() {
  const startSec = Math.floor(Date.now() / 1000) - 5;
  try {
    const items = await fetchHebcal(Date.now());
    if (isHoly(Date.now(), items)) console.warn('WARNING: it is Shabbat/Yom Tov now — the worker will not fire anything until havdalah.');
  } catch { /* ignore */ }

  const cur = await currentRulesSet();
  const keep = (cur.rules || []).filter((r) => !String(r.id).startsWith('e2e-test-'));
  console.log(`current rules set: ts=${cur.ts} from=${cur.from || '-'} rules=${keep.length} buttons=${(cur.buttons || []).length}`);

  const now = Date.now();
  const p = il(now - MIN);
  const ruleId = 'e2e-test-' + randomBytes(4).toString('hex');
  const testRule = {
    id: ruleId, name: 'בדיקת ענן (e2e)', enabled: true,
    trigger: { type: 'cloud_schedule', params: { freq: 'daily', days: '1', time: p.time } },
    conditions: { hoursFrom: null, hoursTo: null, weekdays: null, wifiSsid: null, batteryAbove: null, cooldownMin: null },
    actions: [
      { type: 'ntfy_push', params: { title: TITLE, text: 'הענן עובד · {{time}} · {{date}}', image: '', link: '' } },
      { type: 'notify', params: { title: TITLE, text: 'אירוע fire מהענן התקבל בטלפון · {{time}}', sound: 'true' } },
    ],
    createdAt: now, updatedAt: now, lastRunAt: null, runCount: 0,
  };
  const base = { v: 1, type: 'rules', from: cur.from || 'android', buttons: cur.buttons || [] };
  await publishEncrypted(rulesTopic, key, { ...base, ts: Date.now(), rules: [...keep, testRule] });
  console.log(`published rules set with test rule ${ruleId} (cloud_schedule daily ${p.time} Israel)`);

  let fire = null, push = null;
  const deadline = Date.now() + minutes * MIN;
  while (Date.now() < deadline && !(fire && push)) {
    if (localRun) {
      await sleep(4000); // ntfy.sh writes its message cache in batches
      await localWorker('with test rule');
      await sleep(4000);
    }
    for (const ev of await poll(eventsTopic, String(startSec))) {
      const body = await messageBody(ev);
      if (body.startsWith('E1.')) {
        try {
          const o = decryptJson(key, body);
          if (o.type === 'fire' && o.ruleId === ruleId) fire = o;
        } catch { /* */ }
      } else if (ev.title === TITLE) {
        push = ev;
      }
    }
    if (fire && push) break;
    if (localRun) continue;
    process.stdout.write(`waiting… fire=${!!fire} push=${!!push} (${Math.round((deadline - Date.now()) / 1000)}s left)\n`);
    await sleep(20_000);
  }
  console.log(fire ? `FOUND fire event: ${JSON.stringify(fire)}` : 'MISSING fire event');
  console.log(push ? `FOUND plain push: title="${push.title}" message="${push.message}" tags=${JSON.stringify(push.tags)}` : 'MISSING plain push');

  await publishEncrypted(rulesTopic, key, { ...base, ts: Date.now() + 1, rules: keep });
  console.log('published rules set without the test rule');
  if (localRun) {
    let gone = false;
    for (let i = 0; i < 5 && !gone; i++) {
      await sleep(4000);
      await localWorker('after removal');
      const after = await loadEnc(cloudDir, 'rules.enc', key);
      gone = !(after?.rules || []).some((r) => r.id === ruleId);
    }
    console.log(gone ? 'rules.enc no longer contains the test rule' : 'ERROR: test rule still in rules.enc');
    if (!gone) process.exit(1);
  }
  const success = !!(fire && push);
  console.log(success ? 'E2E OK' : 'E2E FAILED');
  process.exit(success ? 0 : 1);
}

main().catch((e) => {
  console.error('FATAL:', e.message);
  process.exit(1);
});
