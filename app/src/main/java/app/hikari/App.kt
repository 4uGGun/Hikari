package app.hikari

import android.app.Application
import android.content.Context
import coil3.ImageLoader
import coil3.PlatformContext
import coil3.SingletonImageLoader
import coil3.disk.DiskCache
import coil3.memory.MemoryCache
import coil3.network.okhttp.OkHttpNetworkFetcherFactory
import coil3.request.crossfade
import eu.kanade.tachiyomi.AppInfo
import okio.Path.Companion.toOkioPath
import java.io.File

class App : Application(), SingletonImageLoader.Factory {
    lateinit var container: AppContainer
        private set

    override fun onCreate() {
        super.onCreate()
        if (BuildConfig.DEBUG) enableStrictMode()
        app.hikari.util.Diag.init(this)
        CrashHandler.install(this)
        AppInfo.init(BuildConfig.VERSION_CODE, BuildConfig.VERSION_NAME)
        container = AppContainer(this)
        container.init()
    }

    /**
     * Debug builds only: disk or network work on the main thread and leaked resources are written to logcat
     * (tag StrictMode). Nothing is stopped or shown, so it never gets in the way.
     */
    private fun enableStrictMode() {
        android.os.StrictMode.setThreadPolicy(
            android.os.StrictMode.ThreadPolicy.Builder()
                .detectDiskReads()
                .detectDiskWrites()
                .detectNetwork()
                .penaltyLog()
                .build(),
        )
        android.os.StrictMode.setVmPolicy(
            android.os.StrictMode.VmPolicy.Builder()
                .detectLeakedClosableObjects()
                .detectLeakedSqlLiteObjects()
                .detectActivityLeaks()
                .penaltyLog()
                .build(),
        )
    }

    override fun newImageLoader(context: PlatformContext): ImageLoader =
        ImageLoader.Builder(context)
            .components { add(OkHttpNetworkFetcherFactory(callFactory = { container.coverCallFactory })) }
            .memoryCache { MemoryCache.Builder().maxSizePercent(context, 0.25).build() }
            .diskCache {
                DiskCache.Builder()
                    .directory(context.cacheDir.resolve("image_cache").toOkioPath())
                    .maxSizeBytes(300L * 1024 * 1024)
                    .build()
            }
            .crossfade(220)
            .build()
}

val Context.container: AppContainer get() = (applicationContext as App).container

fun container(context: Context): AppContainer = context.container

/** Stores the last crash so it can be shown (and shared) on the next launch. */
object CrashHandler {
    private const val FILE = "last_crash.txt"

    fun install(context: Context) {
        val previous = Thread.getDefaultUncaughtExceptionHandler()
        val file = File(context.filesDir, FILE)
        Thread.setDefaultUncaughtExceptionHandler { thread, throwable ->
            runCatching {
                file.writeText(
                    buildString {
                        appendLine(header())
                        appendLine("Android ${android.os.Build.VERSION.RELEASE} (SDK ${android.os.Build.VERSION.SDK_INT}), ${android.os.Build.MANUFACTURER} ${android.os.Build.MODEL}")
                        appendLine("Thread: ${thread.name}")
                        appendLine()
                        append(throwable.stackTraceToString())
                    },
                )
            }
            previous?.uncaughtException(thread, throwable)
        }
    }

    /** «Hikari 1.21.0 (41) · a1b2c3d4» — the build too, so a report says which one it came from. */
    fun header() = "Hikari ${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE}) · ${BuildConfig.BUILD_STAMP}"

    /** Returns the crash of the previous launch. Crashes of other app versions are dropped: they are already fixed or irrelevant. */
    fun consume(context: Context): String? {
        val file = File(context.filesDir, FILE)
        if (!file.exists()) return null
        val text = runCatching { file.readText() }.getOrNull()
        file.delete()
        if (text == null || text.lineSequence().firstOrNull()?.trim() != header()) return null
        app.hikari.util.Diag.e("Crash", text.lineSequence().drop(4).take(3).joinToString(" | "))
        return text
    }
}
