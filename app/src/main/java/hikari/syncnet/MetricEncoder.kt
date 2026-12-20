package hikari.syncnet
import java.io.InputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.*
/** 64-D learned projection: 256 raw luma/gradient tile features. One workspace per active worker. */
class MetricEncoder private constructor(private val mu:FloatArray,private val w:FloatArray) {
    class Workspace {internal val s=FloatArray(256);internal val f=FloatArray(256)}
    companion object {
        const val D=64
        const val BYTES=4+(256+256*64)*4
        fun load(input:InputStream):MetricEncoder {
            val b=ByteArray(BYTES)
            java.io.DataInputStream(input).use{it.readFully(b);require(it.read()==-1)}
            val bb=ByteBuffer.wrap(b).order(ByteOrder.LITTLE_ENDIAN)
            require(bb.int==0x31454d44){"DME1 required"}
            fun get(n:Int)=FloatArray(n){bb.float.also{v->require(v.isFinite())}}
            return MetricEncoder(get(256),get(256*64))
        }
    }
    fun encode(y:ByteArray,width:Int,height:Int,out:FloatArray,ws:Workspace) {
        require((width==32||width==64)&&width==height&&y.size==width*height&&out.size>=64)
        val s=ws.s;val f=ws.f;val k=width/16;val scale=1f/(k*k)
        for(gy in 0..15) for(gx in 0..15){
            var v=0
            for(a in 0 until k){val start=(gy*k+a)*width+gx*k;for(b in 0 until k)v+=y[start+b].toInt() and 255}
            s[gy*16+gx]=v*scale
        }
        var mean=0f
        for(i in 2..13)for(j in 2..13)mean+=s[i*16+j];mean/=144f
        var varsum=0f
        for(i in 2..13)for(j in 2..13){val d=s[i*16+j]-mean;varsum+=d*d}
        val inv=1f/sqrt(varsum/144f+64f);for(i in s.indices)s[i]=((s[i]-mean)*inv).coerceIn(-2.5f,2.5f)
        for(gy in 0..7)for(gx in 0..7){
            val a=gy*8+gx;var v=0f;var xx=0f;var yy=0f
            for(dy in 0..1)for(dx in 0..1){val x=gx*2+dx;val j=gy*2+dy;val off=j*16
                v+=s[off+x];xx+=abs(s[off+min(x+1,15)]-s[off+max(x-1,0)]).coerceAtMost(2f)
                yy+=abs(s[min(j+1,15)*16+x]-s[max(j-1,0)*16+x]).coerceAtMost(2f)}
            f[a]=v*.25f-mu[a];f[128+a]=xx*.25f-mu[128+a];f[192+a]=yy*.25f-mu[192+a]
            val ux=2.25f+1.5f*gx;val uy=2.25f+1.5f*gy;val ix=ux.toInt();val iy=uy.toInt()
            val ax=ux-ix;val ay=uy-iy;val p=iy*16+ix
            f[64+a]=(1-ay)*((1-ax)*s[p]+ax*s[p+1])+ay*((1-ax)*s[p+16]+ax*s[p+17])-mu[64+a]
        }
        var ss=0f
        for(j in 0 until 64){val base=j*256;var a=0f;var b=0f;var c=0f;var d=0f;var k0=0
            while(k0<256){a+=w[base+k0]*f[k0];b+=w[base+k0+1]*f[k0+1];c+=w[base+k0+2]*f[k0+2];d+=w[base+k0+3]*f[k0+3];k0+=4}
            val s0=(a+b)+(c+d);out[j]=s0;ss+=s0*s0}
        val n=1f/max(1e-8f,sqrt(ss));for(j in 0 until 64)out[j]*=n
    }
}
