# CLINE Issues Audit — V2m (V2RayNG fork)

Generated: **2026-12-12** · Scope: read-only audit of `D:/V2m/V2rayNG` @ v3.0.0 (746), appId `com.v2m.app`
Inputs: `CLINE_ARCHITECTURE.md` (navigation), `CORE_CAPABILITY_AUDIT.md`, `issues_analysis.md`,
`ISSUES_ANALYSIS_FULL.md`, `VLESS_DNS_ANALYSIS.md`, `VLESS_DNS_FIX_REPORT.md` + current code.
No source file was modified. Only these five files were written:
`CLINE_ISSUES_AUDIT.md`, `CLINE_PHASE1_CRITICAL.md`, `CLINE_PHASE2_HIGH.md`, `CLINE_PHASE3_MEDIUM.md`, `CLINE_PHASE4_LOW.md`.

**Rules applied:** severity follows the rubric + one adjustment rule per finding (E1..E7, stated inline).
Every finding carries `file:line` evidence. Unproven hypotheses live in **Appendix C**, not in the tables.
Old-document claims are adjudicated per file:line in **Appendix B** (confirmed / refuted / stale).

---

## 0. Dashboard

| Tier | Count | Confirmed by code | Needs device confirmation |
|---|---|---|---|
| **Critical** (phase 1) | 6 | 5 | 1 (CR-04) |
| **High** (phase 2) | 10 | 9 | 1 (HI-06) |
| **Medium** (phase 3) | 18 | 18 | 0 |
| **Low** (phase 4) | 15 | 15 | 0 |
| **Total** | **49** | 47 | 2 |

### Per category × tier

| Category | CR | HI | ME | LO | Total |
|---|---|---|---|---|---|
| DNS | 0 | 2 | 3 | 0 | 5 |
| TUN/LIFECYCLE | 1 | 4 | 1 | 0 | 6 |
| AETHER | 1 | 0 | 0 | 0 | 1 |
| ROUTING | 1 | 0 | 1 | 0 | 2 |
| STORAGE | 1 | 1 | 3 | 0 | 5 |
| IMPORT/FMT | 1 | 0 | 2 | 0 | 3 |
| SUBSCRIPTION | 0 | 1 | 1 | 0 | 2 |
| SECURITY/IPC | 1 | 1 | 1 | 0 | 3 |
| UI/STATE | 0 | 1 | 3 | 2 | 6 |
| BACKGROUND | 0 | 0 | 0 | 0 | 0 |
| ROOT | 0 | 0 | 1 | 0 | 1 |
| DIALER | 0 | 0 | 1 | 0 | 1 |
| PERF | 0 | 0 | 1 | 0 | 1 |
| CODE-HEALTH | 0 | 0 | 0 | 9 | 9 |
| TEST | 0 | 0 | 0 | 2 | 2 |
| I18N | 0 | 0 | 0 | 1 | 1 |
| DOC | 0 | 0 | 0 | 1 | 1 |
| **Total** | **6** | **10** | **18** | **15** | **49** |

### Coverage guarantee

All 31 rows of `CLINE_ARCHITECTURE.md` §1.1 carry a depth label in **Appendix A**
(deep / medium / scan / skipped+reason) and a finding count. No package is unlabelled.

---

## 1. Critical findings (phase 1)

**Phase-1 status (branch `fix/phase1-critical`, 2026-12-12):** see `CLINE_PHASE1_REPORT.md` for evidence, diffs and
tests. IDs are unchanged; nothing was renumbered.

| ID | Status | Commit | Note |
|---|---|---|---|
| CR-01 | **fixed** | `8a8e735` | external import is additive; JVM test `UrlSchemeImportTest`; device step pending |
| CR-02 | **fixed** | `e5b65b8` | token-guarded Tasker receiver (no signature permission); `TaskerBundleTest`; device step pending |
| CR-03 | **fixed** | `3a22c42` | portable `BackupEnvelope` + passphrase + honest restore/legacy gate; `BackupEnvelopeTest`; two-device step pending |
| CR-04 | **device-pending** | `765deee` | route plan + `::/0` + block rule implemented; `VpnRoutePlanTest`; needs the C-01 operator probe |
| CR-05 | **fixed** | `cb80bd8` | unified builder is the default, legacy opt-in and capability-gated; `LegacyVlessConfigTest` + snapshots |
| CR-06 | **device-pending** | `8879cc5` | PID file + `/proc` scan + explicit port message; `AetherPidFileTest`; needs `force-stop` probe |
| ME-13 (dep) | **fixed** | `a731014` | `LogUtil.redactUri()` at all credential-bearing call sites; `LogRedactionTest` |

New finding registered during phase 1: **ME-17** (capability verdicts are not tied to the core version) — see §3.

### CR-01 — An external `v2rayng://` link or `SEND` replaces the default server group and deletes its payloads

* **Severity:** Critical — CR-DATA (data loss without recovery) + CR-SEC (profile injection from outside).
  Rule **E3** (loss without recovery ⇒ Critical). Probability: **رایج** for the `SEND` path (users share a
  link to the app expecting "add"), **نادر** for a malicious third-party link.
* **Category:** IMPORT/FMT
* **Files:** `ui/UrlSchemeActivity.kt:33-44` (`install-config`/`install-sub` → `parseUri`), `:65-88`
  (`AngConfigManager.importBatchConfig(decodedUrl, "", false)`), `handler/AngConfigManager.kt:186-209`,
  `handler/MmkvManager.kt` `saveServerProfiles(..., append=false)` (payload write → index publish →
  `removeProfilePayloads`), `ui/main/MainViewModel.kt:396-400` (in-app import uses `append=true`).
* **Root cause (trace):**
  1. `UrlSchemeActivity` is exported (manifest `:194-212`) with `VIEW v2rayng://` and `SEND text/plain`.
  2. It passes `subid = ""` (⇒ `DEFAULT_SUBSCRIPTION_ID`) and **`append = false`**.
  3. `saveServerProfiles(append=false)` treats the current list as `replacedServers` and publishes a list
     containing only the imported profiles; then `removeProfilePayloads()` deletes every replaced payload
     that no other group references.
  4. No confirmation, no "add vs replace" choice, no undo.
* **Reproduction:** 20 hand-added servers in the default group → share a `vless://…` link to V2m →
  the list becomes exactly 1 server; the 20 payloads are gone. Expected: 21 servers.
* **Evidence:** `MainViewModel:400` uses `append=true`; `UrlSchemeActivity:79` uses `false`;
  `MmkvManager.saveServerProfiles` only computes `replacedServers` when `append == false`.
* **Verdict:** **confirmed by code**.
* **Fix direction:** make the external path additive, or import into a dedicated "Imported" group; require
  explicit confirmation before any replace; keep the previous list for undo.
* **Acceptance:** opening `v2rayng://install-config?url=…` with 20 existing servers yields 21 and no payload
  key is removed.
* **Blast radius:** medium — `UrlSchemeActivity`, `AngConfigManager`, `MmkvManager`, default group.
* **Test:** JVM (fake store: `importBatchConfig(payload, "", append=false)` must not shrink the index) +
  device (share a link to the app).
* **Dependencies:** none.

### CR-02 — `TaskerReceiver` lets any installed app start, stop or switch the tunnel

* **Severity:** Critical — CR-SEC (exported component, no guard); the consequence is a forced traffic leak
  (tunnel off ⇒ direct browsing). Rules **E1 + E7** ⇒ Critical. Probability: **نادر** (needs a second app),
  impact **total**.
* **Category:** SECURITY/IPC
* **Files:** `AndroidManifest.xml:343-351` (`android:exported="true"`, `FIRE_SETTING` filter, no
  `android:permission`), `receiver/TaskerReceiver.kt:21-41`, `core/LauncherManager.kt:39-52`
  (`startService(context, guid)` also persists `setSelectServer(guid)`).
* **Root cause:** `com.twofortyfouram.locale.intent.action.FIRE_SETTING` is an ordinary broadcast action; the
  receiver performs no caller check and the manifest attaches no permission, although the app already
  declares the signature-level `<pkg>.permission.INTERNAL` (`AppConfig:PERMISSION_INTERNAL`, manifest `:42-46`).
* **Reproduction:** `adb shell am broadcast -a com.twofortyfouram.locale.intent.action.FIRE_SETTING -n
  com.v2m.app/.receiver.TaskerReceiver …` (or any third-party app) → tunnel stops, UI flips to disconnected,
  no explanation.
* **Evidence:** manifest block above; `TaskerReceiver.onReceive` has no `Binder.getCallingUid()` /
  `checkCallingPermission` guard.
* **Verdict:** **confirmed by code**.
* **Fix direction:** require `<pkg>.permission.INTERNAL` on the receiver and validate the sender; keep
  `TaskerActivity` exported (it only edits the bundle).
* **Acceptance:** a broadcast from a differently-signed package is rejected (permission denial logged);
  same-signature automation still works.
* **Blast radius:** low (manifest + one receiver).
* **Test:** device-only (second APK) + JVM test for the bundle parser.
* **Dependencies:** none; batch with CR-01 (both exported-surface fixes).

### CR-03 — Keystore-encrypted payloads make backups non-portable; restore reports success and every profile is silently dropped

* **Severity:** Critical — CR-DATA (loss without recovery). Rule **E3**. Probability: **رایج**
  (every device migration through the app's own WebDAV/zip backup).
* **Category:** STORAGE
* **Files:** `handler/MmkvManager.kt:107-117` (`encodeSecure`/`decodeSecure`), `util/SecretCipher.kt:44-60`
  (plaintext fallback), `:65-84` (`decryptOrSelf` returns **`""`** on failure),
  `ui/backup/BackupViewModel.kt:176` (`MMKV.backupAllToDirectory`), `:188-199`
  (`MMKV.restoreAllFromDirectory` → `return count > 0`), `res/xml/data_extraction_rules.xml:10-25`.
* **Root cause (trace):**
  1. Profiles, raw custom configs, subscriptions and the WebDAV config are stored as
     `enc1:<base64(iv||GCM)>` under a **non-exportable** Keystore key (`SecretCipher.secretKey()`).
  2. `MMKV.backupAllToDirectory` copies those ciphertexts verbatim into the backup zip.
  3. On a new device (or after "clear credentials") the key is absent → decryption throws →
     `return ""`.
  4. `decodeServerConfig` → `JsonUtil.fromJson("")` → `null`: the profile simply does not exist.
  5. `performRestore` returns `true` (it counts restored **files**, not readable profiles) and the UI says
     "success".
* **Reproduction:** device A: WebDAV backup; device B (fresh install): restore → "success", empty server list,
  empty subscriptions, WebDAV settings gone, logcat `SecretCipher: decryption failed, value dropped`.
* **Evidence:** `SecretCipher.kt:80-83`, `BackupViewModel.kt:195-199`, `SecretCipher.kt:41-42`.
* **Verdict:** **confirmed by code** (deterministic across devices).
* **Fix direction:** keep at-rest encryption but make the *backup* a versioned portable envelope
  (profiles/subscriptions/WebDAV as JSON, optional passphrase, explicit secret warning); on restore, count
  readable items and fail loudly instead of returning success.
* **Acceptance:** a backup from device A restores on device B with identical profile count; an unreadable
  legacy bundle reports "0/N readable" and does not overwrite.
* **Blast radius:** high — storage, backup UI, WebDAV, subscription restore.
* **Test:** JVM (`BackupEnvelope` codec) + device (two emulators).
* **Dependencies:** after CR-01 (same import/restore surface).

### CR-04 — With IPv6 turned off (the default) nothing captures or blocks IPv6, so IPv6 traffic can leave the device outside the tunnel

* **Severity:** Critical — CR-LEAK (real traffic outside the tunnel). Rule **E1** (leak ⇒ Critical regardless
  of probability). Probability: **رایج** on operators handing out working IPv6; **نادر** where IPv6 is broken.
  **[نیازمند تأیید دستگاه]** — the code path is confirmed, the platform result (bypass vs. hard failure) must
  be observed once per operator.
* **Category:** TUN/LIFECYCLE
* **Files:** `service/CoreVpnService.kt:253-295` (`addAddress(v4, 30)`, `addRoute("0.0.0.0", 0)`, IPv6
  address/route only inside `if (PREF_IPV6_ENABLED == true)`), `service/TProxyService.kt:76-78` (HEV emits
  `ipv6:` only under the same pref), `core/CoreConfigManager.kt:987-1066` (no IPv6-blocking rule),
  `AndroidManifest.xml` (`SUPPORTS_ALWAYS_ON` only; no lockdown).
* **Root cause:** with the pref off the VPN network is IPv4-only: no `::/0` route, no IPv6 address, no
  `allowFamily`/blackhole rule. Android then has no VPN route for the IPv6 family, so IPv6 sockets either fail
  or follow the underlying network depending on OEM/operator — and nothing in the app observes or blocks that
  family. Root mode already does it correctly (`AppConfig.ROOT_TUN_ADDR_V4`, `RootProxyManager.kt:416-420`
  IPv6 blackhole), i.e. the intended fail-closed behaviour that the VPN path lacks.
* **Reproduction:** operator with native IPv6 → keep the default (IPv6 off) → start VPN → open an AAAA-only
  host: the request either fails (`ENETUNREACH`) or completes **without** the proxy (compare the exit IP with
  the tunnel's). Expected: blocked or tunnelled.
* **Evidence:** `CoreVpnService.kt:272-280` is the only IPv6 touch-point in the VPN builder; no `::/0` and no
  block rule exists elsewhere.
* **Verdict:** **confirmed by code**; leak-vs-fail needs **device confirmation** (Appendix C, C-01).
* **Fix direction:** when IPv6 is off, add `builder.addRoute("::", 0)` so IPv6 is captured and dropped by the
  core instead of escaping (or add an IPv6 blackhole rule to the generated config); mirror it in the HEV YAML.
* **Acceptance:** with IPv6 off, an IPv6 attempt is captured (core log shows the inbound) or rejected by the
  device, never completed outside the tunnel; with IPv6 on it works through the tunnel.
* **Blast radius:** medium — VPN builder, HEV YAML, possibly config builder.
* **Test:** device-only (IPv6-capable operator + IPv4-only operator) + JVM test on an extracted
  builder-options helper.
* **Dependencies:** HI-06 (same TUN/underlying-network contract) — do CR-04 first.

### CR-05 — The legacy VLESS+TLS builder bypasses the capability gate and every user setting; a core that rejects the unproven enum makes those profiles permanently unstartable

* **Severity:** Critical — CR-DEAD (connection dead, no automatic recovery). Rule **E2**. The gate bypass is
  confirmed by code; the trigger is exactly the scenario the gate exists for. Probability: **رایج** for
  VLESS+TLS+ws/xhttp (the dominant Iranian profile type) **if** the core rejects the enum —
  **[نیازمند تأیید دستگاه]** for that half.
* **Category:** ROUTING (config path) / DNS
* **Files:** `core/CoreConfigManager.kt:142-150` (`isCustomVlessTlsProfile`, gated by
  `PREF_LEGACY_CUSTOM_VLESS` default **true**), `:216-223` (hardcoded `https://1.1.1.1/dns-query` +
  **unconditional** `addProperty("queryStrategy", …)`), `:458-563` (`buildCustomRouting`: fixed rules, ignores
  `PREF_ROUTING_RULESET`), `:355-452` (`buildCustomProxyOutbound`: fixed ALPN/ciphers, no `sockopt`
  keep-alive, no fragment/mux, no `allowUdp443`), `core/CoreServiceManager.kt:243-298` (two-attempt
  fallback), `core/CoreConfigCapabilities.kt:27-34`.
* **Root cause (trace):**
  1. `isCustomVlessTlsProfile()` is true for VLESS+TLS+ws/httpupgrade/xhttp, and
     `buildCustomVlessTlsConfig()` returns hand-written JSON immediately (`:64-70`).
  2. That JSON contains `"queryStrategy"` **without** consulting `CoreConfigCapabilities` (compare
     `configureDns` → `dnsQueryStrategy()`, `:1284-1289`).
  3. If the core rejects the enum, `startLoop` leaves `isRunning == false`; the fallback marks it unsupported
     and rebuilds — the rebuild still contains the field, so attempt 2 fails and
     `error("Core failed to start")` is surfaced. The gate can never succeed on this path.
  4. The same builder also ignores routing rulesets, DNS preferences, mux/fragment/keep-alive, fingerprint,
     and hardcodes `routeOnly=false` (`:299`).
* **Reproduction:** keep the default switch, select a VLESS+TLS+ws profile on a build that rejects
  `queryStrategy` → connect → two attempts then "start failure", forever. Independently: add a rule
  "block example.com" → connect the same profile → the rule is absent from the running config.
* **Evidence:** `:221` (unconditional) vs `:1285` (gated); static `:458-563`;
  `CoreServiceManager.kt:273-295` (retry depends on the key being present in the rebuilt JSON).
* **Verdict:** **confirmed by code**; "core rejects" half device-pending (Appendix C, C-02).
* **Fix direction:** retire the legacy path (route VLESS+TLS through the unified builder, as
  `VLESS_DNS_FIX_REPORT.md` B5 planned) or make it consult `CoreConfigCapabilities` and delegate
  routing/DNS to the shared builders; keep the one-release switch.
* **Acceptance:** with the capability marked unsupported, a VLESS+TLS+ws profile starts (field omitted) and
  the generated JSON contains the user's routing rules and DNS settings.
* **Blast radius:** high — every VLESS+TLS profile.
* **Test:** JVM snapshot with `CoreSettingsSource` fake: build the legacy shape with capability
  supported/unsupported and assert presence/absence of the field; assert a user rule reaches `routing.rules`.
* **Dependencies:** none; add the snapshot test before touching the builder.

### CR-06 — An Aether child process survives daemon death and keeps 127.0.0.1:1819/1820; nothing can kill it, so every later Aether start fails until reboot

* **Severity:** Critical — CR-DEAD (Aether profiles dead, no automatic recovery). Rule **E2**. Probability:
  **نادر** (needs daemon death while Aether runs: crash, OEM killer, force-stop) with **total** impact for
  Aether users.
* **Category:** AETHER
* **Files:** `core/AetherCoreManager.kt:47-55` (only a `Process` handle + `runningIdentity`; lost on process
  death), `:75-133` (`ensureStarted`: `stopLocked()` only knows the in-process handle; new binary fails to bind
  → exits), `:163-188` (`awaitListeners`: checks `target.isAlive`, then any listener on the port),
  `:138-155` (`stopLocked`: destroy/waitFor/destroyForcibly on that handle only),
  `core/CoreServiceManager.kt:218-234` (start aborted on failure).
* **Root cause (trace):**
  1. `libaether.so` is spawned with `ProcessBuilder` from the daemon; Android does not associate it with the
     app's process record.
  2. If the daemon dies (or `force-stop`), the child is reparented and keeps its listening socket.
  3. The new daemon has `process == null`; `ensureStarted` spawns a second core which cannot bind the port and
     exits; `awaitListeners` sees `!isAlive` → returns false → `CoreServiceManager.ensureAetherCore()` throws
     `"Aether core did not start"`.
  4. Nothing enumerates/kills by port or argv, so the orphan is never reaped.
* **Reproduction:** start an Aether profile → `adb shell am force-stop com.v2m.app` → reopen, start again →
  "Aether core did not start" every time; only a reboot or manual `kill` of the orphan restores it.
* **Evidence:** `AetherCoreManager` holds no PID file / no `pkill` fallback; `stop()` is a no-op after respawn.
* **Verdict:** **confirmed by code** (orphan survival is standard Android behaviour for ProcessBuilder children).
* **Fix direction:** persist the child PID + argv hash to a file on start; on `ensureStarted`/`initCoreEnv`,
  verify that PID is alive **and** is `libaether.so`; kill stale PIDs (and any listener on 1819/1820 owned by
  the same UID) before spawning; treat an already-listening port with no PID as "unknown owner" and abort with
  an actionable message.
* **Acceptance:** after `force-stop` + relaunch, the first Aether start succeeds (orphan reaped or reused) and
  a second `force-stop` leaves no listener on 1819.
* **Blast radius:** medium — Aether only.
* **Test:** device-only (`ps -A | grep libaether`, `ss -ltnp`) + JVM test for the PID-file parser.
* **Dependencies:** HI-08/HI-09 unaffected; independent.

---

## 2. High findings (phase 2)

**Phase-2 status (branch `fix/phase2-high`, 2026-12-12):** see `CLINE_PHASE2_REPORT.md` for roots, diffs, tests and
remaining risks. IDs unchanged.

| ID | Status | Commit | Note |
|---|---|---|---|
| HI-01 | **fixed** | `ce60645` | worker owns the update; `lastUpdated` only on success; error row; retry capped at 5 with backoff |
| HI-02 | **fixed** | `eae4c36` | prepare→swap reload (build outside `coreLock`, 3 s watchdog, generation supersede); H-16 backoff fix |
| HI-03 | **fixed** | `eae4c36` | verified stop (20 × 100 ms); TUN kept open when the core survives; `FAILED` state |
| HI-10 | **fixed** | `eae4c36` | restart generation; a stop in the window cancels the queued start |
| HI-07 | **fixed** | `eae4c36` | `ServiceHandle` strong reference; `SoftReference` removed |
| HI-08 | **fixed** | `d80065f` | `http-local` always loopback; partial SOCKS credentials force loopback |
| HI-09 | **fixed** | `d51b9e5` | `migration_version` + `routing_rulesets_initialised` under the MMKV lock; empty ruleset stays empty |
| HI-05 | **fixed** | `d80065f` | resolver hostname bootstrap with bogon validation; hijack gated when unpinned |
| HI-04 | **fixed** | `d80065f` | only validated addresses are pinned; last-good cache (24 h); otherwise the domain stays as-is |
| HI-06 | **device-pending** | `6b47629` | `NOT_VPN` request + `TRANSPORT_VPN` guard; C-03 probe pending (escalates to Critical if it confirms adoption) |

New Low findings registered during phase 2 (not fixed, per scope): **LO-13**, **LO-14** — see §4.

### HI-01 — The subscription worker stamps `lastUpdated` and returns success *before* updating; failures are invisible and retried only two hours later

* **Severity:** High — loses auto-update on Iranian networks (workaround: manual "update all").
  Rule **E5** (routine scenario) + E2 partial. Probability: **رایج**.
* **Category:** SUBSCRIPTION
* **Files:** `handler/SubscriptionUpdater.kt:164-186` (`doWork()` → `updateLastUpdatedAndReschedule(...)` →
  `Result.success()`), `:85-90` (stamps `lastUpdated = now` before any fetch), `:116-117` (interval hardcoded
  120 min), `handler/AngConfigManager.kt:502-549` (the real fetch/parse + failure returns nobody consumes).
* **Root cause:** the worker only *schedules* the update service and records success immediately.
  `updateLastUpdatedAndReschedule()` runs at the top of `doWork()`, long before
  `SubscriptionUpdateService` fetches anything, so a failed fetch (blocked host, 403, captive portal) is
  indistinguishable from success: the UI says "updated just now" and the next attempt waits another 2 h.
* **Reproduction:** block the subscription host → the subscription stops updating while `lastUpdated` keeps
  moving; the user notices only when a node dies.
* **Evidence:** `doWork()` body (no result inspection) + `AngConfigManager` failure counters.
* **Verdict:** **confirmed by code**.
* **Fix direction:** move `lastUpdated`/rescheduling into the update result callback; return `Result.retry()`
  with backoff; persist and show `lastFailure`/`lastError`.
* **Acceptance:** a failing subscription keeps its previous `lastUpdated`, shows the error, and retries with
  backoff instead of waiting 2 h.
* **Blast radius:** low-medium (worker + service + one string).
* **Test:** JVM with a fake update result (success/failure/timeout).
* **Dependencies:** none.

### HI-02 — Handover reload holds `coreLock` across the native stop *and* the full config rebuild, including blocking system-DNS pinning

* **Severity:** High — dies on every handover with a multi-second blackhole and a blocked stop.
  Rule **E2** (slow automatic recovery) → High. Probability: **رایج** (Wi-Fi↔data, tower changes).
* **Category:** TUN/LIFECYCLE
* **Files:** `core/CoreServiceManager.kt:469-511` (`reloadCore` takes `coreLock` → `stopLoop()` →
  `launchCore(..., isReload=true)`), `:116-149` (`startCoreLoop` uses the same lock), `:304-359`
  (`stopCoreLoop` queues `coreLock` in `managerScope`, waits 400 ms),
  `core/CoreConfigManager.kt:1340-1408` (`resolveHostToIP` per proxy outbound, 1.5 s each, on the caller).
* **Root cause:** the lock is held while the JSON is rebuilt; that rebuild performs up to N blocking DNS
  lookups. Meanwhile the TUN is up with no core (blackhole) and a user stop cannot acquire the lock, waits
  400 ms, times out and tears down while the reload is still running.
* **Reproduction:** start VPN, toggle Wi-Fi ↔ cellular where the server domain does not resolve → traffic
  stalls for seconds per handover; pressing disconnect during the stall leaves a mixed state (HI-03).
* **Evidence:** lock scope in `reloadCore`; blocking resolver inside `getV2rayConfig` (`launchCore:184`);
  400 ms latch `:337-341`.
* **Verdict:** **confirmed by code**.
* **Fix direction:** build the JSON before taking `coreLock`; cache resolved IPs outside the reload; add a
  reload watchdog that aborts and reports; never hold the lock across `stopLoop`.
* **Acceptance:** handover with a blocked resolver keeps the blackhole < 1 s; disconnect during reload is
  honoured within 1 s; failures are surfaced.
* **Blast radius:** high — lifecycle, all run modes.
* **Test:** JVM (fake resolver with 5 s delay, assert the lock is free), device (Wi-Fi toggle).
* **Dependencies:** HI-03 — fix together.

### HI-03 — `stopCoreLoop()` waits a fixed 400 ms then tears down regardless; the 500 ms restart can hit a still-running core and leave the VPN off

* **Severity:** High — "connect" appears to do nothing after a profile save/restart. Rule **E2** (repeated
  manual intervention). Probability: **رایج** on slow devices / blocked DNS.
* **Category:** TUN/LIFECYCLE
* **Files:** `core/CoreServiceManager.kt:304-359` (`CountDownLatch` + `await(400)` then
  unregister/cancel/close regardless), `:116-127` (`startCoreLoop` returns false when `isRunning()`),
  `:681-696` (`MSG_STATE_RESTART`: `stopService()`, `delay(500)`, `startService()`),
  `service/CoreVpnService.kt:411-437` (`stopAllService` closes the fd afterwards).
* **Root cause:** `coreController.stopLoop()` is asynchronous; 400 ms is a guess. If it takes longer, the
  teardown proceeds (fd closed, notification cancelled) while the loop is alive; the restart 500 ms later
  calls `startCoreLoop`, which returns `false` because `isRunning()` is still true → no core for the new
  config and the service stops.
* **Reproduction:** connect → save the selected profile (restart) where stop takes > 400 ms → start failure
  toast / VPN off; a second connect works.
* **Evidence:** fixed timeout + no `isRunning()` verification; restart relies on `delay(500)`.
* **Verdict:** **confirmed by code**.
* **Fix direction:** stop-and-**verify** `!isRunning()` with bounded retries; do not close the fd while the
  loop lives; replace the fixed delay with a STOPPING→STARTING state machine.
* **Acceptance:** 50 save-while-running cycles never leave the VPN off and never start a second core.
* **Blast radius:** medium-high — lifecycle.
* **Test:** JVM state-machine test; device loop test.
* **Dependencies:** HI-02.

### HI-04 — Pre-tunnel system-DNS answers are pinned into `dns.hosts` as authoritative, so one poisoned lookup permanently misroutes the profile

* **Severity:** High — dead connection until a setting is changed (workaround:
  `PREF_OUTBOUND_DOMAIN_RESOLVE_METHOD`). Rule **E5/E2** → High. Probability: **رایج** for server domains
  poisoned by Iranian resolvers.
* **Category:** DNS
* **Files:** `core/CoreConfigManager.kt:1340-1383` (`resolveOutboundDomainsToHosts`: lookup →
  `dns.hosts[domain] = ip` + `domainStrategy="UseIP"`), `:1392-1408` (`ensureServerHostPinned`),
  `util/HttpUtil.kt:93-130` (1.5 s cap, cache, **no answer validation**),
  `handler/SettingsManager.kt:574` (default domain strategy `IPIfNonMatch`).
* **Root cause:** the server domain is resolved with the **system** resolver before the tunnel exists and the
  answer is written into `dns.hosts`, which the core treats as authoritative. A poisoned/hijacked A record
  becomes the address the proxy dials, with no fallback to the real DNS or to the unpinned domain.
* **Reproduction:** profile whose `server` domain is DNS-poisoned locally → connect → the pinned IP is wrong
  → TLS to the wrong host / timeout. Switching the outbound resolve method to "as-is" makes it work.
* **Evidence:** `newHosts[domain] = resolvedIps…`; the hosts map is emitted into the running config.
* **Verdict:** **confirmed by code** (poisoning frequency is network-specific).
* **Fix direction:** do not pin by default; keep the domain and let the core resolve it through the configured
  DNS; if pinning stays, validate the answer (reject RFC1918/0.0.0.0 for public domains) and keep candidates.
* **Acceptance:** with a poisoned system resolver the profile still connects (or the app reports the failure
  instead of silently pinning a wrong IP).
* **Blast radius:** medium — config builder.
* **Test:** JVM with a resolver fake returning a poisoned IP.
* **Dependencies:** HI-05.

### HI-05 — A user-supplied DoH/DoT **hostname** resolver is accepted but not bootstrapped → resolution loop/failure when local DNS is enabled

* **Severity:** High — all DNS dies for users who paste their own resolver. Rule **E5** (workaround: pick a
  whitelisted resolver). Probability: **رایج**.
* **Category:** DNS
* **Files:** `util/Utils.kt:230-235` (`isCoreDNSAddress` accepts any `https`/`tcp`/`quic` string),
  `handler/SettingsManager.kt:415-423` (`getRemoteDnsServers` keeps it verbatim),
  `core/CoreConfigManager.kt:1291-1331` (only a hardcoded domain→IP table),
  `:1199-1230` (`configureDns` → `dns.servers`), `:1089-1130` (`dns-out` hijack with local DNS on).
* **Root cause:** `dns.servers` may be `https://<host>/dns-query`; the core must resolve `<host>` to dial it.
  Only the bundled list is pinned into `dns.hosts`; any other hostname is resolved by the DNS module itself —
  with the `dns-out` hijack active that query re-enters the same module (loop) and DNS yields nothing.
* **Reproduction:** local DNS on + remote DNS `https://dns.example.org/dns-query` → every lookup fails;
  switching back to a listed resolver works.
* **Evidence:** hosts table `:1303-1317`; hijack rule `:1114-1129`.
* **Verdict:** **confirmed by code**.
* **Fix direction:** pre-resolve/pin the resolver host before enabling the hijack (or dial it by IP), and
  refuse unresolvable resolvers at save time with a clear message.
* **Acceptance:** any valid DoH URL (hostname or IP) works with local DNS on; an unresolvable one is rejected
  at save time.
* **Blast radius:** medium — DNS + settings validation.
* **Test:** JVM (hosts must contain the resolver host) + device.
* **Dependencies:** HI-04.

### HI-06 — `NetworkMonitor` does not request `NOT_VPN`, so the VPN's own network can be adopted as the upstream

* **Severity:** High — a loop/reload-churn risk on the core's own sockets. Rule **E2** (dead until re-toggle).
  Probability: **نادر** but unguarded. **[نیازمند تأیید دستگاه]** (logcat: `NetworkMonitor: Upstream is now …`).
* **Category:** TUN/LIFECYCLE
* **Files:** `service/NetworkMonitor.kt:58-63` (request: `INTERNET` + `NOT_RESTRICTED` only),
  `:65-76` (`onAvailable` adopts **any** network and calls `setUnderlyingNetworks`),
  `core/CoreServiceManager.kt:447-458` (wires it to `serviceControl.setUnderlyingNetworks`).
* **Root cause:** a `NetworkRequest` without `NET_CAPABILITY_NOT_VPN` also matches the VPN network created by
  this very app; if the callback delivers it, `setUnderlyingNetworks([vpn])` binds the core's sockets to the
  tunnel's own network, which is exactly the loop `protect()` exists to avoid.
* **Reproduction:** monitor `adb logcat | grep NetworkMonitor` while connected; if the adopted network is the
  VPN's (`Network{…vpn…}` / same netId as the tun), the core's sockets re-enter the TUN.
* **Evidence:** request builder lacks `addCapability(NET_CAPABILITY_NOT_VPN)`; callback has no `isVpn` guard.
* **Verdict:** **confirmed by code** (missing guard); the actual delivery needs **device confirmation**
  (Appendix C, C-03).
* **Fix direction:** add `NET_CAPABILITY_NOT_VPN` to the request and ignore any network whose capabilities
  report a VPN transport (or compare against the service's own network).
* **Acceptance:** the adopted upstream is never the VPN network; handover still triggers on real changes.
* **Blast radius:** medium — lifecycle.
* **Test:** JVM on a capabilities filter helper + device.
* **Dependencies:** CR-04 (same area).

### HI-07 — `serviceControl` is a `SoftReference`; GC under memory pressure turns a live service into "Service is null"

* **Severity:** High — start silently fails / stop cannot clean up on low-RAM devices. Rule **E5** + E2 partial.
  Probability: **رایج** on 2 GB OEM devices with aggressive memory management.
* **Category:** TUN/LIFECYCLE
* **Files:** `core/CoreServiceManager.kt:91-101` (`SoftReference<ServiceControl>?`), `:601-603`
  (`getService()`), `:116-121` (start → `"Service is null"` → `false`), `:330-355` (stop path skips UI
  notification when null), `service/CoreVpnService.kt:75` / `CoreProxyOnlyService.kt:22` /
  `CoreRootService.kt:38` (single assignment).
* **Root cause:** `SoftReference` is clearable whenever the GC wants memory; the service object is
  strong-referenced by the framework, so the reference can be cleared while the service is perfectly alive.
  Afterwards start/stop behave as if no service existed.
* **Reproduction:** 2 GB device under memory pressure → connect after a long session → "start failure"; or
  disconnect → no stop notification, stale notification remains.
* **Evidence:** declaration + every `getService()` consumer.
* **Verdict:** **confirmed by code** (the trigger, memory pressure, is everyday on OEM ROMs).
* **Fix direction:** keep a strong `@Volatile` reference cleared in `onDestroy` (or a bound-service/Binder
  handshake).
* **Acceptance:** 100 forced GCs during a session do not change start/stop behaviour.
* **Blast radius:** medium — all service shells.
* **Test:** JVM (reference lifecycle) + device (`am send-trim-memory`).
* **Dependencies:** HI-02/HI-03 (same lifecycle code) — land together.

### HI-08 — With proxy sharing on, the HTTP inbound inherits `listen=0.0.0.0` **and loses auth** → open LAN proxy

* **Severity:** High — an unauthenticated HTTP proxy reachable from the same Wi-Fi (exposure, not an outbound
  leak). Rule **E7 + E5** → High. Probability: **نادر** (needs `PREF_PROXY_SHARING`).
* **Category:** SECURITY/IPC
* **Files:** `core/CoreConfigManager.kt:1005-1021` (`listen = "0.0.0.0"` when sharing; auth only when **both**
  credentials exist, else `noauth`), `:1040-1048` (HTTP inbound is a **clone of inbound1** → inherits
  `listen`, then `auth = null`), `core/LauncherManager.kt:103-107` (warning is only a toast).
* **Root cause:** the HTTP inbound is cloned from SOCKS (inheriting `0.0.0.0`) and then auth is explicitly
  cleared; SOCKS with only a username *or* only a password also degrades to `noauth`.
* **Reproduction:** enable proxy sharing, leave credentials empty → any LAN device uses
  `http://<phone-ip>:<httpPort>` with no credentials.
* **Evidence:** clone + `auth = null`; the SOCKS `if (username != null && password != null) … else noauth`.
* **Verdict:** **confirmed by code**.
* **Fix direction:** pin `http-local` to loopback (it serves the platform proxy) or require credentials for any
  non-loopback listener; reject "username without password" in the validator.
* **Acceptance:** sharing on with no credentials leaves the HTTP port unreachable from another host.
* **Blast radius:** low-medium — config builder + settings validation.
* **Test:** JVM snapshot (assert `http-local.listen == 127.0.0.1`) + device (`curl` from a PC).
* **Dependencies:** none.

### HI-09 — Migrations and default-ruleset seeding run in every process on every start; deleting all routing rules resurrects the defaults

* **Severity:** High — user intent silently reverted (rules come back) plus cross-process write races.
  Rule **E5** (routine) → High. Probability: **رایج** after the user clears the ruleset.
* **Category:** STORAGE (settings) / BACKGROUND
* **Files:** `AngApplication.kt:35-50` (`onCreate` runs in **all** processes incl. daemon and `:bg`),
  `handler/SettingsManager.kt:78-84` (`initApp` → `ensureDefaultSettings`, `initRoutingRulesets`,
  `migrateServerListToSubscriptions`, `migrateHysteria2PinSHA256`), `:94-100`
  (`if (exist.isNullOrEmpty()) encode(defaults)`), `:571-606`, `handler/MmkvManager.kt:72-78`
  (multi-process stores, no cross-process lock for settings).
* **Root cause:** the `Application` class runs in every process, so init/migrate executes concurrently three
  times; `initRoutingRulesets()` cannot distinguish "never initialised" from "user deleted everything" and
  re-seeds the defaults on the next process start.
* **Reproduction:** delete every routing rule → force-stop → reopen → the five default rules are back;
  concurrently the daemon can read a half-written set.
* **Evidence:** `AngApplication.onCreate` + `isNullOrEmpty()` seeding + lock-free settings writes.
* **Verdict:** **confirmed by code**.
* **Fix direction:** gate init/migrations to the UI process (or a `:bg` worker); persist a
  `rulesetsInitialised` marker so an empty list stays empty; take the MMKV lock for the migration block.
* **Acceptance:** deleting all rules persists across restarts; migrations run once per install.
* **Blast radius:** medium — settings + app start.
* **Test:** JVM (marker logic), device (delete-all → reboot).
* **Dependencies:** ME-06 (same stores).

### HI-10 — `restartService` cannot be cancelled: pressing disconnect during the 500 ms restart window still reconnects

* **Severity:** High — the tunnel turns on against an explicit user "stop". Rule **E5 + E7** → High.
  Probability: **رایج** (users tap stop right after saving/selecting).
* **Category:** UI/STATE (lifecycle)
* **Files:** `core/LauncherManager.kt:59-69` (restart = broadcast only),
  `core/CoreServiceManager.kt:681-696` (`MSG_STATE_RESTART` → `stopService()`, `delay(500)`,
  `startService(appContext)` unconditionally), `:661-679` (`MSG_STATE_STOP` independent, no interaction),
  `service/CoreVpnService.kt:411-437`.
* **Root cause:** the delayed restart is fire-and-forget with no cancellation signal; a `MSG_STATE_STOP` inside
  the window stops the old service, then the coroutine starts a new one.
* **Reproduction:** connect → change the selected server → immediately tap disconnect → the VPN reconnects
  ~0.5 s later.
* **Evidence:** no `isStopping`/generation check between `delay(500)` and `startService`.
* **Verdict:** **confirmed by code**.
* **Fix direction:** carry a generation/`restartId`; abort the start when a stop was requested after the
  restart was queued (state machine + cancel token).
* **Acceptance:** stop during the restart window always ends disconnected (10/10).
* **Blast radius:** low — launcher + manager.
* **Test:** JVM state-machine test; device (rapid taps).
* **Dependencies:** HI-03 — same batch.

---

## 3. Medium findings (phase 3)

**Phase-3 status (branch `fix/phase3-medium`, 2026-12-12):** gate green — both flavours assemble, 197 tests per
flavour with only the allowed LO-14 failure. See `CLINE_PHASE3_REPORT.md`. IDs unchanged.

| ID | Status | Commit |
|---|---|---|
| ME-03 | **fixed** | `8bdff43` |
| ME-04 | **fixed** (clears the known `UtilsTest` failure) | `8bdff43` |
| ME-07 | **fixed** | `70871d4` |
| ME-08 | **wired** (MTU clamp + port-field rejection via `PortInput`) | `9043308` |
| ME-18 | **wired** (runtime banner via `HijackSkipNotifier`; device-pending visibility) | `ea1c67e` |
| ME-05 | **fixed** | `ac384bb` |
| ME-09 | **fixed** | `ac384bb` |
| ME-10 | **fixed (test pending)** | `ac384bb` |
| ME-11 | **fixed (test pending)** | `ac384bb` |
| ME-12 | **fixed** | `ac384bb` |
| ME-14 | **fixed (test pending)** | `ac384bb` |
| ME-16 | **fixed (test pending)** | `ac384bb` |
| ME-17 | **not started** | — |
| ME-01 / ME-06 | **fixed** | `29205d0` / `0917af5` |
| ME-02 / ME-15 | **wired** (import dedupe / liveness probe; ME-15 device-pending) | `54a79ed` / `ea1c67e` |

> Format is condensed: severity/rule · category · files · root · repro · fix · acceptance.

### ME-18 — Resolver validation at save time (registered in phase 3)
**Med** (E5, رایج) · DNS · `handler/SettingsManager.kt` (remote-DNS getter), `core/DnsResolverValidation.kt`,
`ui/settings/SettingsActivity.kt` (validator). Root: HI-05 refuses to enable the local DNS hijack when the resolver
hostname cannot be pinned, but the value was still persisted and the skip was only logged. Repro: type
`https://unresolvable.example/dns-query` → saved; the app then silently runs without the DNS module. Fix: reject the
value in the settings dialog (`validator` + `settings_invalid_remote_dns`), keeping IP-literal resolvers and
resolvable hostnames accepted. Accept: an unresolvable resolver cannot be saved; a valid DoH hostname works. Test:
`DnsResolverSaveValidationTest`. **Deps** HI-05, ME-03.

### ME-17 — Capability verdicts are not tied to the core version (registered during phase 1)
**Med** (E5, نادر) · STORAGE · `core/CoreConfigCapabilities.kt:20-21` (`KEY_DNS_QUERY_STRATEGY`,
`KEY_VLESS_UDP443` — names carry no version), `core/CoreServiceManager.kt:243-298` (the fallback only reacts inside
one start). Root: a verdict cached for one `libgojni.so` survives a binary swap, so a new core that *accepts*
`queryStrategy` is denied it forever (and vice versa). Repro: force `unsupported`, replace the `.so` with a build
that accepts it → `queryStrategy` is still omitted. Fix: key the store by core version (`core-cap-<version>-<name>`)
or persist `(version, verdict)` and invalidate on mismatch. Accept: after a version change the first start re-probes.
Test: JVM codec/versioning test. **Deps** CR-05 (touches the same gate).

### ME-01 — Per-app routing resolves UIDs for the current user only; work-profile apps silently never match
**Med** (E5, نادر) · ROUTING · `util/PackageUidResolver.kt:41-49` (`getPackageUid(pkg, 0)`), `core/CoreConfigManager.kt:1555-1564` (`canUseProcessRouting` path). Root: `getPackageUid` returns the UID in the calling user's profile; a work-profile package yields `NameNotFoundException` (dropped) or a different UID than the one the packet carries, so the rule never matches and traffic takes the fallback. Repro: work-profile browser + rule "process: com.android.chrome → direct" → still proxied. Fix: use `PackageManager.getPackageUidAsUser` for the relevant user ids / accept `uid` ranges; surface unresolved packages in the editor. Accept: work-profile app matches its rule. Test: JVM fake PM + device with a work profile.

### ME-02 — Every import mints a new random GUID, so re-importing the same link duplicates profiles
**Med** (E5, رایج) · IMPORT/FMT · `handler/AngConfigManager.kt:294-301` (`Utils.getUuid()` per profile), `util/Utils.kt:276-283`. Root: no content hash/dedupe; `append=true` (UI path) appends duplicates. Repro: import the same `vless://` twice → two identical rows, two test results, doubled subscription tests. Fix: derive the key from a stable hash of the canonical profile (or dedupe by `server+port+uuid+network`). Accept: second import is a no-op (or updates in place). Test: JVM import twice → list size 1.

### ME-03 — `isIpInCidr`/`isPrivateAddress` are IPv4-only, so IPv6 private resolvers and LAN URLs escape the checks
**Med** (E5, نادر) · DNS · `util/Utils.kt:512-540` (`inetAddressToLong`, 32-bit mask), `core/CoreConfigManager.kt:1524-1525` (`isPrivateAddress`), `util/Utils.kt:424-450` (`isValidSubUrl` private check). Root: an IPv6 address is converted with 4-byte math; `fc00::/7`/`fe80::/10` never match → the "private resolver" warning never fires and LAN IPv6 subscription URLs are rejected. Repro: remote DNS `[fd00::1]:53` → no warning; subscription `http://[fd00::1]/sub` → "invalid URL". Fix: use `InetAddress` byte arrays / `BigInteger` for both families. Accept: both families classified correctly. Test: `CidrDualStackTest`. Follow-up (phase 3): `DnsBootstrapPolicy.isBogon` keeps an explicit `255.255.255.255` case, because limited broadcast is outside `224/4` and would otherwise be pinnable.

### ME-04 — `isIpAddress` accepts out-of-range CIDR prefixes and leaves the suffix in the host
**Med** (E3/E5, نادر) · IMPORT/FMT · `util/Utils.kt:138-180`. Root: the CIDR branch only checks `arr[1].toInt() > -1`; `10.0.0.0/99` is accepted and `1.2.3.4/24` is treated as a plain address for matching purposes. Repro: a profile with `server=1.2.3.4/24` is accepted and later dialled verbatim. Fix: validate `0..32` / `0..128` per family and reject a prefix in a *host* field. Accept: invalid values are rejected with a message. Test: JVM table test.

### ME-05 — FakeDNS pool `198.18.0.0/15` overlaps the root-mode TUN address `198.18.0.1/15`
**Med** (E6, نادر) · ROOT · `app/src/main/java/com/v2ray/ang/AppConfig.kt:324` (`ROOT_TUN_ADDR_V4`), `core/CoreConfigManager.kt:1072-1076` (`configureFakeDns`, default pool), `:1103-1109` (`fakedns` server). Root: fake answers live in the TUN's own subnet, so the kernel routes them to the tun device instead of the userspace stack. Repro: root mode + local DNS + fake DNS → DNS resolves to `198.18.x.x`, connections stall. Fix: move the root TUN to a different range (e.g. `198.19.0.1/16`) or the pool to `198.18.0.0/16`. Accept: fake IPs are not on the TUN subnet. Test: JVM assertion on the two constants.

### ME-06 — MMKV recovery always returns `OnErrorRecover`, so a damaged store loads half-valid
**Med** (E3, نادر) · STORAGE · `handler/MmkvManager.kt:54-70`, `:168-171`. Root: `onMMKVCRCCheckFail`/`onMMKVFileLengthError` both return `OnErrorRecover`; a corrupted profile store is decoded as far as possible with no user-visible signal, and the next write persists the truncated view. Repro: truncate an mmkv file in a rooted emulator → profiles partially disappear silently. Fix: `OnErrorDiscard` for `PROFILE_FULL_CONFIG`/`SUB` + a one-time "storage recovered" notice, keeping recover for caches (`ASSET`). Accept: corruption is reported, not silently absorbed. Test: device/emulator only.

### ME-07 — User DNS `hosts` entries are parsed with `split(":")`, so IPv6 targets are silently mangled
**Med** (E5, نادر) · DNS · `core/CoreConfigManager.kt:1319-1328`. Root: `associate { parts = it.split(":", limit = 2) … }` — `example.com:2001:db8::1` becomes `example.com → "2001"`. Repro: add that pair → the host maps to `2001`. Fix: split on the first `:` only for v4, or accept `domain=value` syntax; validate the value. Accept: IPv6 values survive. Test: JVM.

### ME-08 — MTU and port settings are free text with no range/collision validation
**Med** (E5, رایج) · UI/STATE · `handler/SettingsManager.kt:518-520` (`Utils.parseInt`, no clamp), `util/Utils.kt:parseInt`. Root: MTU can be set to 100 or 100000 → hev/Xray drop or fragment; `httpPort == socksPort` is only logged (`CoreConfigManager.kt:1049-1056`). Repro: set MTU 100 → "connected" but no page loads. Fix: clamp MTU to 576..9000 in `getVpnMtu` and in the editor; reject equal ports at save time. Accept: invalid values are refused with a message. Test: JVM.

### ME-09 — The builder still installs an HTTP proxy when the HTTP inbound was removed (local proxy off)
**Med** (E5, نادر) · TUN/LIFECYCLE · `service/CoreVpnService.kt:300-307` (`PREF_APPEND_HTTP_PROXY` → `setHttpProxy(LOOPBACK, getHttpPort())`), `core/CoreConfigManager.kt:1058-1060` (removes `socks`/`http` when `!enableLocalProxy`). Root: two independent prefs; apps honouring the platform proxy get a dead endpoint. Repro: disable local proxy, enable append HTTP proxy → "connected" but browsers time out. Fix: derive `setHttpProxy` from whether the HTTP inbound exists. Accept: no proxy is advertised without an inbound. Test: JVM on an extracted decision helper.

### ME-10 — `ZipUtil.zipFromFolder` closes a single entry after the loop and leaves the stream open on failure
**Med** (E5, نادر) · STORAGE · `util/ZipUtil.kt:47-68`. Root: `putNextEntry()` per file but `closeEntry()` once, and no `use {}` → exception leaks the fd and leaves a partial zip. Repro: backup with a failing file → partial zip that still opens. Fix: `use {}` + per-file `closeEntry()` + `.tmp` + rename. Accept: any failure leaves no partial zip. Test: JVM (simulated IO error).

### ME-11 — A new `OkHttpClient` is built per request (no connection reuse) for subscriptions, assets and update checks
**Med** (E5, رایج) · PERF · `util/HttpUtil.kt:154-156, 316-320`, `:265-280`. Root: every call pays a new pool + TLS handshake; on lossy mobile this multiplies latency/failures. Repro: update 20 subscriptions → 20 handshakes. Fix: cache one client per (timeout, proxy) key. Accept: repeated calls reuse connections. Test: JVM with a counting interceptor.

### ME-12 — HEV YAML with SOCKS credentials is written in cleartext to `files/hev-socks5-tunnel.yaml`
**Med** (E7, رایج/low impact) · DIALER · `service/TProxyService.kt:49-54`, `:84-87`. Root: username/password land in app-private storage (excluded from backup, readable on rooted devices/bugreports). Repro: `adb shell run-as com.v2m.app cat files/hev-socks5-tunnel.yaml`. Fix: best-effort `chmod 600` and delete the file on stop. Accept: file disappears after stop. Test: device.

### ME-13 — The full share link (UUID/password) is logged at INFO in `UrlSchemeActivity`
**Med** (E1-lite/E7, نادر) · SECURITY/IPC · `ui/UrlSchemeActivity.kt:69,77` (`LogUtil.i(TAG, uriString)`), `util/LogUtil.kt:65-67` (INFO filtered at the default `warning`). Root: the whole URI, credentials included, is logged twice. Repro: set log level to `info`, open a `vless://` link → UUID in logcat and in the in-app log. Fix: log scheme + redacted hash only. Accept: no credential material in logs at any level. Test: JVM redaction helper.

### ME-14 — Settings-change flags live in process memory; a killed settings screen loses the pending restart
**Med** (E5, نادر) · UI/STATE · `handler/SettingsChangeManager.kt:92-120`, `ui/main/MainActivity.kt:85-92`. Root: two `AtomicBoolean`s; if the process dies while the settings screen is open, the flags vanish and runtime settings are not applied until a manual restart. Repro: change a runtime setting → kill the process → return → old config still active. Fix: persist the flag with the setting write. Accept: pending restart survives process death. Test: JVM.

### ME-15 — After a daemon death the UI keeps showing "connected" until a broadcast or re-registration
**Med** (E5, رایج) · UI/STATE · `ui/main/MainRepository.kt:42-90`, `ui/main/MainViewModel.kt:88-143`, `core/CoreServiceManager.kt:661-671`. Root: a dead daemon emits no `MSG_STATE_STOP`; the activity keeps the last state until the repository is re-created. Repro: `am force-stop` with the UI foreground → the FAB still shows connected; stop does nothing. Fix: liveness probe/re-register on `onResume` and periodically while visible. Accept: UI flips to disconnected ≤5 s after daemon death. Test: device.

### ME-16 — Subscription refresh falls back to a **direct** fetch when the local proxy is not up
**Med** (E5, رایج) · SUBSCRIPTION · `handler/AngConfigManager.kt:502-532`, `util/HttpUtil.kt:154-200`. Root: proxy attempt returns `""` → direct retry, so the subscription host is contacted outside the tunnel (token/URL exposed, usually blocked). Repro: VPN off → "update subscription" → direct request. Fix: only fall back to direct for `https` with explicit opt-in; otherwise fail clearly. Accept: no silent direct subscription fetch. Test: JVM with a fake transport.

---

## 4. Low findings (phase 4)

| ID | Finding | Category | Evidence | Note |
|---|---|---|---|---|
| LO-01 | Dead file `service/ProcessService.kt` (52 lines, zero references) | CODE-HEALTH | whole-tree symbol scan; `root/RootShell.kt` supersedes it | delete |
| LO-02 | Dead composable `ui/main/MainBottomBar.kt` (`MainBottomBar`, 92 lines) | CODE-HEALTH | declaration only; `MainScreen` has its own bar | delete |
| LO-03 | Dead `EConfigType.isGroupType()` | CODE-HEALTH | `extension/_Ext.kt:69`, zero callers | delete |
| LO-04 | God files/functions (`CoreConfigManager` 1,685; `MmkvManager` 1,078; 692-line `SettingsScreen`) | CODE-HEALTH | `CLINE_ARCHITECTURE.md` §5.2/§5.3 | split by concern |
| LO-05 | No unit tests for `CoreServiceManager`/`CoreConfigManager`/`CoreVpnService`/`MmkvManager` | TEST | `app/src/test/java` (13 files) | add state-machine + snapshot tests |
| LO-06 | Hardcoded Persian fallback remark in the config builder | I18N | `core/CoreConfigManager.kt:172` | move to `strings.xml` |
| LO-07 | Timer keys duplicated as literals in three places | CODE-HEALTH | `core/CoreServiceManager.kt:53-55`, `receiver/BootReceiver.kt:92-94`, UI readers | single `AppConfig` constant |
| LO-08 | `Utils.parseInt` swallows malformed numbers without logging | CODE-HEALTH | `util/Utils.kt` `parseInt` | route through `getIntSetting` |
| LO-09 | `MainGroupTab.kt` declares `GroupTabBar` (file/name mismatch) | CODE-HEALTH | `ui/main/MainGroupTab.kt:24`, used at `MainScreen.kt:600` | rename file |
| LO-10 | Stale artifacts in the repo root (`ISSUES_ANALYSIS_FULL.md.bak`, `build_phase1.log`, `key-base64.txt`) | DOC | repo root listing | move to `docs/`, delete the key file |
| LO-11 | `ArrayList<Any>` for DNS servers loses type safety | CODE-HEALTH | `core/CoreConfigManager.kt:1204`, `:1103-1109` | sealed type |
| LO-12 | `error()`/`require()` used for control flow; `geosite:cn` not deduped | CODE-HEALTH | `:670`, `:962`, `:1042`, `:1095-1102` | return `Result`; `distinct()` |
| LO-13 | Update checker picks the fdroid APK by `APPLICATION_ID.contains("fdroid")`, which is never true for `com.v2m.app` (audit D-05) | UI/STATE | `handler/UpdateCheckerManager.kt:100` | compare the flavour (`BuildConfig.DISTRIBUTION`) instead; phase 4 |
| LO-14 | `AppPickerViewModelTest` cannot run on JDK 25 (mockito-inline instrumentation fails) | TEST | `app/src/test/.../AppPickerViewModelTest.kt:39` | test-infrastructure fix (or a JDK-17 test toolchain); phase 4 |
| LO-15 | The periodic subscription run no longer posts the foreground "updating" notification (HI-01 moved the work into the worker, which is what made the outcome observable) | UI/STATE | `handler/SubscriptionUpdater.kt` (`UpdateTask`), `service/SubscriptionUpdateService.kt` | optional progress notification from `:bg`; phase 4 |

---

## 5. Performance / adaptive tuning (PERF phase)

This tier is **not** a defect list: it is the design record of the adaptive-performance phase, kept in the audit so
every later tune can be traced to an ID. Rule: no global default may change without multi-region evidence
(`CLINE_VLESS_PERF_BASELINE.md` §6).

| ID | Item | Status | Evidence |
|---|---|---|---|
| PERF-01 | Capability verdicts keyed by core version (was ME-17) | **fixed** | `CapabilityKeyCodec`, `CoreConfigCapabilities`, `CapabilityVersionTest` |
| PERF-02 | Fragment/finalmask/UDP noise permanently disabled (kill switch + sanitizer) | **fixed** | `FinalMaskSanitizer`, `NoFragmentUdpNoiseTest` |
| PERF-03 | CF transport invariants (ALPN per transport, tls-only, verified, no vision, TFO off) | **fixed** | `TransportInvariantPolicy`, `CfProfileCompatTest`, 9-line intentional golden diff |
| PERF-04 | Per-network adaptive engine (identity, state machine, store, presets) | **fixed (engine)**; probe execution **device-pending** | `NetworkIdentity`, `TuningPolicy`, `NetworkTuningStore`, `TuningPolicyTest`, `AdaptiveSafetyTest`, `TuningStoreTest` |
| PERF-05 | Phase-3 test debt (zip/http/flags/subscription) + direct-fetch policy | **fixed** | `ZipAtomicityTest`, `HttpClientReuseTest`, `SettingsFlagTest`, `SubscriptionFallbackTest` |
| PERF-06 | QUIC/UDP-443 block emitted for CF transports in routing | **fixed** | `QuicRoutingPolicy` + `configureRouting` tail rules + `QuicBlockRoutingTest` |
| PERF-07 | Instagram/Telegram routing + per-network fakeDNS/DNS-pin rules | **not started** (device-pending) | baseline §3–4 |
| PERF-08 | Transport/mux ranking + observatory history per network | **not started** | — |
| PERF-09 | Aether/WARP offload of media + diagnostic screen | **not started** | `TuningPolicy.Param.AETHER_MODE` |
| PERF-10 | Lab condition matrix (loss/RTT/MTU/UDP/DNS/handover) | **not run** (no device; 10a synthetic matrix not written) | baseline §5 |
| PERF-11 | Native payload: psiphon core + lyrebird Tor transport removed (~69.8 MB across ABIs); Tor modes degrade loudly | **fixed** | `AetherTor.supportedInThisBuild`, `AetherCore.of` problem, `AetherFmt` import rejection, `AetherUnsupportedTransportTest` |
| SEC-01 | `mycert.key`/`mycert.crt` in assets | **fixed** (unused → deleted; history scrub is an owner action) | `git grep mycert` = no reference; commit `100496d` |
| SEC-02 | Repository hygiene | **partially done**: history scan clean except SEC-01; GitHub secret-scanning/push-protection and repo visibility are owner actions | §10 of the perf report |
| LO-14 | `AppPickerViewModelTest` fails on the studio JDK | **fixed** — baseline is now **0 failures** | byte-buddy experimental + self-attach in `testOptions` (`cf75bb0`) |

**PERF-3d status (local, unpushed):** Aether is now **user-triggered only** - `aetherMode` is removed from the
tuning space, DNS is routed off the Aether listener (dns-module + port-53 -> direct) and all UDP is blocked
while an Aether outbound is active; guarded by AetherUserTriggeredTest, AetherDnsUdpGuardTest and
NoAutoOffloadTest. **PERF-09 (automatic Aether offload) is deferred by policy**, not pending work. ME-03 is
**wired** (isValidSubUrl -> pure classifier). ME-15/02/06/08/18/01 and the C3/C4/W6 service+UI wiring remain
policy-only. Gate: 360 tests per flavour, 0 failures. Commits `80b88d4` (ME-03) and `c15c8c4` (Aether policy).

**PERF-3f status (local, unpushed):** the four remaining call-sites are now wired, without changing any policy
logic. ME-15 -> `DaemonLivenessMonitor` drives `DaemonLivenessPolicy` from the main screen (lifecycle-aware register
reply + bounded probe, <=5s death detection); ME-02 -> `AngConfigManager.commitProfiles` builds keys via
`ImportDedupePlanner` (update-in-place, legacy GUID preserved); ME-08 -> the SOCKS-port dialog validates via
`PortInput` + `SettingsValidation.portsConflict`; ME-18 -> a skipped DNS hijack publishes through
`HijackSkipNotifier` and is shown as a runtime banner. Device-pending: ME-15 force-stop visibility, ME-18 banner
visibility. Gate: 393 tests per flavour, 0 failures. Commits `54a79ed`, `9043308`, `ea1c67e`. Nothing pushed.

**PERF-3c status (local, unpushed):** the pure layer for ME-15 (daemon liveness), ME-02 (content dedupe), ME-06
(per-store recovery incl. tuning-cache reset), ME-03 (IPv6-safe subscription URL classifier), the C3 gates
(apply gate / probe scheduler / watchdog) and the PERF-07 pin scope (per-network keys + handover
invalidation) is implemented and tested; the 10a synthetic matrix (216 cells) is green. Their **UI/service
wiring** is still pending, as are C2 routing rules, C4 ranking, C5 Aether offload/diagnostic and the 10b device
matrix. Gate: 347 tests per flavour, 0 failures. Commits: `096d972` (docs), `8da2746` (ME policies),
`135f411` (C3/PERF-07/10a). Nothing was pushed.

Rollback: `PERF-01/02/03` = `534504a`, `04` = `39a25e5`, `05` = `8b7eff4`; each is revertible on its own.



| Package | Depth | What was done | Findings |
|---|---|---|---|
| root (`AngApplication`, `AppConfig`, FCM) | deep | read in full; init/migrations traced into every process | HI-09, LO-07 |
| `contracts` | deep | read; all three seams checked against call sites | — |
| `core` | deep | `CoreConfigManager` (all 40 functions skimmed; DNS/routing/inbound/outbound paths read line by line), `CoreServiceManager` full, `CoreOutboundBuilder` TLS/transport/mux/keepalive, all `Aether*`, `CoreNativeManager`, `LauncherManager`, `CoreConfigCapabilities` | CR-04, CR-05, CR-06, HI-02, HI-03, HI-05, HI-07, HI-08, ME-05, ME-07, LO-11, LO-12 |
| `dto`, `dto/entities` | medium | `ProfileItem`, `V2rayConfig`, `CertSha256*`, `AetherEndpoint` inspected for the fields this audit depends on | — |
| `enums` | medium | `EConfigType`, `VpnInterfaceAddressConfig`, `AetherProtocol/Transport/Tor` | ME-05 |
| `extension` | scan | call-site counts (dead-code check) | LO-03 |
| `fmt` | medium | round-trip spot checks (vmess/vless/ss/trojan/aether), base64 paths reachable from import | ME-02 |
| `handler` | deep | `MmkvManager` storage contract + recovery, `SettingsManager` defaults/migrations/DNS getters, `AngConfigManager` import/update, `SubscriptionUpdater`, `SecretCipher`, `UpdateCheckerManager` | CR-03, HI-01, HI-09, ME-06, ME-16, LO-08 |
| `helper` | medium | `MessageHelper` (ordered broadcast/permission), `NotificationHelper` | — |
| `receiver` | deep | all four receivers read; exported-surface analysis | CR-02, ME-15 |
| `root` | medium | `RootProxyManager` setup/teardown/IPv6 blackhole, `RootShell` | ME-05 |
| `service` | deep | `CoreVpnService` full, `CoreProxyOnlyService`, `CoreRootService`, `TProxyService`, `NetworkMonitor`, `DialerWebviewService`; `DialerNativeService` scanned (handshake/timeouts) | CR-04, CR-06, HI-02, HI-03, HI-06, ME-09, ME-12 |
| `ui` (root pkg) | medium | `UrlSchemeActivity` full; `ScannerActivity`/`About` scanned | CR-01, ME-13 |
| `ui/base`, `ui/compose` | scan | recomposition/state-holder patterns; no behavioural defect proven | — |
| `ui/main` | deep | `MainActivity`, `MainViewModel` actions, `MainRepository` broadcast bridge | HI-10, ME-14, ME-15 |
| `ui/server` | medium | `BaseServerActivity`/`ServerActivity` validation + save path | — |
| `ui/settings` | medium | preference inventory + `SettingsChangeManager`; no value validation (see ME-08) | ME-08 |
| `ui/routing` | medium | ruleset CRUD → `RulesetItem` mapping | HI-09 |
| `ui/subscription` | medium | editor/auto-update flags → `SubscriptionUpdater` | HI-01, ME-16 |
| `ui/backup` | deep | backup/restore path (MMKV dump → zip → share/WebDAV) | CR-03, ME-10 |
| `ui/userasset` | scan | downloads go through `HttpUtil` (covered by ME-11) | ME-11 |
| `ui/perappproxy`, `ui/apppicker` | medium | allow/deny lists → `Builder`; UID mapping | ME-01 |
| `ui/logcat` | scan | reads core logs; no secret filtering (feeds ME-13) | ME-13 |
| `ui/checkupdate` | medium | update check + APK URL selection | none counted (Appendix D-05) |
| `ui/shortcut` | medium | Sc* activities run in the daemon process; `TaskerActivity` bundle | CR-02 |
| `ui/films` | scan | fork-only; `Proxy.NO_PROXY` noted, no core interaction | — (last priority) |
| `util` | deep | `Utils` (IP/CIDR/URL), `HttpUtil` (timeouts/cache), `ZipUtil`, `LogUtil`, `PackageUidResolver`, `SecretCipher` | ME-03, ME-04, ME-10, ME-11 |
| `res/xml`, manifest, gradle | medium | permissions, exported components, backup/network-security config; dependencies only | CR-02, HI-08, LO-10 |

## Appendix B — Previous claims, adjudicated

| Claim (source) | Verdict | Evidence in current code |
|---|---|---|
| `serverConfig!!` NPE (issues_analysis #1) | **Refuted** | `CoreConfigManager.kt:142-150` returns false for null before `:64`; the `!!` is unreachable with null |
| `require()` on empty outbounds crashes (#2) | **Confirmed, downgraded** | `:670` throws, caught at `:85-92` → `ConfigResult(false)`, no crash → LO-12 |
| TUN inbound without fallback ⇒ MTU unset (#3) | **Refuted** | both templates ship a `tun` inbound (`v2ray_config_with_tun.json:38-54`); `:1062-1066` sets MTU |
| `error()` on missing assets crashes (#4) | **Confirmed, downgraded** | `:962`, `:973` throw `IllegalStateException`, caught by `getV2rayConfig` → LO-12 |
| `geosite:cn` not deduped (#5) | **Confirmed** | `:1095-1102` (`geositeCn + routingDomains`) → LO-12 |
| Partial SOCKS credentials → `noauth` (#10) | **Confirmed** | `:1010-1021` → HI-08 |
| C-01 destroy cancels bootstrap without join | **Confirmed** | `CoreVpnService.kt:83-96` (`worker.cancel()` then teardown) → HI-03 |
| C-02 400 ms latch then teardown | **Confirmed** | `CoreServiceManager.kt:322-342` → HI-03 |
| C-03 reload holds `coreLock` | **Confirmed** | `:473-504` → HI-02 |
| C-04 DNS pool starvation by uninterruptible lookups | **Refuted (stale)** | `HttpUtil.kt:93-133` uses an executor + 1.5 s `get` + `cancel(true)` + cache |
| C-05 unauthenticated HTTP inbound on 0.0.0.0 | **Confirmed (narrower)** | `CoreConfigManager.kt:1040-1048`, only with proxy sharing → HI-08 |
| C-06 Aether 25 s lock + unsupervised child | **Confirmed** | `AetherCoreManager.kt:75-133` → CR-06 |
| C-09 worker resets timer before update, always success | **Confirmed** | `SubscriptionUpdater.kt:177-184` → HI-01 |
| C-10 Keystore failure silently drops profiles | **Confirmed + extended** | `SecretCipher.kt:80-83`, `BackupViewModel.kt:195-199` → CR-03 |
| H-02 deleting all rules restores defaults | **Confirmed** | `SettingsManager.kt:94-100` → HI-09 |
| H-05 MTU unvalidated | **Confirmed** | `SettingsManager.kt:518-520` → ME-08 |
| H-16 backoff resets after the 6th reload | **Confirmed** | `NetworkMonitor.kt:128-132` → Appendix C-05 |
| H-17 `serviceControl` SoftReference | **Confirmed** | `CoreServiceManager.kt:91` → HI-07 |
| H-19 restart starts before the old service stopped | **Confirmed** | `:681-696` → HI-03 / HI-10 |
| M-01 legacy VLESS hardcodes DNS and skips the gate | **Confirmed** | `CoreConfigManager.kt:216-223` → CR-05 |
| M-11 MMKV recovery always `OnErrorRecover` | **Confirmed** | `MmkvManager.kt:168-171` → ME-06 |
| M-18 `isIpInCidr` is IPv4-only | **Confirmed** | `Utils.kt:512-540` → ME-03 |
| M-21 update interval hardcoded | **Confirmed (intentional)** | `SubscriptionUpdater.kt:116-117`, noted in HI-01 |
| M-22 client per request | **Confirmed** | `HttpUtil.kt:154-156` → ME-11 |
| "Imports are idempotent per GUID" (architecture §4.1) | **Refuted** | `AngConfigManager.kt:298` mints `Utils.getUuid()` per profile → ME-02 |
| "MULTI_PROCESS_MODE missing" (implied by C-09/H-09) | **Refuted** | all seven stores pass `MMKV.MULTI_PROCESS_MODE` (`MmkvManager.kt:72-78`) |
| V1 `flow` drops UDP/443 | **Stale (fixed)** | `CoreOutboundBuilder.kt:214-260` + `allowUdp443` |
| V3 `xudpProxyUDP443 = reject` | **Stale (fixed)** | `CoreOutboundBuilder.kt:106` default `skip` |
| V6 empty fingerprint → Go TLS | **Stale (fixed)** | `CoreOutboundBuilder.kt:494-507` (`chrome` fallback) |
| Q1 no QUIC policy | **Stale (fixed)** | `CoreConfigManager.appendPreRules:1500-1518`; `PREF_QUIC_POLICY=proxy` default |
| Q3 UDP noise breaks QUIC | **Stale (fixed/gated)** | `CoreOutboundBuilder.kt:860` behind `PREF_FRAGMENT_UDP_NOISE` |
| D1 no `queryStrategy` | **Stale (fixed)** | `CoreConfigManager.kt:1284-1289` |
| D5 silent VPN-DNS fallback | **Stale (fixed, logged)** | `CoreVpnService.kt:282-294` |
| D8 fakeDNS advertised without pool | **Stale (fixed)** | `CoreConfigManager.kt:1082-1084` `isFakeDnsActive()` |
| S1 keep-alive never emitted | **Stale (fixed)** | `CoreOutboundBuilder.kt:118-132` |
| F3 `"MTU"` casing drift | **Stale (fixed)** | `assets/v2ray_config_with_tun.json:43` uses `mtu` |

**Tally:** 21 confirmed · 5 refuted · 10 stale (already fixed).

## Appendix C — Device-pending hypotheses (do **not** fix before confirming)

| ID | Hypothesis | How to confirm | If confirmed |
|---|---|---|---|
| C-01 | With IPv6 off, IPv6 traffic bypasses the VPN network instead of failing | IPv6-capable operator: connect, open an AAAA-only host, compare the exit IP with/without the tunnel; check `ip -6 route` in `adb shell` | CR-04 stays Critical (E1) |
| C-02 | The bundled `libgojni.so` rejects `dns.queryStrategy` JSON values | logcat filter `CoreConfigCapabilities`, then start a VLESS+TLS profile twice | CR-05 escalates from "recovery broken" to "all VLESS+TLS profiles dead" |
| C-03 | `NetworkMonitor` adopts the VPN's own `Network` as upstream | logcat filter `NetworkMonitor`, compare the netId with the tun's | HI-06 → Critical (routing loop) |
| C-04 | HEV tunnel keeps a dead socket after `setUnderlyingNetworks(null)` on handover | toggle Wi-Fi↔cellular with HEV on; watch `TProxyGetStats` and the core log | new High (TUN/LIFECYCLE) |
| C-05 | The 6-reload backoff reset causes a reload storm on a flapping cell | logcat filter `debounce=` for 5 minutes while moving (train/car) | rank with HI-02 |
| C-06 | FGS start from `BOOT_COMPLETED` is rejected on the newest OEM ROMs (auto-start fails silently) | reboot with auto-start on, look for `ForegroundServiceStartNotAllowedException` | new High (BACKGROUND) |
| C-07 | Root mode leaves iptables rules behind after a daemon kill (blackhole until restart) | `kill -9` the daemon in root mode, then `iptables -t mangle -L` | High with E6 discount |
| C-08 | `AetherCoreManager.awaitListeners` can match another app's listener on 1819 | `ss -ltnp` before starting an Aether profile | Low (PID/owner check) |

### Probe log

| Phase | Date | Device | Result |
|---|---|---|---|
| 1 | 2026-12-12 | none (`adb devices` empty) | not probed |
| 2 | 2026-12-12 | none | not probed |
| 3 | 2026-12-12 | none | not probed; **ME-19 candidate (first connect with a poisoned DNS and no cache hangs) not registered** — it stays a hypothesis |

| PERF | 2026-12-12 | none (`adb devices` empty) | not probed; the lab condition matrix (PERF-10) and every per-network tune stay device-pending |

No hypothesis above was promoted to a finding in phases 1–3, so no new High/Critical tier was added. No field tuning was recorded in the PERF phase either: the conservative floor remains the only default with a code-level guarantee.


### Phase-2 probe status (2026-12-12)

No device/emulator was attached during phase 1 or phase 2 (`adb devices` empty), so **none** of the probes above
were executed and no hypothesis was promoted to a finding:

* **C-03** (NetworkMonitor adopting the VPN's own network): the guard is implemented (HI-06) but the probe that
  would confirm the original misbehaviour is still pending. If it confirms adoption, HI-06 escalates to Critical
  per E1 — a note, not a renumber.
* **C-01** (IPv6 leak vs hard-fail): CR-04 remains `device-pending`.
* **C-04 / C-05 / C-06 / C-07**: no effect observed yet; the corresponding `HI-11…HI-13` IDs stay reserved and
  uncreated (they are only filed after a confirmed probe).
* **C-08**: covered by the CR-06 owner check; a device probe would only close it.

## Appendix D — Architecture-map vs. code discrepancies

| # | Map says | Code says | Impact |
|---|---|---|---|
| D-01 | Import is "idempotent per GUID" (§4.1) | a new random GUID per import (`AngConfigManager.kt:298`) | recorded as ME-02 |
| D-02 | "No hot reload" | true for profiles; `reloadCore()` exists for handover (`CoreServiceManager.kt:469`) | none |
| D-03 | 9 services | manifest has 9 (6 daemon + `:bg` + FCM + AppLocales holder) | none |
| D-04 | `ensureStarted` "waits for its SOCKS listener" | it accepts any listener on the port (`AetherCoreManager.kt:163-188`) | CR-06 / Appendix C-08 |
| D-05 | `UpdateCheckerManager` "APK download" | it only returns a browser URL, and the fdroid branch keys on `APPLICATION_ID.contains("fdroid")` (always false for `com.v2m.app`, `:100`) | candidate Low, not counted |
| D-06 | `ui/films` uses `Proxy.NO_PROXY` | confirmed; no interaction with the core | none |

## Executive summary

**49 findings** — 6 Critical · 10 High · 18 Medium · 15 Low. 47 confirmed by code, 2 device-pending. The PERF tier (§5) is a design record, not a defect count
(CR-04, HI-06). Previous documents re-tested: 21 confirmed, 5 refuted, 10 already fixed. Phase-1 status is in §1
and phase-2 status in §2 (9 fixed + HI-06 device-pending); ME-17 (phase 1) and LO-13/LO-14 (phase 2) are registered
only.

**Top 5 risk areas**

1. **Exported entry points** (CR-01, CR-02, ME-13): the URL-scheme importer replaces the default group, and the
   Tasker receiver lets any app stop the tunnel — two independent ways to lose control of data and traffic.
2. **Storage portability** (CR-03, ME-06): Keystore-bound encryption makes the app's own backup useless across
   devices while reporting success.
3. **TUN/lifecycle contract** (CR-04, HI-02, HI-03, HI-07, HI-10): IPv6 is unhandled by default, and the
   stop/reload/restart path is timing-based instead of state-based.
4. **DNS bootstrap** (CR-05, HI-04, HI-05, ME-07): the legacy VLESS path and pre-tunnel pinning can both turn a
   working subscription into "connected but nothing resolves".
5. **Aether supervision** (CR-06): the second engine has no process identity, so one daemon death disables it
   until reboot.

**Phase-1 start order** (identical to `CLINE_PHASE1_CRITICAL.md`):
**CR-01 → CR-02 → CR-03 → CR-05 → CR-04 → CR-06.**
CR-01/CR-02 are small and isolated and remove the two "someone else controls my tunnel/data" paths; CR-03 needs
a storage-envelope design; CR-05 needs the snapshot test first; CR-04/CR-06 each need one device check before
the fix is final.

*End of audit. Source files were not modified; only the five `CLINE_*` audit/phase files were written.*



## Appendix E - CORRECTIONS (wiring contradictions, PERF-3e)

| Finding | The docs said | Reality on the code | Resolution |
|---|---|---|---|
| ME-06 | a recovery policy had to be introduced; no handler existed | `MmkvManager.recoveryHandler` DID exist (MMKVHandler, CRC + file-length) but always returned `OnErrorRecover` | wired the existing handler to `MmkvRecoveryDecider`/`MmkvRecoveryPolicy` (commit 0917af5); the section-3 file reference now points at the real one |
| ME-01 | `PackageUidResolver` was missing and had to be created | it existed at `util/PackageUidResolver.kt` but used `getPackageUid` (owner user only) | switched to the current user uid range with `getPackageUidAsUser` (reflective + legacy fallback) and surfaced unresolved names (commit 29205d0) |
| PERF-3e scope | ME-15/ME-02 wiring implied as done | policies + tests only; no call-site change | recorded as pending in the PERF section and in the perf report section 13 |
