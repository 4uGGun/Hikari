package eu.kanade.tachiyomi

/** Extensions can query the host app version through this object. */
@Suppress("UNUSED")
object AppInfo {
    @Volatile private var versionCode: Int = 1
    @Volatile private var versionName: String = "1.0"

    fun init(versionCode: Int, versionName: String) {
        this.versionCode = versionCode
        this.versionName = versionName
    }

    fun getVersionCode(): Int = versionCode

    fun getVersionName(): String = versionName

    fun getSupportedImageMimeTypes(): List<String> =
        listOf("image/gif", "image/heif", "image/jpeg", "image/jxl", "image/png", "image/webp", "image/avif")
}
