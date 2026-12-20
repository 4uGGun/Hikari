@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)

package app.hikari.ui.player

import androidx.media3.common.Player

/** Main-thread transport lease: the picture owns playback; a separate donor only follows it. */
internal class QuickSyncPause(private val picture: Player, private val donor: Player) {
    private val resumePicture = picture.playWhenReady

    fun wasPlaying(video: Player): Boolean = video === picture && resumePicture

    fun pause() {
        picture.pause()
        if (donor !== picture && donor.playWhenReady) donor.pause()
    }

    fun ownsPausedRoute(video: Player, audio: Player): Boolean =
        video === picture && audio === donor && !picture.playWhenReady && !donor.playWhenReady

    /** Run only after the owner has revalidated the playback token, route and lifecycle.
     * Applying a shift itself may replace the donor; never directly start its player here. */
    fun restorePicture(video: Player) {
        if (resumePicture && video === picture && !picture.playWhenReady) picture.play()
    }
}
