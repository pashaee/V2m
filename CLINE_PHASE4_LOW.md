# CLINE Phase 4 — Low fixes / code health (V2m)

Input contract: **LO-01…LO-12** from `CLINE_ISSUES_AUDIT.md` §4. IDs stable.
Low tier = no proven behavioural defect. Batch by area, one commit per area, no behaviour change unless stated.
Run after phases 1–3 so the files being split are already stable.

**Order (effort-ascending, then risk of touching hot files).**

| # | ID | Item | Area | Effort | Behaviour change |
|---|---|---|---|---|---|
| 1 | LO-01 | delete `service/ProcessService.kt` | dead code | XS | none |
| 2 | LO-02 | delete `ui/main/MainBottomBar.kt` | dead code | XS | none |
| 3 | LO-03 | delete `EConfigType.isGroupType()` | dead code | XS | none |
| 4 | LO-07 | single constant for the timer keys | core/boot | S | none |
| 5 | LO-08 | route numeric reads through `getIntSetting` | util/settings | S | logs instead of silence |
| 6 | LO-09 | rename `MainGroupTab.kt` → `GroupTabBar.kt` | ui/main | S | none |
| 7 | LO-06 | move the Persian fallback string to `strings.xml` | core | S | none |
| 8 | LO-10 | move/delete stale artifacts, drop `key-base64.txt` | repo | S | none |
| 9 | LO-11 | typed DNS server entries instead of `ArrayList<Any>` | core | M | none |
| 10 | LO-12 | replace `error()`/`require()` control flow; dedupe `geosite:cn` | core | M | same outcomes, cleaner logs |
| 11 | LO-05 | add the missing core tests (state machine + snapshots) | test | M | none |
| 12 | LO-04 | split the three god files (last, largest) | core/storage/ui | L | none (pure refactor) |

---

## LO-01 / LO-02 / LO-03 — dead code removal
* **Evidence** `service/ProcessService.kt` (class referenced nowhere, `RootShell` supersedes it);
  `ui/main/MainBottomBar.kt` (composable never called); `extension/_Ext.kt:69` (`isGroupType()` unused).
* **Steps** delete the files/symbol; run a whole-tree symbol scan again; confirm no manifest/gradle reference.
* **Acceptance** build + unit tests green; `grep` for the three names returns only this audit.
* **Test** compile only. **Blast radius** none.

## LO-07 — one constant for the timer keys
* **Evidence** `core/CoreServiceManager.kt:53-55`, `receiver/BootReceiver.kt:92-94`, UI readers.
* **Steps** add `AppConfig.KEY_START_TIME/ELAPSED/BOOT_COUNT`; replace the three literals; keep the same strings.
* **Acceptance** grep finds the literal only in `AppConfig`. **Test** JVM constant check. **Blast radius** low.

## LO-08 — numeric settings must be logged when malformed
* **Evidence** `util/Utils.kt` `parseInt` returns the default silently; `SettingsManager.getIntSetting` already
  logs and clamps.
* **Steps** use `getIntSetting` for MTU/ports/interval reads; keep `parseInt` only for non-user data.
* **Acceptance** a malformed stored value produces one warning and a valid default. **Test** JVM.

## LO-09 / LO-06 / LO-10 — naming, i18n, repo hygiene
* `MainGroupTab.kt` declares `GroupTabBar` → rename the file (no symbol change).
* `CoreConfigManager.kt:172` hardcoded Persian remark → `R.string.config_default_remarks` (all 9 locales or
  English fallback).
* Repo root: move `ISSUES_ANALYSIS_FULL.md.bak`, `build_phase1.log` to `docs/archive/`; delete `key-base64.txt`
  from the working tree **and** verify it was never committed (`git log -- key-base64.txt`).
* **Acceptance** build green, no string regressions, `git status` clean of artifacts. **Test** compile + lint.

## LO-11 — typed DNS server entries
* **Evidence** `ArrayList<Any>` at `CoreConfigManager.kt:1204`, fakedns entry at `:1103-1109`.
* **Steps** introduce `sealed interface DnsServer { data class Address(val value: String); data class FakeDns(...) }`
  and serialise explicitly; keep the JSON byte-identical (snapshot test proves it).
* **Acceptance** DNS snapshot unchanged; no raw `Any` left in the DNS path. **Test** snapshot.

## LO-12 — stop using exceptions for expected outcomes
* **Evidence** `require()` at `:670`, `error()` at `:962`, `:973`, `:1042`; `geositeCn + routingDomains` at `:1095`.
* **Steps** return `ConfigResult(false, reason)` from the builder instead of throwing where the caller already
  converts it; keep a single top-level catch; add `.distinct()` to the fake-DNS domain list.
* **Acceptance** the same configs succeed/fail as before, stack traces no longer appear for expected failures,
  and the domain list has no duplicates. **Test** JVM (assert no exception escapes `getV2rayConfig`).

## LO-05 — close the core test gap
* **Minimum set:** a `LifecycleStateMachineTest` (start/stop/reload transitions), `VlessTlsSnapshotTest`,
  `DnsConfigSnapshotTest`, `MmkvCodecTest` (encode/decode + secure round-trip with a fake cipher).
* **Seam to reuse:** `CoreSettingsSource` (`core/CoreSettingsSource.kt`) — already injectable; extend it with the
  settings the DNS/routing builders read.
* **Acceptance** the four suites run on a plain JVM (`testFdroidDebugUnitTest`), no Android stubs required beyond
  `isReturnDefaultValues`.
* **Blast radius** none (test-only).

## LO-04 — split the god files (last)
* Targets: `core/CoreConfigManager.kt` (1,685), `handler/MmkvManager.kt` (1,078), `ui/settings/SettingsActivity.kt`
  (778 / one 692-line composable), `ui/main/MainScreen.kt` (1,083).
* Suggested split, no behaviour change: `config/DnsConfigBuilder`, `config/RoutingConfigBuilder`,
  `config/InboundConfigBuilder`, `config/CustomConfigBuilder`; `storage/ProfileStore`, `storage/SubscriptionStore`,
  `storage/SettingsStore` behind the existing `MmkvManager` facade; `ui/settings/sections/*` composables.
* **Acceptance** identical snapshots for all seven profile shapes and identical MMKV keys; each new file < 500 lines.
* **Test** the phase-1..3 suites must stay green after every extraction step.

---

## Phase-4 exit gate
`./gradlew :app:testFdroidDebugUnitTest` green; snapshot suite unchanged; whole-tree dead-symbol scan reports no
hits; `git status` contains only the intended files.
