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
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

@RunWith(AndroidJUnit4::class)
@Config(sdk = [35], application = TestApp::class)
class SyncTrackIdentityTest {
    private fun audio(id: String?, primary: String? = null, sidecar: ExternalAudio? = null) =
        Format.Builder().setId(id).setPrimaryTrackGroupId(primary).setLanguage("ru")
            .setLabel(sidecar?.label ?: "Студия").setCustomData(sidecar)
            .setSampleMimeType(MimeTypes.AUDIO_AAC).setChannelCount(2).setSampleRate(48_000).build()

    private fun wrap(format: Format, prefix: String) = format.buildUpon()
        .setId(prefix + format.id.orEmpty()).setPrimaryTrackGroupId(format.primaryTrackGroupId?.let { prefix + it }).build()

    private fun group(id: String, formats: List<Format>, vararg selected: Int) = Tracks.Group(
        TrackGroup(id, *formats.toTypedArray()), formats.size > 1, IntArray(formats.size) { C.FORMAT_HANDLED },
        BooleanArray(formats.size) { it in selected },
    )

    @Test fun onlyKnownPrefixesAreRemovedFromFormatAndGroupIds() {
        val raw = audio("1:program:42", "0:main")
        val merged = Tracks(listOf(group("1:7:audio", listOf(wrap(raw, "1:")), 0)))
        val separate = Tracks(listOf(group("7:audio", listOf(raw), 0)))
        val key = requireNotNull(merged.selectedSyncTrack(SyncTrackLayout(merged = true)))
        assertEquals(raw, key.probeFormat)
        assertEquals(key, separate.selectedSyncTrack(SyncTrackLayout(merged = false)))
        assertEquals(listOf(0), separate.uniqueProbeTrack(raw)?.trackIndices)
        assertNull(Tracks(listOf(group("0:7:audio", listOf(wrap(raw, "0:")), 0)))
            .selectedSyncTrack(SyncTrackLayout(merged = true)))
        assertNull(Tracks(listOf(group("1:7:audio", listOf(audio("0:other:42")), 0)))
            .selectedSyncTrack(SyncTrackLayout(merged = true)))
    }

    @Test fun nestedDonorCanRestoreEitherEmbeddedOrSidecarWithoutChoosingTheOther() {
        val url = "https://unit-test.invalid/dub.mka"
        val mark = ExternalAudio(url, "Студия")
        val raw = audio("A")
        val sidecar = audio("A", sidecar = mark)
        val mergedLayout = SyncTrackLayout(merged = true, sidecarUrls = listOf(url))
        val separateLayout = SyncTrackLayout(merged = false, sidecarUrls = listOf(url))
        val separate = Tracks(listOf(group("0:audio", listOf(wrap(raw, "0:")), 0),
            group("1:audio", listOf(wrap(sidecar, "1:")))))
        val merged = Tracks(listOf(group("1:0:audio", listOf(wrap(raw, "1:0:"))),
            group("1:1:audio", listOf(wrap(sidecar, "1:1:")), 0)))
        val selected = requireNotNull(merged.selectedSyncTrack(mergedLayout))
        assertEquals("1:audio", separate.syncOverride(selected, separateLayout)?.mediaTrackGroup?.id)
        assertEquals(sidecar, selected.probeFormat)
        assertFalse(sameProbeTrack(sidecar, raw))
        val original = requireNotNull(separate.selectedSyncTrack(separateLayout))
        assertEquals("1:0:audio", merged.syncOverride(original, mergedLayout)?.mediaTrackGroup?.id)
        assertEquals(raw, original.probeFormat)
        assertNull(merged.selectedSyncTrack(mergedLayout.copy(sidecarUrls = listOf("https://unit-test.invalid/other.mka"))))
    }

    @Test fun anonymousTracksNeedAUniqueMatchAndDoNotMatchByLanguageOnly() {
        val raw = audio(null)
        val merged = Tracks(listOf(group("1:dub", listOf(wrap(raw, "1:")), 0)))
        val expected = requireNotNull(merged.selectedSyncTrack(SyncTrackLayout(merged = true))?.probeFormat)
        val rawEmpty = raw.buildUpon().setId("").build()
        assertNull(expected.id)
        assertTrue(sameProbeTrack(expected, rawEmpty))
        assertEquals(listOf(0), Tracks(listOf(group("dub", listOf(raw)))).uniqueProbeTrack(expected)?.trackIndices)
        assertNull(Tracks(listOf(group("a", listOf(raw)), group("b", listOf(rawEmpty)))).uniqueProbeTrack(expected))
        assertFalse(sameProbeTrack(expected, raw.buildUpon().setChannelCount(6).build()))
    }

    @Test fun adaptiveSelectionRestoresItsSetButProbesOnlyTheProvenRendition() {
        val a = audio("a")
        val b = audio("b")
        val formats = listOf(a, b)
        val merged = Tracks(listOf(group("1:dub", formats.map { wrap(it, "1:") }, 0, 1)))
        val key = requireNotNull(merged.selectedSyncTrack(SyncTrackLayout(merged = true)))
        val changedBitrate = b.buildUpon().setAverageBitrate(108_000).build()
        val separate = Tracks(listOf(group("dub", listOf(a, changedBitrate), 0, 1)))
        val layout = SyncTrackLayout(merged = false)
        val restored = separate.selectedSyncTrack(layout)
        assertEquals(key, restored)
        assertEquals(key.hashCode(), restored.hashCode())
        assertEquals(listOf(0, 1), separate.syncOverride(key, layout)?.trackIndices)
        assertNull(key.probeFormat)
        assertNull(key.probeFormat(null))
        assertNull(key.probeFormat(audio("not-selected")))
        assertEquals(b, key.probeFormat(changedBitrate))
        val exact = requireNotNull(separate.uniqueProbeTrack(b))
        assertFalse(separate.hasOnlyProbeTrackSelected(exact))
        assertTrue(Tracks(listOf(group("dub", listOf(a, changedBitrate), 1))).hasOnlyProbeTrackSelected(exact))
    }
}
