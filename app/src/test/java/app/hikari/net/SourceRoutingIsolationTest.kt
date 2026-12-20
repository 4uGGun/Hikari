package app.hikari.net

import mockwebserver3.Dispatcher
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import mockwebserver3.RecordedRequest
import okhttp3.Call
import okhttp3.Callback
import okhttp3.EventListener
import okhttp3.HttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.Closeable
import java.io.DataInputStream
import java.io.IOException
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.UnknownHostException
import java.util.concurrent.CompletableFuture
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference

/**
 * Real HTTP exchanges through the production binding, not tests of which enum it returns.
 * The loopback SOCKS endpoint only knows how to forward the two names of this one fixture.
 * No VPN configuration, external DNS, real account, provider or listening public interface.
 */
class SourceRoutingIsolationTest {
    @Test
    fun identicalUrlsAndCrossHostRedirectsUseEachSourcesOwnRoute() = fixture { server, socks ->
        val prefs = AtomicReference(include(A))
        val lookups = ConcurrentLinkedQueue<String>()
        val base = baseClient(lookups)
        val a = SourceRouteBinding(prefs::get, { socks.port }, A).bind(base)
        val b = SourceRouteBinding(prefs::get, { socks.port }, B).bind(base)
        val global = SourceRouteBinding(prefs::get, { socks.port }, null).bind(base)
        val request = Request.Builder().url(server.originUrl()).build()

        assertEquals("synthetic video", a.body(request))
        assertEquals(listOf(ORIGIN, CDN), socks.targets.toList())
        assertTrue("SOCKS must resolve media hosts remotely", lookups.isEmpty())

        assertEquals("synthetic video", b.body(request))
        assertEquals(listOf(ORIGIN, CDN), socks.targets.toList())
        assertEquals(listOf(ORIGIN, CDN), lookups.toList())

        // An explicitly unscoped request retains the existing app-wide setting.
        assertEquals("synthetic video", global.body(request))
        assertEquals(listOf(ORIGIN, CDN, ORIGIN, CDN), socks.targets.toList())

        repeat(3) {
            assertEquals("/episode", server.noRoutingMarker().target)
            assertEquals("/video", server.noRoutingMarker().target)
        }
    }

    @Test
    fun concurrentPictureAndDonorRequestsKeepTheirRouteOnOkHttpWorkers() = fixture { server, socks ->
        val lookups = ConcurrentLinkedQueue<String>()
        val base = baseClient(lookups)
        val picture = SourceRouteBinding({ include(A) }, { socks.port }, A).bind(base).newBuilder().build()
        val dub = SourceRouteBinding({ include(A) }, { socks.port }, B).bind(base).newBuilder().build()
        val request = Request.Builder().url(server.originUrl()).header("Range", "bytes=0-127").build()
        val pictureRead = picture.enqueueBody(request)
        val donorRead = dub.enqueueBody(request)
        assertEquals("synthetic video", pictureRead.get(6, TimeUnit.SECONDS))
        assertEquals("synthetic video", donorRead.get(6, TimeUnit.SECONDS))
        assertEquals(listOf(ORIGIN, CDN), socks.targets.toList())
        assertEquals(listOf(ORIGIN, CDN), lookups.toList())
        repeat(4) { assertEquals("bytes=0-127", server.noRoutingMarker().headers["Range"]) }
    }

    @Test
    fun switchingFromIncludeToExcludeAndAllChangesTheSameClients() = fixture { server, socks ->
        val prefs = AtomicReference(include(A))
        val lookups = ConcurrentLinkedQueue<String>()
        val base = baseClient(lookups)
        val a = SourceRouteBinding(prefs::get, { socks.port }, A).bind(base)
        val b = SourceRouteBinding(prefs::get, { socks.port }, B).bind(base)
        val request = Request.Builder().url(server.originUrl()).build()

        a.body(request)
        b.body(request)
        assertEquals(2, socks.targets.size)
        assertEquals(2, lookups.size)

        prefs.set(prefs.get().copy(tunnelSourceMode = TunnelSourceMode.EXCLUDE))
        a.body(request)
        assertEquals(2, socks.targets.size)
        assertEquals(4, lookups.size)
        b.body(request)
        assertEquals(4, socks.targets.size)
        assertEquals(4, lookups.size)

        prefs.set(prefs.get().copy(tunnelSourceMode = TunnelSourceMode.ALL))
        a.body(request)
        b.body(request)
        assertEquals(8, socks.targets.size)
        assertEquals(4, lookups.size)
        assertEquals(12, server.requestCount)
    }

    @Test
    fun selectedSourceCannotUseWarmDirectRouteOrResolveTargetWithoutTunnel() = fixture(keepAlive = true) { server, socks ->
        val prefs = AtomicReference(include(B))
        val port = AtomicReference<Int?>(socks.port)
        val lookups = ConcurrentLinkedQueue<String>()
        val base = baseClient(lookups)
        val a = SourceRouteBinding(prefs::get, port::get, A).bind(base)
        val b = SourceRouteBinding(prefs::get, port::get, B).bind(base)
        val request = Request.Builder().url(server.originUrl()).build()
        a.body(request)
        assertEquals(2, server.requestCount)
        assertEquals(listOf(ORIGIN, CDN), lookups.toList())

        // Keep the using code's client; switching source policy must not reuse a warmed direct route.
        prefs.set(include(A))
        port.set(null)
        assertThrows(IOException::class.java) { a.body(request) }
        assertEquals(2, server.requestCount)
        assertEquals(listOf(ORIGIN, CDN), lookups.toList())
        assertTrue(socks.targets.isEmpty())
        assertEquals("synthetic video", b.body(request))
        assertEquals(4, server.requestCount)
    }

    @Test
    fun changingAnActiveCallsPolicyStopsItsRedirectAndFreshCallsUseNewRoute() {
        val responseEntered = CountDownLatch(1)
        val releaseRedirect = CountDownLatch(1)
        fixture(beforeRedirect = {
            responseEntered.countDown()
            check(releaseRedirect.await(5, TimeUnit.SECONDS)) { "test did not release its response" }
        }) { server, socks ->
            val prefs = AtomicReference(include(B))
            val lookups = ConcurrentLinkedQueue<String>()
            val client = SourceRouteBinding(prefs::get, { socks.port }, A).bind(baseClient(lookups))
            val request = Request.Builder().url(server.originUrl()).build()
            val worker = Executors.newSingleThreadExecutor()
            try {
                val inFlight = worker.submit<Boolean> {
                    try {
                        client.body(request)
                        false
                    } catch (_: IOException) {
                        true
                    }
                }
                assertTrue(responseEntered.await(5, TimeUnit.SECONDS))
                prefs.set(include(A))
                releaseRedirect.countDown()
                assertTrue("A call started before the route change must not continue with another route",
                    inFlight.get(5, TimeUnit.SECONDS))
                assertEquals(1, server.requestCount)
                assertEquals(listOf(ORIGIN), lookups.toList())
                assertTrue(socks.targets.isEmpty())

                assertEquals("synthetic video", client.body(request))
                assertEquals(3, server.requestCount)
                assertEquals(listOf(ORIGIN), lookups.toList())
                assertEquals(listOf(ORIGIN, CDN), socks.targets.toList())
            } finally {
                releaseRedirect.countDown()
                worker.shutdownNow()
            }
        }
    }

    @Test
    fun policyFlipAtRedirectProxySelectionDoesNotRetryInsideTheRoutePlanner() = fixture { server, socks ->
        val prefs = AtomicReference(include(B))
        val lookups = ConcurrentLinkedQueue<String>()
        val redirectSelections = AtomicInteger()
        val base = baseClient(lookups).newBuilder()
            .callTimeout(3, TimeUnit.SECONDS)
            .eventListener(object : EventListener() {
                override fun proxySelectStart(call: Call, url: HttpUrl) {
                    if (url.host == CDN && redirectSelections.incrementAndGet() == 1) prefs.set(include(A))
                }
            })
            .build()
        val client = SourceRouteBinding(prefs::get, { socks.port }, A).bind(base)
        assertThrows(IOException::class.java) {
            client.body(Request.Builder().url(server.originUrl()).build())
        }
        assertEquals("Stale selector must cancel, not spin until the call timeout", 1, redirectSelections.get())
        assertEquals(1, server.requestCount)
        assertEquals(listOf(ORIGIN), lookups.toList())
        assertTrue(socks.targets.isEmpty())
    }

    @Test
    fun selectedSourceRejectsUnroutableAndLocalHostBeforeDnsOrHttp() = fixture { server, socks ->
        val lookups = ConcurrentLinkedQueue<String>()
        val client = SourceRouteBinding({ include(A) }, { socks.port }, A).bind(baseClient(lookups))
        for (host in listOf("127.0.0.1", "invalid_host.example.test")) {
            val request = Request.Builder().url(server.url("/video").newBuilder().host(host).build()).build()
            assertThrows(IOException::class.java) { client.body(request) }
        }
        assertEquals(0, server.requestCount)
        assertEquals(emptyList<String>(), lookups.toList())
        assertTrue(socks.targets.isEmpty())
    }

    @Test
    fun uriRejectedOnRedirectNeverFallsBackToLocalDns() = fixture(redirectHost = "invalid_host.example.test") { server, socks ->
        val lookups = ConcurrentLinkedQueue<String>()
        val client = SourceRouteBinding({ include(A) }, { socks.port }, A).bind(baseClient(lookups))
        assertThrows(IOException::class.java) {
            client.body(Request.Builder().url(server.originUrl()).build())
        }
        assertEquals(1, server.requestCount)
        assertTrue("An unrepresentable redirect cannot trigger target lookups", lookups.isEmpty())
        assertEquals(listOf(ORIGIN), socks.targets.toList())
    }

    @Test
    fun anAuxiliaryClientCloneAlsoStopsAResponseWhenItsBindingIsRetired() = fixture { server, socks ->
        val prefs = AtomicReference(include(A))
        val lookups = ConcurrentLinkedQueue<String>()
        val binding = SourceRouteBinding(prefs::get, { socks.port }, A)
        // The frame capture transport creates its own derived client/dispatcher.
        val wideCapture = binding.bind(baseClient(lookups)).newBuilder()
            .dispatcher(okhttp3.Dispatcher())
            .readTimeout(3, TimeUnit.SECONDS)
            .build()
        val request = Request.Builder().url(server.originUrl()).build()
        wideCapture.newCall(request).execute().use { alreadyOpen ->
            assertEquals(200, alreadyOpen.code)
            assertEquals(listOf(ORIGIN, CDN), socks.targets.toList())
            assertTrue(lookups.isEmpty())
            prefs.set(include(B))
            binding.invalidate()
            assertThrows(IOException::class.java) { alreadyOpen.body.string() }
        }
        assertEquals("synthetic video", wideCapture.body(request))
        assertEquals(listOf(ORIGIN, CDN), lookups.toList())
        assertEquals(listOf(ORIGIN, CDN), socks.targets.toList())
    }

    @Test
    fun effectiveSystemVpnPolicyDoesNotUseTheAppsLocalTunnel() = fixture { server, socks ->
        val lookups = ConcurrentLinkedQueue<String>()
        val client = SourceRouteBinding(
            { include(A).forSystemVpn(active = true) }, { socks.port }, A,
        ).bind(baseClient(lookups))
        assertEquals("synthetic video", client.body(Request.Builder().url(server.originUrl()).build()))
        assertEquals(listOf(ORIGIN, CDN), lookups.toList())
        assertTrue(socks.targets.isEmpty())
    }

    private fun include(id: Long) = NetSettings(
        tunnel = true,
        tunnelConfig = "non-empty fixture; not a WireGuard configuration",
        tunnelSourceMode = TunnelSourceMode.INCLUDE,
        tunnelSourceIds = setOf(id),
    )

    private fun baseClient(lookups: ConcurrentLinkedQueue<String>) = OkHttpClient.Builder()
        .dns { hostname ->
            lookups.add(hostname)
            if (hostname !in HOSTS) throw UnknownHostException("not a fixture host")
            listOf(LOOPBACK)
        }
        .connectTimeout(2, TimeUnit.SECONDS)
        .readTimeout(5, TimeUnit.SECONDS)
        .callTimeout(8, TimeUnit.SECONDS)
        .build()

    private fun MockWebServer.originUrl() = url("/episode").newBuilder().host(ORIGIN).build()

    private fun MockWebServer.noRoutingMarker(): RecordedRequest {
        val req = checkNotNull(takeRequest(2, TimeUnit.SECONDS))
        assertNull(req.headers["X-Hikari-Source"])
        assertNull(req.headers["Proxy-Authorization"])
        return req
    }

    private fun OkHttpClient.body(request: Request) = newCall(request).execute().use {
        assertEquals(200, it.code)
        it.body.string()
    }

    private fun OkHttpClient.enqueueBody(request: Request): CompletableFuture<String> {
        val result = CompletableFuture<String>()
        newCall(request).enqueue(object : Callback {
            override fun onFailure(call: Call, e: IOException) { result.completeExceptionally(e) }
            override fun onResponse(call: Call, response: Response) {
                try {
                    response.use {
                        assertEquals(200, it.code)
                        result.complete(it.body.string())
                    }
                } catch (e: Throwable) {
                    result.completeExceptionally(e)
                }
            }
        })
        return result
    }

    private fun fixture(
        keepAlive: Boolean = false,
        redirectHost: String = CDN,
        beforeRedirect: () -> Unit = {},
        test: (MockWebServer, LocalSocks) -> Unit,
    ) {
        MockWebServer().use { server ->
            server.dispatcher = object : Dispatcher() {
                override fun dispatch(request: RecordedRequest): MockResponse {
                    val response = MockResponse.Builder()
                    if (!keepAlive) response.addHeader("Connection", "close")
                    return when (request.target) {
                        "/episode" -> {
                            beforeRedirect()
                            response.code(302).addHeader("Location", server.url("/video")
                                .newBuilder().host(redirectHost).build()).build()
                        }
                        "/video" -> response.code(200).body("synthetic video").build()
                        else -> response.code(404).build()
                    }
                }
            }
            server.start(LOOPBACK, 0)
            LocalSocks(server.port).use { proxy -> test(server, proxy) }
        }
    }

    /**
     * Minimal no-auth TCP fixture. Even a bad production request cannot make it resolve names
     * or connect externally: destination must be one of HOSTS and exactly the fixture port.
     */
    private class LocalSocks(private val fixturePort: Int) : Closeable {
        private val listener = ServerSocket(0, 8, LOOPBACK)
        private val sockets = ConcurrentHashMap.newKeySet<Socket>()
        private val workers = Executors.newCachedThreadPool { r ->
            Thread(r, "source-route-socks-fixture").also { it.isDaemon = true }
        }
        val port get() = listener.localPort
        val targets = ConcurrentLinkedQueue<String>()

        init {
            workers.execute {
                while (!listener.isClosed) {
                    val incoming = try { listener.accept() } catch (_: IOException) { break }
                    sockets.add(incoming)
                    workers.execute {
                        try {
                            incoming.use(::forward)
                        } catch (_: IOException) {
                            // Network closed or a deliberately refused destination.
                        } finally {
                            sockets.remove(incoming)
                        }
                    }
                }
            }
        }

        private fun forward(incoming: Socket) {
            incoming.soTimeout = 5_000
            val input = DataInputStream(incoming.getInputStream())
            val output = incoming.getOutputStream()
            if (input.readUnsignedByte() != 5) throw IOException("expected fixture SOCKS5")
            if (0.toByte() !in input.bytes(input.readUnsignedByte())) throw IOException("expected fixture no-auth")
            output.write(byteArrayOf(5, 0))
            output.flush()
            if (input.readUnsignedByte() != 5 || input.readUnsignedByte() != 1 || input.readUnsignedByte() != 0 ||
                input.readUnsignedByte() != 3) throw IOException("expected a domain SOCKS5 CONNECT")
            val host = input.bytes(input.readUnsignedByte()).toString(Charsets.US_ASCII)
            val requestedPort = input.readUnsignedShort()
            if (host !in HOSTS || requestedPort != fixturePort) throw IOException("not the fixture")
            Socket().use { upstream ->
                upstream.connect(InetSocketAddress(LOOPBACK, fixturePort), 2_000)
                upstream.soTimeout = 5_000
                targets.add(host)
                output.write(byteArrayOf(5, 0, 0, 1, 127, 0, 0, 1, 0, 0))
                output.flush()
                workers.execute {
                    try {
                        input.copyTo(upstream.getOutputStream())
                        upstream.shutdownOutput()
                    } catch (_: IOException) {
                        // Closing the fixture ends both directions.
                    }
                }
                upstream.getInputStream().copyTo(output)
                output.flush()
            }
        }

        private fun DataInputStream.bytes(size: Int) = ByteArray(size).also { readFully(it) }

        override fun close() {
            listener.close()
            sockets.forEach { runCatching { it.close() } }
            workers.shutdownNow()
        }
    }

    private companion object {
        const val A = 101L
        const val B = 202L
        const val ORIGIN = "episode.example.test"
        const val CDN = "shared-cdn.example.test"
        val HOSTS = setOf(ORIGIN, CDN)
        val LOOPBACK: InetAddress = InetAddress.getByAddress(byteArrayOf(127, 0, 0, 1))
    }
}
