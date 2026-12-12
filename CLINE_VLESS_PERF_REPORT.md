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

## 9. Rollback

Per commit: `git revert 534504a` (back to pref-controlled fragment, unversioned verdicts, no ALPN injection),
`git revert 39a25e5` (engine + store disappear; `pref_tuning_preset` is ignored by older builds),
`git revert 8b7eff4` (tests + policy only). No migration needed: the only persisted additions are
`pref_tuning_preset` and `net_tune_*` records.

