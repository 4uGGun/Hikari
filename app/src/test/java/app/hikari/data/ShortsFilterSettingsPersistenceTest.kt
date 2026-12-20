package app.hikari.data

import android.app.Application
import android.content.Context
import android.content.ContextWrapper
import androidx.test.core.app.ApplicationProvider
import app.hikari.catalog.CatalogFilter
import app.hikari.catalog.CatalogListing
import app.hikari.catalog.CatalogOrder
import app.hikari.catalog.CatalogStudio
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class ShortsFilterSettingsPersistenceTest {
    @get:Rule val folder = TemporaryFolder()

    private fun repository(scope: CoroutineScope): SettingsRepository {
        val files = folder.newFolder()
        val context = object : ContextWrapper(ApplicationProvider.getApplicationContext<Context>()) {
            override fun getApplicationContext(): Context = this
            override fun getFilesDir() = files
        }
        return SettingsRepository(context, scope)
    }

    private val home = CatalogFilter(listing = CatalogListing.TOP, genres = setOf(4), minScore = 8)
    private val shorts = CatalogFilter(
        genres = setOf(10), excludedGenres = setOf(22), demographic = 27,
        order = CatalogOrder.NAME, statuses = setOf("released"), ratings = setOf("pg_13"), origins = setOf("manga"),
        minScore = 6, yearFrom = 2000, yearTo = 2020, durationFrom = 15, durationTo = 25, episodesTo = 24,
        studio = CatalogStudio(7, "J.C.Staff"), libraryIn = setOf(LibraryKeys.FAVORITES),
        libraryOut = setOf(LibraryKeys.STARTED),
    )

    @Test fun olderSettingsStayIndependentAndTheGearDraftSurvivesBackupRestore() {
        runBlocking {
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
            try {
                withTimeout(15_000L) {
                    val repo = repository(scope)
                    repo.awaitLoaded()
                    assertEquals(3, repo.importJson(buildJsonObject {
                        put("home_filter", setting("string", Json.encodeToString(home)))
                        put("shorts_title_mode", setting("string", ShortsTitleMode.BEST.storageId))
                        put("shorts_duration_seconds", buildJsonObject { put("t", "int"); put("v", 120) })
                    }))
                    val old = repo.state.first { it.homeFilter == home }
                    assertEquals(CatalogFilter(), old.shortsFilter)
                    assertEquals(ShortsTitleMode.BEST, old.shortsTitleMode)
                    assertEquals(120, old.shortsDurationSeconds)

                    repo.setShortsFeedPrefs(ShortsTitleMode.RANDOM, shorts)
                    val saved = repo.state.first { it.shortsFilter == shorts }
                    assertEquals(ShortsTitleMode.RANDOM, saved.shortsTitleMode)
                    assertEquals(home, saved.homeFilter)
                    assertEquals(120, saved.shortsDurationSeconds)
                    val backup = repo.exportJson()
                    assertTrue("shorts_filter" in backup)
                    assertTrue("home_filter" in backup)

                    val restored = repository(scope)
                    restored.awaitLoaded()
                    restored.importJson(backup)
                    assertEquals(saved, restored.state.first { it.shortsFilter == shorts })
                }
            } finally { scope.cancel() }
        }
    }

    @Test fun addingAQuickGenreMergesWithLatestOtherFiltersAndResetDoesNotTouchHomeOrMode() {
        runBlocking {
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
            try {
                withTimeout(15_000L) {
                    val repo = repository(scope)
                    repo.awaitLoaded()
                    repo.setHomeFilter(home)
                    repo.setShortsFeedPrefs(ShortsTitleMode.BEST, shorts)
                    repo.state.first { it.shortsFilter == shorts && it.homeFilter == home }

                    repo.toggleShortsGenre(22) // Moves genre from excluded to included.
                    repo.toggleShortsGenre(14) // Independent tap before the UI observes either edit.
                    val merged = shorts.copy(genres = setOf(10, 14, 22), excludedGenres = emptySet())
                    val after = repo.state.first { it.shortsFilter == merged }
                    assertEquals(home, after.homeFilter)
                    assertEquals(ShortsTitleMode.BEST, after.shortsTitleMode)
                    repo.toggleShortsGenre(22)
                    repo.state.first { it.shortsFilter == merged.copy(genres = setOf(10, 14)) }
                    repo.setShortsFilter(CatalogFilter())
                    val reset = repo.state.first { it.shortsFilter == CatalogFilter() }
                    assertEquals(home, reset.homeFilter)
                    assertEquals(ShortsTitleMode.BEST, reset.shortsTitleMode)
                }
            } finally { scope.cancel() }
        }
    }

    private fun setting(type: String, value: String) = buildJsonObject { put("t", type); put("v", value) }
}
