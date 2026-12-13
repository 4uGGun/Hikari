package app.hikari.ui.source

import app.hikari.catalog.CatalogAnime
import app.hikari.catalog.CatalogListing
import app.hikari.catalog.CatalogMatcher
import app.hikari.catalog.CatalogPage
import app.hikari.data.safeTitle
import app.hikari.data.safeUrl
import eu.kanade.tachiyomi.animesource.AnimeCatalogueSource
import eu.kanade.tachiyomi.animesource.model.AnimeFilterList
import eu.kanade.tachiyomi.animesource.model.SAnime
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withTimeout
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference

/**
 * «Популярное» and «Новое» for Sora modules, which can only search: a page of the Shikimori list
 * (popular titles or the ones airing now) is looked up in the module title by title, and only the
 * titles the module really has are shown — with the module's own links and pictures.
 */
class SoraDiscovery(
    private val catalog: suspend (listing: CatalogListing, page: Int) -> CatalogPage,
    private val parallel: Int = 3,
    private val timeoutMs: Long = 20_000,
) {
    data class PageResult(val hasNext: Boolean, val checked: Int, val found: Int, val error: Throwable?)

    private val keyCache = ConcurrentHashMap<String, Set<String>>()

    /**
     * Looks up the titles of catalogue page [page] in [source]. Every match goes to [onFound] as soon as it is
     * found; [onProgress] gets how many titles were checked out of how many.
     */
    suspend fun page(
        source: AnimeCatalogueSource,
        listing: CatalogListing,
        page: Int,
        onFound: (SAnime) -> Unit,
        onProgress: (done: Int, total: Int) -> Unit = { _, _ -> },
    ): PageResult {
        val list = catalog(listing, page)
        val total = list.items.size
        onProgress(0, total)
        val done = AtomicInteger()
        val found = AtomicInteger()
        val failed = AtomicInteger()
        val firstError = AtomicReference<Throwable?>(null)
        val semaphore = Semaphore(parallel)
        coroutineScope {
            list.items.forEach { anime ->
                launch {
                    try {
                        val hit = semaphore.withPermit { find(source, anime) }
                        if (hit != null) {
                            found.incrementAndGet()
                            onFound(hit)
                        }
                    } catch (e: TimeoutCancellationException) {
                        failed.incrementAndGet()
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Throwable) {
                        failed.incrementAndGet()
                        firstError.compareAndSet(null, e)
                    } finally {
                        onProgress(done.incrementAndGet(), total)
                    }
                }
            }
        }
        // A module that fails on every title is broken (or its site is down): say so instead of «nothing found».
        val error = firstError.get().takeIf { total > 0 && found.get() == 0 && failed.get() == total }
        return PageResult(list.hasNext, total, found.get(), error)
    }

    /** The module's entry for [anime]: a result whose title is one of the names of the title. */
    private suspend fun find(source: AnimeCatalogueSource, anime: CatalogAnime): SAnime? {
        val names = CatalogMatcher.Names.of(anime)
        val keys = CatalogMatcher.keys(names)
        for (query in CatalogMatcher.queries(source.lang, names, max = 2)) {
            val result = withTimeout(timeoutMs) { source.getSearchAnime(1, query, AnimeFilterList()) }
            val hit = result.animes.firstOrNull { a ->
                val title = a.safeTitle()
                !title.isNullOrBlank() && a.safeUrl() != null && CatalogMatcher.matches(title, keys, keyCache)
            }
            if (hit != null) {
                if (hit.thumbnail_url.isNullOrBlank()) hit.thumbnail_url = anime.posterLarge ?: anime.poster
                return hit
            }
        }
        return null
    }

    companion object {
        const val PAGE_SIZE = 18
    }
}
