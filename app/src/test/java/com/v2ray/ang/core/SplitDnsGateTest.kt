package com.v2ray.ang.core

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * V2-DNS-006 gate (G8): split-aware DNS needs a **per-DNS-server `tag`**, and that knob is not proven for the
 * bundled core.
 *
 * What is proven and already ships: `dns.tag` plus `inboundTag` in routing rules (the whole `dns-out` hijack uses
 * them, see [HijackPort53RuleTest]). What is *not* proven: `V2rayConfig.DnsBean.ServersBean.tag` has a dto field
 * but no emitter, no capability key in [CoreConfigCapabilities] and no device verdict. Emitting it would produce a
 * config the core may reject, so the ticket stays blocked and this guard keeps it from being emitted halfway.
 */
class SplitDnsGateTest {

    private fun source(relative: String): String {
        val found = generateSequence(File("").absoluteFile) { it.parentFile }
            .map { File(it, relative) }
            .firstOrNull { it.isFile }
        assertTrue("$relative must be reachable from the test working directory", found != null)
        return found!!.readText().replace("\r\n", "\n")
    }

    @Test
    fun theRoutingInboundTagIsProvenAndInUse() {
        val config = source("app/src/main/java/com/v2ray/ang/core/CoreConfigManager.kt")
        // Routing `inboundTag` is emitted today for the DNS module and for the hijack rules (proven by shipping).
        assertTrue(config.contains("inboundTag = arrayListOf(AppConfig.TAG_DNS)"))
        assertTrue(config.contains("inboundTag = arrayListOf(\"tun\")"))
    }

    @Test
    fun noConfigEmitsAnUnprovenPerServerDnsTagYet() {
        val config = source("app/src/main/java/com/v2ray/ang/core/CoreConfigManager.kt")
        // Every DNS server object emitted today carries only the proven fields (address / domains).
        val emissions = Regex("ServersBean\\(([^)]*)\\)", RegexOption.DOT_MATCHES_ALL)
            .findAll(config)
            .map { it.groupValues[1] }
            .toList()
        assertTrue("the fakedns server entry is emitted as a ServersBean", emissions.isNotEmpty())
        emissions.forEach { body ->
            assertFalse("a per-server tag is not proven for the bundled core: $body", body.contains("tag ="))
            assertFalse("skipFallback is not emitted today either: $body", body.contains("skipFallback"))
        }
        // The split-DNS tag constant exists but nothing routes to it yet.
        assertFalse(config.contains("AppConfig.TAG_DOMESTIC_DNS"))
        // No capability verdict exists for a per-server DNS tag, so it must not be assumed.
        val capabilities = source("app/src/main/java/com/v2ray/ang/core/CoreConfigCapabilities.kt")
        assertFalse(capabilities.contains("DnsServerTag"))
    }
}
