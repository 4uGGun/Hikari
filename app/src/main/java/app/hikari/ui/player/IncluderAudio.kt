@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)

package app.hikari.ui.player

import androidx.media3.common.C
import androidx.media3.common.Player
import kotlin.math.abs

/** Video owns transport, audio focus and the clock. The second player never drives the first. */
internal class IncluderAudio(private val video: Player, val audio: Player, var offsetMs: Long) {
    private var waitingForStart = false
    private val listener = object : Player.Listener {
        override fun onEvents(player: Player, events: Player.Events) {
            if (player == video) {
                if (events.contains(Player.EVENT_VOLUME_CHANGED)) audio.volume = video.volume
                if (events.contains(Player.EVENT_PLAYBACK_PARAMETERS_CHANGED)) audio.playbackParameters = video.playbackParameters
            }
            val seek = player == video && events.contains(Player.EVENT_POSITION_DISCONTINUITY)
            if (seek || events.contains(Player.EVENT_IS_PLAYING_CHANGED) || events.contains(Player.EVENT_PLAYBACK_STATE_CHANGED)) {
                follow(seek)
            }
        }
    }

    fun attach() {
        audio.volume = video.volume
        audio.playbackParameters = video.playbackParameters
        video.addListener(listener)
        audio.addListener(listener)
        follow(true)
    }

    fun follow(seek: Boolean = false) {
        val target = video.currentPosition + offsetMs
        val beyondEnd = audio.duration != C.TIME_UNSET && target >= audio.duration
        val play = video.isPlaying && target >= 0 && !beyondEnd
        if (!play && audio.playWhenReady) audio.pause()
        if (target < 0) {
            if (!waitingForStart || seek) audio.seekTo(0)
            waitingForStart = true
            return
        }
        if (beyondEnd) return
        // Don't keep seeking a buffering player, which would cancel each pending network request.
        val resuming = waitingForStart
        waitingForStart = false
        if (seek || resuming || (audio.playbackState == Player.STATE_READY && abs(audio.currentPosition - target) > 220)) {
            audio.seekTo(target)
        }
        if (play && !audio.playWhenReady && audio.playbackState != Player.STATE_ENDED) audio.play()
    }

    fun release() {
        video.removeListener(listener)
        audio.removeListener(listener)
        audio.release()
    }
}
