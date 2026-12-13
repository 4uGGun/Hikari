package app.hikari.player

import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.StreamKey
import androidx.media3.common.TrackGroup
import androidx.media3.exoplayer.LoadingInfo
import androidx.media3.exoplayer.SeekParameters
import androidx.media3.exoplayer.source.MediaPeriod
import androidx.media3.exoplayer.source.MediaSource
import androidx.media3.exoplayer.source.SampleStream
import androidx.media3.exoplayer.source.TrackGroupArray
import androidx.media3.exoplayer.source.WrappingMediaSource
import androidx.media3.exoplayer.trackselection.ExoTrackSelection
import androidx.media3.exoplayer.trackselection.ForwardingTrackSelection
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.upstream.Allocator
import app.hikari.util.Diag
import java.util.IdentityHashMap

/**
 * The mark Hikari puts on the tracks of a dub that came in a file of its own (a «.mka» of a torrent, an audio
 * track of an extension) before merging it with the video. It travels in [Format.customData] — a field Media3
 * keeps for the application and never reads itself — so the player's «Аудиодорожка» tells such a track from the
 * video's own ones and names it, instead of guessing from how [androidx.media3.exoplayer.source.MergingMediaSource]
 * happens to number the sources it merged.
 */
data class ExternalAudio(val url: String, val label: String)

/** The dub a track came from, or null when it is one of the video's own. */
@get:UnstableApi
val Format.externalAudio: ExternalAudio?
    get() = customData as? ExternalAudio

/**
 * [source] — one audio file merged with a video — with [mark] put on every audio track it has, and its name in
 * [Format.label] so the player shows it as «RUS Sound · AniLibria» instead of «Дорожка 2».
 *
 * The player hands a selection back with the track group it was given, so the groups this wraps are kept next to
 * the file's own ones and swapped back before the file is asked to play them.
 */
@UnstableApi
class ExternalAudioSource(source: MediaSource, private val mark: ExternalAudio) : WrappingMediaSource(source) {
    override fun createPeriod(id: MediaSource.MediaPeriodId, allocator: Allocator, startPositionUs: Long): MediaPeriod =
        ExternalAudioPeriod(super.createPeriod(id, allocator, startPositionUs), mark)

    override fun releasePeriod(mediaPeriod: MediaPeriod) {
        super.releasePeriod((mediaPeriod as ExternalAudioPeriod).delegate)
    }
}

@UnstableApi
internal class ExternalAudioPeriod(val delegate: MediaPeriod, private val mark: ExternalAudio) : MediaPeriod {
    /** The groups this named ↔ the file's own. By identity: two dubs of one release have equal formats. */
    private val own = IdentityHashMap<TrackGroup, TrackGroup>()

    /** Named once and kept: the player holds on to the groups it was given and gives them back as they were. */
    private var named: TrackGroupArray? = null

    override fun getTrackGroups(): TrackGroupArray = named ?: build().also { named = it }

    private fun build(): TrackGroupArray {
        val source = delegate.trackGroups
        val groups = (0 until source.length).map { i ->
            val group = source.get(i)
            // Only the audio of the file is the dub; whatever else it carries is left as it is.
            if (group.type != C.TRACK_TYPE_AUDIO) return@map group
            // Naming a track is a convenience: it must never be the reason a video does not play. Should some
            // format refuse to be rebuilt, the file's own tracks go on as they are — unnamed, but playing — and
            // the journal says so.
            runCatching {
                val formats = (0 until group.length).map { t ->
                    // The names the file gave its tracks are dropped, not added to: a Format refuses to be built
                    // with a «label» its «labels» do not agree with, and a «.mka» of a release often names them
                    // itself. Media3 fills «labels» from the «label» when they come in empty.
                    group.getFormat(t).buildUpon()
                        .setLabels(emptyList())
                        .setLabel(mark.label)
                        .setCustomData(mark)
                        .build()
                }
                TrackGroup(group.id, *formats.toTypedArray()).also { own[it] = group }
            }.getOrElse { e ->
                Diag.w("Player", "Дорожки «${mark.label}» остались без подписи", e)
                group
            }
        }
        return TrackGroupArray(*groups.toTypedArray())
    }

    override fun selectTracks(
        selections: Array<out ExoTrackSelection?>,
        mayRetainStreamFlags: BooleanArray,
        streams: Array<SampleStream?>,
        streamResetFlags: BooleanArray,
        positionUs: Long,
    ): Long {
        val asked = arrayOfNulls<ExoTrackSelection>(selections.size)
        for (i in selections.indices) {
            val selection = selections[i]
            val source = selection?.let { own[it.trackGroup] }
            asked[i] = if (source == null) selection else OnSourceGroup(selection, source)
        }
        return delegate.selectTracks(asked, mayRetainStreamFlags, streams, streamResetFlags, positionUs)
    }

    override fun prepare(callback: MediaPeriod.Callback, positionUs: Long) {
        delegate.prepare(
            object : MediaPeriod.Callback {
                // The player is given this period, not the one it wraps: it is what it will ask to play.
                override fun onPrepared(mediaPeriod: MediaPeriod) = callback.onPrepared(this@ExternalAudioPeriod)

                override fun onContinueLoadingRequested(source: MediaPeriod) =
                    callback.onContinueLoadingRequested(this@ExternalAudioPeriod)
            },
            positionUs,
        )
    }

    override fun getStreamKeys(trackSelections: List<ExoTrackSelection>): List<StreamKey> =
        delegate.getStreamKeys(trackSelections)

    // A default method MediaPeriod gained in 1.11: left alone it would stop here instead of reaching the file.
    // Media3 marks it @ExperimentalApi, a marker of its own — used knowingly, not passed on to callers.
    @androidx.annotation.OptIn(androidx.media3.common.util.ExperimentalApi::class)
    override fun setUsesStreamPrerollFlags() = delegate.setUsesStreamPrerollFlags()

    override fun maybeThrowPrepareError() = delegate.maybeThrowPrepareError()
    override fun discardBuffer(positionUs: Long, toKeyframe: Boolean) = delegate.discardBuffer(positionUs, toKeyframe)
    override fun readDiscontinuity(): Long = delegate.readDiscontinuity()
    override fun seekToUs(positionUs: Long): Long = delegate.seekToUs(positionUs)
    override fun getAdjustedSeekPositionUs(positionUs: Long, seekParameters: SeekParameters): Long =
        delegate.getAdjustedSeekPositionUs(positionUs, seekParameters)
    override fun getBufferedPositionUs(): Long = delegate.bufferedPositionUs
    override fun getNextLoadPositionUs(): Long = delegate.nextLoadPositionUs
    override fun continueLoading(loadingInfo: LoadingInfo): Boolean = delegate.continueLoading(loadingInfo)
    override fun isLoading(): Boolean = delegate.isLoading
    override fun reevaluateBuffer(positionUs: Long) = delegate.reevaluateBuffer(positionUs)
    override fun setEndPositionUs(endPositionUs: Long): Long = delegate.setEndPositionUs(endPositionUs)
}

/** A selection of the named tracks, told to the file in terms of the group it knows. */
@UnstableApi
private class OnSourceGroup(
    private val selection: ExoTrackSelection,
    private val group: TrackGroup,
) : ForwardingTrackSelection(selection) {
    override fun getTrackGroup(): TrackGroup = group
    override fun getFormat(index: Int): Format = group.getFormat(selection.getIndexInTrackGroup(index))
    override fun getSelectedFormat(): Format = group.getFormat(selection.selectedIndexInTrackGroup)
    override fun indexOf(format: Format): Int = selection.indexOf(group.indexOf(format))

    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is OnSourceGroup) return false
        return group == other.group && selection == other.selection
    }

    override fun hashCode(): Int = 31 * group.hashCode() + selection.hashCode()
}
