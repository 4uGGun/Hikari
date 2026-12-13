package app.hikari.net

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.IOException

/** What a site sees of Hikari: the address, the country and whether it came through WARP. */
data class NetCheck(val ip: String, val country: String?, val warp: Boolean) {
    /** «IP 104.28.1.2 · NL · через WARP». */
    val text: String
        get() = listOfNotNull("IP $ip", country, if (warp) "через WARP" else null).joinToString(" · ")

    companion object {
        /** Asks Cloudflare who is asking, through [client] — the way every request of the app goes. */
        suspend fun run(client: OkHttpClient): NetCheck = withContext(Dispatchers.IO) {
            val request = Request.Builder().url("https://www.cloudflare.com/cdn-cgi/trace").build()
            val text = client.newCall(request).execute().use { r ->
                if (!r.isSuccessful) throw IOException("HTTP ${r.code}")
                r.body.string()
            }
            parse(text) ?: throw IOException("Неожиданный ответ")
        }

        internal fun parse(trace: String): NetCheck? {
            val values = trace.lineSequence().mapNotNull { line ->
                val i = line.indexOf('=')
                if (i > 0) line.substring(0, i) to line.substring(i + 1).trim() else null
            }.toMap()
            val ip = values["ip"] ?: return null
            return NetCheck(ip, values["loc"]?.takeIf { it.isNotBlank() && it != "XX" }, values["warp"].let { it == "on" || it == "plus" })
        }
    }
}
