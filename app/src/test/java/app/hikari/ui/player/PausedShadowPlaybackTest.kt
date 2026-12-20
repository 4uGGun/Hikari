package app.hikari.ui.player

import hikari.syncnet.bg.*
import java.util.concurrent.Executor
import java.util.concurrent.atomic.AtomicLong
import org.junit.Assert.*
import org.junit.Test

class PausedShadowPlaybackTest {
    private val key = ShadowKey("bound-picture-donor-track", 1L)

    private fun paused() = PlaybackPulse(
        key, isPlaying = false, ready = false, foreground = true, bufferMs = 0L, explicitPause = true,
    )

    private class Pump : Executor {
        private var next: Runnable? = null
        var dispatches = 0
            private set
        override fun execute(r: Runnable) {
            check(next == null)
            next = r
            dispatches++
        }
        fun completeWorker() {
            val r = checkNotNull(next)
            next = null
            val thread = Thread(r, "paused-shadow-test").apply { isDaemon = true; start() }
            thread.join(2_000L)
            assertFalse(thread.isAlive)
        }
    }

    @Test fun explicitPauseStartsImmediatelyAtZeroBufferAndPublishesOnlyOnOwnerPulse() {
        val pump = Pump()
        val clock = AtomicLong(0L)
        val got = mutableListOf<Int>()
        val policy = ShadowPolicy.pausedOneShot()
        val playing = ShadowPolicy.oneTapWide()
        assertEquals(playing.maxSourceBytes, policy.maxSourceBytes)
        assertEquals(playing.maxSeeks, policy.maxSeeks)
        assertEquals(playing.timeoutMs, policy.timeoutMs)
        assertEquals(playing.maxDecodedPictures, policy.maxDecodedPictures)
        assertEquals(playing.maxLumaBytes, policy.maxLumaBytes)
        assertEquals(playing.readBytesPerSec, policy.readBytesPerSec)
        assertEquals(playing.maxTransportTimeoutMs, policy.maxTransportTimeoutMs)
        assertNull(policy.pauseReadBelowMs)
        ShadowPlayback<Int>({ _, guard ->
            guard.seek()
            guard.chargeRead(1024L)
            check(guard.ioTimeoutMs() == policy.maxTransportTimeoutMs)
            -37_000
        }, { _, result -> got += result }, policy, clock::get, { error("Unexpected buffer wait") }, pump).use { engine ->
            engine.update(paused())
            assertEquals(1, pump.dispatches)
            assertFalse(engine.stats().transportPaused)
            pump.completeWorker()
            assertTrue(got.isEmpty())
            clock.addAndGet(250L)
            engine.update(paused())
            assertEquals(listOf(-37_000), got)
            assertEquals(1, engine.stats().lastUsage?.seeks)
            assertEquals(1024L, engine.stats().lastUsage?.sourceBytes)
            repeat(10) { clock.addAndGet(250L); engine.update(paused()) }
            assertEquals(1, pump.dispatches)
            assertFalse(engine.stats().retryPending)
        }
    }

    @Test fun lostPauseOrPlaybackResumptionRejectsACompletedResultWithNoRestart() {
        for (resumed in listOf(paused().copy(explicitPause = false), paused().copy(isPlaying = true))) {
            val pump = Pump()
            val clock = AtomicLong(0L)
            val got = mutableListOf<Int>()
            ShadowPlayback<Int>({ _, g -> g.seek(); 4_010 }, { _, r -> got += r },
                ShadowPolicy.pausedOneShot(), clock::get, {}, pump).use { engine ->
                engine.update(paused().copy(explicitPause = false))
                assertEquals(0, pump.dispatches)
                engine.update(paused())
                pump.completeWorker()
                clock.addAndGet(250L)
                engine.update(resumed)
                assertEquals(ShadowStop.PLAYBACK_RESUMED, engine.stats().lastStop)
                assertTrue(got.isEmpty())
                repeat(6) { clock.addAndGet(250L); engine.update(paused()) }
                assertEquals(1, pump.dispatches)
                assertFalse(engine.stats().retryPending)
            }
        }
    }

    @Test fun sourceSeekAndManualOverridesInvalidateAnAlreadyComputedResult() {
        for (reason in listOf(ShadowStop.SOURCE_CHANGED, ShadowStop.USER_SEEK, ShadowStop.MANUAL, ShadowStop.BACKGROUND)) {
            val pump = Pump()
            val got = mutableListOf<Int>()
            ShadowPlayback<Int>({ _, _ -> 400 }, { _, r -> got += r }, ShadowPolicy.pausedOneShot(),
                { 0L }, {}, pump).use { engine ->
                engine.update(paused())
                pump.completeWorker()
                when (reason) {
                    ShadowStop.SOURCE_CHANGED -> engine.update(paused().copy(key = key.copy(generation = 2L)))
                    ShadowStop.MANUAL -> engine.update(paused().copy(manualOverride = true))
                    ShadowStop.BACKGROUND -> engine.update(paused().copy(foreground = false))
                    else -> { engine.invalidate(reason); engine.update(paused()) }
                }
                assertTrue(got.isEmpty())
                assertEquals(reason, engine.stats().lastStop)
            }
        }
    }

    @Test fun ordinaryControllerNeverTreatsPausedMarkerAsHealthyPlayback() {
        val pump = Pump()
        ShadowPlayback<Int>({ _, _ -> 400 }, { _, _ -> fail("paused result on playing-only controller") },
            ShadowPolicy.oneTapWide(), { 0L }, {}, pump).use { engine ->
            engine.update(paused().copy(ready = true, bufferMs = 25_000L))
            assertEquals(0, pump.dispatches)
        }
    }
}
