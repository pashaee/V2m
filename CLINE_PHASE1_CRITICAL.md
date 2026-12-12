# CLINE Phase 1 — Critical fixes (V2m)

Input contract: findings **CR-01…CR-06** from `CLINE_ISSUES_AUDIT.md` §1 (IDs are stable; never renumber).
Read-only audit is finished; this file is the implementation order for the Critical tier.

**Exit criteria for the whole phase**
1. All six items closed with the acceptance test in this file green.
2. `CLINE_ISSUES_AUDIT.md` §1 marked as fixed (status column added, not renumbered).
3. No High/Medium/Low item is touched in the same commit series unless listed as a dependency.

**Order rationale:** probability × impact for Iranian users, then dependencies, then blast radius.
`CR-01 → CR-02 → CR-03 → CR-05 → CR-04 → CR-06`.

| Order | ID | One-line | Blast radius | Test |
|---|---|---|---|---|
| 1 | CR-01 | external import replaces the default group | medium | JVM + device |
| 2 | CR-02 | Tasker receiver unguarded | low | device |
| 3 | CR-03 | backup/restore not portable, silent success | high | JVM + 2 devices |
| 4 | CR-05 | legacy VLESS path bypasses gate/settings | high | JVM snapshot |
| 5 | CR-04 | IPv6 neither tunnelled nor blocked | medium | device |
| 6 | CR-06 | Aether orphan holds the ports | medium | device |

---

## CR-01 — External import must be additive and confirmed

**Severity** Critical (CR-DATA + CR-SEC; E3) · probability رایج (SEND path) · **Category** IMPORT/FMT
**Files** `ui/UrlSchemeActivity.kt:33-44,65-88` · `handler/AngConfigManager.kt:186-209` ·
`handler/MmkvManager.kt` (`saveServerProfiles`, `append=false` branch) · `ui/main/MainViewModel.kt:396-400`

**Root cause.** `parseUri()` calls `importBatchConfig(decodedUrl, "", false)`; `subid=""` is the default group
and `append=false` replaces its index and deletes the replaced payloads. The in-app import uses `append=true`.

**Reproduction (Iran).** 20 manual servers in the default group → a friend sends `vless://…` → "share to V2m"
→ list becomes 1, payloads gone. Expected: 21.

**Fix steps (minimal).**
1. In `UrlSchemeActivity`, pass `append = true` and the currently selected group id (fallback `""`).
2. If a replace is ever needed (explicit "replace group" flow), ask for confirmation in `MainActivity` and keep
   the previous GUID list for undo (a single MMKV key is enough).
3. Keep `parseBatchSubscription` behaviour unchanged (a subscription URL still creates/replaces its own group).
4. Add an import-result toast that states "added N / updated M".

**Acceptance.** Opening `v2rayng://install-config?url=<link>` with 20 default-group servers leaves 21 and
`decodeServerList("").size == 21`; no `removeProfilePayloads` call happens; a subscription URL still refreshes
only its own group.

**Blast radius** medium — `UrlSchemeActivity`, `AngConfigManager`, `MmkvManager`, default group.
**Test** JVM: fake store, `importBatchConfig(payload, "", append=false)` must not shrink the index (new test
`UrlSchemeImportTest`). Device: share a link to the app.
**Dependencies** none. **Blocks** CR-03 (same restore surface).

**Done checklist** ☐ code ☐ test ☐ device repro ☐ audit §1 updated.

## CR-02 — Guard the Tasker receiver with the signature permission

**Severity** Critical (CR-SEC; E1+E7) · probability نادر · **Category** SECURITY/IPC
**Files** `AndroidManifest.xml:343-351` · `receiver/TaskerReceiver.kt:21-41` · `core/LauncherManager.kt:39-52`

**Root cause.** `exported="true"` + `FIRE_SETTING` filter + no `android:permission`. Any app can start, stop or
re-select the tunnel; `startService(context, guid)` also persists the selection.

**Reproduction.** `adb shell am broadcast -a com.twofortyfouram.locale.intent.action.FIRE_SETTING -n
com.v2m.app/.receiver.TaskerReceiver …` → tunnel stops, UI flips to disconnected.

**Fix steps (minimal).**
1. Add `android:permission="com.v2m.app.permission.INTERNAL"` to `<receiver .receiver.TaskerReceiver>` (the
   permission is already declared at `AndroidManifest.xml:42-46`).
2. Inside `onReceive`, keep a defensive `context.checkCallingPermission(AppConfig.PERMISSION_INTERNAL)` and log
   + return when denied.
3. Validate `guid` against `MmkvManager.decodeServerConfig(guid)` before `setSelectServer` so a bogus bundle
   cannot deselect the current profile.
4. Leave `TaskerActivity` exported (it only edits the bundle) and document the permission requirement.

**Acceptance.** A broadcast from a differently-signed APK is dropped with a permission denial in logcat; a
same-signature broadcast still starts/stops; an unknown `guid` is ignored.

**Blast radius** low — manifest + one receiver.
**Test** device (second APK or `am broadcast` from `shell` — note `shell` holds no signature permission, so it
must fail, which is the point) + JVM test for the bundle parser.
**Dependencies** none; ship with CR-01.

**Done checklist** ☐ manifest ☐ receiver guard ☐ device test ☐ audit §1 updated.

## CR-03 — Make backup/restore portable and honest

**Severity** Critical (CR-DATA; E3) · probability رایج · **Category** STORAGE
**Files** `util/SecretCipher.kt:41-84` · `handler/MmkvManager.kt:103-117` ·
`ui/backup/BackupViewModel.kt:167-200` · `res/xml/data_extraction_rules.xml:10-25`

**Root cause.** Payloads are encrypted with a non-exportable Keystore key, the backup copies ciphertext
verbatim, and `decryptOrSelf` returns `""` on failure — so a restore on another device reports success while
every profile/subscription/WebDAV credential is silently empty.

**Reproduction.** Device A: WebDAV backup → Device B: restore → "success", empty lists, logcat
`SecretCipher: decryption failed, value dropped`.

**Fix steps (minimal, staged).**
1. Introduce a small `BackupEnvelope` type: `{ version, exportedAt, profiles[], rawConfigs{},
   subscriptions[], webdav?, settings{routingRulesets, selected guid, …} }` written as JSON.
2. Export path (`backupConfigurationToCache`): build the envelope from `MmkvManager` APIs (they already decrypt
   on the same device) and zip that instead of `MMKV.backupAllToDirectory`. Keep the MMKV dump only as a
   same-device fast path, clearly labelled.
3. Optional passphrase: derive a key with PBKDF2/scrypt and encrypt the envelope payload; without a passphrase
   warn that the file contains plaintext credentials.
4. Import path: parse the envelope; count **readable** items and return `{ok, restored, unreadable}`; on
   `unreadable > 0` show a blocking message and do not overwrite existing data.
5. `decryptOrSelf` stays as-is for at-rest reads, but every `decodeSecure` failure must be counted and surfaced
   (one aggregate warning at startup is enough).

**Acceptance.** Envelope exported on device A restores on device B with identical profile/subscription counts
and working credentials (passphrase path) or an explicit refusal; restoring a legacy raw-MMKV zip on a foreign
device reports "0/N readable" and changes nothing.

**Blast radius** high — storage, backup UI, WebDAV, subscription restore, startup decode path.
**Test** JVM (`BackupEnvelope` round-trip + wrong-passphrase + legacy-zip rejection) and two emulators
(A→B, B→A).
**Dependencies** after CR-01.

**Done checklist** ☐ envelope ☐ export ☐ import ☐ legacy rejection ☐ tests ☐ audit §1 updated.

## CR-05 — Route VLESS+TLS through the unified builder (or make the legacy path capability-aware)

**Severity** Critical (CR-DEAD; E2) · probability رایج if the core rejects the enum · **Category** ROUTING
**Files** `core/CoreConfigManager.kt:55-93,142-276,355-563` · `core/CoreServiceManager.kt:243-298` ·
`core/CoreConfigCapabilities.kt:27-34`

**Root cause.** `buildCustomVlessTlsConfig()` emits a hand-written JSON with an unconditional
`dns.queryStrategy`, a fixed DNS/routing rule set and no `sockopt`/mux/fragment/`allowUdp443`, so the
capability fallback can never remove the field and none of the user's routing/DNS settings reach the core.

**Reproduction.** Default switch on, VLESS+TLS+ws profile on a build that rejects `queryStrategy` → two start
attempts, then "start failure", forever. Independently: add "block example.com" → the rule is missing from the
running config.

**Fix steps (minimal).**
1. First add a regression snapshot (`CoreOutboundSnapshotTest` shape `vless-tls-ws`) so the before/after is
   visible, and a test that builds the legacy shape with the capability marked unsupported.
2. Preferred: delete the early return in `getV2rayConfig` (keep `PREF_LEGACY_CUSTOM_VLESS` as a one-release
   kill switch) so VLESS+TLS+ws/httpupgrade/xhttp goes through `CoreConfigContextBuilder` +
   `CoreOutboundBuilder` + `configureDns`/`configureRouting`.
3. If the path must stay for one release: read `CoreConfigCapabilities.isDnsQueryStrategySupported()`,
   emit `queryStrategy` only when allowed, and route DNS/routing through the shared builders instead of
   `buildCustomRouting()`.
4. Log which path built the config (already done) and surface the fallback verdict in the profile editor.

**Acceptance.** With the capability marked unsupported, the profile starts (no `queryStrategy` in the JSON) and
the generated JSON contains the user's routing rules, DNS servers and keep-alive; snapshots for the other six
shapes are unchanged.

**Blast radius** high — every VLESS+TLS profile.
**Test** JVM snapshot suite (capability supported/unsupported × ws/xhttp/httpupgrade) + device start of a real
profile.
**Dependencies** none; add tests before changing behavior.

**Done checklist** ☐ snapshot ☐ unified path ☐ fallback coverage ☐ device test ☐ audit §1 updated.

## CR-04 — Capture or block IPv6 when the setting is off

**Severity** Critical (CR-LEAK; E1) · probability رایج on IPv6-capable operators · **Category** TUN/LIFECYCLE
**Files** `service/CoreVpnService.kt:253-295` · `service/TProxyService.kt:64-101` ·
`core/CoreConfigManager.kt:987-1066` · `AndroidManifest.xml` (always-on block)

**Root cause.** With `PREF_IPV6_ENABLED` off (default) the VPN builder adds only the IPv4 address/route; no
`::/0` route, no block rule, no `allowFamily` decision — IPv6 is neither captured nor rejected, so the family
either fails (no route) or follows the underlying network. Root mode already implements the fail-closed variant
(`RootProxyManager.kt:416-420`).

**Reproduction (needs device).** IPv6-capable operator → default settings → connect → open an AAAA-only host →
compare with the tunnel's exit IP. Expected: captured or rejected, never direct.

**Fix steps (minimal).**
1. Confirm the platform behaviour once per operator (Appendix C-01) and record the result in the audit.
2. In `configureNetworkSettings`, when IPv6 is off, add `builder.addRoute("::", 0)` so IPv6 enters the TUN and
   is dropped by the core (no `addAddress` is required for a blackhole route on current Android).
3. When IPv6 is on, keep `addAddress(...126)` + `addRoute("::", 0)` (already) and make sure the HEV YAML gets
   the matching `ipv6:` line (`TProxyService.kt:76-78`).
4. Optionally add an explicit `routing.rules` entry `{"network":"tcp,udp","ip":["::/0"],"outboundTag":"block"}`
   behind a pref, so the drop is visible in the core log.
5. Do not change `PREF_IPV6_ENABLED` defaults in this fix (separate UX decision).

**Acceptance.** IPv6 off: an IPv6 attempt is captured (core log shows it) or rejected by the device; the exit IP
never equals the un-tunnelled one. IPv6 on: AAAA traffic works through the tunnel; HEV and Xray modes behave the
same.

**Blast radius** medium — VPN builder, HEV YAML, maybe config builder.
**Test** device-only (two operators) + JVM on an extracted `VpnRoutePlan` helper (routes per pref).
**Dependencies** HI-06 (same TUN contract) — CR-04 first.

**Done checklist** ☐ device result recorded ☐ route added ☐ HEV parity ☐ regression test ☐ audit §1 updated.

## CR-06 — Reap orphaned Aether cores before starting a new one

**Severity** Critical (CR-DEAD; E2) · probability نادر with total impact · **Category** AETHER
**Files** `core/AetherCoreManager.kt:47-155,163-188` · `core/CoreServiceManager.kt:207-234`

**Root cause.** The child process is held only by an in-memory `Process`; after daemon death the orphan keeps
127.0.0.1:1819/1820, the new core cannot bind and exits, and nothing can kill the orphan.

**Reproduction.** Start an Aether profile → `adb shell am force-stop com.v2m.app` → start again → "Aether core
did not start" every time until reboot.

**Fix steps (minimal).**
1. Persist `{pid, argvHash, startedAt}` to `filesDir/aether-core.pid` on start; delete it on a clean stop.
2. On `ensureStarted` (and once in `CoreServiceManager.initCoreEnv`), if the file exists: verify the PID is alive
   **and** its `exe` is `libaether.so` (read `/proc/<pid>/cmdline`); kill it (SIGTERM → 1.5 s → SIGKILL) before
   spawning.
3. If the PID is dead but the port is still open, abort with a message that names the port and asks the user to
   reboot (do not silently reuse an unknown listener).
4. Make `stop()` always run in `onDestroy`/`cleanupFailedStart` (it already does) and delete the PID file there.
5. Expose the orphan case in the UI as a specific error string, not the generic start failure.

**Acceptance.** force-stop + relaunch → the first Aether start succeeds and the orphan is gone (`ss -ltnp` shows
one listener); a second force-stop leaves no listener; a foreign listener on 1819 produces the explicit message.

**Blast radius** medium — Aether only.
**Test** device (`ps -A`, `ss -ltnp`, `adb shell am force-stop`) + JVM for the PID-file codec/validator.
**Dependencies** none.

**Done checklist** ☐ PID file ☐ validation ☐ kill path ☐ UI string ☐ device test ☐ audit §1 updated.

---

## Phase-1 regression suite (run before closing the tier)

* JVM: `UrlSchemeImportTest` (CR-01), `TaskerBundleTest` (CR-02), `BackupEnvelopeTest` (CR-03),
  `LegacyVlessConfigTest` + snapshot suite (CR-05), `VpnRoutePlanTest` (CR-04), `AetherPidFileTest` (CR-06).
* Device matrix (min 2 devices, one per operator family): share-link import, Tasker broadcast, backup→restore
  across two devices, VLESS+TLS+ws start with the capability forced `unsupported`, IPv6 AAAA probe, Aether
  force-stop recovery.
* Log gate: no credential material in logcat at any level (feeds ME-13 but is checked here).
