@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)

package app.hikari.ui.player

import android.content.Context
import android.net.Uri
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.datasource.okhttp.OkHttpDataSource
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.exoplayer.source.MediaSource
import app.hikari.AppContainer
import app.hikari.player.ShortsClip
import app.hikari.player.StreamProbe
import app.hikari.sources.HikariSource
import app.hikari.torrent.TorrServerClient

/** MediaSource setup for the inline Shorts surface. */
object ShortsMediaSourceFactory {
    /**
     * Shorts use generated captions only. Torrent streams are rejected
     * here as a second guard, even though ShortsFeed filters torrent providers before playback resolution.
     */
    fun create(
        context: Context,
        container: AppContainer,
        playback: Playback,
        asHls: Boolean = false,
        clip: ShortsClip? = null,
    ): MediaSource? {
        val video = playback.video
        if (TorrServerClient.streamTarget(video.videoUrl) != null || HikariSource.isPackageTorrent(video.videoUrl)) {
            return null
        }

        val http = OkHttpDataSource.Factory(playback.restrictedClient ?: container.videoClientFor(playback.mediaSourceId))
            .setDefaultRequestProperties(playback.headers)
        // Keep Hikari's per-source domain policy for playlists and caption audio too.
        val dataSource = if (playback.restrictedClient != null) http else DefaultDataSource.Factory(context, http)
        val mediaItem = MediaItem.Builder()
            // A single URI can represent different episodes and clip windows during a player handoff.
            .setMediaId(
                buildString {
                    append("shorts-").append(playback.token)
                    append(if (asHls) "-hls" else "-video")
                    clip?.let { append('-').append(it.startMs).append('-').append(it.endMs) }
                },
            )
            .setUri(Uri.parse(video.videoUrl))
            .setMimeType(if (asHls) MimeTypes.APPLICATION_M3U8 else playback.mimeType ?: StreamProbe.guessMime(video.videoUrl))
            .build()
        val mediaSource = DefaultMediaSourceFactory(dataSource).createMediaSource(mediaItem)
        return if (clip == null) mediaSource else {
            androidx.media3.exoplayer.source.ClippingMediaSource(
                mediaSource,
                clip.startMs * 1_000L,
                clip.endMs * 1_000L,
            )
        }
    }
}
