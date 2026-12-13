package app.hikari.net

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.IOException
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone

/**
 * A free Cloudflare WARP account, as the WARP app makes one: a new key pair is registered, and the answer is turned
 * into a WireGuard configuration with the AmneziaWG junk packets that help it through where plain WireGuard is cut.
 */
object Warp {
    private const val API = "https://api.cloudflareclient.com/v0a2158/reg"
    private val json = Json { ignoreUnknownKeys = true }

    /** Registers the public key [publicKey]; returns the «.conf» with [privateKey]. */
    suspend fun register(client: OkHttpClient, privateKey: String, publicKey: String): String = withContext(Dispatchers.IO) {
        val tos = SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss.SSS'Z'", Locale.US).apply { timeZone = TimeZone.getTimeZone("UTC") }.format(Date())
        val body = buildJsonObject {
            put("key", publicKey)
            put("install_id", "")
            put("fcm_token", "")
            put("tos", tos)
            put("model", "PC")
            put("serial_number", "")
            put("locale", "en_US")
        }.toString()
        val request = Request.Builder()
            .url(API)
            .header("User-Agent", "okhttp/3.12.1")
            .header("CF-Client-Version", "a-6.10-2158")
            .post(body.toRequestBody("application/json".toMediaType()))
            .build()
        val text = client.newCall(request).execute().use { r ->
            if (!r.isSuccessful) throw IOException("Cloudflare: HTTP ${r.code}")
            r.body.string()
        }
        config(text, privateKey)
    }

    /** The «.conf» of a registration answer [answer]. */
    internal fun config(answer: String, privateKey: String): String {
        val root = runCatching { json.parseToJsonElement(answer).jsonObject }.getOrNull() ?: throw IOException("Cloudflare: неожиданный ответ")
        val config = root["config"] as? JsonObject ?: throw IOException("Cloudflare: нет конфигурации")
        val peer = (config["peers"] as? JsonArray)?.firstOrNull() as? JsonObject ?: throw IOException("Cloudflare: нет сервера")
        val addresses = (config["interface"] as? JsonObject)?.get("addresses") as? JsonObject
        val v4 = addresses?.get("v4").str() ?: throw IOException("Cloudflare: нет адреса")
        val v6 = addresses?.get("v6").str()
        val serverKey = peer["public_key"].str() ?: throw IOException("Cloudflare: нет ключа сервера")
        // The address of the server, not its name: nothing to resolve where DNS is tampered with.
        val ip = (peer["endpoint"] as? JsonObject)?.get("v4").str()?.substringBeforeLast(':')?.takeIf { WgConfig.isIp(it) }
            ?: DEFAULT_ENDPOINT
        return buildString {
            appendLine("[Interface]")
            appendLine("PrivateKey = $privateKey")
            appendLine("Address = $v4/32" + if (v6 != null) ", $v6/128" else "")
            appendLine("DNS = 1.1.1.1, 1.0.0.1")
            appendLine("MTU = ${WgConfig.DEFAULT_MTU}")
            // AmneziaWG: junk packets before the handshake. WARP ignores them, a filter looking for WireGuard is fooled.
            appendLine("Jc = 4")
            appendLine("Jmin = 40")
            appendLine("Jmax = 70")
            appendLine()
            appendLine("[Peer]")
            appendLine("PublicKey = $serverKey")
            appendLine("AllowedIPs = 0.0.0.0/0, ::/0")
            appendLine("Endpoint = $ip:$PORT")
            appendLine("PersistentKeepalive = 25")
        }
    }

    private const val DEFAULT_ENDPOINT = "162.159.192.1"
    private const val PORT = 2408

    private fun kotlinx.serialization.json.JsonElement?.str(): String? = (this as? JsonPrimitive)?.contentOrNull?.takeIf { it.isNotBlank() }
}
