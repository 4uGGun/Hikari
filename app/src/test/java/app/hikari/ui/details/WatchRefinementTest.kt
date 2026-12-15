package app.hikari.ui.details

import app.hikari.catalog.CatalogMatcher
import eu.kanade.tachiyomi.animesource.model.SAnime
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class WatchRefinementTest {
    private val saved = CatalogMatcher.Names.ofTitle("Наруто")
    private val enriched = saved.copy(latin = listOf("Naruto"))

    @Test fun onlyMissingSourcesInAFinishedAutomaticSearchAreRetried() {
        val source = FoundSource(1, "A", "ru", loading = false)
        val state = FinderState(started = true, sources = listOf(
            source.copy(matches = listOf(SAnime.create())),
            source.copy(sourceId = 2),
            source.copy(sourceId = 3, error = "Не ответил"),
        ))
        assertEquals(setOf(2L, 3L), state.refinementTargets())
        assertTrue(state.copy(manualQuery = "Запрос").refinementTargets().isEmpty())
        assertTrue(state.copy(started = false).refinementTargets().isEmpty())
        assertTrue(state.copy(sources = state.sources + source.copy(sourceId = 4, loading = true))
            .refinementTargets().isEmpty())
    }

    @Test fun enrichmentWaitsForRoomSearchAndRunsOnlyOnceEvenAfterNoMatches() = runTest {
        val first = CompletableDeferred<Unit>()
        val round = FinderRefinement(saved)
        var calls = 0
        val same = saved.copy(russian = listOf(" НАРУТО "))
        assertNull(round.after(this, first, same) { calls++ })
        val job = requireNotNull(round.after(this, first, enriched) { calls++ })
        assertSame(job, round.after(this, first, enriched) { calls++ })
        runCurrent()
        assertEquals(0, calls)
        assertFalse(first.isCancelled)
        first.complete(Unit)
        job.join()
        assertNull(round.after(this, first, enriched) { calls++ })
        assertEquals(1, calls)
    }

    @Test fun cancellationStopsBothWaitingAndRunningRefiners() = runTest {
        val first = CompletableDeferred<Unit>()
        val waiting = FinderRefinement(saved)
        val old = requireNotNull(waiting.after(this, first, enriched) { error("obsolete") })
        runCurrent()
        waiting.cancel()
        first.complete(Unit)
        old.join()
        assertTrue(old.isCancelled)
        val running = FinderRefinement(saved)
        val newer = requireNotNull(running.after(this, first, enriched) { awaitCancellation() })
        runCurrent()
        running.cancel()
        newer.join()
        assertTrue(newer.isCancelled)
        val stopped = CompletableDeferred<Unit>().apply { cancel() }
        assertNull(FinderRefinement(saved).after(this, stopped, enriched) { error("obsolete") })
    }

    @Test fun aPageCanBeRematchedWithoutRepeatingARequestOrMixingProviders() = runTest {
        val round = FinderRefinement(saved)
        val result = SAnime.create().apply { title = "Альтернативное название"; url = "/a" }
        val old = round.page(1, "Наруто") { listOf(result) }
        val again = round.page(1, " НАРУТО ") { error("duplicate request") }
        assertSame(old, again)
        assertFalse(CatalogMatcher.matches(again.single().title, CatalogMatcher.keys(saved)))
        val aliases = enriched.copy(other = listOf(result.title))
        assertTrue(CatalogMatcher.matches(again.single().title, CatalogMatcher.keys(aliases)))
        assertTrue(round.page(2, "Наруто") { emptyList() }.isEmpty())
        assertTrue(round.page(1, "Naruto") { emptyList() }.isEmpty())
    }
}
