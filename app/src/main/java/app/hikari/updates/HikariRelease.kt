package app.hikari.updates

import android.content.Context
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.content.pm.PackageInfoCompat
import app.hikari.extension.ExtensionLoader
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.serialization.json.*
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.security.MessageDigest

internal const val PROJECT_URL = "https://github.com/4uGGun/Hikari"
private const val LATEST = "https://api.github.com/repos/4uGGun/Hikari/releases/latest"
internal data class HikariRelease(val version: String, val code: Long, val bytes: Long, val sha256: String) {
    val name get() = "Hikari-$version-$code.apk"
    val url get() = "$PROJECT_URL/releases/download/v$version/$name"
}

internal fun parseRelease(json: String, installed: Long): HikariRelease? {
    val release = Json.parseToJsonElement(json).jsonObject
    require(!release.getValue("draft").jsonPrimitive.boolean && !release.getValue("prerelease").jsonPrimitive.boolean)
    val tag = release.getValue("tag_name").jsonPrimitive.content
    require(tag.matches(Regex("v[0-9]+[.][0-9]+[.][0-9]+")))
    val version = tag.drop(1)
    val pattern = Regex("Hikari-" + Regex.escape(version) + "-([1-9][0-9]{0,9})[.]apk")
    val apk = release.getValue("assets").jsonArray.map { it.jsonObject }
        .single { pattern.matches(it.getValue("name").jsonPrimitive.content) }
    val code = pattern.matchEntire(apk.getValue("name").jsonPrimitive.content)!!.groupValues[1].toLong()
    if (code <= installed) return null
    val size = apk.getValue("size").jsonPrimitive.long
    val digest = apk.getValue("digest").jsonPrimitive.content
    require(size in 1..256L * 1024 * 1024 && digest.matches(Regex("sha256:[0-9a-f]{64}")))
    return HikariRelease(version, code, size, digest.substringAfter(':'))
}

internal class ReleaseHttpException(val status: Int) : IOException("GitHub HTTP $status")

internal fun releaseCheckMessage(error: Exception): String = when (error) {
    is ReleaseHttpException -> when (error.status) {
        404 -> "На GitHub не найден стабильный выпуск Hikari. Попробуй позже."
        403, 429 -> "GitHub ограничил доступ к обновлениям. Попробуй позже."
        else -> "GitHub вернул ошибку HTTP ${error.status}. Попробуй позже."
    }
    is IOException -> "Не удалось подключиться к GitHub. Проверь интернет и повтори попытку."
    else -> "Не удалось прочитать данные обновления. Проверь выпуск на GitHub."
}

internal fun latestRelease(client: OkHttpClient, installed: Long): HikariRelease? {
    val request = Request.Builder().url(LATEST).header("Accept", "application/vnd.github+json").build()
    return client.newCall(request).execute().use { response ->
        if (!response.isSuccessful) throw ReleaseHttpException(response.code)
        parseRelease(response.body.string(), installed)
    }
}

internal suspend fun HikariRelease.save(input: InputStream, file: File, progress: (Int) -> Unit) {
    val hash = MessageDigest.getInstance("SHA-256")
    var count = 0L
    try {
        file.outputStream().buffered().use { out ->
            val buffer = ByteArray(65536)
            while (true) {
                currentCoroutineContext().ensureActive()
                val n = input.read(buffer)
                if (n == -1) break
                count += n
                require(count <= bytes)
                hash.update(buffer, 0, n)
                out.write(buffer, 0, n)
                progress((100 * count / bytes).toInt())
            }
        }
        require(count == bytes && hash.digest().toHexString() == sha256)
    } catch (e: Exception) {
        file.delete()
        throw e
    }
}

@Suppress("DEPRECATION")
private fun PackageInfo.signers() = if (Build.VERSION.SDK_INT >= 28) signingInfo?.apkContentsSigners?.toSet()
    else signatures?.toSet()

@Suppress("DEPRECATION")
internal fun HikariRelease.verify(context: Context, file: File) {
    val pm = context.packageManager
    val flags = if (Build.VERSION.SDK_INT >= 28) PackageManager.GET_SIGNING_CERTIFICATES else PackageManager.GET_SIGNATURES
    val own = pm.getPackageInfo(context.packageName, flags)
    val update = requireNotNull(ExtensionLoader.archiveInfo(pm, file))
    require(accepts(own.packageName, PackageInfoCompat.getLongVersionCode(own), own.signers(),
        update.packageName, update.versionName, PackageInfoCompat.getLongVersionCode(update), update.signers()))
}

internal fun HikariRelease.accepts(
    installedPackage: String, installedCode: Long, installedSigners: Set<*>?,
    apkPackage: String, apkVersion: String?, apkCode: Long, apkSigners: Set<*>?,
) = apkPackage == installedPackage && apkVersion == version && apkCode == code && code > installedCode &&
    !installedSigners.isNullOrEmpty() && installedSigners == apkSigners
