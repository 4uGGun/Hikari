package app.hikari.ui.player
import org.junit.Test
import org.junit.Assert.*
import kotlin.math.abs
class PlayingHostTest {
    @Test fun scheduledScopesUseAVodInteriorNotAnOffsetOrEpisodeIdentity(){
        assertNull(playingStarts(3_000,100_000))
        for(c in listOf(0,-40_000,40_000)){
            val a=playingStarts(8_000,1_320_000,c)!!
            assertEquals(2,a.size);assertTrue(a[1]-a[0]>=50_000)
            for(s in a) {assertTrue(s>=150_000);assertTrue(s+c>=150_000);assertTrue(s+c+40_000<=1_320_000-90_000)}
        }
        assertNull(playingStarts(2_000,1_320_000,65_000))
    }
    @Test fun sparseWideAllowsLaterDecodedPtsWithoutChangingTheirTimestamp() {
        val start = 180_000L
        val rows = List(25) { i ->
            val request = start + i * 400L
            VideoFrame(request + 145L, ByteArray(1024), requestedTimeMs = request)
        }
        assertTrue(widePlayingCoverage(start, 10_000L, 400L, 32, rows))
        assertFalse(widePlayingCoverage(start, 10_000L, 400L, 32,
            rows.toMutableList().apply { this[12] = this[12].copy(timeMs = this[12].requestedTimeMs!! + 151L) }))
    }

    @Test fun actualPtsRequiredAndFramesComplete(){
        val s=160_000L
        fun frame(i:Int)=VideoFrame(s+i*100+16,ByteArray(1024),requestedTimeMs=s+i*100)
        val f=List(400,::frame)
        assertTrue(completePlaying(s,f));assertFalse(completePlaying(s,f.dropLast(21)))
        assertFalse(completePlaying(s,f.filterIndexed{i,_->i !in 110..135}))
        assertFalse(completePlaying(s,listOf(f[0])+f))
        assertFalse(completePlaying(s,emptyList()))
    }
}
