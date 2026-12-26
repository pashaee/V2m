package com.v2ray.ang.fmt

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.URI

/**
 * BUG-003: `FmtBase.getQueryParam` must survive a parameter without `=`, an empty pair or an extra `&`, and must
 * keep a value that itself contains `=`.
 */
class FmtQueryParamTest {

    @Test
    fun aParameterWithoutEqualsDoesNotDropTheProfile() {
        val parsed = VlessFmt.parse(
            "vless://11111111-1111-1111-1111-111111111111@h.example.com:443" +
                "?security=tls&ech=AAA==&flag&&type=ws#n"
        )
        assertNotNull("a query with a bare `flag` parameter must still parse", parsed)
        assertEquals("AAA==", parsed!!.echConfigList)
        assertEquals("ws", parsed.network)
        assertEquals("tls", parsed.security)
    }

    @Test
    fun bareAndEmptyPairsAreHandledWithoutThrowing() {
        val params = FmtBase().getQueryParam(URI("vless://u@h.example.com:443?flag&&a=1&=x&empty=#n"))
        assertTrue("a bare key is kept with an empty value", params.containsKey("flag"))
        assertEquals("", params["flag"])
        assertEquals("1", params["a"])
        assertEquals("", params["empty"])
        assertEquals("a key without a name is skipped", false, params.containsKey(""))
    }

    @Test
    fun aValueContainingEqualsIsKeptWhole() {
        val params = FmtBase().getQueryParam(URI("https://h.example.com/x?path=/ws%3Fed%3D2048&ech=AAA==&extra=a=b"))
        assertEquals("/ws?ed=2048", params["path"])
        assertEquals("AAA==", params["ech"])
        assertEquals("a value with raw `=` keeps the rest", "a=b", params["extra"])
    }

    @Test
    fun aUriWithoutAQueryReturnsAnEmptyMap() {
        assertTrue(FmtBase().getQueryParam(URI("vless://u@h.example.com:443")).isEmpty())
    }
}
