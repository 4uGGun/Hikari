@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)

package app.hikari.ui.player

import androidx.media3.common.MimeTypes
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlaybackException
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.analytics.AnalyticsListener
import app.hikari.util.Diag

internal fun Playback.atDecoderFailure(positionMs: Long, playing: Boolean): Playback =
    copy(startPositionMs = positionMs.takeIf { it >= 0 } ?: startPositionMs.coerceAtLeast(0), resumePlaying = playing)

/** Debug playback timings only: no stream locator, title, headers or exception messages. */
internal fun watchHevcPlayback(player: ExoPlayer) {
    player.addAnalyticsListener(object : AnalyticsListener {
        private var bufferingAt: Long? = null
        private var decoderAt: Long? = null
        private var decoderInitMs: Long? = null
        private var decoder = "unknown"
        private var firstFrame = false
        private var dropped = 0

        private fun hevc() = player.videoFormat?.sampleMimeType == MimeTypes.VIDEO_H265

        override fun onVideoDecoderInitialized(
            eventTime: AnalyticsListener.EventTime, decoderName: String,
            initializedTimestampMs: Long, initializationDurationMs: Long,
        ) {
            decoderAt = initializedTimestampMs
            decoderInitMs = initializationDurationMs
            decoder = decoderName.takeIf { it.length <= 96 && it.all { c -> c.isLetterOrDigit() || c in "._-" } } ?: "unknown"
            firstFrame = false
            dropped = 0
            if (hevc()) Diag.i("Player", "HEVC decoder=$decoder initMs=$initializationDurationMs")
        }

        override fun onRenderedFirstFrame(eventTime: AnalyticsListener.EventTime, output: Any, renderTimeMs: Long) {
            if (!hevc() || firstFrame) return
            val elapsed = decoderAt?.let { (renderTimeMs - it).coerceAtLeast(0) }
            val format = player.videoFormat
            Diag.i("Player", "HEVC firstFrame decoder=$decoder size=" +
                format?.width + "x" + format?.height + " initMs=$decoderInitMs decoderToFrameMs=$elapsed")
            firstFrame = true
        }

        override fun onPlaybackStateChanged(eventTime: AnalyticsListener.EventTime, state: Int) {
            val now = eventTime.realtimeMs
            if (state == Player.STATE_BUFFERING) {
                bufferingAt = now
            } else {
                val started = bufferingAt
                bufferingAt = null
                if (state == Player.STATE_READY && started != null && hevc()) {
                    val duration = (now - started).coerceAtLeast(0)
                    if (duration >= 500) Diag.i("Player", "HEVC bufferMs=$duration decoder=$decoder")
                }
            }
        }

        override fun onDroppedVideoFrames(eventTime: AnalyticsListener.EventTime, count: Int, elapsedMs: Long) {
            if (!hevc()) return
            val before = dropped
            dropped += count
            if (before == 0 || before / 120 != dropped / 120)
                Diag.w("Player", "HEVC dropped=$dropped recent=$count spanMs=$elapsedMs decoder=$decoder")
        }

        override fun onPlayerError(eventTime: AnalyticsListener.EventTime, error: PlaybackException) {
            val failedMime = (error as? ExoPlaybackException)?.rendererFormat?.sampleMimeType
            if (failedMime == MimeTypes.VIDEO_H265 || hevc()) {
                Diag.w("Player", "HEVC error=" + error.errorCodeName + " decoder=$decoder firstFrame=$firstFrame")
            }
        }
    })
}