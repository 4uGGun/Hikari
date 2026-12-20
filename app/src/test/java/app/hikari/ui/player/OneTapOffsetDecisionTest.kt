package app.hikari.ui.player

import app.hikari.ui.player.OneTapOffsetDecision.Outcome.Apply
import app.hikari.ui.player.OneTapOffsetDecision.Outcome.Choose
import app.hikari.ui.player.OneTapOffsetDecision.Outcome.NoMatch
import org.junit.Assert.assertEquals
import org.junit.Test

class OneTapOffsetDecisionTest {
    @Test fun ordinaryLagAndDuplicateWideRefinementProduceOneActualEstimate() {
        assertEquals(Apply(4_010), OneTapOffsetDecision.choose(wideConfirmed = listOf(4_010)))
        assertEquals(Apply(4_010), OneTapOffsetDecision.choose(wideConfirmed = listOf(4_010, 4_033, 4_033)))
    }

    @Test fun widePreservesBothSignsAndDoesNotInventADelta() {
        for (lag in listOf(-60_000, -40_000, -37_000, 0, 40_000, 60_000)) {
            assertEquals(Apply(lag), OneTapOffsetDecision.choose(wideConfirmed = listOf(lag)))
        }
    }

    @Test fun disjointConfirmedOptionsAllSurviveInStableOrder() {
        assertEquals(Choose(listOf(-40_000, 4_010, 40_000)), OneTapOffsetDecision.choose(
            wideConfirmed = listOf(40_000, 4_010, -40_000, -40_000),
        ))
        assertEquals(Choose(listOf(-40_000, 40_000)), OneTapOffsetDecision.choose(
            wideConfirmed = listOf(40_000, -40_000), unresolvedConflict = true,
        ))
    }

    @Test fun boundedDedupDoesNotHideASeparatedChoiceBehindAnIntermediateEstimate() {
        assertEquals(Apply(4_010), OneTapOffsetDecision.choose(wideConfirmed = listOf(4_010, 4_130)))
        assertEquals(Choose(listOf(4_010, 4_131)), OneTapOffsetDecision.choose(
            wideConfirmed = listOf(4_010, 4_131),
        ))
        assertEquals(Choose(listOf(-100, 100)), OneTapOffsetDecision.choose(
            wideConfirmed = listOf(-100, 100, 0),
        ))
    }

    @Test fun absentOrIncompleteEvidenceIsNotAZeroOrShortShift() {
        assertEquals(NoMatch, OneTapOffsetDecision.choose())
        assertEquals(NoMatch, OneTapOffsetDecision.choose(unresolvedConflict = true))
    }

    @Test fun unresolvedRivalAndDifferentEditNeverChooseARandomSingleShift() {
        assertEquals(NoMatch, OneTapOffsetDecision.choose(wideConfirmed = listOf(40_000), unresolvedConflict = true))
        assertEquals(NoMatch, OneTapOffsetDecision.choose(
            wideConfirmed = listOf(4_010, 40_000, -40_000), differentEdit = true,
        ))
    }

    @Test fun outOfRangeEvidenceIsNotApplied() {
        assertEquals(NoMatch, OneTapOffsetDecision.choose(wideConfirmed = listOf(60_001)))
        assertEquals(NoMatch, OneTapOffsetDecision.choose(wideConfirmed = listOf(Int.MIN_VALUE)))
    }

    @Test fun singlePassUniqueIsAppliedAtSignedBoundsButNeverChooses() {
        for(lag in listOf(-60_000,-37_000,0,4_010,60_000)) {
            val finding=PlayingFinding("test",visualOffsetMs=lag,v4Verified=true,wideStatus=WideFindingStatus.UNIQUE)
            assertEquals(Apply(lag),OneTapOffsetDecision.chooseSingleWide(finding))
            assertEquals(NoMatch,OneTapOffsetDecision.chooseSingleWide(finding.copy(v4Verified=false)))
            for(status in WideFindingStatus.entries.filter{it!=WideFindingStatus.UNIQUE})
                assertEquals(NoMatch,OneTapOffsetDecision.chooseSingleWide(finding.copy(wideStatus=status)))
            assertEquals(NoMatch,OneTapOffsetDecision.chooseSingleWide(finding.copy(validOffsets=listOf(lag,lag+20))))
        }
        for(lag in listOf(-60_001,60_001,Int.MIN_VALUE,Int.MAX_VALUE)) {
            assertEquals(NoMatch,OneTapOffsetDecision.chooseSingleWide(
                PlayingFinding("test",visualOffsetMs=lag,v4Verified=true,wideStatus=WideFindingStatus.UNIQUE)))
        }
    }
}
