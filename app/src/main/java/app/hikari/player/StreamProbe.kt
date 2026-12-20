// Media3's player API is marked @UnstableApi: this file uses it knowingly, without passing the
// requirement on to its callers. Kotlin's own @OptIn does not apply to a Java marker like this one.
@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)

package app.hikari.player

import androidx.media3.common.MimeTypes
import app.hikari.net.SourceRouteChanged
import app.hikari.net.SourceTunnelUnavailable
import app.hikari.net.SourceNetworkUnsupported
import app.hikari.sources.HikariRestrictedRouteException
import app.hikari.ui.player.PlaybackProblem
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
        // An auth token or a nested URL in the query isn't the path of the stream being opened.
        val path = url.substringBefore('?').substringBefore('#').lowercase()
        return when {
            path.endsWith(".m3u8") || path.endsWith(".m3u") -> MimeTypes.APPLICATION_M3U8
            path.endsWith(".mpd") -> MimeTypes.APPLICATION_MPD
            path.endsWith(".mp4") || path.endsWith(".m4v") -> MimeTypes.VIDEO_MP4
            path.endsWith(".mkv") -> MimeTypes.VIDEO_MATROSKA
            path.endsWith(".webm") -> MimeTypes.VIDEO_WEBM
            else -> null
        }
    }

    /** Verify even a named file before replacing a playing track. Other playback keeps the fast path. */
    suspend fun probe(client: OkHttpClient, url: String, headers: Headers, verify: Boolean = false): Result {
        val hint = guessMime(url)
        val fallback = Result.Playable(hint)
        if (!verify && hint != null) return fallback
        if (!url.startsWith("http://", ignoreCase = true) && !url.startsWith("https://", ignoreCase = true)) {
            return fallback
        }
        return try {
            withTimeoutOrNull(TIMEOUT_MS) { fetch(client, url, headers, verify, hint) } ?: fallback
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            when {
                generateSequence(e) { it.cause }.any { it is SourceTunnelUnavailable } -> Result.Broken(PlaybackProblem.TunnelUnavailable.message)
                generateSequence(e) { it.cause }.any { it is SourceRouteChanged } -> Result.Broken(PlaybackProblem.RouteChanged.message)
                generateSequence(e) { it.cause }.any { it is SourceNetworkUnsupported || it is HikariRestrictedRouteException } ->
                    Result.Broken(PlaybackProblem.SourceMediaRouting.message)
                else -> fallback
            }
        }
    }

    // Reading the first bytes is a socket read, and the player asks for this from the main thread: it belongs
    // on an IO one, or Android answers with NetworkOnMainThreadException instead of the video.
    private suspend fun fetch(
        client: OkHttpClient, url: String, headers: Headers, verify: Boolean, hint: String?,
    ): Result = withContext(Dispatchers.IO) {
        val request = Request.Builder()
            .url(url)
            .headers(headers)
            .header("Range", "bytes=0-${PROBE_BYTES - 1}")
            .build()
        client.newCall(request).await().use { response ->
            val code = response.code
            if (code == 401 || code == 403 || code == 404 || code == 410) return@withContext Result.Broken("сервер ответил $code")
            // Some servers reject byte ranges but still serve the regular GET used for playback.
            if (!response.isSuccessful) return@withContext if (verify && code != 416) {
                Result.Broken("сервер не отдал поток")
            } else Result.Playable(hint)
            val type = response.header("Content-Type").orEmpty().lowercase()
            val source = response.body.source()
            source.request(PROBE_BYTES.toLong())
            val size = minOf(source.buffer.size, PROBE_BYTES.toLong())
            val head = source.buffer.snapshot(size.toInt()).string(Charsets.ISO_8859_1).trimStart('\uFEFF', '\u00EF', '\u00BB', '\u00BF', ' ', '\n', '\r', '\t')
            classify(type, head, verify, hint)
        }
    }

    fun classify(contentType: String, head: String): Result = classify(contentType, head, false, null)

    private fun classify(contentType: String, head: String, verify: Boolean, hint: String?): Result {
        val type = contentType.lowercase()
        return when {
            // A CDN can keep the old extension or MIME when it redirects a file to a playlist (or vice versa).
            head.startsWith("#EXTM3U") && (head.length == 7 || head[7].isWhitespace()) -> Result.Playable(MimeTypes.APPLICATION_M3U8)
            head.startsWith("<!doctype html", ignoreCase = true) || head.startsWith("<html", ignoreCase = true) ||
                ("text/html" in type && head.startsWith("<")) -> Result.Broken("вместо видео пришла веб-страница")
            head.startsWith("{") || head.startsWith("[") -> Result.Broken("вместо видео пришёл ответ API")
            head.startsWith("<") && "<MPD" in head.take(512) -> Result.Playable(MimeTypes.APPLICATION_MPD)
            verify && head.length >= 12 && head[0] == '\u0000' && head.startsWith("ftyp", 4) ->
                Result.Playable(MimeTypes.VIDEO_MP4)
            verify && head.isEmpty() -> Result.Broken("сервер вернул пустой ответ")
            verify && head.all { it >= ' ' || it.isWhitespace() } -> Result.Broken("вместо видео пришёл текст")
            "mpegurl" in type -> Result.Playable(MimeTypes.APPLICATION_M3U8)
            "dash+xml" in type -> Result.Playable(MimeTypes.APPLICATION_MPD)
            else -> Result.Playable(hint)
        }
    }
}
