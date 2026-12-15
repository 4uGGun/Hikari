package app.hikari.ui.player

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performImeAction
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextReplacement
import androidx.test.ext.junit.runners.AndroidJUnit4
import app.hikari.TestApp
import app.hikari.data.AppSettings
import app.hikari.data.db.EpisodeEntity
import app.hikari.ui.theme.HikariTheme
import eu.kanade.tachiyomi.animesource.model.SAnime
import eu.kanade.tachiyomi.animesource.model.SEpisode
import eu.kanade.tachiyomi.animesource.model.Video
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

@RunWith(AndroidJUnit4::class)
@Config(sdk = [35], application = TestApp::class, qualifiers = "w860dp-h400dp-land-xhdpi")
class IncluderBrowserPanelTest {
    @get:Rule val compose = createComposeRule()

    private val current = EpisodeEntity(id = 7, animeId = 1, url = "7", name = "Серия 7", episodeNumber = 7f)
    private val video = Video("https://a.example/7.mp4", "Studio A 720p", 720)
    private val state = PlayerState(animeTitle = "Текущий тайтл", episode = current, episodeTitle = current.name,
        sourceId = 1, sourceName = "Плагин A", hosters = listOf(HosterItem("Видео", listOf(video))),
        playback = Playback(1, current.id, video, emptyMap(), 800, 0, 0), status = null)
    private val remote = IncluderSource(2, "Плагин B", "ru")
    private val anime = SAnime.create().apply { title = "Другое аниме"; url = "other" }
    private val episode = SEpisode.create().apply { name = "Глава 8"; url = "other/8"; episode_number = 8f }
    private val external = IncluderChoice(remote.id, remote.name, anime.url, "Видео", "Studio B", "b", 2160,
        Video("https://b.example/8.mp4", "Studio B 2160p", 2160),
        manualTitle = anime, manualEpisode = episode.name, canRemember = false)
    private var browser by mutableStateOf(IncluderBrowser())
    private var selected: IncluderPair? = null
    private var closed = false
    private var autoSearches = 0

    // Real navigation reducer; only the network results are fixtures.
    private val actions = object : PlayerActions {
        override fun browseIncluder(request: IncluderRequest) {
            val next = requireNotNull(browser.begin(request, state.animeTitle))
            browser = when (request) {
                IncluderRequest.Sources -> IncluderBrowser(sources = listOf(IncluderSource(1, "Плагин A", "ru"), remote))
                is IncluderRequest.Search -> next.copy(titles = if (next.query == "other") listOf(anime) else emptyList())
                is IncluderRequest.Title -> next.copy(episodes = listOf(episode))
                is IncluderRequest.Episode -> next.copy(choices = listOf(external))
                else -> next
            }.copy(loading = false)
        }
        override fun findIncluder(refresh: Boolean) { autoSearches++ }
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

    private fun tap(text: String) = compose.onNodeWithText(text).performScrollTo().performClick()

    private fun openBrowser() {
        compose.setContent {
            HikariTheme(AppSettings()) { IncluderPanel(state.copy(includerBrowser = browser), actions) { closed = true } }
        }
        tap("Выбрать источник")
        tap(remote.name)
        assertEquals(remote.id, browser.sourceId)
        compose.onNode(hasSetTextAction()).performTextReplacement(" other ")
        compose.onNode(hasSetTextAction()).performImeAction()
        tap(anime.title)
        tap(episode.name)
        assertEquals(0, autoSearches)
    }

    @Test fun manualDubKeepsOriginalVideoAndDoesNotPersistMismatchedEpisode() {
        openBrowser()
        tap(external.label)
        assertNull(selected)
        assertFalse(closed)
        compose.onNodeWithText("Запомнить для следующих серий").assertDoesNotExist()
        tap("Смотреть · 720p")
        assertTrue(closed)
        assertEquals(external, selected?.audio)
        assertEquals(video, selected?.picture?.video)
        assertFalse(requireNotNull(selected).remember)
    }

    @Test fun backReturnsToEpisodesAndChoosingPictureLeavesCurrentAudioAlone() {
        openBrowser()
        compose.onNodeWithContentDescription("Назад").performClick()
        tap(episode.name)
        tap("Видео")
        tap("2160p")
        assertNull(selected)
        tap("Смотреть · 2160p")
        assertEquals(video, selected?.audio?.video)
        assertEquals(external, selected?.picture)
    }

    @Test fun changingListingsClearsUnsubmittedSearchWithoutSearchingOtherSources() {
        val supported = remote.copy(supportsPopular = true, supportsLatest = true)
        val recent = SAnime.create().apply { title = "Свежая серия"; url = "latest" }
        val listingActions = object : PlayerActions by actions {
            override fun browseIncluder(request: IncluderRequest) {
                val next = requireNotNull(browser.begin(request, state.animeTitle))
                browser = when (request) {
                    IncluderRequest.Sources -> IncluderBrowser(sources = listOf(supported))
                    IncluderRequest.Popular -> next.copy(titles = listOf(anime))
                    IncluderRequest.Latest -> next.copy(titles = listOf(recent))
                    else -> next
                }.copy(loading = false)
            }
        }
        compose.setContent {
            HikariTheme(AppSettings()) { IncluderPanel(state.copy(includerBrowser = browser), listingActions) {} }
        }
        tap("Выбрать источник")
        tap(supported.name)
        tap("Популярное")
        compose.onNodeWithText(anime.title).assertExists()
        compose.onNode(hasSetTextAction()).performTextReplacement("draft")
        tap("Новое")
        compose.onNodeWithText(recent.title).assertExists()
        compose.onNodeWithText("draft").assertDoesNotExist()
        // Re-selecting the same listing must also discard an unsubmitted query.
        compose.onNode(hasSetTextAction()).performTextReplacement("draft")
        tap("Новое")
        compose.onNodeWithText(recent.title).assertExists()
        assertEquals(0, autoSearches)
        assertNull(selected)
    }
}
