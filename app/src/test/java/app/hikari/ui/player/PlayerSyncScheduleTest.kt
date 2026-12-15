package app.hikari.ui.player

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withTimeoutOrNull
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class PlayerSyncScheduleTest {
    private fun plan(
        length: Long = 1_200_000L, lowRam: Boolean = false, processors: Int = 6,
        torrent: Boolean = false, ready: Boolean = true,
    ) = PlayerSyncSchedule(length, lowRam, processors, torrent, ready)

    @Test fun onlyCapableReadyHttpDevicesOverlapProbes() {
        assertEquals(2, plan().parallelism)
        assertEquals(1, plan(torrent = true).parallelism)
        assertEquals(1, plan(lowRam = true).parallelism)
        assertEquals(1, plan(processors = 2).parallelism)
        assertEquals(1, plan(ready = false).parallelism)
    }

    @Test fun trimmedAudioAndFramesStillShareTheOriginalSceneCenter() {
        val schedule = plan()
        val scene = 94_000L
        val expected = scene + IncluderSync.WINDOW_MS / 2
        assertEquals(14_000L, schedule.pcmMs)
        assertEquals(expected, schedule.audioStart(scene) + schedule.pcmMs / 2)
        assertEquals(expected, schedule.frameStart(scene) + SYNC_FRAME_WINDOW_MS / 2)
        assertEquals(6_000L, schedule.pcmMs - 8_000L)
    }

    @Test fun noPrerollIsLostOnShortOrUnknownClips() {
        val short = plan(length = 8_000L)
        assertEquals(0L, short.audioStart(0L))
        assertEquals(8_000L, short.pcmMs)
        assertEquals(4_000L, short.frameStart(0L) + SYNC_FRAME_WINDOW_MS / 2)
        assertEquals(0L, plan(length = -1L).audioStart(0L))
        assertEquals(IncluderSync.WINDOW_MS, plan(length = -1L).pcmMs)
    }

    @Test fun openingIsInstantIfCachedAndNeverCancelsTheSharedLookup() = runTest {
        assertEquals(listOf("op"), PlayerSyncSchedule.opening { listOf("op") })
        assertEquals(0L, currentTime)
        val pending = async { delay(1_500); listOf("late") }
        assertTrue(PlayerSyncSchedule.opening { pending.await() }.isEmpty())
        assertEquals(350L, currentTime)
        assertTrue(pending.isActive)
        assertEquals(listOf("late"), pending.await())
    }

    @Test fun livePlaybackGetsPriorityAndStaleJobsCannotResumeReads() = runTest {
        val schedule = plan()
        assertTrue(schedule.canRead({ true }) { currentTime < 300L })
        assertEquals(300L, currentTime)
        assertFalse(schedule.canRead({ currentTime < 500L }) { true })
        assertEquals(500L, currentTime)
        val expired = withTimeoutOrNull(50L) { schedule.canRead({ true }) { true } }
        assertTrue(expired == null)
        assertEquals(550L, currentTime)
    }
}
