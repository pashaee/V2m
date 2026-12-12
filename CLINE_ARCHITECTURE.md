# V2RayNG (V2m fork) — Architecture Map

Generated: **2026-12-12** · Phase 1 (mapping only, no bug analysis, no source changes)

Repository: `D:/V2m/V2rayNG` · app id `com.v2m.app` · versionName `3.0.0` (versionCode 746)
Build: compileSdk/targetSdk 37, minSdk 29, Kotlin 2.4.10, AGP 9.3.1, Compose BOM 2026.06.01.
This file (`CLINE_ARCHITECTURE.md`) is the only file written in this phase.

Measured corpus (counted in this run, blank lines included):

| Item | Value |
|---|---|
| Kotlin files under `app/src/main/java/com/v2ray/ang` | **199** (0 Java) |
| Total lines in that tree | **34,329** |
| JVM unit tests (`app/src/test/java`) | 13 |
| Manifest components | **34 activities, 9 services, 4 receivers** |
| Permissions | 10 `uses-permission` + 1 signature-level `permission.INTERNAL` |
| Layout XML files | 1 (`widget_switch.xml`) — the UI is otherwise 100% Jetpack Compose |
| Native payload | `app/libs/{arm64-v8a,armeabi-v7a}` (there is no `app/src/main/jniLibs`) |

Method: line counts = `Get-Content` line count (blank lines included); imports = lines matching `^import `;
in-degree = distinct `import com.v2ray.ang.*` targets; function length = brace matching from the `fun`
declaration to its closing brace (expression-body functions excluded, string/char literals and `//` comments
stripped); orphans = top-level declarations whose symbol occurs only once in the whole `.kt`/`.xml` tree.

> **Naming reality check vs. the names assumed in the brief**
>
> | Expected name | Actual implementation |
> |---|---|
> | `V2RayVpnService` | `service/CoreVpnService.kt` (extends `VpnService`, runs in `:RunSoLibV2RayDaemon`) |
> | `V2RayPointManager` | `core/CoreServiceManager.kt` (lifecycle/IPC/stats) + `core/CoreNativeManager.kt` (raw Go bindings) |
> | `ProfileRepository` (SQLite) | `handler/MmkvManager.kt` — **no SQLite/Room**; MMKV key-value with 7 stores, secure fields via `util/SecretCipher.kt` (Android Keystore) |
> | `ConfigParser` | `handler/AngConfigManager.kt` + `fmt/*Fmt.kt` (one codec per protocol/scheme) |
> | `libxray/`, `jniLibs/` | `app/libs/libv2ray.aar` → Go packages `libv2ray.*` + `go.Seq`; `.so` payload in `app/libs/<abi>/`; `jniLibs.srcDirs("libs")` |
> | `Routing` | `ui/routing/*` (ruleset CRUD) + `core/CoreConfigManager.configureRouting()` / `appendRoutingUserRule()` (compiles JSON) |
> | `BootReceiver` / `TaskerReceiver` | `receiver/BootReceiver.kt`, `receiver/TaskerReceiver.kt` → both funnel into `core/LauncherManager` |
>
> **Fork-specific (not upstream V2RayNG)**
> * **Aether engine** — `core/AetherCore.kt`, `AetherCoreManager.kt`, `AetherDependency.kt`, `AetherMasqueJson.kt`, `enums/AetherOption.kt`, `fmt/AetherFmt.kt`, `dto/AetherEndpoint.kt`, `dto/AetherWarpKeys.kt`. A *second*, out-of-process tunnel core (`libaether.so` = WARP/MASQUE/Tor) that Xray reaches as an ordinary SOCKS outbound. `EConfigType.AETHER = 500`.
> * **Films** — `ui/films/*` (streaming catalogue + ExoPlayer/HLS), `CCloudRepository`.
> * **Firebase messaging** — `MyFirebaseMessagingService.kt`, Firebase BOM 33.1.2, Google Services plugin.
> * **Promotion link** — `MainDestination.Promotion` opens `AppConfig.APP_PROMOTION_URL` (base64-obfuscated).
> * **Capability gating** — `core/CoreConfigCapabilities.kt` remembers which *unproven* Xray keys this `.so` accepts and rebuilds the config without them if the core refuses to start.

---

## 1. Module Overview

### 1.1 Package-level modules (measured)

| Package | Files | Lines | Primary files | Responsibility |
|---|---|---|---|---|
| `com.v2ray.ang` (root) | 3 | 559 | `AngApplication.kt` (51), `AppConfig.kt` (444), `MyFirebaseMessagingService.kt` (64) | `Application` bootstrap (MMKV, locale, WorkManager, theme); `AppConfig` = project-wide constant bag (pref keys, ports, broadcast actions, outbound tags, Aether binary names, message ids); FCM entry (fork-only) |
| `contracts` | 3 | 65 | `ServiceControl.kt` (38), `Tun2SocksControl.kt` (19), `IDialerService.kt` (8) | The three seams that let one core manager drive VPN / proxy-only / root shells, swap tun2socks implementations and swap the browser dialer |
| `core` | 12 | 4,792 | `CoreConfigManager.kt` (1,685), `CoreOutboundBuilder.kt` (899), `CoreServiceManager.kt` (718), `AetherMasqueJson.kt` (347), `CoreConfigContextBuilder.kt` (277), `AetherCoreManager.kt` (213), `AetherCore.kt` (152), `LauncherManager.kt` (141), `AetherDependency.kt` (138), `CoreNativeManager.kt` (126), `CoreConfigCapabilities.kt` (55), `CoreSettingsSource.kt` (41) | Engine layer: JNI bridge, JSON synthesis, routing/DNS/balancer compilation, start/stop/reload orchestration, run-mode selection, and the Aether child-process engine |
| `dto` | 23 | 1,047 | `V2rayConfig.kt` (469), `V2rayNShareItem.kt` (170), `AetherEndpoint.kt` (100) | Xray JSON schema (Gson), IPC payloads, editor/test result records, Aether endpoint/keys |
| `dto/entities` | 9 | 206 | `ProfileItem.kt` (133), `SubscriptionItem.kt`, `RulesetItem.kt`, `WebDavConfig.kt` | Persisted domain entities; one profile = one node, plus POLICYGROUP / PROXYCHAIN / AETHER variants |
| `enums` | 11 | 364 | `EConfigType.kt` (33 — 13 values incl. AETHER/POLICYGROUP/PROXYCHAIN), `AetherOption.kt` (97), `Language.kt` (57), `VpnInterfaceAddressConfig.kt` (39) | Closed vocabularies shared by parsers, builders and UI |
| `extension` | 4 | 295 | `ToastExt.kt` (124), `_Ext.kt` (108), `StringExt.kt`, `ListExt.kt` | Kotlin extension sugar (toasts, null/blank helpers, list reorder) |
| `fmt` | 11 | 1,022 | `FmtBase.kt` (177), `VmessFmt.kt` (180), `ShadowsocksFmt.kt` (125), `WireguardFmt.kt` (124), `AetherFmt.kt` (119), `Hysteria2Fmt.kt`, `SocksFmt.kt`, `TrojanFmt.kt`, `VlessFmt.kt`, `CustomFmt.kt`, `V2rayNFmt.kt` | Share-link ⇄ `ProfileItem` codecs (`parse()` / `toUri()`), one object per protocol/scheme |
| `handler` | 13 | 3,756 | `MmkvManager.kt` (1,078), `SettingsManager.kt` (696), `AngConfigManager.kt` (651), `NotificationManager.kt` (290), `SubscriptionUpdater.kt` (187), `WebDavManager.kt` (183), `AppLocaleManager.kt` (140), `SettingsChangeManager.kt` (120), `UpdateCheckerManager.kt` (109), `SpeedtestManager.kt` (94), `CertificateFingerprintManager.kt` (79), `ProfileReplacement.kt` (76), `OrphanProfileCleaner.kt` (53) | Persistence, global settings/migrations, import/export/subscription, notifications, WebDAV, locale, update check, cert-fingerprint fill |
| `helper` | 5 | 507 | `NotificationHelper.kt` (167), `MessageHelper.kt` (163), `FileChooserHelper.kt` (89), `PermissionHelper.kt`, `QRCodeScannerHelper.kt` | Cross-process messaging (broadcasts), notification channels, SAF picker, runtime permissions, ZXing scan launcher |
| `receiver` | 4 | 276 | `BootReceiver.kt` (106), `WidgetProvider.kt` (93), `TaskerReceiver.kt` (42), `WidgetClickReceiver.kt` (35) | Auto-start, home-screen widget, Tasker/Locale automation |
| `root` | 4 | 644 | `RootProxyManager.kt` (475), `RootManager.kt` (64), `RootShell.kt` (55), `RootLanSharing.kt` (50) | Root mode: iptables/ip-rule scripting, spawned `libhevsockstun.so`, LAN sharing |
| `service` | 12 | 2,537 | `DialerNativeService.kt` (775), `CoreVpnService.kt` (438), `SubscriptionUpdateService.kt` (223), `CoreTestService.kt` (188), `QSTileService.kt` (160), `RealPingWorkerService.kt` (155), `NetworkMonitor.kt` (151), `TProxyService.kt` (115), `CoreProxyOnlyService.kt` (106), `CoreRootService.kt` (100), `DialerWebviewService.kt` (74), `ProcessService.kt` (52) | Android service shells + two browser dialers + hev tun2socks wrapper + network handover monitor |
| `ui` (root pkg) | 5 | 911 | `ScannerActivity.kt` (467), `TranslatorsActivity.kt` (155), `AboutActivity.kt` (149), `UrlSchemeActivity.kt` (90), `AppSelection.kt` | QR scanner, share/VIEW entry point, static screens |
| `ui/base` | 4 | 249 | `BaseViewModel.kt` (121), `HelperBaseComponentActivity.kt` (89), `BaseComponentActivity.kt` (26), `ViewModelEvent.kt` | Compose host bases (edge-to-edge, theme, locale) + VM base |
| `ui/compose` | 8 | 1,606 | `Components.kt` (317), `SettingsItem.kt` (284), `Dialog.kt` (258), `SnackBar.kt` (222), `Scrollbar.kt` (205), `FormFields.kt`, `Theme.kt`, `Menu.kt` | The de-facto design system (there is no XML layout layer) |
| `ui/main` | 14 | 3,577 | `MainScreen.kt` (1,083), `MainViewModel.kt` (821), `MainServerPager.kt` (391), `MainActivity.kt` (289), `MainRepository.kt` (231), `MainDrawer.kt`, `MainTopBar.kt`, `MainGroupTab.kt`, `MainImportMenu.kt`, `MainBottomBar.kt`, `MainDialogs.kt`, `MainContract.kt`, `MainServiceEvent.kt`, `MainDataSource.kt` | Home screen: group tabs, server pager, connect FAB, import menus, dialogs, status/timer, broadcast→event bridge |
| `ui/server` | 15 | 3,092 | `ServerActivity.kt` (529), `BaseServerActivity.kt` (519), `ServerCustomConfigActivity.kt` (497), `ServerProxyChainActivity.kt` (353), `ServerGroupActivity.kt` (314), `ServerUiState.kt` (256), + 8 protocol editors | Profile editor family; `BaseServerActivity` owns the shared form and `saveServer()` |
| `ui/films` | 3 | 1,731 | `FilmsActivity.kt` (1,303), `CCloudRepository.kt` (393), `FilmModels.kt` | **Fork-only** streaming catalogue + ExoPlayer/HLS playback |
| `ui/settings` | 2 | 837 | `SettingsActivity.kt` (778), `SettingsViewModel.kt` | Every preference (UI / connection / VPN / core / DNS / mux / fragment / observatory / advanced / mode) |
| `ui/routing` | 3 | 908 | `RoutingSettingActivity.kt` (400), `RoutingEditActivity.kt` (317), `RoutingSettingsViewModel.kt` (191) | Ruleset list (drag-reorder) + single-rule editor (domain → outbound tag) |
| `ui/subscription` | 3 | 754 | `SubSettingActivity.kt` (382), `SubEditActivity.kt` (255), `SubscriptionsViewModel.kt` | Subscription CRUD, scheduling, per-sub testing |
| `ui/perappproxy` | 2 | 551 | `PerAppProxyActivity.kt` (285), `PerAppProxyViewModel.kt` (266) | Per-app VPN allow/deny lists fed to `VpnService.Builder` |
| `ui/apppicker` | 2 | 352 | `AppPickerActivity.kt` (205), `AppPickerViewModel.kt` (147) | Installed-app multi-select with icon loading |
| `ui/backup` | 2 | 553 | `BackupActivity.kt` (352), `BackupViewModel.kt` (201) | Local zip export/import + WebDAV |
| `ui/userasset` | 3 | 749 | `UserAssetActivity.kt` (408), `UserAssetUrlActivity.kt` (198), `UserAssetViewModel.kt` | Geo-asset (`.dat`) / ruleset URL management |
| `ui/logcat` | 2 | 325 | `LogcatActivity.kt` (249), `LogcatViewModel.kt` | In-app log viewer |
| `ui/checkupdate` | 2 | 186 | `CheckUpdateActivity.kt` (132), `CheckUpdateViewModel.kt` | GitHub release check + APK download |
| `ui/shortcut` | 5 | 303 | `TaskerActivity.kt` (180), `ScScannerActivity.kt`, `ScSwitchActivity.kt`, `ScStartActivity.kt`, `ScStopActivity.kt` | Launcher-shortcut / Tasker invisible activities (start/stop/switch run in the daemon process) |
| `util` | 10 | 1,575 | `Utils.kt` (551), `HttpUtil.kt` (347), `ZipUtil.kt` (128), `JsonUtil.kt` (114), `QRCodeDecoder.kt` (105), `SecretCipher.kt` (103), `LogUtil.kt`, `PackageUidResolver.kt`, `AppIconFetcher.kt`, `AppManagerUtil.kt` | Platform-light helpers: HTTP, JSON, QR, IP/CIDR math, zip, MMKV-value encryption, package→UID |

*(Root-package `ui` files are counted separately from the `ui/*` sub-packages; the 199-file total is the sum of all rows.)*

### 1.2 Two engines, one control plane

The fork ships **two independent tunnel engines**. Almost every architectural subtlety comes from their interaction.

| Engine | Form | Started by | Process | Data plane | Config surface |
|---|---|---|---|---|---|
| **Xray core** | `libv2ray.aar` + `libgojni.so` (Go mobile) | `core/CoreNativeManager` → `libv2ray.CoreController.startLoop(json, tunFd)` | `:RunSoLibV2RayDaemon` (in-process JNI) | inbounds `tun`/`socks`/`http` → routing → outbounds | a JSON document synthesised by `CoreConfigManager` |
| **Aether core** | `libaether.so` executable + `liblyrebird.so` (Tor PT) + `libpsiphon-tunnel-core.so` | `core/AetherCoreManager.ensureStarted()` via `ProcessBuilder` | child process of the daemon (executed from `nativeLibraryDir`, which works only because `packaging.jniLibs.useLegacyPackaging = true`) | WARP / MASQUE(h2,h3) / Tor chains → loopback SOCKS5 `127.0.0.1:1819` (or `:1820` for Tor modes) | command-line arguments only (`AetherCore.arguments`), no config file |

Aether has no routing/DNS of its own: `CoreOutboundBuilder.toOutboundAether()` emits a plain `socks` outbound pointing at `AetherDependency.dialPort(profile)`. Custom-JSON profiles that contain a `"protocol":"masque"` outbound are rewritten by `AetherMasqueJson.convert()` into the same loopback SOCKS outbound before Xray sees them.

### 1.3 Run modes — one core manager, several service shells

| Mode | Service (manifest process) | Interface to the core | Traffic path |
|---|---|---|---|
| **VPN** (default) | `CoreVpnService` (`:RunSoLibV2RayDaemon`) | `CoreServiceManager.startCoreLoop(fd)` → `startLoop(json, fd)` | app → TUN → Xray `tun` inbound → routing → outbound |
| **VPN + HEV tunnel** | `CoreVpnService` + `TProxyService` | TUN fd handed to `hev-socks5-tunnel` JNI; Xray gets `tunFd = 0` | app → TUN → hev → `127.0.0.1:<socksPort>` → Xray SOCKS inbound |
| **Proxy only** | `CoreProxyOnlyService` | `startCoreLoop(null)` → `startLoop(json, 0)` | LAN/other apps → SOCKS + HTTP inbound |
| **Root (system-wide)** | `CoreRootService` + `RootProxyManager` | `startCoreLoop(null)` + root-spawned `libhevsockstun.so` + iptables MARK / `ip rule` | device traffic → `utun7788` → hev → SOCKS inbound |
| **Latency test** | `CoreTestService` + `RealPingWorkerService` | `Libv2ray.measureOutboundDelay(json, url)` per node | no long-lived loop |
| **Subscription refresh** | `SubscriptionUpdateService` + WorkManager (`:bg`) | HTTP fetch → `AngConfigManager` | WorkManager → `:bg` → daemon |
| **Aether tunnel** | any of the above; `AetherCoreManager` child process | SOCKS outbound from Xray to `127.0.0.1:1819/1820` | app → TUN → Xray → socks out → Aether → exit |

### 1.4 Process layout (critical, easy to miss)

```
  ":" (UI process)                       ":RunSoLibV2RayDaemon"                     ":bg"
  ─────────────────────                  ────────────────────────────────────      ────────────────────────
  AngApplication                         CoreVpnService / CoreProxyOnlyService      RemoteWorkManagerService
  every Activity + ViewModel             CoreRootService / CoreTestService           └ SubscriptionUpdater tasks
  MmkvManager (MMKV mmap files)          SubscriptionUpdateService
  MainRepository (BroadcastReceiver)     QSTileService / WidgetProvider / WidgetClickReceiver
  MyFirebaseMessagingService (FCM)       BootReceiver / TaskerReceiver / Sc* activities
                                         ↓ libgojni.so + libhev-socks5-tunnel.so
                                         ↓ libaether.so (child process)
  UI ──── intents / broadcasts ──────────┘
        AppConfig.BROADCAST_ACTION_SERVICE  = "<pkg>.action.service"
        AppConfig.BROADCAST_ACTION_ACTIVITY = "<pkg>.action.activity"
        guarded by the signature permission "<pkg>.permission.INTERNAL"
```

`LauncherManager.startContextService()` deliberately **does not** check `isRunning()` in the UI process
(source comment: native libraries must not be loaded in the UI process). All live core state lives in the
daemon and is observed by the UI only through broadcasts: `MainRepository` → `MainServiceEvent` →
`MainViewModel`. `CoreNativeManager.cachedVersion()` reads the core version from MMKV so `AboutActivity`
never has to load `libgojni.so`.

---

### 1.5 Entry points at a glance

| Entry point | File | Role (2–3 lines) |
|---|---|---|
| Manifest | `AndroidManifest.xml` | Declares `AngApplication`, 34 activities, 9 services (6 in `:RunSoLibV2RayDaemon`, `RemoteWorkManagerService` in `:bg`, FCM, AppLocales holder), 4 receivers, the `BIND_VPN_SERVICE`-guarded `CoreVpnService`, the signature `permission.INTERNAL`, and exported surfaces: `MainActivity` (launcher), `UrlSchemeActivity` (`v2rayng://` + `SEND text/plain`), `TaskerActivity`/`TaskerReceiver`, `WidgetProvider`, `QSTileService`, `BootReceiver`. |
| `AngApplication` | root | Process `onCreate`: `MmkvManager.initialize` → `AppLocaleManager.initialize` → `WorkManager` (default process `:bg`) → `SettingsManager.initApp` (defaults/migrations) → `ThemeManager.refresh`. No engine work happens here. |
| `MainActivity` | `ui/main/MainActivity.kt` | UI entry. Owns the Compose host, the VPN-permission launcher, the profile-editor result launcher (`ProfileEditorResult`), the settings result launcher (`SettingsChangeManager`), FAB connect/disconnect, import (QR/clipboard/file), navigation to 10 screens. |
| `CoreVpnService` | `service/CoreVpnService.kt` | The `VpnService` shell: foreground notification, single-flight `Mutex` start lock (stale after 90 s), `Builder` setup (MTU/address/routes/DNS/per-app/HTTP proxy), `establish()`, optional HEV tun2socks, then `CoreServiceManager.startCoreLoop(fd)`. `stopAllService()` is the single teardown path. |
| `CoreServiceManager` | `core/CoreServiceManager.kt` | The orchestrator: one `CoreController`, one broadcast receiver, `coreLock`, start/stop/reload, Aether boot, capability fallback, dialers, `NetworkMonitor`, traffic stats, delay test, `XrayProcessFinder`. All service shells share it. |
| `CoreNativeManager` | `core/CoreNativeManager.kt` | The JNI seam: `Seq.setContext`, `Libv2ray.initCoreEnv(assetPath, deviceId)`, `newCoreController`, `measureOutboundDelay`, `reconcileBrowserDialer`, version caching. Thread-safe one-shot init. |
| `LauncherManager` | `core/LauncherManager.kt` | Run-mode switchboard used by UI/receivers: validates the selected profile, refreshes the runtime SOCKS port, then starts `CoreRootService` / `CoreVpnService` / `CoreProxyOnlyService`; also `stopService`/`restartService(+OrStart)` via broadcasts. |
| `AngConfigManager` + `MmkvManager` | `handler/` | The data entry: share-link/JSON parsing, subscription import/update, share-out, plus the 7-store MMKV repository every other layer reads from. |
| `SettingsActivity` | `ui/settings/SettingsActivity.kt` | All configurable behaviour: UI/theme/language, VPN (IPv6, DNS, MTU, HEV, bypass-LAN, interface address), core (sniffing, route-only, local proxy, proxy sharing, ports, credentials, remote DNS, QUIC, Telegram routing, dns hosts, log level), mux, fragment, TCP keepalive, observatory, advanced (auto-start, delay URLs, real-ping concurrency), mode (VPN/proxy/root + root LAN sharing). Writes straight to MMKV; restart flags go through `SettingsChangeManager`. |
| `AetherCoreManager` | `core/AetherCoreManager.kt` | Starts/stops the `libaether.so` child process, waits for its SOCKS listener, relays its log. Called only from `CoreServiceManager`. |
| Receivers / tile / widget | `receiver/*`, `service/QSTileService.kt`, `ui/shortcut/*` | Auto-start after boot/unlock/app-update (`BootReceiver`), Tasker `FIRE_SETTING` (`TaskerReceiver`), widget + widget clicks, quick-settings tile, launcher shortcuts — all route to `LauncherManager` or `MessageHelper` and never touch the core directly. |
| `UrlSchemeActivity` | `ui/UrlSchemeActivity.kt` | External inbound surface: `v2rayng://install-config` / `install-sub` and shared plain text; forwards to `MainViewModel`. |

---

## 2. Directory Tree (annotated)

```
D:/V2m/V2rayNG
├── build.gradle.kts | settings.gradle.kts | gradle.properties
├── gradle/libs.versions.toml        # version catalog (Kotlin 2.4.10, Compose BOM 2026.06.01, okhttp 5.4.0, mmkv 1.3.16)
├── CLINE_ARCHITECTURE.md            # ← this document
├── CORE_CAPABILITY_AUDIT.md         # pre-existing: which Xray keys the bundled .so accepts
├── issues_analysis.md, ISSUES_ANALYSIS_FULL.md, VLESS_DNS_*.md
└── app
    ├── build.gradle.kts             # appId com.v2m.app, minSdk 29, jniLibs.srcDirs("libs"),
    │                                # flavours fdroid/playstore, ABI splits, Firebase + media3 + camerax
    ├── libs/                        # ← the real native layer (there is NO app/src/main/jniLibs)
    │   ├── libv2ray.aar (57 MB)      # Go mobile binding: packages libv2ray.* and go.Seq
    │   ├── libv2ray-sources.jar      # Java sources of that binding
    │   └── arm64-v8a/ | armeabi-v7a/
    │       ├── libgojni.so           # Xray core (35 MB / 34 MB)
    │       ├── libaether.so          # Aether/WARP/MASQUE core, executed as a child process (18 MB / 13 MB)
    │       ├── liblyrebird.so        # Tor pluggable transport used by Aether (15 MB)
    │       ├── libpsiphon-tunnel-core.so
    │       ├── libhev-socks5-tunnel.so   # in-process tun2socks JNI (TProxyService)
    │       ├── libhevsockstun.so         # same project, standalone root binary (RootProxyManager)
    │       ├── libmmkv.so
    │       └── libimage_processing_util_jni.so, libsurface_util_jni.so, libandroidx.graphics.path.so
    └── src
        ├── test/java/com/v2ray/ang/  # 13 JVM tests (see §5.5)
        ├── dev/ | fdroid/ | pre_release/  # flavour string overrides
        └── main
            ├── AndroidManifest.xml   # 34 activities · 9 services · 4 receivers · 10 permissions
            ├── assets/
            │   ├── v2ray_config.json / v2ray_config_with_tun.json   # Xray JSON templates
            │   ├── custom_routing_{white,black,global,white_iran,white_russia}  # routing presets
            │   ├── geoip.dat (17 MB) / geosite.dat (7.7 MB)          # bundled geo data
            │   ├── mycert.crt / mycert.key                           # demo TLS material
            │   ├── proxy_package_name                                  # app→package list used by UI
            │   ├── translators.json / open_source_licenses.html
            ├── res/
            │   ├── layout/widget_switch.xml      # the ONLY layout (app widget)
            │   ├── xml/{app_widget_provider,shortcuts,backup_rules,data_extraction_rules,
            │   │        network_security_config,cache_paths}.xml
            │   ├── values*/                      # 9 locales + night + sw360dp
            │   └── drawable*/ mipmap*/ font/
            └── java/com/v2ray/ang/
                ├── AngApplication.kt · AppConfig.kt · MyFirebaseMessagingService.kt
                ├── contracts/     # ServiceControl · Tun2SocksControl · IDialerService
                ├── core/          # CoreServiceManager · CoreConfigManager · CoreOutboundBuilder
                │                  # CoreConfigContextBuilder · CoreNativeManager · LauncherManager
                │                  # CoreConfigCapabilities · CoreSettingsSource (test seam)
                │                  # AetherCore · AetherCoreManager · AetherDependency · AetherMasqueJson
                ├── dto/ + dto/entities/      # Xray JSON model, IPC payloads, ProfileItem/SubscriptionItem
                ├── enums/         # EConfigType · AetherProtocol/Transport/Tor · RoutingType · NetworkType …
                ├── extension/     # toasts, null/blank helpers, list reorder
                ├── fmt/           # one codec per share-link scheme (vmess, vless, ss, trojan, socks,
                │                  #   wireguard, hysteria2, v2rayn, custom, aether)
                ├── handler/       # MmkvManager · SettingsManager · AngConfigManager · NotificationManager
                │                  # SubscriptionUpdater · WebDavManager · AppLocaleManager · SpeedtestManager
                │                  # SettingsChangeManager · UpdateCheckerManager · CertificateFingerprintManager
                │                  # ProfileReplacement · OrphanProfileCleaner
                ├── helper/        # MessageHelper · NotificationHelper · FileChooserHelper · PermissionHelper
                ├── receiver/      # BootReceiver · TaskerReceiver · WidgetProvider · WidgetClickReceiver
                ├── root/          # RootProxyManager · RootManager · RootShell · RootLanSharing
                ├── service/       # CoreVpnService · CoreProxyOnlyService · CoreRootService · CoreTestService
                │                  # SubscriptionUpdateService · QSTileService · TProxyService · NetworkMonitor
                │                  # RealPingWorkerService · DialerNativeService · DialerWebviewService
                │                  # ProcessService (dead — see §5.4)
                ├── ui/            # ScannerActivity · UrlSchemeActivity · AboutActivity · TranslatorsActivity
                │   ├── base/ · compose/                 # Compose host + design system
                │   ├── main/ · server/ · settings/ · routing/ · subscription/
                │   ├── perappproxy/ · apppicker/ · backup/ · userasset/ · logcat/ · checkupdate/ · shortcut/
                │   └── films/                            # fork-only video feature
                └── util/          # Utils · HttpUtil · JsonUtil · LogUtil · QRCodeDecoder · SecretCipher
                                   # ZipUtil · PackageUidResolver · AppIconFetcher · AppManagerUtil
```
---

## 3. Component Dependency Diagram

### 3.1 UI layer → data & control

```mermaid
flowchart LR
  subgraph Entry["Entry points"]
    MainActiv["ui/main/MainActivity"]
    UrlScheme["ui/UrlSchemeActivity<br/>v2rayng:// + SEND text/plain"]
    Scanner["ui/ScannerActivity<br/>CameraX + ZXing"]
    ScActs["ui/shortcut/Sc{Start,Stop,Switch,Scanner}Activity<br/>process :RunSoLibV2RayDaemon"]
    Tasker["ui/shortcut/TaskerActivity"]
  end

  subgraph Home["ui/main"]
    MainScreen["MainScreen + MainServerPager<br/>+ MainDrawer + MainTopBar + GroupTabBar"]
    MainVM["MainViewModel<br/>30 MainAction branches"]
    MainRepo["MainRepository : MainDataSource<br/>BroadcastReceiver on .action.activity"]
  end

  subgraph Editors["ui/server"]
    Base["BaseServerActivity<br/>shared form + saveServer()"]
    Proto["Server{Vmess,Vless,SS,Trojan,Socks,Http,Wg,Hy2}Activity"]
    Custom["ServerCustomConfigActivity"]
    Group["ServerGroupActivity / ServerProxyChainActivity"]
  end

  subgraph Rest["Other screens"]
    Settings["ui/settings/SettingsActivity"]
    Routing["ui/routing/*"]
    Subs["ui/subscription/*"]
    PerApp["ui/perappproxy/*"]
    Backup["ui/backup/*"]
    Assets["ui/userasset/*"]
    Films["ui/films/* (fork-only)"]
  end

  MainActiv --> MainScreen --> MainVM --> MainRepo
  MainActiv -->|startActivityForResult| Proto & Custom & Group
  MainActiv -->|navigateTo| Settings & Routing & Subs & PerApp & Backup & Assets & Films
  MainActiv -->|LauncherManager.start/stop/restart| Daemon[["core/LauncherManager"]]
  Scanner -->|raw text| MainVM
  UrlScheme --> MainVM
  ScActs --> Daemon
  Tasker --> Daemon
  Proto --> Base
  Base --> Mk["handler/MmkvManager"]
  Custom --> Mk
  Group --> Mk
  Settings --> Sm["handler/SettingsManager"]
  Settings --> Scm["handler/SettingsChangeManager<br/>restart/refresh flags"]
  Routing --> Sm
  Subs --> Acm["handler/AngConfigManager"]
  Films --> CCloud["CCloudRepository<br/>Proxy.NO_PROXY"]
  MainRepo -.->|MainServiceEvent| MainVM
```

`SettingsChangeManager.consumeRestartService()/consumeSetupGroupTab()` is how a settings screen tells
`MainActivity` that the daemon must be restarted after returning — the settings screens themselves never
touch the service.

### 3.2 Daemon process → core, storage and the JNI boundary

```mermaid
flowchart TD
  subgraph Daemon[":RunSoLibV2RayDaemon"]
    Vpn["service/CoreVpnService"]
    ProxyOnly["service/CoreProxyOnlyService"]
    RootS["service/CoreRootService"]
    TestS["service/CoreTestService"]
    SubS["service/SubscriptionUpdateService"]
    QS["service/QSTileService"]
    Boot["receiver/BootReceiver"]
    Tasker["receiver/TaskerReceiver"]
    Widget["receiver/WidgetProvider + WidgetClickReceiver"]
  end

  LM["core/LauncherManager"]
  Boot --> LM
  Tasker --> LM
  Widget --> LM
  QS --> LM
  LM --> Vpn & ProxyOnly & RootS

  Vpn --> CSM["core/CoreServiceManager"]
  ProxyOnly --> CSM
  RootS --> CSM
  RootS --> RPM["root/RootProxyManager<br/>iptables · ip rule · libhevsockstun.so"]
  Vpn --> TPS["service/TProxyService<br/>hev-socks5-tunnel JNI"]
  Vpn --> RLS["root/RootLanSharing"]

  CSM --> CCM["core/CoreConfigManager"]
  CSM --> CNM["core/CoreNativeManager"]
  CSM --> NM["service/NetworkMonitor"]
  CSM --> Notif["handler/NotificationManager"]
  CSM --> Dialers["DialerNativeService (OkHttp)<br/>DialerWebviewService (WebView)"]
  CSM --> Mk["handler/MmkvManager"]
  CSM --> Sm["handler/SettingsManager"]
  CSM --> AethMgr["core/AetherCoreManager"]

  CCM --> CCB["core/CoreConfigContextBuilder"]
  CCM --> COB["core/CoreOutboundBuilder"]
  CCM --> AMJ["core/AetherMasqueJson"]
  CCM --> CAP["core/CoreConfigCapabilities"]
  CCM --> Mk & Sm
  CCB --> Mk & Sm
  COB --> Sm
  COB --> ADep["core/AetherDependency"]
  COB --> CAP
  AethMgr --> AethCore["core/AetherCore (argv model)"]
  TestS --> RPW["service/RealPingWorkerService"] --> CCM
  RPW --> CNM
  SubS --> Acm["handler/AngConfigManager"]
  Acm --> Fmt["fmt/*Fmt"]
  Acm --> Mk

  subgraph Native["JNI / executable boundary"]
    Libv2ray["libv2ray.Libv2ray<br/>initCoreEnv · measureOutboundDelay ·<br/>newCoreController · checkVersionX ·<br/>fetchTlsCertSha256 · fetchQuicCertSha256"]
    CC["libv2ray.CoreController<br/>startLoop(json,fd) · stopLoop · isRunning ·<br/>measureDelay · queryAllOutboundTrafficStats ·<br/>registerProcessFinder"]
    GoSeq["go.Seq.setContext"]
    HvJni["TProxyStartService / Stop / IsRunning / GetStats"]
    RootBin["root: libhevsockstun.so + iptables"]
  end

  CNM --> Libv2ray & GoSeq
  CSM --> CC
  TPS --> HvJni
  RPM --> RootBin

  Libv2ray -.-> GOJNI[("libgojni.so = Xray")]
  CC -.-> GOJNI
  HvJni -.-> HEVSO[("libhev-socks5-tunnel.so")]
  RootBin -.-> HEVBIN[("libhevsockstun.so")]
  AethMgr -.-> AETH[("libaether.so child process")]
  Mk -.-> MMKV[("libmmkv.so · files/mmkv/<ID>*")]
  Vpn --> VpnBuilder["VpnService.Builder.establish() → ParcelFileDescriptor"]
  CC --> ConnMgr["ConnectivityManager.getConnectionOwnerUid()"]
```

### 3.3 Aether subsystem (second engine)

```mermaid
flowchart TD
  Prof["ProfileItem configType = AETHER (500)<br/>aetherProtocol / aetherTransport / aetherTor"]
  CustomJson[("Custom JSON profile<br/>with a masque outbound")]
  Rules["RulesetItem outboundTag<br/>(routing targets)"]

  Dep["core/AetherDependency.resolveFor(guid)<br/>None / Single / Unusable / Conflicting"]
  CoreMdl["core/AetherCore.of(profile)<br/>argv + socksPort + torPort + problem"]
  MasqueJson["core/AetherMasqueJson<br/>coreOf() · convert() · dropUnreachableInboundRules()"]
  Mgr["core/AetherCoreManager<br/>ensureStarted() · stop() · isAvailable()"]
  Bin[("libaether.so<br/>nativeLibraryDir")]
  Socks[("loopback SOCKS5 127.0.0.1:1819 / :1820")]

  Cob["core/CoreOutboundBuilder.toOutboundAether()<br/>socks outbound to AetherDependency.dialPort()"]
  Ccm["core/CoreConfigManager<br/>custom JSON rewritten before start"]
  Csm["core/CoreServiceManager.launchCore()<br/>tunnel first, Xray second"]

  Prof --> CoreMdl
  CustomJson --> MasqueJson --> CoreMdl
  Rules --> Dep
  Prof --> Dep
  CustomJson --> Dep
  Dep --> Mgr
  CoreMdl --> Mgr
  Mgr -->|ProcessBuilder| Bin
  Bin --> Socks
  Socks --> Cob
  Prof --> Cob
  Cob --> Ccm
  MasqueJson --> Ccm
  Csm --> Dep
  Csm --> Mgr
  Ccm -->|startLoop json| Xray[("Xray core")]
```

Rules that the code enforces and that matter for later analysis:

1. **At most one Aether core per run.** Two profiles with different arguments resolve to
   `Resolution.Conflicting` and the start is aborted (`CoreServiceManager.ensureAetherCore()` throws).
2. **Ordering.** Aether must be listening *before* `startLoop(json, fd)`, otherwise Xray starts against a
   closed port; `AetherCoreManager.awaitListeners()` polls the SOCKS port for up to 25 s.
3. **Identity = argv.** Re-requesting the same `identity()` after a network handover is a no-op, so
   `reloadCore()` does not restart the tunnel.
4. **Custom MASQUE.** `AetherDependency.resolveCustom()` and `CoreConfigManager` both derive arguments from
   the same file via `AetherMasqueJson.coreOf()`; the file itself is never rewritten in storage.

### 3.4 Storage map (no SQLite anywhere)

`handler/MmkvManager` owns **seven** MMKV stores (`mmkv/<ID>` under the app files dir):

| Store ID | Content | Main API |
|---|---|---|
| `MAIN` | selected server guid, selected subscription id, start-on-boot, WebDAV config | `getSelectServer`, `encodeStartOnBoot`, `encodeWebDavConfig` |
| `PROFILE_FULL_CONFIG` | `ProfileItem` JSON per guid (encrypted for secret fields via `SecretCipher`) | `encodeServerConfig` / `decodeServerConfig` |
| `SERVER_RAW` | raw CUSTOM JSON per guid | `encodeServerRaw` / `decodeServerRaw` |
| `SERVER_AFF` | per-guid subscription affiliation + test delay | `decodeServerAffiliationInfo`, `encodeServerTestDelayMillis` |
| `SUB` | `SubscriptionItem` JSON + subscription id list | `encodeSubscription`, `decodeSubsList` |
| `ASSET` | geo-asset URL entries + cache | `encodeAsset`, `decodeAssetUrls` |
| `SETTING` | every `PREF_*` key, including `PREF_ROUTING_RULESET` (`RulesetItem` list) and capability verdicts | `encodeSettings` / `decodeSettings*` |

`encodeSecure`/`decodeSecure` wrap `util/SecretCipher.encrypt()` (Android Keystore AES/GCM) and fall back
to plaintext if the keystore is unavailable. `handler/OrphanProfileCleaner` and
`handler/ProfileReplacement` reconcile lists across stores after deletes/imports.
---

## 4. Critical Data Flows

### 4.1 Import config — QR / clipboard / file / URL scheme → parse → store → UI

```mermaid
sequenceDiagram
  autonumber
  actor U as User
  participant Src as "ScannerActivity / Clipboard / FileChooser / UrlSchemeActivity / SubSetting"
  participant MA as ui/main/MainActivity
  participant VM as MainViewModel
  participant Repo as MainRepository
  participant ACM as handler/AngConfigManager
  participant FMT as "fmt/*Fmt.parse()"
  participant MK as handler/MmkvManager
  participant MM as "MMKV stores"
  participant UI as "MainScreen / MainServerPager"

  U->>Src: scan QR / paste / pick file / open v2rayng://install-config
  Src->>MA: raw text (or MainAction.ImportBatchConfig)
  MA->>VM: onAction(MainAction.ImportBatchConfig(text))
  VM->>Repo: importBatchConfig(text, groupId, append)
  Note over Repo: Dispatchers.IO
  Repo->>ACM: importBatchConfig(server, subid, append)
  ACM->>ACM: Utils.decode() → parseBatchConfig()
  ACM->>FMT: scheme match vmess / vless / ss / trojan / wg / hy2 / socks / v2rayn / aether / custom
  FMT-->>ACM: ProfileItem
  ACM->>MK: saveServerProfiles(profiles, subid)
  MK->>MM: encodeServerConfig(guid) + encodeServerList(list, subid)
  opt payload was a subscription URL
    ACM->>ACM: parseBatchSubscription() → updateConfigViaSub()
  end
  ACM-->>Repo: Pair(importedCount, subscriptionCount)
  Repo-->>VM: counts
  VM->>MK: decodeSubscriptions() / decodeServerList() / decodeServerConfig()
  MK-->>VM: GroupMapItem + ServersCache
  VM-->>UI: MainUiState (Compose state) → list redraw
```

`AngConfigManager.parseConfig()` tries `Utils.decode()` first, so base64-wrapped and plain payloads both
work. Imports are idempotent per GUID; a CUSTOM profile is stored through `parseCustomConfigServer()`
into the `SERVER_RAW` store. `AetherFmt` adds the `aether://` scheme.

### 4.2 Start VPN — tap → service → engine init → TUN → traffic

```mermaid
sequenceDiagram
  autonumber
  actor U as User
  participant MA as ui/main/MainActivity
  participant LM as core/LauncherManager
  participant SM as handler/SettingsManager
  participant VS as service/CoreVpnService
  participant CSM as core/CoreServiceManager
  participant CCM as core/CoreConfigManager
  participant AD as core/AetherDependency
  participant AM as core/AetherCoreManager
  participant CNM as core/CoreNativeManager
  participant CC as "libv2ray.CoreController"
  participant TPS as service/TProxyService
  participant NM as service/NetworkMonitor

  U->>MA: tap connect FAB (handleFabAction)
  MA->>MA: requestServiceStart(): if VPN mode → VpnService.prepare(this)
  MA->>LM: startService(this)
  LM->>SM: refreshRuntimeSocksPort(); isRootMode() / isVpnMode()
  LM->>VS: startForegroundService(Intent CoreVpnService)
  VS->>VS: onStartCommand → ensureForeground(); startLock.tryLock() (stale >90 s released)
  VS->>VS: worker.launch → setupVpnService()
  VS->>VS: configureVpnService(): MTU, /30 address, routes or LAN list, IPv6,<br/>DNS (IP-only filter), per-app allow/deny, HTTP proxy
  VS->>VS: builder.establish() → mInterface
  VS->>VS: runTun2socks(): HEV enabled → TProxyService.startTun2Socks()
  VS->>CSM: startCoreLoop(mInterface)
  CSM->>CCM: launchCore() → getV2rayConfig(service, guid)
  Note over CCM: legacy-custom-vless | custom-json | unified<br/>CoreConfigContextBuilder → CoreOutboundBuilder<br/>+ assets/v2ray_config.json + routing/DNS/balancer/fragment
  CSM->>AD: resolveFor(guid)
  AD-->>CSM: None / Single / Unusable / Conflicting
  CSM->>AM: ensureStarted(core)  (Single only)
  CSM->>CNM: initCoreEnv(service) / newCoreController(CoreCallback)
  CSM->>CC: startLoop(json, tunFd)   [tunFd = 0 for HEV, proxy-only and root modes]
  CSM->>NM: startNetworkMonitor() → register()
  CSM->>CSM: NotificationManager.showNotification + startSpeedNotification
  CSM-->>MA: broadcast MSG_STATE_START_SUCCESS on "<pkg>.action.activity"
  MA->>MA: MainViewModel ← MainServiceEvent.StateStartSuccess → status Connected
  Note over CC: app → TUN fd → Xray tun/socks inbound → routing → outbound
```

* **Stop:** `MSG_STATE_STOP` → `CoreServiceManager.ReceiveMessageHandler` → `control.stopService()` →
  `CoreVpnService.stopAllService()`: stop HEV → `RootLanSharing.stopClientSharing()` → `stopCoreLoop()`
  (latch-waited `coreController.stopLoop()`, 400 ms) → `AetherCoreManager.stop()` → close fd.
* **Restart:** `MSG_STATE_RESTART` (ordered broadcast) → `stopService()`, `delay(500)`,
  `LauncherManager.startService(appContext)` → full rebuild with the new JSON.
* **Handover:** `NetworkMonitor` → `reloadCore()` → `stopLoop()` + `launchCore(..., isReload = true)`
  (no start-success broadcast, timer kept), guarded by `isReloading` and the `coreLock` `ReentrantLock`.
* **Capability fallback:** if `startLoop` returns with `isRunning == false`, `startLoopWithCapabilityFallback()`
  retries at most twice, dropping `dns.queryStrategy` and then the `-udp443` flow variant, and remembers the
  verdict in `CoreConfigCapabilities` (MMKV, shared by all processes).

### 4.3 Profile edit — UI → validate → persist → *full restart* (no hot reload)

```mermaid
sequenceDiagram
  autonumber
  actor U as User
  participant MA as ui/main/MainActivity
  participant SA as "ui/server/Server*Activity"
  participant BS as ui/server/BaseServerActivity
  participant MK as handler/MmkvManager
  participant PR as "ProfileEditorResult (result Intent)"
  participant LM as core/LauncherManager
  participant CSM as core/CoreServiceManager
  participant VS as service/CoreVpnService

  U->>MA: long-press server → Edit (MainAction.EditServer)
  MA->>SA: startActivityForResult(guid, isRunning, createConfigType, subscriptionId)
  SA->>BS: form state (ServerUiState) + shared network/TLS/fragment sections
  U->>SA: Save
  SA->>BS: validateBasicConfig() / validateProtocolConfig() / validateCommonConfig()
  BS->>MK: encodeServerConfig(guid, ProfileItem)  (+ encodeServerList when new)
  BS-->>SA: saved guid
  SA->>PR: ACTION_SAVED + EXTRA_GUID + EXTRA_RESTART_SERVICE
  PR-->>MA: setResult(RESULT_OK, data)
  MA->>MA: profileEditorLauncher → onAction(RefreshGroups)
  alt restart requested OR the edited profile is the selected one
    MA->>LM: restartService(this)
    LM->>CSM: sendOrderedBroadcast(MSG_STATE_RESTART)
    CSM->>VS: control.stopService()
    CSM->>LM: delay(500) → startService(appContext)  → full JSON rebuild
  else service not running
    LM-->>MA: no-op (config is read on next start)
  end
```

There is **no live rebuild of a running config**: saving a profile (or the selected one) restarts the whole
service. The only in-place reload is `CoreServiceManager.reloadCore()` for network handovers. Settings
screens do not call the service at all — they set flags in `SettingsChangeManager`, which `MainActivity`
consumes when the settings screen returns.

### 4.4 Routing decision — packet → Xray → direct / proxy / block

Two independent routing layers exist; keep them apart.

**(a) Packet ownership (Kotlin ↔ native callback, only when process routing is usable)**

```mermaid
sequenceDiagram
  autonumber
  participant App as "App inside TUN"
  participant TUN as "TUN (VpnService fd)"
  participant Core as "Xray (libgojni.so)"
  participant PF as "XrayProcessFinder (CoreServiceManager)"
  participant CM as "ConnectivityManager"

  App->>TUN: TCP/UDP packet
  TUN->>Core: read from fd (tun or socks inbound)
  Core->>PF: findProcessByConnection(network, srcIP, srcPort, destIP, destPort)
  PF->>CM: getConnectionOwnerUid(proto, src, dst)   [API 29+]
  CM-->>PF: uid
  PF-->>Core: uid (or -1)
  Note over Core: uid feeds per-app rules and outbound selection<br/>enabled only when SettingsManager.canUseProcessRouting()
```

**(b) Config-level rules compiled before the core starts**

```mermaid
flowchart LR
  MK[("MMKV SETTING: PREF_ROUTING_RULESET<br/>RulesetItem{domain, ip, port, outboundTag, enabled}")] --> CCB["CoreConfigContextBuilder<br/>collectRoutingDomainRulesForDns()"]
  SET[("MMKV settings: sniffing, routeOnly, fakeDns,<br/>localDns, domain strategy, mux, fragment")] --> CCM["CoreConfigManager"]
  CCB -->|"resolve tag → ProfileItem / chain / policy group"| CCM
  CCM -->|"routing.rules[] (ordered)"| JSON["v2ray_config JSON"]
  CCM -->|"dns.servers / dns.hosts / fakedns"| JSON
  CCM -->|"balancers + observatory"| JSON
  JSON --> CORE[("Xray core")]
  CORE --> OUT1["outbound proxy → server / chain / balancer"]
  CORE --> OUT2["outbound direct → freedom"]
  CORE --> OUT3["outbound block → blackhole"]
  CORE --> OUT4["outbound fragment / dns-module / domestic-dns"]
  subgraph VpnLevel["VpnService level (bypasses CoreConfigManager)"]
    PA["PREF_PER_APP_PROXY + PREF_BYPASS_APPS<br/>→ addAllowedApplication / addDisallowedApplication"]
    LAN["routingRulesetsBypassLan()<br/>→ AppConfig.ROUTED_IP_LIST instead of 0.0.0.0/0"]
  end
  PA --> CORE
  LAN --> CORE
```

Fixed outbound tags come from `AppConfig`: `proxy`, `direct`, `block`, `fragment`, `dns-module`,
`domestic-dns`, `balancer-main` (+ `balancer` prefix). The DNS module's own traffic is pinned to the proxy
outbound by a rule inserted at index 0 (`appendPreRules`). A routing tag that names a profile is resolved by
`SettingsManager.getServerViaRemarks()`; a missing profile falls back to `proxy` at routing time.

### 4.5 Aether tunnel boot (fork-specific supplement)

```mermaid
sequenceDiagram
  autonumber
  participant CSM as core/CoreServiceManager
  participant AD as core/AetherDependency
  participant AM as core/AetherCoreManager
  participant P as "libaether.so (child process)"
  participant CCM as core/CoreConfigManager
  participant X as "Xray core"

  CSM->>AD: resolveFor(guid)
  AD->>AD: selected profile + every enabled routing tag's profile
  AD-->>CSM: None / Single(core) / Unusable / Conflicting
  alt Single
    CSM->>AM: ensureStarted(core)
    AM->>AM: core.problem? → refuse; identity == running? → reuse
    AM->>P: ProcessBuilder(argv).directory(nativeLibraryDir)
    AM->>AM: awaitListeners(socksPort) ≤ 25 s
    AM-->>CSM: true
  else Unusable or Conflicting
    CSM-->>CSM: error(message) → start aborted, no half-open tunnel
  end
  CSM->>CCM: getV2rayConfig(service, guid)
  CCM-->>CSM: JSON whose outbound is socks → 127.0.0.1:dialPort
  CSM->>X: startLoop(json, tunFd)
  Note over CSM,X: stop path: stopLoop → AetherCoreManager.stop() (SIGTERM, 1.5 s, then kill)
```

---

## 5. Hot Spots & Red Flags

### 5.1 Files with > 20 imports (coupling magnets)

| File | Imports | Lines | Why it is a hotspot |
|---|---|---|---|
| `ui/films/FilmsActivity.kt` | 99 | 1,303 | fork-only mega-screen: catalogue, filters, bottom sheet, ExoPlayer, HLS |
| `ui/main/MainScreen.kt` | 98 | 1,083 | composable root of the home screen, pulls every main-package sibling |
| `ui/ScannerActivity.kt` | 73 | 467 | CameraX + ZXing + Compose interop |
| `ui/server/ServerCustomConfigActivity.kt` | 72 | 497 | full JSON editor + validation + file import |
| `ui/userasset/UserAssetActivity.kt` | 68 | 408 | asset download/delete/install UI |
| `ui/subscription/SubSettingActivity.kt` | 65 | 382 | subscription list + per-sub test + menus |
| `ui/routing/RoutingSettingActivity.kt` | 62 | 400 | ruleset list + preset reset + drag-reorder |
| `ui/compose/Components.kt` | 60 | 317 | design-system grab bag |
| `ui/main/MainServerPager.kt` | 59 | 391 | server cards (two layouts), flags, per-item menus |
| `ui/server/ServerActivity.kt` | 56 | 529 | generic protocol editor (fallback for SOCKS/HTTP) |
| `ui/server/ServerProxyChainActivity.kt` | 55 | 353 | chain editor |
| `ui/logcat/LogcatActivity.kt` | 54 | 249 | log streamer |
| `ui/server/BaseServerActivity.kt` | 53 | 519 | shared form + `saveServer()` for 10 subclasses |
| `ui/routing/RoutingEditActivity.kt` | 53 | 317 | single-rule editor |
| `ui/perappproxy/PerAppProxyActivity.kt` | 53 | 285 | allow/deny list UI |
| `ui/main/MainActivity.kt` | 52 | 289 | navigation switchboard (10 downstream activities + promotion link) |
| `ui/backup/BackupActivity.kt` | 50 | 352 | local zip + WebDAV in one screen |
| `ui/subscription/SubEditActivity.kt` | 47 | 255 | subscription editor |
| `core/CoreServiceManager.kt` | 47 | 718 | the real orchestrator (lifecycle + IPC + dialer + monitor + timer + process finder) |
| `ui/settings/SettingsActivity.kt` | 45 | 778 | one 692-line composable covering every preference |

Highest **in-degree** (who is imported by the most files — the true hubs):

| Symbol | Declared in | Importers |
|---|---|---|
| `AppConfig` | `AppConfig.kt` | 88 |
| `LogUtil` | `util/LogUtil.kt` | 61 |
| `ProfileItem` | `dto/entities/ProfileItem.kt` | 44 |
| `MmkvManager` | `handler/MmkvManager.kt` | 41 |
| `Utils` | `util/Utils.kt` | 41 |
| `EConfigType` | `enums/EConfigType.kt` | 39 |
| `SettingsManager` | `handler/SettingsManager.kt` | 25 |
| `AppTopBar` | `ui/compose/Components.kt` | 22 |
| `BaseComponentActivity` | `ui/base/BaseComponentActivity.kt` | 21 |
| `AngConfigManager` | `handler/AngConfigManager.kt` | 10 |
| `CoreServiceManager` | `core/CoreServiceManager.kt` | 10 |
| `LauncherManager` | `core/LauncherManager.kt` | 8 |

### 5.2 Files > 500 lines (architectural smell)

| File | Lines | Observation |
|---|---|---|
| `core/CoreConfigManager.kt` | 1,685 | ~40 functions in one `object`; custom JSON, unified JSON, DNS, routing, balancers, observatory, inbounds |
| `ui/films/FilmsActivity.kt` | 1,303 | 6 composables + player + repository calls in one file (fork-only) |
| `ui/main/MainScreen.kt` | 1,083 | screen + status bar + timer + flags + FAB in one file |
| `handler/MmkvManager.kt` | 1,078 | 63 functions over 7 MMKV stores in one `object` |
| `core/CoreOutboundBuilder.kt` | 899 | every protocol + transport + TLS + final-mask mapping |
| `ui/main/MainViewModel.kt` | 821 | 30 `MainAction` branches, group loading, test orchestration, sorting |
| `ui/settings/SettingsActivity.kt` | 778 | one 692-line composable |
| `service/DialerNativeService.kt` | 775 | hand-written WebSocket / HTTP CONNECT dialer |
| `core/CoreServiceManager.kt` | 718 | lifecycle + IPC receiver + timer + traffic stats + delay test + process finder |
| `handler/SettingsManager.kt` | 696 | defaults, migrations, ruleset presets, port allocation, asset init |
| `handler/AngConfigManager.kt` | 651 | import/share/subscription in one `object` |
| `util/Utils.kt` | 551 | unrelated helpers (IP math, clipboard, assets, ports, URIs) |
| `ui/server/ServerActivity.kt` | 529 | generic editor that also owns a `saveServer()` path |
| `ui/server/BaseServerActivity.kt` | 519 | shared form composables + validation + save |
| `ui/server/ServerCustomConfigActivity.kt` | 497 | just below the threshold (kept for context) |
| `root/RootProxyManager.kt` | 475 | root scripts: tun, iptables, ip rules, LAN sharing |

### 5.3 Functions > 80 lines (43 total, measured by brace matching)

| Length | Location | Function |
|---|---|---|
| 692 | `ui/settings/SettingsActivity.kt:69` | `SettingsScreen` |
| 589 | `ui/films/FilmsActivity.kt:126` | `FilmsMainScreen` |
| 403 | `ui/main/MainScreen.kt:255` | `MainScreen` |
| 328 | `ui/server/ServerActivity.kt:202` | `ServerScreen` |
| 297 | `ui/server/ServerCustomConfigActivity.kt:201` | `ServerCustomConfigScreen` |
| 270 | `ui/subscription/SubSettingActivity.kt:113` | `SubSettingScreen` |
| 232 | `ui/films/FilmsActivity.kt:879` | `MediaDetailsSheetContent` |
| 217 | `core/CoreOutboundBuilder.kt:510` | `populateTransportSettings` |
| 205 | `ui/routing/RoutingEditActivity.kt:113` | `RoutingEditScreen` |
| 173 | `ui/perappproxy/PerAppProxyActivity.kt:113` | `PerAppProxyScreen` |
| 167 | `ui/films/FilmsActivity.kt:1137` | `InternalExoPlayerScreen` |
| 162 | `ui/server/ServerProxyChainActivity.kt:192` | `ProxyChainScreen` |
| 139 | `ui/main/MainScreen.kt:660` | `TopStatusAndTimer` |
| 130 | `ui/subscription/SubEditActivity.kt:126` | `SubEditScreen` |
| 129 | `ui/main/MainDrawer.kt:53` | `MainDrawerContent` |
| 129 | `ui/routing/RoutingSettingActivity.kt:169` | `RoutingSettingScreen` |
| 129 | `ui/main/MainScreen.kt:804` | `AnimatedCountryFlag` |
| 123 | `ui/server/BaseServerActivity.kt:249` | `CommonStreamSecurityFields` |
| 122 | `core/CoreConfigManager.kt:155` | `buildCustomVlessTlsConfig` |
| 119 | `ui/server/BaseServerActivity.kt:128` | `CommonNetworkFields` |
| 111 | `ui/main/MainServerPager.kt:104` | `ServerListPage` |
| 109 | `ui/backup/BackupActivity.kt:186` | `BackupScreen` |
| 108 | `service/DialerNativeService.kt:410` | `handleWsTask` |
| 107 | `ui/main/MainServerPager.kt:269` | `ServerListItem` |
| 106 | `core/CoreConfigManager.kt:458` | `buildCustomRouting` |
| 104 | `ui/userasset/UserAssetActivity.kt:244` | `UserAssetScreen` |
| 102 | `ui/server/ServerGroupActivity.kt:213` | `ServerGroupScreen` |
| 101 | `ui/routing/RoutingSettingActivity.kt:300` | `RoutingRulesetItem` |
| 99 | `core/CoreConfigManager.kt:355` | `buildCustomProxyOutbound` |
| 97 | `ui/logcat/LogcatActivity.kt:127` | `LogcatScreen` |
| 96 | `ui/ScannerActivity.kt:144` | `ScannerScreen` |
| 95 | `ui/apppicker/AppPickerActivity.kt:111` | `AppPickerScreen` |
| 93 | `core/CoreConfigManager.kt:572` | `buildV2rayCustomConfig` |
| 91 | `root/RootProxyManager.kt:101` | `buildTun2socksSetup` |
| 90 | `ui/AboutActivity.kt:60` | `AboutScreen` |
| 90 | `dto/V2rayNShareItem.kt:80` | `toProfileItem` |
| 89 | `root/RootProxyManager.kt:334` | `buildLanShareSetup` |
| 85 | `ui/server/ServerActivity.kt:95` | `saveServer` |
| 84 | `ui/films/FilmsActivity.kt:792` | `FilmPosterCard` |
| 83 | `handler/AngConfigManager.kt:472` | `updateConfigViaSub` |
| 83 | `core/CoreOutboundBuilder.kt:787` | `updateOutboundFragment` |
| 81 | `core/CoreConfigManager.kt:987` | `configureInbounds` |
| 81 | `core/CoreConfigManager.kt:1199` | `configureDns` |

33 of the 43 are `@Composable` functions (everything under `ui/`); the 10 logic ones are
`populateTransportSettings`, `updateOutboundFragment`, `buildCustomVlessTlsConfig`, `buildCustomRouting`,
`buildCustomProxyOutbound`, `buildV2rayCustomConfig`, `configureInbounds`, `configureDns`,
`buildTun2socksSetup`, `buildLanShareSetup`, plus the four non-UI helpers `handleWsTask`, `toProfileItem`,
`saveServer`, `updateConfigViaSub`. The size problem is concentrated in the UI layer and in
`CoreConfigManager` / `CoreOutboundBuilder`.

### 5.4 Orphan / unreferenced code

Verified by whole-tree symbol + import scan over all `.kt`/`.xml` files (declaration is the only occurrence):

| File / symbol | Status | Detail |
|---|---|---|
| `service/ProcessService.kt` | **dead file** | `class ProcessService` (52 lines, ProcessBuilder wrapper) has zero references; root shell work now goes through `root/RootShell.kt` |
| `ui/main/MainBottomBar.kt` | **dead file** | `MainBottomBar` composable (92 lines) is never called; `MainScreen` uses its own bottom bar |
| `extension/_Ext.kt: EConfigType.isGroupType()` | **dead function** | declared, never called; only `isComplexType()` is used |
| `core/CoreNativeManager.getLibVersion()` | internal-only | called only by `cacheCoreVersion()`; the UI must use `cachedVersion()` |
| `ui/main/MainGroupTab.kt` | alive but misnamed | declares `GroupTabBar`, called from `MainScreen.kt:600` |
| `dto/CertSha256.kt` | alive but narrow | declares `CertSha256Request`/`CertSha256Result`, consumed only by `handler/CertificateFingerprintManager.kt` |
| `service/DialerWebviewService.kt` | alive but narrow | selected only when `profileItem.browserDialerMode == WEBVIEW` |
| `root/RootManager.kt` / `RootShell.kt` | narrow | `RootManager.isRootAvailable()` is the gate used by `LauncherManager`; `RootShell` runs the scripts |

Manifest-declared components that no Kotlin file references by class name (`ScScannerActivity`,
`WidgetClickReceiver`, `QSTileService`, `MainActivity`) are reached by the system/intents and are **not** dead.

### 5.5 Test coverage (13 JVM tests)

`HttpUtilTest`, `UtilsTest`, `AetherCoreTest`, `AetherMasqueJsonTest`, `CoreOutboundSnapshotTest`,
`ListExtTest`, `ShadowsocksFmtTest`, `OrphanProfileCleanerTest`, `ProfileReplacementTest`,
`RealPingExecutionLimiterTest`, `ScannerActivityTest`, `AppPickerViewModelTest`, `MainImportMenuTest`.

The engine core is covered only by `CoreOutboundSnapshotTest` (snapshot of built outbounds) and the two
Aether tests; `CoreConfigManager`, `CoreServiceManager`, `CoreVpnService`, `MmkvManager` have no unit tests.
`core/CoreSettingsSource.kt` exists purely so `CoreOutboundBuilder` can be tested on a plain JVM (MMKV cannot
be initialised there) — a useful seam to reuse in phase 2.

---

## 6. Recommended Dive Order (for phase 2)

Ordered for behaviour/correctness analysis; the rationale column says why the file earns its position.

| # | File (lines) | Why read it at this position |
|---|---|---|
| 1 | `core/CoreServiceManager.kt` (718) | Single owner of lifecycle, IPC, reload, dialers, monitor, stats, process finder, Aether boot. Every "did not start / did not stop / did not reload" question lands here first. |
| 2 | `core/CoreConfigManager.kt` (1,685) | Produces the JSON that actually runs: three config paths, inbounds, DNS/fake-DNS, routing order, balancers/observatory, speedtest trimming. |
| 3 | `core/CoreOutboundBuilder.kt` (899) | Per-protocol outbound + transport/TLS mapping — the densest correctness surface (vmess/vless+reality, shadowsocks, trojan, wireguard, hysteria2, fragment/finalmask, Aether socks). |
| 4 | `service/CoreVpnService.kt` (438) | The TUN contract with Android: MTU, routes, DNS filtering, per-app lists, HTTP proxy, HEV hand-off, the `Mutex`/stale-lock and `AtomicBoolean` teardown. |
| 5 | `core/AetherDependency.kt` (138) + `AetherCore.kt` (152) + `AetherCoreManager.kt` (213) | The second engine: when it is needed, what argv is legal, how one process serves many profiles, and why ordering (tunnel before Xray) is enforced. |
| 6 | `core/AetherMasqueJson.kt` (347) | The only place where a user's Custom JSON is rewritten (masque outbound → loopback socks, unreachable inbound rules dropped, blocked DNS reported). |
| 7 | `handler/MmkvManager.kt` (1,078) | The storage contract everyone trusts: 7 stores, encrypted secret fields, subscription-scoped lists, orphan/replacement cleanup, recovery behaviour. |
| 8 | `handler/AngConfigManager.kt` (651) + `fmt/*` (1,022) | Where external formats meet the stored model (import/share/subscription); parse failures and GUID idempotency live here. |
| 9 | `handler/SettingsManager.kt` (696) | Defaults, migrations (hysteria2 pin, server-list→subscriptions), ruleset presets, port allocation, asset init — i.e. every input of the config builder. |
| 10 | `core/CoreConfigContextBuilder.kt` (277) | Outbound resolution (normal / proxy-chain / policy group / Aether) and fallback tags; small file, large blast radius. |
| 11 | `ui/main/MainViewModel.kt` (821) + `MainRepository.kt` (231) + `MainContract.kt` | The home-screen state machine and the broadcast→event translation; explains what the user can observe and when. |
| 12 | `root/RootProxyManager.kt` (475) + `RootShell.kt` (55) | Root mode is the least-tested path (iptables/ip rules + spawned binary + teardown ordering). |
| 13 | `service/CoreTestService.kt` (188) + `RealPingWorkerService.kt` (155) | Latency/real-ping pipeline and its concurrency limiter (already unit-tested). |
| 14 | `handler/SubscriptionUpdater.kt` (187) + `service/SubscriptionUpdateService.kt` (223) | WorkManager scheduling in `:bg`, cancel semantics, progress notifications, interaction with import. |
| 15 | `ui/server/BaseServerActivity.kt` (519) + `ServerActivity.kt` (529) | Validation + persistence of profiles; where "saved but does not connect" originates. |
| 16 | `ui/films/*` (1,731) | Fork-only feature; analyse last unless the fork's own behaviour is the target. |
| 17 | `MyFirebaseMessagingService.kt` (64) | 64 lines, isolated; check only for channel/id collisions and payload handling. |

### Top 5 files with the highest analytical value in phase 2

1. **`core/CoreServiceManager.kt`** — the only place where lifecycle, IPC, network handover, dialers,
   statistics and Aether boot meet. It also concentrates the concurrency primitives (`ReentrantLock`,
   `AtomicBoolean`, `CountDownLatch`, `@Volatile` fields, the reload watchdog) that determine *when* any state
   can be observed — read it first and every other file's role becomes obvious.
2. **`core/CoreConfigManager.kt`** — 1,685 lines that decide actual Xray behaviour: three config paths,
   inbound/DNS/fake-DNS construction, routing order and pre-rules, balancer/observatory, speedtest trimming.
   Any "config is generated but the core behaves differently" question is answered here, and it already has a
   documented issue list (`issues_analysis.md`) to verify against.
3. **`core/CoreOutboundBuilder.kt`** — protocol/transport/TLS mapping is the highest-risk correctness surface
   in a proxy client (reality parameters, wireguard keys, hysteria2 pinning, fragment/final-mask, Aether socks
   port). It is self-contained enough to review function by function, and `CoreOutboundSnapshotTest` plus the
   `CoreSettingsSource` seam make it verifiable without a device.
4. **`service/CoreVpnService.kt`** — the TUN contract with Android (routes, MTU, DNS, allow/deny lists, HTTP
   proxy) plus the start/stop locking that decides whether packets blackhole or the tunnel restarts cleanly.
   Small file, high consequence.
5. **`core/AetherDependency.kt`** — the rule set of the fork's second engine: which profile needs a core, when
   two profiles conflict, and how the dial port is derived. It is the cheapest entry point into the Aether
   subsystem and explains a whole class of fork-only failures (half-started tunnels, port clashes, MASQUE
   configs that Xray cannot load).

Close runner-up: **`handler/MmkvManager.kt`** — every other component trusts its data; subscription-scoped
lists, orphan cleanup and the encrypted-field path decide whether profiles can silently disappear.

---

*End of phase-1 map. No source file was modified; only this document was written.*

