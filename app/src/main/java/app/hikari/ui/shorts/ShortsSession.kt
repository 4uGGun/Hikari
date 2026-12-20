@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)

package app.hikari.ui.shorts

import android.content.Context
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.MediaSource
import app.hikari.AppContainer
import app.hikari.catalog.Shikimori
import app.hikari.catalog.CatalogFilter
import app.hikari.data.db.CategoryEntity
import app.hikari.data.ShortsCaptionStyle
import app.hikari.data.ShortsTitleMode
import app.hikari.player.feedTitleKey
import kotlinx.coroutines.yield
import app.hikari.data.toSEpisode
import app.hikari.player.HikariRenderersFactory
import app.hikari.player.ShortsClip
import app.hikari.player.ShortsClipPicker
import app.hikari.player.ShortsEpisode
import app.hikari.player.ShortsFeed
import app.hikari.player.ShortsLengthPreset
import app.hikari.player.StreamProbe
import app.hikari.player.VideoChoices
import app.hikari.player.VideoResolver
import app.hikari.sources.HikariSource
import app.hikari.torrent.TorrServerClient
import app.hikari.ui.player.Playback
import app.hikari.ui.player.ShortsMediaSourceFactory
import eu.kanade.tachiyomi.animesource.model.Video
import eu.kanade.tachiyomi.animesource.model.TimeStamp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.cancelChildren
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.withTimeoutOrNull
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger

internal data class ShortsPreparedClip(
    val index: Int,
    val episode: ShortsEpisode,
    val playback: Playback,
    val clip: ShortsClip,
    val durationMs: Long,
    val timestamps: List<TimeStamp>,
    val mediaItem: MediaItem,
)

/** Publish both page bindings together, so a prepared page never loses its video surface. */
internal data class ShortsPlayers(
    val active: ExoPlayer,
    val standby: ExoPlayer,
    val activeIndex: Int = -1,
    val previewIndex: Int? = null,
) {
    fun forPage(index: Int): Player? = when (index) {
        activeIndex -> active
        previewIndex -> standby
        else -> null
    }

    fun select(index: Int): ShortsPlayers = when {
        index == previewIndex -> ShortsPlayers(standby, active, index)
        index < activeIndex -> ShortsPlayers(standby, active, index, activeIndex)
        index == activeIndex -> this
        else -> copy(activeIndex = index, previewIndex = null)
    }
}

internal data class ShortsSessionState(
    val players: ShortsPlayers? = null,
    val loading: Boolean = true,
    val episodes: List<ShortsEpisode> = emptyList(),
    val prepared: Map<Int, ShortsPreparedClip> = emptyMap(),
    val preparing: Set<Int> = emptySet(),
    val failed: Set<Int> = emptySet(),
    val feedNotice: String? = null,
) {
    // Stable source indices keep preloaded players and saved positions attached to the right clip.
    fun visibleIndices() = episodes.indices.filterNot { it in failed }
    fun ahead(index: Int) = ((index + 1)..episodes.lastIndex).asSequence()
        .filterNot { it in failed }.take(ShortsFeed.QUEUE_SIZE).toList()
}

// Resume near-finished clips from the beginning instead of showing just the last second.
internal fun shortsResumePosition(positionMs: Long, durationMs: Long): Long =
    if (positionMs >= durationMs - 2_000L) 0L else positionMs.coerceAtLeast(0L)

/** Owns the Shorts-only players and starts preparing clips as soon as the tab is available. */
internal class ShortsSession(context: Context, private val container: AppContainer) {
    private val context = context.applicationContext
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val stateFlow = MutableStateFlow(ShortsSessionState())
    val state: StateFlow<ShortsSessionState> = stateFlow.asStateFlow()
    val settings get() = container.settings.state
    val models get() = container.shortsModels
    val filterLists by lazy { container.library.categoryDao.observeAll() }
    val captions by lazy { ShortsCaptions(context, container, state) }

    private var preloader: ShortsPreloader? = null
    private val players get() = stateFlow.value.players
    private val player get() = players?.active
    private var clipLengthSeconds = container.settings.current.shortsDurationSeconds
    private var durationChangeJob: Job? = null
    private var startJob: Job? = null
    private data class FeedSettings(val mode: ShortsTitleMode, val filter: CatalogFilter)
    private var feedSettings: FeedSettings? = null
    private val quickPrefsPlayback = ShortsQuickPrefsPlayback()
    private val catalogLoads = mutableListOf<Job>()
    private var refillJob: Job? = null
    private var lastRefillAtMs = -REFILL_COOLDOWN_MS
    private val seenCatalogIds = mutableSetOf<Long>()
    var generation = 0
        private set
    private val requests = mutableMapOf<Int, Deferred<ShortsPreparedClip?>>()
    private var selectedIndex = -1
    private var started = false
    private var resumeAfterForeground = false
    private val episodePositions = mutableMapOf<Int, Long>()
    @Volatile private var foreground = true
    @Volatile private var currentIndex = -1
    private var feedPool: List<ShortsEpisode> = emptyList()
    private var feedCycle: List<ShortsEpisode> = emptyList()
    private var feedCycleOffset = 0

    val lastViewedIndex: Int get() = currentIndex

    fun savedPosition(index: Int): Long = episodePositions[index] ?: 0L

    fun markFailed(index: Int) {
        val state = stateFlow.value
        val episode = state.episodes.getOrNull(index) ?: return
        if (index in state.failed) return
        preloader?.discard(index)
        if (index == state.players?.activeIndex) setPlaybackWanted(false)
        // Prevent an endless loop through the same unavailable episodes when the pool is small.
        feedPool = feedPool.filterNot { it.episodeId == episode.episodeId }
        feedCycle = feedCycle.drop(feedCycleOffset).filterNot { it.episodeId == episode.episodeId }
        feedCycleOffset = 0
        // A short pool can already contain later copies of this episode. Keep any successful ones.
        val failed = state.episodes.indices.filter { i ->
            i == index || (i > index && state.episodes[i].episodeId == episode.episodeId && i !in state.prepared)
        }.toSet()
        stateFlow.update { it.copy(failed = it.failed + failed, prepared = it.prepared - index) }
        for (other in failed) if (other != index) requests.remove(other)?.cancel()
        scope.launch {
            yield() // Let the failed request unwind before filling the vacant preload slot.
            if (started && foreground && selectedIndex !in stateFlow.value.failed) prefetchAhead(selectedIndex)
        }
    }

    fun retryFeed() {
        releaseFeed()
        start()
    }

    fun start() {
        val current = container.settings.current
        val selected = FeedSettings(current.shortsTitleMode, current.shortsFilter)
        if (started && feedSettings == selected) return
        catalogLoads.removeAll { it.isCompleted }
        val drainingLoads = catalogLoads.toList()
        if (started) releaseFeed()
        started = true
        feedSettings = selected
        generation++
        val runId = generation
        clipLengthSeconds = container.settings.current.shortsDurationSeconds
        startJob = scope.launch {
            try {
                // A canceled IO read may still be unwinding. Don't overlap with its replacement.
                drainingLoads.joinAll()
                initializePlayers()
                val batch = ShortsFeed.load(container, mode = selected.mode, filter = selected.filter)
                if (runId != generation || !started) return@launch
                feedPool = batch.episodes
                seenCatalogIds += batch.episodes.mapNotNull { it.catalogMalId }
                feedCycle = emptyList()
                feedCycleOffset = 0
                stateFlow.update { it.copy(episodes = batch.episodes, loading = false, feedNotice = batch.fallbackNotice) }
                prefetchAhead(-1)
            } catch (error: CancellationException) {
                throw error
            } catch (_: Exception) {
                if (runId == generation && started) stateFlow.update {
                    it.copy(loading = false, feedNotice = "Не удалось загрузить подборку.")
                }
            }
        }.also(::trackCatalogLoad)
    }

    private fun trackCatalogLoad(job: Job) {
        catalogLoads.removeAll { it.isCompleted }
        if (!job.isCompleted) catalogLoads += job
    }

    private fun initializePlayers() {
        if (preloader != null) return
        val rendererFactory = HikariRenderersFactory(context)
        val queue = ShortsPreloader(context, rendererFactory)
        preloader = queue
        val audio = AudioAttributes.Builder()
            .setUsage(C.USAGE_MEDIA)
            .setContentType(C.AUDIO_CONTENT_TYPE_MOVIE)
            .build()
        fun createPlayer() = queue.buildPlayer(
            ExoPlayer.Builder(context, rendererFactory)
                .setAudioAttributes(audio, true)
                .setHandleAudioBecomingNoisy(true),
        ).apply {
            trackSelectionParameters = trackSelectionParameters.buildUpon()
                .setTrackTypeDisabled(C.TRACK_TYPE_TEXT, true)
                .setPreferredAudioLanguage("ru")
                .build()
        }
        val pair = ShortsPlayers(createPlayer(), createPlayer().apply { volume = 0f })
        stateFlow.update { it.copy(players = pair) }
    }

    /** Start the selected item first, then all five neighbours without waiting for its network request. */
    fun prefetchAhead(index: Int) {
        if (!started) return
        selectedIndex = index
        val state = stateFlow.value
        val missing = ShortsFeed.QUEUE_SIZE - state.ahead(index).size
        if (missing > 0) {
            refillCatalog()
            ensureInfiniteTail(state.episodes.lastIndex + missing)
        }
        val ahead = stateFlow.value.ahead(index)
        val wanted = listOfNotNull(index.takeIf { it >= 0 }) + ahead
        for (old in requests.keys.filter { it !in wanted }) requests.remove(old)?.cancel()
        preloader?.retain(if (foreground) wanted else emptyList())
        val episodes = stateFlow.value.episodes
        if (foreground) prefetchKinds(ahead)
        for (next in wanted) {
            if (!foreground && next != index) {
                requests.remove(next)?.cancel()
                continue
            }
            val episode = episodes.getOrNull(next) ?: continue
            val state = stateFlow.value
            if (next in state.failed) continue
            val prepared = state.prepared[next]
            if (prepared == null) {
                if (requests[next]?.isActive != true) requests[next] = scope.async { prepareClip(next, episode) }
            } else if (next in ahead) {
                bufferAhead(prepared)
            }
        }
    }

    suspend fun awaitPrepared(index: Int): ShortsPreparedClip? =
        stateFlow.value.prepared[index] ?: requests[index]?.await()

    private suspend fun prepareClip(index: Int, episode: ShortsEpisode): ShortsPreparedClip? {
        stateFlow.update { it.copy(preparing = it.preparing + index) }
        return try {
            val playback = withTimeoutOrNull(45_000L) { ShortsStreamResolver.resolve(container, episode) } ?: run {
                markFailed(index)
                return null
            }
            val fullSource = ShortsMediaSourceFactory.create(context, container, playback) ?: run {
                markFailed(index)
                return null
            }
            val duration = preloader?.probeDuration(fullSource) ?: run {
                markFailed(index)
                return null
            }
            val timestamps = ShortsStreamResolver.timestamps(container, episode, playback, duration)
            val clip = ShortsClipPicker.pick(
                duration,
                timestamps,
                clipDurationMs = ShortsLengthPreset.fromSeconds(clipLengthSeconds).durationMs,
            ) ?: run {
                markFailed(index)
                return null
            }
            val clippedSource = ShortsMediaSourceFactory.create(context, container, playback, clip = clip) ?: run {
                markFailed(index)
                return null
            }
            currentCoroutineContext().ensureActive()
            val prepared = ShortsPreparedClip(index, episode, playback, clip, duration, timestamps, clippedSource.mediaItem)
            stateFlow.update {
                it.copy(
                    prepared = it.prepared + (index to prepared),
                    failed = it.failed - index,
                )
            }
            bufferAhead(prepared, clippedSource)
            prepared
        } catch (error: CancellationException) {
            throw error
        } catch (_: Throwable) {
            currentCoroutineContext().ensureActive()
            markFailed(index)
            null
        } finally {
            stateFlow.update { it.copy(preparing = it.preparing - index) }
        }
    }

    private fun prefetchKinds(ahead: List<Int>) {
        val episodes = stateFlow.value.episodes
        val targets = ahead.asSequence().map { episodes[it] }
            .filter { it.catalogMalId != null && it.mediaKind == null }
        val ids = targets.mapNotNull { it.catalogMalId }.distinct().filter { kindLookups.add(it) }.toList()
        if (ids.isEmpty()) return
        scope.launch {
            val kinds = withTimeoutOrNull(KIND_TIMEOUT_MS) {
                try {
                    container.shikimori.kinds(ids)
                } catch (error: CancellationException) {
                    throw error
                } catch (_: Throwable) {
                    emptyMap()
                }
            }.orEmpty()
            if (kinds.isNotEmpty()) {
                stateFlow.update { state ->
                    state.copy(episodes = state.episodes.map { episode ->
                        val kind = episode.catalogMalId?.let(kinds::get)
                        if (kind == null) episode else episode.copy(
                            mediaKind = if (kind == "movie") "Фильм" else "Сериал",
                        )
                    })
                }
            }
        }
    }

    private val kindLookups = ConcurrentHashMap.newKeySet<Long>()

    /** Extends the queue from another shuffled pass before the viewer reaches its current end. */
    private fun ensureInfiniteTail(lastIndex: Int) {
        if (feedPool.isEmpty() || lastIndex < 0) return
        val currentEpisodes = stateFlow.value.episodes
        val episodes = currentEpisodes.toMutableList()
        while (episodes.lastIndex < lastIndex) {
            if (feedCycleOffset >= feedCycle.size) {
                val previous = episodes.lastOrNull()
                feedCycle = ShortsFeed.nextCycle(feedPool, previous?.libraryAnimeId, previousCatalogId = previous?.catalogMalId)
                feedCycleOffset = 0
            }
            val next = feedCycle.getOrNull(feedCycleOffset++) ?: break
            episodes += next
        }
        if (episodes.size != currentEpisodes.size) stateFlow.update { it.copy(episodes = episodes) }
    }

    private fun refillCatalog() {
        val selected = feedSettings ?: return
        val state = stateFlow.value
        if (!foreground || selectedIndex < 0 || state.loading || refillJob?.isActive == true ||
            seenCatalogIds.size >= MAX_CATALOG_TITLES
        ) return
        val now = android.os.SystemClock.elapsedRealtime()
        if (now - lastRefillAtMs < REFILL_COOLDOWN_MS) return
        lastRefillAtMs = now
        val runId = generation
        val excluded = seenCatalogIds.toSet()
        refillJob = scope.launch {
            val fresh = try {
                ShortsFeed.load(container, mode = selected.mode, filter = selected.filter,
                    excludedMalIds = excluded, onlyNew = true).episodes
            } catch (error: CancellationException) {
                throw error
            } catch (_: Exception) {
                emptyList()
            }
            if (!started || runId != generation || feedSettings != selected) return@launch
            val known = feedPool.mapTo(mutableSetOf(), ShortsEpisode::feedTitleKey)
            val added = fresh.filter { known.add(it.feedTitleKey()) }.take(MAX_CATALOG_TITLES - seenCatalogIds.size)
            if (added.isNotEmpty()) {
                seenCatalogIds += added.mapNotNull { it.catalogMalId }
                feedPool = (feedPool + added).takeLast(MAX_CATALOG_TITLES)
                stateFlow.update { it.copy(episodes = it.episodes + added, feedNotice = null) }
                prefetchAhead(selectedIndex)
            }
        }.also(::trackCatalogLoad)
    }

    private fun bufferAhead(prepared: ShortsPreparedClip, source: MediaSource? = null) {
        val pair = players ?: return
        val index = prepared.index
        val ahead = stateFlow.value.ahead(selectedIndex)
        if (!foreground || index !in ahead || pair.forPage(index) != null) return
        if (index == ahead.firstOrNull() && selectedIndex == currentIndex) {
            warmPreviewFor(index)
        } else {
            preloader?.enqueue(index, savedPosition(index)) {
                source ?: ShortsMediaSourceFactory.create(context, container, prepared.playback, clip = prepared.clip)
            }
        }
    }

    private fun warmPreviewFor(index: Int) {
        val pair = players ?: return
        val queue = preloader ?: return
        if (!foreground || pair.previewIndex == index) return
        val prepared = stateFlow.value.prepared[index] ?: return
        pair.standby.pause()
        pair.standby.volume = 0f
        val attached = queue.attach(pair.standby, index, savedPosition(index).coerceAtMost(prepared.clip.durationMs - 1)) {
            ShortsMediaSourceFactory.create(context, container, prepared.playback, clip = prepared.clip)
        }
        if (attached) stateFlow.update { it.copy(players = pair.copy(previewIndex = index)) }
    }

    fun setCaptionStyle(value: ShortsCaptionStyle) = container.settings.setShortsCaptionStyle(value)
    fun setCaptionHeight(value: Int) = container.settings.setShortsCaptionHeight(value)

    fun setCropZoom(value: Float) {
        container.settings.setShortsCropZoom(value)
    }

    fun setAmbientLight(value: Boolean) {
        container.settings.setShortsAmbientLight(value)
    }

    fun setFeedPrefs(mode: ShortsTitleMode, filter: CatalogFilter) {
        val current = container.settings.current
        if (mode == current.shortsTitleMode && filter == current.shortsFilter) return
        quickPrefsPlayback.replacementRequested(player?.playWhenReady == true || resumeAfterForeground)
        container.settings.setShortsFeedPrefs(mode, filter)
    }

    fun setQuickPrefsOpen(open: Boolean, resumePrevious: Boolean = true) {
        if (open) {
            quickPrefsPlayback.open()
        } else if (quickPrefsPlayback.close(resumePrevious) && (players?.activeIndex ?: -1) >= 0) {
            setPlaybackWanted(true)
        }
    }

    fun setClipLengthSeconds(value: Int) {
        val seconds = ShortsLengthPreset.fromSeconds(value).seconds
        if (seconds == clipLengthSeconds) return
        clipLengthSeconds = seconds
        container.settings.setShortsDurationSeconds(seconds)
        durationChangeJob?.cancel()
        durationChangeJob = scope.launch {
            val pair = players ?: return@launch
            if (pair.previewIndex != null) {
                pair.standby.clearMediaItems()
                preloader?.detach(pair.standby)
                stateFlow.update { it.copy(players = pair.copy(previewIndex = null)) }
            }
            val replacements = stateFlow.value.prepared.values
                .filter { it.index > currentIndex }
                .sortedBy { it.index }
            for (old in replacements) {
                val clip = ShortsClipPicker.pick(
                    old.durationMs,
                    old.timestamps,
                    clipDurationMs = ShortsLengthPreset.fromSeconds(seconds).durationMs,
                ) ?: continue
                val source = ShortsMediaSourceFactory.create(context, container, old.playback, clip = clip) ?: continue
                preloader?.discard(old.index)
                episodePositions.remove(old.index)
                val updated = old.copy(clip = clip, mediaItem = source.mediaItem)
                stateFlow.update {
                    it.copy(
                        prepared = it.prepared + (old.index to updated),
                    )
                }
            }
            prefetchAhead(selectedIndex)
        }
    }

    suspend fun libraryListSelection(animeId: Long): Pair<List<CategoryEntity>, Long?> {
        val categories = container.library.ensureCategories()
        val current = container.library.categoryDao.linkOf(animeId)?.categoryId
        return categories to current
    }

    suspend fun createLibraryList(name: String): Long = container.listSync.createList(name)

    fun addToLibrary(episode: ShortsEpisode, categoryId: Long) {
        stateFlow.update { state ->
            state.copy(episodes = state.episodes.map { item ->
                if (item.libraryAnimeId == episode.libraryAnimeId) item.copy(inLibrary = true) else item
            })
        }
        scope.launch {
            try {
                container.listSync.putInList(episode.libraryAnimeId, categoryId)
            } catch (error: CancellationException) {
                throw error
            } catch (_: Throwable) {
                stateFlow.update { state ->
                    state.copy(episodes = state.episodes.map { item ->
                        if (item.libraryAnimeId == episode.libraryAnimeId) item.copy(inLibrary = episode.inLibrary) else item
                    })
                }
            }
        }
    }

    fun setForeground(value: Boolean) {
        if (foreground == value) return
        foreground = value
        if (!value) {
            resumeAfterForeground = player?.playWhenReady == true
            player?.pause()
            players?.standby?.pause()
        }
        if (started) prefetchAhead(selectedIndex)
        if (value && resumeAfterForeground && quickPrefsPlayback.mayAutoplay) {
            player?.play()
        }
        if (value) resumeAfterForeground = false
    }

    fun play(prepared: ShortsPreparedClip, positionMs: Long = 0L, asHls: Boolean = false) {
        val pair = players ?: return
        val queue = preloader ?: return
        val next = pair.select(prepared.index)
        val promoted = pair.previewIndex == prepared.index
        val reuse = !asHls && (promoted || pair.activeIndex == prepared.index) &&
            next.active.currentMediaItem?.mediaId == prepared.mediaItem.mediaId &&
            next.active.playerError == null && next.active.playbackState != Player.STATE_IDLE &&
            next.active.playbackState != Player.STATE_ENDED
        if (next.standby !== pair.standby || pair.previewIndex != next.previewIndex) {
            next.standby.pause()
            next.standby.volume = 0f
            if (next.previewIndex == null) {
                next.standby.clearMediaItems()
                queue.detach(next.standby)
            }
        }
        if (reuse && positionMs == 0L && next.active.duration > 0 &&
            next.active.currentPosition > 0 && shortsResumePosition(next.active.currentPosition, next.active.duration) == 0L
        ) {
            next.active.seekTo(0L)
        }
        if (!reuse) {
            if (asHls) queue.discard(prepared.index)
            val position = positionMs.coerceIn(0L, prepared.clip.durationMs - 1)
            val attached = queue.attach(next.active, prepared.index, position) {
                ShortsMediaSourceFactory.create(context, container, prepared.playback, asHls = asHls, clip = prepared.clip)
            }
            if (!attached) {
                markFailed(prepared.index)
                return
            }
        }
        currentIndex = prepared.index
        stateFlow.update { it.copy(players = next) }
        next.active.volume = 1f
        next.active.playWhenReady = foreground && quickPrefsPlayback.mayAutoplay
        resumeAfterForeground = !foreground && quickPrefsPlayback.mayAutoplay
        // A reverse swipe can free the old standby, which is still within the next five.
        prefetchAhead(currentIndex)
    }

    fun setPlaying(playing: Boolean) {
        quickPrefsPlayback.userTookControl()
        setPlaybackWanted(playing)
    }

    private fun setPlaybackWanted(playing: Boolean) {
        resumeAfterForeground = playing && !foreground
        if (playing && foreground) player?.play() else player?.pause()
    }

    fun seekTo(positionMs: Long) { player?.seekTo(positionMs) }

    fun pauseAndRemember() {
        val pair = players ?: return
        if (pair.activeIndex >= 0 && pair.active.duration > 0 && pair.activeIndex !in stateFlow.value.failed) {
            episodePositions[pair.activeIndex] = shortsResumePosition(pair.active.currentPosition, pair.active.duration)
        }
        setPlaybackWanted(false)
    }

    fun release() {
        quickPrefsPlayback.reset()
        releaseFeed()
    }

    private fun releaseFeed() {
        started = false
        startJob?.cancel()
        startJob = null
        scope.coroutineContext.cancelChildren()
        players?.standby?.release()
        player?.release()
        preloader?.release()
        preloader = null
        selectedIndex = -1
        requests.clear()
        currentIndex = -1
        resumeAfterForeground = false
        feedPool = emptyList()
        feedSettings = null
        refillJob = null
        lastRefillAtMs = -REFILL_COOLDOWN_MS
        seenCatalogIds.clear()
        feedCycle = emptyList()
        feedCycleOffset = 0
        episodePositions.clear()
        kindLookups.clear()
        durationChangeJob = null
        stateFlow.value = ShortsSessionState()
    }

    companion object {
        private const val KIND_TIMEOUT_MS = 7_000L
        private const val REFILL_COOLDOWN_MS = 30_000L
        private const val MAX_CATALOG_TITLES = 150
    }
}

private object ShortsStreamResolver {
    private val playbackTokens = AtomicInteger()

    suspend fun resolve(container: AppContainer, episode: ShortsEpisode): Playback? {
        container.sources.awaitReady()
        val anime = container.library.animeDao.get(episode.animeId) ?: return null
        val episodeEntity = container.library.episodeDao.get(episode.episodeId) ?: return null
        val entry = container.sources.entry(anime.source) ?: return null
        if (ShortsFeed.isTorrentSource(entry) || ShortsFeed.isTorrentReference(anime.url) || ShortsFeed.isTorrentReference(episodeEntity.url)) {
            return null
        }
        val source = entry.source
        if ((source as? HikariSource)?.usesTorrents == true) return null
        val hosters = withTimeoutOrNull(45_000L) { VideoResolver.hosters(source, episodeEntity.toSEpisode()) } ?: return null
        val candidates = mutableListOf<VideoCandidate>()
        for ((hosterIndex, hoster) in hosters.withIndex()) {
            val videos = try {
                withTimeoutOrNull(18_000L) { VideoResolver.videos(source, hoster) }.orEmpty()
            } catch (error: CancellationException) {
                throw error
            } catch (_: Throwable) {
                emptyList()
            }
            videos.forEachIndexed { videoIndex, video ->
                if (!ShortsFeed.isTorrentReference(video.videoUrl)) {
                    candidates += VideoCandidate(
                        hosterIndex, videoIndex, hoster.hosterName, video,
                        russianScore(source.lang, hoster.hosterName, video.videoTitle),
                    )
                }
            }
        }
        val sorted = candidates.sortedWith(
            compareByDescending<VideoCandidate> { it.russianScore }
                .thenByDescending { it.video.preferred }
                .thenByDescending { VideoChoices.heightOf(it.video, it.hosterName) },
        )
        for (candidate in sorted) {
            val video = withTimeoutOrNull(18_000L) { VideoResolver.resolve(source, candidate.video) } ?: continue
            if (ShortsFeed.isTorrentReference(video.videoUrl) || TorrServerClient.streamTarget(video.videoUrl) != null) continue
            val headers = VideoResolver.headersFor(source, video)
            val client = (source as? HikariSource)?.mediaClient ?: container.videoClientFor(source.id)
            val probe = StreamProbe.probe(client, video.videoUrl, headers)
            if (probe !is StreamProbe.Result.Playable) continue
            return Playback(
                token = playbackTokens.incrementAndGet(),
                episodeId = episode.episodeId,
                video = video,
                headers = headers.names().associateWith { name -> headers.values(name).joinToString(", ") },
                startPositionMs = 0L,
                hosterIndex = candidate.hosterIndex,
                videoIndex = candidate.videoIndex,
                mimeType = probe.mimeType,
                restrictedClient = (source as? HikariSource)?.mediaClient,
                mediaSourceId = source.id,
            )
        }
        return null
    }

    suspend fun timestamps(
        container: AppContainer,
        episode: ShortsEpisode,
        playback: Playback,
        durationMs: Long,
    ): List<TimeStamp> {
        playback.video.timestamps.takeIf { it.isNotEmpty() }?.let { return it }
        if (!container.settings.current.aniSkip) return emptyList()
        return withTimeoutOrNull(2_500L) {
            try {
                val anime = container.library.animeDao.get(episode.animeId) ?: return@withTimeoutOrNull emptyList()
                val row = container.library.episodeDao.get(episode.episodeId) ?: return@withTimeoutOrNull emptyList()
                val number = row.episodeNumber
                if (number < 1f || number % 1f != 0f) return@withTimeoutOrNull emptyList()
                val catalogId = anime.catalogId ?: container.catalogLinker.resolve(anime.id) ?: return@withTimeoutOrNull emptyList()
                val catalog = container.library.animeDao.get(catalogId) ?: return@withTimeoutOrNull emptyList()
                val malId = Shikimori.idFromUrl(catalog.url) ?: return@withTimeoutOrNull emptyList()
                container.aniSkip.skipTimes(malId, number.toInt(), durationMs)
            } catch (error: CancellationException) {
                throw error
            } catch (_: Throwable) {
                emptyList()
            }
        }.orEmpty()
    }

    private fun russianScore(language: String, hoster: String, title: String): Int {
        fun saysRussian(value: String): Boolean {
            val text = value.lowercase()
            return "рус" in text || "russian" in text || Regex("(^|[^a-z])rus([^a-z]|$)").containsMatchIn(text)
        }
        return when {
            saysRussian(title) -> 3
            saysRussian(hoster) -> 2
            saysRussian(language) -> 1
            else -> 0
        }
    }

    private data class VideoCandidate(
        val hosterIndex: Int,
        val videoIndex: Int,
        val hosterName: String,
        val video: Video,
        val russianScore: Int,
    )
}
