package com.v2ray.ang.handler

import com.v2ray.ang.dto.entities.AssetUrlItem
import com.v2ray.ang.dto.entities.ProfileItem
import com.v2ray.ang.dto.entities.RulesetItem
import com.v2ray.ang.dto.entities.SubscriptionItem
import com.v2ray.ang.dto.entities.WebDavConfig
import com.v2ray.ang.enums.EConfigType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * CR-03: the backup must be portable (a bundle of decrypted user data), optionally passphrase-encrypted,
 * and it must never report success for something it cannot read.
 */
class BackupEnvelopeTest {

    private val secret = "11111111-2222-3333-4444-555555555555"

    private fun envelope() = BackupEnvelope(
        exportedAt = 1_700_000_000_000,
        appVersion = "3.0.0",
        profiles = listOf(
            BackupProfile(
                guid = "guid-1",
                item = ProfileItem(
                    configType = EConfigType.VLESS,
                    remarks = "main",
                    server = "server.example.com",
                    serverPort = "443",
                    password = secret,
                    network = "ws",
                    security = "tls",
                    aetherProtocol = "masque",
                ),
                raw = null,
            )
        ),
        groups = listOf(BackupGroup(id = "__default_subscription__", guids = listOf("guid-1"))),
        subscriptions = listOf(
            BackupSubscription(guid = "sub-1", item = SubscriptionItem(remarks = "sub", url = "https://example.com/sub"))
        ),
        webdav = WebDavConfig(baseUrl = "https://dav.example.com", username = "u", password = "p"),
        routingRulesets = listOf(RulesetItem(remarks = "iran", ip = listOf("geoip:ir"), outboundTag = "direct")),
        assets = listOf(BackupAsset(id = "asset-1", item = AssetUrlItem(remarks = "geoip", url = "https://example.com/geoip.dat"))),
        settings = BackupSettings(
            selectedServer = "guid-1",
            selectedGroup = "sub-1",
            startOnBoot = true,
            strings = mapOf("pref_remote_dns" to "https://1.1.1.1/dns-query"),
            booleans = mapOf("pref_mux_enabled" to true),
            stringSets = mapOf("pref_per_app_proxy_set" to listOf("com.example.app")),
        ),
    )

    @Test
    fun plaintextRoundTripKeepsEverything() {
        val text = BackupEnvelopeCodec.encode(envelope(), passphrase = null)

        assertTrue(BackupEnvelopeCodec.isEnvelope(text))
        val result = BackupEnvelopeCodec.decode(text, passphrase = null)
        assertTrue(result is BackupEnvelopeCodec.DecodeResult.Ok)

        val restored = (result as BackupEnvelopeCodec.DecodeResult.Ok).envelope
        assertEquals(1, restored.profiles.size)
        assertEquals(secret, restored.profiles.first().item.password)
        assertEquals("masque", restored.profiles.first().item.aetherProtocol)
        assertEquals("sub-1", restored.subscriptions.first().guid)
        assertEquals("direct", restored.routingRulesets.first().outboundTag)
        assertEquals("guid-1", restored.settings.selectedServer)
        assertEquals(listOf("com.example.app"), restored.settings.stringSets["pref_per_app_proxy_set"])
        assertEquals("https://dav.example.com", restored.webdav?.baseUrl)
    }

    @Test
    fun encryptedRoundTripNeedsTheRightPassphrase() {
        val text = BackupEnvelopeCodec.encode(envelope(), passphrase = "correct horse battery")

        assertTrue(BackupEnvelopeCodec.isEnvelope(text))
        assertFalse(text.contains(secret))
        assertFalse(text.contains("server.example.com"))

        assertEquals(
            BackupEnvelopeCodec.DecodeResult.NeedsPassphrase,
            BackupEnvelopeCodec.decode(text, passphrase = null)
        )
        assertEquals(
            BackupEnvelopeCodec.DecodeResult.WrongPassphrase,
            BackupEnvelopeCodec.decode(text, passphrase = "wrong")
        )

        val ok = BackupEnvelopeCodec.decode(text, passphrase = "correct horse battery")
        assertTrue(ok is BackupEnvelopeCodec.DecodeResult.Ok)
        assertEquals(secret, (ok as BackupEnvelopeCodec.DecodeResult.Ok).envelope.profiles.first().item.password)
    }

    @Test
    fun legacyZipPayloadIsNotAnEnvelope() {
        // What an old backup contained: raw MMKV bytes / arbitrary JSON, not a v2m envelope.
        val legacy = """{"MMKV":{"key":"enc1:AAAA"},"version":1}"""

        assertFalse(BackupEnvelopeCodec.isEnvelope(legacy))
        val result = BackupEnvelopeCodec.decode(legacy, passphrase = null)
        assertTrue(result is BackupEnvelopeCodec.DecodeResult.Invalid)
    }

    @Test
    fun newerVersionsAreRejectedInsteadOfHalfRead() {
        val text = """{"format":"v2m-backup","version":99,"encrypted":false,"payload":{}}"""

        val result = BackupEnvelopeCodec.decode(text, passphrase = null)
        assertTrue(result is BackupEnvelopeCodec.DecodeResult.Invalid)
        assertTrue((result as BackupEnvelopeCodec.DecodeResult.Invalid).reason.contains("newer"))
    }

    @Test
    fun tamperedCiphertextIsRejected() {
        val text = BackupEnvelopeCodec.encode(envelope(), passphrase = "pw")
        val payloadStart = text.indexOf("\"payload\":\"") + "\"payload\":\"".length
        val original = text[payloadStart]
        val replacement = if (original == 'A') 'B' else 'A'
        val tampered = text.substring(0, payloadStart) + replacement + text.substring(payloadStart + 1)

        assertEquals(
            BackupEnvelopeCodec.DecodeResult.WrongPassphrase,
            BackupEnvelopeCodec.decode(tampered, passphrase = "pw")
        )

        // Truncating the payload must be rejected too (never a partial restore).
        val broken = text.substring(0, payloadStart + 4)
        assertTrue(
            BackupEnvelopeCodec.decode(broken, passphrase = "pw") !is BackupEnvelopeCodec.DecodeResult.Ok
        )
    }
}
