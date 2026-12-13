package app.hikari.ui.settings

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import app.hikari.sources.HikariSetting
import app.hikari.sources.HikariSourceManager
import app.hikari.ui.LocalSnackbar
import app.hikari.ui.components.EmptyState
import app.hikari.ui.components.ScreenHeader
import app.hikari.ui.launchCatching
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

@Composable
internal fun HikariSourcePreferences(
    source: HikariSourceManager.Installed,
    onBack: () -> Unit,
    onLogin: (String) -> Unit,
    onSave: suspend (String, JsonPrimitive) -> Unit,
) {
    val manifest = source.manifest
    val loginUrl = manifest.loginUrl?.toHttpUrlOrNull()
    val scope = rememberCoroutineScope()
    val snackbar = LocalSnackbar.current
    var selectedKey by rememberSaveable(manifest.id) { mutableStateOf<String?>(null) }
    var saving by remember(manifest.id) { mutableStateOf(false) }

    fun save(field: HikariSetting, value: JsonPrimitive) {
        if (saving) return
        saving = true
        scope.launchCatching(snackbar) {
            try {
                onSave(field.key, value)
                selectedKey = null
            } finally {
                saving = false
            }
        }
    }

    Column(Modifier.fillMaxSize()) {
        ScreenHeader(manifest.name, subtitle = "Настройки источника", onBack = onBack)
        if (manifest.settings.isEmpty() && loginUrl == null) {
            EmptyState(Icons.Rounded.Settings, "Нет настроек", "У этого источника нет настраиваемых параметров.")
            return@Column
        }
        LazyColumn(
            contentPadding = PaddingValues(start = 16.dp, end = 16.dp, bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(2.dp),
            modifier = Modifier.navigationBarsPadding(),
        ) {
            if (loginUrl != null) {
                item {
                    if (source.enabled) {
                        NavRow("Войти на сайт", loginUrl.host) { onLogin(checkNotNull(manifest.loginUrl)) }
                    } else {
                        Text(
                            "Включите источник, чтобы войти на ${loginUrl.host}.",
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp),
                        )
                    }
                }
            }
            items(manifest.settings, key = { it.key }) { field ->
                val value = source.settings[field.key] as? JsonPrimitive ?: field.defaultValue
                when (field) {
                    is HikariSetting.Switch -> SwitchRow(
                        field.label, field.description, value.booleanOrNull == true, enabled = !saving,
                    ) { save(field, JsonPrimitive(it)) }
                    is HikariSetting.Select -> NavRow(
                        field.label,
                        listOfNotNull(field.description, field.options.firstOrNull { it.value == value.content }?.label)
                            .joinToString("\n"),
                    ) { if (!saving) selectedKey = field.key }
                    is HikariSetting.Text -> NavRow(
                        field.label,
                        listOfNotNull(field.description, value.content.takeIf { it.isNotBlank() })
                            .joinToString("\n").ifEmpty { null },
                    ) { if (!saving) selectedKey = field.key }
                }
            }
        }
    }

    val field = manifest.settings.firstOrNull { it.key == selectedKey } ?: return
    val value = (source.settings[field.key] as? JsonPrimitive ?: field.defaultValue).content
    val dismiss = { if (!saving) selectedKey = null }
    when (field) {
        is HikariSetting.Switch -> Unit
        is HikariSetting.Select -> AlertDialog(
            onDismissRequest = dismiss,
            title = { Text(field.label) },
            text = {
                Column(Modifier.heightIn(max = 420.dp).verticalScroll(rememberScrollState())) {
                    field.options.forEach { choice ->
                        Row(
                            Modifier.fillMaxWidth().clickable(enabled = !saving) {
                                save(field, JsonPrimitive(choice.value))
                            },
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            RadioButton(
                                selected = value == choice.value,
                                onClick = null,
                                enabled = !saving,
                                modifier = Modifier.padding(12.dp),
                            )
                            Text(choice.label, style = MaterialTheme.typography.bodyLarge)
                        }
                    }
                }
            },
            confirmButton = { TextButton(enabled = !saving, onClick = dismiss) { Text("Отмена") } },
        )
        is HikariSetting.Text -> {
            var text by rememberSaveable(manifest.id, field.key, value) { mutableStateOf(value) }
            AlertDialog(
                onDismissRequest = dismiss,
                title = { Text(field.label) },
                text = {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        field.description?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
                        OutlinedTextField(
                            value = text,
                            onValueChange = { next ->
                                if (field.accepts(JsonPrimitive(next))) text = next
                            },
                            enabled = !saving,
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth(),
                        )
                    }
                },
                confirmButton = {
                    TextButton(enabled = !saving, onClick = { save(field, JsonPrimitive(text)) }) { Text("Сохранить") }
                },
                dismissButton = { TextButton(enabled = !saving, onClick = dismiss) { Text("Отмена") } },
            )
        }
    }
}