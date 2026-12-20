package hikari.syncnet

import org.junit.Assert.assertArrayEquals
import org.junit.Test

class WideCoarseGapTest {
    @Test fun motionDoesNotBridgeAnEarlierHoleEvenWhenTheImmediatePreviousGapIsShort() {
        // At 1100 the closest moment to 1100-760 is 0, but that is across the hole.
        assertArrayEquals(intArrayOf(-1,-1,-1,1),
            WideCoarse.motionAnchors(longArrayOf(0,800,1100,1500)))
    }

    @Test fun exactly780msIsContiguousBut781msStartsANewSegment() {
        assertArrayEquals(intArrayOf(-1,0,0,1),
            WideCoarse.motionAnchors(longArrayOf(0,780,1080,1480)))
        assertArrayEquals(intArrayOf(-1,-1,-1,1),
            WideCoarse.motionAnchors(longArrayOf(0,781,1081,1481)))
    }

    @Test fun ordinarySparseCadenceKeepsItsOriginalTemporalAnchors() {
        assertArrayEquals(intArrayOf(-1,0,0,1),
            WideCoarse.motionAnchors(longArrayOf(0,400,800,1200)))
    }
}
