@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)

package app.hikari.ui.player

import android.os.Looper
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.common.TrackGroup
import androidx.media3.common.Tracks
import androidx.media3.datasource.ByteArrayDataSource
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.ProgressiveMediaSource
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import app.hikari.TestApp
import app.hikari.data.AppSettings
import app.hikari.data.db.EpisodeEntity
import app.hikari.ui.theme.HikariTheme
import eu.kanade.tachiyomi.animesource.AnimeSource
import eu.kanade.tachiyomi.animesource.model.SAnime
import eu.kanade.tachiyomi.animesource.model.SEpisode
import eu.kanade.tachiyomi.animesource.model.Video
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.Semaphore
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.util.concurrent.TimeUnit

@RunWith(AndroidJUnit4::class)
@Config(sdk = [35], application = TestApp::class, qualifiers = "w860dp-h400dp-land-xhdpi")
class IncluderTest {
    @get:Rule val compose = createComposeRule()
    private val ep = EpisodeEntity(id = 7, animeId = 1, url = "7", name = "Серия 7", episodeNumber = 7f)
    private val first = Video("https://a.example/7.mp4", "Studio A 720p", 720)
    private val second = IncluderChoice(2, "Плагин B", "series", "Видео", "Original", "original", 2160,
        Video("https://b.example/7.mp4", "Original 2160p", 2160))
    private val state = PlayerState(episode = ep, sourceId = 1, sourceName = "Плагин A", episodeTitle = ep.name,
        hosters = listOf(HosterItem("Видео", listOf(first))), status = null,
        playback = Playback(1, ep.id, first, emptyMap(), 800, 0, 0),
        includer = IncluderState(options = listOf(second), searched = true))

    @Test fun keepsTheSelectedDubWhenMedia3RenamesTheGroup() {
        val firstDub = Format.Builder().setSampleMimeType("audio/mp4a-latm").setId("1").build()
        val secondDub = firstDub.buildUpon().setId("2").build()
        fun audio(id: String, secondSelected: Boolean) = Tracks(listOf(Tracks.Group(
            TrackGroup(id, firstDub, secondDub), false, intArrayOf(C.FORMAT_HANDLED, C.FORMAT_HANDLED),
            booleanArrayOf(!secondSelected, secondSelected),
        )))
        val chosen = audio("main", true).selectedAudioFormat()
        val merged = audio("1:main", false)
        val override = merged.audioOverride(chosen, null)
        assertEquals(merged.groups.single().mediaTrackGroup, override?.mediaTrackGroup)
        assertEquals(listOf(1), override?.trackIndices)
        assertNull(merged.audioOverride(null, null))
    }

    @Test fun picksExactEpisodeAndNeverGuessesByListPosition() {
        val episodes = listOf(8f, 7.5f, 7f, 6f).map { n -> SEpisode.create().apply { episode_number = n } }
        assertEquals(listOf(episodes[2]), matchingEpisodes(ep, false, episodes))
        assertTrue(matchingEpisodes(ep.copy(episodeNumber = -1f), false, episodes).isEmpty())
        assertTrue(matchingEpisodes(ep, true, listOf(episodes.first())).isEmpty())
    }

    @Test fun restoresNewEpisodeLinkAndNeverSubstitutesAnotherDub() {
        val next = second.copy(video = second.video.copy(videoUrl = "https://b.example/8.mp4"))
        val other = next.copy(dubKey = "other", height = 1080)
        assertEquals(next, listOf(other, next).restore(second, audio = true))
        assertNull(listOf(other).restore(second, audio = true))
        assertEquals(other, listOf(other).restore(second, audio = false))
        assertNull(listOf(next.copy(sourceId = 9)).restore(second, audio = false))
    }

    @Test fun anotherPluginCanOfferQualityWithoutTheChosenDub() = runBlocking {
        val src = object : AnimeSource {
            override val id = 2L
            override val name = "Плагин B"
            override suspend fun getSeasonList(anime: SAnime): List<SAnime> = emptyList()
            override suspend fun getVideoList(episode: SEpisode) = listOf(second.video)
        }
        val option = loadIncluderChoices(src, "series", SEpisode.create(), Semaphore(2)).single()
        assertEquals(2160, option.height)
        assertNotEquals(state.localChoices().single().dubKey, option.dubKey)
    }

    @Test fun panelKeepsCurrentAudioAndAppliesOnlyOnConfirmation() {
        var selected: IncluderPair? = null
        val actions = object : PlayerActions {
            override fun applyIncluder(pair: IncluderPair?) { selected = pair }
            override fun back() = Unit
            override fun next() = Unit
            override fun prev() = Unit
            override fun playEpisode(id: Long) = Unit
            override fun selectVideo(hoster: Int, video: Int) = Unit
            override fun loadHoster(hoster: Int) = Unit
            override fun loadAllHosters() = Unit
            override fun retry() = Unit
            override fun openWebView(url: String) = Unit
            override fun enterPip() = Unit
            override val pipSupported = true
            override fun setSubtitleScale(scale: Float) = Unit
            override var brightness: Float = -1f
        }
        compose.setContent { HikariTheme(AppSettings()) { IncluderPanel(state, actions) {} } }
        compose.onNodeWithText("Видео").performClick()
        compose.onNodeWithText("2160p").performClick()
        assertNull(selected)
        compose.onNodeWithText("Запомнить для следующих серий").performScrollTo().performClick()
        compose.onNodeWithText("Смотреть · 2160p").performScrollTo().performClick()
        assertEquals(first, selected?.audio?.video)
        assertTrue(selected!!.audio.original)
        assertEquals(second, selected?.picture)
        assertTrue(selected!!.remember)
    }

    @Test fun media3SelectsOnlyPictureFromOneMp4AndOnlyAudioFromTheOther() {
        fun mp4(name: String) = ProgressiveMediaSource.Factory {
            ByteArrayDataSource(javaClass.getResourceAsStream("/includer/$name.mp4")!!.use { it.readBytes() })
        }.createMediaSource(MediaItem.fromUri("memory://test/$name.mp4"))
        val player = ExoPlayer.Builder(ApplicationProvider.getApplicationContext<TestApp>()).build()
        try {
            // Read real MP4 track groups without depending on a hardware decoder in Robolectric.
            player.trackSelectionParameters = player.trackSelectionParameters.buildUpon()
                .setTrackTypeDisabled(C.TRACK_TYPE_VIDEO, true).setTrackTypeDisabled(C.TRACK_TYPE_AUDIO, true).build()
            player.setMediaSource(includerSource(mp4("picture"), mp4("sound")), 800L)
            player.prepare()
            val main = shadowOf(Looper.getMainLooper())
            for (i in 0..300) {
                main.idleFor(20, TimeUnit.MILLISECONDS)
                if (player.playbackState == Player.STATE_READY || player.playerError != null) break
                Thread.sleep(10)
            }
            assertNull(player.playerError)
            val groups = player.currentTracks.groups
            assertEquals(64, groups.single { it.type == C.TRACK_TYPE_VIDEO }.getTrackFormat(0).width)
            assertEquals(44100, groups.single { it.type == C.TRACK_TYPE_AUDIO }.getTrackFormat(0).sampleRate)
            assertEquals(800L, player.currentPosition)
            player.seekTo(1600)
            assertEquals(1600L, player.currentPosition)
        } finally {
            player.release()
        }
    }
}
