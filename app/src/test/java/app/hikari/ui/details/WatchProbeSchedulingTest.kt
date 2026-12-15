package app.hikari.ui.details

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Virtual time: no network or CPU-speed threshold is involved. */
@OptIn(ExperimentalCoroutinesApi::class)
class WatchProbeSchedulingTest {
    @Test fun queuedEpisodesDoNotBlockAFastProviderOrSpendTheirOwnTimeBudget() = runTest {
        val queue = WatchProbeQueue(maxConcurrent = 2)
        val unblock = CompletableDeferred<Unit>()
        val published = mutableListOf<Int>()
        val slow = async {
            queue.probe(1L, 500L) { unblock.await(); 1 }.value?.let(published::add)
        }
        runCurrent()
        val sameProvider = async {
            queue.probe(1L, 15L) { delay(5); 2 }.value?.let(published::add)
        }
        val fast = async {
            queue.probe(2L, 15L) { delay(4); 3 }.value?.let(published::add)
        }
        advanceTimeBy(25)
        runCurrent()
        assertTrue(fast.isCompleted)
        assertFalse(sameProvider.isCompleted)
        assertFalse(slow.isCompleted)
        assertEquals(listOf(3), published)
        unblock.complete(Unit)
        awaitAll(slow, sameProvider, fast)
        assertEquals(listOf(3, 1, 2), published)
    }

    @Test fun atMostSixProvidersRunAndWaitingForTheGlobalGateIsNotATimeout() = runTest {
        val queue = WatchProbeQueue()
        val unblock = CompletableDeferred<Unit>()
        val started = mutableSetOf<Long>()
        val first = (1L..6L).map { id ->
            async { queue.probe(id, 500L) { started += id; unblock.await(); id } }
        }
        runCurrent()
        assertEquals((1L..6L).toSet(), started)
        val seventh = async { queue.probe(7L, 10L) { started += 7L; delay(2); 7L } }
        advanceTimeBy(25)
        runCurrent()
        assertEquals(6, started.size)
        assertFalse(seventh.isCompleted)
        unblock.complete(Unit)
        assertEquals((1L..6L).toList(), first.awaitAll().map { it.value })
        assertEquals(7L, seventh.await().value)
    }

    @Test fun oneProviderCannotKeepTheSlotForItsWholeSeason() = runTest {
        val queue = WatchProbeQueue(maxConcurrent = 1)
        val started = mutableListOf<Long>()
        val jobs = (1L..3L).map { id ->
            async {
                repeat(3) {
                    queue.probe(id, 100L) { started += id; delay(3); id }
                }
            }
        }
        jobs.awaitAll()
        assertEquals(9, started.size)
        assertEquals(setOf(1L, 2L, 3L), started.take(3).toSet())
    }

    @Test fun timeoutAndUserCancellationReleaseBothSlotsWithoutPublishingLateData() = runTest {
        val queue = WatchProbeQueue(maxConcurrent = 1)
        val timedOut = queue.probe(1L, 10L) { delay(100); "late" }
        assertNull(timedOut.value)
        val active = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        val current = async { queue.probe(1L, 500L) { active.complete(Unit); release.await(); "stale" } }
        active.await()
        current.cancelAndJoin()
        assertTrue(current.isCancelled)
        assertEquals("fresh", queue.probe(1L, 10L) { "fresh" }.value)
        assertEquals("other", queue.probe(2L, 10L) { "other" }.value)
    }
}
