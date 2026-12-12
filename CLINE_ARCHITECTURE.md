# V2RayNG Architecture Map

Generated: **2026-12-11 19:17 (+03:30)**
Repository state: commit `44868ce` (branch `master`, working tree contains fork-local additions)
Scope: read-only mapping. No source file was modified during this phase.

Measured corpus:

| Item | Value |
|---|---|
| Kotlin files under `app/src/main/java/com/v2ray/ang` | 186 |
| Total lines (same tree) | 31,804 |
| Unit test files (`app/src/test/java`) | 10 |
| Manifest components | 34 activities, 9 services, 3 receivers, 9 permissions |
| Layout XML files | 1 (UI is 99% Jetpack Compose) |

> **Naming reality check vs. the names assumed in the task brief**
>
> | Expected | Actual in this repo |
> |---|---|
> | `V2RayVpnService` | `service/CoreVpnService.kt` (extends `VpnService`) |
> | `V2RayPointManager` | `core/CoreServiceManager.kt` (+ `core/CoreNativeManager.kt` for raw Go bindings) |
> | `ProfileRepository` (SQLite) | `handler/MmkvManager.kt` — **no SQLite/Room at all**; storage is MMKV key-value with several mmap IDs |
> | `ConfigParser` | `handler/AngConfigManager.kt` + `fmt/` package (one codec per protocol) |
> | `libxray/`, `jniLibs/` | `app/libs/{arm64-v8a,armeabi-v7a}/` — `app/build.gradle.kts` sets `jniLibs.srcDirs("libs")`; the Go binding package is `libv2ray` (`libv2ray.aar`, `libgojni.so`) |
> | `Routing` settings | `ui/routing/*` (rulesets) + `core/CoreConfigManager.configureRouting()` |
>
> This fork additionally ships non-upstream code: `ui/films/*` (streaming catalogue + ExoPlayer),
> `MyFirebaseMessagingService.kt`, and hardcoded promotion / Telegram URLs in `AppConfig.kt`.


---

## 1. Module Overview

### 1.1 Package-level modules

| Package | Files | Lines | Primary files | Responsibility |
|---|---|---|---|---|
| `com.v2ray.ang` (root) | 3 | 464 | `AngApplication.kt`, `AppConfig.kt`, `MyFirebaseMessagingService.kt` | Process entry (`Application`), 212 `const val` + 19 static lists (pref keys, outbound tags, ports, broadcast actions, message IDs, DNS presets), FCM push (fork-only) |
| `contracts` | 3 | 67 | `ServiceControl.kt`, `Tun2SocksControl.kt`, `IDialerService.kt` | Abstractions that let one core manager drive VPN / proxy-only / root modes and swap tun2socks or browser-dialer implementations |
| `core` | 6 | 3,311 | `CoreServiceManager.kt` (614), `CoreConfigManager.kt` (1,487), `CoreOutboundBuilder.kt` (693), `CoreConfigContextBuilder.kt` (273), `CoreNativeManager.kt` (99), `LauncherManager.kt` (144) | The engine: JNI bridge to Xray, JSON config synthesis, start/stop/reload lifecycle, run-mode selection |
| `dto` | 20 | 912 | `V2rayConfig.kt` (468), `CoreConfigContext.kt`, `ConfigResult.kt`, `V2rayNShareItem.kt` | Xray JSON schema model (Gson), IPC payloads, editor/test result records |
| `dto/entities` | 9 | 190 | `ProfileItem.kt`, `SubscriptionItem.kt`, `RulesetItem.kt`, `AssetUrlItem.kt` | Persisted domain entities (a profile = one server node; POLICYGROUP and PROXYCHAIN are also profiles) |
| `enums` | 10 | 264 | `EConfigType.kt` (11 protocol values), `RoutingType.kt`, `NetworkType.kt`, `BrowserDialerMode.kt`, `VpnInterfaceAddressConfig.kt` | Closed vocabularies shared by parsers, builders and UI |
| `extension` | 4 | 285 | `_Ext.kt`, `ToastExt.kt`, `StringExt.kt`, `ListExt.kt` | Kotlin extension sugar (traffic formatting, toasts, list reorder) |
| `fmt` | 10 | 888 | `FmtBase.kt` + `VmessFmt`, `VlessFmt`, `ShadowsocksFmt`, `TrojanFmt`, `SocksFmt`, `WireguardFmt`, `Hysteria2Fmt`, `V2rayNFmt`, `CustomFmt` | Share-link ⇄ `ProfileItem` codecs (`parse()` / `toUri()`), one object per protocol |
| `handler` | 13 | 3,580 | `MmkvManager.kt` (1,049), `AngConfigManager.kt` (638), `SettingsManager.kt` (614), `NotificationManager.kt` (290) | Persistence + global settings + import/export/subscription/WebDAV/update/locale services |
| `helper` | 5 | 512 | `MessageHelper.kt`, `NotificationHelper.kt`, `PermissionHelper.kt`, `FileChooserHelper.kt`, `QRCodeScannerHelper.kt` | Thin Android-API adapters shared by UI and services |
| `receiver` | 3 | 246 | `BootReceiver.kt`, `TaskerReceiver.kt`, `WidgetProvider.kt` | External entry points: boot auto-start, Tasker/Locale intents, home-screen widget |
| `root` | 4 | 648 | `RootProxyManager.kt` (475), `RootShell.kt`, `RootManager.kt`, `RootLanSharing.kt` | Root ("system-wide") mode: iptables / ip-rule steering + bundled `libhevsockstun.so` binary |
| `service` | 12 | 2,466 | `DialerNativeService.kt` (775), `CoreVpnService.kt` (393), `CoreTestService.kt`, `CoreProxyOnlyService.kt`, `CoreRootService.kt`, `TProxyService.kt`, `SubscriptionUpdateService.kt`, `RealPingWorkerService.kt`, `NetworkMonitor.kt`, `QSTileService.kt`, `DialerWebviewService.kt`, `ProcessService.kt` | Foreground services (all daemon-side), latency-test engine, tun2socks driver, browser dialer, QS tile |
| `ui` (root) | 5 | 915 | `ScannerActivity.kt` (467), `AboutActivity.kt`, `TranslatorsActivity.kt`, `UrlSchemeActivity.kt`, `AppSelection.kt` | Screens outside a feature package; `UrlSchemeActivity` is the `v2rayng://` + share-target entry |
| `ui/base` | 4 | 251 | `BaseComponentActivity.kt`, `HelperBaseComponentActivity.kt`, `BaseViewModel.kt`, `ViewModelEvent.kt` | Compose host base classes (edge-to-edge + theme + locale) and VM base |
| `ui/compose` | 8 | 1,589 | `Components.kt` (317), `SettingsItem.kt` (268), `Dialog.kt` (250), `SnackBar.kt` (222), `Theme.kt`, `FormFields.kt`, `Scrollbar.kt`, `Menu.kt` | Shared design system (the de-facto widget toolkit; there is no XML layout layer) |
| `ui/main` | 14 | 3,559 | `MainScreen.kt` (1,083), `MainViewModel.kt` (810), `MainServerPager.kt` (391), `MainActivity.kt` (289), `MainRepository.kt` (228), `MainContract.kt` | Home screen: group tabs, server pager, connect FAB, import menus, dialogs, timer/status bar |
| `ui/server` | 15 | 3,091 | `ServerActivity.kt` (529), `BaseServerActivity.kt` (519), `ServerCustomConfigActivity.kt` (497), `ServerUiState.kt` (252), 10 protocol editors | Profile editor family; `BaseServerActivity` holds the shared form (network/TLS/fragment) and `saveServer()` |
| `ui/films` | 3 | 1,731 | `FilmsActivity.kt` (1,303), `CCloudRepository.kt` (393), `FilmModels.kt` | **Fork-only** streaming catalogue + ExoPlayer/HLS playback, network calls use `Proxy.NO_PROXY` |
| `ui/settings` | 2 | 744 | `SettingsActivity.kt` (684), `SettingsViewModel.kt` | All preferences, written straight into MMKV (`rememberMmkvBool/String`) |
| `ui/routing` | 3 | 909 | `RoutingSettingActivity.kt` (400), `RoutingEditActivity.kt` (317), `RoutingSettingsViewModel.kt` | Ruleset list (drag-reorder) + single rule editor (domain → outbound tag) |
| `ui/subscription` | 3 | 756 | `SubSettingActivity.kt` (382), `SubEditActivity.kt` (255), `SubscriptionsViewModel.kt` | Subscription CRUD, auto-update scheduling, per-sub server testing |
| `ui/perappproxy` | 2 | 553 | `PerAppProxyActivity.kt` (285), `PerAppProxyViewModel.kt` (266) | Per-app VPN routing (allow/deny lists fed to `VpnService.Builder`) |
| `ui/apppicker` | 2 | 354 | `AppPickerActivity.kt`, `AppPickerViewModel.kt` | Installed-app multi-select with icon loading |
| `ui/backup` | 2 | 555 | `BackupActivity.kt`, `BackupViewModel.kt` | Local zip export/import + WebDAV |
| `ui/userasset` | 3 | 752 | `UserAssetActivity.kt` (408), `UserAssetUrlActivity.kt`, `UserAssetViewModel.kt` | Geo-asset (`.dat`) / ruleset URL management |
| `ui/logcat` | 2 | 326 | `LogcatActivity.kt`, `LogcatViewModel.kt` | In-app log viewer |
| `ui/checkupdate` | 2 | 188 | `CheckUpdateActivity.kt`, `CheckUpdateViewModel.kt` | GitHub release check + APK download |
| `ui/shortcut` | 5 | 307 | `ScStartActivity`, `ScStopActivity`, `ScSwitchActivity`, `ScScannerActivity`, `TaskerActivity` | Launcher-shortcut / Tasker invisible activities (run in the daemon process) |
| `util` | 9 | 1,391 | `Utils.kt` (523), `HttpUtil.kt` (305), `JsonUtil.kt`, `LogUtil.kt`, `QRCodeDecoder.kt`, `AppManagerUtil.kt`, `AppIconFetcher.kt`, `ZipUtil.kt`, `PackageUidResolver.kt` | Platform-light helpers: HTTP, JSON, QR, IP/CIDR math, zip, package→UID |

### 1.2 Run modes — one core, several service shells

| Mode | Service | Interface to the core | Traffic path |
|---|---|---|---|
| VPN (default) | `CoreVpnService` (in `:RunSoLibV2RayDaemon`) | TUN fd passed to `coreController.startLoop(json, fd)` | app → TUN → Xray `tun`/`socks` inbound |
| VPN + HEV tunnel | `CoreVpnService` + `TProxyService` | TUN fd handed to `hev-socks5-tunnel` JNI instead of the core | app → TUN → hev → `127.0.0.1:10808` SOCKS inbound → Xray |
| Proxy only | `CoreProxyOnlyService` | `startLoop(json, 0)` (no TUN) | apps / other devices → SOCKS + HTTP inbound |
| Root (system-wide) | `CoreRootService` + `RootProxyManager` | `startLoop(json, 0)` + root-spawned `libhevsockstun.so` + iptables MARK / ip rule | device traffic → `utun7788` → hev → SOCKS inbound |
| Latency test only | `CoreTestService` + `RealPingWorkerService` | `Libv2ray.measureOutboundDelay(json, url)` per node | no long-lived loop |

### 1.3 Process layout (critical, easy to miss)

```
  ":" (main / UI process)                ":RunSoLibV2RayDaemon"                    ":bg"
  ─────────────────────────              ─────────────────────────────              ───────
  AngApplication                         CoreVpnService / CoreProxyOnlyService      RemoteWorkManager
  all Activities & ViewModels            CoreRootService / CoreTestService          (SubscriptionUpdater
  MmkvManager ──► MMKV mmap files        SubscriptionUpdateService                   WorkManager tasks)
  MainRepository (BroadcastReceiver)     QSTileService / WidgetProvider / TaskerReceiver
  MyFirebaseMessagingService (FCM)       BootReceiver
                                                ▲
                                                │ libgojni.so + libhev-socks5-tunnel.so
                                                │ loaded ONLY in this process
  UI ───── intents / broadcasts ────────────────┘
       (AppConfig.MSG_*, BROADCAST_ACTION_SERVICE = "<pkg>.action.service",
        BROADCAST_ACTION_ACTIVITY = "<pkg>.action.activity")
```

`LauncherManager.startContextService()` intentionally skips the "already running?" check in the UI
process (comment in the source: native libraries must not be loaded in the UI process). All live core
state therefore lives in the daemon process and is observed by the UI only through broadcasts
(`MainRepository` → `MainServiceEvent` → `MainViewModel`).


---

## 2. Directory Tree

```
D:/V2m/V2rayNG
├── build.gradle.kts | settings.gradle.kts | gradle.properties
├── issues_analysis.md                 # pre-existing phase-1 notes on CoreConfigManager (not app code)
└── app
    ├── build.gradle.kts               # jniLibs.srcDirs("libs"); Firebase + media3 + camerax + mmkv + gson + okhttp
    ├── fdroid/ | playstore/           # prebuilt baseline profiles per distribution channel
    ├── libs/                          # ← the real native layer (there is NO app/src/main/jniLibs)
    │   ├── libv2ray.aar  (57 MB)      # Go mobile binding: packages libv2ray.* and go.Seq
    │   ├── libv2ray-sources.jar       # Java sources of that binding (fork-local, untracked)
    │   ├── arm64-v8a/ | armeabi-v7a/
    │   │   ├── libgojni.so            # Xray core built with gomobile (35 MB / 34 MB)
    │   │   ├── libhev-socks5-tunnel.so # in-process tun2socks JNI (used by TProxyService)
    │   │   ├── libhevsockstun.so      # same project, standalone root binary (RootProxyManager)
    │   │   ├── libmmkv.so             # MMKV key-value store
    │   │   └── libimage_processing_util_jni.so, libsurface_util_jni.so, libandroidx.graphics.path.so
    └── src
        ├── dev/ | fdroid/ | pre_release/   # flavour overrides: strings.xml (+ fdroid shortcuts.xml)
        ├── test/java/com/v2ray/ang/        # 10 JVM unit tests: ListExt, HttpUtil, Utils,
        │                                   #   ShadowsocksFmt, OrphanProfileCleaner, ProfileReplacement,
        │                                   #   RealPingExecutionLimiter, ScannerActivity, AppPickerViewModel,
        │                                   #   MainImportMenu
        └── main
            ├── AndroidManifest.xml         # 34 activities, 9 services, 3 receivers, 9 permissions
            ├── assets/
            │   ├── v2ray_config.json       # Xray JSON template (stats / policy / inbounds / outbounds / routing)
            │   ├── v2ray_config_with_tun.json
            │   ├── geoip.dat | geosite.dat # bundled geo data (also updatable via UserAsset)
            │   ├── custom_routing_{black,global,white,white_iran,white_russia}   # routing presets
            │   └── proxy_package_name | translators.json | mycert.crt | mycert.key | open_source_licenses.html
            ├── res/                        # drawables, values (+ fa/ar/ru/vi/zh-rCN/zh-rTW/bn/bqi), font, 1 layout
            └── java/com/v2ray/ang/
                ├── AngApplication.kt       # MmkvManager.init → locale → WorkManager(:bg) → SettingsManager.initApp → Theme
                ├── AppConfig.kt            # constant hub (imported by 79 files)
                ├── MyFirebaseMessagingService.kt          # fork-only FCM receiver
                ├── contracts/              # ServiceControl, Tun2SocksControl, IDialerService
                ├── core/                   # JNI bridge + config synthesis + lifecycle + launcher
                ├── dto/ , dto/entities/    # Xray JSON schema + persisted entities
                ├── enums/ , extension/ , fmt/ , util/ , helper/
                ├── handler/                # MMKV storage, settings, import/export, subscription, webdav, update, locale
                ├── receiver/               # BootReceiver, TaskerReceiver, WidgetProvider
                ├── root/                   # iptables / ip-rule root mode
                ├── service/                # foreground services + test engine + tun2socks + dialers
                ├── ui/base , ui/compose    # Compose scaffolding + shared design system
                ├── ui/main , ui/server , ui/settings , ui/routing , ui/subscription
                ├── ui/perappproxy , ui/apppicker , ui/backup , ui/userasset , ui/logcat
                └── ui/checkupdate , ui/shortcut , ui/films (fork) , ScannerActivity , AboutActivity , TranslatorsActivity
```


---

## 3. Component Dependency Diagram

### 3.1 UI layer → app services (main process)

```mermaid
graph TD
  subgraph Activities
    MainActivity[ui/main/MainActivity]
    ServerActs["ui/server/: ServerVmess/Vless/SS/Trojan/<br/>Socks/Http/Wireguard/Hysteria2/Custom/Group/ProxyChain"]
    SettingsActivity[ui/settings/SettingsActivity]
    RoutingActivities[ui/routing/RoutingSetting + RoutingEdit]
    SubActivities[ui/subscription/SubSetting + SubEdit]
    OtherActs["PerAppProxy, AppPicker, Backup, UserAsset,<br/>Logcat, CheckUpdate, Scanner, Films(fork)"]
    ShortcutActs["ui/shortcut/: ScStart/ScStop/ScSwitch/ScScanner/Tasker"]
    UrlScheme[ui/UrlSchemeActivity]
  end

  subgraph ViewModels
    MainViewModel[ui/main/MainViewModel]
    OtherVMs["Settings/RoutingSettings/Subscriptions/<br/>PerAppProxy/Backup/UserAsset/Logcat/CheckUpdate/AppPicker"]
  end

  subgraph DataAccess
    MainDataSource[ui/main/MainDataSource]
    MainRepository[ui/main/MainRepository]
    AngConfigManager[handler/AngConfigManager]
    SettingsManager[handler/SettingsManager]
    MmkvManager[handler/MmkvManager]
    Fmt["fmt/*Fmt (parse / toUri)"]
    SubscriptionUpdater[handler/SubscriptionUpdater]
    MessageHelper[helper/MessageHelper]
  end

  MainActivity --> MainViewModel
  MainActivity --> AngConfigManager
  MainActivity -->|"start/stop/restart"| LauncherManager[core/LauncherManager]
  MainActivity -->|"intent"| ServerActs & SettingsActivity & RoutingActivities & SubActivities & OtherActs
  MainActivity --> MessageHelper
  MainViewModel --> MainDataSource --> MainRepository
  MainRepository --> MmkvManager & SettingsManager & AngConfigManager & SubscriptionUpdater
  MainRepository -->|"broadcast listener"| MessageHelper
  ServerActs --> BaseServerActivity[ui/server/BaseServerActivity]
  ServerActs --> MmkvManager & SettingsManager
  ServerActs -->|"live reload"| LauncherManager
  SettingsActivity --> MmkvManager
  RoutingActivities --> MmkvManager & SettingsManager
  SubActivities --> AngConfigManager & MmkvManager
  UrlScheme --> MainViewModel
  ShortcutActs --> LauncherManager
  AngConfigManager --> Fmt & MmkvManager & CoreConfigManager[core/CoreConfigManager]
  SubscriptionUpdater -->|"WorkManager :bg"| SubscriptionUpdateService[service/SubscriptionUpdateService]
```


### 3.2 Daemon process → Xray core, storage and native boundary

```mermaid
graph TD
  subgraph Services[":RunSoLibV2RayDaemon"]
    CoreVpnService[service/CoreVpnService]
    CoreProxyOnly[service/CoreProxyOnlyService]
    CoreRoot[service/CoreRootService]
    CoreTest[service/CoreTestService]
    SubUpdate[service/SubscriptionUpdateService]
    QSTile[service/QSTileService]
    Boot[receiver/BootReceiver]
    Tasker[receiver/TaskerReceiver]
    Widget[receiver/WidgetProvider]
  end

  LauncherManager[core/LauncherManager] --> CoreVpnService & CoreProxyOnly & CoreRoot
  Boot & Tasker & Widget & QSTile --> LauncherManager

  CoreVpnService --> CoreServiceManager[core/CoreServiceManager]
  CoreProxyOnly --> CoreServiceManager
  CoreRoot --> CoreServiceManager
  CoreRoot --> RootProxyManager[root/RootProxyManager]
  CoreVpnService --> TProxyService[service/TProxyService]
  CoreVpnService --> RootLanSharing[root/RootLanSharing]

  CoreServiceManager --> CoreConfigManager[core/CoreConfigManager]
  CoreServiceManager --> CoreNativeManager[core/CoreNativeManager]
  CoreServiceManager --> NetworkMonitor[service/NetworkMonitor]
  CoreServiceManager --> NotificationManager[handler/NotificationManager]
  CoreServiceManager --> Dialers["DialerNativeService (OkHttp)<br/>DialerWebviewService (WebView)"]
  CoreServiceManager --> MmkvManager[handler/MmkvManager]
  CoreServiceManager --> SettingsManager[handler/SettingsManager]
  CoreConfigManager --> CoreConfigContextBuilder[core/CoreConfigContextBuilder]
  CoreConfigManager --> CoreOutboundBuilder[core/CoreOutboundBuilder]
  CoreConfigManager --> MmkvManager & SettingsManager
  CoreConfigContextBuilder --> MmkvManager & SettingsManager
  CoreOutboundBuilder --> MmkvManager & SettingsManager
  CoreTest --> RealPingWorker[service/RealPingWorkerService] --> CoreConfigManager
  RealPingWorker --> CoreNativeManager
  SubUpdate --> AngConfigManager[handler/AngConfigManager]

  subgraph Native["JNI / Go boundary"]
    Libv2ray["libv2ray.Libv2ray<br/>initCoreEnv / measureOutboundDelay /<br/>newCoreController / checkVersionX"]
    CoreController["libv2ray.CoreController<br/>startLoop(json,fd) / stopLoop /<br/>isRunning / measureDelay /<br/>queryAllOutboundTrafficStats / registerProcessFinder"]
    GoSeq["go.Seq.setContext"]
    HvTun["TProxyService externals<br/>TProxyStartService / Stop / IsRunning / GetStats"]
    RootBin["root/root: libhevsockstun.so<br/>+ iptables / ip rule"]
  end

  CoreNativeManager --> Libv2ray & GoSeq
  CoreServiceManager --> CoreController
  TProxyService --> HvTun
  RootProxyManager --> RootBin

  Libv2ray -.-> GOJNI[(libgojni.so = Xray core)]
  CoreController -.-> GOJNI
  HvTun -.-> HEVSO[(libhev-socks5-tunnel.so)]
  RootBin -.-> HEVBIN[(libhevsockstun.so)]
  MmkvManager -.-> MMKV[(libmmkv.so / <pkg>.files/mmkv/<ID>*)]

  subgraph Sys["Android system"]
    VpnBuilder["VpnService.Builder.establish() → ParcelFileDescriptor"]
    ConnMgr["ConnectivityManager.getConnectionOwnerUid()"]
  end
  CoreVpnService --> VpnBuilder
  CoreController --> ConnMgr
```


---

## 4. Critical Data Flows

### 4.1 Import config — QR / clipboard / file / URL-scheme → parse → store → UI

```mermaid
sequenceDiagram
  autonumber
  actor U as User
  participant Src as "ScannerActivity (CameraX+ZXing) /<br/>Clipboard / FileChooser / UrlSchemeActivity / SubSetting"
  participant MA as ui/main/MainActivity
  participant VM as MainViewModel
  participant Repo as MainRepository (MainDataSource)
  participant ACM as handler/AngConfigManager
  participant FMT as "fmt/*Fmt.parse()"
  participant MK as handler/MmkvManager
  participant MMKV as MMKV files
  participant UI as MainScreen / MainServerPager

  U->>Src: scan / paste / pick file / v2rayng://install-config
  Src->>MA: raw text (or MainAction.ImportBatchConfig)
  MA->>VM: onAction(MainAction.ImportBatchConfig(text))
  VM->>Repo: importBatchConfig(text, selectedGroupId, updateUI=true)  [Dispatchers.IO]
  Repo->>ACM: importBatchConfig(server, subid, append)
  ACM->>ACM: Utils.decode() → parseBatchConfig()
  ACM->>FMT: scheme match (vmess/ss/vless/trojan/wg/hy2/v2rayn/socks)
  FMT-->>ACM: ProfileItem
  ACM->>MK: saveServerProfiles(profiles, subid)
  MK->>MMKV: encodeServerConfig(guid) + encodeServerList(list, subid)
  ACM->>ACM: parseBatchSubscription() → updateConfigViaSubAll() (if it was a sub URL)
  ACM-->>Repo: Pair(importedCount, subscriptionCount)
  Repo-->>VM: counts
  VM->>VM: setupGroupTab(forceRefresh = true)
  VM->>MK: decodeSubscriptions() / decodeServerList() / decodeServerConfig()
  MK-->>VM: GroupMapItem list
  VM-->>UI: MainUiState (Compose state) → list redraw
```

Notes: the parser map lives in `AngConfigManager.configFmtParsers` (lazy `Map<String, (String) -> ProfileItem?>`);
`Utils.decode()` is attempted first so base64-wrapped payloads and plain-text payloads both work.
Imports are idempotent per GUID; a CUSTOM profile is stored via `parseCustomConfigServer()`.


### 4.2 Start VPN — user tap → service → Xray init → TUN → traffic forward

```mermaid
sequenceDiagram
  autonumber
  actor U as User
  participant MA as MainActivity
  participant LM as core/LauncherManager
  participant SM as handler/SettingsManager
  participant VS as service/CoreVpnService (:RunSoLibV2RayDaemon)
  participant CSM as core/CoreServiceManager
  participant CCM as core/CoreConfigManager
  participant CNM as core/CoreNativeManager
  participant CC as "libv2ray.CoreController"
  participant TPS as service/TProxyService
  participant NM as service/NetworkMonitor

  U->>MA: tap connect FAB (handleFabAction)
  MA->>MA: requestServiceStart(): SettingsManager.isVpnMode()? VpnService.prepare(this)
  MA->>LM: startService(context)   [VPN permission already granted]
  LM->>SM: refreshRuntimeSocksPort(); isVpnMode() / isRootMode()
  LM->>VS: ContextCompat.startForegroundService(Intent CoreVpnService)
  VS->>VS: onStartCommand → NotificationManager.ensureForeground()
  VS->>VS: setupVpnService(): prepare()==null → configureVpnService()
  VS->>VS: Builder(): MTU, addAddress, routes (bypass-LAN list or 0.0.0.0/0), DNS, per-app allow/deny, HTTP proxy
  VS->>VS: builder.establish() → ParcelFileDescriptor mInterface
  VS->>VS: runTun2socks() — if SettingsManager.isUsingHevTun() → TProxyService.startTun2Socks() (hev writes its own yaml)
  VS->>CSM: startCoreLoop(mInterface)
  CSM->>CCM: getV2rayConfig(service, guid)  → ConfigResult(json)
  Note over CCM: CoreConfigContextBuilder.build() → CoreOutboundBuilder.convert()<br/>+ template assets/v2ray_config.json + DNS/routing/balancer edits
  CSM->>CNM: newCoreController(CoreCallback) / initCoreEnv(service)
  CSM->>CC: startLoop(result.content, tunFd)
  Note over CSM,CC: tunFd = fd, or 0 when hev tunnel or proxy/root mode is active
  CSM->>NM: startNetworkMonitor(service) → register()
  CSM->>CSM: NotificationManager.showNotification(config) + startSpeedNotification()
  CSM-->>MA: broadcast MSG_STATE_START_SUCCESS ("<pkg>.action.activity", key=31)
  MA->>MA: MainViewModel → MainServiceEvent.StateStartSuccess → status=Connected
  Note over CC: packets: app → TUN fd → Xray tun/socks inbound → routing → outbound
```

Stop path: `MSG_STATE_STOP` broadcast → `CoreServiceManager.ReceiveMessageHandler` → `control.stopService()`
→ `CoreVpnService.stopAllService()`: stop hev → `RootLanSharing.stopClientSharing()` →
`CoreServiceManager.stopCoreLoop()` (latch-waited `coreController.stopLoop()`) → `stopSelf()` → close fd.
Restart path (`MSG_STATE_RESTART`) is ordered-broadcast + `stopService()` → 500 ms delay → `LauncherManager.startService()`.
Network handover path: `NetworkMonitor.onHandover` → `CoreServiceManager.reloadCore()` — in-place
`stopLoop()` + `launchCore(isReload = true)` **without** touching the VpnService or the fd.


### 4.3 Profile edit — UI → validate → persist → live update

```mermaid
sequenceDiagram
  autonumber
  actor U as User
  participant MA as MainActivity
  participant SA as "ui/server/ServerXActivity<br/>(Vmess/Vless/SS/Trojan/Socks/Http/Wg/Hy2/Custom/Group/Chain)"
  participant BS as ui/server/BaseServerActivity
  participant MK as MmkvManager
  participant PR as "ProfileEditorResult (result Intent)"
  participant LM as LauncherManager
  participant CSM as CoreServiceManager
  participant VS as CoreVpnService

  U->>MA: long-press server → Edit (MainAction.EditServer)
  MA->>SA: startActivityForResult(guid, isRunning, createConfigType, subscriptionId)
  SA->>BS: form state (ServerUiState) + shared network/TLS/fragment sections
  U->>SA: Save
  SA->>BS: validateBasicConfig() / validateProtocolConfig() / validateCommonConfig()
  BS->>MK: encodeServerConfig(guid, ProfileItem)  (+ encodeServerList when new)
  BS-->>SA: saved guid
  SA->>PR: ACTION_SAVED + EXTRA_GUID + EXTRA_RESTART_SERVICE = (isRunning)
  PR-->>MA: setResult(RESULT_OK, data)
  MA->>MA: profileEditorLauncher callback → onAction(RefreshGroups)
  alt restart requested OR edited profile is the selected one
    MA->>LM: restartService(this)
    LM->>CSM: sendOrderedBroadcast(MSG_STATE_RESTART)
    CSM->>VS: control.stopService()
    CSM->>LM: delay(500) → startService(appContext)  → full core rebuild with new JSON
  else service not running
    LM-->>MA: no-op (config is picked up on next start)
  end
```

There is **no hot reload of the running config**: the profile editor causes a full service restart.
The only in-place reload in the codebase is `CoreServiceManager.reloadCore()` for network handovers.
Settings screens behave differently — `SettingsChangeManager.consumeRestartService()/consumeSetupGroupTab()`
collect "needs restart" flags when `SettingsActivity` returns, and `MainActivity` acts on them.


### 4.4 Routing decision — packet → Xray → direct / proxy / block

Two independent routing layers exist; keep them apart when analysing:

**(a) Packet-level "who owns this socket" (Kotlin side, only when process routing is usable)**

```mermaid
sequenceDiagram
  autonumber
  participant App as "App inside TUN"
  participant TUN as "TUN (VpnService fd)"
  participant Core as "Xray (libgojni.so)"
  participant PF as "ProcessFinder (CoreServiceManager.XrayProcessFinder)"
  participant CM as "ConnectivityManager"

  App->>TUN: TCP/UDP packet
  TUN->>Core: read from fd (tun or socks inbound)
  Core->>PF: findProcessByConnection(network, srcIP, srcPort, destIP, destPort)
  PF->>CM: getConnectionOwnerUid(proto, src, dst)  [API 29+]
  CM-->>PF: uid
  PF-->>Core: uid (or -1)
  Note over Core: uid is used for per-app rules<br/>and outbound tag selection
```

**(b) Config-level rules compiled by Kotlin before the core starts**

```mermaid
flowchart LR
  MK[("MMKV: PREF_ROUTING_RULESET →<br/>RulesetItem{domain, ip, port, outboundTag, enabled}")] --> CCB[CoreConfigContextBuilder]
  SET[("MMKV settings:<br/>sniffing, routeOnly, fakeDns, localDns,<br/>domain strategy, mux, fragment")] --> CCM[CoreConfigManager]
  CCB -->|"resolve tag → ProfileItem chain"| CCM
  CCM -->|"routing.rules[] (ordered)"| JSON[v2ray_config JSON]
  CCM -->|"dns.servers / dns.hosts / fakedns"| JSON
  CCM -->|"balancers + observatory (leastPing/leastLoad)"| JSON
  JSON --> CORE[Xray core]
  CORE --> OUT1["outbound 'proxy' → selected server / chain / balancer"]
  CORE --> OUT2["outbound 'direct' → freedom"]
  CORE --> OUT3["outbound 'block' → blackhole"]
  CORE --> OUT4["fallback outbound (tag from routing profile)"]
  subgraph VpnLevel["VpnService level (bypasses CoreConfigManager)"]
    PA["PREF_PER_APP_PROXY + PREF_BYPASS_APPS<br/>→ Builder.addAllowedApplication / addDisallowedApplication"]
    LAN["PREF_VPN_BYPASS_LAN<br/>→ AppConfig.ROUTED_IP_LIST instead of 0.0.0.0/0"]
  end
  PA --> CORE
  LAN --> CORE
```

Outbound tags are fixed strings from `AppConfig`: `proxy`, `direct`, `block`, plus optional
`fragment`, `dns-module`, `domestic-dns`, `balancer-main`, `balancer` (prefix). Custom routing rules are
written into `RulesetItem` and re-emitted as ordered `routing.rules` entries; the DNS module traffic itself is
pinned to the proxy outbound by an inserted rule at index 0.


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
| `ui/routing/RoutingSettingActivity.kt` | 62 | 400 | ruleset list + preset reset + reorder |
| `ui/compose/Components.kt` | 60 | 317 | design-system grab bag |
| `ui/main/MainServerPager.kt` | 59 | 391 | server cards (two layouts), flags, per-item menus |
| `ui/server/ServerActivity.kt` | 56 | 529 | generic protocol editor (fallback for SOCKS/HTTP) |
| `ui/server/ServerProxyChainActivity.kt` | 55 | 353 | chain editor |
| `ui/logcat/LogcatActivity.kt` | 54 | 249 | log streamer |
| `ui/perappproxy/PerAppProxyActivity.kt` | 53 | 285 | allow/deny list UI |
| `ui/routing/RoutingEditActivity.kt` | 53 | 317 | single-rule editor |
| `ui/server/BaseServerActivity.kt` | 53 | 519 | shared form + `saveServer()` for 10 subclasses |
| `ui/main/MainActivity.kt` | 52 | 289 | navigation switchboard (10 downstream activities + promotion link) |
| `ui/backup/BackupActivity.kt` | 50 | 352 | zip + WebDAV in one screen |
| `core/CoreServiceManager.kt` | 48 | 614 | the real orchestrator (lifecycle + broadcast + dialer + monitor) |
| `ui/subscription/SubEditActivity.kt` | 47 | 255 | subscription editor |
| `ui/settings/SettingsActivity.kt` | 45 | 684 | one 616-line composable covering every preference |

Highest **in-degree** (who is imported by the most files — the true hubs):

| Symbol | Declared in | Importers |
|---|---|---|
| `AppConfig` | `AppConfig.kt` | 79 |
| `LogUtil` | `util/LogUtil.kt` | 54 |
| `ProfileItem` | `dto/entities/ProfileItem.kt` | 40 |
| `Utils` | `util/Utils.kt` | 40 |
| `MmkvManager` | `handler/MmkvManager.kt` | 37 |
| `EConfigType` | `enums/EConfigType.kt` | 36 |
| `SettingsManager` | `handler/SettingsManager.kt` | 22 |
| `BaseComponentActivity` | `ui/base/BaseComponentActivity.kt` | 21 |
| `AngConfigManager` / `CoreServiceManager` / `LauncherManager` | core+handler | 10 / 9 / 8 |


### 5.2 Files > 500 lines (architectural smell)

The last two rows are just below the threshold but share the same characteristics (they are included for context).

| File | Lines | Observation |
|---|---|---|
| `core/CoreConfigManager.kt` | 1,487 | 33 functions in one `object`; builds custom JSON, unified JSON, DNS, routing, balancers, observatory |
| `ui/films/FilmsActivity.kt` | 1,303 | 6 composables + player + repository calls in one file (fork-only) |
| `ui/main/MainScreen.kt` | 1,083 | screen + status bar + timer + flags + FAB in one file |
| `handler/MmkvManager.kt` | 1,049 | 61 functions over 7 MMKV stores (`MAIN`, `PROFILE_FULL_CONFIG`, `SERVER_RAW`, `SERVER_AFF`, `SUB`, `ASSET`, `SETTING`) in one `object` |
| `ui/main/MainViewModel.kt` | 810 | 30 `MainAction` branches, group loading, test orchestration, sorting |
| `service/DialerNativeService.kt` | 775 | WebSocket/HTTP CONNECT dialer implemented by hand |
| `core/CoreOutboundBuilder.kt` | 693 | per-protocol outbound + transport + TLS + fragment + finalmask |
| `ui/settings/SettingsActivity.kt` | 684 | single `SettingsScreen()` composable of 616 lines |
| `handler/AngConfigManager.kt` | 638 | parse/import/export/share/subscription in one `object` |
| `core/CoreServiceManager.kt` | 614 | lifecycle + IPC receiver + timer + traffic stats + delay test + process finder |
| `handler/SettingsManager.kt` | 614 | defaults, migrations, ruleset presets, ports, assets |
| `ui/server/ServerActivity.kt` | 529 | generic editor that also owns `saveServer()` path |
| `util/Utils.kt` | 523 | unrelated helpers (IP math, clipboard, assets, ports, URIs) |
| `ui/server/BaseServerActivity.kt` | 519 | shared form composables + validation + save |
| `ui/server/ServerCustomConfigActivity.kt` | 497 | just below the threshold |
| `root/RootProxyManager.kt` | 475 | root scripts for tun/iptables/ip rules and LAN sharing |

### 5.3 Functions > 80 lines (39 total)

| Length | Location | Function |
|---|---|---|
| 616 | `ui/settings/SettingsActivity.kt:66` | `SettingsScreen` |
| 589 | `ui/films/FilmsActivity.kt:123` | `FilmsMainScreen` |
| 403 | `ui/main/MainScreen.kt:250` | `MainScreen` |
| 328 | `ui/server/ServerActivity.kt:200` | `ServerScreen` |
| 297 | `ui/server/ServerCustomConfigActivity.kt:199` | `ServerCustomConfigScreen` |
| 270 | `ui/subscription/SubSettingActivity.kt:111` | `SubSettingScreen` |
| 232 | `ui/films/FilmsActivity.kt:876` | `MediaDetailsSheetContent` |
| 205 | `core/CoreOutboundBuilder.kt:312` | `populateTransportSettings` |
| 205 | `ui/routing/RoutingEditActivity.kt:111` | `RoutingEditScreen` |
| 173 | `ui/perappproxy/PerAppProxyActivity.kt:111` | `PerAppProxyScreen` |
| 167 | `ui/films/FilmsActivity.kt:1132` | `InternalExoPlayerScreen` |
| 162 | `ui/server/ServerProxyChainActivity.kt:190` | `ProxyChainScreen` |
| 139 | `ui/main/MainScreen.kt:656` | `TopStatusAndTimer` |
| 130 | `ui/subscription/SubEditActivity.kt:124` | `SubEditScreen` |
| 129 | `ui/main/MainDrawer.kt:51` | `MainDrawerContent` |
| 129 | `ui/main/MainScreen.kt:797` | `AnimatedCountryFlag` |
| 129 | `ui/routing/RoutingSettingActivity.kt:167` | `RoutingSettingScreen` |
| 123 | `ui/server/BaseServerActivity.kt:247` | `CommonStreamSecurityFields` |
| 122 | `core/CoreConfigManager.kt:131` | `buildCustomVlessTlsConfig` |
| 119 | `ui/server/BaseServerActivity.kt:126` | `CommonNetworkFields` |
| 111 | `ui/main/MainServerPager.kt:102` | `ServerListPage` |
| 109 | `ui/backup/BackupActivity.kt:184` | `BackupScreen` |
| 108 | `service/DialerNativeService.kt:409` | `handleWsTask` |
| 107 | `ui/main/MainServerPager.kt:267` | `ServerListItem` |
| 104 | `ui/userasset/UserAssetActivity.kt:242` | `UserAssetScreen` |
| 102 | `ui/server/ServerGroupActivity.kt:211` | `ServerGroupScreen` |
| 101 | `ui/routing/RoutingSettingActivity.kt:298` | `RoutingRulesetItem` |
| 99 | `core/CoreConfigManager.kt:332` | `buildCustomProxyOutbound` |
| 98 | `core/CoreConfigManager.kt:432` | `buildCustomRouting` |
| 97 | `ui/logcat/LogcatActivity.kt:124` | `LogcatScreen` |
| 96 | `ui/ScannerActivity.kt:142` | `ScannerScreen` |
| 95 | `ui/apppicker/AppPickerActivity.kt:109` | `AppPickerScreen` |
| 91 | `root/RootProxyManager.kt:74` | `buildTun2socksSetup` |
| 90 | `dto/V2rayNShareItem.kt:79` | `toProfileItem` |
| 90 | `ui/AboutActivity.kt:58` | `AboutScreen` |
| 89 | `root/RootProxyManager.kt:279` | `buildLanShareSetup` |
| 85 | `ui/server/ServerActivity.kt:94` | `saveServer` |
| 84 | `ui/films/FilmsActivity.kt:790` | `FilmPosterCard` |
| 83 | `handler/AngConfigManager.kt:380` | `updateConfigViaSub` |

That is the complete set: **39 functions across 27 files** exceed 80 lines. 29 of them are `@Composable`
functions (every entry under `ui/`), the other 10 are logic: 4 in `core/` (`populateTransportSettings`,
`buildCustomVlessTlsConfig`, `buildCustomProxyOutbound`, `buildCustomRouting`), 2 in `root/`
(`buildTun2socksSetup`, `buildLanShareSetup`), plus `handleWsTask`, `toProfileItem`, `saveServer`,
`updateConfigViaSub`. The size problem is therefore concentrated in the UI layer and in `CoreConfigManager`.


### 5.4 Orphan / unreferenced files

Verified by whole-tree symbol + import scan (declaration-only occurrences, no manifest reference):

| File | Status | Detail |
|---|---|---|
| `ui/main/MainBottomBar.kt` | **dead** | `MainBottomBar` composable is declared and never called; `MainScreen` uses its own bottom bar |
| `service/ProcessService.kt` | **dead** | `ProcessService` class (ProcessBuilder wrapper) has zero usages; root shell work now goes through `root/RootShell.kt` |
| `extension/_Ext.kt: EConfigType.isGroupType()` | **dead** | declared but never called; only `isComplexType()` is used (16 call sites) |
| `dto/CertSha256.kt` | alive but narrow | only `handler/CertificateFingerprintManager.kt` consumes it |
| `service/DialerWebviewService.kt` | alive but narrow | selected only when `ProfileItem.browserDialerMode == WEBVIEW` |
| `core/CoreNativeManager.getLibVersion()` | alive, UI-only | consumed by `ui/AboutActivity.kt:67` and `ui/checkupdate/CheckUpdateActivity.kt:66` |

Manifest-declared components that no Kotlin file references by class name (they are *entry points*, not dead code):
`MyFirebaseMessagingService`, `TaskerReceiver`, `WidgetProvider`, `QSTileService`, `UrlSchemeActivity`,
`ScScannerActivity`, `ScStartActivity`, `ScStopActivity`, `ScSwitchActivity`, `TaskerActivity`,
`BootReceiver`, `CoreTestService`, `SubscriptionUpdateService` (the last two are started via
`MessageHelper` by `ComponentName`, so they *are* referenced indirectly).

### 5.5 Structural observations (architecture, not bugs)

- **No repository/DAO abstraction over storage.** `MmkvManager` is a 1,049-line static object used directly by UI,
  handlers, services and the core builder. Any storage change ripples through ~37 files.
- **IPC is stringly typed.** State travels as ints (`AppConfig.MSG_*`) + `Serializable` extras on two package-scoped
  broadcasts; `MainRepository` re-maps them into `MainServiceEvent`. There is no AIDL/Flow boundary.
- **Global mutable singletons with `SoftReference` back-channels**: `CoreServiceManager.serviceControl`
  (`SoftReference<ServiceControl>`) is how the orchestrator finds the live `Service` (and therefore `Context`).
- **Two tun2socks implementations coexist** (`libhev-socks5-tunnel.so` in-process + `libhevsockstun.so` root
  binary) plus the core's own TUN inbound — three different packet paths behind one preference
  (`PREF_USE_HEV_TUNNEL`, `PREF_ROOT_MODE_ENABLE`).
- **Fork-specific additions are not integrated with the architecture**: `ui/films/*` and
  `MyFirebaseMessagingService` use their own OkHttp/Firebase stack and bypass the core's proxy
  (`Proxy.NO_PROXY`), so they are architecturally outside the VPN data path.
- **JSON config is synthesised, never validated against a schema** — the only "model" is `dto/V2rayConfig.kt`
  (Gson beans), and both directions (template load and emit) rely on nullable fields.
- **`CoreConfigManager` reads global settings directly** (`MmkvManager.decodeSettingsBool(...)` inside the builder),
  so config output depends on mutable global state rather than on explicit parameters — this is the main reason
  it is hard to test in isolation.


---

## 6. Recommended Dive Order

Ordered for phase 2 (correctness/behaviour analysis). Rationale in the last column.

| # | File | Why now |
|---|---|---|
| 1 | `core/CoreServiceManager.kt` (614) | Single owner of core lifecycle, IPC, timers, stats, process finder. Every "why did the VPN not start / not stop / not reload" question lands here first. |
| 2 | `core/CoreConfigManager.kt` (1,487) | Produces the JSON that actually runs. Routing/DNS/balancer/mux/fragment semantics all live here. Already carries `issues_analysis.md` notes. |
| 3 | `core/CoreOutboundBuilder.kt` (693) | Per-protocol outbound + transport/TLS mapping; highest density of protocol-correctness risk (vmess/vless/reality/wireguard/hy2). |
| 4 | `service/CoreVpnService.kt` (393) | TUN setup, per-app rules, MTU/routes/DNS, hev integration, start/stop locking (AtomicBoolean pair). |
| 5 | `handler/MmkvManager.kt` (1,049) | Storage contract for everything else: server lists per subscription, orphan cleanup, recovery, Compose `rememberMmkv*` helpers. |
| 6 | `handler/AngConfigManager.kt` (638) + `fmt/*` (888) | Import/share/subscription correctness; the only place where external formats meet the stored model. |
| 7 | `handler/SettingsManager.kt` (614) | Defaults, migrations, ruleset presets, port allocation — determines runtime config inputs. |
| 8 | `core/CoreConfigContextBuilder.kt` (273) | Outbound resolution (normal / proxy-chain / policy-group) feeding the builder; small file, large blast radius. |
| 9 | `ui/main/MainViewModel.kt` (810) + `MainRepository.kt` (228) | State machine of the home screen, test orchestration, and broadcast→event translation. |
| 10 | `root/RootProxyManager.kt` (475) + `root/RootShell.kt` | Root mode is the least-tested path (iptables/ip rule + spawned binary). |
| 11 | `service/CoreTestService.kt` + `RealPingWorkerService.kt` | Latency/real-ping pipeline; concurrency limiter already has a unit test. |
| 12 | `handler/SubscriptionUpdater.kt` + `service/SubscriptionUpdateService.kt` | WorkManager scheduling, cancel semantics, notification progress. |
| 13 | `ui/server/BaseServerActivity.kt` (519) + `ui/server/ServerActivity.kt` (529) | Validation + persistence of profiles; where "saved but does not connect" originates. |
| 14 | `ui/films/*` (1,731) | Fork-only feature; analyse last unless the fork's behaviour is the target. |
| 15 | `MyFirebaseMessagingService.kt` | 63 lines, isolated; check only for notification-channel/id collisions. |

### Top 5 files that give the most analytical value in phase 2

1. **`core/CoreServiceManager.kt`** — It is the only place where lifecycle, IPC, network handover, dialer and
   statistics meet. Reading it first makes every other file's role obvious; it also concentrates the concurrency
   primitives (`ReentrantLock`, `AtomicBoolean`, `CountDownLatch`, `@Volatile` fields) that determine *when*
   state can be observed.
2. **`core/CoreConfigManager.kt`** — 1,487 lines that decide the actual Xray behaviour (routing order, DNS hosts,
   fakedns, balancer strategies, tuning). Any "config is generated but Xray does not behave" question is answered
   here, and it already has a documented issue list to verify against.
3. **`core/CoreOutboundBuilder.kt`** — Protocol/transport/TLS mapping is the highest-risk correctness surface in a
   proxy client (reality parameters, wireguard keys, hysteria2 pinning, fragment/finalmask). It is self-contained
   enough to review function by function.
4. **`service/CoreVpnService.kt`** — The TUN contract with Android: routes, MTU, DNS, allow/deny lists, HTTP proxy,
   and the start/stop locking that decides whether packets blackhole. Small file, high consequence.
5. **`handler/MmkvManager.kt`** — Every other component trusts its data. Subscription-scoped server lists,
   orphan cleanup, and the MMKV recovery callbacks define whether profiles can silently disappear; also the
   natural place to validate the model used by the core builder.

