package app.hikari.util

import android.content.Context
import android.os.Build
import android.util.Log
import app.hikari.BuildConfig
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.Executors

/**
 * Small diagnostic journal ("Настройки → Журнал"). Keeps the latest events of extension
 * installs, source requests and playback in a file so the user can share them after a failure.
 */
object Diag {
    private const val FILE = "journal.log"
    private const val MAX_BYTES = 384 * 1024L
    private const val KEEP_BYTES = 192 * 1024
    private const val MEMORY_LINES = 800

    private val writer = Executors.newSingleThreadExecutor { r -> Thread(r, "hikari-journal").apply { isDaemon = true } }
    private val memory = ArrayDeque<String>()
    private val time = SimpleDateFormat("dd.MM HH:mm:ss.SSS", Locale.US)
    private var file: File? = null
    private val _changes = MutableStateFlow(0)
    val changes: StateFlow<Int> = _changes.asStateFlow()

    fun init(context: Context) {
        val f = File(context.filesDir, FILE)
        file = f
        writer.execute {
            runCatching {
                if (f.exists()) {
                    val previous = f.readLines().takeLast(MEMORY_LINES / 2)
                    synchronized(memory) {
                        memory.addAll(0, previous)
                        while (memory.size > MEMORY_LINES) memory.removeFirst()
                    }
                }
            }
            write("—— запуск ${header()} ——")
        }
    }

    fun i(tag: String, message: String) = log('I', tag, message, null)
    fun w(tag: String, message: String, error: Throwable? = null) = log('W', tag, message, error)
    fun e(tag: String, message: String, error: Throwable? = null) = log('E', tag, message, error)

    private fun log(level: Char, tag: String, message: String, error: Throwable?) {
        val details = error?.let { "\n    " + it.describe() } ?: ""
        val line = "${synchronized(time) { time.format(Date()) }} $level/$tag: $message$details"
        if (BuildConfig.DEBUG) {
            when (level) {
                'E' -> Log.e("Hikari/$tag", message, error)
                'W' -> Log.w("Hikari/$tag", message, error)
                else -> Log.i("Hikari/$tag", message)
            }
        }
        writer.execute { write(line) }
    }

    private fun write(line: String) {
        synchronized(memory) {
            memory.addLast(line)
            while (memory.size > MEMORY_LINES) memory.removeFirst()
        }
        _changes.value++
        val f = file ?: return
        runCatching {
            f.appendText(line + "\n")
            if (f.length() > MAX_BYTES) {
                val tail = f.readText().takeLast(KEEP_BYTES)
                f.writeText(tail.substringAfter('\n'))
            }
        }
    }

    fun lines(): List<String> = synchronized(memory) { memory.toList() }

    /** The two lines every report starts with: which build of Hikari, on what. */
    fun about(): String = header() + "\n" +
        "Android ${Build.VERSION.RELEASE} (SDK ${Build.VERSION.SDK_INT}), ${Build.MANUFACTURER} ${Build.MODEL}"

    /**
     * The whole journal to hand over. The file holds far more than the [MEMORY_LINES] the screen shows (and a
     * restart loads back only half of them), so it is read from there; the memory is the fallback for a journal
     * that has not been written out yet.
     */
    fun export(): String {
        val written = file?.let { f -> runCatching { f.readText() }.getOrNull() }?.takeIf { it.isNotBlank() }
        val body = written?.trimEnd() ?: lines().joinToString("\n")
        return about() + "\n\n" + body + "\n"
    }

    fun clear() {
        writer.execute {
            synchronized(memory) { memory.clear() }
            runCatching { file?.writeText("") }
            _changes.value++
        }
    }

    /** «Hikari 1.21.0 (41) · a1b2c3d4» — the build too, so a report says which one it came from. */
    fun header() = "Hikari ${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE}) · ${BuildConfig.BUILD_STAMP}"

    /** One-line description of an error chain without the full stack trace. */
    fun Throwable.describe(): String {
        val parts = generateSequence(this) { it.cause }.take(4).map { t ->
            val name = t.javaClass.simpleName.ifBlank { t.javaClass.name }
            if (t.message.isNullOrBlank()) name else "$name: ${t.message!!.take(300)}"
        }.toList()
        val at = stackTrace.firstOrNull { !it.className.startsWith("kotlin") && !it.className.startsWith("java") }
        return parts.joinToString(" ← ") + (at?.let { " @ ${it.className.substringAfterLast('.')}.${it.methodName}:${it.lineNumber}" } ?: "")
    }
}
