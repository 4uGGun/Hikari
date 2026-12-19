@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)

package app.hikari.ui.player

import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.TrackGroup
import androidx.media3.common.TrackSelectionOverride
import androidx.media3.common.Tracks
import app.hikari.player.externalAudio

/** The actual MediaSource graph, not a guess based on a numeric prefix in an extension's IDs. */
internal data class SyncTrackLayout(
    val merged: Boolean, val sidecarUrls: List<String> = emptyList(), val embeddedSubtitleMerge: Boolean = false,
) {
    fun key(group: TrackGroup, indices: List<Int>): SyncTrackKey? {
        // includerSource puts the donor after the picture. The donor's own mediaSource puts
        // the embedded tracks first, then one child per sidecar when it has any.
        val outer = if (merged) "1:" else ""
        if (indices.isEmpty() || !group.id.startsWith(outer)) return null
        val inDonor = group.id.removePrefix(outer)
        val child = if (sidecarUrls.isEmpty()) 0 else inDonor.substringBefore(':').toIntOrNull() ?: return null
        if (child !in 0..sidecarUrls.size) return null
        // DefaultMediaSourceFactory merges attached subtitles after the embedded AV source.
        // They are not inside a sidecar, and the standalone audio probe intentionally omits them.
        val prefix = outer + (if (sidecarUrls.isEmpty()) "" else "$child:") +
            if (child == 0 && embeddedSubtitleMerge) "0:" else ""
        if (!group.id.startsWith(prefix)) return null
        val formats = indices.map { index ->
            val format = group.getFormat(index)
            val external = format.externalAudio
            if (child == 0 && external != null || child != 0 && external?.url != sidecarUrls[child - 1]) return null
            val id = format.id
            val primary = format.primaryTrackGroupId
            if (prefix.isNotEmpty() && (id == null || !id.startsWith(prefix) ||
                    (primary != null && !primary.startsWith(prefix)))) return null
            // Media3 prefixes Format.id as well as TrackGroup.id, and encodes a missing ID
            // as an empty suffix. Unwrap only the construction above, even with colon IDs.
            val leafId = id?.removePrefix(prefix)?.takeUnless(String::isEmpty)
            val leafPrimary = primary?.removePrefix(prefix)
            if (leafId == id && leafPrimary == primary) format
            else format.buildUpon().setId(leafId).setPrimaryTrackGroupId(leafPrimary).build()
        }
        return SyncTrackKey(child, group.id.removePrefix(prefix), indices, formats)
    }
}

/** In-memory identity of the selected tracks in one donor group, not current adaptive quality. */
internal class SyncTrackKey(
    private val child: Int,
    private val groupId: String,
    val indices: List<Int>,
    private val formats: List<Format>,
) {
    val probeFormat: Format? get() = formats.singleOrNull()

    fun probeFormat(rendered: Format?): Format? {
        probeFormat?.let { return it }
        // Tracks.Group marks the whole adaptive selection. Use the decoder's actual (unmerged)
        // input ID to pick one rendition only when it maps uniquely to the selected group.
        rendered ?: return null
        val id = rendered.id?.takeIf { it.isNotBlank() } ?: return null
        return formats.singleOrNull { it.id == id && it.sampleMimeType == rendered.sampleMimeType &&
            (it.language == null || rendered.language == null || it.language == rendered.language) }
    }

    override fun equals(other: Any?) = this === other || other is SyncTrackKey &&
        child == other.child && groupId == other.groupId && indices == other.indices &&
        formats.indices.all { sameProbeTrack(formats[it], other.formats[it]) }

    override fun hashCode() = 31 * (31 * child + groupId.hashCode()) + indices.hashCode()
}

internal fun IncluderStream.syncTrackLayout(merged: Boolean) = SyncTrackLayout(merged, video.audioTracks.map { it.url })

internal fun Tracks.selectedSyncTrack(layout: SyncTrackLayout): SyncTrackKey? {
    val group = groups.singleOrNull { it.type == C.TRACK_TYPE_AUDIO && it.isSelected } ?: return null
    return layout.key(group.mediaTrackGroup, (0 until group.length).filter { group.isTrackSelected(it) })
}

internal fun Tracks.syncOverride(key: SyncTrackKey?, layout: SyncTrackLayout): TrackSelectionOverride? {
    key ?: return null
    var found: TrackSelectionOverride? = null
    for (group in groups) {
        if (group.type != C.TRACK_TYPE_AUDIO || key.indices.any { it !in 0 until group.length || !group.isTrackSupported(it) } ||
            layout.key(group.mediaTrackGroup, key.indices) != key) continue
        if (found != null) return null
        found = TrackSelectionOverride(group.mediaTrackGroup, key.indices)
    }
    return found
}
