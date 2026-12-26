package com.v2ray.ang.handler

import android.content.Context
import android.content.res.AssetManager
import android.os.Build
import android.text.TextUtils
import com.v2ray.ang.AppConfig
import com.v2ray.ang.AppConfig.ANG_PACKAGE
import com.v2ray.ang.AppConfig.DEFAULT_SUBSCRIPTION_ID
import com.v2ray.ang.AppConfig.GEOIP_PRIVATE
import com.v2ray.ang.AppConfig.GEOSITE_PRIVATE
import com.v2ray.ang.AppConfig.TAG_DIRECT
import com.v2ray.ang.AppConfig.VPN
import com.v2ray.ang.core.DefaultRulesets
import com.v2ray.ang.core.DnsResolverValidation
import com.v2ray.ang.core.InboundPolicy
import com.v2ray.ang.core.KeepAlivePolicy
import com.v2ray.ang.core.SettingsDefaults
import com.v2ray.ang.core.TuningPolicy
import com.v2ray.ang.core.SettingsValidation
import com.v2ray.ang.dto.V2rayConfig
import com.v2ray.ang.dto.entities.ProfileItem
import com.v2ray.ang.dto.entities.RulesetItem
import com.v2ray.ang.dto.entities.SubscriptionItem
import com.v2ray.ang.enums.EConfigType
import com.v2ray.ang.enums.RoutingType
import com.v2ray.ang.enums.VpnInterfaceAddressConfig
import com.v2ray.ang.extension.moveItem
import com.v2ray.ang.handler.MmkvManager.decodeAllServerList
import com.v2ray.ang.handler.MmkvManager.decodeServerConfig
import com.v2ray.ang.handler.MmkvManager.decodeSubsList
import com.v2ray.ang.handler.MmkvManager.decodeSubscription
import com.v2ray.ang.handler.MmkvManager.encodeSubscription
import com.v2ray.ang.handler.MmkvManager.removeSubscription
import com.v2ray.ang.util.JsonUtil
import com.v2ray.ang.util.LogUtil
import com.v2ray.ang.util.Utils
import java.io.File
import java.io.FileOutputStream
import kotlin.random.Random

object SettingsManager {

    /** Highest usable TCP/UDP port. */
    private const val MAX_PORT = 65535

    @Volatile
    private var runtimeSocksPort: Int? = null

    fun initApp(context: Context) {
        // Runs in every process on every start, so the work itself must be idempotent: the marker (written
        // under the storage lock) makes migrations run once per install, even when only the daemon starts
        // (boot receiver / quick-settings tile with no UI process).
        MmkvManager.runExclusive {
            ensureDefaultSettings()
            initRoutingRulesets(context)

            val storedVersion = MmkvManager.decodeSettingsInt(MigrationState.KEY_MIGRATION_VERSION, 0)
            if (MigrationState.needsMigration(storedVersion)) {
                //ensureDefaultSubscription()
                migrateServerListToSubscriptions()
                migrateHysteria2PinSHA256()
                MmkvManager.encodeSettings(MigrationState.KEY_MIGRATION_VERSION, MigrationState.CURRENT_VERSION)
            }
        }
    }

    /**
     * The seeded default rulesets.
     *
     * Moved to [DefaultRulesets] so the install-time seed and the "restore defaults" button in the routing
     * screen cannot drift apart (they used to be two hand-maintained JSON blobs).
     */
    private fun getDefaultV2mRulesets(): MutableList<RulesetItem>? = DefaultRulesets.v2mDefaults()


    /**
     * Initialize routing rulesets.
     * @param context The application context.
     */
    private fun initRoutingRulesets(context: Context) {
        // Seed once per install. `isNullOrEmpty()` alone resurrected the defaults after the user deleted every
        // rule, so the marker is authoritative; existing non-empty data is never overwritten.
        val initialised = MmkvManager.decodeSettingsBool(MigrationState.KEY_RULESETS_INITIALISED)
        if (!MigrationState.needsRulesetSeed(initialised)) return

        val exist = MmkvManager.decodeRoutingRulesets()
        if (exist.isNullOrEmpty()) {
            val rulesetList = getDefaultV2mRulesets() ?: getPresetRoutingRulesets(context)
            if (rulesetList != null) {
                MmkvManager.encodeRoutingRulesets(rulesetList)
            }
        }
        MmkvManager.encodeSettings(MigrationState.KEY_RULESETS_INITIALISED, true)
    }

    /**
     * Get preset routing rulesets.
     * @param context The application context.
     * @param type The routing preset type.
     * @return A mutable list of RulesetItem.
     */
    private fun getPresetRoutingRulesets(context: Context, type: RoutingType = RoutingType.WHITE): MutableList<RulesetItem>? {
        if (type == RoutingType.WHITE) {
            getDefaultV2mRulesets()?.let { return it }
        }

        val assets = Utils.readTextFromAssets(context, type.fileName)
        if (TextUtils.isEmpty(assets)) {
            return null
        }

        return JsonUtil.fromJsonSafe(assets, Array<RulesetItem>::class.java)?.toMutableList()
    }

    /**
     * Reset routing rulesets from presets.
     * @param context The application context.
     * @param type The routing preset type.
     */
    fun resetRoutingRulesetsFromPresets(context: Context, type: RoutingType): Boolean {
        val rulesetList = getPresetRoutingRulesets(context, type) ?: return false
        return resetRoutingRulesetsCommon(rulesetList)
    }

    /**
     * Reset routing rulesets.
     * @param content The content of the rulesets.
     * @return True if successful, false otherwise.
     */
    fun resetRoutingRulesets(content: String?): Boolean {
        if (content.isNullOrEmpty()) {
            return false
        }

        try {
            val rulesetList = JsonUtil.fromJsonSafe(content, Array<RulesetItem>::class.java)?.toMutableList()
            if (rulesetList.isNullOrEmpty()) {
                return false
            }

            return resetRoutingRulesetsCommon(rulesetList)
        } catch (e: Exception) {
            LogUtil.e(ANG_PACKAGE, "Failed to reset routing rulesets", e)
            return false
        }
    }

    /**
     * Common method to reset routing rulesets.
     * @param rulesetList The list of rulesets.
     */
    private fun resetRoutingRulesetsCommon(rulesetList: MutableList<RulesetItem>): Boolean {
        val rulesetNew: MutableList<RulesetItem> = mutableListOf()
        MmkvManager.decodeRoutingRulesets()?.forEach { key ->
            if (key.locked == true) {
                rulesetNew.add(key)
            }
        }

        rulesetNew.addAll(rulesetList)
        return MmkvManager.encodeRoutingRulesets(rulesetNew)
    }

    /**
     * Get a routing ruleset by index.
     * @param index The index of the ruleset.
     * @return The RulesetItem.
     */
    fun getRoutingRuleset(index: Int): RulesetItem? {
        if (index < 0) return null

        val rulesetList = MmkvManager.decodeRoutingRulesets()
        if (rulesetList.isNullOrEmpty()) return null

        return rulesetList[index]
    }

    /**
     * Save a routing ruleset.
     * @param index The index of the ruleset.
     * @param ruleset The RulesetItem to save.
     */
    fun saveRoutingRuleset(index: Int, ruleset: RulesetItem?): Boolean {
        if (ruleset == null) return false

        var rulesetList = MmkvManager.decodeRoutingRulesets()
        if (rulesetList.isNullOrEmpty()) {
            rulesetList = mutableListOf()
        }

        if (index < 0 || index >= rulesetList.count()) {
            rulesetList.add(0, ruleset)
        } else {
            rulesetList[index] = ruleset
        }
        return MmkvManager.encodeRoutingRulesets(rulesetList)
    }

    /**
     * Remove a routing ruleset by index.
     * @param index The index of the ruleset.
     */
    fun removeRoutingRuleset(index: Int): Boolean {
        if (index < 0) return false

        val rulesetList = MmkvManager.decodeRoutingRulesets()
        if (rulesetList.isNullOrEmpty()) return false

        rulesetList.removeAt(index)
        return MmkvManager.encodeRoutingRulesets(rulesetList)
    }

    /**
     * Check if routing rulesets bypass LAN.
     * @return True if bypassing LAN, false otherwise.
     */
    fun routingRulesetsBypassLan(): Boolean {
        val vpnBypassLan = SettingsDefaults.vpnBypassLan(MmkvManager.decodeSettingsString(AppConfig.PREF_VPN_BYPASS_LAN))
        if (vpnBypassLan == "1") {
            return true
        } else if (vpnBypassLan == "2") {
            return false
        }

        val guid = MmkvManager.getSelectServer() ?: return false
        val config = decodeServerConfig(guid) ?: return false
        if (config.configType == EConfigType.CUSTOM) {
            val raw = MmkvManager.decodeServerRaw(guid) ?: return false
            val v2rayConfig = JsonUtil.fromJsonSafe(raw, V2rayConfig::class.java)
            val exist = v2rayConfig?.routing?.rules?.filter { it.outboundTag == TAG_DIRECT }?.any {
                it.domain?.contains(GEOSITE_PRIVATE) == true || it.ip?.contains(GEOIP_PRIVATE) == true
            }
            return exist == true
        }

        val rulesetItems = MmkvManager.decodeRoutingRulesets()
        val exist = rulesetItems?.filter { it.enabled && it.outboundTag == TAG_DIRECT }?.any {
            it.domain?.contains(GEOSITE_PRIVATE) == true || it.ip?.contains(GEOIP_PRIVATE) == true
        }
        return exist == true
    }

    /**
     * Get server via remarks.
     * @param remarks The remarks of the server.
     * @return The ProfileItem.
     */
    fun getServerViaRemarks(remarks: String?): ProfileItem? {
        if (remarks.isNullOrEmpty()) {
            return null
        }
        val serverList = decodeAllServerList()
        return serverList
            .mapNotNull { guid -> decodeServerConfig(guid) }
            .firstOrNull { it.remarks == remarks }
    }

    /**
     * Collects non-empty profile remarks while excluding specific config types.
     */
    fun getProfileRemarks(excludeConfigTypes: Set<EConfigType> = setOf(EConfigType.CUSTOM)): List<String> {
        return decodeAllServerList()
            .asSequence()
            .mapNotNull { guid -> decodeServerConfig(guid) }
            .filter { profile -> profile.configType !in excludeConfigTypes }
            .map { it.remarks.trim() }
            .filter { it.isNotEmpty() }
            .distinct()
            .toList()
    }

    /**
     * Removes the subscription.
     * If there are no remaining subscriptions,
     * it creates a new default subscription to ensure that ungroup
     **/
    fun removeSubscriptionWithDefault(subid: String) {
        SubscriptionUpdater.cancelOne(subId = subid)
        // Remove the subscription
        removeSubscription(subid)

        // After removal, check if there are any subscriptions left. If not, create a default subscription.
        val subsList2 = decodeSubsList()
        if (subsList2.isNotEmpty()) {
            return
        }

        val defaultSub = SubscriptionItem(
            remarks = "Default",
        )
        encodeSubscription(DEFAULT_SUBSCRIPTION_ID, defaultSub)
    }

    /** Aether core binaries and their loopback listeners. */

    /**
     * Loopback SOCKS5 port the Aether core serves, and therefore the port Xray dials.
     *
     * The bundled core binds this port unconditionally: it exposes no documented option to move it,
     * so this is the single place a future core build with such an option would change. A profile
     * whose port differs from this one would dial a closed listener, which is why the value is not a
     * user setting.
     */
    fun getAetherListenPort(): Int = AppConfig.PORT_AETHER_SOCKS.toInt()

    /** Loopback SOCKS5 port the core adds when Tor rides inside the tunnel (`--tor`). */
    fun getAetherTorPort(): Int = AppConfig.PORT_AETHER_TOR.toInt()

    /**
     * Get the SOCKS port.
     * @return The SOCKS port.
     */
    fun getSocksPort(): Int {
        val port =
            if (IsDynamicSocksPort()) {
                runtimeSocksPort ?: refreshRuntimeSocksPort()
            } else {
                Utils.parseInt(MmkvManager.decodeSettingsString(AppConfig.PREF_SOCKS_PORT), AppConfig.PORT_SOCKS.toInt())
            }
        return port ?: AppConfig.PORT_SOCKS.toInt()
    }

    @Synchronized
    fun refreshRuntimeSocksPort(): Int? {
        if (IsDynamicSocksPort()) {
            runtimeSocksPort = generateRandomSocksPort()
            return runtimeSocksPort
        }
        return null
    }

    fun getSocksUsername(): String? {
        return MmkvManager.decodeSettingsString(AppConfig.PREF_SOCKS_USERNAME)?.trim()?.takeIf { it.isNotEmpty() }
    }

    fun getSocksPassword(): String? {
        return MmkvManager.decodeSettingsString(AppConfig.PREF_SOCKS_PASSWORD)?.trim()?.takeIf { it.isNotEmpty() }
    }

    /**
     * Get the HTTP port.
     * @return The HTTP port.
     */
    fun getHttpPort(): Int {
        // The core always exposes a dedicated HTTP inbound one port above the SOCKS/mixed listener so
        // that platform features using an HTTP proxy (VpnService.Builder.setHttpProxy, geo lookup,
        // subscription updates through the tunnel) have something to talk to.
        val socksPort = getSocksPort()
        return if (socksPort >= MAX_PORT) socksPort else socksPort + 1
    }

    private fun IsDynamicSocksPort(): Boolean {
        return MmkvManager.decodeSettingsBool(AppConfig.PREF_DYNAMIC_SOCKS_PORT, false)
    }

    private fun generateRandomSocksPort(): Int {
        return Random.nextInt(10000, 65535)
    }

    /**
     * Initialize assets.
     * @param context The application context.
     * @param assets The AssetManager.
     */
    fun initAssets(context: Context, assets: AssetManager) {
        val extFolder = Utils.userAssetPath(context)

        try {
            val geo = arrayOf(AppConfig.GEOSITE_DAT, AppConfig.GEOIP_DAT, AppConfig.GEOIP_ONLY_CN_PRIVATE_DAT)
            assets.list("")
                ?.filter { geo.contains(it) }
                ?.filter { !File(extFolder, it).exists() }
                ?.forEach {
                    val target = File(extFolder, it)
                    assets.open(it).use { input ->
                        FileOutputStream(target).use { output ->
                            input.copyTo(output)
                        }
                    }
                    LogUtil.i(AppConfig.TAG, "Copied from apk assets folder to ${target.absolutePath}")
                }
        } catch (e: Exception) {
            LogUtil.e(ANG_PACKAGE, "asset copy failed", e)
        }
    }

    /**
     * Domestic (split) DNS is intentionally NOT supported: on Iranian networks every query must leave
     * through the tunnel, and a domestic resolver is unreachable from inside it.
     *
     * @deprecated Kept for source compatibility only; no caller exists and none should be added.
     */
    @Deprecated("Split DNS is intentionally not supported: all DNS must go through the tunnel")
    fun getDomesticDnsServers(): List<String> {
        val domesticDns =
            MmkvManager.decodeSettingsString(AppConfig.PREF_DOMESTIC_DNS) ?: AppConfig.DNS_DIRECT
        val ret = domesticDns.split(",").filter { Utils.isPureIpAddress(it) || Utils.isCoreDNSAddress(it) }
        if (ret.isEmpty()) {
            return listOf(AppConfig.DNS_DIRECT)
        }
        return ret
    }

    /**
     * Get remote DNS servers from preference.
     * @return A list of remote DNS servers.
     */
    fun getRemoteDnsServers(): List<String> {
        val remoteDns =
            MmkvManager.decodeSettingsString(AppConfig.PREF_REMOTE_DNS) ?: AppConfig.DNS_PROXY
        // V2-DNS-005: AliDNS (223.5.5.5) is unreachable from Iran, so an entry that points at its host is dropped
        // by host before the syntax filter. When nothing usable is left the DNS_PROXY fallback below applies.
        val ret = DnsResolverValidation.withoutAliDns(remoteDns.split(","))
            .filter { Utils.isPureIpAddress(it) || Utils.isCoreDNSAddress(it) }
        if (ret.isEmpty()) {
            return listOf(AppConfig.DNS_PROXY)
        }
        return ret
    }

    /**
     * Get VPN DNS servers from preference.
     * @return A list of VPN DNS servers.
     */
    fun getVpnDnsServers(): List<String> {
        val vpnDns = MmkvManager.decodeSettingsString(AppConfig.PREF_VPN_DNS) ?: AppConfig.DNS_VPN
        return vpnDns.split(",").filter { Utils.isPureIpAddress(it) }
    }

    /**
     * True when the local proxy inbound (socks/http) is required by the current run mode or preference.
     *
     * Single predicate for both consumers: the config builder decides whether to emit the inbounds and
     * `CoreVpnService` decides whether to advertise the platform HTTP proxy (ME-09).
     */
    fun isLocalProxyInboundEnabled(): Boolean = InboundPolicy.isLocalProxyRequired(
        vpnMode = isVpnMode(),
        hevTunnel = isUsingHevTun(),
        rootMode = isRootMode(),
        rootLanSharing = MmkvManager.decodeSettingsBool(AppConfig.PREF_ROOT_LAN_SHARING),
        localProxyPref = MmkvManager.decodeSettingsBool(AppConfig.PREF_ENABLE_LOCAL_PROXY, true),
    )

    /** The HTTP inbound only exists when the local proxy is enabled and its port differs from SOCKS. */
    fun isHttpInboundEnabled(): Boolean =
        InboundPolicy.isHttpInboundEnabled(isLocalProxyInboundEnabled(), getHttpPort(), getSocksPort())

    /** Adaptive tuning preset (PERF P2); default is the conservative baseline + scheduled probes. */
    fun getTuningPreset(): String =
        MmkvManager.decodeSettingsString(AppConfig.PREF_TUNING_PRESET, TuningPolicy.PRESET_IRAN_AUTO)
            ?: TuningPolicy.PRESET_IRAN_AUTO

    /** The engine mode implied by the preset (internal: the mode type is a core implementation detail). */
    internal fun getTuningMode(): TuningPolicy.Mode = TuningPolicy.modeOf(getTuningPreset())

    /** False when the user pinned `conservative`/`manual`: nothing learned may be applied. */
    internal fun isAdaptiveTuningEnabled(): Boolean = TuningPolicy.isAdaptive(getTuningMode())

    /** ME-16: a subscription may be fetched outside the tunnel only with this explicit opt-in. */
    fun isDirectSubscriptionFetchAllowed(): Boolean =
        MmkvManager.decodeSettingsBool(AppConfig.PREF_ALLOW_DIRECT_SUBSCRIPTION, false)

    /**
     * Get delay test URL.
     * @param second Whether to use the second URL.
     * @return The delay test URL.
     */
    fun getDelayTestUrl(second: Boolean = false): String {
        return if (second) {
            AppConfig.DELAY_TEST_URL2
        } else {
            MmkvManager.decodeSettingsString(AppConfig.PREF_DELAY_TEST_URL)
                ?: AppConfig.DELAY_TEST_URL
        }
    }

    /**
     * Get real ping concurrency.
     * @return The number of concurrent real-ping tests (clamped to 1..64).
     */
    fun getRealPingConcurrency(): Int {
        val value = MmkvManager.decodeSettingsString(AppConfig.PREF_REAL_PING_CONCURRENCY)?.toIntOrNull() ?: 16
        return value.coerceIn(1, 128)
    }

    /**
     * Retrieves the currently selected VPN interface address configuration.
     */
    fun getCurrentVpnInterfaceAddressConfig(): VpnInterfaceAddressConfig {
        val rawIndex = MmkvManager.decodeSettingsString(AppConfig.PREF_VPN_INTERFACE_ADDRESS_CONFIG_INDEX, "0")
        val selectedIndex = rawIndex?.trim()?.toIntOrNull()
        if (selectedIndex == null) {
            LogUtil.w(
                AppConfig.TAG,
                "Invalid VPN interface address config index '$rawIndex', falling back to OPTION_1"
            )
        }
        val config = VpnInterfaceAddressConfig.getConfigByIndex(selectedIndex ?: 0)
        if (selectedIndex == null) {
            MmkvManager.encodeSettings(
                AppConfig.PREF_VPN_INTERFACE_ADDRESS_CONFIG_INDEX,
                VpnInterfaceAddressConfig.OPTION_1.ordinal.toString()
            )
        }
        return config
    }

    /**
     * Reads an integer setting with validation and a clamped range.
     *
     * Values are stored as raw strings and edited through free-text dialogs, so a malformed value must never
     * reach arithmetic/JSON generation: it is replaced by [default] and logged.
     *
     * @param key The settings key.
     * @param default The value used when the setting is missing, blank or not a number.
     * @param min Lower bound applied to a valid value.
     * @param max Upper bound applied to a valid value.
     * @param label Human readable name used in the warning log.
     * @return The validated integer.
     */
    fun getIntSetting(
        key: String,
        default: Int,
        min: Int = Int.MIN_VALUE,
        max: Int = Int.MAX_VALUE,
        label: String = key
    ): Int {
        val raw = MmkvManager.decodeSettingsString(key)
        if (raw.isNullOrBlank()) {
            return default
        }
        val parsed = raw.trim().toIntOrNull()
        if (parsed == null) {
            LogUtil.w(AppConfig.TAG, "$label '$raw' invalid, using default $default")
            return default
        }
        val clamped = parsed.coerceIn(min, max)
        if (clamped != parsed) {
            LogUtil.w(AppConfig.TAG, "$label '$raw' out of range ($min..$max), using $clamped")
        }
        return clamped
    }

    /**
     * Get the VPN MTU from settings, defaulting to AppConfig.VPN_MTU.
     */
    fun getVpnMtu(): Int {
        val raw = MmkvManager.decodeSettingsString(AppConfig.PREF_VPN_MTU)
        val mtu = SettingsValidation.parseMtu(raw, AppConfig.VPN_MTU)
        if (raw?.trim()?.toIntOrNull() != mtu) {
            LogUtil.w(
                AppConfig.TAG,
                "VPN MTU '$raw' is outside ${SettingsValidation.MIN_MTU}..${SettingsValidation.MAX_MTU}; using $mtu"
            )
        }
        return mtu
    }

    /**
     * Check if HEV TUN is being used.
     * @return True if HEV TUN is used, false otherwise.
     */
    fun isUsingHevTun(): Boolean {
        return MmkvManager.decodeSettingsBool(AppConfig.PREF_USE_HEV_TUNNEL, true)
    }

    /**
     * Check if VPN mode is enabled.
     * @return True if VPN mode is enabled, false otherwise.
     */
    fun isVpnMode(): Boolean {
        val mode = MmkvManager.decodeSettingsString(AppConfig.PREF_MODE)
        return mode == null || mode == VPN
    }

    /**
     * Check if a root (system-wide) run mode is selected.
     */
    fun isRootMode(): Boolean {
        return MmkvManager.decodeSettingsBool(AppConfig.PREF_ROOT_MODE_ENABLE, false)
    }

    /**
     * Check if process routing can be used.
     */
    fun canUseProcessRouting(): Boolean {
        // Android 10+
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) {
            return false
        }

        // Must xray tun
        if (isUsingHevTun()) {
            return false
        }

        // Must have route only enabled
        if (MmkvManager.decodeSettingsBool(AppConfig.PREF_ROUTE_ONLY_ENABLED, false) == false) {
            return false
        }

        return true
    }

    /**
     * Ensure default settings are present in MMKV.
     */
    private fun ensureDefaultSettings() {
        // Write defaults in the exact order requested by the user
        ensureDefaultValue(AppConfig.PREF_MODE, VPN)
        ensureDefaultValue(AppConfig.PREF_ROUTING_DOMAIN_STRATEGY, "IPIfNonMatch")
        ensureDefaultValue(AppConfig.PREF_VPN_DNS, AppConfig.DNS_VPN)
        ensureDefaultValue(AppConfig.PREF_VPN_MTU, AppConfig.VPN_MTU.toString())
        ensureDefaultValue(AppConfig.PREF_SOCKS_PORT, AppConfig.PORT_SOCKS)
        ensureDefaultValue(AppConfig.PREF_REMOTE_DNS, AppConfig.DNS_PROXY)
        ensureDefaultValue(AppConfig.PREF_DOMESTIC_DNS, AppConfig.DNS_DIRECT)
        ensureDefaultValue(AppConfig.PREF_DELAY_TEST_URL, AppConfig.DELAY_TEST_URL)
        ensureDefaultValue(AppConfig.PREF_IP_API_URL, AppConfig.IP_API_URL)
        ensureDefaultValue(AppConfig.PREF_HEV_TUNNEL_RW_TIMEOUT, AppConfig.HEVTUN_RW_TIMEOUT)
        ensureDefaultValue(AppConfig.PREF_MUX_CONCURRENCY, "4")
        // QUIC/UDP-443 is deliberately NOT seeded: an absent value means "auto" (block on a Cloudflare profile,
        // proxy elsewhere, see QuicRoutingPolicy). Seeding `proxy` wrote an explicit override on every fresh
        // install and disabled the CF block; an existing stored value is left untouched (the user can pick `auto`).
        ensureDefaultValue(AppConfig.PREF_TCP_KEEPALIVE_IDLE, KeepAlivePolicy.DEFAULT_IDLE_SECONDS.toString())
        ensureDefaultValue(AppConfig.PREF_TCP_KEEPALIVE_INTERVAL, KeepAlivePolicy.DEFAULT_INTERVAL_SECONDS.toString())
        ensureDefaultValue(AppConfig.PREF_CONN_IDLE, "300")
        ensureDefaultValue(AppConfig.PREF_FRAGMENT_PROFILE, "default")
        ensureDefaultValue(AppConfig.PREF_GRPC_IDLE_TIMEOUT, "60")
        ensureDefaultValue(AppConfig.PREF_GRPC_HEALTH_TIMEOUT, "20")
        ensureDefaultValue(AppConfig.PREF_MUX_XUDP_CONCURRENCY, "8")
        ensureDefaultValue(AppConfig.PREF_FRAGMENT_LENGTH, "50-100")
        ensureDefaultValue(AppConfig.PREF_FRAGMENT_INTERVAL, "10-20")
        ensureDefaultValue(AppConfig.PREF_FRAGMENT_MAXSPLIT, "10")
        ensureDefaultValue(AppConfig.PREF_OBSERVATORY_LEAST_PING_INTERVAL, AppConfig.OBSERVATORY_LEAST_PING_INTERVAL)
        ensureDefaultValue(AppConfig.PREF_OBSERVATORY_LEAST_LOAD_INTERVAL, AppConfig.OBSERVATORY_LEAST_LOAD_INTERVAL)
        ensureDefaultValue(AppConfig.PREF_OBSERVATORY_LEAST_LOAD_METHOD, AppConfig.OBSERVATORY_LEAST_LOAD_METHOD)
        ensureDefaultValue(AppConfig.PREF_OBSERVATORY_LEAST_LOAD_SAMPLING, AppConfig.OBSERVATORY_LEAST_LOAD_SAMPLING)
        ensureDefaultValue(AppConfig.PREF_OBSERVATORY_LEAST_LOAD_TIMEOUT, AppConfig.OBSERVATORY_LEAST_LOAD_TIMEOUT)
        // ME-002: seed the four keys whose UI/runtime default used to disagree. The seeded value is the
        // *current runtime* behaviour; an explicit user value (including "0"/false) is never overwritten.
        ensureDefaultValue(
            AppConfig.PREF_OUTBOUND_DOMAIN_RESOLVE_METHOD,
            SettingsDefaults.OUTBOUND_DOMAIN_RESOLVE_METHOD
        )
        ensureDefaultValue(AppConfig.PREF_VPN_BYPASS_LAN, SettingsDefaults.VPN_BYPASS_LAN)
        ensureDefaultValue(AppConfig.PREF_MUX_XUDP_QUIC, SettingsDefaults.MUX_XUDP_QUIC)
        ensureDefaultBool(AppConfig.PREF_SOCKS_ENABLE_UDP, SettingsDefaults.SOCKS_ENABLE_UDP)
    }

    private fun ensureDefaultValue(key: String, default: String) {
        if (SettingsDefaults.shouldSeedString(MmkvManager.decodeSettingsString(key))) {
            MmkvManager.encodeSettings(key, default)
        }
    }

    private fun ensureDefaultBool(key: String, default: Boolean) {
        // `decodeSettingsBoolOrNull` distinguishes "absent" from an explicit `false`.
        if (SettingsDefaults.shouldSeedBool(MmkvManager.decodeSettingsBoolOrNull(key))) {
            MmkvManager.encodeSettings(key, default)
        }
    }

    private fun migrateHysteria2PinSHA256() {
        // Check if migration has already been done
        val migrationKey = "hysteria2_pin_sha256_migrated"
        if (MmkvManager.decodeSettingsBool(migrationKey, false)) {
            return
        }

        val serverList = decodeAllServerList()

        for (guid in serverList) {
            val profile = decodeServerConfig(guid) ?: continue
            if (profile.configType != EConfigType.HYSTERIA2) {
                continue
            }
            if (profile.pinSHA256.isNullOrEmpty() || !profile.pinnedCA256.isNullOrEmpty()) {
                continue
            }
            profile.pinnedCA256 = profile.pinSHA256
            profile.pinSHA256 = null
            MmkvManager.encodeServerConfig(guid, profile)
        }

        MmkvManager.encodeSettings(migrationKey, true)
    }

    /**
     * Migrates server list from legacy KEY_ANG_CONFIGS to subscription-based storage.
     */
    private fun migrateServerListToSubscriptions() {
        // Check if migration has already been done
        val migrationKey = "server_list_to_subscriptions_migrated"
        if (MmkvManager.decodeSettingsBool(migrationKey, false)) {
            return
        }

        // Ensure default subscription exists before migration
        ensureDefaultSubscription()

        // Read existing server list from legacy KEY_ANG_CONFIGS
        val oldJson = MmkvManager.readLegacyServerList()
        if (oldJson.isNullOrBlank()) {
            // No data to migrate, mark as done
            MmkvManager.encodeSettings(migrationKey, true)
            return
        }

        val guids = JsonUtil.fromJsonSafe(oldJson, Array<String>::class.java) ?: run {
            MmkvManager.encodeSettings(migrationKey, true)
            return
        }

        val subscriptionServerMap = mutableMapOf<String, MutableList<String>>()

        // Group servers by subscription (use default subscription for empty subscriptionId)
        guids.forEach { guid ->
            val config = decodeServerConfig(guid) ?: return@forEach
            val subId = config.subscriptionId.ifEmpty { DEFAULT_SUBSCRIPTION_ID }

            subscriptionServerMap.getOrPut(subId) { mutableListOf() }.add(guid)
        }

        // Update each subscription's serverList (including default subscription)
        subscriptionServerMap.forEach { (subId, serverGuids) ->
            MmkvManager.encodeServerList(serverGuids, subId)
        }

        // Mark migration as complete
        MmkvManager.encodeSettings(migrationKey, true)
    }

    /**
     * Ensures the default subscription exists for ungrouped servers.
     */
    private fun ensureDefaultSubscription() {
        if (decodeSubscription(DEFAULT_SUBSCRIPTION_ID) == null) {
            val defaultSub = SubscriptionItem(
                remarks = "Default",
            )
            encodeSubscription(DEFAULT_SUBSCRIPTION_ID, defaultSub)

            // Move to the top
            val subsList = decodeSubsList()
            if (subsList.moveItem(subsList.lastIndex, 0)) {
                MmkvManager.encodeSubsList(subsList)
            }
        }
    }

}