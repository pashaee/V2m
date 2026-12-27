package com.v2ray.ang.core

import com.v2ray.ang.AppConfig
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * C-002: resolver independence is counted per **operator** in both DNS paths.
 *
 * The bootstrap cross-validation and the decoy name agreement use the same table ([ResolverOperators]), so two
 * addresses of one operator can never confirm each other — neither a name nor an address.
 */
class ResolverOperatorIndependenceTest {

    private fun source(relative: String): String {
        val found = generateSequence(File("").absoluteFile) { it.parentFile }
            .map { File(it, relative) }
            .firstOrNull { it.isFile }
        assertTrue("$relative must be reachable from the test working directory", found != null)
        return found!!.readText().replace("\r\n", "\n")
    }

    private fun answer(server: String, vararg ips: String, cname: Boolean = false) =
        DnsBootstrapPolicy.ResolverAnswer(server = server, ips = ips.toList(), hadCnameChain = cname)

    @Test
    fun everyKnownFamilyMapsItsTwoAddressesToOneOperator() {
        listOf(
            "217.218.155.155" to "217.218.127.127",
            "85.15.1.14" to "85.15.1.15",
            "5.202.100.100" to "5.202.100.101",
            "178.22.122.100" to "185.51.200.2",
            "78.157.42.100" to "78.157.42.101",
            "185.55.226.26" to "185.55.225.25",
            "10.202.10.10" to "10.202.10.11",
            "10.202.10.202" to "10.202.10.102",
        ).forEach { (first, second) ->
            assertTrue(
                "$first and $second must be one operator",
                ResolverOperators.sameOperator(first, second),
            )
        }
        assertNotEquals(
            "Radar and 403 share a /24 but are different services",
            ResolverOperators.operatorOf("10.202.10.10"),
            ResolverOperators.operatorOf("10.202.10.202"),
        )
        assertNotEquals(
            ResolverOperators.operatorOf("8.8.8.8"),
            ResolverOperators.operatorOf("217.218.155.155"),
        )
        assertEquals("an unknown address is its own operator", "203.0.113.77", ResolverOperators.operatorOf(" 203.0.113.77 "))
        assertEquals(
            "the configured decoy chain spans four operators",
            4,
            ResolverOperators.distinctOperatorCount(AppConfig.DECOY_RESOLVERS),
        )
    }

    @Test
    fun twoAddressesOfOneOperatorDoNotConfirmEachOther() {
        val sameOperator = listOf(
            answer("217.218.155.155", "104.16.248.249"),
            answer("217.218.127.127", "104.16.248.249"),
        )
        assertFalse("two addresses of ITC are one vote", DnsBootstrapPolicy.hasAgreement(sameOperator))
        assertTrue(
            "one operator answering with a CNAME chain must never be pinned",
            DnsBootstrapPolicy.crossValidate(
                listOf(
                    answer("217.218.155.155", "203.0.113.7", cname = true),
                    answer("217.218.127.127", "203.0.113.7", cname = true),
                )
            ).isEmpty(),
        )
    }

    @Test
    fun aSoleOperatorWithoutACnameIsStillOneUnconfirmedAnswer() {
        val accepted = DnsBootstrapPolicy.crossValidate(
            listOf(
                answer("217.218.155.155", "203.0.113.5"),
                answer("217.218.127.127", "203.0.113.5"),
            )
        )
        assertEquals(listOf("203.0.113.5"), accepted)
        assertFalse(DnsBootstrapPolicy.hasAgreement(listOf(answer("217.218.155.155", "203.0.113.5"))))
    }

    @Test
    fun tierOneStillReachesAgreementAcrossOperators() {
        val tier1 = AppConfig.DNS_BOOTSTRAP_TIERS.first()
        assertTrue("tier1 spans at least two operators", ResolverOperators.distinctOperatorCount(tier1) >= 2)
        assertTrue(
            DnsBootstrapPolicy.hasAgreement(
                listOf(
                    answer("217.218.155.155", "104.16.248.249"),
                    answer("85.15.1.14", "104.16.248.249"),
                )
            ),
        )
        assertEquals(
            "the address two operators return is the one that is pinned",
            listOf("104.16.248.249"),
            DnsBootstrapPolicy.crossValidate(
                listOf(
                    answer("217.218.155.155", "104.16.248.249", "203.0.113.9"),
                    answer("85.15.1.14", "104.16.248.249"),
                    answer("5.202.100.100", "104.16.248.249"),
                )
            ),
        )
    }

    @Test
    fun bothDnsPathsReadTheSameOperatorTable() {
        val resolver = source("app/src/main/java/com/v2ray/ang/core/DecoySniResolver.kt")
        assertTrue("the decoy chain reads the shared table", resolver.contains("ResolverOperators.operatorOf("))
        assertFalse("no private operator table is left behind", resolver.contains("OPERATOR_GROUPS"))

        val policy = source("app/src/main/java/com/v2ray/ang/core/DnsBootstrapPolicy.kt")
        assertTrue(policy.contains("ResolverOperators.sameOperator("))
        assertTrue(policy.contains("ResolverOperators.distinctOperatorCount("))
        assertFalse("the bootstrap policy no longer compares addresses directly", policy.contains("list[i].server == list[j].server"))
    }
}
