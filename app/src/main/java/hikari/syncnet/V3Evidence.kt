package hikari.syncnet

import java.util.concurrent.CancellationException
import kotlin.math.*

/** Experimental frame analysis. No reference to Media3, player, persistent cache or lease port. */
object V3Evidence {
    fun interface Encoder { fun encode(frame:LumaWitness.Frame,out:FloatArray) }
    data class Counters(var encodes:Int=0,var identicalHits:Int=0,var encodedNanos:Long=0,
        var matchingNanos:Long=0,var rawVetoNanos:Long=0)
    data class Observation(val id:String,val learned:EmbeddingMatcher.Result,val check:V3QualityGate.Check?)
    data class Report(val key:AutoEvidence.Key,val status:AutoEvidence.Status,val offsetMs:Int?,
        val scopedVideo:List<AutoEvidence.Span>,val reasons:List<String>,val details:List<Observation>,val costs:Counters){
        /** Never submit this shadow-only report to the v0.2 playback Port. */
        val canWritePlayer:Boolean get()=false
    }
    private fun intersect(a:AutoEvidence.Span,b:AutoEvidence.Span):AutoEvidence.Span? {
        val l=max(a.startMs,b.startMs);val h=min(a.endExclusiveMs,b.endExclusiveMs)
        return if(h>l) AutoEvidence.Span(l,h) else null
    }
    /** Strict original PTS; default ±8s. Identical raw planes avoid recompute *only* for immediate
     * neighbors (size and unsigned bytes identical); each real PTS remains a separate input.
     * Dense samples are retained for the independent raw check, no extra decode is requested.
     * A fresh Encoder instance/workspace is required per concurrent analyze call. */
    fun analyze(enc:Encoder,request:AutoEvidence.Request,cancelled:()->Boolean={false}):Report {
        val costs=Counters();val ob=ArrayList<Observation>();val ps=request.probes.sortedBy{it.region.video.startMs}
        fun abort(s:AutoEvidence.Status, why:String)=Report(request.key,s,null,emptyList(),listOf(why),ob.toList(),costs)
        fun cancel(){if(Thread.currentThread().isInterrupted||cancelled())throw CancellationException("stale")}
        cancel()
        if(ps.size<2 || ps.any { it.region.provenance==AutoEvidence.Provenance.UNKNOWN })return abort(AutoEvidence.Status.INSUFFICIENT,"missing_independent_story_evidence")
        if(ps.map{it.region.id}.distinct().size!=ps.size || ps.zipWithNext().any{(a,b)->
            b.region.video.startMs-a.region.video.endExclusiveMs<10000 || b.region.donor.startMs-a.region.donor.endExclusiveMs<10000})
            return abort(AutoEvidence.Status.INSUFFICIENT,"non_independent_or_reordered_story_ranges")
        val scopes=ArrayList<AutoEvidence.Span>();val rawChecks=ArrayList<V3QualityGate.Check>();val ds=ArrayList<Int>()
        fun embed(samples:List<LumaWitness.Frame>):List<EmbeddingMatcher.Frame>{
            var last:LumaWitness.Frame?=null;var lastEmbedding:FloatArray?=null
            val start=System.nanoTime()
            val out=ArrayList<EmbeddingMatcher.Frame>(samples.size)
            for(f in samples){cancel();val prev=last
                val e=if(prev!=null&&f.width==prev.width && f.height==prev.height && f.luma.contentEquals(prev.luma)){
                    costs.identicalHits++;lastEmbedding!!
                } else FloatArray(64).also{enc.encode(f,it);costs.encodes++}
                out.add(EmbeddingMatcher.Frame(f.ptsMs,e));last=f;lastEmbedding=e
            }
            costs.encodedNanos+=System.nanoTime()-start
            return out
        }
        for(p in ps){
            cancel()
            val reg=p.region;val v=p.video.filter{reg.video.contains(it.ptsMs)};val d=p.donor.filter{reg.donor.contains(it.ptsMs)}
            if(v.size<65 || d.size<65) return abort(AutoEvidence.Status.INSUFFICIENT,"too_few_observed_frames:"+reg.id)
            val ve=embed(v);val de=embed(d);cancel();val clock=System.nanoTime()
            val m=V3Matcher.match(ve,de,nonOpVerified=true,maxLagMs=8000)
            costs.matchingNanos+=System.nanoTime()-clock
            val shift=m.offsetMs?:run{
                ob.add(Observation(reg.id,m,null))
                return abort(when(m.status){
                    EmbeddingMatcher.Status.DIFFERENT_EDIT->AutoEvidence.Status.DIFFERENT_EDIT
                    EmbeddingMatcher.Status.INSUFFICIENT->AutoEvidence.Status.INSUFFICIENT
                    else->AutoEvidence.Status.AMBIGUOUS},"learned_proposal_rejected:"+reg.id)
            }
            cancel();val t=System.nanoTime();val q=V3QualityGate.verify(v,d,shift);costs.rawVetoNanos+=System.nanoTime()-t
            ob.add(Observation(reg.id,m,q));cancel()
            val refined=q.offsetMs
            if (q.verdict!=V3QualityGate.Verdict.VERIFIED_LOCAL || refined==null) return abort(when(q.verdict){
                V3QualityGate.Verdict.DIFFERENT_EDIT->AutoEvidence.Status.DIFFERENT_EDIT
                V3QualityGate.Verdict.INSUFFICIENT->AutoEvidence.Status.INSUFFICIENT
                else->AutoEvidence.Status.AMBIGUOUS},q.reason+":"+reg.id)
            if(abs(refined.toLong())>8000L || abs(refined.toLong()-shift)>180L) return abort(AutoEvidence.Status.AMBIGUOUS,"raw_vs_learned:"+reg.id)
            ds.add(shift);rawChecks.add(q)
            // Bound support to actual samples on both clocks and leave the guard's bound at each edge.
            val low=maxOf(reg.video.startMs,v.first().ptsMs,reg.donor.startMs-refined+180L,d.first().ptsMs-refined+180L,q.startMs)
            val high=minOf(reg.video.endExclusiveMs,v.last().ptsMs+1,reg.donor.endExclusiveMs-refined-180L,d.last().ptsMs-refined-180L+1,q.endExclusiveMs)
            if(high<=low || low < -1_000_000_000L || high > 1_000_000_000L) return abort(AutoEvidence.Status.INSUFFICIENT,"empty_witness_range:"+reg.id)
            val provenance=AutoEvidence.Span(low,high)
            val si=m.support.mapNotNull{ s ->
                intersect(AutoEvidence.Span(s.videoFirst,s.videoLast+1),provenance)
            }.filter{ it.endExclusiveMs-it.startMs>=500 }
            if(si.isEmpty())return abort(AutoEvidence.Status.INSUFFICIENT,"no_common_measured_support:"+reg.id)
            scopes.addAll(si)
        }
        cancel()
        val signed=V3QualityGate.combine(rawChecks,ds)?:return abort(AutoEvidence.Status.AMBIGUOUS,"inconsistent_cross_probe_lag")
        if(abs(signed.toLong())>8000L || rawChecks.any{ abs(it.offsetMs!!.toLong()-signed)>120L })
            return abort(AutoEvidence.Status.AMBIGUOUS,"unbounded_refined_offset")
        return Report(request.key,AutoEvidence.Status.CONFIRMED_LOCAL_SCOPE,signed,scopes.toList(),emptyList(),ob.toList(),costs)
    }
}
