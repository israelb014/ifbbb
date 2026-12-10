// Security v2 unit tests (offline: in-process fake ntfy, temp dirs inside cloud/, removed afterwards).
import { readFileSync, existsSync, mkdtempSync, rmSync, writeFileSync } from 'node:fs';
import path from 'node:path';
import { fileURLToPath } from 'node:url';
import {
  seal, open, selfSigned, openSelfSigned, kidOf, genEd25519, genX25519, b64u, unb64u, parse,
} from './crypto2.mjs';
import { acceptEvent } from './gate.mjs';
import { startFakeNtfy } from './fakentfy.mjs';
import { loadCloudKeys, makeKeys, resetCode, tryResetConfirm, loadWorld } from './store.mjs';
import { il, MIN, uuid } from './util.mjs';

const HERE = path.dirname(fileURLToPath(import.meta.url));
const V = JSON.parse(readFileSync(path.resolve(HERE, '../../shared/testvectors/v2.json'), 'utf8'));
const K = V.keys;

export async function runV2Tests(ok, eq) {
  console.log('-- security v2 --');
  // vectors
  for (const [x, kid] of Object.entries(V.kids)) eq(kidOf(K[x].pub), kid, `vector kid ${x}`);
  for (const [name, v] of Object.entries(V.vectors)) {
    if (v.wire.startsWith('S2.')) {
      const o = openSelfSigned(v.wire);
      ok((v.expect === 'ok') === !!o && (!v.plaintext || JSON.stringify(o) === JSON.stringify(v.plaintext)), `vector ${name}`);
      continue;
    }
    const trusted = Object.fromEntries(v.trust.map((t) => [V.kids[t], K[t].pub]));
    const r = open(v.wire, trusted, K[v.openAs]);
    const got = r.ok ? 'ok' : r.reason;
    ok(got === v.expect && (!v.plaintext || JSON.stringify(r.obj) === JSON.stringify(v.plaintext)), `vector ${name}`, got === v.expect ? '' : `got ${got} want ${v.expect}`);
  }

  // cloud keys
  {
    const env = { CLOUD_SIGN_PRIV: K.cloudSign.priv, CLOUD_ENC_PRIV: K.cloudEnc.priv, CLOUD_SIGN_PUB: K.cloudSign.pub, CLOUD_ENC_PUB: K.cloudEnc.pub };
    const k = loadCloudKeys(env);
    eq([k.signKid, k.encKid], [V.kids.cloudSign, V.kids.cloudEnc], 'cloud keys derived from private keys');
    let threw = '';
    try { loadCloudKeys({ CLOUD_SIGN_PRIV: K.cloudSign.priv, CLOUD_ENC_PRIV: K.cloudEnc.priv }); } catch (e) { threw = e.message; }
    ok(/does not match/.test(threw), 'cloud keys mismatch with shared/cloud-keys.json rejected');
    threw = '';
    try { loadCloudKeys({ ...env, CLOUD_ENC_PRIV: K.attackerEnc.priv }); } catch (e) { threw = e.message; }
    ok(/does not match/.test(threw), 'cloud enc key mismatch rejected');
    threw = '';
    try { loadCloudKeys({}); } catch (e) { threw = e.message; }
    ok(/required/.test(threw), 'cloud keys missing rejected');
  }

  // receiver gate
  const cloud = makeKeys(K.cloudSign, K.cloudEnc);
  const dev = K.deviceEnc;
  {
    const now = V.now;
    const fire = (o = {}) => ({ type: 'fire', id: uuid(), ts: now, ruleId: 'r1', ruleName: 'x', trigger: 'cloud_schedule', ingredients: {}, actions: [], ...o });
    const g = (wire, seen = new Set(), at = now) => acceptEvent(wire, { cloudSignPub: K.cloudSign.pub, me: dev, seen, now: at });
    const valid = seal(fire(), cloud.sign, [dev.pub, K.webEnc.pub]);
    const seen = new Set();
    const a = g(valid, seen), b = g(valid, seen);
    ok(a.ok, 'gate: valid event accepted');
    ok(!b.ok && b.reason === 'replay', 'replayed event rejected', b.reason);
    const attacker = seal(fire(), K.attackerSign, [dev.pub]);
    const r1 = g(attacker);
    // kid spoof: attacker signs a body that claims the cloud kid
    const p = parse(attacker);
    const spoofBody = { ...p.body, kid: V.kids.cloudSign };
    const head = 'E2.' + b64u(Buffer.from(JSON.stringify(spoofBody), 'utf8'));
    const { sign } = await import('./crypto2.mjs');
    const spoof = head + '.' + sign(K.attackerSign.priv, K.attackerSign.pub, Buffer.from(head, 'ascii'));
    const r2 = g(spoof);
    // tampered: flip one char of the ciphertext inside the signed body
    const pv = parse(valid);
    const ct = pv.body.ct;
    const tb = { ...pv.body, ct: (ct[5] === 'A' ? 'B' : 'A') + ct.slice(1) };
    const tampered = 'E2.' + b64u(Buffer.from(JSON.stringify(tb), 'utf8')) + '.' + pv.sig;
    const r3 = g(tampered);
    const r4 = g(V.vectors.fire_forged_kid.wire);
    ok(!r1.ok && !r2.ok && !r3.ok && !r4.ok && r1.reason === 'untrusted-signer' && r2.reason === 'bad-signature' && r3.reason === 'bad-signature',
      'forged event rejected', `attacker=${r1.reason} kid-spoof=${r2.reason} tampered=${r3.reason} vector=${r4.reason}`);
    const stale = g(seal(fire({ ts: now - 31 * MIN }), cloud.sign, [dev.pub]));
    ok(!stale.ok && stale.reason === 'stale', 'stale event (31 min) rejected', stale.reason);
    const fut = g(seal(fire({ ts: now + 3 * MIN }), cloud.sign, [dev.pub]));
    const skew = g(seal(fire({ ts: now + 90_000 }), cloud.sign, [dev.pub]));
    ok(!fut.ok && fut.reason === 'future' && skew.ok, 'future skew: 1.5 min ok, 3 min rejected');
    const old29 = g(seal(fire({ ts: now - 29 * MIN }), cloud.sign, [dev.pub]));
    ok(old29.ok, 'gate: 29 min old event accepted');
    ok(g(V.vectors.fire_valid.wire, new Set(), V.now).ok, 'gate: vector fire_valid accepted');
    ok(g(seal(fire(), cloud.sign, [K.webEnc.pub])).reason === 'not-recipient', 'gate: event not sealed to me rejected');
  }

  // ---- worker runs against a fake ntfy ----
  const ntfy = await startFakeNtfy();
  const prevBase = process.env.NTFY_BASE;
  process.env.NTFY_BASE = ntfy.base;
  const tmpRoot = mkdtempSync(path.resolve(HERE, '../.tmp-selftest-'));
  const { runOnce } = await import('./run.mjs');
  const { runReset } = await import('./reset.mjs');
  const { publishRaw, poll } = await import('./ntfy.mjs');
  let n = 0;
  const env = () => {
    n++;
    return { dir: mkdtempSync(path.join(tmpRoot, 'c')), rt: `ifbbb-test-r${n}`, et: `ifbbb-test-e${n}` };
  };
  const quiet = [];
  const runAt = (e, now = Date.now()) => runOnce({ cloudDir: e.dir, keys: cloud, rulesTopic: e.rt, eventsTopic: e.et, now, hebcalItems: [], log: (...a) => quiet.push(a.join(' ')) });
  const devS = K.deviceSign, devE = K.deviceEnc, webS = K.webSign, webE = K.webEnc, attS = K.attackerSign, attE = K.attackerEnc;
  const register = (s, e) => selfSigned({ type: 'register', id: uuid(), ts: Date.now(), sign: s.pub, enc: e.pub }, s);
  const rulesMsg = (signer, rules, ts = Date.now(), rc = [cloud.enc.pub, devE.pub]) =>
    seal({ v: 2, type: 'rules', id: uuid(), ts, from: 'android', rules, buttons: [] }, signer, rc);
  const websMsg = (signer, webs, ts = Date.now()) => seal({ type: 'webs', id: uuid(), ts, webs }, signer, [cloud.enc.pub, devE.pub]);
  const web = (revoked = false) => ({ kid: kidOf(webS.pub), sign: webS.pub, enc: webE.pub, name: 'מחשב', addedAt: 1, revoked });
  const rule = (id, extra = {}) => ({
    id, name: 'כלל ' + id, enabled: true, trigger: { type: 'cloud_schedule', params: { freq: 'daily', time: '03:00' } },
    conditions: {}, actions: [{ type: 'notify', params: { title: 't', text: 'x' } }], ...extra,
  });
  const readDev = (e) => (existsSync(path.join(e.dir, 'device.pub')) ? JSON.parse(readFileSync(path.join(e.dir, 'device.pub'), 'utf8')) : null);
  const world = (e) => loadWorld(e.dir, cloud);
  const tick = () => new Promise((r) => setTimeout(r, 30));

  try {
    // before registration: nothing evaluated, register processed
    const A = env();
    await publishRaw(A.rt, rulesMsg(devS, [rule('pre')])); // rules before registration → untrusted
    await publishRaw(A.rt, register(devS, devE));
    let res = await runAt(A);
    ok(readDev(A)?.kid === V.kids.deviceSign && res.rulesSet.rules.length === 0, 'register: first device registered (TOFU), earlier rules ignored');

    // second registration
    await publishRaw(A.rt, register(attS, attE));
    res = await runAt(A);
    const errs1 = res.entries.filter((x) => !x.ok).length;
    await publishRaw(A.rt, register(attS, attE));
    await publishRaw(A.rt, register(devS, devE)); // same key again: silent
    res = await runAt(A);
    const errs2 = res.entries.filter((x) => !x.ok).length;
    ok(readDev(A)?.kid === V.kids.deviceSign && errs1 === 1 && errs2 === 0, 'second device registration ignored', `errors run1=${errs1} run2=${errs2}`);
    {
      const B = env();
      await publishRaw(B.rt, register(devS, devE));
      await publishRaw(B.rt, register(attS, attE));
      await runAt(B);
      ok(readDev(B)?.kid === V.kids.deviceSign, 'second device registration ignored (same batch: first wins)');
    }

    // unsigned / foreign rules
    const before = (await world(A)).rulesSet;
    await publishRaw(A.rt, JSON.stringify({ v: 1, type: 'rules', ts: Date.now(), rules: [rule('plain')] }));
    await publishRaw(A.rt, 'E1.AAECAwQFBgcICQoLPCC-fqmJrTm3Y0AiZnWv-FRLpUl0MFQNJqK2brk3TPgHTfg0');
    await publishRaw(A.rt, selfSigned({ type: 'rules', id: uuid(), ts: Date.now(), sign: devS.pub, rules: [rule('s2')] }, devS));
    await publishRaw(A.rt, selfSigned({ type: 'rules', id: uuid(), ts: Date.now(), sign: attS.pub, rules: [rule('s2a')] }, attS));
    await publishRaw(A.rt, rulesMsg(attS, [rule('attacker')]));
    await publishRaw(A.rt, rulesMsg(webS, [rule('web-unknown')])); // web not in webs.json yet
    res = await runAt(A);
    ok(JSON.stringify(res.rulesSet) === JSON.stringify(before) && res.rulesStats.rejected >= 2, 'unsigned rule rejected', `rejected=${res.rulesStats.rejected}`);

    // device rules accepted, rules.enc sealed to cloud + device
    await publishRaw(A.rt, rulesMsg(devS, [rule('d1')]));
    res = await runAt(A);
    const rulesWire = readFileSync(path.join(A.dir, 'rules.enc'), 'utf8').trim();
    const devOpen = open(rulesWire, { [cloud.signKid]: cloud.sign.pub }, devE);
    ok(res.rulesSet.rules[0]?.id === 'd1' && devOpen.ok && devOpen.obj.rules[0].id === 'd1', 'rules from device accepted, rules.enc readable by device');
    const stateWire = readFileSync(path.join(A.dir, 'state.enc'), 'utf8').trim();
    ok(open(stateWire, { [cloud.signKid]: cloud.sign.pub }, devE).reason === 'not-recipient' &&
      open(stateWire, { [cloud.signKid]: cloud.sign.pub }, cloud.enc).ok, 'state.enc sealed to cloud only');

    // webs: only from device
    await publishRaw(A.rt, seal({ type: 'webs', id: uuid(), ts: Date.now(), webs: [web()] }, webS, [cloud.enc.pub]));
    res = await runAt(A);
    ok(!res.webs, 'webs message not signed by device rejected');
    await publishRaw(A.rt, websMsg(devS, [web()]));
    await tick();
    await publishRaw(A.rt, rulesMsg(webS, [rule('w1')], Date.now(), [cloud.enc.pub, devE.pub, webE.pub]));
    res = await runAt(A);
    const rw2 = readFileSync(path.join(A.dir, 'rules.enc'), 'utf8').trim();
    ok(res.rulesSet.rules[0]?.id === 'w1' && open(rw2, { [cloud.signKid]: cloud.sign.pub }, webE).ok, 'rules from active web accepted, web is a rules.enc recipient');
    // older ts loses
    await publishRaw(A.rt, rulesMsg(devS, [rule('old')], 1000));
    res = await runAt(A);
    ok(res.rulesSet.rules[0]?.id === 'w1', 'older rules set ignored (newest ts wins)');

    // revoke
    await publishRaw(A.rt, websMsg(devS, [web(true)]));
    await tick();
    await publishRaw(A.rt, rulesMsg(webS, [rule('w2')], Date.now() + 5, [cloud.enc.pub, devE.pub]));
    res = await runAt(A);
    const rw3 = readFileSync(path.join(A.dir, 'rules.enc'), 'utf8').trim();
    ok(res.rulesSet.rules[0]?.id === 'w1' && open(rw3, { [cloud.signKid]: cloud.sign.pub }, webE).reason === 'not-recipient',
      'rules from revoked web rejected', `rules=${res.rulesSet.rules.map((r) => r.id)}`);

    // fire: signed by cloud, sealed to device (+ active webs only)
    {
      const F = env();
      await publishRaw(F.rt, register(devS, devE));
      await publishRaw(F.rt, websMsg(devS, [web()]));
      const t = Date.now();
      const fr = rule('f1', { trigger: { type: 'cloud_schedule', params: { freq: 'daily', time: il(t - MIN).time } } });
      await publishRaw(F.rt, rulesMsg(devS, [fr], t + 1));
      res = await runAt(F, t);
      const evs = await poll(F.et, 'all');
      const fires = evs.filter((e) => e.message.startsWith('E2.')).map((e) => acceptEvent(e.message, { cloudSignPub: cloud.sign.pub, me: devE, seen: new Set(), now: t }))
        .filter((r) => r.ok && r.obj.type === 'fire');
      const webOpen = evs.map((e) => open(e.message, { [cloud.signKid]: cloud.sign.pub }, webE)).filter((r) => r.ok && r.obj.type === 'fire');
      ok(res.fires.length === 1 && fires.length === 1 && fires[0].obj.ruleId === 'f1' && webOpen.length === 1, 'fire event signed by cloud, sealed to device + active web, accepted by gate');
      const hist = evs.map((e) => open(e.message, { [cloud.signKid]: cloud.sign.pub }, cloud.enc)).filter((r) => r.ok && r.obj.type === 'history');
      ok(hist.length === 1, 'history event sealed to cloud too');
    }

    // v1 files discarded, v2 with wrong keys fatal
    {
      const W = env();
      for (const f of ['rules.enc', 'state.enc', 'history.enc']) writeFileSync(path.join(W.dir, f), 'E1.AAECAwQFBgcICQoLPCC-fqmJrTm3Y0AiZnWv-FRLpUl0MFQNJqK2brk3TPgHTfg0\n');
      res = await runAt(W);
      const allV2 = ['rules.enc', 'state.enc', 'history.enc'].every((f) => readFileSync(path.join(W.dir, f), 'utf8').startsWith('E2.'));
      ok(allV2 && res.changed.length === 3, 'v1 (E1) files discarded and rewritten as v2', res.changed.join(','));
      const other = makeKeys(K.attackerSign, K.attackerEnc);
      writeFileSync(path.join(W.dir, 'state.enc'), seal({ v: 2 }, other.sign, [other.enc.pub]));
      let threw = '';
      try { await runAt(W); } catch (e) { threw = e.message; }
      ok(/cannot open state\.enc/.test(threw), 'v2 file with other keys is fatal', threw);
    }

    // unregister
    {
      const U = env();
      await publishRaw(U.rt, register(devS, devE));
      await publishRaw(U.rt, websMsg(devS, [web()]));
      await runAt(U);
      const unreg = (s) => seal({ type: 'unregister', id: uuid(), ts: Date.now() + 1 }, s, [cloud.enc.pub]);
      await publishRaw(U.rt, unreg(webS));
      await publishRaw(U.rt, unreg(attS));
      await publishRaw(U.rt, selfSigned({ type: 'unregister', id: uuid(), ts: Date.now(), sign: devS.pub }, devS));
      await runAt(U);
      const still = readDev(U)?.kid === V.kids.deviceSign && existsSync(path.join(U.dir, 'webs.json'));
      await publishRaw(U.rt, unreg(devS));
      res = await runAt(U);
      const gone = !existsSync(path.join(U.dir, 'device.pub')) && !existsSync(path.join(U.dir, 'webs.json'));
      await publishRaw(U.rt, register(attS, attE));
      await runAt(U);
      ok(still && gone && readDev(U)?.kid === V.kids.attackerSign, 'unregister only by registered device', `kept=${still} removed=${gone}`);
    }

    // pairing reset
    {
      const N = { s: genEd25519(), e: genX25519() }, X = { s: genEd25519(), e: genX25519() };
      const req = (k) => selfSigned({ type: 'reset_request', id: uuid(), ts: Date.now(), sign: k.s.pub, enc: k.e.pub }, k.s);
      const conf = (k, code, kk = k) => selfSigned({ type: 'reset_confirm', id: uuid(), ts: Date.now(), sign: k.s.pub, enc: kk.e.pub, code }, k.s);
      const fast = { keys: cloud, waitMin: 0.02, totalMin: 0.04, pollSec: 0.2, log: (...a) => quiet.push(a.join(' ')) };

      // unit: code format + direct checks
      const w = { keys: cloud, state: { pendingReset: { kid: kidOf(N.s.pub), sign: N.s.pub, enc: N.e.pub, armedAt: 1000, expires: 1000 + 30 * MIN }, foreignKids: [] }, webs: null, device: null };
      const code = resetCode(cloud.sign.priv, kidOf(N.s.pub), 1000);
      ok(/^[A-Z2-7]{4}-[A-Z2-7]{4}$/.test(code), 'reset code format XXXX-XXXX', code);
      const wrong = code.startsWith('A') ? 'B' + code.slice(1) : 'A' + code.slice(1);
      const t1 = tryResetConfirm(w, openSelfSigned(conf(N, wrong)), 2000);
      const t2 = tryResetConfirm(w, openSelfSigned(conf(X, code, N)), 2000);
      const t3 = tryResetConfirm(w, openSelfSigned(conf(N, code)), 1000 + 31 * MIN);
      ok(t1.reason === 'wrong-code', 'reset: wrong code rejected', t1.reason);
      ok(t2.reason === 'wrong-kid', 'reset: code for kid A used by kid B rejected', t2.reason);
      ok(t3.reason === 'expired', 'reset: expired code rejected', t3.reason);

      // two requesting kids → no code
      const R2 = env();
      await publishRaw(R2.rt, req(N));
      await publishRaw(R2.rt, req(X));
      let gotCode = null;
      const r2 = await runReset({ ...fast, cloudDir: R2.dir, rulesTopic: R2.rt, onCode: (c) => { gotCode = c; } });
      ok(r2.status === 'multiple' && !gotCode, 'reset: two requesting kids → no code', r2.status);

      // full flow through reset.mjs: wrong code + other kid first, then valid
      const R = env();
      await publishRaw(R.rt, register(devS, devE));
      await publishRaw(R.rt, websMsg(devS, [web()]));
      await runAt(R);
      await publishRaw(R.rt, req(N));
      const r = await runReset({
        ...fast, cloudDir: R.dir, rulesTopic: R.rt, totalMin: 0.1,
        onCode: async (c) => {
          const bad = c.startsWith('A') ? 'B' + c.slice(1) : 'A' + c.slice(1);
          await publishRaw(R.rt, conf(N, bad));
          await publishRaw(R.rt, conf(X, c, N));
          await publishRaw(R.rt, conf(N, c.toLowerCase()));
        },
      });
      const wj = JSON.parse(readFileSync(path.join(R.dir, 'webs.json'), 'utf8'));
      const wr = await world(R);
      ok(r.status === 'reset' && readDev(R)?.kid === kidOf(N.s.pub) && wj.webs.every((x) => x.revoked) &&
        wr.history.some((h) => h.triggerLabel === 'הזיווג אופס') && quiet.some((l) => /wrong-code/.test(l)) && quiet.some((l) => /wrong-kid/.test(l)),
      'reset: valid reset works (reset.mjs), wrong ones rejected first', r.status);

      // timeout → pending saved → regular run accepts the confirm
      const P = env();
      await publishRaw(P.rt, register(devS, devE));
      await runAt(P);
      await publishRaw(P.rt, req(X));
      let pc = null;
      const rp = await runReset({ ...fast, cloudDir: P.dir, rulesTopic: P.rt, onCode: (c) => { pc = c; } });
      await publishRaw(P.rt, conf(N, pc)); // other key with X's code → rejected
      res = await runAt(P);
      const kept = readDev(P)?.kid === V.kids.deviceSign;
      await publishRaw(P.rt, conf(X, pc));
      res = await runAt(P);
      ok(rp.status === 'pending' && kept && readDev(P)?.kid === kidOf(X.s.pub) && res.entries.some((h) => h.triggerLabel === 'הזיווג אופס'),
        'reset: regular run accepts reset_confirm while pending');
      // after reset the old device's rules are no longer trusted
      await publishRaw(P.rt, rulesMsg(devS, [rule('olddev')], Date.now() + 10));
      res = await runAt(P);
      ok(!res.rulesSet.rules.some((x) => x.id === 'olddev'), 'reset: old device no longer trusted');
    }
  } finally {
    process.env.NTFY_BASE = prevBase;
    if (prevBase === undefined) delete process.env.NTFY_BASE;
    await ntfy.close();
    rmSync(tmpRoot, { recursive: true, force: true });
  }
}
