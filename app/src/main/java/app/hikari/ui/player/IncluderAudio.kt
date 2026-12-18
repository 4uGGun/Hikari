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

    fun attach(positioned: Boolean = false) {
        audio.volume = video.volume
        audio.playbackParameters = video.playbackParameters
        video.addListener(listener)
        audio.addListener(listener)
        waitingForStart = video.currentPosition + offsetMs < 0
        follow(!positioned)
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
        // Explicit seeks/offset changes, plus one seek when crossing a delayed dub's start. The
        // latter compensates for timer granularity without repeatedly flushing a buffering decoder.
        val reposition = seek || (waitingForStart && target > 0)
        waitingForStart = false
        if (reposition) audio.seekTo(target)
        val base = video.playbackParameters
        val error = target - audio.currentPosition
        val correction = if (!reposition && play && audio.isPlaying && abs(error) > 60) {
            (error / 2500f).coerceIn(-0.08f, 0.08f)
        } else 0f
        val speed = base.speed * (1f + correction)
        if (abs(audio.playbackParameters.speed - speed) > 0.005f || (correction == 0f && audio.playbackParameters != base)) {
            audio.playbackParameters = base.withSpeed(speed)
        }
        if (play && !audio.playWhenReady && audio.playbackState != Player.STATE_ENDED) audio.play()
    }

    fun release() {
        video.removeListener(listener)
        audio.removeListener(listener)
        audio.release()
    }
}
