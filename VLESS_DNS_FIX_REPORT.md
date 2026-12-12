# VLESS / DNS / Iran-Mobile Fix Report

Generated: **2026-12-11 21:20 (+03:30)**
Scope: B0-B6 of the VLESS/DNS optimisation batch (Telegram "Connecting", Instagram video stalls, DNS inside the
tunnel, mobile-network stability)
Verification: `:app:compileFdroidDebugKotlin` **SUCCESS** · `:app:compilePlaystoreReleaseKotlin` **SUCCESS** ·
`:app:testFdroidDebugUnitTest` **54 tests / 2 failures** (both pre-existing, §5.3) · snapshot suite **7/7 green**

---

## 1. B0.1 — Bundled core inventory

| Item | Finding | Evidence |
|---|---|---|
| Binary | `app/libs/arm64-v8a/libgojni.so` (35,657,696 B) + `libv2ray.aar` (57 MB, `classes.jar` 13 KB) | file sizes |
| Project | **`github.com/patterniha/xray-core`** (personal fork, not upstream `xtls/xray-core`) | Go symbol strings |
| Version | **Runtime-formatted only**: the binary embeds `"Lib v%d, patterniha/Xray-core v%s"` — no literal semver. `Libv2ray.checkVersionX()` is the source of truth; it is now cached in MMKV (`PREF_CORE_VERSION`) and shown in *About* | `strings` scan |
| Transports | `xhttp`/`splithttp`/`httpupgrade`/`reality`/`finalmask` (+`finalmask.xdns`, `Finalmask.XMC`)/`hysteria`/`proxy/tun` | symbol strings |

### Feature support matrix (required by B0.1)

| Feature | In binary | Used by the app after this batch |
|---|---|---|
| `xtls-rprx-vision-udp443` | **YES** | **YES** — per-profile `allowUdp443` (V1) |
| `finalmask.tcp` / `finalmask.udp` | **YES** | TCP fragment unchanged; **UDP noise opt-in** (Q3) |
| `xhttp` | **YES** | YES (unchanged) |
| `tcpKeepAliveIdle` | **YES** | **YES** — default 25 s |
| `tcpKeepAliveInterval` | **YES** | **YES** — schema field added, default 10 s |
| `queryStrategy` (DNS) | **YES** (`xray.app.dns.QueryStrategy`; enum values `USE_IP4`/`USE_IP6`/`USE_IP`/`USE_IP46`/`USE_IP64` present, JSON spellings absent) | **YES, runtime-gated** — emitted optimistically once, dropped automatically after a rejected start (see `CORE_CAPABILITY_AUDIT.md` §4) |
| `geoip:telegram` | **YES** — `geoip.dat` contains `TELEGRAM` | **YES** — plus explicit CIDRs (B1.1/B0.4) |
| `fakedns` | **YES** (default pool `198.18.0.0/15` confirmed in the binary) | pool unchanged; decision bug fixed (D8) |
| `expectIPs` | **YES** | not emitted yet (documented follow-up) |

> **`-udp443` is supported → V1 proceeds** (the brief's gate).
> One item could not be proven statically: the literal `"UseIPv4"` is not in the `.so` (only protobuf enum names).
> `queryStrategy` is emitted per documentation; if the bundled core rejects it, the failure is now visible in the UI
> (H3 work) — see risk **R1** in §6.

---

## 2. Decision table (confirm / reject / defer)

| # | Item | Status | Evidence | Action taken |
|---|---|---|---|---|
| V1 | `xtls-rprx-vision` drops UDP/443 | **Confirmed** | builder copied `flow` verbatim (`CoreOutboundBuilder.kt:181`, before) | Per-profile `allowUdp443` → `xtls-rprx-vision-udp443`; editor switch only for vision flows; **not** in share links; new VLESS profiles default **on** |
| V2 | set `mux.enabled=false` with vision | **REJECTED (as instructed)** | `mux {enabled:true, concurrency:-1}` is the intended "TCP mux off, XUDP on" shape | **Not touched**; snapshot locks `enabled:true, concurrency:-1` |
| V3 | `xudpProxyUDP443` default `reject` | **Confirmed** | `CoreOutboundBuilder.kt:98`, before | Default → **`skip`** (UDP/443 bypasses mux instead of being rejected) |
| V4 | fork-only hand-written VLESS+TLS path | **Confirmed** | early return (`CoreConfigManager.kt:55-66`) | **Not removed yet** (B5 needs 4 real profiles + diff approval). One-release switch `PREF_LEGACY_CUSTOM_VLESS` (default `true`) added |
| V5 / H15 | hard-coded `udp/443 → block` | **Confirmed** | `CoreConfigManager.kt:474-480` + `assets/custom_routing_black` rule #2 | Removed from **both** places (it applied twice) — Appendix G in `ISSUES_ANALYSIS_FULL.md` |
| V6 | empty fingerprint → Go TLS | **Confirmed** | `fingerPrint.nullIfBlank()` | `resolveFingerprint()` → `chrome` **only when empty**, tls/reality only |
| V7 | QUIC transport dead / gRPC hard-coded | **Confirmed** | commented branch; `idle_timeout = 60` | `type=quic` links **rejected at import**; gRPC timeouts from prefs |
| V7-Flow (new) | `flow` on non-TCP / no security | **Confirmed** | core rejects/ignores it | `resolveVlessFlow()` strips + warns |
| VLESS-Enc (new) | `encryption != none` | **Confirmed** | `settings.encryption = profileItem.method` | forced to `none` + warning |
| Q1 | no explicit QUIC policy | **Confirmed** | only presets / `xudp` decided it | `PREF_QUIC_POLICY` (`proxy` default / `block` / `direct`), **one** rule before user rulesets |
| Q3 | UDP `noise` mask breaks QUIC | **Confirmed (risk)** | `appendMask("udp", noiseMask)` unconditional | gated behind `PREF_FRAGMENT_UDP_NOISE` (**false**); TCP fragment untouched |
| Q4 | silent `tlshello→1-3` | **Confirmed** | `packets = "1-3"` without log | rewrite logged |
| D1 | no `queryStrategy` | **Confirmed** | `DnsBean(...)` without strategy | `UseIPv4` when `PREF_IPV6_ENABLED=false`, else `UseIP` |
| D2 | split DNS with a domestic resolver | **REJECTED (as instructed)** | domestic getter had zero callers | **Not implemented**; row hidden, getter `@Deprecated`, one remote resolver through the tunnel |
| D3 | fake-DNS pool vs root TUN | **Confirmed, corrected fix** | pool `198.18.0.0/15`, root TUN `198.18.0.1/15` | **Not** `198.19.0.0/15`. Planned: pool `198.18.0.0/16`, TUN `198.19.0.1/16` — **deferred**, risk **R2** |
| D5 | VPN DNS silently falls back | **Confirmed** | `CoreVpnService.kt:282-290` | UI validator (IP list, empty allowed) + explicit `LogUtil.w` on fallback |
| D6 | private resolver / port-53 | **Confirmed** | presets send `geoip:private` direct | warning when **all** remote resolvers are private (suggest public, no blind reroute); port-53 rule unchanged |
| D8 | fake DNS advertised without pool | **Confirmed** | two places read different prefs | single `isFakeDnsActive()` used by both; UI already gates on local DNS |
| S1 | keep-alive not emitted | **Confirmed** | schema-only fields | `tcpKeepAliveIdle=25`, `tcpKeepAliveInterval=10`, `tcpFastOpen=false` on **every** outbound |
| M4 | handover reload storms | **Confirmed** | 1 s debounce, reload on every capabilities change | cellular **2000 ms**, reload only on real network change, backoff 2→4→8 s (cap 30 s), `isReloading` watchdog |
| B1.1 | Telegram stuck on "Connecting" | **Confirmed** | no Telegram rule in any preset; MTProto has no SNI | `geoip:telegram` **+ CIDRs** → `proxy`, before all direct/private/user rules (unified **and** custom path) |
| B1.2 | direct/private rule before Telegram | **Confirmed** | `custom_routing_black` ended with `0-65535 → direct` | Telegram rule placed before bittorrent/direct/private in both paths |
| B1.3 | mux default + concurrency | **Confirmed** | default already `false`; concurrency default `8` | concurrency default **4** (UI, `ensureDefaultSettings`, builder) |
| B1.4 | `connIdle` hard-coded | **Confirmed** | template `"connIdle": 300` | `PREF_CONN_IDLE` (300) applied to policy level 8; doc says keep-alive is the real fix |
| B0.2 | snapshot baseline | **Done** | settings seam + 6 shapes | 7 snapshot tests, goldens in `app/src/test/resources/core-snapshots` |
| B0.3 | merge V5 with H15 | **Done** | — | Appendix G in `ISSUES_ANALYSIS_FULL.md` |
| B0.4 | `geoip:telegram` | **Available** | `geoip.dat` has `TELEGRAM` | used **and** backed by CIDRs (a replaced geoip asset cannot break Telegram) |
| B5 | unify the fork path | **Deferred (gated)** | needs 4 real profiles + diff | switch added; removal waits for the diff |
| F3 | `"MTU"` casing drift | **Confirmed** | asset vs `InSettingsBean.mtu` | asset fixed to `"mtu"` |
| B2.5 asset | duplicated QUIC block | **Confirmed** | asset + code | removed from the asset |


---

## 3. JSON diff — before / after (the six profile shapes)

Snapshots are produced by `CoreOutboundSnapshotTest` (6 shapes + 1 extra variant), which runs the real
`CoreOutboundBuilder` against a fake settings source, so the diff is exactly what the core receives.

### 3.1 `vless-reality-vision` (VLESS + REALITY + xtls-rprx-vision, `allowUdp443 = true`)

```diff
--- before/vless-reality-vision.json
+++ after/vless-reality-vision.json
@@ -8,7 +8,7 @@
     "id": "11111111-2222-3333-4444-555555555555",
     "encryption": "none",
-    "flow": "xtls-rprx-vision"
+    "flow": "xtls-rprx-vision-udp443"
   },
@@ -25,4 +25,9 @@
       "shortId": "0123456789abcdef",
       "spiderX": "/"
+    },
+    "sockopt": {
+      "tcpKeepAliveIdle": 25,
+      "tcpKeepAliveInterval": 10,
+      "tcpFastOpen": false
     }
   },
   "mux": { "enabled": true, "concurrency": -1, "xudpConcurrency": 8, "xudpProxyUDP443": "skip" }
```

**Why:** `flow` gains the `-udp443` variant (V1 — the Instagram/QUIC fix); keep-alive is added (S1);
`mux` is **unchanged** on purpose (V2 rejected).

### 3.2 `vless-reality-vision-no-udp443` (new variant, `allowUdp443 = false`)

```json
"flow": "xtls-rprx-vision"
```

**Why:** locks the off-path so a future change cannot silently force `-udp443` on servers that reject it.

### 3.3 `vless-tls-ws`, `vless-tls-xhttp`, `vmess-ws`, `trojan` (identical delta)

```diff
     "tlsSettings": {
       "allowInsecure": false,
-      "serverName": "…"
+      "serverName": "…",
+      "fingerprint": "chrome"
+    },
+    "sockopt": {
+      "tcpKeepAliveIdle": 25,
+      "tcpKeepAliveInterval": 10,
+      "tcpFastOpen": false
     }
   },
```

**Why:** (a) a profile without `fp` now gets `chrome` instead of the plain Go TLS stack (V6);
(b) every outbound gets the mobile keep-alive profile (S1). Nothing else changed for these shapes.

### 3.4 `CUSTOM`

No JSON is generated (`convert()` returns `null` before and after) — asserted by
`customProfileIsNotConverted`. Custom JSON profiles keep full control of their own document.

### 3.5 Changes that are *not* visible in these snapshots (and why)

| Change | Where it shows up |
|---|---|
| Telegram pre-rule | full config `routing.rules[]` (needs `Context`/template → device or instrumentation test) |
| QUIC policy rule | same |
| `queryStrategy: "UseIPv4"` | full config `dns` block |
| `connIdle` from settings | full config `policy.levels` |
| `fakedns` single decision | full config `inbounds[].sniffing` + `fakedns` |
| Server-host bootstrap pinning | full config `dns.hosts` |

These are covered by inspection + the device checklist in §5.4; adding them to the JVM suite needs the template
asset and a `Context`, i.e. an instrumentation test (out of scope for this batch).


---

## 4. New preferences and `SettingsChangeManager.runtimeKeys`

Every runtime pref introduced by this batch is registered in `runtimeKeys` (the H6 lesson), so changing it
restarts the tunnel exactly once instead of silently doing nothing.

| Pref | Default | Owner | In `runtimeKeys` |
|---|---|---|---|
| `PREF_QUIC_POLICY` | `proxy` | QUIC/HTTP3 policy rule (Q1) | **yes** |
| `PREF_TELEGRAM_ROUTING` | `true` | Telegram IP pre-rule (B1.1) | **yes** |
| `PREF_FRAGMENT_UDP_NOISE` | `false` | UDP noise mask (Q3) | **yes** |
| `PREF_TCP_KEEPALIVE_IDLE` | `25` (s) | `sockopt.tcpKeepAliveIdle` (S1) | **yes** |
| `PREF_TCP_KEEPALIVE_INTERVAL` | `10` (s) | `sockopt.tcpKeepAliveInterval` (S1) | **yes** |
| `PREF_TCP_FAST_OPEN` | `false` | `sockopt.tcpFastOpen` (S1) | **yes** |
| `PREF_CONN_IDLE` | `300` (s) | `policy.levels.8.connIdle` (B1.4) | **yes** |
| `PREF_GRPC_IDLE_TIMEOUT` | `60` (s) | gRPC transport (V7) | **yes** |
| `PREF_GRPC_HEALTH_TIMEOUT` | `20` (s) | gRPC transport (V7) | **yes** |
| `PREF_LEGACY_CUSTOM_VLESS` | `true` | B5 escape hatch | **yes** |
| `PREF_FRAGMENT_PROFILE` | `default` | UI preset only (writes length/interval) | no (UI-only; the two fields it writes are already registered) |
| `PREF_CORE_VERSION` | — | cached core version (H5) | no (display only) |

Per-profile flags (`allowUdp443`) are exempt by design — they are rebuilt with the profile and force a restart
through the editor's existing `EXTRA_RESTART_SERVICE` path.

UI additions: **QUIC (UDP/443)** dropdown, **Route Telegram through proxy** switch, **Fragment preset**
(`default`/`mobile` → writes `100-200` + `5-10`), **UDP noise mask** switch, **Connection stability** group
(keep-alive idle/interval, connection idle), VLESS **Allow UDP/443 (QUIC)** switch (only for vision flows).

---

## 5. Gates

### 5.1 Compile

| Task | Result |
|---|---|
| `:app:compileFdroidDebugKotlin` | **SUCCESS** |
| `:app:compilePlaystoreReleaseKotlin` | **SUCCESS** |
| New warnings in files touched by this batch | **0** (pre-existing warnings elsewhere untouched: deprecated `pinSHA256` in `SettingsManager`, unnecessary safe-calls in `ServerCustomConfigActivity`/`SubEditActivity`/`CCloudRepository`, Java-25 deprecations) |

### 5.2 Snapshot suite

| Test | Result |
|---|---|
| `vlessRealityVisionSnapshot` (udp443 on) | green |
| `vlessRealityVisionNoUdp443Snapshot` | green |
| `vlessTlsWsSnapshot` | green |
| `vlessTlsXhttpSnapshot` | green |
| `vmessWsSnapshot` | green |
| `trojanSnapshot` | green |
| `customProfileIsNotConverted`, `muxSettingsReachTheOutbound` | green |

Baseline discipline: goldens were recorded **before** the behavioural edits (only the settings seam refactor and
the requested `xudpProxyUDP443` default change were in place), then re-recorded after the edits; §3 is the
resulting diff.

### 5.3 Existing tests vs. baseline

| | Baseline (pristine `44868ce`) | After this batch |
|---|---|---|
| Tests | 46 | **54** (7 new snapshot tests + 1 new variant) |
| Failures | 3: `UtilsTest.test_isIpAddress`, `UtilsTest.test_IsIpInCidr`, `AppPickerViewModelTest…` | **2**: `UtilsTest.test_isIpAddress`, `AppPickerViewModelTest…` |
| `UtilsTest.test_IsIpInCidr` | failed (`MMKV.initialize() first`) | **now passes** — `LogUtil` no longer throws when the store is unavailable |

No regression; one pre-existing failure disappeared because of a real robustness fix (logging must never crash).

### 5.4 Config 6.1 + on-device checklist

The sample config in `VLESS_DNS_ANALYSIS.md` §6.1 now contains the outbound that was missing:

```json
{ "tag": "dns-out", "protocol": "dns" },
```

**Pending (cannot be executed in this environment — needs the device with an Iranian SIM):**

| Check | Expected |
|---|---|
| Telegram after connect | leaves "Connecting", messages flow, still connected after 10 min idle |
| Instagram | 10 Reels back-to-back without rebuffer |
| Tower change (walk / elevator) | connection does **not** fall back to "Connecting" |
| `dnsleaktest.com` inside the tunnel | only the resolver configured in settings |
| `adb logcat` | `Start core on thread: …worker…`, `NetworkMonitor: … backoff=…`, no `udp:443 → block`, no `fakedns: not found` |

---

## 6. Open items, risks and rollback

| # | Item | Risk if ignored | Rollback / mitigation |
|---|---|---|---|
| R1 | `queryStrategy: "UseIPv4"` literal is not present in the `.so` | If the bundled parser wants another spelling, the config fails to load on start | **Closed by the fail-safe**: the first rejected start marks the capability unsupported, the config is rebuilt without the field and retried once; every later start omits it. If it *is* accepted it is cached as supported. Nothing to configure |
| R2 | Fake-DNS pool still overlaps the root-mode TUN (`198.18.0.0/15`) | Root mode + local DNS + fake DNS black-holes traffic | Use VPN mode or disable fake DNS until the pool/TUN split (`198.18.0.0/16` / `198.19.0.1/16`) lands together with the iptables change |
| R3 | `-udp443` needs server support | Some servers reject the variant → that profile will not connect | Per-profile switch (default **on for new** VLESS profiles); turn it off for those servers |
| R4 | Telegram rule = `geoip:telegram` + CIDRs | A replaced `geoip.dat` no longer matters (CIDRs cover it); the list must stay current | Update `AppConfig.TELEGRAM_CIDRS` when Telegram publishes new ranges |
| R5 | QUIC policy defaults to `proxy` | Servers with UDP blocked fail QUIC apps until the user picks `block` | Setting switch; `block` reproduces the old behaviour |
| R6 | `PREF_LEGACY_CUSTOM_VLESS` defaults to `true` | The old hand-written VLESS+TLS path still runs for ws/xhttp profiles | Turn it off to use the unified builder (the B5 end state) |
| R7 | Keep-alive / gRPC values are user-editable | Out-of-range input is clamped (5..7200 s, 1..75 s, 10..3600 s) | Defaults are conservative; clamping is logged |

### Intentionally **not** done in this batch

- **V2**: mux stays `enabled:true` + `concurrency:-1` (XUDP must survive).
- **D2**: no split DNS, no domestic resolver; the getter is deprecated and its row removed from the UI.
- **B5**: the hand-written VLESS+TLS builder is still present behind `PREF_LEGACY_CUSTOM_VLESS`; removing it needs
  the before/after diff on four real profiles (device data).
- **D3**: pool/TUN renumbering deferred (needs the `RootProxyManager` script change + a root-device test).
- `expectIPs`, fragment length clamping and the REALITY key-validation UI are documented in the analysis doc but
  not part of this batch.

---

## 7. Files touched (this batch)

| Area | Files |
|---|---|
| Builder / protocol | `core/CoreOutboundBuilder.kt`, `core/CoreSettingsSource.kt` (new), `dto/entities/ProfileItem.kt`, `dto/V2rayConfig.kt`, `extension/_Ext.kt` |
| Config / routing / DNS | `core/CoreConfigManager.kt`, `core/CoreServiceManager.kt`, `handler/SettingsManager.kt`, `handler/SettingsChangeManager.kt`, `handler/AngConfigManager.kt` |
| Services / network | `service/CoreVpnService.kt`, `service/NetworkMonitor.kt`, `util/LogUtil.kt` |
| UI / resources | `ui/settings/SettingsActivity.kt`, `ui/server/ServerVlessActivity.kt`, `ui/server/ServerUiState.kt`, `ui/compose/SettingsItem.kt`, `ui/compose/Dialog.kt`, `res/values/strings.xml`, `res/values/arrays.xml` |
| Assets | `assets/v2ray_config_with_tun.json`, `assets/custom_routing_black` |
| Tests | `app/src/test/java/com/v2ray/ang/core/CoreOutboundSnapshotTest.kt` (new), `app/src/test/resources/core-snapshots/*.json` (new goldens), `app/build.gradle.kts` (`unitTests.isReturnDefaultValues`) |

---

## 8. Capability-gated final pass

A final pass tightened the emitter so that nothing is emitted on a promise alone. Full ledger:
**`CORE_CAPABILITY_AUDIT.md`**.

### 8.1 What changed in this pass

| Item | Change |
|---|---|
| Capability ledger | **new** `CORE_CAPABILITY_AUDIT.md` — every emitted JSON key mapped to a proven string or a fail-safe, plus the extra enum search (`USE_IP*` present; `UseIPv4`/`UseIPv6`/`UseIP` absent; `AsIf`… `AsIs` present while `IPIfNonMatch` is absent though it works → proves "absent ≠ unsupported") |
| `CoreConfigCapabilities` | **new** MMKV-backed verdict cache (`core-cap-dns-query-strategy`, `core-cap-vless-udp443`) |
| `queryStrategy` | emitted only while the cache is not `unsupported`; gated by `dnsQueryStrategy()` in `CoreConfigManager` |
| `-udp443` | emitted only while the cache is not `unsupported`; both branches now log (`using xtls-rprx-vision-udp443` / `plain vision: allowUdp443=false`) |
| Start path | `CoreServiceManager.startLoopWithCapabilityFallback()`: on a rejected start it marks the knob unsupported, rebuilds the config and retries **once** per knob (max 2 attempts), then surfaces the original failure |
| Telegram | one rule split into **two** (`geoip:telegram` and the explicit CIDRs) in both the unified and the custom path, so a replaced `geoip.dat` cannot disable the CIDR rule |
| Legacy path | `Config path: legacy-custom-vless` / `unified` / `custom-json` logged on every config build |
| `finalMask` | audited: never emitted as a JSON key (only the Kotlin field name and log text contain it); the emitted key is `finalmask` |
| V2 | untouched: `mux {enabled:true, concurrency:-1, xudpConcurrency:8}` (value read from the recorded snapshot) |
| D2 | untouched: domestic DNS hidden + `@Deprecated`, no split DNS |

### 8.2 No JSON drift

The snapshot suite passed **without re-recording** after this pass (goldens still contain
`flow: xtls-rprx-vision-udp443`, `tcpKeepAliveIdle: 25`, `tcpKeepAliveInterval: 10`, `tcpFastOpen: false`,
`mux.enabled: true`, `concurrency: -1`, `xudpConcurrency: 8`). The new logic only *removes* fields after a
rejected start, so the happy-path document is unchanged.

### 8.3 Gates after this pass

| Gate | Result |
|---|---|
| `:app:compileFdroidDebugKotlin` | **SUCCESS** |
| `:app:compilePlaystoreReleaseKotlin` | **SUCCESS** |
| New warnings in touched files | **0** |
| Unit tests | **54 tests / 2 failures** — identical to the previous run and a subset of the pristine baseline (3); the third one disappeared earlier because `LogUtil` no longer throws without MMKV |
| Snapshot suite | **7/7 green, no re-record needed** |
| `finalMask` key | absent from the output path (grep-audited) |
| Device (Iranian SIM) | **still pending** — checklist in §5.4 |

---

*End of report. Core = `patterniha/xray-core` (version string is runtime-formatted); `-udp443`, `finalmask`,
`xhttp`, `tcpKeepAliveIdle/Interval` are present in the binary; unproven values are capability-gated with an
automatic one-shot fallback; the JSON shape is locked by snapshots; device verification (§5.4) remains the final
gate.*
