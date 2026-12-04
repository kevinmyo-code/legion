package com.kevin.legion.service.cascade

import okhttp3.OkHttpClient
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.ServerSocket
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

/** [GeminiPrewarm] against a local socket: one keyless HEAD, and a failure that only logs. */
class GeminiPrewarmTest {
    private val sockets = CopyOnWriteArrayList<ServerSocket>()
    private val client = OkHttpClient.Builder().connectTimeout(2, TimeUnit.SECONDS).build()

    @After
    fun stop() {
        sockets.forEach { runCatching { it.close() } }
    }

    /** Answers every request 404 with no body; the request heads land in [heads]. */
    private fun serve(heads: MutableList<String>): String {
        val server = ServerSocket(0).also { sockets.add(it) }
        thread(isDaemon = true) {
            while (!server.isClosed) {
                val c = runCatching { server.accept() }.getOrNull() ?: break
                c.use { socket ->
                    val reader = socket.getInputStream().bufferedReader()
                    generateSequence { reader.readLine() }.takeWhile { it.isNotEmpty() }.forEach { heads.add(it) }
                    socket.getOutputStream().write("HTTP/1.1 404 Not Found\r\nContent-Length: 0\r\n\r\n".toByteArray())
                    socket.getOutputStream().flush()
                }
            }
        }
        return "http://127.0.0.1:${server.localPort}/"
    }

    /** A port nothing listens on: the socket is opened for its number, then closed. */
    private fun closedPort(): String {
        val port = ServerSocket(0).use { it.localPort }
        return "http://127.0.0.1:$port/"
    }

    @Test
    fun `a host that refuses the connection fails silently, one log token`() {
        val logged = CopyOnWriteArrayList<String>()
        val done = CountDownLatch(1)
        val warm = GeminiPrewarm(
            client = client,
            url = closedPort(),
            log = {
                logged.add(it)
                done.countDown()
            },
        )
        assertTrue(warm.warm("turn"))
        assertTrue(done.await(5, TimeUnit.SECONDS))
        assertEquals(1, logged.size)
        assertTrue(logged[0], logged[0].startsWith("gemini_prewarm failed="))
        assertTrue(logged[0].endsWith("reason=turn"))
    }

    @Test
    fun `an unparseable url fails silently too`() {
        val logged = CopyOnWriteArrayList<String>()
        val warm = GeminiPrewarm(client = client, url = "not a url", log = { logged.add(it) })
        assertTrue(warm.warm("open"))
        assertEquals(1, logged.size)
        assertTrue(logged[0].startsWith("gemini_prewarm failed="))
    }

    @Test
    fun `one HEAD to the root, with no key, and its time logged`() {
        val heads = CopyOnWriteArrayList<String>()
        val logged = CopyOnWriteArrayList<String>()
        val done = CountDownLatch(1)
        val warm = GeminiPrewarm(
            client = client,
            url = serve(heads),
            log = {
                logged.add(it)
                done.countDown()
            },
        )
        assertTrue(warm.warm("open"))
        assertTrue(done.await(5, TimeUnit.SECONDS))
        assertEquals("HEAD / HTTP/1.1", heads.first())
        assertFalse(heads.any { it.startsWith("x-goog-api-key", ignoreCase = true) })
        assertTrue(logged[0], Regex("gemini_prewarm ms=\\d+ proto=http/1.1 reason=open").matches(logged[0]))
    }

    @Test
    fun `a second warm inside the gap sends nothing, one after it does`() {
        var clock = 1_000L
        val warm = GeminiPrewarm(client = client, url = closedPort(), log = {}, now = { clock }, minGapMs = 60_000)
        assertTrue(warm.warm("open"))
        clock += 59_999
        assertFalse(warm.warm("turn"))
        clock += 1
        assertTrue(warm.warm("turn"))
    }
}
