// Security v2 unit tests (offline: in-process fake ntfy, temp dirs inside cloud/, removed afterwards).
import { readFileSync, existsSync, mkdtempSync, rmSync, writeFileSync, readdirSync } from 'node:fs';
import path from 'node:path';
import { fileURLToPath } from 'node:url';
import {
  seal, open, selfSigned, openSelfSigned, kidOf, genEd25519, genX25519, b64u, unb64u, parse, fingerprintOf, normFingerprint,
} from './crypto2.mjs';
import { acceptEvent } from './gate.mjs';
import { startFakeNtfy } from './fakentfy.mjs';
import { loadCloudKeys, makeKeys, loadWorld } from './store.mjs';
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

  // fingerprints
  {
    const F = V.fingerprints;
    const vec = Object.entries(F).filter(([k]) => k !== '_');
    const allMatch = vec.every(([x, fp]) => fingerprintOf(K[x].pub) === fp);
    const fp = F.deviceSign;
    const spaced = fp.toUpperCase().match(/.{4}/g).join(' ');
    const norm = normFingerprint(spaced) === fp && normFingerprint(`  ${fp.slice(0, 20)}-${fp.slice(20)}\n`) === fp && normFingerprint(fp) === fp;
    const bad = [fp.slice(0, 63), fp + '0', '', null, 'zz'.repeat(32)].every((x) => normFingerprint(x) === null);
    ok(vec.length >= 1 && allMatch && norm && bad, 'fingerprint vectors', allMatch ? '' : vec.map(([x]) => `${x}=${fingerprintOf(K[x].pub)}`).join(' '));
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
  const { resetPairing } = await import('./reset-pairing.mjs');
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

    // pairing reset: the old code-based reset_request / reset_confirm are ignored completely
    {
      const R = env();
      await publishRaw(R.rt, register(devS, devE));
      await publishRaw(R.rt, websMsg(devS, [web()]));
      await runAt(R);
      const N = { s: genEd25519(), e: genX25519() };
      const files0 = readdirSync(R.dir).sort();
      const dev0 = readFileSync(path.join(R.dir, 'device.pub'), 'utf8');
      await publishRaw(R.rt, selfSigned({ type: 'reset_request', id: uuid(), ts: Date.now(), sign: N.s.pub, enc: N.e.pub }, N.s));
      await publishRaw(R.rt, selfSigned({ type: 'reset_confirm', id: uuid(), ts: Date.now(), sign: N.s.pub, enc: N.e.pub, code: 'ABCD-EFGH' }, N.s));
      // capture everything the run prints (default logger = console)
      const out = [];
      const orig = { log: console.log, error: console.error, warn: console.warn, info: console.info, so: process.stdout.write, se: process.stderr.write };
      const grab = (...a) => { out.push(a.map(String).join(' ')); };
      console.log = console.error = console.warn = console.info = grab;
      process.stdout.write = (c, ...r) => { out.push(String(c)); return true; };
      process.stderr.write = (c, ...r) => { out.push(String(c)); return true; };
      try {
        res = await runOnce({ cloudDir: R.dir, keys: cloud, rulesTopic: R.rt, eventsTopic: R.et, hebcalItems: [] });
      } finally {
        Object.assign(console, { log: orig.log, error: orig.error, warn: orig.warn, info: orig.info });
        process.stdout.write = orig.so;
        process.stderr.write = orig.se;
      }
      const text = out.join('\n');
      const st = (await world(R)).state;
      const codeLike = /\b[A-Z2-7]{4}-[A-Z2-7]{4}\b/.test(text) || /code|reset/i.test(text);
      const pending = Object.keys(st).some((k) => /pending|reset/i.test(k));
      ok(readFileSync(path.join(R.dir, 'device.pub'), 'utf8') === dev0 && JSON.stringify(readdirSync(R.dir).sort()) === JSON.stringify(files0) &&
        !pending && !codeLike && out.length > 0 && !res.rulesStats.reset && res.entries.length === 0,
      'reset request from the app is ignored', codeLike ? `output: ${text.slice(0, 300)}` : `files=${readdirSync(R.dir)} state=${Object.keys(st)}`);
    }

    // reset-pairing: invalid input
    {
      const I = env();
      await publishRaw(I.rt, register(devS, devE));
      await runAt(I);
      const files0 = readdirSync(I.dir).sort();
      const bad = ['', 'not a fingerprint', V.fingerprints.deviceSign.slice(0, 63), V.fingerprints.deviceSign + 'a', undefined];
      const errs = [];
      for (const fp of bad) {
        try { await resetPairing({ fingerprint: fp ?? '', cloudDir: I.dir, keys: cloud, log: () => {} }); errs.push('accepted'); } catch (e) { errs.push(e.name === 'Error' && /invalid fingerprint/.test(e.message) ? 'ok' : e.message); }
      }
      // CLI: exit 1, input not echoed, nothing changed
      const { spawnSync } = await import('node:child_process');
      const secretish = 'S3CRETvalue-not-hex-' + 'x'.repeat(10);
      const cli = spawnSync(process.execPath, [path.join(HERE, 'reset-pairing.mjs')], {
        env: { ...process.env, FINGERPRINT: secretish, CLOUD_DIR: I.dir, CLOUD_SIGN_PRIV: K.cloudSign.priv, CLOUD_ENC_PRIV: K.cloudEnc.priv, CLOUD_SIGN_PUB: K.cloudSign.pub, CLOUD_ENC_PUB: K.cloudEnc.pub },
        encoding: 'utf8',
      });
      const cliOut = (cli.stdout || '') + (cli.stderr || '');
      ok(errs.every((x) => x === 'ok') && cli.status === 1 && !cliOut.includes('S3CRET') && /invalid fingerprint/.test(cliOut) &&
        readDev(I)?.kid === V.kids.deviceSign && JSON.stringify(readdirSync(I.dir).sort()) === JSON.stringify(files0),
      'invalid fingerprint input rejected', `${errs.join(',')} exit=${cli.status} out=${cliOut.trim().slice(0, 120)}`);
    }

    // reset-pairing: a register with another fingerprint is rejected (even if it is the earliest)
    {
      const M = env();
      await publishRaw(M.rt, register(devS, devE));
      await publishRaw(M.rt, websMsg(devS, [web()]));
      await publishRaw(M.rt, rulesMsg(devS, [rule('keep')]));
      await runAt(M);
      await publishRaw(M.rt, register(attS, attE)); // foreign while a device is registered
      await runAt(M);
      const N = { s: genEd25519(), e: genX25519() };
      await resetPairing({ fingerprint: fingerprintOf(N.s.pub), cloudDir: M.dir, keys: cloud, log: () => {} });
      const pinned = !existsSync(path.join(M.dir, 'device.pub')) && existsSync(path.join(M.dir, 'expected-device.json'));
      await publishRaw(M.rt, register(attS, attE));
      await publishRaw(M.rt, register(devS, devE)); // the old device too
      res = await runAt(M);
      const errsA = res.entries.filter((x) => !x.ok).length; // attacker + old device: one each
      await publishRaw(M.rt, register(attS, attE));
      res = await runAt(M);
      const errsB = res.entries.filter((x) => !x.ok).length;
      const rw = readFileSync(path.join(M.dir, 'rules.enc'), 'utf8').trim();
      const oldDevOpen = open(rw, { [cloud.signKid]: cloud.sign.pub }, devE).reason;
      const oldWebOpen = open(rw, { [cloud.signKid]: cloud.sign.pub }, webE).reason;
      const wr = await world(M);
      ok(pinned && !existsSync(path.join(M.dir, 'device.pub')) && existsSync(path.join(M.dir, 'expected-device.json')) &&
        errsA === 2 && errsB === 0 && oldDevOpen === 'not-recipient' && oldWebOpen === 'not-recipient' && wr.rulesSet.rules[0]?.id === 'keep',
      'registration with non-matching fingerprint rejected', `pinned=${pinned} errs=${errsA}/${errsB} oldDev=${oldDevOpen} oldWeb=${oldWebOpen}`);
    }

    // reset-pairing: matching fingerprint accepted — register published BEFORE the reset, already passed by the cursor
    {
      const G = env();
      await publishRaw(G.rt, register(devS, devE));
      await publishRaw(G.rt, websMsg(devS, [web()]));
      await publishRaw(G.rt, rulesMsg(devS, [rule('keep')]));
      await runAt(G);
      const N = { s: genEd25519(), e: genX25519() }, X = { s: genEd25519(), e: genX25519() };
      await publishRaw(G.rt, register(X.s, X.e)); // non-matching first
      await publishRaw(G.rt, register(N.s, N.e)); // the new phone, before the reset
      res = await runAt(G); // both seen as foreign while the old device is registered; cursor moves past them
      const cursorMoved = (await world(G)).state.cursors.rules?.t > 0;
      const r = await resetPairing({ fingerprint: fingerprintOf(N.s.pub).toUpperCase().match(/.{4}/g).join(' '), cloudDir: G.dir, keys: cloud, log: () => {} });
      const ex = JSON.parse(readFileSync(path.join(G.dir, 'expected-device.json'), 'utf8'));
      const wj = JSON.parse(readFileSync(path.join(G.dir, 'webs.json'), 'utf8'));
      res = await runAt(G);
      const accepted = readDev(G)?.kid === kidOf(N.s.pub) && !existsSync(path.join(G.dir, 'expected-device.json'));
      // the new device's webs list (ts newer than 0) is accepted; old device's messages are untrusted now
      await publishRaw(G.rt, websMsg(N.s, [web()]));
      await publishRaw(G.rt, register(X.s, X.e));
      await publishRaw(G.rt, register(devS, devE));
      await tick();
      await publishRaw(G.rt, rulesMsg(devS, [rule('olddev')], Date.now() + 10));
      const res2 = await runAt(G);
      const wr = await world(G);
      const rw = readFileSync(path.join(G.dir, 'rules.enc'), 'utf8').trim();
      ok(cursorMoved && r.fingerprint === fingerprintOf(N.s.pub) && ex.fingerprint === r.fingerprint && Number.isFinite(ex.setAt) &&
        wj.ts === 0 && wj.webs.every((w) => w.revoked) && accepted && res.entries.some((h) => h.triggerLabel === 'הזיווג אופס') &&
        readDev(G)?.kid === kidOf(N.s.pub) && !existsSync(path.join(G.dir, 'expected-device.json')) &&
        wr.webs.webs.some((w) => !w.revoked) && !wr.rulesSet.rules.some((x) => x.id === 'olddev') && wr.rulesSet.rules[0]?.id === 'keep' &&
        open(rw, { [cloud.signKid]: cloud.sign.pub }, N.e).ok && open(rw, { [cloud.signKid]: cloud.sign.pub }, devE).reason === 'not-recipient' &&
        res2.entries.filter((x) => !x.ok).length === 0,
      'matching fingerprint registration accepted', `cursorMoved=${cursorMoved} accepted=${accepted} dev=${readDev(G)?.kid}`);
    }
  } finally {
    process.env.NTFY_BASE = prevBase;
    if (prevBase === undefined) delete process.env.NTFY_BASE;
    await ntfy.close();
    rmSync(tmpRoot, { recursive: true, force: true });
  }
}
