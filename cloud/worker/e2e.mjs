// End-to-end test (Security v2) against real ntfy topics. This script plays the DEVICE.
// Usage: node cloud/worker/e2e.mjs <minutes=15> [--local-run] [--device-keys <file>]
// env: IFBBB_RULES_TOPIC, IFBBB_EVENTS_TOPIC, [NTFY_BASE], [CLOUD_KEYS_PATH | CLOUD_SIGN_PUB + CLOUD_ENC_PUB],
//      [E2E_RAW_BASE] (default https://raw.githubusercontent.com/israelb014/ifbbb/main/cloud)
//      --local-run also: CLOUD_SIGN_PRIV, CLOUD_ENC_PRIV, [CLOUD_DIR] (default: a temp dir inside cloud/, removed afterwards)
// Flow:
//  1) device keypair: --device-keys file if it exists, else generated (and saved there, mode 600)
//  2) publishes `register` (S2) + a rules set (E2, signed by the device) with one test rule
//     (cloud_schedule daily at now-1 min → fires in the same cloud run that adopts it)
//  3) waits for the cloud-signed `fire` event and verifies it with the receiver gate (cloud signature, fresh, unseen);
//     checks that a replay of the same message and forged copies are rejected by the gate
//  4) pairing reset: generates device B (saved as <device-keys file>.b.json, mode 600) and device C (ephemeral),
//     publishes `register` for C and then B, prints `>>> dispatch reset-pairing fingerprint=<B fingerprint>` and polls
//     device.pub (cache-busted, up to 10 min) until it shows B's kid; verifies it never showed C's kid
//  5) publishes the rules set without the test rule + `unregister` (E2 sealed to cloud, signed by device B)
//     → the cloud deletes device.pub and webs.json (so the real phone's registration is the first one again)
// Without --local-run it only publishes and waits: dispatch one cloud run after step 2, the reset-pairing workflow
// (with the printed fingerprint) at step 4 and another cloud run after step 5. --local-run does all of it in-process.
import { existsSync, readFileSync, writeFileSync, chmodSync, mkdtempSync, rmSync } from 'node:fs';
import path from 'node:path';
import { fileURLToPath } from 'node:url';
import { seal, open, parse, sign, selfSigned, genEd25519, genX25519, kidOf, b64u, fingerprintOf } from './crypto2.mjs';
import { acceptEvent } from './gate.mjs';
import { poll, publishRaw } from './ntfy.mjs';
import { runOnce, messageBody } from './run.mjs';
import { resetPairing } from './reset-pairing.mjs';
import { expectedCloudPubs, loadCloudKeys, loadWorld } from './store.mjs';
import { fetchHebcal, isHoly } from './hebcal.mjs';
import { il, sleep, MIN, uuid, fetchRetry } from './util.mjs';

const HERE = path.dirname(fileURLToPath(import.meta.url));
const args = process.argv.slice(2);
const localRun = args.includes('--local-run');
const dkIdx = args.indexOf('--device-keys');
const deviceKeysFile = dkIdx >= 0 ? args[dkIdx + 1] : null;
const minutes = Number(args.find((a, i) => /^\d+(\.\d+)?$/.test(a) && args[i - 1] !== '--device-keys') || 15);
const rulesTopic = process.env.IFBBB_RULES_TOPIC;
const eventsTopic = process.env.IFBBB_EVENTS_TOPIC;
const RAW = (process.env.E2E_RAW_BASE || 'https://raw.githubusercontent.com/israelb014/ifbbb/main/cloud').replace(/\/+$/, '');
if (!rulesTopic || !eventsTopic) {
  console.error('IFBBB_RULES_TOPIC and IFBBB_EVENTS_TOPIC are required');
  process.exit(2);
}
const TITLE = 'ifbbb בדיקת ענן';
const cloudPub = expectedCloudPubs(process.env);
const cloudKid = kidOf(cloudPub.sign);

function deviceKeys(file = deviceKeysFile, label = 'device') {
  if (file && existsSync(file)) {
    const j = JSON.parse(readFileSync(file, 'utf8'));
    console.log(`${label} keys loaded from ${file}`);
    return j;
  }
  const k = { sign: genEd25519(), enc: genX25519(), createdAt: new Date().toISOString(), note: `ifbbb e2e test ${label}` };
  if (file) {
    writeFileSync(file, JSON.stringify(k, null, 1) + '\n', { mode: 0o600 });
    chmodSync(file, 0o600);
    console.log(`${label} keys generated and saved to ${file} (mode 600)`);
  } else {
    console.log(`${label} keys generated (ephemeral)`);
  }
  return k;
}

let cloudDir = null, tmpDir = null, cloudKeys = null;
const localWorker = async (label) => {
  console.log(`-- local cloud run (${label})`);
  await runOnce({ cloudDir, keys: cloudKeys, rulesTopic, eventsTopic, log: (...a) => console.log('   ', ...a) });
};

/** device.pub as the cloud publishes it: local dir or raw.githubusercontent (cache-busted). null = absent. */
async function readDevicePub() {
  if (localRun) {
    const f = path.join(cloudDir, 'device.pub');
    return existsSync(f) ? JSON.parse(readFileSync(f, 'utf8')) : null;
  }
  try {
    const res = await fetchRetry(`${RAW}/device.pub?cb=${Date.now()}`, { headers: { 'cache-control': 'no-cache' } }, { timeoutMs: 15_000, retries: 1 });
    return JSON.parse(await res.text());
  } catch (e) {
    if (e.status === 404) return null;
    return undefined; // unknown
  }
}
async function readRulesEnc() {
  try {
    if (localRun) {
      const f = path.join(cloudDir, 'rules.enc');
      return existsSync(f) ? readFileSync(f, 'utf8').trim() : null;
    }
    return (await (await fetchRetry(`${RAW}/rules.enc?cb=${Date.now()}`, {}, { timeoutMs: 15_000, retries: 1 })).text()).trim();
  } catch { return null; }
}

async function main() {
  const startSec = Math.floor(Date.now() / 1000) - 5;
  try {
    const items = await fetchHebcal(Date.now());
    if (isHoly(Date.now(), items)) console.warn('WARNING: it is Shabbat/Yom Tov now — the cloud will not fire anything until havdalah.');
  } catch { /* ignore */ }
  if (localRun) {
    cloudKeys = loadCloudKeys(process.env);
    if (process.env.CLOUD_DIR) cloudDir = path.resolve(process.env.CLOUD_DIR);
    else cloudDir = tmpDir = mkdtempSync(path.resolve(HERE, '../.tmp-e2e-'));
    console.log(`local run, cloud dir ${cloudDir}`);
  }
  const dev = deviceKeys();
  const devKid = kidOf(dev.sign.pub);
  console.log(`test device kid ${devKid}, cloud sign kid ${cloudKid}`);
  const result = {
    registered: false, rulesAccepted: false, fireVerified: false, pushReceived: false, replayRejected: false, forgedRejected: false,
    resetAccepted: false, foreignRejected: false, unregistered: false,
  };

  const existing = await readDevicePub();
  if (existing && existing.kid !== devKid) {
    console.error(`FAIL: the cloud already has another device registered (kid ${existing.kid}). e2e needs a cloud without a device.`);
    process.exit(1);
  }
  if (!localRun && !existing) {
    const ex = await fetchRetry(`${RAW}/expected-device.json?cb=${Date.now()}`, { headers: { 'cache-control': 'no-cache' } }, { timeoutMs: 15_000, retries: 1 }).catch(() => null);
    if (ex) {
      console.error('FAIL: the cloud is waiting for a pinned device (cloud/expected-device.json exists) — TOFU registration of the test device would be rejected.');
      process.exit(1);
    }
  }

  // 2) register + rules
  await publishRaw(rulesTopic, selfSigned({ type: 'register', id: uuid(), ts: Date.now(), sign: dev.sign.pub, enc: dev.enc.pub }, dev.sign));
  const now = Date.now();
  const ruleId = 'e2e-test-' + uuid().slice(0, 8);
  const testRule = {
    id: ruleId, name: 'בדיקת ענן (e2e)', enabled: true,
    trigger: { type: 'cloud_schedule', params: { freq: 'daily', days: '1', time: il(now - MIN).time } },
    conditions: { hoursFrom: null, hoursTo: null, weekdays: null, wifiSsid: null, batteryAbove: null, cooldownMin: null },
    actions: [
      { type: 'ntfy_push', params: { title: TITLE, text: 'הענן עובד · {{time}} · {{date}}', image: '', link: '' } },
      { type: 'notify', params: { title: TITLE, text: 'אירוע fire מהענן התקבל בטלפון · {{time}}', sound: 'true' } },
    ],
    createdAt: now, updatedAt: now, lastRunAt: null, runCount: 0,
  };
  const rulesSet = (rules, ts, d = dev) => seal({ v: 2, type: 'rules', id: uuid(), ts, from: 'android', rules, buttons: [] }, d.sign, [cloudPub.enc, d.enc.pub]);
  await publishRaw(rulesTopic, rulesSet([testRule], now));
  console.log(`published register + rules set with test rule ${ruleId} (cloud_schedule daily ${il(now - MIN).time} Israel)`);
  if (!localRun) console.log('>>> dispatch cloud run #1 now (register + adopt rules + fire)');

  // 3) wait for the fire
  const seen = new Set();
  let fireWire = null, fireObj = null;
  const deadline = Date.now() + minutes * MIN;
  while (Date.now() < deadline && !(fireWire && result.pushReceived)) {
    if (localRun) {
      await sleep(4000); // ntfy.sh writes its message cache in batches
      await localWorker('register + rules');
      await sleep(4000);
    }
    for (const ev of await poll(eventsTopic, String(startSec))) {
      const body = await messageBody(ev);
      if (body.startsWith('E2.') && !fireWire) {
        const r = acceptEvent(body, { cloudSignPub: cloudPub.sign, me: dev.enc, seen, now: Date.now() });
        if (r.ok && r.obj.type === 'fire' && r.obj.ruleId === ruleId) { fireWire = body; fireObj = r.obj; }
      } else if (ev.title === TITLE) {
        result.pushReceived = true;
      }
    }
    if (!result.registered) result.registered = (await readDevicePub())?.kid === devKid;
    if (!result.rulesAccepted) {
      const w = await readRulesEnc();
      const r = w && open(w, { [cloudKid]: cloudPub.sign }, dev.enc);
      result.rulesAccepted = !!(r?.ok && r.obj.rules?.some((x) => x.id === ruleId));
    }
    if (fireWire && result.pushReceived) break;
    if (!localRun) {
      process.stdout.write(`waiting… registered=${result.registered} rules=${result.rulesAccepted} fire=${!!fireWire} push=${result.pushReceived} (${Math.round((deadline - Date.now()) / 1000)}s left)\n`);
      await sleep(20_000);
    }
  }
  if (fireWire) {
    result.fireVerified = true;
    result.registered = true; // a verified fire sealed to this device implies both
    result.rulesAccepted = true;
    console.log(`FOUND fire event (cloud-signed, fresh, unseen): ${JSON.stringify(fireObj)}`);
    const replay = acceptEvent(fireWire, { cloudSignPub: cloudPub.sign, me: dev.enc, seen, now: Date.now() });
    result.replayRejected = !replay.ok && replay.reason === 'replay';
    console.log(`replay of the same message → ${replay.ok ? 'ACCEPTED (bad)' : replay.reason}`);
    // forged copies: attacker-signed (own kid), attacker-signed claiming the cloud kid, tampered ciphertext
    const att = genEd25519();
    const copy = { ...fireObj, id: uuid(), ts: Date.now() };
    const forged1 = seal(copy, att, [dev.enc.pub]);
    const p = parse(forged1);
    const head = 'E2.' + b64u(Buffer.from(JSON.stringify({ ...p.body, kid: cloudKid }), 'utf8'));
    const forged2 = head + '.' + sign(att.priv, att.pub, Buffer.from(head, 'ascii'));
    const pf = parse(fireWire);
    const tb = { ...pf.body, ct: (pf.body.ct[0] === 'A' ? 'B' : 'A') + pf.body.ct.slice(1) };
    const forged3 = 'E2.' + b64u(Buffer.from(JSON.stringify(tb), 'utf8')) + '.' + pf.sig;
    const rs = [forged1, forged2, forged3].map((w) => acceptEvent(w, { cloudSignPub: cloudPub.sign, me: dev.enc, seen: new Set(), now: Date.now() }));
    result.forgedRejected = rs.every((r) => !r.ok);
    console.log(`forged copies → ${rs.map((r) => (r.ok ? 'ACCEPTED (bad)' : r.reason)).join(', ')}`);
  } else {
    console.log('MISSING fire event');
  }
  console.log(result.pushReceived ? 'FOUND plain push' : 'MISSING plain push');

  // 4) pairing reset: pin device B by fingerprint; device C (published first) must be rejected
  const devB = deviceKeys(deviceKeysFile ? deviceKeysFile + '.b.json' : null, 'device B');
  const devC = deviceKeys(null, 'device C');
  const kidB = kidOf(devB.sign.pub), kidC = kidOf(devC.sign.pub), fpB = fingerprintOf(devB.sign.pub);
  console.log(`device B kid ${kidB}, device C kid ${kidC}`);
  await publishRaw(rulesTopic, selfSigned({ type: 'register', id: uuid(), ts: Date.now(), sign: devC.sign.pub, enc: devC.enc.pub }, devC.sign));
  await sleep(1500);
  await publishRaw(rulesTopic, selfSigned({ type: 'register', id: uuid(), ts: Date.now(), sign: devB.sign.pub, enc: devB.enc.pub }, devB.sign));
  console.log('published register for device C, then device B');
  let sawC = false;
  if (localRun) {
    console.log(`-- local reset-pairing (fingerprint ${fpB})`);
    await resetPairing({ fingerprint: fpB, cloudDir, keys: cloudKeys, log: (...a) => console.log('   ', ...a) });
    for (let i = 0; i < 5 && !result.resetAccepted; i++) {
      await sleep(4000);
      await localWorker('after reset-pairing');
      const dp = await readDevicePub();
      if (dp?.kid === kidC) sawC = true;
      result.resetAccepted = dp?.kid === kidB;
    }
  } else {
    console.log(`>>> dispatch reset-pairing fingerprint=${fpB}`);
    const d = Date.now() + 10 * MIN; // raw.githubusercontent caches up to ~5 min
    while (Date.now() < d && !result.resetAccepted) {
      await sleep(20_000);
      const dp = await readDevicePub();
      if (dp?.kid === kidC) sawC = true;
      result.resetAccepted = dp?.kid === kidB;
      process.stdout.write(`waiting for device.pub to show device B… (${dp === undefined ? 'unknown' : dp ? `kid ${dp.kid}` : 'absent'}, ${Math.round((d - Date.now()) / 1000)}s left)\n`);
    }
  }
  result.foreignRejected = result.resetAccepted && !sawC;
  console.log(result.resetAccepted ? `device.pub shows device B (${kidB})` : 'device.pub never showed device B');
  if (sawC) console.log(`device.pub showed device C (${kidC}) — non-matching device was accepted (bad)`);

  // 5) remove the test rule + unregister (signed by the device registered now)
  const last = result.resetAccepted ? devB : dev;
  await publishRaw(rulesTopic, rulesSet([], Date.now() + 1, last));
  await publishRaw(rulesTopic, seal({ type: 'unregister', id: uuid(), ts: Date.now() + 2 }, last.sign, [cloudPub.enc]));
  console.log(`published rules set without the test rule + unregister (signed by ${result.resetAccepted ? 'device B' : 'device A'})`);
  if (localRun) {
    for (let i = 0; i < 5 && !result.unregistered; i++) {
      await sleep(4000);
      await localWorker('unregister');
      const w = await loadWorld(cloudDir, cloudKeys);
      result.unregistered = !existsSync(path.join(cloudDir, 'device.pub')) && !existsSync(path.join(cloudDir, 'webs.json')) &&
        !w.rulesSet.rules.some((r) => r.id === ruleId);
    }
  } else {
    console.log('>>> dispatch cloud run #2 now (unregister)');
    const d2 = Date.now() + Math.max(minutes, 10) * MIN;
    while (Date.now() < d2 && !result.unregistered) {
      await sleep(20_000);
      const dp = await readDevicePub();
      result.unregistered = dp === null;
      process.stdout.write(`waiting for device.pub to disappear… (${dp === undefined ? 'unknown' : dp ? 'still there' : 'gone'}, ${Math.round((d2 - Date.now()) / 1000)}s left)\n`);
    }
    if (!result.unregistered) console.log('(raw.githubusercontent may cache for ~5 min — verify cloud/device.pub is gone in the repo)');
  }

  console.log('\n== E2E summary ==');
  const lines = [
    ['registered', result.registered], ['rules accepted', result.rulesAccepted], ['fire received + verified', result.fireVerified],
    ['plain push received', result.pushReceived], ['replay rejected', result.replayRejected], ['forged rejected', result.forgedRejected],
    ['reset-pairing accepted matching device', result.resetAccepted], ['non-matching device rejected', result.foreignRejected],
    ['unregistered (device.pub gone)', result.unregistered],
  ];
  for (const [n, v] of lines) console.log(`${v ? 'PASS' : 'FAIL'}  ${n}`);
  const success = lines.every(([, v]) => v);
  console.log(success ? 'E2E OK' : 'E2E FAILED');
  return success;
}

main().then((ok) => {
  if (tmpDir) rmSync(tmpDir, { recursive: true, force: true });
  process.exit(ok ? 0 : 1);
}).catch((e) => {
  if (tmpDir) rmSync(tmpDir, { recursive: true, force: true });
  console.error('FATAL:', e.message);
  process.exit(1);
});
