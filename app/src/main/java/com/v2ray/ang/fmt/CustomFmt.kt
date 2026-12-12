package com.v2ray.ang.fmt

import com.v2ray.ang.AppConfig
import com.v2ray.ang.dto.V2rayConfig
import com.v2ray.ang.dto.entities.ProfileItem
import com.v2ray.ang.enums.EConfigType
import com.v2ray.ang.util.JsonUtil
import com.v2ray.ang.util.LogUtil

object CustomFmt : FmtBase() {
    /**
     * Parses a JSON string into a ProfileItem object.
     *
     * @param str the JSON string to parse
     * @return the parsed ProfileItem object, or null if parsing fails
     */
    fun parse(str: String): ProfileItem {
        val config = ProfileItem.create(EConfigType.CUSTOM)

        val fullConfig = JsonUtil.fromJson(str, V2rayConfig::class.java)
        val outbound = fullConfig?.getProxyOutbound()

        config.remarks = fullConfig?.remarks ?: System.currentTimeMillis().toString()
        config.server = outbound?.getServerAddress()
        config.serverPort = outbound?.getServerPort()?.toString()

        // A config written for a WARP/MASQUE client carries a `masque` outbound the bundled core has
        // no protocol for. Nothing is rewritten here — the profile is stored as imported — but it is
        // worth saying at import time that this node runs on the Aether core rather than on Xray.
        val masqueCount = fullConfig?.outbounds.orEmpty()
            .count { it.protocol.equals(MASQUE_PROTOCOL, ignoreCase = true) }
        if (masqueCount > 0) {
            LogUtil.i(
                AppConfig.TAG,
                "Custom config '${config.remarks}' carries $masqueCount MASQUE outbound(s); " +
                        "it will run on the Aether core"
            )
        }

        return config
    }

    private const val MASQUE_PROTOCOL = "masque"
}