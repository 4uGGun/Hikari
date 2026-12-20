package hikari.syncnet

import org.junit.Assert.*
import org.junit.Test

class V3ObservedFrameDisagreementTest {
    private val videoStart=195_738L
    private val lag=-4_010
    private val badSlot=55

    private fun track(start:Long, foreign:Set<Int> = emptySet())=List(180){i->
        val luma=ByteArray(32*32){k->
            val x=k%32
            val y=k/32
            // A horizontal foreign pattern cannot match the normal gently moving vertical one.
            (if(i in foreign) (if(y<16) 31 else 222)
                else (if(x<13+(i/15)%6) 25 else 216)).toByte()
        }
        LumaWitness.Frame(start+i*100L,32,32,luma)
    }

    @Test fun targetAndDonorReportTheirOwnObservedPtsOnTheCorrectClock() {
        val vt=videoStart+badSlot*100L
        val dt=vt+lag
        val target=V4QualityGate.verify(track(videoStart,setOf(badSlot)),track(videoStart+lag),lag)
        val donor=V4QualityGate.verify(track(videoStart),track(videoStart+lag,setOf(badSlot)),lag)
        for((q,src) in listOf(target to V3QualityGate.FrameSource.TARGET,donor to V3QualityGate.FrameSource.DONOR)){
            assertEquals(V3QualityGate.Verdict.AMBIGUOUS,q.verdict)
            assertEquals("one_observed_frame_disagrees",q.reason)
            assertNull(q.offsetMs)
            assertEquals(1,q.disagreeingRows)
            val bad=requireNotNull(q.frameDisagreement)
            assertEquals(src,bad.source)
            assertEquals(vt,bad.targetPtsMs)
            assertEquals(if(src==V3QualityGate.FrameSource.TARGET)vt else dt,bad.sourcePtsMs)
            assertEquals(if(src==V3QualityGate.FrameSource.TARGET)dt else vt,bad.requestedOppositePtsMs)
            assertEquals(lag,bad.proposalMs)
            assertTrue(bad.cost>bad.threshold)
        }
    }

    @Test fun verificationDoesNotReduceMultipleIndependentDisagreementsToOne() {
        val q=V4QualityGate.verify(track(videoStart,setOf(badSlot)),track(videoStart+lag,setOf(108)),lag)
        assertEquals(V3QualityGate.Verdict.AMBIGUOUS,q.verdict)
        assertEquals("one_observed_frame_disagrees",q.reason)
        assertNull(q.offsetMs)
        assertEquals(2,q.disagreeingRows)
    }
}
