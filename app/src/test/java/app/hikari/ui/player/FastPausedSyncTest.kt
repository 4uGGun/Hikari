package app.hikari.ui.player

import hikari.syncnet.AutoEvidence
import hikari.syncnet.V4Default
import hikari.syncnet.bg.PlaybackPulse
import hikari.syncnet.bg.ShadowKey
import hikari.syncnet.bg.ShadowPlayback
import hikari.syncnet.bg.ShadowPolicy
import hikari.syncnet.bg.ShadowStop
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong
import kotlin.math.abs
import kotlin.math.floor
import kotlin.math.roundToInt
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

/**
 * Debug quick search: fake media/PTS transport, actual weights and screen-independent owner
 * controller. Does not benchmark network startup, decoder throughput or audio on a real phone.
 */
class FastPausedSyncTest {
    private val sourceKey=ShadowKey("picture|external dubbed track",12)
    private val evidenceKey=AutoEvidence.Key("picture","dub","generated","period",12)
    private val previousLag=1_270
    private val plan by lazy {
        requireNotNull(WidePlayingPlan.buildFast(305_617,1_320_000,1_335_000)).also {
            assertEquals(10_800L,it.picture.lengthMs)
            assertEquals(it.picture.startMs-60_000L,it.donorCoarse.startMs)
            assertEquals(it.picture.endExclusiveMs+60_000L,it.donorCoarse.endExclusiveMs)
            assertEquals(1,it.picturePieces.size)
            assertEquals(4,it.donorPieces.size)
        }
    }
    private val model by lazy {
        val file=listOf(File("src/main/assets",V4Default.ASSET),File("app/src/main/assets",V4Default.ASSET))
            .single{it.isFile}
        V4Default.load(file.inputStream())
    }

    private fun tile(seed:Int,x:Int,y:Int):Double {
        var h=seed*1664525+x*4256249+y*1442695
        h=(h xor (h ushr 16))*-2048144789
        h=(h xor (h ushr 13))*-1028477387
        return ((h xor (h ushr 16)) ushr 24).toDouble()
    }

    private fun noise(seed:Int,x:Double,y:Double):Double {
        val i=floor(x).toInt(); val j=floor(y).toInt()
        val u=x-i; val v=y-j
        val top=tile(seed,i,j)*(1-u)+tile(seed,i+1,j)*u
        val bot=tile(seed,i,j+1)*(1-u)+tile(seed,i+1,j+1)*u
        return top*(1-v)+bot*v
    }

    private fun pixels(content:Long,donor:Boolean):ByteArray {
        val shot=Math.floorDiv(content,2749L).toInt()
        val t=Math.floorMod(content,2749L)/1000.0
        val seed=shot*1009+197
        val vx=if(shot and 1==0)1.65 else -1.35
        val vy=if(shot and 2==0).83 else -.92
        return ByteArray(1024){n->
            val x=(n%32+.5); val y=(n/32+.5)
            val v=.78*noise(seed,x/5.7+t*vx,y/6.1+t*vy)+.22*noise(seed+191,x/3.5-t*.85,y/4.2+t*1.1)
            (if(donor)v*.93+8 else v).roundToInt().coerceIn(0,255).toByte()
        }
    }

    private enum class Fault { NONE, UNRELATED, DONOR_EOF, STALE_ROUTE, USER_RESUMED, TWO_REAL_COPIES, FALSE_SHORT_COPY }
    private data class Read(val donor:Boolean,val start:Long,val duration:Long,val step:Long,val sequential:Boolean)
    private data class Result(val finding:PlayingFinding?, val applied:List<Int>, val currentOffset:Int)

    private fun search(truth:Int,fault:Fault=Fault.NONE):Result {
        val runModel=model
        val reads=mutableListOf<Read>()
        val delivered=mutableListOf<PlayingFinding>()
        val applied=mutableListOf<Int>()
        var currentOffset=previousLag
        val now=AtomicLong(1000)
        // The user explicitly requested pause; the foreground player reports no buffered media
        // and isn't ready. Waiting for the old playing gate would never dispatch this job.
        val paused=PlaybackPulse(sourceKey,false,false,true,0,explicitPause=true)
        val donorEntered=CountDownLatch(1)
        val callerReleased=CountDownLatch(1)
        val pool=Executors.newSingleThreadExecutor()
        val cancel=fault==Fault.STALE_ROUTE || fault==Fault.USER_RESUMED
        val runner=ShadowPlayback<PlayingFinding>(
            work={s,g->
                assertEquals(sourceKey,s)
                runBlocking {
                    runFastWidePlaying(evidenceKey,g,plan,runModel) sample@ { donor,start,cfg ->
                        reads+=Read(donor,start,cfg.windowMs,cfg.stepMs,cfg.sequentialDonor)
                        if(donor && cancel){
                            donorEntered.countDown()
                            check(callerReleased.await(6,TimeUnit.SECONDS))
                            g.check()
                        }
                        if (donor && fault == Fault.DONOR_EOF)
                            return@sample (0 until 160).map { i ->
                                val requested = start + i * cfg.stepMs
                                VideoFrame(requested + 10, ByteArray(1024), 32, 32, requestedTimeMs = requested)
                            }
                        val phase=if(donor)19L else 7L
                        buildList {
                            for(request in start until start+cfg.windowMs step cfg.stepMs){
                                val pts=request+Math.floorMod(phase-request,40L)
                                if(pts>=start+cfg.windowMs)break
                                val original=pts-truth
                                val duplicate=pts+37_000L
                                val nearOpeningCopy=pts-4_850L
                                val content=when{
                                    !donor -> pts
                                    fault==Fault.UNRELATED -> pts+2_000_000L
                                    fault==Fault.FALSE_SHORT_COPY -> if(nearOpeningCopy in
                                        plan.picture.startMs until plan.picture.startMs+3_200L)nearOpeningCopy else pts+2_000_000L
                                    fault==Fault.TWO_REAL_COPIES &&
                                        duplicate in plan.picture.startMs-1_600L until plan.picture.endExclusiveMs+1_600L -> duplicate
                                    else -> original
                                }
                                g.check()
                                add(VideoFrame(pts,pixels(content,donor),32,32,requestedTimeMs=request))
                            }
                        }
                    }
                }
            },
            onResult={s,finding->
                assertEquals(sourceKey,s)
                delivered+=finding
                val choice=OneTapOffsetDecision.chooseSingleWide(finding)
                if(choice is OneTapOffsetDecision.Outcome.Apply){
                    // Current correction is deliberately nonzero: apply must NOT add to it.
                    currentOffset=choice.offsetMs
                    applied+=currentOffset
                }
            },
            policy=ShadowPolicy.pausedOneShot(),
            clock={now.get()},sleep={},executor=pool,
        )
        try {
            val t0=System.nanoTime()
            runner.update(paused)
            assertEquals("one click starts at zero buffer without a warmup heartbeat",1,runner.stats().starts)
            if(cancel) {
                assertTrue(donorEntered.await(6,TimeUnit.SECONDS))
                now.addAndGet(250)
                if(fault==Fault.STALE_ROUTE) {
                    runner.invalidate(ShadowStop.ROUTE_CHANGED)
                    runner.update(paused.copy(key=ShadowKey("different video or audio",13),explicitPause=false))
                } else runner.update(paused.copy(isPlaying=true,ready=true,explicitPause=false))
                callerReleased.countDown()
            }
            pool.submit{}.get(30,TimeUnit.SECONDS)
            assertTrue("worker must not publish without owner validation",delivered.isEmpty())
            now.addAndGet(250)
            val after=when(fault){
                Fault.STALE_ROUTE -> paused.copy(key=ShadowKey("different video or audio",13),explicitPause=false)
                Fault.USER_RESUMED -> paused.copy(isPlaying=true,ready=true,explicitPause=false)
                else -> paused
            }
            runner.update(after)
            val elapsed=(System.nanoTime()-t0)/1_000_000.0
            val wanted = listOf(
                Read(false, plan.picture.startMs, plan.picture.lengthMs, 400, false),
                Read(true, plan.donorCoarse.startMs, plan.donorCoarse.lengthMs, 400, true),
            )
            assertEquals("one picture read and one entire signed donor corridor", wanted, reads)
            assertEquals("no reopening for second scene / narrow fallback / retries",reads.distinct().size,reads.size)
            assertEquals("no second foreground search",1,runner.stats().starts)
            assertFalse(runner.stats().retryPending)
            if(cancel){
                assertEquals(0,runner.stats().published)
                assertEquals(1,runner.stats().discarded)
            } else assertEquals(1,runner.stats().published)
            if(fault==Fault.NONE)println("Hikari fast paused synthetic truth=$truth applied=$applied "+
                "readPieces=${reads.size} mediaRequestedMs=${reads.sumOf{it.duration}} fakeCpuWallMs=$elapsed")
            return Result(delivered.singleOrNull(),applied.toList(),currentOffset)
        } finally { callerReleased.countDown();runner.close();pool.shutdownNow() }
    }

    private fun expectedLag(truth:Int) {
        val r=search(truth)
        val lag=r.applied.single()
        assertTrue("lag truth=$truth applied=$lag finding=${r.finding}",abs(lag-truth)<=120)
        assertEquals(lag,r.currentOffset)
    }

    @Test fun actualLengthMismatchStartsOneWideSearchButCannotSupplyItsOffset() {
        val gate = DurationAutoSync().apply { bind(12) }
        val lengths = VodLengths.from(1_320_000, 1_335_000) // Intentionally +15 s, NOT the true lag
        assertTrue(gate.claim(12, lengths))
        expectedLag(-37_180)
        assertFalse(gate.claim(12, lengths))
    }

    @Test fun bestWideLagFindsNegative37180WithOnePausedAcquisition()=expectedLag(-37_180)
    @Test fun bestWideLagStillFindsFourSecondsWithNoShortFallback()=expectedLag(4_010)
    @Test fun bestWideLagFindsPositive37180WithOnePausedAcquisition()=expectedLag(37_180)
    @Test fun bestWideLagIncludesBothFullyObserved60SecondEndpoints() {
        expectedLag(-60_000)
        expectedLag(60_000)
    }

    @Test fun absentOrEofDonorKeepsTheOldAudioShift(){
        for(fault in listOf(Fault.UNRELATED,Fault.DONOR_EOF)){
            val r=search(-37_180,fault)
            assertTrue(r.finding.toString(),r.applied.isEmpty())
            assertEquals(previousLag,r.currentOffset)
        }
    }

    @Test fun routeReplacementAndUserResumeCannotPublishOrApplyInFlightResult() {
        for(fault in listOf(Fault.STALE_ROUTE,Fault.USER_RESUMED)){
            val r=search(-37_180,fault)
            assertNull(r.finding)
            assertTrue(r.applied.isEmpty())
            assertEquals(previousLag,r.currentOffset)
        }
    }

    @Test fun equivalentCopiesDoNotApplyEitherShiftOrOfferAChooser() {
        val r=search(37_000,Fault.TWO_REAL_COPIES)
        assertEquals(WideFindingStatus.UNRESOLVED_AMBIGUITY,r.finding?.wideStatus)
        assertTrue(r.finding?.validOffsets.orEmpty().isEmpty())
        assertTrue(r.applied.isEmpty())
        assertEquals(previousLag,r.currentOffset)
    }

    @Test fun aShortFalse4850MatchDoesNotApplyAnOffset() {
        val r=search(37_000,Fault.FALSE_SHORT_COPY)
        assertTrue(r.finding.toString(),r.applied.isEmpty())
        assertEquals(previousLag,r.currentOffset)
    }
}
