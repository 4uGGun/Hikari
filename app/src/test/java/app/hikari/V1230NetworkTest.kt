package app.hikari

import app.hikari.net.AppProxySelector
import app.hikari.net.DnsProvider
import app.hikari.net.NetCheck
import app.hikari.net.NetSettings
import app.hikari.net.ProxyKind
import app.hikari.net.Warp
import app.hikari.net.WgConfig
import app.hikari.ui.settings.routeText
import app.hikari.ui.settings.tunnelText
import app.hikari.net.TunnelState
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import okhttp3.OkHttpClient
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File
import java.net.InetSocketAddress
import java.net.Proxy
import java.util.concurrent.TimeUnit

/** «Настройки → Сеть»: the tunnel configuration, WARP, the proxy and the DNS settings. */
class V1230NetworkTest {
    private val privateKey = "yAnz5TF+lXXJte14tji3zlMNq+hd2rYUIgJBgB3fBmk="
    private val serverKey = "bmXOC+F1FxEMF9dyiK2H5/1SUtzH0JuVo51h2wPfgyo="

    private val warpAnswer = """
        {"config":{"client_id":"q2LU","peers":[{"public_key":"$serverKey","endpoint":{"v4":"162.159.192.6:0",
         "v6":"[2606:4700:d0::a29f:c006]:0","host":"engage.cloudflareclient.com:2408","ports":[2408,500,1701,4500]}}],
         "interface":{"addresses":{"v4":"172.16.0.2","v6":"2606:4700:110:8b41:7fb3:873d:1c54:6ee7"}}}}
    """.trimIndent()

    @Test
    fun warpAnswerBecomesAnAmneziaConfig() {
        val conf = Warp.config(warpAnswer, privateKey)
        val wg = WgConfig.parse(conf)
        assertEquals(listOf("172.16.0.2/32", "2606:4700:110:8b41:7fb3:873d:1c54:6ee7/128"), wg.addresses)
        assertEquals(listOf("jc" to "4", "jmin" to "40", "jmax" to "70"), wg.amnezia)
        val peer = wg.peers.single()
        // The address, not the name: nothing to resolve where DNS is tampered with.
        assertEquals("162.159.192.6:2408", peer.endpoint)
        assertEquals(25, peer.keepalive)
        assertEquals(1280, wg.mtu)
    }

    @Test
    fun parsesAmneziaConfigAndWritesTheDevice() {
        val wg = WgConfig.parse(
            """
            [Interface]
            PrivateKey = $privateKey
            Address = 10.8.1.3/32
            DNS = 1.1.1.1, 8.8.8.8, home.lan
            Jc = 5
            Jmin = 10
            Jmax = 50
            S1 = 52
            S2 = 18
            H1 = 1806224585
            I1 = <b 0xc2000000011419fa>
            # a comment
            [Peer]
            PublicKey = $serverKey
            PresharedKey = $privateKey
            AllowedIPs = 0.0.0.0/0
            Endpoint = vpn.example.org:51820
            """.trimIndent(),
        )
        assertTrue(wg.isAmnezia)
        // «home.lan» is a search domain, not a server.
        assertEquals(listOf("1.1.1.1", "8.8.8.8"), wg.dns)
        val uapi = wg.uapi { host -> if (host == "vpn.example.org") "203.0.113.7" else error(host) }
        val lines = uapi.lines()
        assertEquals("private_key=c809f3e5317e9575c9b5ed78b638b7ce530dabe85ddab614220241801ddf0669", lines[0])
        // Device keys before the first peer, as the UAPI wants.
        assertTrue(lines.indexOf("jc=5") in 1 until lines.indexOfFirst { it.startsWith("public_key=") })
        assertTrue("i1=<b 0xc2000000011419fa>" in lines)
        assertTrue("endpoint=203.0.113.7:51820" in lines)
        assertTrue(lines.any { it.startsWith("preshared_key=") })
        assertTrue("allowed_ip=0.0.0.0/0" in lines)
        // IPv6 endpoints are bracketed.
        val v6 = WgConfig.parse("[Interface]\nPrivateKey=$privateKey\nAddress=10.0.0.2/32\n[Peer]\nPublicKey=$serverKey\nEndpoint=[2606:4700::1]:2408\n")
        assertTrue("endpoint=[2606:4700::1]:2408" in v6.uapi { it }.lines())
        assertEquals(listOf("0.0.0.0/0", "::/0"), v6.peers.single().allowedIps)
    }

    @Test
    fun wrongConfigsSayWhatIsWrong() {
        fun error(text: String) = assertThrows(IllegalArgumentException::class.java) { WgConfig.parse(text) }.message
        assertEquals("Нет PrivateKey в [Interface]", error("[Interface]\nAddress=10.0.0.2/32\n[Peer]\nPublicKey=$serverKey\nEndpoint=1.2.3.4:5"))
        assertEquals("PrivateKey — не ключ WireGuard", error("[Interface]\nPrivateKey=abc\n"))
        assertEquals("Нет раздела [Peer]", error("[Interface]\nPrivateKey=$privateKey\nAddress=10.0.0.2/32\n"))
        assertEquals("Endpoint без порта: 1.2.3.4", error("[Interface]\nPrivateKey=$privateKey\nAddress=10.0.0.2/32\n[Peer]\nPublicKey=$serverKey\nEndpoint=1.2.3.4\n"))
    }

    @Test
    fun proxySelectorRoutes() {
        var settings = NetSettings()
        var port: Int? = 41000
        val selector = AppProxySelector({ settings }) { port }
        assertEquals(Proxy.NO_PROXY, selector.proxyFor("shikimori.rip"))
        settings = NetSettings(proxy = ProxyKind.HTTP, proxyHost = "proxy.example", proxyPort = 3128)
        val http = selector.proxyFor("shikimori.rip")
        assertEquals(Proxy.Type.HTTP, http.type())
        assertEquals("proxy.example", (http.address() as InetSocketAddress).hostString)
        // The tunnel wins over the proxy; the phone and the home network go straight.
        settings = settings.copy(tunnel = true, tunnelConfig = "x")
        val tunnel = selector.proxyFor("shikimori.rip")
        assertEquals(Proxy.Type.SOCKS, tunnel.type())
        assertEquals(41000, (tunnel.address() as InetSocketAddress).port)
        listOf("127.0.0.1", "localhost", "192.168.1.10", "10.0.0.5", "172.20.1.1", "[::1]", "nas.local").forEach {
            assertEquals(it, Proxy.NO_PROXY, selector.proxyFor(it))
        }
        assertFalse(AppProxySelector.isLocal("172.32.0.1"))
        // A tunnel that does not run: the requests fail rather than go around it.
        port = null
        assertEquals(9, (selector.proxyFor("shikimori.rip").address() as InetSocketAddress).port)
    }

    @Test
    fun settingsRoundTripAndTexts() {
        val json = Json { ignoreUnknownKeys = true }
        val s = NetSettings(dns = DnsProvider.CUSTOM, customDoh = "https://dns.comss.one/dns-query", tunnel = true, tunnelConfig = "c", tunnelName = "WARP")
        assertEquals(s, json.decodeFromString<NetSettings>(json.encodeToString(NetSettings.serializer(), s)))
        assertEquals("https://dns.comss.one/dns-query", s.dohUrl)
        assertNull(NetSettings(dns = DnsProvider.CUSTOM, customDoh = "dns.example").dohUrl)
        assertEquals("https://cloudflare-dns.com/dns-query", NetSettings(dns = DnsProvider.CLOUDFLARE).dohUrl)
        assertEquals("через туннель WARP", routeText(s, TunnelState.Running(1000)))
        assertEquals("напрямую · DNS Cloudflare", routeText(NetSettings(dns = DnsProvider.CLOUDFLARE), TunnelState.Off))
        assertEquals("WARP · подключено", tunnelText(s, TunnelState.Running(1000, handshakeAt = 990), now = 1000))
        assertEquals("WARP · ждёт ответа сервера…", tunnelText(s, TunnelState.Running(1000), now = 1000))
        assertEquals("через WARP", NetCheck.parse("ip=1.2.3.4\nloc=NL\nwarp=on\n")!!.text.substringAfterLast(" · "))
    }

    /**
     * The whole way, with the real tunnel program: a new WARP account, the tunnel, and OkHttp through its SOCKS5 as
     * the app goes. Needs the program for this computer and the internet: AWG_BINARY=/path/to/awgproxy.
     */
    @Test
    fun throughTheRealTunnel() = runBlocking {
        val binary = System.getenv("AWG_BINARY")?.let(::File)
        assumeTrue(binary != null && binary.canExecute())
        // AWG_CONF — a configuration of one's own («.conf»); without it a new WARP account.
        val conf = System.getenv("AWG_CONF")?.let { File(it).readText() } ?: run {
            val keys = ProcessBuilder(binary!!.path, "genkey").start().inputStream.bufferedReader().readLine().split(' ')
            Warp.register(OkHttpClient(), keys[0], keys[1])
        }
        val wg = WgConfig.parse(conf)
        val p = ProcessBuilder(binary!!.path, "run", "-listen", "127.0.0.1:0", "-address", wg.addresses.joinToString(","), "-dns", wg.dns.joinToString(","))
            .start()
        try {
            p.outputStream.write((wg.uapi { it } + "end\n").toByteArray())
            p.outputStream.flush()
            val ready = p.inputStream.bufferedReader().readLine()
            val port = ready.removePrefix("ready ").toInt()
            val settings = NetSettings(tunnel = true, tunnelConfig = conf)
            val client = OkHttpClient.Builder()
                .proxySelector(AppProxySelector({ settings }) { port })
                .callTimeout(30, TimeUnit.SECONDS)
                .build()
            val check = NetCheck.run(client)
            assertTrue(check.text, check.warp)
        } finally {
            p.outputStream.close()
            p.waitFor(5, TimeUnit.SECONDS)
            p.destroy()
        }
    }

    /**
     * WARP configurations of the generators (AmneziaWG 1.5): addresses without a prefix, S1–S4, H1–H4, a long I1,
     * IPv6 DNS servers, no keepalive.
     */
    @Test
    fun parsesGeneratorWarpConfig() {
        val i1 = "<b 0xce000000010897a297ecc34cd6dd000044d0ec2e2e1ea2991f467ace4222129b5a0988237846" + "ab".repeat(1100) + ">"
        val wg = WgConfig.parse(
            """
            [Interface]
            PrivateKey = $privateKey
            Address = 172.16.0.2, 2606:4700:110:889c:342b:a2:6e2d:a1c7
            DNS = 95.216.204.218, 80.253.249.40, 2a01:4f9:c014:6dac::1, 2a12:bec4:1460:5b7::2
            MTU = 1280
            S1 = 0
            S2 = 0
            S3 = 0
            S4 = 0
            Jc = 4
            Jmin = 40
            Jmax = 70
            H1 = 1
            H2 = 2
            H3 = 3
            H4 = 4
            I1 = $i1

            [Peer]
            PublicKey = $serverKey
            AllowedIPs = 0.0.0.0/0, ::/0
            Endpoint = 8.6.112.1:1180
            """.trimIndent(),
        )
        assertEquals(listOf("172.16.0.2", "2606:4700:110:889c:342b:a2:6e2d:a1c7"), wg.addresses)
        assertEquals(4, wg.dns.size)
        assertEquals(listOf("s1", "s2", "s3", "s4", "jc", "jmin", "jmax", "h1", "h2", "h3", "h4", "i1"), wg.amnezia.map { it.first })
        val lines = wg.uapi { it }.lines()
        assertTrue("i1=$i1" in lines)
        assertTrue("endpoint=8.6.112.1:1180" in lines)
        // No PersistentKeepalive in the file: 25 s, or the engine waits for traffic before its first handshake.
        assertTrue("persistent_keepalive_interval=25" in lines)
        // An explicit 0 keeps it off.
        val off = WgConfig.parse(
            "[Interface]\nPrivateKey = $privateKey\nAddress = 172.16.0.2\n[Peer]\nPublicKey = $serverKey\nEndpoint = 8.6.112.1:1180\nPersistentKeepalive = 0\n",
        )
        assertFalse(off.uapi { it }.lines().any { it.startsWith("persistent_keepalive_interval") })
    }

    @Test
    fun torrentsThroughTheTunnelOrTheProxy() {
        val tunnel = NetSettings(tunnel = true, tunnelConfig = "c", torrents = true)
        assertEquals("socks5://127.0.0.1:41000", app.hikari.net.torrentProxy(tunnel, TunnelState.Running(41000)))
        // A tunnel that does not run: a dead port, not straight past it.
        assertEquals("socks5://127.0.0.1:9", app.hikari.net.torrentProxy(tunnel, TunnelState.Starting))
        assertNull(app.hikari.net.torrentProxy(tunnel.copy(torrents = false), TunnelState.Running(41000)))
        val proxy = NetSettings(proxy = ProxyKind.SOCKS5, proxyHost = "proxy.example", proxyPort = 1080, proxyUser = "me", proxyPassword = "p@ss word", torrents = true)
        assertEquals("socks5://me:p%40ss%20word@proxy.example:1080", app.hikari.net.torrentProxy(proxy, TunnelState.Off))
        assertEquals("http://proxy.example:3128", app.hikari.net.torrentProxy(proxy.copy(proxy = ProxyKind.HTTP, proxyPort = 3128, proxyUser = ""), TunnelState.Off))
        // Neither the tunnel nor a proxy: straight, whatever the switch says.
        assertNull(app.hikari.net.torrentProxy(NetSettings(torrents = true), TunnelState.Off))
    }
}
