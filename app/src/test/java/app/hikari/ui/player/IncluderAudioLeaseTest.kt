package app.hikari.ui.player

import androidx.media3.common.PlaybackParameters
import androidx.media3.common.Player
import org.junit.Assert.*
import org.junit.Test
import java.lang.reflect.Proxy

class IncluderAudioLeaseTest {
    private class Clock(var pos:Long,val playing:Boolean=false) {
        var lastSeek:Long?=null
        var adds=0
        var removes=0
        var releases=0
        var seeks=0
        var volume=1f
        val player:Player=Proxy.newProxyInstance(Player::class.java.classLoader,arrayOf(Player::class.java)) { instance,m,args ->
            when(m.name){
                "getCurrentPosition" -> pos
                "getDuration" -> 90_000L
                "isPlaying","getPlayWhenReady" -> playing
                "getPlaybackState" -> Player.STATE_READY
                "getPlaybackParameters" -> PlaybackParameters.DEFAULT
                "getVolume" -> volume
                "setVolume" -> { volume=(args!!.single() as Number).toFloat();null }
                "seekTo" -> { seeks++;lastSeek=(args!!.last() as Number).toLong();pos=lastSeek!!;null }
                "addListener" -> { adds++;null }
                "removeListener" -> { removes++;null }
                "release" -> { releases++;null }
                "setPlaybackParameters","pause","play" -> null
                "hashCode" -> System.identityHashCode(this)
                "equals" -> instance===args?.singleOrNull()
                "toString" -> "Clock"
                else -> error(m.name)
            }
        } as Player
    }
    @Test fun leaseIsAbsoluteAndNeverOwnsManualOffset(){
        val v=Clock(10_000);val a=Clock(0);val link=IncluderAudio(v.player,a.player,450)
        assertTrue(link.installVerified(7,-2_000){it in 9_000L until 12_000L})
        assertEquals(8_000L,a.lastSeek);assertEquals(450L,link.offsetMs)
        link.clearVerified(8);assertEquals(8_000L,a.lastSeek)
        v.pos=12_000;link.follow();assertEquals(12_450L,a.lastSeek)
        v.pos=10_000;link.follow(true);assertEquals(10_450L,a.lastSeek)
        assertFalse(link.installVerified(9,1_000){false})
        assertTrue(link.installVerified(10,1_000){true})
        link.offsetMs=-250;link.clearVerified(10);assertEquals(9_750L,a.lastSeek)
    }

    @Test fun gpuRendererReplacementRetainsDonorAndItsExactSignedAudioOffset() {
        val oldPicture=Clock(50_000,playing=true)
        val donor=Clock(13_000,playing=true)
        val newPicture=Clock(50_000,playing=true)
        val link=IncluderAudio(oldPicture.player,donor.player,-37_000)
        link.attach(positioned=true)
        assertEquals(0,donor.seeks)
        link.rebindVideo(newPicture.player)
        assertSame(donor.player,link.audio)
        assertEquals(-37_000L,link.offsetMs)
        assertEquals(0,donor.seeks)
        assertEquals(0,donor.releases)
        assertEquals(1,donor.adds)
        assertEquals(0,donor.removes)
        assertEquals(1,oldPicture.removes)
        assertEquals(1,newPicture.adds)
        link.rebindVideo(newPicture.player)
        assertEquals(1,newPicture.adds)
        // The next actual seek follows the new picture clock with the preserved signed shift.
        oldPicture.pos=82_000
        newPicture.pos=56_000
        link.follow(true)
        assertEquals(19_000L,donor.lastSeek)
        assertEquals(1,donor.seeks)
    }
}
