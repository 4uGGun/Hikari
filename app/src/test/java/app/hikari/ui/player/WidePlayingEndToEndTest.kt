package app.hikari.ui.player

import hikari.syncnet.AutoEvidence
import hikari.syncnet.V4Default
import hikari.syncnet.bg.PlaybackPulse
import hikari.syncnet.bg.ShadowKey
import hikari.syncnet.bg.ShadowPlayback
import hikari.syncnet.bg.ShadowPolicy
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference
import kotlin.math.abs
import kotlin.math.floor
import kotlin.math.roundToInt
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

/**
 * No episode, offset hint, Android runtime or network. A synthetic decoder renders independently
 * sampled presentations from a cut timeline. Everything after that boundary, including the
 * metric weights, independent wide acquisition and verification, is the playing implementation.
 * The owner clock is deliberately advanced with the decoder in flight; this is a host test,
 * not a measurement of MediaCodec, the active Media3 player or sound from an Android device.
 */
class WidePlayingEndToEndTest {
    private val sourceKey = ShadowKey("offline-picture|offline-dub", 7)
    private val evidenceKey = AutoEvidence.Key("picture", "dub", "generated", "p0", 7)
    private val model by lazy {
        val file = listOf(File("src/main/assets", V4Default.ASSET), File("app/src/main/assets", V4Default.ASSET))
            .single { it.isFile }
        V4Default.load(file.inputStream())
    }

    private fun tile(seed: Int, x: Int, y: Int): Double {
        var h = seed * 1664525 + x * 4256249 + y * 1442695
        h = (h xor (h ushr 16)) * -2048144789
        h = (h xor (h ushr 13)) * -1028477387
        return ((h xor (h ushr 16)) ushr 24).toDouble()
    }
    private fun noise(seed: Int, x: Double, y: Double): Double {
        val i = floor(x).toInt(); val j = floor(y).toInt()
        val u = x - i; val v = y - j
        val top = tile(seed,i,j)*(1-u) + tile(seed,i+1,j)*u
        val bot = tile(seed,i,j+1)*(1-u) + tile(seed,i+1,j+1)*u
        return top*(1-v) + bot*v
    }
    private fun picture(contentMs: Long, side: Int, donor: Boolean): ByteArray {
        val shot = Math.floorDiv(contentMs, 2749L).toInt()
        val t = Math.floorMod(contentMs, 2749L) / 1000.0
        val seed = shot*1009+197
        val vx = if (shot and 1 == 0) 1.65 else -1.35
        val vy = if (shot and 2 == 0) .83 else -.92
        return ByteArray(side*side) { n ->
            val x=(n%side+.5)*32/side; val y=(n/side+.5)*32/side
            val value = .78*noise(seed,x/5.7+t*vx,y/6.1+t*vy) +
                    .22*noise(seed+191,x/3.5-t*.85,y/4.2+t*1.1)
            (if(donor) value*.93+8 else value).roundToInt().coerceIn(0,255).toByte()
        }
    }

    private data class Read(val donor:Boolean, val start:Long, val span:Long, val step:Long)
    private enum class DonorFault { NONE, LOST_EDGE_SLOTS, SHARED_HOLE }

    private enum class Flash { NONE, SHARED, FOREIGN_DONOR, TRANSIENT_FINE_PIXELS }

    private fun playbackCase(
        truthMs: Int,
        fault: DonorFault = DonorFault.NONE,
        flash: Flash = Flash.NONE,
        supplyDenseFrames: Boolean = true,
        failSecondFine: Boolean = false,
        unreadableToNetworkInSecond: Boolean = false,
        secondTruthMs: Int = truthMs,
        invalidateBeforeDelivery: Boolean = false,
        legacyPixelVerifier: Boolean = false,
    ) {
        val plan = requireNotNull(WidePlayingPlan.build(305_617, 1_320_000, 1_335_000))
        // Plant one actual 25 fps (40 ms) frame well within the motion of the second scene.
        // Its PTS is on the fine-picture grid but off the sparse grid; no lag hint is sent.
        val flashRequest = plan.scenes.last().picture.startMs + 8_500L
        val flashAt = flashRequest + Math.floorMod(7L - flashRequest, 40L)
        val seenFlashPts = mutableListOf<Read>()
        val flashPixels = mutableListOf<Read>()
        val now = AtomicLong(1000)
        val entered = CountDownLatch(1)
        val ownerMoved = CountDownLatch(1)
        val end = CountDownLatch(1)
        val error = AtomicReference<Throwable?>()
        val result = mutableListOf<PlayingFinding>()
        val trace = mutableListOf<Read>()
        // Compare by actual source PTS. A seek may miss an edge frame, but an independent
        // read can observe the very same presentation. A hole in the source cannot be filled.
        val omitted = mutableSetOf<Long>()
        val observed = mutableSetOf<Long>()
        val owner = Thread.currentThread()
        val pool = Executors.newSingleThreadExecutor()
        val pulse = PlaybackPulse(sourceKey, true, true, true, 28_000)
        val policy = ShadowPolicy.wide().copy(warmupMs=0,maxStartsPerKey=1)
        val runner = ShadowPlayback<PlayingFinding>(
            work={_,g->
                try {
                    runBlocking {
                        val analyze = if (legacyPixelVerifier) ::runLegacyWidePlaying else ::runWidePlaying
                        analyze(evidenceKey, g, plan, model) sample@ { donor, start, p ->
                            check(Thread.currentThread() !== owner)
                            if(trace.isEmpty()) {
                                entered.countDown()
                                check(ownerMoved.await(8,TimeUnit.SECONDS))
                            }
                            // The decoder knows only the synthetic content of each source, not the
                            // worker's answer. The two far-apart donor corridors don't overlap.
                            val isSecond = donor && start in plan.scenes.last().donorCoarse.let { it.startMs until it.endExclusiveMs }
                            val actualLocalTruth = if (isSecond) secondTruthMs else truthMs
                            val read = Read(donor,start,p.windowMs,p.stepMs)
                            trace += read
                            if (isSecond && p.stepMs == 100L && failSecondFine) return@sample emptyList()
                            if (!supplyDenseFrames && p.stepMs == 40L) return@sample emptyList()
                            val sparseDonor = donor && p.stepMs == 400L && fault != DonorFault.NONE
                            val readsInScene = if (sparseDonor) {
                                val corridor = plan.scenes.single { start in it.donorCoarse.startMs until it.donorCoarse.endExclusiveMs }.donorCoarse
                                trace.filter { it.donor && it.step == 400L && it.start in corridor.startMs until corridor.endExclusiveMs }
                            } else emptyList()
                            val side=if(p.stepMs==40L) 64 else 32
                            val phase=if(donor && flash == Flash.NONE) 19L else 7L
                            buildList {
                                var request=start
                                while(request<start+p.windowMs) {
                                    // The returned PTS is that of an observed 25 fps source frame.
                                    var pts = request + Math.floorMod(phase-request,40L)
                                    val contentStart = pts - (if (donor) actualLocalTruth else 0)
                                    if (flash != Flash.NONE && donor && p.stepMs == 100L && contentStart == flashAt) {
                                        // Model the fine sampler selecting the next decoded frame, not
                                        // assigning the next picture to the disputed timestamp.
                                        pts += 40L
                                    }
                                    if(pts>=start+p.windowMs) break
                                    g.check()
                                    if (sparseDonor) {
                                        val firstEnd = readsInScene.first().let { it.start + it.span }
                                        val skip = when (fault) {
                                            DonorFault.LOST_EDGE_SLOTS ->
                                                (readsInScene.size == 1 && request + p.stepMs >= firstEnd) ||
                                                    (readsInScene.size == 2 && request == start)
                                            // Missing across all reads, not just trimmed by one reader.
                                            DonorFault.SHARED_HOLE -> pts in firstEnd - 2_400L until firstEnd + 2_400L
                                            DonorFault.NONE -> false
                                        }
                                        if (skip) {
                                            omitted += pts
                                            request += p.stepMs
                                            continue
                                        }
                                        observed += pts
                                    }
                                    val content=pts-(if(donor) actualLocalTruth else 0)
                                    var imageAt = content
                                    if (flash != Flash.NONE && content == flashAt) {
                                        seenFlashPts += read
                                        when (flash) {
                                            Flash.SHARED -> imageAt += 90_000L
                                            Flash.FOREIGN_DONOR -> imageAt += if (donor) 190_000L else 90_000L
                                            Flash.TRANSIENT_FINE_PIXELS ->
                                                if (!donor && p.stepMs == 100L) imageAt += 90_000L
                                            Flash.NONE -> Unit
                                        }
                                        if (imageAt != content) flashPixels += read
                                    }
                                    // Valid PTS and complete temporal coverage, but a decoder that
                                    // supplied only black frames gives the model no second result.
                                    val plane = if (unreadableToNetworkInSecond && isSecond && p.stepMs == 100L)
                                        ByteArray(side*side) else picture(imageAt,side,donor)
                                    add(VideoFrame(pts,plane,side,side,requestedTimeMs=request))
                                    request+=p.stepMs
                                }
                            }
                        }
                    }
                } catch(t:Throwable) { error.set(t); throw t } finally { end.countDown() }
            },
            onResult={key,r-> assertSame(owner,Thread.currentThread()); assertEquals(sourceKey,key); result+=r },
            policy=policy,clock={now.get()},sleep={},executor=pool,
        )
        try {
            runner.update(pulse)
            assertTrue("shadow worker failed to request a frame",entered.await(12,TimeUnit.SECONDS))
            // Deliver multiple normal playing heartbeats while the independent reader is in flight.
            repeat(3){now.addAndGet(250);runner.update(pulse)}
            assertTrue(result.isEmpty()); ownerMoved.countDown()
            assertTrue("bounded worker never returned",end.await(45,TimeUnit.SECONDS))
            pool.submit {}.get(4,TimeUnit.SECONDS)
            error.get()?.let { throw AssertionError("independent frame reader",it) }
            assertTrue("a worker must not publish before a new active-owner heartbeat",result.isEmpty())
            if (invalidateBeforeDelivery) {
                // Both searches have already completed; the user seeks before the owner can apply.
                runner.invalidate(hikari.syncnet.bg.ShadowStop.USER_SEEK)
                now.addAndGet(250);runner.update(pulse)
                assertEquals(0,runner.stats().published)
                assertTrue("finished result from the old timeline must not be delivered",result.isEmpty())
                return
            }
            now.addAndGet(250);runner.update(pulse)
            val r=result.single()
            if (failSecondFine || unreadableToNetworkInSecond) {
                assertTrue("second independently requested fine read must have failed: $trace",
                    trace.count { it.donor && it.step == 100L } >= 2)
                assertNull(r.toString(),r.visualOffsetMs)
                assertTrue(r.validOffsets.isEmpty())
                assertEquals(OneTapOffsetDecision.Outcome.NoMatch,OneTapOffsetDecision.choose(r.validOffsets))
                return
            }
            if (abs(secondTruthMs-truthMs)>1500) {
                assertNull(r.toString(),r.visualOffsetMs)
                assertTrue(r.validOffsets.isEmpty())
                return
            }
            if (flash != Flash.NONE) {
                val detail = "finding=$r trace=$trace seenFlashPts=$seenFlashPts flashPixels=$flashPixels"
                assertEquals(detail, 1, flashPixels.count { !it.donor && it.step == 100L })
                assertTrue("fixture included the disputed frame in coarse input: $detail",
                    seenFlashPts.none { it.step == 400L })
                assertTrue("the first donor fine pass saw the disputed PTS: $detail",
                    seenFlashPts.none { it.donor && it.step == 100L })
                // This was an actual captured outlier, not a fictional observation at a requested
                // PTS. The debug path must not ask a pixel witness to veto two learned estimates.
                if (!legacyPixelVerifier) {
                    assertTrue("raw-pixel verification still ran: $detail", trace.none { it.step == 40L })
                } else {
                    if (supplyDenseFrames) {
                        assertTrue("no genuine 40 ms observation at the disputed PTS on both clocks: $detail",
                            seenFlashPts.any { !it.donor && it.step == 40L } &&
                                seenFlashPts.any { it.donor && it.step == 40L })
                    }
                    if (!supplyDenseFrames || flash != Flash.SHARED) {
                        assertFalse(detail, r.v4Verified)
                        assertNull(detail, r.visualOffsetMs)
                        assertTrue(detail, r.validOffsets.isEmpty())
                        assertEquals(OneTapOffsetDecision.Outcome.NoMatch, OneTapOffsetDecision.choose(r.validOffsets))
                        return
                    }
                }
            }
            if (fault == DonorFault.SHARED_HOLE) {
                assertTrue("fixture did not remove a genuine interval", omitted.isNotEmpty())
                assertTrue("the genuine hole was not observed on any reader", omitted.intersect(observed).isEmpty())
                assertFalse(r.v4Verified)
                assertNull(r.visualOffsetMs)
                assertTrue(r.validOffsets.isEmpty())
                assertEquals(OneTapOffsetDecision.Outcome.NoMatch, OneTapOffsetDecision.choose(r.validOffsets))
                assertFalse("a failed coarse read must not start refinement", trace.any { it.step != 400L })
                return
            }
            if (fault == DonorFault.LOST_EDGE_SLOTS) {
                assertEquals("two lost edge presentations per scene", 2 * plan.scenes.size, omitted.size)
                assertTrue("overlap must actually re-observe omitted PTS", observed.containsAll(omitted))
            }
            assertTrue("unverified offset: truth=$truthMs reading=$r trace=$trace",r.v4Verified)
            val found=requireNotNull(r.visualOffsetMs)
            val expected=(truthMs.toLong()+secondTruthMs)/2
            assertTrue("donor minus picture: truth=$truthMs/$secondTruthMs output=$found",abs(found-expected)<=100)
            assertEquals(OneTapOffsetDecision.Outcome.Apply(found), OneTapOffsetDecision.choose(r.validOffsets))
            val coarse=trace.filter{it.step==400L}
            assertEquals(plan.scenes.map{it.picture.startMs}.sorted(),coarse.filter{!it.donor}.map{it.start}.sorted())
            assertTrue("different target evidence is required", plan.scenes[0].picture.endExclusiveMs < plan.scenes[1].picture.startMs)
            assertEquals(plan.scenes.map{it.picture.startMs}.sorted(),trace.filter{!it.donor&&it.step==100L}.map{it.start}.sorted())
            for (scene in plan.scenes) {
                val window=scene.donorCoarse
                val parts=coarse.filter{it.donor && it.start>=window.startMs && it.start<window.endExclusiveMs}.sortedBy{it.start}
                assertTrue("missing broad donor capture: $trace",parts.isNotEmpty())
                assertEquals(window.startMs,parts.first().start)
                assertEquals(window.endExclusiveMs,parts.last().let{it.start+it.span})
                assertTrue("sparse reads need seam overlap: $parts", parts.zipWithNext().all { (a,b) -> a.start + a.span - b.start in 800L..1_200L })
                assertTrue(window.lengthMs>=115_000)
            }
            assertTrue("dense donor not reacquired: $trace",trace.any{it.donor&&it.step==100L})
            val st=runner.stats()
            assertEquals(1,st.published);assertEquals(0,st.discarded)
            println("Hikari Wide synthetic-playing truth=$truthMs actual=$found fullV4="+r.v4Verified+
                    " reads="+trace.size+" ownerPulseElapsed="+(now.get()-1000))
        } finally {
            ownerMoved.countDown();runner.close();pool.shutdownNow()
        }
    }

    @Test fun independentMatcherDoesNotCountRenamedCopiesOfOneWindowTwice() {
        val firstStart=200_000L
        fun probe(label:String,start:Long):AutoEvidence.Probe {
            val center=4_000L
            val v=AutoEvidence.Span(start,start+18_000L)
            val d=AutoEvidence.Span(start+center-1_200L,start+18_000L+center+1_200L)
            fun samples(span:AutoEvidence.Span,donor:Boolean)=
                (span.startMs until span.endExclusiveMs step 100L).map { pts ->
                    hikari.syncnet.LumaWitness.Frame(pts,32,32,picture(pts-(if(donor)center else 0L),32,donor))
                }
            return AutoEvidence.Probe(AutoEvidence.Region(evidenceKey,label,AutoEvidence.Provenance.UNKNOWN,v,d),
                samples(v,false),samples(d,true))
        }
        val a=probe("a",firstStart); val b=probe("b",firstStart+90_000L)
        fun checkPair(x:AutoEvidence.Probe,y:AutoEvidence.Probe)=
            hikari.syncnet.V4WideVerifier.observeLearned(model.newEncoder(),evidenceKey,listOf(x,y),4_000)
        val good=checkPair(a,b)
        assertTrue(good.toString(),good.visualOffsetMs?.let{abs(it-4_000)<=40}==true)
        assertEquals(listOf("a","b"),good.probeOffsetsMs.map{it.first})
        assertTrue(good.probeOffsetsMs.all{(_,ms)->ms?.let{abs(it-4_000)<=40}==true})
        // Two different IDs alone cannot turn the same source interval into independent evidence.
        val twice=checkPair(a,a.copy(region=a.region.copy(id="other")))
        assertNull(twice.toString(),twice.visualOffsetMs)
        assertNull(checkPair(a,b.copy(region=b.region.copy(key=evidenceKey.copy(generation=evidenceKey.generation+1)))).visualOffsetMs)
    }

    private enum class StartupFailure { ONCE, PERSISTENT, UNFLAGGED, SEEK_WHILE_PENDING, SECOND_SCENE }

    /** Exercise actual Debug worker and actual owner controller. Fake only the decoder and the
     * heartbeat clock; never wait for a real socket timeout or inject a generic cancellation. */
    private fun pictureStartupFailureCase(failure:StartupFailure) {
        val plan=requireNotNull(WidePlayingPlan.build(305_617,1_320_000,1_335_000))
        val now=AtomicLong(1000)
        val pool=Executors.newSingleThreadExecutor()
        val pulse=PlaybackPulse(sourceKey,true,true,true,28_000)
        val first=plan.scenes.first().picture
        val second=plan.scenes.last().picture
        val reads=mutableListOf<Read>()
        val delivered=mutableListOf<PlayingFinding>()
        var attempts=0
        val runner=ShadowPlayback<PlayingFinding>(
            work={s,g->
                assertEquals(sourceKey,s)
                attempts++
                runBlocking {
                    runWidePlaying(evidenceKey,g,plan,model){ donor,start,cfg ->
                        reads+=Read(donor,start,cfg.windowMs,cfg.stepMs)
                        val firstPicture=!donor && start==first.startMs && cfg.shadowMode==ShadowFrameMode.SPARSE
                        val secondPicture=!donor && start==second.startMs && cfg.shadowMode==ShadowFrameMode.SPARSE
                        val failRead=when(failure){
                            StartupFailure.SECOND_SCENE -> secondPicture
                            StartupFailure.PERSISTENT -> firstPicture
                            else -> firstPicture && attempts==1
                        }
                        if(failRead)throw SyncProbeFailure(SyncProbeIssue.TIMEOUT,
                            earlyEmptyTransportTimeout=failure!=StartupFailure.UNFLAGGED)
                        val phase=if(donor)19L else 7L
                        buildList {
                            for(request in start until start+cfg.windowMs step cfg.stepMs) {
                                val pts=request+Math.floorMod(phase-request,40L)
                                if(pts>=start+cfg.windowMs)break
                                g.check()
                                val content=pts-(if(donor)4_010L else 0L)
                                add(VideoFrame(pts,picture(content,32,donor),32,32,requestedTimeMs=request))
                            }
                        }
                    }
                }
            },
            onResult={s,result->assertEquals(sourceKey,s);delivered+=result},
            policy=ShadowPolicy.oneTapWide().copy(warmupMs=0),
            clock={now.get()},sleep={},executor=pool,
        )
        try {
            fun tick(){now.addAndGet(250);runner.update(pulse)}
            // Joining a queued no-op makes the worker exit observable before advancing fake time.
            fun drain(){pool.submit{}.get(15,TimeUnit.SECONDS)}
            runner.update(pulse)
            drain()
            assertTrue("worker must never publish before an owner heartbeat",delivered.isEmpty())
            tick()
            val firstRead=Read(false,first.startMs,first.lengthMs,400)
            if(failure==StartupFailure.UNFLAGGED || failure==StartupFailure.SECOND_SCENE) {
                val r=delivered.single()
                assertNull(r.toString(),r.visualOffsetMs)
                assertTrue(r.validOffsets.isEmpty())
                assertEquals(if(failure==StartupFailure.SECOND_SCENE)6 else 1,reads.size)
                repeat(12){tick()}
                assertFalse(runner.stats().retryPending)
                assertEquals(1,runner.stats().starts)
                return
            }
            assertTrue("first failed start is never a completed finding",delivered.isEmpty())
            assertEquals(listOf(firstRead),reads)
            assertEquals(hikari.syncnet.bg.ShadowStop.READER_VIDEO_STARTUP_TIMEOUT,runner.stats().lastStop)
            assertTrue("typed startup failure earns one retry while playback is healthy",runner.stats().retryPending)
            if(failure==StartupFailure.SEEK_WHILE_PENDING) {
                runner.invalidate(hikari.syncnet.bg.ShadowStop.USER_SEEK)
                repeat(12){tick()}
                assertEquals(1,runner.stats().starts)
                assertFalse(runner.stats().retryPending)
                assertTrue(delivered.isEmpty())
                return
            }
            repeat(7){tick()}
            assertEquals("cooldown must elapse before retrying",1,runner.stats().starts)
            tick()
            assertEquals(2,runner.stats().starts)
            drain()
            assertTrue(delivered.isEmpty())
            tick()
            if(failure==StartupFailure.PERSISTENT){
                assertEquals(listOf(firstRead,firstRead),reads)
                assertTrue(delivered.isEmpty())
                assertEquals(hikari.syncnet.bg.ShadowStop.READER_VIDEO_STARTUP_TIMEOUT,runner.stats().lastStop)
            } else {
                val r=delivered.single()
                assertEquals(r.toString(),WideFindingStatus.UNIQUE,r.wideStatus)
                assertTrue(r.toString(),r.visualOffsetMs?.let{abs(it-4_010)<=40}==true)
                assertEquals(OneTapOffsetDecision.Outcome.Apply(r.visualOffsetMs!!),OneTapOffsetDecision.choose(r.validOffsets))
                assertEquals(firstRead,reads[1])
                assertEquals(listOf(first.startMs,second.startMs),reads.filter{!it.donor&&it.step==100L}.map{it.start})
            }
            repeat(12){tick()}
            assertFalse(runner.stats().retryPending)
            assertEquals("no third reader, even after recovery",2,runner.stats().starts)
        } finally {runner.close();pool.shutdownNow()}
    }

    @Test fun earlyEmptyPictureTimeoutAutomaticallyRetriesAndFinds4010() = pictureStartupFailureCase(StartupFailure.ONCE)
    @Test fun recurrentEarlyEmptyPictureTimeoutStopsAfterTwoAttempts() = pictureStartupFailureCase(StartupFailure.PERSISTENT)
    @Test fun unflaggedPictureTimeoutDoesNotRetry() = pictureStartupFailureCase(StartupFailure.UNFLAGGED)
    @Test fun earlyEmptySecondPictureTimeoutDoesNotRetry() = pictureStartupFailureCase(StartupFailure.SECOND_SCENE)
    @Test fun seekDuringPictureTimeoutCooldownCancelsRetry() = pictureStartupFailureCase(StartupFailure.SEEK_WHILE_PENDING)

    @Test fun ordinaryPositiveDuringPlaying() = playbackCase(4010)
    @Test fun zeroDuringPlayingIsARealResult() = playbackCase(0)
    @Test fun secondSceneCanDifferByFourteenHundredMs() = playbackCase(4_000, secondTruthMs = 5_400)
    @Test fun incompatibleSecondSceneDoesNotApplyFirstOrMean() = playbackCase(4_000, secondTruthMs = 6_000)
    @Test fun missingSecondFineReadNeverUsesFirstGuess() = playbackCase(4010, failSecondFine = true)
    @Test fun fullButFlatSecondNeuralInputCannotApplyFirstGuess() = playbackCase(4010, unreadableToNetworkInSecond = true)
    @Test fun seekAfterNeuralAnalysisBlocksStaleApply() = playbackCase(4010, invalidateBeforeDelivery = true)
    @Test fun plusFortySecondsDuringPlaying() = playbackCase(40_000)
    @Test fun minusFortySecondsDuringPlaying() = playbackCase(-40_000)
    @Test fun minusThirtySevenSecondsDuringPlaying() = playbackCase(-37_000)
    @Test fun lostDonorEdgesReacquiredAtMinusThirtySevenSecondsDuringPlaying() =
        playbackCase(-37_000, DonorFault.LOST_EDGE_SLOTS)
    @Test fun realDonorHoleNeverAppliesMinusThirtySevenOrNarrowGuessDuringPlaying() =
        playbackCase(-37_000, DonorFault.SHARED_HOLE)
    @Test fun briefSharedFrameNeedsNoPixelWitnessWhenDenseUnavailable() =
        playbackCase(-37_000, flash = Flash.SHARED, supplyDenseFrames = false)
    @Test fun briefSharedFrameNeedsNoPixelWitnessEvenWhenDenseAvailable() =
        playbackCase(-37_000, flash = Flash.SHARED)
    @Test fun oneDifferentPictureDoesNotVetoTwoNeuralEstimates() =
        playbackCase(-37_000, flash = Flash.FOREIGN_DONOR)
    @Test fun oneTransientFineSampleDoesNotTriggerDenseProof() =
        playbackCase(-37_000, flash = Flash.TRANSIENT_FINE_PIXELS)
    // Retain the previous dense verifier's own regression cases. It is not the Debug button.
    @Test fun legacySharedBriefFrameCannotApplyFromFineAlone() =
        playbackCase(-37_000, flash = Flash.SHARED, supplyDenseFrames = false, legacyPixelVerifier = true)
    @Test fun legacySharedBriefFrameReacquiredAtItsRealPtsOnBothClocks() =
        playbackCase(-37_000, flash = Flash.SHARED, legacyPixelVerifier = true)
    @Test fun legacyOpposingFrameStillRefusesAfterDenseReacquisition() =
        playbackCase(-37_000, flash = Flash.FOREIGN_DONOR, legacyPixelVerifier = true)
    @Test fun legacyChangedFinePixelsCannotBecomeDenseProof() =
        playbackCase(-37_000, flash = Flash.TRANSIENT_FINE_PIXELS, legacyPixelVerifier = true)
    @Test fun plusSixtySecondsDuringPlaying() = playbackCase(60_000)
    @Test fun minusSixtySecondsDuringPlaying() = playbackCase(-60_000)
}
