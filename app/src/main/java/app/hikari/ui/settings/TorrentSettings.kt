package app.hikari.ui.settings

import android.widget.Toast
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.hikari.data.AppSettings
import app.hikari.data.SettingsRepository
import app.hikari.data.TorrentMode
import app.hikari.torrent.TorrServerClient
import app.hikari.torrent.TorrServerManager
import app.hikari.ui.webview.WebViewActivity
import app.hikari.util.plural
import app.hikari.util.readableMessage
import kotlinx.coroutines.launch

internal enum class TorrentField { PORT, ADDRESS, TRACKERS }

/** The stop delays of the built-in server, in minutes; 0 — never. */
private val STOP_CHOICES = listOf(1, 5, 15, 0)
private val CACHE_CHOICES = listOf(64, 128, 256, 512)
private val CONNECTION_CHOICES = listOf(25, 50, 100)

/**
 * «Торренты» of the settings: which TorrServer plays the torrents of torrent extensions — the one inside Hikari or
 * the user's own — its state, port or address, trackers and its own web page.
 */
@Composable
internal fun TorrentGroup(settings: AppSettings, repo: SettingsRepository, manager: TorrServerManager) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val status by manager.status.collectAsStateWithLifecycle()
    var editing by rememberSaveable { mutableStateOf<TorrentField?>(null) }
    LaunchedEffect(settings.torrentMode, settings.torrentAddress) { manager.check() }
    // A running built-in server takes the new cache, connections and upload at once.
    LaunchedEffect(settings.torrentCacheMb, settings.torrentConnections, settings.torrentUpload) { manager.applySettings() }
    TorrentSection(
        settings = settings,
        status = status,
        onMode = repo::setTorrentMode,
        onServer = {
            scope.launch {
                if (status.running) manager.stop() else manager.start().onFailure {
                    Toast.makeText(context, it.readableMessage(), Toast.LENGTH_LONG).show()
                }
            }
        },
        onStopMinutes = repo::setTorrentStopMinutes,
        onCache = repo::setTorrentCacheMb,
        onConnections = repo::setTorrentConnections,
        onUpload = repo::setTorrentUpload,
        onEdit = { editing = it },
        onCheck = { scope.launch { manager.check() } },
        onWeb = {
            scope.launch {
                runCatching { manager.webPage() }
                    .onSuccess { url -> context.startActivity(WebViewActivity.intent(context, url, null, "TorrServer")) }
                    .onFailure { Toast.makeText(context, it.readableMessage(), Toast.LENGTH_LONG).show() }
            }
        },
    )
    when (editing) {
        TorrentField.PORT -> TextSettingDialog(
            title = "Порт TorrServer",
            hint = "От 1024 до 65535, обычно 8090",
            initial = settings.torrentPort.toString(),
            keyboard = KeyboardType.Number,
            valid = { it.toIntOrNull() in 1024..65535 },
            onDismiss = { editing = null },
            onSave = { v ->
                repo.setTorrentPort(v.toInt())
                // The running server keeps its port until it is started again.
                scope.launch { manager.stop() }
            },
        )
        TorrentField.ADDRESS -> TextSettingDialog(
            title = "Адрес TorrServer",
            hint = "192.168.1.5:8090",
            initial = settings.torrentAddress,
            keyboard = KeyboardType.Uri,
            valid = { it.isBlank() || TorrServerClient.normalize(it) != null },
            onDismiss = { editing = null },
            onSave = { repo.setTorrentAddress(it) },
        )
        TorrentField.TRACKERS -> TextSettingDialog(
            title = "Трекеры",
            hint = "По одному в строке",
            initial = settings.torrentTrackers,
            keyboard = KeyboardType.Uri,
            singleLine = false,
            onDismiss = { editing = null },
            onSave = { repo.setTorrentTrackers(it) },
            onDefault = { repo.setTorrentTrackers("") },
        )
        null -> Unit
    }
}

/** The rows of «Торренты»; the state of the server comes from [TorrServerManager.status]. */
@Composable
internal fun TorrentSection(
    settings: AppSettings,
    status: TorrServerManager.Status,
    onMode: (TorrentMode) -> Unit,
    onServer: () -> Unit,
    onStopMinutes: (Int) -> Unit,
    onEdit: (TorrentField) -> Unit,
    onCheck: () -> Unit,
    onWeb: () -> Unit,
    onCache: (Int) -> Unit = {},
    onConnections: (Int) -> Unit = {},
    onUpload: (Boolean) -> Unit = {},
) {
    val mode = settings.torrentMode
    Group("Торренты") {
        ChoiceRow(
            "TorrServer",
            TorrentMode.entries.map { it.title },
            mode.ordinal,
            description = "Для расширений с торрентами: серия качается кусками прямо во время просмотра — целиком её ждать не нужно",
        ) { onMode(TorrentMode.entries[it]) }
        when (mode) {
            TorrentMode.BUILT_IN -> {
                NavRow(
                    when {
                        status.starting -> "Сервер запускается…"
                        status.running -> "Сервер работает"
                        else -> "Сервер остановлен"
                    },
                    when {
                        status.starting -> "Это занимает пару секунд"
                        status.running -> listOfNotNull(status.base?.removePrefix("http://"), status.version).joinToString(" · ") + " — нажмите, чтобы остановить"
                        status.error != null -> "Не запустился: ${status.error} — нажмите, чтобы попробовать ещё раз"
                        else -> "Запустится сам, когда понадобится торрент. Нажмите, чтобы запустить сейчас"
                    },
                ) { if (!status.starting) onServer() }
                NavRow("Порт", "${settings.torrentPort} — если он занят другим приложением, выберите другой") { onEdit(TorrentField.PORT) }
                ChoiceRow(
                    "Останавливать после просмотра",
                    STOP_CHOICES.map { if (it == 0) "Нет" else "$it мин" },
                    STOP_CHOICES.indexOf(settings.torrentStopMinutes).coerceAtLeast(0),
                    description = "Через сколько сервер выключится сам, когда ничего не смотрят — ни в Hikari, ни в другом плеере, — чтобы не качать и не раздавать в фоне",
                ) { onStopMinutes(STOP_CHOICES[it]) }
                ChoiceRow(
                    "Кэш",
                    CACHE_CHOICES.map { "$it МБ" },
                    CACHE_CHOICES.indexOf(settings.torrentCacheMb).coerceAtLeast(0),
                    description = "Сколько памяти держать под скачанные куски: больше — меньше пауз при перемотке назад",
                ) { onCache(CACHE_CHOICES[it]) }
                ChoiceRow(
                    "Соединений",
                    CONNECTION_CHOICES.map { it.toString() },
                    CONNECTION_CHOICES.indexOf(settings.torrentConnections).coerceAtLeast(0),
                    description = "Со сколькими раздающими говорить сразу: больше — быстрее старт",
                ) { onConnections(CONNECTION_CHOICES[it]) }
                SwitchRow("Раздавать, пока смотрю", "Отдавать скачанное другим — так торренты живут дольше. Выключите на мобильном трафике", settings.torrentUpload, onChange = onUpload)
                val count = settings.torrentTrackers.lines().count { it.isNotBlank() }
                NavRow("Трекеры", plural(count, "трекер", "трекера", "трекеров") + " — добавляются к каждому торренту, чтобы быстрее найти раздающих") {
                    onEdit(TorrentField.TRACKERS)
                }
            }
            TorrentMode.REMOTE -> {
                NavRow(
                    "Адрес сервера",
                    settings.torrentAddress.ifBlank { "Не указан — например, 192.168.1.5:8090 (TorrServer на ТВ-приставке или компьютере)" },
                ) { onEdit(TorrentField.ADDRESS) }
                NavRow(
                    if (status.running) "Сервер отвечает" else "Проверить связь",
                    when {
                        status.running -> listOfNotNull(status.version, status.base?.removePrefix("http://")).joinToString(" · ")
                        status.error != null -> "${status.error} — телефон и сервер в одной сети? Нажмите, чтобы проверить ещё раз"
                        else -> "Нажмите, чтобы проверить"
                    },
                    onCheck,
                )
            }
            TorrentMode.OFF -> Unit
        }
        // The built-in server has no web page of its own (its settings are above); a full TorrServer has one.
        if (mode == TorrentMode.REMOTE) {
            NavRow("Веб-интерфейс TorrServer", "Кэш, предзагрузка и остальные настройки самого сервера", onWeb)
        }
    }
}

@Composable
private fun TextSettingDialog(
    title: String,
    hint: String,
    initial: String,
    keyboard: KeyboardType,
    onDismiss: () -> Unit,
    onSave: (String) -> Unit,
    valid: (String) -> Boolean = { true },
    singleLine: Boolean = true,
    onDefault: (() -> Unit)? = null,
) {
    var text by remember { mutableStateOf(initial) }
    val ok = valid(text)
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = {
            Column {
                OutlinedTextField(
                    value = text,
                    onValueChange = { text = it },
                    placeholder = { Text(hint) },
                    singleLine = singleLine,
                    isError = !ok,
                    keyboardOptions = KeyboardOptions(keyboardType = keyboard),
                    textStyle = if (singleLine) MaterialTheme.typography.bodyLarge else MaterialTheme.typography.bodySmall,
                    modifier = Modifier.fillMaxWidth().then(if (singleLine) Modifier else Modifier.heightIn(min = 160.dp, max = 320.dp)),
                )
                if (onDefault != null) {
                    Spacer(Modifier.height(4.dp))
                    TextButton(onClick = {
                        onDefault()
                        onDismiss()
                    }) { Text("Вернуть список по умолчанию") }
                }
            }
        },
        confirmButton = {
            TextButton(enabled = ok, onClick = {
                onSave(text)
                onDismiss()
            }) { Text("Сохранить") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Отмена") } },
    )
}
