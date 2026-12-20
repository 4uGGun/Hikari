@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)

package app.hikari.ui.player

import androidx.media3.common.C
import androidx.media3.common.Player
import kotlin.math.abs

/** Video owns transport, audio focus and the clock. The second player never drives the first. */
internal class IncluderAudio(private var video: Player, val audio: Player, var offsetMs: Long) {
    // Runtime overlay only: never mutates the manual or saved absolute offset.
    private data class Overlay(val id: Long,val value:Long,val valid:(Long)->Boolean)
    private var overlay:Overlay?=null
    private var previousEffective:Long?=null
    fun installVerified(id:Long,value:Long,valid:(Long)->Boolean):Boolean {
        if(overlay!=null||!valid(video.currentPosition))return false
        overlay=Overlay(id,value,valid);follow(true);return true
    }
    fun clearVerified(id:Long){
        if(overlay?.id!=id)return
        overlay=null;follow(true)
    }
    private fun effective(position:Long):Long{
        val candidate=overlay?:return offsetMs
        if(candidate.valid(position))return candidate.value
        overlay=null
        return offsetMs
    }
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
        val position=video.currentPosition
        val activeOffset=effective(position)
        val changed=previousEffective!=null && previousEffective!=activeOffset
        previousEffective=activeOffset
        val target = position + activeOffset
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
        val reposition = changed || seek || (waitingForStart && target > 0)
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

    /** Rebind only the picture renderer after a GPU failure; retain donor source, track and clock offset. */
    internal fun rebindVideo(replacement: Player) {
        if (video === replacement) return
        video.removeListener(listener)
        video = replacement
        video.addListener(listener)
        audio.volume = replacement.volume
        audio.playbackParameters = replacement.playbackParameters
        follow()
    }

    fun release() {
        overlay=null
        video.removeListener(listener)
        audio.removeListener(listener)
        audio.release()
    }
}
