package app.hikari.ui.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Checkbox
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import app.hikari.net.NetSettings
import app.hikari.net.TunnelSourceMode
import app.hikari.source.SourceManager
import eu.kanade.tachiyomi.animesource.online.AnimeHttpSource

/** Keep only the stable ID and display label. No URLs, cookies or tunnel configuration reach this UI. */
internal data class TunnelSourceOption(val id: Long, val name: String, val kind: String)

internal fun installedTunnelSources(entries: Map<Long, SourceManager.Entry>): List<TunnelSourceOption> {
    val supported = entries.values.mapNotNull { entry ->
        val kind = when {
            entry.isSora -> "Sora"
            entry.extension != null && entry.source is AnimeHttpSource -> "Aniyomi"
            else -> return@mapNotNull null // do not offer unsupported clients or sources removed from the device
        }
        val display = SourceManager.displayName(entry.source).filterNot(Char::isISOControl).trim().take(120)
        TunnelSourceOption(entry.source.id, display.ifBlank { "Источник" }, kind)
    }
    val repeated = supported.groupingBy { it.name.lowercase() to it.kind }.eachCount()
    return supported.sortedWith(compareBy({ it.name.lowercase() }, { it.kind }, { it.id })).map { option ->
        if (repeated.getValue(option.name.lowercase() to option.kind) > 1)
            option.copy(kind = option.kind + " · ID " + option.id) else option
    }
}

private val TunnelSourceMode.heading: String
    get() = when (this) {
        TunnelSourceMode.ALL -> "Без фильтра"
        TunnelSourceMode.INCLUDE -> "Белый список"
        TunnelSourceMode.EXCLUDE -> "Чёрный список"
    }

internal fun tunnelSourceSummary(net: NetSettings, sources: List<TunnelSourceOption>): String {
    val mode = net.tunnelSourceMode
    if (mode == TunnelSourceMode.ALL) return mode.heading
    val selectedCount = sources.count { it.id in net.tunnelSourceIds }
    return mode.heading + " · выбрано $selectedCount из ${sources.size}"
}

@Composable
internal fun TunnelSourceRulesDialog(
    initialMode: TunnelSourceMode,
    initialIds: Set<Long>,
    sources: List<TunnelSourceOption>,
    onDismiss: () -> Unit,
    onSave: (TunnelSourceMode, Set<Long>) -> Unit,
) {
    var mode by remember { mutableStateOf(initialMode) }
    var selected by remember { mutableStateOf(initialIds.toSet()) }
    val installedCount = sources.count { it.id in selected }
    val dormantRules = selected.size - installedCount
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Источники через туннель") },
        text = {
            LazyColumn(Modifier.fillMaxWidth().heightIn(max = 400.dp)) {
                item {
                    Text("Для HTTP-запросов Sora и поддерживаемых расширений Aniyomi. " +
                        "При включённом фильтре WebView и торренты из источников недоступны. " +
                        "VPN Android и общий каталог не меняются.",
                        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    Spacer(Modifier.height(8.dp))
                    Column(Modifier.fillMaxWidth().selectableGroup(), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        TunnelSourceMode.entries.forEach { option ->
                            Row(Modifier.fillMaxWidth().heightIn(min = 48.dp)
                                .selectable(selected = mode == option, role = Role.RadioButton, onClick = { mode = option })
                                .padding(vertical = 5.dp), verticalAlignment = Alignment.CenterVertically) {
                                RadioButton(selected = mode == option, onClick = null)
                                Spacer(Modifier.width(10.dp))
                                Text(option.heading, style = MaterialTheme.typography.bodyLarge)
                            }
                        }
                    }
                    val help = when (mode) {
                        TunnelSourceMode.ALL -> "Источники используют встроенный туннель по общим настройкам Hikari."
                        TunnelSourceMode.INCLUDE -> if (installedCount == 0) {
                            "Белый список пуст: ни один поддерживаемый источник не пойдёт через встроенный туннель."
                        } else "Через встроенный туннель пойдут только отмеченные источники."
                        TunnelSourceMode.EXCLUDE -> if (installedCount == 0) {
                            "Чёрный список пуст: ни один поддерживаемый источник не исключён."
                        } else "Отмеченные источники не используют встроенный туннель."
                    }
                    Text(help, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(vertical = 8.dp))
                    if (mode != TunnelSourceMode.ALL && sources.isEmpty()) {
                        Text("Нет установленных источников с поддержкой этого фильтра.",
                            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
                if (mode != TunnelSourceMode.ALL) {
                    items(sources, key = { it.id }) { source ->
                        val checked = source.id in selected
                        Row(
                            Modifier.fillMaxWidth().heightIn(min = 48.dp)
                                .toggleable(value = checked, role = Role.Checkbox, onValueChange = { check ->
                                    selected = if (check) selected + source.id else selected - source.id
                                }).padding(vertical = 5.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Checkbox(checked = checked, onCheckedChange = null)
                            Spacer(Modifier.width(10.dp))
                            Column {
                                Text(source.name, style = MaterialTheme.typography.bodyLarge)
                                Text(source.kind, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                        }
                    }
                    if (dormantRules > 0) item {
                        Text("Правила для отсутствующих источников сохранены и пока не действуют.",
                            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(top = 8.dp))
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = { onSave(mode, selected) }) { Text("Сохранить") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Отмена") } },
    )
}
