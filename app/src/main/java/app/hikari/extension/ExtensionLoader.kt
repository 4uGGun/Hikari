package app.hikari.extension

import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.ApplicationInfo
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.content.pm.PackageInfoCompat
import eu.kanade.tachiyomi.animesource.AnimeCatalogueSource
import eu.kanade.tachiyomi.animesource.AnimeSource
import eu.kanade.tachiyomi.animesource.AnimeSourceFactory
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import java.io.File
import java.security.MessageDigest

/**
 * Loads Aniyomi-compatible anime extensions — both ones installed system-wide (for example by
 * Aniyomi itself) and ones installed privately inside Hikari.
 */
object ExtensionLoader {
    const val EXTENSION_FEATURE = "tachiyomi.animeextension"
    private const val METADATA_SOURCE_CLASS = "tachiyomi.animeextension.class"
    private const val METADATA_SOURCE_FACTORY = "tachiyomi.animeextension.factory"
    private const val METADATA_NSFW = "tachiyomi.animeextension.nsfw"
    const val LIB_VERSION_MIN = 12.0
    const val LIB_VERSION_MAX = 16.0
    private const val PRIVATE_SUFFIX = ".ext"

    @Suppress("DEPRECATION")
    private val PACKAGE_FLAGS = PackageManager.GET_CONFIGURATIONS or
        PackageManager.GET_META_DATA or
        PackageManager.GET_SIGNATURES or
        (if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) PackageManager.GET_SIGNING_CERTIFICATES else 0)

    sealed interface Result {
        data class Success(val extension: InstalledExtension) : Result
        data class Untrusted(val extension: UntrustedExtension) : Result
        data class Error(val extension: FailedExtension) : Result
    }

    private class Candidate(val info: PackageInfo, val isShared: Boolean)

    fun privateDir(context: Context): File = File(context.filesDir, "exts").apply { mkdirs() }

    fun privateFile(context: Context, pkgName: String) = File(privateDir(context), pkgName + PRIVATE_SUFFIX)

    suspend fun loadAll(
        context: Context,
        isTrusted: (pkgName: String, signatures: List<String>) -> Boolean,
    ): List<Result> = coroutineScope {
        val pm = context.packageManager
        val shared = runCatching { installedPackages(pm) }.getOrDefault(emptyList())
            .filter { isPackageAnExtension(it) }
            .map { Candidate(it, isShared = true) }
        val private = privateDir(context).listFiles().orEmpty()
            .filter { it.isFile && it.name.endsWith(PRIVATE_SUFFIX) }
            .mapNotNull { file -> archiveInfo(pm, file)?.takeIf { isPackageAnExtension(it) }?.let { Candidate(it, false) } }
        val candidates = (shared + private)
            .groupBy { it.info.packageName }
            .values
            .mapNotNull { list -> list.maxByOrNull { PackageInfoCompat.getLongVersionCode(it.info) } }
        candidates.map { c -> async(Dispatchers.IO) { load(context, c, isTrusted) } }.awaitAll()
    }

    data class ApkInfo(val pkgName: String, val versionName: String, val signatureHash: String, val signatures: List<String>)

    /** Validates a downloaded APK without installing it. */
    fun inspect(context: Context, apk: File): ApkInfo {
        val info = archiveInfo(context.packageManager, apk)
            ?: error("Не удалось прочитать APK (файл повреждён или это не APK, ${apk.length() / 1024} КБ)")
        require(isPackageAnExtension(info)) { "Это не расширение для аниме-источников (Aniyomi)" }
        val signatures = getSignatures(info)
        require(!signatures.isNullOrEmpty()) { "APK не подписан" }
        return ApkInfo(info.packageName, info.versionName.orEmpty(), signatures.last(), signatures)
    }

    /** Copies [apk] into the private extension directory after validating it. Returns the package name. */
    fun installPrivate(context: Context, apk: File): String {
        val pm = context.packageManager
        val info = archiveInfo(pm, apk) ?: error("Не удалось прочитать APK")
        require(isPackageAnExtension(info)) { "Это не расширение для аниме-источников (Aniyomi)" }
        val newSignatures = getSignatures(info)
        require(!newSignatures.isNullOrEmpty()) { "APK не подписан" }
        val pkgName = info.packageName
        val target = privateFile(context, pkgName)
        val current = (if (target.exists()) archiveInfo(pm, target) else null) ?: sharedInfo(pm, pkgName)
        if (current != null) {
            val old = getSignatures(current).orEmpty()
            require(old.isEmpty() || newSignatures.containsAll(old)) {
                "Подпись не совпадает с установленной версией. Сначала удалите старое расширение."
            }
        }
        if (target.exists()) {
            target.setWritable(true)
            target.delete()
        }
        apk.copyTo(target, overwrite = true)
        // Android 14+ refuses to load writable dex files.
        target.setReadOnly()
        return pkgName
    }

    fun uninstallPrivate(context: Context, pkgName: String): Boolean {
        val f = privateFile(context, pkgName)
        f.setWritable(true)
        return f.delete()
    }

    fun isPrivate(context: Context, pkgName: String) = privateFile(context, pkgName).exists()

    @SuppressLint("QueryPermissionsNeeded")
    private fun installedPackages(pm: PackageManager): List<PackageInfo> =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            pm.getInstalledPackages(PackageManager.PackageInfoFlags.of(PACKAGE_FLAGS.toLong()))
        } else {
            @Suppress("DEPRECATION")
            pm.getInstalledPackages(PACKAGE_FLAGS)
        }

    private fun sharedInfo(pm: PackageManager, pkgName: String): PackageInfo? = try {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            pm.getPackageInfo(pkgName, PackageManager.PackageInfoFlags.of(PACKAGE_FLAGS.toLong()))
        } else {
            @Suppress("DEPRECATION")
            pm.getPackageInfo(pkgName, PACKAGE_FLAGS)
        }
    } catch (_: PackageManager.NameNotFoundException) {
        null
    }

    fun archiveInfo(pm: PackageManager, file: File): PackageInfo? {
        val info = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            pm.getPackageArchiveInfo(file.absolutePath, PackageManager.PackageInfoFlags.of(PACKAGE_FLAGS.toLong()))
        } else {
            @Suppress("DEPRECATION")
            pm.getPackageArchiveInfo(file.absolutePath, PACKAGE_FLAGS)
        } ?: return null
        info.applicationInfo?.fixBasePaths(file.absolutePath)
        return info
    }

    private fun ApplicationInfo.fixBasePaths(path: String) {
        if (sourceDir == null) sourceDir = path
        if (publicSourceDir == null) publicSourceDir = path
    }

    private fun isPackageAnExtension(info: PackageInfo): Boolean =
        info.reqFeatures.orEmpty().any { it.name == EXTENSION_FEATURE }

    @Suppress("DEPRECATION")
    fun getSignatures(info: PackageInfo): List<String>? {
        val signatures = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            val signingInfo = info.signingInfo ?: return null
            if (signingInfo.hasMultipleSigners()) signingInfo.apkContentsSigners else signingInfo.signingCertificateHistory
        } else {
            info.signatures
        }
        return signatures?.map { sha256(it.toByteArray()) }?.toList()
    }

    private fun sha256(bytes: ByteArray): String =
        MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }

    private fun load(
        context: Context,
        candidate: Candidate,
        isTrusted: (String, List<String>) -> Boolean,
    ): Result {
        val pm = context.packageManager
        val info = candidate.info
        val pkgName = info.packageName
        val appInfo = info.applicationInfo
        val name = appInfo?.let { runCatching { pm.getApplicationLabel(it).toString() }.getOrNull() }
            ?.substringAfter("Aniyomi: ")
            ?.substringAfter("Tachiyomi: ")
            ?: pkgName.substringAfterLast('.')
        val versionName = info.versionName.orEmpty()
        fun fail(message: String) = Result.Error(FailedExtension(name, pkgName, versionName, message, candidate.isShared))
        if (appInfo == null) return fail("Нет данных о приложении")
        val versionCode = PackageInfoCompat.getLongVersionCode(info)
        val libVersion = versionName.substringBeforeLast('.').toDoubleOrNull()
            ?: return fail("Неизвестная версия: $versionName")
        if (libVersion < LIB_VERSION_MIN || libVersion > LIB_VERSION_MAX) {
            return fail("Несовместимая версия расширения ($versionName). Поддерживаются ${LIB_VERSION_MIN.toInt()}–${LIB_VERSION_MAX.toInt()}")
        }
        val signatures = getSignatures(info)
        if (signatures.isNullOrEmpty()) return fail("Расширение не подписано")
        val hash = signatures.last()
        val icon = runCatching { appInfo.loadIcon(pm) }.getOrNull()
        if (!isTrusted(pkgName, signatures)) {
            return Result.Untrusted(
                UntrustedExtension(name, pkgName, versionName, versionCode, libVersion, hash, candidate.isShared, icon),
            )
        }
        val metaData = appInfo.metaData ?: return fail("Нет метаданных расширения")
        val isNsfw = metaData.getInt(METADATA_NSFW) == 1
        val classLoader = try {
            ChildFirstPathClassLoader(appInfo.sourceDir, null, context.classLoader)
        } catch (e: Throwable) {
            return fail("Не удалось загрузить код: ${e.message}")
        }
        val classNames = (metaData.getString(METADATA_SOURCE_CLASS) ?: metaData.getString(METADATA_SOURCE_FACTORY))
            .orEmpty()
            .split(";")
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .map { if (it.startsWith(".")) pkgName + it else it }
        if (classNames.isEmpty()) return fail("В расширении не указаны источники")
        val sources = try {
            classNames.flatMap { className ->
                when (val obj = Class.forName(className, false, classLoader).getDeclaredConstructor().newInstance()) {
                    is AnimeSource -> listOf(obj)
                    is AnimeSourceFactory -> obj.createSources()
                    else -> error("Неизвестный тип источника: ${obj.javaClass.name}")
                }
            }
        } catch (e: Throwable) {
            return fail("Ошибка инициализации: ${e.javaClass.simpleName}: ${e.message}")
        }
        val langs = sources.filterIsInstance<AnimeCatalogueSource>().map { it.lang }.toSet()
        val lang = when (langs.size) {
            0 -> ""
            1 -> langs.first()
            else -> "all"
        }
        return Result.Success(
            InstalledExtension(
                name = name,
                pkgName = pkgName,
                versionName = versionName,
                versionCode = versionCode,
                libVersion = libVersion,
                lang = lang,
                isNsfw = isNsfw,
                sources = sources,
                icon = icon,
                isShared = candidate.isShared,
                signatureHash = hash,
            ),
        )
    }
}
