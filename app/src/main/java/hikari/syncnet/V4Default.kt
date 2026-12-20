package hikari.syncnet
import java.io.InputStream
import java.io.DataInputStream
import java.security.MessageDigest

/** Shipment candidate pinned before the blind audit. Shadow diagnostics only: there is no
 * playback mutator/Port/authorization type in this API. One encoder workspace per call. */
class V4Default private constructor(private val model:MetricEncoder){
    companion object{
        const val ASSET="syncnet-shadow-v3.dme"
        const val SIZE=66564
        const val DIGEST="ee8afae41a10795cbaaf66ca79f56bc33490c33f668d07e0530cce88c439185b"
        fun load(input:InputStream):V4Default {
            val b=ByteArray(SIZE);DataInputStream(input).use{it.readFully(b);require(it.read()==-1)}
            val h=MessageDigest.getInstance("SHA-256").digest(b).joinToString(""){(it.toInt()and 255).toString(16).padStart(2,'0')}
            require(h==DIGEST){"wrong v3 shadow model"};return V4Default(MetricEncoder.load(b.inputStream()))
        }
    }
    fun newEncoder():V3Evidence.Encoder {
        val ws=MetricEncoder.Workspace()
        return V3Evidence.Encoder { f,o -> model.encode(f.luma,f.width,f.height,o,ws) }
    }
    fun observe(request:AutoEvidence.Request,cancelled:()->Boolean={false}):V4Evidence.Preview=
        V4Evidence.observe(newEncoder(),request,cancelled)
    fun analyze(request:AutoEvidence.Request,cancelled:()->Boolean={false}):V4Evidence.Report=
        analyzeWithAudio(request,V4Evidence.AudioRelation.UNKNOWN,cancelled)
    fun analyzeWithAudio(request:AutoEvidence.Request,audio:V4Evidence.AudioRelation,
        cancelled:()->Boolean={false}):V4Evidence.Report {
        if(cancelled()||Thread.currentThread().isInterrupted)throw java.util.concurrent.CancellationException("stale")
        if(audio==V4Evidence.AudioRelation.KNOWN_AUDIO_ONLY)
            return V4Evidence.Report(request.key,AutoEvidence.Status.INSUFFICIENT,null,emptyList(),
                listOf("audio_only_offset_not_observable_in_video"),emptyList(),V3Evidence.Counters())
        val r=V4Evidence.analyze(newEncoder(),request,cancelled)
        return if(r.offsetMs!=null && audio!=V4Evidence.AudioRelation.TRUST_DONOR_AV_TIMELINE)
            r.copy(status=AutoEvidence.Status.INSUFFICIENT,offsetMs=null,scopedVideo=emptyList(),
                reasons=listOf("visual_offset_only_audio_timeline_unverified"),visualOffsetMs=r.offsetMs) else r
    }
}
