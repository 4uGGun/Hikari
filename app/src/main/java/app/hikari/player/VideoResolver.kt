package app.hikari.player

import app.hikari.sora.SoraSource
import app.hikari.sources.HikariSource

import eu.kanade.tachiyomi.animesource.AnimeSource
import eu.kanade.tachiyomi.network.SourceRequestScope
import eu.kanade.tachiyomi.animesource.model.Hoster
import eu.kanade.tachiyomi.animesource.model.Hoster.Companion.toHosterList
import eu.kanade.tachiyomi.animesource.model.SEpisode
import eu.kanade.tachiyomi.animesource.model.Video
import eu.kanade.tachiyomi.animesource.online.AnimeHttpSource
import eu.kanade.tachiyomi.animesource.online.ParsedAnimeHttpSource
import okhttp3.Headers
import java.util.concurrent.ConcurrentHashMap

/** Mirrors the Aniyomi/Anikku video loading contract so that extensions behave identically. */
object VideoResolver {
    private val hosterSupport = ConcurrentHashMap<Class<*>, Boolean>()
    private val hosterMethods = setOf("getHosterList", "hosterListRequest", "hosterListParse")

    /**
     * Whether the source loads videos through hosters (extensions-lib 16). Sources that implement [AnimeSource]
     * directly — Sora modules — get compiler bridges named `getHosterList` for the interface's default methods,
     * so a declared method alone does not prove support: those are excluded, and [hosters] falls back when a
     * source answers with the interface's "Not used".
     */
    fun hasHosters(source: AnimeSource): Boolean = hosterSupport.getOrPut(source.javaClass) {
        if (source is SoraSource || source is HikariSource) return@getOrPut false
        var cls: Class<*>? = source.javaClass
        var found = false
        while (cls != null && cls != AnimeHttpSource::class.java && cls != ParsedAnimeHttpSource::class.java && cls != Any::class.java) {
            if (cls.declaredMethods.any { it.name in hosterMethods }) {
                found = true
                break
            }
            cls = cls.superclass
        }
        found
    }

    suspend fun hosters(source: AnimeSource, episode: SEpisode): List<Hoster> = SourceRequestScope.withSource(source.id) {
        if (hasHosters(source)) {
            val list = try {
                source.getHosterList(episode)
            } catch (e: IllegalStateException) {
                if (e.message != NOT_USED) throw e
                // Only the interface's default answered: this source has no hosters after all.
                hosterSupport[source.javaClass] = false
                null
            }
            if (list != null) return@withSource if (source is AnimeHttpSource) with(source) { list.sortHosters() } else list
        }
        val videos = source.getVideoList(episode)
        val sorted = if (source is AnimeHttpSource) with(source) { videos.sortVideos() } else videos
        sorted.toHosterList()
    }

    private const val NOT_USED = "Not used"

    suspend fun videos(source: AnimeSource, hoster: Hoster): List<Video> = SourceRequestScope.withSource(source.id) {
        hoster.videoList?.let { return@withSource it }
        val list = source.getVideoList(hoster)
        if (source is AnimeHttpSource) with(source) { list.sortVideos() } else list
    }

    /** Returns a playable video or null when the source could not resolve it. */
    suspend fun resolve(source: AnimeSource, video: Video): Video? = SourceRequestScope.withSource(source.id) {
        if (source is HikariSource) return@withSource source.resolveVideo(video)
        var result = video
        if (source is AnimeHttpSource) {
            if (result.videoUrl == "null") {
                result.videoUrl = source.getVideoUrl(result)
            }
            if (!result.initialized) {
                result = source.resolveVideo(result) ?: return@withSource null
            }
        }
        result.takeIf { it.videoUrl.isNotBlank() && it.videoUrl != "null" }
    }

    fun headersFor(source: AnimeSource, video: Video): Headers =
        video.headers ?: (source as? AnimeHttpSource)?.headers ?: Headers.headersOf()

    /** The name of a server the source did not name (a source without servers has one such). */
    const val PLACEHOLDER = "Видео"

    fun hosterTitle(hoster: Hoster): String =
        if (hoster.hosterName == Hoster.NO_HOSTER_LIST || hoster.hosterName.isBlank()) PLACEHOLDER else hoster.hosterName
}
