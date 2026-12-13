package app.hikari.ui.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import app.hikari.BuildConfig
import app.hikari.ui.components.CardSurface
import app.hikari.ui.components.ScreenHeader
import app.hikari.ui.components.Wordmark

private val licenses = listOf(
    "Hikari" to "GNU GPL 3.0 · 4uGGun, 2026",
    "TorrServer" to "GNU GPL 3.0",
    "whisper.cpp" to "MIT License — локальные субтитры для шортсов",
    "Aniyomi, Anikku, Mihon" to "Apache License 2.0 — API расширений, загрузчик и сетевые компоненты",
    "Jetpack Compose, Media3, Room, DataStore" to "Apache License 2.0",
    "OkHttp, Okio" to "Apache License 2.0",
    "Coil" to "Apache License 2.0",
    "Haze" to "Apache License 2.0",
    "jsoup" to "MIT License",
    "RxJava, Injekt, QuickJS (zhanghai)" to "Apache License 2.0 / MIT",
    "QuickJS, quickjs-wrapper (HarlonWang)" to "MIT License / Apache License 2.0 — запуск модулей Sora",
    "Kotlin, kotlinx.coroutines, kotlinx.serialization" to "Apache License 2.0",
    "amneziawg-go (Amnezia), WireGuard" to "MIT License — туннель «Другое → Сеть»",
    "gVisor netstack" to "Apache License 2.0 — туннель «Другое → Сеть»",
    "Шрифт Manrope" to "SIL Open Font License 1.1",
)

@Composable
fun AboutScreen(onBack: () -> Unit) {
    Column(Modifier.fillMaxSize()) {
        ScreenHeader("О приложении", onBack = onBack)
        Column(
            Modifier.verticalScroll(rememberScrollState()).padding(16.dp).navigationBarsPadding(),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            CardSurface(Modifier.fillMaxWidth()) {
                Column(Modifier.fillMaxWidth().padding(24.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                    Wordmark()
                    Text("Версия ${BuildConfig.VERSION_NAME}", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    Spacer(Modifier.height(12.dp))
                    Text(
                        "Плеер аниме с поддержкой расширений формата Aniyomi и модулей Sora. Каталог, описания и постеры — Shikimori. Hikari не содержит и не распространяет видео — источники подключаются пользователем самостоятельно, и ответственность за их выбор лежит на нём.",
                        style = MaterialTheme.typography.bodyMedium,
                        textAlign = TextAlign.Center,
                    )
                }
            }
            HikariUpdateCard()
            Text("Открытые компоненты", style = MaterialTheme.typography.titleMedium, modifier = Modifier.padding(start = 4.dp, top = 8.dp))
            licenses.forEach { (name, license) ->
                CardSurface(Modifier.fillMaxWidth()) {
                    Column(Modifier.padding(16.dp)) {
                        Text(name, style = MaterialTheme.typography.titleSmall)
                        Text(license, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
            }
        }
    }
}
