// ifbbb pairing reset (SPEC.md "Security v2" → "Pairing reset"). Run ONLY by the workflow_dispatch workflow
// "reset-pairing" (only the repo owner can run it), followed by a regular cloud run:
//   FINGERPRINT=<from the app> node cloud/worker/reset-pairing.mjs && node cloud/worker/run.mjs
// env: FINGERPRINT (64 hex, case-insensitive, any non-hex chars stripped), CLOUD_SIGN_PRIV, CLOUD_ENC_PRIV,
//      [CLOUD_DIR], [DRY_RUN=1], [CLOUD_KEYS_PATH | CLOUD_SIGN_PUB + CLOUD_ENC_PUB]
//      (IFBBB_RULES_TOPIC / IFBBB_EVENTS_TOPIC are not used here — the following run.mjs uses them)
// Effect: deletes cloud/device.pub, marks every web in webs.json revoked (ts reset to 0 so the new device's webs list
// is accepted), writes cloud/expected-device.json {"fingerprint","setAt"}. rules.enc is kept but re-sealed without
// the old device / webs. The next run.mjs rescans the rules topic cache and accepts ONLY a self-signed register whose
// sign key has exactly this fingerprint. Nothing secret is printed (the fingerprint is public).
// Exit: 0 = pinned; 1 = invalid fingerprint / error.
import path from 'node:path';
import { pathToFileURL } from 'node:url';
import { normFingerprint } from './crypto2.mjs';
import { DEFAULT_CLOUD_DIR } from './run.mjs';
import { loadCloudKeys, loadWorld, saveWorld } from './store.mjs';

export class FingerprintError extends Error {}

/** Pin the next device. Throws FingerprintError for invalid input (message never echoes the input). */
export async function resetPairing(opts = {}) {
  const env = process.env;
  const fingerprint = normFingerprint(opts.fingerprint ?? env.FINGERPRINT);
  if (!fingerprint) throw new FingerprintError('invalid fingerprint: expected exactly 64 hex characters (spaces/dashes allowed). Copy it from the app\'s pairing screen.');
  const cloudDir = path.resolve(opts.cloudDir || env.CLOUD_DIR || DEFAULT_CLOUD_DIR);
  const keys = opts.keys || loadCloudKeys(env);
  const dryRun = opts.dryRun ?? /^(1|true|yes)$/i.test(env.DRY_RUN || '');
  const now = opts.now ?? Date.now();
  const log = opts.log || ((...a) => console.log(...a));

  const world = await loadWorld(cloudDir, keys);
  const oldKid = world.device?.kid || null;
  world.device = null;
  let revoked = 0;
  if (world.webs) {
    revoked = (world.webs.webs || []).filter((w) => !w.revoked).length;
    world.webs = { ...world.webs, ts: 0, webs: (world.webs.webs || []).map((w) => ({ ...w, revoked: true })) };
  }
  world.expected = { fingerprint, setAt: now };
  world.state.foreignKids = [];
  world.state.cursors.rules = null; // next run rescans the whole ntfy cache (register may predate this reset)
  delete world.state.rescanFor;
  const changed = await saveWorld(world, { dryRun });
  log(`reset-pairing: next device fingerprint ${fingerprint}`);
  log(`  previous device: ${oldKid ? `kid ${oldKid} (device.pub removed)` : 'none'}; webs revoked: ${revoked}`);
  log(`  changed: ${changed.join(', ') || 'nothing'}${dryRun ? ' (not written)' : ''}`);
  log('איפוס זיווג: הענן יקבל עכשיו רק מכשיר עם טביעת האצבע הזאת. כל המחשבים המחוברים בוטלו.');
  return { fingerprint, oldKid, revoked, changed };
}

const isMain = process.argv[1] && import.meta.url === pathToFileURL(path.resolve(process.argv[1])).href;
if (isMain) {
  resetPairing().then(() => process.exit(0)).catch((e) => {
    console.error(e instanceof FingerprintError ? e.message : `FATAL: ${e.message}`);
    process.exit(1);
  });
}
