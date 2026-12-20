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

class WidePlayingChoicesTest {
    private val sourceKey=ShadowKey("picture|dub",8)
    private val evidenceKey=AutoEvidence.Key("picture","dub","generated","p0",8)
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
        val i=floor(x).toInt();val j=floor(y).toInt()
        val u=x-i;val v=y-j
        val top=tile(seed,i,j)*(1-u)+tile(seed,i+1,j)*u
        val bot=tile(seed,i,j+1)*(1-u)+tile(seed,i+1,j+1)*u
        return top*(1-v)+bot*v
    }
    private fun picture(contentMs:Long,side:Int,donor:Boolean):ByteArray {
        val shot=Math.floorDiv(contentMs,2749L).toInt()
        val t=Math.floorMod(contentMs,2749L)/1000.0
        val seed=shot*1009+197
        val vx=if(shot and 1==0)1.65 else -1.35
        val vy=if(shot and 2==0).83 else -.92
        return ByteArray(side*side){n->
            val x=(n%side+.5)*32/side;val y=(n/side+.5)*32/side
            val v=.78*noise(seed,x/5.7+t*vx,y/6.1+t*vy)+.22*noise(seed+191,x/3.5-t*.85,y/4.2+t*1.1)
            (if(donor)v*.93+8 else v).roundToInt().coerceIn(0,255).toByte()
        }
    }

    private data class Read(val donor:Boolean,val start:Long,val step:Long)
    private data class Result(val result:PlayingFinding,val reads:List<Read>)

    /** Copies describe source footage and its global PTS, never an input lag hint to the engine. */
    private fun play(copies:List<List<Int>>, unreadableFineCopy:Int?=null, loopMs:Long?=null,
        legacyPixelVerifier:Boolean=false):Result {
        val plan=requireNotNull(WidePlayingPlan.build(305_617,1_320_000,1_335_000))
        require(copies.size==plan.scenes.size)
        fun sourceTime(pts:Long,scene:WidePlayingPlan.Scene)=loopMs?.let{
            scene.picture.startMs+Math.floorMod(pts-scene.picture.startMs,it)
        }?:pts
        val now=AtomicLong(1000)
        val done=CountDownLatch(1)
        val pool=Executors.newSingleThreadExecutor()
        val trace=ArrayList<Read>()
        val delivered=ArrayList<PlayingFinding>()
        val error=AtomicReference<Throwable?>()
        val pulse=PlaybackPulse(sourceKey,true,true,true,28_000)
        val runner=ShadowPlayback<PlayingFinding>(
            work={_,guard->
                try {
                    runBlocking {
                        val analyze=if(legacyPixelVerifier) ::runLegacyWidePlaying else ::runWidePlaying
                        analyze(evidenceKey,guard,plan,model){donor,start,settings->
                            trace+=Read(donor,start,settings.stepMs)
                            if(donor && settings.stepMs==100L && unreadableFineCopy!=null &&
                                plan.scenes.any{abs(start-(it.picture.startMs+unreadableFineCopy-WidePlayingPlan.PAD_MS))<300}) {
                                emptyList()
                            } else {
                                val side=if(settings.stepMs==40L)64 else 32
                                val phase=if(donor)19L else 7L
                                buildList {
                                    var request=start
                                    while(request<start+settings.windowMs){
                                        val pts=request+Math.floorMod(phase-request,40L)
                                        if(pts>=start+settings.windowMs)break
                                        guard.check()
                                        val source=if(!donor) {
                                            val scene=plan.scenes.single{pts in it.picture.startMs until it.picture.endExclusiveMs}
                                            sourceTime(pts,scene)
                                        } else {
                                            val shifted=plan.scenes.indices.firstNotNullOfOrNull{i->
                                                val range=plan.scenes[i].picture
                                                copies[i].firstNotNullOfOrNull{d->
                                                    (pts-d).takeIf{it in range.startMs-2800L until range.endExclusiveMs+2800L}
                                                        ?.let{sourceTime(it,plan.scenes[i])}
                                                }
                                            }
                                            shifted?:pts+2_000_000L
                                        }
                                        add(VideoFrame(pts,picture(source,side,donor),side,side,requestedTimeMs=request))
                                        request+=settings.stepMs
                                    }
                                }
                            }
                        }
                    }
                } catch(t:Throwable){error.set(t);throw t} finally {done.countDown()}
            },
            onResult={key,r->assertEquals(sourceKey,key);delivered+=r},
            policy=ShadowPolicy.wide().copy(warmupMs=0,maxStartsPerKey=1),clock={now.get()},sleep={},executor=pool,
        )
        try {
            runner.update(pulse)
            assertTrue("worker did not finish",done.await(40,TimeUnit.SECONDS))
            pool.submit{}.get(5,TimeUnit.SECONDS)
            error.get()?.let{throw AssertionError("independent worker failed: $trace",it)}
            assertTrue(delivered.isEmpty())
            now.addAndGet(250);runner.update(pulse)
            assertEquals(1,runner.stats().published)
            return Result(delivered.single(),trace.toList())
        } finally {runner.close();pool.shutdownNow()}
    }

    private fun expectOffsets(actual:List<Int>,vararg expected:Int) {
        assertEquals("actual=$actual",expected.size,actual.size)
        for(e in expected)assertTrue("expected $e in $actual",actual.any{abs(it-e)<=100})
    }

    @Test fun twoCopiesAreIndependentlyRefinedAndNeverAutoSelected() {
        val copies=listOf(-40_000,40_000)
        val (r,reads)=play(listOf(copies,copies))
        assertEquals(r.toString(),WideFindingStatus.MULTIPLE,r.wideStatus)
        assertNull(r.visualOffsetMs)
        expectOffsets(r.validOffsets,-40_000,40_000)
        assertEquals(2,reads.count{!it.donor&&it.step==100L})
        assertEquals(4,reads.count{it.donor&&it.step==100L})
        assertEquals(16,reads.size)
    }

    @Test fun threeAlternativesFitTheExistingSeekLimit() {
        val copies=listOf(-40_000,4010,40_000)
        val (r,reads)=play(listOf(copies,copies))
        assertEquals(r.toString(),WideFindingStatus.MULTIPLE,r.wideStatus)
        assertNull(r.visualOffsetMs)
        expectOffsets(r.validOffsets,-40_000,4010,40_000)
        assertEquals(2,reads.count{!it.donor&&it.step==100L})
        assertEquals(6,reads.count{it.donor&&it.step==100L})
        assertEquals(18,reads.size)
    }

    @Test fun alternativeOnEitherSideOfFourSecondsSurvivesItsOwnFineWindow() {
        val copies=listOf(-3990,4010)
        val (r,reads)=play(listOf(copies,copies),loopMs=8000L)
        assertEquals(r.toString(),WideFindingStatus.MULTIPLE,r.wideStatus)
        assertNull(r.visualOffsetMs)
        expectOffsets(r.validOffsets,-3990,4010)
        assertEquals(2,reads.count{!it.donor&&it.step==100L})
    }

    @Test fun excellentLookingCopyOnOneSceneIsNotASecondChoice() {
        val (r,_)=play(listOf(listOf(4010,40_000),listOf(4010)))
        assertEquals(r.toString(),WideFindingStatus.UNIQUE,r.wideStatus)
        expectOffsets(r.validOffsets,4010)
    }

    @Test fun incompatibleScenesDoNotOfferEitherLocalGuess() {
        val (r,reads)=play(listOf(listOf(-40_000),listOf(40_000)))
        assertEquals(r.toString(),WideFindingStatus.CONFLICT,r.wideStatus)
        assertNull(r.visualOffsetMs)
        assertTrue(r.validOffsets.isEmpty())
        assertTrue(reads.none{it.step==100L})
    }

    @Test fun legacyFailureToReadAnAlreadyPlausibleRivalDoesNotMakeTheOtherUnique() {
        val copies=listOf(-40_000,40_000)
        val (r,reads)=play(listOf(copies,copies),unreadableFineCopy=40_000,legacyPixelVerifier=true)
        assertEquals(r.toString(),WideFindingStatus.UNRESOLVED_AMBIGUITY,r.wideStatus)
        assertNull(r.visualOffsetMs)
        expectOffsets(r.validOffsets,-40_000)
        assertEquals(2,reads.count{!it.donor&&it.step==100L})
    }

    @Test fun debugAppliesTwoSceneAgreementWhenUnconfirmedRivalCannotBeRead() {
        val copies=listOf(-40_000,40_000)
        val (r,reads)=play(listOf(copies,copies),unreadableFineCopy=40_000)
        assertEquals(r.toString(),WideFindingStatus.UNIQUE,r.wideStatus)
        expectOffsets(r.validOffsets,-40_000)
        assertEquals(OneTapOffsetDecision.Outcome.Apply(r.validOffsets.single()),
            OneTapOffsetDecision.choose(r.validOffsets))
        assertEquals(2,reads.count{!it.donor&&it.step==100L})
        // Two fine reads for the confirmed candidate, one failed fine read for its rival.
        assertEquals(3,reads.count{it.donor&&it.step==100L})
    }
}
