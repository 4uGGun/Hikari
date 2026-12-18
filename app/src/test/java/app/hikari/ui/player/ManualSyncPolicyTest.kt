package app.hikari.ui.player

import org.junit.Assert.*
import org.junit.Test

class ManualSyncPolicyTest {
    @Test fun smallManualOffsetsAreExactAndLargeValuesAreBounded() {
        for (ms in listOf(-100L, -50L, 0L, 50L, 100L)) assertEquals(ms, manualSyncValue(ms))
        assertEquals(-120_000L, manualSyncValue(Long.MIN_VALUE))
        assertEquals(120_000L, manualSyncValue(Long.MAX_VALUE))
    }

    @Test fun changingTrackEpisodeOrRouteWhileTheEditorIsOpenInvalidatesApply() {
        assertTrue(acceptsSyncEdit(7, 7, 3, 3, true))
        assertFalse(acceptsSyncEdit(7, 8, 3, 3, true)) // new episode / stream
        assertFalse(acceptsSyncEdit(7, null, 3, 3, true)) // closed stream
        assertFalse(acceptsSyncEdit(7, 7, 3, 4, true)) // changed audio on same episode
        assertFalse(acceptsSyncEdit(7, 7, 3, 3, false)) // not yet seekable
    }

    @Test fun aLateAutomaticResultCannotUndoManualOffsetOrResetAfterReprobe() {
        assertTrue(acceptsAutoSync(3, 3, false))
        assertFalse(acceptsAutoSync(3, 3, true))
        assertFalse(acceptsAutoSync(3, 4, false))
        assertFalse(acceptsAutoSync(3, 4, true))
    }

    @Test fun onlyARealUserSeekDuringAnAutomaticMeasurementStartsAnotherProbe() {
        val seek = androidx.media3.common.Player.DISCONTINUITY_REASON_SEEK
        assertTrue(shouldReprobeAfterSeek(seek, true, true, false, true))
        assertFalse(shouldReprobeAfterSeek(seek, true, false, false, true))
        assertFalse(shouldReprobeAfterSeek(seek, false, true, false, true))
        assertFalse(shouldReprobeAfterSeek(seek, true, true, true, true))
        assertFalse(shouldReprobeAfterSeek(seek, true, true, false, false))
        assertFalse(shouldReprobeAfterSeek(androidx.media3.common.Player.DISCONTINUITY_REASON_INTERNAL,
            true, true, false, true))
    }
}
