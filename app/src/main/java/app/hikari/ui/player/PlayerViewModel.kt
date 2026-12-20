package app.hikari.ui.player

import app.hikari.catalog.SkipAlign
import app.hikari.catalog.SkipMark
import app.hikari.catalog.SkipShift
import app.hikari.catalog.signedSeconds
import eu.kanade.tachiyomi.animesource.model.ChapterType
import kotlin.math.roundToLong
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import app.hikari.AppContainer
import app.hikari.catalog.Shikimori
import app.hikari.data.db.AnimeEntity
import app.hikari.data.db.EpisodeEntity
import app.hikari.data.sortedForWatching
import app.hikari.data.EpisodeNames
import app.hikari.data.named
import app.hikari.data.toSEpisode
import android.os.SystemClock
import app.hikari.player.QualityPick
import app.hikari.player.StreamProbe
import app.hikari.player.VideoChoices
import app.hikari.player.VideoPreference
import app.hikari.player.VideoResolver
import app.hikari.torrent.TorrServerClient
import app.hikari.torrent.TorrServerFile
import app.hikari.torrent.TorrentEpisodeMissingException
import app.hikari.torrent.TorrentHandover
import app.hikari.torrent.TorrentMeta
import app.hikari.torrent.TorrentsOffException
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import app.hikari.source.SourceMissingException
import app.hikari.util.Diag
import app.hikari.util.episodeNumberText
import app.hikari.util.readableMessage
import eu.kanade.tachiyomi.animesource.AnimeSource
import eu.kanade.tachiyomi.animesource.model.Hoster
import eu.kanade.tachiyomi.animesource.model.TimeStamp
import eu.kanade.tachiyomi.animesource.model.Video
import eu.kanade.tachiyomi.animesource.online.AnimeHttpSource
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.isActive
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import app.hikari.sources.HikariSource

import okhttp3.OkHttpClient

data class HosterItem(
    val name: String,
    val videos: List<Video>? = null,
    val loading: Boolean = false,
    val error: String? = null,
    val problem: PlaybackProblem? = null,
)

/** A concrete video the activity should prepare. A new [token] means "prepare again". */
data class Playback(
    val token: Int,
    val episodeId: Long,
    val video: Video,
    val headers: Map<String, String>,
    val startPositionMs: Long,
    val hosterIndex: Int,
    val videoIndex: Int,
    /** Stream type found by [StreamProbe]; null lets the player detect it. */
    val mimeType: String? = null,
    /** The dub in a file of its own to switch to once the tracks are known, by the file it came from. */
    val selectAudioUrl: String? = null,
    val restrictedClient: OkHttpClient? = null,
    val mix: IncluderMix? = null,
    val resumePlaying: Boolean = true,
    /** Origin of the picture, distinct from the donor ID and the restricted-client flag. */
    val mediaSourceId: Long? = null,
)

internal enum class FailedMixSide { Audio, Picture }

/** Only a separate player can identify the bad side. Restoring one original makes a second attempt impossible. */
internal fun Playback.recoverMixSide(failed: FailedMixSide?, original: IncluderChoice?): IncluderMix? {
    val pair = mix ?: return null
    if (failed == null || original == null || !original.original) return null
    if (pair.audio.video.videoUrl == pair.picture.video.videoUrl ||
        pair.audio.choice.original || pair.picture.choice.original ||
        pair.audio.choice.sourceId == original.sourceId || pair.picture.choice.sourceId == original.sourceId
    ) return null
    val fallback = IncluderStream(original, video, headers, mimeType, restrictedClient)
    return when (failed) {
        FailedMixSide.Audio -> pair.copy(audio = fallback)
        FailedMixSide.Picture -> pair.copy(picture = fallback, best = false)
    }
}

/** The next episode made ready in advance: its servers, their videos and the one to start with ([h], [v]). */
private class Prepared(
    val episodeId: Long,
    val hosters: List<Hoster>,
    val items: List<HosterItem>,
    val h: Int,
    val v: Int,
    val at: Long,
)

data class PlayerState(
    val animeId: Long = 0,
    val animeTitle: String = "",
    val sourceId: Long = 0,
    val episode: EpisodeEntity? = null,
    val episodeTitle: String = "",
    val playlist: List<EpisodeEntity> = emptyList(),
    /** Titles of the episodes by number in the language of [names] (as on the anime page). */
    val titles: Map<Int, String> = emptyMap(),
    val names: EpisodeNames = EpisodeNames.SOURCE,
    val hasPrev: Boolean = false,
    val hasNext: Boolean = false,
    val hosters: List<HosterItem> = emptyList(),
    /** Non-null while the source is still resolving something. */
    val status: String? = "Загрузка…",
    val playback: Playback? = null,
    val error: String? = null,
    val webUrl: String? = null,
    /** Opening, ending and recap times found in AniSkip, placed on the video now playing. */
    val skipTimes: List<TimeStamp> = emptyList(),
    /** How the AniSkip marks were placed on the video now playing; null — AniSkip has none. */
    val skip: SkipInfo? = null,
    /** The quality chosen in «Качество»: kept for the next episodes while the player is open. */
    val qualityPick: QualityPick = QualityPick.Auto,
    /**
     * The dub was chosen last: «Качество» lists the qualities of that dub. Otherwise it lists every quality, and a
     * quality chosen there leaves only the dubs that have it in «Озвучка».
     */
    val byDub: Boolean = false,
    /** Peers and speed of the torrent playing, shown under the spinner while it loads. */
    val torrentStats: String? = null,
    /** What is known of each torrent video (by its link): peers, size, site, dubs. */
    val torrentMeta: Map<String, TorrentMeta> = emptyMap(),
    /**
     * Dubs of the torrent playing that are files of their own («RUS Sound/[AniLibria]/…mka»). They are not loaded with
     * the video — each is a file to download before the start — but when chosen in «Аудиодорожка».
     */
    val externalAudio: List<eu.kanade.tachiyomi.animesource.model.Track> = emptyList(),
    val errorRecovery: PlayerRecovery = PlayerRecovery.Retry,
    val torrentSource: Boolean = false,
    val awaitingTorrentChoice: Boolean = false,
    val sourceName: String = "",
    val includer: IncluderState = IncluderState(),
) {
    internal fun hasOtherVideos(): Boolean {
        if (hosters.any { it.videos == null && it.error == null }) return true
        val current = playback ?: return hosters.sumOf { it.videos.orEmpty().size } > 1
        return hosters.indices.any { h ->
            hosters[h].videos.orEmpty().indices.any { v -> h != current.hosterIndex || v != current.videoIndex }
        }
    }

    /** Keep the picture's own marks, filling only missing kinds from AniSkip. */
    val chapters: List<TimeStamp>
        get() = mergedChapters((playback?.mix?.picture?.video ?: playback?.video)?.timestamps.orEmpty(), skipTimes)
}

/** The AniSkip marks of the video now playing, for the player settings where they can be corrected. */
data class SkipInfo(
    /** The dub (server) they were placed for: a correction is kept per title and dub. */
    val dub: String,
    val ending: SkipAlign.Part?,
    /** The marks of this dub were moved by hand. */
    val manual: Boolean,
    /** AniSkip knows the ending, even if its mark did not fit this video. */
    val hasEnding: Boolean = ending != null,
)

/** Mixed openings share a skip-button category with OP but cannot establish a trusted audio offset. */
internal fun Playback.syncOpenings(marks: List<SkipMark>, durationMs: Long, correction: SkipShift): List<TimeStamp> {
    if (durationMs <= 0) return emptyList()
    val openings = marks.filter {
        it.type == ChapterType.Opening && it.start.isFinite() && it.end.isFinite() &&
            it.start >= 0 && it.end > it.start && it.episodeLength.isFinite() && it.episodeLength >= 0
    }
    // A hand adjustment of the original release is not a measurement of another provider's picture.
    val shift = if (mix?.picture?.choice?.original == false) SkipShift() else correction
    return SkipAlign.align(openings, durationMs / 1000.0, shift).stamps
}

class PlayerViewModel(private val c: AppContainer) : ViewModel() {
    private val _state = MutableStateFlow(PlayerState())
    val state: StateFlow<PlayerState> = _state.asStateFlow()

    private val _messages = Channel<String>(Channel.BUFFERED)
    val messages = _messages.receiveAsFlow()

    private var source: AnimeSource? = null
    private var anime: AnimeEntity? = null

    /** One lookup per episode; only a thrown failure allows one later retry. */
    private var skipLookup: Long? = null
    private var skipRetryAtMs: Long? = null
    private var skipLookupJob: Job? = null
    private var skipLengthToken: Int? = null

    /** Everything AniSkip knows about the episode, before it is placed on the video now playing. */
    private var skipMarks: List<SkipMark> = emptyList()

    /** The video and the length the marks were last placed on: they are placed again when either changes. */
    private var skipPlacedFor: String? = null
    private var skipLengthMs = 0L
    private var hosterList: List<Hoster> = emptyList()

    /** The next episode found and checked while this one ends (only with «Автовоспроизведение»). */
    private var prepared: Prepared? = null
    private var preloadJob: Job? = null

    /** The episode the preload was started for: once per episode. */
    private var preloadFor: Long? = null
    private var loadJob: Job? = null
    private val hosterJobs = HashMap<Int, Job>()
    private val failed = HashSet<Pair<Int, Int>>()
    private var token = 0
    private var autoSelected = true
    private var shortsMode = false
    private var opened: Pair<Long, Long>? = null

    /**
     * Client for the video itself. Like Aniyomi's player it only uses the headers of the video: the
     * extension's rate limits and Cloudflare interceptors would slow down every HLS segment.
     * Cookies are shared through the common cookie jar.
     */
    private fun videoClient(src: AnimeSource): OkHttpClient = (src as? HikariSource)?.mediaClient ?: c.videoClientFor(src.id)

    /** Client for TorrServer streams: the video and its dub and subtitle files at once, without a limit per host. */
    val torrentStreamClient: OkHttpClient
        get() = c.torrentStreamClient

    fun open(animeId: Long, episodeId: Long, shortsMode: Boolean = false) {
        if (opened == animeId to episodeId && this.shortsMode == shortsMode) return
        if (opened?.first != animeId || shortsMode) rememberedPair = null
        this.shortsMode = shortsMode
        opened = animeId to episodeId
        loadJob?.cancel()
        loadJob = viewModelScope.launch {
            guard {
                val a = c.library.animeDao.get(animeId) ?: error("Тайтл не найден в базе")
                anime = a
                _state.update { it.copy(animeId = a.id, animeTitle = a.title, sourceId = a.source) }
                c.settings.current.details.episodeNames.takeIf { it != EpisodeNames.SOURCE }?.let { loadTitles(a, it) }
                // Watched straight from a source: found in Shikimori, it joins the same title in the history.
                if (a.catalogId == null) c.catalogLinker.ensure(a.id)
                // The source a title is watched in becomes the one its page (and «Избранное») opens with.
                stickToSource(a)
                source = c.sources.await(a.source) ?: throw SourceMissingException(a.source)
                val list = c.library.episodeDao.forAnime(animeId).sortedForWatching()
                val ep = list.firstOrNull { it.id == episodeId }
                    ?: c.library.episodeDao.get(episodeId)
                    ?: error("Серия не найдена")
                loadEpisode(ep, list)
            }
        }
    }

    /** Titles of the episodes (mostly known already from the anime page): the names it shows. */
    @Volatile private var titles: Map<Int, String> = emptyMap()

    private fun loadTitles(a: AnimeEntity, language: EpisodeNames) = viewModelScope.launch(Dispatchers.IO) {
        try {
            val id = malIdOf(a) ?: return@launch
            c.external.titles(id, language).collect { found ->
                titles = found
                _state.update { s ->
                    s.copy(titles = found, episodeTitle = s.episode?.let { episodeTitle(it.named(found, s.names)) } ?: s.episodeTitle)
                }
            }
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Throwable) {
            Diag.w(TAG, "Названия серий: " + e.message)
        }
    }

    /** Links the Shikimori page of [a] to it when the page shows another source (or none). */
    private suspend fun stickToSource(a: AnimeEntity) {
        val catalogId = a.catalogId ?: return
        val catalog = c.library.animeDao.get(catalogId) ?: return
        if (catalog.linkedAnimeId == a.id) return
        // Another entry of the same source (a season) is left as it is.
        val linked = catalog.linkedAnimeId?.let { c.library.animeDao.get(it) }
        if (linked != null && linked.source == a.source) return
        c.library.link(catalogId, a.id)
    }

    /** The dub this title was watched with. */
    private val preference: VideoPreference
        get() = VideoPreference(anime?.preferredHoster, anime?.preferredVideo)

    /** Remembers the dub that plays: a manual choice always, an automatic one only when nothing was chosen yet. */
    private suspend fun rememberVideo(h: Int, video: Video) {
        val a = anime ?: return
        if (autoSelected && preference.isSet) return
        val hoster = _state.value.hosters.getOrNull(h)?.name ?: return
        val title = video.videoTitle.trim()
        if (a.preferredHoster == hoster && a.preferredVideo == title) return
        anime = a.copy(preferredHoster = hoster, preferredVideo = title)
        runCatching { c.library.animeDao.setPreferredVideo(a.id, hoster, title) }.onFailure { if (it is kotlinx.coroutines.CancellationException) throw it }
    }

    fun playNext() = switchBy(1)

    fun playPrev() = switchBy(-1)

    fun playEpisode(id: Long) {
        val target = _state.value.playlist.firstOrNull { it.id == id } ?: return
        if (target.id == _state.value.episode?.id) return
        switchTo(target)
    }

    private fun switchBy(delta: Int) {
        val s = _state.value
        val idx = s.playlist.indexOfFirst { it.id == s.episode?.id }
        if (idx < 0) return
        val target = s.playlist.getOrNull(idx + delta) ?: return
        switchTo(target)
    }

    private fun switchTo(target: EpisodeEntity) {
        opened = (anime?.id ?: 0L) to target.id
        loadJob?.cancel()
        loadJob = viewModelScope.launch {
            guard {
                val animeId = anime?.id ?: target.animeId
                val list = c.library.episodeDao.forAnime(animeId).sortedForWatching()
                loadEpisode(list.firstOrNull { it.id == target.id } ?: target, list)
            }
        }
    }

    private suspend fun loadEpisode(
        ep: EpisodeEntity,
        list: List<EpisodeEntity>,
        resumeAtMs: Long? = null,
    ) {
        hosterJobs.values.forEach { it.cancel() }
        searchJob?.cancel()
        mixJob?.cancel()
        hosterJobs.clear()
        failed.clear()
        hosterList = emptyList()
        autoSelected = true
        skipLookupJob?.cancel()
        skipLookupJob = null
        skipLookup = null
        skipRetryAtMs = null
        skipLengthToken = null
        skipMarks = emptyList()
        skipPlacedFor = null
        val idx = list.indexOfFirst { it.id == ep.id }
        val src = source
        inspected.clear()
        val names = c.settings.current.details.episodeNames
        _state.value = PlayerState(
            animeId = anime?.id ?: ep.animeId,
            animeTitle = anime?.title.orEmpty(),
            sourceId = anime?.source ?: 0L,
            episode = ep,
            episodeTitle = episodeTitle(ep.named(titles, names)),
            playlist = list,
            titles = titles,
            names = names,
            hasPrev = idx > 0,
            hasNext = idx >= 0 && idx < list.lastIndex,
            status = "Ищем видео…",
            webUrl = when (src) {
                is HikariSource -> src.loginUrl
                is AnimeHttpSource -> runCatching { src.getEpisodeUrl(ep.toSEpisode()) }.getOrNull()
                else -> null
            },
            qualityPick = _state.value.qualityPick,
            byDub = _state.value.byDub,
            torrentSource = (src as? HikariSource)?.usesTorrents == true,
            sourceName = src?.name.orEmpty(),
        )
        if (src == null) {
            showProblem(PlaybackProblem.SourceMissing)
            return
        }
        if (resumeAtMs == null && playPrepared(ep)) return
        val started = SystemClock.elapsedRealtime()
        val slowHint = viewModelScope.launch {
            kotlinx.coroutines.delay(SLOW_HINT_MS)
            _state.update { if (it.status == "Ищем видео…") it.copy(status = "Источник всё ещё ищет видео…") else it }
        }
        val hosters = try {
            withHardTimeout(EPISODE_TIMEOUT_MS) { VideoResolver.hosters(src, ep.toSEpisode()) }
        } catch (e: TimeoutCancellationException) {
            Diag.w(TAG, "${src.name}: список видео не получен за ${EPISODE_TIMEOUT_MS / 1000} с")
            showProblem(PlaybackProblem.SourceTimeout)
            return
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            Diag.w(TAG, "${src.name}: не удалось получить список видео", e)
            showProblem(sourceLoadingProblem(e))
            return
        } finally {
            slowHint.cancel()
        }
        Diag.i(TAG, "${src.name}: серверов ${hosters.size}, за ${SystemClock.elapsedRealtime() - started} мс")
        hosterList = hosters
        _state.update { s -> s.copy(hosters = hosters.map { HosterItem(VideoResolver.hosterTitle(it), it.videoList) }) }
        if (hosters.isEmpty()) {
            showProblem(PlaybackProblem.NoVariants)
            return
        }
        if (src is HikariSource && src.usesTorrents) {
            watchTorrent(null)
            _state.update { it.copy(status = null, awaitingTorrentChoice = true) }
            return
        }
        playFirstAvailable(resumeAtMs ?: resumePosition(ep))?.let(::showProblem)
    }

    private fun resumePosition(ep: EpisodeEntity): Long {
        if (ep.seen || ep.lastPositionMs <= 0) return 0
        if (ep.durationMs > 0 && ep.lastPositionMs >= ep.durationMs - 15_000) return 0
        return ep.lastPositionMs
    }

    /** Starts background loading of a lazy hoster; no-op when it is loaded or loading. */
    fun loadHoster(index: Int, force: Boolean = false): Job? {
        val src = source ?: return null
        val hoster = hosterList.getOrNull(index) ?: return null
        val item = _state.value.hosters.getOrNull(index) ?: return null
        if (!force) {
            hosterJobs[index]?.let { return it }
            if (item.videos != null) return null
        }
        hosterJobs[index]?.cancel()
        updateHoster(index) { it.copy(loading = true, error = null, problem = null) }
        val job = viewModelScope.launch {
            val started = SystemClock.elapsedRealtime()
            try {
                val videos = withHardTimeout(HOSTER_TIMEOUT_MS) { VideoResolver.videos(src, hoster) }
                updateHoster(index) { it.copy(videos = videos, loading = false) }
                if (videos.isEmpty()) Diag.w(TAG, "«${item.name}»: сервер не вернул видео")
            } catch (e: TimeoutCancellationException) {
                Diag.w(TAG, "«${item.name}»: нет ответа за ${HOSTER_TIMEOUT_MS / 1000} с")
                updateHoster(index) { it.withProblem(PlaybackProblem.VideoServerTimeout) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                Diag.w(TAG, "«${item.name}»: ошибка через ${SystemClock.elapsedRealtime() - started} мс", e)
                updateHoster(index) { it.withProblem(videoLoadingProblem(e, resolvingLink = false)) }
            }
        }
        hosterJobs[index] = job
        return job
    }

    fun loadAllHosters() {
        hosterList.indices.forEach { loadHoster(it) }
    }

    /**
     * Picks and starts the best working video. All servers load in parallel. The source's order is
     * respected, but a slow server does not hold up the rest: once another server is ready and the
     * preferred one is still loading after [GRACE_MS], the ready one is used.
     */
    private suspend fun playFirstAvailable(startMs: Long, initialProblem: PlaybackProblem? = null): PlaybackProblem? {
        val src = source ?: return PlaybackProblem.SourceMissing
        val problems = mutableListOf<PlaybackProblem>()
        initialProblem?.let(problems::add)
        loadAllHosters()
        if (shortsMode) {
            _state.update { it.copy(status = "Ищем русскую озвучку…") }
            withTimeoutOrNull(2_500L) {
                _state.first { state -> state.hosters.all { it.videos != null || it.error != null } }
            }
            val russian = _state.value.hosters.flatMapIndexed { h, item ->
                item.videos.orEmpty().mapIndexedNotNull { v, video ->
                    val score = russianDubScore(src.lang, item.name, video.videoTitle)
                    if (score <= 0) null else Triple(h, v, score)
                }
            }.sortedWith(
                compareByDescending<Triple<Int, Int, Int>> { it.third }
                    .thenBy { qualityFit(it.first, it.second, _state.value.qualityPick) }
                    .thenBy { it.first },
            )
            for ((h, v, _) in russian) {
                if (h to v in failed) continue
                val item = _state.value.hosters.getOrNull(h) ?: continue
                val video = item.videos?.getOrNull(v) ?: continue
                _state.update { it.copy(status = "Подключаемся к русской озвучке…") }
                val problem = connectVideo(src, h, v, video, item.name, startMs) ?: return null
                problems += problem
                failed += h to v
            }
        }
        // The dub watched before goes first: the servers get a little longer to answer for it.
        val pref = preference
        if (pref.isSet && autoSelected && !shortsMode) {
            _state.update { it.copy(status = "Ищем «${pref.label}»…") }
            withTimeoutOrNull(PREFERRED_WAIT_MS) {
                _state.first { s -> s.hosters.all { it.videos != null || it.error != null } || bestScore(s.hosters, pref) >= 3 }
            }
            val pick = _state.value.qualityPick
            val ranked = _state.value.hosters.flatMapIndexed { h, item ->
                item.videos.orEmpty().mapIndexed { v, video -> Triple(h, v, pref.score(item.name, video.videoTitle)) }
            }.filter { it.third > 0 }.sortedWith(
                // With a quality chosen in the player, the same dub in that quality (or the best) beats the exact video.
                compareByDescending<Triple<Int, Int, Int>> { if (pick != QualityPick.Auto && it.third == 4) 3 else it.third }
                    .thenBy { qualityFit(it.first, it.second, pick) }
                    .thenByDescending { seedersOf(it.first, it.second) }
                    .thenBy { it.first },
            )
            for ((h, v, _) in ranked) {
                if (h to v in failed) continue
                val item = _state.value.hosters.getOrNull(h) ?: continue
                val video = item.videos?.getOrNull(v) ?: continue
                _state.update { it.copy(status = "Подключаемся к «${item.name}»…") }
                val problem = connectVideo(src, h, v, video, item.name, startMs) ?: return null
                problems += problem
                failed += h to v
            }
        }
        val exhausted = HashSet<Int>()
        while (true) {
            val h = nextHoster(exhausted) ?: return exhaustedVideoProblem(problems + _state.value.hosters.mapNotNull { it.problem })
            exhausted += h
            val item = _state.value.hosters.getOrNull(h) ?: continue
            val videos = item.videos ?: continue
            val pick = _state.value.qualityPick
            val order = videos.indices.sortedWith(
                compareBy<Int> { qualityFit(h, it, pick) }.thenByDescending { seedersOf(h, it) }.thenByDescending { videos[it].preferred },
            )
            for (v in order) {
                if (h to v in failed) continue
                _state.update { it.copy(status = "Подключаемся к «${item.name}»…") }
                val problem = connectVideo(src, h, v, videos[v], item.name, startMs) ?: return null
                problems += problem
                failed += h to v
            }
        }
    }

    private fun russianDubScore(sourceLanguage: String, hoster: String, title: String): Int {
        fun saysRussian(value: String): Boolean {
            val text = value.lowercase()
            return "рус" in text || "russian" in text || Regex("(^|[^a-z])rus([^a-z]|$)").containsMatchIn(text)
        }
        return when {
            saysRussian(title) -> 3
            saysRussian(hoster) -> 2
            saysRussian(sourceLanguage) -> 1
            else -> 0
        }
    }

    /** Russian dubbed clips are tried first. If metadata has no Russian-labeled video, the source's own order is used. */
    suspend fun shortsTimestamps(durationMs: Long): List<TimeStamp> {
        val state = _state.value
        state.playback?.video?.timestamps?.takeIf { it.isNotEmpty() }?.let { return it }
        if (!c.settings.current.aniSkip) return emptyList()
        val episode = state.episode ?: return emptyList()
        val number = episode.episodeNumber
        if (number < 1f || number % 1f != 0f) return emptyList()
        val entry = anime ?: return emptyList()
        val id = try {
            malIdOf(entry)
        } catch (error: CancellationException) {
            throw error
        } catch (_: Throwable) {
            null
        } ?: return emptyList()
        return try {
            c.aniSkip.skipTimes(id, number.toInt(), durationMs)
        } catch (error: CancellationException) {
            throw error
        } catch (_: Throwable) {
            emptyList()
        }
    }

    /**
     * The order to try the videos of an episode in when nothing was picked by hand: the dub watched before (in the
     * chosen quality) first, then the source's order with the chosen quality and the source's favourite first.
     */
    private fun candidates(hosters: List<HosterItem>, pref: VideoPreference, pick: QualityPick): List<Pair<Int, Int>> {
        val all = hosters.flatMapIndexed { h, item -> item.videos.orEmpty().indices.map { v -> h to v } }
        val scored = if (!pref.isSet) {
            emptyList()
        } else {
            all.map { (h, v) -> Triple(h, v, pref.score(hosters[h].name, hosters[h].videos!![v].videoTitle)) }
                .filter { it.third > 0 }
                .sortedWith(
                    compareByDescending<Triple<Int, Int, Int>> { if (pick != QualityPick.Auto && it.third == 4) 3 else it.third }
                        .thenBy { qualityFit(it.first, it.second, pick, hosters) }
                        .thenByDescending { seedersOf(it.first, it.second, hosters) }
                        .thenBy { it.first },
                )
                .map { it.first to it.second }
        }
        val rest = hosters.indices.flatMap { h ->
            val videos = hosters[h].videos.orEmpty()
            videos.indices.sortedWith(
                compareBy<Int> { qualityFit(h, it, pick, hosters) }.thenByDescending { seedersOf(h, it, hosters) }.thenByDescending { videos[it].preferred },
            ).map { h to it }
        }
        return (scored + rest).distinct()
    }

    /** Close to the end of an episode with «Автовоспроизведение» on: the next one is found and checked in the background. */
    private fun maybePreloadNext(positionMs: Long, durationMs: Long) {
        if ((source as? HikariSource)?.usesTorrents == true) return
        if (!c.settings.current.autoplayNext) return
        val s = _state.value
        if (!s.hasNext || s.playback == null || s.error != null) return
        if (durationMs - positionMs > PRELOAD_BEFORE_END_MS) return
        val index = s.playlist.indexOfFirst { it.id == s.episode?.id }
        val next = s.playlist.getOrNull(index + 1) ?: return
        if (preloadFor == next.id) return
        preloadFor = next.id
        prepared = null
        preloadJob?.cancel()
        preloadJob = viewModelScope.launch { preload(next) }
    }

    private fun forgetPreload() {
        preloadJob?.cancel()
        preloadJob = null
        preloadFor = null
        prepared = null
    }

    /** Finds the video the next episode would start with — the same dub and quality — and checks its link. */
    private suspend fun preload(next: EpisodeEntity) {
        val src = source ?: return
        val started = SystemClock.elapsedRealtime()
        try {
            val hosters = withHardTimeout(EPISODE_TIMEOUT_MS) { VideoResolver.hosters(src, next.toSEpisode()) }
            if (hosters.isEmpty()) return
            // Every server at once, as the player does.
            val items = coroutineScope {
                hosters.map { hoster ->
                    async {
                        val name = VideoResolver.hosterTitle(hoster)
                        try {
                            HosterItem(name, withHardTimeout(HOSTER_TIMEOUT_MS) { VideoResolver.videos(src, hoster) })
                        } catch (e: TimeoutCancellationException) {
                            HosterItem(name).withProblem(PlaybackProblem.VideoServerTimeout)
                        } catch (e: CancellationException) {
                            throw e
                        } catch (e: Throwable) {
                            Diag.w(TAG, "Следующая серия: сервер «$name» не вернул список видео", e)
                            HosterItem(name).withProblem(videoLoadingProblem(e, resolvingLink = false))
                        }
                    }
                }.awaitAll()
            }
            for ((h, v) in candidates(items, preference, _state.value.qualityPick).take(PRELOAD_TRIES)) {
                val item = items[h]
                val video = item.videos?.getOrNull(v) ?: continue
                val resolved = (resolve(src, video, item.name) as? ResolvedVideo.Ready)?.video ?: continue
                val probe = StreamProbe.probe(videoClient(src), resolved.videoUrl, VideoResolver.headersFor(src, resolved))
                if (probe is StreamProbe.Result.Broken) continue
                val ready = items.mapIndexed { i, it -> if (i == h) it.copy(videos = it.videos!!.toMutableList().also { list -> list[v] = resolved }) else it }
                prepared = Prepared(next.id, hosters, ready, h, v, SystemClock.elapsedRealtime())
                Diag.i(TAG, "Следующая серия готова заранее: «${item.name}» · ${resolved.videoTitle.ifBlank { "видео" }} за ${SystemClock.elapsedRealtime() - started} мс")
                return
            }
            Diag.w(TAG, "Следующую серию заранее подготовить не удалось")
        } catch (e: TimeoutCancellationException) {
            Diag.w(TAG, "Следующая серия: источник не ответил вовремя")
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            Diag.w(TAG, "Следующая серия: ${e.readableMessage()}")
        }
    }

    /**
     * Starts [ep] with the video found for it in advance, if there is one (waiting a little for a preload that is
     * still running). False — nothing prepared or it did not start: the usual search follows.
     */
    private suspend fun playPrepared(ep: EpisodeEntity): Boolean {
        // Prepared for another episode (a jump elsewhere, a retry of this one): left as it is.
        if (preloadFor != ep.id) return false
        val running = preloadJob?.takeIf { it.isActive }
        if (running != null) {
            _state.update { it.copy(status = "Включаем следующую серию…") }
            withTimeoutOrNull(PRELOAD_JOIN_MS) { running.join() }
        }
        val ready = prepared?.takeIf { it.episodeId == ep.id && SystemClock.elapsedRealtime() - it.at < PREPARED_TTL_MS }
        forgetPreload()
        if (ready == null) return false
        hosterList = ready.hosters
        _state.update { it.copy(hosters = ready.items, status = "Включаем следующую серию…") }
        val video = ready.items.getOrNull(ready.h)?.videos?.getOrNull(ready.v) ?: return false
        val start = resumePosition(ep)
        val problem = startPlayback(ready.h, ready.v, video, start)
        if (problem == null) {
            Diag.i(TAG, "Следующая серия — видео, найденное заранее")
            return true
        }
        // The link went stale: the servers are known, the rest of them is tried as usual.
        failed += ready.h to ready.v
        playFirstAvailable(start, problem)?.let(::showProblem)
        return true
    }

    /** Seeders of a torrent video (from the trackers, else from its title); -1 for other videos and unknown. */
    private fun seedersOf(h: Int, v: Int, hosters: List<HosterItem> = _state.value.hosters): Int {
        val video = hosters.getOrNull(h)?.videos?.getOrNull(v) ?: return -1
        if (!TorrServerClient.isTorrent(video.videoUrl) && !HikariSource.isPackageTorrent(video.videoUrl)) return -1
        return _state.value.torrentMeta[video.videoUrl]?.seeders
            ?: TorrentMeta.parse(video.videoTitle, video.videoUrl).seeders
            ?: -1
    }

    /** Torrent videos already looked at in this episode (by link). */
    private val inspected = HashSet<String>()
    private val inspectPermits = kotlinx.coroutines.sync.Semaphore(4)

    /**
     * Torrent videos of the servers: what their link and title say is shown at once; their .torrent file and the
     * trackers are asked in the background, four at a time.
     */
    private fun inspectTorrents(hosters: List<HosterItem>) {
        val src = source
        if (!c.net.sourceTorrentAllowed(src?.id)) return
        hosters.forEach { item ->
            item.videos.orEmpty().forEach { video ->
                val url = video.videoUrl
                val packageTorrent = (src as? HikariSource)?.usesTorrents == true
                if ((!packageTorrent && !TorrServerClient.isTorrent(url)) || !inspected.add(url)) return@forEach
                val quick = TorrentMeta.parse(video.videoTitle, url)
                _state.update { it.copy(torrentMeta = it.torrentMeta + (url to quick)) }
                if (packageTorrent) return@forEach
                viewModelScope.launch {
                    val full = inspectPermits.withPermit {
                        try {
                            if (!c.net.sourceTorrentAllowed(src?.id)) return@withPermit quick
                            val client = (src as? AnimeHttpSource)?.let { c.network.sourceClient(it.id, it.client) }
                                ?: c.videoClientFor(src?.id)
                            val headers = src?.let { VideoResolver.headersFor(it, video) } ?: okhttp3.Headers.headersOf()
                            c.torrentInspector.inspect(quick, url, client, headers)
                        } catch (e: CancellationException) {
                            throw e
                        } catch (e: Throwable) {
                            quick.copy(peersChecked = true)
                        }
                    }
                    _state.update { s -> if (url in s.torrentMeta) s.copy(torrentMeta = s.torrentMeta + (url to full)) else s }
                }
            }
        }
    }

    init {
        viewModelScope.launch {
            _state.map { it.hosters }.distinctUntilChanged().collect { inspectTorrents(it) }
        }
    }

    /** How well a video fits the quality chosen in the player: lower is better, 0 when nothing is chosen. */
    private fun qualityFit(h: Int, v: Int, pick: QualityPick, hosters: List<HosterItem> = _state.value.hosters): Int {
        if (pick == QualityPick.Auto) return 0
        val item = hosters.getOrNull(h) ?: return 0
        val video = item.videos?.getOrNull(v) ?: return 0
        val height = VideoChoices.heightOf(video, item.name)
        return when {
            pick is QualityPick.Height && height == pick.height -> Int.MIN_VALUE
            height <= 0 -> 0
            else -> -height
        }
    }

    private fun bestScore(hosters: List<HosterItem>, pref: VideoPreference): Int =
        hosters.maxOfOrNull { item -> item.videos.orEmpty().maxOfOrNull { pref.score(item.name, it.videoTitle) } ?: 0 } ?: 0

    /** Waits for the next server worth trying; null when none is left. */
    private suspend fun nextHoster(exhausted: Set<Int>): Int? {
        var readySince = 0L
        while (true) {
            val hosters = _state.value.hosters
            val open = hosters.indices.filter { it !in exhausted && hosters[it].error == null && hosters[it].videos?.isEmpty() != true }
            val first = open.firstOrNull() ?: return null
            if (hosters[first].videos != null) return first
            val now = SystemClock.elapsedRealtime()
            val ready = open.firstOrNull { hosters[it].videos != null }
            if (ready != null) {
                if (readySince == 0L) readySince = now
                if (now - readySince >= GRACE_MS) {
                    Diag.i(TAG, "«${hosters[first].name}» ещё грузится — пробуем «${hosters[ready].name}»")
                    return ready
                }
            }
            if (hosters.size > 1) {
                val answered = hosters.count { it.videos != null || it.error != null }
                _state.update { it.copy(status = "Проверяем серверы: $answered из ${hosters.size}…") }
            }
            val wait = if (ready != null) (GRACE_MS - (now - readySince)).coerceAtLeast(50) else 1_000L
            withTimeoutOrNull(wait) { _state.first { it.hosters !== hosters } }
        }
    }

    private sealed interface ResolvedVideo {
        data class Ready(val video: Video) : ResolvedVideo
        data class Failed(val problem: PlaybackProblem) : ResolvedVideo
    }

    private suspend fun resolve(src: AnimeSource, video: Video, hosterName: String): ResolvedVideo = try {
        val resolved = withHardTimeout(RESOLVE_TIMEOUT_MS) { VideoResolver.resolve(src, video) }
        if (resolved != null) {
            ResolvedVideo.Ready(resolved)
        } else {
            Diag.w(TAG, "$hosterName - ${video.videoTitle}: пустая ссылка")
            ResolvedVideo.Failed(PlaybackProblem.VideoServerUnavailable)
        }
    } catch (e: TimeoutCancellationException) {
        Diag.w(TAG, "$hosterName - ${video.videoTitle}: ссылка не получена за ${RESOLVE_TIMEOUT_MS / 1000} с")
        ResolvedVideo.Failed(PlaybackProblem.VideoServerTimeout)
    } catch (e: CancellationException) {
        throw e
    } catch (e: Throwable) {
        Diag.w(TAG, "$hosterName - ${video.videoTitle}: не удалось получить ссылку", e)
        ResolvedVideo.Failed(videoLoadingProblem(e))
    }

    private suspend fun connectVideo(
        src: AnimeSource, h: Int, v: Int, video: Video, hosterName: String, startMs: Long,
    ): PlaybackProblem? = when (val result = resolve(src, video, hosterName)) {
        is ResolvedVideo.Ready -> startPlayback(h, v, result.video, startMs)
        is ResolvedVideo.Failed -> result.problem
    }

    private fun isAppRoutableMedia(url: String): Boolean =
        url.startsWith("http://", true) || url.startsWith("https://", true)

    /** Hands the video to the player. Returns null on success or the reason the stream is unusable. */
    private suspend fun startPlayback(h: Int, v: Int, video: Video, startMs: Long): PlaybackProblem? {
        val src = source ?: return PlaybackProblem.SourceMissing
        val ep = _state.value.episode ?: return PlaybackProblem.Unknown
        val hosterName = _state.value.hosters.getOrNull(h)?.name ?: "сервер"
        // A torrent of a torrent extension plays as a stream of TorrServer; the list keeps the magnet link.
        if (!c.net.sourceTorrentAllowed(src.id) &&
            (TorrServerClient.isTorrent(video.videoUrl) || TorrServerClient.streamTarget(video.videoUrl) != null))
            return PlaybackProblem.SourceTorrentRouting
        if (c.net.filteredSourceRouting() && !isAppRoutableMedia(video.videoUrl))
            return PlaybackProblem.SourceMediaRouting
        val playable = if (TorrServerClient.isTorrent(video.videoUrl)) {
            torrentStream(video, (src as? HikariSource)?.takeIf { it.usesTorrents }) ?: return lastTorrentProblem
        } else {
            video
        }
        val torrent = playable !== video
        val externalAudio = if (torrent) openedExternalAudio else emptyList()
        val headers = if (!torrent) VideoResolver.headersFor(src, video) else okhttp3.Headers.headersOf()
        // A torrent stream is not probed: its first bytes may take a while, TorrServer says the type by the file name.
        val probe = if (torrent) StreamProbe.Result.Playable(StreamProbe.guessMime(playable.videoUrl)) else StreamProbe.probe(videoClient(src), playable.videoUrl, headers)
        if (probe is StreamProbe.Result.Broken) {
            // Giving up on this video: nothing of a torrent is on screen any more.
            watchTorrent(null)
            Diag.w(TAG, "«$hosterName» · ${video.videoTitle}: ${probe.reason}")
            return probeProblem(probe.reason)
        }
        val mime = (probe as? StreamProbe.Result.Playable)?.mimeType
        Diag.i(TAG, "Запуск: «$hosterName» · ${video.videoTitle.ifBlank { "видео" }} (${mime ?: "тип определит плеер"})")
        val pb = Playback(
            token = ++token, episodeId = ep.id, video = playable,
            headers = headers.names().associateWith { name -> headers.values(name).joinToString(", ") },
            startPositionMs = startMs, hosterIndex = h, videoIndex = v, mimeType = mime,
            restrictedClient = (src as? HikariSource)?.mediaClient?.takeUnless { torrent },
            mediaSourceId = src.id,
            selectAudioUrl = playable.audioTracks.lastOrNull { a -> externalAudio.any { it.url == a.url } }?.url,
        )
        val mix = if (rememberedPair != null && _state.value.playback == null) restorePair(pb) else null
        _state.update { s ->
            s.copy(
                status = null,
                error = null,
                skipTimes = emptyList(),
                skip = null,
                externalAudio = externalAudio,
                hosters = s.hosters.mapIndexed { i, item ->
                    if (i == h && item.videos != null && v in item.videos.indices) {
                        item.copy(videos = item.videos.toMutableList().also { it[v] = video })
                    } else {
                        item
                    }
                },
                playback = pb.copy(mix = mix),
            )
        }
        rememberVideo(h, video)
        torrentChanged(token, if (torrent) openedTorrent else null)
        watchTorrent(playable.videoUrl.takeIf { torrent })
        return null
    }

    /**
     * The torrent dub the title is watched with («RUS Sound · AniLibria»): the next episodes start with it, and so
     * do the next openings of the player — it is kept with the title, not just while this one is open.
     */
    private val externalAudioLabel: String? get() = anime?.preferredDub

    /** Remembers the dub chosen in «Аудиодорожка» (null — a track of the video itself) for the next time. */
    private fun rememberDub(label: String?) {
        val a = anime ?: return
        if (a.preferredDub == label) return
        anime = a.copy(preferredDub = label)
        // The app's scope, not the player's: the choice is often the last thing done before it is closed.
        c.scope.launch {
            runCatching { c.library.animeDao.setPreferredDub(a.id, label) }
                .onFailure { if (it is CancellationException) throw it else Diag.w(TAG, "Не удалось запомнить озвучку", it) }
        }
    }

    /** The dubs in files of their own of the torrent being opened. */
    private var openedExternalAudio: List<eu.kanade.tachiyomi.animesource.model.Track> = emptyList()

    /** The torrent being opened (its hash). */
    private var openedTorrent: String? = null

    /** Which torrent to close as the player moves from one video to the next. */
    private val handover = TorrentHandover()

    /**
     * Another video is handed to the player: the torrent played before it is closed on TorrServer, so it stops
     * downloading and seeding at once (by itself the server would keep it half a minute; one that never opened —
     * forever). Not another episode of the same torrent. Closed once the player says it let the old stream go
     * ([streamReleased]); the wait here is only a failsafe for a player that never says so.
     */
    private fun torrentChanged(token: Int, hash: String?) {
        val waiting = handover.handed(token, hash) ?: return
        c.scope.launch {
            kotlinx.coroutines.delay(DROP_BACKSTOP_MS)
            handover.timedOut(waiting)?.let { stale ->
                Diag.w(TAG, "Плеер не отпустил прошлый поток за ${DROP_BACKSTOP_MS / 1000} с — закрываем торрент")
                c.torrServer.drop(stale)
            }
        }
    }

    /**
     * The player started on the video it was handed (or gave up on it): whatever it read from the torrent played
     * before is let go of now, so that one can be closed on TorrServer.
     *
     * [token] — the video this is about. The one playing before may still report itself in the moment between a
     * new video being handed over and the player taking it; its word would close the torrent it is still reading.
     */
    fun streamReleased(token: Int) {
        if (state.value.playback?.token == token && mixJob?.isActive != true) releaseExtraTorrents()
        val stale = handover.released(token)
        if (stale.isEmpty()) return
        c.scope.launch { stale.forEach { c.torrServer.drop(it) } }
    }

    /** A dub of the torrent in a file of its own chosen in «Аудиодорожка»: the video opens again at [positionMs] with it. */
    fun chooseExternalAudio(track: eu.kanade.tachiyomi.animesource.model.Track, positionMs: Long) {
        val s = _state.value
        val pb = s.playback ?: return
        if (pb.mix?.audio?.choice?.original == false) return
        mixJob?.cancel()
        rememberDub(track.lang)
        val own = pb.video.audioTracks.filter { a -> s.externalAudio.none { it.url == a.url } }
        Diag.i(TAG, "Внешняя озвучка: ${track.lang}")
        token++
        val video = pb.video.copy(audioTracks = own + track)
        val mix = pb.mix?.let { it.copy(audio = it.audio.copy(video = video)) }
        _state.update {
            it.copy(status = null, playback = pb.copy(token = token, video = video, mix = mix, startPositionMs = positionMs, selectAudioUrl = track.url))
        }
    }

    /**
     * A subtitle or dub file of its own did not load (a broken file of the torrent): the video opens again at
     * [positionMs] without it, and it is not offered again.
     */
    fun withoutBrokenTrack(url: String, positionMs: Long) {
        val pb = _state.value.playback ?: return
        val dub = pb.video.audioTracks.firstOrNull { it.url == url }
        val sub = pb.video.subtitleTracks.firstOrNull { it.url == url }
        val name = (dub ?: sub)?.lang?.ifBlank { null } ?: if (dub != null) "внешняя" else "внешние"
        if (dub != null && dub.lang == externalAudioLabel) rememberDub(null)
        _messages.trySend(if (dub != null) "Озвучка «$name» не загрузилась — без неё" else "Субтитры «$name» не загрузились — без них")
        token++
        _state.update {
            it.copy(
                externalAudio = it.externalAudio.filterNot { e -> e.url == url },
                playback = pb.copy(
                    token = token,
                    video = pb.video.copy(
                        audioTracks = pb.video.audioTracks.filterNot { t -> t.url == url },
                        subtitleTracks = pb.video.subtitleTracks.filterNot { t -> t.url == url },
                    ),
                    startPositionMs = positionMs,
                    selectAudioUrl = pb.selectAudioUrl?.takeIf { it != url },
                ),
            )
        }
    }

    /** A track of the video itself chosen: the next episodes start without a dub of their own file. */
    fun keepOwnAudio() {
        rememberDub(null)
        _state.update { it.copy(playback = it.playback?.copy(selectAudioUrl = null)) }
    }

    /** Why the last torrent did not start. */
    private var lastTorrentProblem = PlaybackProblem.TorrentUnavailable

    /** This player keeps the built-in TorrServer running while it is open. */
    private var holdsTorrServer = false

    /** The torrent [video] as a stream of TorrServer; null — it did not open ([lastTorrentProblem] says why). */
    private suspend fun torrentStream(video: Video, packageSource: HikariSource?): Video? {
        _state.update { it.copy(status = "Подключаем торрент…") }
        if (!holdsTorrServer) {
            holdsTorrServer = true
            c.torrServer.acquire()
        }
        val title = listOf(_state.value.animeTitle, _state.value.episodeTitle).filter { it.isNotBlank() }.joinToString(" — ")
        val meta = _state.value.torrentMeta[video.videoUrl] ?: TorrentMeta.parse(video.videoTitle, video.videoUrl)
        val selectIndex: (suspend (List<TorrServerFile>) -> Int?)? = if (packageSource == null) null else { files ->
            packageSource.selectTorrentFile(video, files)
        }
        return try {
            // Torrentio's episode of a batch is found by its file name: its `index` is not TorrServer's.
            val stream = withHardTimeout(TORRENT_TIMEOUT_MS) {
                c.torrServer.stream(video.videoUrl, title, meta.file, meta.serverIndex, selectIndex, keepHash = openedTorrent) { text ->
                    _state.update { it.copy(status = text) }
                }
            }
            val extra = listOfNotNull(
                stream.audio.size.takeIf { it > 0 }?.let { "аудиофайлов: $it" },
                stream.subtitles.size.takeIf { it > 0 }?.let { "субтитров: $it" },
            ).joinToString(", ").takeIf { it.isNotEmpty() }?.let { " ($it)" }.orEmpty()
            Diag.i(TAG, "Торрент: ${video.videoTitle.lineSequence().firstOrNull()?.ifBlank { null } ?: "видео"} → TorrServer$extra")
            // The subtitles in files of their own join the video; of the dubs only the one chosen before (they are big:
            // every one would be downloaded before the start) — the rest are offered in «Аудиодорожка».
            openedExternalAudio = stream.audio
            openedTorrent = stream.hash
            val chosen = externalAudioLabel?.let { label -> stream.audio.firstOrNull { it.lang == label } }
            video.copy(videoUrl = stream.url, audioTracks = video.audioTracks + listOfNotNull(chosen), subtitleTracks = video.subtitleTracks + stream.subtitles)
        } catch (e: TimeoutCancellationException) {
            Diag.w(TAG, "Торрент не открылся за ${TORRENT_TIMEOUT_MS / 1000} с")
            lastTorrentProblem = PlaybackProblem.TorrentTimeout
            null
        } catch (e: CancellationException) {
            throw e
        } catch (_: TorrentEpisodeMissingException) {
            lastTorrentProblem = PlaybackProblem.TorrentEpisodeMissing
            null
        } catch (_: TorrentsOffException) {
            lastTorrentProblem = PlaybackProblem.TorrentsOff
            null
        } catch (e: Throwable) {
            Diag.w(TAG, "Торрент не открылся", e)
            lastTorrentProblem = PlaybackProblem.TorrentUnavailable
            null
        }
    }

    private var statsJob: Job? = null

    /** While a torrent plays, its peers and speed are asked every couple of seconds (for the spinner). */
    private fun watchTorrent(streamUrl: String?) {
        statsJob?.cancel()
        statsJob = null
        if (streamUrl == null) {
            _state.update { if (it.torrentStats != null) it.copy(torrentStats = null) else it }
            return
        }
        statsJob = viewModelScope.launch {
            var failures = 0
            while (true) {
                val answer = c.torrServer.stats(streamUrl)
                // A question that failed keeps what was said last: the line stays under the spinner while it loads.
                // The throwable itself, not its message: an OkHttp timeout carries none, and «: null» says nothing.
                answer.onFailure { e -> if (failures++ == 2) Diag.w(TAG, "TorrServer не отвечает о раздаче", e) }
                answer.onSuccess { failures = 0 }
                val text = if (answer.isSuccess) answer.getOrNull() ?: "Ищем раздающих…" else null
                _state.update { s ->
                    if (s.playback == null || s.playback.video.videoUrl == streamUrl) s.copy(torrentStats = text ?: s.torrentStats ?: "Ищем раздающих…") else s
                }
                kotlinx.coroutines.delay(2_000)
            }
        }
    }

    private var searchJob: Job? = null
    private var mixJob: Job? = null
    private var rememberedPair: RememberedIncluder? = null
    private val extraTorrents = mutableSetOf<String>()

    private suspend fun searchForPair(s: PlayerState, only: Set<Long>? = null, refresh: Boolean = false) {
        val entry = anime ?: return
        val providers = includerProviders(c.sources.catalogueSources(), s.sourceId, c.settings.current, only)
        val entries = c.sources.entries.value
        fun row(id: Long, name: String) = IncluderSource(id, name, entries[id]?.icon, entries[id]?.iconUrl)
        val available = listOf(row(s.sourceId, s.sourceName)) + providers.map { row(it.id, it.name) }
        val start = s.includer.begin(available, s.sourceId, refresh).copy(searching = only == null)
        _state.update { it.copy(includer = start) }
        val pending = start.sources.filter { it.loading }.mapTo(mutableSetOf()) { it.id }
        if (pending.isEmpty()) return
        // Room uses the local entry id; only SourceFinder needs its external Shikimori/MAL id.
        val catalog = includerAttempt(3_000) {
            val owner = entry.catalogId ?: c.catalogLinker.resolve(entry.id)
            owner?.let { c.library.animeDao.get(it) }
        }
        val known = if (catalog == null || refresh) emptyMap() else {
            val rows = includerAttempt { c.library.animeDao.forCatalog(catalog.id) }.orEmpty()
            knownIncluderEntries(rows, s.animeTitle, catalog.title)
        }
        coroutineScope {
            val search = IncluderSearch(c, this, s, catalog, known)
            val gate = Semaphore(4)
            providers.filter { it.id in pending }.sortedByDescending { it.id in known }.forEach { src ->
                launch {
                    val options = gate.withPermit {
                        if (app.hikari.BuildConfig.DEBUG) Diag.i(TAG, "Source scan started: sourceId=" + src.id + " playbackId=" + s.playback?.token)
                        try {
                            includerAttempt(46_000) { withHardTimeout(45_000) { search.find(src) } }
                        } finally {
                            if (app.hikari.BuildConfig.DEBUG) Diag.i(TAG, "Source scan ended: sourceId=" + src.id + " playbackId=" + s.playback?.token)
                        }
                    }
                    // Publish independently, on Main, never from a timed-out extension or an earlier episode.
                    ensureActive()
                    _state.update { current ->
                        if (current.episode?.id != s.episode?.id) current else
                            current.copy(includer = current.includer.complete(src.id, options))
                    }
                }
            }
        }
    }

    fun findIncluder(refresh: Boolean) {
        val s = _state.value
        if (shortsMode || s.playback == null || !s.includer.shouldSearch(refresh)) return
        loadAllHosters()
        if (refresh) s.hosters.forEachIndexed { index, item ->
            if (item.error != null && item.videos == null) loadHoster(index, force = true)
        }
        searchJob = viewModelScope.launch {
            try {
                searchForPair(s, refresh = refresh)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                _messages.trySend("Не удалось проверить все источники")
            }
            ensureActive()
            _state.update { current ->
                if (current.episode?.id != s.episode?.id) return@update current
                val finished = current.includer.sources.filter { it.loading }.fold(current.includer) { acc, source ->
                    acc.complete(source.id, null)
                }
                current.copy(includer = finished.copy(searching = false, searched = true))
            }
        }
    }

    internal fun confirmHls(token: Int, audio: Boolean) {
        _state.update { state ->
            val playback = state.playback?.takeIf { it.token == token } ?: return@update state
            state.copy(playback = playback.withConfirmedHls(audio))
        }
    }

    private class MixFailure(val reason: String) : Exception()

    private suspend fun mixStream(choice: IncluderChoice, pb: Playback): IncluderStream {
        // Reuse only the other track of this very playback, never a stream from a previous episode.
        pb.mix?.audio?.takeIf { it.choice == choice }?.let { return it }
        pb.mix?.picture?.takeIf { it.choice == choice }?.let { return it }
        if (choice.original) return IncluderStream(choice, pb.video, pb.headers, pb.mimeType, pb.restrictedClient)
        val src = c.sources.get(choice.sourceId) ?: throw SourceMissingException(choice.sourceId)
        if (app.hikari.BuildConfig.DEBUG) Diag.i(TAG, "Selected source resolve: sourceId=" + src.id + " playbackId=" + pb.token)
        val resolved = when (val result = resolve(src, choice.video.copyForResolution(), choice.host)) {
            is ResolvedVideo.Ready -> result.video
            is ResolvedVideo.Failed -> throw MixFailure(result.problem.message)
        }
        if (!c.net.sourceTorrentAllowed(src.id) &&
            (TorrServerClient.isTorrent(resolved.videoUrl) || TorrServerClient.streamTarget(resolved.videoUrl) != null))
            throw MixFailure(app.hikari.net.SOURCE_TORRENT_UNSUPPORTED)
        if (c.net.filteredSourceRouting() && !isAppRoutableMedia(resolved.videoUrl))
            throw MixFailure(PlaybackProblem.SourceMediaRouting.message)
        if (TorrServerClient.isTorrent(resolved.videoUrl)) {
            if (!holdsTorrServer) {
                holdsTorrServer = true
                c.torrServer.acquire()
            }
            val meta = TorrentMeta.parse(resolved.videoTitle, resolved.videoUrl)
            val pkg = (src as? HikariSource)?.takeIf { it.usesTorrents }
            val index: (suspend (List<TorrServerFile>) -> Int?)? = if (pkg == null) null else { files ->
                pkg.selectTorrentFile(resolved, files)
            }
            val stream = withTimeout(TORRENT_TIMEOUT_MS) {
                c.torrServer.stream(resolved.videoUrl, state.value.animeTitle, meta.file, meta.serverIndex, index, openedTorrent)
            }
            stream.hash?.let { extraTorrents.add(it) }
            return IncluderStream(choice, resolved.copy(videoUrl = stream.url, subtitleTracks = stream.subtitles),
                emptyMap(), StreamProbe.guessMime(stream.url), null, stream.hash)
        }
        val headers = VideoResolver.headersFor(src, resolved)
        val probe = when (val result = StreamProbe.probe(videoClient(src), resolved.videoUrl, headers, verify = true)) {
            is StreamProbe.Result.Playable -> result
            is StreamProbe.Result.Broken -> throw MixFailure(result.reason)
        }
        return IncluderStream(choice, resolved, headers.names().associateWith { headers.values(it).joinToString(", ") },
            probe.mimeType, (src as? HikariSource)?.mediaClient)
    }

    private suspend fun preparePair(pair: IncluderPair, pb: Playback, report: (String) -> Unit = {}): IncluderMix? {
        suspend fun open(choice: IncluderChoice, role: String): IncluderStream? = try {
            mixStream(choice, pb)
        } catch (e: Exception) {
            val reason = when (e) {
                is TimeoutCancellationException -> PlaybackProblem.SourceTimeout.message
                is CancellationException -> throw e
                is MixFailure -> e.reason
                is SourceMissingException -> PlaybackProblem.SourceMissing.message
                else -> if (choice.torrent) PlaybackProblem.TorrentUnavailable.message else videoLoadingProblem(e).message
            }
            val message = "$role · ${choice.sourceName} · $reason"
            Diag.w(TAG, "Другой источник · $message")
            report(message)
            null
        }
        val audio = open(pair.audio, "Озвучка") ?: return null
        val picture = if (pair.audio == pair.picture) audio else open(pair.picture, "Видео") ?: return null
        return IncluderMix(audio, picture, pair.remember, pair.best)
    }

    private suspend fun restorePair(pb: Playback): IncluderMix? {
        val pair = rememberedPair ?: return null
        val s = _state.value.copy(playback = pb)
        val selected = setOf(pair.audio.sourceId, pair.picture.sourceId)
        val other = selected - s.sourceId
        _state.update { it.copy(status = "Подбираем потоки для серии…") }
        val restored = try {
            withTimeoutOrNull(25_000) {
                loadAllHosters()
                if (other.isNotEmpty()) searchForPair(s, other)
                if (s.sourceId in selected) {
                    withTimeoutOrNull(4_000) {
                        state.first { candidate ->
                            val local = candidate.copy(playback = pb).localChoices()
                            candidate.hosters.none { it.loading } ||
                                ((pair.audio.sourceId != s.sourceId || local.restore(pair.audio, true) != null) &&
                                    (pair.picture.sourceId != s.sourceId || local.restore(pair.picture, false) != null))
                        }
                    }
                }
                val now = _state.value.copy(playback = pb)
                val pool = now.localChoices() + now.includer.options
                val a = pool.restore(pair.audio, true) ?: return@withTimeoutOrNull null
                val v = pool.restore(pair.picture, false) ?: return@withTimeoutOrNull null
                preparePair(IncluderPair(a, v, true, pair.picture.best), pb)
            }
        } catch (_: TimeoutCancellationException) {
            // A provider can have its own shorter timeout. Keep the original video available.
            currentCoroutineContext().ensureActive()
            null
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            null
        }
        if (restored == null) _messages.trySend("Для этой серии не нашлись выбранные потоки. Включили исходное видео")
        return restored
    }

    fun applyIncluder(pair: IncluderPair?, position: () -> Pair<Long, Boolean>) =
        applyPairs(listOf(pair), position)

    /** Local mirrors may fail independently. Don't replace either part until a whole pair is ready. */
    private fun applyPairs(
        pairs: List<IncluderPair?>, position: () -> Pair<Long, Boolean>, onApplied: () -> Unit = {},
    ) {
        val s = _state.value
        val pb = s.playback ?: return
        if (shortsMode || s.status != null) return
        val choices = s.localChoices() + s.includer.options +
            listOfNotNull(pb.mix?.audio?.choice, pb.mix?.picture?.choice)
        val valid = pairs.filter { it == null || (it.audio in choices && it.picture in choices) }
        if (valid.isEmpty()) {
            _messages.trySend("Варианты для этой серии изменились. Выберите источник ещё раз")
            return
        }
        val first = valid.first()
        if (first?.audio == pb.mix?.audio?.choice && first?.picture == pb.mix?.picture?.choice) {
            rememberedPair = first?.saved()
            if (first != null && pb.mix != null) {
                val updated = pb.mix.copy(best = first.best, remember = first.remember)
                _state.update { it.copy(playback = pb.copy(mix = updated)) }
            }
            onApplied()
            return
        }
        mixJob?.cancel()
        mixJob = viewModelScope.launch {
            _state.update { it.copy(status = "Подключаем потоки…") }
            var issue = "Не удалось подключить поток. Попробуйте другой источник"
            for (pair in valid) {
                val next = pair?.let { preparePair(it, pb) { message -> issue = message } }
                ensureActive()
                if (_state.value.playback?.token != pb.token) return@launch
                if (pair != null && next == null) continue
                rememberedPair = pair?.saved()
                val (ms, playing) = position()
                switchMix(pb, next, ms, playing)
                onApplied()
                return@launch
            }
            _state.update { it.copy(status = null) }
            _messages.trySend(issue)
            releaseExtraTorrents()
        }
    }

    private fun switchMix(pb: Playback, next: IncluderMix?, ms: Long, playing: Boolean) {
        token++
        _state.update { it.copy(status = null, error = null, skipTimes = emptyList(), skip = null, playback = pb.copy(
            token = token, mix = next, startPositionMs = ms.coerceAtLeast(0), resumePlaying = playing,
        )) }
    }

    internal fun includerFailed(failedToken: Int, ms: Long, playing: Boolean, reason: String, failed: FailedMixSide?) {
        val state = _state.value
        val pb = state.playback ?: return
        if (pb.token != failedToken || pb.mix == null || pb.episodeId != state.episode?.id) return
        mixJob?.cancel()
        val kept = pb.recoverMixSide(failed, state.localChoices().firstOrNull { it.original })
        rememberedPair = kept?.let { IncluderPair(it.audio.choice, it.picture.choice, it.remember, it.best).saved() }
        val recovery = when {
            kept == null -> "Вернули исходное видео и звук"
            failed == FailedMixSide.Audio -> "Вернули исходную озвучку, видео не меняли"
            else -> "Вернули исходное видео, озвучку не меняли"
        }
        Diag.w(TAG, "Другой источник · $reason")
        _messages.trySend("$reason $recovery")
        switchMix(pb, kept, ms, playing)
    }

    private fun releaseExtraTorrents() {
        val mix = state.value.playback?.mix
        val active = setOfNotNull(mix?.audio?.torrentHash, mix?.picture?.torrentHash, openedTorrent)
        for (hash in extraTorrents - active) {
            extraTorrents.remove(hash)
            c.scope.launch { c.torrServer.drop(hash) }
        }
    }

    override fun onCleared() {
        extraTorrents.forEach { hash -> c.scope.launch { c.torrServer.drop(hash) } }
        if (holdsTorrServer) c.torrServer.release()
        super.onCleared()
    }

    /** A video picked in the list of all videos: the choices of «Качество» and «Озвучка» no longer apply. */
    fun selectVideo(
        h: Int, v: Int, positionMs: Long, position: () -> Pair<Long, Boolean> = { positionMs to true },
    ) = selectVariants(listOf(h to v), QualityPick.Auto, false, positionMs, position)

    /**
     * Plays the first working one of [variants] — the same dub and quality on different servers — and keeps [pick]
     * for the next episodes; [byDub] — it was chosen in «Озвучка». Nothing restarts when one of them plays already.
     */
    fun selectVariants(
        variants: List<Pair<Int, Int>>, pick: QualityPick, byDub: Boolean, positionMs: Long,
        position: () -> Pair<Long, Boolean> = { positionMs to true },
    ) {
        val src = source ?: return
        val s = _state.value
        val usable = variants.filter { (h, v) -> s.hosters.getOrNull(h)?.videos?.getOrNull(v) != null }
        if (usable.isEmpty()) return
        if (s.playback?.mix != null && s.error == null) {
            val local = s.localChoices()
            val changes = usable.sortedBy { it in failed }.mapNotNull { (h, v) ->
                val host = s.hosters[h]
                local.firstOrNull { it.host == host.name && it.video === host.videos?.getOrNull(v) }
            }.map { s.includerPair(it, audio = byDub, best = pick == QualityPick.Best) }
            if (changes.isNotEmpty()) applyPairs(changes, position) {
                _state.update { it.copy(qualityPick = pick, byDub = byDub, awaitingTorrentChoice = false) }
                forgetPreload()
            }
            return
        }
        mixJob?.cancel()
        if (s.playback != null) rememberedPair = null
        _state.update { it.copy(qualityPick = pick, byDub = byDub, awaitingTorrentChoice = false) }
        // Another dub or quality: the next episode is looked for again, with this one.
        forgetPreload()
        val current = s.playback
        if (current != null && (current.hosterIndex to current.videoIndex) in usable && s.error == null) {
            if (current.mix != null) switchMix(current, null, positionMs, true)
            else _state.update { it.copy(status = null) }
            return
        }
        autoSelected = false
        loadJob?.cancel()
        loadJob = viewModelScope.launch {
            val problems = mutableListOf<PlaybackProblem>()
            // Servers that failed before are tried last.
            for ((h, v) in usable.sortedBy { it in failed }) {
                val item = _state.value.hosters.getOrNull(h) ?: continue
                val video = item.videos?.getOrNull(v) ?: continue
                _state.update { it.copy(status = if (s.torrentSource) "Загрузка..." else "Загружаем «${video.videoTitle.ifBlank { item.name }}»…", error = null) }
                val startMs = if (s.torrentSource && current == null) s.episode?.let(::resumePosition) ?: 0L else positionMs
                val problem = connectVideo(src, h, v, video, item.name, startMs) ?: return@launch
                problems += problem
                failed += h to v
            }
            if (problems.isNotEmpty()) {
                val problem = exhaustedVideoProblem(problems)
                if (_state.value.playback != null && s.error == null) {
                    _state.update { it.copy(status = null) }
                    _messages.send(problem.message)
                } else {
                    showProblem(problem)
                }
            }
        }
    }

    /** Called when ExoPlayer failed. Returns true when another video is tried automatically. */
    internal fun onPlaybackError(problem: PlaybackProblem, positionMs: Long): Boolean {
        val pb = _state.value.playback
        if (pb != null) failed += pb.hosterIndex to pb.videoIndex
        if (pb != null && autoSelected) {
            loadJob?.cancel()
            loadJob = viewModelScope.launch {
                guard {
                    _state.update { it.copy(status = "Видео не запустилось, пробуем другое…") }
                    if (playFirstAvailable(positionMs) != null) showProblem(problem)
                }
            }
            return true
        }
        showProblem(problem)
        return false
    }

    fun retry(positionMs: Long, refreshLink: Boolean = false) {
        val s = _state.value
        val pb = s.playback
        if (pb != null && !refreshLink) {
            failed -= pb.hosterIndex to pb.videoIndex
            token++
            _state.update { it.copy(error = null, status = null, playback = pb.copy(token = token, startPositionMs = positionMs)) }
            return
        }
        val ep = s.episode
        if (ep == null) {
            val key = opened ?: return
            opened = null
            open(key.first, key.second)
            return
        }
        loadJob?.cancel()
        loadJob = viewModelScope.launch {
            guard { loadEpisode(ep, s.playlist, resumeAtMs = positionMs.takeIf { refreshLink && pb != null }) }
        }
    }

    fun saveProgress(positionMs: Long, durationMs: Long, episodeId: Long) {
        val ep = _state.value.episode ?: return
        if (ep.id != episodeId || durationMs <= 0 || positionMs < 0) return
        lookUpSkipTimes(ep, durationMs)
        maybePreloadNext(positionMs, durationMs)
        // Incognito: nothing is remembered — no progress, no history, no marks on Shikimori.
        if (c.settings.current.incognito) return
        val position = positionMs.coerceAtMost(durationMs)
        val seen = position * 100 >= durationMs * c.settings.current.markSeenPercent
        c.scope.launch { runCatching { c.library.saveProgress(ep.id, position, durationMs, seen) } }
        if (seen && !ep.seen) syncWatched(ep)
    }

    private var syncedEpisode = -1L

    /** Marks the episode in the user's shikimori.rip list once it counts as watched (once per episode). */
    private fun syncWatched(ep: EpisodeEntity) {
        if (syncedEpisode == ep.id) return
        syncedEpisode = ep.id
        val account = c.shikimoriAccount
        if (!c.settings.current.shikimoriSync || !account.loggedIn) return
        val number = ep.episodeNumber
        if (number < 1f || number % 1f != 0f) return
        val a = anime ?: return
        c.scope.launch {
            try {
                val malId = malIdOf(a)
                if (malId == null) {
                    Diag.w(TAG, "Shikimori: тайтл не связан с каталогом, отметить нельзя")
                    return@launch
                }
                val total = try {
                    c.shikimori.details(malId)?.episodes ?: 0
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Throwable) {
                    0
                }
                val plan = account.markWatched(malId, number.toInt(), total)
                // «Смотрю» / «Просмотрено» on the site moves the title in «Избранном» too.
                if (plan != null) c.listSync.onRemoteStatus(malId, plan.status)
                if (plan != null) Diag.i(TAG, "Shikimori.rip: ${number.toInt()} серия отмечена (${plan.status})")
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                Diag.w(TAG, "Shikimori.rip: ${e.message}")
            }
        }
    }

    /** READY has a real picture duration before the first five-second progress update, even on pause. */
    internal fun prepareSkipTimes(pb: Playback, durationMs: Long) {
        val state = _state.value
        val ep = state.episode ?: return
        if (shortsMode || durationMs <= 0 || state.playback?.token != pb.token || ep.id != pb.episodeId) return
        lookUpSkipTimes(ep, durationMs)
    }

    /** Join the episode's single lookup briefly. A late answer is still usable on manual realignment. */
    internal suspend fun syncOpening(pb: Playback, durationMs: Long): List<TimeStamp> {
        if (durationMs <= 0 || skipLookup != pb.episodeId || !c.settings.current.aniSkip) return emptyList()
        skipLookupJob?.takeIf { it.isActive }?.let { job -> withTimeoutOrNull(1_500L) { job.join() } }
        val state = _state.value
        if (state.playback?.token != pb.token || state.episode?.id != pb.episodeId ||
            skipLookup != pb.episodeId || skipLengthToken != pb.token || !c.settings.current.aniSkip
        ) return emptyList()
        val dub = state.hosters.getOrNull(pb.hosterIndex)?.name.orEmpty()
        return pb.syncOpenings(skipMarks, durationMs, c.skipShifts.get(state.animeId, dub))
    }

    /**
     * AniSkip marks of [ep]: asked once per episode, then placed on the video now playing — again after every
     * switch of the dub or the video, since another dub can have its own intro or a banner before the opening.
     */
    private fun lookUpSkipTimes(ep: EpisodeEntity, durationMs: Long) {
        val state = _state.value
        val playback = state.playback ?: return
        if (durationMs <= 0 || playback.episodeId != ep.id || state.episode?.id != ep.id) return
        if (!c.settings.current.aniSkip) {
            skipPlacedFor = null
            if (state.skip != null) _state.update { it.copy(skipTimes = emptyList(), skip = null) }
            return
        }
        skipLengthMs = durationMs
        skipLengthToken = playback.token
        val retry = skipLookup == ep.id
        val retryAt = skipRetryAtMs
        if (retry && (retryAt == null || SystemClock.elapsedRealtime() < retryAt)) {
            placeSkipMarks()
            return
        }
        val pair = playback.mix
        val matchingAudio = pair != null && pair.audio !== pair.picture
        if (!matchingAudio && !needsAniSkip((pair?.picture?.video ?: playback.video).timestamps)) return
        val number = ep.episodeNumber
        if (!number.isFinite() || number < 1f || number % 1f != 0f || number.toDouble() > Int.MAX_VALUE) return
        val a = anime?.takeIf { it.id == ep.animeId } ?: return
        skipLookup = ep.id
        skipRetryAtMs = null
        skipLookupJob = viewModelScope.launch {
            val marks = try {
                val malId = malIdOf(a)?.takeIf { it > 0 } ?: return@launch
                if (!c.settings.current.aniSkip || _state.value.episode?.id != ep.id) return@launch
                c.aniSkip.marks(malId, number.toInt(), durationMs)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                if (!retry && _state.value.episode?.id == ep.id && isActive) {
                    skipRetryAtMs = SystemClock.elapsedRealtime() + 10_000L
                }
                Diag.w(TAG, "AniSkip: ${e.message}")
                return@launch
            }
            if (marks.isEmpty() || _state.value.episode?.id != ep.id) return@launch
            skipMarks = marks
            skipPlacedFor = null
            placeSkipMarks()
        }
    }

    /** Puts the AniSkip marks on the video now playing, by its length and the dub's correction. */
    private fun placeSkipMarks() {
        val s = _state.value
        val pb = s.playback ?: return
        if (!c.settings.current.aniSkip || skipMarks.isEmpty() || skipLengthMs <= 0 ||
            skipLengthToken != pb.token || pb.episodeId != s.episode?.id
        ) return
        val lengthSec = skipLengthMs / 1000.0
        val key = pb.token.toString() + "|" + lengthSec.roundToLong()
        if (key == skipPlacedFor) return
        skipPlacedFor = key
        val dub = s.hosters.getOrNull(pb.hosterIndex)?.name.orEmpty()
        val picture = pb.mix?.picture
        val external = picture?.choice?.original == false
        val native = mergedChapters((picture?.video ?: pb.video).timestamps, emptyList())
        val editableEnding = !external && native.none { it.type == ChapterType.Ending }
        val shift = if (external) SkipShift() else c.skipShifts.get(s.animeId, dub)
        val placed = SkipAlign.align(skipMarks, lengthSec, shift)
        val info = SkipInfo(
            dub = dub,
            ending = placed.ending.takeIf { editableEnding },
            manual = !shift.isEmpty,
            hasEnding = editableEnding && skipMarks.any { it.type == ChapterType.Ending },
        )
        Diag.i(
            TAG,
            "AniSkip «" + dub + "», " + lengthSec.roundToLong() + " с: " +
                placed.parts.joinToString { p -> p.mark.type.name + " " + p.how.name.lowercase() + " " + signedSeconds(p.shift) }
                    .ifEmpty { "метки не подошли к этому видео" },
        )
        _state.update { st -> if (st.playback?.token == pb.token) st.copy(skipTimes = placed.stamps, skip = info) else st }
    }

    fun markEnding(positionMs: Long) {
        val s = _state.value
        val info = s.skip?.takeIf { it.hasEnding } ?: return
        val part = info.ending
            ?: SkipAlign.nearest(skipMarks, skipLengthMs / 1000.0, ending = true)
            ?: return
        val at = positionMs / 1000.0
        val old = c.skipShifts.get(s.animeId, info.dub)
        val shift = old.copy(tail = SkipAlign.tailFor(part, at))
        c.skipShifts.set(s.animeId, info.dub, shift)
        skipPlacedFor = null
        placeSkipMarks()
        val moved = part.delta - (shift.tail ?: 0.0)
        _messages.trySend("Эндинг " + signedSeconds(moved) + " к AniSkip — запомнили для «" + info.dub + "»")
    }

    /** Forgets the hand correction of this dub: the marks are placed by the video's length again. */
    fun resetSkipShift() {
        val s = _state.value
        val info = s.skip ?: return
        c.skipShifts.set(s.animeId, info.dub, SkipShift())
        skipPlacedFor = null
        placeSkipMarks()
        _messages.trySend("Поправка для «" + info.dub + "» сброшена")
    }

    /** MyAnimeList id of [a]: Shikimori uses the same ids. */
    private suspend fun malIdOf(a: AnimeEntity): Long? {
        if (a.source == Shikimori.SOURCE_ID) return Shikimori.idFromUrl(a.url)
        val catalogId = a.catalogId ?: c.catalogLinker.resolve(a.id) ?: return null
        val catalog = c.library.animeDao.get(catalogId) ?: return null
        return Shikimori.idFromUrl(catalog.url)
    }

    /** [countdown] — the screen shows «Следующая серия через 5» and starts the next one itself. */
    fun onEnded(durationMs: Long, episodeId: Long, countdown: Boolean = false) {
        if (durationMs > 0) saveProgress(durationMs, durationMs, episodeId)
        if (!countdown && c.settings.current.autoplayNext && _state.value.hasNext) playNext()
    }

    private fun updateHoster(index: Int, block: (HosterItem) -> HosterItem) {
        _state.update { s ->
            if (index !in s.hosters.indices) s else s.copy(hosters = s.hosters.toMutableList().also { it[index] = block(it[index]) })
        }
    }

    private fun HosterItem.withProblem(problem: PlaybackProblem): HosterItem =
        copy(loading = false, error = problem.message, problem = problem)

    private fun showProblem(problem: PlaybackProblem) {
        _state.update { it.copy(status = null, error = problem.message, errorRecovery = problem.recovery) }
    }

    private suspend fun guard(block: suspend () -> Unit) {
        try {
            block()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            Diag.w(TAG, "Не удалось открыть воспроизведение", e)
            showProblem(if (e is SourceMissingException) PlaybackProblem.SourceMissing else PlaybackProblem.Unknown)
        }
    }

    /**
     * Like [withTimeout], but returns on time even when [block] is stuck in blocking I/O — common in
     * extension code. The work is left to finish in the background and its result is dropped.
     */
    private suspend fun <T> withHardTimeout(ms: Long, block: suspend () -> T): T {
        val work = viewModelScope.async(Dispatchers.IO) { block() }
        try {
            return withTimeout(ms) { work.await() }
        } finally {
            if (!work.isCompleted) work.cancel()
        }
    }

    companion object {
        private const val TAG = "Player"

        /** How long a ready lower-priority server waits for a slower preferred one. */
        private const val GRACE_MS = 2_500L

        /** How long the servers may take to show whether they have the dub watched before. */
        private const val PREFERRED_WAIT_MS = 6_000L
        private const val EPISODE_TIMEOUT_MS = 60_000L
        private const val HOSTER_TIMEOUT_MS = 25_000L
        private const val RESOLVE_TIMEOUT_MS = 20_000L
        private const val SLOW_HINT_MS = 8_000L

        /** A magnet waits for its file list from the peers. */
        private const val TORRENT_TIMEOUT_MS = 75_000L

        /** A player that never said it let the previous stream go: the torrent behind it is closed anyway. */
        private const val DROP_BACKSTOP_MS = 20_000L

        /** The next episode is looked for this long before the end of the one playing. */
        private const val PRELOAD_BEFORE_END_MS = 3 * 60_000L

        /** Videos of the next episode tried in advance before giving up (the player tries the rest itself). */
        private const val PRELOAD_TRIES = 3

        /** How long a switch to the next episode waits for its preload that is still running. */
        private const val PRELOAD_JOIN_MS = 15_000L

        /** Links of many servers expire: a video found longer ago is looked for again. */
        private const val PREPARED_TTL_MS = 20 * 60_000L

        fun episodeTitle(ep: EpisodeEntity): String {
            val number = episodeNumberText(ep.episodeNumber)
            val name = ep.name.trim()
            return when {
                name.isEmpty() && number != null -> "Серия $number"
                number != null && !name.contains(number) -> "Серия $number · $name"
                else -> name
            }
        }
    }
}
