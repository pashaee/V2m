# V2RayNG Issues Analysis (Full)

Generated: **2026-12-12** (second pass; supersedes the 2026-12-11 draft, kept as `ISSUES_ANALYSIS_FULL.md.bak`)
Scope: complete pre-fix analysis of `app/src/main/java/com/v2ray/ang`
Baseline: working tree after commits `44868ce` -> `9e76df9` -> `087935f`, plus uncommitted fork changes (`AetherCore*`, `AetherMasqueJson`, `SecretCipher`, modified `core/` files)
Mode: read-only review. **No source file was modified.** This document is the only artifact written.

Reference: `CLINE_ARCHITECTURE.md` (phase 1 map), `CORE_CAPABILITY_AUDIT.md` (bundled core contract).

## Method

- Full manual read of the hotspot files: `core/CoreServiceManager.kt`, `core/CoreConfigManager.kt`,
  `core/CoreOutboundBuilder.kt`, `core/CoreConfigContextBuilder.kt`, `core/CoreNativeManager.kt`,
  `core/AetherCore.kt`, `core/AetherCoreManager.kt`, `core/AetherDependency.kt`, `core/AetherMasqueJson.kt`,
  `service/CoreVpnService.kt`, `service/NetworkMonitor.kt`, `handler/MmkvManager.kt`, `handler/SettingsManager.kt`,
  `handler/AngConfigManager.kt`, `handler/SubscriptionUpdater.kt`, `ui/main/MainViewModel.kt`,
  `ui/routing/RoutingSettingActivity.kt`, `util/Utils.kt`, `util/HttpUtil.kt`, `util/SecretCipher.kt`,
  `AndroidManifest.xml`, `res/xml/backup_rules.xml`, `res/xml/data_extraction_rules.xml`,
  `res/xml/network_security_config.xml`.
- Whole-tree pattern scans: `!!`, empty `catch`, `TODO/FIXME/HACK`, `Thread.sleep`, `runBlocking`,
  `GlobalScope`, `Executors.new*`, `receiverFlags(`, `@Volatile`, `synchronized`.
- Cross-check of git history to separate already-fixed findings from open ones.

Severity scale: **Critical** (crash / data loss / security breach / tunnel dead with no recovery),
**High** (functionality broken or major performance), **Medium** (minor functionality / degradation),
**Low** (cosmetic / maintainability). Every issue also carries Frequency, Impact and Fix Complexity.

Facts that could not be verified from code alone are listed under **Section 11 (Needs further review)** and are
not counted as issues.

## Executive Summary

| Metric | Value |
|---|---|
| **Total issues identified** | **63** |
| Critical | **10** |
| High | **20** |
| Medium | **25** |
| Low | **8** |
| Issues verified at line level | 63 / 63 |
| Estimated effort - all Critical | **~36 h** |
| Estimated effort - all Critical + High | **~82 h** |

Distribution by area (each issue counted once, under its primary file):

| Area | Critical | High | Medium | Low | Total |
|---|---|---|---|---|---|
| `core/` (ServiceManager, ConfigManager, OutboundBuilder, ContextBuilder, NativeManager) | 3 | 4 | 10 | 2 | 19 |
| `core/` Aether subsystem (Core, CoreManager, Dependency, MasqueJson) | 1 | 2 | 0 | 0 | 3 |
| `service/` (CoreVpnService, NetworkMonitor) | 3 | 2 | 0 | 0 | 5 |
| `handler/` (Mmkv, Settings, AngConfig, SubscriptionUpdater) | 1 | 10 | 8 | 0 | 19 |
| `ui/main` + `ui/routing` + films | 0 | 2 | 0 | 1 | 3 |
| `util/` (Utils, HttpUtil, SecretCipher) | 2 | 0 | 5 | 4 | 11 |
| Manifest / `res/xml` | 0 | 0 | 2 | 0 | 2 |
| Cross-cutting (dead code, docs, magic values) | 0 | 0 | 0 | 1 | 1 |
| **Total** | **10** | **20** | **25** | **8** | **63** |

**One-paragraph summary.** The tunnel start path is now off the main thread (that earlier fix holds), but its
teardown is not symmetric: `CoreVpnService.onDestroy()` cancels the start coroutine without joining it, and
`CoreServiceManager.stopCoreLoop()` waits only 400 ms for the native stop before closing state and the TUN fd
anyway. A network handover reload holds the same lock across a native stop plus a full config rebuild, so a
handover can serialize against start/stop for seconds and, if a stop lands mid-reload, leave the core down while
the VPN is still up (blackhole). On top of that: the resolver pool in `HttpUtil` can be permanently starved by two
uninterruptible DNS lookups; the HTTP inbound is cloned from the SOCKS inbound with authentication cleared, which
becomes an open LAN proxy when proxy sharing is enabled; and the new Aether subsystem starts a child process
while holding a lock for up to 25 s with a liveness check that only proves *something* listens on the port, and it
has no supervision if the process dies later. The storage layer has moved to Keystore encryption, but a single
Keystore failure turns every profile unreadable with no recovery path, and several MMKV writes are non-atomic
across the app's multiple processes. The subscription worker resets its own timer before the update runs and
always reports success, so a failed update is silently postponed for two hours.

### Top 5 critical problems (one line each)

1. **Start/teardown race in `CoreVpnService`** - `onDestroy()` cancels the bootstrap coroutine without awaiting
   it, so a start that is past its last cancellation point can call `startCoreLoop()` on an interface that
   `stopAllService()` has already closed, leaving a core on a dead fd (`CoreVpnService.kt:83-96,127-153,411-437`).
2. **`stopCoreLoop()` gives up after 400 ms and tears down anyway** - it unregisters, cancels the notification and
   clears state while the native core may still be running, and always returns `true`
   (`CoreServiceManager.kt:56,304-359`).
3. **Handover reload holds `coreLock` across `stopLoop()` + full `launchCore()`** - config synthesis (including
   blocking DNS) runs under the lock, and a concurrent stop can turn a reload into a stopped core with a live VPN
   (`CoreServiceManager.kt:469-511`).
4. **DNS resolver pool starvation** - `Future.cancel(true)` cannot interrupt `InetAddress.getAllByName`, so two
   hung lookups occupy the fixed 2-thread pool forever and every later resolution times out (`HttpUtil.kt:36-39,106-127`).
5. **Unauthenticated HTTP proxy exposed on `0.0.0.0`** - the HTTP inbound is cloned from the SOCKS inbound with
   `auth = null`; with proxy sharing on, it listens on all interfaces (`CoreConfigManager.kt:1038-1056`).

---

## 1. Critical Issues (must be fixed before anything else)

### C-01. Start/teardown race: `onDestroy()` cancels the bootstrap coroutine without joining it

**File:** `service/CoreVpnService.kt:83-96, 127-153, 411-437`
**Severity:** Critical | **Frequency:** Sometimes (stop/revoke/system kill during start) | **Impact:** User-facing (tunnel blackhole, native core on closed fd) | **Fix complexity:** Complex

**Description.**
The whole tunnel bootstrap runs on `worker`, but `onDestroy()` only calls `worker.cancel()` and then performs
teardown in the same method. `cancel()` is cooperative: a coroutine that is already past its last suspension
point (`setupVpnService()`, `startCoreInternal()` are blocking calls with no cancellation checks) keeps running
after the cancel.

```kotlin
// CoreVpnService.kt:83-96
override fun onDestroy() {
    worker.cancel()
    if (isRunning || CoreServiceManager.isRunning() || mInterface != null || tun2SocksService != null) {
        stopAllService(isForced = false)     // closes mInterface
    }
    ...
}
// CoreVpnService.kt:127-139 (may still run after cancel)
worker.launch {
    if (!setupVpnService()) { ... }
    else if (!startCoreInternal()) { stopAllService(isForced = false) }
}
```

**Symptoms.**
- Intermittent "VPN connects but no traffic" after a fast connect/disconnect or a system-initiated stop.
- Native core keeps running while the TUN descriptor is closed: Xray reads/writes a dead fd.
- Log shows `StartCore-VPN: Service destroyed` immediately followed by `StartCore-Manager: Core started successfully`.

**Root cause.**
Teardown and start share mutable state (`mInterface`, `tun2SocksService`, `isRunning`) but only teardown is
guarded (`isStoppingLock`). The start coroutine is never awaited (`job.join()`), so teardown can complete while
start is still between `builder.establish()` and `CoreServiceManager.startCoreLoop()`.

**Suggested fix.**
Keep the bootstrap `Job`, and in `onDestroy()`/`stopAllService()` `cancelAndJoin()` it on a background dispatcher
before closing the interface; add `ensureActive()` before `startCoreLoop`; re-check `mInterface` identity under
the same lock teardown uses.

**Risks of fix.**
Joining on the main thread could ANR if the native start hangs: join must run off-main, and `stopSelf()`
ordering must not change.

---

### C-02. `stopCoreLoop()` waits 400 ms for the native stop, then tears everything down anyway

**File:** `core/CoreServiceManager.kt:56, 304-359`
**Severity:** Critical | **Frequency:** Often (slow native stop, chained proxies, big configs) | **Impact:** User-facing (core left running / fd closed under it) | **Fix complexity:** Moderate

**Description.**
`stopCoreLoop()` launches `coreController.stopLoop()` in `managerScope`, waits at most
`STOP_WAIT_TIMEOUT_MS = 400` ms on a latch, then continues unconditionally: it clears state, stops the browser
dialer, stops Aether, unregisters the receiver, cancels the notification and returns `true`. Callers
(`CoreVpnService.stopAllService()`) then close the TUN fd.

```kotlin
// CoreServiceManager.kt:322-342
if (isRunning()) {
    val stopLatch = CountDownLatch(1)
    managerScope.launch { try { coreLock.withLock { if (isRunning()) coreController.stopLoop() } } ... stopLatch.countDown() }
    stopLatch.await(STOP_WAIT_TIMEOUT_MS, TimeUnit.MILLISECONDS)   // result ignored
}
...
return true                                                       // always true
```

**Symptoms.**
- On slow devices the core is still alive after the service reports stopped; the next start logs
  "Core already running" or the process keeps a socket to the server open.
- `closeVpnInterfaceSafely()` runs while the core still owns the fd.

**Root cause.**
The timeout avoids blocking forever, but `await()`'s result is discarded and the return value is hardcoded, so
callers cannot tell "stopped" from "timed out". The stop also races with `reloadCore()`, which holds `coreLock`
for a full stop+start cycle (C-03).

**Suggested fix.**
Return the `await()` result, make `stopCoreLoop()` return `false` on timeout, and have `stopAllService()` close
the fd / `stopSelf()` only after a confirmed stop (or a second, longer wait off the main thread). Keep a
`@Volatile` stopped handshake with the native callback.

**Risks of fix.**
A stuck native core would keep the VPN service alive; needs a bounded second timeout plus a force path.

---

### C-03. Handover reload holds `coreLock` across native stop + full config rebuild

**File:** `core/CoreServiceManager.kt:469-511` (called from `NetworkMonitor.kt:125-150`)
**Severity:** Critical | **Frequency:** Often (Wi-Fi <-> cellular) | **Impact:** User-facing (multi-second stall, blackhole on stop race) | **Fix complexity:** Complex

**Description.**
`reloadCore()` runs inside `coreLock.withLock { ... }` and performs `coreController.stopLoop()` followed by
`launchCore()`, which rebuilds the whole Xray configuration, including blocking DNS (`HttpUtil.resolveHostToIP`)
and the Aether readiness poll (up to 25 s). Start and stop both need the same lock.

```kotlin
// CoreServiceManager.kt:473-485
val reloaded = coreLock.withLock {
    if (isReloading || isStopping.get() || !isRunning()) return@withLock false
    isReloading = true
    try {
        coreController.stopLoop()
        if (isStopping.get()) return@withLock false   // core stopped, VPN still up
        launchCore(service, vpnInterface, isReload = true)
```

**Symptoms.**
- Tapping disconnect during a handover hangs until the reload finishes.
- If `isStopping` flips exactly between `stopLoop()` and the check, the reload returns `false` with the core
  already stopped while `CoreVpnService` keeps running: blackhole until the next event.
- A flapping network queues several reloads, each rebuilding the config synchronously.

**Root cause.**
Reload is implemented as stop+start inside the same critical section as the lifecycle, and the expensive config
build is not separated from the lock. The `isStopping` check happens after the irreversible stop.

**Suggested fix.**
Build the candidate config *before* taking the lock, then inside the lock: re-check state, stop, start from the
prebuilt config, with a watchdog that restores the previous config or tears down the VPN if start fails. Check
`isStopping` *before* `stopLoop()`; treat the post-stop check as an abort that still restores service.

**Risks of fix.**
The prebuilt config may be stale when applied; a generation counter is needed.

---

### C-04. DNS resolver pool can be permanently starved by uninterruptible lookups

**File:** `util/HttpUtil.kt:36-39, 93-143`
**Severity:** Critical | **Frequency:** Rare trigger, permanent effect | **Impact:** Latent -> user-facing after a network hiccup | **Fix complexity:** Moderate

**Description.**
`resolveHostToIP()` submits `InetAddress.getAllByName(host)` to a fixed 2-thread executor and gives up after
`DNS_TIMEOUT_MS = 1_500`. `Future.cancel(true)` sends an interrupt, but the system resolver is not interruptible:
the worker thread stays blocked inside the lookup. Two hung lookups therefore occupy both threads forever and
every later resolution times out.

```kotlin
// HttpUtil.kt:36-39
private val dnsExecutor = Executors.newFixedThreadPool(2) { runnable -> Thread(runnable, "dns-resolver").apply { isDaemon = true } }
// HttpUtil.kt:122-127
val ipList = try { task.get(DNS_TIMEOUT_MS, TimeUnit.MILLISECONDS) }
catch (e: TimeoutException) { task.cancel(true); ...; return cached?.ips }
```

**Symptoms.**
- After one bad network transition, every start logs `DNS resolution timed out for ...`.
- Server domains are no longer pinned in `dns.hosts`, so the core cannot bootstrap "DNS from the tunnel,
  tunnel from DNS" and the profile stops connecting until the process restarts.

**Root cause.**
The timeout abandons the *future*, not the *thread*. The pool has no replacement policy and no queue drain.
The same resolution runs several times per config build (M-05).

**Suggested fix.**
Do not reuse a thread that may still be blocked: use a semaphore-bounded `Thread` per lookup (abandon on
timeout, bounded by N), or drop host pinning entirely and let the core resolve through `domainStrategy`.
Add negative caching so a timed-out host is not retried on every build.

**Risks of fix.**
Abandoned threads accumulate if the resolver never returns; the semaphore bound plus process restart limits it.

---

### C-05. HTTP inbound is unauthenticated and can listen on `0.0.0.0`

**File:** `core/CoreConfigManager.kt:1005-1007, 1038-1056`
**Severity:** Critical | **Frequency:** Always when proxy sharing is on | **Impact:** User-facing / security (open LAN proxy) | **Fix complexity:** Simple

**Description.**
The dedicated HTTP inbound is made by cloning the SOCKS inbound, then `auth` and `udp` are cleared. The clone
inherits `listen`: `127.0.0.1` normally, but `0.0.0.0` when `PREF_PROXY_SHARING` is enabled. The HTTP inbound is
created whenever `httpPort != socksPort`, regardless of `PREF_APPEND_HTTP_PROXY`.

```kotlin
// CoreConfigManager.kt:1041-1048
val inbound2 = JsonUtil.fromJson(JsonUtil.toJson(inbound1), V2rayConfig.InboundBean::class.java) ?: error("Failed to clone inbound template")
inbound2.tag = EConfigType.HTTP.name.lowercase()
inbound2.port = httpPort
inbound2.protocol = EConfigType.HTTP.name.lowercase()
inbound2.settings?.auth = null
inbound2.settings?.udp = null
```

**Symptoms.**
- With "proxy sharing" enabled, any device on the same Wi-Fi can use `phone-ip:10809` as an HTTP proxy with no
  credentials, and its traffic exits through the user's tunnel.
- The port is open even when the platform HTTP-proxy feature is disabled.

**Root cause.**
Clone-based construction copies the SOCKS listener address, and authentication is deliberately removed without
a replacement.

**Suggested fix.**
Force `inbound2.listen = AppConfig.LOOPBACK` (the platform proxy and internal HTTP clients all dial loopback), or
copy the SOCKS credentials into the HTTP inbound when sharing is on. Create it only when a consumer exists.

**Risks of fix.**
Subscription-through-tunnel and `setHttpProxy` keep working because they target loopback; LAN sharing of the HTTP
port would need an explicit, authenticated opt-in.

---

### C-06. Aether core start blocks its global lock for up to 25 s, and the child process is unsupervised

**File:** `core/AetherCoreManager.kt:45, 68, 75-133, 136-155, 163-179`
**Severity:** Critical | **Frequency:** Often on slow WARP discovery | **Impact:** User-facing (disconnect freezes / silent tunnel death) | **Fix complexity:** Complex

**Description.**
`ensureStarted()` runs entirely inside `lock.withLock`, and `awaitListeners()` polls with `Thread.sleep` for up to
`READY_TIMEOUT_MS = 25_000`. `stop()` takes the same lock, and `stopCoreLoop()` calls it on the stop path, which
is often the main thread. Separately, nothing watches the child: if the Aether process dies after a successful
start, `isRunning()` becomes false but no reload or user-visible failure happens, while Xray keeps dialing the
now-closed loopback port.

```kotlin
// AetherCoreManager.kt:75-86
fun ensureStarted(context: Context, core: AetherCore): Boolean = lock.withLock {
    ...
    if (isRunning() && runningIdentity == core.identity()) return true
    stopLocked()
// AetherCoreManager.kt:163-176
while (System.currentTimeMillis() < deadline) {
    if (!target.isAlive) { ... return false }
    if (isListening(port)) return true
    Thread.sleep(READY_POLL_MS)
}
```

**Symptoms.**
- Disconnecting while the Aether core is starting blocks the caller for up to 25 s ("app not responding").
- After the Aether process crashes, the UI still shows Connected but nothing passes traffic.
- `runningIdentity` and `process` disagree after an unexpected exit.

**Root cause.**
Readiness waiting is inside the mutex, and there is no process supervisor or exit callback.

**Suggested fix.**
Take a snapshot under the lock, release it, wait for readiness outside, then re-acquire and re-validate identity.
Add a daemon watchdog (`process.waitFor()` in a coroutine) that clears state and triggers `reloadCore()` or posts a
failure when the process exits unexpectedly. Clear `runningIdentity` whenever `process` is dead.

**Risks of fix.**
Two concurrent starts could race after the lock is released; the identity re-check must reject the loser.

---

### C-07. Stale start-lock recovery can break mutual exclusion

**File:** `service/CoreVpnService.kt:110-124`
**Severity:** Critical | **Frequency:** Rare | **Impact:** User-facing (double interface / double core) | **Fix complexity:** Moderate

**Description.**
When the system restarts the VPN and the recorded acquisition stamp is older than 90 s, the new
`onStartCommand` calls `startLock.unlock()` even though the previous holder may still be running: age is not
proof of death. Kotlin's `Mutex` does not check the unlocking coroutine, so two bootstraps then run concurrently.

```kotlin
// CoreVpnService.kt:111-118
if (isSystemVpnStart && startLockAcquiredElapsed > 0L && now - startLockAcquiredElapsed > START_LOCK_STALE_MS) {
    startLockAcquiredElapsed = 0L
    startLock.unlock()
}
```

**Symptoms.**
- Two `builder.establish()` calls in a row (the second closes the first via `closeVpnInterfaceSafely`).
- "Core already running" or port-in-use errors on start.
- The `finally` of the first bootstrap unlocks a mutex it no longer owns.

**Root cause.**
Liveness is inferred from a timestamp instead of the actual coroutine job.

**Suggested fix.**
Track the bootstrap `Job`; on a stale lock, `cancelAndJoin()` that job (with a timeout) before starting a new one,
and only unlock from the owner's `finally`.

**Risks of fix.**
A hung native call ignores cancellation; the join needs a timeout plus a hard process restart fallback.

---

### C-08. `NetworkMonitor` sets the underlying network from *any* network callback

**File:** `service/NetworkMonitor.kt:78-87`
**Severity:** Critical | **Frequency:** Always on multi-network capability churn | **Impact:** Latent -> user-facing (traffic stall) | **Fix complexity:** Simple

**Description.**
`onCapabilitiesChanged` calls `onUnderlyingNetworksChanged(arrayOf(network))` unconditionally. The guard
`network == upstream` is applied only to the cellular hint. Connectivity delivers capability updates for every
network that matches the request, so the VPN can be told its underlying network is a secondary one.

```kotlin
// NetworkMonitor.kt:78-87
override fun onCapabilitiesChanged(network: Network, networkCapabilities: NetworkCapabilities) {
    val cellular = !networkCapabilities.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) && ...
    if (network == upstream) { upstreamIsCellular = cellular }
    onUnderlyingNetworksChanged(arrayOf(network))          // no upstream check
}
```

**Symptoms.**
- Traffic stalls or drops after a network capability update on a non-default network.
- `setUnderlyingNetworks` disagrees with the network the core is actually using.

**Root cause.**
The equality guard was added for the transport hint but not for the network setter.

**Suggested fix.**
Wrap the setter in `if (network == upstream)`. On `onLost`, clear `upstream` and call
`onUnderlyingNetworksChanged(null)` exactly once.

**Risks of fix.**
If the upstream reference is stale, updates are ignored; `onAvailable` must remain the single source of truth.

---

### C-09. Subscription worker resets its timer before updating and always reports success

**File:** `handler/SubscriptionUpdater.kt:85-90, 164-186`
**Severity:** Critical | **Frequency:** Always on failure | **Impact:** User-facing (stale subscription, no error) | **Fix complexity:** Simple

**Description.**
`UpdateTask.doWork()` calls `updateLastUpdatedAndReschedule()` *before* the actual update is requested. That sets
`lastUpdated = now` and re-enqueues the periodic work with `REPLACE` and a ~2 h initial delay. The worker then
returns `Result.success()` unconditionally, with no retry or backoff.

```kotlin
// SubscriptionUpdater.kt:177-184
updateLastUpdatedAndReschedule(applicationContext, subId)
MessageHelper.sendMsg2SubscriptionService(applicationContext, SubscriptionUpdateMessage(AppConfig.MSG_SUB_UPDATE_START, true, listOf(subId)))
return Result.success()
```

**Symptoms.**
- A failed subscription update is not retried for two hours.
- No failure notification or retry; the UI shows the old server list.
- The update service may still be running when the timer has already been reset.

**Root cause.**
A side effect (timer reset) is performed before the work, and the result is hardcoded to success.

**Suggested fix.**
Send the update request first, await its outcome, set `lastUpdated` only on success, and return
`Result.retry()` with exponential backoff on failure. Remove the hardcoded interval (see M-21).

**Risks of fix.**
WorkManager retry storms; configure `BackoffPolicy.EXPONENTIAL` with a sane minimum.

---

### C-10. Keystore failure silently makes every stored profile unreadable

**File:** `util/SecretCipher.kt:44-96`; `handler/MmkvManager.kt:107-117, 267-276`
**Severity:** Critical | **Frequency:** Sometimes (restore, OEM lock change, Keystore reset) | **Impact:** User-facing (apparent data loss) | **Fix complexity:** Moderate

**Description.**
Profile, raw-config, subscription and WebDAV payloads are encrypted with a Keystore-held AES key.
`decryptOrSelf()` returns `""` on any decryption error, and `decodeServerConfig()` then returns `null`, which is
indistinguishable from "this profile does not exist". `encrypt()` also falls back to plaintext on failure.

```kotlin
// SecretCipher.kt:88-96
} catch (e: Exception) {
    LogUtil.e(AppConfig.TAG, "SecretCipher: decryption failed, value dropped", e)
    ""
}
// MmkvManager.kt:271-275
val json = decodeSecure(profileFullStorage, guid)
if (json.isNullOrBlank()) return null
```

**Symptoms.**
- After a device restore or an OS upgrade that invalidates the key: every profile disappears, the selected
  server is "Failed to decode server config", and subscriptions look empty.
- No message explains why; the only trace is a log line.
- If encryption failed at write time, some entries are quietly plaintext while others are encrypted.

**Root cause.**
Errors are mapped to empty values instead of a distinct "unreadable" state, and there is no recovery or
notification path. Keystore keys are non-exportable by design, so backups cannot restore them.

**Suggested fix.**
Return a sealed result (`Decoded(text)`, `LegacyPlaintext(text)`, `Unreadable`) from `decodeSecure`; keep
unreadable entries listed with an explicit "cannot decrypt, re-import" marker instead of dropping them; make
`encrypt()` failure fail the write (or tag it) rather than store plaintext; log the first failure with an
actionable user message.

**Risks of fix.**
Keeping unreadable ciphertext around may confuse UI; a "clear unreadable" action is needed. Do not make the key
exportable: that would defeat the security goal.

---

## 2. High Priority Issues

### H-01. Two processes write the connection timer with different formats

**File:** `ui/main/MainViewModel.kt:779-798`; `core/CoreServiceManager.kt:417-442`
**Severity:** High | **Frequency:** Always | **Impact:** User-facing (wrong connection timer) | **Fix complexity:** Simple

**Description.**
The UI process writes `v2m_start_time` on every running-state change (full key name spelled out inline), while
the daemon writes the same key plus `v2m_start_elapsed` and `v2m_start_boot_count` in
`saveConnectionTimerState()`. The UI writes `"0"` on stop; the core writes `""`. Both stores are MMKV in
multi-process mode, so last-writer-wins with two different encodings.

```kotlin
// MainViewModel.kt:783-788
if (running) { ... if (savedTimeStr.isNullOrEmpty() || savedTimeStr == "0") encodeSettings("v2m_start_time", System.currentTimeMillis().toString()) }
else { encodeSettings("v2m_start_time", "0") }
// CoreServiceManager.kt:426-428
encodeSettings(KEY_START_TIME, nowWall.toString())
encodeSettings(KEY_START_ELAPSED, nowElapsed.toString())
encodeSettings(KEY_START_BOOT_COUNT, bootCount.toString())
```

**Symptoms.**
- The timer occasionally restarts or jumps when the UI and the service race (connect from the tile vs the app).
- After a reboot the wall-clock value is still trusted even though the boot count changed.

**Root cause.**
The timer state has two owners and no single accessor; the UI duplicates the core's logic with a different
sentinel.

**Suggested fix.**
Move all timer reads/writes into one helper (in `MmkvManager` or a `ConnectionTimer` object), keep the boot-count
check in one place, and have the UI only *read* the state emitted by the service broadcast.

**Risks of fix.**
The UI must still render something during the brief window before the service replies.

---

### H-02. Deleting all routing rules silently restores the defaults

**File:** `handler/SettingsManager.kt:94-100`; `handler/MmkvManager.kt:826-831`
**Severity:** High | **Frequency:** Always | **Impact:** User-facing (user policy is overridden) | **Fix complexity:** Simple

**Description.**
`encodeRoutingRulesets(empty)` stores `""`, and `initRoutingRulesets()` re-seeds the default preset whenever the
decoded list `isNullOrEmpty()`. A user who intentionally removes every rule gets them back on the next process
start, and `RoutingSettingActivity` even exposes "Restore V2m Defaults".

```kotlin
// SettingsManager.kt:94-100
val exist = MmkvManager.decodeRoutingRulesets()
if (exist.isNullOrEmpty()) {
    val rulesetList = getDefaultV2mRulesets() ?: getPresetRoutingRulesets(context)
    MmkvManager.encodeRoutingRulesets(rulesetList)
}
```

**Symptoms.**
- "I deleted all rules" comes back after a restart.
- An empty rule list cannot be distinguished from "never initialized".

**Root cause.**
Absence of data is overloaded as "first launch".

**Suggested fix.**
Store an initialization marker (`routing_initialized = true`) and only seed when the marker is absent; an empty
list is then a valid user choice. Keep the explicit restore action in the UI.

**Risks of fix.**
Existing installs without the marker keep the current behavior once, then respect the empty list.

---

### H-03. Remarks-based profile lookup decrypts the whole profile store once per tag

**File:** `handler/SettingsManager.kt:255-263`; callers `core/CoreConfigContextBuilder.kt:123, 271`, `core/AetherDependency.kt:67`
**Severity:** High | **Frequency:** Always with many profiles | **Impact:** Internal -> user-facing (slow start/reload) | **Fix complexity:** Moderate

**Description.**
`getServerViaRemarks()` calls `decodeAllServerList()` and then `decodeServerConfig()` (JSON parse plus AES-GCM
decrypt) for every profile until a match. It is called for every distinct routing tag, every policy-group
fallback tag, every proxy-chain remark, and again from `AetherDependency.resolveFor()` on each core start or
handover reload. With N profiles and M tags this is O(N×M) decryptions on the start path.

**Symptoms.**
- Start and network-handover reload take seconds on large subscriptions.
- Repeated `Resolved routing outbound: ...` log lines, each preceded by a full scan.

**Root cause.**
No remarks -> GUID index exists, and the lookup is re-run instead of being computed once per config generation.

**Suggested fix.**
Build a `Map<String, String>` (remarks -> guid) once per build (from the server list plus decoded profiles),
pass it to the context builder and to `AetherDependency`, and keep first-match semantics for duplicate remarks.
Optionally persist the index in MMKV and invalidate it on profile changes.

**Risks of fix.**
Duplicate remarks are common in subscriptions; the index must preserve the current "first in list order" result.

---

### H-04. Dynamic SOCKS port can collide with the Aether listeners or the HTTP port

**File:** `handler/SettingsManager.kt:320-365, 351-357`; `AppConfig.PORT_AETHER_SOCKS/PORT_AETHER_TOR`
**Severity:** High | **Frequency:** Sometimes (dynamic port enabled) | **Impact:** User-facing (start fails, port in use) | **Fix complexity:** Simple

**Description.**
`generateRandomSocksPort()` returns `Random.nextInt(10000, 65535)` with no availability check. `getHttpPort()` is
`socksPort + 1`, and the Aether core always binds 1819 (and 1820 with Tor). A random draw can equal 1818 (HTTP =
1819), 1819, 1820, or any port owned by another app. `getSocksPort()` also reads `runtimeSocksPort` without the
`@Synchronized` used by `refreshRuntimeSocksPort()`.

```kotlin
// SettingsManager.kt:363-365
private fun generateRandomSocksPort(): Int = Random.nextInt(10000, 65535)
```

**Symptoms.**
- `address already in use` on start, most visibly with Aether profiles.
- The platform HTTP proxy points at a port that another app owns.

**Root cause.**
Random selection without validation or reserved-port exclusion.

**Suggested fix.**
Pick a port pair by binding `ServerSocket(0)` for socks and socks+1, exclude the Aether ports, and keep the sockets until the core binds (or let the core choose and read it back). Make the runtime port access synchronized.

**Risks of fix.**
TOCTOU remains between selection and core bind; the robust option is OS-assigned ports end to end.

---

### H-05. VPN MTU is read from settings without any range validation

**File:** `handler/SettingsManager.kt:518-520`; used at `service/CoreVpnService.kt:257`, `core/CoreConfigManager.kt:1064`
**Severity:** High | **Frequency:** Sometimes (malformed setting) | **Impact:** User-facing (VPN refuses to start) | **Fix complexity:** Trivial

**Description.**
`getVpnMtu()` is `Utils.parseInt(raw, VPN_MTU)`: any integer is accepted. The value goes to
`Builder.setMtu()` and to the tun inbound. `setMtu(0)` or a negative value throws `IllegalArgumentException`, and
values above the platform maximum are rejected too, so the whole start fails.

```kotlin
// SettingsManager.kt:518-520
fun getVpnMtu(): Int = Utils.parseInt(MmkvManager.decodeSettingsString(AppConfig.PREF_VPN_MTU), AppConfig.VPN_MTU)
```

**Symptoms.**
- After editing MTU to `0`, empty-leading text or a huge number, connect fails with the generic failure toast.
- The only clue is a stack trace in logcat (`builder.establish()`).

**Root cause.**
The settings editor stores free text; no clamp exists between storage and the builder.

**Suggested fix.**
`coerceIn(1280, 9000)` (or `Builder`'s documented range), log when clamping, and validate in the settings UI.

**Risks of fix.** A user's intentionally large MTU is silently reduced; the warning log covers it.

---

### H-06. Deleting a subscription removes payloads another group may still index

**File:** `handler/MmkvManager.kt:441-454`
**Severity:** High | **Frequency:** Rare (profile indexed by two groups) | **Impact:** Latent -> data loss | **Fix complexity:** Moderate

**Description.**
`removeServerViaSubid()` deletes every payload referenced by the target group's index without checking other groups' indexes. `saveServerProfiles()` does perform that check
(`decodeServersReferencedByOtherGroups`), so the two delete paths disagree.

```kotlin
// MmkvManager.kt:444-452
val serverList = decodeServerList(subId).toList()
...
removeProfilePayloads(serverList)
persistServerList(mutableListOf(), subId)
```

**Symptoms.**
- A profile disappears from another subscription after deleting one subscription.
- The other group's index still lists the GUID, so it renders as a broken entry.

**Root cause.**
Missing cross-group reference check in the removal path.

**Suggested fix.**
Filter the removal list with `decodeServersReferencedByOtherGroups(subId)` exactly like `saveServerProfiles`,
inside the same `withProfileIndexLock`.

**Risks of fix.** Slower deletion; the check must run under the lock to avoid a concurrent save resurrecting a GUID.

---

### H-07. Server delay is a non-atomic read-modify-write across processes

**File:** `handler/MmkvManager.kt:502-509`
**Severity:** High | **Frequency:** Sometimes (test + clear concurrently) | **Impact:** Internal (wrong latency badges, lost results) | **Fix complexity:** Simple

**Description.**
`encodeServerTestDelayMillis()` decodes the affiliation JSON, mutates `testDelayMillis` and writes it back. The MMKV store is opened in `MULTI_PROCESS_MODE` and the read-modify-write is not guarded by any lock, so a concurrent `clearAllTestDelayResults()` or a second test worker overwrites the other's value.

```kotlin
// MmkvManager.kt:502-509
val aff = decodeServerAffiliationInfo(guid) ?: ServerAffiliationInfo()
aff.testDelayMillis = testResult
serverAffStorage.encode(guid, JsonUtil.toJson(aff))
```

**Symptoms.**
- A cleared delay reappears, or a fresh test result is lost.
- Sorting by test results uses stale values.

**Root cause.** Read-modify-write without a process-wide lock on a multi-process store.

**Suggested fix.** Store the delay under its own key (`DELAY_<guid>`) so the write is atomic, or wrap in the MMKV lock used by `withProfileIndexLock`.

**Risks of fix.** A key-format migration for existing data.

---

### H-08. Raw config write result is ignored

**File:** `handler/MmkvManager.kt:584-586`
**Severity:** High | **Frequency:** Rare (storage full / MMKV failure) | **Impact:** Latent -> user-facing (custom profile cannot start) | **Fix complexity:** Trivial

**Description.**
`encodeServerRaw()` discards the boolean returned by `encodeSecure`, unlike the profile path which throws `ProfileStorageException`. A failed write leaves a Custom profile that exists in the list but has no raw JSON; `buildV2rayCustomConfig()` then returns "config is empty" or falls back to the unified path.

```kotlin
// MmkvManager.kt:584-586
fun encodeServerRaw(guid: String, config: String) {
    encodeSecure(serverRawStorage, guid, config)
}
```

**Symptoms.** Custom profile shows in the UI but fails to start with an opaque error; the user has no hint that storage failed.

**Root cause.** Inconsistent error handling between the two payload writers.

**Suggested fix.** `requireStorageWrite(encodeSecure(...), "Failed to save raw profile payload")` and let the import UI show the failure.

**Risks of fix.** Imports now fail loudly where they previously "succeeded" - intended.

---

### H-09. Multi-process settings writes are unsynchronized

**File:** `handler/MmkvManager.kt:153-166, 843-900`
**Severity:** High | **Frequency:** Often | **Impact:** Internal -> user-facing (toggle reverts, inconsistent config) | **Fix complexity:** Moderate

**Description.**
`settingsStorage` is opened with `MULTI_PROCESS_MODE`, and four processes write it (UI, `:RunSoLibV2RayDaemon`, `:bg` WorkManager, and the RemoteWorkManager service). `encodeSettings()` performs no locking, and multi-key updates (for example SOCKS port + username + password) are not atomic as a set. Runtime code also re-reads settings many times during a single start (`isVpnMode()`, `getSocksPort()`, `isUsingHevTun()` appear in several builders), so a change mid-start can produce a config that mixes old and new values.

**Symptoms.**
- A toggle flips back after being changed while the tunnel is starting.
- The port used by `CoreVpnService.Builder` differs from the port inside the generated config when the dynamic port is refreshed.

**Root cause.** Shared mutable storage across processes without a snapshot or a lock.

**Suggested fix.** Take one settings snapshot at the beginning of a start/reload and pass it down; guard multi-key writes with the MMKV lock; make the daemon read-only for runtime settings.

**Risks of fix.** A stale snapshot for long-running sessions; refresh on reload.

---

### H-10. A Custom config with several MASQUE outbounds silently uses only the first

**File:** `core/AetherMasqueJson.kt:142-173`; `core/AetherDependency.kt:81-98`
**Severity:** High | **Frequency:** Rare (multi-MASQUE Custom JSON) | **Impact:** Latent (wrong tunnel, no error) | **Fix complexity:** Moderate

**Description.**
`convert()` derives a single `AetherCore` from `masqueOutbounds.first()` and then replaces every MASQUE outbound with a SOCKS outbound pointing at the same loopback port. `AetherDependency.resolveCustom()` also reads only the first MASQUE outbound (`coreOf`). Two outbounds with different endpoints therefore both dial the first core.

```kotlin
// AetherMasqueJson.kt:147-159
val core = coreOfOutbound(masqueOutbounds.first(), socksPort)
...
for (index in 0 until outbounds.size()) { ... outbounds.set(index, socksOutbound(tag, socksPort)) }
```

**Symptoms.** The second peer is never contacted; traffic silently exits through the first endpoint; no warning.

**Root cause.** A single-core assumption is applied to a config that may describe several.

**Suggested fix.** Detect heterogeneous MASQUE outbounds and return `Resolution.Conflicting` with a clear message, or allocate a distinct loopback port and core per endpoint.

**Risks of fix.** Multi-core port allocation and lifecycle complexity.

---

### H-11. Hysteria2 outbound builder mutates the shared ProfileItem

**File:** `core/CoreOutboundBuilder.kt:439-460`
**Severity:** High | **Frequency:** Always for Hysteria2 | **Impact:** Internal -> user-facing (editor/export show rewritten fields) | **Fix complexity:** Simple

**Description.**
`toOutboundHysteria2()` writes into the object it received rather than into a copy.

```kotlin
// CoreOutboundBuilder.kt:442-443
profileItem.network = NetworkType.HYSTERIA.type
profileItem.alpn = "h3"
```

`ProfileItem` is a mutable data class also used for display, editing and share-link generation.

**Symptoms.**
- After connecting with a Hysteria2 profile, the editor shows `network = hysteria` and `alpn = h3` even if the user set something else.
- An exported/share link differs from the imported one.

**Root cause.** The builder has side effects on its input.

**Suggested fix.** `val profile = profileItem.copy(network = NetworkType.HYSTERIA.type, alpn = "h3")` and use `profile` locally.

**Risks of fix.** None; the persisted item stays untouched.

---

### H-12. A global-setting error silently removes the profile from the running config

**File:** `core/CoreOutboundBuilder.kt:34-52, 73-139`
**Severity:** High | **Frequency:** Rare (malformed setting) | **Impact:** Latent -> user-facing (selected server silently unused) | **Fix complexity:** Simple

**Description.**
`updateOutboundWithGlobalSettings()` catches every exception, logs it, and returns `false`; `convert()` then returns `null`. Every caller in `CoreConfigManager` treats `null` as "skip this member" with only a warning, including for the *primary* outbound.

```kotlin
// CoreOutboundBuilder.kt:134-137
} catch (e: Exception) {
    LogUtil.e(AppConfig.TAG, "Failed to update outbound with global settings", e)
    return false
}
```

**Symptoms.**
- The selected profile is silently absent from the config; the core starts on direct/block or fails to start.
- A policy group shrinks without telling anyone.
- Only clue: `Could not convert ... outbound ... skipping` in logcat.

**Root cause.** A failure to apply *global* defaults is reported as an invalid *profile*.

**Suggested fix.** Apply defaults on failure and keep the profile; for the primary outbound, abort the start with a readable reason instead of skipping.

**Risks of fix.** Some starts that "worked" with a degraded config now fail - which is the honest outcome.

---

### H-13. `!!` on nullable UI state inside composition can crash

**File:** `ui/films/FilmsActivity.kt:304, 689, 1245`; `ui/main/MainScreen.kt:455`
**Severity:** High | **Frequency:** Rare (fast back/dismiss race) | **Impact:** User-facing (crash) | **Fix complexity:** Trivial

**Description.**
Nullable state is checked for null and then force-unwrapped in the same composition. Because these are delegated `by remember { mutableStateOf(...) }` properties, Kotlin cannot smart-cast them, and the value can change between the check and the use (another coroutine or a `BackHandler` sets it to null).

```kotlin
// FilmsActivity.kt:303-304
if (playingSource != null) {
    val (videoTitle, videoUrl) = playingSource!!
// MainScreen.kt:455
val (guid, profile, more) = shareTarget!!
// FilmsActivity.kt:1244-1245
Text(text = errorMessage!!, ...)
```

**Symptoms.** `NullPointerException` crash when pressing back exactly while a player/dialog state is being torn down, or when an error is dismissed while recomposing.

**Root cause.** Force-unwrap instead of capturing the non-null value in a local.

**Suggested fix.** `val source = playingSource ?: return@...` (or `let { ... }`) at the top of the branch.

**Risks of fix.** None.

---

### H-14. Custom JSON without a `routing` section cannot be imported

**File:** `handler/AngConfigManager.kt:319-387`
**Severity:** High | **Frequency:** Always for routing-less custom configs | **Impact:** User-facing (valid config rejected) | **Fix complexity:** Simple

**Description.**
The custom-config detector is a raw substring test requiring all three keys:

```kotlin
// AngConfigManager.kt:323-326
if (server.contains("inbounds") && server.contains("outbounds") && server.contains("routing")) {
```

A valid Xray config without `routing` (very common) is not recognized; it falls through to the WireGuard check and then returns 0, so the UI reports a generic failure. `CoreConfigManager.buildV2rayCustomConfig()` handles a missing routing section perfectly well at runtime.

**Symptoms.** Pasting a working custom JSON shows "failure"; the same JSON imports if `"routing": {}` is added.

**Root cause.** String sniffing instead of structural validation.

**Suggested fix.** Parse the JSON and accept it when it is an object/array whose entries have an `outbounds` array (keep the existing precedence: batch of links first, then custom JSON).

**Risks of fix.** Random JSON could be accepted; validate the structure and still let the core reject it with a readable message.

---

### H-15. Network loss produces no reconnect decision

**File:** `service/NetworkMonitor.kt:89-91, 125-150`
**Severity:** High | **Frequency:** Often (elevator, tunnel, Wi-Fi drop) | **Impact:** User-facing (traffic dead until the next event) | **Fix complexity:** Moderate

**Description.**
`onLost()` only calls `onUnderlyingNetworksChanged(null)` and never clears `upstream` or schedules a handover. When the default network disappears and a new one appears, the reload relies on `onAvailable(previous != network)`; if the same `Network` object is re-delivered (common for cellular), no reload happens, and the core keeps using dead sockets.

```kotlin
// NetworkMonitor.kt:89-91
override fun onLost(network: Network) {
    onUnderlyingNetworksChanged(null)
}
```

**Symptoms.**
- "Connected" but no traffic after leaving and re-entering Wi-Fi coverage on some devices.
- Recovery only when the user toggles the tunnel manually.

**Root cause.** Loss is treated as an underlying-network hint, not as a topology change; upstream identity is not invalidated.

**Suggested fix.** On `onLost` for the tracked network: set `upstream = null`, mark stale, and schedule a handover (debounced) so the next `onAvailable` - or a timeout - triggers the reload.

**Risks of fix.** More reloads; debounce and the existing backoff cover it.

---

### H-16. Handover backoff pattern loops at full rate after the sixth reload

**File:** `service/NetworkMonitor.kt:125-150`
**Severity:** High | **Frequency:** Sometimes (flapping network) | **Impact:** User-facing (CPU/battery, repeated tunnel restarts) | **Fix complexity:** Simple

**Description.**
`consecutiveReloads` only ever increments on a handover and is reset only in `unregister()`. The backoff is zero when `consecutiveReloads == 0 || consecutiveReloads > 5`, so after the sixth consecutive change the delay is 0 again and every network event reloads immediately.

```kotlin
// NetworkMonitor.kt:128-131
val backoffMs = if (consecutiveReloads == 0 || consecutiveReloads > 5) 0L
else (RELOAD_BACKOFF_BASE_MS shl (consecutiveReloads - 1)).coerceAtMost(RELOAD_BACKOFF_MAX_MS)
```

**Symptoms.** On a flapping connection, core restarts every ~1 s indefinitely.

**Root cause.** Backoff is never reset on success and saturates in the wrong direction.

**Suggested fix.** Reset `consecutiveReloads` when a reload completes and the network stays stable for a window (e.g. schedule a reset timer), and keep the maximum backoff applied after N attempts instead of dropping it.

**Risks of fix.** A genuinely changing network then reloads with a persistent 30 s delay; log it and surface in the UI.

---

### H-17. `serviceControl` is a SoftReference and can vanish while the service is alive

**File:** `core/CoreServiceManager.kt:91-101, 601-603`
**Severity:** High | **Frequency:** Sometimes (memory pressure, long sessions) | **Impact:** User-facing (stop/restart stops working, leaked receiver) | **Fix complexity:** Moderate

**Description.**
The only link from the core manager to the running service is a `SoftReference`, which the GC may clear at any time. When that happens `getService()` returns null: `stopCoreLoop()` skips `unregisterReceiverSafely()` (it just sets the flag to false, leaving the receiver registered), no `MSG_STATE_STOP_SUCCESS` is broadcast, and the restart handler loses its context.

```kotlin
// CoreServiceManager.kt:91
var serviceControl: SoftReference<ServiceControl>? = null
// CoreServiceManager.kt:350-355
if (service != null) { ... unregisterReceiverSafely(service) } else { isReceiverRegistered.set(false) }
```

**Symptoms.**
- After a long session, disconnect does nothing or the UI stays "connected".
- `IntentReceiverLeaked` / `ServiceLeaked` in logs.
- `StartCore-Manager: Service is null` on start.

**Root cause.** A soft link is used for a lifecycle-owned object that has an explicit teardown point (`onDestroy` already clears it).

**Suggested fix.** Use a strong reference, cleared in `onDestroy`/`stopAllService`; or a `WeakReference` plus always unregistering using the application context.

**Risks of fix.** A missed clear leaks the service; the existing `onDestroy` clear covers it.

---

### H-18. Aether readiness check can report success for the wrong listener

**File:** `core/AetherCoreManager.kt:163-188`
**Severity:** High | **Frequency:** Sometimes (port already in use, Tor mode) | **Impact:** Latent -> user-facing (tunnel "starts" but is dead) | **Fix complexity:** Simple

**Description.**
`isListening()` only proves that *something* accepts a TCP connection on the port. If another app or a stale Aether instance owns 1819, the probe succeeds even when the new process failed to bind and exits immediately. In Tor mode the app dials `torPort` (`dialPort = torPort ?: socksPort`), but `awaitListeners` waits only for `socksPort`, so it can return before the Tor listener exists.

```kotlin
// AetherCoreManager.kt:181-188
private fun isListening(port: Int): Boolean = try {
    Socket().use { socket -> socket.connect(InetSocketAddress(AppConfig.LOOPBACK, port), READY_CONNECT_TIMEOUT_MS); true }
} catch (_: Exception) { false }
```

**Symptoms.** Start is reported successful, the UI shows Connected, and nothing passes traffic; the core log shows a bind error or an early exit.

**Root cause.** Liveness is inferred from a port probe that is not tied to the started process, and the wrong port is watched for Tor mode.

**Suggested fix.** After the probe, require `target.isAlive`; watch every listener the app will dial (`dialPort`, and both when Tor is enabled); optionally verify the socket's owning process when the platform allows it.

**Risks of fix.** Slightly longer start on slow cores - bounded by the existing timeout.

---

### H-19. Restart broadcasts start the new service before the old one has stopped

**File:** `core/CoreServiceManager.kt:681-696`
**Severity:** High | **Frequency:** Often when restarting from the tile/widget | **Impact:** User-facing (start ignored or started against a dying core) | **Fix complexity:** Moderate

**Description.**
`MSG_STATE_RESTART` is handled by launching a coroutine that calls `control.stopService()`, waits a fixed 500 ms and calls `LauncherManager.startService()`. `stopService()` returns after at most the 400 ms native-stop wait (C-02), often without the core having stopped; the fixed delay is a guess, not a signal. The ordered-broadcast result is also set before the work actually completes.

```kotlin
// CoreServiceManager.kt:686-695
val pendingResult = goAsync()
managerScope.launch(Dispatchers.Default) {
    try {
        control.stopService()
        delay(500L)
        LauncherManager.startService(appContext)
    } finally { pendingResult.finish() }
}
```

**Symptoms.**
- Restart from the quick-settings tile leaves the tunnel stopped or logs "Core already running".
- Two `establish()` calls or a start rejected because the old service still owns the fd.

**Root cause.** No completion signal from stop; a magic delay substitutes for it.

**Suggested fix.** Make the stop path return a confirmed state (see C-02) and retry the start with a bounded backoff until it succeeds; keep the ordered-broadcast resultCode truthful.

**Risks of fix.** Longer restart latency on slow cores.

---

### H-20. Profile payload is written before its index entry, with no rollback

**File:** `handler/MmkvManager.kt:286-314`
**Severity:** High | **Frequency:** Rare (storage failure) | **Impact:** Latent (orphaned data, partial import) | **Fix complexity:** Moderate

**Description.**
`encodeServerConfig()` writes the encrypted payload, then publishes the index (`persistServerList`) and possibly the selected server. Each step throws `ProfileStorageException` on failure, so a failure after the payload write leaves an unreachable payload while the caller only sees a generic error.

```kotlin
// MmkvManager.kt:289-303
requireStorageWrite(encodeSecure(profileFullStorage, key, JsonUtil.toJson(config)), "Failed to save profile payload")
...
requireStorageWrite(persistServerList(serverList, subId), "Failed to publish profile index")
```

**Symptoms.**
- Storage keeps growing with profiles that no group references.
- An import shows "failure" but the profile count changes inconsistently.

**Root cause.** Multi-store write with no transaction or compensating action.

**Suggested fix.** On index failure, remove the just-written payload (only if it was newly created), and run `removeOrphanedServerProfiles()` at startup. Alternatively write the index first and the payload second, treating a missing payload as a visible broken row rather than hidden data.

**Risks of fix.** Rollback must not delete a payload referenced by another group.

---

## 3. Medium Priority Issues

### M-01. Legacy VLESS path hardcodes public DNS and bypasses the queryStrategy capability gate

**File:** `core/CoreConfigManager.kt:199-223`
**Severity:** Medium | **Frequency:** Always for legacy VLESS+TLS ws/xhttp profiles | **Impact:** Internal | **Complexity:** Simple

**Description.** `buildCustomVlessTlsConfig()` writes its own DNS block: `https://1.1.1.1/dns-query`, a fixed `cloudflare-dns.com` host entry and `queryStrategy = "UseIP"/"UseIPv4"` unconditionally. The unified path gates the same field through `CoreConfigCapabilities` and the user's remote-DNS setting.

**Symptoms.** A user-configured remote DNS is ignored for these profiles; on a core that rejects `queryStrategy` the start fails once and falls back via the retry loop instead of never emitting it.

**Root cause.** A parallel config generator that predates the unified one.

**Suggested fix.** Reuse `configureDns()` (or at least `dnsQueryStrategy()`) in this path, or delete the legacy path (it is behind a one-release escape hatch).

**Risks.** Behavior change for users relying on the hardcoded resolver.

---

### M-02. User DNS host entries are parsed with `split(":")` and no validation

**File:** `core/CoreConfigManager.kt:1319-1328`
**Severity:** Medium | **Frequency:** Sometimes (IPv6 or malformed entry) | **Impact:** Internal | **Complexity:** Trivial

**Description.** `PREF_DNS_HOSTS` is split on commas and then `split(":", limit = 2)`. A bracketed IPv6 value or an entry with a scheme produces a bogus host key; an invalid IP produces a host entry the core may reject at load time.

```kotlin
// CoreConfigManager.kt:1321-1326
val userHostsMap = userHosts?.split(",").orEmpty()
    .filter { it.isNotBlank() && it.contains(":") }
    .associate { val parts = it.split(":", limit = 2); parts[0].trim() to parts[1].trim() }
```

**Symptoms.** DNS overrides silently do not apply, or the whole config fails to load because of one bad host entry.

**Root cause.** Free-text setting parsed without validation.

**Suggested fix.** Validate the address part with `Utils.isIpAddress`, accept bracketed IPv6, log and skip invalid entries.

**Risks.** None.

---

### M-03. A private/LAN remote DNS is only logged as a warning

**File:** `core/CoreConfigManager.kt:1206-1212`
**Severity:** Medium | **Frequency:** Sometimes (misconfigured DNS) | **Impact:** User-facing (DNS unreachable or leaking to LAN) | **Complexity:** Simple

**Description.** When every configured remote DNS is a private address, the code logs a warning and still emits it. Inside the tunnel a LAN resolver is unreachable, and a query that escapes the tunnel would leak to the local network.

**Symptoms.** All name resolution fails while the tunnel is "connected"; or DNS requests are visible on the LAN.

**Root cause.** Validation without enforcement.

**Suggested fix.** Refuse private resolvers (fall back to the default public DoH) or require an explicit opt-in, and surface it in the DNS settings UI.

**Risks.** Users on a LAN that genuinely hosts a resolver lose it; the opt-in covers them.

---

### M-04. DNS server list is an `ArrayList<Any>`

**File:** `core/CoreConfigManager.kt:1204-1230`
**Severity:** Medium | **Frequency:** Always | **Impact:** Internal (maintainability) | **Complexity:** Simple

**Description.** `servers` is declared as `ArrayList<Any>` and filled with untyped strings, then handed to a DTO that expects a mixed list of strings and server objects. Nothing checks that an entry is a valid resolver form, so a typo reaches the core as-is.

**Symptoms.** Compile-time safety is lost; invalid entries only fail at core start.

**Root cause.** The JSON schema allows strings and objects, so the Kotlin side gave up on types.

**Suggested fix.** Introduce a sealed `DnsServer(address, domains?, expectIPs?)` and serialize it explicitly.

**Risks.** None.

---

### M-05. Server domains are resolved twice per build, and pinned even when resolution is disabled

**File:** `core/CoreConfigManager.kt:1340-1408`
**Severity:** Medium | **Frequency:** Always for domain-based servers | **Impact:** User-facing (start latency) | **Complexity:** Moderate

**Description.** `resolveOutboundDomainsToHosts()` runs only when `PREF_OUTBOUND_DOMAIN_RESOLVE_METHOD == "1"`, but `ensureServerHostPinned()` runs unconditionally and calls `HttpUtil.resolveHostToIP()` for every proxy outbound whose address is not already in `dns.hosts`. The two functions duplicate the same lookup and the same `sockopt.domainStrategy = "UseIP"` mutation; with the cache they mostly share results, but the "do not resolve" setting is not honored by the second.

**Symptoms.** Start still blocks on DNS even when the user chose not to resolve; duplicated code paths diverge.

**Root cause.** A later "bootstrap" fix was added next to the earlier resolver instead of replacing it.

**Suggested fix.** Merge into one function that respects the setting (with an explicit exception for the selected server's host when needed for bootstrap).

**Risks.** Removing the unconditional pin could break the "DNS from tunnel" bootstrap for the selected server; keep that one case.

---

### M-06. `applyConnIdle` hardcodes policy level `"8"`

**File:** `core/CoreConfigManager.kt:1180-1184`
**Severity:** Medium | **Frequency:** Always with a custom template | **Impact:** Internal | **Complexity:** Trivial

**Description.** The connection-idle setting is applied to `policy.levels["8"]` or, if absent, the first level. If the template's outbounds use another level, the setting silently applies to the wrong policy (or a level nothing uses).

```kotlin
// CoreConfigManager.kt:1182
val level = policy.levels["8"] ?: policy.levels.values.firstOrNull() ?: return
```

**Symptoms.** Changing "connection idle" has no effect on some configs.

**Root cause.** Level numbers are magic values shared between the template and the builder.

**Suggested fix.** Apply the value to every level, or derive the level from the outbounds actually emitted (`AppConfig.DEFAULT_LEVEL`).

**Risks.** Applying to all levels may override a deliberate template value; document it.

---

### M-07. Unparsable Custom JSON is returned as a successful config

**File:** `core/CoreConfigManager.kt:572-582`
**Severity:** Medium | **Frequency:** Sometimes (corrupted raw config) | **Impact:** User-facing (opaque start failure) | **Complexity:** Trivial

**Description.** `buildV2rayCustomConfig()` parses the raw payload; if it is not a JSON object it returns `ConfigResult(status = true, content = raw)`. The invalid text is then handed to the core, which fails with a generic message.

```kotlin
// CoreConfigManager.kt:580-582
val result = ConfigResult(true, configContext.guid, raw)
val json = JsonUtil.parseString(raw)?.takeIf { it.isJsonObject }?.asJsonObject ?: return result
```

**Symptoms.** "Failed to start" with no hint that the profile's JSON is invalid.

**Root cause.** Parse failure treated as "nothing to post-process" rather than an error.

**Suggested fix.** Return `status = false` with `errorMessage = "Invalid custom config JSON: <parse error>"`.

**Risks.** None.

---

### M-08. A failed package-to-UID conversion leaves a rule that can never match

**File:** `core/CoreConfigManager.kt:623-638`
**Severity:** Medium | **Frequency:** Sometimes (process routing, uninstalled app) | **Impact:** Internal | **Complexity:** Simple

**Description.** When `canUseProcessRouting()` is true, `process` arrays of package names are replaced by UIDs. If `PackageUidResolver` returns nothing for a rule, the code `continue`s and leaves the package names in place; the core matches `process` against UIDs, so the rule silently never matches.

```kotlin
// CoreConfigManager.kt:634
val uids = PackageUidResolver.packageNamesToUids(context, packages).takeIf { it.isNotEmpty() } ?: continue
```

**Symptoms.** Per-app routing rules stop working after an app is uninstalled/renamed, with no log.

**Root cause.** Unresolved entries are left in the rule instead of being removed or reported.

**Suggested fix.** Log the unresolved packages and drop them from the array (or drop the rule if empty).

**Risks.** Dropping the rule changes traffic direction for that app; log loudly.

---

### M-09. Transport builder logs under the wrong tag

**File:** `core/CoreOutboundBuilder.kt:717-724, 888-898`
**Severity:** Medium | **Frequency:** Always on invalid finalMask | **Impact:** Internal (debuggability) | **Complexity:** Trivial

**Description.** `populateTransportSettings()` and `updateOutboundFinalMask()` log with the literal tag `"V2rayConfigManager"`, which no longer exists (the class is `CoreOutboundBuilder`). Logcat filters and crash triage therefore miss these messages.

**Symptoms.** Warnings about invalid finalMask JSON are invisible when filtering by `AppConfig.TAG`.

**Root cause.** Rename without updating string literals.

**Suggested fix.** Use `AppConfig.TAG` (or a class-level `TAG` constant).

**Risks.** None.

---

### M-10. "Resolve and replace domain" keeps only the first IP

**File:** `core/CoreOutboundBuilder.kt:871-886`
**Severity:** Medium | **Frequency:** Always with resolve method `2` | **Impact:** User-facing (no failover to a second IP) | **Complexity:** Simple

**Description.** With `PREF_OUTBOUND_DOMAIN_RESOLVE_METHOD == "2"` the server address is replaced by `resolvedIps.first()`, discarding the rest. Unlike the `dns.hosts` path (which stores the full list and enables happyEyeballs), the outbound gets one address and no `happyEyeballs`/`domainStrategy`, so a dead first IP has no fallback.

**Symptoms.** Connection fails when the first resolved address is unreachable, even though another A record works.

**Root cause.** Simplistic substitution.

**Suggested fix.** Keep the domain in `address` and pin all IPs in `dns.hosts` with `sockopt.domainStrategy = "UseIP"` + happyEyeballs (the same shape as `ensureServerHostPinned`).

**Risks.** None.

---

### M-11. MMKV recovery always chooses `OnErrorRecover`

**File:** `handler/MmkvManager.kt:168-171`
**Severity:** Medium | **Frequency:** Rare (corrupted store) | **Impact:** Latent (silent data loss) | **Complexity:** Simple

**Description.** `onMMKVCRCCheckFail` / `onMMKVFileLengthError` always return `MMKVRecoverStrategic.OnErrorRecover`, so a corrupted store is truncated/recovered in place with no marker and no user notice. `OnErrorDiscard` would at least be explicit; a better option is to keep a copy and report.

**Symptoms.** After a crash during a write, some profiles/subscriptions vanish without any message.

**Root cause.** "Best effort" recovery chosen unconditionally.

**Suggested fix.** Copy the damaged file aside before recovery, log the mmap ID, and tell the user that some data was recovered.

**Risks.** Extra disk usage for the backup copy; bounded by store size.

---

### M-12. Locked writes vs unlocked reads, and nested monitor + process lock

**File:** `handler/MmkvManager.kt:80-89, 191-235, 481-494`
**Severity:** Medium | **Frequency:** Often | **Impact:** Internal (torn views) | **Complexity:** Moderate

**Description.** Mutations run under `withProfileIndexLock` (JVM monitor + MMKV cross-process lock), but most readers (`getSelectServer`, `decodeServerList`, `decodeServerAffiliationInfo`) take no lock. A reader can observe a payload written but its index not yet updated (or vice versa). The lock helper also nests `synchronized(mainStorage)` around `mainStorage.lock()`, which is two different lock domains and can deadlock against any path that takes them in the opposite order.

**Symptoms.** A profile temporarily missing from the UI during a subscription update; rare main-thread hangs if another path locks MMKV first.

**Root cause.** Two overlapping lock mechanisms, applied inconsistently.

**Suggested fix.** Pick one (the MMKV cross-process lock), expose a `read { }` variant, and document that all index+payload reads go through it.

**Risks.** More contention on the start path.

---

### M-13. `removeAllServer()` leaves the legacy server list behind

**File:** `handler/MmkvManager.kt:530-548`
**Severity:** Medium | **Frequency:** Always on "remove all" | **Impact:** Latent (stale data, re-migration) | **Complexity:** Trivial

**Description.** The method clears the three payload stores and every `SUB_SERVERS_*` index, but not `KEY_ANG_CONFIGS`, the legacy index read by `readLegacyServerList()`/migration. The migration marker prevents a normal re-run, but any code path that resets the marker (or a fresh install restored from an old backup) resurrects deleted GUIDs that no longer have payloads.

**Symptoms.** Broken rows after a restore; storage not actually empty.

**Fix.** Also `mainStorage.remove(KEY_ANG_CONFIGS)`.

**Risks.** None.

---

### M-14. WebDAV config is written outside the profile lock

**File:** `handler/MmkvManager.kt:1013-1015`
**Severity:** Medium | **Frequency:** Rare (concurrent save) | **Impact:** Internal | **Complexity:** Trivial

**Description.** `encodeWebDavConfig()` writes into `mainStorage` (the store whose cross-process lock guards profile indexes) without taking that lock, while other writers use `withProfileIndexLock`. It is a different key, so no data corruption is expected, but it breaks the "mainStorage writes are locked" invariant that `removeOrphanedServerProfiles` relies on.

**Symptoms.** No visible symptom today; the invariant is silently violated.

**Fix.** Wrap in `withProfileIndexLock` or move the WebDAV config to its own MMKV store.

**Risks.** None.

---

### M-15. Compose MMKV helpers create independent state per call site

**File:** `handler/MmkvManager.kt:1032-1075`
**Severity:** Medium | **Frequency:** Often | **Impact:** Internal -> user-facing (toggle loses the other screen's change) | **Complexity:** Moderate

**Description.** `rememberMmkvString/Bool` initialize from storage once and then persist every change. Two composables (or two screens kept in the back stack) bound to the same key hold two independent `MutableState`s; changing one does not update the other, and the last writer wins on the next write. `collectLatest` also cancels the previous write if values change quickly.

```kotlin
// MmkvManager.kt:1041-1049
LaunchedEffect(key) {
    snapshotFlow { state.value }.drop(1).distinctUntilChanged()
        .collectLatest { value -> encodeSettings(key, value); SettingsChangeManager.notifySettingChanged(key) }
}
```

**Symptoms.** A setting flipped in one screen still shows the old value in another; rapid toggling loses the last write.

**Fix.** Back the helper with a shared per-key `StateFlow` (or observe `SettingsChangeManager`) and use `collect` instead of `collectLatest` for writes.

**Risks.** Shared state must be removed when no one observes it.

---

### M-16. Migrations run in every process on every start

**File:** `handler/SettingsManager.kt:78-84, 608-676`
**Severity:** Medium | **Frequency:** Every process start | **Impact:** Internal (startup cost, migration races) | **Complexity:** Simple

**Description.** `initApp()` runs `migrateServerListToSubscriptions()` and `migrateHysteria2PinSHA256()`, each of which decodes the whole server list when its marker is absent. `AngApplication` exists in UI, daemon and `:bg`, so two processes can run the same migration concurrently; the marker is written at the end, so both can rewrite the same indexes.

**Symptoms.** Slow cold start on large subscriptions; last-writer-wins on the migrated indexes.

**Fix.** Run migrations only in the UI process (or under a MMKV lock), and mark the marker before/atomically with the migration.

**Risks.** A migration interrupted mid-way needs to stay idempotent.

---

### M-17. LAN-bypass setting uses magic strings and defaults to routing everything through TUN

**File:** `handler/SettingsManager.kt:224-248`
**Severity:** Medium | **Frequency:** Always on first install | **Impact:** User-facing (LAN devices unreachable through the tunnel) | **Complexity:** Simple

**Description.** `routingRulesetsBypassLan()` reads a string preference: `"1"` = bypass, `"2"` = do not, anything else = infer from rules. When the key is absent it falls through to ruleset inspection and returns `false` if no private rule exists, so `CoreVpnService` adds `0.0.0.0/0` and LAN traffic is captured. The tri-state is encoded as strings.

```kotlin
// SettingsManager.kt:225-230
val vpnBypassLan = MmkvManager.decodeSettingsString(AppConfig.PREF_VPN_BYPASS_LAN) ?: "1"
if (vpnBypassLan == "1") return true else if (vpnBypassLan == "2") return false
```

**Symptoms.** On a fresh install, devices on the same Wi-Fi cannot reach the phone (and the phone cannot reach them) while the VPN is up.

**Root cause.** Stringly-typed tri-state with a fallback that depends on unrelated routing rules.

**Fix.** Use an enum-backed setting with an explicit default, and surface it in the UI.

**Risks.** Changing the default alters existing users' behavior; migrate explicitly.

---

### M-18. `isIpInCidr()` is IPv4-only bit math

**File:** `util/Utils.kt:512-533`
**Severity:** Medium | **Frequency:** Sometimes (IPv6 host in subscription URL) | **Impact:** Internal (wrong validation result) | **Complexity:** Simple

**Description.** The mask is computed as `-1L shl (32 - prefixLength)` and addresses are folded into a `Long`; for IPv6 this is meaningless (and a /128 shifts by -96). It is used by `isValidSubUrl()` to decide whether an http:// subscription points at a private address.

```kotlin
// Utils.kt:524-525
val mask = if (prefixLength == 0) 0L else (-1L shl (32 - prefixLength))
```

**Symptoms.** An IPv6 private URL is misclassified (cleartext subscription allowed/denied wrongly); no exception is visible because it is caught.

**Fix.** Use `java.net.InetAddress` byte arrays with the proper address length, or a small CIDR helper.

**Risks.** None.

---

### M-19. `isIpAddress()` accepts an out-of-range CIDR prefix

**File:** `util/Utils.kt:138-173`
**Severity:** Medium | **Frequency:** Sometimes (user-entered CIDR) | **Impact:** Internal (invalid rules accepted) | **Complexity:** Trivial

**Description.** For CIDR input the prefix is only checked for `toIntOrNull() != null && > -1`; `10.0.0.0/999` or `/33` passes and is later emitted as a routing rule the core rejects.

```kotlin
// Utils.kt:147-150
if (addr.contains("/")) {
    val arr = addr.split("/")
    if (arr.size == 2 && arr[1].toIntOrNull() != null && arr[1].toInt() > -1) { addr = arr[0] }
}
```

**Symptoms.** A routing rule with an invalid prefix makes the whole core config fail to load, with a generic error.

**Fix.** Validate `prefix in 0..(32 or 128)` depending on the address family.

**Risks.** None.

---

### M-20. `findRandomFreePort()` is a TOCTOU probe

**File:** `util/Utils.kt:414-416`
**Severity:** Medium | **Frequency:** Rare | **Impact:** Latent (port taken between probe and use) | **Complexity:** Simple

**Description.** The port is obtained by opening and closing a `ServerSocket(0)`. Between the close and the core/dialer binding it, another process can take it. It is used for the browser-dialer address.

```kotlin
// Utils.kt:414-416
fun findRandomFreePort(): Int = ServerSocket(0).use { it.localPort }
```

**Symptoms.** Browser dialer fails to bind; the feature silently degrades (see M-09/`reconcileBrowserDialer`).

**Fix.** Retry binding at the destination and report failure; or let the dialer bind port 0 and read it back.

**Risks.** None.

---

### M-21. Subscription auto-update interval is hardcoded to 120 minutes

**File:** `handler/SubscriptionUpdater.kt:116-117`
**Severity:** Medium | **Frequency:** Always | **Impact:** User-facing (user setting ignored) | **Complexity:** Trivial

**Description.** `scheduleOne()` ignores any configured interval and always uses 120 minutes (a documented fork customization in the code comment). `PeriodicWorkRequest` also enforces a 15-minute minimum, so very small configured values need clamping.

```kotlin
// SubscriptionUpdater.kt:116-117
// --- تغییر اختصاصی شما: تنظیم ثابتِ زمانِ آپدیت روی ۲ ساعت (۱۲۰ دقیقه) ---
val intervalMinutes = 120L
```

**Symptoms.** Changing the update interval in the UI has no effect; battery/network use is fixed.

**Fix.** Read the subscription's configured interval (with a default of 120 if that is the product decision) and clamp to WorkManager's minimum.

**Risks.** More frequent updates on metered networks; keep the "connected" constraint.

---

### M-22. A new OkHttpClient is built per request, and the redirect loop has a no-progress branch

**File:** `util/HttpUtil.kt:188-293`
**Severity:** Medium | **Frequency:** Always | **Impact:** Internal (connection pool/thread churn) | **Complexity:** Simple

**Description.** `buildOkHttpClient()` is called for every `getUrlContent*`/`downloadToFile`, so each request gets a fresh dispatcher, connection pool and thread pool instead of reusing one. In `getUrlContentWithUserAgent()`, `if (currentUrl == null) continue` does not advance anything; it only exits because the `while (redirects++ < maxRedirects)` bound is reached, ending in "Too many redirects".

```kotlin
// HttpUtil.kt:193-195
while (redirects++ < maxRedirects) {
    if (currentUrl == null) continue
```

**Symptoms.** Subscription/update checks create many short-lived threads; a null URL reports a misleading error.

**Fix.** Keep one shared client per (timeout, proxy) profile, and replace the `continue` with `throw IOException("URL is null")`.

**Risks.** Shared clients keep sockets alive; set a short keep-alive.

---

### M-23. `downloadToFile()` writes the target file non-atomically

**File:** `util/HttpUtil.java` equivalent: `util/HttpUtil.kt:314-346`
**Severity:** Medium | **Frequency:** Sometimes (interrupted download) | **Impact:** User-facing (corrupt assets) | **Complexity:** Simple

**Description.** The response body is streamed straight into `targetFile.outputStream()`. If the connection drops, the target is left truncated, and callers treat the file as downloaded.

```kotlin
// HttpUtil.kt:335-339
body.byteStream().use { input -> targetFile.outputStream().use { output -> input.copyTo(output) } }
```

**Symptoms.** A partial `geoip.dat`/ruleset breaks core start or silently disables geo rules.

**Fix.** Download to `targetFile.tmp`, verify length/optional checksum, then `renameTo(targetFile)`.

**Risks.** Extra disk space equal to the file size.

---

### M-24. Exported entry points and an FCM service widen the attack/privacy surface

**File:** `AndroidManifest.xml:194-212, 334-351, 381-387`
**Severity:** Medium | **Frequency:** Always | **Impact:** User-facing / privacy | **Complexity:** Moderate

**Description.**
- `UrlSchemeActivity` is exported for `VIEW`/`SEND` text and imports configs: any app can push a profile/subscription into the app.
- `TaskerReceiver` is exported with no permission and reacts to `FIRE_SETTING`.
- `MyFirebaseMessagingService` (fork addition) registers for FCM, which implies a Firebase token and Google Push connectivity.

```xml
<!-- AndroidManifest.xml:343-351 -->
<receiver android:name=".receiver.TaskerReceiver" android:exported="true" android:process=":RunSoLibV2RayDaemon" tools:ignore="ExportedReceiver">
    <intent-filter><action android:name="com.twofortyfouram.locale.intent.action.FIRE_SETTING" /></intent-filter>
</receiver>
```

**Symptoms.** Silent profile imports from a third-party app; FCM traffic and token even when the user never asked for push.

**Fix.** Validate Tasker bundle contents (Tasker plugin contract requires it) and document the export; confirm the URL-scheme import is the intended UX and gate it with a confirmation dialog; remove FCM if no feature needs it, or make it opt-in.

**Risks.** Breaking Tasker/QT integration or push notifications if they are real features.

---

### M-25. `allowBackup` stays on, and an undocumented local-network permission is declared

**File:** `AndroidManifest.xml:26-38, 50`
**Severity:** Medium | **Frequency:** Always | **Impact:** Privacy | **Complexity:** Simple

**Description.** The app handles server credentials and tunnel state, yet `android:allowBackup="true"` remains. The XML rules exclude `files/mmkv` and `files/assets`, which is correct today, but every future store under another path is backed up by default. `android.permission.ACCESS_LOCAL_NETWORK` is declared although it is not a permission the current min/target SDKs define, so it has no effect but signals unclear intent.

```xml
<uses-permission android:name="android.permission.ACCESS_LOCAL_NETWORK" />
<application ... android:allowBackup="true" ...>
```

**Symptoms.** Device-to-device transfer/cloud backup of any non-excluded app data; a permission that does nothing.

**Fix.** Prefer `allowBackup="false"` for a VPN client (or keep the rules and require every new store to be excluded). Remove the unknown permission unless a target SDK actually requires it.

**Risks.** Users lose accidental backup of non-secret settings; that is the intended trade-off and can be documented.

---

## 4. Low Priority Issues

### L-01. Deprecated `receiverFlags()` still returns `RECEIVER_EXPORTED` on API 33+

**File:** `util/Utils.kt:469-480`
**Severity:** Low | **Frequency:** Never (no caller) | **Impact:** Latent (a future caller reintroduces the exported control channel) | **Complexity:** Trivial

**Description.** The function is deprecated with a `ReplaceWith`, but its body still returns `RECEIVER_EXPORTED` on API 33+. A grep confirms there is no caller today; keeping an exported-by-default helper next to `registerInternalReceiver()` is a trap.

**Fix.** Delete the function (the deprecated API can be removed safely).

**Risks.** None (verified no callers).

---

### L-02. Duplicated KDoc blocks

**File:** `core/CoreServiceManager.kt:460-468`; `handler/MmkvManager.kt:401-413`
**Severity:** Low | **Frequency:** Always | **Impact:** Internal (docs drift) | **Complexity:** Trivial

**Description.** `reloadCore()` has two consecutive KDoc blocks (the first one is dead), and `removeServer()` also repeats its documentation.

**Fix.** Remove the first block.

**Risks.** None.

---

### L-03. User-visible Persian strings are hardcoded in the config builder

**File:** `core/CoreConfigManager.kt:172`; `ui/routing/RoutingSettingActivity.kt:66-71`
**Severity:** Low | **Frequency:** Always for non-Persian locales | **Impact:** User-facing (untranslated text) | **Complexity:** Simple

**Description.** `remarks.ifEmpty { "کانفیگ اختصاصی شما" }` and the routing menu labels (`"Restore V2m Defaults"`, ...) are literals, not resources, so they ignore the app locale and cannot be translated.

**Fix.** Move them to `strings.xml` with translations.

**Risks.** None.

---

### L-04. The UI duplicates the timer key as a string literal

**File:** `ui/main/MainViewModel.kt:783-788`
**Severity:** Low | **Frequency:** Always | **Impact:** Internal (drift) | **Complexity:** Trivial

**Description.** `encodeSettings("v2m_start_time", ...)` uses a literal while the daemon uses `KEY_START_TIME`
(`CoreServiceManager.kt:417`). A rename on one side silently breaks the timer (see H-01).

**Fix.** Expose the keys from one holder and use constants on both sides.

**Risks.** None.

---

### L-05. DNS cache is a map cleared wholesale at the size limit

**File:** `util/HttpUtil.kt:41-91`
**Severity:** Low | **Frequency:** Often | **Impact:** Internal (cache stops helping) | **Complexity:** Simple

**Description.** `dnsCache` is a `ConcurrentHashMap` capped at 256 entries; when full, the whole map is cleared
instead of evicting the oldest entry, so a burst drops every hot entry at once.

**Fix.** Use a bounded LRU (`LinkedHashMap` with `removeEldestEntry` under a lock, or Caffeine).

**Risks.** None.

---

### L-06. Stale analysis artifacts live in the repository root

**File:** `issues_analysis.md`; `ISSUES_ANALYSIS_FULL.md.bak`
**Severity:** Low | **Frequency:** Always | **Impact:** Internal (confusing sources of truth) | **Complexity:** Trivial

**Description.** `issues_analysis.md` is superseded by this document, and the previous draft is kept as a `.bak`.
Both can be mistaken for the current analysis.

**Fix.** Delete or move them to `docs/archive/`.

**Risks.** None.

---

### L-07. xUDP base key derives from `ANDROID_ID`

**File:** `util/Utils.kt:486-509`
**Severity:** Low | **Frequency:** Always | **Impact:** Privacy (stable device identifier) | **Complexity:** Simple

**Description.** `getDeviceIdForXUDPBaseKey()` builds the xudp key from `Settings.Secure.ANDROID_ID` plus the
package/signature. It is documented in the code, but embedding a stable device identifier in protocol state is a
privacy consideration worth an explicit decision.

**Fix.** Derive the key from a randomly generated value stored in Keystore-protected storage.

**Risks.** Changes the xudp key for existing installs; it is per-connection state, so the impact is limited.

---

### L-08. `Utils.parseInt()` silently swallows malformed numeric settings

**File:** `util/Utils.kt`
**Severity:** Low | **Frequency:** Sometimes (bad input) | **Impact:** Internal (no diagnostic) | **Complexity:** Trivial

**Description.** `parseInt(raw, default)` returns the default on any parse failure without logging, so a typo in a
numeric setting is invisible (it also feeds H-05).

**Fix.** Log once at `warn` when the fallback is used.

**Risks.** Log noise for intentionally empty settings; guard on `isNullOrBlank`.

---

## 5. Architecture Debt

### 5.1 Technical Debt

- **Three parallel config generators.** `buildCustomVlessTlsConfig()` (legacy), `buildUnifiedConfig()` (normal)
  and `buildV2rayCustomConfig()` (custom) each assemble DNS/routing/inbounds differently (M-01, M-05). The legacy
  path should be removed; the unified and custom paths could share a DNS assembler.
- **Aether subsystem is bolted on to the lifecycle.** `CoreServiceManager.launchCore()` now owns "start Xray after
  starting Aether", but the readiness/liveness model (C-06, H-18) does not fit the single-lock lifecycle and has
  no supervision. It should be a small state machine with its own coroutine scope and watchdog.
- **Two storage layers with two lock models.** MMKV cross-process lock plus JVM `synchronized`, applied
  inconsistently (M-12, H-09, M-16). Choose one and expose `read { }`.
- **Stringly-typed preferences** (`PREF_VPN_BYPASS_LAN` `"1"/"2"`, `PREF_OUTBOUND_DOMAIN_RESOLVE_METHOD`
  `"1"/"2"`, `PREF_QUIC_POLICY`) are parsed in several places (M-17). Introduce enums with `decodeXxx` helpers.
- **Timer/started-state has two owners** (H-01): UI and daemon write `v2m_start_*` with different encodings.
- **Multi-process ownership is implicit.** UI, `:RunSoLibV2RayDaemon`, `:bg` and RemoteWorkManager write the same
  stores (H-09, M-16) with no defined ownership; migration markers are racy.
- **HTTP inbound is derived by cloning the SOCKS inbound** (C-05): any SOCKS feature leaks into HTTP and vice
  versa. Model inbound construction explicitly.

### 5.2 Code Quality Issues

- God classes: `CoreConfigManager.kt` (1522 lines, 12 `//region` blocks), `MmkvManager.kt` (1078),
  `FilmsActivity.kt` (1228), `MainScreen.kt` (1003), `CoreOutboundBuilder.kt` (814), `MainViewModel.kt` (745)
  all exceed the 500-line guideline.
- Functions over ~80 lines without decomposition: `launchCore`, `stopCoreLoop`, `buildUnifiedConfig`,
  `populateTransportSettings`, `buildCustomVlessTlsConfig`, `doStartCoreLoop`, `configureVpnService`,
  `getUrlContentWithUserAgent`.
- `!!` on nullable Compose/UI state (H-13) still present in films/main screens.
- Repeated literals: the `"V2rayConfigManager"` log tag, magic level `"8"`, ports `"1819"/"1820"` at call sites
  instead of `AppConfig` constants.
- `Any`/`ArrayList<Any>` escapes type safety (M-04).
- TODO/FIXME/HACK: none found in the reviewed hotspots (the two matches were a test placeholder and a comment).

### 5.3 Refactoring Opportunities

1. **Extract a `StartStopCoordinator`** from `CoreVpnService` + `CoreServiceManager`: one state machine
   (IDLE / STARTING / RUNNING / RELOADING / STOPPING) with one lock discipline; resolves C-01/C-02/C-03/H-19/H-17.
2. **Extract a `DnsAssembler`** shared by the three config builders (resolves M-01/M-02/M-03/M-04).
3. **Split `CoreConfigManager`** into `InboundConfigurer`, `RoutingConfigurer`, `DnsConfigurer`,
   `OutboundConfigurer` over a typed `V2rayConfig`.
4. **Replace remarks-based lookup with a GUID index** (H-03).
5. **Build config-time state as immutable value objects in one pass**, eliminating H-09 (settings snapshot) and
   H-11 (in-place mutation).

---

## 6. Performance Bottlenecks

### 6.1 Memory Issues

- `dnsCache` grows to 256 entries and is then cleared whole (no LRU), so it rarely helps under load and drops
  everything at once (C-04 context).
- The Aether log relay buffers a single unbroken line before the 512-char trim (C-06): a core printing one huge
  line consumes unbounded heap.
- `decodeAllServerList()` plus per-profile `decodeServerConfig()` (AES-GCM + Gson) runs repeatedly during a build
  (H-03), in migrations (M-16) and in `getServerViaRemarks`.
- `groupPageFlows` / `groupDataCache` hold every group's `ServersCache` (profile copies) in memory for the
  ViewModel lifetime; large subscriptions duplicate all profiles.

### 6.2 CPU Issues

- Full config JSON construction (`JsonUtil.toJsonPretty`) and Gson parse on every start/reload, including the
  recursive capability-fallback start (up to 2 extra full builds when a knob is rejected).
- `buildServersCache()` re-decodes every visible profile whenever a group is shown; fine for small lists,
  quadratic across many groups (mitigated by `groupLoadMutexes` and caches).
- Handover reload holds `coreLock` during config build (C-03), serializing ahead of start/stop.
- `Regex` is compiled per profile during batch import (one per config in `parseConfig`).

### 6.3 Network Issues

- Resolver-pool starvation (C-04) turns one hanging DNS lookup into start timeouts.
- Subscriptions are downloaded with a fresh OkHttp connection pool each time (M-22), so no TLS keep-alive reuse.
- `getUrlContentWithUserAgent` follows up to 3 redirects with no socket reuse and a no-progress branch.

---

## 7. Security Concerns

### 7.1 Privacy Issues
- FCM service (fork-only) creates a Firebase token and push connectivity regardless of user interest (M-24).
- `allowBackup="true"` risks future non-excluded stores backing up secrets (M-25); the XML rules are the only guard.
- `ACCESS_LOCAL_NETWORK` declared with no defined meaning (M-25).
- `Utils.getDeviceIdForXUDPBaseKey()` derives a key from `ANDROID_ID`; it is stable per app signing/device but is a
  device identifier embedded in the xudp key (documented in the code).

### 7.2 Data Leakage
- HTTP inbound listens on `0.0.0.0` without auth under proxy sharing (C-05): LAN traffic can be tunneled.
- Private/LAN remote DNS is only warned about (M-03): a misconfigured resolver can receive cleartext DNS.
- `networkSecurityConfig` correctly trusts only system CAs in release; cleartext is permitted at the platform level
  (the app has an explicit insecure-subscription opt-in, `allowInsecureUrl`).
- Keystore decryption failure silently drops the secret entirely (C-10).

### 7.3 Permission Issues
- Exported `TaskerReceiver` without a permission (M-24): validate the Tasker bundle.
- Exported `UrlSchemeActivity` lets any app seed configs (M-24): add a confirmation dialog.
- The internal control channel is now `NOT_EXPORTED` on API 33+ and signature-permission-protected below (good);
  the deprecated exported helper is the only residual (L-01).

---

## 8. Recommendations

### 8.1 Immediate Actions (before any other phase)
1. Fix the start/teardown race and the 400 ms stop timeout (C-01, C-02): the most common "VPN stuck" causes.
2. Fix the Aether readiness/lock/supervision model (C-06, H-18) and the HTTP proxy on LAN exposure (C-05).
3. Fix the resolver-pool starvation (C-04) so a bad network cannot brick starts.

### 8.2 Short-term (phases 3-5)
4. Rearchitect reload to build the config outside the lock and add a stop watchdog (C-03, H-19).
5. Repair `NetworkMonitor` (C-08, H-15, H-16) so handovers and loss are correct and debounced.
6. Add the remarks -> GUID index and a settings snapshot (H-03, H-09), then performance-test large subscriptions.

### 8.3 Long-term (phase 6+)
7. Unify the three config generators and extract the DNS/routing assemblers (Section 5.3).
8. Revisit storage: one lock model, transactional writes, unreadable-data recovery (C-10, H-20, M-12, M-16).
9. Replace the UI force-unwraps and Compose MMKV helpers, and add the tests in Section 9.

---

## 9. Testing Gaps

### 9.1 Missing Unit Tests
- Start/stop/reload state machine with race injection: stop during start, stop during reload, stale lock.
- `stopCoreLoop()` timeout behavior; `stopAllService()` ordering.
- `CoreConfigManager` build: every `resolvedType`, routing-less custom JSON (H-14), HTTP inbound cloning (C-05),
  DNS hosts parsing (M-02), resolver settings (M-05, M-10).
- `NetworkMonitor` callbacks: non-upstream capability (C-08), onLost (H-15), backoff (H-16).
- `AetherCoreManager`: wrong-listener readiness (H-18), process death (C-06), multiple MASQUE (H-10).
- `SecretCipher`: keystore-missing fallback (C-10), legacy plaintext migration.
- `MmkvManager`: subscription delete with cross-group refs (H-06), orphan cleanup, atomic delay writes (H-07).

### 9.2 Missing Integration Tests
- Connectivity: Wi-Fi <-> cellular handover with a real-ish core; network loss and reconnect.
- Multi-process settings: UI + daemon writing the timer and ports concurrently (H-01, H-09).
- WorkManager subscription update: success/failure/retry and timer semantics (C-09, M-21).

### 9.3 Missing E2E Tests
- Connect/disconnect/restart via UI, tile, widget and boot (C-01/C-02/H-19).
- Fast connect -> disconnect -> connect on the same session (start/teardown race).
- Backup/restore round-trip with encrypted payloads (C-10, M-25).

---

## 10. Dependencies and External Risks

### 10.1 Library Risks
- The bundled core is a personal fork (`github.com/patterniha/xray-core`); `CORE_CAPABILITY_AUDIT.md` lists two
  unproven knobs (`queryStrategy`, `-udp443`) already mitigated by the retry gate, but every fork update needs a
  fresh audit.
- Aether ships as a native executable (+ Tor pluggable transport) relying on `packaging.jniLibs` preserving the
  executable bit. Any packaging change (ABI split, refactor) silently breaks Aether profiles: guarded by
  `AetherCoreManager.isAvailable` only.
- New native libs (`libaether.so`, `liblyrebird.so`, `libpsiphon-tunnel-core.so`) increase APK size and
  supply-chain surface.

### 10.2 API Risks
- `MMKV.MULTI_PROCESS_MODE` correctness depends on the app's lock usage (H-09, M-12, M-16), which MMKV cannot enforce.
- `ACCESS_LOCAL_NETWORK` and FGS `specialUse` are recent platform additions with policy risk on Play.
- `VpnService.Builder` constraints (MTU, routes, per-app limits) are undocumented at the platform (H-05).

### 10.3 Platform Risks
- Android 14+ FGS `specialUse` requires the declared subtype; a mismatch can cause
  `ForegroundServiceStartNotAllowedException`.
- `RECEIVER_NOT_EXPORTED`/`RECEIVER_EXPORTED` enforcement changed at API 33; the control channel relies on it (L-01).
- WorkManager multiprocess (`RemoteWorkManagerService` in `:bg`) plus the daemon means three processes can touch
  the same stores.

---

## 11. Needs further review (not counted as issues)

These were screened but not fully paged through in this pass; they are recorded so nothing is silently dropped.
Each is a candidate area, not a confirmed defect.

- `service/DialerNativeService.kt` (708 lines): grep shows ~24 `catch` blocks (8 swallowing) and several
  `@Volatile` fields. Needs a full read to decide which catches hide failures.
- `root/RootProxyManager.kt` (454) and `root/RootLanSharing.kt`: root-shell command construction (quoting/injection)
  was not reviewed line by line.
- `ui/films/FilmsActivity.kt` (1228, fork-only streaming feature): grep-screened only (H-13 captures the `!!`
  findings); network fetch and ExoPlayer lifecycle need a dedicated pass.
- `ui/main/MainScreen.kt` (1003) and `ui/settings/SettingsActivity.kt` (748): grep-screened for blocking calls and
  force-unwraps; recomposition behavior not analyzed.
- `ui/server/BaseServerActivity.kt` (490) and `ServerActivity.kt` (497): validation/migration paths not read.
- `service/CoreRootService.kt`, `TProxyService`, `RealPingWorkerService.kt`: only greped. The real-ping dispatcher
  *is* closed (`close()` at line 99-101), so no leak is claimed there.
- `receiver/WidgetProvider`, `WidgetClickReceiver`, `TaskerReceiver`, `BootReceiver`: export analysis is from the
  manifest only; receiver input validation was not read.
- `fmt/` codecs (10 files): only `CustomFmt`/`AetherFmt` surface was seen indirectly.
- The brief mentions a "Core 0 / Core 1" dual-core race: this tree has a **single** `CoreController`
  (`CoreServiceManager.coreController`), so there is no dual-core race to report. The real concurrency is
  start/stop/reload/handover, covered by C-01..C-03 and H-15..H-19.
- Whether every `ROUTED_IP_LIST` entry is complete for bypass-LAN (multicast, IPv6 link-local) - the list was only
  spot-checked; it is clearly "public IPv4 except private", but completeness against `VpnService` semantics
  deserves a dedicated test.

---

## Appendix A: Issue Statistics

### A.1 By severity / frequency / impact

| Severity | Count | | Frequency | Count | | Impact | Count |
|---|---|---|---|---|---|---|---|
| Critical | 10 | | Always | 18 | | User-facing | 29 |
| High | 20 | | Often | 14 | | Internal | 21 |
| Medium | 25 | | Sometimes | 14 | | Latent | 13 |
| Low | 8 | | Rare | 17 | | | |

(Frequency/impact are approximate tallies from the per-issue labels; the authoritative value is on each issue.)

### A.2 By file

| Primary file | Critical | High | Medium | Low | Total |
|---|---|---|---|---|---|
| `core/CoreConfigManager.kt` | 1 | 0 | 8 | 1 | 10 |
| `core/CoreServiceManager.kt` | 2 | 2 | 0 | 1 | 5 |
| `core/CoreOutboundBuilder.kt` | 0 | 2 | 2 | 0 | 4 |
| `core/AetherCoreManager.kt` | 1 | 1 | 0 | 0 | 2 |
| `core/AetherMasqueJson.kt` | 0 | 1 | 0 | 0 | 1 |
| `service/CoreVpnService.kt` | 2 | 0 | 0 | 0 | 2 |
| `service/NetworkMonitor.kt` | 1 | 2 | 0 | 0 | 3 |
| `handler/MmkvManager.kt` | 0 | 5 | 5 | 0 | 10 |
| `handler/SettingsManager.kt` | 0 | 4 | 2 | 0 | 6 |
| `handler/AngConfigManager.kt` | 0 | 1 | 0 | 0 | 1 |
| `handler/SubscriptionUpdater.kt` | 1 | 0 | 1 | 0 | 2 |
| `util/Utils.kt` | 0 | 0 | 3 | 3 | 6 |
| `util/HttpUtil.kt` | 1 | 0 | 2 | 1 | 4 |
| `util/SecretCipher.kt` | 1 | 0 | 0 | 0 | 1 |
| `ui/main/MainViewModel.kt` | 0 | 1 | 0 | 1 | 2 |
| `ui/main/MainScreen.kt` + `ui/films/FilmsActivity.kt` (H-13) | 0 | 1 | 0 | 0 | 1 |
| `AndroidManifest.xml` | 0 | 0 | 2 | 0 | 2 |
| Cross-cutting (docs/dead code) | 0 | 0 | 0 | 1 | 1 |

Shared issues (H-13 covers two files, H-01 two files, C-10 two files) are counted once under the first file.

### A.3 Heatmap by module

```
module            critical high medium low
core/main            ####     #### ######
core/aether          ##       ##
service              ####     ##
handler              #        ##### ######  #
ui                   #        ##          ##
util                 ##            ####    #
manifest                              ##
cross-cutting                            ###
```

Highest-risk modules: **service/CoreVpnService + CoreServiceManager** (lifecycle races) and **handler/MmkvManager**
(storage consistency), followed by **core/CoreConfigManager** (breadth of medium issues).

---

## Appendix B: Code Metrics

### B.1 Size by file (lines as read in this pass)

| File | Lines | Note |
|---|---|---|
| `core/CoreConfigManager.kt` | 1522 | three config generators, 12 `//region` blocks |
| `ui/films/FilmsActivity.kt` | 1228 | fork-only streaming UI |
| `ui/main/MainScreen.kt` | 1003 | Compose, 8 `LaunchedEffect`s |
| `handler/MmkvManager.kt` | 1078 | 7 MMKV stores, 2 lock models |
| `core/CoreOutboundBuilder.kt` | 898 | 9 protocol builders + transport/TLS |
| `ui/main/MainViewModel.kt` | 745 | group caches, 12 jobs |
| `ui/settings/SettingsActivity.kt` | 748 | Compose settings |
| `service/DialerNativeService.kt` | 708 | fork dialer |
| `handler/SettingsManager.kt` | 696 | defaults, migrations, ports |
| `handler/AngConfigManager.kt` | 650 | import/share/subscription |
| `core/CoreServiceManager.kt` | 624 | lifecycle + native bridge |
| `handler/SubscriptionUpdater.kt` | 187 | WorkManager |
| `service/CoreVpnService.kt` | 382 | VpnService + TUN |
| `core/AetherMasqueJson.kt` | 347 | MASQUE JSON rewrite |
| `core/AetherCoreManager.kt` | 213 | child process lifecycle |
| `service/NetworkMonitor.kt` | 151 | connectivity callbacks |
| `util/HttpUtil.kt` | 347 | DNS + OkHttp |
| `util/Utils.kt` | 551 | validation, parsing |
| `util/SecretCipher.kt` | 130 | Keystore AES-GCM |

Sizes are from `read_files`; `Measure-Object -Line` reports smaller numbers because it skips blank lines.

### B.2 Cyclomatic complexity hotspots (qualitative, from branch density)

1. `CoreConfigManager.buildUnifiedConfig` / `buildOutbounds` / `handlePolicyGroupResolvedOutbound`
2. `CoreOutboundBuilder.populateTransportSettings` (nested `when` over 8 transports)
3. `CoreServiceManager.launchCore` / `stopCoreLoop` / `reloadCore`
4. `CoreConfigManager.buildCustomVlessTlsConfig`
5. `CoreVpnService.configureNetworkSettings` / `configurePerAppProxy`
6. `AetherMasqueJson.convert` + helpers
7. `AngConfigManager.parseCustomConfigServer`

### B.3 Coupling

- `CoreServiceManager` imports 9 app packages (`core`, `service`, `handler`, `helper`, `dto`, `contracts`,
  `enums`, `extension`, `util`) plus two native bindings: it is the central hub.
- `CoreConfigManager` depends on `MmkvManager`, `SettingsManager`, `HttpUtil`, `JsonUtil`, `PackageUidResolver`,
  `CoreOutboundBuilder`, `CoreConfigContextBuilder`: 7 collaborators.
- `MmkvManager` is a second hub (every handler and UI touches it), which is why its lock contract matters globally.
- No circular *package* dependency was observed in the reviewed files; the cycle risk is at the object level
  (`SettingsManager` -> `SubscriptionUpdater` -> `MmkvManager` -> `SettingsManager` through defaults).

### B.4 Cohesion

- `CoreConfigManager` mixes four responsibilities (inbound, routing, DNS, outbound assembly) in one object: low
  cohesion, high fan-in.
- `CoreVpnService` mixes VPN configuration, bootstrap orchestration and teardown locking.
- `MmkvManager` mixes seven unrelated storage domains plus Compose helpers.
- Good examples: `AetherCore`, `AetherDependency`, `SecretCipher`, `RulesetItem`-level DTOs.

---

## Appendix C: References

- Android `VpnService` / `Builder`: https://developer.android.com/reference/android/net/VpnService.Builder
- Dynamic receiver flags (`RECEIVER_EXPORTED` / `NOT_EXPORTED`):
  https://developer.android.com/develop/background-work/services/alarms/schedule#receiver-flags
  and https://developer.android.com/about/versions/13/behavior-changes-13
- Foreground service types (`specialUse`): https://developer.android.com/develop/background-work/services/fgs/service-types
- WorkManager periodic work: https://developer.android.com/reference/androidx/work/PeriodicWorkRequest
- MMKV (multi-process mode): https://github.com/Tencent/MMKV/wiki
- kotlinx.coroutines `Mutex` (no owner check): https://kotlinlang.org/api/kotlinx.coroutines/kotlinx-coroutines-core/kotlinx.coroutines.sync/-mutex/
- Android Keystore key invalidation:
  https://developer.android.com/privacy-and-security/keystore
- OWASP MASVS network/storage guidance: https://mas.owasp.org/MASVS/
- Project-internal: `CLINE_ARCHITECTURE.md`, `CORE_CAPABILITY_AUDIT.md`, `VLESS_DNS_ANALYSIS.md`,
  `VLESS_DNS_FIX_REPORT.md`, `issues_analysis.md` (superseded), `ISSUES_ANALYSIS_FULL.md.bak` (previous draft).

---

## Appendix D: Verification log

This pass was read-only. The following checks were run against the working tree to make sure the report is
internally consistent and that no finding rests on a stale assumption.

| Check | Command | Result |
|---|---|---|
| Issue headings | `Select-String '^### [CHML]-\d+'` | 63 (C:10, H:20, M:25, L:8) |
| Duplicate IDs | `Group-Object` on the ID prefix | none |
| Format sections | `Select-String '^## '` | Method, Executive Summary, 1-11, Appendices A-D |
| Stale draft marker | search for the draft placeholder | none left |
| TODO/FIXME/HACK | whole-tree scan | 2 matches, both benign (test placeholder, comment) |
| `receiverFlags(` callers | whole-tree grep | only the deprecated definition (L-01) |
| `RealPingWorkerService` dispatcher | grep `Executors` / `close()` | closed at line 99-101, no leak claimed |
| Dual core ("Core 0/Core 1") | grep `CoreController` | single instance; no such race exists (Section 11) |
| Aether native binary mode | grep `chmod` / `packaging.jniLibs` | executable bit preserved by packaging (Section 10.1) |
| Backups | `backup_rules.xml`, `data_extraction_rules.xml` | exclude `files/mmkv` and `files/assets` (M-25) |
| Network security | `network_security_config.xml` | cleartext blocked at platform level, system CAs only in release |

Two claims were corrected during verification and are worth recording so they are not re-introduced:

1. **Real-ping worker leak:** an early suspicion that `RealPingWorkerService` never shuts its dispatcher was
   wrong; it is closed explicitly. It is not reported as an issue.
2. **Dual-core race:** the brief mentions a race between "Core 0" and "Core 1", but this tree has a single
   `CoreController`. The real concurrency is start/stop/reload/handover, reported as C-01..C-03 and H-15..H-19.

The line references in each issue are from the files as read in this pass; a later refactor shifts them, so the
issue ID (C-01, H-03, ...) is the stable handle.

---

*End of report. 63 issues: 10 Critical, 20 High, 25 Medium, 8 Low. Estimated effort: ~36 h for all Critical,
~82 h for Critical + High.*

