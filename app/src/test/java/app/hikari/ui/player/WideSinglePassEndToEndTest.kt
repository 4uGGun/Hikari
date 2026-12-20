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
 * Real bundled model and real background-result pipeline; only the decoder, playback heartbeat
 * and final audio port are synthetic. A/B reads the same continuous frames and actual PTS
 * sources in both routes. Requested media duration and host wall are not bandwidth/phone latency.
 */
class WideSinglePassEndToEndTest {
    private val sourceKey=ShadowKey("fixture picture|fixture dub|selected track",9)
    private val evidenceKey=AutoEvidence.Key("picture","dub","generated","period",9)
    private val current=305_617L
    private val duration=1_320_000L
    private val donorDuration=1_335_000L
    private val plan by lazy { requireNotNull(WidePlayingPlan.buildSingle(current,duration,donorDuration)) }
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

    private fun pixels(content:Long,side:Int,donor:Boolean):ByteArray {
        val shot=Math.floorDiv(content,2749L).toInt()
        val t=Math.floorMod(content,2749L)/1000.0
        val seed=shot*1009+197
        val vx=if(shot and 1==0)1.65 else -1.35
        val vy=if(shot and 2==0).83 else -.92
        return ByteArray(side*side){n->
            val x=(n%side+.5)*32/side; val y=(n/side+.5)*32/side
            val v=.78*noise(seed,x/5.7+t*vx,y/6.1+t*vy)+.22*noise(seed+191,x/3.5-t*.85,y/4.2+t*1.1)
            (if(donor)v*.93+8 else v).roundToInt().coerceIn(0,255).toByte()
        }
    }

    private enum class Fault { NONE, FALSE_4850, REAL_PLUS_DECOY, SHARED_OP, NEAR_COPIES, CONFLICT, TWO_COPIES, MISSING_DONOR }
    private data class Read(val donor:Boolean,val start:Long,val duration:Long,val step:Long)
    private data class Outcome(val finding:PlayingFinding?, val reads:List<Read>, val wallMs:Double, val onePass:Boolean) {
        val requestedMs:Long get()=reads.sumOf{it.duration}
        fun decision()=finding?.let{
            if(onePass)OneTapOffsetDecision.chooseSingleWide(it)
            else OneTapOffsetDecision.choose(
                wideConfirmed=if(it.v4Verified)it.validOffsets else emptyList(),
                unresolvedConflict=it.wideStatus==WideFindingStatus.UNRESOLVED_AMBIGUITY,
                differentEdit=it.wideStatus==WideFindingStatus.CONFLICT)
        } ?: OneTapOffsetDecision.Outcome.NoMatch
        fun applied()=(decision() as? OneTapOffsetDecision.Outcome.Apply)?.offsetMs
    }

    private fun run(truth:Int,onePass:Boolean,fault:Fault=Fault.NONE,cancel:Boolean=false):Outcome {
        val defaultPlan=requireNotNull(WidePlayingPlan.build(current,duration,donorDuration))
        val window=plan.picture
        val late=window.endExclusiveMs-11_000L
        // Discontinuous fake edit only in explicitly negative fixtures: presentation timestamps
        // are always source PTS. Labels/truth are never sent to the model/matcher/player.
        fun pictureTime(x:Long)=when(fault){
            Fault.SHARED_OP -> window.startMs+Math.floorMod(x-window.startMs,4_600L)
            Fault.NEAR_COPIES -> {
                // Three distinct scene signatures, each repeating every 1.6s. A nearby
                // lag can match all three independently; the matcher must not claim uniqueness.
                val rel=x-window.startMs
                val shot=Math.floorDiv(rel,13_200L).coerceIn(0L,2L)
                window.startMs+shot*110_000L+Math.floorMod(rel,1_600L)
            }
            else -> x
        }
        fun sourceContent(pts:Long,donor:Boolean):Long {
            if(!donor)return pictureTime(pts)
            val wanted=pts-truth
            val decoy=pts-4_850L
            val copy=pts+37_000L
            return when(fault){
                Fault.FALSE_4850 -> if(decoy in window.startMs..window.startMs+8_000L)decoy else pts+2_000_000L
                Fault.REAL_PLUS_DECOY -> if(decoy in window.startMs..window.startMs+8_000L)decoy else wanted
                Fault.CONFLICT -> if(wanted in late until window.endExclusiveMs)wanted+2_000_000L else wanted
                Fault.TWO_COPIES -> if(copy in window.startMs-1_600L..window.endExclusiveMs+1_600L)copy else wanted
                else -> pictureTime(wanted)
            }
        }
        val runModel=model // load weights before wall clock for both routes
        val reads=mutableListOf<Read>()
        val outcomes=mutableListOf<PlayingFinding>()
        val pulse=PlaybackPulse(sourceKey,true,true,true,35_000)
        val now=AtomicLong(1_000L)
        val donorEntered=CountDownLatch(1)
        val releaseDonor=CountDownLatch(1)
        val pool=Executors.newSingleThreadExecutor()
        val runner=ShadowPlayback<PlayingFinding>(
            work={s,g->
                assertEquals(sourceKey,s)
                runBlocking {
                    val capture:suspend (Boolean,Long,SyncFrameCapturePlan)->List<VideoFrame> = sample@ { donor,start,cfg ->
                        reads+=Read(donor,start,cfg.windowMs,cfg.stepMs)
                        if(cancel && donor) {
                            donorEntered.countDown()
                            check(releaseDonor.await(5,TimeUnit.SECONDS))
                            g.check()
                        }
                        if(fault==Fault.MISSING_DONOR && donor && start==plan.donorPieces.last().startMs)
                            return@sample emptyList()
                        val side=if(cfg.stepMs==40L)64 else 32
                        val phase=if(donor)19L else 7L
                        buildList {
                            for(request in start until start+cfg.windowMs step cfg.stepMs) {
                                val pts=request+Math.floorMod(phase-request,40L)
                                if(pts>=start+cfg.windowMs)break
                                g.check()
                                add(VideoFrame(pts,pixels(sourceContent(pts,donor),side,donor),side,side,
                                    requestedTimeMs=request))
                            }
                        }
                    }
                    if(onePass)runSingleWidePlaying(evidenceKey,g,plan,runModel,capture)
                    else runWidePlaying(evidenceKey,g,defaultPlan,runModel,capture)
                }
            },
            onResult={s,result->assertEquals(sourceKey,s);outcomes+=result},
            policy=ShadowPolicy.oneTapWide().copy(warmupMs=0),
            clock={now.get()},sleep={},executor=pool,
        )
        try {
            val t0=System.nanoTime()
            runner.update(pulse)
            if(cancel) {
                assertTrue(donorEntered.await(6,TimeUnit.SECONDS))
                now.addAndGet(250);runner.update(pulse)
                assertTrue(outcomes.isEmpty())
                runner.invalidate(ShadowStop.USER_SEEK)
                releaseDonor.countDown()
            }
            pool.submit{}.get(30,TimeUnit.SECONDS)
            assertTrue("worker cannot publish without the owner",outcomes.isEmpty())
            now.addAndGet(250);runner.update(pulse)
            val wallMs=(System.nanoTime()-t0)/1_000_000.0
            assertEquals(1,runner.stats().starts)
            if(cancel){
                assertTrue(outcomes.isEmpty())
                assertEquals(1,runner.stats().discarded)
                assertEquals(ShadowStop.USER_SEEK,runner.stats().lastStop)
                assertFalse(runner.stats().retryPending)
            } else assertEquals("entry must complete with one no-match/choice/apply finding: $reads",1,runner.stats().published)
            if(onePass){
                val expected=plan.picturePieces.map{Read(false,it.startMs,it.lengthMs,400)}+
                    plan.donorPieces.map{Read(true,it.startMs,it.lengthMs,400)}
                val expectedPrefix=if(cancel)expected.take(plan.picturePieces.size+1) else expected
                assertEquals("no fallback, no fine confirmation read, and no duplicate request",expectedPrefix,reads)
                assertEquals(reads.distinct().size,reads.size)
            }
            return Outcome(outcomes.singleOrNull(),reads.toList(),wallMs,onePass)
        } finally {releaseDonor.countDown();runner.close();pool.shutdownNow()}
    }

    private fun ab(truth:Int) {
        val a=run(truth,false)
        val b=run(truth,true)
        for((name,x) in listOf("default" to a,"one-pass" to b)){
            assertTrue("$name truth=$truth found=${x.finding} reads=${x.reads}",x.applied()?.let{abs(it-truth)<=110}==true)
            println("Hikari synthetic A/B route=$name truth=$truth applied=${x.applied()} reads=${x.reads.size} "+
                "requestedMs=${x.requestedMs} fakeCpuWallMs=${x.wallMs}")
        }
        assertTrue("one pass must open fewer pieces",b.reads.size<a.reads.size)
        assertTrue("one pass requests less footage",b.requestedMs<a.requestedMs)
        assertTrue("A/B signed offsets disagree",abs(a.applied()!!-b.applied()!!)<=110)
    }

    @Test fun positiveFourSecondsUsesFewerReadsThanDefault()=ab(4_010)
    @Test fun positiveThirtySevenSecondsUsesFewerReadsThanDefault()=ab(37_000)
    @Test fun negativeThirtySevenSecondsUsesFewerReadsThanDefault()=ab(-37_000)

    @Test fun exactSixtySecondBandEndpointsRemainObservable() {
        for(truth in listOf(-60_000,60_000)){
            val r=run(truth,true)
            assertTrue("endpoint truth=$truth: ${r.finding}",r.applied()?.let{abs(it-truth)<=110}==true)
        }
    }

    @Test fun false4850OneMomentCannotApply() {
        val r=run(-37_000,true,Fault.FALSE_4850)
        assertEquals(r.finding.toString(),OneTapOffsetDecision.Outcome.NoMatch,r.decision())
    }
    @Test fun trueNegativeWideLagIsNotReplacedBy4850Decoy() {
        val r=run(-37_000,true,Fault.REAL_PLUS_DECOY)
        assertTrue(r.finding.toString(),r.applied()?.let{abs(it+37_000)<=110}==true)
        assertTrue(r.finding.toString(),r.finding!!.validOffsets.none{abs(it-4_850)<250})
    }
    @Test fun repeatedOpeningCannotAuthorizeAUniqueLag() {
        val r=run(-37_000,true,Fault.SHARED_OP)
        assertNull(r.finding.toString(),r.applied())
    }
    @Test fun nearbyLagWithSupportInAllThreeMomentsCannotAutoApply() {
        val r=run(4_010,true,Fault.NEAR_COPIES)
        assertNull(r.finding.toString(),r.applied())
    }
    @Test fun conflictingLatePlotCannotAuthorizeFirstTwoMoments() {
        val r=run(4_010,true,Fault.CONFLICT)
        assertNull(r.finding.toString(),r.applied())
    }
    @Test fun twoFullyCorrespondingWideCopiesCannotAutoApplyEither() {
        val r=run(37_000,true,Fault.TWO_COPIES)
        assertNull(r.finding.toString(),r.applied())
    }
    @Test fun missingDonorChunkCannotUseEarlierSuccessfulFrames() {
        val r=run(-37_000,true,Fault.MISSING_DONOR)
        assertEquals(r.finding.toString(),OneTapOffsetDecision.Outcome.NoMatch,r.decision())
    }
    @Test fun liveSeekCancelsWhileIndependentReaderOwnsItsFirstDonorChunk() {
        val r=run(-37_000,true,cancel=true)
        assertNull(r.finding)
    }
}
