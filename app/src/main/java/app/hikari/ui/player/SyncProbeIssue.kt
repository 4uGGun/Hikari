@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)

package app.hikari.ui.player

import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.TrackSelectionOverride
import androidx.media3.common.Tracks
import app.hikari.player.externalAudio
import java.io.IOException
import java.io.InterruptedIOException
import java.net.SocketTimeoutException

/** Safe to surface in the journal: never carry URLs, artist/track labels, headers or raw decoder errors. */
internal enum class SyncProbeIssue(val label: String) {
    SOURCE("источник недоступен для проверки"),
    NO_TRACK("нет доступной дорожки"),
    VIDEO_RENDITION("Не удалось получить кадры выбранного качества"),
    TRACK_CHANGED("не удалось подтвердить выбранную дорожку"),
    NOT_SEEKABLE("не подтверждено время фрагмента"),
    SEEK_RANGE("сервер не вернул запрошенный диапазон"),
    SHORT("прочитан слишком короткий фрагмент"),
    TIMEOUT("не хватило времени на чтение"),
    BUDGET("достигнут лимит чтения"),
    HEVC_UNSUPPORTED("Быстрый режим не может прочитать этот HEVC. Попробуйте видео H.264"),
    DECODE("не удалось декодировать фрагмент"),
}

/** Also usable as the IOException required by an OkHttp interceptor. No raw exception as a cause. */
internal class SyncProbeFailure(
    val issue: SyncProbeIssue,
    /** Set only after the isolated reader saw an early transport timeout with no output. */
    val earlyEmptyTransportTimeout: Boolean = false,
) : IOException(issue.name)

internal enum class SyncProbeTimeoutKind { SOCKET, INTERRUPTED_IO, CAPTURE_DEADLINE }

internal fun Throwable.syncProbeTimeoutKind(): SyncProbeTimeoutKind? {
    var next: Throwable? = this
    repeat(12) {
        val cause = next ?: return null
        when (cause) {
            is SyncProbeFailure -> return SyncProbeTimeoutKind.CAPTURE_DEADLINE.takeIf {
                cause.issue == SyncProbeIssue.TIMEOUT && !cause.earlyEmptyTransportTimeout
            }
            is SocketTimeoutException -> return SyncProbeTimeoutKind.SOCKET
            is InterruptedIOException -> return SyncProbeTimeoutKind.INTERRUPTED_IO
        }
        next = cause.cause
    }
    return null
}

/** A local frame deadline is not a request for a second read. Nor is an already productive read. */
internal fun SyncProbeTimeoutKind?.isEarlyEmptyTransportTimeout(
    mode: ShadowFrameMode?, oneTap: Boolean, elapsedMs: Long, remainingMs: Long, decodedAny: Boolean,
): Boolean = (this == SyncProbeTimeoutKind.SOCKET || this == SyncProbeTimeoutKind.INTERRUPTED_IO) &&
    mode == ShadowFrameMode.SPARSE && oneTap && !decodedAny && elapsedMs in 0L until 8_000L && remainingMs > 0L

/** Media3 wraps transport errors; inspect only known types, not messages containing source details. */
internal fun Throwable.probeIssue(fallback: SyncProbeIssue): SyncProbeIssue {
    var next: Throwable? = this
    repeat(12) {
        val current = next ?: return fallback
        if (current is SyncProbeFailure) return current.issue
        if (current is InterruptedIOException) return SyncProbeIssue.TIMEOUT
        next = current.cause
    }
    return fallback
}

/** Same rendition, not just the first track in the same language. Never expose the identifiers. */
internal fun sameProbeTrack(a: Format?, b: Format?): Boolean {
    if (a == b) return true
    if (a == null || b == null || a.externalAudio != b.externalAudio) return false
    // A merge cannot distinguish empty IDs from null. Without an ID require every other
    // field to agree, then let uniqueProbeTrack reject indistinguishable candidates.
    if (a.id.isNullOrEmpty() && b.id.isNullOrEmpty())
        return a.buildUpon().setId(null).build() == b.buildUpon().setId(null).build()
    if (a.id.isNullOrBlank() || a.id != b.id) return false
    return a.language == b.language && a.labels == b.labels && a.roleFlags == b.roleFlags &&
        a.primaryTrackGroupId == b.primaryTrackGroupId && a.sampleMimeType == b.sampleMimeType &&
        a.channelCount == b.channelCount && a.codecs == b.codecs && a.sampleRate == b.sampleRate
}

/** Match the exact rendition in the probe's timeline using an already unwrapped playback format. */
internal fun Tracks.uniqueProbeTrack(preferred: Format): TrackSelectionOverride? {
    var found: TrackSelectionOverride? = null
    for (group in groups) {
        if (group.type != C.TRACK_TYPE_AUDIO) continue
        for (i in 0 until group.length) {
            if (!group.isTrackSupported(i) || !sameProbeTrack(preferred, group.getTrackFormat(i))) continue
            if (found != null) return null
            found = TrackSelectionOverride(group.mediaTrackGroup, i)
        }
    }
    return found
}

/** An adaptive selection lists multiple tracks. It is not proof that the requested one is decoding. */
internal fun Tracks.hasOnlyProbeTrackSelected(target: TrackSelectionOverride): Boolean {
    val group = groups.singleOrNull { it.type == C.TRACK_TYPE_AUDIO && it.isSelected } ?: return false
    return group.mediaTrackGroup == target.mediaTrackGroup &&
        (0 until group.length).filter { group.isTrackSelected(it) } == target.trackIndices
}
