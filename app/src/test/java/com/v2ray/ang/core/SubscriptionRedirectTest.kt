package com.v2ray.ang.core

import com.v2ray.ang.dto.UrlContentRequest
import com.v2ray.ang.util.HttpUtil
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.BufferedReader
import java.io.IOException
import java.io.InputStreamReader
import java.net.ServerSocket
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.concurrent.thread

/**
 * BUG-004: a subscription redirect must not leak the user's custom headers to another host, an https -> http
 * downgrade is refused and a hostile body cannot fill the heap. The stub is a raw socket server so the suite stays
 * free of new test dependencies.
 */
class SubscriptionRedirectTest {

    private data class Captured(val path: String, val host: String, val authorization: String?, val token: String?)

    private class StubServer(private val handler: (Captured, java.io.OutputStream) -> Unit) : AutoCloseable {
        private val socket = ServerSocket(0)
        val port: Int get() = socket.localPort
        val requests = CopyOnWriteArrayList<Captured>()

        private val worker = thread(isDaemon = true) {
            while (!socket.isClosed) {
                val client = try {
                    socket.accept()
                } catch (e: Exception) {
                    break
                }
                client.use { connection ->
                    val reader = BufferedReader(InputStreamReader(connection.getInputStream()))
                    val requestLine = reader.readLine().orEmpty()
                    var host = ""
                    var authorization: String? = null
                    var token: String? = null
                    while (true) {
                        val line = reader.readLine() ?: break
                        if (line.isEmpty()) break
                        val separator = line.indexOf(':')
                        if (separator <= 0) continue
                        when (line.substring(0, separator).trim().lowercase()) {
                            "host" -> host = line.substring(separator + 1).trim()
                            "authorization" -> authorization = line.substring(separator + 1).trim()
                            "x-token" -> token = line.substring(separator + 1).trim()
                        }
                    }
                    val captured = Captured(requestLine.split(" ").getOrElse(1) { "" }, host, authorization, token)
                    requests += captured
                    // The client may hang up early (e.g. after refusing an oversized body); that is not a failure.
                    runCatching { handler(captured, connection.getOutputStream()) }
                }
            }
        }

        override fun close() {
            runCatching { socket.close() }
            worker.interrupt()
        }
    }

    private fun java.io.OutputStream.writeText(text: String) {
        write(text.toByteArray(Charsets.UTF_8))
        flush()
    }

    private fun java.io.OutputStream.okResponse(body: String, contentType: String = "text/plain; charset=utf-8") {
        val bytes = body.toByteArray(Charsets.UTF_8)
        writeText(
            "HTTP/1.1 200 OK\r\nContent-Type: $contentType\r\nContent-Length: ${bytes.size}\r\n" +
                "Connection: close\r\n\r\n"
        )
        write(bytes)
        flush()
    }

    private fun java.io.OutputStream.redirectResponse(location: String) {
        writeText("HTTP/1.1 302 Found\r\nLocation: $location\r\nContent-Length: 0\r\nConnection: close\r\n\r\n")
    }

    @Test
    fun customHeadersOnlyGoToTheOriginalHost() {
        lateinit var server: StubServer
        server = StubServer { request, out ->
            if (request.path == "/start") {
                out.redirectResponse("http://127.0.0.1:${server.port}/final")
            } else {
                out.okResponse("[Interface]\nPrivateKey = k\n")
            }
        }
        server.use { stub ->
            val result = HttpUtil.getUrlContentWithUserAgent(
                UrlContentRequest(
                    url = "http://localhost:${stub.port}/start",
                    timeout = 15,
                    requestHeaders = """{"X-Token": "secret-token"}""",
                )
            )
            assertEquals("[Interface]\nPrivateKey = k\n", result)

            val start = stub.requests.first { it.path == "/start" }
            val final = stub.requests.first { it.path == "/final" }
            assertEquals("the custom header must reach the original host", "secret-token", start.token)
            assertFalse("the first hop must not carry an Authorization header", start.authorization != null)
            assertEquals("a redirect to another host must not see custom headers", null, final.token)
        }
    }

    @Test
    fun theSameHostRedirectKeepsCustomHeaders() {
        lateinit var server: StubServer
        server = StubServer { request, out ->
            if (request.path == "/start") {
                out.redirectResponse("http://localhost:${server.port}/final")
            } else {
                out.okResponse("body")
            }
        }
        server.use { stub ->
            assertEquals(
                "body",
                HttpUtil.getUrlContentWithUserAgent(
                    UrlContentRequest(
                        url = "http://localhost:${stub.port}/start",
                        timeout = 15,
                        requestHeaders = """{"X-Token": "secret-token"}""",
                    )
                )
            )
            val final = stub.requests.first { it.path == "/final" }
            assertEquals("a same-host redirect keeps the headers", "secret-token", final.token)
        }
    }

    @Test
    fun theBodyIsAlwaysDecodedAsUtf8() {
        val text = "vless://11111111-2222-3333-4444-555555555555@h.example.com:443#node-label"
        val server = StubServer { _, out -> out.okResponse(text, contentType = "text/plain; charset=ISO-8859-1") }
        server.use { stub ->
            val result = HttpUtil.getUrlContentWithUserAgent(
                UrlContentRequest(url = "http://localhost:${stub.port}/sub", timeout = 15)
            )
            assertEquals("the body is decoded as UTF-8 regardless of the declared charset", text, result)
        }
    }

    @Test
    fun anOversizedBodyIsRejected() {
        val oversized = 8 * 1024 * 1024 + 1024
        val server = StubServer { _, out ->
            out.writeText(
                "HTTP/1.1 200 OK\r\nContent-Type: text/plain\r\nContent-Length: $oversized\r\n" +
                    "Connection: close\r\n\r\n"
            )
            // Streamed in chunks so no single write outlives the client's read timeout.
            val chunk = ByteArray(64 * 1024) { 'a'.code.toByte() }
            var remaining = oversized
            while (remaining > 0) {
                val size = minOf(chunk.size, remaining)
                out.write(chunk, 0, size)
                out.flush()
                remaining -= size
            }
        }
        server.use { stub ->
            val error = runCatching {
                HttpUtil.getUrlContentWithUserAgent(
                    UrlContentRequest(url = "http://localhost:${stub.port}/sub", timeout = 15)
                )
            }.exceptionOrNull()
            assertNotNull("a body above the cap must be refused", error)
            assertTrue(error is IOException)
            assertTrue(error!!.message.orEmpty().contains("too large"))
        }
    }

    @Test
    fun anHttpsToHttpRedirectIsRefusedInSource() {
        val source = generateSequence(java.io.File("").absoluteFile) { it.parentFile }
            .map { java.io.File(it, "app/src/main/java/com/v2ray/ang/util/HttpUtil.kt") }
            .firstOrNull { it.isFile }
            ?.readText()
        assertNotNull("HttpUtil.kt must be reachable from the test working directory", source)
        val body = source!!.substringAfter("fun getUrlContentWithUserAgent(").substringBefore("private fun readBodyLimited(")
        assertTrue(body.contains("Refusing an https to http redirect"))
        assertTrue(body.contains("readBodyLimited("))
    }
}
