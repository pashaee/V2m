# CLINE Phase 2 Report — HIGH fixes (V2m)

Branch: `fix/phase2-high` (from `4ab24f8`) · Date: 2026-12-12
Scope: HI-01…HI-10 (+ the declared BackupEnvelope dependency). No Medium/Low item was fixed.

## 1. Gate results

| Check | Baseline (phase-1 HEAD) | After phase 2 |
|---|---|---|
| `assembleFdroidDebug` | SUCCESS | SUCCESS |
| `assemblePlaystoreDebug` | SUCCESS | SUCCESS |
| `testFdroidDebugUnitTest` | 122 tests / 2 known failures | **164 tests / the same 2 failures** (162 passed) |
| `testPlaystoreDebugUnitTest` | 122 tests / 2 known failures | **164 tests / the same 2 failures** (162 passed) |
| Snapshot suite (7 shapes) | green | green (the reload/DNS changes do not alter the outbound JSON) |

### 1.1 Known-failure policy

The two failures recorded at the phase-1 baseline remain the **only** allowed failures:

1. `UtilsTest.test_isIpAddress` — the ME-04 symptom (phase 3, out of scope here).
2. `AppPickerViewModelTest.initialize_preservesChangesAfterFirstCall` — Mockito on JDK 25, registered as
   **LO-14** and not fixed.

Any other failing test would be a regression and would have rolled back that commit.

## 2. Commits

| ID | Commit | Title |
|---|---|---|
| HI-01 | `ce60645` | stamp lastUpdated only on success, show failures, cap retries with backoff |
| HI-02/03/10/07 | `eae4c36` | state-machine lifecycle (prepare-then-swap reload, verified stop, cancellable restart, strong service ref) |
| HI-04/05/08 | `d80065f` | validated DNS bootstrap + no poisoned server pinning + loopback-only HTTP inbound |
| HI-09 | `d51b9e5` | idempotent migrations in every process; an empty ruleset list stays empty |
| HI-06 | `6b47629` | never adopt the VPN network as upstream (NOT_VPN request + guard) |

**Commit grouping (deviation, stated for review):** the prompt asked for one commit per ID and four separate
lifecycle commits. HI-02/03/10/07 are one interleaved rewrite of the *same* state machine in
`CoreServiceManager.kt` (single file, overlapping hunks) and HI-04/05/08 share the DNS/inbound block of
`CoreConfigManager.kt`; splitting by hunk was not possible non-interactively. They are therefore grouped by design
unit, every ID is named in the message, and each is documented separately below. No ID was renumbered.

## 3. Per-ID results

### HI-01 — `lastUpdated` only after a real update · **fixed**

* **Root:** the worker stamped `lastUpdated` and rescheduled before the fetch, then returned success; a blocked
  host looked "updated" and the next attempt waited a full interval.
* **Diff:** `UpdateTask` now performs the update (`AngConfigManager.updateConfigViaSub`), reads the outcome and
  returns `Result.retry()` with exponential backoff (30 s base) until
  `SubscriptionRetryPolicy.MAX_CONSECUTIVE_FAILURES = 5`, then `Result.failure()` (wait for the interval or a
  manual refresh). `AngConfigManager.recordUpdateOutcome` persists `lastError`, `lastFailureAt`,
  `consecutiveFailures` and clears them on success. The interval comes from the per-subscription `updateInterval`
  pref (bounded by `SUBSCRIPTION_MIN_INTERVAL_MINUTES`); the hard-coded `120` is gone. The list row shows
  "Last update failed: <time>" (en + fa).
* **Tests:** `SubscriptionWorkerTest` (4) — retry up to the cap, success never retries, interval bounds, status
  fields device-local.
* **Backup dependency:** `BackupManager.collect()` strips the three status fields from the exported subscription,
  so a restore cannot import another device's failures.
* **Risk:** the periodic run no longer shows the foreground "updating" notification (the worker owns the work).
  Manual "update all" still uses the service and keeps its notification.

### HI-02 — reload without a long blackhole · **fixed**

* **Root:** `reloadCore()` held `coreLock` across `stopLoop()` *and* the full config rebuild, whose system-DNS
  lookups block; the TUN stayed up with no core and a user stop could not take the lock.
* **Diff:** prepare → swap. `buildConfigWithWatchdog()` builds the config **before** the lock under a 3 s
  `withTimeoutOrNull`; a failed/timed-out build keeps the running core untouched and reports
  `MSG_STATE_START_FAILURE`. Only stop+start run under the lock, and the stop is verified (HI-03). A newer handover
  or a user stop bumps the lifecycle generation, so the in-flight reload is superseded instead of swapping a stale
  config. H-16 is fixed by `ReloadBackoff`: the delay grows to 30 s and resets only on a reload that reported
  success (`onHandover` now returns `Boolean`).
* **Tests:** `LifecycleStateMachineTest` — reload only from RUNNING, superseded by stop, monotonic backoff.
* **Risk:** the build window (≤3 s) is still time the *old* core serves traffic — the intended trade-off versus a
  blackhole. C-05 (reload storm on a flapping cell) still needs a device probe for the observable effect.

### HI-03 — stop is verified, not timed · **fixed**

* **Root:** `CountDownLatch.await(400 ms)` then teardown regardless; the 500 ms restart could hit
  "core already running" and leave the VPN off.
* **Diff:** after `stopLoop()` the code polls `isRunning()` through `StopVerification.awaitStopped` (20 × 100 ms).
  When the core survives, `stopCoreLoop()` returns `false`, the state becomes `FAILED`, and the TUN descriptor is
  **kept open** (`stopAllService` closes it only on a confirmed stop) instead of leaving a live core reading a dead
  interface. Teardown order: HEV → LAN sharing → core (verified) → Aether (+PID file, CR-06) → fd.
* **Tests:** verified stop after a partial stop, failure within the budget, no polling when already stopped.
* **Risk:** a core that never stops keeps the interface open until the process dies; the failure is logged and
  surfaced as `FAILED` instead of a silent blackhole.

### HI-10 — a queued restart can be cancelled · **fixed**

* **Root:** the delayed restart was fire-and-forget; `MSG_STATE_STOP` inside the 500 ms window did not cancel it.
* **Diff:** `ReceiveMessageHandler` claims `lifecycle.beginStop()` (a generation) for stop *and* restart; the
  restart coroutine re-checks `isRestartStillWanted(generation)` after `delay(500)` and skips `startService` when
  the user stopped (or another restart arrived), logging the cancellation.
* **Tests:** restart cancelled by a stop and by another restart.

### HI-07 — strong service handle · **fixed**

* **Root:** `serviceControl` was a `SoftReference` the GC could clear while the service was alive.
* **Diff:** `ServiceHandle<T>` (strong `@Volatile` field + `clearIfCurrent`) wraps the reference;
  `CoreServiceManager.serviceControl` delegates to it and `getService()`/`NotificationManager` use it directly.
  The three shells assign `serviceControl = this` and clear it in `onDestroy` only when it is still current.
* **Tests:** `ServiceRefTest` (3) — survives an explicit `System.gc()`, a late `clearIfCurrent` from a previous
  instance does not detach the new one, `set(null)` clears.
* **Device step:** `am send-trim-memory` loop (pending).

### HI-08 — shared HTTP inbound is safe · **fixed**

* **Root:** the HTTP inbound was cloned from SOCKS, inheriting `0.0.0.0` while its auth was cleared; a partial
  credential pair also degraded a LAN SOCKS listener to `noauth`.
* **Diff:** `InboundPolicy` decides both listeners. `http-local` is **always** loopback (it only feeds the
  platform proxy), and a *partial* SOCKS credential pair forces the SOCKS listener to loopback too. Sharing with
  complete credentials and sharing with no credentials keep their previous SOCKS behaviour (documented).
* **Tests:** `InboundAuthSnapshotTest` (5) — HTTP always loopback, sharing without creds unchanged, complete
  creds on the LAN, partial creds force loopback.
* **Risk:** a user who deliberately wants a LAN HTTP proxy loses it (the platform proxy never needed it). The
  existing sharing toast still explains the exposure.

### HI-09 — migrations once per install in any process · **fixed**

* **Root:** `AngApplication.onCreate` runs in three processes, so init/migrate ran three times; the
  `isNullOrEmpty()` seeding resurrected the default rules after the user deleted them.
* **Diff (corrected design, as instructed — no UI-process gate):** `MigrationState` defines
  `migration_version` + `routing_rulesets_initialised`. `SettingsManager.initApp` runs inside
  `MmkvManager.runExclusive` (the cross-process MMKV lock), seeds rulesets only when the marker is absent **and**
  the list is empty (existing user rules are never overwritten), and runs the migrations only while
  `migration_version < CURRENT_VERSION`, writing the marker afterwards. A daemon-only cold start (boot receiver /
  QS tile) triggers the same once-init.
* **Backup dependency:** the two markers are internal bookkeeping and are **not** in the envelope allow-list
  (`BackupManager.exportsSetting`), so a restore cannot pretend the target is already migrated; a restored empty
  ruleset list stays empty (seeding is marker-gated).
* **Tests:** `SettingsSeedTest` (4) — version/marker logic, rulesets seeded once, bookkeeping keys not exported,
  user settings exported.
* **Risk:** an install that had *never* seeded and whose user had already deleted the defaults gets them back
  once (marker absent → seed). Documented; no data is lost.

### HI-05 — resolver hostname bootstrap · **fixed**

* **Root:** only a hardcoded domain→IP table was pinned, so any other DoH/DoT hostname was resolved by the DNS
  module that was starting — a loop whenever the local DNS hijack was on.
* **Diff:** `DnsBootstrapPolicy` detects resolver hostnames (URL style, IP literals excluded), validates the
  app-side answer against bogons, and produces `{pins, unresolvedHosts}`. `CoreConfigManager.buildDnsBootstrapPlan`
  resolves once per build; the pins land in `dns.hosts` **before** the hijack, and when any resolver is unresolved
  the hijack is skipped (port 53 stays on the proxy path added by `configureDns`) with a warning. The default
  resolver stays a DoH URL with an IP literal (`https://1.1.1.1/dns-query`), which never needs bootstrapping.
* **Tests:** `DnsBootstrapTest` (6) — hostname detection, pins only validated, unresolved reported, bogons,
  dedupe, IP-literal resolvers.
* **Risk:** an unresolvable resolver now silently loses the DNS-module hijack (logged). The UI does not yet
  refuse it at save time — that needs the settings validator (phase 3, ME-08 territory).

### HI-04 — no authoritative pinning of a poisoned answer · **fixed**

* **Root:** the server domain was resolved with the **system** resolver before the tunnel existed and the answer
  was written into `dns.hosts`, which the core treats as authoritative.
* **Diff:** both pinning paths (`resolveOutboundDomainsToHosts`, `ensureServerHostPinned`) now go through
  `validatedPins()`: only non-bogon addresses may be pinned; local domains (`.local`, `.lan`, `localhost`) are
  exempt. A validated set is cached per domain for 24 h (`dns_pin_*` keys, excluded from the backup) and reused
  when a later answer is unusable; if nothing validated exists the domain is left **as-is** so the core resolves
  it through the configured DNS instead of dialling a wrong address.
* **Tests:** `DnsPinTest` (5) — poisoned answers never pinned, last-good reuse + TTL expiry, malformed cache,
  cache key not exported, valid addresses survive.
* **Risk:** a profile whose domain cannot be resolved anywhere now relies on the core's own resolution (it used to
  "work" by pinning whatever the system returned). That is the intended fail-safe, and the decision is logged at
  debug level.

### HI-06 — upstream is never the VPN network · **device-pending (code + JVM tests done)**

* **Root:** the `NetworkRequest` did not ask for `NOT_VPN`, so the app's own VPN network could be returned and
  passed to `setUnderlyingNetworks`.
* **Diff:** the request adds `NET_CAPABILITY_NOT_VPN`; `onAvailable` ignores networks with `TRANSPORT_VPN`;
  `onCapabilitiesChanged` uses `NetworkFilter.isUsableUpstream` before adopting a network or refreshing the
  transport hint. The handover path is untouched (VpnRoutePlanTest still green).
* **Tests:** `NetworkFilterTest` (3).
* **Device:** C-03 probe (logcat `NetworkMonitor`, compare netId with the tun) is still required; if it confirms
  the VPN was adopted before, HI-06 escalates to Critical per E1 and should move to the front of the queue.

## 4. Regression suite status

New JVM tests (41): `SubscriptionWorkerTest`, `LifecycleStateMachineTest`, `ServiceRefTest`,
`InboundAuthSnapshotTest`, `SettingsSeedTest`, `DnsBootstrapTest`, `DnsPinTest`, `NetworkFilterTest`.
Phase-1 regression suite kept green: `UrlSchemeImportTest`, `TaskerBundleTest`, `LogRedactionTest`,
`BackupEnvelopeTest` (with the new exclusions), `LegacyVlessConfigTest`, `VpnRoutePlanTest`, `AetherPidFileTest`,
plus the seven-shape snapshot suite.

## 5. Device checklist (nothing below was executed: `adb devices` was empty)

| Item | Steps | Expected |
|---|---|---|
| HI-02/HI-03 | Wi-Fi ↔ LTE ×10, plus a 30 s airplane gap, while connected | blackhole < 1 s per handover; no second core; state returns to RUNNING |
| HI-03/HI-10 | save-while-connected ×50; rapid tap stop during the restart window ×10 | VPN never left off; stop always wins |
| HI-07 | `adb shell am send-trim-memory <pid> MODERATE` / force GC while connected | start/stop unaffected |
| HI-08 | proxy sharing without credentials → `curl` the HTTP port from a PC | connection refused; SOCKS unchanged |
| HI-09 | delete every routing rule → reboot / force-stop → reopen; cold-start the QS tile | zero rules stay zero; tile connects with valid settings |
| HI-05 | save/connect with a custom DoH hostname (`https://dns.example.org/dns-query`) | connects; hosts contain the validated pin |
| HI-04 | profile whose server domain is poisoned locally | connects via a validated/cached address or fails loudly; never dials a bogon |
| HI-01 | block the subscription host, let the worker run | `lastUpdated` unchanged, error row shown, retries stop after 5, no battery storm |
| HI-06 / C-03 | logcat `NetworkMonitor` while connected; compare netId with the tun's | upstream is never the VPN network |
| C-04 (HEV) | HEV on, handover | data resumes; if not, register **HI-11** |
| C-05 | 5 min of `debounce=` logcat while moving | backoff grows to 30 s, no storm |
| C-06 / C-07 | boot auto-start on a recent OEM; `kill -9` the daemon in root mode | auto-start works (else **HI-12**); iptables cleaned (else **HI-13**) |

## 6. Registered findings (not fixed in this phase)

| ID | Finding | Why not here |
|---|---|---|
| LO-13 | `UpdateCheckerManager` picks the fdroid APK by `APPLICATION_ID.contains("fdroid")`, which is always false for `com.v2m.app` (`UpdateCheckerManager.kt:100`) — D-05 from the audit | Low, phase 4 (explicitly reserved) |
| LO-14 | `AppPickerViewModelTest` fails on JDK 25 (mockito-inline instrumentation) — test infrastructure, not product code | Low, phase 4 (explicitly excluded) |

No new High/Medium defect was discovered while implementing the fixes.

## 7. Limitations / notes for review

* **No device attached**, so HI-06 stays `device-pending` and the device-only rows above are acceptance steps.
* **Commit grouping** deviates from "one commit per ID" for the two design units described in §2; IDs are intact.
* `CoreConfigManager` still has no JVM seam (LO-05), so the DNS/inbound changes are verified through the extracted
  pure policies plus the seven-shape snapshot suite rather than by building a full config on the JVM.
* The periodic subscription update no longer posts the service's foreground notification (the worker owns the run);
  this is the price of knowing the outcome and capping retries.
* Manual "update all" and per-subscription refresh still go through `SubscriptionUpdateService` and are unchanged.

## 8. Rollback

Each commit is self-contained. `git revert ce60645 | eae4c36 | d80065f | d51b9e5 | 6b47629` restores the previous
behaviour; the new MMKV keys (`migration_version`, `routing_rulesets_initialised`, `dns_pin_*`) are additive and
ignored by older code, so no user data migration is required to roll back.

