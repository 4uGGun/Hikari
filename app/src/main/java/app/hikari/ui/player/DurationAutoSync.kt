@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)

package app.hikari.ui.player

import androidx.media3.common.Timeline
import androidx.media3.exoplayer.source.MediaSource
import androidx.media3.exoplayer.source.WrappingMediaSource

/** Real lengths of the two untrimmed VODs, never a guess about the signed audio offset. */
internal data class VodLengths(val pictureMs: Long, val donorMs: Long) {
    companion object {
        fun from(pictureMs: Long?, donorMs: Long?): VodLengths? =
            if (pictureMs != null && pictureMs > 0 && donorMs != null && donorMs > 0)
                VodLengths(pictureMs, donorMs) else null
    }
}

internal fun Timeline.finiteVodDurationMs(): Long? {
    if (windowCount != 1 || periodCount != 1) return null
    val w = getWindow(0, Timeline.Window())
    if (w.isPlaceholder || w.isDynamic || w.isLive || !w.isSeekable || w.positionInFirstPeriodUs != 0L) return null
    return w.durationMs.takeIf { it > 0L }
}

/** The outer MergingMediaSource reports the picture's duration for both tracks. Observe its
 * two existing children before Hikari clips the donor, without a second prepare, seek or HTTP read. */
internal class ObservedVodSources(picture: MediaSource, audio: MediaSource, changed: () -> Unit) {
    private class Child(source: MediaSource, private val changed: () -> Unit) : WrappingMediaSource(source) {
        @Volatile var durationMs: Long? = null
            private set

        override fun onChildSourceInfoRefreshed(newTimeline: Timeline) {
            val value = newTimeline.finiteVodDurationMs()
            val notify = durationMs != value
            durationMs = value
            super.onChildSourceInfoRefreshed(newTimeline)
            if (notify) changed()
        }
    }

    private val video = Child(picture, changed)
    private val donor = Child(audio, changed)
    fun lengths(): VodLengths? = VodLengths.from(video.durationMs, donor.durationMs)
    fun merged(offsetMs: Long): MediaSource = includerSource(video, donor, offsetMs)
}

/** Main-thread one-shot per prepared mixed playback. Rebuilding the same token to apply a result,
 * a decoder retry, buffering, seek, or a duplicate READY must never launch a second search. */
internal class DurationAutoSync {
    private var activeToken: Int? = null
    private var consumed = false

    fun bind(token: Int) {
        if (token != activeToken) {
            activeToken = token
            consumed = false
        }
    }

    fun handled(token: Int?) {
        if (token != null && token == activeToken) consumed = true
    }

    fun pending(token: Int) = token == activeToken && !consumed

    fun eligible(token: Int, lengths: VodLengths?): Boolean = pending(token) && lengths != null &&
        maxOf(lengths.pictureMs, lengths.donorMs) - minOf(lengths.pictureMs, lengths.donorMs) >= 500L

    fun claim(token: Int, lengths: VodLengths?): Boolean {
        if (!eligible(token, lengths)) return false
        consumed = true
        return true
    }
}
