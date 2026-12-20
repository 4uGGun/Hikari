package hikari.syncnet

import java.util.concurrent.CancellationException
import kotlin.math.*

/** Experimental frame analysis. No reference to Media3, player, persistent cache or lease port. */
object V4Evidence {
    enum class AudioRelation { UNKNOWN, TRUST_DONOR_AV_TIMELINE, KNOWN_AUDIO_ONLY }
    internal fun trusted(p:AutoEvidence.Provenance)=p==AutoEvidence.Provenance.MANUAL_STORY ||
        p==AutoEvidence.Provenance.VERIFIED_EDITORIAL_STORY
    data class Observation(val id:String,val learned:EmbeddingMatcher.Result,val check:V3QualityGate.Check?)
    data class Report(val key:AutoEvidence.Key,val status:AutoEvidence.Status,val offsetMs:Int?,
        val scopedVideo:List<AutoEvidence.Span>,val reasons:List<String>,val details:List<Observation>,val costs:V3Evidence.Counters,val visualOffsetMs:Int?=null){
        /** Never submit this shadow-only report to the v0.2 playback Port. */
        val canWritePlayer:Boolean get()=false
    }
    /** Untrusted observed windows can produce a coarse VISUAL suggestion for thumbnails/review.
     * Deliberately separate type with no offsetMs, status=confirmed, or mutable player reference. */
    data class Preview(val key:AutoEvidence.Key,val proposalMs:Int?,val details:List<Observation>,val reason:String){
        val canWritePlayer:Boolean get()=false
    }
    fun observe(enc:V3Evidence.Encoder,request:AutoEvidence.Request,cancelled:()->Boolean={false}):Preview{
        fun alive(){if(Thread.currentThread().isInterrupted||cancelled())throw CancellationException("stale preview")}
        alive()
        val p=request.probes.sortedBy{it.region.video.startMs};val obs=ArrayList<Observation>()
        fun no(s:String)=Preview(request.key,null,obs.toList(),s)
        if(p.size !in 2..3 || p.map{it.region.id}.distinct().size!=p.size ||
            p.zipWithNext().any{(a,b)->b.region.video.startMs-a.region.video.endExclusiveMs<10_000 ||
                b.region.donor.startMs-a.region.donor.endExclusiveMs<10_000})return no("need_two_independent_ranges")
        val offsets=ArrayList<Int>()
        for(q in p){
            fun emb(frames:List<LumaWitness.Frame>,span:AutoEvidence.Span)=frames.filter{span.contains(it.ptsMs)}.map { f ->
                alive();val a=FloatArray(64);enc.encode(f,a);EmbeddingMatcher.Frame(f.ptsMs,a)
            }
            val v=emb(q.video,q.region.video);val d=emb(q.donor,q.region.donor);alive()
            val m=V3Matcher.match(v,d,nonOpVerified=false,maxLagMs=8000);alive();obs.add(Observation(q.region.id,m,null))
            val pr=m.best?.offsetMs
            if(pr==null||m.rawStatus!=EmbeddingMatcher.Status.SINGLE_IN_OBSERVED_WINDOWS)return no("visual_proposal_not_unique")
            offsets.add(pr)
        }
        if(offsets.maxOrNull()!!-offsets.minOrNull()!!>120)return no("visual_proposals_disagree")
        alive()
        return Preview(request.key,offsets.sorted()[offsets.size/2],obs.toList(),"unverified_story_preview_only")
    }
    /** Two independent measured estimates, on the same signed clock. No guesses or pixel veto.
     * Symmetric midpoint with half milliseconds rounded away from zero. */
    internal fun agreeingPair(firstMs:Int?,secondMs:Int?):Int? {
        if(firstMs==null || secondMs==null || abs(firstMs.toLong()-secondMs)>1_500L)return null
        val sum=firstMs.toLong()+secondMs
        return ((sum+sum.compareTo(0L))/2L).toInt()
    }
    private fun intersect(a:AutoEvidence.Span,b:AutoEvidence.Span):AutoEvidence.Span? {
        val l=max(a.startMs,b.startMs);val h=min(a.endExclusiveMs,b.endExclusiveMs)
        return if(h>l) AutoEvidence.Span(l,h) else null
    }
    /** Visual-only engine (offsetMs is donor-video PTS minus target-video PTS). Use Default for audio.
     * Strict original PTS; default ±8s. Identical raw planes avoid recompute *only* for immediate
     * neighbors (size and unsigned bytes identical); each real PTS remains a separate input.
     * Dense samples are retained for the independent raw check, no extra decode is requested.
     * A fresh Encoder instance/workspace is required per concurrent analyze call. */
    fun analyze(enc:V3Evidence.Encoder,request:AutoEvidence.Request,cancelled:()->Boolean={false}):Report =
        measureWide(enc,request.key,request.probes,previewOnly=false,cancelled=cancelled)

    /** Synchronous entry for verified, shape-checked buffers held exclusively by V4WideVerifier.
     * With unlabelled windows both the learned and raw witnesses still run; never fabricate
     * independent story provenance and never emit a confirmed offset/support in preview mode. */
    internal fun measureWide(enc:V3Evidence.Encoder,key:AutoEvidence.Key,probes:List<AutoEvidence.Probe>,
        previewOnly:Boolean,cancelled:()->Boolean,residualLagMs:Int=8_000,collectLearnedOnly:Boolean=false,
        admissibleLag:IntRange?=null):Report {
        require(!collectLearnedOnly || previewOnly)
        val costs=V3Evidence.Counters();val ob=ArrayList<Observation>();val ps=probes.sortedBy{it.region.video.startMs}
        fun abort(s:AutoEvidence.Status, why:String)=Report(key,s,null,emptyList(),listOf(why),ob.toList(),costs)
        fun cancel(){if(Thread.currentThread().isInterrupted||cancelled())throw CancellationException("stale")}
        cancel()
        if(ps.size !in 2..3 || (!previewOnly && ps.any { !trusted(it.region.provenance) }))return abort(AutoEvidence.Status.INSUFFICIENT,"missing_independent_story_evidence")
        if(ps.map{it.region.id}.distinct().size!=ps.size || ps.zipWithNext().any{(a,b)->
            b.region.video.startMs-a.region.video.endExclusiveMs<10000 || b.region.donor.startMs-a.region.donor.endExclusiveMs<10000})
            return abort(AutoEvidence.Status.INSUFFICIENT,"non_independent_or_reordered_story_ranges")
        var veto:Pair<AutoEvidence.Status,String>?=null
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
            fun full(fr:List<LumaWitness.Frame>,w:AutoEvidence.Span)=
                fr.first().ptsMs-w.startMs<=300L && w.endExclusiveMs-1-fr.last().ptsMs<=300L
            if(!full(v,reg.video)||!full(d,reg.donor))return abort(AutoEvidence.Status.INSUFFICIENT,"requested_window_incomplete:"+reg.id)
            val ve=embed(v);val de=embed(d);cancel();val clock=System.nanoTime()
            val m=V3Matcher.match(ve,de,nonOpVerified=trusted(reg.provenance),maxLagMs=residualLagMs,
                admissibleLag=admissibleLag,checkpoint=::cancel)
            costs.matchingNanos+=System.nanoTime()-clock
            if(collectLearnedOnly){
                // Record both independent runs even if the first one cannot decide. A best
                // numerical peak is diagnostic only unless the matcher itself found it unique.
                ob.add(Observation(reg.id,m,null))
                continue
            }
            val shift=(if(previewOnly && m.rawStatus==EmbeddingMatcher.Status.SINGLE_IN_OBSERVED_WINDOWS)
                m.best?.offsetMs else m.offsetMs)?:run{
                ob.add(Observation(reg.id,m,null))
                return abort(when(m.status){
                    EmbeddingMatcher.Status.DIFFERENT_EDIT->AutoEvidence.Status.DIFFERENT_EDIT
                    EmbeddingMatcher.Status.INSUFFICIENT->AutoEvidence.Status.INSUFFICIENT
                    else->AutoEvidence.Status.AMBIGUOUS},"learned_proposal_rejected:"+reg.id)
            }
            cancel();val t=System.nanoTime();val q=V4QualityGate.verify(v,d,shift,::cancel);costs.rawVetoNanos+=System.nanoTime()-t
            ob.add(Observation(reg.id,m,q));cancel()
            val refined=q.offsetMs
            if(q.verdict!=V3QualityGate.Verdict.VERIFIED_LOCAL || refined==null){
                val why=q.reason+":"+reg.id
                if(q.verdict==V3QualityGate.Verdict.DIFFERENT_EDIT)return abort(AutoEvidence.Status.DIFFERENT_EDIT,why)
                if(q.verdict==V3QualityGate.Verdict.INSUFFICIENT)return abort(AutoEvidence.Status.INSUFFICIENT,why)
                // Collect the second separately measured check for a possible one-shot re-acquire.
                // This entire pass still abstains if ANY region failed.
                if(veto==null)veto=AutoEvidence.Status.AMBIGUOUS to why
                continue
            }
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
        // The Wide caller translates each measurement back to its original clock, checks
        // its search radius, then combines the pair; no independent raw-plane check here.
        if(collectLearnedOnly)return Report(key,AutoEvidence.Status.INSUFFICIENT,null,emptyList(),
            emptyList(),ob.toList(),costs)
        veto?.let{return abort(it.first,it.second)}
        val signed=V4QualityGate.combine(rawChecks,ds)?:return abort(AutoEvidence.Status.AMBIGUOUS,"inconsistent_cross_probe_lag")
        if(abs(signed.toLong())>8000L || rawChecks.any{ abs(it.offsetMs!!.toLong()-signed)>120L })
            return abort(AutoEvidence.Status.AMBIGUOUS,"unbounded_refined_offset")
        val finalScopes=scopes.mapNotNull{ s ->
            val owner=ps.firstOrNull{p->p.region.video.contains(s.startMs)} ?:return@mapNotNull null
            val l=maxOf(s.startMs,owner.region.donor.startMs-signed,owner.donor.first().ptsMs-signed)
            val h=minOf(s.endExclusiveMs,owner.region.donor.endExclusiveMs-signed,owner.donor.last().ptsMs+1-signed)
            if(h-l>=500) AutoEvidence.Span(l,h) else null
        }
        if(ps.any{p->finalScopes.none{p.region.video.contains(it.startMs)}})
            return abort(AutoEvidence.Status.INSUFFICIENT,"no_final_joint_support")
        if(previewOnly) return Report(key,AutoEvidence.Status.INSUFFICIENT,null,emptyList(),
            listOf("measured_visual_only_unattested_story_or_audio"),ob.toList(),costs,visualOffsetMs=signed)
        return Report(key,AutoEvidence.Status.CONFIRMED_LOCAL_SCOPE,signed,finalScopes,emptyList(),ob.toList(),costs,signed)
    }
}
