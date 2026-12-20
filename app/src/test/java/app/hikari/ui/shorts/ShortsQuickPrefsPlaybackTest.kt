package app.hikari.ui.shorts

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ShortsQuickPrefsPlaybackTest {
    @Test fun openingAndClosingWithoutASelectionDoesNotTriggerPlayback() {
        val gate = ShortsQuickPrefsPlayback()
        gate.open()
        assertTrue(gate.mayAutoplay)
        assertFalse(gate.close(resumePrevious = true))
        assertTrue(gate.mayAutoplay)
    }

    @Test fun replacementResumesPreviousPlaybackOnlyAfterSheetCloses() {
        val gate = ShortsQuickPrefsPlayback()
        gate.open()
        gate.replacementRequested(wasPlaying = true)
        assertFalse(gate.mayAutoplay)
        assertTrue(gate.close(resumePrevious = true))
        assertTrue(gate.mayAutoplay)
        assertFalse(gate.close(resumePrevious = true))
    }

    @Test fun replacingPausedFeedOrLeavingScreenCannotResumeIt() {
        val gate = ShortsQuickPrefsPlayback()
        gate.open()
        gate.replacementRequested(wasPlaying = false)
        assertFalse(gate.close(resumePrevious = true))
        assertFalse(gate.mayAutoplay)
        gate.userTookControl()
        assertTrue(gate.mayAutoplay)
        gate.open()
        gate.replacementRequested(wasPlaying = true)
        assertFalse(gate.close(resumePrevious = false))
        assertFalse(gate.mayAutoplay)
    }
}
