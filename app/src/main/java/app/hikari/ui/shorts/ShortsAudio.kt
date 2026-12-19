@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)

package app.hikari.ui.shorts

import android.content.Context
import android.os.SystemClock
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.Timeline
import androidx.media3.common.TrackGroup
import androidx.media3.common.TrackSelectionOverride
import androidx.media3.common.Tracks
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.RenderersFactory
import androidx.media3.exoplayer.audio.AudioSink
import androidx.media3.exoplayer.audio.DefaultAudioSink
import androidx.media3.exoplayer.audio.ForwardingAudioSink
import androidx.media3.exoplayer.audio.MediaCodecAudioRenderer
import androidx.media3.exoplayer.mediacodec.MediaCodecSelector
import androidx.media3.exoplayer.source.MediaSource
import app.hikari.ui.player.SyncProbeFailure
import app.hikari.ui.player.SyncProbeIssue
import app.hikari.ui.player.probeIssue
import app.hikari.ui.player.hasOnlyProbeTrackSelected
import app.hikari.ui.player.uniqueProbeTrack
import io.github.anilbeesetti.nextlib.media3ext.ffdecoder.FfmpegAudioRenderer
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import java.nio.ByteBuffer
import java.nio.ByteOrder

private fun sampleBytes(encoding: Int) = when (encoding) {
    C.ENCODING_PCM_8BIT -> 1
    C.ENCODING_PCM_16BIT -> 2
    C.ENCODING_PCM_24BIT -> 3
    C.ENCODING_PCM_32BIT, C.ENCODING_PCM_FLOAT -> 4
    else -> 0
}

/** Convert decoded frames to Whisper's mono 16 kHz, carrying fractional frames across buffers. */
internal class CaptionPcm(durationMs: Long, private val syncProbe: Boolean = false) {
    private val pcm = FloatArray((durationMs * 16).toInt())
    private var size = 0
    private var phase = 0
    private var sum = 0f
    private var frames = 0
    private var padding = 0
    private var leadingPadding = 0
    private var interrupted = false
    val full get() = interrupted || size == pcm.size
    // Padding keeps requested time zero stable. Subtract it from evidence, not from the
    // array length: truncating the tail removed real samples and kept the invented ones.
    val actualSamples get() = size - padding
    val discontinuity get() = interrupted
    fun samples() = pcm.copyOf(if (syncProbe && actualSamples == 0) 0 else size)

    fun append(buffer: ByteBuffer, channels: Int, rate: Int, encoding: Int, positionUs: Long) {
        val frameBytes = channels * sampleBytes(encoding)
        require(channels in 1..32 && rate in 8000..384000 && frameBytes > 0)
        buffer.order(ByteOrder.LITTLE_ENDIAN)
        val first = positionUs.coerceIn(-86_400_000_000L, 86_400_000_000L) * 16 / 1000
        // Discard preroll. A jump to a different timestamp is not silence. Stop at the last
        // contiguous sample instead of filling the rest of the window with invented zeroes.
        // The first complete codec packet may start late in a correctly clipped VOD.
        // Keep its timestamp, not an earlier fictitious onset. Subsequent jumps stay stricter.
        val forwardTolerance = if (size == 0) 4_000 else 1_280 // 250 ms initial, 80 ms thereafter.
        if (syncProbe && (full || first > size + forwardTolerance || (size > 0 && first < size - 1_280))) {
            interrupted = true
            buffer.position(buffer.limit())
            return
        }
        if (first > size + 32) {
            val next = first.coerceAtMost(pcm.size.toLong()).toInt()
            if (syncProbe && size > 0 && padding - leadingPadding + next - size > 1_280) {
                interrupted = true // Do not fill a succession of holes with synthetic evidence.
                buffer.position(buffer.limit())
                return
            }
            if (size == 0) leadingPadding = next
            padding += next - size
            size = next
        }
        if (first < size - 32) {
            val skip = ((size - first) * rate / 16_000).coerceAtMost((buffer.remaining() / frameBytes).toLong())
            buffer.position(buffer.position() + skip.toInt() * frameBytes)
        }
        while (!full && buffer.remaining() >= frameBytes) {
            var mono = 0f
            repeat(channels) {
                mono += when (encoding) {
                    C.ENCODING_PCM_16BIT -> buffer.short / 32768f
                    C.ENCODING_PCM_FLOAT -> buffer.float
                    C.ENCODING_PCM_24BIT -> ((buffer.short.toInt() and 0xffff) or (buffer.get().toInt() shl 16)) / 8388608f
                    C.ENCODING_PCM_32BIT -> buffer.int / 2147483648f
                    else -> ((buffer.get().toInt() and 255) - 128) / 128f
                }
            }
            if (syncProbe && !mono.isFinite()) {
                interrupted = true
                break
            }
            sum += mono / channels
            frames++
            phase += 16_000
            while (phase >= rate && !full) {
                pcm[size++] = sum / frames
                phase -= rate
            }
            if (phase < 16_000) {
                sum = 0f
                frames = 0
            }
        }
        buffer.position(buffer.limit())
    }
}

/** Drain audio as fast as the source permits. No AudioTrack, video decoder or audio focus. */
private class CaptionSink(
    context: Context, private val pcm: CaptionPcm, private val startUs: Long,
    private val done: CompletableDeferred<Unit>, private val syncProbe: Boolean,
) :
    ForwardingAudioSink(DefaultAudioSink.Builder(context).build()) {
    private lateinit var format: Format
    private var offset = 0L
    private var position = AudioSink.CURRENT_POSITION_NOT_SET
    private var ended = false

    override fun supportsFormat(format: Format) = format.sampleMimeType == MimeTypes.AUDIO_RAW &&
        (format.pcmEncoding == C.ENCODING_PCM_16BIT || format.pcmEncoding == C.ENCODING_PCM_FLOAT ||
            (syncProbe && sampleBytes(format.pcmEncoding) != 0))
    override fun getFormatSupport(format: Format) = if (supportsFormat(format)) AudioSink.SINK_FORMAT_SUPPORTED_DIRECTLY
        else AudioSink.SINK_FORMAT_UNSUPPORTED
    override fun configure(config: AudioSink.AudioSinkConfig) {
        require(supportsFormat(config.format))
        format = config.format
    }
    override fun setOutputStreamOffsetUs(outputStreamOffsetUs: Long) { offset = outputStreamOffsetUs }
    override fun getCurrentPositionUs(sourceEnded: Boolean) = position
    override fun handleBuffer(buffer: ByteBuffer, presentationTimeUs: Long, encodedAccessUnitCount: Int): Boolean {
        position = presentationTimeUs
        pcm.append(buffer, format.channelCount, format.sampleRate, format.pcmEncoding,
            presentationTimeUs - offset - startUs)
        if (pcm.full) done.complete(Unit)
        return true
    }
    // Media3 waits for a ready sink to start its clock. The PCM consumer has no AudioTrack.
    override fun hasPendingData() = !ended && position != AudioSink.CURRENT_POSITION_NOT_SET
    override fun playToEndOfStream() {
        ended = true
        done.complete(Unit)
    }
    override fun isEnded() = ended
    override fun flush() {
        ended = false
        position = AudioSink.CURRENT_POSITION_NOT_SET
    }
}

/**
 * BaseRenderer adds the stream offset; the sink removes it to get period timestamps. Clipping
 * advances the window in that period without rebasing samples. Only a fixed episode timeline
 * (progressive MP4/MKV or HLS VOD) with the requested clip start has the expected origin.
 */
private fun Timeline.matchesSyncWindow(startMs: Long): Boolean {
    if (windowCount != 1 || periodCount != 1) return false
    val window = getWindow(0, Timeline.Window())
    return !window.isPlaceholder && !window.isLive && (startMs == 0L || window.isSeekable) &&
        window.positionInFirstPeriodUs == startMs * 1000
}

/** Only genuinely absent audio can justify retrying another carrier for the reference. */
internal fun Tracks.probeAudioIssue(requireUnique: Boolean = false): SyncProbeIssue? {
    if (!containsType(C.TRACK_TYPE_AUDIO)) return SyncProbeIssue.NO_TRACK
    if (!isTypeSupported(C.TRACK_TYPE_AUDIO)) return SyncProbeIssue.DECODE
    if (!requireUnique) return null
    val group = groups.singleOrNull { it.type == C.TRACK_TYPE_AUDIO }
    return if (group?.length == 1 && group.isTrackSelected(0)) null else SyncProbeIssue.TRACK_CHANGED
}

private class RetryProbeTrack(val selection: TrackSelectionOverride) : Exception()

internal suspend fun captionAudio(
    context: Context, source: MediaSource, startMs: Long, durationMs: Long, preferred: Format? = null,
    syncProbe: Boolean = false, reportProbeIssues: Boolean = false, requireUniqueAudio: Boolean = false,
    wanted: () -> Boolean = { true },
): FloatArray {
    // At most one reselection. Never mix PCM from different tracks or reset the I/O/time budget:
    // both attempts reuse the caller's bounded MediaSource and a single absolute deadline.
    val deadline = if (syncProbe) SystemClock.elapsedRealtime() + 4_000L else 0L
    var exact: TrackSelectionOverride? = null
    while (true) {
        try {
            return decodeCaptionAudio(context, source, startMs, durationMs, preferred, syncProbe,
                reportProbeIssues, requireUniqueAudio, wanted, deadline, exact)
        } catch (retry: RetryProbeTrack) {
            currentCoroutineContext().ensureActive()
            if (exact != null || !wanted() || SystemClock.elapsedRealtime() >= deadline) {
                if (reportProbeIssues) throw SyncProbeFailure(SyncProbeIssue.TIMEOUT)
                return FloatArray(0)
            }
            exact = retry.selection
        }
    }
}

private suspend fun decodeCaptionAudio(
    context: Context, source: MediaSource, startMs: Long, durationMs: Long, preferred: Format?,
    syncProbe: Boolean, reportProbeIssues: Boolean, requireUniqueAudio: Boolean, wanted: () -> Boolean,
    deadline: Long, exact: TrackSelectionOverride?,
): FloatArray {
    fun unavailable(issue: SyncProbeIssue): FloatArray {
        if (reportProbeIssues) throw SyncProbeFailure(issue)
        return FloatArray(0)
    }
    if (syncProbe && !wanted()) return unavailable(SyncProbeIssue.SOURCE)
    val pcm = CaptionPcm(durationMs, syncProbe)
    val done = CompletableDeferred<Unit>()
    val renderers = RenderersFactory { handler, _, audio, _, _ ->
        val sink = CaptionSink(context, pcm, startMs * 1000, done, syncProbe)
        arrayOf<androidx.media3.exoplayer.Renderer>(
            MediaCodecAudioRenderer(context, MediaCodecSelector.DEFAULT, true, handler, audio, sink),
            FfmpegAudioRenderer(handler, audio, sink),
        )
    }
    val player = ExoPlayer.Builder(context, renderers).apply {
        if (syncProbe) {
            // No playout buffer needed for a consumer that drains PCM as fast as it arrives.
            setLoadControl(DefaultLoadControl.Builder().setBufferDurationsMs(1_000, 2_000, 0, 0).build())
        }
    }.build()
    var readFailure: SyncProbeIssue? = null
    try {
        var failure: SyncProbeIssue? = null
        var provenTrack: TrackGroup? = null
        fun audioIssue(tracks: Tracks): SyncProbeIssue? {
            tracks.probeAudioIssue(requireUniqueAudio)?.let { return it }
            if (requireUniqueAudio) {
                val group = tracks.groups.single { it.type == C.TRACK_TYPE_AUDIO }.mediaTrackGroup
                if (provenTrack != null && provenTrack != group) return SyncProbeIssue.TRACK_CHANGED
                provenTrack = group
            }
            return null
        }
        player.trackSelectionParameters = player.trackSelectionParameters.buildUpon()
            .setPreferredAudioLanguage(preferred?.language ?: "ru")
            .apply {
                preferred?.label?.let { setPreferredAudioLabels(it) }
                // Lowest bitrate may select a different dub carrying the same language/label.
                if (syncProbe && preferred == null) setForceLowestBitrate(true)
                if (exact != null) setOverrideForType(exact)
            }.build()
        fun checkTrack(tracks: Tracks): RetryProbeTrack? {
            if (preferred == null || !syncProbe) return null
            val candidate = tracks.uniqueProbeTrack(preferred)
            if (candidate == null || !tracks.hasOnlyProbeTrackSelected(candidate)) {
                failure = SyncProbeIssue.TRACK_CHANGED
                if (exact == null && candidate != null) return RetryProbeTrack(candidate)
            }
            return null
        }
        player.addListener(object : Player.Listener {
            override fun onTracksChanged(tracks: Tracks) {
                if (!syncProbe || !tracks.isTypeSelected(C.TRACK_TYPE_AUDIO)) return
                if (requireUniqueAudio) {
                    audioIssue(tracks)?.let {
                        failure = it
                        done.complete(Unit)
                        return
                    }
                }
                if (preferred != null) {
                    val retry = checkTrack(tracks)
                    if (retry != null) done.completeExceptionally(retry)
                    else if (failure == SyncProbeIssue.TRACK_CHANGED) done.complete(Unit)
                }
            }
            override fun onPlaybackStateChanged(playbackState: Int) {
                if (syncProbe && playbackState == Player.STATE_READY) {
                    audioIssue(player.currentTracks)?.let {
                        failure = it
                        done.complete(Unit)
                    }
                } else if (playbackState == Player.STATE_ENDED) done.complete(Unit)
            }
            override fun onPlayerError(error: PlaybackException) {
                if (syncProbe) {
                    val fallback = when (error.errorCode) {
                        PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_TIMEOUT -> SyncProbeIssue.TIMEOUT
                        PlaybackException.ERROR_CODE_IO_READ_POSITION_OUT_OF_RANGE -> SyncProbeIssue.NOT_SEEKABLE
                        in PlaybackException.ERROR_CODE_IO_UNSPECIFIED..PlaybackException.ERROR_CODE_IO_READ_POSITION_OUT_OF_RANGE -> SyncProbeIssue.SOURCE
                        else -> SyncProbeIssue.DECODE
                    }
                    failure = error.probeIssue(fallback)
                    done.complete(Unit)
                } else done.completeExceptionally(error)
            }
        })
        // A VOD playlist may declare EXT-X-START; sync must start at zero *within the clip*.
        if (syncProbe) player.setMediaSource(source, 0L) else player.setMediaSource(source)
        player.prepare()
        player.play()
        suspend fun drain() {
            while (withTimeoutOrNull(250) { done.await() } == null) {
                if (!wanted()) return
            }
        }
        if (syncProbe) {
            // A local timeout can still leave useful contiguous PCM. Never mask parent cancellation.
            val finished = withTimeoutOrNull((deadline - SystemClock.elapsedRealtime()).coerceAtLeast(0L)) { drain(); true } ?: false
            currentCoroutineContext().ensureActive()
            if (!wanted()) return unavailable(SyncProbeIssue.SOURCE)
            readFailure = failure ?: if (!finished) SyncProbeIssue.TIMEOUT else null
            // A partial window is useful only when its time origin and donor identity are verified.
            if (!player.currentTimeline.matchesSyncWindow(startMs)) {
                // No-carrier fallback requires absence on a verified timeline, not a bad seek.
                return unavailable(readFailure?.takeUnless { it == SyncProbeIssue.NO_TRACK } ?: SyncProbeIssue.NOT_SEEKABLE)
            }
            if (failure == SyncProbeIssue.NO_TRACK) return unavailable(SyncProbeIssue.NO_TRACK)
            if (requireUniqueAudio) audioIssue(player.currentTracks)?.let { return unavailable(readFailure ?: it) }
            checkTrack(player.currentTracks)?.let { throw it }
            if (failure == SyncProbeIssue.TRACK_CHANGED) return unavailable(readFailure ?: SyncProbeIssue.TRACK_CHANGED)
        } else {
            withTimeout(35_000) { drain() }
        }
    } finally {
        player.release()
    }
    // release() has joined the renderer: inspect length and copy PCM only after the sink is idle.
    if (syncProbe && reportProbeIssues && pcm.actualSamples < 48_000) {
        return unavailable(readFailure ?: if (pcm.discontinuity) SyncProbeIssue.NOT_SEEKABLE else SyncProbeIssue.SHORT)
    }
    return pcm.samples()
}
