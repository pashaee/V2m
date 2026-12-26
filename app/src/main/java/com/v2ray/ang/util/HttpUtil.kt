package com.v2ray.ang.util

import com.v2ray.ang.AppConfig
import com.v2ray.ang.AppConfig.LOOPBACK
import com.v2ray.ang.BuildConfig
import com.v2ray.ang.core.BootstrapDns
import com.v2ray.ang.core.DnsBootstrapPolicy
import com.v2ray.ang.dto.UrlContentRequest
import okhttp3.Credentials
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.io.IOException
import java.net.IDN
import java.net.Inet6Address
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.MalformedURLException
import java.net.Proxy
import java.net.URI
import java.net.URL
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException

object HttpUtil {

    /** Upper bound for one hostname resolution; the system resolver has no timeout of its own. */
    internal const val DNS_TIMEOUT_MS = 1_500L

    /** How long a successful resolution stays valid for configuration generation. */
    private const val DNS_CACHE_TTL_MS = 5 * 60 * 1_000L

    /** Simple guard against unbounded growth of the resolution cache. */
    private const val DNS_CACHE_MAX_ENTRIES = 256

    /** Bounded pool so a stalled resolver can never block the caller indefinitely. */
    private val dnsExecutor = Executors.newFixedThreadPool(2) { runnable ->
        Thread(runnable, "dns-resolver").apply { isDaemon = true }
    }

    private data class CachedResolution(val ips: List<String>, val trusted: Boolean, val timestamp: Long)

    private val dnsCache = ConcurrentHashMap<String, CachedResolution>()

    /**
     * Drops every cached resolution. A handover invalidates the pins, and the five-minute resolution cache
     * must not keep handing out an answer learned on the previous network.
     */
    fun clearDnsCache() = dnsCache.clear()

    /** Outcome of a bounded [java.util.concurrent.Future] wait. */
    internal sealed class Await<out T> {
        /** The task finished in time; [value] may be `null` for a `null` task result. */
        internal class Value<T>(val value: T) : Await<T>()

        /** The task did not finish within the budget and was cancelled. */
        internal data object Timeout : Await<Nothing>()

        /** The task failed (or the wait was interrupted). */
        internal class Failure(val error: Throwable) : Await<Nothing>()
    }

    /**
     * Waits for [task] for at most [timeoutMs] and always cancels it on timeout.
     *
     * Extracted from [resolveHostToIP] so the timeout path can be exercised with a fake slow task and a tiny
     * budget instead of a real blocked resolver (which is exactly the Iranian DoH/DoT situation this bounds).
     */
    internal fun <T> awaitFuture(timeoutMs: Long, task: java.util.concurrent.Future<T>): Await<T> =
        try {
            Await.Value(task.get(timeoutMs, TimeUnit.MILLISECONDS))
        } catch (e: TimeoutException) {
            task.cancel(true)
            Await.Timeout
        } catch (e: InterruptedException) {
            task.cancel(true)
            Thread.currentThread().interrupt()
            Await.Failure(e)
        } catch (e: Exception) {
            Await.Failure(e)
        }

    /**
     * Converts the domain part of a URL string to its IDN (Punycode, ASCII Compatible Encoding) format.
     *
     * For example, a URL like "https://例子.中国/path" will be converted to "https://xn--fsqu00a.xn--fiqs8s/path".
     *
     * @param str The URL string to convert (can contain non-ASCII characters in the domain).
     * @return The URL string with the domain part converted to ASCII-compatible (Punycode) format.
     */
    fun toIdnUrl(str: String): String {
        val url = URL(str)
        val host = url.host
        val asciiHost = IDN.toASCII(url.host, IDN.ALLOW_UNASSIGNED)
        if (host != asciiHost) {
            return str.replace(host, asciiHost)
        } else {
            return str
        }
    }

    /**
     * Converts a Unicode domain name to its IDN (Punycode, ASCII Compatible Encoding) format.
     * If the input is an IP address or already an ASCII domain, returns the original string.
     *
     * @param domain The domain string to convert (can include non-ASCII internationalized characters).
     * @return The domain in ASCII-compatible (Punycode) format, or the original string if input is an IP or already ASCII.
     */
    fun toIdnDomain(domain: String): String {
        // Return as is if it's a pure IP address (IPv4 or IPv6)
        if (Utils.isPureIpAddress(domain)) {
            return domain
        }

        // Return as is if already ASCII (English domain or already punycode)
        if (domain.all { it.code < 128 }) {
            return domain
        }

        // Otherwise, convert to ASCII using IDN
        return IDN.toASCII(domain, IDN.ALLOW_UNASSIGNED)
    }

    /**
     * Resolves a hostname to an IP address, returns original input if it's already an IP
     *
     * @param host The hostname or IP address to resolve
     * @param ipv6Preferred Whether to prefer IPv6 addresses, defaults to false
     * @param timeoutMs Upper bound for this one lookup. The bootstrap passes the *remaining* total budget here,
     *                  so a second lookup can never get another full 1.5 s after the first one used most of the
     *                  budget.
     * @return The resolved IP address or the original input (if it's already an IP or resolution fails)
     */
    fun resolveHostToIP(
        host: String,
        ipv6Preferred: Boolean = false,
        timeoutMs: Long = DNS_TIMEOUT_MS,
    ): List<String>? = resolveHost(host, ipv6Preferred, timeoutMs)?.ips

    /**
     * Same bounded lookup as [resolveHostToIP], but keeps the provenance of the answer (V2-DNS-001 / G2).
     *
     * `trusted = true` only for an answer the domestic bootstrap cross-validated. The system resolver fallback
     * (`InetAddress.getAllByName`) is returned as `trusted = false`: it is good enough to dial this build, but it
     * must not become a 24 h pin or a `dns.hosts` entry, otherwise a poisoned platform answer would survive the
     * very anti-poisoning this path exists for.
     */
    internal fun resolveHost(
        host: String,
        ipv6Preferred: Boolean = false,
        timeoutMs: Long = DNS_TIMEOUT_MS,
    ): DnsBootstrapPolicy.Resolution? {
        // If it's already an IP address, return it as a list
        if (Utils.isPureIpAddress(host)) {
            return null
        }

        val cacheKey = "$host|$ipv6Preferred"
        val cached = dnsCache[cacheKey]
        val now = System.currentTimeMillis()
        if (cached != null && now - cached.timestamp < DNS_CACHE_TTL_MS) {
            return DnsBootstrapPolicy.Resolution(cached.ips, cached.trusted)
        }

        val task = dnsExecutor.submit<DnsBootstrapPolicy.Resolution?> {
            // DNS-003: a carrier resolver that is slow or poisoned is the common failure on Iranian networks, so
            // the fixed domestic resolvers are tried first and the system resolver stays as the fallback with
            // the remaining share of the budget (see DnsBootstrapPolicy.domesticBudget).
            val domestic = runCatching {
                BootstrapDns.resolve(host, ipv6Preferred, DnsBootstrapPolicy.domesticBudget(timeoutMs))
            }.getOrNull()
            if (domestic != null && domestic.ips.isNotEmpty()) return@submit domestic
            val addresses = InetAddress.getAllByName(host)
            if (addresses.isEmpty()) {
                return@submit null
            }

            // Sort addresses based on preference
            val sortedAddresses = if (ipv6Preferred) {
                addresses.sortedWith(compareByDescending { it is Inet6Address })
            } else {
                addresses.sortedWith(compareBy { it is Inet6Address })
            }

            // V2-DNS-001 (G2): a system-resolver answer is dialable but never trusted, so it is never pinned.
            DnsBootstrapPolicy.Resolution(sortedAddresses.mapNotNull { it.hostAddress }, trusted = false)
        }

        val resolution = when (val outcome = awaitFuture(timeoutMs, task)) {
            is Await.Value -> outcome.value
            Await.Timeout -> {
                // The lookup is cancelled by awaitFuture; the stale-but-real answer (if any) is better than none.
                // Note: cancel ends the caller's wait, not necessarily the resolver's background work.
                LogUtil.w(AppConfig.TAG, "DNS resolution timed out for $host after ${timeoutMs}ms")
                return cached?.let { DnsBootstrapPolicy.Resolution(it.ips, it.trusted) }
            }

            is Await.Failure -> {
                LogUtil.e(AppConfig.TAG, "Failed to resolve host to IP", outcome.error)
                return cached?.let { DnsBootstrapPolicy.Resolution(it.ips, it.trusted) }
            }
        }

        val ipList = resolution?.ips
        if (ipList.isNullOrEmpty()) {
            return null
        }

        LogUtil.i(
            AppConfig.TAG,
            "Resolved IPs for $host: ${ipList.joinToString()} (trusted=${resolution.trusted})"
        )
        dnsCache[cacheKey] = CachedResolution(ipList, resolution.trusted, now)
        if (dnsCache.size > DNS_CACHE_MAX_ENTRIES) {
            dnsCache.clear()
        }
        return resolution
    }


    /**
     * Retrieves the content of a URL as a string.
     *
     * @param url The URL to fetch content from.
     * @param timeout The timeout value in milliseconds.
     * @param httpPort The HTTP port to use.
     * @return The content of the URL as a string.
     */
    fun getUrlContent(request: UrlContentRequest): String? {
        val url = request.url ?: return null
        val client = clientFor(request.timeout, request.httpPort, request.proxyUsername, request.proxyPassword, followRedirects = true)
        val requestBuilder = Request.Builder()
            .url(url)
            .get()
            .header("Connection", "close")
        if (request.httpPort != 0 && !request.proxyUsername.isNullOrBlank() && !request.proxyPassword.isNullOrBlank()) {
            requestBuilder.header("Proxy-Authorization", Credentials.basic(request.proxyUsername, request.proxyPassword))
        }
        try {
            client.newCall(requestBuilder.build()).execute().use { response ->
                if (!response.isSuccessful) {
                    LogUtil.w(AppConfig.TAG, "Failed to get URL content, code=${response.code}")
                    return null
                }
                return response.body?.string()
            }
        } catch (e: Exception) {
            LogUtil.e(AppConfig.TAG, "Failed to get URL content (${e.javaClass.simpleName})")
        }
        return null
    }

    /**
     * Retrieves the content of a URL as a string with a custom User-Agent header.
     *
     * @param url The URL to fetch content from.
     * @param timeout The timeout value in milliseconds.
     * @param httpPort The HTTP port to use.
     * @return The content of the URL as a string.
     * @throws IOException If an I/O error occurs.
     */
    /** Upper bound for a subscription body; a broken or hostile server must not be able to fill the heap. */
    private const val MAX_SUBSCRIPTION_BODY_BYTES = 8 * 1024 * 1024

    @Throws(IOException::class)
    fun getUrlContentWithUserAgent(request: UrlContentRequest): String {
        var currentUrl = request.url
        val originalHost = runCatching { URL(request.url.orEmpty()).host }.getOrNull()
        var redirects = 0
        val maxRedirects = 3

        while (redirects++ < maxRedirects) {
            val target = currentUrl ?: throw IOException("Missing URL")
            val client = clientFor(request.timeout, request.httpPort, request.proxyUsername, request.proxyPassword, followRedirects = false)
            val finalUserAgent = if (request.userAgent.isNullOrBlank()) {
                "v2rayNG/${BuildConfig.VERSION_NAME}"
            } else {
                request.userAgent
            }
            val requestBuilder = Request.Builder()
                .url(target)
                .get()
                .header("User-agent", finalUserAgent)
                .header("Connection", "close")

            applyEmbeddedBasicAuthHeader(target, requestBuilder)

            // Custom headers usually carry tokens (Authorization/Cookie): only the original host may see them.
            val sameHost = originalHost != null &&
                runCatching { URL(target).host }.getOrNull().equals(originalHost, ignoreCase = true)
            if (sameHost) {
                val headersMap = JsonUtil.parseHeadersToMap(request.requestHeaders)
                for ((key, value) in headersMap) {
                    // Header values may be Authorization/Cookie tokens. Log only the name and length.
                    LogUtil.d(AppConfig.TAG, "Adding custom header: $key (${value.length} chars)")
                    try {
                        requestBuilder.header(key, value)
                    } catch (_: IllegalArgumentException) {
                    }
                }
            }

            if (request.httpPort != 0 && !request.proxyUsername.isNullOrBlank() && !request.proxyPassword.isNullOrBlank()) {
                requestBuilder.header("Proxy-Authorization", Credentials.basic(request.proxyUsername, request.proxyPassword))
            }

            val body: String? = client.newCall(requestBuilder.build()).execute().use { response ->
                when {
                    response.isRedirect -> {
                        val location = response.header("Location")
                        if (location.isNullOrEmpty()) {
                            throw IOException("Redirect location not found")
                        }
                        val next = resolveLocation(target, location)
                        if (next.isNullOrEmpty()) {
                            throw IOException("Failed to resolve redirect location")
                        }
                        if (target.startsWith("https://", ignoreCase = true) &&
                            next.startsWith("http://", ignoreCase = true)
                        ) {
                            throw IOException("Refusing an https to http redirect")
                        }
                        currentUrl = next
                        null
                    }

                    response.isSuccessful -> readBodyLimited(response.body?.byteStream())

                    else -> throw IOException("Request failed with status code ${response.code}")
                }
            }
            if (body != null) return body
        }
        throw IOException("Too many redirects")
    }

    private fun readBodyLimited(input: java.io.InputStream?): String {
        if (input == null) return ""
        val out = java.io.ByteArrayOutputStream()
        val buffer = ByteArray(8192)
        input.use { stream ->
            while (true) {
                val read = stream.read(buffer)
                if (read < 0) break
                out.write(buffer, 0, read)
                if (out.size() > MAX_SUBSCRIPTION_BODY_BYTES) {
                    throw IOException("Subscription response is too large")
                }
            }
        }
        return out.toString(Charsets.UTF_8.name())
    }

    private fun applyEmbeddedBasicAuthHeader(rawUrl: String, requestBuilder: Request.Builder) {
        val parsed = runCatching { URL(rawUrl) }.getOrNull() ?: return
        parsed.userInfo?.let { userInfo ->
            val colon = userInfo.indexOf(':')
            val user = runCatching {
                Utils.decodeURIComponent(if (colon >= 0) userInfo.substring(0, colon) else userInfo)
            }.getOrDefault(if (colon >= 0) userInfo.substring(0, colon) else userInfo)
            val pass = runCatching {
                Utils.decodeURIComponent(if (colon >= 0) userInfo.substring(colon + 1) else "")
            }.getOrDefault(if (colon >= 0) userInfo.substring(colon + 1) else "")
            requestBuilder.header("Authorization", Credentials.basic(user, pass))
        }
    }

    private val clientCache = java.util.concurrent.ConcurrentHashMap<String, OkHttpClient>()

    /** Exposed for [com.v2ray.ang.util.HttpClientReuseTest] only (ME-11). */
    internal fun cachedClientCount(): Int = clientCache.size

    private const val MAX_CACHED_CLIENTS = 8

    /**
     * One client per (timeout, proxy, auth, redirects) tuple.
     *
     * ME-11: building a client per request meant a new connection pool and TLS handshake for every
     * subscription/asset call, which is what a lossy Iranian mobile link punishes the most.
     */
    internal fun clientFor(
        timeout: Int,
        httpPort: Int,
        proxyUsername: String?,
        proxyPassword: String?,
        followRedirects: Boolean,
    ): OkHttpClient {
        if (clientCache.size > MAX_CACHED_CLIENTS) {
            // A proxy/credential change leaves stale entries behind; rebuilding is cheap.
            clientCache.clear()
        }
        val key = "$timeout|$httpPort|$proxyUsername|$proxyPassword|$followRedirects"
        return clientCache.getOrPut(key) {
            buildOkHttpClient(timeout, httpPort, proxyUsername, proxyPassword, followRedirects)
        }
    }

    private fun buildOkHttpClient(
        timeout: Int,
        httpPort: Int,
        proxyUsername: String?,
        proxyPassword: String?,
        followRedirects: Boolean
    ): OkHttpClient {
        val builder = OkHttpClient.Builder()
            .connectTimeout(timeout.toLong(), TimeUnit.MILLISECONDS)
            .readTimeout(timeout.toLong(), TimeUnit.MILLISECONDS)
            .followRedirects(followRedirects)
            .followSslRedirects(followRedirects)

        if (httpPort != 0) {
            builder.proxy(Proxy(Proxy.Type.HTTP, InetSocketAddress(LOOPBACK, httpPort)))
            if (!proxyUsername.isNullOrBlank() && !proxyPassword.isNullOrBlank()) {
                builder.proxyAuthenticator { _, response ->
                    if (response.request.header("Proxy-Authorization") != null) {
                        null
                    } else {
                        response.request.newBuilder()
                            .header("Proxy-Authorization", Credentials.basic(proxyUsername, proxyPassword))
                            .build()
                    }
                }
            }
        }

        return builder.build()
    }

    private fun resolveLocation(baseUrl: String, raw: String): String? {
        return try {
            val locUri = URI(raw)
            val baseUri = URI(baseUrl)
            val resolved = if (locUri.isAbsolute) locUri else baseUri.resolve(locUri)
            resolved.toURL().toString()
        } catch (_: Exception) {
            try {
                URL(raw).toString()
            } catch (_: MalformedURLException) {
                try {
                    URL(URL(baseUrl), raw).toString()
                } catch (_: MalformedURLException) {
                    null
                }
            }
        }
    }

    fun downloadToFile(
        request: UrlContentRequest,
        targetFile: File
    ): Boolean {
        val url = request.url ?: return false
        val client = clientFor(request.timeout, request.httpPort, request.proxyUsername, request.proxyPassword, followRedirects = true)
        val requestBuilder = Request.Builder()
            .url(url)
            .get()
            .header("Connection", "close")
        if (request.httpPort != 0 && !request.proxyUsername.isNullOrBlank() && !request.proxyPassword.isNullOrBlank()) {
            requestBuilder.header("Proxy-Authorization", Credentials.basic(request.proxyUsername, request.proxyPassword))
        }

        return try {
            client.newCall(requestBuilder.build()).execute().use { response ->
                if (!response.isSuccessful) {
                    LogUtil.w(AppConfig.TAG, "Failed to download file, code=${response.code}, url=${LogUtil.redactUri(url)}")
                    return false
                }
                val body = response.body ?: return false
                body.byteStream().use { input ->
                    targetFile.outputStream().use { output ->
                        input.copyTo(output)
                    }
                }
                true
            }
        } catch (e: Exception) {
            // Exception messages commonly embed the full URL (including query/userinfo tokens).
            LogUtil.e(AppConfig.TAG, "Failed to download file (${e.javaClass.simpleName})")
            false
        }
    }
}
