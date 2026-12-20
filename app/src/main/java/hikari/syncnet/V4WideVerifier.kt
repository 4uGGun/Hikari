package hikari.syncnet

import java.util.concurrent.CancellationException
import kotlin.math.abs

/**
 * One translation of a donor clock, not a resampler or an authorization to change playback.
 * Inputs are ORIGINAL source presentation timestamps on a common player-position convention.
 * Probe.region MUST describe the requested dense decode windows intersected with trusted
 * non-OP/non-recap story markers on each source, not a seek target substituted for an actual PTS.
 * Caller exclusively owns (and must not reuse/modify) decoder luma buffers until this bounded,
 * synchronous call returns; only timestamp wrappers are copied (no extra 64x64 plane allocation).
 */
object V4WideVerifier {
    enum class AudioRelation { UNKNOWN, TRUST_DONOR_AV_TIMELINE, KNOWN_AUDIO_ONLY }
    data class Support(val video:AutoEvidence.Span,val donor:AutoEvidence.Span,val probeId:String)
    /** Raw veto localized on ORIGINAL presentation clocks. Not a shift or an authorization. */
    data class FrameDisagreement(
        val probeId:String,val targetPtsMs:Long,val source:V3QualityGate.FrameSource,val sourcePtsMs:Long,
        val requestedOppositePtsMs:Long,val proposalMs:Int,
    )
    data class Report(val key:AutoEvidence.Key,val status:AutoEvidence.Status,val offsetMs:Int?,
        val residualMs:Int?,val supports:List<Support>,val reasons:List<String>,
        val coarseMs:Int,val visualOffsetMs:Int?=null,val costs:V3Evidence.Counters?=null,val denseRetryMs:Int?=null,
        val contradicted:Boolean=false,val frameDisagreement:FrameDisagreement?=null,
        val probeOffsetsMs:List<Pair<String,Int?>> = emptyList()) {
        val canWritePlayer:Boolean get()=false
    }
    private const val CLOCK_LIMIT=1_000_000_000L
    private const val EDGE_GAP=300L
    private fun span(a:Long,b:Long):AutoEvidence.Span? =
        if(a >= -CLOCK_LIMIT && b <= CLOCK_LIMIT && a < b) AutoEvidence.Span(a,b) else null
    /** The original and fresh planes must come from the same separately owned decoders/session.
     * This tests actual temporal density AND overlapping source PTS/pictures. Fractional
     * nominal FPS, new requested timestamps or a 32→64 resize are not a density upgrade.
     * Different timestamp schedules are allowed: at 30/60fps a real 25Hz reader need not
     * retain every previous 10Hz output. Demand shared observations across each quarter. */
    fun genuineDenseUpgrade(original:List<AutoEvidence.Probe>, dense:List<AutoEvidence.Probe>,
        cancelled:()->Boolean={false}):Boolean {
        fun alive(){if(Thread.currentThread().isInterrupted || cancelled())throw CancellationException("stale dense reacquisition")}
        if(original.size!=2 || dense.size!=2 || original.map{it.region.id}.distinct().size!=2 ||
           dense.map{it.region.id}.toSet()!=original.map{it.region.id}.toSet())return false
        fun same(f:LumaWitness.Frame,n:LumaWitness.Frame):Boolean {
            if(f.width==64)return f.luma.contentEquals(n.luma)
            var err=0L
            for(y in 0 until 32)for(x in 0 until 32){
                val k=y*128+2*x
                val m=((n.luma[k].toInt() and 255)+(n.luma[k+1].toInt() and 255)+
                    (n.luma[k+64].toInt() and 255)+(n.luma[k+65].toInt() and 255)+2)/4
                err+=abs(m-(f.luma[y*32+x].toInt() and 255))
            }
            return err<=8192L
        }
        fun portion(old:List<LumaWitness.Frame>,new:List<LumaWitness.Frame>,prior:AutoEvidence.Span,
            now:AutoEvidence.Span):Boolean {
            val len=now.endExclusiveMs-now.startMs
            if(len !in 14_000L..18_000L || now.startMs<prior.startMs || now.endExclusiveMs>prior.endExclusiveMs ||
                old.size !in 65..500 || new.size !in 240..500 ||
                new.any{it.width!=64 || it.height!=64 || it.luma.size!=4096 || !now.contains(it.ptsMs)})return false
            if(new.first().ptsMs-now.startMs>55 || now.endExclusiveMs-1-new.last().ptsMs>55)return false
            val gaps=new.zipWithNext{a,b->b.ptsMs-a.ptsMs}.sorted()
            // A 25 Hz sampler on a 29.97 Hz source legitimately alternates 33/67 ms.
            if(gaps.first()<1 || gaps.last()>70 || gaps[gaps.size/2]>50)return false
            val retained=old.filter{now.contains(it.ptsMs)}
            if(retained.size<65 || new.size*100 < retained.size*135 ||
                retained.any{it.width !in setOf(32,64)||it.height!=it.width||it.luma.size!=it.width*it.width} ||
                retained.zipWithNext().any{(a,b)->b.ptsMs<=a.ptsMs})return false
            val byPts=new.associateBy{it.ptsMs};val joint=IntArray(4)
            for(f in retained){
                alive()
                val n=byPts[f.ptsMs] ?:continue
                if(!same(f,n))return false
                joint[((f.ptsMs-now.startMs)*4/len).toInt()]++
            }
            return joint.all{it>=5} && joint.sum()>=maxOf(40,(retained.size+1)/2)
        }
        for(d in dense){
            alive()
            val old=original.single{it.region.id==d.region.id}
            if(old.region.key!=d.region.key || old.region.provenance!=d.region.provenance ||
                !portion(old.video,d.video,old.region.video,d.region.video) ||
                !portion(old.donor,d.donor,old.region.donor,d.region.donor))return false
        }
        return true
    }

    /** Automatic region placement is not evidence that shared footage is unique to an episode.
     * These results may be shown or passed to a genuine denser retry, never submitted as an
     * attested audio shift. A 32px raw-veto or coarse candidate alone is not a result. */
    data class VisualPreview(
        val visualOffsetMs:Int?, val reason:String, val selectedMs:Int? = null,
        val status:AutoEvidence.Status = AutoEvidence.Status.INSUFFICIENT,
        /** Dense pixels/learned evidence positively opposed this lag, not an IO failure. */
        val contradicted:Boolean = false,
        /** If selectedMs is set, the retry must retain this actual observed frame and reverify both probes. */
        val frameDisagreement:FrameDisagreement? = null,
        /** Signed donor minus video estimates from separate neural runs. Null = no unique estimate. */
        val probeOffsetsMs:List<Pair<String,Int?>> = emptyList(),
        val costs:V3Evidence.Counters? = null,
    ) {
        val retryDense:Boolean get()=selectedMs!=null
        val canWritePlayer:Boolean get()=false
    }
    fun observe(enc:V3Evidence.Encoder,key:AutoEvidence.Key,actualProbes:List<AutoEvidence.Probe>,
        coarseMs:Int,maxAbsMs:Int=60_000,cancelled:()->Boolean={false}):VisualPreview {
        val r=run(enc,key,actualProbes,coarseMs,maxAbsMs,AudioRelation.UNKNOWN,true,cancelled)
        return preview(r)
    }

    /** Test one independently supported coarse hypothesis, not a rescan of nearby rivals.
     * The caller must actually test every selected hypothesis before treating any as unique. */
    fun observeCandidate(enc:V3Evidence.Encoder,key:AutoEvidence.Key,actualProbes:List<AutoEvidence.Probe>,
        coarseMs:Int,maxAbsMs:Int=60_000,residualLagMs:Int=650,cancelled:()->Boolean={false}):VisualPreview {
        require(residualLagMs in 300..1_200)
        return preview(run(enc,key,actualProbes,coarseMs,maxAbsMs,AudioRelation.UNKNOWN,true,cancelled,residualLagMs))
    }

    /** Debug one-tap path. Geometry/PTS are checked as in the original verifier; it then
     * asks only the frozen learned matcher, once per independent window. No pixel veto
     * and no fallback to either a single observation or the coarse discovery seed. */
    fun observeLearned(enc:V3Evidence.Encoder,key:AutoEvidence.Key,actualProbes:List<AutoEvidence.Probe>,
        coarseMs:Int,maxAbsMs:Int=60_000,residualLagMs:Int=8_000,cancelled:()->Boolean={false},
        minAbsOffsetMs:Int=-maxAbsMs,maxAbsOffsetMs:Int=maxAbsMs):VisualPreview {
        require(maxAbsMs in 1..90_000 && residualLagMs in 300..8_000)
        require(minAbsOffsetMs in -maxAbsMs..maxAbsMs && maxAbsOffsetMs in minAbsOffsetMs..maxAbsMs)
        return preview(run(enc,key,actualProbes,coarseMs,maxAbsMs,AudioRelation.UNKNOWN,true,cancelled,
            residualLagMs,learnedBounds=minAbsOffsetMs..maxAbsOffsetMs))
    }
    private fun preview(r:Report)=VisualPreview(r.visualOffsetMs,r.reasons.firstOrNull()?:"measured_visual_only",
        r.denseRetryMs,r.status,r.contradicted,r.frameDisagreement,r.probeOffsetsMs,r.costs)
    fun verify(enc:V3Evidence.Encoder,key:AutoEvidence.Key,actualProbes:List<AutoEvidence.Probe>,
        coarseMs:Int,maxAbsMs:Int=60_000,audioRelation:AudioRelation=AudioRelation.UNKNOWN,
        cancelled:()->Boolean={false}):Report =
        run(enc,key,actualProbes,coarseMs,maxAbsMs,audioRelation,false,cancelled)

    private fun run(enc:V3Evidence.Encoder,key:AutoEvidence.Key,actualProbes:List<AutoEvidence.Probe>,
        coarseMs:Int,maxAbsMs:Int,audioRelation:AudioRelation,previewOnly:Boolean,cancelled:()->Boolean,
        residualLagMs:Int=8_000,learnedBounds:IntRange?=null):Report {
        val learnedOnly=learnedBounds!=null
        fun alive(){if(Thread.currentThread().isInterrupted || cancelled())throw CancellationException("stale wide request")}
        fun reject(reason:String,s:AutoEvidence.Status=AutoEvidence.Status.INSUFFICIENT)=
            Report(key,s,null,null,emptyList(),listOf(reason),coarseMs)
        alive()
        if(maxAbsMs !in 1..90_000 || abs(coarseMs.toLong())>maxAbsMs)return reject("coarse_outside_configured_range")
        if(learnedBounds!=null && coarseMs !in learnedBounds)return reject("coarse_outside_configured_range")
        if(audioRelation==AudioRelation.KNOWN_AUDIO_ONLY)return reject("audio_only_offset_not_observable_in_video")
        if(learnedOnly && actualProbes.size!=2)return reject("need_two_independent_ranges")
        if(actualProbes.size !in 2..3)return reject("need_two_or_three_independent_dense_probes")
        if(listOf(key.videoId,key.donorId,key.episodeId,key.periodId).any{it.isBlank()} ||
            actualProbes.any{it.region.key!=key || it.region.id.isBlank()})return reject("invalid_dense_request_key")
        if(!previewOnly && actualProbes.any{!V4Evidence.trusted(it.region.provenance)})
            return reject("no_independent_verified_story_markers_on_both_sources")
        val c=coarseMs.toLong()
        fun validInput(frames:List<LumaWitness.Frame>):Boolean {
            if(frames.size !in 65..500)return false
            var last=Long.MIN_VALUE
            for(f in frames){
                if(f.ptsMs !in -CLOCK_LIMIT..CLOCK_LIMIT || f.ptsMs<=last ||
                    f.width !in listOf(32,64)||f.width!=f.height||f.luma.size!=f.width*f.height)return false
                last=f.ptsMs
            }
            return frames.last().ptsMs-frames.first().ptsMs<=48_000
        }
        fun complete(f:List<LumaWitness.Frame>,region:AutoEvidence.Span)=f.size>=65 &&
            f.first().ptsMs-region.startMs <= EDGE_GAP && region.endExclusiveMs-1-f.last().ptsMs<=EDGE_GAP
        val centered=ArrayList<AutoEvidence.Probe>();val retained=ArrayList<AutoEvidence.Probe>()
        var bytes=0L;var count=0
        for(p in actualProbes){
            alive()
            if(!validInput(p.video)||!validInput(p.donor))return reject("invalid_or_missing_dense_inputs:"+p.region.id)
            val vr=p.region.video;val dr=p.region.donor
            val v=p.video.filter{vr.contains(it.ptsMs)};val d=p.donor.filter{dr.contains(it.ptsMs)}
            if(!complete(v,vr)||!complete(d,dr))return reject("requested_dense_window_incomplete:"+p.region.id)
            val normalized=span(dr.startMs-c,dr.endExclusiveMs-c)?:return reject("centered_clock_outside_guard")
            val lo=maxOf(vr.startMs,v.first().ptsMs,dr.startMs-c,d.first().ptsMs-c)
            val hi=minOf(vr.endExclusiveMs,v.last().ptsMs+1,dr.endExclusiveMs-c,d.last().ptsMs+1-c)
            if(hi-lo<6500L)return reject("shifted_windows_do_not_overlap:"+p.region.id)
            val drc=d.map{LumaWitness.Frame(it.ptsMs-c,it.width,it.height,it.luma)}
            for(track in listOf(v,d)){count+=track.size;bytes+=track.sumOf{it.luma.size.toLong()}}
            if(count>2700||bytes>10L*1024*1024)return reject("dense_budget_exceeded")
            centered.add(AutoEvidence.Probe(p.region.copy(donor=normalized),v,drc))
            retained.add(AutoEvidence.Probe(p.region,v,d))
        }
        // Same frozen learned proposer and PTS transform, V4 raw temporal witness and cross-probe checks.
        alive()
        val admissibleLag=learnedBounds?.let {
            maxOf(-residualLagMs,it.first-coarseMs)..minOf(residualLagMs,it.last-coarseMs)
        }
        val r=V4Evidence.measureWide(enc,key,centered,previewOnly,cancelled,residualLagMs,
            learnedOnly,admissibleLag);alive()
        if(learnedBounds!=null){
            if(r.reasons.isNotEmpty())return Report(key,r.status,null,null,emptyList(),r.reasons,coarseMs,costs=r.costs)
            val observations=r.details
            val offsets=observations.map { o->
                o.id to o.learned.best?.offsetMs?.takeIf {
                    o.learned.rawStatus==EmbeddingMatcher.Status.SINGLE_IN_OBSERVED_WINDOWS
                }?.let{(c+it).toInt()}
            }
            fun result(reason:String,status:AutoEvidence.Status,value:Int?=null,opposed:Boolean=false)=
                Report(key,status,null,null,emptyList(),listOf(reason),coarseMs,visualOffsetMs=value,
                    costs=r.costs,contradicted=opposed,probeOffsetsMs=offsets)
            if(offsets.size!=2)return result("need_two_independent_ranges",AutoEvidence.Status.INSUFFICIENT)
            val invalid=offsets.firstOrNull{(_,d)->d!=null && (d !in learnedBounds || abs(d-c)>residualLagMs)}
            if(invalid!=null)return result("learned_offset_outside_range:"+invalid.first,AutoEvidence.Status.AMBIGUOUS)
            val failed=observations.firstOrNull{it.learned.rawStatus!=EmbeddingMatcher.Status.SINGLE_IN_OBSERVED_WINDOWS || it.learned.best==null}
            if(failed!=null){
                val different=observations.any{it.learned.rawStatus==EmbeddingMatcher.Status.DIFFERENT_EDIT}
                val status=when{
                    different->AutoEvidence.Status.DIFFERENT_EDIT
                    failed.learned.rawStatus==EmbeddingMatcher.Status.INSUFFICIENT->AutoEvidence.Status.INSUFFICIENT
                    else->AutoEvidence.Status.AMBIGUOUS
                }
                // A strongly negative learned observation with full coverage is evidence
                // against THIS coarse branch. A missing read or ambiguous runner-up is not.
                val opposed=different || observations.any{o->o.learned.best?.score?.let{it<=.50}==true &&
                    "weak_visual_fit" in o.learned.reasons && o.learned.blocks.size==3 && o.learned.blocks.all{it.coverage>=.82}}
                return result("learned_proposal_rejected:"+failed.id,status,opposed=opposed)
            }
            val signed=V4Evidence.agreeingPair(offsets[0].second,offsets[1].second)
                ?:return result("learned_proposals_disagree",AutoEvidence.Status.AMBIGUOUS)
            // A visual proposal, not independent proof about the donor's audio track.
            return result("learned_consensus",AutoEvidence.Status.INSUFFICIENT,signed)
        }
        if(previewOnly){
            val visual=r.visualOffsetMs?.let{c+it}
            if(visual!=null && abs(visual)<=maxAbsMs && abs(visual-c)<=residualLagMs)
                return Report(key,AutoEvidence.Status.INSUFFICIENT,null,null,emptyList(),
                    listOf("measured_visual_only_unattested_story_or_audio"),coarseMs,visual.toInt(),r.costs)
            // Higher sampling can help lack of temporal resolution, not a cut, conflict,
            // competing offset, missing source, insufficient observed coverage or static scene.
            val safeReasons=setOf("no_precise_timing_witness","phase_alias_needs_dense")
            val ds=r.details.mapNotNull { o ->
                if(o.learned.rawStatus!=EmbeddingMatcher.Status.SINGLE_IN_OBSERVED_WINDOWS)return@mapNotNull null
                val lag=o.learned.best?.offsetMs ?:return@mapNotNull null
                val q=o.check ?:return@mapNotNull null
                val acceptable=q.verdict==V3QualityGate.Verdict.VERIFIED_LOCAL &&
                    q.offsetMs?.let{abs(it.toLong()-lag)<=80}==true ||
                    q.verdict==V3QualityGate.Verdict.AMBIGUOUS && q.reason in safeReasons
                if(acceptable)c+lag else null
            }
            val timingRetry=if(r.status==AutoEvidence.Status.AMBIGUOUS && ds.size==2 && ds.size==actualProbes.size &&
                r.reasons.any{it.substringBefore(':') in safeReasons} && abs(ds[0]-ds[1])<=65 &&
                ds.all{abs(it)<=maxAbsMs})Math.round((ds[0]+ds[1])/2.0).toInt() else null
            val disputedProbes=r.details.filter{it.check?.frameDisagreement!=null}
            val disputed=disputedProbes.singleOrNull()
            val outlier=disputed?.check?.frameDisagreement
            val frameDisagreement=if(disputed!=null && outlier!=null){
                val fromDonor=outlier.source==V3QualityGate.FrameSource.DONOR
                FrameDisagreement(disputed.id,outlier.targetPtsMs,outlier.source,
                    outlier.sourcePtsMs+if(fromDonor)c else 0L,
                    outlier.requestedOppositePtsMs+if(fromDonor)0L else c,
                    (c+outlier.proposalMs).toInt())
            } else null
            // A raw veto stands. The only possible exception is one fresh native-dense re-read
            // of the very same disputed observation, with the other region already verified.
            val disputedRetry=if(r.status==AutoEvidence.Status.AMBIGUOUS && actualProbes.size==2 &&
                r.details.size==2 && disputed!=null && frameDisagreement!=null &&
                disputed.check?.reason=="one_observed_frame_disagrees" && disputed.check.disagreeingRows==1){
                val matchingLags=r.details.mapNotNull{o->
                    if(o.learned.rawStatus!=EmbeddingMatcher.Status.SINGLE_IN_OBSERVED_WINDOWS)return@mapNotNull null
                    val lag=o.learned.best?.offsetMs ?:return@mapNotNull null
                    val q=o.check ?:return@mapNotNull null
                    if(o.id==disputed.id){
                        if(q.verdict!=V3QualityGate.Verdict.AMBIGUOUS || outlier?.proposalMs!=lag)return@mapNotNull null
                    } else if(q.verdict!=V3QualityGate.Verdict.VERIFIED_LOCAL ||
                        q.offsetMs?.let{abs(it.toLong()-lag)<=80}!=true)return@mapNotNull null
                    (c+lag).takeIf{abs(it)<=maxAbsMs && abs(it-c)<=residualLagMs}
                }
                if(matchingLags.size==2 && abs(matchingLags[0]-matchingLags[1])<=65)
                    Math.round((matchingLags[0]+matchingLags[1])/2.0).toInt() else null
            } else null
            val why=if(visual!=null)listOf("verified_offset_outside_configured_range") else r.reasons
            val contradicted=r.status==AutoEvidence.Status.DIFFERENT_EDIT || r.details.any { o->
                o.check?.reason=="cross_source_appearance" ||
                    o.learned.best?.score?.let{it<=.50}==true &&
                    "weak_visual_fit" in o.learned.reasons &&
                    o.learned.blocks.size==3 && o.learned.blocks.all{it.coverage>=.82}
            }
            return Report(key,r.status,null,null,emptyList(),why,coarseMs,costs=r.costs,
                denseRetryMs=timingRetry ?: disputedRetry,contradicted=contradicted,
                frameDisagreement=frameDisagreement)
        }
        val delta=r.offsetMs
        if(r.status!=AutoEvidence.Status.CONFIRMED_LOCAL_SCOPE||delta==null)
            return Report(key,r.status,null,null,emptyList(),r.reasons,coarseMs,costs=r.costs)
        val signed=c+delta.toLong()
        if(abs(signed)>maxAbsMs || abs(delta.toLong())>8000)
            return reject("verified_offset_outside_configured_range",AutoEvidence.Status.AMBIGUOUS)
        // The inner verifier's individual probe offset can differ slightly from its final
        // combined shift. Clip AGAIN on original clocks using precisely the final aggregate.
        // Never bridge holes, never give support between probes or during initial donor underflow.
        val supports=ArrayList<Support>()
        for(p in retained){
            val vr=p.region.video;val dr=p.region.donor
            val vlo=maxOf(vr.startMs,p.video.first().ptsMs,dr.startMs-signed,p.donor.first().ptsMs-signed)
            val vhi=minOf(vr.endExclusiveMs,p.video.last().ptsMs+1,dr.endExclusiveMs-signed,p.donor.last().ptsMs+1-signed)
            val before=supports.size
            for(s in r.scopedVideo) {
                val lo=maxOf(s.startMs,vlo);val hi=minOf(s.endExclusiveMs,vhi)
                if(hi-lo<500)continue
                val vt=span(lo,hi)?:continue;val dt=span(lo+signed,hi+signed)?:continue
                supports.add(Support(vt,dt,p.region.id))
            }
            if(supports.size==before)return reject("no_shifted_measured_support:"+p.region.id)
        }
        alive()
        if(audioRelation==AudioRelation.UNKNOWN)return Report(key,AutoEvidence.Status.INSUFFICIENT,null,
            null,emptyList(),listOf("visual_offset_only_audio_timeline_unverified"),coarseMs,signed.toInt(),r.costs)
        return Report(key,r.status,signed.toInt(),delta,supports.toList(),emptyList(),coarseMs,signed.toInt(),r.costs)
    }
}
