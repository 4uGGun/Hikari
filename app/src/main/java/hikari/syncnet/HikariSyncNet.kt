package hikari.syncnet

import java.io.BufferedInputStream
import java.io.DataInputStream
import java.io.InputStream
import kotlin.math.max
import kotlin.math.sqrt

/** CPU-only 32/64px luma encoder. No Media3, ML runtimes, Android APIs or JNI needed. */
class HikariSyncNet private constructor(private val layers: Array<Layer>) {
    private class Layer(val w:FloatArray,val b:FloatArray)
    companion object {
        const val D = 64
        private val rows = intArrayOf(16, 32, 64, 192, 64)
        private val cols = intArrayOf(9, 144, 288, 256, 192)
        /** HSN1 has fixed architecture and bounded length. Closes the provided input. */
        fun load(input: InputStream): HikariSyncNet = DataInputStream(BufferedInputStream(input)).use { d ->
            require(d.readInt() == 0x48534e31) { "expected HSN1" }
            val q = d.readUnsignedByte()
            require(q == 0 || q == 1) { "unknown storage" }
            repeat(3) { require(d.readUnsignedByte() == 0) { "reserved bits" } }
            fun f32(): Float {
                val f=java.lang.Float.intBitsToFloat(Integer.reverseBytes(d.readInt()))
                require(f.isFinite()) { "nonfinite weight" }; return f
            }
            val layers=Array(5) { i ->
                val nr=rows[i]; val nc=cols[i]; val w=FloatArray(nr*nc)
                if(q==0) for(j in w.indices) w[j]=f32()
                else {
                    val scales=FloatArray(nr) { f32().also { require(it>0f) } }
                    for(r in 0 until nr) for(c in 0 until nc) {
                        val code=d.readByte().toInt(); require(code != -128)
                        w[r*nc+c]=(scales[r]*code).also { require(it.isFinite()) }
                    }
                }
                Layer(w,FloatArray(nr){f32()})
            }
            require(d.read()==-1) { "trailing HSN1 data" }
            HikariSyncNet(layers)
        }
    }
    /** One workspace per concurrent worker, never share across in-flight calls. */
    class Workspace {
        internal val x=FloatArray(256)
        internal val s1=FloatArray(16*8*8)
        internal val s2=FloatArray(32*4*4)
        internal val s3=FloatArray(64*2*2)
        internal val s4=FloatArray(192)
    }
    /** Accepts a tightly packed row-major Y plane. Use exact decoder PTS separately in matcher.
      * No time information/offset/identity/safety decision can be obtained from this function alone. */
    fun encode(y:ByteArray,width:Int,height:Int,out:FloatArray,ws:Workspace) {
        require((width==32 || width==64) && width==height && y.size==width*height) { "expected packed 32/64 square luma" }
        require(out.size>=D)
        val k=width/16
        for(oy in 0 until 16) for(ox in 0 until 16) {
            var s=0
            for(dy in 0 until k) for(dx in 0 until k)
                s += y[(oy*k+dy)*width+ox*k+dx].toInt() and 255
            ws.x[oy*16+ox]=s.toFloat()*(2f/(255*k*k))-1f
        }
        conv(ws.x,1,16,layers[0],ws.s1)
        conv(ws.s1,16,8,layers[1],ws.s2)
        conv(ws.s2,32,4,layers[2],ws.s3)
        dense(ws.s3,layers[3],ws.s4,true)
        dense(ws.s4,layers[4],out,false)
        var s=0f
        for(i in 0 until D) s+=out[i]*out[i]
        val norm=max(sqrt(s),1.0e-8f)
        for(i in 0 until D) out[i]/=norm
    }
    private fun conv(x:FloatArray,ci:Int,h:Int,l:Layer,y:FloatArray){
        val sh=h/2
        for(o in l.b.indices) for(oy in 0 until sh) for(ox in 0 until sh){
            var s=l.b[o]
            val cornerY=2*oy-1;val cornerX=2*ox-1
            for(ic in 0 until ci) for(ky in 0 until 3){
                val iy=cornerY+ky
                if(iy<0 || iy>=h) continue
                val inBase=(ic*h+iy)*h
                val wb=((o*ci+ic)*3+ky)*3
                for(kx in 0 until 3){
                    val ix=cornerX+kx
                    if(ix>=0 && ix<h) s+=x[inBase+ix]*l.w[wb+kx]
                }
            }
            y[(o*sh+oy)*sh+ox]=max(s,0f)
        }
    }
    private fun dense(x:FloatArray,l:Layer,y:FloatArray,relu:Boolean){
        for(o in l.b.indices){
            var s=l.b[o]; val base=o*x.size
            for(i in x.indices) s+=x[i]*l.w[base+i]
            y[o]=if(relu) max(s,0f) else s
        }
    }
}
