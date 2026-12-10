// ifbbb pairing reset (SPEC.md "Security v2" → "Pairing reset"). Run by the workflow_dispatch-only
// workflow "pairing-reset": node cloud/worker/reset.mjs
// env: CLOUD_SIGN_PRIV, CLOUD_ENC_PRIV, IFBBB_RULES_TOPIC, [NTFY_BASE], [CLOUD_DIR], [DRY_RUN=1],
//      [CLOUD_KEYS_PATH | CLOUD_SIGN_PUB + CLOUD_ENC_PUB], [RESET_WAIT_MIN=10], [RESET_TOTAL_MIN=15], [RESET_POLL_SEC=10]
// 1) polls the rules topic (up to RESET_WAIT_MIN) for reset_request messages with ts in the last 30 min
// 2) exactly one distinct kid → prints the code bound to that kid; more than one → warning, no code
// 3) keeps polling (up to RESET_TOTAL_MIN since start) for a matching reset_confirm → replaces device.pub,
//    revokes all webs, history "הזיווג אופס". Timeout → the pending reset is saved in state.enc (the regular run
//    still accepts the confirm until it expires, 30 min after the code was shown).
// Exit: 0 = reset done or pending saved; 1 = no request / several kids / error.
import path from 'node:path';
import { pathToFileURL } from 'node:url';
import { openSelfSigned, kidOf } from './crypto2.mjs';
import { poll } from './ntfy.mjs';
import { messageBody, DEFAULT_CLOUD_DIR, RESET_DONE_TEXT } from './run.mjs';
import { loadCloudKeys, loadWorld, saveWorld, isKey, resetCode, tryResetConfirm, infoEntry, RESET_TTL_MS } from './store.mjs';
import { sleep, uuid, MIN } from './util.mjs';

export async function runReset(opts = {}) {
  const env = process.env;
  const cloudDir = path.resolve(opts.cloudDir || env.CLOUD_DIR || DEFAULT_CLOUD_DIR);
  const keys = opts.keys || loadCloudKeys(env);
  const rulesTopic = opts.rulesTopic || env.IFBBB_RULES_TOPIC;
  if (!rulesTopic) throw new Error('IFBBB_RULES_TOPIC is required');
  const waitMin = Number(opts.waitMin ?? env.RESET_WAIT_MIN ?? 10);
  const totalMin = Math.max(waitMin, Number(opts.totalMin ?? env.RESET_TOTAL_MIN ?? 15));
  const pollMs = Number(opts.pollSec ?? env.RESET_POLL_SEC ?? 10) * 1000;
  const dryRun = opts.dryRun ?? /^(1|true|yes)$/i.test(env.DRY_RUN || '');
  const log = opts.log || ((...a) => console.log(...a));
  const nowFn = opts.nowFn || Date.now;

  const world = await loadWorld(cloudDir, keys);
  const start = nowFn();
  const since = String(Math.floor(start / 1000) - 31 * 60);
  log(`pairing reset: waiting up to ${waitMin} min for reset_request (current device: ${world.device?.kid || 'none'})`);

  // phase 1: reset_request
  let reqs = [];
  for (;;) {
    const now = nowFn();
    reqs = [];
    for (const ev of await poll(rulesTopic, since)) {
      const o = openSelfSigned(await messageBody(ev));
      if (!o || o.type !== 'reset_request' || !isKey(o.sign) || !isKey(o.enc) || !Number.isFinite(o.ts)) continue;
      if (o.ts < now - RESET_TTL_MS || o.ts > now + 2 * MIN) continue;
      reqs.push(o);
    }
    if (reqs.length) break;
    if (nowFn() - start >= waitMin * MIN) {
      log('No reset_request in the last 30 minutes. Open the app → Settings → "אפס זיווג" first, then run this again.');
      log('לא נמצאה בקשת איפוס זיווג ב־30 הדקות האחרונות. פתח באפליקציה הגדרות ← "אפס זיווג" והרץ שוב.');
      return { status: 'no-request' };
    }
    await sleep(pollMs);
  }
  const kids = [...new Set(reqs.map((o) => kidOf(o.sign)))];
  if (kids.length > 1) {
    log(`WARNING: reset_request from ${kids.length} different devices (${kids.join(', ')}) — no code issued. Try again later.`);
    log(`אזהרה: בקשות איפוס מ־${kids.length} מכשירים שונים — לא הונפק קוד. נסה שוב מאוחר יותר.`);
    return { status: 'multiple', kids };
  }
  const req = reqs.sort((a, b) => b.ts - a.ts)[0];
  const armedAt = nowFn();
  const kid = kids[0];
  world.state.pendingReset = { kid, sign: req.sign, enc: req.enc, armedAt, expires: armedAt + RESET_TTL_MS };
  const code = resetCode(keys.sign.priv, kid, armedAt);
  log(`RESET CODE for device ${kid}: ${code}`);
  log(`קוד איפוס זיווג למכשיר ${kid}: ${code} — הדבק אותו באפליקציה (בתוקף 30 דקות)`);
  await opts.onCode?.(code, kid);

  // phase 2: reset_confirm
  const tried = new Set();
  const sinceConfirm = String(Math.floor(armedAt / 1000) - 120);
  while (nowFn() - start < totalMin * MIN) {
    await sleep(pollMs);
    for (const ev of await poll(rulesTopic, sinceConfirm)) {
      if (tried.has(ev.id)) continue;
      tried.add(ev.id);
      const o = openSelfSigned(await messageBody(ev));
      if (!o || o.type !== 'reset_confirm') continue;
      const r = tryResetConfirm(world, o, nowFn());
      if (!r.ok) {
        log(`reset_confirm rejected: ${r.reason}`);
        continue;
      }
      world.history.unshift(infoEntry(RESET_DONE_TEXT, { now: nowFn(), uuid }));
      const changed = await saveWorld(world, { dryRun });
      log(`PAIRING RESET DONE: device ${kid} registered, all webs revoked. changed: ${changed.join(', ')}`);
      log(`${RESET_DONE_TEXT}: המכשיר ${kid} רשום עכשיו, כל המחשבים המחוברים בוטלו.`);
      return { status: 'reset', kid, code, changed };
    }
  }
  const changed = await saveWorld(world, { dryRun });
  log(`No matching reset_confirm yet — pending reset saved (expires in 30 min from the code). changed: ${changed.join(', ')}`);
  log('לא התקבל אישור עדיין — הבקשה נשמרה; הענן יקבל את הקוד בריצות הרגילות עד 30 דקות מהצגתו.');
  return { status: 'pending', kid, code, changed };
}

const isMain = process.argv[1] && import.meta.url === pathToFileURL(path.resolve(process.argv[1])).href;
if (isMain) {
  runReset().then((r) => process.exit(r.status === 'reset' || r.status === 'pending' ? 0 : 1)).catch((e) => {
    console.error('FATAL:', e.message);
    process.exit(1);
  });
}
