package com.v2ray.ang.service

import android.content.Context
import android.os.ParcelFileDescriptor
import com.v2ray.ang.AppConfig
import com.v2ray.ang.contracts.Tun2SocksControl
import com.v2ray.ang.handler.MmkvManager
import com.v2ray.ang.handler.SettingsManager
import com.v2ray.ang.root.HevConfig
import com.v2ray.ang.util.LogUtil
import com.v2ray.ang.util.SecureFilePolicy
import java.io.File

/**
 * Manages the tun2socks process that handles VPN traffic
 */
class TProxyService(
    private val context: Context,
    private val vpnInterface: ParcelFileDescriptor,
    private val isRunningProvider: () -> Boolean,
    private val restartCallback: () -> Unit
) : Tun2SocksControl {
    companion object {
        /** ME-12: the hev config carries SOCKS credentials and must not outlive the tunnel. */
        private const val HEV_CONFIG_NAME = "hev-socks5-tunnel.yaml"
        @JvmStatic
        @Suppress("FunctionName")
        private external fun TProxyStartService(configPath: String, fd: Int): Boolean

        @JvmStatic
        @Suppress("FunctionName")
        private external fun TProxyStopService(): Boolean

        @JvmStatic
        @Suppress("FunctionName")
        private external fun TProxyIsRunning(): Boolean

        @JvmStatic
        @Suppress("FunctionName")
        private external fun TProxyGetStats(): LongArray?

        init {
            System.loadLibrary("hev-socks5-tunnel")
        }
    }

    /**
     * Starts the tun2socks process with the appropriate parameters.
     */
    override fun startTun2Socks() {
//        LogUtil.i(AppConfig.TAG, "Starting HevSocks5Tunnel via JNI")

        val configContent = try {
            buildConfig()
        } catch (e: Exception) {
            // ME-011: an invalid credential (newline/control character) is refused, not written.
            LogUtil.e(AppConfig.TAG, "HevSocks5Tunnel config rejected (${e.javaClass.simpleName}); tunnel not started")
            return
        }
        val configFile = File(context.filesDir, HEV_CONFIG_NAME).apply {
            writeText(configContent)
        }
        // Never print the generated YAML: it contains the SOCKS username/password.
        LogUtil.d(
            AppConfig.TAG,
            "HevSocks5Tunnel config prepared (mtu=${SettingsManager.getVpnMtu()}, " +
                    "socksPort=${SettingsManager.getSocksPort()}, authConfigured=${SettingsManager.getSocksUsername() != null})"
        )

        try {
//            LogUtil.i(AppConfig.TAG, "TProxyStartService...")
            SecureFilePolicy.restrictToOwner(configFile)
            TProxyStartService(configFile.absolutePath, vpnInterface.fd)
        } catch (e: Exception) {
            LogUtil.e(AppConfig.TAG, "HevSocks5Tunnel exception: ${e.message}")
        }
    }

    private fun buildConfig(): String {
        val socksPort = SettingsManager.getSocksPort()
        val socksUsername = SettingsManager.getSocksUsername()
        val socksPassword = SettingsManager.getSocksPassword()
        val vpnConfig = SettingsManager.getCurrentVpnInterfaceAddressConfig()
        return buildString {
            appendLine("tunnel:")
            appendLine("  mtu: ${SettingsManager.getVpnMtu()}")
            appendLine("  ipv4: ${vpnConfig.ipv4Client}")

            if (MmkvManager.decodeSettingsBool(AppConfig.PREF_IPV6_ENABLED)) {
                appendLine("  ipv6: '${vpnConfig.ipv6Client}'")
            }

            appendLine("socks5:")
            appendLine("  port: ${socksPort}")
            appendLine("  address: ${AppConfig.LOOPBACK}")
            appendLine("  udp: 'udp'")
            if (socksUsername != null && socksPassword != null) {
                // Shared encoder with RootProxyManager: validates first, then single-quote escapes.
                HevConfig.appendCredentialLines(this, socksUsername, socksPassword)
            }

            // Read-write timeout settings
            val timeoutSetting = MmkvManager.decodeSettingsString(AppConfig.PREF_HEV_TUNNEL_RW_TIMEOUT) ?: AppConfig.HEVTUN_RW_TIMEOUT
            val parts = timeoutSetting.split(",")
                .map { it.trim() }
                .filter { it.isNotEmpty() }
            val tcpTimeout = parts.getOrNull(0)?.toIntOrNull() ?: 300
            val udpTimeout = parts.getOrNull(1)?.toIntOrNull() ?: 60

            appendLine("misc:")
            appendLine("  tcp-read-write-timeout: ${tcpTimeout * 1000}")
            appendLine("  udp-read-write-timeout: ${udpTimeout * 1000}")
            appendLine("  log-level: ${MmkvManager.decodeSettingsString(AppConfig.PREF_HEV_TUNNEL_LOGLEVEL) ?: "warn"}")
        }
    }

    /**
     * Stops the tun2socks process
     */
    override fun stopTun2Socks() {
        try {
            LogUtil.i(AppConfig.TAG, "TProxyStopService...")
            TProxyStopService()
            SecureFilePolicy.deleteQuietly(File(context.filesDir, HEV_CONFIG_NAME))
        } catch (e: Exception) {
            LogUtil.e(AppConfig.TAG, "Failed to stop hev-socks5-tunnel", e)
        }
    }
}
