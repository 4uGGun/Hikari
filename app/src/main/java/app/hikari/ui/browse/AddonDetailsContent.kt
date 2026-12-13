package app.hikari.ui.browse

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.Extension
import androidx.compose.material.icons.rounded.NewReleases
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import app.hikari.ui.components.CardSurface
import app.hikari.ui.components.EmptyState
import app.hikari.ui.components.InfoChip
import app.hikari.ui.components.PrimaryButton
import app.hikari.ui.components.ScreenHeader
import app.hikari.ui.components.SoftButton
import app.hikari.ui.components.Tag
import app.hikari.ui.settings.NavRow
import app.hikari.ui.settings.SwitchRow

internal data class AddonUpdate(
    val label: String,
    val onClick: () -> Unit,
    val busy: Boolean = false,
    val available: Boolean = false,
)

internal data class AddonSourceAction(
    val id: Long,
    val name: String,
    val language: String,
    val onOpen: (() -> Unit)? = null,
    val onSettings: (() -> Unit)? = null,
    val settingsSummary: String? = null,
)

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun AddonDetailsContent(
    name: String,
    kind: String,
    version: String?,
    language: String,
    onBack: () -> Unit,
    onRemove: () -> Unit,
    icon: @Composable () -> Unit,
    description: String? = null,
    badges: List<String> = emptyList(),
    info: String? = null,
    enabled: Boolean? = null,
    onToggle: ((Boolean) -> Unit)? = null,
    onCopyLink: (() -> Unit)? = null,
    update: AddonUpdate? = null,
    sources: List<AddonSourceAction> = emptyList(),
    busy: Boolean = false,
) {
    Column(Modifier.fillMaxSize()) {
        ScreenHeader(name, subtitle = "Расширение", onBack = onBack)
        LazyColumn(
            modifier = Modifier.fillMaxWidth().navigationBarsPadding(),
            contentPadding = PaddingValues(start = 16.dp, end = 16.dp, bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            item {
                CardSurface(Modifier.fillMaxWidth()) {
                    Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                            icon()
                            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                                Text(name, style = MaterialTheme.typography.titleLarge)
                                Tag(kind)
                                if (!description.isNullOrBlank()) {
                                    Text(description, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                }
                            }
                        }
                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            if (version != null) InfoChip(version)
                            InfoChip(language)
                            badges.forEach { InfoChip(it) }
                        }
                        if (!info.isNullOrBlank()) {
                            Text(info, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    }
                }
            }
            if (enabled != null && onToggle != null) {
                item {
                    CardSurface(Modifier.fillMaxWidth()) {
                        SwitchRow(
                            "Включён",
                            if (enabled) "Доступен в «Моих источниках» и поиске" else "Скрыт из источников и поиска",
                            checked = enabled,
                            enabled = !busy,
                            onChange = onToggle,
                        )
                    }
                }
            }
            if (sources.isNotEmpty()) {
                item {
                    Text(
                        "Источники",
                        style = MaterialTheme.typography.labelLarge,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(start = 4.dp, top = 4.dp),
                    )
                }
                items(sources, key = { it.id }) { source ->
                    CardSurface(Modifier.fillMaxWidth()) {
                        Column {
                            Column(Modifier.padding(horizontal = 16.dp, vertical = 12.dp)) {
                                Text(source.name, style = MaterialTheme.typography.titleMedium)
                                Text(source.language, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                            source.onOpen?.let { NavRow("Открыть каталог", null, it) }
                            source.onSettings?.let { NavRow("Настройки источника", source.settingsSummary, it) }
                        }
                    }
                }
            }
            if (update != null) {
                item {
                    if (update.available && !update.busy) {
                        PrimaryButton(update.label, update.onClick, Modifier.fillMaxWidth(), icon = Icons.Rounded.NewReleases, enabled = !busy)
                    } else {
                        SoftButton(update.label, update.onClick, Modifier.fillMaxWidth(), icon = Icons.Rounded.Refresh, enabled = !busy && !update.busy)
                    }
                }
            }
            item {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    if (onCopyLink != null) {
                        SoftButton("Ссылка", onCopyLink, Modifier.weight(1f), icon = Icons.Rounded.ContentCopy, enabled = !busy)
                    }
                    SoftButton("Удалить", onRemove, Modifier.weight(1f), icon = Icons.Rounded.Delete, enabled = !busy)
                }
            }
        }
    }
}

@Composable
internal fun AddonNotFound(onBack: () -> Unit) {
    Column(Modifier.fillMaxSize()) {
        ScreenHeader("Расширение", onBack = onBack)
        EmptyState(Icons.Rounded.Extension, "Расширение не найдено", "Возможно, оно было удалено.")
    }
}

@Composable
internal fun ConfirmAddonRemoval(name: String, onDismiss: () -> Unit, onConfirm: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Удалить «$name»?") },
        text = { Text("Тайтлы останутся в библиотеке, но открыть их через этот источник можно будет только после повторной установки расширения.") },
        confirmButton = { TextButton(onClick = onConfirm) { Text("Удалить") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Отмена") } },
    )
}