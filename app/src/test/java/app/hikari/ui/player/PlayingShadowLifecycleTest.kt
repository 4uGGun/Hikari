package app.hikari.ui.player

import hikari.syncnet.bg.*
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executor
import java.util.concurrent.Semaphore
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference
import org.junit.Assert.*
import org.junit.Test

class PlayingShadowLifecycleTest {
    private val key=ShadowKey("picture+donor+actual-track",7)
    private fun healthy(k:ShadowKey=key)=PlaybackPulse(k,true,true,true,15_000)
    private class Pump:Executor {
        private var pending:Runnable?=null
        var dispatches=0
        override fun execute(r:Runnable){check(pending==null);dispatches++;pending=r}
        fun start():Thread{
            val r=checkNotNull(pending);pending=null
            return Thread(r,"wide-sync-test-worker").apply{isDaemon=true;start()}
        }
    }

    @Test fun lowBufferDuringDiscoveryCannotSpendFineSeeksOrRestartTheMeter() {
        val pump=Pump();val clock=AtomicLong(0);val got=mutableListOf<Int>()
        val coarseFinished=CountDownLatch(1);val proceed=CountDownLatch(1)
        val guard=AtomicReference<ShadowGuard>()
        val c=ShadowPlayback<Int>({_,g->
            guard.set(g);repeat(10){g.seek()}
            coarseFinished.countDown()
            check(proceed.await(3,TimeUnit.SECONDS))
            g.seek();40000
        },{_,r->got+=r},ShadowPolicy.wide(),clock::get,{},pump)
        c.use {
            c.update(healthy());clock.set(1500)
            // Heartbeats reflect real watching even while discovery is still in progress.
            // Start the full warmup after seeing a gap that would invalidate an old heartbeat.
            c.update(healthy());clock.set(2250);c.update(healthy());clock.set(3000);c.update(healthy())
            val thread=pump.start()
            try {
                assertTrue(coarseFinished.await(2,TimeUnit.SECONDS))
                clock.addAndGet(100);c.update(healthy().copy(bufferMs=5999))
                assertTrue(guard.get().isCancelled())
            } finally {proceed.countDown();thread.join(3000)}
            assertFalse(thread.isAlive)
            clock.addAndGet(50);c.update(healthy())
            assertEquals(ShadowStop.LOW_BUFFER,c.stats().lastStop)
            assertEquals(10,c.stats().lastUsage!!.seeks)
            repeat(60){clock.addAndGet(250);c.update(healthy())}
            assertEquals(1,pump.dispatches);assertTrue(got.isEmpty())
        }
    }

    @Test fun seekManualOrSourceChangeRejectsEvenAnAlreadyCalculatedWideOffset() {
        for(reason in listOf(ShadowStop.USER_SEEK,ShadowStop.MANUAL,ShadowStop.SOURCE_CHANGED)){
            val clock=AtomicLong(0);val pump=Pump();val got=mutableListOf<Int>()
            ShadowPlayback<Int>({_,g->repeat(14){g.seek()};-40_000},{_,r->got+=r},
                ShadowPolicy.wide(),clock::get,{},pump).use {c->
                repeat(7){c.update(healthy());clock.addAndGet(250)}
                val t=pump.start();t.join(2000);assertFalse(t.isAlive)
                when(reason) {
                    ShadowStop.USER_SEEK -> {c.invalidate(reason);c.update(healthy())}
                    ShadowStop.MANUAL -> c.update(healthy().copy(manualOverride=true))
                    else -> c.update(healthy(ShadowKey("new-edition",8)))
                }
                assertEquals(reason,c.stats().lastStop)
                assertEquals(0,c.stats().published);assertTrue(got.isEmpty())
            }
        }
    }

    @Test fun resourceBoundsAllowOnlyOneDenseRetryAndNeverIncreaseBandwidth() {
        val w=ShadowPolicy.wide();val legacy=ShadowPolicy()
        assertEquals(18,w.maxSeeks);assertEquals(10,legacy.maxSeeks)
        assertEquals(1,w.maxStartsPerKey);assertEquals(legacy.readBytesPerSec,w.readBytesPerSec)
        assertEquals(legacy.stopBufferMs,w.stopBufferMs)
        val clock=AtomicLong(0);val pump=Pump()
        ShadowPlayback<Int>({_,g->repeat(19){g.seek()};0},{_,_->fail("over-budget result delivered")},
            w,clock::get,{},pump).use {c->
            repeat(7){c.update(healthy());clock.addAndGet(250)}
            val t=pump.start();t.join(2000);assertFalse(t.isAlive);c.update(healthy())
            assertEquals(ShadowStop.SEEK_BUDGET,c.stats().lastStop);assertEquals(18,c.stats().lastUsage!!.seeks)
        }
    }

    @Test fun oneTapRetriesOnceAfterReaderExitsAndBufferIsHealthyAgain() {
        val pump=Pump();val clock=AtomicLong(0);val got=mutableListOf<Pair<ShadowKey,Int>>()
        val entered=CountDownLatch(1);val release=CountDownLatch(1)
        val runs=AtomicLong(0)
        val policy=ShadowPolicy.oneTapWide()
        ShadowPlayback<Int>({k,g->
            check(k==key)
            g.seek()
            if(runs.incrementAndGet()==1L){
                entered.countDown()
                check(release.await(3,TimeUnit.SECONDS))
                g.seek() // cancelled before doing more work
            }
            4_010
        },{k,r->got+=k to r},policy,clock::get,{},pump).use {c->
            fun tick(p:PlaybackPulse=healthy()) { clock.addAndGet(250);c.update(p) }
            val buffering=healthy().copy(ready=false,bufferMs=1_000)
            c.update(healthy());repeat(6){tick()}
            val first=pump.start()
            try {
                assertTrue(entered.await(2,TimeUnit.SECONDS))
                tick(buffering)
                // Even if conditions recover, a reader still unwinding owns the only slot.
                repeat(12){tick()}
                assertTrue(c.stats().active)
                assertFalse(c.stats().retryPending)
                assertEquals(1,pump.dispatches)
            } finally {release.countDown();first.join(3000)}
            assertFalse(first.isAlive)
            tick(buffering)
            assertFalse(c.stats().active)
            assertEquals(1,c.stats().attemptsForKey)
            assertEquals(ShadowStop.NOT_READY,c.stats().lastStop)
            assertEquals(1,c.stats().lastUsage!!.seeks)
            assertTrue(c.stats().retryPending)
            assertTrue(got.isEmpty())
            // The cooldown is not by itself permission to start with a depleted buffer.
            repeat(8){tick(healthy().copy(bufferMs=8_000))}
            assertEquals(1,pump.dispatches)
            tick()
            repeat(5){tick()}
            assertEquals(1,pump.dispatches) // still <1.5 s of healthy buffer
            tick()
            assertEquals(2,pump.dispatches)
            assertEquals(2,c.stats().attemptsForKey)
            assertFalse(c.stats().retryPending)
            val second=pump.start();second.join(3000);assertFalse(second.isAlive)
            assertTrue(got.isEmpty())
            tick()
            assertEquals(listOf(key to 4_010),got)
            repeat(12){tick()}
            assertEquals(2,pump.dispatches)
        }
    }

    /** Exact fake heartbeats and a worker rendezvous; no real media, sleeps or busy waits.
     * Soft backpressure must not throw away the already-read source data or open a second reader. */
    private fun bufferedReaderCase(hardStop:ShadowStop?=null) {
        val pump=Pump()
        val clock=AtomicLong(0)
        val got=mutableListOf<Pair<ShadowKey,Int>>()
        val firstRead=CountDownLatch(1)
        val issueNextRead=CountDownLatch(1)
        val sleeping=Semaphore(0)
        val wake=Semaphore(0)
        val guard=AtomicReference<ShadowGuard>()
        val policy=ShadowPolicy.oneTapWide().copy(warmupMs=0)
        ShadowPlayback<Int>({k,g->
            check(k==key)
            guard.set(g)
            g.seek()
            g.chargeRead(1_024)
            firstRead.countDown()
            check(issueNextRead.await(3,TimeUnit.SECONDS))
            g.chargeRead(1_024)
            4_010
        },{k,offset->got+=k to offset},policy,clock::get,{ _ ->
            sleeping.release()
            check(wake.tryAcquire(3,TimeUnit.SECONDS))
        },pump).use {c->
            fun tick(buffer:Long=15_000){clock.addAndGet(250);c.update(healthy().copy(bufferMs=buffer))}
            c.update(healthy())
            val thread=pump.start()
            try {
                assertTrue("fixture must complete its first real read",firstRead.await(2,TimeUnit.SECONDS))
                tick(8_999)
                issueNextRead.countDown()
                assertTrue("auxiliary read must wait below nine seconds of playback buffer",
                    sleeping.tryAcquire(2,TimeUnit.SECONDS))
                assertEquals(1_024L,guard.get().usage().sourceBytes)
                assertTrue(c.stats().transportPaused)
                assertFalse("a soft pause is not a cancellation",guard.get().isCancelled())
                tick(11_999)
                wake.release()
                assertTrue("an already paused reader waits until twelve seconds",
                    sleeping.tryAcquire(2,TimeUnit.SECONDS))
                assertEquals(1_024L,guard.get().usage().sourceBytes)
                assertEquals(1,pump.dispatches)
                assertTrue(c.stats().active)
                assertEquals(0,c.stats().discarded)
                assertTrue(got.isEmpty())
                when(hardStop){
                    ShadowStop.LOW_BUFFER -> tick(5_999)
                    ShadowStop.USER_SEEK -> {c.invalidate(hardStop);tick(12_000)}
                    null -> tick(12_000)
                    else -> error("unsupported fixture stop")
                }
                wake.release()
                thread.join(2500)
                assertFalse("reader must stop waiting after resume or cancellation",thread.isAlive)
                assertTrue("no background publication",got.isEmpty())
                tick(if(hardStop==ShadowStop.LOW_BUFFER) 5_999 else 12_000)
                assertEquals(1,pump.dispatches)
                val result=c.stats()
                assertEquals("already-open stream must not seek again",1,result.lastUsage!!.seeks)
                if(hardStop==null){
                    assertEquals(listOf(key to 4_010),got)
                    assertEquals(2_048L,result.lastUsage!!.sourceBytes)
                    assertEquals(1,result.published)
                    assertEquals(0,result.discarded)
                    assertFalse(result.transportPaused)
                    assertFalse(result.retryPending)
                } else {
                    assertTrue(got.isEmpty())
                    assertEquals(hardStop,result.lastStop)
                    assertEquals(1_024L,result.lastUsage!!.sourceBytes)
                    assertEquals(1,result.discarded)
                    assertEquals(hardStop==ShadowStop.LOW_BUFFER,result.retryPending)
                }
            } finally {
                if(thread.isAlive)c.invalidate()
                issueNextRead.countDown()
                wake.release()
                thread.join(3_000)
            }
        }
    }

    @Test fun oneTapSoftBackpressureResumesSameReaderWithNoSecondSeek() = bufferedReaderCase()
    @Test fun oneTapHardLowBufferCancelsAnAlreadyPausedReader() = bufferedReaderCase(ShadowStop.LOW_BUFFER)
    @Test fun oneTapSeekInvalidatesAnAlreadyPausedReader() = bufferedReaderCase(ShadowStop.USER_SEEK)

    @Test fun oneTapTransientsDoNotEarnAThirdAttempt() {
        val allowed=setOf(ShadowStop.NOT_READY,ShadowStop.NOT_PLAYING,ShadowStop.LOW_BUFFER,
            ShadowStop.NO_CAPACITY,ShadowStop.STALE_PULSE,ShadowStop.READER_INTERRUPTED,
            ShadowStop.READER_VIDEO_STARTUP_TIMEOUT)
        assertFalse((null as ShadowStop?).canRetryOneTapWide())
        assertEquals(allowed,ShadowStop.entries.filter{it.canRetryOneTapWide()}.toSet())
        val clock=AtomicLong(0);val pump=Pump()
        ShadowPlayback<Int>({_,_->4_010},{_,_->fail("result from stopped reader")},
            ShadowPolicy.oneTapWide(),clock::get,{},pump).use {c->
            fun tick(p:PlaybackPulse=healthy()) { clock.addAndGet(250);c.update(p) }
            c.update(healthy());repeat(6){tick()}
            val first=pump.start();first.join(2000);assertFalse(first.isAlive)
            tick(healthy().copy(bufferMs=5_999))
            assertTrue(c.stats().retryPending)
            repeat(8){tick()} // cooldown = 2 s
            assertEquals(2,pump.dispatches)
            val second=pump.start();second.join(2000);assertFalse(second.isAlive)
            tick(healthy().copy(hasCapacity=false))
            assertEquals(ShadowStop.NO_CAPACITY,c.stats().lastStop)
            assertEquals(2,c.stats().attemptsForKey)
            assertFalse(c.stats().retryPending)
            repeat(20){tick()}
            assertEquals(2,pump.dispatches)
            assertEquals(0,c.stats().published)
        }
    }

    @Test fun oneTapCannotRetryAfterSeekOrManualOverrideEvenWhenItWasAlreadyWaiting() {
        for(hard in listOf(ShadowStop.USER_SEEK,ShadowStop.MANUAL,ShadowStop.BACKGROUND,ShadowStop.AD)){
            val clock=AtomicLong(0);val pump=Pump()
            ShadowPlayback<Int>({_,_->40_000},{_,_->fail("stale result")},
                ShadowPolicy.oneTapWide(),clock::get,{},pump).use {c->
                fun tick(p:PlaybackPulse=healthy()) { clock.addAndGet(250);c.update(p) }
                c.update(healthy());repeat(6){tick()}
                val worker=pump.start();worker.join(2000);assertFalse(worker.isAlive)
                tick(healthy().copy(bufferMs=5_999))
                assertTrue(c.stats().retryPending)
                when(hard){
                    ShadowStop.USER_SEEK -> {c.invalidate(hard);tick()}
                    ShadowStop.MANUAL -> tick(healthy().copy(manualOverride=true))
                    ShadowStop.BACKGROUND -> tick(healthy().copy(foreground=false))
                    else -> tick(healthy().copy(isAd=true))
                }
                assertEquals(hard,c.stats().lastStop)
                assertFalse(c.stats().retryPending)
                repeat(20){tick()}
                assertEquals(1,pump.dispatches)
            }
        }
    }

    @Test fun readerCancellationWithoutAnOwnerStopGetsOneRetry() {
        val pump=Pump();val clock=AtomicLong(0);val got=mutableListOf<Int>()
        val runs=AtomicLong(0)
        ShadowPlayback<Int>({_,g->
            g.seek()
            if(runs.incrementAndGet()==1L) throw java.util.concurrent.CancellationException("reader cancelled")
            -37_000
        },{_,r->got+=r},ShadowPolicy.oneTapWide(),clock::get,{},pump).use {c->
            fun tick(){clock.addAndGet(250);c.update(healthy())}
            c.update(healthy());repeat(6){tick()}
            pump.start().join(2_000);tick()
            assertTrue(got.isEmpty())
            assertEquals(ShadowStop.READER_INTERRUPTED,c.stats().lastStop)
            assertTrue(c.stats().retryPending)
            repeat(8){tick()}
            pump.start().join(2_000);tick()
            assertEquals(listOf(-37_000),got)
            assertEquals(2,c.stats().attemptsForKey)
            assertFalse(c.stats().retryPending)
        }
    }

    @Test fun oneTapNeverRetriesResourceExhaustionAndOnlyIncreasesReaderTime() {
        val w=ShadowPolicy.wide()
        val p=ShadowPolicy.oneTapWide()
        assertTrue(p.timeoutMs > w.timeoutMs)
        assertEquals(1_000,p.maxTransportTimeoutMs)
        assertNull(w.pauseReadBelowMs)
        assertEquals(9_000L,p.pauseReadBelowMs)
        assertEquals(w,p.copy(cooldownMs=w.cooldownMs,maxStartsPerKey=1,timeoutMs=w.timeoutMs,
            maxTransportTimeoutMs=w.maxTransportTimeoutMs,retryOnlyTransientStops=false,
            pauseReadBelowMs=w.pauseReadBelowMs))
        val failures=listOf<Pair<ShadowStop,(ShadowGuard)->Unit>>(
            ShadowStop.SEEK_BUDGET to {g->repeat(p.maxSeeks+1){g.seek()}},
            ShadowStop.IO_BUDGET to {g->g.chargeRead(p.maxReadChunk+1L)},
            ShadowStop.LUMA_BUDGET to {g->g.reserveLuma(p.maxLumaBytes.toInt()+1)},
            ShadowStop.DECODE_BUDGET to {g->g.decoded(p.maxDecodedPictures+1)},
        )
        for((reason,failWork) in failures){
            val clock=AtomicLong(0);val pump=Pump()
            ShadowPlayback<Int>({_,g->failWork(g);0},{_,_->fail("resource failure emitted an offset")},
                p,clock::get,{},pump).use {c->
                c.update(healthy())
                repeat(6){clock.addAndGet(250);c.update(healthy())}
                val worker=pump.start();worker.join(2000);assertFalse(worker.isAlive)
                c.update(healthy())
                assertEquals(reason,c.stats().lastStop)
                assertFalse(c.stats().retryPending)
                repeat(20){clock.addAndGet(250);c.update(healthy())}
                assertEquals(1,pump.dispatches)
                assertEquals(1,c.stats().attemptsForKey)
            }
        }
    }

    @Test fun ownerStallPastDeadlineIsNotMistakenForRetryableStalePulse() {
        val clock=AtomicLong(0);val pump=Pump()
        ShadowPlayback<Int>({_,_->4_010},{_,_->fail("expired result")},
            ShadowPolicy.oneTapWide().copy(timeoutMs=1_400),clock::get,{},pump).use {c->
            c.update(healthy())
            repeat(6){clock.addAndGet(250);c.update(healthy())}
            clock.addAndGet(1_500);c.update(healthy()) // missing pulse and exhausted time
            val worker=pump.start();worker.join(2000);assertFalse(worker.isAlive)
            c.update(healthy())
            assertEquals(ShadowStop.DEADLINE,c.stats().lastStop)
            assertFalse(c.stats().retryPending)
            repeat(20){clock.addAndGet(250);c.update(healthy())}
            assertEquals(1,pump.dispatches)
        }
    }

    @Test fun rawOutputMustCoverEveryPassAndKeepDecoderPts() {
        val start=110_013L;val width=18_000L;val plane=ByteArray(1024)
        val frames=(0L until width step 100).map{
            VideoFrame(start+it+13,plane,requestedTimeMs=start+it)
        }
        assertTrue(widePlayingCoverage(start,width,100,32,frames))
        assertFalse(widePlayingCoverage(start,width,100,32,frames.dropLast(4)))
        assertFalse(widePlayingCoverage(start,width,100,32,frames.mapIndexed{i,f->
            if(i==100)f.copy(timeMs=frames[i-1].timeMs) else f
        }))
        assertFalse(widePlayingCoverage(start,width,100,32,frames.mapIndexed{i,f->
            if(i==1)f.copy(requestedTimeMs=null) else f
        }))
        // A 10Hz list relabelled as 25Hz and stretched to 64x64 isn't denser source evidence.
        assertFalse(widePlayingCoverage(start,width,40,64,frames))
    }
}
