package app.hikari.player

import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.Label
import androidx.media3.common.MimeTypes
import androidx.media3.common.TrackGroup
import androidx.media3.exoplayer.LoadingInfo
import androidx.media3.exoplayer.SeekParameters
import androidx.media3.exoplayer.source.MediaPeriod
import androidx.media3.exoplayer.source.SampleStream
import androidx.media3.exoplayer.source.TrackGroupArray
import androidx.media3.exoplayer.trackselection.ExoTrackSelection
import androidx.media3.exoplayer.trackselection.FixedTrackSelection
import androidx.test.ext.junit.runners.AndroidJUnit4
import app.hikari.TestApp
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/**
 * A dub in a file of its own names its own tracks, so the player never has to guess which of the merged sources
 * a track came from. The mark travels in [Format.customData]; the file itself keeps playing the tracks it knows.
 */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [35], application = TestApp::class)
class ExternalAudioSourceTest {
    private val mark = ExternalAudio("http://127.0.0.1:8090/stream?index=5", "RUS Sound · AniLibria")

    /** As a real dub file arrives: a container names its tracks, so «labels» comes in filled. */
    private fun audio(id: String, language: String? = null) = Format.Builder()
        .setId(id)
        .setSampleMimeType(MimeTypes.AUDIO_AC3)
        .setLanguage(language)
        .setLabels(listOf(Label(language ?: "und", "Track $id")))
        .build()

    @Test
    fun everyAudioTrackOfTheFileIsNamedAndMarked() {
        val source = TrackGroupArray(TrackGroup("a", audio("1"), audio("2", "rus")))
        val period = ExternalAudioPeriod(FakePeriod(source), mark)

        val named = period.trackGroups
        assertEquals(1, named.length)
        assertEquals(2, named.get(0).length)
        for (i in 0 until named.get(0).length) {
            val format = named.get(0).getFormat(i)
            assertEquals("RUS Sound · AniLibria", format.label)
            assertEquals(mark, format.externalAudio)
        }
        // What the file said about its tracks is kept, only the name is added. (Media3 normalises the language
        // code when the format is built, so the file's own value is what this has to match.)
        assertEquals(source.get(0).getFormat(1).language, named.get(0).getFormat(1).language)
        assertEquals("2", named.get(0).getFormat(1).id)
        assertEquals("a", named.get(0).id)
    }

    /**
     * A dub file that names its own tracks inside the container (a «.mka» of a release very often does) arrives
     * with `labels` already filled in. Format refuses to be built with a `label` that its `labels` do not agree
     * with, so our name has to replace them, not join them — otherwise the torrent does not open at all.
     */
    @Test
    fun aFileThatAlreadyNamesItsTracksIsRenamedNotBroken() {
        val titled = Format.Builder()
            .setSampleMimeType(MimeTypes.AUDIO_AC3)
            .setLabels(listOf(Label("ja", "\u65e5\u672c\u8a9e"), Label("en", "Japanese")))
            .setLanguage("ja")
            .build()
        val named = ExternalAudioPeriod(FakePeriod(TrackGroupArray(TrackGroup("a", titled))), mark).trackGroups

        val format = named.get(0).getFormat(0)
        assertEquals("RUS Sound \u00b7 AniLibria", format.label)
        assertEquals(mark, format.externalAudio)
        // Whatever the file called them, the player is told one name — ours — and nothing contradicts it.
        assertEquals(listOf("RUS Sound \u00b7 AniLibria"), format.labels.map { it.value })
    }

    @Test
    fun whatIsNotAudioIsLeftAsItIs() {
        val subtitles = TrackGroup("s", Format.Builder().setSampleMimeType(MimeTypes.TEXT_SSA).build())
        val source = TrackGroupArray(TrackGroup("a", audio("1")), subtitles)
        val named = ExternalAudioPeriod(FakePeriod(source), mark).trackGroups

        assertSame(subtitles, named.get(1))
        assertNull(named.get(1).getFormat(0).externalAudio)
        assertNotSame(source.get(0), named.get(0))
    }

    /** The player holds on to the groups it was given, so they have to stay the same ones. */
    @Test
    fun theNamedTracksAreTheSameOnesEveryTime() {
        val period = ExternalAudioPeriod(FakePeriod(TrackGroupArray(TrackGroup("a", audio("1")))), mark)
        assertSame(period.trackGroups, period.trackGroups)
        assertSame(period.trackGroups.get(0), period.trackGroups.get(0))
    }

    /**
     * The player hands a selection back with the group it was given — the named one. The file knows nothing of it,
     * so it has to be asked in terms of its own group, or it would not find the track and play nothing.
     */
    @Test
    fun theFileIsAskedForItsOwnTracks() {
        val own = TrackGroup("a", audio("1"), audio("2", "rus"))
        val file = FakePeriod(TrackGroupArray(own))
        val period = ExternalAudioPeriod(file, mark)
        val named = period.trackGroups.get(0)

        period.selectTracks(
            arrayOf(FixedTrackSelection(named, 1)),
            booleanArrayOf(false),
            arrayOfNulls(1),
            booleanArrayOf(false),
            0,
        )

        val asked = file.asked.single()!!
        assertSame(own, asked.trackGroup)
        assertEquals(1, asked.getIndexInTrackGroup(0))
        assertSame(own.getFormat(1), asked.selectedFormat)
        assertSame(own.getFormat(1), asked.getFormat(0))
    }

    /** A track group this did not name (the subtitles of the file) is passed on untouched. */
    @Test
    fun aSelectionOfWhatWasNotNamedIsPassedOn() {
        val subtitles = TrackGroup("s", Format.Builder().setSampleMimeType(MimeTypes.TEXT_SSA).build())
        val file = FakePeriod(TrackGroupArray(TrackGroup("a", audio("1")), subtitles))
        val period = ExternalAudioPeriod(file, mark)
        val selection = FixedTrackSelection(subtitles, 0)

        period.selectTracks(arrayOf(selection), booleanArrayOf(false), arrayOfNulls(1), booleanArrayOf(false), 0)

        assertSame(selection, file.asked.single())
    }

    @Test
    fun nothingSelectedIsPassedOn() {
        val file = FakePeriod(TrackGroupArray(TrackGroup("a", audio("1"))))
        ExternalAudioPeriod(file, mark)
            .selectTracks(arrayOfNulls(1), booleanArrayOf(false), arrayOfNulls(1), booleanArrayOf(false), 0)
        assertNull(file.asked.single())
    }

    /** The player must be given the period it will play — this one — not the file hidden behind it. */
    @Test
    fun theWrappingPeriodIsTheOneReportedAsPrepared() {
        val file = FakePeriod(TrackGroupArray(TrackGroup("a", audio("1"))))
        val period = ExternalAudioPeriod(file, mark)
        var prepared: MediaPeriod? = null
        var loading: MediaPeriod? = null

        period.prepare(
            object : MediaPeriod.Callback {
                override fun onPrepared(mediaPeriod: MediaPeriod) { prepared = mediaPeriod }
                override fun onContinueLoadingRequested(source: MediaPeriod) { loading = source }
            },
            0,
        )
        file.callback!!.onPrepared(file)
        file.callback!!.onContinueLoadingRequested(file)

        assertSame(period, prepared)
        assertSame(period, loading)
    }
}

/** A media file that remembers what it was asked to play. */
private class FakePeriod(private val groups: TrackGroupArray) : MediaPeriod {
    var asked: Array<out ExoTrackSelection?> = emptyArray()
    var callback: MediaPeriod.Callback? = null

    override fun getTrackGroups(): TrackGroupArray = groups

    override fun selectTracks(
        selections: Array<out ExoTrackSelection?>,
        mayRetainStreamFlags: BooleanArray,
        streams: Array<SampleStream?>,
        streamResetFlags: BooleanArray,
        positionUs: Long,
    ): Long {
        asked = selections
        return positionUs
    }

    override fun prepare(callback: MediaPeriod.Callback, positionUs: Long) {
        this.callback = callback
    }

    override fun maybeThrowPrepareError() = Unit
    override fun discardBuffer(positionUs: Long, toKeyframe: Boolean) = Unit
    override fun readDiscontinuity(): Long = C.TIME_UNSET
    override fun seekToUs(positionUs: Long): Long = positionUs
    override fun getAdjustedSeekPositionUs(positionUs: Long, seekParameters: SeekParameters): Long = positionUs
    override fun getBufferedPositionUs(): Long = C.TIME_END_OF_SOURCE
    override fun getNextLoadPositionUs(): Long = C.TIME_END_OF_SOURCE
    override fun continueLoading(loadingInfo: LoadingInfo): Boolean = false
    override fun isLoading(): Boolean = false
    override fun reevaluateBuffer(positionUs: Long) = Unit
}
