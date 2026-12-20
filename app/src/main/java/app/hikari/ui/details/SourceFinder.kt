package app.hikari.ui.details

import eu.kanade.tachiyomi.network.SourceRequestScope
import android.graphics.drawable.Drawable
import app.hikari.AppContainer
import app.hikari.catalog.CatalogAnime
import app.hikari.catalog.CatalogMatcher
import app.hikari.data.safeTitle
import app.hikari.data.safeUrl
import app.hikari.sources.HikariSource
import app.hikari.ui.browse.languageEnabled
import app.hikari.util.Diag
import app.hikari.util.readableMessage
import eu.kanade.tachiyomi.animesource.AnimeCatalogueSource
import eu.kanade.tachiyomi.animesource.model.SAnime
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import java.util.concurrent.ConcurrentHashMap

/** One source while looking for a title in it. */
data class FoundSource(
    val sourceId: Long,
    val name: String,
    val lang: String,
    val icon: Drawable? = null,
    val iconUrl: String? = null,
    val isSora: Boolean = false,
    val loading: Boolean = true,
    /** Results whose title matches one of the names of the title (exact matches only). */
    val matches: List<SAnime> = emptyList(),
    val error: String? = null,
)

data class FinderState(
    val started: Boolean = false,
    val hasSources: Boolean = true,
    val sources: List<FoundSource> = emptyList(),
    /** The user's own query («Искать вручную»); null when the title's names are searched. */
    val manualQuery: String? = null,
) {
    val running: Boolean get() = sources.any { it.loading }
    val done: Int get() = sources.count { !it.loading }
    val matched: Int get() = sources.count { it.matches.isNotEmpty() }

    /** Sources with matches first, then the ones still searching, nothing, errors. */
    val ordered: List<FoundSource>
        get() = sources.withIndex().sortedWith(
            compareBy<IndexedValue<FoundSource>> {
                val s = it.value
                when {
                    s.matches.isNotEmpty() -> 0
                    s.loading -> 1
                    s.error == null -> 2
                    else -> 3
                }
            }.thenBy { it.index },
        ).map { it.value }
}

/** A late catalogue response can enrich one automatic search, never a later or a manual search. */
internal class FinderRefinement(private val original: CatalogMatcher.Names) {
    private var followUp: Job? = null
    private val pages = ConcurrentHashMap<Pair<Long, String>, List<SAnime>>()

    // Re-match the original page against new aliases without requesting it a second time.
    suspend fun page(id: Long, query: String, load: suspend () -> List<SAnime>): List<SAnime> {
        val key = id to query.trim().lowercase()
        return pages[key] ?: load().also { if (it.size <= 100) pages[key] = it }
    }

    fun after(
        scope: CoroutineScope, initial: Job, enriched: CatalogMatcher.Names, work: suspend () -> Unit,
    ): Job? {
        followUp?.let { return it.takeIf { job -> job.isActive } }
        val previous = original.all.mapTo(mutableSetOf()) { it.trim().lowercase() }
        // Different alphabets may have the same normalized match key but require a new search query.
        if (initial.isCancelled || enriched.all.none { it.isNotBlank() && it.trim().lowercase() !in previous }) return null
        val next = scope.launch(start = CoroutineStart.LAZY) {
            initial.join()
            if (!initial.isCancelled) work()
            pages.clear()
        }
        followUp = next
        next.start()
        return next
    }

    fun cancel() { followUp?.cancel() }
}

internal fun FinderState.refinementTargets(): Set<Long> {
    if (!started || running || manualQuery != null) return emptySet()
    return sources.filter { it.matches.isEmpty() }.mapTo(mutableSetOf()) { it.sourceId }
}

/**
 * Looks for one title in all enabled sources at once (Aniyomi extensions and Sora modules), trying
 * its Russian, romaji and English names, and keeps only the results that really are this title:
 * a source either has it or it does not — there are no «similar» guesses to choose from.
 */
class SourceFinder(private val c: AppContainer, private val scope: CoroutineScope) {
    private val _state = MutableStateFlow(FinderState())
    val state: StateFlow<FinderState> = _state.asStateFlow()
    private var job: Job? = null
    private var refinement: FinderRefinement? = null
    private var names: CatalogMatcher.Names? = null
    private val keyCache = ConcurrentHashMap<String, Set<String>>()

    /** Starts the search unless the same names were already searched (pass [force] to repeat it). */
    fun start(names: CatalogMatcher.Names, force: Boolean = false, catalogId: Long? = null, anime: CatalogAnime? = null) {
        val st = _state.value
        // Results of the same names — or of the user's own query — are kept until «Повторить».
        if (!force && st.started && (st.manualQuery != null || names == this.names) && (st.running || st.sources.any { it.error == null })) return
        this.names = names
        val keys = CatalogMatcher.keys(names)
        val round = FinderRefinement(names)
        launchSearch(manualQuery = null, round = round) { source ->
            findIn(source, names, catalogId, anime, keys, round.takeIf { anime == null })
        }
    }

    /** Wait for the Room-name pass, keeping all its matches visible while checking the remaining sources. */
    internal fun refine(newNames: CatalogMatcher.Names, catalogId: Long?, anime: CatalogAnime?): Job? {
        val initial = job ?: return null
        val round = refinement ?: return null
        return round.after(scope, initial, newNames) {
            if (job !== initial || refinement !== round) return@after
            val missing = _state.value.refinementTargets()
            names = newNames
            val sources = enabledSources().filter { it.id in missing }
            if (sources.isEmpty()) return@after
            val pending = sources.mapTo(mutableSetOf()) { it.id }
            _state.update { state -> state.copy(sources = state.sources.map {
                if (it.sourceId in pending) it.copy(loading = true, error = null) else it
            }) }
            val keys = CatalogMatcher.keys(newNames)
            scan(sources) { findIn(it, newNames, catalogId, anime, keys, round) }
        }
    }

    internal suspend fun findIn(
        source: AnimeCatalogueSource, names: CatalogMatcher.Names, catalogId: Long?, anime: CatalogAnime?,
        keys: Set<String> = CatalogMatcher.keys(names),
        round: FinderRefinement? = null,
    ): FoundSource = if (source is HikariSource && source.usesTorrents && catalogId != null) {
        searchPackageTitle(source, catalogId, names, anime)
    } else {
        searchOne(source, names, keys, round)
    }

    /** Searches every source for the user's own [query]; every result is a candidate. */
    fun startManual(query: String) {
        val q = query.trim()
        if (q.isEmpty()) return
        names = null
        launchSearch(manualQuery = q) { source -> searchManual(source, q) }
    }

    private fun enabledSources(): List<AnimeCatalogueSource> {
        val settings = c.settings.current
        return c.sources.catalogueSources()
            .filter { it.id.toString() !in settings.hiddenSources }
            .filter { it.id.toString() in settings.pinnedSources || languageEnabled(it.lang, settings.languages) }
            .distinctBy { it.id }
            .sortedWith(
                compareByDescending<AnimeCatalogueSource> { it.id.toString() in settings.pinnedSources }
                    .thenBy { it.name.lowercase() },
            )
    }

    private fun launchSearch(
        manualQuery: String?, round: FinderRefinement? = null, search: suspend (AnimeCatalogueSource) -> FoundSource,
    ) {
        refinement?.cancel()
        refinement = round
        job?.cancel()
        job = scope.launch {
            c.sources.awaitReady()
            ensureActive()
            val entries = c.sources.entries.value
            val sources = enabledSources()
            _state.value = FinderState(
                started = true,
                hasSources = sources.isNotEmpty(),
                sources = sources.map { s ->
                    val e = entries[s.id]
                    FoundSource(s.id, s.name, s.lang, e?.icon, e?.iconUrl, e?.isSora == true)
                },
                manualQuery = manualQuery,
            )
            scan(sources, search)
        }
    }

    private suspend fun scan(
        sources: List<AnimeCatalogueSource>, search: suspend (AnimeCatalogueSource) -> FoundSource,
    ) = coroutineScope {
        val semaphore = Semaphore(5)
        sources.forEach { source ->
            launch {
                val result = semaphore.withPermit { withContext(Dispatchers.IO) { search(source) } }
                ensureActive()
                _state.update { s -> s.copy(sources = s.sources.map { if (it.sourceId == source.id) result else it }) }
            }
        }
    }

    private fun base(source: AnimeCatalogueSource): FoundSource =
        _state.value.sources.firstOrNull { it.sourceId == source.id } ?: FoundSource(source.id, source.name, source.lang)

    private suspend fun searchManual(source: AnimeCatalogueSource, query: String): FoundSource {
        val base = base(source)
        return try {
            val page = withTimeout(QUERY_TIMEOUT_MS) { SourceRequestScope.withSource(source.id) { source.getSearchAnime(1, query, source.getFilterList()) } }
            val found = page.animes.filter { !it.safeTitle().isNullOrBlank() && it.safeUrl() != null }.distinctBy { it.safeUrl() }
            base.copy(loading = false, matches = found.take(MAX_MANUAL))
        } catch (e: TimeoutCancellationException) {
            base.copy(loading = false, error = "Источник не ответил вовремя")
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            Diag.w(TAG, "${source.name}: поиск «$query» не удался", e)
            base.copy(loading = false, error = e.readableMessage())
        }
    }

    private suspend fun searchPackageTitle(
        source: HikariSource,
        catalogId: Long,
        names: CatalogMatcher.Names,
        anime: CatalogAnime?,
    ): FoundSource {
        val base = base(source)
        return try {
            val match = withTimeout(QUERY_TIMEOUT_MS) { source.findTitle(catalogId, names, anime) }
            base.copy(loading = false, matches = listOfNotNull(match))
        } catch (_: TimeoutCancellationException) {
            base.copy(loading = false, error = "Источник не ответил вовремя")
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            base.copy(loading = false, error = e.readableMessage())
        }
    }

    private suspend fun searchOne(
        source: AnimeCatalogueSource, names: CatalogMatcher.Names, keys: Set<String>, round: FinderRefinement?,
    ): FoundSource {
        val base = base(source)
        val matches = LinkedHashMap<String, SAnime>()
        var error: String? = null
        for (query in CatalogMatcher.queries(source.lang, names)) {
            try {
                suspend fun load() = withTimeout(QUERY_TIMEOUT_MS) { SourceRequestScope.withSource(source.id) { source.getSearchAnime(1, query, source.getFilterList()) }.animes }
                val page = round?.page(source.id, query, ::load) ?: load()
                page
                    .filter { !it.safeTitle().isNullOrBlank() && it.safeUrl() != null }
                    .filter { CatalogMatcher.matches(it.safeTitle().orEmpty(), keys, keyCache) }
                    .forEach { matches.putIfAbsent(it.safeUrl()!!, it) }
                error = null
                if (matches.isNotEmpty()) break
            } catch (e: TimeoutCancellationException) {
                error = "Источник не ответил вовремя"
                break
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                Diag.w(TAG, "${source.name}: поиск «$query» не удался", e)
                error = e.readableMessage()
                break
            }
        }
        return base.copy(loading = false, matches = matches.values.toList(), error = error.takeIf { matches.isEmpty() })
    }

    fun cancel() {
        refinement?.cancel()
        refinement = null
        job?.cancel()
        _state.update { s -> s.copy(sources = s.sources.map { if (it.loading) it.copy(loading = false, error = "Поиск остановлен") else it }) }
    }

    private companion object {
        const val TAG = "SourceFinder"
        const val QUERY_TIMEOUT_MS = 25_000L
        const val MAX_MANUAL = 8
    }
}
