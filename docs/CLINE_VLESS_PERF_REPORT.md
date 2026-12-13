# CLINE VLESS PERF report — adaptive, per-network

Branch: `fix/phase3-medium` (the phase was requested on `perf/vless-iran-adaptive`; commits landed on the current
branch, see §1) · Base: `bec87e0` · Date: 2026-12-12

**Scope delivered:** P0 (prerequisites + guard tests + the missing phase-3 tests), P1 (global CF invariants), and the
**core** of P2 (identity, state machine, store, presets, safety tests). P3/P4/P5 are specified but **not wired**: they
need a device to validate, and the rule for this phase is "code + JVM tests yes, field tuning device-pending".

## 1. Commit map

| Commit | IDs | What |
|---|---|---|
| `534504a` | PERF-01/02/03 | version-keyed capability verdicts (ME-17) · fragment/UDP-noise permanent kill switch + finalmask sanitizer · CF transport invariants + intentional `alpn` golden update |
| `39a25e5` | PERF-04 | per-network engine: `NetworkIdentity`, `TuningPolicy`, `NetworkTuningStore`, preset pref, backup exclusion, 4 test classes |
| `8b7eff4` | PERF-05 | P0.1.2 test debt: `ZipAtomicityTest`, `HttpClientReuseTest`, `SettingsFlagTest`, `SubscriptionFallbackTest` + `SubscriptionFetchPolicy` |

Gate after PERF-01…05: **273 tests per flavour, 1 failure = `AppPickerViewModelTest` (LO-14)**; both flavours
assemble. Snapshot goldens: exactly 9 added lines (`alpn`) across 3 files — the intentional P1 diff, nothing else.

## 2. PERF-01 — ME-17, capability verdicts keyed by core version

* **Hypothesis:** the bundled core is a custom `.so`; a verdict learned against build N must not authorise the key on
  build N+1. Without this, every adaptive cap is unsafe.
* **Diff:** `CapabilityKeyCodec` (pure) defines `core-cap@<version>@<capability>`; `CoreConfigCapabilities` reads and
  writes only the current version's key, treats any other (and every legacy `core-cap-<name>`) as *never tried*, and
  exposes `isSupportedStrictly()` for the engine (`null`/`false` both mean "do not emit"). The version comes from
  MMKV (`pref_core_version`, cached by the daemon) — deliberately **not** from `CoreNativeManager`, so the UI process
  never loads the library.
* **Risk:** a core upgrade re-probes once; the first config after an upgrade may carry the optimistic value and be
  rebuilt if refused (existing retry path). Accepted.
* **Test:** `CapabilityVersionTest` (7) — key shape, cross-version invalidation, legacy keys ignored, a `@` inside a
  version cannot break parsing.

## 3. PERF-02 — fragment / finalmask / UDP noise permanently off

* **Hypothesis:** on Iranian mobile links a `fragment` mask gets the ClientHello dropped or reordered, and a `noise`
  mask corrupts QUIC and Telegram voice. They must not be reachable even with a stale pref.
* **Diff:** `core/FinalMaskSanitizer` (pure) drops masks whose type is `fragment`/`noise` from the `tcp`/`udp` scopes
  and returns `null` when nothing survives (so `{}` is never emitted); protocol-required masks (`mkcp-legacy`,
  `salamander`, `quicParams`) are preserved. `CoreOutboundBuilder.updateOutboundFragment` became a kill switch: it
  logs when the prefs are still on and sanitises whatever it finds. Both profile-`finalMask` JSON paths are sanitised
  before emission.
* **Risk:** a user who deliberately relied on fragment for a non-CF server loses it. That is the phase's explicit
  rule; the log line explains why.
* **Test:** `NoFragmentUdpNoiseTest` (6) — worst-case prefs on, profile JSON with banned masks, protocol masks
  survive, helpers, invalid JSON rejected.

## 4. PERF-03 — global CF transport invariants

* **Hypothesis:** the CDN edge has exactly one working value for ALPN/TLS/flow/early-data, so these are invariants,
  not knobs — and getting them wrong costs a handshake per request.
* **Diff:** `core/TransportInvariantPolicy` (pure) normalises ALPN per transport (WS/httpupgrade → `http/1.1`,
  gRPC/H2/xhttp → `h2`; an incompatible profile value is replaced, not kept first), `reality → tls` on CF transports,
  `allowInsecure → false` on CF, vision flow dropped, `tcpFastOpen → false` globally, `blockUdp443 = true` on CF.
  Wired into `populateTlsSettings` and the sockopt block. `maxEarlyData` stays structurally impossible (a `val` that
  is never assigned).
* **Risk:** a profile whose server offers only `h2` on a WS path now fails the handshake fast instead of negotiating
  something unusable; the fix is to set ALPN on the profile (a compatible profile value wins).
* **Golden diff (intentional):** `vless-tls-ws.json`/`vmess-ws.json` gain `"alpn": ["http/1.1"]`;
  `vless-tls-xhttp.json` gains `"alpn": ["h2"]`. Nine lines total.
* **Test:** `CfProfileCompatTest` (11).

## 5. PERF-04 — the adaptive engine (P2 core)

* **Hypothesis:** a single global "best" MTU/keepalive is wrong somewhere; a per-network record + one-parameter
  exploration + automatic rollback reaches the local optimum without breaking other regions.
* **Diff:**
  * `NetworkIdentity` (pure): `n_<12 hex> = SHA-256(mccMnc|transport|wifiHint)`; no raw identifier is stored or
    logged; `net_tune_` storage prefix; `redact()` for logs.
  * `TuningPolicy` (pure): `Baseline` (the floor in `CLINE_VLESS_PERF_BASELINE.md`), `Param` (only the ten allowed
    knobs), `Record`, states CONSERVATIVE→PROBING→TUNED/DEGRADED, one probe per parameter, settled parameters are
    never re-probed, dwell/cooldown/hourly budget, demote-and-hold 6 h, watchdog degrade, presets
    (`iran-mobile-auto` default, `conservative`, `aggressive`, `manual`).
  * `NetworkTuningStore` + `TuningRecordCodec`: MMKV persistence under `net_tune_*`, tolerant decode, strict
    capability verdict, `recordSuccess/recordFailure/recordWatchdog`.
  * `SettingsManager.getTuningPreset/getTuningMode/isAdaptiveTuningEnabled`; `AppConfig.PREF_TUNING_PRESET` added to
    the runtime-keys list (a preset change applies on the next start); the backup allow-list carries the preset but
    never the records.
* **Capability verdict:** `MUX_LIGHT/MUX_BULK` require a proven `mux-xudp`, `CONGESTION` a proven `congestion-bbr`;
  the rest are plain sockopt values. `AETHER_MODE` is additionally availability-gated (P5, pending).
* **Pitfall found by the tests:** the first `nextProbe` version ping-ponged between a parameter's two candidates
  forever (3 applications each in a 40-probe loop). Fixed by the settled-parameter rule; the failing test stays as
  the regression guard.
* **Tests:** `NetworkIdentityTest` (7), `TuningPolicyTest` (14), `AdaptiveSafetyTest` (7), `TuningStoreTest` (6).
* **Not wired yet:** probe *execution* (applying a value through the HI-02 prepare→swap path and measuring
  stall/TTFB/loss) needs the service metrics collector and a device. The API and the state machine are ready.

## 6. PERF-05 — P0.1.2 debt and the subscription policy

* `ZipAtomicityTest` (4): success leaves no `.tmp`, an empty folder produces nothing, an unwritable target fails
  cleanly, blank arguments are rejected.
* `HttpClientReuseTest` (4): same tuple → same client, different tuple → different client, cache bounded at 8, the
  redirect policy is per client. `HttpUtil.clientFor`/`cachedClientCount` became `internal` for this.
* `SettingsFlagTest` (5): restart/tab flags are consumed exactly once, a runtime key requests a restart, an unrelated
  key does not, and the flags are never exported.
* `SubscriptionFallbackTest` (5) + `core/SubscriptionFetchPolicy` (default deny, tunnel-aware) wired into
  `AngConfigManager`'s direct-fetch fallback; the opt-in pref joined the backup allow-list.

## 7. P0 status (honest)

| P0 item | Status |
|---|---|
| 1. ME-17 version-keyed verdicts | **done** (PERF-01) |
| 2. four missing tests | **done** (PERF-05) |
| 3. ME-03 `isValidSubUrl` IPv6 LAN assertion | **not done** — the helper needs `android.util.URLUtil`; no JVM seam |
| 4. ME-05 golden check | **verified**: no `fakedns` key appears in any golden, so the pool change cannot drift them |
| 5. ME-08 port rejection in the dialog | **not done** (build-time warning only) |
| 6. ME-18 runtime banner | **not started** (save-time rejection only) |
| 7. ME-15 daemon liveness / FAILED state | **not started** (device-dependent) |
| 8. ME-02 import dedupe | **not started** |
| 9. ME-06 MMKV recovery | **not started** |
| 10. ME-01 work-profile UID | **not started** |
| 11. LO-14 test infra | **not started** (still the one allowed failure) |
| 12. review prior PERF commits | **verified**: `git log --grep=PERF` was empty before this phase — no stale tune existed |

## 8. P3/P4/P5 — designed, not wired

* **P3 (routing/DNS):** `TransportInvariantPolicy.blockUdp443` provides the fixed CF QUIC-block decision; the rule is
  not yet emitted, because changing routing goldens without a device to confirm Telegram UDP behaviour is exactly
  what this phase forbids. Per-network DNS-pin invalidation on handover is specified
  (`CLINE_VLESS_PERF_BASELINE.md` §3–4) but not coded.
* **P4 (transport ranking):** ranking only among the user's *existing* profiles/nodes; needs the observatory history
  keyed per network (the store provides the key space).
* **P5 (Aether offload + diagnostic):** `AETHER_MODE` exists as a gated parameter; availability probing, media
  routing and the diagnostic screen are pending.

## 10. Phase PERF-3b (C0) — what landed

Commits (branch `master`, base `784f057`):

| Commit | ID | What |
|---|---|---|
| `100496d` | SEC-01 | `app/src/main/assets/mycert.key` + `mycert.crt` deleted |
| `cf75bb0` | LO-14 | byte-buddy experimental + self-attach on the unit-test JVM |
| `0b7e855` | C0.6 | CF invariants scoped to TLS-secured CDN transports; finalmask sanitised on **every** config path |
| `a42a7ca` | PERF-06 | QUIC/UDP-443 block **emitted** for CF profiles (the two `.so` deletions were staged into this commit) |
| `d813c6a` | PERF-11 | psiphon + lyrebird payload dropped; Tor modes degrade loudly |

### SEC-01 — verdict: unused, removed

* **Evidence:** `git grep -ni mycert -- app/src/main/java app/src/main/res app/build.gradle.kts` → **no reference at
  all**; the pair entered the tree once (`4f64d05 update settings`) and nothing ever loaded it. `mycert.key` was a
  249-byte key (demo-sized) and `mycert.crt` a 631-byte self-signed certificate.
* **Action:** both removed (`git rm`). Nothing in the build or runtime referenced them, so no rotation is required for
  *this* repository; if the same pair was ever copied to a real server, rotate it there.
* **History:** the blobs still exist in history. Scrubbing needs `git filter-repo` + a force-push — a destructive
  operation on a shared remote that was **not** executed here (owner action, §10.1).
* **Gate:** public APK distribution is no longer blocked by a private key inside the artifact.

### SEC-02 — repository hygiene: findings

* Secret shapes searched across **all** history (`BEGIN PRIVATE KEY`, `BEGIN RSA PRIVATE KEY`, `storePassword`,
  `keyPassword`) → **only** `mycert.key` matched, which is the SEC-01 item.
* Tracked keystore/p12/pfx files: **none**. `local.properties` / `google-services.json`: **not tracked**.
* `key-base64.txt` (phase 1 note) is a **public** certificate, not a private key.
* **Owner actions for the remote:** enable GitHub *Secret scanning + Push protection* and prefer a private repo.

### LO-14 — test infrastructure fixed, baseline is now 0 failures

`mockito-inline` 5.2 ships byte-buddy 1.14, which refuses class files newer than it knows; the tests run on the JDK
bundled with current Android Studio, so `AppPickerViewModelTest` failed with "unsupported class file version".
`testOptions.unitTests.all { }` now sets `net.bytebuddy.experimental=true` and `-Djdk.attach.allowAttachSelf=true`.
`ShadowsocksFmtTest` still needs `mockStatic`, so the mock maker was **not** switched to subclass.
**Result:** the test passes; the allowed-failure baseline goes from 1 → **0**.

### C0.6 — CF invariants scoped (a real regression avoided)

PERF-03 treated **any** CF-carriable transport as CF and rewrote `security` `reality → tls`. For `xhttp + REALITY` —
a shape Iranian providers actually sell — that breaks the node at the TLS layer. Now:

* `isCloudflareProfile(transport, security)` = carrier ∈ {ws, grpc, httpupgrade, h2, http} **and** `security == tls`;
  `xhttp` is deliberately excluded (it is the transport commonly paired with REALITY).
* `security` is **never** rewritten; the flow is dropped only for a CF profile; `allowInsecure` and the QUIC block are
  CF-only; TFO stays off everywhere (global hard ban).
* `RegressionRealityVisionTest` pins REALITY+Vision/TCP and REALITY+xhttp (security, flow, ALPN, reality-vs-tls bean).
* `FinalMaskSanitizer.sanitizeConfigJson` runs over the **final** config JSON at all four emission sites (unified,
  legacy-vless ×2, custom-json), so a hand-written `customConfig` cannot smuggle `fragment`/`noise` in;
  `CustomPathSanitizerTest` covers that path.

### PERF-06 — QUIC block is emitted, with the right order

`QuicRoutingPolicy` (pure) decides `BLOCK | DIRECT | PROXY`: unset preference + CF profile → **BLOCK**; an explicit
user choice is honoured (with a log warning); a self-hosted profile → PROXY (no rule). `configureRouting` now appends
Telegram IP rules → user rulesets → **QUIC/IPv6 tail** → catch-all (elsewhere), so a user/media carve-out for udp/443
still wins and the block still precedes the catch-all. The `dns` pre-rule at index 0 is untouched.
Tests: `QuicBlockRoutingTest` (7).

### PERF-11 — native payload

| Item | Evidence | Decision |
|---|---|---|
| `libpsiphon-tunnel-core.so` (19.96 MB arm64 / 20.30 MB v7a) | only an unused `AETHER_PSIPHON_BIN` constant; no code path starts it | **removed** |
| `liblyrebird.so` (14.79 MB / 14.77 MB) | used only when `aetherTor != off`; no UI exposes Tor; settable only via an `aether://` link | **removed**, Tor modes report "not supported in this build" |

* **Backward compatibility:** `AetherTor` still parses every stored value; `AetherCore.of` returns an explicit
  `problem` ("… not supported in this build … set tor=off to use WARP") instead of crashing or silently dropping the
  Tor chain; `AetherFmt.parse` **rejects** a link carrying `tor=` (no silent downgrade).
  `AetherUnsupportedTransportTest` covers parsing, the message, and that the two `.so` are gone while
  `libgojni/libaether/libmmkv` remain.
* **Payload removed:** 34.75 MB per ABI (arm64) / 35.07 MB (v7a) — ~69.8 MB across the two ABIs.
* **APK size:** the on-disk **debug** APK read 96.74 MB both before and after in this environment, so the APK-level
  delta is **inconclusive here** (incremental packaging; the debug artifact is dominated by `libgojni` + `libaether` +
  dex/assets, `useLegacyPackaging = true`). The verified number is the removed payload; a release-build (per-ABI,
  minified) measurement is recorded as pending instead of claimed.
* **Not touched:** `libgojni`, `libaether`, `libmmkv`, `libhev-socks5-tunnel`, `libhevsockstun`,
  `libimage_processing_util_jni`, `libsurface_util_jni`, `androidx.graphics.path`, and the geo assets.

### Still pending in PERF-3b (honest status)

| Item | Status |
|---|---|
| C0.5 debt: ME-03 (JVM URL classifier), ME-08 (dialog port rejection), ME-18 (runtime banner), ME-15 (daemon FAILED UI), ME-02 (import dedupe), ME-06 (MMKV recovery), ME-01 (work-profile UID) | **not done** |
| C2 PERF-07 (IG/TG routing + per-network DNS pin) | **not started** |
| C3 (engine wired to the data plane: collector/apply/scheduler/watchdog) | **not started** — the metrics path needs a device |
| C4 PERF-08 (transport ranking) | **not started** (depends on ME-02) |
| C5 PERF-09 (Aether offload + diagnostic UI) | **not started** |
| C6 10a synthetic JVM matrix | **not started** (the policy tests cover the mechanism; the matrix itself is not written) |
| Device/lab validation (10b), probe rows C-01…C-08 | **not run** — no `adb` on this machine |


Per commit: `git revert 534504a` (back to pref-controlled fragment, unversioned verdicts, no ALPN injection),
`git revert 39a25e5` (engine + store disappear; `pref_tuning_preset` is ignored by older builds),
`git revert 8b7eff4` (tests + policy only). No migration needed: the only persisted additions are
`pref_tuning_preset` and `net_tune_*` records.


## 11. Phase PERF-3c � pure engine/gate layer + 10a matrix (local commits only)

Gate: **347 tests per flavour, 0 failures** (was 298). Remote untouched (`origin/master` still `62c32a1`; local ahead by 3).

| Commit | IDs | What |
|---|---|---|
| `096d972` | docs | engineering memory restored under `docs/` (12 files) |
| `8da2746` | ME-15/02/06/03 | `DaemonLivenessPolicy`, `ImportDedupe`, `MmkvRecoveryPolicy`, `SubscriptionUrlClassifier` + 4 test classes |
| `135f411` | C3/PERF-07/10a | `TuningApplyGate`, `ProbeScheduler`, `AdaptiveWatchdog`, `DnsPinScope`, `NativePayloadTest`, `AdaptiveMatrixTest` |

### What the new layer enforces

* **ME-15** � a missed probe is not death: `NONE` stays `TRANSITIONAL` until `PROBE_TIMEOUT_MS`, a reloading core is never reported dead, the re-probe backoff is bounded (1 s to 30 s), and probing stops only when the screen is hidden and the last state is healthy.
* **ME-02** � imports match on a normalised content fingerprint (protocol/endpoint/transport/security/SNI/path plus a digest of the credential, never the credential), so a re-import updates the existing profile and keeps its legacy random GUID; new profiles get a deterministic `v2m-<24 hex>` id so per-network history survives.
* **ME-06** � per-store recovery: profiles/subscriptions are discarded and surfaced (never written back), assets are rebuilt, settings recover, and the learned tuning cache is dropped with a reset to the conservative floor; `neverWriteTruncatedView` is a property of the action type and is asserted for every store x failure pair.
* **ME-03** � `SubscriptionUrlClassifier` parses `scheme://[userinfo@]host[:port]` itself, so `http://[fd00::1]/sub` is valid while junk stays invalid; `isPrivateHost` flags only IP literals.
* **C3 apply path** � `TuningApplyGate` refuses a value unless capability is proven, the request is not stale (generation), the user is not stopping, no handover is in flight, and 30 s passed since the last tuning reload; applying advances the generation so in-flight requests go stale.
* **C3 scheduler** � `ProbeScheduler` blocks exploration on low battery, doze, screen-off, stop and handover, and every refusal is explainable for the diagnostic screen.
* **C3 watchdog** � `AdaptiveWatchdog` demotes on start failures, a stall, a success-rate drop, a TTFB spike or a CF error spike; a healthy window only confirms, it never raises confidence.
* **PERF-07 (pin half)** � `DnsPinScope` keys pins per network (`dns_pin_<net>_<hosthash>`), expires them after 24 h and invalidates all of them on a handover.
* **10a** � `AdaptiveMatrixTest` runs the full 216-cell grid (loss x RTT x link-MTU x UDP x DNS x handover) through scheduler/policy and asserts bounded convergence, no oscillation, no retry inside the demote hold, budget compliance, no banned knob and a flat CF-error proxy.

### Still pending

* **C0.5 UI wiring:** ME-08 (port dialog), ME-18 (runtime banner); ME-15/02/06/03 have their policies and tests, but the Activities/repositories still call the old paths.
* **C2 wiring** (Instagram/Telegram rules, fakeDNS per network), **C3 service wiring** (collector feeding the watchdog, apply through HI-02 prepare->swap), **C4**, **C5** (Aether offload, diagnostic UI, preset screen).
* **10b** device matrix and the C-01..C-08 probes: no device, and `adb` is not on PATH.

### Remote safety

Every command in this phase was local: `status/add/commit/log/show/ls-tree/rev-parse/rev-list` plus build commands. `origin/master` was `62c32a1` at the start and is `62c32a1` now; nothing was pushed, fetched, pulled or rebased onto the remote. Upload is the owner step.

## 12. Phase PERF-3d � Aether policy + ME-03 wiring (local commits only)

Gate: **360 tests per flavour, 0 failures** (was 347). `origin/master` still `62c32a1`; local ahead by 7.

| Commit | IDs | What |
|---|---|---|
| `80b88d4` | W1/ME-03 | `Utils.isValidSubUrl` now delegates to `SubscriptionUrlClassifier.isAcceptableSubscriptionUrl` (https anywhere, http only loopback/LAN, IPv6 ULA accepted) |
| `c15c8c4` | W3 | user-triggered Aether policy: `aetherMode` removed from the tuning space, DNS routed off the Aether listener, all UDP blocked while Aether is active, three guard tests |

### Aether policy (replaces the withdrawn "offload/abort" addendum)

* **User-triggered only.** Only an `AETHER` profile (or the user's own masque custom JSON) produces the loopback SOCKS
  outbound; `AetherUserTriggeredTest` asserts a VLESS outbound is still `vless` and its JSON never mentions the
  listener port or a socks protocol.
* **No automatic anything.** `TuningPolicy.Param` no longer has `AETHER_MODE` (the comment says why), no candidate value
  is `h2`/`h3`, and `AetherRoutingPolicy.allowsAutomaticAetherTarget()` is hard `false`; `NoAutoOffloadTest` fails if
  anyone re-adds a knob, a candidate or a long-probe path that yields one.
* **DNS never enters the listener.** In `configureDns`, when any resolved outbound is Aether the dns-module rule and the
  port-53 rule target `direct` instead of `proxy`, and the proxy balancer is skipped. *Documented temporary limitation:*
  there is no DNS-over-Aether design yet; the alternative (queries dropped by the SOCKS listener) is worse.
* **UDP never enters the listener.** The routing tail adds `{network: udp, outboundTag: blocked}` while Aether is
  active (QUIC, DNS-over-UDP and voice included) and returns early, so the CF-only QUIC rule is not double-added.
* **CR-06 reaping untouched** (it is cleanup, not traffic). Aether classes and binaries stay for the next phase.

### Wired vs still pending

* **Wired this phase:** ME-03 (classifier), plus the Aether routing/DNS/UDP guards.
* **Policy written, call-site pending:** ME-15 (liveness), ME-02 (import dedupe), ME-06 (MMKV recovery), ME-08
  (port dialog), ME-18 (banner), ME-01 (UID), `DnsPinScope`, `TuningApplyGate`/`ProbeScheduler`/`AdaptiveWatchdog`
  (the service collector), ranking (C4), diagnostic/preset UI (C5/W6).
* **Deferred by policy:** Aether offload (PERF-09) stays deferred � recorded in the audit.
* **Device-pending:** every probe row, the leak/IG/TG checks and the 10b shaped matrix (no device, no `adb`).

### Remote safety

Only local git (`status/add/commit/log/show/ls-tree/rev-parse/rev-list`) and builds were run. `origin/master` was
`62c32a1` at the start of the phase and is `62c32a1` now; nothing was pushed, fetched, pulled, rebased or merged.

## 13. Phase PERF-3e � ME-06 / ME-01 wiring (local commits only)

Gate: **370 tests per flavour, 0 failures** (was 360). `origin/master` still `62c32a1`; local ahead by 10.

| Commit | IDs | What |
|---|---|---|
| `0917af5` | ME-06 | MMKV CRC/length callbacks now ask `MmkvRecoveryPolicy` through `MmkvRecoveryDecider` |
| `29205d0` | ME-01 | per-user uid resolution + unresolved tracking + the two-state CF/Aether routing assertion |

### E0 - the two contradictions, resolved

* **ME-06:** the handler already existed (`MmkvManager.recoveryHandler`, `onMMKVCRCCheckFail` / `onMMKVFileLengthError`) but returned `OnErrorRecover` **unconditionally** - the exact failure the policy describes: a corrupt profile store handed back a truncated view that the next save persisted. It now routes through `MmkvRecoveryDecider` -> `MmkvRecoveryPolicy`: PROFILE/SUB -> `OnErrorDiscard` + a one-shot `RecoveryNotifier` message, ASSET/SETTINGS -> `OnErrorRecover`, tuning -> reset to conservative (log). `mustDiscard = discard && !recover` because MMKV accepts a single strategy.
* **ME-01:** `PackageUidResolver` existed but called `getPackageUid` (owner user only), so a work-profile package was silently dropped from the per-app list. It now resolves the current user (`uid / 100_000`), prefers `getPackageUidAsUser` (looked up reflectively because the method is not part of every compileSdk surface, with the legacy call as fallback), records unresolved names in `unresolved()` for the editor, and logs the user id.
* Both contradictions are recorded in the audit's Appendix D.

### Still pending (unchanged honesty)

* **ME-15** (Repository liveness) and **ME-02** (import dedupe call-site) were **not** wired in this phase: their
  policies and tests are green, but the call-site change needs the repository/import flows and I stopped short of a
  half-wired change. They are the first items of PERF-3f alongside the engine collector, ranking and the diagnostic UI.
* **ME-08** (port dialog), **ME-18** (banner), **DnsPinScope** wiring and the Instagram/Telegram rules: still pending.
* Device-pending: force-stop <= 5 s liveness check, the empty-store recovery on an emulator, work-profile resolution,
  leak/IG/TG and the 10b matrix.

### Remote safety

Local git only (`status/add/commit/log/show/rev-parse/rev-list`) plus builds. `origin/master` was `62c32a1` at the
start of the phase and is `62c32a1` now.

## 14. Phase PERF-3f — ME-15 / ME-02 / ME-08 / ME-18 wiring (local commits only)

Gate: **393 tests per flavour, 0 failures** (was 370; +23 wiring tests). Both flavours assemble. `origin/master`
still `62c32a1`; local master ahead by 15 commits (this docs commit included). No policy logic was changed — only
the call-sites now invoke the already-green policies.

| Commit | IDs | What |
|---|---|---|
| `54a79ed` | ME-02 | `AngConfigManager.commitProfiles` assigns keys via `ImportDedupePlanner` (update-in-place) |
| `9043308` | ME-08 | SOCKS-port dialog validator via `PortInput` + `SettingsValidation.portsConflict` |
| `ea1c67e` | ME-15 + ME-18 | daemon liveness probe loop + lifecycle-aware register reply; DNS-hijack-skip runtime banner |

### ME-15 — liveness (call-site: MainRepository/MainViewModel)

* **Call-site:** the service register reply (`CoreServiceManager.ReceiveMessageHandler`) now carries the
  `CoreLifecycleState` name; `MainRepository` maps STARTING/RELOADING/STOPPING to `StateTransitional` and emits
  `StateRunning`/`StateNotRunning` otherwise. `MainViewModel` owns a `DaemonLivenessMonitor` and a probe loop started
  from `MainActivity.onResume` (`MSG_REGISTER_CLIENT`), bounded by `DaemonLivenessPolicy.PROBE_TIMEOUT_MS` (1.5 s);
  the reply window is followed by a 1 s cadence while visible and the policy's 1 s -> 30 s backoff while hidden.
* **Diff:** new `core/DaemonLivenessMonitor.kt` (delegates every interpretation to `DaemonLivenessPolicy`),
  `ui/main/MainServiceEvent.kt` (`StateTransitional`), `MainRepository`, `MainViewModel`, `MainActivity`,
  `CoreServiceManager` (reply content).
* **Tests:** `RepositoryLivenessWiringTest` (6) — no-reply flips to DISCONNECTED at the boundary, TRANSITIONAL never
  dies, a definitive stop is immediate, a fresh probe after ALIVE re-arms the window, cadence bounded 1 s -> 30 s.
* **Risk:** extra `MSG_REGISTER_CLIENT` broadcasts while the screen is visible (~2.5 s cycle). The reply is
  idempotent and does not reset an in-progress ping/test. HI-10 handovers are exempt via the lifecycle phase.
* **Rollback:** `git revert ea1c67e` (ME-15/ME-18 are one commit because they share the main-screen plumbing).

### ME-02 — import dedupe (call-site: AngConfigManager)

* **Call-site:** `commitProfiles` now builds `ImportDedupe.Existing` from the target group, asks
  `ImportDedupePlanner.plan` for one key per parsed profile, and hands those keys to `saveServerProfiles`.
* **Diff:** new `core/ImportDedupePlanner.kt`; a `fingerprintOf(ProfileItem)` mapper (custom / no-endpoint -> null
  -> legacy random id). UPDATE reuses the existing GUID (SERVER_AFF/SERVER_RAW survive), INSERT uses
  `ImportDedupe.stableGuid` (`v2m-<24hex>`). Append stays additive (CR-01); a subscription refresh still replaces
  its own group.
* **Tests:** `ImportDedupeWiringTest` (7) — import-twice collapses to one key, legacy GUID preserved, stable id
  deterministic, subscription replace keeps matching GUIDs, in-batch duplicates collapse, custom keeps random id.
* **Risk:** cross-group import of the same link now shares one stable id (documented); removal semantics unchanged
  for the common same-group case.
* **Rollback:** `git revert 54a79ed`.

### ME-08 — port dialog (call-site: SettingsActivity)

* **Call-site:** the SOCKS-port `SettingsEditItem` now uses
  `validator = PortInput.isValidSocksPort(text, appendHttpProxy)`.
* **Diff:** new `core/PortInput.kt` mirrors `SettingsManager.getHttpPort` and delegates the collision to
  `SettingsValidation.portsConflict`; a `settings_invalid_socks_port` message keeps the dialog open (never persists).
* **Tests:** `PortValidationWiringTest` (5).
* **Risk:** only the top-of-range value (65535) collides with the derived `socks+1` HTTP port; blank/normal ports are
  still accepted. MTU clamp untouched.
* **Rollback:** `git revert 9043308`.

### ME-18 — hijack-skip banner (call-site: CoreConfigManager -> UI)

* **Call-site:** when `dnsPlan.unresolvedHosts` is non-empty and local DNS is enabled, `buildUnifiedConfig`
  publishes `HijackSkipNotifier.messageFor(...)` (persisted in multi-process MMKV) and broadcasts
  `MSG_DNS_HIJACK_SKIPPED`; `MainRepository` -> `MainViewModel` -> a dismissible `RuntimeNoticeBanner` on the main screen.
* **Diff:** new `core/HijackSkipNotifier.kt` (injectable storage), `AppConfig` pref/msg, `CoreConfigManager`,
  `MainServiceEvent`/`MainDataSource`/`MainContract`/`MainRepository`/`MainViewModel`/`MainScreen`.
* **Tests:** `HijackSkipBannerWiringTest` (5) with a fake notifier storage.
* **Risk:** a notice persists until dismissed or until the resolver becomes pinnable again (build clears it). The
  banner is informational; no routing/DNS behavior changes.
* **Rollback:** `git revert ea1c67e`.

### Pending (honest)

* **Device-pending:** ME-15 force-stop -> UI flips to disconnected within 5 s; ME-18 banner visibility on a device.
* Out of this phase (PERF-3g): DnsPinScope wiring + Instagram/Telegram rules + domestic direct + per-network
  fakeDNS; the adaptive engine (collector -> watchdog -> apply); ranking (C4); diagnostic/preset UI.

### Remote safety

Local git only (`status/add/commit/log/rev-parse`) plus builds. `origin/master` was `62c32a1` at the start of the
phase and is `62c32a1` now; nothing was pushed, fetched, pulled, rebased or merged.

