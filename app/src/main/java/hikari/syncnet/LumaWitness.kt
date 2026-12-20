package hikari.syncnet
import kotlin.math.*

/** Independent raw luma verifier for ONE contiguous observed probe. Never establishes episode identity. */
object LumaWitness {
    data class Frame(val ptsMs:Long,val width:Int,val height:Int,val luma:ByteArray)
    enum class Verdict { VERIFIED_LOCAL, DIFFERENT_EDIT, AMBIGUOUS, INSUFFICIENT }
    data class Local(val firstPtsMs:Long,val lastPtsMs:Long,val lagMs:Int,val cost:Double,val uncertaintyMs:Int)
    data class Check(val verdict:Verdict,val reason:String,val offsetMs:Int?,val support:List<Local> = emptyList())
    private data class F(val t:Long,val z:FloatArray)
    private fun med(v:List<Double>):Double {val s=v.sorted();return (s[(s.size-1)/2]+s[s.size/2])*.5}
    private fun medI(v:List<Int>):Int=med(v.map{it.toDouble()}).roundToInt()
    private fun lower(s:List<F>,t:Long):Int {var a=0;var b=s.size;while(a<b){val m=(a+b) ushr 1;if(s[m].t<t)a=m+1 else b=m};return a}
    private fun feature(f:Frame,edge:Int):F{
        val n=edge*edge;val z=FloatArray(n);var sum=0.0;var sq=0.0
        val b=f.width*3/(4*edge);val pad=f.width/8
        for(i in 0 until n){val ox=pad+(i%edge)*b;val oy=pad+(i/edge)*b;var v=0
            for(y in oy until oy+b)for(x in ox until ox+b)v+=f.luma[y*f.width+x].toInt() and 255
            val v1=v.toFloat()/(b*b);z[i]=v1;sum+=v1;sq+=v1*v1}
        val m=sum/n;val sd=sqrt(max(0.0,sq/n-m*m));val scale=max(sd,8.0)
        for(i in z.indices)z[i]=((z[i]-m)/scale).toFloat()
        return F(f.ptsMs,z)
    }
    private fun d(a:F,b:F):Double{var r=0.0;for(k in a.z.indices){val x=(a.z[k]-b.z[k]).toDouble();r+=x*x};return r/a.z.size}
    private data class Row(val t:Long,val y:FloatArray,val direct:Double)
    // Only narrow temporal band is evaluated. Interpolate source observations; do not assume grid timestamps.
    private fun rows(src:List<F>,dst:List<F>,prop:Int,sign:Int,lo:Long,hi:Long):List<Row>{
        val res=ArrayList<Row>()
        for(f in src){
            val tv=if(sign==1) f.t else f.t-prop
            if(tv<lo||tv>hi)continue
            val target=f.t+sign*prop
            val a=max(0,lower(dst,target-600)-1);val b=min(dst.size-1,lower(dst,target+600))
            if(b<=a)continue
            val dist=DoubleArray(b-a+1){k->d(f,dst[a+k])}
            val adj=DoubleArray(b-a){k->d(dst[a+k],dst[a+k+1])}
            var bestRaw=Double.POSITIVE_INFINITY
            for(j in a..b)if(abs(dst[j].t-target)<=200)bestRaw=min(bestRaw,dist[j-a])
            val y=FloatArray(111){Float.NaN}
            for(j in y.indices){
                val t=target+sign*(j-55)*10;val k=lower(dst,t)-1
                if(k<a||k>=b)continue;val dt=dst[k+1].t-dst[k].t
                if(dt !in 1..350)continue
                val h=(t-dst[k].t).toDouble()/dt
                y[j]=max(0.0,(1-h)*dist[k-a]+h*dist[k+1-a]-h*(1-h)*adj[k-a]).coerceAtMost(2.0).toFloat()
            }
            if(y.all{it.isFinite()})res.add(Row(tv,y,bestRaw))
        };return res
    }
    fun verify(video:List<Frame>,donor:List<Frame>,proposalMs:Int):Check{
        fun fail(v:Verdict,s:String)=Check(v,s,null)
        for(x in listOf(video,donor)){
            if(x.size !in 24..1600||x.any{it.width !in setOf(32,64)||it.width!=it.height||it.luma.size!=it.width*it.height||abs(it.ptsMs.toDouble())>9e15}||
                x.zipWithNext().any{(a,b)->b.ptsMs<=a.ptsMs})return fail(Verdict.INSUFFICIENT,"invalid_samples")
        }
        val edge=if(video.all{it.width==64} && donor.all{it.width==64})24 else 12
        val A=video.map{feature(it,edge)};val B=donor.map{feature(it,edge)}
        if(listOf(A,B).any{f->f.none{x->x.z.any{abs(it)>.2f}}})return fail(Verdict.INSUFFICIENT,"no_luma_texture")
        val lo=max(A.first().t,B.first().t-proposalMs)+620;val hi=min(A.last().t,B.last().t-proposalMs)-620
        if(hi-lo<7200)return fail(Verdict.INSUFFICIENT,"short_overlap")
        for((s,shift) in listOf(A to 0,B to proposalMs)){
            if(s.zipWithNext().any{(x,y)->y.t-shift>lo&&x.t-shift<hi&&y.t-x.t>500})return fail(Verdict.INSUFFICIENT,"sample_gap")
        }
        val ra=rows(A,B,proposalMs,1,lo,hi);val rb=rows(B,A,proposalMs,-1,lo,hi)
        if(min(ra.size,rb.size)<30)return fail(Verdict.INSUFFICIENT,"few_samples")
        // Probe-local gap detector: real discontinuities should run across several near-neighbour observations.
        for(rows in listOf(ra,rb)){
            val cc=rows.map{it.direct}.filter{it.isFinite()};if(cc.size<30)return fail(Verdict.INSUFFICIENT,"no_raw_pairs")
            val base=med(cc);val mad=med(cc.map{abs(it-base)});val thresh=max(.08,base+max(.065,9.0*mad))
            var begin=-1L;var count=0
            for(row in rows){if(row.direct>thresh){if(count++==0)begin=row.t;if(count>=3&&row.t-begin>=235)return fail(Verdict.AMBIGUOUS,"raw_content_outlier_run")}
                else count=0}
        }
        val all=(ra+rb).sortedBy{it.t}
        val support=ArrayList<Local>();val width=4000L;val step=1500L
        var start=lo
        while(start+width<=hi){
            val w=all.filter{it.t>=start&&it.t<start+width}
            if(w.size<25)return fail(Verdict.INSUFFICIENT,"local_no_samples")
            fun solve(q:List<Row>):Pair<Int,DoubleArray>{
                val cost=DoubleArray(111)
                for(z in q)for(k in cost.indices)cost[k]+=z.y[k].toDouble()
                for(k in cost.indices)cost[k]/=q.size.toDouble()
                return cost.indices.minBy{cost[it]} to cost
            }
            val (bin,c)=solve(w);val far=c.indices.filter{abs(it-bin)>=20}.minOf{c[it]}
            val floor=c[bin];val contrast=far-floor
            if(bin==0||bin==110||contrast<max(.0025,.06*floor)||floor>.72)return Check(Verdict.AMBIGUOUS,"weak_local_timing",null,support)
            val a=solve(w.filterIndexed{i,_->i%2==0}).first;val b=solve(w.filterIndexed{i,_->i%2==1}).first
            val unc=max(10,abs(a-b)*10)
            support+=Local(w.first().t,w.last().t,proposalMs+(bin-55)*10,floor,unc)
            start+=step
        }
        if(support.size<3)return Check(Verdict.INSUFFICIENT,"few_local_windows",null,support)
        val ds=support.map{it.lagMs};val center=medI(ds)
        val ne=min(4,(ds.size/3).coerceAtLeast(1));val early=medI(ds.take(ne));val late=medI(ds.takeLast(ne))
        val disp=abs(early-late)
        // Split-half lag spread is a resolution diagnostic, not a statistical confidence interval.
        val localJump=if(ds.size>=6)(2 until ds.size-2).maxOf{k->abs(medI(ds.subList(max(0,k-4),k))-medI(ds.subList(k,min(ds.size,k+4))))} else 0
        if(disp>=40)return Check(Verdict.DIFFERENT_EDIT,"local_lag_shift",null,support)
        if(ds.any{abs(it-center)>45}||support.any{it.uncertaintyMs>45}||disp>=30||localJump>=35)
            return Check(Verdict.AMBIGUOUS,"timing_resolution",null,support)
        if(abs(center-proposalMs)>180)return Check(Verdict.AMBIGUOUS,"proposal_disagrees",null,support)
        return Check(Verdict.VERIFIED_LOCAL,"raw_local_agreement",center,support)
    }
}
