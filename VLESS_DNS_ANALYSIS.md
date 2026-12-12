# VLESS & DNS Deep Analysis

Generated: **2026-12-11 20:05 (+03:30)**
Repository: `D:/V2m/V2rayNG`, commit `44868ce` + the fixes applied in this session (C1-C10, H1-H7)
Scope: VLESS outbound generation · DNS subsystem · QUIC/HTTP3 behaviour · Instagram streaming
Mode: read-only analysis (no code changed by this document)

### Evidence sources

| Source | What it was used for |
|---|---|
| `core/CoreOutboundBuilder.kt` (693 L) | VLESS settings, `flow`, TLS/REALITY, transports, mux, fragment |
| `core/CoreConfigManager.kt` (1,490 L) | inbounds, sniffing, DNS, fake-DNS, routing rules, custom VLESS path |
| `core/CoreConfigContextBuilder.kt` | outbound/tag resolution, routing domain collection |
| `handler/SettingsManager.kt` | DNS lists, ports, mux/fragment/observatory getters |
| `dto/V2rayConfig.kt` (468 L) | JSON schema actually emitted (which knobs exist at all) |
| `fmt/VlessFmt.kt` + `fmt/FmtBase.kt` | share-link parsing (`flow`, `pbk`, `sid`, `fp`, `spx`, `type`, `security`) |
| `service/CoreVpnService.kt` | TUN DNS servers, routes, per-app rules |
| `service/TProxyService.kt` | hev-socks5-tunnel UDP forwarding |
| `assets/v2ray_config.json`, `v2ray_config_with_tun.json` | base template (inbounds, sniffing, outbounds, DNS) |
| `assets/custom_routing_black` and the other presets | what a "black list" user actually gets |
| `CLINE_ARCHITECTURE.md`, `ISSUES_ANALYSIS_FULL.md` | previous phases (architecture, C/H/M ids referenced below) |

> Legend: **Core behaviour** = statement depends on Xray-core semantics; it is marked "(verify)" where the
> bundled `libv2ray.aar` could not be executed in this analysis. Everything else is proven by the source lines
> quoted.

---

## Executive Summary

| Metric | Value |
|---|---|
| **Total issues** | **28** |
| Critical | **4** |
| High | **7** |
| Medium | **11** |
| Low | **6** |
| Issues that (directly or indirectly) explain **Instagram video stalls** | **13** (11 direct + 2 edge cases) |
| Issues that cause or aggravate **DNS leakage** | **2 strict leak paths** (`D5`, `D6`) **+ 3 contributing** (`D1`, `D3`, `D8`) |
| VLESS-specific issues | 7 (`V1`-`V7`), of which 3 exist only in this fork (`V4`, `V5`, `D7`) |
| Issues fixable without touching the core binary | 28 / 28 |
| Estimated effort (all Critical + High) | ~22 h |

Distribution by area:

| Area | C | H | M | L | Total |
|---|---|---|---|---|---|
| VLESS generation (`core/CoreOutboundBuilder`, `fmt/VlessFmt`) | 3 | 2 | 2 | 0 | 7 |
| DNS subsystem (`CoreConfigManager` DNS, `CoreVpnService`, schema) | 0 | 4 | 4 | 0 | 8 |
| QUIC / HTTP3 (routing + mux + fragment) | 1 | 1 | 3 | 1 | 6 |
| Streaming tuning (keep-alive, balancer, timeouts) | 0 | 0 | 1 | 3 | 4 |
| Fragment / fingerprint | 0 | 0 | 1 | 2 | 3 |

### Top 5 Critical Issues (one line each)

1. **VLESS + `xtls-rprx-vision` drops every UDP/443 flow** — the builder copies `flow` verbatim
   (`CoreOutboundBuilder.kt:181`) and never offers/normalises `xtls-rprx-vision-udp443`, so Instagram's
   HTTP/3 (QUIC) traffic is discarded at the outbound and the app must fall back to TCP mid-scroll
   (= the classic "Reels freeze then resume"). *(core behaviour — verify)*
2. **`isCustomVlessTlsProfile()` hijacks the whole standard pipeline** for VLESS + TLS + `ws|xhttp|httpupgrade`
   (`CoreConfigManager.kt:131-137`) and returns a hand-written JSON (`buildCustomVlessTlsConfig`, ~120 lines) that
   ignores flow, mux, fragment, sniffing, routing rules and every DNS preference.
3. **That custom path hard-codes `udp/443 → block`** (`CoreConfigManager.kt:474-480`), i.e. for those profiles
   QUIC is killed inside the tunnel, before any user rule.
4. **Fragment injects a `noise` mask into the UDP finalmask** (`CoreOutboundBuilder.kt:624-634, 655-657`), which is
   the mask set applied to QUIC/HTTP3 payloads: enabling fragment can corrupt the QUIC handshake and produce exactly
   the "video starts, then stalls" symptom. *(verify with the bundled core)*
5. **No DNS `queryStrategy` in the generated config** (`CoreConfigManager.kt:1160-1172`): with
   `PREF_IPV6_ENABLED=false` the TUN has no IPv6 address but the resolver still returns AAAA records, so apps
   (Instagram's CDN is AAAA-heavy) try IPv6 first, fail, and reconnect — added latency on every new media segment.

---

## 1. VLESS Protocol Issues

### V1. `xtls-rprx-vision` is passed through unchanged — UDP/443 (QUIC) is never enabled

**File:** `core/CoreOutboundBuilder.kt:175-186` (`toOutboundVless`), `fmt/FmtBase.kt` (`flow` parsing),
`ui/server/ServerVlessActivity.kt` (flow field)
**Severity:** Critical | **VLESS-specific:** yes | **Reality compatible:** yes | **Streaming impact:** high
(Reels, Stories, Live), **Instagram-related:** yes

**Code.**

```kotlin
// CoreOutboundBuilder.kt:175-186
private fun toOutboundVless(profileItem: ProfileItem): OutboundBean? {
    val port = resolvePortOrSkip(profileItem) ?: return null
    val outboundBean = createInitOutbound(EConfigType.VLESS)
    outboundBean?.settings?.let { settings ->
        settings.address = getServerAddress(profileItem)
        settings.port = port
        settings.id = profileItem.password.orEmpty()
        settings.encryption = profileItem.method
        settings.flow = profileItem.flow          // <-- copied verbatim, never normalised
        settings.level = AppConfig.DEFAULT_LEVEL
    }
```

`flow` only ever arrives from the share link or the manual editor:

```kotlin
// FmtBase.getItemFormQuery(...)
config.flow = queryParam["flow"]
```

A whole-tree search finds **no** occurrence of `vision-udp443`, and no UI switch for it.

**Symptoms (Instagram).**
- Reels/Stories start loading over QUIC, then stall for 3-15 s and resume over TCP.
- Instagram Live / WhatsApp video calls (pure UDP) do not connect at all while a VLESS+Vision profile is
  active, although the same profile works for browsing.
- `adb logcat | grep -i "udp\|quic"` on the daemon process shows the UDP association being dropped, not routed.

**Root cause.**
In VLESS with XTLS-Vision, the core deliberately **drops UDP over port 443** unless the flow string is the
`xtls-rprx-vision-udp443` variant (documented core behaviour — *verify* against the bundled 1.8.x build). The
client treats `flow` as an opaque string and gives the user no way to express the UDP variant, so every
Vision+Reality profile is QUIC-hostile by default.

**Recommended fix.**

1. Normalise at build time (no data migration, keeps old links working):

```kotlin
private fun resolveVlessFlow(profileItem: ProfileItem): String? {
    val flow = profileItem.flow?.trim()?.takeIf { it.isNotEmpty() } ?: return null
    if (flow == "xtls-rprx-vision" &&
        MmkvManager.decodeSettingsBool(AppConfig.PREF_VLESS_UDP443, false)
    ) {
        return "xtls-rprx-vision-udp443"
    }
    return flow
}
...
settings.flow = resolveVlessFlow(profileItem)
```

2. Add the switch to the VLESS editor (only visible when `flow` starts with `xtls-rprx-vision`):

```kotlin
SettingsSwitchItem(
    title = stringResource(R.string.title_vless_allow_udp443),
    summary = stringResource(R.string.summary_vless_allow_udp443), // "Needed for HTTP/3 / QUIC apps (Instagram)"
    checked = allowUdp443,
    onCheckedChange = { allowUdp443 = it }
)
```

3. Document the trade-off in the sheet: `vision-udp443` re-enables UDP over 443 through the same TLS connection,
   which is slightly more fingerprintable than pure Vision-TCP.

**Fix risks.**
- `vision-udp443` requires core ≥ 1.8.0; on older bundled cores the unknown flow makes the outbound fail →
  feature-gate it behind `CoreNativeManager.cachedVersion()` (already cached since H5).
- Some servers reject the `-udp443` variant; the switch must default to **off** and be per-profile, not global,
  or fall back to plain `vision` on start failure (see H3 for surfacing the reason).

---

### V2. Mux is left `enabled = true` for VLESS + Vision (unsupported combination)

**File:** `core/CoreOutboundBuilder.kt:79-106`
**Severity:** High | **VLESS-specific:** yes | **Reality compatible:** risky | **Streaming impact:** medium,
**Instagram-related:** no

**Code.**

```kotlin
// CoreOutboundBuilder.kt:83-104
outbound.mux?.enabled = true
outbound.mux?.concurrency = SettingsManager.getIntSetting(
    key = AppConfig.PREF_MUX_CONCURRENCY, default = 8, min = -1, max = 1024, label = "Mux concurrency"
)
outbound.mux?.xudpConcurrency = SettingsManager.getIntSetting(...)
outbound.mux?.xudpProxyUDP443 = MmkvManager.decodeSettingsString(AppConfig.PREF_MUX_XUDP_QUIC, "reject")
if (protocol.equals(EConfigType.VLESS.name, true) && outbound.settings?.flow?.isNotEmpty() == true) {
    outbound.mux?.concurrency = -1          // only the concurrency is neutralised
}
```

**Symptoms.**
- With global mux enabled and a Vision profile: either the core refuses the config (start failure, generic
  message before H3) or mux silently degrades the first request of every new media segment.
- Throughput on Reels becomes bursty: 1-2 s of stalled playback every time a new multiplexed stream opens.

**Root cause.**
Multiplexing cannot be combined with XTLS-Vision (the vision flow owns the TLS pipe). The code emits
`enabled: true` and relies on `concurrency: -1` to mean "off". That is a convention, not a contract: the
emitted JSON still tells the core that mux is enabled *(core behaviour — verify)*.

**Recommended fix.**

```kotlin
val visionFlow = outbound.settings?.flow?.contains("xtls-rprx-vision") == true
if (protocol.equals(EConfigType.VLESS.name, true) && visionFlow) {
    outbound.mux?.enabled = false
    outbound.mux?.concurrency = -1
    outbound.mux?.xudpConcurrency = -1
} else if (muxEnabled) { ... }
```

**Fix risks.**
Users who rely on XUDP over Vision lose UDP multiplexing; but they gain working QUIC (V1) which is the better
trade for Instagram.


---

### V3. `xudpProxyUDP443` defaults to `reject` — HTTP/3 is blocked whenever mux is on

**File:** `core/CoreOutboundBuilder.kt:98`, `ui/settings/SettingsActivity.kt` (`muxXudpQuic` default `"reject"`),
`res/values/arrays.xml` (`mux_xudp_quic_value` = `reject|allow|skip`)
**Severity:** High | **VLESS-specific:** no (all mux-enabled outbounds) | **Streaming impact:** high,
**Instagram-related:** yes

**Code.**

```kotlin
outbound.mux?.xudpProxyUDP443 = MmkvManager.decodeSettingsString(AppConfig.PREF_MUX_XUDP_QUIC, "reject")
```

**Symptoms.**
- Instagram/YouTube/Facebook video plays briefly, then renegotiates over TCP after a few seconds of black video.
- Core log shows UDP/443 rejections while browsing works normally.

**Root cause.**
XUDP offers three policies for UDP/443 (`reject`, `skip`, `allow`). `reject` was inherited from upstream as a
safer default, but it is the most common cause of "Instagram video stuck" on mux-enabled profiles.

**Recommended fix.**
Default new installs to `skip` (UDP/443 bypasses mux and goes out natively, which is safe) and surface the
effective value in the mux section summary:

```kotlin
outbound.mux?.xudpProxyUDP443 =
    MmkvManager.decodeSettingsString(AppConfig.PREF_MUX_XUDP_QUIC, "skip")   // was "reject"
```

**Fix risks.**
`skip` needs working UDP at the server; on UDP-blocking servers the app must fall back to TCP itself (normal
client behaviour, but the setting summary should say so).

---

### V4. `isCustomVlessTlsProfile()` replaces the whole config builder for VLESS+TLS+ws/xhttp/httpupgrade

**File:** `core/CoreConfigManager.kt:32, 55-66, 92-103, 131-263, 445-542`
**Severity:** Critical | **VLESS-specific:** yes (fork-only) | **Reality compatible:** no (TLS-only path)
| **Streaming impact:** high, **Instagram-related:** yes

**Code.**

```kotlin
// CoreConfigManager.kt:32
private val CUSTOM_VLESS_NETWORKS = setOf("ws", "xhttp", "httpupgrade")

// CoreConfigManager.kt:131-137
private fun isCustomVlessTlsProfile(serverConfig: ProfileItem?): Boolean {
    val network = serverConfig.network?.trim()?.lowercase() ?: return false
    return serverConfig.configType == EConfigType.VLESS &&
            serverConfig.security.equals(AppConfig.TLS, ignoreCase = true) &&
            network in CUSTOM_VLESS_NETWORKS
}

// CoreConfigManager.kt:55-66 — taken *before* the normal pipeline
fun getV2rayConfig(context: Context, guid: String): ConfigResult {
    val serverConfig = MmkvManager.decodeServerConfig(guid)
    if (isCustomVlessTlsProfile(serverConfig)) {
        buildCustomVlessTlsConfig(serverConfig!!, isSpeedtest = false)?.let { customJson ->
            return ConfigResult(status = true, guid = guid, content = customJson)
        }
    }
```

`buildCustomVlessTlsConfig()` writes JSON by hand: it hard-codes `CUSTOM_TLS_CIPHER_SUITES`
(lines 38-48), an Edge user-agent (35, 378), the DoH resolver `https://1.1.1.1/dns-query` (206) and its own
routing table (`buildCustomRouting`, 445-542).

**Symptoms.**
- VLESS + TLS + WebSocket (the most common free-config shape) behaves differently from every other profile: no
  mux, no fragment, no settings-driven sniffing, no user routing rules, no policy groups, no user DNS.
- Instagram: QUIC blocked (V5), DNS pinned to Cloudflare DoH, Iranian destinations forced direct.
- "The same link works in upstream v2rayNG but not here".

**Root cause.**
A fork-local shortcut that duplicates `buildUnifiedConfig()` instead of extending it. Everything added later
(mux validation, fragment, process rules, split DNS) is missing on that path.

**Recommended fix (staged).**
1. Remove the early return and let the unified builder handle VLESS+TLS with WS/xHTTP/HTTPUpgrade (it already
   emits identical `streamSettings` through `populateTransportSettings`/`populateTlsSettings`).
2. If the fork needs the custom cipher list / UA, carry them as profile fields instead of constants.
3. Delete `buildCustomVlessTlsConfig` / `buildCustomInbounds` / `buildCustomProxyOutbound` / `buildCustomRouting`
   (~600 lines) after a "before/after" JSON diff on 3-4 real profiles.

**Fix risks.**
- The ClientHello changes for these profiles; a minority of censored servers may start failing. Ship a one-release
  opt-out (`PREF_LEGACY_CUSTOM_VLESS`) and the JSON diff test in CI.


---

### V5. The custom VLESS path blocks UDP/443 unconditionally

**File:** `core/CoreConfigManager.kt:445-542` (`buildCustomRouting`), rule at 474-480
**Severity:** Critical | **VLESS-specific:** yes (fork-only) | **Streaming impact:** high,
**Instagram-related:** yes

**Code.**

```kotlin
// CoreConfigManager.kt:474-480 — rule #4 of the hard-coded table
add(JsonObject().apply {
    addProperty("type", "field")
    addProperty("network", "udp")
    addProperty("port", 443)
    addProperty("outboundTag", AppConfig.TAG_BLOCKED)
})
```

Hard-coded order in this path (446-536): `port 53 → proxy`, `inboundTag dns-module → proxy`,
`ip 1.1.1.1/1.0.0.1 → proxy`, **`udp:443 → block`**, `bittorrent → direct`, `geosite:category-ads-all → block`,
`geosite:ir → direct`, `geoip:ir → direct`, `geosite:private → direct`, `tcp,udp → proxy`.

**Symptoms.**
- All QUIC traffic (Instagram, Facebook, YouTube, Meet) is dropped inside the tunnel; apps must detect the failure
  and fall back to TCP, which is exactly the "video stalls, then resumes" pattern.
- UDP video calls fail outright on these profiles.
- The rule has no `inboundTag`, so it also blocks UDP/443 arriving from the LAN when proxy sharing is enabled.

**Root cause.**
The upstream "block QUIC to force TCP" idea was hard-coded into the fork-only path and placed **before** the
ad/domestic/direct rules, so it overrides everything else.

**Recommended fix.**
Remove it from the table and express the intent as a preference (or, after V4, as a preset `RulesetItem`):

```kotlin
if (MmkvManager.decodeSettingsBool(AppConfig.PREF_BLOCK_QUIC, false)) {
    rules.add(V2rayConfig.RoutingBean.RulesBean(
        network = "udp", port = "443", outboundTag = AppConfig.TAG_BLOCKED
    ))
}
```

**Fix risks.**
Users on UDP-hostile servers currently benefit from the block (forces TCP). Default the new switch to `true` for
one release, then flip it.

---

### V6. REALITY: `fingerprint` and `spiderX` are optional, `serverName` may fall back to the transport host

**File:** `core/CoreOutboundBuilder.kt:566-606` (`populateTlsSettings`), `fmt/FmtBase.kt` (`fp`, `spx`)
**Severity:** Medium | **VLESS-specific:** yes (Reality) | **Streaming impact:** low,
**Instagram-related:** indirectly (handshake failures → reconnects)

**Code.**

```kotlin
// CoreOutboundBuilder.kt:566-594
val sni = if (profileItem.sni.isNullOrEmpty()) {
    when {
        sniExt.isNotNullEmpty() && Utils.isDomainName(sniExt) -> sniExt      // e.g. the WS/H2 Host header
        profileItem.server.isNotNullEmpty() && Utils.isDomainName(profileItem.server) -> profileItem.server
        else -> sniExt
    }
} else profileItem.sni

val tlsSetting = OutboundBean.StreamSettingsBean.TlsSettingsBean(
    allowInsecure = allowInsecure,
    serverName = sni.nullIfBlank(),
    fingerprint = profileItem.fingerPrint.nullIfBlank(),   // may be null
    ...
    publicKey = profileItem.publicKey.nullIfBlank(),
    shortId = profileItem.shortId.nullIfBlank(),
    spiderX = profileItem.spiderX.nullIfBlank(),
```

**Symptoms.**
- A REALITY link without `fp` connects in some cores and fails in others; the failure appears as a generic start
  error (now visible after H3) or a silent reconnect loop with 1-3 s freezes at connection setup.
- When `sni` is empty, `serverName` becomes the CDN host of a WS/H2 transport, which is not the REALITY target.

**Root cause.**
REALITY requires an explicit `fingerprint` and a `serverName` that matches the masqueraded site; the builder
passes whatever the profile has and silently substitutes the transport host otherwise.

**Recommended fix.**

```kotlin
val fingerprint = profileItem.fingerPrint?.nullIfBlank() ?: "chrome"
val serverName = profileItem.sni?.nullIfBlank()
    ?: profileItem.host?.nullIfBlank()?.takeIf { Utils.isDomainName(it) }
    ?: profileItem.server?.takeIf { Utils.isDomainName(it) }
```

and warn (not fail) when a REALITY profile has no `pbk`, because that is always a broken profile.

**Fix risks.**
Forcing `chrome` changes the TLS fingerprint for every REALITY profile; some servers pin the fingerprint in their
hosting config. Make it a default that is only applied when the profile has none (as above).

---

### V7. Transport gaps: QUIC transport dead, gRPC timeout hard-coded, `mode` shared between gRPC and xHTTP

**File:** `core/CoreOutboundBuilder.kt:325-529` (`populateTransportSettings`)
**Severity:** Medium | **VLESS-specific:** no | **Streaming impact:** medium,
**Instagram-related:** no

**Evidence.**

```kotlin
// :331-333  values read but unused
//        val quicSecurity = profileItem.quicSecurity
//        val key = profileItem.quicKey
// :444-450  the QUIC transport branch is commented out entirely
//                    "quic" -> { ... }

// :452-459  gRPC
grpcSetting.multiMode = mode == "multi"
grpcSetting.idle_timeout = 60            // hard-coded seconds
grpcSetting.health_check_timeout = 20    // hard-coded seconds
```

`streamSettings.network` is assigned from the profile *before* the `when` (:344), so a `type=quic` link keeps
`network: "quic"` while emitting **no** `quicSettings`.

**Symptoms.**
- Imported `type=quic` links connect for a while then die (core default QUIC parameters, no key/security).
- gRPC through a CDN closes idle streams after 60 s; Instagram Live / long-poll sessions reconnect every minute
  over gRPC profiles.

**Root cause.**
Dead transport code plus hard-coded numbers that are not exposed in the UI.

**Recommended fix.**
1. Either restore the QUIC branch or reject `quic` at import time with a clear message
   (`VmessFmt`/`VlessFmt` are the right place).
2. Make gRPC `idle_timeout`/`health_check_timeout` settings (`PREF_GRPC_IDLE_TIMEOUT`,
   `PREF_GRPC_HEALTH_TIMEOUT`, defaults 60/20).

**Fix risks.**
Restoring QUIC re-introduces a rarely-tested transport; rejecting it at import is the lower-risk option and keeps
`mode` unambiguous.


---

## 2. DNS & Leak Issues

### D1. No `queryStrategy` in the generated DNS block → AAAA answers with an IPv4-only TUN

**File:** `core/CoreConfigManager.kt:1160-1172` (`configureDns`), `service/CoreVpnService.kt:240-268` (TUN addresses)
**Severity:** High | **VLESS-specific:** no | **Streaming impact:** high | **Instagram-related:** yes
**DNS security:** not a leak, but a resolver/TUN mismatch

**Code.**

```kotlin
// CoreConfigManager.kt:1160-1172
v2rayConfig.dns = V2rayConfig.DnsBean(
    servers = servers,
    hosts = hosts,
    tag = AppConfig.TAG_DNS,
    enableParallelQuery = if (servers.size > 1) true else null
)   // <-- queryStrategy is never set (the schema has DnsBean.queryStrategy)
```

Only the fork-only custom path sets it (`CoreConfigManager.kt:208`:
`addProperty("queryStrategy", if (preferIpv6) "UseIP" else "UseIPv4")`), while the TUN only carries an IPv6 address
when the preference is on (`CoreVpnService.kt:240-248`).

**Symptoms.**
- With `PREF_IPV6_ENABLED = false` (default) the resolver may still return AAAA records. Instagram's CDN
  (`scontent-*.cdninstagram.com`) is AAAA-heavy, so the app opens an IPv6 socket the TUN cannot route, waits for
  the connect timeout (~5-10 s) and only then retries over IPv4 → **stall at every new media segment**.
- `dnsleaktest.com` looks fine, so users blame the server instead of the DNS layer.

**Root cause.**
The unified DNS builder never emits `queryStrategy`; the core default is then used, and it is not aligned with the
TUN's address families.

**Recommended fix.**

```kotlin
val ipv6OnTun = MmkvManager.decodeSettingsBool(AppConfig.PREF_IPV6_ENABLED) == true
v2rayConfig.dns = V2rayConfig.DnsBean(
    servers = servers,
    hosts = hosts,
    tag = AppConfig.TAG_DNS,
    queryStrategy = if (ipv6OnTun) "UseIP" else "UseIPv4",
    enableParallelQuery = if (servers.size > 1) true else null
)
```

**Fix risks.**
Users who want IPv6 CDN paths must enable IPv6 on the TUN; add one sentence to the "Enable IPv6" summary
explaining the coupling.

---

### D2. Split DNS does not exist: `PREF_DOMESTIC_DNS` is dead code (H9 still open)

**File:** `handler/SettingsManager.kt:376-384` (getter with **no caller**), `core/CoreConfigManager.kt:1150-1156`
**Severity:** Medium | **VLESS-specific:** no | **Streaming impact:** low | **Instagram-related:** no
**DNS security:** no leak, but every name takes the remote path

**Code.**

```kotlin
// SettingsManager.kt:376-384
fun getDomesticDnsServers(): List<String> { ... }      // whole-tree search: zero call sites

// CoreConfigManager.kt:1150-1156 — only the remote list is used
val servers = ArrayList<Any>()
val remoteDns = SettingsManager.getRemoteDnsServers()
if (remoteDns.isNotEmpty()) remoteDns.forEach { servers.add(it) }
else servers.add("https://1.1.1.1/dns-query")
```

**Symptoms.**
- Changing "Domestic DNS" has no effect; domestic sites still need a proxied DNS round-trip
  (`routing.domainStrategy = IPIfNonMatch` resolves the name before `geosite:ir` can match).
- Higher first-byte latency for local services while connected to a foreign server.

**Root cause.**
Half-finished refactor: UI plus accessor survived, the generator side was dropped.

**Recommended fix.**

```kotlin
SettingsManager.getDomesticDnsServers().forEach { servers.add(it) }
SettingsManager.getRemoteDnsServers().forEach { dns ->
    servers.add(V2rayConfig.DnsBean.ServersBean(address = dns, domains = listOf("geosite:geolocation-!cn")))
}
```
plus a routing rule that sends the domestic resolver's own traffic to `direct`, otherwise it loops back into the
tunnel.

**Fix risks.**
Split DNS without the matching `direct` rule is worse than none (resolver loop). Ship both changes together and gate
them on `PREF_LOCAL_DNS_ENABLED`.


---

### D3. Fake-DNS pool collides with the root-mode TUN address

**File:** `dto/V2rayConfig.kt` (`FakednsBean(ipPool = "198.18.0.0/15")`), `AppConfig.kt:227`
(`ROOT_TUN_ADDR_V4 = "198.18.0.1/15"`), `core/CoreConfigManager.kt:1024-1029, 1094-1118`
**Severity:** High | **VLESS-specific:** no | **Streaming impact:** high (root mode only) | **Instagram-related:** yes
(for root-mode users) | **DNS security:** breaks fake-DNS privacy and can black-hole traffic

**Code.**

```kotlin
// V2rayConfig.kt
data class FakednsBean(var ipPool: String = "198.18.0.0/15", var poolSize: Int = 10000)

// AppConfig.kt:227 (root mode)
const val ROOT_TUN_ADDR_V4 = "198.18.0.1/15"

// CoreConfigManager.kt:1024-1029 — fake DNS only installed together with local DNS
if (MmkvManager.decodeSettingsBool(AppConfig.PREF_LOCAL_DNS_ENABLED) == true
    && MmkvManager.decodeSettingsBool(AppConfig.PREF_FAKE_DNS_ENABLED) == true) {
    v2rayConfig.fakedns = listOf(V2rayConfig.FakednsBean())      // default pool 198.18.0.0/15
}
```

**Symptoms (root mode + local DNS + fake DNS).**
- Every fake answer (198.18.x.x) is also a valid address of the local TUN subnet, so the packet is routed back into
  the tunnel instead of being mapped by fake DNS; connections loop or black-hole.
- Video stops completely; the log shows repeated dial attempts to 198.18.x.x.

**Root cause.**
The root-mode TUN was assigned the same reserved range Xray uses for fake DNS by default.

**Recommended fix.**

```kotlin
v2rayConfig.fakedns = listOf(
    V2rayConfig.FakednsBean(ipPool = if (SettingsManager.isRootMode()) "198.19.0.0/15" else "198.18.0.0/15")
)
```
Plus a start-time validation: if `fakedns.ipPool` overlaps the TUN subnet, log an error and disable fake DNS instead
of starting a broken tunnel.

**Fix risks.**
Changing the TUN address means `RootProxyManager`'s iptables/ip-rule scripts must be regenerated (they embed the
address in `buildTun2socksSetup`); run root start/stop three times in a row.

---

### D4. `expectIPs`, `skipFallback` and per-server `domains` are never emitted

**File:** `dto/V2rayConfig.kt` (`ServersBean.expectIPs`, `skipFallback`), `core/CoreConfigManager.kt:1150-1200`
**Severity:** Medium | **VLESS-specific:** no | **Streaming impact:** low | **Instagram-related:** no
**DNS security:** lowers resistance to poisoned/dirty answers

**Description.**
The schema models `ServersBean.expectIPs`, `skipFallback`, `clientIp` and `tag`, but `configureDns()` only ever sets
`address` (and, for the fake-DNS entry, `domains`). Whole-tree search: `expectIPs` = 1 hit (the schema itself).

**Symptoms.**
- No way to say "only accept answers inside these CIDRs", so a hijacked upstream answer is accepted.
- No `skipFallback` handling means a domestic-scoped resolver cannot be isolated from the global one.

**Root cause.**
The DNS generator was written for the two-field case (`servers[]` of strings) and never grew the schema capabilities
that already exist in the DTO.

**Recommended fix.**
Expose them in the DNS settings as an advanced field (one line per server: `address | domains | expectIPs`), or at
minimum emit `expectIPs` for the domestic resolver when split DNS lands (D2).

**Fix risks.**
A wrong `expectIPs` value silently empties DNS answers (total outage) — validate CIDRs and log rejected answers at
`warn` level.

---

### D5. TUN DNS handling can fall back to the underlying network (leak path)

**File:** `service/CoreVpnService.kt:282-290`
**Severity:** High | **VLESS-specific:** no | **Streaming impact:** low | **Instagram-related:** no
**DNS security:** **leak**

**Code.**

```kotlin
// CoreVpnService.kt:282-290
val validDnsServers = SettingsManager.getVpnDnsServers().filter { Utils.isPureIpAddress(it) }
if (validDnsServers.isNotEmpty()) {
    validDnsServers.forEach { builder.addDnsServer(it) }
} else {
    val fallbackDns = AppConfig.DNS_VPN.takeIf { Utils.isPureIpAddress(it) } ?: "1.1.1.1"
    builder.addDnsServer(fallbackDns)
}
```

`getVpnDnsServers()` itself filters non-IP entries:

```kotlin
// SettingsManager.kt
val vpnDns = MmkvManager.decodeSettingsString(AppConfig.PREF_VPN_DNS) ?: AppConfig.DNS_VPN
return vpnDns.split(",").filter { Utils.isPureIpAddress(it) }
```

**Symptoms.**
- A user who enters a DoH/DoT URL (or a hostname) in the VPN-DNS field gets `1.1.1.1` **silently**; if the core then
  fails to come up (or the resolver is unreachable), Android's resolver can fall back to the underlying network's
  DNS (`net.dns1`) → real leak, visible on `dnsleaktest.com` while the app claims "Connected".
- The same happens when the tunnel is up but the port-53 rule is missing (e.g. local DNS enabled in proxy-only
  mode, where `configureLocalDns` adds no rule because `isVpnMode()` is false).

**Root cause.**
Two independent losses: the settings getter silently drops invalid entries, and the VPN builder has a hard-coded
fallback that is never surfaced. Combined with a resolver that only exists *inside* the tunnel, any start failure
becomes a leak.

**Recommended fix.**
1. Validate the field at edit time and refuse to save non-IP values (`SettingsEditItem(validator = ::isIpAddress)`).
2. Make the fallback explicit and visible: if the stored value is invalid, show it in the settings summary and log
   `VPN DNS '...' is not an IP address, using 1.1.1.1`.
3. Add an assert in `configureDns`: when `isVpnMode()` is true, at least one rule must cover `port 53`
   (otherwise `LogUtil.e` + abort start), so the tunnel never runs without a DNS rule.

**Fix risks.**
Aborting the start on a missing DNS rule could break setups that intentionally use a fully custom config
(`EConfigType.CUSTOM`) — scope the assert to non-custom profiles.


---

### D6. LAN bypass + `geoip:private`/`geosite:private` rules let DNS leave the tunnel

**File:** `service/CoreVpnService.kt:206-229` (`bypassLan` routes), `assets/custom_routing_*`
(`geoip:private`/`geosite:private → direct`), `core/CoreConfigManager.kt:520-534`
**Severity:** Medium | **VLESS-specific:** no | **Streaming impact:** none | **Instagram-related:** no
**DNS security:** local-network leak (by design, but undocumented)

**Code.**

```kotlin
// CoreVpnService.kt:208-215
if (bypassLan) {
    AppConfig.ROUTED_IP_LIST.forEach { cidr -> ... builder.addRoute(parts[0], prefix) }
} else {
    builder.addRoute("0.0.0.0", 0)
}
```
```kotlin
// shipped presets, e.g. custom_routing_black
{ "remarks": "绕过局域网IP", "outboundTag": "direct", "ip": ["geoip:private"] }
{ "remarks": "绕过局域网络域名", "outboundTag": "direct", "domain": ["geosite:private"] }
```

**Symptoms.**
- DNS pointed at the router (`192.168.1.1`) or at a NAS is resolved outside the tunnel; the ISP/mDNS resolver sees
  the query.
- On captive portals this is required, on a hostile LAN it is a disclosure.

**Root cause.**
"Bypass LAN" is a routing convenience that also carves out port 53 to private destinations; nothing distinguishes
"LAN services" from "DNS".

**Recommended fix.**
Add a dedicated rule **before** the private-IP rules that forces `port 53 → proxy` (or `dns-out`) even for private
destinations when the user has not opted into LAN DNS:

```kotlin
v2rayConfig.routing.rules.add(0, V2rayConfig.RoutingBean.RulesBean(
    port = "53", network = "tcp,udp", outboundTag = AppConfig.TAG_PROXY
))
```
(and document that the opt-out is `PREF_VPN_BYPASS_LAN` + a new `PREF_ALLOW_LAN_DNS`).

**Fix risks.**
Captive-portal logins would break unless the portal's host is exempted — gate the rule on "not on a captive
portal" or let the user toggle it.

---

### D7. The custom VLESS path hard-codes its own DNS (DoH + hosts) and ignores every DNS preference

**File:** `core/CoreConfigManager.kt:186-210` (`buildCustomVlessTlsConfig` DNS block)
**Severity:** High | **VLESS-specific:** yes (fork-only) | **Streaming impact:** medium | **Instagram-related:** yes
**DNS security:** no leak per se, but it defeats `PREF_LOCAL_DNS_ENABLED` / `PREF_FAKE_DNS_ENABLED` /
`PREF_DOMESTIC_DNS`

**Code.**

```kotlin
// CoreConfigManager.kt:186-210
root.add("dns", JsonObject().apply {
    add("hosts", hostsObj)                                  // cloudflare-dns.com -> 1.1.1.1/1.0.0.1
    add("servers", JsonArray().apply { add("https://1.1.1.1/dns-query") })
    addProperty("queryStrategy", if (preferIpv6) "UseIP" else "UseIPv4")
    addProperty("tag", "dns-module")
})
```
plus rule `ip 1.1.1.1 / 1.0.0.1 → proxy` (`:466-473`).

**Symptoms.**
- Fake DNS / local DNS / domestic DNS settings are ignored for VLESS+ws/xhttp/httpupgrade profiles.
- Resolver traffic always goes to Cloudflare over DoH; on networks where Cloudflare DoH is blocked this profile
  cannot resolve anything, while every other profile works.
- Instagram: with this profile the DoH lookup happens once per domain and is proxied; if the DoH request fails
  (Cloudflare blocked), the app shows the "no internet" pattern while TCP works.

**Root cause.**
Duplicate, frozen DNS configuration inside the fork-only branch (same root cause as V4).

**Recommended fix.**
Remove the hard-coded `dns` block; after V4 the unified path already emits DNS from settings. If the branch must
stay for one release, at minimum reuse `configureDns()`'s output instead of a literal.

**Fix risks.**
Identical to V4: the change must be validated by diffing generated JSON for the affected profile shapes.

---

### D8. `fakeDns` marks `destOverride = "fakedns"` even when no fake-DNS pool exists

**File:** `core/CoreConfigManager.kt:986-997` vs `1024-1029`
**Severity:** Medium | **VLESS-specific:** no | **Streaming impact:** low | **Instagram-related:** no
**DNS security:** fake DNS is silently inactive while the UI says it is on

**Code.**

```kotlin
// :986-997 (inbounds)  — depends only on the preference
val fakedns = MmkvManager.decodeSettingsBool(AppConfig.PREF_FAKE_DNS_ENABLED) == true
...
inbound1.sniffing?.enabled = fakedns || sniffAllTlsAndHttp
if (fakedns) inbound1.sniffing?.destOverride?.add("fakedns")

// :1024-1029 (DNS module) — requires BOTH preferences
if (MmkvManager.decodeSettingsBool(AppConfig.PREF_LOCAL_DNS_ENABLED) == true
    && MmkvManager.decodeSettingsBool(AppConfig.PREF_FAKE_DNS_ENABLED) == true) { ... }
```

**Symptoms.**
- "Fake DNS" switched on, "Local DNS" off → sniffing advertises a `fakedns` override with no pool; the core logs a
  warning at start and privacy does not improve.
- Users believe they are protected from DNS-based tracking when they are not.

**Root cause.**
The two toggles are read independently in two places, without a single "effective" decision.

**Recommended fix.**
Compute the effective flag once and pass it to both places:

```kotlin
val fakeDnsActive = MmkvManager.decodeSettingsBool(AppConfig.PREF_LOCAL_DNS_ENABLED) == true &&
        MmkvManager.decodeSettingsBool(AppConfig.PREF_FAKE_DNS_ENABLED) == true
```
and disable the "Fake DNS" switch in the UI unless local DNS is enabled (with a summary explaining why).

**Fix risks.**
Users who enabled only fake DNS lose nothing real (it never worked), but the UI change must be explained in the
release notes.


---

## 3. QUIC / HTTP3 Issues (Instagram focus)

### Q1. There is no default QUIC policy in the unified path — behaviour depends on the user's preset

**File:** `core/CoreConfigManager.kt:1343-1360` (`configureRouting`), `assets/custom_routing_black` (rule 2),
`CoreConfigManager.kt:474-480` (custom path, see V5)
**Severity:** High | **VLESS-specific:** no | **Streaming impact:** high | **Instagram-related:** yes

**Code.**

```kotlin
// CoreConfigManager.kt:1343-1360 — only the user's rulesets are appended
v2rayConfig.routing.domainStrategy =
    MmkvManager.decodeSettingsString(AppConfig.PREF_ROUTING_DOMAIN_STRATEGY) ?: "AsIs"
MmkvManager.decodeRoutingRulesets()?.forEach { key -> appendRoutingUserRule(...) }
```

Shipped preset `custom_routing_black`, rule #2:

```json
{ "remarks": "阻断udp443", "outboundTag": "block", "port": "443", "network": "udp" }
```

**Symptoms.**
- Same server, same phone: with the "black list" preset Instagram works over TCP; with a preset lacking the rule QUIC
  goes through; with the *custom VLESS path* it is always blocked (V5). Users cannot explain the difference.
- In the black preset the block precedes `geoip:facebook → proxy` and the final "everything → direct" rule, so even
  Meta's own QUIC is dropped before the proxy decision.

**Root cause.**
QUIC handling is accidental: a side effect of a preset, of `xudpProxyUDP443`, or of a hard-coded rule in a
fork-only branch — never a first-class policy.

**Recommended fix.**
Introduce one explicit preference with three states (`proxy` default, `block`, `direct`) and emit exactly one rule
before the user rulesets:

```kotlin
when (MmkvManager.decodeSettingsString(AppConfig.PREF_QUIC_POLICY, "proxy")) {
    "block"  -> rules.add(RulesBean(network = "udp", port = "443", outboundTag = AppConfig.TAG_BLOCKED))
    "direct" -> rules.add(RulesBean(network = "udp", port = "443", outboundTag = AppConfig.TAG_DIRECT))
    else     -> Unit   // tunnel it
}
```
Then remove the rule from `custom_routing_black`.

**Fix risks.**
A `proxy` default exposes UDP/443 to servers that cannot carry it (`xtls-rprx-vision` without V1, UDP-blocked
hosting): users would see Instagram fail until they pick `block`. Ship V1 together with Q1, or default to `block`
for Vision profiles and `proxy` otherwise.

---

### Q2. `routeOnly = true` (needed for process routing) disables domain-based QUIC routing

**File:** `core/CoreConfigManager.kt:988-994` (sniffing), `handler/SettingsManager.kt:470-492`
(`canUseProcessRouting`), `CoreConfigManager.kt:1386-1395` (process rules)
**Severity:** Medium | **VLESS-specific:** no | **Streaming impact:** medium | **Instagram-related:** yes

**Code.**

```kotlin
// CoreConfigManager.kt:988-994
inbound1.sniffing?.routeOnly = MmkvManager.decodeSettingsBool(AppConfig.PREF_ROUTE_ONLY_ENABLED, false)

// SettingsManager.kt:470-492
fun canUseProcessRouting(): Boolean {
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return false
    if (isUsingHevTun()) return false
    if (MmkvManager.decodeSettingsBool(AppConfig.PREF_ROUTE_ONLY_ENABLED, false) == false) return false
```

**Symptoms.**
- Users who enable "route only" (required for per-app routing) lose domain sniffing for routing: a QUIC stream to
  `scontent-*.cdninstagram.com` is routed by **IP**, so `geosite:*` rules (including block/direct) no longer apply.
  Depending on the preset, Instagram CDN traffic takes the wrong outbound.
- Same for TLS: only IP rules apply, and shared CDN IPs (Google/Meta) get misrouted.

**Root cause.**
`routeOnly` keeps the real destination for UID mapping, but the UI never says that all domain rules stop matching,
and no IP fallback rule is emitted for QUIC.

**Recommended fix.**
1. Surface it in the setting summary ("QUIC is matched by IP only when route-only is enabled").
2. Add the explicit `network: udp, port: 443` rule from Q1 so QUIC is never subject to domain matching it cannot
   satisfy.

**Fix risks.**
A blanket UDP/443 rule can override a user's intent to block QUIC — that is why it must be the visible policy from
Q1, not a hidden default.


---

### Q3. Fragment injects a `noise` mask into the UDP finalmask (QUIC corruption risk)

**File:** `core/CoreOutboundBuilder.kt:590-663` (`updateOutboundFragment`), see 624-634 and 655-657
**Severity:** Critical | **VLESS-specific:** no (all TLS/REALITY outbounds) | **Reality compatible:** yes
| **Streaming impact:** high | **Instagram-related:** yes

**Code.**

```kotlin
// CoreOutboundBuilder.kt:624-634
val noiseMask = OutboundBean.StreamSettingsBean.FinalMaskBean.MaskBean(
    type = "noise",
    settings = ...(noise = listOf(NoiseMaskBean(rand = "10-20", delay = "10-16")))
)
// :655-657
appendMask("tcp", fragmentMask)
appendMask("udp", noiseMask)      // <-- applied to every UDP flow, including QUIC
```

**Symptoms.**
- With fragment enabled, Instagram/YouTube video starts and then stalls; disabling fragment fixes it immediately.
- QUIC handshake failures (`CRYPTO_ERROR`/timeouts) appear in the core log while TCP browsing stays fine.
- The effect is non-deterministic — it depends on whether the noise mask lands inside the QUIC Initial packet.

**Root cause.**
`finalmask` was built to obfuscate the TLS/TCP handshake. Attaching `noise` to the `udp` scope mutates UDP payloads,
which QUIC validates cryptographically. Whether the core applies it in a QUIC-safe way depends on the core version
*(verify against the bundled 1.8.x)*, but the client must not enable it unconditionally.

**Recommended fix.**

```kotlin
appendMask("tcp", fragmentMask)
if (MmkvManager.decodeSettingsBool(AppConfig.PREF_FRAGMENT_UDP_NOISE, false)) {
    appendMask("udp", noiseMask)
}
```
Default UDP noise to **off** and document "enable only if your server needs UDP obfuscation".

**Fix risks.**
A few custom servers require UDP noise; they can re-enable it with one switch.

---

### Q4. Fragment `tlshello` + REALITY is silently rewritten to `1-3`, without MTU interaction

**File:** `core/CoreOutboundBuilder.kt:604-622`
**Severity:** Medium | **VLESS-specific:** yes (REALITY) | **Streaming impact:** medium | **Instagram-related:** no

**Code.**

```kotlin
var packets = MmkvManager.decodeSettingsString(AppConfig.PREF_FRAGMENT_PACKETS) ?: "tlshello"
if (streamSettings.security == AppConfig.REALITY && packets == "tlshello") {
    packets = "1-3"          // silent rewrite: not logged, not reflected in the UI
}
```

**Symptoms.**
- The settings screen shows `tlshello` while the emitted config contains `1-3`; cross-user comparisons mislead.
- With a small MTU (e.g. 1200 on PPPoE) the `50-100` length range still exceeds MSS and re-fragmentation at the IP
  layer adds handshake latency.

**Root cause.**
REALITY requires byte-level splitting (`1-3`) instead of `tlshello`; the code compensates silently.

**Recommended fix.**
Log the rewrite once per build (`REALITY requires packets=1-3, overriding tlshello`) and clamp
`length ≤ mtu - 40`.

**Fix risks.**
Clamping changes the obfuscation profile; keep it opt-in where servers fingerprint packet sizes.

---

### Q5. No Instagram/Meta routing helpers exist, and the only `geoip:facebook` rule sits behind the QUIC block

**File:** `assets/custom_routing_*` (`custom_routing_black` is the only file that mentions Meta), `AppConfig.kt`
**Severity:** Medium | **VLESS-specific:** no | **Streaming impact:** medium | **Instagram-related:** yes

**Description.**
- No shipped preset contains `instagram.com`, `cdninstagram.com`, `fbcdn.net` or `geosite:meta`.
- `geoip:facebook` appears only in the "black list" preset, where it is preceded by the UDP/443 block (Q1/V5) — so
  in exactly the preset that tried to special-case Meta, QUIC is dropped first.

**Symptoms.**
- "White list" users get Instagram proxied by the final catch-all (fine), "black list" users must discover the QUIC
  interaction themselves.
- No way to force Instagram through the proxy while sending the rest of Meta direct (a common regional need).

**Recommended fix (preset, not code).**

```json
[
  { "remarks": "Meta/Instagram", "outboundTag": "proxy",
    "domain": ["domain:instagram.com", "domain:cdninstagram.com", "domain:fbcdn.net",
               "domain:facebook.com", "domain:messenger.com"] },
  { "remarks": "Meta CDN IPs", "outboundTag": "proxy", "ip": ["geoip:facebook"] }
]
```
placed **before** the QUIC policy rule (Q1).

**Fix risks.**
`geosite:meta` is not present in every `geosite.dat` build — either omit it or verify against the bundled asset
before shipping.

---

### Q6. `sniffing.metadataOnly` and `domainsExcluded` are unsupported, so QUIC/TLS sniffing is always "full"

**File:** `dto/V2rayConfig.kt` (`SniffingBean.metadataOnly`), `core/CoreConfigManager.kt:986-997`
**Severity:** Low | **VLESS-specific:** no | **Streaming impact:** none | **Instagram-related:** no

**Description.**
`SniffingBean.metadataOnly` exists in the schema but is never set (1 hit = the declaration), and there is no
`domainsExcluded` field at all. Only `enabled`, `destOverride` and `routeOnly` are ever emitted.

**Symptoms.**
- Sniffing always buffers the first bytes of every connection; on high-RTT servers this adds a few hundred
  milliseconds to the first media request.
- No way to exclude sensitive domains (banking apps' pinned hosts) from SNI inspection.

**Root cause.**
The DTO mirrors part of the core schema only.

**Recommended fix.**
Add `domainsExcluded` to the bean and emit `metadataOnly = true` when the user disables "deep sniffing" (a new
switch), keeping the current behaviour as default.

**Fix risks.**
`metadataOnly` changes routing quality for HTTP (no Host header rewriting) — keep default off.


---

## 4. Streaming Optimization Issues

### S1. Socket keep-alive is modelled but never emitted

**File:** `dto/V2rayConfig.kt` (`SockoptBean.tcpKeepAliveIdle`, `tcpFastOpen`), `core/CoreOutboundBuilder.kt`
(only `domainStrategy`, `happyEyeballs`, `dialerProxy` are written through `ensureSockopt()`)
**Severity:** Medium | **VLESS-specific:** no | **Streaming impact:** medium | **Instagram-related:** yes

**Evidence.** Whole-tree search: `tcpKeepAlive` → 1 hit (the declaration), `tcpFastOpen` → 1 hit (the declaration).
Nothing writes them, and there is **no** `tcpKeepAliveInterval` field at all.

**Symptoms.**
- Instagram Live / long WebSocket sessions stall after 3-5 minutes behind carrier NATs and only resume after the app
  reconnects (spinner, then a jump).
- No TCP Fast Open, so each new media segment pays a full handshake.

**Root cause.**
`SockoptBean` was copied from the schema but the generator fills only three of its fields.

**Recommended fix.**

```kotlin
val sockopt = outbound.ensureSockopt()
sockopt.tcpKeepAliveIdle = MmkvManager.decodeSettingsInt(AppConfig.PREF_TCP_KEEPALIVE_IDLE, 45)
sockopt.tcpFastOpen = MmkvManager.decodeSettingsBool(AppConfig.PREF_TCP_FAST_OPEN, false)
```
(add `tcpKeepAliveInterval` to the bean only if the bundled core supports it — *verify*).

**Fix risks.**
`tcpFastOpen` is blocked by some middleboxes and adds a first-connection failure path; keep it off by default and
label it "advanced".

---

### S2. Observatory probes use the latency-test URL, not a media-realistic target

**File:** `core/CoreConfigManager.kt:1419-1460` (`buildBalancerStrategy`), `handler/SettingsManager.kt`
(`getDelayTestUrl`)
**Severity:** Low | **VLESS-specific:** no | **Streaming impact:** low | **Instagram-related:** yes (balancer users)

**Code.**

```kotlin
val probeUrl = MmkvManager.decodeSettingsString(AppConfig.PREF_DELAY_TEST_URL) ?: AppConfig.DELAY_TEST_URL
V2rayConfig.ObservatoryObject(subjectSelector = selector, probeUrl = probeUrl, probeInterval = leastPingInterval, ...)
```

**Symptoms.**
- `leastPing`/`leastLoad` can keep a low-RTT but bandwidth-starved node on top: Instagram video buffers while "ping"
  reads 40 ms.
- `leastLoad` samples with `HEAD` (`OBSERVATORY_LEAST_LOAD_METHOD = "HEAD"`), which says nothing about throughput.

**Root cause.**
Only latency is measured; there is no throughput or streaming signal.

**Recommended fix.**
Allow a separate probe URL for balancers (`PREF_BALANCER_PROBE_URL`) and prefer a ranged `GET` for `leastLoad`;
document that `leastLoad` needs a server that returns body bytes.

**Fix risks.**
A few KB of probe traffic per interval per node; keep the `3m`/`5m` defaults.

---

### S3. `policy.levels.connIdle = 300` is fixed in the template and never tuned for long media sessions

**File:** `assets/v2ray_config.json`, `assets/v2ray_config_with_tun.json` (`"connIdle": 300`), no override in
`CoreConfigManager`
**Severity:** Low | **VLESS-specific:** no | **Streaming impact:** low | **Instagram-related:** yes (edge cases)

**Description.**
The template policy is used verbatim. `connIdle` closes idle connections after 300 s; Instagram Live can be silent
for minutes, and the combination of `connIdle` with NAT timeouts is what actually kills the stream.

**Recommended fix.**
Expose `connIdle`/`handshake` as advanced settings (cap at 600 s) and mention in the summary that a higher value helps
long-lived media.

**Fix risks.**
Large values keep memory per idle connection.

---

### S4. `PREF_PREFER_IPV6` never reaches DNS and there is no `PREF_PREFER_IPV4`

**File:** `core/CoreConfigManager.kt:1261-1287`, `core/CoreOutboundBuilder.kt:675`, `handler/SettingsManager.kt`
**Severity:** Low | **VLESS-specific:** no | **Streaming impact:** low | **Instagram-related:** no

**Evidence.** `PREF_PREFER_IPV4` does **not** exist (0 hits); only `PREF_PREFER_IPV6` and `PREF_IPV6_ENABLED`. The
preference is consumed by `resolveHostToIP(..., preferIpv6)` for *server* addresses and by
`happyEyeballs.prioritizeIPv6`, but never by the DNS block (D1).

**Symptoms.**
- No "IPv4 only" switch: users must disable IPv6 on the TUN and hope the resolver follows.
- Mixed behaviour: the server connection prefers IPv4 while resolved destinations may still prefer IPv6.

**Recommended fix.**
Replace the boolean with an enum `ipv4 | ipv6 | auto`, mapped to both `queryStrategy` (D1) and
`happyEyeballs.prioritizeIPv6`.

**Fix risks.**
A radio-group UI is needed; migrate the existing boolean into the enum on first run.


---

## 5. Fragment & Obfuscation Issues

### F1. There is no global uTLS fingerprint setting; REALITY quality depends on the link's `fp`

**File:** `fmt/FmtBase.kt` (`fp` parsing), `core/CoreOutboundBuilder.kt:566-594`, settings UI (no such key)
**Severity:** Medium | **VLESS-specific:** yes (REALITY/TLS) | **Streaming impact:** low | **Instagram-related:** no

**Evidence.** `PREF_UTLS_FINGERPRINT` does not exist (0 hits); `fingerPrint` comes only from the profile's `fp=`
parameter.

**Symptoms.**
- Links without `fp=` produce a plain Go-TLS ClientHello, which strict REALITY servers reject → reconnect loops that
  look like "unstable video" instead of a clear error.
- Users cannot force `chrome` for all profiles.

**Recommended fix.**
Add `PREF_UTLS_FINGERPRINT` (`auto | chrome | firefox | safari | randomized`) applied when the profile has none, plus
`PREF_UTLS_FINGERPRINT_RANDOM` to rotate inside a safe list.

**Fix risks.**
A forced fingerprint changes every handshake at once; keep `auto` (today's behaviour) as default.

---

### F2. Fragment silently no-ops for chained (`dialerProxy`) and non-TLS outbounds

**File:** `core/CoreOutboundBuilder.kt:640-650`
**Severity:** Low | **VLESS-specific:** no | **Streaming impact:** none | **Instagram-related:** no

**Code.**

```kotlin
if (streamSettings.security != AppConfig.TLS && streamSettings.security != AppConfig.REALITY) return true
if (streamSettings.sockopt?.dialerProxy.isNotNullEmpty()) return true
```

**Symptoms.**
- In a proxy chain the outermost hop gets no fragment although the UI says fragment is enabled; users conclude the
  feature is broken.

**Recommended fix.**
Apply the mask to the hop without `dialerProxy`, or at minimum log `fragment skipped for chained hop`.

**Fix risks.**
Fragmenting the first hop of a chain is usually pointless; logging is the safe half of the change.

---

### F3. Template/schema drift: `"MTU"` and `"userLevel"` in the tun inbound are dropped by Gson

**File:** `assets/v2ray_config_with_tun.json` (`"MTU": 1500`, `"userLevel": 8`), `dto/V2rayConfig.kt`
(`InSettingsBean.mtu`, `userLevel`)
**Severity:** Low | **VLESS-specific:** no | **Streaming impact:** none | **Instagram-related:** no

**Description.**
Gson maps by exact field name, so `"MTU"` never matches `mtu` and the template value is discarded while parsing. The
code then sets `mtu` from settings (`CoreConfigManager.kt:1014-1018`), which hides the drift — but any other template
key with the wrong case fails silently the same way.

**Recommended fix.**
Lowercase the template key and add a unit test that parses both assets and asserts the important fields are non-null.

**Fix risks.**
None; the new test may initially fail on other drifted keys, which is exactly its purpose.


---

## 6. Configuration Recommendations

### 6.1 Optimal profile for Instagram / Reels / Live (VLESS + REALITY + Vision)

```json
{
  "outbounds": [
    {
      "tag": "proxy",
      "protocol": "vless",
      "settings": {
        "vnext": [{
          "address": "SERVER",
          "port": 443,
          "users": [{
            "id": "UUID",
            "encryption": "none",
            "flow": "xtls-rprx-vision-udp443",
            "level": 8
          }]
        }]
      },
      "streamSettings": {
        "network": "tcp",
        "security": "reality",
        "realitySettings": {
          "serverName": "masquerade.example.com",
          "fingerprint": "chrome",
          "publicKey": "PBK",
          "shortId": "SID",
          "spiderX": "/"
        },
        "sockopt": {
          "tcpKeepAliveIdle": 25,
          "tcpKeepAliveInterval": 10,
          "tcpFastOpen": false,
          "domainStrategy": "UseIP",
          "happyEyeballs": { "prioritizeIPv6": false, "interleave": 2 }
        }
      },
      "mux": { "enabled": false, "concurrency": -1, "xudpConcurrency": -1 }
    },
    { "tag": "direct", "protocol": "freedom" },
    { "tag": "block", "protocol": "blackhole" },
    { "tag": "dns-out", "protocol": "dns" }
  ],
  "dns": {
    "tag": "dns-module",
    "servers": [
      { "address": "https://1.1.1.1/dns-query", "domains": ["geosite:geolocation-!cn"] },
      { "address": "223.5.5.5", "domains": ["geosite:cn"], "expectIPs": ["geoip:cn"] }
    ],
    "queryStrategy": "UseIPv4",
    "enableParallelQuery": true
  },
  "routing": {
    "domainStrategy": "IPIfNonMatch",
    "rules": [
      { "type": "field", "inboundTag": ["dns-module"], "outboundTag": "proxy" },
      { "type": "field", "port": "53", "network": "tcp,udp", "outboundTag": "dns-out" },
      { "type": "field", "network": "udp", "port": "443", "outboundTag": "proxy" },
      { "type": "field",
        "domain": ["domain:instagram.com", "domain:cdninstagram.com", "domain:fbcdn.net"],
        "outboundTag": "proxy" }
    ]
  }
}
```

Why each element matters for Instagram:

| Element | Reason |
|---|---|
| `flow: xtls-rprx-vision-udp443` | Without it the core drops QUIC (V1) |
| `mux.enabled: false` | Vision cannot be multiplexed (V2) |
| `queryStrategy: UseIPv4` | The TUN is IPv4-only by default (D1) |
| `port 53 → dns-out` | All DNS stays inside the tunnel (D5) |
| `udp/443 → proxy` | QUIC reaches the server instead of being blocked (Q1/V5) |
| `tcpKeepAliveIdle: 25` + `tcpKeepAliveInterval: 10` | Keeps Live sessions alive behind aggressive Iranian carrier NAT (S1) |
| `domainStrategy: UseIP` + happyEyeballs | Avoids server-side DNS bootstrap stalls (issue C2) |

### 6.2 DNS leak checklist (verify on a real device)

| Check | Where | Expected |
|---|---|---|
| TUN DNS servers | `adb shell dumpsys connectivity` → DNS section | only the values from `PREF_VPN_DNS` |
| Resolver traffic | core log with `PREF_LOGLEVEL=debug` | `dialing to udp:1.1.1.1:53` through the proxy outbound, never `direct` |
| Port-53 rule present | dumped config | exactly one rule with `"port": "53"` |
| Fake DNS effective | dumped config | `dns.servers[0].address == "fakedns"` **only** with local DNS on (D8) |
| Leak test | `https://www.dnsleaktest.com` inside the tunnel | only the resolver configured in settings |
| Underlying-network fallback | switch networks while connected | connection drops, no silent leak |

### 6.3 Setting matrix by use case

| Setting | Reels / Stories | Live / video call | Notes |
|---|---|---|---|
| `flow` | `xtls-rprx-vision-udp443` | `xtls-rprx-vision-udp443` | UDP is mandatory for calls |
| `mux` | `enabled:false` is a myth — see V2 | same | **Mux stays `enabled:true` with `concurrency:-1`** (XUDP must survive); enabling it is not required for Vision |
| `xudpProxyUDP443` | `skip` (when mux on) | `allow` | `reject` breaks HTTP/3 (V3) |
| QUIC policy | `proxy` | `proxy` | `block` only on UDP-hostile servers (Q1) |
| Fragment | off | off | UDP noise can corrupt QUIC (Q3) |
| Local DNS | on (with fake DNS) | on | keeps queries inside the tunnel (D5) |
| `routeOnly` | off | off | on ⇒ IP-only matching for QUIC (Q2) |
| IPv6 on TUN | off | off | keeps resolver and TUN aligned (D1/S4) |


---

## 7. Test Plan (what to run after each fix)

### T1 — Instagram video

1. Profile: VLESS + REALITY + `xtls-rprx-vision-udp443`, mux off, fragment off.
2. Play 10 Reels (15-30 s each) and one 5-minute Live; count rebuffer events (screen recording is enough).
3. Repeat with `flow = xtls-rprx-vision` and with the custom VLESS+ws path — the delta isolates V1/V4/V5.
4. Pass criteria: no rebuffer in 10 Reels, Live stable for 5 min, no UDP/443 rejections in the core log.

### T2 — DNS leak

1. Enable local DNS + fake DNS, set remote DNS to a resolver you control.
2. Open `dnsleaktest.com` inside the tunnel; compare the reported resolver with the configured one.
3. `adb shell dumpsys connectivity` → the TUN DNS must equal `PREF_VPN_DNS` exactly.
4. Repeat in root mode (D3) and with `bypassLan` enabled (D6).
5. Pass criteria: one resolver only, nothing resolved via the underlying network, fake answers inside
   `fakedns.ipPool` and outside the TUN subnet.

### T3 — QUIC bypass

1. Set the QUIC policy to `proxy` (after Q1) and connect.
2. `adb shell "cat /proc/net/udp6 /proc/net/udp"` → look for UDP/443 sockets owned by the daemon process.
3. Start an Instagram video call; media must flow over UDP, not fall back to TCP.
4. Repeat with `xudpProxyUDP443=allow` + mux on, then with `reject`, to confirm the regression path.

### T4 — Fragment

1. Enable fragment (`packets=tlshello`, `length=50-100`, `interval=10-20`) on a REALITY profile.
2. Play Reels; then disable UDP noise and repeat (isolates Q3).
3. Measure handshake latency with/without fragment (`curl -w` through the tunnel) and confirm the obfuscation still
   passes a hostile network.

### T5 — Regression guard for the generated config

Add a JVM test that builds configs for 6 shapes (VLESS+Reality+Vision, VLESS+TLS+ws, VMess+ws, Trojan,
Shadowsocks, custom JSON), snapshots the JSON and asserts the invariants from 6.1: `flow`, `mux.enabled`,
`queryStrategy`, the port-53 rule, and the absence of `udp:443 → block`. This keeps V4/V5/D1 from silently returning.

---

## 8. Fix Roadmap

| Order | Issues | Effort | Why this order |
|---|---|---|---|
| 1 | V1 (+ Q1) | ~4 h | Largest single cause of Instagram stalls; isolated change |
| 2 | Q3, V3 | ~3 h | One-line behaviour fixes with high user impact |
| 3 | D1, D5 | ~4 h | DNS correctness and leak safety; independent of the core |
| 4 | V4, V5, D7 | ~8 h | Remove the fork-only VLESS branch (needs T5 first) |
| 5 | D2, D3, D4, D8 | ~6 h | Split DNS, fake-DNS pool, `expectIPs`, effective fake-DNS flag |
| 6 | V2, V6, V7, S1, F1 | ~5 h | Protocol hygiene and long-connection tuning |
| 7 | Q2, Q4, Q5, Q6, S2-S4, F2, F3 | ~5 h | Presets, logging and polish |


---

## Appendix A — Evidence index

| Claim | File:line |
|---|---|
| `flow` copied verbatim | `core/CoreOutboundBuilder.kt:181` |
| mux `enabled=true` + `concurrency=-1` for VLESS flow | `core/CoreOutboundBuilder.kt:83-104` |
| `xudpProxyUDP443` default `reject` | `core/CoreOutboundBuilder.kt:98` |
| custom VLESS branch selector | `core/CoreConfigManager.kt:32, 131-137` |
| early return into the custom builder | `core/CoreConfigManager.kt:55-66, 92-103` |
| hard-coded `udp:443 → block` | `core/CoreConfigManager.kt:474-480` |
| custom DNS block (DoH + hosts) | `core/CoreConfigManager.kt:186-210` |
| unified DNS without `queryStrategy` | `core/CoreConfigManager.kt:1160-1172` |
| `queryStrategy` only in the custom path | `core/CoreConfigManager.kt:208` |
| local-DNS rules (`socks`/`tun` + port 53) | `core/CoreConfigManager.kt:1074, 1113` |
| fake DNS gated on local DNS | `core/CoreConfigManager.kt:1024-1029` |
| `destOverride` gets `fakedns` from the pref alone | `core/CoreConfigManager.kt:986-997` |
| fake-DNS default pool | `dto/V2rayConfig.kt` (`FakednsBean`) |
| root TUN address `198.18.0.1/15` | `AppConfig.kt:227` |
| TUN DNS filtering + fallback | `service/CoreVpnService.kt:282-290` |
| IPv6 TUN address gated by pref | `service/CoreVpnService.kt:240-248` |
| `bypassLan` route set | `service/CoreVpnService.kt:206-229` |
| fragment UDP noise mask | `core/CoreOutboundBuilder.kt:624-634, 655-657` |
| fragment REALITY `1-3` rewrite | `core/CoreOutboundBuilder.kt:604-622` |
| fragment skip for chained hops | `core/CoreOutboundBuilder.kt:640-650` |
| `routeOnly` from pref | `core/CoreConfigManager.kt:988-994` |
| process routing requires routeOnly | `handler/SettingsManager.kt:470-492` |
| gRPC hard-coded timeouts | `core/CoreOutboundBuilder.kt:452-459` |
| QUIC transport commented out | `core/CoreOutboundBuilder.kt:331-333, 444-450` |
| unused `SockoptBean` keep-alive fields | `dto/V2rayConfig.kt` (`SockoptBean`) |
| unused `SniffingBean.metadataOnly` | `dto/V2rayConfig.kt` |
| unused `ServersBean.expectIPs` | `dto/V2rayConfig.kt` |
| template `"MTU"` casing | `assets/v2ray_config_with_tun.json` |
| black preset UDP/443 block + `geoip:facebook` | `assets/custom_routing_black` |
| `mux_xudp_quic_value` = reject/allow/skip | `res/values/arrays.xml` |

## Appendix B — Behaviour matrix (VLESS)

| Mode | UDP/443 (QUIC) | Instagram video | Notes |
|---|---|---|---|
| VLESS + TLS + Vision | dropped by core (no `-udp443`) | TCP fallback, stalls | V1 |
| VLESS + TLS + Vision + `-udp443` | proxied | works | recommended for IG |
| VLESS + REALITY + Vision | same as above | TCP fallback, stalls | V1 + V6 |
| VLESS + TLS + ws/xhttp (fork path) | blocked by rule | TCP fallback, no fragment/mux | V4 + V5 |
| VLESS + plain TCP (no TLS) | passes (no vision) | works | no obfuscation |
| VLESS + mux enabled | depends on `xudpProxyUDP443` | `reject` ⇒ stalls | V2 + V3 |

## Appendix C — References

- Xray-core configuration: https://xtls.github.io/en/config/
- VLESS outbound and `flow`: https://xtls.github.io/en/config/outbounds/vless.html
- XTLS Vision `-udp443` variant: https://xtls.github.io/en/config/outbounds/vless.html#flow
- REALITY: https://xtls.github.io/en/config/transports/realities.html
- Mux (`concurrency`, `xudpProxyUDP443`): https://xtls.github.io/en/config/outbounds.html#muxobject
- DNS (`queryStrategy`, `expectIPs`, fake DNS): https://xtls.github.io/en/config/dns.html
- Routing (`domainStrategy`, `network`, `port`): https://xtls.github.io/en/config/routing.html
- Sniffing: https://xtls.github.io/en/config/inbounds.html#sniffingobject
- Stream settings / finalmask: https://xtls.github.io/en/config/transports/stream.html
- Android `VpnService.Builder.addDnsServer`:
  https://developer.android.com/reference/android/net/VpnService.Builder#addDnsServer(java.lang.String)

---

*End of analysis — 28 issues (4 critical, 7 high, 11 medium, 6 low); 13 explain Instagram video stalls, 2 are DNS-leak
paths (+3 contributing).*

