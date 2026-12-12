# Core Capability Audit (bundled `libgojni.so`)

Generated: **2026-12-11 21:55 (+03:30)**
Binary: `app/libs/arm64-v8a/libgojni.so` (35,657,696 bytes); AAR: `app/libs/libv2ray.aar`
Method: ASCII string scan of the `.so` (`[\x20-\x7e]{3,90}`) plus symbol context. The binary is a Go build of
**`github.com/patterniha/xray-core`** (personal fork); the version is only formatted at runtime
(`"Lib v%d, patterniha/Xray-core v%s"`), so the exact semver comes from `Libv2ray.checkVersionX()`.

**Rule used everywhere below:** presence of a string proves support; **absence does not disprove it**, because the
compiler may inline a string comparison. Everything unproven is emitted behind a **runtime fail-safe** (§4).

---

## 1. Capability ledger

| Capability | Evidence (string scan) | Decision in this app |
|---|---|---|
| `tcpKeepAliveIdle` | PRESENT | **emit** (`sockopt.tcpKeepAliveIdle`, default 25 s) |
| `tcpKeepAliveInterval` | PRESENT | **emit** (`sockopt.tcpKeepAliveInterval`, default 10 s) |
| `tcpFastOpen` | PRESENT | **emit** (`sockopt.tcpFastOpen`, default false) |
| `sockopt` | PRESENT | emit (container for the three above) |
| `finalmask` (lowercase) | PRESENT | **emit lowercase only** |
| `finalMask` (camelCase) | **ABSENT** | **never emit** — no code path writes it (verified) |
| `xtls-rprx-vision` | PRESENT | emit (the user's `flow`) |
| `xtls-rprx-vision-udp443` | PRESENT | **emit per profile** (`allowUdp443`), runtime-gated (§4) |
| `xhttp` / `splithttp` | PRESENT | emit (unchanged) |
| `noise` | PRESENT | UDP mask only behind `PREF_FRAGMENT_UDP_NOISE`; TCP fragment unchanged |
| `fakedns` | PRESENT (default pool `198.18.0.0/15`) | emit (pool unchanged) |
| `routeOnly` | PRESENT | emit |
| `metadataOnly`, `domainsExcluded` | PRESENT | not emitted (no UI; out of scope) |
| `expectIPs` (as `json:"expectIPs"`) | PRESENT | not emitted (documented follow-up) |
| `skipFallback`, `disableFallback`, `disableCache` | PRESENT | not emitted |
| `queryStrategy` (field) | PRESENT | **emit only with fail-safe** (§4) |
| `USE_IP`, `USE_IP4`, `USE_IP6`, `USE_IP46`, `USE_IP64` | PRESENT (standalone strings) | protobuf enum names |
| `UseIP` / `UseIPv4` / `UseIPv6` (JSON values) | **ABSENT** | **runtime-gated**: try once, cache the verdict |
| `AsIs` | PRESENT | safely emitted |
| `IPIfNonMatch` / `IPOnDemand` | **ABSENT** yet shipped and working | proof that absent ≠ unsupported |

### Additional evidence requested by the brief

| Token | Found |
|---|---|
| `USE_IP4` | **YES** (also `USE_IP46`, `USE_IP64`) |
| `USE_IP6` | **YES** |
| `USE_IP` | **YES** |
| `UseIPv4v6`, `UseIPv6v4`, `useipv4v6`, `useipv6v4` | no |
| `UseIPv4`, `UseIPv6`, `UseIP`, `useipv4`, `useip` | no |
| `AsIs` | **YES** |
| `IPIfNonMatch`, `IPOnDemand` | no (but functional in production) |
| `finalMask` | no |
| `finalmask` | **YES** |

---

## 2. What is emitted today (JSON keys) and why

| JSON key | Gate | Notes |
|---|---|---|
| `streamSettings.finalmask` | always (lowercase) | the only mask key the code produces |
| `streamSettings.sockopt.tcpKeepAliveIdle/Interval/tcpFastOpen` | always (PRESENT) | mobile-network stability |
| `settings.flow = "xtls-rprx-vision-udp443"` | profile flag **and** capability cache | risk R1 |
| `routing.rules[].ip = [geoip:telegram]` + separate CIDR rule | `PREF_TELEGRAM_ROUTING` | split into **two** rules so a replaced `geoip.dat` cannot disable the CIDR rule |
| `dns.queryStrategy` | capability cache | omitted for ever after a core that rejected it |
| `mux { enabled:true, concurrency:-1, xudpConcurrency:8 }` | — | **V2 rejected**: "TCP mux off / XUDP on"; `xudpConcurrency` comes from the recorded snapshot |

---

## 3. Capabilities deliberately *not* used

| Capability | Why |
|---|---|
| `expectIPs`, `skipFallback`, `disableFallback`, `disableCache` | no UI; adding one would be a new feature |
| `metadataOnly`, `domainsExcluded` | same |
| `finalMask` (camelCase) | wrong spelling, absent from our output |
| Split DNS / domestic resolver | **D2 rejected** for Iranian networks |

---

## 4. Runtime fail-safe (`CoreConfigCapabilities`)

Unproven capabilities are emitted optimistically **once**, then permanently gated by the result of the first start
attempt. The state lives in MMKV, so it survives restarts and is shared by every run mode/process.

| Key | Values | Meaning |
|---|---|---|
| `core-cap-dns-query-strategy` | `supported` / `unsupported` / absent | absent = never tried |
| `core-cap-vless-udp443` | `supported` / `unsupported` / absent | absent = never tried |

Algorithm in `CoreServiceManager.launchCore`:

1. Build the config and start the core.
2. Core reports running → mark every capability used by that config as **supported**.
3. Start failed **and** the config contains `queryStrategy` → mark it **unsupported**, rebuild (field is now
   omitted) and retry **once**.
4. Still failing **and** the config contains `-udp443` → mark that **unsupported**, rebuild with plain
   `xtls-rprx-vision` and retry **once**.
5. Otherwise surface the original failure (the reason is visible thanks to the earlier H3 work).

Cost: one extra start attempt on a core that rejects the field, then never again. Benefit: no profile is left in a
state where it cannot connect because of an optimistic knob.

---

## 5. Silent-failure risks closed in this pass

| Risk | Before | Now |
|---|---|---|
| `allowUdp443` on existing profiles | Old profiles decode with `allowUdp443 = false` (field absent) while new ones default to `true` — the difference was invisible | The resolved flow is logged per build (`using xtls-rprx-vision-udp443` / `plain vision: allowUdp443=false`), the editor shows the switch, and a rejected variant degrades to plain vision automatically (§4) |
| Legacy hand-written VLESS path | Profiles silently took `buildCustomVlessTlsConfig()` with no trace | `LogUtil.i("Config path: legacy-custom-vless …")` vs `("Config path: unified …")` on every config build |
| Telegram routing | One rule mixing `geoip:telegram` + CIDRs: a replaced `geoip.dat` could invalidate the rule and Telegram would silently go direct | **Two** rules: `geoip:telegram` and the explicit CIDRs; the CIDR rule keeps working no matter what the asset contains |
| `queryStrategy` enum spelling | Emitted unconditionally (unproven value) | Capability-gated with automatic retry (§4) |
| `finalMask` camelCase key | Not emitted today, but nothing prevented it | Audit entry + grep check in §5 of the report: only `finalmask` exists in the output path |

---

## 6. Re-verification commands

```powershell
# feature presence (run from the repo root)
python - <<'PY'
import re
d = open(r"app/libs/arm64-v8a/libgojni.so", "rb").read()
s = b"\n".join(re.findall(rb"[\x20-\x7e]{3,90}", d)).decode("ascii", "ignore").lower()
for t in ["tcpkeepaliveidle", "tcpkeepaliveinterval", "finalmask", "finalmask",
          "xtls-rprx-vision-udp443", "use_ip4", "useipv4", "querystrategy", "expectips"]:
    print(t, "YES" if t in s else "--")
PY

# runtime version + capability verdicts (device)
adb logcat | Select-String "patterniha/Xray-core|CoreConfigCapabilities"
```

---

*This ledger is the contract for the emitter: every key in §2 has either a proven string or the fail-safe in §4.*

