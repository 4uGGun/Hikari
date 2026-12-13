package app.hikari.player

import androidx.media3.common.PlaybackException
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.HttpDataSource
import app.hikari.ui.player.PlaybackProblem
import app.hikari.ui.player.PlayerActivity
import app.hikari.ui.player.PlayerRecovery
import app.hikari.ui.player.exhaustedVideoProblem
import app.hikari.ui.player.primaryPlayerRecovery
import app.hikari.ui.player.probeProblem
import app.hikari.ui.player.sourceLoadingProblem
import eu.kanade.tachiyomi.network.HttpException
import java.io.IOException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

@RunWith(androidx.test.ext.junit.runners.AndroidJUnit4::class)
@Config(sdk = [35], application = app.hikari.TestApp::class)
class PlaybackProblemTest {
    @Test
    fun sourceTimeoutAndNetworkFailureAreDistinct() {
        assertEquals(PlaybackProblem.SourceTimeout, sourceLoadingProblem(IOException(SocketTimeoutException())))
        assertEquals(PlaybackProblem.Network, sourceLoadingProblem(IOException(UnknownHostException())))
        assertEquals(PlaybackProblem.SourceUnavailable, sourceLoadingProblem(HttpException(404)))
        assertEquals(PlaybackProblem.SourceTimeout, sourceLoadingProblem(HttpException(504)))
    }

    @Test
    fun expiredStreamRefreshesTheLinkButServerOutageRetriesPlayback() {
        val expired = PlayerActivity.playbackProblem(httpError(410))
        assertEquals(PlaybackProblem.VideoLinkUnavailable, expired)
        assertEquals(PlayerRecovery.RefreshLink, primaryPlayerRecovery(expired.recovery, hasVideoChoices = false))
        val outage = PlayerActivity.playbackProblem(httpError(503))
        assertEquals(PlaybackProblem.VideoServerUnavailable, outage)
        assertEquals(PlayerRecovery.Retry, primaryPlayerRecovery(outage.recovery, hasVideoChoices = true))
    }

    @Test
    fun formatFailureOffersAnotherVideoOnlyIfThereIsOne() {
        val problem = PlayerActivity.playbackProblem(PlaybackException(
            "bad manifest", null, PlaybackException.ERROR_CODE_PARSING_MANIFEST_MALFORMED,
        ))
        assertEquals(PlaybackProblem.VideoFormat, problem)
        assertEquals(PlayerRecovery.ChooseVideo, primaryPlayerRecovery(problem.recovery, hasVideoChoices = true))
        assertEquals(PlayerRecovery.Retry, primaryPlayerRecovery(problem.recovery, hasVideoChoices = false))
    }

    @Test
    fun noVariantsIsNotAConnectionFailureAndOffersGoingBack() {
        val problem = exhaustedVideoProblem(emptyList())
        assertEquals(PlaybackProblem.NoVariants, problem)
        assertEquals(PlayerRecovery.Back, primaryPlayerRecovery(problem.recovery, hasVideoChoices = false))
    }

    @Test
    fun preflightPreservesACommonFailureButDoesNotGuessForMixedFailures() {
        val badLink = probeProblem("сервер ответил 403")
        val notVideo = probeProblem("вместо видео пришла веб-страница")
        assertEquals(PlaybackProblem.VideoLinkUnavailable, badLink)
        assertEquals(PlaybackProblem.VideoFormat, notVideo)
        assertEquals(badLink, exhaustedVideoProblem(listOf(badLink, badLink)))
        assertEquals(PlaybackProblem.NoPlayableVariants, exhaustedVideoProblem(listOf(badLink, notVideo)))
    }

    private fun httpError(code: Int): PlaybackException {
        val answer = HttpDataSource.InvalidResponseCodeException(
            code, "HTTP $code", null, emptyMap(),
            DataSpec.Builder().setUri("https://example.org/video").build(), ByteArray(0),
        )
        return PlaybackException("load error", IOException(answer), PlaybackException.ERROR_CODE_IO_BAD_HTTP_STATUS)
    }
}
