package app.hikari.catalog

import app.hikari.data.LibraryRepository
import app.hikari.util.Diag
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import java.util.concurrent.ConcurrentHashMap

/**
 * Finds the Shikimori entry of a title watched straight from a source, so the history shows it once —
 * with the Shikimori name and poster — whichever sources its episodes came from.
 * Only an exact match of the names counts; a title without one stays as it is.
 */
class CatalogLinker(
    private val library: LibraryRepository,
    private val scope: CoroutineScope,
    private val search: suspend (query: String) -> List<CatalogAnime>,
    private val now: () -> Long = System::currentTimeMillis,
) {
    private val pending = ConcurrentHashMap.newKeySet<Long>()

    // Shikimori limits requests: one title at a time.
    private val permits = Semaphore(1)

    /** Looks [animeId] up in the background (once at a time per entry). */
    fun ensure(animeId: Long) {
        if (!pending.add(animeId)) return
        scope.launch(Dispatchers.IO) {
            try {
                permits.withPermit { link(animeId) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                // Offline or Shikimori is down: tried again next time.
                Diag.w(TAG, "$animeId: ${e.message}")
            } finally {
                pending.remove(animeId)
            }
        }
    }

    /** Like [link], but waits its turn with the background lookups and never throws (null on errors). */
    suspend fun resolve(animeId: Long): Long? = try {
        withContext(Dispatchers.IO) { permits.withPermit { link(animeId) } }
    } catch (e: CancellationException) {
        throw e
    } catch (e: Throwable) {
        Diag.w(TAG, "$animeId: ${e.message}")
        null
    }

    /** The Shikimori entry of source entry [animeId] (found now or before), or null. */
    suspend fun link(animeId: Long): Long? {
        val a = library.animeDao.get(animeId) ?: return null
        if (a.source == Shikimori.SOURCE_ID) return null
        a.catalogId?.let { return it }
        library.animeDao.linkedFrom(a.id)?.let { c ->
            library.animeDao.setCatalog(a.id, c.id)
            return c.id
        }
        if (a.catalogCheckedAt > 0 && now() - a.catalogCheckedAt < RECHECK_MS) return null
        val hit = find(a.title, search)
        if (hit == null) {
            library.animeDao.setCatalogChecked(a.id, now())
            return null
        }
        val catalogId = library.getOrInsert(Shikimori.SOURCE_ID, hit.toSAnime())
        library.animeDao.setCatalogIfMissing(a.id, catalogId)
        // The Shikimori page shows the episodes of this source until another one is chosen there.
        val catalog = library.animeDao.get(catalogId)
        if (catalog != null && catalog.linkedAnimeId == null) library.animeDao.setLinked(catalogId, a.id)
        return library.animeDao.get(a.id)?.catalogId ?: catalogId
    }

    companion object {
        private const val TAG = "CatalogLinker"

        /** Titles without a match are looked up again after a week (Shikimori may have added them). */
        const val RECHECK_MS = 7L * 24 * 60 * 60 * 1000

        /** The Shikimori title among [results] one of whose names is [title]. */
        fun pick(title: String, results: List<CatalogAnime>): CatalogAnime? {
            val keys = CatalogMatcher.keys(CatalogMatcher.Names.ofTitle(title))
            if (keys.isEmpty()) return null
            return results.firstOrNull { r -> CatalogMatcher.Names.of(r).all.any { name -> CatalogMatcher.matches(name, keys) } }
        }

        /** Searches Shikimori by the names in [title] ("Русское / Romaji"): at most two queries. */
        suspend fun find(title: String, search: suspend (String) -> List<CatalogAnime>): CatalogAnime? {
            val names = CatalogMatcher.Names.ofTitle(title)
            val queries = (names.russian + names.latin).map { it.trim() }.filter { it.length >= 2 }.distinctBy { it.lowercase() }.take(2)
            for (q in queries) pick(title, search(q))?.let { return it }
            return null
        }
    }
}
