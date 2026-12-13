package app.hikari.net

import java.util.Base64

/**
 * A WireGuard / AmneziaWG configuration — the «.conf» of WARP generators, the Amnezia and WireGuard apps:
 *
 * ```
 * [Interface]
 * PrivateKey = …
 * Address = 172.16.0.2/32, 2606:4700:110:8b41::2/128
 * DNS = 1.1.1.1
 * MTU = 1280
 * Jc = 4 · Jmin = 40 · Jmax = 70 · S1 · S2 · H1…H4 · I1…I5   (AmneziaWG; plain WireGuard has none)
 *
 * [Peer]
 * PublicKey = …
 * AllowedIPs = 0.0.0.0/0, ::/0
 * Endpoint = engage.cloudflareclient.com:2408
 * PersistentKeepalive = 25
 * ```
 */
data class WgConfig(
    val privateKey: ByteArray,
    val addresses: List<String>,
    val dns: List<String>,
    val mtu: Int,
    /** AmneziaWG parameters by their lowercase names (jc, jmin, s1, h1, i1…), in the order of the file. */
    val amnezia: List<Pair<String, String>>,
    val peers: List<Peer>,
) {
    data class Peer(
        val publicKey: ByteArray,
        val presharedKey: ByteArray?,
        val allowedIps: List<String>,
        /** «host:port» or «[v6]:port», as written. */
        val endpoint: String,
        val keepalive: Int?,
    ) {
        /** The host and the port of [endpoint]. */
        val endpointHost: String get() = splitEndpoint(endpoint).first
        val endpointPort: Int get() = splitEndpoint(endpoint).second
    }

    val isAmnezia: Boolean get() = amnezia.isNotEmpty()

    /**
     * The device configuration for the tunnel (the WireGuard UAPI): keys in hex, the endpoints as «ip:port» —
     * [resolve] turns the host of a peer into an address (DNS is not asked inside the tunnel process).
     */
    fun uapi(resolve: (String) -> String): String = buildString {
        append("private_key=").append(privateKey.hex()).append('\n')
        amnezia.forEach { (k, v) -> append(k).append('=').append(v).append('\n') }
        peers.forEach { p ->
            append("public_key=").append(p.publicKey.hex()).append('\n')
            p.presharedKey?.let { append("preshared_key=").append(it.hex()).append('\n') }
            val ip = resolve(p.endpointHost)
            val host = if (':' in ip) "[$ip]" else ip
            append("endpoint=").append(host).append(':').append(p.endpointPort).append('\n')
            p.keepalive?.let { append("persistent_keepalive_interval=").append(it).append('\n') }
            p.allowedIps.forEach { append("allowed_ip=").append(it).append('\n') }
        }
    }

    // Keys are arrays: equality by their content.
    override fun equals(other: Any?): Boolean = other is WgConfig && toString() == other.toString()
    override fun hashCode(): Int = toString().hashCode()
    override fun toString(): String = "WgConfig(${addresses.joinToString()}, ${peers.map { it.endpoint }}, amnezia=${amnezia.size})"

    companion object {
        /** AmneziaWG keys the tunnel knows (AWG 1.0, 1.5 and 2.0). */
        private val AMNEZIA_KEYS = setOf("jc", "jmin", "jmax", "s1", "s2", "s3", "s4", "h1", "h2", "h3", "h4", "i1", "i2", "i3", "i4", "i5")

        /** Parses a «.conf»; throws [IllegalArgumentException] with what is wrong, in Russian. */
        fun parse(text: String): WgConfig {
            var section = ""
            var privateKey: ByteArray? = null
            val addresses = mutableListOf<String>()
            val dns = mutableListOf<String>()
            var mtu = DEFAULT_MTU
            val amnezia = mutableListOf<Pair<String, String>>()
            val peers = mutableListOf<MutableMap<String, String>>()
            text.lineSequence().forEach { raw ->
                val line = raw.substringBefore('#').trim()
                if (line.isEmpty()) return@forEach
                if (line.startsWith("[") && line.endsWith("]")) {
                    section = line.substring(1, line.length - 1).trim().lowercase()
                    if (section == "peer") peers += mutableMapOf()
                    return@forEach
                }
                val eq = line.indexOf('=')
                require(eq > 0) { "Непонятная строка: «$line»" }
                val key = line.substring(0, eq).trim().lowercase()
                val value = line.substring(eq + 1).trim()
                when (section) {
                    "interface" -> when (key) {
                        "privatekey" -> privateKey = key32(value, "PrivateKey")
                        "address" -> addresses += list(value)
                        // Names among the servers are search domains: only addresses are servers.
                        "dns" -> dns += list(value).filter(::isIp)
                        "mtu" -> mtu = value.toIntOrNull()?.takeIf { it in 576..9000 } ?: throw IllegalArgumentException("MTU = $value")
                        in AMNEZIA_KEYS -> amnezia += key to value
                    }
                    "peer" -> peers.last()[key] = value
                }
            }
            require(privateKey != null) { "Нет PrivateKey в [Interface]" }
            require(addresses.isNotEmpty()) { "Нет Address в [Interface]" }
            require(peers.isNotEmpty()) { "Нет раздела [Peer]" }
            return WgConfig(
                privateKey = privateKey!!,
                addresses = addresses,
                dns = dns.ifEmpty { listOf("1.1.1.1", "1.0.0.1") },
                mtu = mtu,
                amnezia = amnezia,
                peers = peers.map { p ->
                    val endpoint = p["endpoint"] ?: throw IllegalArgumentException("Нет Endpoint в [Peer]")
                    splitEndpoint(endpoint)
                    Peer(
                        publicKey = key32(p["publickey"] ?: throw IllegalArgumentException("Нет PublicKey в [Peer]"), "PublicKey"),
                        presharedKey = p["presharedkey"]?.let { key32(it, "PresharedKey") },
                        allowedIps = p["allowedips"]?.let(::list).orEmpty().ifEmpty { listOf("0.0.0.0/0", "::/0") },
                        endpoint = endpoint,
                        // Without a keepalive the engine sends no handshake until traffic flows, and the tunnel looks
                        // stuck on «ждёт ответа сервера»: configs that omit it (WARP generators) get 25 s. An explicit 0
                        // still turns it off.
                        keepalive = p["persistentkeepalive"]
                            ?.let { v -> v.toIntOrNull()?.takeIf { it > 0 } }
                            ?: DEFAULT_KEEPALIVE.takeIf { "persistentkeepalive" !in p },
                    )
                },
            )
        }

        const val DEFAULT_MTU = 1280

        /** Seconds; used when a «.conf» has no PersistentKeepalive. */
        const val DEFAULT_KEEPALIVE = 25

        private fun list(value: String) = value.split(',').map { it.trim() }.filter { it.isNotEmpty() }

        private fun key32(value: String, name: String): ByteArray {
            val bytes = runCatching { Base64.getDecoder().decode(value) }.getOrNull()
            require(bytes != null && bytes.size == 32) { "$name — не ключ WireGuard" }
            return bytes
        }

        internal fun splitEndpoint(endpoint: String): Pair<String, Int> {
            val e = endpoint.trim()
            val (host, port) = if (e.startsWith("[")) {
                val close = e.indexOf(']')
                require(close > 0) { "Endpoint = $endpoint" }
                e.substring(1, close) to e.substring(close + 1).removePrefix(":")
            } else {
                require(e.count { it == ':' } == 1) { "Endpoint без порта: $endpoint" }
                e.substringBefore(':') to e.substringAfter(':')
            }
            val p = port.toIntOrNull()
            require(host.isNotEmpty() && p != null && p in 1..65535) { "Endpoint = $endpoint" }
            return host to p
        }

        /** An IPv4 or IPv6 address written as one (no DNS involved). */
        internal fun isIp(s: String): Boolean = IPV4.matches(s) || (':' in s && s.all { it.isLetterOrDigit() || it == ':' || it == '.' })

        private val IPV4 = Regex("""\d{1,3}(\.\d{1,3}){3}""")

        private fun ByteArray.hex(): String = joinToString("") { "%02x".format(it) }
    }
}
