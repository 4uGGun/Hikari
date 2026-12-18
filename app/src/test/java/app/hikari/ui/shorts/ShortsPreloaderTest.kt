@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)

package app.hikari.ui.shorts

import android.os.Looper
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.TrackGroup
import androidx.media3.common.Tracks
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.datasource.ByteArrayDataSource
import androidx.media3.datasource.DataSource
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.ClippingMediaSource
import androidx.media3.exoplayer.source.ProgressiveMediaSource
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import app.hikari.TestApp
import app.hikari.ui.player.SyncProbeFailure
import app.hikari.ui.player.SyncProbeIssue
import app.hikari.ui.player.sameProbeTrack
import app.hikari.ui.player.uniqueProbeTrack
import app.hikari.player.ShortsEpisode
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

@RunWith(AndroidJUnit4::class)
@Config(sdk = [35], application = TestApp::class)
class ShortsPreloaderTest {
    private val context = ApplicationProvider.getApplicationContext<TestApp>()
    private val renderers = DefaultRenderersFactory(context)
    private val feed = ShortsSessionState(episodes = List(10) { ShortsEpisode(it.toLong(), it.toLong()) })

    @Test fun unavailableClipsDoNotCountTowardsTheNextFive() {
        val state = feed.copy(failed = setOf(0, 2, 3, 6))
        assertEquals(listOf(1, 4, 5, 7, 8), state.ahead(-1))
        assertEquals(listOf(4, 5, 7, 8, 9), state.ahead(1))
        assertEquals(listOf(1, 4, 5, 7, 8, 9), state.visibleIndices())
        assertTrue(feed.copy(failed = feed.episodes.indices.toSet()).ahead(-1).isEmpty())
    }

    // A real seekable PCM stream. No network or hardware codec required.
    private val wav = ByteBuffer.allocate(44 + 20 * 16_000).order(ByteOrder.LITTLE_ENDIAN).apply {
        put("RIFF".toByteArray()); putInt(capacity() - 8); put("WAVEfmt ".toByteArray())
        putInt(16); putShort(1); putShort(1); putInt(8_000); putInt(16_000); putShort(2); putShort(16)
        put("data".toByteArray()); putInt(capacity() - 44)
    }.array()

    private fun stream(
        index: Int,
        readBytes: AtomicInteger = AtomicInteger(),
        gate: CountDownLatch? = null,
    ) = ProgressiveMediaSource.Factory {
        val input = ByteArrayDataSource(wav)
        object : DataSource by input {
            override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
                gate?.await(12, TimeUnit.SECONDS)
                return input.read(buffer, offset, length).also { if (it > 0) readBytes.addAndGet(it) }
            }
        }
    }.createMediaSource(MediaItem.fromUri("memory://shorts/$index.wav"))

    private fun waitFor(condition: () -> Boolean) {
        val main = shadowOf(Looper.getMainLooper())
        repeat(400) {
            main.idleFor(25, TimeUnit.MILLISECONDS)
            if (condition()) return
            Thread.sleep(10)
        }
        assertTrue(condition())
    }

    @Test fun captionDecoderReadsOnlySelectedEpisodeWindow() {
        val data = wav.copyOf()
        for (i in 4 * 8000 until 6 * 8000) data[44 + i * 2 + 1] = 64
        val media = ProgressiveMediaSource.Factory { ByteArrayDataSource(data) }
            .createMediaSource(MediaItem.fromUri("memory://shorts/audio.wav"))
        val clip = ClippingMediaSource(media, 4_000_000L, 6_000_000L)
        val audio = CoroutineScope(Dispatchers.Main.immediate).async { captionAudio(context, clip, 4000, 2000) }
        waitFor { audio.isCompleted }
        val samples = runBlocking { audio.await() }
        assertTrue("samples = " + samples.size, samples.size in 31_000..32_000)
        assertTrue("nonzero = " + samples.count { it == 0.5f }, samples.count { it == 0.5f } > 30_000)
    }

    @Test fun syncDecoderPreservesEpisodeClockAndRejectsMismatchedClipOrigins() {
        val data = wav.copyOf()
        for (i in 8 * 8_000 until 10 * 8_000) data[44 + i * 2 + 1] = 64
        fun read(declaredStart: Long): FloatArray {
            val media = ProgressiveMediaSource.Factory { ByteArrayDataSource(data) }
                .createMediaSource(MediaItem.fromUri("memory://sync/episode.wav"))
            val clip = ClippingMediaSource.Builder(media).setStartPositionMs(4_000).setEndPositionMs(18_000).build()
            val audio = CoroutineScope(Dispatchers.Main.immediate).async {
                captionAudio(context, clip, declaredStart, 14_000, syncProbe = true)
            }
            waitFor { audio.isCompleted }
            return runBlocking { audio.await() }
        }
        val samples = read(4_000)
        assertTrue("size = " + samples.size, samples.size in 223_000..224_000)
        val onset = samples.indexOfFirst { it == 0.5f }
        assertTrue("onset = $onset", onset in 63_968..64_032)
        assertTrue(read(3_999).isEmpty())
    }

    @Test fun wrongClipAndMissingSelectedTrackHaveDifferentSanitizedReasons() {
        fun read(declaredStart: Long, preferred: Format?): SyncProbeIssue? {
            val clip = ClippingMediaSource.Builder(stream(1)).setStartPositionMs(4_000).setEndPositionMs(14_000).build()
            val task = CoroutineScope(Dispatchers.Main.immediate).async {
                try {
                    captionAudio(context, clip, declaredStart, 10_000, preferred,
                        syncProbe = true, reportProbeIssues = true)
                    null
                } catch (e: SyncProbeFailure) { e.issue }
            }
            waitFor { task.isCompleted }
            return runBlocking { task.await() }
        }
        assertEquals(SyncProbeIssue.NOT_SEEKABLE, read(3_999, null))
        assertEquals(SyncProbeIssue.TRACK_CHANGED, read(4_000,
            Format.Builder().setId("not-the-playing-track").setSampleMimeType("audio/mpeg").build()))
    }

    @Test fun sameNamedTracksNeedAUniqueSupportedIdentityOnTheProbe() {
        val a = Format.Builder().setSampleMimeType("audio/mp4a-latm").setLanguage("ru").setLabel("Студия").setId("A").build()
        val b = a.buildUpon().setId("B").build()
        fun tracks(vararg formats: Format) = Tracks(listOf(Tracks.Group(
            TrackGroup("probe", *formats), false, IntArray(formats.size) { C.FORMAT_HANDLED },
            BooleanArray(formats.size) { it == 0 },
        )))
        assertFalse(sameProbeTrack(a, b))
        assertFalse(sameProbeTrack(a, null))
        assertEquals(listOf(1), tracks(a, b).uniqueProbeTrack(b)?.trackIndices)
        assertEquals(null, tracks(a, b, b).uniqueProbeTrack(b))
    }

    @Test fun fullCaptionWindowDoesNotWaitForRealtimePlayback() {
        val clip = ClippingMediaSource(stream(1), 4_000_000L, 16_000_000L)
        val audio = CoroutineScope(Dispatchers.Main.immediate).async { captionAudio(context, clip, 4000, 12000) }
        waitFor { audio.isCompleted }
        val samples = runBlocking { audio.await() }
        assertTrue("samples = " + samples.size, samples.size in 191_000..192_000)
    }

    @Test fun playerReplaysTheSameClippedSourceTwice() {
        val queue = ShortsPreloader(context, renderers)
        val player = queue.buildPlayer(ExoPlayer.Builder(context, renderers))
        try {
            // Let ExoPlayer advance its own clock without requiring an audio output device.
            player.trackSelectionParameters = player.trackSelectionParameters.buildUpon()
                .setTrackTypeDisabled(C.TRACK_TYPE_AUDIO, true).build()
            assertTrue(queue.attach(player, 0, 0L) { ClippingMediaSource(stream(0), 4_000_000L, 5_000_000L) })
            player.play()
            repeat(2) {
                waitFor { player.playbackState == Player.STATE_ENDED || player.playerError != null }
                assertEquals(null, player.playerError)
                assertEquals(1_000L, player.duration)
                assertTrue(player.replayCompletedClip(1_000L))
                assertEquals(0L, player.currentPosition)
                assertTrue(player.playWhenReady)
            }
        } finally {
            player.release()
            queue.release()
        }
    }

    @Test fun extractsDurationWithoutAPlayer() {
        val queue = ShortsPreloader(context, renderers)
        try {
            val duration = CoroutineScope(Dispatchers.Main.immediate).async { queue.probeDuration(stream(1)) }
            waitFor { duration.isCompleted }
            assertEquals(20_000L, runBlocking { duration.await() })
        } finally {
            queue.release()
        }
    }

    @Test fun stalledFirstSourceDoesNotBlockTheOtherFour() {
        val queue = ShortsPreloader(context, renderers)
        val gate = CountDownLatch(1)
        val bytes = List(6) { AtomicInteger() }
        try {
            for (i in feed.ahead(0)) {
                queue.enqueue(i, 0L) { stream(i, bytes[i], if (i == 1) gate else null) }
            }
            waitFor { (2..5).all { bytes[it].get() >= 160_000 } }
            assertEquals(0, bytes[1].get())
            gate.countDown()
            waitFor { bytes[1].get() >= 160_000 }
        } finally {
            gate.countDown()
            queue.release()
        }
    }

    @Test fun fiveClipsReadMediaAndSurviveTheNextSwipe() {
        val queue = ShortsPreloader(context, renderers)
        val player = queue.buildPlayer(ExoPlayer.Builder(context, renderers))
        val bytes = List(7) { AtomicInteger() }
        fun enqueue(page: Int) {
            for (i in feed.ahead(page)) {
                queue.enqueue(i, 0L) {
                    check(bytes[i].get() == 0) { "Restarted clip $i" }
                    ClippingMediaSource(stream(i, bytes[i]), 2_000_000, 18_000_000)
                }
            }
        }
        try {
            assertEquals((1..5).toList(), feed.ahead(0))
            enqueue(0)
            waitFor { (1..5).all { bytes[it].get() >= 160_000 } }
            assertEquals(0, bytes[6].get())
            assertTrue(queue.attach(player, 1, 0L) { error("Lost preloaded clip") })
            queue.retain(2..6)
            enqueue(1)
            waitFor { bytes[6].get() >= 160_000 && player.bufferedPosition > 0 }
            assertFalse(player.playWhenReady)
            queue.retain(5..9)
            assertFalse(queue.attach(player, 2, 0L) { null })
            assertTrue(queue.attach(player, 5, 0L) { error("Lost clip during rapid swipe") })
        } finally {
            player.release()
            queue.release()
        }
    }
}
