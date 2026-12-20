package hikari.syncnet

import java.util.concurrent.CancellationException
import org.junit.Assert.*
import org.junit.Test

class V4WideDensityTest {
    private val key = AutoEvidence.Key("picture","dub","episode","period",4)
    private val widthMs = 14_000L

    private fun probes(dense:Boolean, fake:Boolean=false, broken:Boolean=false):List<AutoEvidence.Probe> {
        val n=if(dense)64 else 32
        val cache=HashMap<Int,ByteArray>()
        fun track(s:Long):List<LumaWitness.Frame> {
            // Real 30000/1001 fps source; 25 Hz sampling may contain a legitimate 67 ms interval.
            val native=(0..440).map { s+(it*1001L+15)/30 }.takeWhile { it<s+widthMs }
            val step=if(dense&&!fake)40L else 100L
            val out=ArrayList<LumaWitness.Frame>();var next=s
            for(t in native) {
                if(t<next || next>=s+widthMs)continue
                val phase=((t-s)/500L).toInt()
                val plane=cache.getOrPut(phase) {
                    ByteArray(n*n){k->
                        val x=(k%n)*32/n;val y=(k/n)*32/n
                        (((x+3*y+phase)%71)+(if(broken)84 else 0)).toByte()
                    }
                }
                out+=LumaWitness.Frame(t,n,n,plane);next+=step
            }
            return out
        }
        return listOf(160_000L,470_000L).mapIndexed { i,s->
            val vs=AutoEvidence.Span(s,s+widthMs);val ds=AutoEvidence.Span(s+40_000L,s+widthMs+40_000L)
            AutoEvidence.Probe(AutoEvidence.Region(key,"scene$i",AutoEvidence.Provenance.UNKNOWN,vs,ds),
                track(vs.startMs),track(ds.startMs))
        }
    }

    @Test fun vfrActualGridsAreAllowedWhileA64pxResizeAtTheOldCadenceIsNot() {
        val old=probes(false);val dense=probes(true)
        assertTrue(dense[0].donor.zipWithNext{a,b->b.ptsMs-a.ptsMs}.maxOrNull()!!>=66)
        assertTrue(V4WideVerifier.genuineDenseUpgrade(old,dense))
        assertFalse(V4WideVerifier.genuineDenseUpgrade(old,probes(true,fake=true)))
    }

    @Test fun changedPicturesMissingTimeAndReplacedSessionAreNotSecondObservations() {
        val old=probes(false);val dense=probes(true)
        fun with(p:AutoEvidence.Probe)=listOf(p,dense[1])
        assertFalse(V4WideVerifier.genuineDenseUpgrade(old,probes(true,broken=true)))
        assertFalse(V4WideVerifier.genuineDenseUpgrade(old,with(dense[0].copy(donor=dense[0].donor.drop(3)))))
        assertFalse(V4WideVerifier.genuineDenseUpgrade(old,with(dense[0].copy(
            region=dense[0].region.copy(key=key.copy(generation=5))))))
    }

    @Test fun invalidOffsetsUnknownStoryAndCancellationCannotBecomeAudioEvidence() {
        val enc=V3Evidence.Encoder{_,_->error("No inference for these inputs")}
        val input=probes(false)
        assertNull(V4WideVerifier.observe(enc,key,input,Int.MIN_VALUE).visualOffsetMs)
        assertNull(V4WideVerifier.verify(enc,key,input,40_000,audioRelation=
            V4WideVerifier.AudioRelation.TRUST_DONOR_AV_TIMELINE).offsetMs)
        assertFalse(V4WideVerifier.verify(enc,key,input,40_000).canWritePlayer)
        try {
            WideCoarse.search(enc,emptyList()){true};fail("cancelled discovery returned a result")
        } catch (_:CancellationException) { }
    }
}
