# Hikari loads third-party extensions at runtime. They link against the app's copy of the
# extension API and its common dependencies, so these must survive R8 with their public API intact.
-dontobfuscate

-keep class eu.kanade.tachiyomi.** { public protected *; }
-keep class tachiyomi.** { public protected *; }

# Common dependencies used by extensions
-keep,allowoptimization class androidx.preference.** { public protected *; }
-keep,allowoptimization class kotlin.** { public protected *; }
-keep,allowoptimization class kotlinx.coroutines.** { public protected *; }
-keep,allowoptimization class kotlinx.serialization.** { public protected *; }
-keep,allowoptimization class kotlin.time.** { public protected *; }
-keep,allowoptimization class okhttp3.** { public protected *; }
-keep,allowoptimization class okio.** { public protected *; }
-keep,allowoptimization class org.jsoup.** { public protected *; }
-keep,allowoptimization class rx.** { public protected *; }
-keep,allowoptimization class app.cash.quickjs.** { public protected *; }
-keep,allowoptimization class uy.kohesive.injekt.** { public protected *; }

# Injekt resolves types from the generic signature of anonymous TypeReference subclasses that are
# generated at each call site (e.g. AppContainer$init$1$...$$inlined$addSingleton$1). R8 full mode
# strips signatures from classes that are not kept, which crashes the app on start.
-keepattributes Signature
-keep class * extends uy.kohesive.injekt.api.FullTypeReference { *; }
-keep class * implements uy.kohesive.injekt.api.TypeReference { *; }
-keep class * implements uy.kohesive.injekt.api.InjektModule { *; }

# Sora module runtime: callbacks are invoked from native QuickJS code.
-keep class * implements com.whl.quickjs.wrapper.JSCallFunction { *; }
-keep class com.whl.quickjs.** { *; }

# RxJava 1.x
-dontwarn sun.misc.**
-keepclassmembers class rx.internal.util.unsafe.*ArrayQueue*Field* {
   long producerIndex;
   long consumerIndex;
}
-keepclassmembers class rx.internal.util.unsafe.BaseLinkedQueueProducerNodeRef {
    rx.internal.util.atomic.LinkedQueueNode producerNode;
}
-keepclassmembers class rx.internal.util.unsafe.BaseLinkedQueueConsumerNodeRef {
    rx.internal.util.atomic.LinkedQueueNode consumerNode;
}
-dontnote rx.internal.util.PlatformDependent
-dontwarn rx.internal.util.**

# OkHttp / Okio
-keepclasseswithmembers class okhttp3.MultipartBody$Builder { *; }
-dontwarn javax.annotation.**
-keepnames class okhttp3.internal.publicsuffix.PublicSuffixDatabase
-dontwarn org.codehaus.mojo.animal_sniffer.*
-dontwarn okhttp3.internal.platform.**
-dontwarn org.conscrypt.**
-dontwarn org.bouncycastle.**
-dontwarn org.openjsse.**
-dontwarn okio.**

# kotlinx.serialization
-keepattributes *Annotation*, InnerClasses, Signature, EnclosingMethod
-dontnote kotlinx.serialization.**
-keepclassmembers class kotlinx.serialization.json.** { *** Companion; }
-keepclasseswithmembers class kotlinx.serialization.json.** { kotlinx.serialization.KSerializer serializer(...); }
-keep,includedescriptorclasses class eu.kanade.**$$serializer { *; }
-keepclassmembers class eu.kanade.** { *** Companion; }
-keepclasseswithmembers class eu.kanade.** { kotlinx.serialization.KSerializer serializer(...); }
-keep,includedescriptorclasses class app.hikari.**$$serializer { *; }
-keepclassmembers class app.hikari.** { *** Companion; }
-keepclasseswithmembers class app.hikari.** { kotlinx.serialization.KSerializer serializer(...); }
-keep class kotlinx.serialization.**
-keepclassmembers class kotlinx.serialization.** { <methods>; }

# Jsoup optional dependency
-dontwarn org.jspecify.**
-dontwarn com.google.re2j.**

# NextLib's FFmpeg decoders: their native code calls back into them by name (growOutputBuffer…).
-keep class io.github.anilbeesetti.nextlib.media3ext.ffdecoder.** { *; }

# Extensions may reference these optional classes; they are not part of the app.
-dontwarn com.google.errorprone.annotations.**
-dontwarn java.lang.invoke.StringConcatFactory
