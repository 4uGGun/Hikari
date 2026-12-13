package app.hikari.ui.browse

import android.content.ClipboardManager
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ContentPaste
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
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
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.hikari.container
import app.hikari.sora.SoraManifest
import app.hikari.sora.SoraModule
import app.hikari.ui.components.DrawableIcon
import app.hikari.ui.theme.Hikari
import app.hikari.util.readableMessage
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

/**
 * Confirmation for a module that comes from a link (sora://module?url=… or a module library page):
 * shows what will be added before anything is downloaded and run.
 */
@Composable
fun ModuleInstallDialog(url: String, onDismiss: () -> Unit, onAdded: (SoraModule) -> Unit) {
    val context = LocalContext.current
    val sora = context.container.sora
    val scope = rememberCoroutineScope()
    var preview by remember(url) { mutableStateOf<Pair<String, SoraManifest>?>(null) }
    var error by remember(url) { mutableStateOf<String?>(null) }
    var busy by remember(url) { mutableStateOf(false) }
    LaunchedEffect(url) {
        try {
            preview = sora.preview(url)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            error = e.readableMessage()
        }
    }
    val installed = preview?.let { sora.installed(it.first) }
    AlertDialog(
        onDismissRequest = { if (!busy) onDismiss() },
        title = { Text(if (installed != null) "Обновить модуль?" else "Добавить модуль?") },
        text = {
            Column {
                val p = preview
                when {
                    p != null -> ModuleSummary(p.first, p.second)
                    error == null -> BusyRow("Загружаем манифест…")
                    else -> Text(url, style = MaterialTheme.typography.bodySmall, maxLines = 3, overflow = TextOverflow.Ellipsis)
                }
                if (installed != null) {
                    Spacer(Modifier.height(10.dp))
                    Text(
                        "Этот модуль уже добавлен" + installed.manifest.version.takeIf { it.isNotBlank() }?.let { " (версия $it)" }.orEmpty() +
                            " — он будет загружен заново.",
                        style = MaterialTheme.typography.bodySmall,
                    )
                }
                error?.let {
                    Spacer(Modifier.height(10.dp))
                    Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
                }
                if (busy) {
                    Spacer(Modifier.height(12.dp))
                    BusyRow("Загружаем скрипт…")
                }
                Spacer(Modifier.height(12.dp))
                Text(
                    "Скрипт модуля выполняется внутри Hikari в изолированной среде. Добавляйте только модули, которым доверяете.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        },
        confirmButton = {
            TextButton(
                enabled = preview != null && !busy,
                onClick = {
                    val target = preview?.first ?: return@TextButton
                    busy = true
                    error = null
                    scope.launch {
                        try {
                            onAdded(sora.add(target))
                        } catch (e: CancellationException) {
                            throw e
                        } catch (e: Throwable) {
                            error = e.readableMessage()
                        } finally {
                            busy = false
                        }
                    }
                },
            ) { Text(if (installed != null) "Обновить" else "Добавить") }
        },
        dismissButton = { TextButton(onClick = onDismiss, enabled = !busy) { Text("Отмена") } },
    )
}

@Composable
private fun ModuleSummary(url: String, manifest: SoraManifest) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        DrawableIcon(null, size = 48.dp, fallbackUrl = manifest.iconUrl.takeIf { it.isNotBlank() })
        Spacer(Modifier.width(14.dp))
        Column(Modifier.weight(1f)) {
            Text(manifest.sourceName, style = MaterialTheme.typography.titleMedium, maxLines = 2, overflow = TextOverflow.Ellipsis)
            val details = listOfNotNull(
                manifest.version.takeIf { it.isNotBlank() }?.let { "v" + it.removePrefix("v") },
                manifest.language.takeIf { it.isNotBlank() },
                manifest.authorName.takeIf { it.isNotBlank() },
            ).joinToString(" · ")
            if (details.isNotEmpty()) {
                Text(details, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 2)
            }
            Text(
                url.toHttpUrlOrNull()?.host ?: url,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

@Composable
private fun BusyRow(text: String) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp, color = Hikari.colors.accent)
        Spacer(Modifier.width(10.dp))
        Text(text, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}
