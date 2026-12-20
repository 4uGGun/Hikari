package hikari.syncnet
import kotlin.math.*

/** Local evidence only. Not a player API. Requires independent episode/OP, raw-witness and scoped lease gates.
 * The reported "uncertainty" is a shard disagreement diagnostic, not a calibrated confidence interval.
 * 64-D FP32 L2 embeddings; split sparse probes into separate, strictly ordered PTS arrays. */
object LocalLagVerifier {
    enum class Verdict { VERIFIED_LOCAL, DIFFERENT_EDIT, AMBIGUOUS, INSUFFICIENT }
    data class Local(val firstPtsMs:Long,val lastPtsMs:Long,val lagMs:Int,val cost:Double,val uncertaintyMs:Int)
    data class Check(val verdict:Verdict,val reason:String,val offsetMs:Int?,val support:List<Local> = emptyList())
    private const val R=600; private const val STEP=10
    private const val G_MAX=320L
    private class Stat(val av:DoubleArray=DoubleArray(64),val ad:DoubleArray=DoubleArray(64)) {
        var n=0;var vv=0.0;var dd=0.0;var vd=0.0
        fun add(v:FloatArray,d:DoubleArray){n++;for(k in 0..63){val x=v[k].toDouble();val y=d[k];av[k]+=x;ad[k]+=y;vv+=x*x;dd+=y*y;vd+=x*y}}
        fun merge(s:Stat){n+=s.n;vv+=s.vv;dd+=s.dd;vd+=s.vd;for(k in 0..63){av[k]+=s.av[k];ad[k]+=s.ad[k]}}
        fun cost(minN:Int):Double {if(n<minN)return 9.0;var a=vv;var b=dd;var c=vd;for(k in 0..63){a-=av[k]*av[k]/n;b-=ad[k]*ad[k]/n;c-=av[k]*ad[k]/n}
            if(min(a,b)/n<.0005)return 9.0;return (1-c/sqrt(max(1e-18,a*b))).coerceIn(0.0,2.0)}
    }
    private fun bad(s:String)=Check(Verdict.INSUFFICIENT,s,null)
    private fun check(a:List<EmbeddingMatcher.Frame>):Boolean {
        if(a.size !in 24..4000)return false;var last=Long.MIN_VALUE
        for(f in a){if(f.ptsMs<=last||f.ptsMs !in -1000000000000L..1000000000000L||f.embedding.size!=64)return false
            last=f.ptsMs;var sq=0.0;for(x in f.embedding){if(!x.isFinite())return false;sq+=x*x};if(sq !in .96..1.04)return false}
        return a.last().ptsMs-a.first().ptsMs<=300000
    }
    private fun hole(a:List<EmbeddingMatcher.Frame>,l:Long,h:Long):Boolean{
        var last=l;for(f in a){if(f.ptsMs<l)continue;if(f.ptsMs>h)break;if(f.ptsMs-last>G_MAX)return true;last=f.ptsMs};return h-last>G_MAX
    }
    private class Cursor(val a:List<EmbeddingMatcher.Frame>){var j=0
        fun read(t:Long,z:DoubleArray):Boolean{while(j+1<a.size&&a[j+1].ptsMs<t)j++
            if(j+1>=a.size||a[j].ptsMs>t)return false;val g=a[j+1].ptsMs-a[j].ptsMs;if(g>G_MAX)return false
            val f=(t-a[j].ptsMs).toDouble()/g;var ss=0.0
            for(k in 0..63){z[k]=a[j].embedding[k]*(1.0-f)+a[j+1].embedding[k]*f;ss+=z[k]*z[k]}
            if(ss<.1)return false;val inv=1/sqrt(ss);for(k in 0..63)z[k]*=inv;return true}
    }
    private fun minI(x:DoubleArray):Int{var i=0;for(j in 1 until x.size)if(x[j]<x[i])i=j;return i}
    private fun med(x:List<Double>):Double{val a=x.sorted();return (a[a.size/2]+a[(a.size-1)/2])*.5}
    /** Pure function, deterministic; callers must retain old offset on non-VERIFIED_LOCAL. */
    fun verify(video:List<EmbeddingMatcher.Frame>,donor:List<EmbeddingMatcher.Frame>,proposalMs:Int):Check{
        if(abs(proposalMs.toLong())>120000||!check(video)||!check(donor))return bad("invalid_or_too_few_embeddings")
        val low=max(video.first().ptsMs,donor.first().ptsMs-proposalMs)
        val high=min(video.last().ptsMs,donor.last().ptsMs-proposalMs)
        if(high-low<13800)return bad("overlap_under_13_8s")
        if(hole(video,low,high)||hole(donor,low+proposalMs,high+proposalMs))return bad("actual_pts_gap_over_320ms")
        val lo=low+R;val hi=high-R;val span=hi-lo
        val nB=(span/4900).toInt().coerceIn(3,18);val nC=2*R/STEP+1
        val vs=video.filter{it.ptsMs in lo..hi};if(vs.size<nB*28)return bad("sparse_actual_samples")
        val ids=IntArray(vs.size){(((vs[it].ptsMs-lo)*nB)/span).toInt().coerceIn(0,nB-1)}
        val shards=IntArray(vs.size){((vs[it].ptsMs-lo)/550%2).toInt()}
        val curves=Array(nB){Array(3){DoubleArray(nC){9.0}}}
        val half=Array(2){DoubleArray(nC){9.0}};val total=DoubleArray(nC){9.0};val z=DoubleArray(64)
        for(c in 0 until nC){val d=proposalMs-R+c*STEP;val cur=Cursor(donor);val ss=Array(nB){Array(2){Stat()}}
            for(i in vs.indices)if(cur.read(vs[i].ptsMs+d,z))ss[ids[i]][shards[i]].add(vs[i].embedding,z)
            val h=Array(2){Stat()};val all=Stat()
            for(b in 0 until nB){val s=Stat();for(t in 0..1){curves[b][t+1][c]=ss[b][t].cost(10);s.merge(ss[b][t])}
                curves[b][0][c]=s.cost(24);all.merge(s);h[if(b<nB/2)0 else 1].merge(s)}
            total[c]=all.cost(60);for(t in 0..1)half[t][c]=h[t].cost(24)}
        val wi=minI(total);val common=proposalMs-R+wi*STEP
        val ev=mutableListOf<Local>();val weak=mutableListOf<String>()
        for(b in 0 until nB){val s=curves[b][0];val w=minI(s);val c=s[w];val a=curves[b][1];val f=curves[b][2]
            val wa=minI(a);val wb=minI(f);val delta=max(abs(wa-w),abs(wb-w))*STEP
            val left=(w-18).coerceAtLeast(0);val right=(w+18).coerceAtMost(nC-1)
            if(c>.28||a[wa]>.34||f[wb]>.34||w in listOf(0,nC-1))weak+="weak_or_boundary_peak"
            if(min(s[left]-c,s[right]-c)<.010)weak+="broad_local_peak"
            if(delta>35)weak+="unstable_half_samples"
            val tail=vs.filterIndexed{i,_->ids[i]==b};if(tail.isEmpty())return bad("empty_local_interval")
            ev+=Local(tail.first().ptsMs,tail.last().ptsMs,proposalMs-R+w*STEP,c,delta+STEP/2)}
        val a=minI(half[0]);val b=minI(half[1]);val halves=abs(a-b)*STEP
        val extent=ev.maxOf{it.lagMs}-ev.minOf{it.lagMs}
        if(halves>=45&&half[0][a]<.24&&half[1][b]<.24&&weak.isEmpty())return Check(Verdict.DIFFERENT_EDIT,"incompatible_early_late_lags",null,ev)
        if(halves>25||extent>45)return Check(Verdict.AMBIGUOUS,"lag_not_stationary",null,ev)
        if(weak.isNotEmpty()||abs(common-proposalMs)>110||total[wi]>.24)
            return Check(Verdict.AMBIGUOUS,weak.firstOrNull()?:"proposal_not_replicated",null,ev)
        // Short substitutions are diluted in a five-second mean; detect a run of individually poor residuals.
        // Estimate a robust, constant vector bias using the aligned stream (no local warp).
        val ds=Array(vs.size){DoubleArray(64)};val x=Cursor(donor)
        for(i in vs.indices){if(!x.read(vs[i].ptsMs+common,z))return bad("missing_residual_observation")
            for(k in 0..63)ds[i][k]=vs[i].embedding[k]-z[k]}
        val bias=DoubleArray(64){k->med(ds.map{it[k]})}
        val err=ds.map{u->var s=0.0;for(k in 0..63){val e=u[k]-bias[k];s+=e*e};s*.5}
        val m=med(err);val mad=med(err.map{abs(it-m)});val thresh=max(.030,m+max(.018,5*mad))
        var first:Long?=null
        for(i in err.indices){if(err[i]>thresh){if(first==null)first=vs[i].ptsMs
                    if(vs[i].ptsMs-first>=190)return Check(Verdict.AMBIGUOUS,"contiguous_embedding_mismatch",null,ev)}
            else first=null}
        return Check(Verdict.VERIFIED_LOCAL,"local_evidence_only",common,ev)
    }
}
