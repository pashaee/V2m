package com.v2ray.ang.core

import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * HI-003: a late validation result must never be applied to text the user already changed, or to a dialog
 * the user already closed.
 */
class SettingsInputGateTest {

    @Test
    fun anAcceptedResultForTheCurrentTextIsApplied() {
        val decision = SettingsInputGate.decide(
            dialogOpen = true,
            currentText = "https://dns.example.com/dns-query",
            requestText = "https://dns.example.com/dns-query",
            valid = true,
        )

        assertEquals(
            InputDecision.Apply("https://dns.example.com/dns-query"),
            decision,
        )
    }

    @Test
    fun aRejectedResultKeepsTheDialogOpen() {
        val decision = SettingsInputGate.decide(
            dialogOpen = true,
            currentText = "https://unresolvable.example.net/q",
            requestText = "https://unresolvable.example.net/q",
            valid = false,
        )

        assertEquals(InputDecision.Reject, decision)
    }

    @Test
    fun aResultForTextTheUserReplacedIsIgnored() {
        val decision = SettingsInputGate.decide(
            dialogOpen = true,
            currentText = "1.1.1.1",
            requestText = "https://unresolvable.example.net/q",
            valid = false,
        )

        assertEquals(InputDecision.Ignore, decision)
    }

    @Test
    fun aResultAfterTheDialogWasDismissedIsIgnored() {
        assertEquals(
            InputDecision.Ignore,
            SettingsInputGate.decide(
                dialogOpen = false,
                currentText = "1.1.1.1",
                requestText = "1.1.1.1",
                valid = true,
            ),
        )
    }
}
