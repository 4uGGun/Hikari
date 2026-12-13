package app.hikari.ui.settings

import android.app.Application
import android.content.Intent
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Button
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.core.content.FileProvider
import androidx.core.net.toUri
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.compose.viewModel
import app.hikari.BuildConfig
import app.hikari.container
import app.hikari.ui.components.CardSurface
import app.hikari.updates.HikariRelease
import app.hikari.updates.PROJECT_URL
import app.hikari.updates.latestRelease
import app.hikari.updates.releaseCheckMessage
import app.hikari.updates.save
import app.hikari.updates.verify
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import okhttp3.Call
import okhttp3.CookieJar
import okhttp3.Request
import java.io.File

internal data class UpdateState(
    val message: String = "Проверка стабильной версии на GitHub",
    val release: HikariRelease? = null,
    val apk: File? = null,
    val checking: Boolean = false,
    val checkFailed: Boolean = false,
    val percent: Int? = null,
)

internal class HikariUpdateViewModel(private val app: Application) : AndroidViewModel(app) {
    val state = MutableStateFlow(UpdateState())
    private val client by lazy {
        app.container.videoClient.newBuilder().cookieJar(CookieJar.NO_COOKIES).followSslRedirects(false).build()
    }
    private var job: Job? = null
    @Volatile private var call: Call? = null

    fun check() {
        if (job?.isActive == true) return
        state.value = UpdateState("Проверяем обновления…", checking = true)
        job = viewModelScope.launch(Dispatchers.IO) {
            try {
                val release = latestRelease(client, BuildConfig.VERSION_CODE.toLong())
                state.value = if (release == null) UpdateState("Установлена актуальная версия")
                else UpdateState("Доступна версия " + release.version + " · " + (release.bytes + 500_000) / 1_000_000 + " МБ", release)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                state.value = UpdateState(releaseCheckMessage(e), checkFailed = true)
            }
        }
    }

    fun download(release: HikariRelease) {
        if (job?.isActive == true) return
        state.value = UpdateState("Скачиваем обновление…", release, percent = 0)
        job = viewModelScope.launch(Dispatchers.IO) {
            val directory = File(app.cacheDir, "app-updates")
            val file = File(directory, release.name)
            try {
                directory.mkdirs()
                directory.listFiles()?.filter { it.extension == "apk" }?.forEach { it.delete() }
                val pending = client.newCall(Request.Builder().url(release.url).build())
                call = pending
                pending.execute().use { response ->
                    require(response.isSuccessful)
                    release.save(response.body.byteStream(), file) { state.value = state.value.copy(percent = it) }
                }
                release.verify(app, file)
                state.value = UpdateState("Версия " + release.version + " готова к установке", release, file)
            } catch (e: Exception) {
                file.delete()
                if (e is CancellationException) throw e
                val message = when {
                    call?.isCanceled() == true -> "Загрузка отменена"
                    e is IllegalArgumentException -> "Не удалось проверить файл или подпись обновления. Установка остановлена."
                    else -> "Не удалось скачать обновление. Проверь сеть и свободное место."
                }
                state.value = UpdateState(message, release)
            } finally {
                call = null
            }
        }
    }

    fun cancel() { call?.cancel() }
    override fun onCleared() { cancel() }
}

@Composable
internal fun HikariUpdateCard(vm: HikariUpdateViewModel = viewModel()) {
    val state by vm.state.collectAsStateWithLifecycle()
    val context = LocalContext.current
    fun install() {
        val file = vm.state.value.apk ?: return
        if (!file.isFile) {
            vm.state.value = vm.state.value.copy(message = "Скачай обновление повторно", apk = null)
            return
        }
        runCatching {
            val uri = FileProvider.getUriForFile(context, context.packageName + ".files", file)
            context.startActivity(Intent(Intent.ACTION_VIEW).setDataAndType(uri, "application/vnd.android.package-archive")
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION))
        }.onFailure { vm.state.value = vm.state.value.copy(message = "Не удалось открыть установщик Android") }
    }
    val permission = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) {
        if (context.packageManager.canRequestPackageInstalls()) install()
        else vm.state.value = vm.state.value.copy(message = "Для обновления разреши установку из Hikari")
    }
    CardSurface(Modifier.fillMaxWidth()) {
        Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("Обновления Hikari", style = MaterialTheme.typography.titleMedium)
            Text(if (BuildConfig.DEBUG) "Обновления доступны в релизной сборке" else state.message,
                style = MaterialTheme.typography.bodyMedium)
            val release = state.release
            val percent = state.percent
            if (!BuildConfig.DEBUG) when {
                state.checking -> LinearProgressIndicator(Modifier.fillMaxWidth())
                percent != null -> {
                    LinearProgressIndicator(progress = { percent / 100f }, modifier = Modifier.fillMaxWidth())
                    TextButton(onClick = vm::cancel) { Text("Отменить · $percent%") }
                }
                state.apk != null -> Button(onClick = {
                    if (context.packageManager.canRequestPackageInstalls()) install()
                    else runCatching {
                        permission.launch(Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, ("package:" + context.packageName).toUri()))
                    }.onFailure { vm.state.value = state.copy(message = "Разреши установку из Hikari в настройках Android") }
                }) { Text("Установить обновление") }
                release != null -> Button(onClick = { vm.download(release) }) { Text("Скачать обновление") }
                else -> Button(onClick = vm::check) { Text("Проверить обновления") }
            }
            if (state.checkFailed) {
                TextButton(onClick = {
                    runCatching { context.startActivity(Intent(Intent.ACTION_VIEW, "$PROJECT_URL/releases".toUri())) }
                        .onFailure { vm.state.value = state.copy(message = "Не удалось открыть страницу выпусков GitHub") }
                }) { Text("Открыть выпуски на GitHub") }
            }
            TextButton(onClick = { runCatching { context.startActivity(Intent(Intent.ACTION_VIEW, PROJECT_URL.toUri())) } }) {
                Text("Исходный код и лицензия GPL 3.0")
            }
        }
    }
}
