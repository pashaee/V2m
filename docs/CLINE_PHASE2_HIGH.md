# CLINE Phase 2 — High fixes (V2m)

Input contract: **HI-01…HI-10** from `CLINE_ISSUES_AUDIT.md` §2. IDs are stable.
Start only after `CLINE_PHASE1_CRITICAL.md` exit criteria are met (CR-01→CR-06), because HI-02/HI-03/HI-10
rewrite the same lifecycle code the Criticals touch.

**Exit criteria:** each item green on its acceptance test; phase-1 regression suite still passes.

| Order | ID | One-line | Why this position |
|---|---|---|---|
| 1 | HI-01 | subscription timer stamped before update | isolated, user-visible reliability |
| 2 | HI-02 | reload holds `coreLock` across blocking DNS | biggest blackhole on handovers |
| 3 | HI-03 | fixed 400 ms stop + 500 ms restart | same code as HI-02 |
| 4 | HI-10 | restart cannot be cancelled | same state machine as HI-03 |
| 5 | HI-07 | `SoftReference` service handle | same lifecycle area |
| 6 | HI-08 | open HTTP inbound with proxy sharing | security, isolated |
| 7 | HI-09 | migrations in every process / rules resurrect | storage semantics |
| 8 | HI-04 | poisoned pre-tunnel DNS pinning | DNS correctness |
| 9 | HI-05 | custom DoH hostname not bootstrapped | depends on HI-04 decision |
| 10 | HI-06 | `NetworkMonitor` may adopt the VPN network | needs device check (C-03) |

---

## HI-01 — Stamp `lastUpdated` only after a real update

**Severity** High (E5) · **Category** SUBSCRIPTION · probability رایج
**Files** `handler/SubscriptionUpdater.kt:85-90,164-186` · `handler/AngConfigManager.kt:502-549`
**Root cause** `doWork()` calls `updateLastUpdatedAndReschedule()` then returns `Result.success()`; the real fetch
runs later in `SubscriptionUpdateService`, so failure is invisible and the retry waits 2 h.
**Repro** block the subscription host → list keeps "updated now" while nodes go stale.
**Steps** 1) Move `lastUpdated`/reschedule into the service result handler. 2) Return `Result.retry()` with
`BackoffCriteria` on failure. 3) Persist `lastError`/`lastFailureAt` and show it in the row. 4) Read the interval
from the existing pref instead of the literal `120` (behaviour unchanged, magic number gone).
**Acceptance** a failing subscription keeps its old timestamp, shows the error and retries with backoff; success
still updates and reschedules.
**Blast radius** low-medium · **Test** JVM (success/failure/timeout) · **Deps** none.

## HI-02 — Build the config outside `coreLock`; never hold it across `stopLoop`

**Severity** High (E2) · **Category** TUN/LIFECYCLE · probability رایج
**Files** `core/CoreServiceManager.kt:116-149,304-359,469-511` · `core/CoreConfigManager.kt:1340-1408`
**Root cause** `reloadCore()` holds `coreLock` while stopping the core and rebuilding the JSON; the rebuild does
blocking `resolveHostToIP` calls (1.5 s each). The TUN stays up with no core and a user stop waits 400 ms, then
gives up.
**Repro** Wi-Fi↔cellular toggle where the server domain does not resolve → seconds of blackhole; stop ignored.
**Steps** 1) Precompute `getV2rayConfig(...)` **before** acquiring `coreLock` (or move the pinning to a cached
non-blocking lookup). 2) Run `stopLoop()` outside the lock under a `RELOADING` state guard, then start the new
core. 3) Add a `withTimeout` reload watchdog that aborts, logs and reports `MSG_STATE_START_FAILURE`. 4) Keep
`isReloading` as the single re-entry guard.
**Acceptance** handover blackhole < 1 s with a blocked resolver; stop during reload honoured within 1 s; no
overlapping reloads.
**Blast radius** high · **Test** JVM fake resolver (5 s) + device Wi-Fi toggling · **Deps** HI-03.

## HI-03 — Stop must be verified, not timed

**Severity** High (E2) · **Category** TUN/LIFECYCLE · probability رایج
**Files** `core/CoreServiceManager.kt:304-359,681-696` · `service/CoreVpnService.kt:411-437`
**Root cause** `CountDownLatch.await(400 ms)` then teardown regardless; a 500 ms restart then calls
`startCoreLoop`, which returns false while `isRunning()` is true → no core, VPN off.
**Repro** connect → save the selected profile on a slow device → "start failure"/VPN off; a second attempt works.
**Steps** 1) After `stopLoop()`, poll `isRunning()` (e.g. 10 × 100 ms) and only then release the fd. 2) If still
running, keep the fd, log, and return `false` so no second core starts. 3) Replace `delay(500)` with the
STOPPING→STARTING state machine. 4) Keep `stopAllService` idempotent and ordered: HEV → LAN sharing → verified
core stop → Aether → fd close.
**Acceptance** 50 save-while-connected cycles never leave the VPN off and never start two cores.
**Blast radius** medium-high · **Test** JVM state machine + device loop · **Deps** HI-02.

## HI-10 — A queued restart must be cancellable

**Severity** High (E5+E7) · **Category** UI/STATE · probability رایج
**Files** `core/LauncherManager.kt:59-69` · `core/CoreServiceManager.kt:661-696`
**Root cause** the delayed restart is fire-and-forget; `MSG_STATE_STOP` inside the window does not cancel it.
**Repro** connect → change the selected server → tap disconnect immediately → reconnect ~0.5 s later.
**Steps** 1) Add a `restartGeneration` counter incremented by restart **and** stop. 2) The restart coroutine
captures it and skips `startService` when it changed. 3) Log the cancellation.
**Acceptance** disconnect during the restart window always ends disconnected (10/10).
**Blast radius** low · **Test** JVM virtual clock + device rapid taps · **Deps** HI-03.

## HI-07 — Hold the service strongly

**Severity** High (E5) · **Category** TUN/LIFECYCLE · probability رایج (low-RAM)
**Files** `core/CoreServiceManager.kt:91-101,601-603` · `CoreVpnService.kt:75` / `CoreProxyOnlyService.kt:22` /
`CoreRootService.kt:38`
**Root cause** `SoftReference` can be cleared by the GC while the framework still owns the service.
**Repro** 2 GB device, long session, connect → "Service is null" start failure.
**Steps** 1) Replace with `@Volatile private var serviceControl: ServiceControl?`. 2) Clear it in each service's
`onDestroy` (only when it is the current instance). 3) `getService()` keeps its signature.
**Acceptance** forced GCs during a session do not change start/stop behaviour.
**Blast radius** medium · **Test** JVM reference test + `am send-trim-memory` · **Deps** HI-02/HI-03.

## HI-08 — Bind the shared HTTP inbound to loopback and require complete credentials

**Severity** High (E7+E5) · **Category** SECURITY/IPC · probability نادر
**Files** `core/CoreConfigManager.kt:1005-1021,1040-1048` · settings validator
**Root cause** the HTTP inbound is cloned from SOCKS (inheriting `0.0.0.0` when sharing) and `auth` is set to
`null`; a username without a password also degrades SOCKS to `noauth`.
**Repro** proxy sharing on + empty credentials → any LAN device uses `http://<phone-ip>:<httpPort>` freely.
**Steps** 1) Force `inbound2.listen = LOOPBACK` (the platform proxy only needs loopback). 2) If a LAN HTTP proxy
is genuinely wanted, keep the clone but require auth. 3) Reject "username without password" (and the reverse) at
save time with a clear message. 4) Extend the toast to name the exposed port.
**Acceptance** sharing on with no credentials → HTTP port unreachable from another host; SOCKS unchanged.
**Blast radius** low-medium · **Test** JVM snapshot + device `curl` · **Deps** none.

## HI-09 — Run init/migrations once, and keep an empty ruleset empty

**Severity** High (E5) · **Category** STORAGE / BACKGROUND · probability رایج
**Files** `AngApplication.kt:35-50` · `handler/SettingsManager.kt:78-84,94-100,571-606` ·
`handler/MmkvManager.kt:72-78`
**Root cause** `Application.onCreate` runs in all three processes (init/migrate three times), and
`isNullOrEmpty()` seeding cannot tell "never initialised" from "user deleted everything".
**Repro** delete all routing rules → force-stop → reopen → the five default rules are back.
**Steps** 1) Gate `SettingsManager.initApp` to the UI process or a `:bg` one-shot worker. 2) Persist
`routing_rulesets_initialised=true` on first seed and check it instead of `isNullOrEmpty()`. 3) Wrap the migration
block in `mainStorage.lock()/unlock()`.
**Acceptance** deleting all rules survives restarts; migrations run once per install; no concurrent seeding.
**Blast radius** medium · **Test** JVM marker logic + device reboot · **Deps** ME-06.

## HI-04 — Do not pin pre-tunnel DNS answers as authoritative

**Severity** High (E5/E2) · **Category** DNS · probability رایج (poisoned domains)
**Files** `core/CoreConfigManager.kt:1340-1383,1392-1408` · `util/HttpUtil.kt:93-130` ·
`handler/SettingsManager.kt:574`
**Root cause** the server domain is resolved with the **system** resolver before the tunnel exists and the answer
is written into `dns.hosts`, which the core treats as authoritative; a poisoned A record becomes the dial address.
**Repro** profile whose server domain is locally poisoned → connect → wrong IP/timeout; "as-is" method works.
**Steps** 1) Default to **not** pinning (keep the domain; let the core resolve via `dns.servers`). 2) If pinning
stays behind the existing pref, validate the answer (reject RFC1918/loopback/0.0.0.0 for public domains) and keep
all candidates. 3) Log the pinned set at debug level.
**Acceptance** with a poisoned resolver the profile still connects (or fails with a clear reason) instead of
dialling a wrong IP.
**Blast radius** medium · **Test** JVM resolver fake returning a poisoned IP · **Deps** HI-05.

## HI-05 — Bootstrap any DoH/DoT hostname before the `dns-out` hijack

**Severity** High (E5) · **Category** DNS · probability رایج
**Files** `util/Utils.kt:230-235` · `handler/SettingsManager.kt:415-423` ·
`core/CoreConfigManager.kt:1291-1331,1199-1230,1089-1130`
**Root cause** only a hardcoded domain→IP table is pinned; any other resolver hostname is resolved by the very DNS
module that is starting (loop while `dns-out` is active).
**Repro** local DNS on + `https://dns.example.org/dns-query` → all lookups fail; a listed resolver works.
**Steps** 1) Validate/resolve the host at save time and refuse it when unresolvable. 2) Add every remote-DNS
hostname to `dns.hosts` (from the app-side lookup) before enabling `dns-out`. 3) If it cannot be pinned, fall back
to "DNS module off + raw port-53 through proxy" and say so in the UI.
**Acceptance** any valid DoH URL (IP or hostname) works with local DNS on; unresolvable input is rejected at save.
**Blast radius** medium · **Test** JVM (hosts must contain the resolver host) + device · **Deps** HI-04.

## HI-06 — Never adopt the VPN's own network as upstream

**Severity** High (E2) · **Category** TUN/LIFECYCLE · probability نادر · **[device: C-03]**
**Files** `service/NetworkMonitor.kt:58-76` · `core/CoreServiceManager.kt:447-458`
**Root cause** the `NetworkRequest` omits `NET_CAPABILITY_NOT_VPN`, so the app's own VPN network can match and be
passed to `setUnderlyingNetworks`, binding the core's sockets back into the TUN.
**Repro** logcat filter `NetworkMonitor`: if the adopted netId equals the tun's, the guard is missing in practice.
**Steps** 1) Add `.addCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN)`. 2) Additionally ignore networks
reporting `TRANSPORT_VPN`. 3) Confirm once on device (C-03) and record the result in the audit.
**Acceptance** the adopted upstream is never the VPN network; real handovers still trigger a reload.
**Blast radius** medium · **Test** JVM capabilities filter + device · **Deps** CR-04.

---

## Phase-2 exit gate

JVM: `SubscriptionWorkerTest`, `LifecycleStateMachineTest` (HI-02/03/10), `ServiceRefTest` (HI-07),
`InboundAuthSnapshotTest` (HI-08), `SettingsSeedTest` (HI-09), `DnsPinTest` (HI-04/05), `NetworkFilterTest`
(HI-06). Device: handover loop, save-while-connected loop, delete-rules reboot, poisoned-domain profile, DoH
hostname, force-GC session.
