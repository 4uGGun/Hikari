@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)

package app.hikari.ui.player

import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.TrackSelectionOverride
import androidx.media3.common.Tracks
import app.hikari.player.externalAudio
import java.io.IOException
import java.io.InterruptedIOException

/** Safe to surface in the journal: never carry URLs, artist/track labels, headers or raw decoder errors. */
internal enum class SyncProbeIssue(val label: String) {
    SOURCE("источник недоступен для проверки"),
    NO_TRACK("нет доступной дорожки"),
    TRACK_CHANGED("не удалось подтвердить выбранную дорожку"),
    NOT_SEEKABLE("не подтверждено время фрагмента"),
    SEEK_RANGE("сервер не вернул запрошенный диапазон"),
    SHORT("прочитан слишком короткий фрагмент"),
    TIMEOUT("не хватило времени на чтение"),
    BUDGET("достигнут лимит чтения"),
    DECODE("не удалось декодировать фрагмент"),
}

/** Also usable as the IOException required by an OkHttp interceptor. No raw exception as a cause. */
internal class SyncProbeFailure(val issue: SyncProbeIssue) : IOException(issue.name)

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
