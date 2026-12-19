@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)

package app.hikari.ui.player

import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import androidx.media3.common.Tracks
import app.hikari.player.ExternalAudio
import app.hikari.player.StreamProbe
import app.hikari.player.externalAudio
import eu.kanade.tachiyomi.animesource.model.Video
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient

/** In-memory evidence about the picture before its original sound was removed for a mix. */
internal class NativeSyncReference(
    private val episode: Long,
    private val video: Video,
    private val uri: String,
    private val headers: Map<String, String>,
    private val client: OkHttpClient?,
    val mime: String?,
    val preferred: Format?,
) {
    fun matches(episodeId: Long, picture: IncluderStream): Boolean =
        episode == episodeId && video === picture.video && uri == picture.video.videoUrl &&
            headers == picture.headers && client === picture.client &&
            (mime == null || picture.mime == null || mime == picture.mime)
}

/** The live picture player must not already be presenting a different source's dub. */
internal fun Playback.nativeSyncReference(
    picture: IncluderStream, actualUri: String?, tracks: Tracks, rendered: Format?, asHls: Boolean,
): NativeSyncReference? {
    val pair = mix
    if (pair != null && pair.audio !== pair.picture) return null
    val nativeVideo = pair?.picture?.video ?: video
    val nativeHeaders = pair?.picture?.headers ?: headers
    val nativeClient = if (pair == null) restrictedClient else pair.picture.client
    val nativeMime = if (asHls) MimeTypes.APPLICATION_M3U8
        else (if (pair == null) mimeType else pair.picture.mime) ?: StreamProbe.guessMime(nativeVideo.videoUrl)
    val uri = actualUri?.takeIf { it == nativeVideo.videoUrl } ?: return null
    val layout = SyncTrackLayout(merged = false, sidecarUrls = nativeVideo.audioTracks.map { it.url },
        embeddedSubtitleMerge = nativeVideo.subtitleTracks.isNotEmpty())
    val preferred = tracks.selectedSyncTrack(layout)?.probeFormat(rendered)
    return NativeSyncReference(episodeId, nativeVideo, uri, nativeHeaders, nativeClient, nativeMime, preferred)
        .takeIf { it.matches(episodeId, picture) }
}

internal data class SyncReferenceInput(
    val video: Video, val mime: String?, val sidecar: ExternalAudio? = null,
    val preferred: Format? = null, val requireUniqueAudio: Boolean = false, val sniffHlsAudio: Boolean = false,
)

internal data class SyncReferencePlan(val primary: SyncReferenceInput, val fallback: SyncReferenceInput? = null)

private fun sameAudioLocation(a: String, b: String): Boolean {
    if (a == b) return true
    val first = a.toHttpUrlOrNull() ?: return false
    val second = b.toHttpUrlOrNull() ?: return false
    return first.newBuilder().fragment(null).build() == second.newBuilder().fragment(null).build()
}

internal fun IncluderStream.planSyncReference(
    donorAudioUrl: String, preferred: Format? = null, knownPictureMime: String? = null,
): SyncReferencePlan? {
    fun sidecar(mark: ExternalAudio, expected: Format?): SyncReferenceInput? {
        val audioUrl = mark.url.toHttpUrlOrNull() ?: return null
        val pictureUrl = video.videoUrl.toHttpUrlOrNull() ?: return null
        if (audioUrl.username.isNotEmpty() || audioUrl.password.isNotEmpty()) return null
        if (sameAudioLocation(mark.url, donorAudioUrl) || sameAudioLocation(mark.url, video.videoUrl)) return null
        // A plugin-declared file is not permission to probe a new origin with the picture's
        // request headers. A provider's existing scoped client may authorize its own CDNs.
        if (client == null && (audioUrl.scheme != pictureUrl.scheme || audioUrl.host != pictureUrl.host ||
                audioUrl.port != pictureUrl.port)) return null
        return SyncReferenceInput(video.copy(videoUrl = mark.url), StreamProbe.guessMime(mark.url), mark, expected,
            requireUniqueAudio = expected == null)
    }

    val chosenSidecar = preferred?.externalAudio
    if (chosenSidecar != null) {
        val declared = video.audioTracks.mapIndexed { i, track ->
            ExternalAudio(track.url, track.lang.ifBlank { "Внешняя дорожка ${i + 1}" })
        }
        if (declared.count { it == chosenSidecar } != 1) return null
        return sidecar(chosenSidecar, preferred)?.let { SyncReferencePlan(it) }
    }
    if (sameAudioLocation(video.videoUrl, donorAudioUrl)) return null
    val native = SyncReferenceInput(video, mime ?: knownPictureMime ?: StreamProbe.guessMime(video.videoUrl), preferred = preferred)
    // An explicitly known original track is not interchangeable with another one. When the
    // picture's normal selection is unknown, only one unambiguous attached file is eligible.
    val attached = if (preferred == null) video.audioTracks.singleOrNull()?.let { track ->
        sidecar(ExternalAudio(track.url, track.lang.ifBlank { "Внешняя дорожка 1" }), null)
    } else null
    // Some masters omit the muxed audio codec. If the normal source exposes no audio,
    // the old segment-sniffing parser may still find it. Never take both alternatives.
    val sniff = native.takeIf { it.mime == MimeTypes.APPLICATION_M3U8 }?.copy(sniffHlsAudio = true)
    return SyncReferencePlan(native, attached ?: sniff)
}

/** Probe one stable reference across the alignment. Only typed absence can select the alternate. */
internal class SyncReferenceReader(private val plan: SyncReferencePlan) {
    private val lock = Mutex()
    private var chosen = plan.primary.takeIf { plan.fallback == null }

    suspend fun <T> read(sample: suspend (SyncReferenceInput) -> T): T {
        val input = lock.withLock {
            chosen?.let { return@withLock it }
            try {
                val found = sample(plan.primary)
                chosen = plan.primary
                return found
            } catch (e: SyncProbeFailure) {
                val alternate = plan.fallback ?: throw e
                if (e.issue != SyncProbeIssue.NO_TRACK) throw e
                currentCoroutineContext().ensureActive()
                chosen = alternate
                alternate
            }
        }
        return sample(input)
    }
}
