package app.hikari.updates

import eu.kanade.tachiyomi.network.SourceRequestScope
import app.hikari.catalog.Shikimori
import app.hikari.data.LibraryRepository
import app.hikari.data.SettingsRepository
import app.hikari.data.db.AnimeEntity
import app.hikari.data.db.UpdateRow
import app.hikari.data.toSAnime
import app.hikari.source.SourceManager
import app.hikari.util.Diag
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import java.util.concurrent.atomic.AtomicInteger

/** What one check of the favourites found. */
data class UpdateResult(
    val favorites: Int,
    val checked: Int,
    val failed: Int,
    val withoutSource: Int,
    /** Episodes found by this check. */
    val newEpisodes: List<UpdateRow>,
) {
    val newCount: Int get() = newEpisodes.distinctBy { it.episode.id }.size

    /** «Новых серий: 3 · не удалось обновить: 1». */
    val message: String
        get() = when {
            favorites == 0 -> "В библиотеке пока пусто"
            checked == 0 && failed == 0 -> "Источник не выбран ни для одного тайтла"
            else -> buildString {
                append(if (newCount > 0) "Новых серий: $newCount" else "Новых серий нет")
                if (failed > 0) append(" · не удалось обновить: $failed")
                if (withoutSource > 0) append(" · без источника: $withoutSource")
            }
        }
}

/**
 * Checks every favourite for new episodes (a Shikimori title — through the source it is watched from).
 * One check at a time, whether it is started from the app or in the background.
 */
class LibraryUpdater(
    private val library: LibraryRepository,
    private val sources: SourceManager,
    private val settings: SettingsRepository,
) {
    private val mutex = Mutex()
    private val _progress = MutableStateFlow<Float?>(null)

    /** 0…1 while a check runs, else null. */
    val progress: StateFlow<Float?> = _progress.asStateFlow()

    /** Null when a check is already running. */
    suspend fun update(): UpdateResult? {
        if (!mutex.tryLock()) return null
        try {
            return withContext(Dispatchers.IO) { run() }
        } finally {
            _progress.value = null
            mutex.unlock()
        }
    }

    private suspend fun run(): UpdateResult = coroutineScope {
        _progress.value = 0f
        val startedAt = System.currentTimeMillis()
        val favorites = library.animeDao.favorites()
        val entries = favorites.mapNotNull { anime ->
            if (anime.source == Shikimori.SOURCE_ID) anime.linkedAnimeId?.let { library.animeDao.get(it) } else anime
        }.filter { it.fetchType == AnimeEntity.FETCH_EPISODES }.distinctBy { it.id }
        val withoutSource = favorites.count { it.source == Shikimori.SOURCE_ID && it.linkedAnimeId == null }
        val done = AtomicInteger(0)
        val failed = AtomicInteger(0)
        val permits = Semaphore(3)
        entries.map { anime ->
            async {
                permits.withPermit {
                    try {
                        val source = sources.await(anime.source) ?: error("источник не установлен")
                        library.syncEpisodes(anime.id, SourceRequestScope.withSource(source.id) { source.getEpisodeList(anime.toSAnime()) })
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Throwable) {
                        Diag.w(TAG, "${anime.title}: ${e.message}")
                        failed.incrementAndGet()
                    } finally {
                        _progress.value = done.incrementAndGet().toFloat() / entries.size.coerceAtLeast(1)
                    }
                }
            }
        }.awaitAll()
        settings.setLastUpdateAt(System.currentTimeMillis())
        val found = library.episodeDao.observeUpdates(since = startedAt, limit = 500).first()
        UpdateResult(
            favorites = favorites.size,
            checked = entries.size - failed.get(),
            failed = failed.get(),
            withoutSource = withoutSource,
            newEpisodes = found,
        ).also { Diag.i(TAG, it.message) }
    }

    private companion object {
        const val TAG = "Updates"
    }
}
