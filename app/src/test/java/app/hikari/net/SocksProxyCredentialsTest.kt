package app.hikari.net

import org.junit.Assert.*
import org.junit.Test
import java.io.DataInputStream
import java.net.Authenticator
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Proxy
import java.net.Socket
import java.net.ServerSocket
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference

class SocksProxyCredentialsTest {
    private val loopback = InetAddress.getByAddress(byteArrayOf(127, 0, 0, 1))

    @Test
    fun legacySocksCallbackTakesOnlyConfiguredHostPortAndProtocolAndHonorsVpn() = withAuthenticator {
        val prefs = AtomicReference(settings("proxy.fixture.invalid", 17_171))
        val activeAwg = AtomicReference<Int?>(null)
        AppProxyAuthenticator.installSocks(prefs::get, activeAwg::get)

        // This is the six-argument callback used by Android libcore SocksSocketImpl.
        // Authenticator labels it SERVER, not PROXY, for compatibility.
        fun poll(host: String, port: Int, protocol: String) =
            Authenticator.requestPasswordAuthentication(host, null, port, protocol, "Synthetic", null)

        val normal = checkNotNull(poll("PROXY.FIXTURE.INVALID", 17_171, "SOCKS5"))
        assertEquals(USER, normal.userName)
        assertArrayEquals(PASS.toCharArray(), normal.password)
        assertNull(poll("other.fixture.invalid", 17_171, "SOCKS5"))
        assertNull(poll("proxy.fixture.invalid", 17_172, "SOCKS5"))
        assertNull(poll("proxy.fixture.invalid", 17_171, "https"))
        assertNull(Authenticator.requestPasswordAuthentication("proxy.fixture.invalid", null, 17_171,
            "http", "Synthetic", "Basic", null, Authenticator.RequestorType.PROXY))

        prefs.set(settings("[::1]", 17_171))
        assertEquals(USER, poll("::1", 17_171, "SOCKS5")?.userName)
        assertEquals(USER, poll("[::1]", 17_171, "SOCKS5")?.userName)

        prefs.set(settings("127.0.0.1", 17_171).copy(tunnel = true, tunnelConfig = "fixture"))
        activeAwg.set(17_171)
        assertNull(poll("127.0.0.1", 17_171, "SOCKS5"))
        activeAwg.set(17_172)
        assertEquals(USER, poll("127.0.0.1", 17_171, "SOCKS5")?.userName)

        prefs.set(prefs.get().forSystemVpn(true))
        assertNull(poll("127.0.0.1", 17_171, "SOCKS5"))
    }

    @Test
    fun authenticatedLoopbackSocksServesTheExcludedSourceWithTunnelConfiguredAndWithoutIt() = withAuthenticator {
        ServerSocket(0, 4, loopback).use { server ->
            server.soTimeout = 5_000
            val prefs = AtomicReference(settings("127.0.0.1", server.localPort).copy(
                tunnel = true, tunnelConfig = "fixture", tunnelSourceMode = TunnelSourceMode.INCLUDE,
                tunnelSourceIds = setOf(11L),
            ))
            // No AWG listener: the excluded source must not look up or try it.
            AppProxyAuthenticator.installSocks(prefs::get)
            fun fetchFixture(): String {
                val route = AppProxySelector.routeProxy("episode.fixture.invalid", prefs.get().forSourceRoute(12L), null)
                assertEquals(Proxy.Type.SOCKS, route.type())
                return Socket(route).use { socket ->
                    socket.soTimeout = 3_000
                    socket.connect(InetSocketAddress.createUnresolved("episode.fixture.invalid", 80), 3_000)
                    socket.getOutputStream().write(
                        "GET /episode HTTP/1.1\r\nHost: episode.fixture.invalid\r\nConnection: close\r\n\r\n".toByteArray(),
                    )
                    val response = socket.getInputStream().bufferedReader(Charsets.US_ASCII)
                    assertEquals("HTTP/1.1 200 OK", response.readLine())
                    while (checkNotNull(response.readLine()).isNotEmpty()) Unit
                    response.readText()
                }
            }
            val worker = Executors.newSingleThreadExecutor()
            val handled = worker.submit {
                repeat(2) { serveOne(server) }
            }
            try {
                assertEquals("ok", fetchFixture())
                prefs.set(prefs.get().copy(tunnel = false))
                assertEquals("ok", fetchFixture())
                handled.get(5, TimeUnit.SECONDS)
            } finally {
                worker.shutdownNow()
            }
        }
    }

    private fun serveOne(server: ServerSocket) {
        server.accept().use { socket ->
            socket.soTimeout = 3_000
            val input = DataInputStream(socket.getInputStream().buffered())
            val output = socket.getOutputStream()
            fun readText(size: Int): String = ByteArray(size).also(input::readFully).toString(Charsets.ISO_8859_1)
            assertEquals(5, input.readUnsignedByte())
            val methods = ByteArray(input.readUnsignedByte()).also(input::readFully)
            assertTrue(methods.contains(2))
            output.write(byteArrayOf(5, 2))
            output.flush()
            assertEquals(1, input.readUnsignedByte())
            assertTrue("Unexpected synthetic username", USER == readText(input.readUnsignedByte()))
            assertTrue("Unexpected synthetic password", PASS == readText(input.readUnsignedByte()))
            output.write(byteArrayOf(1, 0))
            output.flush()
            assertEquals(5, input.readUnsignedByte())
            assertEquals(1, input.readUnsignedByte())
            assertEquals(0, input.readUnsignedByte())
            assertEquals(3, input.readUnsignedByte())
            assertEquals("episode.fixture.invalid", readText(input.readUnsignedByte()))
            assertEquals(80, input.readUnsignedShort())
            output.write(byteArrayOf(5, 0, 0, 1, 127, 0, 0, 1, 0, 0))
            output.flush()
            val lines = input.bufferedReader(Charsets.US_ASCII)
            assertEquals("GET /episode HTTP/1.1", lines.readLine())
            while (true) {
                val header = checkNotNull(lines.readLine())
                if (header.isEmpty()) break
                assertFalse(header.startsWith("Proxy-Authorization:", ignoreCase = true))
                assertFalse(header.startsWith("Authorization:", ignoreCase = true))
            }
            output.write("HTTP/1.1 200 OK\r\nContent-Length: 2\r\nConnection: close\r\n\r\nok".toByteArray(Charsets.US_ASCII))
            output.flush()
        }
    }

    private fun settings(host: String, port: Int) = NetSettings(
        proxy = ProxyKind.SOCKS5, proxyHost = host, proxyPort = port, proxyUser = USER, proxyPassword = PASS,
    )

    private inline fun withAuthenticator(block: () -> Unit) {
        val before = Authenticator::class.java.getMethod("getDefault").invoke(null) as Authenticator?
        try { block() } finally { Authenticator.setDefault(before) }
    }

    private companion object {
        const val USER = "synthetic-proxy-user"
        const val PASS = "synthetic-proxy-pass"
    }
}
