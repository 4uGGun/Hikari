package app.hikari.ui.details

import eu.kanade.tachiyomi.network.SourceRequestScope
import android.graphics.drawable.Drawable
import androidx.compose.ui.graphics.Color
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import app.hikari.AppContainer
import app.hikari.catalog.CatalogAnime
import app.hikari.catalog.CatalogMatcher
import app.hikari.catalog.Shikimori
import app.hikari.data.db.AnimeEntity
import app.hikari.data.db.EpisodeEntity
import app.hikari.data.sortedForWatching
import app.hikari.data.toSAnime
import app.hikari.data.toSEpisode
import app.hikari.data.safeTitle
import app.hikari.source.SourceManager
import app.hikari.sources.HikariSource
import app.hikari.ui.browse.languageEnabled
import app.hikari.util.Diag
import app.hikari.util.readableMessage
import eu.kanade.tachiyomi.animesource.model.SAnime
import eu.kanade.tachiyomi.animesource.model.SEpisode
import eu.kanade.tachiyomi.animesource.online.AnimeHttpSource
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.onCompletion
import kotlinx.coroutines.delay
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.channels.Channel
import app.hikari.data.safeUrl
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.withContext
import java.util.concurrent.ConcurrentHashMap
import app.hikari.data.db.CategoryEntity
import kotlinx.coroutines.flow.asStateFlow
import app.hikari.catalog.ExternalInfo
import app.hikari.catalog.RelatedAnime
import app.hikari.data.observeHistoryTitles
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flow
import app.hikari.catalog.TitleScores
import app.hikari.data.InfoSource
import app.hikari.data.RatingSource
import app.hikari.data.EpisodeNames
import kotlinx.coroutines.Job

data class DetailsState(
    val loaded: Boolean = false,
    val anime: AnimeEntity? = null,
    val episodes: List<EpisodeEntity> = emptyList(),
    val seasons: List<SAnime> = emptyList(),
    val sourceName: String = "",
    val sourceMissing: Boolean = false,
    val refreshing: Boolean = false,
    val error: String? = null,
    val target: EpisodeEntity? = null,
    val targetIsResume: Boolean = false,
    val seenCount: Int = 0,
    val accent: Pair<Color, Color>? = null,
    /** Fresh Shikimori information (catalogue entries only). */
    val catalog: CatalogAnime? = null,
    /** MyAnimeList or AniList information when «Описание и жанры» isn't Shikimori. */
    val external: ExternalInfo? = null,
    /** Scores of the three sites (catalogue entries; loaded after the page when another site is chosen). */
    val scores: TitleScores? = null,
    /** Frames of the episodes from MyAnimeList by number, for the sources that give none. */
    val frames: Map<Int, String> = emptyMap(),
    /** Titles of the episodes (AniLibria or MyAnimeList) by number: the same names whichever source plays them. */
    val titles: Map<Int, String> = emptyMap(),
    /**
     * [titles] and [frames] are in (or nobody has them, or they took too long): until then the episodes wait under a
     * placeholder, so their names and pictures do not change before the eyes. The page sets it; a state made by
     * hand (previews) shows the episodes.
     */
    val guideReady: Boolean = true,
    val scoreSource: RatingSource = RatingSource.SHIKIMORI,
    /** Catalogue entries: the chosen source entry that provides the episodes. */
    val linked: AnimeEntity? = null,
    val linkedIcon: Drawable? = null,
    val linkedIconUrl: String? = null,
    val linkedIsSora: Boolean = false,
    /** Catalogue entries: the sources where this title was found automatically (and the chosen one). */
    val options: List<SourceOption> = emptyList(),
    /** Catalogue entries: episodes of all found sources as one list («Все»). */
    val showAll: Boolean = false,
    val merged: List<MergedEpisode> = emptyList(),
    val mergedTarget: MergedEpisode? = null,
    val mergedTargetIsResume: Boolean = false,
    /** Catalogue entries: progress of the automatic search in the user's sources. */
    val search: SourceSearch = SourceSearch(),
) {
    /** A Shikimori page: information from the catalogue, episodes from the source the user picked. */
    val isCatalog: Boolean get() = anime?.source == Shikimori.SOURCE_ID

    /** The entry whose episodes are shown (null while a catalogue page shows the episodes of all sources). */
    val episodesOwner: AnimeEntity? get() = if (isCatalog) linked.takeIf { !showAll } else anime

    /** Episodes found in more than one source: «Все» merges them. */
    val canShowAll: Boolean get() = options.size >= 2
}

/** The source to play [this] from without asking: the one it was watched in, the chosen one, or the only one. */
internal fun MergedEpisode.preferredVariant(linkedId: Long?): EpisodeVariant? =
    variants.filter { it.episode.lastWatchedAt > 0 }.maxByOrNull { it.episode.lastWatchedAt }
        ?: variants.firstOrNull { it.option.entryId == linkedId }
        ?: variants.singleOrNull()

private data class Extra(
    val seasons: List<SAnime> = emptyList(),
    val refreshing: Boolean = false,
    val error: String? = null,
    val accent: Pair<Color, Color>? = null,
    val catalog: CatalogAnime? = null,
    val external: ExternalInfo? = null,
    val scores: TitleScores? = null,
    val frames: Map<Int, String> = emptyMap(),
    val titles: Map<Int, String> = emptyMap(),
    val guideReady: Boolean = false,
)

/** Which episode the big button starts, and whether it continues a started one. */
internal fun watchTarget(ordered: List<EpisodeEntity>, markPercent: Float): Pair<EpisodeEntity?, Boolean> {
    val last = ordered.filter { it.lastWatchedAt > 0 }.maxByOrNull { it.lastWatchedAt }
    val resume = last != null && !last.seen && last.progress < markPercent && last.lastPositionMs > 0
    val target = when {
        last == null -> ordered.firstOrNull { !it.seen } ?: ordered.firstOrNull()
        resume -> last
        else -> ordered.drop(ordered.indexOf(last) + 1).firstOrNull { !it.seen } ?: ordered.firstOrNull { !it.seen } ?: last
    }
    return target to resume
}

@OptIn(ExperimentalCoroutinesApi::class)
class DetailsViewModel(private val c: AppContainer, private val animeId: Long) : ViewModel() {
    private val extra = MutableStateFlow(Extra())
    private val _messages = Channel<String>(Channel.BUFFERED)
    val messages = _messages.receiveAsFlow()

    /** (anime id, episode id) to play right away — after a source was chosen with «Смотреть». */
    private val _play = Channel<Pair<Long, Long>>(Channel.BUFFERED)
    val play = _play.receiveAsFlow()

    /** Looks for this title by its names as soon as the page opens. */
    private val autoFinder = SourceFinder(c, viewModelScope)

    /** The user's own query in «Где смотреть» → «Искать вручную». */
    private val manualFinder = SourceFinder(c, viewModelScope)
    val autoFinderState: StateFlow<FinderState> = autoFinder.state
    val manualFinderState: StateFlow<FinderState> = manualFinder.state

    private val watchMetaFlow = MutableStateFlow<Map<Long, WatchMeta>>(emptyMap())
    internal val watchMetadata = watchMetaFlow.asStateFlow()
    private val watchMetaLoadingFlow = MutableStateFlow(false)
    internal val watchMetadataLoading = watchMetaLoadingFlow.asStateFlow()
    private val watchProgressFlow = MutableStateFlow(WatchMetaProgress())
    internal val watchMetadataProgress = watchProgressFlow.asStateFlow()
    private data class WatchKey(val episodes: List<String>, val season: String?, val error: String?)
    private class WatchRun(val key: WatchKey, var done: Boolean = false, var incomplete: Boolean = false)
    private var watchTargets = emptyList<SourceOption>()
    private val watchRuns = mutableMapOf<Long, WatchRun>()
    private val watchJobs = mutableMapOf<Long, Job>()
    private val watchEpisodeCache = mutableMapOf<Long, MutableMap<String, WatchMeta>>()
    private val watchCacheSeasons = mutableMapOf<Long, String?>()
    private val watchSeasonCache = mutableMapOf<Pair<Long, String>, List<SEpisode>>()
    private val watchProbeQueue = WatchProbeQueue()
    private var watchVoice: String? = null
    private val catalogVoicesFlow = MutableStateFlow<List<String>>(emptyList())
    internal val catalogVoices = catalogVoicesFlow.asStateFlow()
    private val catalogVoicesLoadingFlow = MutableStateFlow(false)
    internal val catalogVoicesLoading = catalogVoicesLoadingFlow.asStateFlow()
    private var loadedCatalogVoices = false

    internal fun loadCatalogVoices() {
        if (loadedCatalogVoices || catalogVoicesLoadingFlow.value) return
        val anime = state.value.anime ?: return
        if (anime.source != Shikimori.SOURCE_ID) return
        val id = Shikimori.idFromUrl(anime.url) ?: return
        catalogVoicesLoadingFlow.value = true
        viewModelScope.launch {
            try {
                catalogVoicesFlow.value = withContext(Dispatchers.IO) { c.shikimori.voiceovers(id) }
                loadedCatalogVoices = true
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                // Source choices and sorting remain available if the catalogue is offline.
            } finally {
                catalogVoicesLoadingFlow.value = false
            }
        }
    }

    internal fun loadWatchMetadata(options: List<SourceOption>, retry: Boolean = false, voice: String? = null) {
        val wanted = voice?.takeUnless { it.isBlank() }
        val voiceChanged = watchVoice != wanted && (watchVoice == null || wanted == null || !sameVoice(watchVoice.orEmpty(), wanted))
        watchVoice = wanted
        val hiddenSources = c.settings.current.hiddenSources
        watchTargets = options.filterNot { it.sourceId.toString() in hiddenSources }.distinctBy { it.entryId }
        val active = watchTargets.mapTo(mutableSetOf()) { it.entryId }
        for (id in watchRuns.keys.toList()) if (id !in active) {
            watchRuns.remove(id)
            watchJobs.remove(id)?.cancel()
        }
        watchMetaFlow.update { values -> values.filterKeys { it in active } }
        val current = state.value
        val names = current.catalog?.let { CatalogMatcher.Names.of(it) }
            ?: CatalogMatcher.Names.ofTitle(current.anime?.title.orEmpty())
        val keys = CatalogMatcher.keys(names)
        val target = (current.target ?: current.mergedTarget?.episode)?.episodeNumber?.takeIf { it >= 0f }
        for (option in watchTargets) {
            if (option.loading && option.episodes.isEmpty()) continue
            val id = option.entryId
            val seasons = if (option.seasons) optionSeasons[id].orEmpty() else emptyList()
            val season = seasons.filter { it.safeUrl() != null }.distinctBy { it.safeUrl() }.singleOrNull { candidate ->
                candidate.safeTitle()?.let { CatalogMatcher.matches(it, keys) } == true
            }
            val key = WatchKey(option.episodes.map { it.url }, season?.safeUrl(), option.error)
            val previous = watchRuns[id]
            // Switching voices reuses active probes and already checked episodes.
            if (previous?.key == key && (!previous.done || (!voiceChanged && !(retry && previous.incomplete)))) continue
            val run = WatchRun(key)
            watchRuns[id] = run
            watchJobs.remove(id)?.cancel()
            val cache = watchEpisodeCache.getOrPut(id) { linkedMapOf() }
            val beforeSeason = watchCacheSeasons.put(id, key.season)
            if (beforeSeason != key.season) {
                cache.clear()
                watchSeasonCache.keys.removeAll { it.first == id }
            }
            if (!option.seasons) cache.keys.retainAll(key.episodes.toSet())
            publishWatchMeta(id, cache.values)
            if (wanted != null && cache.values.any { it.hasVoice(wanted) }) {
                run.done = true
                continue
            }
            if (option.episodes.isEmpty() && season == null) {
                run.done = true
                run.incomplete = option.error != null || option.seasons
                if (retry && run.incomplete && seasons.isEmpty()) {
                    viewModelScope.launch(Dispatchers.IO) { loadOption(id, force = true) }
                }
                continue
            }
            val job = viewModelScope.launch(start = CoroutineStart.LAZY) {
                try {
                    val source = c.sources.get(option.sourceId)
                    if (source == null || (watchVoice != null && source is HikariSource && source.usesTorrents)) {
                        // A torrent title describes the release, not its audio tracks. Don't scan a whole season for a guess.
                        run.incomplete = true
                        return@launch
                    }
                    val seasonUrl = key.season
                    val candidates = if (season != null && seasonUrl != null) {
                        val seasonKey = id to seasonUrl
                        watchSeasonCache[seasonKey] ?: watchProbeQueue.probe(option.sourceId, 8_000) {
                            withContext(Dispatchers.IO) { SourceRequestScope.withSource(source.id) { source.getEpisodeList(season) } }
                        }.value?.also { if (it.isNotEmpty()) watchSeasonCache[seasonKey] = it }
                    } else {
                        withContext(Dispatchers.Default) { option.episodes.sortedForWatching().map { it.toSEpisode() } }
                    }
                    if (candidates == null) { run.incomplete = true; return@launch }
                    val ordered = candidates.filter { it.safeUrl() != null }.distinctBy { it.safeUrl() }
                        .let { list ->
                            if (target == null) list else list.sortedBy { episode ->
                                episode.episode_number.takeIf { it >= 0 }?.let { kotlin.math.abs(it - target) }
                                    ?: Float.MAX_VALUE
                            }
                        }
                    val attempted = mutableSetOf<String>()
                    var elapsed = 0L
                    var failures = 0
                    fun remember(url: String, result: WatchMeta, replace: Boolean) {
                        val before = cache[url]
                        cache[url] = if (!replace && before != null) listOf(before, result).mergedWatchMeta() else result
                        publishWatchMeta(id, cache.values)
                    }
                    while (attempted.size < 8 && elapsed < 18_000 && failures < 2) {
                        val selected = watchVoice
                        if (selected != null && source is HikariSource && source.usesTorrents) break
                        if (selected != null && cache.values.any { it.hasVoice(selected) }) break
                        val needed = if (selected == null) ordered.take(1) else ordered
                        val possible = needed.filter { episode ->
                            val url = episode.safeUrl() ?: return@filter false
                            url !in attempted && cache[url]?.complete != true
                        }
                        val episode = (if (retry) possible.firstOrNull { it.safeUrl()?.let(cache::containsKey) == false }
                            ?: possible.firstOrNull() else possible.firstOrNull()) ?: break
                        val url = episode.safeUrl() ?: break
                        attempted += url
                        val budget = (18_000 - elapsed).coerceIn(1_000, 9_000)
                        val attempt = watchProbeQueue.probe(option.sourceId, budget) {
                            val knownVoices = catalogVoicesFlow.value
                            withContext(Dispatchers.IO) {
                                inspectWatchMeta(source, episode, knownVoices, onPartial = { partial ->
                                    withContext(Dispatchers.Main.immediate) {
                                        if (watchRuns[id] === run) remember(url, partial, replace = false)
                                    }
                                })
                            }
                        }
                        if (watchRuns[id] !== run) return@launch
                        elapsed += attempt.elapsedMs
                        val result = attempt.value
                        if (result == null || !result.complete) failures++ else failures = 0
                        if (result != null || cache[url] == null) {
                            remember(url, result ?: WatchMeta(complete = false), replace = result?.complete == true)
                        }
                    }
                    val selected = watchVoice
                    val needed = if (selected == null) ordered.take(1) else ordered
                    run.incomplete = (selected == null || cache.values.none { it.hasVoice(selected) }) &&
                        (needed.isEmpty() || needed.any { it.safeUrl()?.let(cache::get)?.complete != true })
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    run.incomplete = true
                } finally {
                    if (watchRuns[id] === run) {
                        run.done = true
                        watchJobs.remove(id)
                        publishWatchProgress()
                    }
                }
            }
            watchJobs[id] = job
            job.start()
        }
        publishWatchProgress()
    }

    private fun invalidateWatchMetadata() {
        val pending = watchJobs.values.toList()
        watchJobs.clear()
        watchRuns.clear()
        pending.forEach { it.cancel() }
        watchEpisodeCache.clear()
        watchCacheSeasons.clear()
        watchSeasonCache.clear()
        watchMetaFlow.value = emptyMap()
        if (watchTargets.isNotEmpty()) loadWatchMetadata(watchTargets, voice = watchVoice)
        else publishWatchProgress()
    }

    private fun publishWatchMeta(id: Long, metadata: Collection<WatchMeta>) {
        watchMetaFlow.update { old ->
            if (metadata.isEmpty()) old - id else old + (id to metadata.mergedWatchMeta())
        }
    }

    private fun publishWatchProgress() {
        val tracked = watchTargets.map { option ->
            if (option.loading && option.episodes.isEmpty()) null else watchRuns[option.entryId]
        }
        watchMetaLoadingFlow.value = watchJobs.isNotEmpty()
        watchProgressFlow.value = WatchMetaProgress(
            completed = tracked.count { it?.done == true },
            total = tracked.size,
            incomplete = tracked.count { it?.done == true && it.incomplete },
            voice = watchVoice,
        )
    }

    /** Found sources without their episodes (those come from the database). */
    private val optionsMeta = MutableStateFlow<List<SourceOption>>(emptyList())

    /** «Все» (true) or one source (false) picked on this page; null — the saved choice. */
    private val showAllChoice = MutableStateFlow<Boolean?>(null)

    /** "sourceId|url" of the search results already turned into options. */
    private val resolving = ConcurrentHashMap.newKeySet<String>()

    /** Entries whose details and episodes were already loaded while this page is open. */
    private val refreshedEntries = ConcurrentHashMap.newKeySet<Long>()
    private val optionSeasons = ConcurrentHashMap<Long, List<SAnime>>()
    private val loadingOptions = ConcurrentHashMap.newKeySet<Long>()
    private val loadPermits = Semaphore(3)
    @Volatile private var catalogueNamesPending = false
    private var autoLinkDone = false
    private val autoLinkLock = Mutex()

    /** Sources whose found entry could not be stored: the pinned choice moves on to the next one. */
    private val failedResolve = ConcurrentHashMap.newKeySet<Long>()

    private val animeFlow = c.library.animeDao.observe(animeId)

    /** Id of the entry whose episodes are shown (null while a catalogue entry has no source). */
    private val ownerIdFlow = animeFlow
        .map { a -> if (a == null) null else if (a.source == Shikimori.SOURCE_ID) a.linkedAnimeId else a.id }
        .distinctUntilChanged()

    private val linkedFlow = animeFlow
        .map { a -> a?.takeIf { it.source == Shikimori.SOURCE_ID }?.linkedAnimeId }
        .distinctUntilChanged()
        .flatMapLatest { id -> if (id == null) flowOf(null) else c.library.animeDao.observe(id) }

    private val episodesFlow = ownerIdFlow.flatMapLatest { id ->
        if (id == null) flowOf(emptyList()) else c.library.episodeDao.observeForAnime(id)
    }

    private val baseState: Flow<DetailsState> = combine(animeFlow, linkedFlow, episodesFlow, extra, c.sources.entries) { anime, linked, episodes, ex, sources ->
        val isCatalog = anime?.source == Shikimori.SOURCE_ID
        val currentLink = linked?.takeIf { it.id == anime?.linkedAnimeId }
        val owner = if (isCatalog) currentLink else anime
        // These Room flows can update one after another during a source change.
        val ordered = episodes.filter { it.animeId == owner?.id }.sortedForWatching()
        val display = if (owner?.sortDescending == true) ordered.reversed() else ordered
        val (target, resume) = watchTarget(ordered, c.settings.current.markSeenPercent / 100f)
        val entry = owner?.let { sources[it.source] }
        DetailsState(
            loaded = anime != null,
            anime = anime,
            episodes = display,
            seasons = ex.seasons,
            sourceName = when {
                isCatalog && owner == null -> "Shikimori"
                entry != null -> SourceManager.displayName(entry.source)
                else -> "Источник не установлен"
            },
            sourceMissing = owner != null && entry == null && c.extensions.ready.value,
            refreshing = ex.refreshing,
            error = ex.error,
            target = target,
            targetIsResume = resume,
            seenCount = ordered.count { it.seen },
            accent = ex.accent,
            catalog = ex.catalog,
            external = ex.external,
            scores = ex.scores,
            frames = ex.frames,
            titles = ex.titles,
            guideReady = ex.guideReady,
            scoreSource = c.settings.current.scoreSource,
            linked = currentLink,
            linkedIcon = if (isCatalog) entry?.icon else null,
            linkedIconUrl = if (isCatalog) entry?.iconUrl else null,
            linkedIsSora = isCatalog && entry?.isSora == true,
        )
    }

    /** Found sources with their episodes. */
    private val optionsFlow: Flow<List<SourceOption>> = run {
        val episodesById = optionsMeta
            .map { list -> list.map { it.entryId } }
            .distinctUntilChanged()
            .flatMapLatest { ids ->
                if (ids.isEmpty()) {
                    flowOf(emptyMap())
                } else {
                    combine(ids.map { id -> c.library.episodeDao.observeForAnime(id).map { id to it } }) { it.toMap() }
                }
            }
        combine(optionsMeta, episodesById) { meta, episodes -> meta.map { it.copy(episodes = episodes[it.entryId].orEmpty()) } }
    }

    private val savedShowAll = c.settings.state.map { animeId.toString() in it.allSourcesTitles }.distinctUntilChanged()

    val state: StateFlow<DetailsState> = combine(baseState, optionsFlow, showAllChoice, autoFinder.state, savedShowAll) { base, found, choice, auto, saved ->
        if (base.isCatalog) withSources(base, found, choice, saved, auto) else base
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), DetailsState())

    /** Adds the found sources, «Все» and the search progress to a catalogue page. */
    private fun withSources(base: DetailsState, found: List<SourceOption>, choice: Boolean?, saved: Boolean, auto: FinderState): DetailsState {
        val linked = base.linked
        var linkedEmpty = false
        val order = auto.sources.withIndex().associate { it.value.sourceId to it.index }
        var options = found.sortedBy { order[it.sourceId] ?: Int.MAX_VALUE }
        if (linked != null) {
            val seasons = linked.fetchType == AnimeEntity.FETCH_SEASONS
            val busy = base.refreshing && base.episodes.isEmpty() && base.seasons.isEmpty()
            val own = options.firstOrNull { it.entryId == linked.id }
            val option = (own ?: SourceOption(linked.id, linked.source, base.sourceName, "", base.linkedIcon, base.linkedIconUrl, base.linkedIsSora, loading = false))
                .let { o ->
                    o.copy(
                        loading = (o.loading && o.episodes.isEmpty() && base.episodes.isEmpty()) || busy,
                        seasons = seasons,
                        error = if (base.episodes.isEmpty()) base.error ?: o.error else null,
                        episodes = if (seasons) emptyList() else base.episodes,
                    )
                }
            linkedEmpty = !option.loading && !seasons && option.episodes.isEmpty()
            options = when {
                own != null -> options.map { if (it.entryId == linked.id) option else it }
                // Another season of a found source, or a manual pick: in place of that source.
                options.any { it.sourceId == linked.source } -> {
                    val i = options.indexOfFirst { it.sourceId == linked.source }
                    options.toMutableList().also { it[i] = option }
                }
                else -> listOf(option) + options
            }
        }
        val showAll = when {
            options.isEmpty() -> false
            linked == null -> true
            options.size < 2 -> false
            // The chosen source has no episodes of this title but others do: «Все», unless that source was
            // picked right here on this page.
            linkedEmpty && choice != false && options.any { it.entryId != linked.id && it.episodes.isNotEmpty() } -> true
            else -> choice ?: saved
        }
        val merged = if (showAll) mergeEpisodes(options, linked?.id) else emptyList()
        val reps = merged.map { it.episode }
        val (target, resume) = watchTarget(reps, c.settings.current.markSeenPercent / 100f)
        val sortOwner = if (showAll) base.anime else linked
        return base.copy(
            options = options,
            showAll = showAll,
            merged = if (sortOwner?.sortDescending == true) merged.reversed() else merged,
            mergedTarget = merged.getOrNull(reps.indexOf(target)),
            mergedTargetIsResume = resume,
            search = SourceSearch(
                started = auto.started,
                running = !auto.started || auto.running,
                hasSources = auto.hasSources,
                done = auto.done,
                total = auto.sources.size,
                found = auto.matched,
            ),
            seenCount = if (showAll) merged.count { it.episode.seen } else base.seenCount,
        )
    }

    init {
        loadEpisodeGuide()
        loadRelated()
        loadSimilar()
        viewModelScope.launch {
            val anime = animeFlow.filterNotNull().first()
            if (anime.source == Shikimori.SOURCE_ID) {
                launch { restoreKnownOptions() }
                observeSearch()
                refresh(manual = false)
                return@launch
            }
            val episodes = c.library.episodeDao.forAnime(animeId)
            if (!anime.initialized || (episodes.isEmpty() && anime.fetchType == AnimeEntity.FETCH_EPISODES) || anime.fetchType == AnimeEntity.FETCH_SEASONS) {
                refresh(manual = false)
            }
        }
    }

    fun refresh(manual: Boolean = true) {
        if (extra.value.refreshing) return
        viewModelScope.launch(Dispatchers.IO) {
            extra.update { it.copy(refreshing = true, error = null) }
            try {
                val anime = c.library.animeDao.get(animeId) ?: return@launch
                if (anime.source == Shikimori.SOURCE_ID) {
                    if (manual) {
                        refreshedEntries.clear()
                        resolving.clear()
                        withContext(Dispatchers.Main.immediate) { invalidateWatchMetadata() }
                    }
                    val search = viewModelScope.launch(Dispatchers.IO) {
                        catalogueNamesPending = true
                        try {
                            val catalogue = launch { refreshCatalog(anime, manual) }
                            // Give a fast catalogue its names, but never block the visible results behind it.
                            val ready = withTimeoutOrNull(1_200) { catalogue.join(); true } ?: false
                            if (ready) catalogueNamesPending = false
                            startSearch(force = manual)
                            if (!ready) {
                                catalogue.join()
                                val full = extra.value.catalog
                                if (full != null) withContext(Dispatchers.Main.immediate) {
                                    autoFinder.refine(CatalogMatcher.Names.of(full), full.id, full)
                                }?.join()
                            }
                        } finally {
                            catalogueNamesPending = false
                        }
                        maybeAutoLink()
                    }
                    val linked = anime.linkedAnimeId?.let { c.library.animeDao.get(it) }
                    try {
                        if (linked != null) refreshEntry(linked, manual)
                    } finally {
                        search.join()
                    }
                } else {
                    refreshEntry(anime, manual)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                extra.update { it.copy(error = e.readableMessage()) }
                if (manual) _messages.send(e.readableMessage())
            } finally {
                extra.update { it.copy(refreshing = false) }
            }
        }
    }

    private var externalJob: Job? = null

    /**
     * What the sites know of the episodes: their frames when «Кадры серий» is on (the sources rarely give their own),
     * and their titles in the language of «Названия серий» (unless it is «Как в источнике»), so every source names
     * an episode the same.
     */
    private fun loadEpisodeGuide() = viewModelScope.launch(Dispatchers.IO) {
        val look = c.settings.current.details
        val thumbs = look.episodeThumbs
        val language = look.episodeNames
        val names = language != EpisodeNames.SOURCE
        if (!thumbs && !names) return@launch guideReady()
        // The episodes wait for the names and the frames, but not for long: a slow site only renames them later.
        val wait = launch {
            delay(GUIDE_WAIT_MS)
            guideReady()
        }
        val id = try {
            malIdOf(animeFlow.filterNotNull().first())
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            Diag.w(TAG, "Серии с MyAnimeList: " + e.message)
            null
        }
        if (id == null) {
            wait.cancel()
            return@launch guideReady()
        }
        // Each of them is settled with what it has first (kept from the last time, or fresh) or with nothing.
        val pending = java.util.concurrent.atomic.AtomicInteger(listOf(thumbs, names).count { it })
        fun settled() {
            if (pending.decrementAndGet() == 0) {
                wait.cancel()
                guideReady()
            }
        }
        // Each shows as soon as it is there: what is kept from the last time at once, fresh ones after it.
        if (thumbs) {
            launch {
                var first = true
                c.external.frames(id)
                    .catch { e -> Diag.w(TAG, "Кадры серий: " + e.message) }
                    .onCompletion { if (first) settled() }
                    .collect { frames ->
                        extra.update { it.copy(frames = frames) }
                        if (first) {
                            first = false
                            settled()
                        }
                    }
            }
        }
        if (names) {
            launch {
                var first = true
                c.external.titles(id, language)
                    .catch { e -> Diag.w(TAG, "Названия серий: " + e.message) }
                    .onCompletion { if (first) settled() }
                    .collect { titles ->
                        extra.update { it.copy(titles = titles) }
                        if (first) {
                            first = false
                            settled()
                        }
                    }
            }
        }
    }

    private fun guideReady() {
        if (!extra.value.guideReady) extra.update { it.copy(guideReady = true) }
    }

    /** MyAnimeList / AniList: the description and the scores of the three sites, if another site is chosen. */
    private fun loadExternal(malId: Long, shikimoriScore: Double) {
        val s = c.settings.current
        if (s.infoSource == InfoSource.SHIKIMORI && s.scoreSource == RatingSource.SHIKIMORI) return
        if (externalJob?.isActive == true) return
        externalJob = viewModelScope.launch {
            if (s.infoSource != InfoSource.SHIKIMORI) {
                try {
                    val info = c.external.info(malId, s.infoSource)
                    extra.update { it.copy(external = info) }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Throwable) {
                    Diag.w(TAG, s.infoSource.title + ": " + e.message)
                }
            }
            try {
                val scores = c.external.scores(malId, shikimoriScore)
                extra.update { it.copy(scores = scores) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                Diag.w(TAG, "Оценки: " + e.message)
            }
        }
    }

    private suspend fun refreshCatalog(anime: AnimeEntity, manual: Boolean) {
        val id = Shikimori.idFromUrl(anime.url) ?: return
        try {
            val info = c.shikimori.details(id) ?: return
            extra.update { it.copy(catalog = info) }
            loadExternal(id, info.score)
            c.library.applyCatalog(anime.id, info)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            Diag.w(TAG, "Shikimori: ${e.message}")
            if (manual || !anime.initialized) _messages.send("Не удалось обновить описание: ${e.readableMessage()}")
        }
    }

    /**
     * Loads details and episodes (or the list of seasons) of a source entry.
     * Returns its seasons (null for a list of episodes) and the error of the details, if any.
     */
    private suspend fun loadEntry(anime: AnimeEntity, manual: Boolean): Pair<List<SAnime>?, Throwable?> {
        refreshedEntries += anime.id
        val source = c.sources.await(anime.source) ?: throw app.hikari.source.SourceMissingException(anime.source)
        var updated = anime
        var detailsError: Throwable? = null
        try {
            val details = SourceRequestScope.withSource(source.id) { source.getAnimeDetails(anime.toSAnime()) }
            updated = c.library.applyDetails(anime, details)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            detailsError = e
        }
        val seasons = if (updated.fetchType == AnimeEntity.FETCH_SEASONS) {
            SourceRequestScope.withSource(source.id) { source.getSeasonList(updated.toSAnime()) }.also { optionSeasons[anime.id] = it }
        } else {
            val episodes = SourceRequestScope.withSource(source.id) { source.getEpisodeList(updated.toSAnime()) }
            val added = c.library.syncEpisodes(anime.id, episodes)
            if (manual && added > 0) _messages.send("Новых серий: $added")
            null
        }
        return seasons to detailsError
    }

    /** Details and episodes (or seasons) of the entry shown on this page. */
    private suspend fun refreshEntry(anime: AnimeEntity, manual: Boolean) {
        val (seasons, detailsError) = loadEntry(anime, manual)
        extra.update { it.copy(seasons = seasons.orEmpty()) }
        if (detailsError != null && !anime.initialized) {
            extra.update { it.copy(error = detailsError.readableMessage()) }
        }
    }

    /** Catalogue entries: the names to look for — from Shikimori, or the stored title offline. */
    private suspend fun searchNames(): CatalogMatcher.Names? {
        extra.value.catalog?.let { return CatalogMatcher.Names.of(it) }
        val title = c.library.animeDao.get(animeId)?.title ?: return null
        return CatalogMatcher.Names.ofTitle(title)
    }

    private suspend fun startSearch(force: Boolean) {
        val names = searchNames() ?: return
        val info = extra.value.catalog
        val catalogId = info?.id ?: c.library.animeDao.get(animeId)?.url?.let(Shikimori::idFromUrl)
        withContext(Dispatchers.Main) { autoFinder.start(names, force, catalogId, info) }
    }

    /** «Повторить» in «Где смотреть». */
    fun findSources(force: Boolean = false) {
        viewModelScope.launch(Dispatchers.IO) {
            if (force) resolving.clear()
            startSearch(force)
        }
    }

    /** «Искать вручную» in «Где смотреть». */
    fun findSourcesManual(query: String) = manualFinder.startManual(query)

    /** Sources found the last time this page was open in this session appear right away. */
    private suspend fun restoreKnownOptions() {
        val ids = knownOptions[animeId].orEmpty()
        if (ids.isEmpty()) return
        withContext(Dispatchers.IO) {
            c.sources.awaitReady()
            val settings = c.settings.current
            val restored = ids.mapNotNull { id ->
                val entry = c.library.animeDao.get(id) ?: return@mapNotNull null
                val source = c.sources.entry(entry.source) ?: return@mapNotNull null
                val sourceKey = entry.source.toString()
                if (sourceKey in settings.hiddenSources ||
                    (sourceKey !in settings.pinnedSources && !languageEnabled(source.source.lang, settings.languages))
                ) return@mapNotNull null
                val seasons = entry.fetchType == AnimeEntity.FETCH_SEASONS
                val cached = !seasons && c.library.episodeDao.forAnime(id).isNotEmpty()
                SourceOption(
                    entryId = id,
                    sourceId = entry.source,
                    name = SourceManager.displayName(source.source),
                    lang = source.source.lang,
                    icon = source.icon,
                    iconUrl = source.iconUrl,
                    isSora = source.isSora,
                    loading = !cached,
                    seasons = seasons,
                )
            }
            optionsMeta.update { cur -> cur + restored.filter { r -> cur.none { it.entryId == r.entryId } } }
            restored.filter { it.loading }.forEach { option ->
                viewModelScope.launch(Dispatchers.IO) { loadOption(option.entryId) }
            }
        }
    }

    /** Turns every source where the title was found into an option with its episodes. */
    private fun observeSearch() = viewModelScope.launch {
        autoFinder.state.collect { st ->
            if (st.manualQuery != null) return@collect
            st.sources.forEach { src ->
                val match = src.matches.firstOrNull() ?: return@forEach
                val key = "${src.sourceId}|${match.safeUrl()}"
                if (resolving.add(key)) launch(Dispatchers.IO) { resolve(src, match) }
            }
            // With pinned sources preferred, the choice can be made before the whole search ends.
            if (st.started && (!st.running || c.settings.current.preferPinnedSource)) launch(Dispatchers.IO) { maybeAutoLink() }
        }
    }

    private suspend fun resolve(src: FoundSource, match: SAnime) {
        val id = try {
            c.library.getOrInsert(src.sourceId, match)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            Diag.w(TAG, "${src.name}: ${e.message}")
            failedResolve += src.sourceId
            maybeAutoLink()
            return
        }
        if (id == animeId) return
        // Found for this Shikimori page: its episodes are this title in the history.
        c.library.animeDao.setCatalogIfMissing(id, animeId)
        val entry = c.library.animeDao.get(id) ?: return
        val seasons = entry.fetchType == AnimeEntity.FETCH_SEASONS && entry.initialized
        val cached = !seasons && c.library.episodeDao.forAnime(id).isNotEmpty()
        optionsMeta.update { list ->
            val option = SourceOption(id, src.sourceId, src.name, src.lang, src.icon, src.iconUrl, src.isSora, loading = !cached, seasons = seasons)
            if (list.any { it.entryId == id }) list else list + option
        }
        knownOptions[animeId] = optionsMeta.value.map { it.entryId }
        loadOption(id)
        maybeAutoLink()
    }

    private fun updateOption(id: Long, block: (SourceOption) -> SourceOption) =
        optionsMeta.update { list -> list.map { if (it.entryId == id) block(it) else it } }

    /** Episodes (or seasons) of a found source, unless they were just loaded. */
    private suspend fun loadOption(id: Long, force: Boolean = false) {
        if (!loadingOptions.add(id)) return
        try {
            if (force) updateOption(id) { it.copy(loading = true, error = null) }
            if (!force && id in refreshedEntries) {
                val entry = c.library.animeDao.get(id)
                updateOption(id) { it.copy(loading = false, seasons = entry?.fetchType == AnimeEntity.FETCH_SEASONS) }
                return
            }
            loadPermits.withPermit {
                val entry = c.library.animeDao.get(id)
                if (entry == null) {
                    updateOption(id) { it.copy(loading = false, error = "Источник недоступен") }
                    return
                }
                try {
                    val result = withTimeoutOrNull(24_000) { loadEntry(entry, manual = false) }
                        ?: throw java.io.IOException("Источник не ответил вовремя")
                    val seasons = result.first
                    updateOption(id) { it.copy(loading = false, seasons = seasons != null, error = null) }
                    if (seasons != null && c.library.animeDao.get(animeId)?.linkedAnimeId == id) {
                        extra.update { it.copy(seasons = seasons) }
                    }
                } catch (_: TimeoutCancellationException) {
                    currentCoroutineContext().ensureActive()
                    refreshedEntries.remove(id)
                    updateOption(id) { it.copy(loading = false, error = "Источник не ответил вовремя") }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    refreshedEntries.remove(id)
                    Diag.w(TAG, "${entry.title}: ${e.message}")
                    updateOption(id) { it.copy(loading = false, error = e.readableMessage()) }
                }
            }
        } finally {
            loadingOptions.remove(id)
        }
    }

    /**
     * Picks the source without asking: the first pinned source that has the title (if that is switched on),
     * else the only source that found it. A source chosen before is kept.
     */
    private suspend fun maybeAutoLink() = autoLinkLock.withLock {
        val st = autoFinder.state.value
        if (autoLinkDone || catalogueNamesPending || !st.started || st.manualQuery != null) return@withLock
        val settings = c.settings.current
        if (settings.preferPinnedSource) {
            // A pinned source that found the title but has no episodes there is passed over; if none has them,
            // nothing is linked and the page shows «Все».
            val pinned = settings.pinnedIds.toSet()
            val withEpisodes = optionsMeta.value
                .filter { it.sourceId in pinned && !it.loading && it.error == null }
                .filter { o -> if (o.seasons) !optionSeasons[o.entryId].isNullOrEmpty() else c.library.episodeDao.forAnime(o.entryId).isNotEmpty() }
                .map { it.entryId }
                .toSet()
            when (val pick = pinnedPick(settings.pinnedIds, st.sources, optionsMeta.value, failedResolve) { it.entryId in withEpisodes }) {
                is PinnedPick.Use -> return@withLock autoLink(pick.entryId)
                PinnedPick.Wait -> return@withLock
                PinnedPick.None -> Unit
            }
        }
        if (st.running || st.matched != 1) return@withLock
        val option = optionsMeta.value.singleOrNull() ?: return@withLock
        autoLink(option.entryId)
    }

    private suspend fun autoLink(entryId: Long) {
        val anime = c.library.animeDao.get(animeId) ?: return
        autoLinkDone = true
        if (anime.linkedAnimeId != null) return
        c.library.link(animeId, entryId)
        optionSeasons[entryId]?.let { s -> extra.update { it.copy(seasons = s) } }
    }

    /** A chip or a row of «Где смотреть»: shows the episodes of this source and remembers it. */
    fun selectOption(entryId: Long) {
        showAllChoice.value = false
        c.settings.setShowAllSources(animeId, false)
        viewModelScope.launch(Dispatchers.IO) {
            val anime = c.library.animeDao.get(animeId) ?: return@launch
            if (anime.linkedAnimeId != entryId) {
                c.library.link(animeId, entryId)
                extra.update { it.copy(seasons = optionSeasons[entryId].orEmpty(), error = null) }
            }
            val entry = c.library.animeDao.get(entryId) ?: return@launch
            val option = optionsMeta.value.firstOrNull { it.entryId == entryId }
            val empty = entry.fetchType == AnimeEntity.FETCH_EPISODES && c.library.episodeDao.forAnime(entryId).isEmpty()
            val noSeasons = entry.fetchType == AnimeEntity.FETCH_SEASONS && optionSeasons[entryId].isNullOrEmpty()
            if (option?.loading != true && (empty || noSeasons || option?.error != null)) refreshLinked(entry)
        }
    }

    /** «Все»: the episodes of all found sources in one list. */
    fun showAll() {
        showAllChoice.value = true
        c.settings.setShowAllSources(animeId, true)
    }

    private fun refreshLinked(entry: AnimeEntity) {
        if (extra.value.refreshing) return
        viewModelScope.launch(Dispatchers.IO) {
            extra.update { it.copy(refreshing = true, error = null) }
            try {
                refreshEntry(entry, manual = true)
                updateOption(entry.id) { it.copy(loading = false, error = null) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                extra.update { it.copy(error = e.readableMessage()) }
            } finally {
                extra.update { it.copy(refreshing = false) }
            }
        }
    }

    /** Plays one episode of one source; the source becomes the one this title is watched from. */
    fun play(variant: EpisodeVariant) {
        val st = state.value
        if (st.showAll) {
            showAllChoice.value = true
            if (st.canShowAll) c.settings.setShowAllSources(animeId, true)
        }
        viewModelScope.launch(Dispatchers.IO) {
            val anime = c.library.animeDao.get(animeId)
            if (anime != null && anime.linkedAnimeId != variant.option.entryId) c.library.link(animeId, variant.option.entryId)
            _play.send(variant.episode.animeId to variant.episode.id)
        }
    }

    /** Uses [remote] of [sourceId] as the source of this catalogue entry. */
    fun link(sourceId: Long, remote: SAnime, playAfter: Boolean) {
        showAllChoice.value = false
        c.settings.setShowAllSources(animeId, false)
        viewModelScope.launch(Dispatchers.IO) {
            extra.update { it.copy(refreshing = true, error = null, seasons = emptyList()) }
            try {
                val id = c.library.getOrInsert(sourceId, remote)
                c.library.link(animeId, id)
                val linked = c.library.animeDao.get(id) ?: return@launch
                refreshEntry(linked, manual = false)
                val fresh = c.library.animeDao.get(id) ?: linked
                if (fresh.fetchType == AnimeEntity.FETCH_SEASONS) {
                    _messages.send("В этом источнике тайтл разбит на сезоны — выберите нужный")
                } else if (playAfter) {
                    val ordered = c.library.episodeDao.forAnime(id).sortedForWatching()
                    val target = watchTarget(ordered, c.settings.current.markSeenPercent / 100f).first
                    if (target != null) _play.send(id to target.id) else _messages.send("В источнике пока нет серий")
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                extra.update { it.copy(error = e.readableMessage()) }
                _messages.send(e.readableMessage())
            } finally {
                extra.update { it.copy(refreshing = false) }
            }
        }
    }

    fun unlink() = viewModelScope.launch {
        c.library.link(animeId, null)
        extra.update { it.copy(seasons = emptyList(), error = null) }
    }

    /** The franchise as Shikimori gives it; empty until loaded (or when there is none). */
    private val relatedRaw = MutableStateFlow<List<RelatedAnime>>(emptyList())

    /** «Связанные»: the franchise in watching order, with what was watched of it. */
    val related: StateFlow<List<RelatedTitle>> = marked(relatedRaw)

    /** «Похожие» as Shikimori gives them; empty until loaded (or when it has none). */
    private val similarRaw = MutableStateFlow<List<CatalogAnime>>(emptyList())

    /**
     * «Похожие»: titles like this one, the closest first, with what was watched of them; not the ones of «Связанные»
     * (a sequel is not a recommendation).
     */
    val similar: StateFlow<List<RelatedTitle>> = marked(
        combine(similarRaw, relatedRaw) { similar, franchise ->
            val own = franchise.map { it.anime.id }.toSet()
            similar.filter { it.id !in own }.map { RelatedAnime(it) }
        },
    )

    /** [titles] with what the user did with each: watched, how far, in which list. */
    private fun marked(titles: Flow<List<RelatedAnime>>): StateFlow<List<RelatedTitle>> = titles
        .distinctUntilChanged()
        .flatMapLatest { items ->
            if (items.isEmpty()) {
                flowOf(emptyList())
            } else {
                flow {
                    // The local Shikimori entries of the titles, for their history and lists.
                    val localIds = withContext(Dispatchers.IO) {
                        items.mapNotNull { item ->
                            c.library.animeDao.find(Shikimori.SOURCE_ID, Shikimori.animeUrl(item.anime.id))?.let { item.anime.id to it.id }
                        }.toMap()
                    }
                    emitAll(
                        combine(c.library.observeHistoryTitles(), c.library.categoryDao.observeLinks(), c.library.categoryDao.observeAll()) { history, links, lists ->
                            markRelated(items, localIds, history, links, lists)
                        },
                    )
                }
            }
        }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    /** Asks Shikimori for the franchise of this title, if «Связанные» is on and the title is known there. */
    private fun loadRelated() = viewModelScope.launch(Dispatchers.IO) {
        if (!c.settings.current.details.related) return@launch
        try {
            val anime = animeFlow.filterNotNull().first()
            val id = malIdOf(anime) ?: return@launch
            relatedRaw.value = c.shikimori.franchise(id)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            Diag.w(TAG, "Связанные: " + e.message)
        }
    }

    /** Asks Shikimori for the titles like this one, if «Похожие» is on and the title is known there. */
    private fun loadSimilar() = viewModelScope.launch(Dispatchers.IO) {
        if (!c.settings.current.details.similar) return@launch
        try {
            val anime = animeFlow.filterNotNull().first()
            val id = malIdOf(anime) ?: return@launch
            similarRaw.value = c.shikimori.similar(id, censored = !c.settings.current.showNsfw)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            Diag.w(TAG, "Похожие: " + e.message)
        }
    }

    private var openingRelated = false

    /** Opens the Shikimori page of a title of «Связанные» (creates its local entry on the first open). */
    fun openRelated(item: RelatedTitle, onOpened: (Long) -> Unit) {
        if (openingRelated) return
        openingRelated = true
        viewModelScope.launch {
            try {
                onOpened(c.library.getOrInsert(Shikimori.SOURCE_ID, item.item.anime.toSAnime()))
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                _messages.send(e.readableMessage())
            } finally {
                openingRelated = false
            }
        }
    }

    private val _askList = MutableStateFlow(false)
    /** The star was tapped: «Куда добавить?» is open, like the list menu on Shikimori. */
    val askList: StateFlow<Boolean> = _askList.asStateFlow()
    val lists: StateFlow<List<CategoryEntity>> = c.library.categoryDao.observeAll()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())
    val currentList: StateFlow<Long?> = c.library.categoryDao.observeLink(animeId).map { it?.categoryId }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)

    private val _rate = MutableStateFlow<RateState?>(null)
    /** The own score on Shikimori.rip; null — nobody is logged in, or the title is not found there. */
    val rate: StateFlow<RateState?> = _rate.asStateFlow()
    private var rateMalId: Long? = null

    /** MyAnimeList id of [a]: Shikimori uses the same ids. */
    private suspend fun malIdOf(a: AnimeEntity): Long? {
        if (a.source == Shikimori.SOURCE_ID) return Shikimori.idFromUrl(a.url)
        val catalogId = a.catalogId ?: c.catalogLinker.resolve(a.id) ?: return null
        val catalog = c.library.animeDao.get(catalogId) ?: return null
        return Shikimori.idFromUrl(catalog.url)
    }

    fun loadRate() = viewModelScope.launch {
        if (c.shikimoriAccount.user.value == null) {
            _rate.value = null
            return@launch
        }
        if (_rate.value?.busy == true) return@launch
        val a = c.library.animeDao.get(animeId) ?: return@launch
        val id = try {
            malIdOf(a)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            null
        } ?: return@launch
        rateMalId = id
        val r = try {
            c.shikimoriAccount.rateOf(id)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            return@launch
        }
        _rate.value = RateState(score = r?.score ?: 0, inList = r != null)
        c.myScores.put(id, r?.score ?: 0)
    }

    fun setScore(score: Int) = viewModelScope.launch {
        val id = rateMalId ?: return@launch
        val before = _rate.value ?: RateState()
        if (before.busy || score == before.score) return@launch
        _rate.value = before.copy(score = score, busy = true)
        try {
            val r = c.shikimoriAccount.setScore(id, score)
            _rate.value = RateState(score = r?.score ?: score, inList = r != null || before.inList)
            c.myScores.put(id, r?.score ?: score)
            _messages.send(
                when {
                    score == 0 -> "Оценка убрана"
                    !before.inList -> "Оценка " + score + " · на Shikimori тайтл в «Просмотрено»"
                    else -> "Оценка " + score + " · " + scoreLabel(score)
                },
            )
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            _rate.value = before
            _messages.send("Не удалось поставить оценку: " + e.readableMessage())
        }
    }

    fun toggleFavorite() = viewModelScope.launch {
        c.library.animeDao.get(animeId) ?: return@launch
        c.library.ensureCategories()
        _askList.value = true
    }

    fun dismissList() {
        _askList.value = false
    }

    fun putInList(categoryId: Long) = viewModelScope.launch {
        _askList.value = false
        val was = c.library.animeDao.get(animeId)?.favorite == true
        c.listSync.putInList(animeId, categoryId)
        val name = c.library.categoryDao.get(categoryId)?.name ?: return@launch
        _messages.send((if (was) "Перемещено в «" else "Добавлено в «") + name + "»")
    }

    fun removeFavorite() = viewModelScope.launch {
        _askList.value = false
        c.listSync.unfavorite(animeId)
        _messages.send("Убрано из библиотеки")
    }

    suspend fun createList(name: String): Long = c.listSync.createList(name)

    private suspend fun ownerId(): Long? {
        val a = c.library.animeDao.get(animeId) ?: return null
        return if (a.source == Shikimori.SOURCE_ID) a.linkedAnimeId else a.id
    }

    fun toggleSort() = viewModelScope.launch {
        // «Все» keeps its own order, on the catalogue entry.
        val id = (if (state.value.showAll) animeId else ownerId()) ?: return@launch
        val a = c.library.animeDao.get(id) ?: return@launch
        c.library.animeDao.setSortDescending(id, !a.sortDescending)
    }

    fun setSeen(episode: EpisodeEntity, seen: Boolean) = viewModelScope.launch {
        c.library.setSeen(listOf(episode.id), seen)
    }

    fun markPreviousSeen(episode: EpisodeEntity) = viewModelScope.launch {
        val ordered = c.library.episodeDao.forAnime(episode.animeId).sortedForWatching()
        val idx = ordered.indexOfFirst { it.id == episode.id }
        if (idx >= 0) c.library.setSeen(ordered.take(idx + 1).map { it.id }, true)
    }

    fun markAll(seen: Boolean) = viewModelScope.launch {
        val st = state.value
        if (st.showAll) {
            c.library.setSeen(st.options.flatMap { o -> o.episodes.map { it.id } }, seen)
            return@launch
        }
        val id = ownerId() ?: return@launch
        c.library.setSeen(c.library.episodeDao.forAnime(id).map { it.id }, seen)
    }

    /** «Все»: an episode is (un)marked in every source that has it. */
    fun setSeen(episode: MergedEpisode, seen: Boolean) = viewModelScope.launch {
        c.library.setSeen(episode.variants.map { it.episode.id }, seen)
    }

    fun markPreviousSeen(episode: MergedEpisode) = viewModelScope.launch {
        val ids = state.value.merged
            .filter { it.number <= episode.number }
            .flatMap { m -> m.variants.map { it.episode.id } }
        c.library.setSeen(ids, true)
    }

    fun setAccent(start: Color, end: Color) = extra.update { it.copy(accent = start to end) }

    /** Source entries: opens the season as its own page. Returns its id. */
    suspend fun openSeason(season: SAnime): Long {
        val anime = c.library.animeDao.get(animeId) ?: error("Нет тайтла")
        return c.library.getOrInsert(anime.source, season)
    }

    /** Catalogue entries: the season becomes the source of this page. */
    fun linkSeason(season: SAnime) {
        val owner = state.value.linked ?: return
        link(owner.source, season, playAfter = false)
    }

    suspend fun webUrl(): String? = withContext(Dispatchers.IO) {
        val anime = c.library.animeDao.get(animeId) ?: return@withContext null
        if (anime.source == Shikimori.SOURCE_ID) {
            return@withContext Shikimori.idFromUrl(anime.url)?.let { c.shikimori.pageUrl(it) }
        }
        val source = c.sources.get(anime.source) as? AnimeHttpSource ?: return@withContext null
        runCatching { source.getAnimeUrl(anime.toSAnime()) }.getOrNull()
    }

    /** The source entry page (for «Открыть в источнике»). */
    suspend fun sourceUrl(): String? = withContext(Dispatchers.IO) {
        val id = ownerId() ?: return@withContext null
        val anime = c.library.animeDao.get(id) ?: return@withContext null
        val source = c.sources.get(anime.source) as? AnimeHttpSource ?: return@withContext null
        runCatching { source.getAnimeUrl(anime.toSAnime()) }.getOrNull()
    }

    /** The page of one of the found entries in its source (a long press on the source in «Где смотреть»). */
    suspend fun sourceUrlOf(entryId: Long): String? = withContext(Dispatchers.IO) {
        val anime = c.library.animeDao.get(entryId) ?: return@withContext null
        val source = c.sources.get(anime.source) as? AnimeHttpSource ?: return@withContext null
        runCatching { source.getAnimeUrl(anime.toSAnime()) }.getOrNull()
    }

    private companion object {
        const val TAG = "Details"

        /** How long the episodes wait for their names and frames at most before they show without them. */
        const val GUIDE_WAIT_MS = 3_500L

        /** Catalogue id → entries found for it, so a page opened again shows its sources at once. */
        val knownOptions = ConcurrentHashMap<Long, List<Long>>()
    }
}
