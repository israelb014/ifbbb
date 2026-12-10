// Reference RECEIVER gate (mirrors what the phone does for cloud `fire` events, SPEC "Security v2"):
// signer must be the cloud signing key, |now - ts| <= 30 min (future skew 2 min), id never seen before.
import { open, kidOf } from './crypto2.mjs';

export const MAX_AGE_MS = 30 * 60_000;
export const MAX_FUTURE_MS = 2 * 60_000;

/**
 * acceptEvent(wire, {cloudSignPub, me:{priv,pub} X25519, seen:Set, now}) → {ok:true, obj} | {ok:false, reason}
 * reasons: format, version, untrusted-signer, kid-mismatch, bad-signature, not-recipient, decrypt (from open),
 * no-id, stale, future, replay. A valid event's id is added to `seen`.
 */
export function acceptEvent(wire, { cloudSignPub, me, seen, now = Date.now() }) {
  const r = open(wire, { [kidOf(cloudSignPub)]: cloudSignPub }, me);
  if (!r.ok) return { ok: false, reason: r.reason };
  const o = r.obj;
  if (!o || typeof o.id !== 'string' || !o.id || !Number.isFinite(o.ts)) return { ok: false, reason: 'no-id' };
  if (now - o.ts > MAX_AGE_MS) return { ok: false, reason: 'stale' };
  if (o.ts - now > MAX_FUTURE_MS) return { ok: false, reason: 'future' };
  if (seen.has(o.id)) return { ok: false, reason: 'replay' };
  seen.add(o.id);
  return { ok: true, obj: o };
}
