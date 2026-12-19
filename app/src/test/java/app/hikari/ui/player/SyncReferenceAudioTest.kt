@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)

package app.hikari.ui.player

import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import androidx.media3.common.TrackGroup
import androidx.media3.common.Tracks
import androidx.test.ext.junit.runners.AndroidJUnit4
import app.hikari.TestApp
import app.hikari.player.ExternalAudio
import eu.kanade.tachiyomi.animesource.model.Track
import eu.kanade.tachiyomi.animesource.model.Video
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.runTest
import okhttp3.OkHttpClient
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

@RunWith(AndroidJUnit4::class)
@Config(sdk = [35], application = TestApp::class)
class SyncReferenceAudioTest {
    private val pictureUrl = "https://picture.invalid/episode.mp4"
    private val donorUrl = "https://dub.invalid/dub.mka"
    private val audio = Track("https://picture.invalid/reference.mka", "JP")
    private val raw = Format.Builder().setId("1:audio").setPrimaryTrackGroupId("0:main")
        .setLanguage("ja").setSampleMimeType(MimeTypes.AUDIO_AAC).build()

    private fun source(video: Video, client: OkHttpClient? = null, mime: String? = null) =
        IncluderStream(IncluderChoice(1, "Picture", "", "", "", "", 0, video, original = true),
            video, emptyMap(), mime, client)

    private fun picture(vararg tracks: Track) = source(Video(videoUrl = pictureUrl, audioTracks = tracks.toList()))

    @Test fun soleSidecarIsBoundedToItsDeclaredFileAndNeverTheDonor() {
        val primary = picture(audio)
        val plan = requireNotNull(primary.planSyncReference(donorUrl))
        assertSame(primary.video, plan.primary.video)
        assertFalse(plan.primary.requireUniqueAudio)
        val fallback = requireNotNull(plan.fallback)
        assertEquals(audio.url, fallback.video.videoUrl)
        assertEquals(ExternalAudio(audio.url, audio.lang), fallback.sidecar)
        assertTrue(fallback.requireUniqueAudio)
        assertNull(picture(audio, audio.copy(url = "https://picture.invalid/another.mka"))
            .planSyncReference(donorUrl)?.fallback)
        assertNull(picture(Track("https://DUB.invalid:443/dub.mka#fragment", "JP")).planSyncReference(donorUrl)?.fallback)
        assertNull(primary.planSyncReference("https://PICTURE.invalid:443/episode.mp4#fragment"))
        assertNull(picture(Track("file:///data/example.mka", "JP")).planSyncReference(donorUrl)?.fallback)
        assertNull(picture(Track("https://picture.invalid:444/reference.mka", "JP")).planSyncReference(donorUrl)?.fallback)
        assertNull(picture(Track("https://user:pass@picture.invalid/reference.mka", "JP")).planSyncReference(donorUrl)?.fallback)
        val crossOrigin = Track("https://picture-cdn.invalid/reference.mka", "JP")
        assertNull(picture(crossOrigin).planSyncReference(donorUrl)?.fallback)
        assertNotNull(source(picture(crossOrigin).video, OkHttpClient()).planSyncReference(donorUrl)?.fallback)
    }

    @Test fun confirmedOriginalTrackWinsOverUnrelatedMetadataOrFallback() {
        val another = audio.copy(url = "https://picture.invalid/another.mka")
        val track = raw.buildUpon().setCustomData(ExternalAudio(another.url, another.lang)).build()
        val primary = picture(audio, another)
        val direct = requireNotNull(primary.planSyncReference(donorUrl, track))
        assertEquals(another.url, direct.primary.video.videoUrl)
        assertSame(track, direct.primary.preferred)
        assertFalse(direct.primary.requireUniqueAudio)
        assertNull(direct.fallback)
        assertNull(primary.planSyncReference(another.url, track))
        assertNull(picture(audio).planSyncReference(donorUrl, track))
        val embedded = requireNotNull(picture(audio).planSyncReference(donorUrl, raw))
        assertSame(raw, embedded.primary.preferred)
        assertNull(embedded.fallback)
    }

    @Test fun normalHlsComesFirstAndSniffUsesOnlyTheUnusedAlternateSlot() {
        val hls = Video(videoUrl = "https://picture.invalid/master")
        val plan = requireNotNull(source(hls).planSyncReference(donorUrl, raw, knownPictureMime = MimeTypes.APPLICATION_M3U8))
        assertFalse(plan.primary.sniffHlsAudio)
        val alternate = requireNotNull(plan.fallback)
        assertTrue(alternate.sniffHlsAudio)
        assertSame(hls, alternate.video)
        assertSame(raw, alternate.preferred)
        val withAudio = source(hls.copy(audioTracks = listOf(audio)), mime = MimeTypes.APPLICATION_M3U8)
        val declared = requireNotNull(withAudio.planSyncReference(donorUrl)?.fallback)
        assertFalse(declared.sniffHlsAudio)
        assertEquals(audio.url, declared.sidecar?.url)
    }

    @Test fun nativeSnapshotMatchesOnlyActualSameEpisodePictureAndRemovesKnownSubtitlePrefix() {
        val video = Video(videoUrl = "https://picture.invalid/master",
            subtitleTracks = listOf(Track("https://picture.invalid/sub.vtt", "en")),
            audioTracks = listOf(audio))
        val picture = source(video)
        val prior = Playback(1, 50L, video, emptyMap(), 0, 0, 0)
        // MergingMediaSource(companion audio) surrounds DefaultMediaSourceFactory's subtitles merge.
        val wrapped = raw.buildUpon().setId("0:0:${raw.id}").setPrimaryTrackGroupId("0:0:${raw.primaryTrackGroupId}").build()
        val tracks = Tracks(listOf(Tracks.Group(TrackGroup("0:0:native", wrapped), false,
            intArrayOf(C.FORMAT_HANDLED), booleanArrayOf(true))))
        val captured = requireNotNull(prior.nativeSyncReference(picture, video.videoUrl, tracks, raw, asHls = true))
        assertEquals(raw, captured.preferred)
        assertEquals(MimeTypes.APPLICATION_M3U8, captured.mime)
        assertFalse(captured.matches(51, picture))
        assertFalse(captured.matches(50, source(video.copy())))
        assertFalse(captured.matches(50, picture.copy(headers = mapOf("Referer" to "https://else.invalid"))))
        assertFalse(captured.matches(50, picture.copy(client = OkHttpClient())))
        assertNull(prior.nativeSyncReference(picture, pictureUrl, tracks, raw, asHls = true))
        val mixed = prior.copy(mix = IncluderMix(source(Video(donorUrl)), picture, remember = false))
        assertNull(mixed.nativeSyncReference(picture, video.videoUrl, tracks, raw, asHls = true))
    }

    @Test fun concurrentScenesPinTheSameFallbackAfterOneStructuralMiss() = runTest {
        val reader = SyncReferenceReader(requireNotNull(picture(audio).planSyncReference(donorUrl)))
        val attempts = mutableListOf<String>()
        val aligned = (1..2).map {
            async {
                reader.read { input ->
                    attempts += input.video.videoUrl
                    delay(5)
                    if (input.sidecar == null) throw SyncProbeFailure(SyncProbeIssue.NO_TRACK)
                    input.video.videoUrl
                }
            }
        }.awaitAll()
        assertEquals(listOf(audio.url, audio.url), aligned)
        assertEquals(listOf(pictureUrl, audio.url, audio.url), attempts)
    }

    @Test fun doesNotUseAnAlternativeForOtherFailuresOrAfterSuccessfulPrimary() = runTest {
        val reader = SyncReferenceReader(requireNotNull(picture(audio).planSyncReference(donorUrl)))
        for (issue in SyncProbeIssue.entries.filter { it != SyncProbeIssue.NO_TRACK }) {
            try {
                reader.read { input ->
                    assertNull(input.sidecar)
                    throw SyncProbeFailure(issue)
                }
                fail("Expected the original typed failure")
            } catch (e: SyncProbeFailure) {
                assertEquals(issue, e.issue)
            }
        }
        try {
            reader.read { throw CancellationException("Synthetic stop") }
            fail("Expected cancellation")
        } catch (_: CancellationException) {
            // The alternate has not been opened.
        }
        assertEquals(pictureUrl, reader.read { it.video.videoUrl })
        try {
            reader.read { input ->
                assertNull(input.sidecar)
                throw SyncProbeFailure(SyncProbeIssue.NO_TRACK)
            }
            fail("A confirmed source cannot be replaced between scenes")
        } catch (e: SyncProbeFailure) {
            assertEquals(SyncProbeIssue.NO_TRACK, e.issue)
        }
    }
}
