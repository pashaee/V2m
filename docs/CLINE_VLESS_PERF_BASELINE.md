# V2m — VLESS Iran adaptive performance: the conservative baseline

**Status:** baseline definition + invariants implemented (PERF-01…PERF-06, PERF-11). The lab matrix below is the
*protocol* for validating the mechanism; **no cell has been executed yet** because no device/emulator is attached
(`adb` is not even on PATH on this machine). Nothing in this document is a measurement of "one city" — that is the point.

## 0. Verified numbers (PERF-3b)

| Metric | Value | How |
|---|---|---|
| Unit tests (fdroid + playstore) | **347 tests per flavour, 0 failures** (PERF-3c added 49) | `testFdroidDebugUnitTest` / `testPlaystoreDebugUnitTest` |
| Allowed-failure baseline | **0** (was 1: `AppPickerViewModelTest`) | LO-14 fix, commit `cf75bb0` |
| Snapshot goldens | six shapes green; the only diff ever accepted is the 9-line `alpn` addition from PERF-03 | `CoreOutboundSnapshotTest` |
| Native payload removed | 34.75 MB/ABI (arm64), 35.07 MB/ABI (v7a) — psiphon core + lyrebird | `app/libs` inventory, `a42a7ca` |
| Debug APK natives, arm64 | **52.39 MB now** vs 87.14 MB if the two removed libraries were still packaged (-34.75 MB, uncompressed: `useLegacyPackaging = true`); the APK total stays 96.74 MB because the debug artifact is dominated by dex/assets | APK zip listing + `libs/` inventory |
| Removed libraries inside the built APK | **0** (`lyrebird`/`psiphon` absent) | zip entry scan of `v2m_3.0.0_arm64-v8a.apk` |
| Synthetic matrix (10a) | **216/216 cells pass** (loss x RTT x MTU x UDP x DNS x handover) | `AdaptiveMatrixTest` |
| Device/lab validation (10b) | **not run** | no `adb`/device |


## 1. Why a baseline instead of a "best setting"

Iranian mobile conditions vary by operator, province, cell and hour: UDP may be dropped on one carrier and pass on
another, MTU blackholes appear on some APNs, DNS is poisoned on some ISPs and not others, and ICMP is filtered
almost everywhere. Any single "tuned" value measured in one place is wrong somewhere else, and a wrong MTU or
keepalive manifests as *stalls*, which users read as "the VPN is broken".

So the app ships a **safe floor** that is expected to work in the worst case, and an engine that may only move
*away* from it per network, with evidence and with automatic rollback.

## 2. The floor (what every network starts with)

| Parameter | Floor value | Why this value is safe everywhere |
|---|---|---|
| MTU | **1280** | IPv6 minimum; survives PPPoE/6in4/PMTUD-blackhole paths. Never a stall from a too-large packet. |
| TCP keepalive idle / interval | **20 s / 10 s** | Most Iranian carrier NATs reap idle mappings in 30–120 s; 20 s keeps long-lived media/MTProto alive. |
| Handshake timeout | **8 s** | 3× the worst RTT seen on 3G/4G (~400 ms) with room for DNS + TLS 1.3. |
| connIdle | **90 s** | Reaps dead sockets quickly on a lossy link without killing active media. |
| mux light / bulk | **4 / 0 (off)** | mux.cool hides connection count (helps with per-IP limits) while bulk stays direct: bulk over mux invites head-of-line stalls. |
| congestion | **cubic** | Always present; `bbr` is capability-gated (version-keyed) and only explored after proof. |
| fakeDNS | **off** | A fake answer that breaks an app (IP-pinning, some banking apps) looks like a tunnel failure. |
| Aether mode | **none** | Availability is regional; off until a per-network probe proves the path. |
| Fragment / finalmask | **never** | Hard ban (see §4). Not a parameter the engine can touch. |
| UDP noise | **never** | Hard ban. Corrupts QUIC and Telegram voice. |
| tcpFastOpen / MPTCP | **off** | Middleboxes drop data-carrying SYNs; MPTCP breaks the per-flow socket path. |
| WS early data (`maxEarlyData`) | **0** | CF rejects/mangles early data often enough that retries dominate. |
| ALPN | **per transport** (WS/httpupgrade → `http/1.1`; gRPC/H2/xhttp → `h2`) | Not tunable: the CDN edge terminates with exactly these. |
| TLS | **1.3, verified, `chrome` fingerprint** | `allowInsecure`/REALITY on a CF profile cannot work (the CDN terminates TLS). |
| QUIC / UDP-443 | **block on CF transports** | CF proxies HTTP(S)/WS/gRPC only; a UDP/443 flow either dies or bypasses the CDN. |

These values are enforced in code, not only in preferences: `TuningPolicy.Baseline` for the engine and
`TransportInvariantPolicy` for the transport rules.

## 3. What the engine may change, and how far

| Parameter | Floor | Exploration range | Success signal | Demote signal |
|---|---|---|---|---|
| MTU | 1280 | 1400 → 1500 | large transfer completes | stall/timeout on large payload (PMTUD blackhole) |
| keepalive idle | 20 s | 30 → 45 | idle connection stays alive | idle connection dies |
| keepalive interval | 10 s | 15 → 5 | fewer spurious reconnects | connection churn |
| handshake timeout | 8 s | 10 → 12 | handshake completes on a slow cell | handshake timeout |
| connIdle | 90 s | 120 → 180 | dead sockets reaped in time | socket/FD growth |
| mux light | 4 | 6 → 8 | throughput up at equal loss | HoL stall / throughput down |
| mux bulk | 0 | 2 → 4 | bulk throughput up | HoL stall |
| congestion | cubic | bbr *(capability-gated)* | throughput up under loss | `setsockopt` refused / no effect |
| fakeDNS | off | on | TTFB down, apps keep working | app breaks / IP pinning |
| Aether mode | none | h2 → h3 *(availability-gated)* | probe connect succeeds | probe fails / blocked |

Rules: one parameter per probe · ≥60 s dwell (30 s in `aggressive`) · demoted value held 6 h per network ·
6 probes/h (`auto`), 12/h (`aggressive`), 0 (`conservative`/`manual`) · no probing on low battery/doze ·
`DEGRADED` halts probing until a success or a manual reset.

A parameter that already holds an accepted value is *settled* and is never re-probed (otherwise the engine
ping-pongs between two candidates forever — this was a real bug, caught by
`AdaptiveSafetyTest.aProbeLoopConvergesWithoutOscillation`).

## 4. Hard bans (never emitted, in no mode, on no network)

1. **Fragment / finalmask / UDP noise** — a permanent kill switch: `CoreOutboundBuilder.updateOutboundFragment`
   never emits a mask (the settings are read only to log), and any `fragment`/`noise` mask a profile carries inside
   `finalMask` is stripped by `FinalMaskSanitizer`. Guarded by `NoFragmentUdpNoiseTest`.
2. On CF profiles: `flow=xtls-rprx-vision*`, `security=reality`, `allowInsecure=true`, IP in SNI/Host, non-443
   port, `maxEarlyData>0`, TLS 0-RTT/ECH, tcpFastOpen, MPTCP. Guarded by `CfProfileCompatTest`.
3. The adaptive engine cannot represent them at all: `TuningPolicy.Param` has no such entry
   (`AdaptiveSafetyTest.theBannedKnobsAreNotEvenRepresentable`).

## 5. Lab validation matrix (protocol, not results)

Tooling: emulator/device with `tc`/`netem`-style shaping, plus the profile shapes this fork ships (VLESS-TLS-WS,
VLESS-TLS-xhttp, gRPC, httpupgrade, and VLESS-REALITY-vision for non-CF servers).

Axes: **loss** {0, 5, 15 %} × **RTT** {50, 150, 400} ms × **MTU** {1280, 1400, 1500} × **UDP** {ok, drop} ×
**DNS** {ok, poisoned} × **handover** {rare, frequent}.

Per cell, assert:

1. the engine starts CONSERVATIVE and converges in ≤ 6 probes, or stays conservative in the bad cells;
2. a failing probe is demoted and **not retried** on that network before the hold expires;
3. no oscillation (see the settled-parameter rule above; modelled by `AdaptiveSafetyTest`);
4. tuning reloads go through the HI-02 prepare→swap path with ≥30 s rate limiting, and a handover keeps the
   blackhole window < 1 s;
5. no CF error class (1015/403/1020/521/522/524) increases versus the baseline run of the same cell;
6. the hard-ban tests and the phase-1/2/3 regressions stay green.

**10a result (synthetic, 2026-12-12):** all **216 cells pass**. For every cell the engine (a) converged within the
budget (at most 40 probes over ~6.6 simulated hours), (b) never applied a (parameter,value) pair more than twice,
(c) never retried a failing value inside its 6 h hold, (d) never touched a banned knob, and (e) kept the CF-error
proxy flat. A frequent handover never produced more probes than a calm network of the same shape.

**10b (real shaping / device): every cell `not run`** - recorded as device-pending, not as "done".

## 6. Field data (multi-region, over time)

`diagnostic` mode is designed to write one *per-network* record (redacted) per run. A global default may only change
with evidence from **≥3 distinct networks/regions** or a complete lab matrix; a single local session only seeds its
own network record. Until then the conservative floor stays the default.

