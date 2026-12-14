package com.v2ray.ang.handler

import com.v2ray.ang.AppConfig
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Manages global flags for actions triggered by setting changes.
 * Uses AtomicBoolean for thread-safe consume operations.
 */
object SettingsChangeManager {

    private val restartService = AtomicBoolean(false)
    private val setupGroupTab = AtomicBoolean(false)

    /**
     * Keys that change the generated core configuration or the shape of the tunnel.
     *
     * Only these require a service restart: they are read by [com.v2ray.ang.core.CoreConfigManager],
     * [com.v2ray.ang.core.CoreServiceManager], [com.v2ray.ang.handler.SettingsManager] or
     * [com.v2ray.ang.service.TProxyService] while the core is running. Everything else (test URLs, update
     * flags, geo sources, appearance, log level of the notification, ...) must not interrupt an active tunnel.
     */
    private val runtimeKeys = setOf(
        AppConfig.PREF_MODE,
        AppConfig.PREF_ROOT_MODE_ENABLE,
        AppConfig.PREF_ROOT_LAN_SHARING,
        AppConfig.PREF_USE_HEV_TUNNEL,
        AppConfig.PREF_HEV_TUNNEL_LOGLEVEL,
        AppConfig.PREF_HEV_TUNNEL_RW_TIMEOUT,
        AppConfig.PREF_ENABLE_LOCAL_PROXY,
        AppConfig.PREF_PROXY_SHARING,
        AppConfig.PREF_SOCKS_PORT,
        AppConfig.PREF_DYNAMIC_SOCKS_PORT,
        AppConfig.PREF_SOCKS_USERNAME,
        AppConfig.PREF_SOCKS_PASSWORD,
        AppConfig.PREF_SOCKS_ENABLE_UDP,
        AppConfig.PREF_APPEND_HTTP_PROXY,
        AppConfig.PREF_PER_APP_PROXY,
        AppConfig.PREF_PER_APP_PROXY_SET,
        AppConfig.PREF_BYPASS_APPS,
        AppConfig.PREF_VPN_DNS,
        AppConfig.PREF_VPN_MTU,
        AppConfig.PREF_VPN_BYPASS_LAN,
        AppConfig.PREF_VPN_INTERFACE_ADDRESS_CONFIG_INDEX,
        AppConfig.PREF_IPV6_ENABLED,
        AppConfig.PREF_PREFER_IPV6,
        AppConfig.PREF_SNIFFING_ENABLED,
        AppConfig.PREF_ROUTE_ONLY_ENABLED,
        AppConfig.PREF_LOCAL_DNS_ENABLED,
        AppConfig.PREF_FAKE_DNS_ENABLED,
        AppConfig.PREF_LOCAL_DNS_PORT,
        AppConfig.PREF_REMOTE_DNS,
        AppConfig.PREF_DOMESTIC_DNS,
        AppConfig.PREF_DNS_HOSTS,
        AppConfig.PREF_ROUTING_DOMAIN_STRATEGY,
        AppConfig.PREF_ROUTING_RULESET,
        AppConfig.PREF_MUX_ENABLED,
        AppConfig.PREF_MUX_CONCURRENCY,
        AppConfig.PREF_MUX_XUDP_CONCURRENCY,
        AppConfig.PREF_MUX_XUDP_QUIC,
        // LO-005: PREF_FRAGMENT_* and PREF_TCP_FAST_OPEN were listed here although the builder never
        // emits a fragment/noise/TFO value (hard ban). Changing them must not interrupt a tunnel.
        AppConfig.PREF_SPEED_ENABLED,
        AppConfig.PREF_DELAY_TEST_URL,
        AppConfig.PREF_LOGLEVEL,
        AppConfig.PREF_OUTBOUND_DOMAIN_RESOLVE_METHOD,
        AppConfig.PREF_OBSERVATORY_LEAST_PING_INTERVAL,
        AppConfig.PREF_OBSERVATORY_LEAST_LOAD_INTERVAL,
        AppConfig.PREF_OBSERVATORY_LEAST_LOAD_METHOD,
        AppConfig.PREF_OBSERVATORY_LEAST_LOAD_SAMPLING,
        AppConfig.PREF_OBSERVATORY_LEAST_LOAD_TIMEOUT,
        AppConfig.PREF_QUIC_POLICY,
        AppConfig.PREF_TELEGRAM_ROUTING,
        AppConfig.PREF_TCP_KEEPALIVE_IDLE,
        AppConfig.PREF_TCP_KEEPALIVE_INTERVAL,
        AppConfig.PREF_CONN_IDLE,
        AppConfig.PREF_GRPC_IDLE_TIMEOUT,
        AppConfig.PREF_GRPC_HEALTH_TIMEOUT,
        AppConfig.PREF_LEGACY_CUSTOM_VLESS,
        AppConfig.PREF_TUNING_PRESET,
    )

    /**
     * Called when a setting value changes.
     *
     * Triggers a service restart only for keys that affect the running core, and always refreshes the UI tabs.
     */
    fun notifySettingChanged(key: String) {
        if (key in runtimeKeys) {
            makeRestartService()
        }
        makeSetupGroupTab()
    }

    /**
     * LO-005: pure, unit-testable predicate for "does this key require a tunnel restart?".
     *
     * The inactive fragment/noise/TFO keys are deliberately absent: they have no effect on the
     * generated config, so a change must only refresh the UI (no reconnect).
     */
    internal fun requiresRestart(key: String): Boolean = key in runtimeKeys

    fun makeRestartService() {
        restartService.set(true)
        // ME-14: survive a process death while the settings screen is open.
        persistFlag(KEY_PENDING_RESTART, true)
    }

    /**
     * Atomically consumes the restart flag.
     * @return true if a restart was requested, false otherwise.
     */
    fun consumeRestartService(): Boolean =
        restartService.compareAndSet(true, false) || consumePersistedFlag(KEY_PENDING_RESTART)

    fun makeSetupGroupTab() {
        setupGroupTab.set(true)
        persistFlag(KEY_PENDING_SETUP_TAB, true)
    }

    /**
     * Atomically consumes the setup-group-tab flag.
     * @return true if UI refresh was requested, false otherwise.
     */
    fun consumeSetupGroupTab(): Boolean =
        setupGroupTab.compareAndSet(true, false) || consumePersistedFlag(KEY_PENDING_SETUP_TAB)

    /**
     * Persists a pending flag (ME-14).
     *
     * The in-memory `AtomicBoolean` alone was lost when the UI process died while the user was in the settings
     * screen, so the runtime change was never applied. The key is bookkeeping and is not exported.
     */
    private fun persistFlag(key: String, value: Boolean) {
        runCatching { MmkvManager.encodeSettings(key, value) }
    }

    private fun consumePersistedFlag(key: String): Boolean {
        val pending = runCatching { MmkvManager.decodeSettingsBool(key) }.getOrDefault(false)
        if (!pending) return false
        persistFlag(key, false)
        return true
    }

    private const val KEY_PENDING_RESTART = "pending_restart_service"
    private const val KEY_PENDING_SETUP_TAB = "pending_setup_group_tab"
}
