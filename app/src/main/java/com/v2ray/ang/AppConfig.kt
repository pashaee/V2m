package com.v2ray.ang

import com.v2ray.ang.core.decodeDecoyPointer


object AppConfig {

    /** The application's package name. */
    const val ANG_PACKAGE = BuildConfig.APPLICATION_ID
    const val TAG = BuildConfig.APPLICATION_ID

    /** Directory names used in the app's file system. */
    const val DIR_ASSETS = "assets"

    const val WEBDAV_BACKUP_DIR = "backups"
    const val WEBDAV_BACKUP_FILE_NAME = "backup_ng.zip"

    /** Legacy configuration keys. */
    const val ANG_CONFIG = "ang_config"

    // Default subscription ID for ungrouped servers
    const val DEFAULT_SUBSCRIPTION_ID = "__default_subscription__"

    /** Preferences mapped to MMKV storage. */
    const val PREF_SNIFFING_ENABLED = "pref_sniffing_enabled"
    const val PREF_ROUTE_ONLY_ENABLED = "pref_route_only_enabled"
    const val PREF_PER_APP_PROXY = "pref_per_app_proxy"
    const val PREF_PER_APP_PROXY_SET = "pref_per_app_proxy_set"
    const val PREF_BYPASS_APPS = "pref_bypass_apps"
    const val PREF_LOCAL_DNS_ENABLED = "pref_local_dns_enabled"
    const val PREF_FAKE_DNS_ENABLED = "pref_fake_dns_enabled"

    /** ME-18: the runtime notice shown when the local DNS hijack had to be skipped. */
    const val PREF_DNS_HIJACK_SKIPPED = "pref_dns_hijack_skipped"
    const val PREF_APPEND_HTTP_PROXY = "pref_append_http_proxy"
    const val PREF_LOCAL_DNS_PORT = "pref_local_dns_port"
    const val PREF_VPN_DNS = "pref_vpn_dns"
    const val PREF_VPN_BYPASS_LAN = "pref_vpn_bypass_lan"
    const val PREF_VPN_INTERFACE_ADDRESS_CONFIG_INDEX = "pref_vpn_interface_address_config_index"
    const val PREF_VPN_MTU = "pref_vpn_mtu"
    const val PREF_ROUTING_DOMAIN_STRATEGY = "pref_routing_domain_strategy"
    const val PREF_ROUTING_RULESET = "pref_routing_ruleset"
    const val PREF_MUX_ENABLED = "pref_mux_enabled"
    const val PREF_MUX_CONCURRENCY = "pref_mux_concurrency"
    const val PREF_MUX_XUDP_CONCURRENCY = "pref_mux_xudp_concurrency"
    const val PREF_MUX_XUDP_QUIC = "pref_mux_xudp_quic"
    const val PREF_FRAGMENT_ENABLED = "pref_fragment_enabled"
    const val PREF_FRAGMENT_PACKETS = "pref_fragment_packets"
    const val PREF_FRAGMENT_LENGTH = "pref_fragment_length"
    const val PREF_FRAGMENT_INTERVAL = "pref_fragment_interval"
    const val PREF_FRAGMENT_MAXSPLIT = "pref_fragment_maxsplit"
    const val PREF_OBSERVATORY_LEAST_PING_INTERVAL = "pref_observatory_least_ping_interval"
    const val PREF_OBSERVATORY_LEAST_LOAD_INTERVAL = "pref_observatory_least_load_interval"
    const val PREF_OBSERVATORY_LEAST_LOAD_METHOD = "pref_observatory_least_load_method"
    const val PREF_OBSERVATORY_LEAST_LOAD_SAMPLING = "pref_observatory_least_load_sampling"
    const val PREF_OBSERVATORY_LEAST_LOAD_TIMEOUT = "pref_observatory_least_load_timeout"

    /** F4: the rolling signal window written by the collector and read by the adaptive engine. */
    const val PREF_ADAPTIVE_SIGNALS = "pref_adaptive_signals"

    const val SUBSCRIPTION_UPDATE_TASK_NAME = "subscription_updater"
    const val SUBSCRIPTION_MIN_INTERVAL_MINUTES = 15L
    const val PREF_SPEED_ENABLED = "pref_speed_enabled"
    const val PREF_CONFIRM_REMOVE = "pref_confirm_remove"
    const val PREF_DOUBLE_COLUMN_DISPLAY = "pref_double_column_display"
    const val PREF_GROUP_ALL_DISPLAY = "pref_group_all_display"
    const val PREF_LANGUAGE = "pref_language"
    const val PREF_APP_LOCALE_MIGRATED = "pref_app_locale_migrated"
    const val PREF_UI_MODE_NIGHT = "pref_ui_mode_night"
    const val PREF_DYNAMIC_COLOR = "pref_dynamic_color"
    const val PREF_IPV6_ENABLED = "pref_ipv6_enabled"
    const val PREF_PREFER_IPV6 = "pref_prefer_ipv6"
    const val PREF_PROXY_SHARING = "pref_proxy_sharing_enabled"
    const val PREF_ENABLE_LOCAL_PROXY = "pref_enable_local_proxy"
    const val PREF_SOCKS_PORT = "pref_socks_port"
    const val PREF_DYNAMIC_SOCKS_PORT = "pref_dynamic_socks_port"
    const val PREF_SOCKS_USERNAME = "pref_socks_username"
    const val PREF_SOCKS_PASSWORD = "pref_socks_password"
    const val PREF_SOCKS_ENABLE_UDP = "pref_socks_enable_udp"
    const val PREF_REMOTE_DNS = "pref_remote_dns"
    const val PREF_DOMESTIC_DNS = "pref_domestic_dns"
    const val PREF_DNS_HOSTS = "pref_dns_hosts"
    const val PREF_DELAY_TEST_URL = "pref_delay_test_url"
    const val PREF_IP_API_URL = "pref_ip_api_url"
    const val PREF_LOGLEVEL = "pref_core_loglevel"
    const val PREF_OUTBOUND_DOMAIN_RESOLVE_METHOD = "pref_outbound_domain_resolve_method"
    const val PREF_MODE = "pref_mode"
    const val PREF_ROOT_MODE_ENABLE = "pref_root_mode_enabled"
    const val PREF_ROOT_LAN_SHARING = "pref_root_lan_sharing"
    const val PREF_IS_BOOTED = "pref_is_booted"
    const val PREF_CHECK_UPDATE_PRE_RELEASE = "pref_check_update_pre_release"
    const val PREF_GEO_FILES_SOURCES = "pref_geo_files_sources"
    const val PREF_USE_HEV_TUNNEL = "pref_use_hev_tunnel_v2"
    const val PREF_HEV_TUNNEL_LOGLEVEL = "pref_hev_tunnel_loglevel"
    const val PREF_HEV_TUNNEL_RW_TIMEOUT = "pref_hev_tunnel_rw_timeout_v2"
    const val PREF_UPDATE_SUBSCRIPTION = "pref_update_subscription"
    const val PREF_AUTO_TEST_AFTER_UPDATE_SUBSCRIPTION = "pref_auto_test_after_update_subscription"
    const val PREF_AUTO_REMOVE_INVALID_AFTER_TEST = "pref_auto_remove_invalid_after_test"
    const val PREF_AUTO_SORT_AFTER_TEST = "pref_auto_sort_after_test"
    const val PREF_REAL_PING_CONCURRENCY = "pref_real_ping_concurrency"

    /** Version string of the bundled core, cached by the daemon so the UI process never loads the native library. */
    const val PREF_CORE_VERSION = "pref_core_version"

    /** QUIC/HTTP3 policy: proxy (default), block (force TCP) or direct. */
    const val PREF_QUIC_POLICY = "pref_quic_policy"

    /** Applies the `noise` mask to UDP (off by default: it can corrupt QUIC). */
    const val PREF_FRAGMENT_UDP_NOISE = "pref_fragment_udp_noise"

    /** Fragment preset: default (50-100/10-20) or mobile (100-200/5-10). */
    const val PREF_FRAGMENT_PROFILE = "pref_fragment_profile"

    /** TCP keep-alive idle time in seconds; Iranian carrier NATs are aggressive (default 25, see KeepAlivePolicy). */
    const val PREF_TCP_KEEPALIVE_IDLE = "pref_tcp_keepalive_idle"

    /** TCP keep-alive interval in seconds (default 10, see KeepAlivePolicy). */
    const val PREF_TCP_KEEPALIVE_INTERVAL = "pref_tcp_keepalive_interval"

    /** TCP Fast Open; off by default because Iranian middleboxes often drop SYNs with data. */
    const val PREF_TCP_FAST_OPEN = "pref_tcp_fast_open"

    /** Connection idle timeout of the core policy level (default 300 s). */
    const val PREF_CONN_IDLE = "pref_conn_idle"

    /** gRPC transport idle timeout in seconds (default 60). */
    const val PREF_GRPC_IDLE_TIMEOUT = "pref_grpc_idle_timeout"

    /** gRPC transport health-check timeout in seconds (default 20). */
    const val PREF_GRPC_HEALTH_TIMEOUT = "pref_grpc_health_timeout"

    /** Routes the Telegram IP ranges through the proxy before any direct/private rule (default on). */
    const val PREF_TELEGRAM_ROUTING = "pref_telegram_routing"

    /** One-release opt-out for the legacy hand-written VLESS+TLS config path. */
    const val PREF_LEGACY_CUSTOM_VLESS = "pref_legacy_custom_vless"

    // ── Aether core (userspace WARP/MASQUE) ────────────────────────────────────────────────────
    //
    // Aether is not a library: it is a separate Rust process that opens a loopback SOCKS5 listener,
    // and the bundled Xray dials that listener as an ordinary `socks` outbound. Nothing about the
    // tunnel, the TUN front end or the existing routing rules changes because of it.

    /** Loopback SOCKS5 port the Aether core binds (its documented default). */
    const val PORT_AETHER_SOCKS = "1819"

    /** Loopback SOCKS5 port the core adds when Tor rides inside the tunnel (`--tor`). */
    const val PORT_AETHER_TOR = "1820"

    /**
     * Executable name of the Aether core.
     *
     * It is packaged as a JNI library so the installer unpacks it into `nativeLibraryDir`, the only
     * app-writable directory whose files are marked executable. This is why
     * `packaging.jniLibs.useLegacyPackaging` must stay `true`.
     */
    const val AETHER_CORE_BIN = "libaether.so"

    /**
     * PERF-11: the Psiphon client and the Tor pluggable transport (`liblyrebird.so`) are no longer bundled.
     * Together they were ~35 MB per ABI and neither is on this fork's optimised path; a profile that asks for Tor
     * now reports "not supported in this build" instead of failing at process start. Re-adding either binary only
     * requires restoring the constant(s) and the `libs/<abi>/` entries.
     */

    /** Environment variable through which the app can tell the core where its Tor transport lives. */
    const val ENV_AETHER_TOR_PT = "AETHER_TOR_PT"

    /** `aether://` share-link prefix; [EConfigType.AETHER] keeps the numeric id 500 of PattNG. */
    const val AETHER = "aether://"

    /** Cache keys. */
    const val CACHE_SUBSCRIPTION_ID = "cache_subscription_id"

    /** Protocol identifiers. */
    const val PROTOCOL_FREEDOM = "freedom"

    /** Tag of the built-in DNS outbound. */
    const val TAG_DNS_OUT = "dns-out"

    /**
     * Telegram (MTProto) IP ranges.
     *
     * MTProto carries no SNI/hostname, so domain sniffing and `geosite:` rules can never match it. These ranges
     * (the officially published subset used by v2rayNG-family clients) plus `geoip:telegram` are routed to the
     * proxy *before* any direct/private rule so that Telegram never falls back to a direct connection and gets
     * stuck on "Connecting" on Iranian mobile networks.
     */
    val TELEGRAM_CIDRS = arrayListOf(
        "91.108.4.0/22",
        "91.108.8.0/22",
        "91.108.12.0/22",
        "91.108.16.0/22",
        "91.108.20.0/22",
        "91.108.56.0/22",
        "149.154.160.0/20",
        "185.76.151.0/24",
    )

    /** Broadcast actions. */
    const val BROADCAST_ACTION_SERVICE = "$ANG_PACKAGE.action.service"
    const val BROADCAST_ACTION_ACTIVITY = "$ANG_PACKAGE.action.activity"
    const val BROADCAST_ACTION_WIDGET_CLICK = "$ANG_PACKAGE.action.widget.click"

    /**
     * Signature-level permission that protects the internal control channel between the UI process,
     * the daemon process and the `:bg` worker process.
     */
    const val PERMISSION_INTERNAL = "$ANG_PACKAGE.permission.INTERNAL"

    /** Tasker extras. */
    const val TASKER_EXTRA_BUNDLE = "com.twofortyfouram.locale.intent.extra.BUNDLE"
    const val TASKER_EXTRA_STRING_BLURB = "com.twofortyfouram.locale.intent.extra.BLURB"
    const val TASKER_EXTRA_BUNDLE_SWITCH = "tasker_extra_bundle_switch"
    const val TASKER_EXTRA_BUNDLE_GUID = "tasker_extra_bundle_guid"
    const val TASKER_DEFAULT_GUID = "Default"

    /** Token that the plugin editor puts into the bundle; the receiver refuses bundles without it. */
    const val TASKER_EXTRA_BUNDLE_TOKEN = "tasker_extra_bundle_token"

    /** Settings key holding that token (created on first use, never exported/logged). */
    const val PREF_TASKER_TOKEN = "pref_tasker_token"

    /**
     * When IPv6 is disabled the tunnel still captures `::/0` (anti-leak). This switch additionally emits an
     * explicit `block` rule for IPv6 so the drop is visible in the core log; default on, no UI yet.
     */
    const val PREF_BLOCK_IPV6_WHEN_DISABLED = "pref_block_ipv6_when_disabled"

    /** Adaptive tuning preset: `iran-mobile-auto` (default), `conservative`, `aggressive` or `manual`. */
    const val PREF_TUNING_PRESET = "pref_tuning_preset"

    /** Allows the periodic subscription updater to fall back to a direct (outside the tunnel) fetch. */
    const val PREF_ALLOW_DIRECT_SUBSCRIPTION = "pref_allow_direct_subscription"

    /** Tags for different proxy modes. */
    const val TAG_PROXY = "proxy"
    const val TAG_DIRECT = "direct"
    const val TAG_BLOCKED = "block"
    const val TAG_FRAGMENT = "fragment"
    const val TAG_DNS = "dns-module"
    const val TAG_DOMESTIC_DNS = "domestic-dns"
    const val TAG_BALANCER = "balancer-main"
    const val TAG_BALANCER_PRE = "balancer"

    /** Network-related constants. */
    const val UPLINK = "uplink"
    const val DOWNLINK = "downlink"

    /** URLs for various resources. */
    const val GITHUB_URL = "https://github.com"
    const val GITHUB_RAW_URL = "https://raw.githubusercontent.com"
    const val GITHUB_DOWNLOAD_URL = "$GITHUB_URL/%s/releases/latest/download"
    const val ANDROID_PACKAGE_NAME_LIST_URL = "$GITHUB_RAW_URL/2dust/androidpackagenamelist/master/proxy.txt"
    const val APP_URL = "$GITHUB_URL/pashaee/V2m"
    const val APP_API_URL = "https://api.github.com/repos/pashaee/V2m/releases/latest"
    const val APP_ISSUES_URL = "$APP_URL/issues"
    const val APP_WIKI_MODE = "$APP_URL/wiki/Mode"
    const val APP_PRIVACY_POLICY = "$GITHUB_RAW_URL/2dust/v2rayNG/master/CR.md"
    const val APP_PROMOTION_URL = "aHR0cHM6Ly85LjIzNDQ1Ni54eXovYWJjLmh0bWw="
    const val TG_CHANNEL_URL = "https://t.me/v2raymasterss"
    const val DELAY_TEST_URL = "https://www.gstatic.com/generate_204"
    const val DELAY_TEST_URL2 = "https://www.google.com/generate_204"
    const val OBSERVATORY_LEAST_PING_INTERVAL = "3m"
    const val OBSERVATORY_LEAST_LOAD_INTERVAL = "5m"
    const val OBSERVATORY_LEAST_LOAD_METHOD = "HEAD"
    const val OBSERVATORY_LEAST_LOAD_SAMPLING = "2"
    const val OBSERVATORY_LEAST_LOAD_TIMEOUT = "30s"

    //    const val IP_API_URL = "https://speed.cloudflare.com/meta"
    const val IP_API_URL = "https://api.ip.sb/geoip"

    /** DNS server addresses. */
    const val DNS_PROXY = "https://cloudflare-dns.com/dns-query"

    /**
     * Bootstrap resolver for Iranian networks (the previous value was AliDNS, which is unreachable there).
     *
     * **Candidate addresses**: the first addresses of each public Iranian resolver. They are only used to resolve
     * a resolver's own hostname before the tunnel is up; a tier that does not answer is skipped.
     */
    const val DNS_DIRECT = "217.218.155.155"
    /**
     * Bootstrap resolver tiers for Iranian networks (V2-DNS-004).
     *
     * Tier 1: ITC + Shatel + Pishgaman (largest backbones).
     * Tier 2: Shecan (2 IPs) + Electro (2 IPs).
     * Tier 3: Shatel/Pishgaman backup + Begzar (2 IPs).
     * Tier 4: Radar + 403 (last resort; may return filtered/CNAME answers — crossValidate protects).
     *
     * The previous shape had two tiers with one address per resolver, so a single blocked address killed the
     * resolver for that start. Every address here is a candidate and needs on-device validation; no resolver
     * was invented for this ticket.
     */
    val DNS_BOOTSTRAP_TIERS = listOf(
        listOf("217.218.155.155", "217.218.127.127", "85.15.1.14", "5.202.100.100"),
        listOf("178.22.122.100", "185.51.200.2", "78.157.42.100", "78.157.42.101"),
        listOf("85.15.1.15", "5.202.100.101", "185.55.226.26", "185.55.226.25"),
        listOf("10.202.10.10", "10.202.10.11", "10.202.10.202", "10.202.10.102"),
    )
    /**
     * VPN DNS fallback, advertised to the platform through `VpnService.Builder.addDnsServer` (V2-DNS-002).
     *
     * **Kept globally reachable on purpose (G5).** The report proposed an Iranian resolver here; that would break
     * the tunnel whenever the local DNS hijack is off: the advertised address is the destination apps actually
     * query, and with the hijack off port 53 is routed to the proxy, so the query arrives at the resolver from the
     * foreign exit address — an Iranian resolver (Shecan/Begzar/ITC) answers only domestic clients and would drop
     * it, leaving the tunnel without DNS. Domestic resolvers are therefore used **only** for the pre-tunnel
     * bootstrap ([DNS_BOOTSTRAP_TIERS]); the advertised fallback stays a resolver that answers from any egress.
     */
    const val DNS_VPN = "1.1.1.1"
    const val GEOSITE_PRIVATE = "geosite:private"
    const val GEOSITE_CN = "geosite:cn"
    const val GEOIP_PRIVATE = "geoip:private"
    const val GEOIP_CN = "geoip:cn"

    /** Geo data file names. */
    const val GEOSITE_DAT = "geosite.dat"
    const val GEOIP_DAT = "geoip.dat"
    const val GEOIP_ONLY_CN_PRIVATE_DAT = "geoip-only-cn-private.dat"
    const val GEOIP_ONLY_CN_PRIVATE_URL = "$GITHUB_RAW_URL/Loyalsoldier/geoip/release/$GEOIP_ONLY_CN_PRIVATE_DAT"

    /** Ports and addresses for various services. */
    const val PORT_LOCAL_DNS = "10853"
    const val PORT_SOCKS = "10808"
    const val WIREGUARD_LOCAL_ADDRESS_V4 = "172.16.0.2/32"
    const val WIREGUARD_LOCAL_ADDRESS_V6 = "2606:4700:110:8f81:d551:a0:532e:a2b3/128"
    const val WIREGUARD_LOCAL_MTU = "1420"
    const val LOOPBACK = "127.0.0.1"

    /** Message constants for communication. */
    const val MSG_REGISTER_CLIENT = 1
    const val MSG_STATE_RUNNING = 11
    const val MSG_STATE_NOT_RUNNING = 12

    /** ME-18: the daemon skipped the local DNS hijack (resolver could not be pinned). */
    const val MSG_DNS_HIJACK_SKIPPED = 13
    const val MSG_UNREGISTER_CLIENT = 2
    const val MSG_STATE_START = 3
    const val MSG_STATE_START_SUCCESS = 31
    const val MSG_STATE_START_FAILURE = 32
    const val MSG_STATE_STOP = 4
    const val MSG_STATE_STOP_SUCCESS = 41
    const val MSG_STATE_RESTART = 5
    const val MSG_MEASURE_DELAY = 6
    const val MSG_MEASURE_DELAY_RESULT = 61
    const val MSG_MEASURE_CONFIG_START = 7
    const val MSG_MEASURE_CONFIG_CANCEL = 71
    const val MSG_MEASURE_CONFIG_SUCCESS = 72
    const val MSG_MEASURE_CONFIG_NOTIFY = 73
    const val MSG_MEASURE_CONFIG_FINISH = 74

    const val MSG_SUB_UPDATE_START = 8
    const val MSG_SUB_UPDATE_CANCEL = 81

    /** Notification channel IDs and names. */
    // Use a new ID because Android does not let an app raise an existing channel's importance.
    const val RAY_NG_CHANNEL_ID = "CORE_M_CH_ID_V2"
    const val RAY_NG_CHANNEL_NAME = "Core Background Service"

    /** Protocols Scheme **/
    const val VMESS = "vmess://"
    const val CUSTOM = ""
    const val SHADOWSOCKS = "ss://"
    const val SOCKS = "socks://"
    const val SOCKS4 = "socks4://"
    const val SOCKS5 = "socks5://"
    const val HTTP = "http://"
    const val VLESS = "vless://"
    const val TROJAN = "trojan://"
    const val WIREGUARD = "wireguard://"
    const val TUIC = "tuic://"
    const val HYSTERIA = "hysteria://"
    const val HYSTERIA2 = "hysteria2://"
    const val HY2 = "hy2://"
    const val V2RAYNFMTS = "v2rayn://"

    /** Give a good name to this, IDK*/
    const val VPN = "VPN"
    const val VPN_MTU = 1500

    /** Root (system-wide) mode runtime constants. */
    const val ROOT_RUNTIME_DIR = "sys_cache"
    const val ROOT_IPTABLES_CHAIN = "CORE_FILTER"
    const val ROOT_FWMARK = 255            // defensive RETURN tag; hev's only upstream socket is loopback (already bypassed)
    const val ROOT_MARK_ROUTE = 1          // packets we want pushed into the tun device
    const val ROOT_ROUTE_TABLE = 2024
    const val ROOT_RULE_PRIORITY = 1000
    const val ROOT_TUN_NAME = "utun7788"
    /**
     * Fake-DNS pool we emit explicitly. Narrowed from the core default 198.18.0.0/15 to a /16 so it stops
     * overlapping the root-mode TUN subnet (198.19.0.0/16); see ME-05.
     */
    const val FAKEDNS_POOL = "198.18.0.0/16"

    // Keep the root TUN subnet disjoint from the fake-DNS pool above.
    const val ROOT_TUN_ADDR_V4 = "198.19.0.1/30"
    const val ROOT_TUN_ADDR_V6 = "fdfe:dcba:9876::1/64"

    // hev-socks5-tunnel run as a standalone root binary (reuses the same project already
    // bundled for the VPN hev path; distinct filename from the JNI lib to avoid collision).
    const val ROOT_TUN2SOCKS_BIN = "libhevsockstun.so"
    const val ROOT_FWD_CHAIN = "CORE_FWD"   // FORWARD chain for LAN/tethering sharing
    const val ROOT_DNS_CHAIN = "CORE_DNS"   // nat chain for tethered-client DNS DNAT
    const val ROOT_V6_CHAIN = "CORE6_FILTER"       // ip6tables filter/OUTPUT chain: blackhole native IPv6 when it isn't tunneled
    const val ROOT_V6_FWD_CHAIN = "CORE6_FWD" // ip6tables FORWARD chain: route or reject tethered clients' native IPv6
    const val ROOT_V6_PRE_CHAIN = "CORE6_PRE" // ip6tables mangle/PREROUTING chain: mark forwarded clients' IPv6 into the tun
    const val ROOT_LAN_DNS = "1.1.1.1"          // fallback resolver for tethered clients when no plain-IPv4 DNS is configured
    const val ROOT_OOM_SCORE = "-1000"          // oom_score_adj that makes the LMK never kill us

    /** hev-sock5-tunnel read-write-timeout value */
    const val HEVTUN_RW_TIMEOUT = "300,60"

    // Google API rule constants
    const val GOOGLEAPIS_CN_DOMAIN = "domain:googleapis.cn"
    const val GOOGLEAPIS_COM_DOMAIN = "googleapis.com"

    // Android Private DNS constants
    const val DNS_ALIDNS_DOMAIN = "dns.alidns.com"
    const val DNS_CISCO_SSE_DOMAIN = "dns.sse.cisco.com"
    const val DNS_CISCO_UMBRELLA_DOMAIN = "dns.umbrella.com"
    const val DNS_CLOUDFLARE_ONE_DOMAIN = "one.one.one.one"
    const val DNS_CLOUDFLARE_ONEDOT_DNS_DOMAIN = "1dot1dot1dot1.cloudflare-dns.com"
    const val DNS_CLOUDFLARE_DNS_COM_DOMAIN = "dns.cloudflare.com"
    const val DNS_CLOUDFLARE_DNS_DOMAIN = "cloudflare-dns.com"
    const val DNS_CLOUDFLARE_WARP_DOMAIN = "engage.cloudflareclient.com"
    const val DNS_DNSPOD_DOH_DOMAIN = "doh.pub"
    const val DNS_DNSPOD_DOT_DOMAIN = "dot.pub"
    const val DNS_GOOGLE_DOMAIN = "dns.google"
    const val DNS_QUAD9_DOMAIN = "dns.quad9.net"
    const val DNS_SB_DOMAIN = "dns.sb"
    const val DNS_YANDEX_DOMAIN = "common.dot.dns.yandex.net"

    const val DEFAULT_PORT = 443
    const val DEFAULT_SECURITY = "auto"
    const val DEFAULT_LEVEL = 8
    const val DEFAULT_NETWORK = "tcp"
    const val TLS = "tls"
    const val REALITY = "reality"
    const val HEADER_TYPE_HTTP = "http"

    // ── DECOY phase: SNI-spoofing (Decoy222) ────────────────────────────────────────────────────────────
    /**
     * The decoy name Xray puts in the throw-away ClientHello (`sockopt.dialMode = "Decoy222.auto.<sni>"`).
     *
     * It is a build constant, not a user preference: this phase ships **no** UI, no settings row and no
     * backup entry, and no preference key is read or written for the decoy name.
     * `chatgpt.com` is the value the reference implementation has been measured with and is reachable on
     * Iranian mobile networks.
     */
    const val DEFAULT_DECOY222_SNI = "chatgpt.com"

    /**
     * DECOY phase: the global Decoy222 dialMode is **on by default for VLESS profiles** and for nothing else.
     *
     * It is an internal constant rather than a preference on purpose (no `pref_decoy222_*` key exists). A
     * REALITY profile is skipped: it carries its own camouflage SNI and must stay byte-for-byte as written.
     * The string only ever reaches the core when the bundled core proved it understands the `Decoy222`
     * dialect (see [com.v2ray.ang.core.Decoy222Capability]).
     */
    internal const val DECOY222_ENABLED_FOR_VLESS = true

    /**
     * DECOY-PTR: the owner-controlled pointer domain whose **CNAME target** is the decoy SNI.
     *
     * The owner changes the target in the DNS panel (Cloudflare: CNAME, proxy **off**, TTL 60–300 s) and the
     * app follows it without an update. The pointer itself is never used as the decoy; only its validated
     * CNAME target is (see [com.v2ray.ang.core.DecoySniResolver]).
     *
     * DECOY-OBF: the name is stored encoded ([com.v2ray.ang.core.DecoyPointerObf], an `IntArray` plus a rolling
     * key), so no source file, resource or APK string table carries it literally. [decodeDecoyPointer] is the
     * only way back; the lazy delegate decodes once per process and every consumer still receives the same
     * string as before, so the resolve/cache/fallback logic is untouched.
     */
    val DECOY_POINTER_DOMAIN: String by lazy { decodeDecoyPointer() }

    /**
     * DECOY-PTR: resolvers tried **in order** (domestic operators first, the global one last).
     *
     * The lookup is a direct UDP query from the daemon before the tunnel exists, so it never depends on the
     * core being up and never runs per packet.
     *
     * SNI-002: a name needs **two different operators** to agree, so the two domestic addresses of the primary
     * tier count as one vote (see `DecoySniResolver.operatorOf`). The middle two addresses are candidates for
     * that second domestic vote — they need on-device confirmation before they may be relied on. The global
     * address is last because it is frequently blocked on Iranian mobile networks.
     */
    val DECOY_RESOLVERS = listOf(
        "217.218.155.155",
        "217.218.127.127",
        "85.15.1.14",      // candidate, needs on-device confirmation
        "5.202.100.100",   // candidate, needs on-device confirmation
        "8.8.8.8",
    )

    /** DECOY-PTR: per-resolver budget; short on purpose so a blocked resolver cannot delay a start. */
    const val DECOY_RESOLVE_TIMEOUT_MS = 500L

    /**
     * DECOY-PTR: hard budget for the whole resolver chain (four operators × 500 ms; a confirmation needs two).
     *
     * This keeps the first build on a network — and in particular the handover reload, whose build is bounded
     * to 6 s — inside its watchdog; after that the per-network cache answers instantly.
     */
    const val DECOY_RESOLVE_BUDGET_MS = 2_000L

    /**
     * DECOY-PTR: the cache never outlives this, even when the DNS record's TTL is longer:
     * `TTL = min(recordTTL, cap)`. A pointer change in the panel is therefore picked up within minutes.
     */
    const val DECOY_PTR_TTL_CAP_MS = 300_000L

    const val UNIDENTIFIED_PACKAGE = "__unknown_app__"

    val DNS_ALIDNS_ADDRESSES = arrayListOf("223.5.5.5", "223.6.6.6", "2400:3200::1", "2400:3200:baba::1")
    val DNS_CISCO_SSE_ADDRESSES = arrayListOf("208.67.220.220", "208.67.222.222", "2620:119:35::35", "2620:119:53::53")
    val DNS_CISCO_UMBRELLA_ADDRESSES = arrayListOf("208.67.220.220", "208.67.222.222", "2620:119:35::35", "2620:119:53::53")
    val DNS_CLOUDFLARE_ONE_ADDRESSES = arrayListOf("1.1.1.1", "1.0.0.1", "2606:4700:4700::1111", "2606:4700:4700::1001")
    val DNS_CLOUDFLARE_ONEDOT_DNS_ADDRESSES = arrayListOf("1.1.1.1", "1.0.0.1", "2606:4700:4700::1111", "2606:4700:4700::1001")
    val DNS_CLOUDFLARE_DNS_COM_ADDRESSES = arrayListOf("162.159.61.8", "172.64.41.8", "2a06:98c1:52::8", "2803:f800:53::8")
    val DNS_CLOUDFLARE_DNS_ADDRESSES = arrayListOf("104.16.248.249", "104.16.249.249", "2606:4700::6810:f8f9", "2606:4700::6810:f9f9")
    val DNS_CLOUDFLARE_WARP_ADDRESSES = arrayListOf("162.159.192.1", "2606:4700:d0::a29f:c001")
    val DNS_DNSPOD_DOH_ADDRESSES = arrayListOf("1.12.12.12", "120.53.53.53")
    val DNS_DNSPOD_DOT_ADDRESSES = arrayListOf("1.12.12.12", "120.53.53.53")
    val DNS_GOOGLE_ADDRESSES = arrayListOf("8.8.8.8", "8.8.4.4", "2001:4860:4860::8888", "2001:4860:4860::8844")
    val DNS_QUAD9_ADDRESSES = arrayListOf("9.9.9.9", "149.112.112.112", "2620:fe::fe", "2620:fe::9")
    val DNS_SB_ADDRESSES = arrayListOf("45.11.45.11", "185.222.222.222", "2a09::", "2a11::")
    val DNS_YANDEX_ADDRESSES = arrayListOf("77.88.8.8", "77.88.8.1", "2a02:6b8::feed:0ff", "2a02:6b8:0:1::feed:0ff")

    //minimum list https://serverfault.com/a/304791
    val ROUTED_IP_LIST = arrayListOf(
        "0.0.0.0/5",
        "8.0.0.0/7",
        "11.0.0.0/8",
        "12.0.0.0/6",
        "16.0.0.0/4",
        "32.0.0.0/3",
        "64.0.0.0/2",
        "128.0.0.0/3",
        "160.0.0.0/5",
        "168.0.0.0/6",
        "172.0.0.0/12",
        "172.32.0.0/11",
        "172.64.0.0/10",
        "172.128.0.0/9",
        "173.0.0.0/8",
        "174.0.0.0/7",
        "176.0.0.0/4",
        "192.0.0.0/9",
        "192.128.0.0/11",
        "192.160.0.0/13",
        "192.169.0.0/16",
        "192.170.0.0/15",
        "192.172.0.0/14",
        "192.176.0.0/12",
        "192.192.0.0/10",
        "193.0.0.0/8",
        "194.0.0.0/7",
        "196.0.0.0/6",
        "200.0.0.0/5",
        "208.0.0.0/4",
        "240.0.0.0/4"
    )

    val PRIVATE_IP_LIST = arrayListOf(
        "0.0.0.0/8",
        "10.0.0.0/8",
        "127.0.0.0/8",
        "172.16.0.0/12",
        "192.168.0.0/16",
        "169.254.0.0/16",
        "224.0.0.0/4"
    )

    val GEO_FILES_SOURCES = arrayListOf(
        "Loyalsoldier/v2ray-rules-dat",
        "runetfreedom/russia-v2ray-rules-dat",
        "Chocolate4U/Iran-v2ray-rules"
    )

    val BUILTIN_OUTBOUND_TAGS = setOf(
        TAG_PROXY,
        TAG_DIRECT,
        TAG_BLOCKED,
    )

    val OBSERVATORY_DURATION_PATTERN = Regex("""[1-9]\d*(ms|s|m|h)""")
}
