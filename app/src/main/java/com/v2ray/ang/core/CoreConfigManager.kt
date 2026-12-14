package com.v2ray.ang.core

import android.content.Context
import android.text.TextUtils
import com.google.gson.JsonArray
import com.google.gson.JsonObject
import com.v2ray.ang.AppConfig
import com.v2ray.ang.dto.ConfigResult
import com.v2ray.ang.dto.CoreConfigContext
import com.v2ray.ang.dto.V2rayConfig
import com.v2ray.ang.dto.entities.ProfileItem
import com.v2ray.ang.dto.entities.RulesetItem
import com.v2ray.ang.enums.BalancerStrategyType
import com.v2ray.ang.enums.CoreResolvedType
import com.v2ray.ang.enums.EConfigType
import com.v2ray.ang.extension.isNotNullEmpty
import com.v2ray.ang.handler.MmkvManager
import com.v2ray.ang.handler.SettingsManager
import com.v2ray.ang.helper.MessageHelper
import com.v2ray.ang.util.HttpUtil
import com.v2ray.ang.util.JsonUtil
import com.v2ray.ang.util.LogUtil
import com.v2ray.ang.util.PackageUidResolver
import com.v2ray.ang.util.Utils

object CoreConfigManager {
    @Volatile
    private var initConfigCache: String? = null

    @Volatile
    private var initConfigCacheWithTun: String? = null

    // ME-012: no mutable per-build fields here. Each build captures an immutable BuildTuning snapshot
    // (network key, MTU hint, learned values) and passes it to every consumer.

    private val IPV4_REGEX = Regex("""^(\d{1,3}\.){3}\d{1,3}$""")

    private const val CUSTOM_EDGE_USER_AGENT =
        "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36 Edg/131.0.0.0"

    private const val CUSTOM_TLS_CIPHER_SUITES =
        "TLS_ECDHE_ECDSA_WITH_AES_256_GCM_SHA384:" +
                "TLS_ECDHE_RSA_WITH_AES_256_GCM_SHA384:" +
                "TLS_ECDHE_ECDSA_WITH_AES_128_GCM_SHA256:" +
                "TLS_ECDHE_RSA_WITH_AES_128_GCM_SHA256:" +
                "TLS_ECDHE_ECDSA_WITH_CHACHA20_POLY1305_SHA256:" +
                "TLS_ECDHE_RSA_WITH_CHACHA20_POLY1305_SHA256:" +
                "TLS_ECDHE_ECDSA_WITH_AES_256_CBC_SHA:" +
                "TLS_ECDHE_RSA_WITH_AES_256_CBC_SHA:" +
                "TLS_ECDHE_ECDSA_WITH_AES_128_CBC_SHA256:" +
                "TLS_ECDHE_RSA_WITH_AES_128_CBC_SHA256"

    //region get config function

    /**
     * Build the runtime configuration for normal startup.
     */
    fun getV2rayConfig(context: Context, guid: String): ConfigResult {
        try {
            val serverConfig = MmkvManager.decodeServerConfig(guid)
            if (isCustomVlessTlsProfile(serverConfig)) {
                LogUtil.i(
                    AppConfig.TAG,
                    "Config path: legacy-custom-vless for '${serverConfig?.remarks}' " +
                            "(PREF_LEGACY_CUSTOM_VLESS=true)"
                )
                buildCustomVlessTlsConfig(serverConfig!!, isSpeedtest = false)?.let { customJson ->
                    return ConfigResult(
                        status = true,
                        guid = guid,
                        content = FinalMaskSanitizer.sanitizeConfigJson(customJson)
                    )
                }
            }

            val configContext = CoreConfigContextBuilder.build(context, guid)
                ?: return ConfigResult(
                    status = false,
                    guid = guid,
                    errorMessage = "Failed to build config context"
                )
            if (configContext.isCustom) {
                LogUtil.i(AppConfig.TAG, "Config path: custom-json for '${serverConfig?.remarks}'")
                return buildV2rayCustomConfig(configContext)
            }
            LogUtil.i(AppConfig.TAG, "Config path: unified for '${serverConfig?.remarks}'")
            return toConfigResult(configContext, buildUnifiedConfig(configContext))
        } catch (e: Exception) {
            LogUtil.e(AppConfig.TAG, "Failed to get V2ray config", e)
            return ConfigResult(
                status = false,
                guid = guid,
                errorMessage = "Failed to get V2ray config: ${e.message ?: e.javaClass.simpleName}"
            )
        }
    }

    /**
     * Build a lightweight configuration for latency testing.
     * The core flow is reused, then non-essential sections are removed.
     */
    fun getV2rayConfig4Speedtest(context: Context, guid: String): ConfigResult {
        try {
            val serverConfig = MmkvManager.decodeServerConfig(guid)
            if (isCustomVlessTlsProfile(serverConfig)) {
                LogUtil.i(
                    AppConfig.TAG,
                    "Config path: legacy-custom-vless (speedtest) for '${serverConfig?.remarks}'"
                )
                buildCustomVlessTlsConfig(serverConfig!!, isSpeedtest = true)?.let { customJson ->
                    return ConfigResult(
                        status = true,
                        guid = guid,
                        content = FinalMaskSanitizer.sanitizeConfigJson(customJson)
                    )
                }
            }

            val configContext = CoreConfigContextBuilder.build(context, guid)
                ?: return ConfigResult(
                    status = false,
                    guid = guid,
                    errorMessage = "Failed to build config context"
                )
            if (configContext.isCustom) {
                return buildV2rayCustomConfig(configContext)
            }
            val v2rayConfig = buildUnifiedConfig(configContext)
            postProcessForSpeedtest(v2rayConfig)

            return toConfigResult(configContext, v2rayConfig)
        } catch (e: Exception) {
            LogUtil.e(AppConfig.TAG, "Failed to get V2ray config for speedtest", e)
            return ConfigResult(
                status = false,
                guid = guid,
                errorMessage = "Failed to get V2ray config: ${e.message ?: e.javaClass.simpleName}"
            )
        }
    }

    /**
     * Check whether a profile matches the custom VLESS + TLS (ws, xhttp, httpupgrade) flow.
     */
    private fun isCustomVlessTlsProfile(serverConfig: ProfileItem?): Boolean {
        // One-release escape hatch: the unified builder handles this shape correctly and respects the
        // capability cache plus the user's routing/DNS settings, so the hand-written path is opt-in now.
        if (serverConfig == null) return false
        return LegacyVlessPolicy.shouldUseLegacy(
            configType = serverConfig.configType,
            security = serverConfig.security,
            network = serverConfig.network,
            legacyEnabled = MmkvManager.decodeSettingsBool(AppConfig.PREF_LEGACY_CUSTOM_VLESS, false),
        )
    }

    /**
     * Build a type-safe, JSON-escaped custom VLESS + TLS config for both normal startup and speedtest.
     */
    private fun buildCustomVlessTlsConfig(serverConfig: ProfileItem, isSpeedtest: Boolean): String? {
        val dynUuid = serverConfig.password?.trim().orEmpty()
        val dynAddress = serverConfig.server?.trim().orEmpty()
        if (dynUuid.isEmpty() || dynAddress.isEmpty()) {
            return null
        }

        val network = serverConfig.network?.trim()?.lowercase() ?: "ws"
        val dynPort = serverConfig.serverPort?.trim()?.toIntOrNull()?.takeIf { it in 1..65535 } ?: 443
        val dynHost = serverConfig.host?.trim()?.takeIf { it.isNotEmpty() }
            ?: serverConfig.sni?.trim()?.takeIf { it.isNotEmpty() }
            ?: dynAddress
        val dynSni = serverConfig.sni?.trim()?.takeIf { it.isNotEmpty() } ?: dynHost
        val dynPath = serverConfig.path?.takeIf { it.isNotEmpty() } ?: "/"
        val logLevel = MmkvManager.decodeSettingsString(AppConfig.PREF_LOGLEVEL) ?: "warning"

        val root = JsonObject()
        root.addProperty("remarks", serverConfig.remarks.ifEmpty { "کانفیگ اختصاصی شما" })
        root.add("log", JsonObject().apply {
            addProperty("loglevel", logLevel)
        })

        // Resolve outbound domain upfront to avoid DNS bootstrap deadlocks
        val preferIpv6 = MmkvManager.decodeSettingsBool(AppConfig.PREF_PREFER_IPV6) == true
        val shouldResolveOutbound = !isSpeedtest &&
                !isIpAddress(dynAddress) &&
                SettingsDefaults.outboundDomainResolveMethod(
                    MmkvManager.decodeSettingsString(AppConfig.PREF_OUTBOUND_DOMAIN_RESOLVE_METHOD)
                ) == "1"
        val resolvedServerIps = if (shouldResolveOutbound) {
            HttpUtil.resolveHostToIP(dynAddress, preferIpv6)?.takeIf { it.isNotEmpty() }
        } else {
            null
        }

        if (!isSpeedtest) {
            if (MmkvManager.decodeSettingsBool(AppConfig.PREF_SPEED_ENABLED) == true) {
                root.add("stats", JsonObject())
                root.add("policy", JsonObject().apply {
                    add("system", JsonObject().apply {
                        addProperty("statsOutboundUplink", true)
                        addProperty("statsOutboundDownlink", true)
                    })
                })
            }

            // DNS configuration (routed exclusively through proxy)
            val hostsObj = JsonObject().apply {
                add("cloudflare-dns.com", JsonArray().apply {
                    add("1.1.1.1")
                    add("1.0.0.1")
                })
                if (!resolvedServerIps.isNullOrEmpty()) {
                    if (resolvedServerIps.size == 1) {
                        addProperty(dynAddress, resolvedServerIps[0])
                    } else {
                        add(dynAddress, JsonArray().apply {
                            resolvedServerIps.forEach { add(it) }
                        })
                    }
                }
            }

            root.add("dns", JsonObject().apply {
                add("hosts", hostsObj)
                add("servers", JsonArray().apply {
                    add("https://1.1.1.1/dns-query")
                })
                // Same capability gate as the unified path: a core that rejected the enum once must not
                // be handed the field again (the opt-in legacy builder used to bypass it entirely).
                if (CoreConfigCapabilities.isDnsQueryStrategySupported() != false) {
                    addProperty("queryStrategy", if (preferIpv6) "UseIP" else "UseIPv4")
                }
                addProperty("tag", "dns-module")
            })

            root.add("inbounds", buildCustomInbounds())
        } else {
            root.add("inbounds", JsonArray())
        }

        val proxyOutbound = buildCustomProxyOutbound(
            dynAddress = dynAddress,
            dynPort = dynPort,
            dynUuid = dynUuid,
            network = network,
            dynSni = dynSni,
            dynHost = dynHost,
            dynPath = dynPath,
            serverConfig = serverConfig,
            hasResolvedHost = !resolvedServerIps.isNullOrEmpty(),
            preferIpv6 = preferIpv6
        )

        val outboundsArray = JsonArray().apply {
            add(proxyOutbound)
            if (!isSpeedtest) {
                add(JsonObject().apply {
                    addProperty("tag", "dns-out")
                    addProperty("protocol", "dns")
                })
                add(JsonObject().apply {
                    addProperty("tag", AppConfig.TAG_DIRECT)
                    addProperty("protocol", "freedom")
                    add("streamSettings", JsonObject().apply {
                        add("sockopt", JsonObject().apply {
                            addProperty("domainStrategy", "UseIP")
                        })
                    })
                })
                add(JsonObject().apply {
                    addProperty("tag", AppConfig.TAG_BLOCKED)
                    addProperty("protocol", "blackhole")
                })
            }
        }
        root.add("outbounds", outboundsArray)

        if (!isSpeedtest) {
            root.add("routing", buildCustomRouting())
        } else {
            root.add("routing", JsonObject().apply {
                add("rules", JsonArray())
            })
        }

        return JsonUtil.toJsonPretty(root)
    }

    private fun buildCustomInbounds(): JsonArray {
        val localPort = SettingsManager.getSocksPort()
        val httpPort = SettingsManager.getHttpPort()
        val vpnMtu = SettingsManager.getVpnMtu()
        val listenAddr = if (MmkvManager.decodeSettingsBool(AppConfig.PREF_PROXY_SHARING) == true) {
            "0.0.0.0"
        } else {
            AppConfig.LOOPBACK
        }
        val socksUsername = SettingsManager.getSocksUsername()
        val socksPassword = SettingsManager.getSocksPassword()
        val enableUdp = SettingsDefaults.socksEnableUdp(
            MmkvManager.decodeSettingsBoolOrNull(AppConfig.PREF_SOCKS_ENABLE_UDP)
        )

        val standardSniffing = {
            JsonObject().apply {
                addProperty("enabled", true)
                add("destOverride", JsonArray().apply {
                    add("http")
                    add("tls")
                    add("quic")
                })
                addProperty("routeOnly", false)
            }
        }

        val inbounds = JsonArray()

        inbounds.add(JsonObject().apply {
            addProperty("tag", "socks")
            addProperty("port", localPort)
            addProperty("listen", listenAddr)
            addProperty("protocol", "mixed")
            add("sniffing", standardSniffing())
            add("settings", JsonObject().apply {
                if (socksUsername != null && socksPassword != null) {
                    addProperty("auth", "password")
                    add("accounts", JsonArray().apply {
                        add(JsonObject().apply {
                            addProperty("user", socksUsername)
                            addProperty("pass", socksPassword)
                        })
                    })
                } else {
                    addProperty("auth", "noauth")
                }
                addProperty("udp", enableUdp)
                addProperty("allowTransparent", false)
            })
        })

        if (httpPort != localPort) {
            inbounds.add(JsonObject().apply {
                addProperty("tag", "http-local")
                addProperty("port", httpPort)
                addProperty("listen", AppConfig.LOOPBACK)
                addProperty("protocol", "http")
                add("sniffing", standardSniffing())
                add("settings", JsonObject().apply {
                    addProperty("allowTransparent", false)
                })
            })
        }

        if (needTun()) {
            inbounds.add(JsonObject().apply {
                addProperty("tag", "tun")
                addProperty("protocol", "tun")
                add("settings", JsonObject().apply {
                    addProperty("mtu", vpnMtu)
                })
                add("sniffing", standardSniffing())
            })
        }

        return inbounds
    }

    private fun buildCustomProxyOutbound(
        dynAddress: String,
        dynPort: Int,
        dynUuid: String,
        network: String,
        dynSni: String,
        dynHost: String,
        dynPath: String,
        serverConfig: ProfileItem,
        hasResolvedHost: Boolean,
        preferIpv6: Boolean
    ): JsonObject {
        val tlsSettings = JsonObject().apply {
            addProperty("serverName", dynSni)
            add("alpn", JsonArray().apply {
                if (network == "xhttp") {
                    add("h2")
                }
                add("http/1.1")
            })
            addProperty("enableSessionResumption", true)
            // Omitting uTLS fingerprint ensures Xray uses Go TLS so custom cipherSuites take effect reliably
            addProperty("cipherSuites", CUSTOM_TLS_CIPHER_SUITES)
        }

        val streamSettings = JsonObject().apply {
            addProperty("network", network)
            addProperty("security", "tls")
            add("tlsSettings", tlsSettings)

            when (network) {
                "ws" -> {
                    add("wsSettings", JsonObject().apply {
                        addProperty("path", dynPath)
                        add("headers", JsonObject().apply {
                            addProperty("Host", dynHost)
                            addProperty("User-Agent", CUSTOM_EDGE_USER_AGENT)
                        })
                    })
                }

                "httpupgrade" -> {
                    add("httpupgradeSettings", JsonObject().apply {
                        addProperty("path", dynPath)
                        addProperty("host", dynHost)
                    })
                }

                "xhttp" -> {
                    val xhttpMode = serverConfig.xhttpMode?.trim()?.takeIf { it.isNotEmpty() } ?: "auto"
                    val extraObj = serverConfig.xhttpExtra?.trim()
                        ?.takeIf { it.isNotEmpty() }
                        ?.let { JsonUtil.parseString(it) }
                        ?.takeIf { it.isJsonObject }
                        ?.asJsonObject

                    add("xhttpSettings", JsonObject().apply {
                        addProperty("path", dynPath)
                        addProperty("host", dynHost)
                        addProperty("mode", xhttpMode)
                        if (extraObj != null) {
                            add("extra", extraObj)
                        }
                    })
                }
            }

            if (hasResolvedHost) {
                add("sockopt", JsonObject().apply {
                    addProperty("domainStrategy", "UseIP")
                    add("happyEyeballs", JsonObject().apply {
                        addProperty("prioritizeIPv6", preferIpv6)
                        addProperty("interleave", 2)
                    })
                })
            }
        }

        return JsonObject().apply {
            addProperty("tag", AppConfig.TAG_PROXY)
            addProperty("protocol", "vless")
            add("settings", JsonObject().apply {
                add("vnext", JsonArray().apply {
                    add(JsonObject().apply {
                        addProperty("address", dynAddress)
                        addProperty("port", dynPort)
                        add("users", JsonArray().apply {
                            add(JsonObject().apply {
                                addProperty("id", dynUuid)
                                addProperty("email", "t@t.tt")
                                addProperty("encryption", "none")
                            })
                        })
                    })
                })
            })
            add("streamSettings", streamSettings)
        }
    }

    /**
     * Exact original routing rules with all DNS traffic routed through proxy.
     */
    private fun buildCustomRouting(): JsonObject {
        val rules = JsonArray().apply {
            add(JsonObject().apply {
                addProperty("type", "field")
                add("inboundTag", JsonArray().apply {
                    add("socks")
                    add("tun")
                    add("http-local")
                })
                addProperty("port", 53)
                addProperty("outboundTag", AppConfig.TAG_PROXY)
            })

            add(JsonObject().apply {
                addProperty("type", "field")
                add("inboundTag", JsonArray().apply {
                    add("dns-module")
                })
                addProperty("outboundTag", AppConfig.TAG_PROXY)
            })

            add(JsonObject().apply {
                addProperty("type", "field")
                add("ip", JsonArray().apply {
                    add("1.1.1.1")
                    add("1.0.0.1")
                })
                addProperty("outboundTag", AppConfig.TAG_PROXY)
            })

            if (MmkvManager.decodeSettingsBool(AppConfig.PREF_TELEGRAM_ROUTING, true)) {
                add(JsonObject().apply {
                    addProperty("type", "field")
                    addProperty("outboundTag", AppConfig.TAG_PROXY)
                    add("ip", JsonArray().apply { add("geoip:telegram") })
                })
                add(JsonObject().apply {
                    addProperty("type", "field")
                    addProperty("outboundTag", AppConfig.TAG_PROXY)
                    add("ip", JsonArray().apply {
                        AppConfig.TELEGRAM_CIDRS.forEach { cidr -> add(cidr) }
                    })
                })
            }

            add(JsonObject().apply {
                addProperty("type", "field")
                addProperty("outboundTag", AppConfig.TAG_DIRECT)
                add("protocol", JsonArray().apply {
                    add("bittorrent")
                })
            })

            add(JsonObject().apply {
                addProperty("type", "field")
                addProperty("outboundTag", AppConfig.TAG_BLOCKED)
                add("domain", JsonArray().apply {
                    add("geosite:category-ads-all")
                })
            })

            add(JsonObject().apply {
                addProperty("type", "field")
                addProperty("outboundTag", AppConfig.TAG_DIRECT)
                add("domain", JsonArray().apply {
                    add("geosite:ir")
                    add("domain:.ir")
                })
            })

            add(JsonObject().apply {
                addProperty("type", "field")
                addProperty("outboundTag", AppConfig.TAG_DIRECT)
                add("ip", JsonArray().apply {
                    add("geoip:ir")
                })
            })

            add(JsonObject().apply {
                addProperty("type", "field")
                addProperty("outboundTag", AppConfig.TAG_DIRECT)
                add("ip", JsonArray().apply {
                    add("geoip:private")
                })
            })

            add(JsonObject().apply {
                addProperty("type", "field")
                addProperty("outboundTag", AppConfig.TAG_DIRECT)
                add("domain", JsonArray().apply {
                    add("geosite:private")
                })
            })

            add(JsonObject().apply {
                addProperty("type", "field")
                addProperty("network", "tcp,udp")
                addProperty("outboundTag", AppConfig.TAG_PROXY)
            })
        }

        return JsonObject().apply {
            addProperty("domainStrategy", "IPIfNonMatch")
            add("rules", rules)
        }
    }

    private fun isIpAddress(host: String): Boolean {
        return IPV4_REGEX.matches(host) || host.contains(":")
    }

    /**
     * Build configuration for custom profiles.
     */
    private fun buildV2rayCustomConfig(configContext: CoreConfigContext): ConfigResult {
        val context = configContext.context
        val raw = MmkvManager.decodeServerRaw(configContext.guid)
            ?: return ConfigResult(
                status = false,
                guid = configContext.guid,
                errorMessage = "Failed to build config context, config is empty"
            )
        val result = ConfigResult(true, configContext.guid, raw)

        val json = JsonUtil.parseString(raw)?.takeIf { it.isJsonObject }?.asJsonObject ?: return result

        // Inject or clean up traffic statistics configuration without wiping unrelated policy levels
        if (MmkvManager.decodeSettingsBool(AppConfig.PREF_SPEED_ENABLED) == true) {
            if (!json.has("stats")) {
                json.add("stats", JsonObject())
            }
            val policyObj = json.get("policy")?.takeIf { it.isJsonObject }?.asJsonObject
                ?: JsonObject().also { json.add("policy", it) }
            val systemObj = policyObj.get("system")?.takeIf { it.isJsonObject }?.asJsonObject
                ?: JsonObject().also { policyObj.add("system", it) }
            systemObj.addProperty("statsOutboundUplink", true)
            systemObj.addProperty("statsOutboundDownlink", true)
        } else {
            json.remove("stats")
            json.get("policy")?.takeIf { it.isJsonObject }?.asJsonObject?.let { policyObj ->
                policyObj.get("system")?.takeIf { it.isJsonObject }?.asJsonObject?.let { systemObj ->
                    systemObj.remove("statsOutboundUplink")
                    systemObj.remove("statsOutboundDownlink")
                    if (systemObj.size() == 0) {
                        policyObj.remove("system")
                    }
                }
                if (policyObj.size() == 0) {
                    json.remove("policy")
                }
            }
        }

        // A Custom config that carries a MASQUE outbound cannot be loaded by this core at all: the
        // protocol does not exist here, so the file fails in infra/config/serial and nothing connects.
        // The tunnel is handed to the Aether core instead, and the outbound is replaced — under its
        // own tag, so `sockopt.dialerProxy` still names it — by the loopback SOCKS one that reaches
        // it. A Custom config without MASQUE returns null here and is left byte-identical.
        val aetherConversion = AetherMasqueJson.convert(json, SettingsManager.getAetherListenPort())

        if (!needTun()) {
            return finalizeCustomConfig(json)?.let { ConfigResult(true, configContext.guid, it) } ?: result
        }

        // Check whether package names need to be replaced with UIDs
        if (SettingsManager.canUseProcessRouting()) {
            val rulesJson = json.get("routing")?.takeIf { it.isJsonObject }?.asJsonObject
                ?.get("rules")?.takeIf { it.isJsonArray }?.asJsonArray
                ?: JsonArray()

            for (elem in rulesJson) {
                val rule = elem.takeIf { it.isJsonObject }?.asJsonObject ?: continue
                val process = rule.get("process")?.takeIf { it.isJsonArray }?.asJsonArray ?: continue
                val packages = process.mapNotNull {
                    it.takeIf { it.isJsonPrimitive && it.asJsonPrimitive.isString }?.asString
                }.takeIf { it.isNotEmpty() } ?: continue
                val uids = PackageUidResolver.packageNamesToUids(context, packages).takeIf { it.isNotEmpty() } ?: continue

                rule.add("process", JsonArray().apply { uids.forEach { add(it) } })
            }
        }

        // Check if tun inbound exists
        val inboundsJson = json.get("inbounds")?.takeIf { it.isJsonArray }?.asJsonArray
            ?: JsonArray().also { json.add("inbounds", it) }
        val tunNotExists = inboundsJson.none { elem ->
            elem.isJsonObject && elem.asJsonObject.get("protocol")
                ?.takeIf { it.isJsonPrimitive && it.asJsonPrimitive.isString }
                ?.asString == "tun"
        }

        if (tunNotExists) {
            val templateConfig = initV2rayConfig(configContext)
            templateConfig.inbounds.firstOrNull { it.tag == "tun" }?.let { inboundTun ->
                inboundTun.settings?.mtu = SettingsManager.getVpnMtu()
                inboundsJson.add(JsonUtil.parseString(JsonUtil.toJson(inboundTun)))
            }
        }

        // Runs last so that the tun inbound added above counts as a live tag: a rule may legitimately
        // target it, and only rules whose every inbound is absent are dead.
        if (aetherConversion != null) {
            AetherMasqueJson.dropUnreachableInboundRules(json)
        }

        return finalizeCustomConfig(json)?.let { ConfigResult(true, configContext.guid, it) } ?: result
    }

    /**
     * ME-008: the single final boundary for **every** Custom JSON result.
     *
     * Both `needTun() == true` and `false` pass through here, so the fragment/noise ban is applied to the
     * executable config on both paths. Only the banned mask elements are removed; allowed masks and any
     * unknown fields remain untouched (the sanitizer returns the input verbatim when nothing matched).
     */
    internal fun finalizeCustomConfig(json: JsonObject): String? =
        JsonUtil.toJsonPretty(json)?.let { FinalMaskSanitizer.sanitizeConfigJson(it) }

    /**
     * Build one unified configuration for every non-custom profile type.
     */
    private fun buildUnifiedConfig(configContext: CoreConfigContext): V2rayConfig {
        require(configContext.resolvedOutbounds.isNotEmpty()) { "resolvedOutbounds must not be empty for a non-CUSTOM context" }
        // ME-012: one immutable snapshot for this build only; overlapping builds cannot interfere.
        val tuning = BuildTuning.capture(
            networkKey = NetworkEnvironment.currentKey(configContext.context),
            mtuHint = NetworkEnvironment.linkMtuHint(configContext.context),
        )
        val primaryResolvedOutbound = configContext.resolvedOutbounds.first()

        val v2rayConfig = initV2rayConfig(configContext)
        v2rayConfig.log.loglevel = MmkvManager.decodeSettingsString(AppConfig.PREF_LOGLEVEL) ?: "warning"
        v2rayConfig.remarks = primaryResolvedOutbound.profile.remarks

        configureInbounds(v2rayConfig, tuning)
        applyConnIdle(v2rayConfig, tuning)

        if (v2rayConfig.outbounds.isNotEmpty()) {
            v2rayConfig.outbounds.removeAt(0)
        }
        val existingTags = v2rayConfig.outbounds.mapTo(mutableSetOf()) { it.tag }
        val policyGroupBalancerTags = mutableMapOf<String, String>()
        val balancerStrategies = mutableListOf<BalancerStrategy>()

        configContext.resolvedOutbounds.forEachIndexed { index, spec ->
            buildOutbounds(
                resolvedOutbound = spec,
                prepend = index == 0,
                existingTags = existingTags,
                v2rayConfig = v2rayConfig,
                policyGroupBalancerTags = policyGroupBalancerTags,
                balancerStrategies = balancerStrategies,
                tuning = tuning,
            )
        }

        configureRouting(configContext, v2rayConfig, policyGroupBalancerTags)
        configureFakeDns(v2rayConfig, tuning)
        // HI-05: decide the resolver bootstrap once and use it for both the DNS block and the hijack gate.
        val dnsPlan = buildDnsBootstrapPlan()
        configureDns(configContext, v2rayConfig, policyGroupBalancerTags, dnsPlan)
        configureLocalDns(configContext, v2rayConfig, allowHijack = dnsPlan.unresolvedHosts.isEmpty())
        publishHijackSkipNoticeIfNeeded(configContext, dnsPlan)
        configureRootModeDns(v2rayConfig)

        if (primaryResolvedOutbound.resolvedType == CoreResolvedType.POLICYGROUP) {
            if (v2rayConfig.routing.domainStrategy == "IPIfNonMatch") {
                v2rayConfig.routing.rules.add(
                    V2rayConfig.RoutingBean.RulesBean(
                        ip = arrayListOf("0.0.0.0/0", "::/0"),
                        balancerTag = AppConfig.TAG_BALANCER,
                    )
                )
            } else {
                v2rayConfig.routing.rules.add(
                    V2rayConfig.RoutingBean.RulesBean(
                        network = "tcp,udp",
                        balancerTag = AppConfig.TAG_BALANCER,
                    )
                )
            }
        }

        applyObservability(v2rayConfig, balancerStrategies)
        applySpeedDisabled(v2rayConfig)
        resolveOutboundDomainsToHosts(v2rayConfig, tuning)
        ensureServerHostPinned(v2rayConfig, tuning)

        return v2rayConfig
    }

    /**
     * Convert one analyzed outbound entry into concrete outbounds and register
     * them to the runtime configuration.
     */
    private fun buildOutbounds(
        resolvedOutbound: CoreConfigContext.ResolvedOutbound,
        prepend: Boolean,
        existingTags: MutableSet<String>,
        v2rayConfig: V2rayConfig,
        policyGroupBalancerTags: MutableMap<String, String>,
        balancerStrategies: MutableList<BalancerStrategy>,
        tuning: BuildTuning,
    ) {
        if (resolvedOutbound.tag in existingTags) {
            LogUtil.w(AppConfig.TAG, "Resolved outbound tag '${resolvedOutbound.tag}' already exists, skipping duplicated entry")
            return
        }

        when (resolvedOutbound.resolvedType) {
            CoreResolvedType.NORMAL -> handleNormalResolvedOutbound(
                resolvedOutbound = resolvedOutbound,
                prepend = prepend,
                existingTags = existingTags,
                v2rayConfig = v2rayConfig,
                tuning = tuning,
            )

            CoreResolvedType.PROXYCHAIN -> handleProxyChainResolvedOutbound(
                resolvedOutbound = resolvedOutbound,
                prepend = prepend,
                existingTags = existingTags,
                v2rayConfig = v2rayConfig,
                tuning = tuning,
            )

            CoreResolvedType.POLICYGROUP -> handlePolicyGroupResolvedOutbound(
                resolvedOutbound = resolvedOutbound,
                prepend = prepend,
                existingTags = existingTags,
                v2rayConfig = v2rayConfig,
                policyGroupBalancerTags = policyGroupBalancerTags,
                balancerStrategies = balancerStrategies,
                tuning = tuning,
            )
        }
    }

    /**
     * Build and insert a single-node outbound entry.
     */
    private fun handleNormalResolvedOutbound(
        resolvedOutbound: CoreConfigContext.ResolvedOutbound,
        prepend: Boolean,
        existingTags: MutableSet<String>,
        v2rayConfig: V2rayConfig,
        tuning: BuildTuning,
    ) {
        val profile = resolvedOutbound.resolvedProfiles.firstOrNull() ?: run {
            LogUtil.w(AppConfig.TAG, "NORMAL resolved outbound '${resolvedOutbound.tag}' has empty resolvedProfiles, skipping")
            return
        }
        val outbound = convertProfile2Outbound(profile, tuning) ?: run {
            LogUtil.w(AppConfig.TAG, "Could not convert NORMAL resolved outbound '${resolvedOutbound.tag}' profile to outbound, skipping")
            return
        }
        outbound.tag = resolvedOutbound.tag
        if (prepend) {
            v2rayConfig.outbounds.add(0, outbound)
        } else {
            v2rayConfig.outbounds.add(outbound)
        }
        existingTags.add(resolvedOutbound.tag)
    }

    /**
     * Build and insert a multi-hop chain entry.
     */
    private fun handleProxyChainResolvedOutbound(
        resolvedOutbound: CoreConfigContext.ResolvedOutbound,
        prepend: Boolean,
        existingTags: MutableSet<String>,
        v2rayConfig: V2rayConfig,
        tuning: BuildTuning,
    ) {
        val chainOutbounds = resolvedOutbound.resolvedProfiles
            .mapNotNull { convertProfile2Outbound(it, tuning) }
            .toMutableList()
        if (chainOutbounds.isEmpty()) {
            LogUtil.w(AppConfig.TAG, "PROXYCHAIN resolved outbound '${resolvedOutbound.tag}' has no valid profiles, skipping")
            return
        }
        if (chainOutbounds.size == 1) {
            val outbound = chainOutbounds.first()
            outbound.tag = resolvedOutbound.tag
            if (prepend) {
                v2rayConfig.outbounds.add(0, outbound)
            } else {
                v2rayConfig.outbounds.add(outbound)
            }
            existingTags.add(resolvedOutbound.tag)
            return
        }

        val chainTags = chainOutbounds.mapIndexed { index, _ ->
            if (index == 0) {
                resolvedOutbound.tag
            } else {
                "${AppConfig.TAG_PROXY}-${resolvedOutbound.tag}-$index"
            }
        }
        if (chainTags.any { it in existingTags }) {
            LogUtil.w(
                AppConfig.TAG,
                "PROXYCHAIN resolved outbound '${resolvedOutbound.tag}' has colliding hop tags, skipping"
            )
            return
        }

        chainOutbounds.forEachIndexed { index, outbound ->
            outbound.tag = chainTags[index]
        }
        for (i in 0 until chainOutbounds.size - 1) {
            chainOutbounds[i].ensureSockopt().dialerProxy = chainOutbounds[i + 1].tag
        }

        if (prepend) {
            v2rayConfig.outbounds.addAll(0, chainOutbounds)
        } else {
            v2rayConfig.outbounds.addAll(chainOutbounds)
        }
        chainOutbounds.forEach { existingTags.add(it.tag) }
    }

    /**
     * Build and insert a policy-group entry and its balancer metadata.
     */
    private fun handlePolicyGroupResolvedOutbound(
        resolvedOutbound: CoreConfigContext.ResolvedOutbound,
        prepend: Boolean,
        existingTags: MutableSet<String>,
        v2rayConfig: V2rayConfig,
        policyGroupBalancerTags: MutableMap<String, String>,
        balancerStrategies: MutableList<BalancerStrategy>,
        tuning: BuildTuning,
    ) {
        val memberPairs = resolvedOutbound.resolvedProfiles.mapNotNull { profile ->
            convertProfile2Outbound(profile, tuning)?.let { ob -> ob to profile }
        }
        if (memberPairs.isEmpty()) {
            LogUtil.w(AppConfig.TAG, "POLICYGROUP resolved outbound '${resolvedOutbound.tag}' has no valid member outbounds, skipping")
            return
        }

        val memberTagPrefix = "${AppConfig.TAG_PROXY}-${resolvedOutbound.tag}-"
        val membersToAdd = mutableListOf<V2rayConfig.OutboundBean>()
        memberPairs.forEachIndexed { index, (outbound, profile) ->
            val memberTag = "$memberTagPrefix${index + 1}-${profile.remarks.trim()}"
            if (memberTag in existingTags) {
                return@forEachIndexed
            }
            outbound.tag = memberTag
            membersToAdd.add(outbound)
            existingTags.add(memberTag)
        }

        if (membersToAdd.isEmpty()) {
            LogUtil.w(
                AppConfig.TAG,
                "POLICYGROUP resolved outbound '${resolvedOutbound.tag}' produced no unique member tags, skipping"
            )
            return
        }

        if (prepend) {
            v2rayConfig.outbounds.addAll(0, membersToAdd)
        } else {
            v2rayConfig.outbounds.addAll(membersToAdd)
        }

        val balancerTag = if (resolvedOutbound.tag == AppConfig.TAG_PROXY) {
            AppConfig.TAG_BALANCER
        } else {
            "${AppConfig.TAG_BALANCER_PRE}-${resolvedOutbound.tag}"
        }
        val strategyType = BalancerStrategyType.from(resolvedOutbound.profile.policyGroupType)
        val fallbackTag = if (strategyType.supportsObservatory && resolvedOutbound.profile.policyGroupTestOutbounds != false) {
            resolvedOutbound.profile.policyGroupFallbackTag
                ?.takeIf { it.isNotEmpty() && it != AppConfig.TAG_PROXY }
                ?: membersToAdd.first().tag
        } else null
        val strategy = buildBalancerStrategy(
            strategyType = strategyType,
            selector = listOf(memberTagPrefix),
            balancerTag = balancerTag,
            fallbackTag = fallbackTag,
        )
        val existingBalancers = v2rayConfig.routing.balancers?.toMutableList() ?: mutableListOf()
        if (existingBalancers.none { it.tag == balancerTag }) {
            existingBalancers.add(strategy.balancer)
            v2rayConfig.routing.balancers = existingBalancers
        }
        balancerStrategies.add(strategy)
        policyGroupBalancerTags[resolvedOutbound.tag] = balancerTag
    }

    /**
     * Trim runtime sections that are not needed for latency testing.
     */
    private fun postProcessForSpeedtest(v2rayConfig: V2rayConfig) {
        v2rayConfig.log.loglevel = MmkvManager.decodeSettingsString(AppConfig.PREF_LOGLEVEL) ?: "warning"
        v2rayConfig.inbounds.clear()
        v2rayConfig.routing.rules.clear()
        v2rayConfig.dns = null
        v2rayConfig.fakedns = null
        v2rayConfig.stats = null
        v2rayConfig.policy = null
        v2rayConfig.outbounds.forEach { key -> key.mux = null }
    }

    /**
     * Serialize a runtime configuration into a standard result object.
     */
    private fun toConfigResult(configContext: CoreConfigContext, v2rayConfig: V2rayConfig): ConfigResult {
        return ConfigResult(
            status = true,
            guid = configContext.guid,
            content = FinalMaskSanitizer.sanitizeConfigJson(JsonUtil.toJsonPretty(v2rayConfig))
        )
    }

    /**
     * Load the base template from cache or assets and parse it.
     */
    private fun initV2rayConfig(configContext: CoreConfigContext): V2rayConfig {
        val context = configContext.context
        val assets: String
        if (needTun()) {
            assets = initConfigCacheWithTun ?: Utils.readTextFromAssets(context, "v2ray_config_with_tun.json")
            if (TextUtils.isEmpty(assets)) {
                error("Missing asset: v2ray_config_with_tun.json")
            }
            initConfigCacheWithTun = assets
        } else {
            assets = initConfigCache ?: Utils.readTextFromAssets(context, "v2ray_config.json")
            if (TextUtils.isEmpty(assets)) {
                error("Missing asset: v2ray_config.json")
            }
            initConfigCache = assets
        }
        return JsonUtil.fromJson(assets, V2rayConfig::class.java)
            ?: error("Failed to parse config template")
    }

    //endregion

    //region some sub function

    private fun needTun(): Boolean {
        return SettingsManager.isVpnMode() && !SettingsManager.isUsingHevTun()
    }

    /**
     * Configure inbound listeners and related runtime options.
     */
    private fun configureInbounds(v2rayConfig: V2rayConfig, tuning: BuildTuning) {
        val inbound1 = v2rayConfig.inbounds.firstOrNull() ?: return

        val vpn = SettingsManager.isVpnMode()
        val useHev = SettingsManager.isUsingHevTun()
        val forcedByHev = vpn && useHev
        val forcedBySocksRoot = SettingsManager.isRootMode()
                || MmkvManager.decodeSettingsBool(AppConfig.PREF_ROOT_LAN_SHARING)

        val enableLocalProxy = SettingsManager.isLocalProxyInboundEnabled()

        val socksPort = SettingsManager.getSocksPort()
        val socksUsername = SettingsManager.getSocksUsername()
        val socksPassword = SettingsManager.getSocksPassword()
        if (inbound1.settings == null) {
            inbound1.settings = V2rayConfig.InboundBean.InSettingsBean()
        }

        val socksPlan = InboundPolicy.socks(
            proxySharing = MmkvManager.decodeSettingsBool(AppConfig.PREF_PROXY_SHARING) == true,
            username = socksUsername,
            password = socksPassword,
        )
        inbound1.listen = socksPlan.listen
        inbound1.port = socksPort
        inbound1.settings?.udp = SettingsDefaults.socksEnableUdp(
            MmkvManager.decodeSettingsBoolOrNull(AppConfig.PREF_SOCKS_ENABLE_UDP)
        )
        if (socksPlan.auth == "password") {
            inbound1.settings?.auth = "password"
            inbound1.settings?.accounts = listOf(
                V2rayConfig.InboundBean.InSettingsBean.SocksAccountBean(
                    user = socksUsername.orEmpty(),
                    pass = socksPassword.orEmpty()
                )
            )
        } else {
            inbound1.settings?.auth = "noauth"
            inbound1.settings?.accounts = null
        }
        val fakedns = isFakeDnsActive(tuning)
        val sniffAllTlsAndHttp =
            MmkvManager.decodeSettingsBool(AppConfig.PREF_SNIFFING_ENABLED, true) != false
        inbound1.sniffing?.enabled = fakedns || sniffAllTlsAndHttp
        inbound1.sniffing?.routeOnly =
            MmkvManager.decodeSettingsBool(AppConfig.PREF_ROUTE_ONLY_ENABLED, false)
        if (!sniffAllTlsAndHttp) {
            inbound1.sniffing?.destOverride?.clear()
        }
        if (fakedns) {
            inbound1.sniffing?.destOverride?.add("fakedns")
        }

        // The template ships a single SOCKS/mixed listener. When an HTTP proxy is needed (platform
        // HTTP proxy, geo lookup, subscription updates through the tunnel) a dedicated HTTP inbound
        // must exist on its own port, independently of the bundled core flavour.
        val httpPort = SettingsManager.getHttpPort()
        val templateHasHttp = v2rayConfig.inbounds.any { it.protocol == EConfigType.HTTP.name.lowercase() }
        if (!templateHasHttp && httpPort != inbound1.port) {
            val inbound2 = JsonUtil.fromJson(JsonUtil.toJson(inbound1), V2rayConfig.InboundBean::class.java)
                ?: error("Failed to clone inbound template")
            inbound2.tag = EConfigType.HTTP.name.lowercase()
            inbound2.port = httpPort
            inbound2.protocol = EConfigType.HTTP.name.lowercase()
            // Never inherit the SOCKS `0.0.0.0` (or its credentials): the HTTP listener serves the platform
            // proxy only and must stay on loopback (HI-08).
            inbound2.listen = InboundPolicy.httpListen()
            inbound2.settings?.auth = null
            inbound2.settings?.udp = null
            v2rayConfig.inbounds.add(inbound2)
        } else if (httpPort == inbound1.port &&
            MmkvManager.decodeSettingsBool(AppConfig.PREF_APPEND_HTTP_PROXY)
        ) {
            LogUtil.w(
                AppConfig.TAG,
                "HTTP proxy is enabled but the HTTP port equals the SOCKS port ($httpPort)"
            )
        }

        if (!enableLocalProxy) {
            v2rayConfig.inbounds.removeIf { it.protocol == "socks" || it.protocol == "http" }
        }

        if (needTun()) {
            val inboundTun = v2rayConfig.inbounds.firstOrNull { e -> e.tag == "tun" }
            inboundTun?.settings?.mtu = tuning.mtu(SettingsManager.getVpnMtu())
            inboundTun?.sniffing = inbound1.sniffing
        }
    }

    /**
     * Enable fake DNS when local DNS and fake DNS are both enabled.
     */
    private fun configureFakeDns(v2rayConfig: V2rayConfig, tuning: BuildTuning) {
        if (isFakeDnsActive(tuning)) {
            v2rayConfig.fakedns = listOf(V2rayConfig.FakednsBean(ipPool = AppConfig.FAKEDNS_POOL))
        }
    }

    /**
     * Fake DNS only works when the DNS module itself is enabled; sniffing and the DNS module must agree,
     * otherwise `destOverride` advertises a `fakedns` sniffer with no pool behind it.
     */
    private fun isFakeDnsActive(tuning: BuildTuning): Boolean {
        val local = MmkvManager.decodeSettingsBool(AppConfig.PREF_LOCAL_DNS_ENABLED) == true
        val user = MmkvManager.decodeSettingsBool(AppConfig.PREF_FAKE_DNS_ENABLED) == true
        val tuned = tuning.adaptive &&
                tuning.value(TuningPolicy.Param.FAKE_DNS) == "true"
        return FakeDnsPolicy.isActive(local, user, tuned)
    }
    /**
     * Configure local DNS inbounds, outbounds, and routing rules.
     */
    private fun configureLocalDns(
        configContext: CoreConfigContext,
        v2rayConfig: V2rayConfig,
        allowHijack: Boolean,
    ) {
        if (MmkvManager.decodeSettingsBool(AppConfig.PREF_LOCAL_DNS_ENABLED) != true) {
            return
        }

        // HI-05: with an unpinned resolver host the hijack would loop (resolver -> DNS module -> resolver);
        // port 53 then stays on the proxy path added by configureDns.
        if (!allowHijack) {
            LogUtil.w(AppConfig.TAG, "Local DNS hijack disabled: the resolver hostname is not pinned")
            return
        }

        if (MmkvManager.decodeSettingsBool(AppConfig.PREF_FAKE_DNS_ENABLED) == true) {
            val geositeCn = arrayListOf(AppConfig.GEOSITE_CN)
            val routingDomains = configContext.routingDomainRules
                .asSequence()
                .filter { it.outboundTag != AppConfig.TAG_BLOCKED }
                .flatMap { it.domain.asSequence() }
                .distinct()
                .toList()
            val finalDomain = geositeCn + routingDomains
            v2rayConfig.dns?.servers?.add(
                0,
                V2rayConfig.DnsBean.ServersBean(
                    address = "fakedns",
                    domains = finalDomain
                )
            )
        }

        if (SettingsManager.isVpnMode()) {
            if (SettingsManager.isUsingHevTun()) {
                v2rayConfig.routing.rules.add(
                    0, V2rayConfig.RoutingBean.RulesBean(
                        inboundTag = arrayListOf("socks"),
                        outboundTag = "dns-out",
                        port = "53",
                    )
                )
            } else {
                v2rayConfig.routing.rules.add(
                    0, V2rayConfig.RoutingBean.RulesBean(
                        inboundTag = arrayListOf("tun"),
                        outboundTag = "dns-out",
                        port = "53",
                    )
                )
            }
        }

        if (v2rayConfig.outbounds.none { e -> e.protocol == "dns" && e.tag == "dns-out" }) {
            v2rayConfig.outbounds.add(
                V2rayConfig.OutboundBean(
                    protocol = "dns",
                    tag = "dns-out",
                    settings = null,
                    streamSettings = null,
                    mux = null
                )
            )
        }
    }

    /**
     * Hijack port-53 in root mode to the core's DNS module.
     */
    /**
     * ME-18: when a resolver host cannot be pinned the local DNS hijack is skipped. The user must see that
     * (the DNS path is different), not just a log line, so the reason is persisted and broadcast for the banner.
     */
    private fun publishHijackSkipNoticeIfNeeded(
        configContext: CoreConfigContext,
        dnsPlan: DnsBootstrapPolicy.Plan,
    ) {
        if (MmkvManager.decodeSettingsBool(AppConfig.PREF_LOCAL_DNS_ENABLED) != true) return
        if (dnsPlan.unresolvedHosts.isEmpty()) {
            // The resolver is pinnable again; do not leave a stale banner behind.
            if (HijackSkipNotifier.current() != null) HijackSkipNotifier.clear()
            return
        }
        val message = HijackSkipNotifier.messageFor(dnsPlan.unresolvedHosts)
        HijackSkipNotifier.publish(message)
        MessageHelper.sendMsg2UI(configContext.context, AppConfig.MSG_DNS_HIJACK_SKIPPED, message)
        LogUtil.w(AppConfig.TAG, message)
    }

    private fun configureRootModeDns(v2rayConfig: V2rayConfig) {
        if (!SettingsManager.isRootMode()) return

        if (v2rayConfig.routing.rules.none { it.outboundTag == "dns-out" && it.port == "53" }) {
            v2rayConfig.routing.rules.add(
                0,
                V2rayConfig.RoutingBean.RulesBean(
                    inboundTag = arrayListOf("socks"),
                    outboundTag = "dns-out",
                    port = "53",
                )
            )
        }
        if (v2rayConfig.outbounds.none { it.protocol == "dns" && it.tag == "dns-out" }) {
            v2rayConfig.outbounds.add(
                V2rayConfig.OutboundBean(
                    protocol = "dns",
                    tag = "dns-out",
                    settings = null,
                    streamSettings = null,
                    mux = null
                )
            )
        }
    }

    /**
     * Applies the user's connection-idle timeout to the template policy level.
     *
     * This is housekeeping, not the fix for connections dying on mobile networks: keep-alive
     * (`sockopt.tcpKeepAliveIdle`, see CoreOutboundBuilder) is what actually holds a NAT mapping open.
     */
    private fun applyConnIdle(v2rayConfig: V2rayConfig, tuning: BuildTuning) {
        val policy = v2rayConfig.policy ?: return
        val level = policy.levels["8"] ?: policy.levels.values.firstOrNull() ?: return
        val tunedConnIdle = if (tuning.adaptive) {
            tuning.int(TuningPolicy.Param.CONN_IDLE)
        } else null
        level.connIdle = (tunedConnIdle
            ?: MmkvManager.decodeSettingsInt(AppConfig.PREF_CONN_IDLE, 300)).coerceIn(30, 3600)
        if (tuning.adaptive) {
            tuning.int(TuningPolicy.Param.HANDSHAKE_TIMEOUT)?.let {
                level.handshake = it.coerceIn(4, 60)
            }
        }
    }

    /**
     * Remove speed-test runtime sections when the feature is disabled.
     */
    private fun applySpeedDisabled(v2rayConfig: V2rayConfig) {
        if (MmkvManager.decodeSettingsBool(AppConfig.PREF_SPEED_ENABLED) != true) {
            v2rayConfig.stats = null
            v2rayConfig.policy = null
        }
    }

    /**
     * Configure DNS servers, hosts, and route ALL DNS traffic exclusively through proxy.
     */
    private fun configureDns(
        configContext: CoreConfigContext,
        v2rayConfig: V2rayConfig,
        policyGroupBalancerTags: Map<String, String>,
        dnsPlan: DnsBootstrapPolicy.Plan,
    ) {
        val remoteDns = dnsPlan.servers
        if (remoteDns.isNotEmpty() && remoteDns.all { Utils.isPureIpAddress(it) && isPrivateAddress(it) }) {
            LogUtil.w(
                AppConfig.TAG,
                "Remote DNS $remoteDns is a private/LAN address: inside the tunnel it is unreachable and can " +
                        "leak to the local network. Use a public resolver (e.g. https://1.1.1.1/dns-query)."
            )
        }
        val servers = ArrayList<Any>(remoteDns)

        val hosts = buildDnsHostsFromRoutingRules(configContext)
        // HI-05: pin the resolver hostnames the app-side lookup validated, *before* the dns-out hijack turns on.
        // An unpinned hostname would be resolved by the very module that is starting (a loop).
        dnsPlan.pins.forEach { (host, ips) ->
            hosts[host] = if (ips.size == 1) ips[0] else ips
        }
        if (dnsPlan.unresolvedHosts.isNotEmpty()) {
            LogUtil.w(
                AppConfig.TAG,
                "DNS resolver host(s) ${dnsPlan.unresolvedHosts} could not be validated; " +
                        "the local DNS hijack stays off and port 53 is sent through the proxy instead"
            )
        }

        v2rayConfig.dns = V2rayConfig.DnsBean(
            servers = servers,
            hosts = hosts,
            tag = AppConfig.TAG_DNS,
            // Iranian mobile networks often have unroutable IPv6, so never hand out AAAA while the TUN has no
            // IPv6 address. The exact enum spelling is not proven for this core build, so it is emitted only
            // while the capability cache allows it; CoreServiceManager drops it after a rejected start.
            queryStrategy = dnsQueryStrategy(configContext),
            enableParallelQuery = if (servers.size > 1) true else null
        )

        // W3 / Aether policy: while an Aether outbound is active, DNS must never be hijacked into it — its listener is
        // a SOCKS proxy, so a query that enters it is silently dropped. Point the DNS module at the direct path.
        // (Temporary limitation until a DNS-over-Aether design exists; recorded in the report.)
        val aetherActive = AetherRoutingPolicy.isAetherActive(
            configContext.resolvedOutbounds.map { it.profile.configType }
        )
        val dnsTargetTag = AetherRoutingPolicy.dnsOutboundTag(
            aetherActive,
            AppConfig.TAG_PROXY,
            AppConfig.TAG_DIRECT
        )
        val dnsProxyBalancerTag = if (aetherActive) null else policyGroupBalancerTags[AppConfig.TAG_PROXY]
        if (aetherActive) {
            LogUtil.i(AppConfig.TAG, "Aether is active: DNS goes direct and never into the Aether listener")
        }

        // Force all internal DNS module traffic through proxy (highest priority)
        if (dnsProxyBalancerTag != null) {
            v2rayConfig.routing.rules.add(
                0,
                V2rayConfig.RoutingBean.RulesBean(
                    balancerTag = dnsProxyBalancerTag,
                    inboundTag = arrayListOf(AppConfig.TAG_DNS),
                    domain = null
                )
            )
        } else {
            v2rayConfig.routing.rules.add(
                0,
                V2rayConfig.RoutingBean.RulesBean(
                    outboundTag = dnsTargetTag,
                    inboundTag = arrayListOf(AppConfig.TAG_DNS),
                    domain = null
                )
            )
        }

        // When local DNS hijacking (dns-out) is disabled, force all port-53 DNS traffic straight through proxy
        val usesDnsOut = MmkvManager.decodeSettingsBool(AppConfig.PREF_LOCAL_DNS_ENABLED) == true ||
                SettingsManager.isRootMode()
        if (!usesDnsOut) {
            if (dnsProxyBalancerTag != null) {
                v2rayConfig.routing.rules.add(
                    0,
                    V2rayConfig.RoutingBean.RulesBean(
                        port = "53",
                        balancerTag = dnsProxyBalancerTag,
                        domain = null
                    )
                )
            } else {
                v2rayConfig.routing.rules.add(
                    0,
                    V2rayConfig.RoutingBean.RulesBean(
                        port = "53",
                        outboundTag = dnsTargetTag,
                        domain = null
                    )
                )
            }
        }
    }

    /**
     * The value for `dns.queryStrategy`, or null when the core is known not to accept it.
     *
     * `UseIPv4` is emitted not only when the user disabled IPv6 but also when the *current* link reports no IPv6
     * default route: an AAAA answer cannot be used there and only makes applications wait for their fallback. The
     * user's IPv6 setting is not rewritten, and an unknown link state keeps the old value.
     */
    private fun dnsQueryStrategy(configContext: CoreConfigContext): String? {
        if (CoreConfigCapabilities.isDnsQueryStrategySupported() == false) {
            return null
        }
        val ipv6Enabled = MmkvManager.decodeSettingsBool(AppConfig.PREF_IPV6_ENABLED)
        val linkHasIpv6 = NetworkEnvironment.hasIpv6DefaultRoute(configContext.context)
        val strategy = DnsQueryStrategyPolicy.of(ipv6Enabled, linkHasIpv6)
        if (ipv6Enabled && linkHasIpv6 == false) {
            LogUtil.i(
                AppConfig.TAG,
                "IPv6 is enabled but this link has no IPv6 default route; dns.queryStrategy=UseIPv4 for this build"
            )
        }
        return strategy
    }

    private fun buildDnsHostsFromRoutingRules(configContext: CoreConfigContext): MutableMap<String, Any> {
        val hosts = mutableMapOf<String, Any>()

        val blockDomains = configContext.routingDomainRules
            .asSequence()
            .filter { it.outboundTag == AppConfig.TAG_BLOCKED }
            .flatMap { it.domain.asSequence() }
            .toList()
        if (blockDomains.isNotEmpty()) {
            hosts.putAll(blockDomains.map { it to AppConfig.LOOPBACK })
        }

        hosts[AppConfig.GOOGLEAPIS_CN_DOMAIN] = AppConfig.GOOGLEAPIS_COM_DOMAIN
        hosts[AppConfig.DNS_ALIDNS_DOMAIN] = AppConfig.DNS_ALIDNS_ADDRESSES
        hosts[AppConfig.DNS_CISCO_SSE_DOMAIN] = AppConfig.DNS_CISCO_SSE_ADDRESSES
        hosts[AppConfig.DNS_CISCO_UMBRELLA_DOMAIN] = AppConfig.DNS_CISCO_UMBRELLA_ADDRESSES
        hosts[AppConfig.DNS_CLOUDFLARE_ONE_DOMAIN] = AppConfig.DNS_CLOUDFLARE_ONE_ADDRESSES
        hosts[AppConfig.DNS_CLOUDFLARE_ONEDOT_DNS_DOMAIN] = AppConfig.DNS_CLOUDFLARE_ONEDOT_DNS_ADDRESSES
        hosts[AppConfig.DNS_CLOUDFLARE_DNS_COM_DOMAIN] = AppConfig.DNS_CLOUDFLARE_DNS_COM_ADDRESSES
        hosts[AppConfig.DNS_CLOUDFLARE_DNS_DOMAIN] = AppConfig.DNS_CLOUDFLARE_DNS_ADDRESSES
        hosts[AppConfig.DNS_CLOUDFLARE_WARP_DOMAIN] = AppConfig.DNS_CLOUDFLARE_WARP_ADDRESSES
        hosts[AppConfig.DNS_DNSPOD_DOH_DOMAIN] = AppConfig.DNS_DNSPOD_DOH_ADDRESSES
        hosts[AppConfig.DNS_DNSPOD_DOT_DOMAIN] = AppConfig.DNS_DNSPOD_DOT_ADDRESSES
        hosts[AppConfig.DNS_GOOGLE_DOMAIN] = AppConfig.DNS_GOOGLE_ADDRESSES
        hosts[AppConfig.DNS_QUAD9_DOMAIN] = AppConfig.DNS_QUAD9_ADDRESSES
        hosts[AppConfig.DNS_SB_DOMAIN] = AppConfig.DNS_SB_ADDRESSES
        hosts[AppConfig.DNS_YANDEX_DOMAIN] = AppConfig.DNS_YANDEX_ADDRESSES

        val userHosts = MmkvManager.decodeSettingsString(AppConfig.PREF_DNS_HOSTS)
        if (userHosts.isNotNullEmpty()) {
            val parsed = DnsHostsPolicy.parse(userHosts)
            if (parsed.invalid.isNotEmpty()) {
                LogUtil.w(
                    AppConfig.TAG,
                    "Ignoring malformed DNS host entries: ${parsed.invalid.joinToString(", ")}"
                )
            }
            hosts.putAll(parsed.entries)
        }

        return hosts
    }

    //endregion

    //region outbound related functions

    /**
     * Resolves the configured resolver hostnames once so the DNS block can pin them (HI-05).
     *
     * The entry list comes from one place only: [SettingsManager.getRemoteDnsServers], which already falls back
     * to [AppConfig.DNS_PROXY] when the user's value is empty or unusable. A second literal fallback here (the
     * previous `ifEmpty { listOf("https://1.1.1.1/dns-query") }`) was a hardcoded resolver that silently differed
     * from the one the DNS module used, so it is gone. The lookup budget keeps a blocked DoH/DoT host from
     * stretching the start path.
     */
    private fun buildDnsBootstrapPlan(): DnsBootstrapPolicy.Plan {
        val resolvers = SettingsManager.getRemoteDnsServers()
        val preferIpv6 = MmkvManager.decodeSettingsBool(AppConfig.PREF_PREFER_IPV6) == true
        return DnsBootstrapPolicy.plan(
            entries = resolvers,
            now = System::currentTimeMillis,
            budgetMs = DnsBootstrapPolicy.DEFAULT_LOOKUP_BUDGET_MS,
            perLookupMs = HttpUtil.DNS_TIMEOUT_MS,
        ) { host, timeoutMs ->
            HttpUtil.resolveHostToIP(host, preferIpv6, timeoutMs)
        }
    }

    /**
     * HI-04: the only addresses that may be pinned for [domain].
     *
     * A poisoned answer is dropped; the last validated set is reused while fresh (24 h), and when nothing
     * usable exists the domain is left unpinned so the core resolves it through the configured DNS.
     */
    private fun validatedPins(domain: String, preferIpv6: Boolean, networkKey: String): List<String>? {
        // Phase 3: capture the handover generation *before* the lookup. An answer that arrives after a handover
        // belongs to the previous network and must not be persisted as a fresh pin (the current build may still use
        // it, but it will be revalidated on the next one).
        val generationAtStart = DnsPinStore.currentGeneration()
        val raw = HttpUtil.resolveHostToIP(domain, preferIpv6)
        val validated = if (isLocalDomain(domain)) {
            raw.orEmpty()
        } else {
            DnsBootstrapPolicy.validPins(raw)
        }

        if (validated.isNotEmpty()) {
            val stored = runCatching {
                DnsPinStore.saveIfFresh(
                    networkKey = networkKey,
                    host = domain,
                    ips = validated,
                    now = System.currentTimeMillis(),
                    lookupGeneration = generationAtStart,
                )
            }.getOrElse { false }
            if (!stored) {
                LogUtil.w(
                    AppConfig.TAG,
                    "Address for '$domain' arrived after a network change; not cached (it will be revalidated)"
                )
            }
            return validated
        }

        val cached = DnsPinStore.load(networkKey, domain, System.currentTimeMillis())
            ?: DnsPinCache.decode(
                MmkvManager.decodeSettingsString(DnsPinStore.pinKey(networkKey, domain)),
                System.currentTimeMillis(),
            )
        if (cached != null) {
            LogUtil.w(
                AppConfig.TAG,
                "Using the last validated address for '$domain' (the fresh answer was unusable)"
            )
        }
        return cached
    }

    private fun isLocalDomain(domain: String): Boolean {
        val value = domain.lowercase()
        return value == "localhost" || value.endsWith(".local") || value.endsWith(".lan")
    }

    /**
     * Resolve outbound domains to IPs and write resolved hosts to DNS map.
     */
    private fun resolveOutboundDomainsToHosts(v2rayConfig: V2rayConfig, tuning: BuildTuning) {
        if (SettingsDefaults.outboundDomainResolveMethod(
                MmkvManager.decodeSettingsString(AppConfig.PREF_OUTBOUND_DOMAIN_RESOLVE_METHOD)
            ) != "1"
        ) {
            return
        }

        val proxyOutboundList = v2rayConfig.getAllProxyOutbound()
        val dns = v2rayConfig.dns ?: return
        val newHosts = dns.hosts?.toMutableMap() ?: mutableMapOf()
        val preferIpv6 = MmkvManager.decodeSettingsBool(AppConfig.PREF_PREFER_IPV6) == true

        for (item in proxyOutboundList) {
            val domain = item.getServerAddress()
            if (domain.isNullOrEmpty() || isIpAddress(domain)) {
                continue
            }

            if (newHosts.containsKey(domain)) {
                item.ensureSockopt().domainStrategy = "UseIP"
                item.ensureSockopt().happyEyeballs = V2rayConfig.OutboundBean.StreamSettingsBean.HappyEyeballsBean(
                    prioritizeIPv6 = preferIpv6,
                    interleave = 2
                )
                continue
            }

            // HI-04: only a validated (non-bogon) answer may be pinned; a poisoned one must not be.
            val resolvedIps = validatedPins(domain, preferIpv6, tuning.networkKey)
            if (resolvedIps.isNullOrEmpty()) {
                LogUtil.d(AppConfig.TAG, "No validated address for '$domain'; leaving the domain as-is")
                continue
            }

            item.ensureSockopt().domainStrategy = "UseIP"
            item.ensureSockopt().happyEyeballs = V2rayConfig.OutboundBean.StreamSettingsBean.HappyEyeballsBean(
                prioritizeIPv6 = preferIpv6,
                interleave = 2
            )
            newHosts[domain] = if (resolvedIps.size == 1) {
                resolvedIps[0]
            } else {
                resolvedIps
            }
        }

        dns.hosts = newHosts
    }

    /**
     * Bootstrap for "DNS from the tunnel, tunnel from DNS".
     *
     * When the server address is a domain, resolving it can only happen through a resolver reachable *before*
     * the tunnel exists. Resolve it once with the system resolver (bounded + cached by HttpUtil) and pin the
     * answer in `dns.hosts`, so the core never depends on the tunnel to find the server that builds it.
     */
    private fun ensureServerHostPinned(v2rayConfig: V2rayConfig, tuning: BuildTuning) {
        val dns = v2rayConfig.dns ?: return
        val hosts = dns.hosts?.toMutableMap() ?: mutableMapOf()
        val preferIpv6 = MmkvManager.decodeSettingsBool(AppConfig.PREF_PREFER_IPV6)

        v2rayConfig.getAllProxyOutbound().forEach { outbound ->
            val address = outbound.getServerAddress()
            if (address.isNullOrEmpty() || isIpAddress(address) || hosts.containsKey(address)) {
                return@forEach
            }
            val resolved = validatedPins(address, preferIpv6, tuning.networkKey) ?: return@forEach
            if (resolved.isEmpty()) return@forEach
            hosts[address] = if (resolved.size == 1) resolved[0] else resolved
            outbound.ensureSockopt().domainStrategy = "UseIP"
        }
        dns.hosts = hosts
    }

    /**
     * Convert one profile object into one outbound object.
     */
    private fun convertProfile2Outbound(profileItem: ProfileItem, tuning: BuildTuning): V2rayConfig.OutboundBean? {
        return CoreOutboundBuilder.convert(profileItem, tuning)
    }

    //endregion

    //region routing related functions

    /**
     * Merge probe settings from all balancer strategies into the runtime config.
     */
    private fun applyObservability(v2rayConfig: V2rayConfig, strategies: List<BalancerStrategy>) {
        val allObsSelectors = strategies
            .mapNotNull { it.observatory?.subjectSelector }
            .flatten()
            .distinct()
        val obsTemplate = strategies.firstNotNullOfOrNull { it.observatory }
        if (obsTemplate != null && allObsSelectors.isNotEmpty()) {
            v2rayConfig.observatory = V2rayConfig.ObservatoryObject(
                subjectSelector = allObsSelectors,
                probeUrl = obsTemplate.probeUrl,
                probeInterval = obsTemplate.probeInterval,
                enableConcurrency = obsTemplate.enableConcurrency
            )
        }

        val allBurstSelectors = strategies
            .mapNotNull { it.burstObservatory?.subjectSelector }
            .flatten()
            .distinct()
        val burstTemplate = strategies.firstNotNullOfOrNull { it.burstObservatory }
        if (burstTemplate != null && allBurstSelectors.isNotEmpty()) {
            v2rayConfig.burstObservatory = V2rayConfig.BurstObservatoryObject(
                subjectSelector = allBurstSelectors,
                pingConfig = burstTemplate.pingConfig
            )
        }
    }

    /**
     * Configure routing domain strategy and append enabled user rules.
     *
     * Phase-3 order (see `RoutingPreRules`): UDP guards → Telegram/Instagram pre-rules → user rulesets → IPv6 drop.
     * The DNS dispatch rules are inserted at index 0 afterwards (`configureDns`, `configureLocalDns`,
     * `configureRootModeDns`), so they stay ahead of every rule below and cannot be captured by a `network: udp`
     * guard.
     */
    private fun configureRouting(
        configContext: CoreConfigContext,
        v2rayConfig: V2rayConfig,
        policyGroupBalancerTags: Map<String, String>
    ) {
        v2rayConfig.routing.domainStrategy =
            MmkvManager.decodeSettingsString(AppConfig.PREF_ROUTING_DOMAIN_STRATEGY)
                ?: "AsIs"

        appendUdpGuards(configContext, v2rayConfig)
        appendTelegramPreRules(v2rayConfig)

        val rulesetItems = MmkvManager.decodeRoutingRulesets()
        rulesetItems?.forEach { key ->
            appendRoutingUserRule(configContext, key, v2rayConfig, policyGroupBalancerTags)
        }

        appendIpv6Tail(v2rayConfig)
    }

    /**
     * Rules that must win over every user ruleset.
     *
     * Order is intentional:
     * 1. Telegram (MTProto carries no SNI, so only an IP rule can match it) -> proxy, before any
     *    direct/private/catch-all rule. `geoip:telegram` exists in the bundled geoip.dat; the explicit CIDRs
     *    keep working when the asset is replaced by a build without that category.
     * 2. The QUIC (UDP/443) policy is **not** appended here: it is emitted before this call (see
     *    [appendUdpGuards]) because a destination-only rule must not shadow it.
     */
    private fun appendTelegramPreRules(v2rayConfig: V2rayConfig) {
        // C2: Telegram (IP) + Instagram/Meta (domain) both go to the selected proxy, never Aether/direct.
        val telegramEnabled = MmkvManager.decodeSettingsBool(AppConfig.PREF_TELEGRAM_ROUTING, true)
        v2rayConfig.routing.rules.addAll(RoutingPreRules.preRules(telegramEnabled))
    }

    /**
     * The UDP guards, emitted before every destination rule (phase-3 decision 2a/2c).
     *
     * The previous build appended the QUIC/UDP-443 rule **after** the pre-rules and the user rulesets, so an
     * Instagram/Telegram/X destination rule (or any user `proxy` row) matched first and the CF block never applied
     * to exactly the traffic it was written for. A destination-only proxy row is not an explicit QUIC exception: the
     * only aware product choice that can override the CF default is the stored `pref_quic_policy`
     * ([QuicRoutingPolicy]). The explicit `proxy` value emits no rule at all (the destination rules keep deciding),
     * which is the documented priority.
     */
    private fun appendUdpGuards(configContext: CoreConfigContext, v2rayConfig: V2rayConfig) {
        // W3 / Aether policy: the Aether listener is a TCP SOCKS proxy, so no UDP may enter it — not even the
        // Telegram/Instagram pre-rules' UDP. This guard therefore precedes them.
        val aetherActive = AetherRoutingPolicy.isAetherActive(
            configContext.resolvedOutbounds.map { it.profile.configType }
        )
        if (AetherRoutingPolicy.guards(aetherActive).blockAllUdp) {
            v2rayConfig.routing.rules.addAll(
                RoutingPreRules.headRules(true, QuicRoutingPolicy.Action.PROXY)
            )
            LogUtil.i(AppConfig.TAG, "Aether is active: all UDP is blocked (the Aether listener carries TCP only)")
            return
        }

        val cloudflareProfile = configContext.resolvedOutbounds.any { resolved ->
            TransportInvariantPolicy.isCloudflareProfile(
                resolved.profile.network,
                resolved.profile.security
            )
        }
        val userPolicy = MmkvManager.decodeSettingsString(AppConfig.PREF_QUIC_POLICY)
        val action = QuicRoutingPolicy.actionFor(userPolicy, cloudflareProfile)
        if (QuicRoutingPolicy.isExplicitOverride(userPolicy, cloudflareProfile)) {
            LogUtil.w(AppConfig.TAG, "QUIC/UDP-443: the user override '$userPolicy' wins over the CF default (block)")
        }
        v2rayConfig.routing.rules.addAll(RoutingPreRules.headRules(false, action))

        if (action == QuicRoutingPolicy.Action.BLOCK) {
            logVisionUdp443Conflict(configContext)
            if (cloudflareProfile) {
                LogUtil.i(
                    AppConfig.TAG,
                    "QUIC/UDP-443: blocked before the destination rules for the CF profile; " +
                            "Instagram/Telegram/X fall back to TCP/TLS"
                )
            }
        }
    }

    /**
     * Two override levels can disagree: the global QUIC policy and a VLESS profile's `allowUdp443` (the
     * `xtls-rprx-vision-udp443` flow variant). The routing block wins, because it runs before the outbound is chosen;
     * the flow variant then has nothing to carry. Saying so once is required — the alternative is a profile switch
     * that looks enabled and silently does nothing.
     */
    private fun logVisionUdp443Conflict(configContext: CoreConfigContext) {
        val conflicting = configContext.resolvedOutbounds
            .map { it.profile }
            .filter { it.allowUdp443 && it.network.equals("tcp", ignoreCase = true) }
            .map { it.remarks }
            .distinct()
        if (conflicting.isEmpty()) return
        LogUtil.i(
            AppConfig.TAG,
            "QUIC/UDP-443 routing block is active: profile(s) ${conflicting.joinToString()} allow UDP/443 " +
                    "(vision-udp443), but the router drops UDP/443 before the outbound, so that variant carries " +
                    "nothing. The routing policy wins; choose 'proxy' in the QUIC row to keep QUIC there."
        )
    }

    /**
     * The IPv6 drop. It stays last on purpose: `::/0` would otherwise take every IPv6 flow away from the
     * Telegram/Instagram/user rules, so it must not be moved to the front with the UDP guards.
     */
    private fun appendIpv6Tail(v2rayConfig: V2rayConfig) {
        val blockIpv6 = MmkvManager.decodeSettingsBool(AppConfig.PREF_IPV6_ENABLED) != true &&
                MmkvManager.decodeSettingsBool(AppConfig.PREF_BLOCK_IPV6_WHEN_DISABLED, true)
        v2rayConfig.routing.rules.addAll(RoutingPreRules.ipv6TailRules(blockIpv6))
    }

    /**
     * True for RFC1918 / loopback / link-local / multicast destinations.
     */
    private fun isPrivateAddress(address: String): Boolean = Utils.isPrivateAddress(address)

    /**
     * Convert one rule item and append it to routing rules.
     */
    private fun appendRoutingUserRule(
        configContext: CoreConfigContext,
        item: RulesetItem?,
        v2rayConfig: V2rayConfig,
        policyGroupBalancerTags: Map<String, String>
    ) {
        val context = configContext.context
        if (item == null || !item.enabled) {
            return
        }

        val rule = JsonUtil.fromJson(JsonUtil.toJson(item), V2rayConfig.RoutingBean.RulesBean::class.java) ?: return

        rule.ip?.let { ipList ->
            val updatedIpList = ArrayList<String>(ipList.size)
            ipList.forEach { ip ->
                when (ip) {
                    AppConfig.GEOIP_CN -> updatedIpList.add("ext:${AppConfig.GEOIP_ONLY_CN_PRIVATE_DAT}:cn")
                    AppConfig.GEOIP_PRIVATE -> updatedIpList.add("ext:${AppConfig.GEOIP_ONLY_CN_PRIVATE_DAT}:private")
                    else -> updatedIpList.add(ip)
                }
            }
            rule.ip = updatedIpList
        }

        if (SettingsManager.canUseProcessRouting()) {
            rule.process?.let { processList ->
                if (processList.isNotEmpty()) {
                    val uids = PackageUidResolver.packageNamesToUids(context, processList)
                    rule.process = uids.ifEmpty { null }
                }
            }
        } else {
            rule.process = null
        }

        // A rule without any matcher is invalid for the core and, depending on its handling, would
        // either abort the whole configuration or capture every connection. Process-only rules lose
        // their only matcher whenever process routing is unavailable (HEV tunnel, API < 29,
        // route-only disabled) or when the packages are not installed any more.
        if (rule.hasNoCondition()) {
            LogUtil.w(
                AppConfig.TAG,
                "Dropping rule '${item.remarks}' without conditions (process routing unavailable " +
                        "or packages unresolved)"
            )
            return
        }

        val outboundTag = rule.outboundTag

        policyGroupBalancerTags[outboundTag]?.let { balancerTag ->
            rule.outboundTag = null
            rule.balancerTag = balancerTag
        }

        if (!outboundTag.isNullOrBlank()
            && outboundTag !in policyGroupBalancerTags
            && outboundTag !in AppConfig.BUILTIN_OUTBOUND_TAGS
            && v2rayConfig.outbounds.none { it.tag == outboundTag }
        ) {
            LogUtil.w(AppConfig.TAG, "Outbound tag '$outboundTag' not found, falling back to '${AppConfig.TAG_PROXY}'")
            rule.outboundTag = AppConfig.TAG_PROXY
        }

        v2rayConfig.routing.rules.add(rule)
    }

    /**
     * True when the rule carries no matcher at all, i.e. it would match every connection.
     */
    private fun V2rayConfig.RoutingBean.RulesBean.hasNoCondition(): Boolean =
        ip.isNullOrEmpty() &&
                domain.isNullOrEmpty() &&
                process.isNullOrEmpty() &&
                port.isNullOrEmpty() &&
                sourcePort.isNullOrEmpty() &&
                network.isNullOrEmpty() &&
                source.isNullOrEmpty() &&
                user.isNullOrEmpty() &&
                inboundTag.isNullOrEmpty() &&
                protocol.isNullOrEmpty() &&
                attrs.isNullOrEmpty()

    /**
     * Build balancer and probe settings from one policy-group strategy value.
     */
    private fun buildBalancerStrategy(
        strategyType: BalancerStrategyType,
        selector: List<String>,
        balancerTag: String = AppConfig.TAG_BALANCER,
        fallbackTag: String? = null,
    ): BalancerStrategy {
        val probeUrl = MmkvManager.decodeSettingsString(AppConfig.PREF_DELAY_TEST_URL) ?: AppConfig.DELAY_TEST_URL
        val leastPingInterval = decodeObservatoryDuration(AppConfig.PREF_OBSERVATORY_LEAST_PING_INTERVAL, AppConfig.OBSERVATORY_LEAST_PING_INTERVAL)
        val leastLoadInterval = decodeObservatoryDuration(AppConfig.PREF_OBSERVATORY_LEAST_LOAD_INTERVAL, AppConfig.OBSERVATORY_LEAST_LOAD_INTERVAL)
        val leastLoadMethod = MmkvManager.decodeSettingsString(AppConfig.PREF_OBSERVATORY_LEAST_LOAD_METHOD, AppConfig.OBSERVATORY_LEAST_LOAD_METHOD)
        val leastLoadSampling = decodeObservatorySampling()
        val leastLoadTimeout = decodeObservatoryDuration(AppConfig.PREF_OBSERVATORY_LEAST_LOAD_TIMEOUT, AppConfig.OBSERVATORY_LEAST_LOAD_TIMEOUT)
        val balancer = V2rayConfig.RoutingBean.BalancerBean(
            tag = balancerTag,
            selector = selector,
            fallbackTag = fallbackTag,
            strategy = V2rayConfig.RoutingBean.StrategyObject(type = strategyType.policyGroupType)
        )
        val observatory = if (strategyType.requiresObservatory || fallbackTag != null) {
            V2rayConfig.ObservatoryObject(
                subjectSelector = selector,
                probeUrl = probeUrl,
                probeInterval = leastPingInterval,
                enableConcurrency = true
            )
        } else null
        val burstObservatory = if (strategyType.requiresBurstObservatory) {
            V2rayConfig.BurstObservatoryObject(
                subjectSelector = selector,
                pingConfig = V2rayConfig.BurstObservatoryObject.PingConfigObject(
                    destination = probeUrl,
                    httpMethod = leastLoadMethod,
                    interval = leastLoadInterval,
                    sampling = leastLoadSampling,
                    timeout = leastLoadTimeout
                )
            )
        } else null
        return BalancerStrategy(balancer, observatory, burstObservatory)
    }

    private fun decodeObservatoryDuration(key: String, default: String): String {
        val value = MmkvManager.decodeSettingsString(key)?.trim()
        return if (!value.isNullOrEmpty() && AppConfig.OBSERVATORY_DURATION_PATTERN.matches(value)) {
            value
        } else {
            default
        }
    }

    private fun decodeObservatorySampling(): Int {
        return MmkvManager.decodeSettingsString(AppConfig.PREF_OBSERVATORY_LEAST_LOAD_SAMPLING)
            ?.trim()
            ?.toIntOrNull()
            ?.takeIf { it > 0 }
            ?: AppConfig.OBSERVATORY_LEAST_LOAD_SAMPLING.toInt()
    }

    /**
     * Carry balancer data plus optional probe settings for later merge.
     */
    private data class BalancerStrategy(
        val balancer: V2rayConfig.RoutingBean.BalancerBean,
        val observatory: V2rayConfig.ObservatoryObject? = null,
        val burstObservatory: V2rayConfig.BurstObservatoryObject? = null,
    )

    //endregion
}