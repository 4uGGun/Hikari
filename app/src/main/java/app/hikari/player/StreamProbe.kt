// Media3's player API is marked @UnstableApi: this file uses it knowingly, without passing the
// requirement on to its callers. Kotlin's own @OptIn does not apply to a Java marker like this one.
@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)

package app.hikari.player

import androidx.media3.common.MimeTypes
import eu.kanade.tachiyomi.network.await
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.Headers
import okhttp3.OkHttpClient
import okhttp3.Request

/**
 * A quick look at a stream before the player gets it.
 *
 * Links without a telling extension are fetched with a small range request: a playlist is handed to the
 * player as HLS/DASH right away (instead of a failed progressive attempt), and dead links — error pages,
 * 403/404 — are skipped without waiting for the player to give up on them.
 */
object StreamProbe {
    sealed interface Result {
        /** Looks playable. [mimeType] is null when the type is unknown and left to the player. */
        data class Playable(val mimeType: String?) : Result

        data class Broken(val reason: String) : Result
    }

    private const val PROBE_BYTES = 2048
    private const val TIMEOUT_MS = 8_000L

    fun guessMime(url: String): String? {
        val lower = url.lowercase()
        val path = lower.substringBefore('?').substringBefore('#')
        return when {
            path.endsWith(".m3u8") || path.endsWith(".m3u") || lower.contains(".m3u8") -> MimeTypes.APPLICATION_M3U8
            path.endsWith(".mpd") || lower.contains(".mpd?") -> MimeTypes.APPLICATION_MPD
            path.endsWith(".mp4") || path.endsWith(".m4v") -> MimeTypes.VIDEO_MP4
            path.endsWith(".mkv") -> MimeTypes.VIDEO_MATROSKA
            path.endsWith(".webm") -> MimeTypes.VIDEO_WEBM
            else -> null
        }
    }

    /** Never throws: network trouble yields an unknown type and the player decides. */
    suspend fun probe(client: OkHttpClient, url: String, headers: Headers): Result {
        guessMime(url)?.let { return Result.Playable(it) }
        if (!url.startsWith("http://", ignoreCase = true) && !url.startsWith("https://", ignoreCase = true)) {
            return Result.Playable(null)
        }
        return try {
            withTimeoutOrNull(TIMEOUT_MS) { withContext(Dispatchers.IO) { fetch(client, url, headers) } } ?: Result.Playable(null)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            Result.Playable(null)
        }
    }

    // Reading the first bytes is a socket read, and the player asks for this from the main thread: it belongs
    // on an IO one, or Android answers with NetworkOnMainThreadException instead of the video.
    private suspend fun fetch(client: OkHttpClient, url: String, headers: Headers): Result = withContext(Dispatchers.IO) {
        val request = Request.Builder()
            .url(url)
            .headers(headers)
            .header("Range", "bytes=0-${PROBE_BYTES - 1}")
            .build()
        client.newCall(request).await().use { response ->
            val code = response.code
            if (code == 403 || code == 404 || code == 410) return@withContext Result.Broken("сервер ответил $code")
            if (!response.isSuccessful) return@withContext Result.Playable(null)
            val type = response.header("Content-Type").orEmpty().lowercase()
            val source = response.body.source()
            source.request(PROBE_BYTES.toLong())
            val size = minOf(source.buffer.size, PROBE_BYTES.toLong())
            val head = source.buffer.snapshot(size.toInt()).string(Charsets.ISO_8859_1).trimStart('\uFEFF', '\u00EF', '\u00BB', '\u00BF', ' ', '\n', '\r', '\t')
            classify(type, head)
        }
    }

    fun classify(contentType: String, head: String): Result {
        val type = contentType.lowercase()
        return when {
            head.startsWith("#EXTM3U") || "mpegurl" in type -> Result.Playable(MimeTypes.APPLICATION_M3U8)
            "<MPD" in head.take(512) || "dash+xml" in type -> Result.Playable(MimeTypes.APPLICATION_MPD)
            head.startsWith("<!doctype html", ignoreCase = true) || head.startsWith("<html", ignoreCase = true) ||
                ("text/html" in type && head.trimStart().startsWith("<")) -> Result.Broken("вместо видео пришла веб-страница")
            "application/json" in type && head.startsWith("{") -> Result.Broken("вместо видео пришёл ответ API")
            else -> Result.Playable(null)
        }
    }
}
