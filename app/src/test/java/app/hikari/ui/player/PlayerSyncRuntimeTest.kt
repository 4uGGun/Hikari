@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)

package app.hikari.ui.player

import android.os.Looper
import androidx.compose.runtime.MutableState
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.Player
import androidx.media3.common.TrackSelectionOverride
import androidx.media3.datasource.ByteArrayDataSource
import androidx.media3.datasource.DataSource
import androidx.media3.decoder.DecoderInputBuffer
import androidx.media3.exoplayer.BaseRenderer
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.FormatHolder
import androidx.media3.exoplayer.RendererCapabilities
import androidx.media3.exoplayer.RenderersFactory
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.test.ext.junit.runners.AndroidJUnit4
import app.hikari.AppContainer
import app.hikari.TestApp
import eu.kanade.tachiyomi.animesource.model.Video
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.util.concurrent.TimeUnit
import java.util.zip.GZIPInputStream

@RunWith(AndroidJUnit4::class)
@Config(sdk = [35], application = TestApp::class)
class PlayerSyncRuntimeTest {
    @Test fun absoluteSignedOffsetKeepsPositionPauseAndSecondSameLanguageDub() {
        val pictureBytes = javaClass.getResourceAsStream("/includer/picture.mp4")!!.use { it.readBytes() }
        // Generated PCM, not a licensed stream: 3 s of 400 Hz + 800 Hz, each in its own
        // Matroska track at 8 kHz, with the same Russian language tag.
        val donorBytes = GZIPInputStream(javaClass.getResourceAsStream("/includer/dual-russian.mka.gz")!!)
            .use { it.readBytes() }
        val pictureFile = Video("https://fixture.invalid/picture.mp4", "Picture")
        val donorFile = Video("https://fixture.invalid/dual-russian.mka", "Two dubs")

        // No network access: the production separate-player factory reopens these exact bytes.
        val files = mapOf("/picture.mp4" to pictureBytes, "/dual-russian.mka" to donorBytes)
        val client = OkHttpClient.Builder().addInterceptor { chain ->
            val request = chain.request()
            val bytes = files.getValue(request.url.encodedPath)
            val requested = request.header("Range")?.removePrefix("bytes=")?.split('-', limit = 2)
            val from = requested?.get(0)?.toIntOrNull() ?: 0
            val through = requested?.getOrNull(1)?.toIntOrNull()?.coerceAtMost(bytes.lastIndex) ?: bytes.lastIndex
            check(from in 0..through && through <= bytes.lastIndex)
            Response.Builder().request(request).protocol(Protocol.HTTP_1_1)
                .code(if (requested == null) 200 else 206).message("Fixture")
                .apply { if (requested != null) header("Content-Range", "bytes ${from}-${through}/${bytes.size}") }
                .body(bytes.copyOfRange(from, through + 1).toResponseBody()).build()
        }.build()
        val picture = stream(1, pictureFile, MimeTypes.VIDEO_MP4, client)
        val donor = stream(2, donorFile, MimeTypes.AUDIO_MATROSKA, client)
        val pb = Playback(1, 7L, pictureFile, emptyMap(), 800, 0, 0,
            mix = IncluderMix(donor, picture, remember = false), resumePlaying = false)
        val controller = Robolectric.buildActivity(PlayerActivity::class.java)
        val activity = controller.get()
        val container = AppContainer(activity.application)
        val factory = viewModelFactory { initializer { PlayerViewModel(container) } }
        val vm = ViewModelProvider(activity, factory)[PlayerViewModel::class.java]
        val player = ExoPlayer.Builder(activity, RenderersFactory { _, _, _, _, _ ->
            arrayOf(SampleReader(C.TRACK_TYPE_VIDEO), SampleReader(C.TRACK_TYPE_AUDIO))
        }).build()
        val listener = activity.field("listener").get(activity) as Player.Listener

        try {
            val sources = DefaultMediaSourceFactory(DataSource.Factory {
                ByteArrayDataSource { uri -> files.getValue(requireNotNull(uri.encodedPath)) }
            })
            fun source(file: Video, mime: String) = sources.createMediaSource(
                MediaItem.Builder().setUri(file.videoUrl).setMimeType(mime).build(),
            )
            player.setMediaSource(includerSource(
                source(pictureFile, MimeTypes.VIDEO_MP4), source(donorFile, MimeTypes.AUDIO_MATROSKA),
            ), 800)
            player.prepare()
            waitFor("initial merged playback", player) { player.playbackState == Player.STATE_READY }

            val dubs = player.currentTracks.groups.filter { it.type == C.TRACK_TYPE_AUDIO }
            assertEquals(2, dubs.size)
            val first = dubs[0].getTrackFormat(0)
            val second = dubs[1].getTrackFormat(0)
            assertNotNull(first.language)
            assertEquals(first.language, second.language)
            assertNotEquals(first.id, second.id)
            assertTrue(dubs.all { it.isTrackSupported(0) })
            player.trackSelectionParameters = player.trackSelectionParameters.buildUpon()
                .setOverrideForType(TrackSelectionOverride(dubs[1].mediaTrackGroup, 0)).build()
            waitFor("non-default Russian dub", player) { player.currentTracks.selectedAudioFormat() == second }

            // Only seed an already prepared activity; no UI/app startup, catalogue, or online
            // plugin. From Apply onwards all code, player callbacks and restoration are real.
            @Suppress("UNCHECKED_CAST")
            val state = vm.field("_state").get(vm) as MutableStateFlow<PlayerState>
            state.value = PlayerState(playback = pb)
            @Suppress("UNCHECKED_CAST")
            val playerState = activity.field("mainPlayer\$delegate").get(activity) as MutableState<ExoPlayer?>
            playerState.value = player
            activity.field("current").set(activity, pb)
            activity.field("activeSyncTrack").set(activity, requireNotNull(activity.invoke("syncTrackNow")))
            player.addListener(listener)
            val actions = activity.field("actions").get(activity) as PlayerActions
            val apply = activity.javaClass.getDeclaredMethod("applyPlaybackOffset",
                Playback::class.java, Long::class.javaPrimitiveType).apply { isAccessible = true }
            assertEquals(false, apply.invoke(activity, pb.copy(token = 2), 4_850L))
            assertEquals(0L, actions.appliedAudioOffsetMs)
            assertEquals(true, apply.invoke(activity, pb, -50L))
            waitFor("separate playback after the signed result", player) {
                actions.separateAudio?.playerError?.let { throw it }
                player.playbackState == Player.STATE_READY &&
                    actions.separateAudio?.playbackState == Player.STATE_READY
            }
            val sound = requireNotNull(actions.separateAudio)
            assertEquals(-50L, actions.appliedAudioOffsetMs)
            assertEquals(800L, player.currentPosition)
            assertEquals(750L, sound.currentPosition)
            assertEquals(second.language, sound.currentTracks.selectedAudioFormat()?.language)
            assertEquals(second.id?.removePrefix("1:"), sound.currentTracks.selectedAudioFormat()?.id)
            assertFalse(player.playWhenReady)
            assertEquals(true, apply.invoke(activity, pb, 50L))
            waitFor("opposite absolute shift", player) { sound.currentPosition == 850L }
            assertEquals(50L, actions.appliedAudioOffsetMs)
            assertEquals(800L, player.currentPosition)
            assertEquals(second.id?.removePrefix("1:"), sound.currentTracks.selectedAudioFormat()?.id)
            assertFalse(player.playWhenReady)
            assertEquals(pb, state.value.playback)
        } finally {
            player.removeListener(listener)
            activity.invoke("clearIncluder", Boolean::class.javaPrimitiveType!!, false)
            player.release()
            activity.viewModelStore.clear()
            container.scope.cancel()
        }
    }

    private fun stream(id: Long, video: Video, mime: String, client: OkHttpClient) = IncluderStream(
        IncluderChoice(id, "Fixture", "", "", "", "", 0, video), video, emptyMap(), mime, client,
    )

    private fun waitFor(where: String, player: Player, predicate: () -> Boolean) {
        val main = shadowOf(Looper.getMainLooper())
        repeat(300) {
            main.idleFor(15, TimeUnit.MILLISECONDS)
            player.playerError?.let { throw AssertionError(where, it) }
            if (predicate()) return
            Thread.sleep(10)
        }
        fail("$where did not become ready (picture state ${player.playbackState})")
    }

    private fun Any.field(name: String) = javaClass.getDeclaredField(name).apply { isAccessible = true }
    private fun Any.invoke(name: String) = javaClass.getDeclaredMethod(name).apply { isAccessible = true }.invoke(this)
    private fun Any.invoke(name: String, type: Class<*>, value: Any) =
        javaClass.getDeclaredMethod(name, type).apply { isAccessible = true }.invoke(this, value)

    /** Read actual fixture samples; no video codec is needed in the host JVM. */
    private class SampleReader(type: Int) : BaseRenderer(type) {
        private val buffer = DecoderInputBuffer(DecoderInputBuffer.BUFFER_REPLACEMENT_MODE_NORMAL)
        private val holder = FormatHolder()
        private var readAny = false
        override fun getName() = "FixtureSampleReader"
        override fun supportsFormat(format: Format) = RendererCapabilities.create(
            if (MimeTypes.getTrackType(format.sampleMimeType) == trackType) C.FORMAT_HANDLED else C.FORMAT_UNSUPPORTED_TYPE,
        )
        override fun isReady() = readAny || isSourceReady
        override fun isEnded() = hasReadStreamToEnd() && isCurrentStreamFinal
        override fun render(positionUs: Long, elapsedRealtimeUs: Long) {
            buffer.clear()
            if (readSource(holder, buffer, 0) == C.RESULT_BUFFER_READ && !buffer.isEndOfStream) readAny = true
        }
    }
}
