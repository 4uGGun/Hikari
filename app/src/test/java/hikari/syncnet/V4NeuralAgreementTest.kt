package hikari.syncnet

import org.junit.Assert.*
import org.junit.Test

class V4NeuralAgreementTest {
    @Test fun inclusiveAgreementUsesActualCandidatesInSignedMillis() {
        for (start in listOf(-40_000, 0, 4_010, 40_000)) {
            for (diff in listOf(1_499, 1_500, 1_501)) {
                for (direction in listOf(-1, 1)) {
                    val end=start+direction*diff
                    val result=V4Evidence.agreeingPair(start,end)
                    assertEquals("order must not matter: $start, $end",result,V4Evidence.agreeingPair(end,start))
                    if (diff>1_500) assertNull("at 1,501 ms the user asked to abstain",result)
                    else {
                        assertNotNull("$start vs $end",result)
                        assertTrue("midpoint, to nearest millisecond",kotlin.math.abs(2L*result!!-start-end)<=1)
                    }
                }
            }
        }
        assertEquals(0,V4Evidence.agreeingPair(-750,750))
        assertEquals(0,V4Evidence.agreeingPair(0,0))
        assertEquals(-60_000,V4Evidence.agreeingPair(-60_000,-60_000))
        assertEquals(+60_000,V4Evidence.agreeingPair(+60_000,+60_000))
    }

    @Test fun absentOrOverflowPairCannotBecomeAConsensus() {
        assertNull(V4Evidence.agreeingPair(4_010,null))
        assertNull(V4Evidence.agreeingPair(null,4_010))
        assertNull(V4Evidence.agreeingPair(null,null))
        assertNull(V4Evidence.agreeingPair(Int.MIN_VALUE,Int.MAX_VALUE))
    }
}
