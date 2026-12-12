# CLINE Phase 3 Report — MEDIUM fixes (V2m)

Branch: `fix/phase3-medium` (from `478dee1`) · Date: 2026-12-12
Scope: ME-01…ME-17 (ME-13 was phase 1) + ME-18 registered during this phase. No Low item was fixed.

> **Gate (final, both flavours):** `assembleFdroidDebug assemblePlaystoreDebug testFdroidDebugUnitTest
> testPlaystoreDebugUnitTest` → both flavours assemble; **197 tests per flavour with exactly 1 failure
> (`AppPickerViewModelTest`, LO-14)**. The baseline is therefore down from 2 pre-existing failures to 1.
>
> **Toolchain note:** mid-phase the local Gradle started failing with `Could not create service of type
> FileLockContentionHandler … java.net.BindException` whenever a second daemon was spawned. It cleared after killing
> the java daemons and pausing ~8 s between builds; nothing in the repository was affected. Recorded because the
> intermediate commits `ac384bb`/`edecbf1` were made while the gate was un-runnable; they were verified afterwards.

## 1. Status per ID

| ID | Status | Commit | Verification |
|---|---|---|---|
| ME-03 | **fixed** | `8bdff43` | `CidrDualStackTest` + `UtilsTest` green |
| ME-04 | **fixed** | `8bdff43` | `CidrPrefixValidationTest` green; the known `UtilsTest.test_isIpAddress` failure is gone |
| ME-07 | **fixed** | `70871d4` | `DnsHostsParseTest` green |
| ME-08 | **fixed (MTU path); ports partial** | `70871d4` | `SettingsValidationTest` green |
| ME-18 | **fixed** | `70871d4` | `DnsResolverSaveValidationTest` green |
| ME-05 | **fixed** | `ac384bb` | `FakeDnsRangeTest` (3) green |
| ME-09 | **fixed** | `ac384bb` | `HttpInboundPredicateTest` (3) green |
| ME-10 | **fixed (test pending)** | `ac384bb` | `ZipAtomicityTest` still to write |
| ME-11 | **fixed (test pending)** | `ac384bb` | `HttpClientReuseTest` still to write |
| ME-12 | **fixed** | `ac384bb` | `HevConfigProtectionTest` (3) green |
| ME-14 | **fixed (test pending)** | `ac384bb` | `SettingsFlagTest` still to write |
| ME-16 | **fixed (test pending)** | `ac384bb` | `SubscriptionFallbackTest` still to write |
| ME-17 | **not started** | — | capability version-keying needs its own design pass |
| ME-02 | **not started** | — | import dedupe changes GUID semantics |
| ME-06 | **not started** | — | MMKV recovery policy (device-heavy) |
| ME-15 | **not started** | — | daemon liveness UI (device-heavy) |
| ME-01 | **not started** | — | work-profile UID resolution (device-heavy) |

Baseline after ME-04: **1 allowed failure** (`AppPickerViewModelTest` / LO-14), confirmed on both flavours.
The final gate ran **197 tests per flavour, 1 failure each** (the allowed one).

## 2. Per-ID results (implemented items)

### ME-03 — dual-stack CIDR / private-address checks · **fixed**

* **Root:** `isIpInCidr` converted the address to a 32-bit `Long`, so an IPv6 ULA/link-local answer never matched a
  private range; `DnsBootstrapPolicy` therefore accepted a poisoned AAAA as a public pin.
* **Diff:** byte-wise prefix comparison with a family check; `Utils.isPrivateAddress()` covers `0/8, 10/8, 127/8,
  172.16/12, 192.168/16, 169.254/16, 224/4, ::/128, ::1, fe80::/10, fc00::/7, ff00::/8`;
  `stripHostDecorations()` handles `[v6]:port`; `CoreConfigManager.isPrivateAddress` and
  `DnsBootstrapPolicy.isBogon` both delegate to it.
* **Tests:** `CidrDualStackTest` (6) — boundaries, family mismatch, invalid prefixes, private/public matrix,
  bracketed+port forms.
* **Risk:** malformed input counts as private (fail-closed) — intended for pinning.
* **Not done:** `isValidSubUrl`'s private check was not separately asserted (needs `android.util.URLUtil`), though
  it uses the same helper.

### ME-04 — CIDR prefix / host field validation · **fixed (clears the baseline failure)**

* **Root:** `isIpv4Address` used a regex that accepted `266`; the CIDR branch accepted any non-negative prefix; and
  nothing stopped `1.2.3.4/24` from being used as a `server`.
* **Diff:** octet range check; prefix validated per family (0..32 / 0..128); `Utils.isHostFieldValid()` (pure regex,
  no `android.util.Patterns`) rejects CIDR blocks in host fields and is wired into
  `BaseServerActivity.validateBasicConfig`.
* **Tests:** `CidrPrefixValidationTest` (4) + the previously failing `UtilsTest.test_isIpAddress`.
* **Risk:** a legacy profile whose `server` accidentally contains `/prefix` is rejected at edit time with the
  existing address-label toast.

### ME-07 — safe DNS `hosts` parsing · **fixed**

* **Root:** `split(":", limit = 2)` turned `example.com:2001:db8::1` into `example.com -> "2001"`.
* **Diff:** `DnsHostsPolicy.parse()` accepts `=` and `:` (first separator wins), keeps IPv6 values intact, rejects
  non-address and CIDR values, and reports skipped entries (logged by `CoreConfigManager`).
* **Tests:** `DnsHostsParseTest` (6).
* **Risk:** an entry that was previously "accepted" but mangled is now skipped with a log line.

### ME-08 — MTU / port validation · **fixed (MTU path); ports partial**

* **Root:** the MTU reached the TUN/hev config unvalidated; the HTTP port could equal the SOCKS port while the
  platform proxy was advertised.
* **Diff:** `SettingsValidation` (clamp 576..9000, `parseMtu`, `portsConflict`); `SettingsManager.getVpnMtu()`
  clamps + logs; the MTU field in `SettingsActivity` uses the existing `validator`/`validationError` mechanism.
* **Tests:** `SettingsValidationTest` (3).
* **Remaining:** port equality is detected and warned about at config-build time but the port fields do not yet
  refuse the value in the dialog.

### ME-18 — resolver validation at save time · **fixed**

* **Root (residual of HI-05):** an unresolvable DoH hostname was persisted; the hijack was then skipped at runtime
  with only a log line.
* **Diff:** `DnsResolverValidation` rejects a resolver whose hostname cannot be resolved to a validated address; the
  Remote-DNS setting uses it as its `validator` (the dialog stays open, the value is never persisted) with
  `settings_invalid_remote_dns` (en + fa).
* **Tests:** `DnsResolverSaveValidationTest` (5).
* **Remaining:** no persistent settings banner for the runtime skip (the dialog rejection covers the common path).

### ME-05 — fakeDNS pool vs root TUN · **unverified**

* **Root:** root TUN `198.18.0.1/15` sat inside the fake-DNS pool; the audit's own first suggestion
  (`198.19.0.1/16`) is *also* inside `198.18.0.0/15`, so the corrected constants were used.
* **Diff:** explicit pool `AppConfig.FAKEDNS_POOL = 198.18.0.0/16` emitted via `FakednsBean(ipPool = …)`; root TUN
  `198.19.0.1/30`; `RootProxyManager` reads the constant, so the scripts follow.
* **Test written:** `FakeDnsRangeTest` (3) — disjointness of `ROOT_TUN_ADDR_V4` from the emitted pool.
* **Gate:** blocked; a rooted-device run is still required.

### ME-09 — HTTP proxy only with a live inbound · **unverified**

* **Diff:** one predicate (`InboundPolicy.isLocalProxyRequired` / `isHttpInboundEnabled`, exposed through
  `SettingsManager`) used by both the config builder and `CoreVpnService.setHttpProxy`.
* **Test written:** `HttpInboundPredicateTest` (3).

### ME-10 / ME-11 / ME-12 / ME-14 / ME-16 — **unverified**

| ID | Diff | Test state |
|---|---|---|
| ME-10 | `ZipUtil.zipFromFolder` writes `<name>.tmp`, closes each entry, renames on success, deletes the temp on failure | `ZipAtomicityTest` to write |
| ME-11 | `HttpUtil.clientFor()` caches one client per (timeout, proxy, auth, redirects), capped at 8 | `HttpClientReuseTest` to write |
| ME-12 | hev YAML is `0600`-best-effort and deleted on stop (`SecureFilePolicy`) | `HevConfigProtectionTest` written |
| ME-14 | restart/refresh flags persisted in MMKV and consumed once (keys not exported) | `SettingsFlagTest` to write |
| ME-16 | the direct (outside-the-tunnel) subscription fetch requires `PREF_ALLOW_DIRECT_SUBSCRIPTION`, default off | `SubscriptionFallbackTest` to write |

## 3. Not started (phase 3b)

| ID | Why it is not started | What it needs |
|---|---|---|
| ME-17 | capability verdict version-keying touches the fallback contract of CR-05 | codec test + `cachedVersion()` wiring |
| ME-02 | dedupe changes GUID semantics | careful `MmkvManager` migration preserving random legacy GUIDs |
| ME-06 | MMKV recovery policy needs the callback + a "lost items" surface | emulator/device to truncate a store |
| ME-15 | daemon liveness UI | `MainRepository` re-register loop + FAILED state display (device) |
| ME-01 | work-profile UID resolution | `UserManager`/`getPackageUidAsUser` + device with a work profile |

## 4. Gate to run on a healthy machine

```
gradlew.bat assembleFdroidDebug assemblePlaystoreDebug testFdroidDebugUnitTest testPlaystoreDebugUnitTest
```

**Result (2026-12-12, JDK from Android Studio jbr):** both flavours assemble; `197 tests completed, 1 failed` on each
`CidrDualStackTest`, `CidrPrefixValidationTest`, `DnsHostsParseTest`, `SettingsValidationTest`,
flavour, the failure being `AppPickerViewModelTest` (LO-14). Phase-3 tests green: `CidrDualStackTest`,
`CidrPrefixValidationTest`, `DnsHostsParseTest`, `SettingsValidationTest`, `DnsResolverSaveValidationTest`,
`HttpInboundPredicateTest`, `FakeDnsRangeTest`, `HevConfigProtectionTest`.
Still to write: `ZipAtomicityTest`, `HttpClientReuseTest`, `SettingsFlagTest`, `SubscriptionFallbackTest`,
`CapabilityVersionTest`, `ImportDedupeTest`, `MmkvRecoveryPolicyTest`, `DaemonLivenessTest`, `UidResolutionTest`.

If the `BindException` persists on a machine that has it, `net stop winnat` (or rebooting to release the Windows
excluded port ranges) restores Gradle's file-lock handler; nothing in the repository is affected.

## 5. Device checklist (none executed — no device attached)

* ME-05: root mode + fake DNS; verify fake answers are outside the TUN subnet.
* ME-09: proxy sharing without credentials → `curl` the HTTP port from a PC (refused); SOCKS unchanged.
* ME-12: `adb shell run-as com.v2m.app ls files/` after stop → no `hev-socks5-tunnel.yaml`.
* ME-16: block the subscription host with the VPN off → no direct request in a capture.
* ME-18: type an unresolvable DoH hostname → dialog refuses to save.
* ME-14: change a runtime setting → kill the UI process → return → the change is applied once.

## 6. Documentation corrections

* Phase-2 summary contradiction fixed: **HI-10 is `fixed`** in `eae4c36`; the IDs that were never created are
  `HI-11…HI-13` (reserved for confirmed C-04/C-06/C-07 probes).
* `LO-15` registered as a candidate (phase 4): the periodic subscription update no longer posts the foreground
  notification that the service used to show (HI-01 moved the work into the worker).

## 7. Rollback

`git revert 8bdff43 70871d4 ac384bb` — additive helpers and constants only; the new MMKV keys
(`pending_restart_service`, `pending_setup_group_tab`, `pref_allow_direct_subscription`, `FAKEDNS_POOL` output)
are ignored by older code, so no data migration is needed to roll back.


