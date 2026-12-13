package app.hikari.extension

import android.graphics.drawable.Drawable
import eu.kanade.tachiyomi.animesource.AnimeSource

data class InstalledExtension(
    val name: String,
    val pkgName: String,
    val versionName: String,
    val versionCode: Long,
    val libVersion: Double,
    val lang: String,
    val isNsfw: Boolean,
    val sources: List<AnimeSource>,
    val icon: Drawable?,
    val isShared: Boolean,
    val signatureHash: String,
    val hasUpdate: Boolean = false,
    val isObsolete: Boolean = false,
    val repoUrl: String? = null,
    val iconUrl: String? = null,
)

data class UntrustedExtension(
    val name: String,
    val pkgName: String,
    val versionName: String,
    val versionCode: Long,
    val libVersion: Double,
    val signatureHash: String,
    val isShared: Boolean,
    val icon: Drawable?,
)

data class FailedExtension(
    val name: String,
    val pkgName: String,
    val versionName: String,
    val message: String,
    val isShared: Boolean,
)

data class AvailableSource(val id: Long, val name: String, val lang: String, val baseUrl: String)

data class AvailableExtension(
    val name: String,
    val pkgName: String,
    val versionName: String,
    val versionCode: Long,
    val libVersion: Double,
    val lang: String,
    val isNsfw: Boolean,
    val sources: List<AvailableSource>,
    val apkName: String,
    val iconUrl: String,
    val repoUrl: String,
    val repoName: String,
) {
    val apkUrl: String get() = "$repoUrl/apk/$apkName"
}

sealed interface InstallStep {
    data class Downloading(val progress: Float) : InstallStep
    data object Installing : InstallStep
    data class Failed(val message: String) : InstallStep
}
