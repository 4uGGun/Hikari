import org.jetbrains.kotlin.gradle.dsl.JvmTarget
import java.time.LocalDate
import java.util.Properties

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.android)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.kotlin.serialization)
    alias(libs.plugins.ksp)
}

val keystoreProps = Properties().apply {
    val f = rootProject.file("keystore/keystore.properties")
    if (f.exists()) f.inputStream().use { load(it) }
}

val localProps = Properties().apply {
    val f = rootProject.file("local.properties")
    if (f.exists()) f.inputStream().use { load(it) }
}

/** Optional local developer credentials, excluded from source control. */
val keyProps = Properties().apply {
    listOf("shikimori.properties", "keys.properties").map { rootProject.file(it) }.filter { it.exists() }
        .forEach { f -> f.inputStream().use { load(it) } }
}

/**
 * Keys of the services the app uses (Shikimori account sync, TMDB). The first non-empty value wins:
 * -PshikimoriRipClientId=… or ORG_GRADLE_PROJECT_… (CI secrets), local.properties, keys.properties.
 * Empty values are skipped: a missing CI secret arrives as an empty variable. Without a key its feature is off.
 */
fun secret(name: String): String =
    if (providers.gradleProperty("publicRelease").orNull == "true") ""
    else listOf(project.findProperty(name) as? String, localProps.getProperty(name), keyProps.getProperty(name))
        .firstOrNull { !it.isNullOrBlank() }
        .orEmpty()
        .trim()
        .filter { it.isLetterOrDigit() || it in "-_." }

/**
 * A short mark of this build for the crash reports and the journal. Two builds of one version are otherwise
 * indistinguishable in a report, and «is this from before or after the fix?» cannot be answered.
 *
 * The commit it was built from, with a «+» when the working tree had changes on top of it; the date instead
 * when there is no git (the sources are also passed around as a zip, which carries no history).
 */
val buildStamp: String = run {
    fun git(vararg args: String): String? = runCatching {
        val process = ProcessBuilder("git", *args).directory(rootDir).redirectErrorStream(true).start()
        val out = process.inputStream.bufferedReader().use { it.readText() }.trim()
        out.takeIf { process.waitFor() == 0 }
    }.getOrNull()
    val commit = git("rev-parse", "--short=8", "HEAD")?.takeIf { it.isNotEmpty() }
        ?: return@run LocalDate.now().toString()
    val dirty = git("status", "--porcelain")?.isNotEmpty() == true
    if (dirty) "$commit+" else commit
}

android {
    namespace = "app.hikari"
    compileSdk = 36
    ndkVersion = "27.2.12479018"
    externalNativeBuild.cmake {
        path = rootProject.file("tools/whisper/CMakeLists.txt")
        version = "3.22.1"
    }

    defaultConfig {
        applicationId = "app.hikari"
        minSdk = 26
        targetSdk = 36
        versionCode = 54
        versionName = "1.22.12"
        ndk { abiFilters += listOf("arm64-v8a", "armeabi-v7a", "x86_64") }
        externalNativeBuild.cmake {
            arguments += listOf("-DWHISPER_VERSION=${libs.versions.whisper.get()}", "-DANDROID_STL=c++_static",
                "-DANDROID_SUPPORT_FLEXIBLE_PAGE_SIZES=ON")
            targets += "hikari_whisper"
        }
        buildConfigField("String", "SHIKIMORI_RIP_CLIENT_ID", "\"${secret("shikimoriRipClientId")}\"")
        buildConfigField("String", "SHIKIMORI_RIP_CLIENT_SECRET", "\"${secret("shikimoriRipClientSecret")}\"")
        buildConfigField("String", "TMDB_API_KEY", "\"${secret("tmdbApiKey")}\"")
        buildConfigField("String", "BUILD_STAMP", "\"$buildStamp\"")
    }

    signingConfigs {
        // A local signing key can be reused across builds on this machine.
        rootProject.file("keystore/debug.keystore").takeIf { it.exists() }?.let { key ->
            getByName("debug") {
                storeFile = key
                storePassword = "android"
                keyAlias = "androiddebugkey"
                keyPassword = "android"
            }
        }
        if (keystoreProps.isNotEmpty()) {
            create("release") {
                storeFile = rootProject.file(keystoreProps.getProperty("storeFile"))
                storePassword = keystoreProps.getProperty("storePassword")
                keyAlias = keystoreProps.getProperty("keyAlias")
                keyPassword = keystoreProps.getProperty("keyPassword")
            }
        }
    }

    buildTypes {
        debug {
            applicationIdSuffix = ".debug"
            versionNameSuffix = "-debug"
        }
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            signingConfig = signingConfigs.findByName("release") ?: signingConfigs.getByName("debug")
        }
    }

    buildFeatures {
        compose = true
        buildConfig = true
    }

    sourceSets["main"].assets.srcDir(layout.buildDirectory.dir("generated/licenseAssets"))

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    packaging {
        // TorrServer is ~20 MB of native code per ABI: stored compressed, the APK grows by about a third of that.
        jniLibs.useLegacyPackaging = true
        resources.excludes += listOf(
            "/META-INF/{AL2.0,LGPL2.1}",
            "META-INF/versions/9/OSGI-INF/MANIFEST.MF",
            "META-INF/DEPENDENCIES",
            "META-INF/*.version",
            "kotlin-tooling-metadata.json",
        )
    }

    testOptions {
        unitTests.isIncludeAndroidResources = true
        unitTests.isReturnDefaultValues = true
        unitTests.all {
            it.systemProperty("roborazzi.test.record", "true")
            it.maxHeapSize = "2g"
        }
    }

    // Lint does not hold up the APK build: CI runs it as its own step and attaches the report (hikari-lint).
    lint { abortOnError = true; checkReleaseBuilds = false }
}

val copyLicense by tasks.registering(Copy::class) {
    from(rootProject.file("LICENSE"))
    into(layout.buildDirectory.dir("generated/licenseAssets"))
}
tasks.named("preBuild").configure { dependsOn(copyLicense) }

kotlin {
    compilerOptions {
        jvmTarget.set(JvmTarget.JVM_17)
        freeCompilerArgs.addAll(
            "-Xcontext-parameters",
            "-Xwhen-guards",
            "-opt-in=kotlin.RequiresOptIn",
            "-opt-in=androidx.compose.material3.ExperimentalMaterial3Api",
            "-opt-in=androidx.compose.foundation.ExperimentalFoundationApi",
            "-opt-in=androidx.compose.foundation.layout.ExperimentalLayoutApi",
            "-opt-in=androidx.media3.common.util.UnstableApi",
            "-opt-in=dev.chrisbanes.haze.ExperimentalHazeApi",
            "-opt-in=dev.chrisbanes.haze.materials.ExperimentalHazeMaterialsApi",
            "-opt-in=kotlinx.coroutines.ExperimentalCoroutinesApi",
            "-opt-in=kotlinx.coroutines.FlowPreview",
            "-opt-in=kotlinx.serialization.ExperimentalSerializationApi",
        )
    }
}

ksp {
    arg("room.schemaLocation", "$projectDir/schemas")
    arg("room.generateKotlin", "true")
}

dependencies {
    implementation(project(":source-api"))
    implementation(libs.okhttp.dnsoverhttps)
    implementation(libs.androidx.webkit)

    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.splashscreen)
    implementation(libs.lifecycle.runtime.compose)
    implementation(libs.lifecycle.viewmodel.compose)
    implementation(libs.lifecycle.process)
    implementation(libs.androidx.work)
    implementation(libs.navigation.compose)

    implementation(platform(libs.compose.bom))
    implementation(libs.compose.ui)
    implementation(libs.compose.ui.graphics)
    implementation(libs.compose.ui.util)
    implementation(libs.compose.ui.tooling.preview)
    implementation(libs.compose.foundation)
    implementation(libs.compose.animation)
    implementation(libs.compose.material3)
    implementation(libs.compose.material.icons)
    debugImplementation(libs.compose.ui.tooling)
    // Debug builds only: watches for leaked screens and ViewModels and shows a report (the «Leaks» icon).
    debugImplementation(libs.leakcanary)

    implementation(libs.media3.exoplayer)
    implementation(libs.media3.exoplayer.hls)
    implementation(libs.media3.exoplayer.dash)
    implementation(libs.media3.datasource.okhttp)
    implementation(libs.media3.ui)
    implementation(libs.media3.inspector.frame)
    implementation(libs.media3.effect)
    implementation(libs.nextlib.media3ext)

    implementation(libs.room.runtime)
    implementation(libs.room.ktx)
    ksp(libs.room.compiler)

    implementation(libs.datastore.preferences)
    implementation(libs.palette)
    implementation(libs.coil.compose)
    implementation(libs.coil.network.okhttp)
    implementation(libs.haze)
    implementation(libs.haze.materials)
    implementation(libs.quickjs.wrapper)
    // Rebuilt from pinned upstream source by tools/torrserver/build.py; no upstream fallback.
    implementation(files(rootProject.layout.buildDirectory.file("torrserver/torrserver.aar")))

    testImplementation(libs.junit)
    testImplementation(libs.robolectric)
    testImplementation(libs.roborazzi)
    testImplementation(libs.roborazzi.compose)
    testImplementation(libs.roborazzi.junit)
    testImplementation(libs.androidx.test.core)
    testImplementation(libs.androidx.test.junit)
    testImplementation(libs.coroutines.test)
    testImplementation(libs.okhttp.mockwebserver)
    testImplementation(platform(libs.compose.bom))
    testImplementation(libs.compose.ui.test.junit4)
    debugImplementation(libs.compose.ui.test.manifest)
}
