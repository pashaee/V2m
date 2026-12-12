# CLINE Phase 3 — Medium fixes (V2m)

Input contract: **ME-01…ME-16** from `CLINE_ISSUES_AUDIT.md` §3. IDs stable.
No medium item may change a Critical/High behaviour; if it must, stop and re-open the higher item.

**Order = probability × user impact** (each entry lists its own test and dependency).

---

## ME-02 — De-duplicate imports (stable GUID instead of a random one)
**Med** (E5, رایج) · IMPORT/FMT · `handler/AngConfigManager.kt:294-301` · `util/Utils.kt:276-283`
**Root** every import mints `Utils.getUuid()`; `append=true` then duplicates the same node.
**Repro** import the same `vless://` twice → two identical rows, doubled test runs.
**Steps** derive the key from a canonical hash (`server|port|type|uuid|network|path`) or update the existing row on
collision; keep legacy random keys readable.
**Acceptance** second import of the same link leaves one row (and refreshes its delay/remarks only if changed).
**Blast radius** low (import path) · **Test** JVM import twice · **Deps** CR-01.

## ME-08 — Validate MTU and port values
**Med** (E5, رایج) · UI/STATE · `handler/SettingsManager.kt:518-520` · `core/CoreConfigManager.kt:1049-1056`
**Root** `getVpnMtu()` uses `Utils.parseInt` with no clamp; equal SOCKS/HTTP ports only log a warning.
**Repro** MTU 100 → "connected" but nothing loads.
**Steps** clamp MTU to 576..9000 in `getVpnMtu` and in the editor; refuse `httpPort == socksPort` when
`PREF_APPEND_HTTP_PROXY` is on; show the reason in the field.
**Acceptance** invalid values cannot be saved and an already-bad value is clamped at read time with a log line.
**Blast radius** low · **Test** JVM · **Deps** none.

## ME-15 — Detect daemon death while the UI is visible
**Med** (E5, رایج) · UI/STATE · `ui/main/MainRepository.kt:42-90` · `ui/main/MainViewModel.kt:88-143`
**Root** state arrives only via broadcasts; a dead daemon never sends `MSG_STATE_STOP`.
**Repro** `am force-stop` with the UI foreground → FAB still shows connected.
**Steps** on `onResume`, re-send the register message and wait for a bounded reply; if none, mark disconnected;
repeat every N seconds while visible (cheap, no VPN interaction).
**Acceptance** the UI flips to disconnected ≤5 s after daemon death without user action.
**Blast radius** low-medium · **Test** device · **Deps** HI-07 (service handle).

## ME-11 — Reuse one OkHttp client per profile of settings
**Med** (E5, رایج) · PERF · `util/HttpUtil.kt:154-156,265-280,316-320`
**Root** every request builds a new `OkHttpClient` (new pool + TLS).
**Repro** update 20 subscriptions → 20 handshakes (visible in a packet capture / `HttpUtil` timing logs).
**Steps** cache clients keyed by `(timeout, proxyPort, auth)`; evict on proxy change; keep per-request timeout via
`call.timeout()`.
**Acceptance** repeated calls reuse the pool; no behaviour change in redirects/auth.
**Blast radius** medium (all network paths) · **Test** JVM counting interceptor · **Deps** none.

## ME-16 — Do not fall back to a direct subscription fetch
**Med** (E5, رایج) · SUBSCRIPTION · `handler/AngConfigManager.kt:502-532`
**Root** a failed local-proxy attempt is retried **directly**, contacting the subscription host outside the tunnel.
**Repro** VPN off → "update subscription" → direct request in a proxy-less capture.
**Steps** allow the direct retry only for `https` with an explicit pref; otherwise return a clear "start the tunnel
first" failure; log which path was used.
**Acceptance** no subscription request leaves the device when the local proxy is unavailable and the opt-in is off.
**Blast radius** low · **Test** JVM fake transport · **Deps** HI-01.

## ME-06 — Recover corrupted stores explicitly
**Med** (E3, نادر) · STORAGE · `handler/MmkvManager.kt:54-70,168-171`
**Root** both recovery callbacks return `OnErrorRecover`, so a damaged store loads half-valid with no signal.
**Repro** truncate an mmkv file in a rooted emulator → profiles partially disappear silently.
**Steps** keep recover for `ASSET`, use discard-and-notify for `PROFILE_FULL_CONFIG`/`SUB`, and expose a one-time
"storage recovered: N items lost" message; never write the truncated view back automatically.
**Acceptance** corruption is reported and the remaining data is consistent.
**Blast radius** medium · **Test** device/emulator only · **Deps** HI-09 (same stores).

## ME-10 — Make `zipFromFolder` exception-safe
**Med** (E5, نادر) · STORAGE · `util/ZipUtil.kt:47-68`
**Root** one `closeEntry()` after the loop, no `use`, no atomic rename.
**Repro** backup with a failing file → partial zip left behind that still opens.
**Steps** `use {}` + per-file `closeEntry()` + write `.tmp` then rename; delete the tmp on failure.
**Acceptance** any failure leaves no zip and no leaked fd.
**Blast radius** low · **Test** JVM simulated IO error · **Deps** CR-03.

## ME-01 — Resolve UIDs across users / work profile
**Med** (E5, نادر) · ROUTING · `util/PackageUidResolver.kt:41-49` · `core/CoreConfigManager.kt:1555-1564`
**Root** `getPackageUid(pkg, 0)` only sees the calling user; work-profile apps are dropped or mapped to the wrong UID.
**Repro** work-profile browser + rule on its package → still proxied.
**Steps** enumerate users (`UserManager`) and use `getPackageUidAsUser`; keep the mapping per user; surface
unresolved packages in the editor instead of silently dropping the rule.
**Acceptance** the rule matches the work-profile app; unresolved packages are visible to the user.
**Blast radius** medium (routing) · **Test** JVM fake PM + device work profile · **Deps** none.

## ME-03 — Make CIDR / private-address checks dual-stack
**Med** (E5, نادر) · DNS · `util/Utils.kt:424-450,512-540` · `core/CoreConfigManager.kt:1524-1525`
**Root** `inetAddressToLong` + a 32-bit mask; IPv6 never matches private ranges.
**Repro** remote DNS `[fd00::1]` → no private-resolver warning; `http://[fd00::1]/sub` rejected as invalid.
**Steps** compare `InetAddress.address` byte arrays; add `fc00::/7`, `fe80::/10`, `::1`; keep the v4 fast path.
**Acceptance** both families classified correctly in DNS validation and URL checks.
**Blast radius** low · **Test** JVM table test (v4, v6, boundaries) · **Deps** none.

## ME-05 — Separate the fake-DNS pool from the root-mode TUN subnet
**Med** (E6, نادر) · ROOT · `AppConfig.kt:324` · `core/CoreConfigManager.kt:1072-1076`
**Root** `ROOT_TUN_ADDR_V4 = 198.18.0.1/15` overlaps the default fake-DNS pool `198.18.0.0/15`.
**Repro** root mode + local DNS + fake DNS → fake IPs route to the tun device, DNS stalls.
**Steps** move the root TUN to `198.19.0.1/16` (and update `RootProxyManager` scripts) or shrink the pool; add a
build/test assertion that the two ranges are disjoint.
**Acceptance** fake answers never fall inside the TUN subnet; root DNS works with fake DNS on.
**Blast radius** root mode only · **Test** JVM constant assertion + device root run · **Deps** none.

## ME-09 — Do not advertise an HTTP proxy without an HTTP inbound
**Med** (E5, نادر) · TUN/LIFECYCLE · `service/CoreVpnService.kt:300-307` · `core/CoreConfigManager.kt:1058-1060`
**Root** `setHttpProxy(...)` depends on `PREF_APPEND_HTTP_PROXY`, while the inbound is removed when local proxy is off.
**Repro** local proxy off + append HTTP proxy on → browsers time out.
**Steps** compute both from one predicate (e.g. `SettingsManager.isHttpInboundEnabled()`), used by both places.
**Acceptance** the platform proxy is set only when the port is actually listening.
**Blast radius** low · **Test** JVM predicate test · **Deps** none.

## ME-14 — Persist the "restart needed" flag
**Med** (E5, نادر) · UI/STATE · `handler/SettingsChangeManager.kt:92-120` · `ui/main/MainActivity.kt:85-92`
**Root** two `AtomicBoolean`s in process memory; process death loses the pending restart.
**Repro** change a runtime setting → kill the process from the settings screen → return → old config still active.
**Steps** write the flag into the settings store (same key namespace) and consume it like the in-memory one.
**Acceptance** the restart survives process death and is applied once.
**Blast radius** low · **Test** JVM · **Deps** none.

## ME-13 — Redact share links in logs
**Med** (E7, نادر) · SECURITY/IPC · `ui/UrlSchemeActivity.kt:69,77`
**Root** the full URI (with UUID/password) is logged twice at INFO.
**Repro** set log level to `info`, open a `vless://` link → credentials in logcat and in the in-app log.
**Steps** log only the scheme + host + a short hash; add a shared `LogUtil.redactUri()` helper and use it for every
URI that may carry credentials.
**Acceptance** no credential material appears in logs at any level.
**Blast radius** low · **Test** JVM redaction cases · **Deps** none.

## ME-12 — Protect the generated HEV config
**Med** (E7, low impact) · DIALER · `service/TProxyService.kt:49-54,84-87`
**Root** SOCKS credentials in cleartext in `files/hev-socks5-tunnel.yaml`.
**Repro** `adb shell run-as com.v2m.app cat files/hev-socks5-tunnel.yaml` on a debuggable/rooted device.
**Steps** best-effort `chmod 600`, delete the file in `stopTun2Socks()` and after `TProxyStartService` returns.
**Acceptance** the file does not exist after stop.
**Blast radius** low · **Test** device · **Deps** none.

## ME-07 — Parse DNS `hosts` pairs safely
**Med** (E5, نادر) · DNS · `core/CoreConfigManager.kt:1319-1328`
**Root** `split(":", limit = 2)` mangles IPv6 values (`example.com:2001:db8::1` → `"2001"`).
**Repro** add that pair → host maps to `2001`.
**Steps** accept `domain=value` and `domain:value`; validate with `isIpAddress`; skip invalid pairs with a warning.
**Acceptance** IPv4 and IPv6 values survive; invalid pairs are reported.
**Blast radius** low · **Test** JVM · **Deps** ME-03.

## ME-04 — Validate CIDR prefixes and host fields
**Med** (E3/E5, نادر) · IMPORT/FMT · `util/Utils.kt:138-180`
**Root** only `> -1` is checked, so `/99` is accepted and `1.2.3.4/24` is treated as a host.
**Repro** a profile with `server=1.2.3.4/24` is accepted and dialled verbatim.
**Steps** validate `0..32`/`0..128` per family; reject a prefix in `server`/`host`; reuse the check in the editor.
**Acceptance** invalid values are rejected with a message.
**Blast radius** low · **Test** JVM table test · **Deps** ME-03.

---

## Phase-3 exit gate
JVM: `ImportDedupeTest`, `SettingsValidationTest`, `HttpClientReuseTest`, `SubscriptionFallbackTest`,
`MmKVRecoveryPolicyTest`, `ZipAtomicityTest`, `UidResolutionTest`, `CidrDualStackTest`, `FakeDnsRangeTest`,
`HttpInboundPredicateTest`, `SettingsFlagTest`, `LogRedactionTest`, `DnsHostsParseTest`.
Device: daemon-death UI probe, work-profile rule, root+fakeDNS, HEV file check, `curl` LAN exposure check.
