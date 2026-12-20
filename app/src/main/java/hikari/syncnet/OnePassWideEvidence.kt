package hikari.syncnet

import java.util.concurrent.CancellationException
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.sqrt

/**
 * Experimental single-acquisition Wide analysis. A target range and donor corridor are each
 * acquired once; three non-adjacent, visually distinct target groups must independently
 * support the same unique signed lag. Matching only interpolates similarity between measured
 * PTS, never frame pixels, old results, or the user's audio settings.
 *
 * The caller must choose episode-body material on BOTH clocks before reading. An identical
 * opening reused in two episodes cannot be authenticated by these two videos alone.
 */
internal object OnePassWideEvidence {
    enum class Status { UNIQUE, MULTIPLE, CONFLICT, INSUFFICIENT }
    data class Scene(
        val startMs:Long, val endMs:Long, val offsetMs:Int?, val score:Double?, val frames:Int,
    )
    data class Result(
        val status:Status, val offsetMs:Int? = null, val reason:String,
        val candidatesMs:List<Int> = emptyList(), val scenes:List<Scene> = emptyList(),
    )
    private data class Features(val pts:LongArray,val value:Array<FloatArray>,val motion:Array<FloatArray?>)
    private data class Fit(val score:Double,val count:Int)
    private data class Scored(val lag:Int,val fits:List<Fit>) {
        val rating:Double get()=fits.minOf{it.score}*.7+fits.map{it.score}.average()*.3
    }
    private data class Consensus(val lag:Int,val scenes:List<Scene>)
    private const val GRID=160
    private const val MAX_HOLE_MS=780L
    private const val MISSING=-2.0
    private const val MIN_FIT=.67
    private const val SEPARATE_MODE_MS=240
    private const val LOCAL_SEARCH_MS=750
    private const val AGREEMENT_MS=650

    private fun dot(a:FloatArray,b:FloatArray):Double {
        var sum=0.0
        for(i in 0 until 64)sum+=a[i].toDouble()*b[i]
        return sum
    }

    private fun encode(input:List<LumaWitness.Frame>,enc:V3Evidence.Encoder,
        check:()->Unit):Features? {
        val pts=input.map{it.ptsMs}.toLongArray()
        val out=Array(input.size){FloatArray(64)}
        val motion=arrayOfNulls<FloatArray>(input.size)
        var segment=0
        var prev=0
        for(i in input.indices){
            check()
            val e=out[i]
            enc.encode(input[i],e)
            val norm=dot(e,e)
            if(!norm.isFinite() || norm<1e-8)return null
            val inv=1/sqrt(norm)
            for(k in e.indices)e[k]=(e[k]*inv).toFloat()
            if(i==0 || pts[i]-pts[i-1]>MAX_HOLE_MS){segment=i;prev=i;continue}
            val goal=pts[i]-790L
            while(prev+1<i && abs(pts[prev+1]-goal)<abs(pts[prev]-goal))prev++
            if(prev<segment || prev>=i || pts[i]-pts[prev] !in 390L..1190L)continue
            val d=FloatArray(64){e[it]-out[prev][it]}
            val strength=dot(d,d)
            if(strength<.012)continue
            val scale=1/sqrt(strength)
            for(k in d.indices)d[k]=(d[k]*scale).toFloat()
            motion[i]=d
        }
        return Features(pts,out,motion)
    }

    private fun valid(rows:List<LumaWitness.Frame>, minFrames:Int,maxFrames:Int,maxSpan:Long):Boolean {
        if(rows.size !in minFrames..maxFrames)return false
        var prior=-1L
        for(f in rows){
            if(f.ptsMs !in 0L..1_000_000_000L || f.ptsMs<=prior ||
                f.width!=32 || f.height!=32 || f.luma.size!=1024)return false
            prior=f.ptsMs
        }
        return rows.last().ptsMs-rows.first().ptsMs<=maxSpan
    }

    private fun chooseGroups(t:LongArray):List<List<Int>> {
        val span=t.last()-t.first()
        if(span !in 30_000L..42_000L)return emptyList()
        // Preselect by target PTS, before seeing or scoring any donor material.
        // On the 39.2 s reader this leaves three ~8.4 s groups with ~6.8 s buffers.
        val len=minOf(8400L,(span-12_000L)/3L)
        val starts=listOf(t.first(),t.first()+(span-len)/2,t.last()-len)
        return starts.map{lo->t.indices.filter { t[it] in lo..lo+len }}.takeIf{groups->
            groups.all{it.size>=15 && t[it.last()]-t[it.first()]>=5_600L &&
                it.zipWithNext().all{(a,b)->t[b]-t[a]<=1000L}}
        }.orEmpty()
    }

    private fun distinct(a:Features,groups:List<List<Int>>,check:()->Unit):Boolean {
        // Several observations must change within each group. Across groups, nearest-neighbor
        // similarity in BOTH directions prevents repeated/panned copies of the same imagery
        // from being counted as three separate pieces of evidence.
        if(groups.any{g->g.count{a.motion[it]!=null}<5 &&
            g.zipWithNext().count{(i,j)->a.pts[j]-a.pts[i]<=MAX_HOLE_MS && dot(a.value[i],a.value[j])<.98}<5})
            return false
        for(i in groups.indices)for(j in i+1 until groups.size) {
            fun novel(x:List<Int>, y:List<Int>):Int=x.count{k->
                check()
                y.maxOf{dot(a.value[k],a.value[it])}<.945
            }
            if(novel(groups[i],groups[j])*4<groups[i].size ||
                novel(groups[j],groups[i])*4<groups[j].size)return false
        }
        return true
    }

    fun measure(enc:V3Evidence.Encoder,picture:List<LumaWitness.Frame>,donor:List<LumaWitness.Frame>,
        minOffsetMs:Int=-60_000,maxOffsetMs:Int=60_000,cancelled:()->Boolean={false}):Result {
        fun alive(){if(Thread.currentThread().isInterrupted || cancelled())throw CancellationException("stale one-pass evidence")}
        fun no(reason:String, status:Status=Status.INSUFFICIENT,options:List<Int> = emptyList(),
            diagnostics:List<Scene> = emptyList())=Result(status,reason=reason,candidatesMs=options,scenes=diagnostics)
        alive()
        if(minOffsetMs !in -60_000..60_000 || maxOffsetMs !in minOffsetMs..60_000 ||
            !valid(picture,55,120,42_000L) || !valid(donor,55,450,165_000L))
            return no("invalid_actual_frame_geometry")
        if(donor.first().ptsMs-picture.first().ptsMs>minOffsetMs+550L ||
            donor.last().ptsMs-picture.last().ptsMs<maxOffsetMs-550L)
            return no("incomplete_signed_corridor")
        val groups=chooseGroups(picture.map { it.ptsMs }.toLongArray())
        if(groups.size!=3)return no("three_spaced_groups_needed")
        val a=encode(picture,enc,::alive)?:return no("invalid_picture_features")
        if(!distinct(a,groups,::alive))return no("target_groups_not_visually_distinct")
        val b=encode(donor,enc,::alive)?:return no("invalid_donor_features")
        val level=Array(a.pts.size){i->
            alive()
            FloatArray(b.pts.size){j->dot(a.value[i],b.value[j]).toFloat()}
        }
        val velocity=Array(a.pts.size){i->
            alive()
            FloatArray(b.pts.size){j->
                val am=a.motion[i];val bm=b.motion[j]
                if(am!=null && bm!=null)dot(am,bm).toFloat() else Float.NaN
            }
        }
        val adjacent=DoubleArray(b.pts.size-1){dot(b.value[it],b.value[it+1])}
        val adjacentVelocity=DoubleArray(b.pts.size-1){i->
            val l=b.motion[i];val r=b.motion[i+1]
            if(l!=null && r!=null)dot(l,r) else Double.NaN
        }
        fun unitInterpolation(l:Float,r:Float,phase:Double,adj:Double):Double {
            val aWeight=1-phase
            return (aWeight*l+phase*r)/sqrt(maxOf(1e-8,aWeight*aWeight+phase*phase+2*phase*aWeight*adj))
        }

        fun fit(scene:List<Int>,lag:Int):Fit {
            var next=b.pts.binarySearch(a.pts[scene.first()]+lag).let{if(it<0)-it-1 else it}
            var count=0;var sum=0.0;var weights=0.0
            val counts=IntArray(3);val expected=IntArray(3)
            for((idx,i) in scene.withIndex()){
                val third=idx*3/scene.size; expected[third]++
                val target=a.pts[i]+lag
                while(next<b.pts.size && b.pts[next]<target)next++
                if(next>=b.pts.size)continue
                val prev=if(b.pts[next]==target)next else next-1
                if(prev<0)continue
                val gap=b.pts[next]-b.pts[prev]
                if(gap>MAX_HOLE_MS)continue
                val simAt=if(gap==0L){
                    val v=velocity[i][prev]
                    if(v.isFinite()) .86*level[i][prev]+.14*v else level[i][prev].toDouble()
                }else{
                    val f=(target-b.pts[prev]).toDouble()/gap
                    val p=unitInterpolation(level[i][prev],level[i][next],f,adjacent[prev])
                    val v0=velocity[i][prev];val v1=velocity[i][next]
                    if(v0.isFinite()&&v1.isFinite()) .86*p+.14*unitInterpolation(v0,v1,f,adjacentVelocity[prev]) else p
                }
                val weight=if(a.motion[i]!=null)1.0 else .7
                sum+=simAt*weight;weights+=weight;count++;counts[third]++
            }
            // No offset may be proposed solely from one end of a scene or across a donor hole.
            return if(count<maxOf(12,ceil(scene.size*.80).toInt()) ||
                counts.indices.any{counts[it]*3<expected[it]*2})Fit(MISSING,count)
            else Fit(sum/weights-.12*(1-count.toDouble()/scene.size),count)
        }
        val cache=HashMap<Int,Scored>()
        fun at(lag:Int):Scored = cache.getOrPut(lag){alive();Scored(lag,groups.map{fit(it,lag)})}
        val domain=minOffsetMs..maxOffsetMs
        val sweep=((domain step GRID).toList()+maxOffsetMs).distinct()
        val field=sweep.map{at(it)}
        if(field.count{v->v.fits.all{it.score>MISSING}}*100<field.size*96)
            return no("incomplete_compared_corridor")
        fun localRange(center:Int,radius:Int):List<Int>{
            val low=maxOf(domain.first,center-radius);val high=minOf(domain.last,center+radius)
            return ((low..high step 10).toList()+high+center.coerceIn(low,high)).distinct()
        }
        fun peaks(value:(Scored)->Double):List<Scored> =
            field.filterIndexed{i,v->value(v)>=MIN_FIT-.04 &&
                (i==0 || value(v)>=value(field[i-1])) &&
                (i==field.lastIndex || value(v)>=value(field[i+1]))}
                .sortedByDescending(value)

        val joint=peaks{it.rating}.map { seed->
            localRange(seed.lag,GRID).map(::at).maxByOrNull{it.rating}!!
        }.sortedByDescending{it.rating}
        val tested=ArrayList<Scored>()
        for(c in joint){
            alive()
            if(tested.none{abs(it.lag-c.lag)<SEPARATE_MODE_MS})tested+=c
        }
        fun support(c:Scored):Boolean=c.fits.all{it.score>=MIN_FIT}
        fun shoulders(c:Scored):Boolean {
            val sides=listOf(c.lag-700,c.lag+700).filter{it in domain}.map(::at)
            return sides.isNotEmpty() && sides.all{it.fits.all{f->f.score>MISSING} &&
                c.rating-it.rating>=.018}
        }
        fun sceneReport(i:Int,c:Scored?)=Scene(a.pts[groups[i].first()],a.pts[groups[i].last()],
            c?.lag,c?.fits?.get(i)?.score,c?.fits?.get(i)?.count?:groups[i].size)

        fun independently(c:Scored,localRadius:Int):Consensus? {
            val l=localRange(c.lag,localRadius).map(::at)
            val choices=groups.indices.map{i->l.maxByOrNull{it.fits[i].score}!!}
            if(choices.withIndex().any{(i,s)->s.fits[i].score<MIN_FIT} ||
                choices.maxOf{it.lag}-choices.minOf{it.lag}>AGREEMENT_MS)return null
            val lag=choices.map{it.lag}.sorted()[1]
            if(!support(at(lag)))return null
            return Consensus(lag,choices.mapIndexed(::sceneReport))
        }

        val accepted=ArrayList<Consensus>()
        val viable=tested.filter(::support)
        var unresolved=false
        for(c in viable){
            alive()
            if(!shoulders(c)){unresolved=true;continue}
            // Keep each distinct observed peak, even if closer than one second. A local
            // refinement cannot jump to a neighbouring plausible mode and silently merge it.
            val neighbouring=viable.filter{it!=c}.minOfOrNull{abs(it.lag-c.lag)}
            val localRadius=neighbouring?.let{minOf(LOCAL_SEARCH_MS,maxOf(100,it/2-20))}?:LOCAL_SEARCH_MS
            val measured=independently(c,localRadius)
            if(measured==null){unresolved=true;continue}
            if(accepted.none{abs(it.lag-measured.lag)<SEPARATE_MODE_MS})accepted+=measured
        }
        alive()
        if(accepted.size>1)return no("multiple_neural_consensuses",Status.MULTIPLE,accepted.map{it.lag},accepted[0].scenes)
        if(accepted.size==1 && unresolved)return no("unresolved_rival_mode",Status.MULTIPLE,
            accepted.map{it.lag},accepted[0].scenes)
        val independent=groups.indices.map{i->
            val seed=peaks{it.fits[i].score}.firstOrNull()
            seed?.let{localRange(it.lag,GRID).map(::at).maxByOrNull{v->v.fits[i].score}}
                ?.takeIf{it.fits[i].score>=MIN_FIT}
        }
        val diagnostic=independent.mapIndexed(::sceneReport)
        if(accepted.size==1) {
            val found=accepted.single()
            val supported=at(found.lag)
            // A weak secondary present in all groups is not permission to override a
            // genuinely better, well-localized independent match for one whole group.
            // A lone equal-strength decoy which the other groups rule out is not such evidence.
            val opposed=independent.withIndex().any{(i,other)->
                if(other==null || abs(other.lag-found.lag)<=AGREEMENT_MS ||
                    other.fits[i].score-supported.fits[i].score<.075)return@any false
                val around=listOf(other.lag-700,other.lag+700).filter{it in domain}.map(::at)
                around.isNotEmpty() && around.all{v->v.fits[i].score>MISSING &&
                    other.fits[i].score-v.fits[i].score>=.018}
            }
            if(opposed)return no("one_group_strongly_opposes_consensus",Status.CONFLICT,diagnostics=diagnostic)
            alive()
            return Result(Status.UNIQUE,found.lag,"three_distinct_neural_groups",listOf(found.lag),found.scenes)
        }
        val lags=independent.mapNotNull{it?.lag}
        if(lags.size==3 && lags.max()-lags.min()>AGREEMENT_MS)
            return no("neural_groups_disagree",Status.CONFLICT,diagnostics=diagnostic)
        return no(if(unresolved)"no_clear_neural_mode" else "no_three_group_neural_consensus",diagnostics=diagnostic)
    }

    // Fast mode has one captured clip and one score profile. Separated, near-equal
    // peaks and slopes that remain flat for almost a second do not identify a shift.
    private const val FAST_PEAK_SEPARATION_MS=360
    private const val FAST_FLAT_UNCERTAINTY_MS=900
    private const val FAST_PEAK_SADDLE=.012
    private const val FAST_MIN_SCORE_LEAD=.025

    data class Best(
        val offsetMs:Int?, val score:Double?, val pairedFrames:Int, val reason:String,
        val competingOffsetMs:Int? = null, val scoreLead:Double? = null,
    )

    /**
     * Fast-mode policy, deliberately separate from [measure]: rank one measured target clip
     * against a full signed donor corridor, and return a clear best neural fit. Ambiguity is
     * a property of that same score profile, not a second read, independent verifier, or
     * old sync method. The signed lag is actual donor PTS minus actual picture PTS.
     */
    fun measureBest(enc:V3Evidence.Encoder,picture:List<LumaWitness.Frame>,donor:List<LumaWitness.Frame>,
        minOffsetMs:Int=-60_000,maxOffsetMs:Int=60_000,cancelled:()->Boolean={false}):Best {
        fun alive(){if(Thread.currentThread().isInterrupted || cancelled())throw CancellationException("stale best-wide evidence")}
        fun no(reason:String, fit:Fit?=null)=Best(null,fit?.score,fit?.count?:0,reason)
        alive()
        if(minOffsetMs !in -60_000..60_000 || maxOffsetMs !in minOffsetMs..60_000 ||
            !valid(picture,19,120,42_000L) || !valid(donor,19,450,165_000L) ||
            picture.last().ptsMs-picture.first().ptsMs<7_000L)
            return no("invalid_actual_frame_geometry")
        if(donor.first().ptsMs-picture.first().ptsMs>minOffsetMs+550L ||
            donor.last().ptsMs-picture.last().ptsMs<maxOffsetMs-550L)
            return no("incomplete_signed_corridor")
        if(picture.zipWithNext().any{(a,b)->b.ptsMs-a.ptsMs>1_000L} ||
            donor.zipWithNext().any{(a,b)->b.ptsMs-a.ptsMs>1_000L})
            return no("unobserved_frame_gap")
        val a=encode(picture,enc,::alive)?:return no("invalid_picture_features")
        if(a.motion.count{it!=null}<5 &&
            (1 until a.value.size).count{i->dot(a.value[i-1],a.value[i])<.98}<5)
            return no("insufficient_motion_in_target")
        val b=encode(donor,enc,::alive)?:return no("invalid_donor_features")
        val frames=a.pts.size
        val width=b.pts.size
        val spatial=FloatArray(frames*width)
        val temporal=FloatArray(frames*width){Float.NaN}
        for(i in 0 until frames) {
            alive()
            val m=a.motion[i]
            val row=i*width
            for(j in 0 until width){
                spatial[row+j]=dot(a.value[i],b.value[j]).toFloat()
                val n=b.motion[j]
                if(m!=null && n!=null)temporal[row+j]=dot(m,n).toFloat()
            }
        }
        val adjacent=DoubleArray(width-1){dot(b.value[it],b.value[it+1])}
        val adjacentMotion=DoubleArray(width-1){i->
            val l=b.motion[i];val r=b.motion[i+1]
            if(l!=null && r!=null)dot(l,r) else Double.NaN
        }
        fun unitInterpolation(l:Float,r:Float,f:Double,cosine:Double):Double {
            val left=1-f
            return ((left*l+f*r)/sqrt(maxOf(1e-8,left*left+f*f+2*f*left*cosine))).coerceIn(-1.0,1.0)
        }
        val minCount=maxOf(15,ceil(frames*.80).toInt())
        fun fit(lag:Int):Fit {
            var hi=b.pts.binarySearch(a.pts.first()+lag).let{if(it<0)-it-1 else it}
            var count=0;var total=0.0;var weights=0.0
            for(i in 0 until frames){
                val pts=a.pts[i]+lag
                while(hi<width && b.pts[hi]<pts)hi++
                if(hi>=width)break
                val lo=if(b.pts[hi]==pts)hi else hi-1
                if(lo<0)continue
                val gap=b.pts[hi]-b.pts[lo]
                if(gap>MAX_HOLE_MS)continue
                val i0=i*width+lo
                val motion0=temporal[i0]
                val value=if(gap==0L){
                    if(motion0.isFinite()) .86*spatial[i0]+.14*motion0 else spatial[i0].toDouble()
                }else{
                    val f=(pts-b.pts[lo]).toDouble()/gap
                    val level=unitInterpolation(spatial[i0],spatial[i0+1],f,adjacent[lo])
                    val motion1=temporal[i0+1]
                    if(motion0.isFinite()&&motion1.isFinite())
                        .86*level+.14*unitInterpolation(motion0,motion1,f,adjacentMotion[lo])
                    else level
                }
                val weight=if(a.motion[i]!=null)1.0 else .7
                total+=weight*value;weights+=weight;count++
            }
            return Fit(if(count<minCount)MISSING else total/weights-.12*(1-count.toDouble()/frames),count)
        }
        val span=maxOffsetMs-minOffsetMs
        val steps=(span+9)/10
        fun lag(i:Int)=minOffsetMs+minOf(i*10,span)
        var winner=-1
        val field=Array(steps+1){i->
            if(i%16==0)alive()
            // Every point in the full 10 ms lag lattice is scored; no ±8s recenter/fallback.
            // Retain a non-multiple right endpoint explicitly for clipped/short source geometry.
            fit(lag(i))
        }
        for(i in field.indices){
            val current=field[i]
            if(current.score<=MISSING)continue
            val old=field.getOrNull(winner)
            if(old==null || current.score>old.score || current.score==old.score && current.count>old.count)
                winner=i
        }
        alive()
        if(winner<0)return no("insufficient_compared_frames")
        val best=field[winner]
        if(best.score<MIN_FIT)return no("weak_learned_fit",best)

        var runner=-1
        fun scan(step:Int) {
            var saddle=best.score
            var i=winner+step
            while(i in field.indices) {
                val score=field[i].score
                val delta=abs(lag(i)-lag(winner))
                val peak=(i==0 || score>=field[i-1].score) &&
                    (i==field.lastIndex || score>=field[i+1].score)
                // A close but distinct local peak needs a valley in between. Farther away,
                // a flat plateau is ambiguous even without a separate local maximum.
                val competing=delta>=FAST_FLAT_UNCERTAINTY_MS ||
                    delta>=FAST_PEAK_SEPARATION_MS && peak && score-saddle>=FAST_PEAK_SADDLE
                if(score>MISSING && competing && (runner<0 || score>field[runner].score))
                    runner=i
                saddle=minOf(saddle,score)
                i+=step
            }
        }
        scan(-1); scan(1)
        alive()
        val alternative=runner.takeIf{it>=0}?.let(::lag)
        val lead=runner.takeIf{it>=0}?.let{best.score-field[it].score}
        if(lead!=null && lead<FAST_MIN_SCORE_LEAD)
            return Best(null,best.score,best.count,"ambiguous_learned_fit",alternative,lead)
        return Best(lag(winner),best.score,best.count,"best_learned_match",alternative,lead)
    }
}
