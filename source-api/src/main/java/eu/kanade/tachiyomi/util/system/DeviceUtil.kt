package eu.kanade.tachiyomi.util.system

import android.annotation.SuppressLint
import android.os.Build

object DeviceUtil {
    val isMiui: Boolean by lazy { !getSystemProperty("ro.miui.ui.version.name").isNullOrEmpty() }

    val isSamsung: Boolean by lazy { Build.MANUFACTURER.equals("samsung", ignoreCase = true) }

    @SuppressLint("PrivateApi")
    private fun getSystemProperty(key: String): String? = try {
        Class.forName("android.os.SystemProperties").getDeclaredMethod("get", String::class.java).invoke(null, key) as String
    } catch (_: Exception) {
        null
    }
}
