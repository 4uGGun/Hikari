@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)

package app.hikari.ui.player

import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.Timeline
import androidx.media3.exoplayer.analytics.PlayerId
import androidx.media3.exoplayer.source.ForwardingTimeline
import androidx.media3.exoplayer.source.MediaSource
import androidx.media3.exoplayer.source.SilenceMediaSource
import androidx.media3.exoplayer.source.SinglePeriodTimeline
import androidx.media3.exoplayer.upstream.BandwidthMeter
import androidx.test.ext.junit.runners.AndroidJUnit4
import app.hikari.TestApp
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

@RunWith(AndroidJUnit4::class)
@Config(sdk = [35], application = TestApp::class)
class DurationAutoSyncTest {
    private val pictureMs = 1_420_000L
    private fun lengths(delta: Long) = VodLengths.from(pictureMs, pictureMs + delta)

    @Test fun preparesTheActualMergedSourceAndSeesBothUntrimmedChildrenNotTheOuterWindow() {
        var notifications = 0
        val children = ObservedVodSources(
            SilenceMediaSource.Factory().setDurationUs(pictureMs * 1000).createMediaSource(),
            SilenceMediaSource.Factory().setDurationUs((pictureMs + 4_000) * 1000).createMediaSource(),
        ) { notifications++ }
        val outer = children.merged(offsetMs = 3_000)
        val ready = mutableListOf<Timeline>()
        val caller = MediaSource.MediaSourceCaller { _, timeline -> ready += timeline }
        val gate = DurationAutoSync().apply { bind(12) }
        assertFalse(gate.claim(12, children.lengths()))
        outer.prepareSource(caller, PlayerId.UNSET, BandwidthMeter.NO_OP)
        try {
            assertEquals(2, notifications)
            assertEquals(pictureMs, ready.last().finiteVodDurationMs())
            // The outer player's single timeline loses both the raw 4 s difference and the
            // donor's 3 s clip. Pass-through observation preserves the real original lengths.
            assertEquals(lengths(4_000), children.lengths())
            assertTrue(gate.claim(12, children.lengths()))
            assertFalse(gate.claim(12, children.lengths()))
        } finally { outer.releaseSource(caller) }
    }

    @Test fun bothSignsUseHalfSecondToleranceUnknownOrEqualNeverTriggerAndButtonsCanPreempt() {
        val gate = DurationAutoSync().apply { bind(1) }
        for (d in listOf(-499L, 0L, 1L, 499L)) assertFalse(gate.claim(1, lengths(d)))
        assertFalse(gate.claim(1, null))
        assertTrue(gate.claim(1, lengths(500)))
        gate.bind(1) // READY, seek, decoder replacement, or applying last offset to same token
        assertFalse(gate.claim(1, lengths(4_000)))
        gate.bind(2)
        assertFalse(gate.claim(1, lengths(-500))) // queued callback from the previous source
        assertTrue(gate.claim(2, lengths(-500)))
        gate.bind(3)
        gate.handled(2) // stale manual intent cannot consume the new pair
        assertTrue(gate.pending(3))
        gate.handled(3)
        assertFalse(gate.claim(3, lengths(-4_000)))
        gate.bind(4)
        assertTrue(gate.claim(4, lengths(-4_000)))
    }

    @Test fun noByteOrResolutionFallbackForUnknownLivePlaceholderOrUnseekableTimelines() {
        val base = SinglePeriodTimeline(pictureMs * 1000, true, false, false, null, MediaItem.EMPTY)
        fun window(edit: Timeline.Window.() -> Unit): Timeline = object : ForwardingTimeline(base) {
            override fun getWindow(index: Int, window: Timeline.Window, projectionUs: Long): Timeline.Window =
                super.getWindow(index, window, projectionUs).apply(edit)
        }
        assertEquals(pictureMs, base.finiteVodDurationMs())
        for (invalid in listOf(
            Timeline.EMPTY,
            window { durationUs = C.TIME_UNSET },
            window { durationUs = 0L },
            window { isSeekable = false },
            window { isDynamic = true },
            window { isPlaceholder = true },
            window { positionInFirstPeriodUs = 5_000L },
            window { liveConfiguration = MediaItem.LiveConfiguration.Builder().setTargetOffsetMs(5_000).build() },
            object : ForwardingTimeline(base) { override fun getPeriodCount() = 2 },
        )) assertNull(invalid.finiteVodDurationMs())
        assertNull(VodLengths.from(pictureMs, null))
        assertNull(VodLengths.from(0, pictureMs))
        assertNull(VodLengths.from(C.TIME_UNSET, pictureMs))
    }
}
