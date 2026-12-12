# CLINE Phase 1 Report — Critical fixes (V2m)

Branch: `fix/phase1-critical` · Base: `89dbe6c chore: baseline before phase-1 critical fixes`
Date: 2026-12-12 · Scope: CR-01…CR-06 (+ ME-13 as the declared dependency). No High/Medium/Low item touched.

## 1. Gate results

| Check | Baseline (before any change) | After phase 1 |
|---|---|---|
| `assembleFdroidDebug` | SUCCESS | **SUCCESS** |
| `assemblePlaystoreDebug` | SUCCESS | **SUCCESS** |
| `testFdroidDebugUnitTest` | 83 tests, **2 failed** | 122 tests, **2 failed** (same two), 120 passed |
| `testPlaystoreDebugUnitTest` | not captured at baseline | 122 tests, **2 failed** (same two), 120 passed |
| Snapshot suite (`CoreOutboundSnapshotTest`, 7 shapes) | green | green, **no golden file changed** |

The two failures are pre-existing and unrelated to this phase (recorded at baseline before any edit):

1. `UtilsTest.test_isIpAddress` — the known ME-04 symptom (out-of-range CIDR accepted). Out of scope here; it is
   a phase-3 item and its assertion is the evidence for ME-04.
2. `AppPickerViewModelTest.initialize_preservesChangesAfterFirstCall` — `MockitoException` on the local JDK 25
   toolchain (mockito-inline cannot instrument this JVM). Environmental, not a code regression.

**Gate interpretation used:** "red → rollback" was applied to *regressions*. The baseline was already red with
exactly these two tests; every commit was verified against "no new failure" plus the full `assemble` gate.

### 1.1 Toolchain

`JAVA_HOME = C:\Program Files\Android\Android Studio\jbr` (OpenJDK 25.0.2), Gradle 9.5.1, SDK `android-37.0`.
No device/emulator attached (`adb devices` empty) → every device step below is **device-pending**.

## 2. Commits

| ID | Commit | Title |
|---|---|---|
| CR-01 | `8a8e735` | external import is additive and never replaces the target group |
| CR-02 | `e5b65b8` | token-guard the exported Tasker receiver (keeps Tasker working) |
| ME-13 | `a731014` | redact credential-bearing URIs in logs and the in-app log viewer |
| CR-03 | `3a22c42` | portable backup envelope (optional passphrase, honest restore, legacy gated) |
| CR-05 | `cb80bd8` | VLESS+TLS uses the unified builder by default (legacy path opt-in, capability-gated) |
| CR-04 | `765deee` | capture and drop IPv6 when it is disabled (route plan + block rule + HEV parity) |
| CR-06 | `8879cc5` | reap orphaned Aether cores (PID file + /proc scan, PID-reuse safe) |

## 3. Per-ID results

### CR-01 — external import must be additive · **fixed**

* **Root:** `UrlSchemeActivity.parseUri()` called `importBatchConfig(url, "", append=false)`; the false flag
  replaced the default group's index and deleted the replaced payloads.
* **Diff:** new `handler/ImportPolicy.kt` with `ProfileIndexPolicy.nextIndex(...)` (the index arithmetic moved out
  of `MmkvManager`, which now calls it) and `ExternalImportPolicy` (`append()` = true, `targetGroup()` = selected
  group). `UrlSchemeActivity` imports into the selected group, appends, and toasts "Import N configs" or the
  subscription result. Subscription refresh stays `append=false` inside `parseConfigViaSub`.
* **Tests:** `UrlSchemeImportTest` (4) — 20 existing + 1 external = 21; replacement still available for
  subscriptions; duplicate GUID not re-added; policy values.
* **Build/device:** build green; device share-link step pending.
* **Residual risk:** re-sharing the same link still duplicates the profile until ME-02 (phase 3); accepted, since
  it can no longer destroy data. No replace-and-undo flow was added because no external path replaces a group any
  more (the requirement is satisfied by absence, not by dead code).

### CR-02 — Tasker receiver guard (without breaking Tasker) · **fixed**

* **Root:** exported receiver with no caller check; any app could start/stop/reselect the tunnel.
* **Diff:** **no signature permission** (it would break the third-party Tasker app). `TaskerActivity` puts a
  24-byte random token (settings key `PREF_TASKER_TOKEN`, generated once) into the plugin bundle;
  `TaskerReceiver` validates it through `TaskerCommand.parse()` (constant-time compare), ignores unknown GUIDs and
  logs a re-save hint. Manifest keeps `exported=true` with a comment documenting the token contract.
* **Tests:** `TaskerBundleTest` (7) — authenticated start/stop, missing/wrong/absent token, malformed bundle,
  token shape, distinct tokens.
* **Build/device:** build green; `am broadcast` with/without token pending.
* **Residual risk / migration:** Tasker actions created before this build carry no token and are ignored (logged).
  The user must re-save the action once — documented in the log line and here.

### ME-13 (dependency) — redact URIs in logs · **fixed**

* **Root:** `UrlSchemeActivity` logged the whole share link twice; `AngConfigManager` logged the subscription URL;
  `HttpUtil` logged download URLs.
* **Diff:** `LogUtil.redactUri()` renders `scheme://host#hash8`, strips userinfo, and hides any authority that is
  not host-like (the base64 alphabet has no `.`/`:`, so `vmess://…` payloads can never pass). Applied at the four
  call sites.
* **Tests:** `LogRedactionTest` (6) — vless/userinfo/IPv4/IPv6/base64/opaque/empty.
* **Build/device:** build green; log-level `info` run pending.
* **Residual risk:** the short hash is stable per URI; not reversible, exposes no credential material.

### CR-03 — portable, honest backup/restore · **fixed**

* **Root:** backups were a raw MMKV dump encrypted with a non-exportable Keystore key; restore returned success
  while every payload was undecryptable on another device.
* **Diff:**
  * `handler/BackupEnvelope.kt` — portable model (profiles + raw configs, groups, subscriptions, WebDAV, routing
    rulesets, asset URLs, curated settings incl. per-app lists; Aether fields travel inside `ProfileItem`) plus
    `BackupEnvelopeCodec` (v1; plaintext or PBKDF2-HMAC-SHA256/120k + AES-256-GCM, salt/IV in the header).
    Runtime keys and capability verdicts are deliberately excluded.
  * `handler/BackupManager.kt` — export writes `backup.json` inside the zip; import applies through the storage
    API, counts readable items and **never writes** when the envelope cannot be decoded. Legacy raw-MMKV zips are
    refused unless the caller passes `allowLegacy` (after confirmation) and report the readable count.
  * `BackupViewModel` / `BackupActivity` — passphrase dialog before export/import, blocking messages for
    "needs passphrase"/"wrong passphrase", legacy confirmation dialog, restore summary with unreadable count.
  * Strings added in `values/strings.xml` + `values-fa/strings.xml`.
* **Tests:** `BackupEnvelopeTest` (5) — plaintext round-trip, encrypted round-trip + needs/wrong passphrase,
  legacy payload rejected, newer version rejected, tampered/truncated ciphertext rejected.
* **Build/device:** build green; two-device A→B / B→A restore pending.
* **Residual risk:** the export passphrase must be re-entered on import (no key escrow, by design). A legacy dump
  is only readable on the device that created it — the UI now says so before overwriting.

### CR-05 — VLESS+TLS through the unified builder · **fixed (capability half device-pending)**

* **Root:** the hand-written VLESS+TLS builder emitted `dns.queryStrategy` unconditionally (defeating the
  capability fallback) and ignored routing/DNS/mux/fragment/fingerprint settings.
* **Diff:** `core/LegacyVlessPolicy.kt` (pure decision) + `isCustomVlessTlsProfile()` now defaults the kill switch
  to **false**, so VLESS+TLS+ws/httpupgrade/xhttp goes through `CoreConfigContextBuilder` + `CoreOutboundBuilder`
  + `configureDns`/`configureRouting`. The opt-in legacy builder also honours
  `CoreConfigCapabilities.isDnsQueryStrategySupported()` for anyone who turns it back on.
* **Tests:** `LegacyVlessConfigTest` (4) + the existing snapshot suite (7 shapes, goldens untouched).
* **Build/device:** build green; starting a real VLESS+TLS+ws profile with the capability forced `unsupported` is
  device-pending (CoreConfigManager has no MMKV seam — see §6).
* **Watch item:** the capability verdict keys (`core-cap-*`) carry **no core version**; a swapped `libgojni.so`
  keeps an old verdict. Registered as **ME-17** instead of being assumed a defect.

### CR-04 — IPv6 captured or blocked · **device-pending (code + JVM tests done)**

* **Root:** with IPv6 off the VPN interface had no IPv6 route, so the family could leave through the underlying
  network.
* **Diff:** `core/VpnRoutePlan.kt` (pure) always emits `::/0`; `CoreVpnService` adds the ULA address only when
  IPv6 is enabled and retries an IPv6 route once with the address installed if a ROM rejects it; `appendPreRules`
  emits `"ip":["::/0"] → block` behind `PREF_BLOCK_IPV6_WHEN_DISABLED` (default on, no UI) so the drop shows in the
  core log. HEV parity kept (`ipv6:` only when enabled).
* **Tests:** `VpnRoutePlanTest` (7) — `::/0` with IPv6 off, full/ULA split with bypass, IPv4 validation, plan
  completeness.
* **Build/device:** build green; **C-01 probe on an IPv6-capable operator still required** before this is "fixed".
* **Residual risk:** apps may still prefer IPv6 and see it dropped (Happy Eyeballs mitigates the delay); this is
  the intended fail-closed trade-off versus an un-tunnelled family.

### CR-06 — reap orphaned Aether cores · **device-pending (code + JVM tests done)**

* **Root:** the child process was held only by an in-memory handle; after daemon death the orphan kept 1819/1820
  and every later start failed to bind.
* **Diff:** `core/AetherProcessRegistry.kt` (pure: argv hash, PID-file codec, PID-reuse guard) +
  `AetherCoreManager`: writes `files/aether-core.pid` after a successful spawn, deletes it on stop, reaps using the
  record (only when the command line is `libaether.so` and the argument hash matches) plus a same-UID `/proc` scan
  (covers a lost PID file), and aborts with an explicit "port still held, reboot" message. The child PID is read
  reflectively because Android's libcore `Process` exposes no `pid()`.
* **Tests:** `AetherPidFileTest` (6) — record round-trip, malformed content, hash stability, match, PID reuse,
  command-line detection.
* **Build/device:** build green; `force-stop` + relaunch + `ss -ltnp` pending.

## 4. `key-base64.txt` (step 0.3)

* Content: exactly one `-----BEGIN CERTIFICATE-----` … `-----END CERTIFICATE-----` block (3,518 bytes), **no
  private key material**.
* `git log -- key-base64.txt` → empty; `git ls-files` → not tracked ⇒ it never entered the history.
* Action: moved to `docs/archive/key-base64.cert.pem` (no behaviour change, never packaged in the APK).
* **No CR-07 filed** (no secret, no leak).

## 5. New findings registered

| ID | Finding | Severity | Evidence |
|---|---|---|---|
| ME-17 | `CoreConfigCapabilities` verdict keys are not tied to the core version: replacing `libgojni.so` keeps an old `supported`/`unsupported` verdict, so a fresh core can be denied a knob it supports (or handed one it rejects) indefinitely | Medium (E5; workaround: clear app data) | `core/CoreConfigCapabilities.kt:20-21` (key names carry no version), `core/CoreServiceManager.kt:243-298` (the fallback only reacts within one start) |

Recommended fix (phase 3): key the store as `core-cap-<coreVersion>-<name>` (or store a `(version, verdict)` pair and
invalidate on mismatch). Not changed here: it alters persistence semantics and is outside the Critical scope.

## 6. Device checklist for the pending items

| Item | Steps | Expected |
|---|---|---|
| CR-01 | 20 default-group servers → share a `vless://` link to the app | 21 servers, no profile lost |
| CR-02 | broadcast `FIRE_SETTING` to `.receiver.TaskerReceiver` **without** the token | ignored + warning in logcat |
| CR-02 | edit + save a Tasker action, let Tasker fire it | tunnel start/stop as configured |
| CR-03 | two devices: export (passphrase) on A, restore on B | same counts, credentials work |
| CR-03 | restore a pre-upgrade zip on a foreign device | explicit "0/N readable", nothing silently overwritten |
| CR-04 | IPv6-capable operator, IPv6 off, connect, open an AAAA-only host | captured (core log) or rejected by the OS; exit IP never the un-tunnelled one |
| CR-04 | IPv6 on, connect | AAAA traffic works through the tunnel |
| CR-05 | force `core-cap-dns-query-strategy=unsupported`, start VLESS+TLS+ws | starts, no `queryStrategy`, user rules present |
| CR-06 | start Aether → `am force-stop` → relaunch → start again | first start succeeds, orphan gone |
| ME-13 | log level `info`, open share links / update a subscription | no UUID/password/token in any log |

## 7. Limitations of this environment

* **No device/emulator**: CR-04 and CR-06 stay *device-pending* by definition; the other device rows are acceptance
  steps the maintainer must run once.
* **`CoreConfigManager` is not unit-testable** as-is (it reads `MmkvManager`, i.e. Android MMKV). CR-05 was verified
  at the policy level + the existing snapshot suite; a JVM seam for the config builder is phase-3 (LO-05).
* **`testFdroidDebugUnitTest` cannot be green here** because of the two pre-existing failures (§1); the gate was run
  as "no new failures". `assembleFdroidDebug` / `assemblePlaystoreDebug` are green.
* Playstore unit tests were also run: 122 tests, the same two pre-existing failures, 120 passed.

## 8. Rollback

Each commit is self-contained; `git revert <hash>` (CR-01…CR-06, ME-13) restores the previous behaviour without
touching storage formats. CR-03/CR-04 only add files/keys at export time or a new pref, so a revert leaves user data
intact.

