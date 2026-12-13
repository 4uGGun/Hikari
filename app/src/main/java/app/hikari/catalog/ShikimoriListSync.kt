package app.hikari.catalog

import app.hikari.data.LIST_NAME_MAX
import app.hikari.data.LibraryRepository
import app.hikari.data.db.AnimeEntity
import app.hikari.data.db.CategoryEntity
import app.hikari.util.Diag
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.util.Collections

/**
 * «Избранное» ↔ the lists on shikimori.rip, both ways. The six Shikimori lists are statuses; own lists are the
 * site's «свои списки» (status `custom` + the list id). A change in the app is sent right away (or with the next
 * sync when offline), a sync brings titles, moves and lists from the site. An own list the site did not take
 * stays in the app only: its titles stay where the user put them whatever the site says.
 */
class ShikimoriListSync(
    private val account: ShikimoriAccount,
    private val library: LibraryRepository,
    private val scope: CoroutineScope,
    /** The own scores of the list, kept for «Избранное». */
    private val myScores: app.hikari.data.MyScores? = null,
) {
    data class Report(
        val imported: Int,
        val moved: Int,
        val sent: Int,
        val cleared: Int,
        val lists: Int = 0,
    ) {
        val message: String?
            get() {
                val parts = buildList {
                    if (lists > 0) add("новых списков " + lists)
                    if (imported > 0) add("добавлено " + imported)
                    if (moved > 0) add("переложено " + moved)
                    if (sent > 0) add("отправлено " + sent)
                    if (cleared > 0) add("убрано из списков " + cleared)
                }
                return if (parts.isEmpty()) null else ShikimoriAccount.TITLE + ": " + parts.joinToString(", ")
            }
    }

    private val lock = Mutex()
    private val _running = MutableStateFlow(false)
    val running: StateFlow<Boolean> = _running.asStateFlow()

    @Volatile private var lastSync = 0L

    /** The site did not take an own list: no new tries for [RETRY_LISTS_MS]. */
    @Volatile private var listsRefusedAt = 0L

    /** Site lists deleted in the app whose deletion the site did not take: not brought back until a restart. */
    private val dropped: MutableSet<Long> = Collections.synchronizedSet(HashSet())

    /** Shikimori id of a local title without going online: catalogue entries carry it, source entries get it from their page. */
    suspend fun malIdOf(a: AnimeEntity): Long? {
        if (a.source == Shikimori.SOURCE_ID) return Shikimori.idFromUrl(a.url)
        val catalog = a.catalogId?.let { library.animeDao.get(it) } ?: return null
        return Shikimori.idFromUrl(catalog.url)
    }

    /** Puts [animeId] into the list [categoryId] (adding it to «Избранное»); null — without a list. */
    suspend fun putInList(animeId: Long, categoryId: Long?) {
        library.putInList(animeId, categoryId)
        if (categoryId != null) push(animeId)
    }

    /** Takes [animeId] out of «Избранное»; a title from a list on the site leaves that list there too. */
    suspend fun unfavorite(animeId: Long) {
        val link = library.categoryDao.linkOf(animeId)
        val category = link?.let { library.categoryDao.get(it.categoryId) }
        val onSite = category != null && (category.status != null || category.remoteId != null)
        val malId = if (onSite && account.loggedIn) library.animeDao.get(animeId)?.let { malIdOf(it) } else null
        library.setFavorite(animeId, false)
        if (malId == null) return
        launchQuiet("не удалось убрать из списка") { account.removeFromList(malId) }
    }

    /** A new own list at the end; it is created on the site too when logged in. Returns the local id. */
    suspend fun createList(name: String): Long {
        val id = library.createCategory(name)
        if (account.loggedIn) {
            launchQuiet("не удалось создать список на сайте") {
                library.categoryDao.get(id)?.let { ensureRemote(it) }
            }
        }
        return id
    }

    /** Renames an own list here and on the site. */
    suspend fun renameList(id: Long, name: String) {
        library.renameCategory(id, name)
        val category = library.categoryDao.get(id) ?: return
        val remoteId = category.remoteId ?: return
        if (!account.loggedIn) return
        launchQuiet("не удалось переименовать список на сайте") { account.renameCustomList(remoteId, category.name) }
    }

    /** Deletes an own list here and on the site; its titles stay in «Избранное» without a list. */
    suspend fun deleteList(id: Long) {
        val remoteId = library.categoryDao.get(id)?.takeIf { it.own }?.remoteId
        library.deleteCategory(id)
        if (remoteId == null || !account.loggedIn) return
        dropped += remoteId
        launchQuiet("не удалось удалить список на сайте") { account.deleteCustomList(remoteId) }
    }

    /** Sends the list of [animeId] after a change in the app; when it fails the title waits for the next sync. */
    fun push(animeId: Long) {
        if (!account.loggedIn) return
        launchQuiet("не удалось отправить список") { pushOne(animeId) }
    }

    private fun launchQuiet(what: String, block: suspend () -> Unit) {
        scope.launch {
            try {
                lock.withLock { block() }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                Diag.w(TAG, what + ": " + e.message)
            }
        }
    }

    private suspend fun pushOne(animeId: Long) {
        val link = library.categoryDao.linkOf(animeId) ?: return
        if (!link.dirty) return
        val category = library.categoryDao.get(link.categoryId) ?: return
        // An own list the site does not have yet: the title stays dirty and goes once the list is there.
        val listId = if (category.own) ensureRemote(category) ?: return else null
        val status = category.status ?: ShikimoriAccount.CUSTOM_STATUS
        val anime = library.animeDao.get(animeId) ?: return
        // No Shikimori page yet: it goes with a sync once the title is linked.
        val malId = malIdOf(anime) ?: return
        account.setStatus(malId, status, customListId = listId)
        library.categoryDao.markClean(animeId, link.categoryId)
    }

    /**
     * The site id of the own list [category], creating the list there first (or taking the site's list with the
     * same name from [known]). Null — the site did not take it. Runs under [lock].
     */
    private suspend fun ensureRemote(category: CategoryEntity, known: List<ShikimoriAccount.CustomList>? = null): Long? {
        category.remoteId?.let { return it }
        if (!category.own || !account.loggedIn) return null
        if (System.currentTimeMillis() - listsRefusedAt < RETRY_LISTS_MS) return null
        return try {
            val taken = library.categoryDao.all().mapNotNull { it.remoteId }.toSet()
            val lists = known ?: fetchLists()
            val same = lists?.firstOrNull { it.id !in taken && it.name.equals(category.name, ignoreCase = true) }
            val remoteId = same?.id ?: account.createCustomList(category.name)
            library.categoryDao.setRemoteId(category.id, remoteId)
            Diag.i(TAG, "список «" + category.name + "» на сайте: " + remoteId)
            remoteId
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            listsRefusedAt = System.currentTimeMillis()
            Diag.w(TAG, "список «" + category.name + "» не создан на сайте: " + e.message)
            null
        }
    }

    private suspend fun fetchLists(): List<ShikimoriAccount.CustomList>? = try {
        account.customLists()
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        Diag.w(TAG, "свои списки с сайта не получены: " + e.message)
        null
    }

    /** The player moved the title on the site («Смотрю» → «Просмотрено»): the same list here. */
    suspend fun onRemoteStatus(malId: Long, status: String) {
        val category = library.ensureCategories().firstOrNull { it.status == status } ?: return
        for (a in library.animeDao.favorites()) {
            if (malIdOf(a) != malId) continue
            val link = library.categoryDao.linkOf(a.id)
            val current = link?.let { library.categoryDao.get(it.categoryId) }
            if (current != null && current.own) continue
            if (link?.categoryId != category.id) library.putInList(a.id, category.id, dirty = false)
        }
    }

    /** A sync unless one ran recently (opening «Избранное»). */
    suspend fun syncIfStale(): Report? {
        if (!account.loggedIn || _running.value) return null
        if (System.currentTimeMillis() - lastSync < STALE_MS) return null
        return sync()
    }

    /**
     * Sends what changed in the app, then brings the lists from the site. Runs to the end even when the screen
     * that asked for it is closed. Null — not logged in.
     */
    suspend fun sync(): Report? {
        if (!account.loggedIn) return null
        return scope.async {
            lock.withLock {
                _running.value = true
                try {
                    doSync()
                } finally {
                    lastSync = System.currentTimeMillis()
                    _running.value = false
                }
            }
        }.await()
    }

    private suspend fun doSync(): Report {
        var categories = library.ensureCategories()
        var lists = 0

        // 0. Own lists: the site's ones come here (new, renamed, deleted), ours go there.
        val remoteLists = fetchLists()
        if (remoteLists != null) {
            val remoteIds = remoteLists.map { it.id }.toSet()
            for (r in remoteLists) {
                if (r.id in dropped) continue
                val name = r.name.trim().take(LIST_NAME_MAX)
                if (name.isEmpty()) continue
                val linked = categories.firstOrNull { it.remoteId == r.id }
                    ?: categories.firstOrNull { it.own && it.remoteId == null && it.name.equals(name, ignoreCase = true) }
                        ?.also { library.categoryDao.setRemoteId(it.id, r.id) }
                when {
                    linked == null -> {
                        library.createCategory(name, remoteId = r.id)
                        lists++
                    }
                    linked.name != name -> library.renameCategory(linked.id, name)
                }
            }
            for (c in categories) {
                val remoteId = c.remoteId ?: continue
                if (c.own && remoteId !in remoteIds) library.deleteCategory(c.id)
            }
            categories = library.categoryDao.all()
        }
        for (c in categories) if (c.own && c.remoteId == null) ensureRemote(c, remoteLists)
        categories = library.categoryDao.all()

        val byId = categories.associateBy { it.id }
        val byStatus = categories.filter { it.status != null }.associateBy { it.status!! }
        val byRemote = categories.filter { it.own && it.remoteId != null }.associateBy { it.remoteId!! }.toMutableMap()
        val remote = account.animeList()
        myScores?.putAll(remote.associate { it.animeId to it.score })
        val remoteByMal = remote.associateBy { it.animeId }
        val links = library.categoryDao.links().associateBy { it.animeId }
        val localByMal = LinkedHashMap<Long, AnimeEntity>()
        for (a in library.animeDao.favorites()) {
            val id = malIdOf(a) ?: continue
            // A title in a list wins over its twin without one.
            if (localByMal[id] == null || links[localByMal.getValue(id).id] == null) localByMal[id] = a
        }
        var sent = 0
        var moved = 0
        var imported = 0
        var cleared = 0

        // 1. Changes made in the app first.
        for ((malId, a) in localByMal) {
            val link = links[a.id] ?: continue
            if (!link.dirty) continue
            val category = byId[link.categoryId] ?: continue
            // An own list the site does not have: the title stays where the user put it.
            val listId = if (category.own) category.remoteId ?: continue else null
            val status = category.status ?: ShikimoriAccount.CUSTOM_STATUS
            val rate = remoteByMal[malId]
            if (rate == null || rate.status != status || (listId != null && rate.customListId != listId)) {
                account.setStatus(malId, status, rateId = rate?.rateId, lookup = false, customListId = listId)
                sent++
                delay(PUSH_GAP_MS)
            }
            library.categoryDao.markClean(a.id, link.categoryId)
        }

        // 2. Then the site: new titles come in, moved ones move here too.
        for (entry in remote) {
            val category = if (entry.status == ShikimoriAccount.CUSTOM_STATUS) {
                val listId = entry.customListId ?: continue
                byRemote[listId] ?: if (remoteLists == null && listId !in dropped) {
                    // The list names did not come: the list comes under its number and gets its name with a later sync.
                    val id = library.createCategory("Список " + listId, remoteId = listId)
                    lists++
                    library.categoryDao.get(id)?.also { byRemote[listId] = it } ?: continue
                } else {
                    continue
                }
            } else {
                byStatus[entry.status] ?: continue
            }
            val local = localByMal[entry.animeId]
            if (local == null) {
                val anime = entry.anime ?: continue
                val id = library.getOrInsert(Shikimori.SOURCE_ID, anime.toSAnime())
                library.putInList(id, category.id, dirty = false)
                imported++
                continue
            }
            val link = links[local.id]
            if (link?.dirty == true) continue
            val current = link?.let { byId[it.categoryId] }
            if (current != null && current.own && current.remoteId == null) continue
            if (link?.categoryId != category.id) {
                library.putInList(local.id, category.id, dirty = false)
                moved++
            }
        }

        // 3. Taken off the list on the site: off that list here as well (the title stays in «Избранное»).
        for ((malId, a) in localByMal) {
            if (malId in remoteByMal) continue
            val link = links[a.id] ?: continue
            if (link.dirty) continue
            val category = byId[link.categoryId] ?: continue
            if (category.own && category.remoteId == null) continue
            library.categoryDao.clearLink(a.id)
            cleared++
        }
        val report = Report(imported, moved, sent, cleared, lists)
        Diag.i(TAG, "синхронизация: " + (report.message ?: "без изменений"))
        return report
    }

    private companion object {
        const val TAG = "ShikimoriLists"
        const val STALE_MS = 15 * 60_000L
        const val RETRY_LISTS_MS = 30 * 60_000L
        /** Shikimori takes about 90 requests a minute. */
        const val PUSH_GAP_MS = 700L
    }
}
