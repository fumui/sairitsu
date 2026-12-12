package my.fumui.sairitsu.data

import okhttp3.Protocol
import okhttp3.Request
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.InputStream
import java.io.OutputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

/**
 * A pooled HTTP/2 connection whose path goes silent (no FIN, no RST: a dropped NAT or Wi-Fi mapping) must not hang the
 * next request until its read timeout. Seen on device: a level's first CDN download waited the full 90 s.
 */
class HttpClientsTest {
    private val server = MockWebServer()
    private lateinit var proxy: SilencingProxy

    @Before
    fun setUp() {
        server.protocols = listOf(Protocol.H2_PRIOR_KNOWLEDGE)
        server.start()
        proxy = SilencingProxy(server.port)
    }

    @After
    fun tearDown() {
        proxy.close()
        server.shutdown()
    }

    @Test
    fun aSilentlyDroppedPooledConnectionIsNotReused() {
        val client = httpClientBuilder(pingIntervalMs = 200)
            .protocols(listOf(Protocol.H2_PRIOR_KNOWLEDGE))
            .readTimeout(5, TimeUnit.SECONDS)
            .build()
        server.enqueue(MockResponse().setBody("first"))
        server.enqueue(MockResponse().setBody("second"))
        val url = "http://127.0.0.1:${proxy.port}/file"

        client.newCall(Request.Builder().url(url).build()).execute().use { assertEquals("first", it.body!!.string()) }
        proxy.silenceOpenConnections()
        Thread.sleep(1_000) // idle, as during a play

        val start = System.nanoTime()
        val body = client.newCall(Request.Builder().url(url).build()).execute().use { it.body!!.string() }
        val ms = (System.nanoTime() - start) / 1_000_000
        assertEquals("second", body)
        assertTrue("second request took $ms ms", ms < 2_000)
    }

    /** Relays TCP to a local port; [silenceOpenConnections] makes the connections open so far swallow every byte. */
    private class SilencingProxy(private val target: Int) : AutoCloseable {
        private val listener = ServerSocket(0, 50, InetAddress.getLoopbackAddress())
        private val links = CopyOnWriteArrayList<Link>()
        val port: Int get() = listener.localPort

        private class Link(val sockets: List<Socket>) {
            @Volatile var silent = false
        }

        init {
            thread(isDaemon = true) {
                while (!listener.isClosed) {
                    val inbound = try { listener.accept() } catch (_: Exception) { break }
                    val outbound = Socket(InetAddress.getLoopbackAddress(), target)
                    val link = Link(listOf(inbound, outbound))
                    links += link
                    pump(inbound.getInputStream(), outbound.getOutputStream(), link)
                    pump(outbound.getInputStream(), inbound.getOutputStream(), link)
                }
            }
        }

        private fun pump(from: InputStream, to: OutputStream, link: Link) = thread(isDaemon = true) {
            val buffer = ByteArray(16 * 1024)
            try {
                while (true) {
                    val n = from.read(buffer)
                    if (n < 0) break
                    if (!link.silent) {
                        to.write(buffer, 0, n)
                        to.flush()
                    }
                }
            } catch (_: Exception) {
            }
        }

        fun silenceOpenConnections() = links.forEach { it.silent = true }

        override fun close() {
            listener.close()
            links.forEach { link -> link.sockets.forEach { runCatching { it.close() } } }
        }
    }
}
