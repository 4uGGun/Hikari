package app.hikari.catalog

import eu.kanade.tachiyomi.animesource.model.ChapterType
import eu.kanade.tachiyomi.animesource.model.TimeStamp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.IOException
import java.util.concurrent.TimeUnit

/**
 * Opening, ending and recap times from AniSkip (api.aniskip.com) — a shared base people fill while watching.
 * It is keyed by MyAnimeList ids, and Shikimori uses the same ids, so any title linked to its Shikimori
 * entry can be looked up.
 *
 * Every mark keeps the length of the video it was made on: [SkipAlign] moves it to the video actually playing,
 * since a dub can have its own intro, a banner or credits.
 */
class AniSkip(baseClient: OkHttpClient) {
    private val client = baseClient.newBuilder()
        .connectTimeout(8, TimeUnit.SECONDS)
        .readTimeout(10, TimeUnit.SECONDS)
        .callTimeout(15, TimeUnit.SECONDS)
        .build()

    private val cache = object : LinkedHashMap<String, List<SkipMark>>(32, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, List<SkipMark>>?): Boolean = size > CACHE_SIZE
    }

    /**
     * Everything AniSkip knows about episode [episode] of the MyAnimeList title [malId]: the marks made on a video of
     * about [durationMs], and the ones made on any other, to move when the length does not match.
     */
    suspend fun marks(malId: Long, episode: Int, durationMs: Long): List<SkipMark> {
        if (malId <= 0 || episode <= 0) return emptyList()
        val key = "$malId/$episode"
        synchronized(cache) { cache[key] }?.let { return it }
        val lengthSec = (durationMs / 1000).coerceAtLeast(0)
        val result = withContext(Dispatchers.IO) {
            val near = fetch(malId, episode, lengthSec)
            val any = if (lengthSec > 0) {
                try {
                    fetch(malId, episode, 0)
                } catch (e: IOException) {
                    emptyList()
                }
            } else {
                emptyList()
            }
            merge(near + any)
        }
        synchronized(cache) { cache[key] = result }
        return result
    }

    /** Marked parts of the episode, placed on a video of [durationMs] by its length. */
    suspend fun skipTimes(malId: Long, episode: Int, durationMs: Long): List<TimeStamp> =
        SkipAlign.align(marks(malId, episode, durationMs), durationMs / 1000.0).stamps

    private fun fetch(malId: Long, episode: Int, lengthSec: Long): List<SkipMark> {
        val url = buildString {
            append(BASE).append("/skip-times/").append(malId).append('/').append(episode)
            append("?types[]=op&types[]=ed&types[]=mixed-op&types[]=mixed-ed&types[]=recap")
            append("&episodeLength=").append(lengthSec)
        }
        val request = Request.Builder().url(url).header("Accept", "application/json").build()
        client.newCall(request).execute().use { response ->
            // 404 with {"found": false}: nobody has marked this episode yet.
            if (response.code == 404) return emptyList()
            if (!response.isSuccessful) throw IOException("AniSkip: HTTP " + response.code)
            return parseMarks(response.body.string())
        }
    }

    companion object {
        private const val BASE = "https://api.aniskip.com/v2"
        private const val CACHE_SIZE = 64

        /** Parts shorter than this are noise. */
        private const val MIN_LENGTH_SEC = 5.0

        private val json = Json { ignoreUnknownKeys = true }

        /** The same mark can come in both answers: kept once. */
        internal fun merge(marks: List<SkipMark>): List<SkipMark> =
            marks.distinctBy { Triple(it.type, Math.round(it.start), Math.round(it.episodeLength)) }.sortedBy { it.start }

        /** Parses an AniSkip v2 answer, keeping the length of the video each mark was made on. */
        fun parseMarks(body: String): List<SkipMark> {
            val root = runCatching { json.parseToJsonElement(body) as? JsonObject }.getOrNull() ?: return emptyList()
            if ((root["found"] as? JsonPrimitive)?.booleanOrNull == false) return emptyList()
            val results = root["results"] as? JsonArray ?: return emptyList()
            return results.mapNotNull { item ->
                val o = item as? JsonObject ?: return@mapNotNull null
                val interval = o["interval"] as? JsonObject ?: return@mapNotNull null
                val start = (interval["startTime"] as? JsonPrimitive)?.doubleOrNull ?: return@mapNotNull null
                val end = (interval["endTime"] as? JsonPrimitive)?.doubleOrNull ?: return@mapNotNull null
                val type = when ((o["skipType"] as? JsonPrimitive)?.contentOrNull) {
                    "op" -> ChapterType.Opening
                    "mixed-op" -> ChapterType.MixedOp
                    "ed", "mixed-ed" -> ChapterType.Ending
                    "recap" -> ChapterType.Recap
                    else -> return@mapNotNull null
                }
                if (start < 0 || end - start < MIN_LENGTH_SEC) return@mapNotNull null
                val length = (o["episodeLength"] as? JsonPrimitive)?.doubleOrNull ?: 0.0
                SkipMark(type, start, end, length)
            }.sortedBy { it.start }
        }

        /** Parses an AniSkip v2 answer as it is; [lengthSec] (0 — unknown) drops parts that run past the video. */
        fun parse(body: String, lengthSec: Long = 0): List<TimeStamp> =
            parseMarks(body).mapNotNull { m ->
                if (lengthSec > 0 && m.start >= lengthSec) return@mapNotNull null
                val end = if (lengthSec > 0) m.end.coerceAtMost(lengthSec.toDouble()) else m.end
                TimeStamp(start = m.start, end = end, name = chapterName(m.type), type = m.type)
            }.distinctBy { it.type to it.start.toInt() }

        fun chapterName(type: ChapterType): String = when (type) {
            ChapterType.Opening, ChapterType.MixedOp -> "Опенинг"
            ChapterType.Ending -> "Эндинг"
            ChapterType.Recap -> "Пересказ"
            ChapterType.Other -> "Фрагмент"
        }
    }
}
