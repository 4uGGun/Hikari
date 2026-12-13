package app.hikari.ui.shorts

import app.hikari.AppContainer
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.Call
import okhttp3.Request
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.security.MessageDigest

internal enum class CaptionModel(val title: String, val size: Long, val sha256: String) {
    TINY("Tiny", 77_691_713, "be07e048e1e599ad46341c8d2a135645097a538221678b7acdd1b1919c6e1b21"),
    BASE("Base", 147_951_465, "60ed5bc3dd14eea856493d334349b405782ddcaf0028d4b5df4088345fba2efe"),
    SMALL("Small", 487_601_967, "1be3a9b2063867b937e64e2ec7483364a79917e157fa98c5d94b5c1fffea987b");

    val fileName get() = "ggml-" + name.lowercase() + ".bin"
}

internal data class ModelState(
    val selected: CaptionModel? = null,
    val installed: Set<CaptionModel> = emptySet(),
    val downloading: CaptionModel? = null,
    val percent: Int = 0,
    val error: String? = null,
)

/** Only a complete, verified model may be opened by native code. */
internal suspend fun installModel(
    input: InputStream, destination: File, size: Long, sha256: String, progress: (Int) -> Unit,
) {
    val temporary = File.createTempFile("download-", ".part", destination.parentFile)
    try {
        val hash = MessageDigest.getInstance("SHA-256")
        var total = 0L
        val chunk = ByteArray(64 * 1024)
        temporary.outputStream().use { output ->
            while (true) {
                currentCoroutineContext().ensureActive()
                val count = input.read(chunk)
                if (count < 0) break
                total += count
                if (total > size) throw IOException("Invalid size")
                output.write(chunk, 0, count)
                hash.update(chunk, 0, count)
                progress((total * 100 / size).toInt())
            }
        }
        currentCoroutineContext().ensureActive()
        if (total != size || hash.digest().toHexString() != sha256 || !temporary.renameTo(destination)) {
            throw IOException("Model verification failed")
        }
    } finally {
        temporary.delete()
    }
}

/** Application scope keeps a requested download alive when the sheet closes or the activity rotates. */
internal class ShortsModels(private val container: AppContainer) {
    private val directory = File(container.app.noBackupFilesDir, "shorts-whisper")
    fun file(model: CaptionModel) = File(directory, model.fileName)
    private val mutable = MutableStateFlow(ModelState())
    val state = mutable.asStateFlow()
    private var job: Job? = null
    private var call: Call? = null

    init {
        directory.mkdirs()
        directory.listFiles()?.filter { it.extension == "part" }?.forEach { it.delete() }
        val installed = CaptionModel.entries.filter { file(it).length() == it.size }.toSet()
        mutable.value = ModelState(installed.firstOrNull { it.name == container.settings.current.shortsCaptionModel }, installed)
    }

    fun select(model: CaptionModel?) {
        if (model != null && model == state.value.downloading) return
        job?.cancel()
        call?.cancel()
        call = null
        val download = model?.takeUnless { it in state.value.installed }
        mutable.value = state.value.copy(downloading = download, percent = 0, error = null)
        job = container.scope.launch(Dispatchers.Main.immediate) {
            try {
                if (download != null) {
                    val request = Request.Builder()
                        .url("https://huggingface.co/ggerganov/whisper.cpp/resolve/main/" + download.fileName).build()
                    val pending = container.videoClient.newCall(request)
                    call = pending
                    withContext(Dispatchers.IO) {
                        pending.execute().use { response ->
                            if (!response.isSuccessful) throw IOException("HTTP " + response.code)
                            var previous = -1
                            installModel(response.body.byteStream(), file(download), download.size, download.sha256) { pct ->
                                if (pct != previous) {
                                    previous = pct
                                    container.scope.launch(Dispatchers.Main.immediate) {
                                        if (call === pending) mutable.value = state.value.copy(percent = pct)
                                    }
                                }
                            }
                        }
                    }
                    mutable.value = state.value.copy(installed = state.value.installed + download)
                }
                container.settings.setShortsCaptionModel(model?.name ?: "off")
                currentCoroutineContext().ensureActive()
                mutable.value = state.value.copy(selected = model, downloading = null)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                currentCoroutineContext().ensureActive()
                mutable.value = state.value.copy(downloading = null, error = "Не удалось сохранить модель. Проверь сеть и свободное место, затем нажми ещё раз.")
            }
        }
    }
}
