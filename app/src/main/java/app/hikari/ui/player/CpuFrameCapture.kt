@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)

package app.hikari.ui.player

import android.content.Context
import android.graphics.ImageFormat
import android.media.Image
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaCodecList
import android.media.MediaFormat
import android.os.SystemClock
import androidx.media3.common.C
import androidx.media3.common.ColorInfo
import androidx.media3.common.Format
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.PlaybackException
import androidx.media3.common.PlaybackParameters
import androidx.media3.common.Player
import androidx.media3.common.Timeline
import androidx.media3.common.Tracks
import androidx.media3.common.util.CodecSpecificDataUtil
import androidx.media3.decoder.DecoderInputBuffer
import androidx.media3.exoplayer.BaseRenderer
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.MediaClock
import androidx.media3.exoplayer.RendererCapabilities
import androidx.media3.exoplayer.RenderersFactory
import androidx.media3.exoplayer.SeekParameters
import androidx.media3.exoplayer.source.MediaSource
import androidx.media3.exoplayer.trackselection.DefaultTrackSelector
import app.hikari.util.Diag
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withTimeoutOrNull
import java.io.IOException
import java.nio.ByteBuffer

/** Clear and finite. AVC remains the normal path; only explicit paused sparse capture
 * can opt into a verified 8-bit Main HEVC input. No Surface/GL fallback. */
internal suspend fun captureCpuSyncFrames(
    context: Context,
    factory: MediaSource.Factory,
    item: MediaItem,
    originMs: Long,
    startMs: Long,
    plan: SyncFrameCapturePlan,
    deadlineMs: Long,
    onOpeningDetails: ((List<VideoFrame>) -> Unit)? = null,
    identifyUnsupportedOpening: Boolean = false,
    shadow:hikari.syncnet.bg.ShadowGuard?=null,
    decodeStartMs: Long = startMs,
    closeAuxiliaryTransport: (() -> Unit)? = null,
    requiredVideoHeight: Int? = null,
): List<VideoFrame> {
    if (!plan.canStartAt(startMs) || decodeStartMs !in originMs..startMs ||
        decodeStartMs < plan.decodeStartMs(startMs, MAX_SPARSE_PREROLL_MS))
        throw SyncProbeFailure(SyncProbeIssue.NOT_SEEKABLE)
    if (plan.shadowMode != null && shadow == null ||
        plan.sequentialDonor && shadow?.policy?.requiresExplicitPause != true
    ) throw SyncProbeFailure(SyncProbeIssue.BUDGET)
    shadow?.check()
    if (item.localConfiguration?.drmConfiguration != null) throw SyncProbeFailure(SyncProbeIssue.DECODE)
    val result = CompletableDeferred<List<VideoFrame>>()
    val samples = CpuFrameSampling(startMs, plan, retainDetails = onOpeningDetails != null)
    val packetLimit = when {
        // At most the same allowance used by the four independently capped donor fragments.
        plan.sequentialDonor -> 4 * 2_560
        plan.extendedOpening || plan.shadowMode != null -> 2_560
        else -> 1_600
    }
    val paced = if (plan.sequentialDonor) SequentialFrameClock() else null
    val allowHevcMain = plan.shadowMode == ShadowFrameMode.SPARSE && shadow?.policy?.requiresExplicitPause == true
    val renderer = CpuFrameRenderer(originMs, samples, deadlineMs, result, packetLimit, shadow,
        allowHevcMain, requiredVideoHeight, paced)

    val beganMs = SystemClock.elapsedRealtime()
    val timeout = deadlineMs - beganMs
    val bufferedWindowMs = (plan.windowMs + (startMs - decodeStartMs)).toInt()
    if (timeout <= 0) throw SyncProbeFailure(SyncProbeIssue.TIMEOUT)
    val loadControl = DefaultLoadControl.Builder()
        .setBufferDurationsMs(
            if (paced != null) 4_000 else bufferedWindowMs,
            if (paced != null) 12_000 else bufferedWindowMs, 0, 0,
        )
        .setPrioritizeTimeOverSizeThresholds(paced == null)
        .apply { if (paced != null) setBackBuffer(0, false).setTargetBufferBytes(12 * 1024 * 1024) }
        .build()
    val player = ExoPlayer.Builder(context, RenderersFactory { _, _, _, _, _ -> arrayOf(renderer) })
        .apply { if (shadow != null || android.os.Looper.myLooper() != android.os.Looper.getMainLooper())
            setLooper(requireNotNull(android.os.Looper.myLooper()))
        }
        .setMediaSourceFactory(factory)
        .setTrackSelector(DefaultTrackSelector(context).apply {
            val params = buildUponParameters().setForceLowestBitrate(true)
            if (requiredVideoHeight != null) params.setMinVideoSize(0, requiredVideoHeight)
                .setMaxVideoSize(Int.MAX_VALUE, requiredVideoHeight)
                .setExceedVideoConstraintsIfNecessary(false)
                .setExceedRendererCapabilitiesIfNecessary(false)
            setParameters(params)
        })
        // Short legacy reads can buffer the complete clip. The long donor releases old
        // compressed segments behind its decoder-driven clock; don't queue a 130-second clip in RAM.
        .setLoadControl(loadControl)
        .setReleaseTimeoutMs(150)
        .build()
    val frames = try {
        player.setSeekParameters(SeekParameters.EXACT)
        player.addListener(object : Player.Listener {
            override fun onPlayerError(error: PlaybackException) { result.completeExceptionally(error) }
            override fun onPlaybackStateChanged(state: Int) {
                if (state == Player.STATE_ENDED) result.complete(samples.endOfStream())
            }
            override fun onTracksChanged(tracks: Tracks) {
                if (!tracks.isEmpty && !tracks.isTypeSelected(C.TRACK_TYPE_VIDEO)) {
                    val timeline = player.currentTimeline
                    // A distinct marker only for a known, clear, unsupported video shape
                    // on a confirmed finite timeline, before any accepted observations.
                    val window = if (identifyUnsupportedOpening && !player.isPlayingAd &&
                        timeline.windowCount == 1 && timeline.periodCount == 1 && samples.frames().isEmpty()
                    ) timeline.getWindow(0, Timeline.Window()) else null
                    val unsupported = window != null && !window.isPlaceholder && window.isSeekable &&
                        !window.isLive && !window.isDynamic && tracks.onlyUnsupportedClearOpeningVideo()
                    result.completeExceptionally(
                        if (unsupported) CpuOpeningFormatUnsupported() else SyncProbeFailure(
                            when {
                                requiredVideoHeight != null && tracks.hasOnlyOtherVideoHeights(requiredVideoHeight) ->
                                    SyncProbeIssue.VIDEO_RENDITION
                                allowHevcMain && tracks.hasHevcVideo() -> SyncProbeIssue.HEVC_UNSUPPORTED
                                else -> SyncProbeIssue.NO_TRACK
                            },
                        ),
                    )
                }
            }
        })
        if (paced != null) {
            // No audio/surface or foreground player here. This lets Media3 discard packets
            // already consumed. The renderer gates clock advancement by actual decoder PTS.
            player.playWhenReady = true
        }
        player.setMediaItem(item, decodeStartMs - originMs)
        player.prepare()
        withTimeoutOrNull((deadlineMs - SystemClock.elapsedRealtime()).coerceAtLeast(1)) {
            result.await()
        } ?: throw SyncProbeFailure(SyncProbeIssue.TIMEOUT)
    } catch (e: CancellationException) {
        throw e
    } catch (e: CpuFramePacketLimit) {
        Diag.i("Player", "Opening CPU frames: packet cap; frames=" + samples.frames().size)
        throw SyncProbeFailure(SyncProbeIssue.BUDGET)
    } catch (e: Exception) {
        val issue = e.probeIssue(SyncProbeIssue.DECODE)
        val frames = samples.frames()
        if (plan.shadowMode != null) {
            val now = SystemClock.elapsedRealtime()
            val timeoutKind = e.syncProbeTimeoutKind()
            val first = samples.firstDecodedPtsUs
            val elapsed = now - beganMs
            val remaining = deadlineMs - now
            Diag.i("Player", "Wide CPU read failed: mode=${plan.shadowMode}, issue=$issue, " +
                "timeoutKind=$timeoutKind, playerCode=${(e as? PlaybackException)?.errorCode}, " +
                "elapsedMs=$elapsed, remainingMs=$remaining, firstDecodedUs=$first, kept=${frames.size}")
            if (issue == SyncProbeIssue.TIMEOUT && timeoutKind.isEarlyEmptyTransportTimeout(
                    plan.shadowMode, shadow?.policy?.retryOnlyTransientStops == true, elapsed, remaining, first != null,
                )
            ) {
                currentCoroutineContext().ensureActive()
                shadow?.check()
                throw SyncProbeFailure(SyncProbeIssue.TIMEOUT, earlyEmptyTransportTimeout = true)
            }
        } else if (issue == SyncProbeIssue.BUDGET || issue == SyncProbeIssue.TIMEOUT) {
            Diag.i("Player", "Opening CPU frames: read " + issue.name + "; frames=" + frames.size)
        }
        // Prefix is only valid when we stopped for the read budget/deadline. Never keep
        // frames from a source with unconfirmed range, clock, protection or decoding.
        if (plan.shadowMode != null || !usableCpuFramePrefix(issue, frames.size)) throw e
        frames
    } finally {
        result.cancel()
        // Stop an admitted long network read before releasing its private Media3 loader.
        closeAuxiliaryTransport?.invoke()
        player.release()
        if (plan.shadowMode == ShadowFrameMode.SPARSE) {
            val rows = samples.frames()
            Diag.i("Player", "Wide sparse capture: seekMs=$decodeStartMs, requestedMs=$startMs, " +
                "endMs=${startMs + plan.windowMs}, firstDecodedUs=${samples.firstDecodedPtsUs}, " +
                "firstKeptMs=${rows.firstOrNull()?.timeMs}, lastKeptMs=${rows.lastOrNull()?.timeMs}, " +
                "count=${rows.size}, elapsedMs=${SystemClock.elapsedRealtime() - beganMs}")
        }
    }
    if (plan.shadowMode == ShadowFrameMode.DENSE && !usableNativeDenseFrames(startMs, plan.windowMs, frames)) {
        throw SyncProbeFailure(SyncProbeIssue.SHORT)
    }
    shadow?.check()
    if (frames.size >= 4) samples.openingDetails()?.let { onOpeningDetails?.invoke(it) }
    return frames
}

internal fun usableCpuFramePrefix(issue: SyncProbeIssue, count: Int) =
    count >= 4 && (issue == SyncProbeIssue.BUDGET || issue == SyncProbeIssue.TIMEOUT)

/** Distinct from missing/encrypted tracks, generic decoder failures and transport errors. */
internal class CpuOpeningFormatUnsupported : Exception()

internal fun Tracks.onlyUnsupportedClearOpeningVideo(): Boolean {
    var sawVideo = false
    for (group in groups) for (i in 0 until group.length) {
        val format = group.getTrackFormat(i)
        if (format.drmInitData != null || format.cryptoType != C.CRYPTO_TYPE_NONE) return false
        if (group.type != C.TRACK_TYPE_VIDEO) continue
        val mime = format.sampleMimeType ?: return false
        if (!MimeTypes.isVideo(mime) || mime == MimeTypes.VIDEO_UNKNOWN) return false
        val knownUnsupported = mime != MimeTypes.VIDEO_H264 || format.rotationDegrees != 0 ||
            format.width > 1920 || format.height > 1920 ||
            format.width.toLong() * format.height > MAX_CPU_FRAME_PIXELS
        if (!knownUnsupported) return false
        sawVideo = true
    }
    return sawVideo
}

private fun Tracks.hasOnlyOtherVideoHeights(required: Int): Boolean {
    val heights = groups.filter { it.type == C.TRACK_TYPE_VIDEO }.flatMap { group ->
        (0 until group.length).map { group.getTrackFormat(it).height }
    }
    return heights.isNotEmpty() && heights.all { it > 0 && it != required }
}

private fun Tracks.hasHevcVideo(): Boolean = groups.any { group ->
    group.type == C.TRACK_TYPE_VIDEO && (0 until group.length).any {
        group.getTrackFormat(it).sampleMimeType == MimeTypes.VIDEO_H265
    }
}

/** Media3 parses the published HEVC codec profile. Unknown, HDR and Main10 never
 * enter the 8-bit-only CPU sampler. The actual output image is checked separately. */
internal fun fastSyncHevcMainFormat(format: Format, allowHevcMain: Boolean): Boolean {
    if (!allowHevcMain || format.sampleMimeType != MimeTypes.VIDEO_H265 || format.codecs.isNullOrEmpty() ||
        format.drmInitData != null || format.cryptoType != C.CRYPTO_TYPE_NONE ||
        format.width !in 1..1920 || format.height !in 1..1920 ||
        format.width.toLong() * format.height > MAX_CPU_FRAME_PIXELS || format.rotationDegrees != 0 ||
        format.initializationData.isEmpty() || format.initializationData.size > 4 ||
        format.initializationData.any { it.isEmpty() || it.size > 65_536 }
    ) return false
    val color = format.colorInfo
    if (ColorInfo.isTransferHdr(color) || color?.hdrStaticInfo != null ||
        color?.lumaBitdepth?.let { it != Format.NO_VALUE && it != 8 } == true ||
        color?.chromaBitdepth?.let { it != Format.NO_VALUE && it != 8 } == true
    ) return false
    return CodecSpecificDataUtil.getMediaCodecProfileAndLevel(format)?.profile ==
        MediaCodecInfo.CodecProfileLevel.HEVCProfileMain
}

private class CpuFramePacketLimit : IOException()

private const val MAX_CPU_FRAME_PIXELS = 1920L * 1080L

/** Decode consecutive samples, but copy pixels only at the requested opening timestamps. */
private class CpuFrameRenderer(
    private val originMs: Long,
    private val samples: CpuFrameSampling,
    private val deadlineMs: Long,
    private val result: CompletableDeferred<List<VideoFrame>>,
    private val mediaFrameLimit: Int,
    private val shadow:hikari.syncnet.bg.ShadowGuard?=null,
    private val allowHevcMain: Boolean = false,
    private val requiredVideoHeight: Int? = null,
    private val sequentialClock: SequentialFrameClock? = null,
) : BaseRenderer(C.TRACK_TYPE_VIDEO) {
    private val period = Timeline.Period()
    private val window = Timeline.Window()
    private val scratch = DecoderInputBuffer(DecoderInputBuffer.BUFFER_REPLACEMENT_MODE_DISABLED).apply {
        data = ByteBuffer.allocateDirect(2 * 1024 * 1024)
    }
    private val output = MediaCodec.BufferInfo()
    private var codec: MediaCodec? = null
    private var inputFormat: Format? = null
    private var pendingSample = false
    private var inputEnded = false
    private var fedKeyFrame = false
    private var mediaFrames = 0

    override fun getName() = "HikariCpuFrameProbe"
    override fun getMediaClock(): MediaClock? = sequentialClock
    override fun isReady() = result.isCompleted || sequentialClock?.ready == true
    override fun isEnded() = result.isCompleted

    override fun supportsFormat(format: Format): Int = RendererCapabilities.create(when {
        format.drmInitData != null || format.cryptoType != C.CRYPTO_TYPE_NONE -> C.FORMAT_UNSUPPORTED_DRM
        !matchesCaptureHeight(format.height, requiredVideoHeight) -> C.FORMAT_UNSUPPORTED_SUBTYPE
        format.sampleMimeType == MimeTypes.VIDEO_H265 && allowHevcMain ->
            if (fastSyncHevcMainFormat(format, true)) C.FORMAT_HANDLED else C.FORMAT_UNSUPPORTED_SUBTYPE
        format.sampleMimeType != MimeTypes.VIDEO_H264 -> C.FORMAT_UNSUPPORTED_TYPE
        format.width > 1920 || format.height > 1920 ||
            format.width.toLong() * format.height > MAX_CPU_FRAME_PIXELS || format.rotationDegrees != 0 -> C.FORMAT_UNSUPPORTED_SUBTYPE
        else -> C.FORMAT_HANDLED
    })

    override fun onPositionReset(positionUs: Long, joining: Boolean, sampleStreamIsResetToKeyFrame: Boolean) {
        if (mediaFrames != 0) result.completeExceptionally(SyncProbeFailure(SyncProbeIssue.NOT_SEEKABLE))
        sequentialClock?.reset(positionUs)
        discardCodec()
    }

    override fun onDisabled() { discardCodec() }
    override fun onRelease() { discardCodec() }

    override fun render(positionUs: Long, elapsedRealtimeUs: Long) {
        if (result.isCompleted) return
        try {
            val timeline = timeline
            val periodId = mediaPeriodId ?: return
            val index = timeline.getIndexOfPeriod(periodId.periodUid)
            if (index == C.INDEX_UNSET) return
            timeline.getPeriod(index, period)
            timeline.getWindow(period.windowIndex, window)
            if (window.isPlaceholder) return
            if (periodId.isAd || timeline.periodCount != 1 || window.isLive || window.isDynamic || !window.isSeekable) {
                throw SyncProbeFailure(SyncProbeIssue.NOT_SEEKABLE)
            }
            repeat(24) {
                if (result.isCompleted) return
                if (SystemClock.elapsedRealtime() >= deadlineMs) throw SyncProbeFailure(SyncProbeIssue.TIMEOUT)
                // This is the independent Exo renderer thread, never the active player's thread.
                shadow?.yieldIfNeeded()
                val advancedOutput = drain()
                val advancedInput = feed()
                if (!advancedOutput && !advancedInput) return
            }
        } catch (e: Exception) {
            result.completeExceptionally(e)
        }
    }

    private fun feed(): Boolean {
        if (inputEnded || result.isCompleted) return false
        if (!pendingSample) {
            scratch.clear()
            val holder = getFormatHolder()
            when (readSource(holder, scratch, 0)) {
                C.RESULT_FORMAT_READ -> {
                    val format = checkNotNull(holder.format)
                    val hevc = format.sampleMimeType == MimeTypes.VIDEO_H265
                    if (!matchesCaptureHeight(format.height, requiredVideoHeight, preparing = false))
                        throw SyncProbeFailure(SyncProbeIssue.VIDEO_RENDITION)
                    val supported = if (hevc) fastSyncHevcMainFormat(format, allowHevcMain) else format.cpuFrameSupported()
                    if (holder.drmSession != null || !supported) {
                        throw SyncProbeFailure(if (hevc && allowHevcMain) SyncProbeIssue.HEVC_UNSUPPORTED else SyncProbeIssue.DECODE)
                    }
                    val prior = inputFormat
                    if (prior != null) {
                        // Reject a rendition/CSD change instead of continuing with mismatched pictures.
                        if (prior != format) throw SyncProbeFailure(SyncProbeIssue.DECODE)
                    } else {
                        inputFormat = format
                        val mediaFormat = MediaFormat.createVideoFormat(
                            if (hevc) MimeTypes.VIDEO_H265 else MimeTypes.VIDEO_H264, format.width, format.height,
                        )
                        mediaFormat.setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420Flexible)
                        format.initializationData.forEachIndexed { index, bytes ->
                            mediaFormat.setByteBuffer("csd-$index", ByteBuffer.wrap(bytes))
                        }
                        if (hevc) startHevcMain(mediaFormat) else {
                            // Keep AVC exactly on its existing decoder/configuration path.
                            val configured = MediaCodec.createDecoderByType(MimeTypes.VIDEO_H264)
                            codec = configured
                            configured.configure(mediaFormat, null, null, 0)
                            configured.start()
                        }
                        if (shadow != null) Diag.i("Player", "Wide decoder input: width=" + format.width +
                            ", height=" + format.height + ", averageBitrate=" + format.averageBitrate +
                            ", peakBitrate=" + format.peakBitrate)
                    }
                    return true
                }
                C.RESULT_BUFFER_READ -> {
                    if (scratch.isEncrypted) throw SyncProbeFailure(SyncProbeIssue.DECODE)
                    if (!scratch.isEndOfStream && !fedKeyFrame && !scratch.isKeyFrame) return true
                    scratch.flip()
                    pendingSample = true
                }
                else -> return false
            }
        }
        val decoder = codec ?: run {
            result.complete(samples.frames())
            return true
        }
        val index = decoder.dequeueInputBuffer(0)
        if (index < 0) return false
        if (scratch.isEndOfStream) {
            decoder.queueInputBuffer(index, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
            inputEnded = true
        } else {
            if (++mediaFrames > mediaFrameLimit) throw CpuFramePacketLimit()
            val payload = checkNotNull(scratch.data)
            val size = payload.remaining()
            val input = checkNotNull(decoder.getInputBuffer(index)).apply { clear() }
            if (size > input.remaining()) throw SyncProbeFailure(SyncProbeIssue.DECODE)
            input.put(payload)
            // BaseRenderer already added streamOffsetUs. Preserve this PTS through decoding.
            decoder.queueInputBuffer(index, 0, size, scratch.timeUs, 0)
            fedKeyFrame = true
        }
        pendingSample = false
        return true
    }

    private fun startHevcMain(format: MediaFormat) {
        try {
            format.setInteger(MediaFormat.KEY_PROFILE, MediaCodecInfo.CodecProfileLevel.HEVCProfileMain)
            val name = MediaCodecList(MediaCodecList.REGULAR_CODECS).findDecoderForFormat(format)
                ?: throw SyncProbeFailure(SyncProbeIssue.HEVC_UNSUPPORTED)
            val selected = MediaCodec.createByCodecName(name)
            codec = selected
            selected.configure(format, null, null, 0)
            selected.start()
            Diag.i("Player", "Fast sync HEVC Main: decoder=$name")
        } catch (_: Exception) {
            // Do not reopen an alternate decoder/player or spend another seek on a guessed format.
            throw SyncProbeFailure(SyncProbeIssue.HEVC_UNSUPPORTED)
        }
    }

    private fun drain(): Boolean {
        val decoder = codec ?: return false
        val index = decoder.dequeueOutputBuffer(output, 0)
        if (index < 0) return index == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED
        try {
            if (output.size > 0) {
                shadow?.decoded()
                val ptsUs = cpuAbsolutePtsUs(output.presentationTimeUs, streamOffsetUs, period.positionInWindowUs, originMs)
                    ?: throw SyncProbeFailure(SyncProbeIssue.NOT_SEEKABLE)
                samples.offer(ptsUs) {
                    if (inputFormat?.sampleMimeType == MimeTypes.VIDEO_H265) {
                        val image = try { decoder.getOutputImage(index) } catch (_: RuntimeException) { null }
                            ?: throw SyncProbeFailure(SyncProbeIssue.HEVC_UNSUPPORTED)
                        image.use {
                            if (it.format != ImageFormat.YUV_420_888)
                                throw SyncProbeFailure(SyncProbeIssue.HEVC_UNSUPPORTED)
                            it.syncLuma(samples.side)
                        }
                    } else checkNotNull(decoder.getOutputImage(index)).use { it.syncLuma(samples.side) }
                }
                sequentialClock?.decoded(output.presentationTimeUs)
            }
            if (output.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) {
                result.complete(samples.endOfStream())
            } else if (samples.complete) {
                result.complete(samples.frames())
            }
        } finally {
            decoder.releaseOutputBuffer(index, false)
        }
        return true
    }

    private fun discardCodec() {
        val active = codec
        codec = null
        pendingSample = false
        inputEnded = false
        fedKeyFrame = false
        inputFormat = null
        active?.release()
    }

    private fun Format.cpuFrameSupported() =
        sampleMimeType == MimeTypes.VIDEO_H264 && drmInitData == null && cryptoType == C.CRYPTO_TYPE_NONE &&
            width in 1..1920 && height in 1..1920 && width.toLong() * height <= MAX_CPU_FRAME_PIXELS &&
            rotationDegrees == 0 &&
            initializationData.size <= 4 && initializationData.all { it.size <= 65_536 }
}

/**
 * Only the auxiliary Media3 Playback thread uses this state. Its clock can run ahead far
 * enough to retire already decoded input, but not up to compressed packets we still need.
 * This intentionally has no authority over the decoder/output sampling PTS or user's player.
 */
internal class SequentialFrameClock : MediaClock {
    companion object { const val KEEP_BEHIND_US = 400_000L }

    private var originUs: Long = C.TIME_UNSET
    private var decodedThroughUs: Long = C.TIME_UNSET
    val ready: Boolean get() = originUs != C.TIME_UNSET && decodedThroughUs >= originUs

    override fun getPositionUs(): Long =
        if (ready) maxOf(originUs, decodedThroughUs - KEEP_BEHIND_US) else originUs.coerceAtLeast(0L)

    // This clock advances with decoded packets, never with Android wall time/speed.
    override fun getPlaybackParameters() = PlaybackParameters.DEFAULT
    override fun setPlaybackParameters(playbackParameters: PlaybackParameters) = Unit

    fun decoded(ptsUs: Long) {
        if (ptsUs >= 0L && ptsUs > decodedThroughUs) decodedThroughUs = ptsUs
    }

    fun reset(rendererPositionUs: Long) {
        originUs = rendererPositionUs.takeIf { it >= 0L } ?: C.TIME_UNSET
        decodedThroughUs = C.TIME_UNSET
    }
}

/** Manifest metadata can be unknown ahead of reading its selected variant. Before decoding
 * its first packet, the actual dimensions must confirm the known selection. */
internal fun matchesCaptureHeight(actual: Int, required: Int?, preparing: Boolean = true): Boolean =
    required == null || actual == required || preparing && actual == Format.NO_VALUE

/** Window coordinates, not render scheduling time. Checked before any timestamp is trusted. */
internal fun cpuAbsolutePtsUs(rendererPtsUs: Long, streamOffsetUs: Long, periodInWindowUs: Long, originMs: Long): Long? =
    try {
        if (streamOffsetUs == C.TIME_UNSET || periodInWindowUs == C.TIME_UNSET ||
            rendererPtsUs == C.TIME_UNSET || originMs < 0
        ) null else Math.addExact(
            Math.addExact(Math.subtractExact(rendererPtsUs, streamOffsetUs), periodInWindowUs),
            Math.multiplyExact(originMs, 1_000L),
        )
    } catch (_: ArithmeticException) { null }

/**
 * Cache a fine grid only during the existing sequential coarse decode of an allowed opening window.
 * Detail retention never extends the configured window, byte budget or wall clock deadline.
 */
internal class CpuFrameSampling(startMs: Long, plan: SyncFrameCapturePlan, retainDetails: Boolean) {
    val side = plan.shadowMode?.side ?: 32
    @Volatile var firstDecodedPtsUs: Long? = null
        private set
    private val coarse = CpuFrameTargets(startMs, plan)
    private val detail = if (retainDetails && plan.canRetainOpeningDetails(startMs)) {
        CpuFrameTargets(startMs, plan, stepMs = SYNC_FRAME_STEP_MS)
    } else null

    private val waitForEndOfOpening = plan.extendedOpening
    private val checkSparseTimeline = plan.shadowMode == ShadowFrameMode.SPARSE
    private var latestSparseOutputUs: Long? = null
    val complete @Synchronized get() = coarse.complete && (!waitForEndOfOpening || detail?.complete != false)
    @Synchronized fun frames() = coarse.frames()
    @Synchronized fun openingDetails() = detail?.frames()
    @Synchronized fun endOfStream() = coarse.endOfStream()

    @Synchronized fun offer(ptsUs: Long, luma: () -> ByteArray) {
        if (firstDecodedPtsUs == null) firstDecodedPtsUs = ptsUs
        if (checkSparseTimeline && ptsUs >= 0L) {
            val latest = latestSparseOutputUs
            if (latest != null && ptsUs <= latest) {
                // A duplicate or brief decoder reorder is not extra evidence. A genuine
                // decoder clock reset must not be hidden by dropping the regressed samples.
                if (latest - ptsUs > 150_000L) throw SyncProbeFailure(SyncProbeIssue.NOT_SEEKABLE)
                return
            }
            latestSparseOutputUs = ptsUs
        }
        var pixels: ByteArray? = null
        fun getLuma(): ByteArray = pixels ?: luma().also { pixels = it }
        coarse.offer(ptsUs, ::getLuma)
        detail?.offer(ptsUs, ::getLuma)
    }
}

/** Skip missing targets; never invent their PTS or turn one decoder output into multiple samples. */
internal class CpuFrameTargets(startMs: Long, plan: SyncFrameCapturePlan, stepMs: Long = plan.stepMs) {
    init { require(stepMs == plan.stepMs || (plan.canRetainOpeningDetails(startMs) && stepMs == SYNC_FRAME_STEP_MS)) }
    private val timestamps = (0L until plan.windowMs step stepMs).map { startMs + it }
    private val endExclusiveMs = if (plan.lateOpening || plan.shadowMode != null) startMs + plan.windowMs else null
    private val side = plan.shadowMode?.side ?: 32
    private val sparse = plan.shadowMode == ShadowFrameMode.SPARSE
    private var before: VideoFrame? = null
    // At 25 Hz don't let a 100-ms-late output satisfy a stale target. Every output votes at most once.
    private val toleranceUs = when (plan.shadowMode) {
        ShadowFrameMode.DENSE -> stepMs * 1_000L - 1L
        ShadowFrameMode.SPARSE -> 150_000L
        else -> 100_000L
    }
    private var next = 0
    private val observations = mutableListOf<VideoFrame>()
    val complete @Synchronized get() = next == timestamps.size
    @Synchronized fun frames() = observations.toList()

    @Synchronized fun offer(ptsUs: Long, luma: () -> ByteArray) {
        if (ptsUs < 0L) return
        val ms = ptsUs / 1_000L
        if (endExclusiveMs?.let { ms >= it } == true) {
            finishSparseTarget()
            next = timestamps.size
            return
        }
        while (!complete && ptsUs - timestamps[next] * 1_000L > toleranceUs) {
            finishSparseTarget()
            next++
        }
        if (complete || ms <= (observations.lastOrNull()?.timeMs ?: -1L)) return
        val q = timestamps[next]
        if (ptsUs < q * 1_000L) {
            // An output image is invalid after its codec buffer is released. Save real pixels
            // now, but prefer an on/after-target output until the allowed post interval passes.
            if (sparse && ms >= timestamps.first() && q * 1_000L - ptsUs <= toleranceUs) {
                val prior = before
                // At most two auxiliary thumbnails per target: an early reserve, then one
                // within a frame of 25-fps media. Normal post selection is unchanged.
                if (prior == null || (q - prior.timeMs > 40L && q - ms <= 40L)) {
                    before = VideoFrame(ms, luma(), side, side, requestedTimeMs = q)
                }
            }
            return
        }
        before = null
        observations += VideoFrame(ms, luma(), side, side, requestedTimeMs = q)
        next++
    }

    /** Caller has passed the post interval, reached the clip boundary, or drained actual EOS. */
    private fun finishSparseTarget() {
        before?.let { observations += it }
        before = null
    }

    @Synchronized fun endOfStream(): List<VideoFrame> {
        if (sparse) {
            finishSparseTarget()
            next = timestamps.size
        }
        return frames()
    }
}

/** Native decoder outputs only. A 100-ms cache cannot be relabelled dense or interpolated to pass. */
internal fun usableNativeDenseFrames(startMs: Long, windowMs: Long, rows: List<VideoFrame>): Boolean {
    if (windowMs !in 1_000L..ShadowFrameMode.DENSE.maxWindow || startMs < 0 ||
        startMs > Long.MAX_VALUE / 1_000L - windowMs) return false
    val end = startMs + windowMs
    val step = ShadowFrameMode.DENSE.step
    val requested = ((windowMs + step - 1) / step).toInt()
    if (rows.size !in (requested * 3 + 3) / 4..requested ||
        rows.first().timeMs - startMs !in 0L..100L || end - rows.last().timeMs !in 1L..100L ||
        rows.any { it.timeMs !in startMs until end || it.width != 64 || it.height != 64 || it.luma.size != 4096 }) return false
    val gaps = rows.zipWithNext { a, b -> b.timeMs - a.timeMs }.sorted()
    return gaps.first() > 0L && gaps.last() <= 160L && gaps[gaps.size / 2] <= 50L &&
        gaps.count { it <= 84L } * 10 >= gaps.size * 9
}

private fun Image.syncLuma(side: Int): ByteArray {
    check(format == ImageFormat.YUV_420_888)
    val y = planes[0]
    val crop = cropRect
    return sampleSyncLuma(y.buffer, crop.left, crop.top, crop.width(), crop.height(),
        y.rowStride, y.pixelStride, side)
}

/** Sample the decoded Y plane and its real crop directly; dense never upsamples a 32×32 thumbnail. */
internal fun sampleSyncLuma(
    buffer: ByteBuffer, left: Int, top: Int, width: Int, height: Int, rowStride: Int, pixelStride: Int, side: Int,
): ByteArray {
    require(side == 32 || side == 64)
    require(width in 1..1920 && height in 1..1920 && left >= 0 && top >= 0 && rowStride > 0 && pixelStride > 0)
    if (side == 64 && (width < side || height < side)) throw SyncProbeFailure(SyncProbeIssue.DECODE)
    val base = buffer.position()
    // Guard even when a device reports crop/stride metadata inconsistent with its output plane.
    val maxY = top.toLong() + height - 1
    val maxX = left.toLong() + width - 1
    require(maxY <= Int.MAX_VALUE && maxX <= Int.MAX_VALUE && maxX * pixelStride < rowStride)
    require(maxY * rowStride + maxX * pixelStride < buffer.limit().toLong() - base)
    return ByteArray(side * side) { i ->
        val px = left + ((i % side) * 2 + 1) * width / (2 * side)
        val py = top + ((i / side) * 2 + 1) * height / (2 * side)
        buffer.get(base + py * rowStride + px * pixelStride)
    }
}
