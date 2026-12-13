package app.hikari.ui.browse

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.hikari.sources.HikariManifest
import app.hikari.sources.HikariSourceManager
import app.hikari.ui.LocalSnackbar
import app.hikari.ui.launchCatching
import app.hikari.util.languageLabel

internal class HikariPackageActions(
    val pickFile: () -> Unit,
    val enterLink: () -> Unit,
)

@Composable
internal fun rememberHikariPackageActions(
    manager: HikariSourceManager,
): HikariPackageActions {
    val resolver = LocalContext.current.contentResolver
    val scope = rememberCoroutineScope()
    val snackbar = LocalSnackbar.current
    val installed by manager.installed.collectAsStateWithLifecycle()
    var linkDialog by remember { mutableStateOf(false) }
    var url by remember { mutableStateOf("") }
    var pending by remember { mutableStateOf<HikariSourceManager.Pending?>(null) }
    var busy by remember { mutableStateOf(false) }

    fun runAction(block: suspend () -> Unit) {
        if (busy) return
        busy = true
        scope.launchCatching(snackbar) {
            try {
                block()
            } finally {
                busy = false
            }
        }
    }

    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) runAction {
            pending = manager.prepare { resolver.openInputStream(uri) }
        }
    }

    if (linkDialog) {
        AlertDialog(
            onDismissRequest = { if (!busy) linkDialog = false },
            title = { Text("Hikari Source по ссылке") },
            text = {
                OutlinedTextField(
                    value = url,
                    onValueChange = { url = it },
                    enabled = !busy,
                    singleLine = true,
                    label = { Text("Прямая HTTPS-ссылка на .hikari") },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri),
                    modifier = Modifier.fillMaxWidth(),
                )
            },
            confirmButton = {
                TextButton(
                    enabled = !busy && url.isNotBlank(),
                    onClick = {
                        val value = url.trim()
                        runAction {
                            pending = manager.prepareLink(value)
                            linkDialog = false
                        }
                    },
                ) { Text(if (busy) "Загружаем…" else "Продолжить") }
            },
            dismissButton = {
                TextButton(enabled = !busy, onClick = { linkDialog = false }) { Text("Отмена") }
            },
        )
    }

    pending?.let { candidate ->
        val manifest = candidate.manifest
        val previous = installed.firstOrNull { it.manifest.id == manifest.id }
        AlertDialog(
            onDismissRequest = { if (!busy) pending = null },
            title = { Text(if (previous == null) "Установить источник?" else "Заменить пакет источника?") },
            text = {
                Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    HikariManifestSummary(manifest)
                    if (previous != null) {
                        Text("Установленная версия: ${previous.manifest.version}. Привязки в библиотеке сохранятся.")
                    }
                    Text(
                        "Пакет содержит JavaScript и не проверен Hikari. Устанавливайте его только от автора, которому доверяете.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            },
            confirmButton = {
                TextButton(
                    enabled = !busy,
                    onClick = {
                        runAction {
                            val added = manager.install(candidate)
                            pending = null
                            snackbar.showSnackbar("Источник установлен: ${added.name}")
                        }
                    },
                ) { Text(if (busy) "Устанавливаем…" else if (previous == null) "Установить" else "Заменить") }
            },
            dismissButton = {
                TextButton(enabled = !busy, onClick = { pending = null }) { Text("Отмена") }
            },
        )
    }

    return HikariPackageActions(
        pickFile = { if (!busy) picker.launch(arrayOf("*/*")) },
        enterLink = { if (!busy) { url = ""; linkDialog = true } },
    )
}

@Composable
private fun HikariManifestSummary(manifest: HikariManifest) {
    Text("${manifest.name} · версия ${manifest.version} · ${languageLabel(manifest.lang)}")
    Text(manifest.id, style = MaterialTheme.typography.bodySmall)
    manifest.author?.takeIf { it.isNotBlank() }?.let { Text("Автор: $it") }
    Text(
        if (manifest.domains.isEmpty()) "Доступ к сети не запрошен."
        else "Разрешённые HTTPS-домены:\n${manifest.domains.joinToString("\n")}",
        style = MaterialTheme.typography.bodySmall,
    )
}