import { describe, test, expect, beforeAll } from 'vitest';
import { readFileSync } from 'node:fs';
import { webcrypto } from 'node:crypto';
import { fileURLToPath } from 'node:url';
import * as web from '../src/crypto2';
// Node reference implementation (cloud worker). Relative import, read-only.
// @ts-ignore - plain .mjs without types
import * as ref from '../../cloud/worker/crypto2.mjs';
import { decodePairCode, encodePairCode, makeCtx, OLD_CODE_ERR, type Pair } from '../src/pair';
import { adoptRules, openEvent, openHistoryFile, openRules, openRulesFile, sealButton, sealRules } from '../src/proto';

beforeAll(() => {
  if (!(globalThis as any).crypto) (globalThis as any).crypto = webcrypto;
});

const V = JSON.parse(readFileSync(fileURLToPath(new URL('../../shared/testvectors/v2.json', import.meta.url)), 'utf8'));
const K = V.keys as Record<string, { priv: string; pub: string }>;
const trustOf = (names: string[]) => Object.fromEntries(names.map((n) => [V.kids[n], K[n].pub]));

const TEST_CLOUD = { sign: K.cloudSign.pub, enc: K.cloudEnc.pub };
const testPair = (): Pair => ({
  r: 'ifbbb-test-rules', e: 'ifbbb-test-events', n: 'מחשב בדיקה',
  ws: K.webSign.priv, wsp: K.webSign.pub, we: K.webEnc.priv, wep: K.webEnc.pub,
  ds: K.deviceSign.pub, de: K.deviceEnc.pub,
});
const ctx = () => makeCtx(testPair(), TEST_CLOUD);
const rule = (id: string, name = 'r') => ({ id, name, enabled: true, trigger: { type: 'cloud_schedule', params: {} }, conditions: {}, actions: [], createdAt: 1, updatedAt: 1, lastRunAt: null, runCount: 0 });

describe('shared/testvectors/v2.json', () => {
  test('kids match', () => {
    for (const [n, kid] of Object.entries(V.kids)) expect(web.kidOf(K[n].pub)).toBe(kid);
  });
  test('public keys derive from private keys', () => {
    for (const n of Object.keys(K)) {
      const pub = n.endsWith('Sign') ? web.edPubFromPriv(K[n].priv) : web.xPubFromPriv(K[n].priv);
      expect(pub).toBe(K[n].pub);
    }
  });
  for (const [name, v] of Object.entries<any>(V.vectors)) {
    test(`vector ${name} -> ${v.expect}`, () => {
      if (v.wire.startsWith('S2.')) {
        const obj = web.openSelfSigned(v.wire);
        if (v.expect === 'ok') { expect(obj).not.toBeNull(); if (v.plaintext) expect(obj).toEqual(v.plaintext); }
        else expect(obj).toBeNull();
        return;
      }
      const r = web.open(v.wire, trustOf(v.trust), K[v.openAs]);
      if (v.expect === 'ok') {
        expect(r.ok).toBe(true);
        if (r.ok && v.plaintext) expect(r.obj).toEqual(v.plaintext);
      } else {
        expect(r.ok).toBe(false);
        if (!r.ok) expect(r.reason).toBe(v.expect);
      }
    });
  }
  test('S2 with tampered body is rejected', () => {
    const w: string = V.vectors.register_self_signed.wire;
    const i = w.lastIndexOf('.');
    const obj = JSON.parse(Buffer.from(w.slice(3, i), 'base64url').toString());
    obj.ts = (obj.ts || 0) + 1;
    expect(web.openSelfSigned('S2.' + Buffer.from(JSON.stringify(obj)).toString('base64url') + w.slice(i))).toBeNull();
  });
});

describe('seal / open round trips', () => {
  const obj = { type: 'history', id: 'x', ts: 5, entry: { ruleName: 'בדיקה', ok: true } };

  test('web seal -> web open', () => {
    const w = web.seal(obj, K.webSign, [K.webEnc.pub, K.deviceEnc.pub]);
    const r = web.open(w, trustOf(['webSign']), K.deviceEnc);
    expect(r).toEqual({ ok: true, obj, signerKid: V.kids.webSign });
  });

  test('message sealed by the web opens with Node reference crypto2.mjs', () => {
    const w = web.seal(obj, K.webSign, [K.cloudEnc.pub, K.deviceEnc.pub]);
    for (const me of [K.cloudEnc, K.deviceEnc]) {
      const r = ref.open(w, { [V.kids.webSign]: K.webSign.pub }, me);
      expect(r.ok).toBe(true);
      expect(r.obj).toEqual(obj);
    }
    expect(ref.open(w, { [V.kids.webSign]: K.webSign.pub }, K.attackerEnc).reason).toBe('not-recipient');
  });

  test('message sealed by Node reference opens in the web', () => {
    const w = ref.seal(obj, K.cloudSign, [K.webEnc.pub]);
    const r = web.open(w, trustOf(['cloudSign']), K.webEnc);
    expect(r.ok && r.obj).toEqual(obj);
  });

  test('self-signed interop both ways', () => {
    const o = { type: 'register', id: 'i', ts: 1, sign: K.deviceSign.pub, enc: K.deviceEnc.pub };
    expect(ref.openSelfSigned(web.selfSigned(o, K.deviceSign))).toEqual(o);
    expect(web.openSelfSigned(ref.selfSigned(o, K.deviceSign))).toEqual(o);
  });

  test('tampered ciphertext with valid signature from trusted signer -> decrypt fails', () => {
    // re-sign a body with corrupted ct using the real key: signature ok, decrypt fails
    const w = web.seal(obj, K.webSign, [K.webEnc.pub]);
    const p = web.parse(w)!;
    const ct = Buffer.from(p.body.ct, 'base64url'); ct[0] ^= 1;
    const head = 'E2.' + Buffer.from(JSON.stringify({ ...p.body, ct: ct.toString('base64url') })).toString('base64url');
    const w2 = head + '.' + web.signBytes(K.webSign.priv, new TextEncoder().encode(head));
    expect(web.open(w2, trustOf(['webSign']), K.webEnc)).toEqual({ ok: false, reason: 'decrypt' });
  });

  test('kid-mismatch and format/version reasons', () => {
    const w = web.seal(obj, K.webSign, [K.webEnc.pub]);
    expect(web.open(w, { [V.kids.webSign]: K.deviceSign.pub }, K.webEnc)).toEqual({ ok: false, reason: 'kid-mismatch' });
    expect(web.open('E1.abc', trustOf(['webSign']), K.webEnc)).toEqual({ ok: false, reason: 'format' });
    expect(web.open('hello', trustOf(['webSign']), K.webEnc)).toEqual({ ok: false, reason: 'format' });
    const head = 'E2.' + Buffer.from(JSON.stringify({ v: 1, kid: V.kids.webSign })).toString('base64url');
    expect(web.open(head + '.AAAA', trustOf(['webSign']), K.webEnc)).toEqual({ ok: false, reason: 'version' });
  });
});

describe('pairing code', () => {
  test('v2 code parses', () => {
    const p = testPair();
    const code = encodePairCode(p);
    expect(code.startsWith('IFBBB2-')).toBe(true);
    expect(decodePairCode(code)).toEqual(p);
    expect(decodePairCode('  ' + code.slice(0, 20) + '\n' + code.slice(20) + ' ')).toEqual(p);
  });
  test('v1 code rejected with Hebrew message', () => {
    const v1 = 'IFBBB1-' + Buffer.from(JSON.stringify({ k: '00'.repeat(32), r: 'a', e: 'b' })).toString('base64url');
    expect(() => decodePairCode(v1)).toThrow(OLD_CODE_ERR);
    expect(OLD_CODE_ERR).toBe('קוד ישן — צור קוד חדש באפליקציה בטלפון');
  });
  test('garbage / mismatched keys rejected', () => {
    expect(() => decodePairCode('IFBBB2-%%%')).toThrow();
    expect(() => decodePairCode('hello')).toThrow();
    const bad = { ...testPair(), wsp: K.attackerSign.pub };
    expect(() => decodePairCode(encodePairCode(bad))).toThrow();
  });
  test('ctx: trusted signers = cloud + device + own web; rules recipients = cloud + device + web', () => {
    const c = ctx();
    expect(Object.keys(c.trusted).sort()).toEqual([V.kids.cloudSign, V.kids.deviceSign, V.kids.webSign].sort());
    expect(c.rulesRecipients).toEqual([K.cloudEnc.pub, K.deviceEnc.pub, K.webEnc.pub]);
  });
});

describe('rules', () => {
  test('published rules envelope opens with Node reference for cloud and device, with v2 payload', () => {
    const c = ctx();
    const { env, wire } = sealRules(c, [rule('a')], [{ id: 'b1', name: 'כפתור' }]);
    for (const me of [K.cloudEnc, K.deviceEnc, K.webEnc]) {
      const r = ref.open(wire, { [V.kids.webSign]: K.webSign.pub }, me);
      expect(r.ok).toBe(true);
      expect(r.obj).toEqual(JSON.parse(JSON.stringify(env)));
    }
    expect(env).toMatchObject({ v: 2, type: 'rules', from: 'web' });
    expect(typeof env.id).toBe('string');
    expect(env.id.length).toBeGreaterThan(10);
    expect(typeof env.ts).toBe('number');
  });

  test('forged rules not adopted', () => {
    const c = ctx();
    const now = Date.now();
    const good = ref.seal({ v: 2, type: 'rules', id: 'g', ts: now, from: 'android', rules: [rule('good')], buttons: [] }, K.deviceSign, [K.cloudEnc.pub, K.deviceEnc.pub, K.webEnc.pub]);
    // attacker-signed, addressed to this web, newer
    const forged = ref.seal({ v: 2, type: 'rules', id: 'f', ts: now + 1000, from: 'android', rules: [rule('evil')], buttons: [] }, K.attackerSign, [K.webEnc.pub]);
    // attacker claims the device kid (signature cannot verify)
    const p = web.parse(forged)!;
    const head = 'E2.' + Buffer.from(JSON.stringify({ ...p.body, kid: V.kids.deviceSign })).toString('base64url');
    const forgedKid = head + '.' + p.sig;
    // v1-style / plain bodies
    const junk = ['E1.AAAA', 'hello', 'S2.xx.yy'];
    const out = adoptRules(c, [good, forged, forgedKid, ...junk]);
    expect(out?.rules.map((r) => r.id)).toEqual(['good']);
    expect(adoptRules(c, [forged, forgedKid])).toBeNull();
    // cloud/rules.enc must be signed by the cloud, not merely by any trusted key
    expect(openRulesFile(c, good)).toBeNull();
    const cloudFile = ref.seal({ v: 2, type: 'rules', id: 'c', ts: now, rules: [rule('c')], buttons: [] }, K.cloudSign, [K.webEnc.pub]);
    expect(openRulesFile(c, cloudFile)?.rules[0].id).toBe('c');
  });

  test('newest valid set wins (device, cloud, self)', () => {
    const c = ctx();
    const mk = (s: any, ts: number, id: string) => ref.seal({ v: 2, type: 'rules', id, ts, rules: [rule(id)], buttons: [] }, s, [K.webEnc.pub]);
    const self = sealRules(c, [rule('self')], [], 300).wire;
    const out = adoptRules(c, [mk(K.deviceSign, 100, 'dev'), mk(K.cloudSign, 200, 'cloud'), self]);
    expect(out?.rules[0].id).toBe('self');
    expect(openRules(c, mk(K.cloudSign, 1, 'x'))?.rules[0].id).toBe('x');
  });
});

describe('buttons', () => {
  test('button sealed to the device only, signed by web, with id + ts', () => {
    const c = ctx();
    const w = sealButton(c, 'rule-1', 1234);
    const r = ref.open(w, { [V.kids.webSign]: K.webSign.pub }, K.deviceEnc);
    expect(r.ok).toBe(true);
    expect(r.obj).toMatchObject({ type: 'button', ruleId: 'rule-1', ts: 1234, from: 'web' });
    expect(typeof r.obj.id).toBe('string');
    expect(web.parse(w)!.body.rcpt.map((x: any) => x.kid)).toEqual([V.kids.deviceEnc]);
    expect(ref.open(w, { [V.kids.webSign]: K.webSign.pub }, K.cloudEnc).reason).toBe('not-recipient');
  });
});

describe('history', () => {
  const entry = (id: string) => ({ id, ts: 10, ruleId: 'r', ruleName: 'n', device: 'android', trigger: 't', triggerLabel: 'l', actions: ['a'], ok: true, error: null, test: false });

  test('untrusted signer ignored in history', () => {
    const c = ctx();
    const okDev = ref.seal({ type: 'history', id: 'h1', ts: 10, entry: entry('h1') }, K.deviceSign, [K.webEnc.pub]);
    const okCloudFire = ref.seal({ type: 'fire', id: 'f1', ts: 11, ruleId: 'r', ruleName: 'n', trigger: 't', ingredients: {}, actions: [] }, K.cloudSign, [K.webEnc.pub]);
    const bad = ref.seal({ type: 'history', id: 'h2', ts: 12, entry: entry('h2') }, K.attackerSign, [K.webEnc.pub]);
    expect(openEvent(c, okDev, 0)?.id).toBe('h1');
    expect(openEvent(c, okCloudFire, 0)).toMatchObject({ id: 'f1', fire: true });
    expect(openEvent(c, bad, 0)).toBeNull();
    // history.enc must be cloud-signed
    const fileCloud = ref.seal({ entries: [entry('e1'), entry('e2')] }, K.cloudSign, [K.webEnc.pub]);
    const fileDevice = ref.seal({ entries: [entry('e3')] }, K.deviceSign, [K.webEnc.pub]);
    const fileAttacker = ref.seal({ entries: [entry('e4')] }, K.attackerSign, [K.webEnc.pub]);
    expect(openHistoryFile(c, fileCloud).map((e) => e.id)).toEqual(['e1', 'e2']);
    expect(openHistoryFile(c, fileDevice)).toEqual([]);
    expect(openHistoryFile(c, fileAttacker)).toEqual([]);
  });

  test('fire vector from shared vectors displays for the web', () => {
    const c = ctx();
    expect(openEvent(c, V.vectors.fire_valid_web.wire, 0)?.id).toBe(V.vectors.fire_valid_web.plaintext.id);
    expect(openEvent(c, V.vectors.fire_untrusted_signer.wire, 0)).toBeNull();
  });
});
