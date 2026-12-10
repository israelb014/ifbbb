# ifbbb — technical contract (shared by Android, web/Tauri, cloud worker)

Everything here is binding for all parts. User-facing text is Hebrew, RTL.

## Repo layout
```
android/            Kotlin + Compose app (package com.ibfix.ifbbb), Gradle wrapper inside
web/                Vite + vanilla TS (or Preact) PWA, built to web/dist, served at /ifbbb/app/
desktop/            Tauri v2 wrapper (src-tauri) loading the built web app
site/               Download page (static), served at /ifbbb/
cloud/              Node 20 worker (cloud/worker/*.mjs) + rules.enc, state.enc, history.enc
shared/catalog.json Trigger/action catalog (single source of truth, copied into Android assets and web)
shared/icons.json   Custom icons: name -> SVG path data, 24x24 viewBox, stroke icons
shared/templates.json 20 ready rules
shared/fonts/       Heebo variable font (OFL), bundled
.github/workflows/  release.yml (push main), cloud.yml (cron */5), keepalive.yml (monthly)
VERSION             current semver (written by CI)
```

## Secrets / build-time config
GitHub secrets: `IFBBB_KEY` (64 hex chars = 32 bytes), `IFBBB_RULES_TOPIC`, `IFBBB_EVENTS_TOPIC`,
`ANDROID_KEYSTORE_BASE64`, `ANDROID_KEYSTORE_PASSWORD`, `ANDROID_KEY_PASSWORD`, `ANDROID_KEY_ALIAS`,
`TAURI_SIGNING_PRIVATE_KEY`, `TAURI_SIGNING_PRIVATE_KEY_PASSWORD`.
Android reads them from env vars of the same names at Gradle time into `BuildConfig.IFBBB_KEY`,
`BuildConfig.RULES_TOPIC`, `BuildConfig.EVENTS_TOPIC` (empty strings when missing → app shows
"cloud not configured"). Version: Gradle reads env `IFBBB_VERSION` (default "0.0.0-dev") for versionName,
versionCode = major*10000 + minor*100 + patch (min 1). Signing from env `ANDROID_KEYSTORE_PATH` + passwords;
unsigned debug when missing. The web build contains NO key and NO topics.

## ntfy
Server `https://ntfy.sh`. Publish: `POST https://ntfy.sh/<topic>` with body. Read history:
`GET https://ntfy.sh/<topic>/json?poll=1&since=<id|unix_ts|all>`. Stream: `GET https://ntfy.sh/<topic>/json`
(newline-delimited JSON; events with `"event":"message"` carry `message`, `id`, `time`).
ntfy caches messages ~12h, so durable copies live in the repo (cloud/*.enc), readable via
`https://raw.githubusercontent.com/israelb014/ifbbb/main/cloud/<file>`.

## Encryption v1 (REMOVED in v2 — kept for history only; IFBBB_KEY no longer exists)
AES-256-GCM, key = hex-decoded IFBBB_KEY (32 bytes), random 12-byte IV, 128-bit tag.
Wire string: `"E1." + base64url_nopad(iv || ciphertext || tag)`. Plaintext = UTF-8 JSON.
Any ntfy message body not starting with `E1.` is a plain readable push.

## Pairing code (shown in Android: Settings > "חבר מכשיר", pasted in web/desktop)
`"IFBBB1-" + base64url_nopad(JSON {"k":"<hex key>","r":"<rules topic>","e":"<events topic>"})`.
Web stores it in localStorage `ifbbb.pair`. Android shows it as text + copy button + QR (optional).

## Rule JSON (Room entity mirrors it; export file = {"app":"ifbbb","v":1,"rules":[Rule...]})
```json
{
  "id": "uuid", "name": "string", "enabled": true,
  "trigger": {"type": "<trigger id from catalog>", "params": {"field": "value"}},
  "conditions": {
    "hoursFrom": "08:00" | null, "hoursTo": "22:00" | null,      // overnight ranges allowed
    "weekdays": [1,2,3,4,5,6,7] | null,                          // 1 = Sunday ... 7 = Saturday
    "wifiSsid": "string" | null, "batteryAbove": 30 | null, "cooldownMin": 10 | null
  },
  "actions": [{"type": "<action id>", "params": {"field": "value"}}],
  "createdAt": 0, "updatedAt": 0, "lastRunAt": null, "runCount": 0
}
```
All param values are strings in JSON (numbers/booleans encoded as strings, e.g. "30", "true";
weekdays field "1,2,3"; location "lat,lon,radiusMeters,label"). A rule is a CLOUD rule iff its trigger's
catalog entry has `"where":"cloud"`. Text params may contain ingredients `{{name}}`; replace with the
trigger's ingredient values at run time (unknown → empty string).

## Rules topic messages (encrypted)
```json
{"v":1,"type":"rules","ts":1733800000000,"from":"android|web|desktop",
 "rules":[Rule...only cloud rules...],
 "buttons":[{"id":"ruleId","name":"rule name"}]}   // phone Button-trigger rules, for web to fire
```
Every publisher always sends the COMPLETE set. Newest `ts` wins. Android publishes on every change of a
cloud rule or button rule, and once a day. Android and web also read the topic and adopt a newer set
(Android merges: replaces all its cloud rules with the set's rules, keeps phone rules). Web publishes when it
edits; the `buttons` list it re-sends is the last one it saw.

## Events topic messages
Encrypted (`E1.`) JSON, `type` one of:
- `{"type":"fire","id":"uuid","ts":ms,"ruleId":"...","ruleName":"...","trigger":"weather",
   "ingredients":{"temperature":"21"},"actions":[Action...]}` — published by the cloud worker when a
   cloud rule fires. `actions` = the rule's actions EXCEPT `ntfy_push` (already done by the cloud).
   Android runs these actions locally (checking wifi/battery conditions) and logs history.
- `{"type":"button","id":"uuid","ts":ms,"ruleId":"...","from":"web"}` — web/desktop asks the phone to run
   a Button rule.
- `{"type":"history","id":"uuid","ts":ms,"entry":HistoryEntry}` — every run on any device is published
   so the web can show all history. Cloud worker also emits these for its own runs and errors.
Readable plain pushes (ntfy headers `Title`, `Tags`, optional `Attach` image URL, `Click`): produced by the
`ntfy_push` action (cloud or phone). Android shows plain messages as a system notification unless header
tag `src-<deviceId>` equals its own device id (phone publishes with `Tags: src-<deviceId>`).

HistoryEntry:
```json
{"id":"uuid","ts":ms,"ruleId":"...","ruleName":"...","device":"android|cloud|web",
 "trigger":"<trigger id>","triggerLabel":"Hebrew label","actions":["Hebrew action label", ...],
 "ok":true,"error":null|"text","test":false}
```
Cloud worker errors not tied to a rule use ruleId "" and ruleName "ענן".

## Cloud files (committed by the worker, encrypted with the same E1 format, whole file = one E1 string)
- `cloud/rules.enc` → `{"v":1,"type":"rules","ts":...,"rules":[...],"buttons":[...]}` (latest adopted set)
- `cloud/state.enc` → `{"lastRulesMsgId":"...","lastEventsMsgId":"...","rules":{"<ruleId>":{...per-rule state, "lastFiredAt":ms}}}`
- `cloud/history.enc` → `{"entries":[HistoryEntry... newest first, max 500]}` (worker also collects
  `history` messages seen on the events topic, dedup by id)

## Cloud timing
Worker runs every 5 min via cron (GitHub may delay). UI must say: "טריגרים בענן עשויים לפעול באיחור של עד כ־15 דקות".
Time-based cloud triggers fire on the first run at/after the target time (window 60 min), once per day/event,
in Asia/Jerusalem time.

## Version / auto update
Release assets (exact names, the updaters depend on them):
`ifbbb.apk`, `ifbbb-setup.exe` (+ `.sig`), `ifbbb.AppImage` (+ `.sig`), `ifbbb.deb`, `latest.json` (Tauri updater),
`version.json` = `{"version":"1.2.3","notes":"...","date":"ISO"}`.
Android: GET `https://api.github.com/repos/israelb014/ifbbb/releases/latest`, compare `tag_name` (vX.Y.Z) with
BuildConfig.VERSION_NAME, download asset `ifbbb.apk`, open installer via FileProvider.
Tauri updater endpoint: `https://github.com/israelb014/ifbbb/releases/latest/download/latest.json`.

## Design tokens (same on all platforms)
Dark (default): bg #0B0D12, surface #151922, surface2 #1D2330, text #F4F6FB, muted #9AA3B5, accent #6C8CFF.
Light: bg #F5F6FA, surface #FFFFFF, surface2 #EEF0F6, text #10131A, muted #5C6475, accent #3D5CFF.
Corner radius 22dp/px everywhere for cards and tiles (buttons: full pill). Radial glow: accent at 18% alpha,
top-center, radius ~70% of width. Font: Heebo (bundled variable font), titles 800 weight, body 500.
Success #2FD27A, error #FF5A6A, warning #FFB547. Category colors are in catalog.json.
Icons: shared/icons.json only (stroke 2, round caps/joins, no fill unless the entry says "fill":true).
No emoji anywhere in UI. App icon: bold "if" monogram on accent gradient.


# Security v2 (BINDING — supersedes the v1 encryption, pairing code and message formats above)

Reference implementation: `cloud/worker/crypto2.mjs`. Cross-platform vectors: `shared/testvectors/v2.json`
(every platform MUST pass all of them in its unit tests). Cloud PUBLIC keys: `shared/cloud-keys.json`
(`sign` Ed25519, `enc` X25519, base64url raw 32 bytes). Cloud private keys only in GitHub secrets
`CLOUD_SIGN_PRIV`, `CLOUD_ENC_PRIV`. Nothing secret is embedded in any build. Topics are still injected
(`IFBBB_RULES_TOPIC`, `IFBBB_EVENTS_TOPIC`) but are not secrets anymore.

## Primitives
- Keys: raw 32-byte Ed25519 / X25519, base64url without padding. kid = hex(first 8 bytes of SHA-256(raw pub)).
- Sealed message: `"E2." + b64u(JSON body) + "." + b64u(Ed25519 sig over the ASCII bytes of "E2." + b64u(JSON body))`
  body = `{"v":2,"kid":<signer kid>,"iv":b64u(12),"ct":b64u(ciphertext||tag16),"rcpt":[{"kid","epk","iv","wk"}]}`.
  Content key K = random 32 bytes; ct = AES-256-GCM(K, iv, UTF-8 JSON plaintext, AAD = ASCII "ifbbb2").
  Per recipient X25519 pub R: ephemeral X25519 e; s = X25519(e, R); kek = HKDF-SHA256(ikm=s, salt=epk_raw||R_raw,
  info="ifbbb2-wrap", 32 bytes); wk = AES-256-GCM(kek, riv, K, AAD "ifbbb2").
- Open = look up signer by kid in the caller's TRUSTED map → verify signature FIRST → find my rcpt by my enc kid →
  unwrap K → decrypt. Failure reasons: format, version, untrusted-signer, kid-mismatch, bad-signature, not-recipient, decrypt.
- Self-signed plain message: `"S2." + b64u(JSON) + "." + b64u(sig over ASCII of "S2." + b64u(JSON))`, verified with the
  `sign` key carried inside the JSON. Used only for register / reset messages.
- Every plaintext object has `"id"` (uuid) and `"ts"` (ms epoch).

## Actors and keys
- cloud: Ed25519 + X25519 (GitHub secrets). Public keys baked into Android (BuildConfig CLOUD_SIGN_PUB/CLOUD_ENC_PUB,
  read by Gradle from shared/cloud-keys.json) and web (imported from shared/cloud-keys.json).
- device (the Android phone): Ed25519 + X25519 generated on first launch. Private keys never leave the phone; stored
  wrapped (AES-256-GCM) by a non-exportable AES key in AndroidKeyStore (alias "ifbbb_wrap"). (Curve25519 keys are not
  available in AndroidKeyStore below API 33, minSdk is 29, so the 25519 keys are generated with BouncyCastle and
  sealed by the Keystore key.)
- web (each paired browser/desktop): its OWN Ed25519 + X25519 keypair, generated by the phone when the user opens
  "חבר מכשיר" (a fresh pair each time), delivered only inside the pairing code. The phone keeps only the web PUBLIC keys.

## Pairing code v2 (Android Settings > "חבר מכשיר" → paste in web/desktop)
`"IFBBB2-" + b64u(JSON {"r":rulesTopic,"e":eventsTopic,"n":"<web name>","ws":webSignPriv,"wsp":webSignPub,
"we":webEncPriv,"wep":webEncPub,"ds":deviceSignPub,"de":deviceEncPub})`. Web stores it in localStorage "ifbbb.pair2"
(drop any old "ifbbb.pair"). Cloud keys come from the web build, never from the code.
The phone, when creating the code, adds the web to its list and publishes a `webs` message (below). The phone's
connected-computers list shows each web (name, date) with "בטל" → marks revoked and republishes `webs`.

## Rules topic messages
- `register` (S2, self-signed): `{"type":"register","id","ts","sign":deviceSignPub,"enc":deviceEncPub}`. The phone
  publishes it on first launch and on every service start until `cloud/device.pub` (raw.githubusercontent) shows its kid.
  CLOUD (trust on first use): if `cloud/device.pub` does not exist, accept the EARLIEST valid register message
  (by ntfy time, then ts) and commit `cloud/device.pub` = `{"sign","enc","kid","registeredAt"}`. If it exists, every
  register is ignored (same key → silent no-op; different key → one history error "ניסיון רישום מכשיר נוסף נדחה").
- `rules` (E2): plaintext `{"v":2,"type":"rules","id","ts","from","rules":[...cloud rules],"buttons":[...]}`, signed by
  the device or an active web; recipients = cloud enc + device enc + every active web enc.
  CLOUD accepts only if signer is the registered device or an active (not revoked) web in webs.json; newest ts wins.
  Phone adopts a newer set only if signed by an active web it registered itself. Web adopts sets signed by device,
  cloud, or itself.
- `webs` (E2, signed by DEVICE only, recipients cloud + device): `{"type":"webs","id","ts","webs":[{"kid":<web sign kid>,
  "sign","enc","name","addedAt","revoked":false}]}` — full list, newest ts wins. Cloud commits it as `cloud/webs.json`
  (plaintext public keys). Revoked webs are no longer trusted signers or recipients anywhere.
- `reset_request` (S2, self-signed by the NEW device key): `{"type":"reset_request","id","ts","sign","enc"}`.
- `reset_confirm` (S2, self-signed by the same new key): `{"type":"reset_confirm","id","ts","sign","enc","code"}`.
- `unregister` (E2, signed by the REGISTERED device, recipients cloud): `{"type":"unregister","id","ts"}`. Cloud accepts it
  only if the signer is the currently registered device and `ts` > the registration's ts; it then deletes `cloud/device.pub`
  and `cloud/webs.json` and clears the rules (back to "no device": the next valid `register` wins). Used by the e2e test.

## Pairing reset ("אפס זיווג" in the app, for a reinstall)
1. App (Settings > "אפס זיווג") publishes `reset_request` with its current keys and shows its device kid + steps:
   GitHub → Actions → "pairing-reset" → Run workflow → open the run log → copy the code shown for your kid.
2. Workflow `.github/workflows/pairing-reset.yml` (workflow_dispatch only — only the repo owner can run it) runs
   `node cloud/worker/reset.mjs`: polls the rules topic up to 10 min for `reset_request` messages with ts in the last
   30 min. If exactly ONE distinct kid requested: code = first 8 chars of base32(HMAC-SHA256(key=CLOUD_SIGN_PRIV raw,
   "ifbbb-reset|"+kid+"|"+armedAt)) formatted XXXX-XXXX, printed in the log next to the kid; pending
   `{kid,sign,enc,armedAt,expires=armedAt+30min}` stored in state. If more than one kid → print a warning, no code.
   Then it keeps polling (up to 15 min total) for `reset_confirm`.
   The log is public (public repo) — that is why the code is bound to the requesting key: a confirm is accepted only
   if its `sign` kid == pending kid, the self-signature verifies, the code matches, and not expired.
3. App: user pastes the code → publishes `reset_confirm`. Accepted (by reset.mjs or by the regular cloud run) →
   `cloud/device.pub` replaced, all webs revoked, rules kept, history entry "הזיווג אופס". App polls device.pub until its kid appears.

## Events topic messages
- `fire` (E2, signed by CLOUD, recipients device + active webs): `{"type":"fire","id","ts","ruleId","ruleName",
  "trigger","ingredients","actions"}`. PHONE executes actions ONLY if: signer == cloud signing key, |now − ts| ≤ 30 min
  (future skew allowed: 2 min), and `id` never seen before (persisted seen-id set, kept ≥ 24 h). Anything else is dropped
  (logged locally as rejected, never executed).
- `button` (E2, signed by an ACTIVE web, recipients device): `{"type":"button","id","ts","ruleId","from"}`.
  Same freshness + replay rules; signer must be an active web in the phone's own list.
- `history` (E2, signed by device/cloud/web, recipients cloud + device + active webs): `{"type":"history","id","ts","entry"}`.
  Display only.
- Plain (non E2/S2) ntfy messages = readable pushes: displayed as notifications ONLY, never parsed for actions.

## Cloud files
- `cloud/device.pub` (plaintext JSON), `cloud/webs.json` (plaintext JSON, public keys only).
- `cloud/rules.enc` (E2 signed by cloud, recipients cloud + device + active webs) = the adopted rules plaintext.
- `cloud/history.enc` (E2 signed by cloud, same recipients) = `{"entries":[...]}`.
- `cloud/state.enc` (E2 signed by cloud, recipient cloud only).
- v1 files (E1) are discarded on first v2 run.
