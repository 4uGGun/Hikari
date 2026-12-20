package app.hikari.ui.player

import androidx.media3.common.Player
import java.lang.reflect.Proxy
import org.junit.Assert.*
import org.junit.Test

/** The real activity's explicit pause/restore lease, independent of codec/buffer state. */
class QuickSyncPauseTest {
    private class PlaybackPort(var playIntent:Boolean) {
        var stops=0
        var starts=0
        val player:Player=Proxy.newProxyInstance(Player::class.java.classLoader,arrayOf(Player::class.java)){ self,method,args ->
            when(method.name){
                "pause" -> { stops++;playIntent=false;null }
                "play" -> { starts++;playIntent=true;null }
                "getPlayWhenReady" -> playIntent
                "isPlaying" -> false // These fixtures are buffering: play *intent* is what matters.
                "hashCode" -> System.identityHashCode(self)
                "equals" -> self===args?.singleOrNull()
                "toString" -> "Quick-sync playback port"
                else -> error(method.name)
            }
        } as Player
    }

    @Test fun explicitPauseStopsBothClocksButNormalCompletionRestoresOnlyPictureIntent() {
        val picture=PlaybackPort(true)
        val donor=PlaybackPort(true)
        val lease=QuickSyncPause(picture.player,donor.player)
        assertFalse(lease.ownsPausedRoute(picture.player,donor.player))
        lease.pause()
        assertTrue(lease.ownsPausedRoute(picture.player,donor.player))
        assertEquals(1,picture.stops)
        assertEquals(1,donor.stops)
        lease.restorePicture(picture.player)
        lease.restorePicture(picture.player)
        assertEquals(1,picture.starts)
        assertEquals(0,donor.starts)
    }

    @Test fun startingWithAUserPausedPictureNeverRestartsIt() {
        val picture=PlaybackPort(false)
        val lease=QuickSyncPause(picture.player,picture.player)
        lease.pause()
        assertEquals(1,picture.stops)
        assertTrue(lease.ownsPausedRoute(picture.player,picture.player))
        lease.restorePicture(picture.player)
        assertFalse(picture.playIntent)
        assertEquals(0,picture.starts)
    }

    @Test fun replacingEitherClockOrDirectUserResumeInvalidatesTheOwnedPause() {
        val picture=PlaybackPort(true)
        val donor=PlaybackPort(true)
        val replacement=PlaybackPort(false)
        val lease=QuickSyncPause(picture.player,donor.player)
        lease.pause()
        assertFalse(lease.ownsPausedRoute(replacement.player,donor.player))
        assertFalse(lease.ownsPausedRoute(picture.player,replacement.player))
        lease.restorePicture(replacement.player)
        assertEquals(0,replacement.starts)
        assertEquals(0,picture.starts)
        picture.playIntent=true
        assertFalse(lease.ownsPausedRoute(picture.player,donor.player))
    }
}
