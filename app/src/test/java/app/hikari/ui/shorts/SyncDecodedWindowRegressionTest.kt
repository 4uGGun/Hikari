@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)

package app.hikari.ui.shorts

import android.os.Looper
import androidx.media3.common.MediaItem
import androidx.media3.datasource.ByteArrayDataSource
import androidx.media3.datasource.DataSource
import androidx.media3.exoplayer.source.ClippingMediaSource
import androidx.media3.exoplayer.source.ProgressiveMediaSource
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import app.hikari.TestApp
import app.hikari.ui.player.IncluderHybridSync
import app.hikari.ui.player.IncluderSync
import app.hikari.ui.player.alignHybrid
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.io.InterruptedIOException
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.time.Duration
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.random.Random

/** Real Media3 clipping and PCM capture; no Android hardware decoder, downloads or media files. */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [35], application = TestApp::class)
class SyncDecodedWindowRegressionTest {
    private val context = ApplicationProvider.getApplicationContext<TestApp>()
    private val scenes = listOf(IncluderSync.Scene("scene one", 9_000), IncluderSync.Scene("scene two", 76_000))
    private val windowMs = 14_000L
    private val rate = 16_000
    private val samplesPerMs = rate / 1_000

    private fun score(): ShortArray = ShortArray(96 * rate).also { score ->
        for (scene in scenes) {
            val rng = Random(scene.startMs)
            val begin = ((scene.startMs - 1_000) * samplesPerMs).toInt()
            val end = ((scene.startMs + windowMs + 1_000) * samplesPerMs).toInt()
            var pos = begin
            while (pos < end) {
                val n = minOf(end - pos, rng.nextInt(1_200, 3_900))
                val f = 2 * PI * rng.nextInt(300, 2_800) / rate
                val g = 2 * PI * rng.nextInt(500, 3_700) / rate
                for (i in 0 until n) {
                    score[pos + i] = ((1 - i.toDouble() / n) * (8_000 * sin(f * i) + 5_000 * sin(g * i))).roundToInt().toShort()
                }
                pos += n
            }
            // A loud 40ms onset inside the requested scene also gives a direct PTS check.
            val start = ((scene.startMs + 2_250) * samplesPerMs).toInt()
            for (i in 0 until 40 * samplesPerMs) {
                score[start + i] = (28_000 * sin(2 * PI * 1_000 * i / rate)).roundToInt().toShort()
            }
        }
    }

    private fun wav(score: ShortArray, lagMs: Int = 0): ByteArray =
        ByteBuffer.allocate(44 + score.size * 2).order(ByteOrder.LITTLE_ENDIAN).apply {
            put("RIFF".toByteArray()); putInt(capacity() - 8); put("WAVEfmt ".toByteArray())
            putInt(16); putShort(1); putShort(1); putInt(rate); putInt(rate * 2); putShort(2); putShort(16)
            put("data".toByteArray()); putInt(capacity() - 44)
            for (i in score.indices) putShort(score.getOrElse(i - lagMs * samplesPerMs) { 0 })
        }.array()

    private fun clip(start: Long, factory: DataSource.Factory): ClippingMediaSource {
        val audio = ProgressiveMediaSource.Factory(factory)
            .createMediaSource(MediaItem.fromUri("memory://sync/episode.wav"))
        return ClippingMediaSource.Builder(audio)
            .setStartPositionMs(start).setEndPositionMs(start + windowMs).build()
    }

    private fun <T> await(task: Deferred<T>): T {
        val main = shadowOf(Looper.getMainLooper())
        try {
            repeat(800) {
                if (task.isCompleted) return runBlocking { task.await() }
                main.idleFor(Duration.ofMillis(15))
                Thread.sleep(10)
            }
            error("Media3 test did not complete")
        } finally {
            if (!task.isCompleted) {
                task.cancel()
                main.idle()
            }
        }
    }

    @Test fun decodedStoryWindowsKeepZeroAndBothOffsetSigns() {
        val score = score()
        val picture = wav(score)
        for (lag in listOf(0, 400, -400)) {
            val audio = if (lag == 0) picture else wav(score, lagMs = lag)
            val reads = mutableListOf<Pair<Long, Boolean>>()
            val task = CoroutineScope(Dispatchers.Main.immediate).async {
                alignHybrid(scenes, samples = { start, donor ->
                    reads += start to donor
                    val source = clip(start) { ByteArrayDataSource(if (donor) audio else picture) }
                    val pcm = captionAudio(context, source, start, windowMs, syncProbe = true, reportProbeIssues = true)
                    assertTrue("window length at $start/$donor: ${pcm.size}", pcm.size in (windowMs * samplesPerMs - 32)..windowMs * samplesPerMs)
                    val onset = pcm.indexOfFirst { abs(it) >= 0.7f }
                    val expected = (2_250 + if (donor) lag else 0) * samplesPerMs
                    assertTrue("PTS at $start/$donor: $onset, expected $expected", abs(onset - expected) <= 32)
                    pcm
                })
            }
            val result = await(task)
            val recovered = (result.decision as? IncluderHybridSync.Offset)?.offsetMs
            assertTrue("expected ${lag}ms; got $result", recovered != null && abs(recovered - lag) <= 25L)
            assertEquals(scenes.flatMap { listOf(it.startMs to false, it.startMs to true) }, reads)
        }
    }

    @Test fun enclosingDeadlineCancelsAStalledDecodeWithoutReturningSamples() {
        val data = wav(ShortArray(30 * rate))
        val entered = CountDownLatch(1)
        val release = CountDownLatch(1)
        val source = clip(scenes.first().startMs) {
            val input = ByteArrayDataSource(data)
            object : DataSource by input {
                override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
                    entered.countDown()
                    try {
                        release.await(3, TimeUnit.SECONDS)
                    } catch (_: InterruptedException) {
                        throw InterruptedIOException()
                    }
                    return input.read(buffer, offset, length)
                }
            }
        }
        try {
            val task = CoroutineScope(Dispatchers.Main.immediate).async {
                withTimeoutOrNull(1_000L) {
                    captionAudio(context, source, scenes.first().startMs, windowMs, syncProbe = true, reportProbeIssues = true)
                }
            }
            assertNull(await(task))
            assertEquals("the source had to be actively blocked during cancellation", 0L, entered.count)
        } finally {
            release.countDown()
        }
    }
}
