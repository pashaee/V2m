package com.v2ray.ang.util

import okhttp3.OkHttpClient
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * ME-11: one OkHttp client per settings tuple.
 *
 * A fresh client per request meant a fresh connection pool and a fresh TLS handshake for every subscription or
 * asset call, which is exactly what a lossy Iranian mobile link punishes most.
 */
class HttpClientReuseTest {

    @Test
    fun theSameTupleReturnsTheSameClient() {
        val a = HttpUtil.clientFor(timeout = 15, httpPort = 0, proxyUsername = null, proxyPassword = null, followRedirects = true)
        val b = HttpUtil.clientFor(timeout = 15, httpPort = 0, proxyUsername = null, proxyPassword = null, followRedirects = true)
        assertSame(a, b)
    }

    @Test
    fun aDifferentTupleReturnsADifferentClient() {
        val base = HttpUtil.clientFor(15, 0, null, null, followRedirects = true)
        assertNotSame(base, HttpUtil.clientFor(30, 0, null, null, followRedirects = true))
        assertNotSame(base, HttpUtil.clientFor(15, 10809, null, null, followRedirects = true))
        assertNotSame(base, HttpUtil.clientFor(15, 0, null, null, followRedirects = false))
        assertNotSame(base, HttpUtil.clientFor(15, 10809, "u", "p", followRedirects = true))
    }

    @Test
    fun theCacheIsBounded() {
        // 12 distinct tuples must not grow the cache without bound (MAX_CACHED_CLIENTS = 8).
        (1..12).forEach { index ->
            HttpUtil.clientFor(timeout = index, httpPort = 0, proxyUsername = null, proxyPassword = null, followRedirects = true)
        }
        assertTrue("client cache must stay bounded", HttpUtil.cachedClientCount() <= 8)
    }

    @Test
    fun aRedirectPolicyIsHonouredPerClient() {
        val following = HttpUtil.clientFor(15, 0, null, null, followRedirects = true)
        val notFollowing = HttpUtil.clientFor(15, 0, null, null, followRedirects = false)
        assertEquals(true, following.followRedirects)
        assertEquals(false, notFollowing.followRedirects)
        assertTrue(following is OkHttpClient)
    }
}
