package app.hikari.ui.settings

import android.annotation.SuppressLint
import android.content.Context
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
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Checkbox
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.preference.EditTextPreference
import androidx.preference.ListPreference
import androidx.preference.MultiSelectListPreference
import androidx.preference.Preference
import androidx.preference.PreferenceCategory
import androidx.preference.PreferenceGroup
import androidx.preference.PreferenceManager
import androidx.preference.PreferenceScreen
import androidx.preference.TwoStatePreference
import app.hikari.container
import app.hikari.ui.components.EmptyState
import app.hikari.ui.components.ScreenHeader
import app.hikari.ui.theme.corner
import app.hikari.ui.webview.WebViewActivity
import app.hikari.util.readableMessage
import eu.kanade.tachiyomi.animesource.ConfigurableAnimeSource
import eu.kanade.tachiyomi.animesource.preferenceKey

@Composable
fun SourcePreferencesScreen(sourceId: Long, onBack: () -> Unit) {
    val context = LocalContext.current
    val hikariManager = context.container.hikariSources
    val installed by hikariManager.installed.collectAsStateWithLifecycle()
    val hikari = installed.firstOrNull { it.manifest.sourceId == sourceId }
    if (hikari != null) {
        HikariSourcePreferences(hikari, onBack, onLogin = { url ->
            context.startActivity(WebViewActivity.hikariLoginIntent(context, url, sourceId, hikari.manifest.name))
        }) { key, value ->
            hikariManager.setSetting(sourceId, key, value)
        }
        return
    }
    val source = remember(sourceId) { context.container.sources.get(sourceId) }
    val result = remember(source) { (source as? ConfigurableAnimeSource)?.let { buildScreen(context, it) } }
    var version by remember { mutableIntStateOf(0) }
    Column(Modifier.fillMaxSize()) {
        ScreenHeader(source?.name ?: "Источник", subtitle = "Настройки источника", onBack = onBack)
        val screen = result?.getOrNull()
        when {
            result == null -> EmptyState(Icons.Rounded.Settings, "Нет настроек", "У этого источника нет настраиваемых параметров.")
            screen == null -> EmptyState(Icons.Rounded.Settings, "Не удалось открыть настройки", result.exceptionOrNull()?.readableMessage().orEmpty())
            else -> {
                val prefs = flatten(screen)
                LazyColumn(
                    contentPadding = PaddingValues(start = 16.dp, end = 16.dp, bottom = 24.dp),
                    verticalArrangement = Arrangement.spacedBy(2.dp),
                    modifier = Modifier.navigationBarsPadding(),
                ) {
                    items(prefs) { (pref, depth) ->
                        PreferenceRow(pref, depth, version) { version++ }
                    }
                }
            }
        }
    }
}

// Extensions are handed a PreferenceScreen (the Aniyomi API): PreferenceManager is the only way to build one,
// and androidx marks it as its own. No public alternative exists.
@SuppressLint("RestrictedApi")
private fun buildScreen(context: Context, source: ConfigurableAnimeSource): Result<PreferenceScreen> = runCatching {
    val manager = PreferenceManager(context)
    manager.sharedPreferencesName = source.preferenceKey()
    val screen = manager.createPreferenceScreen(context)
    source.setupPreferenceScreen(screen)
    screen
}

private fun flatten(group: PreferenceGroup, depth: Int = 0): List<Pair<Preference, Int>> {
    val out = mutableListOf<Pair<Preference, Int>>()
    for (i in 0 until group.preferenceCount) {
        val p = group.getPreference(i)
        out += p to depth
        if (p is PreferenceGroup && p !is PreferenceScreen) out += flatten(p, depth + 1)
    }
    return out
}

@Composable
private fun PreferenceRow(pref: Preference, depth: Int, version: Int, onChanged: () -> Unit) {
    if (!pref.isVisible) return
    val enabled = pref.isEnabled
    var dialog by remember { mutableStateOf(false) }
    val title = pref.title?.toString().orEmpty()
    val summary = runCatching { pref.summary?.toString() }.getOrNull()
    when (pref) {
        is PreferenceCategory -> Text(
            title,
            style = MaterialTheme.typography.labelLarge,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(start = 4.dp, top = 18.dp, bottom = 6.dp),
        )
        is TwoStatePreference -> SwitchRow(title, summary, pref.isChecked, enabled) { checked ->
            if (pref.callChangeListener(checked)) pref.isChecked = checked
            onChanged()
        }
        else -> {
            Column(
                Modifier
                    .fillMaxWidth()
                    .clickable(enabled = enabled) {
                        when (pref) {
                            is ListPreference, is MultiSelectListPreference, is EditTextPreference -> dialog = true
                            else -> {
                                // The preference comes from the extension: performClick is how androidx runs it.
                                @SuppressLint("RestrictedApi")
                                runCatching { pref.performClick() }
                                onChanged()
                            }
                        }
                    }
                    .padding(horizontal = 16.dp, vertical = 12.dp),
            ) {
                Text(title, style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.onSurface.copy(alpha = if (enabled) 1f else 0.5f))
                val shown = when (pref) {
                    is ListPreference -> summary?.takeIf { it.isNotBlank() && !it.contains("%s") } ?: pref.entry?.toString()
                    is EditTextPreference -> summary?.takeIf { it.isNotBlank() } ?: pref.text
                    else -> summary
                }
                if (!shown.isNullOrBlank()) {
                    Text(shown, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
        }
    }
    if (dialog) {
        when (pref) {
            is MultiSelectListPreference -> MultiSelectDialog(pref, onDismiss = { dialog = false }, onChanged = onChanged)
            is ListPreference -> ListDialog(pref, onDismiss = { dialog = false }, onChanged = onChanged)
            is EditTextPreference -> EditTextDialog(pref, onDismiss = { dialog = false }, onChanged = onChanged)
        }
    }
}

@Composable
private fun ListDialog(pref: ListPreference, onDismiss: () -> Unit, onChanged: () -> Unit) {
    val entries = pref.entries.orEmpty()
    val values = pref.entryValues.orEmpty()
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(pref.dialogTitle?.toString() ?: pref.title?.toString().orEmpty()) },
        text = {
            Column(Modifier.heightIn(max = 420.dp).verticalScroll(rememberScrollState())) {
                entries.forEachIndexed { i, entry ->
                    val value = values.getOrNull(i)?.toString() ?: return@forEachIndexed
                    Row(
                        Modifier.fillMaxWidth().clickable {
                            if (pref.callChangeListener(value)) pref.value = value
                            onChanged()
                            onDismiss()
                        },
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        RadioButton(selected = pref.value == value, onClick = null, modifier = Modifier.padding(12.dp))
                        Text(entry.toString(), style = MaterialTheme.typography.bodyLarge)
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text("Отмена") } },
    )
}

@Composable
private fun MultiSelectDialog(pref: MultiSelectListPreference, onDismiss: () -> Unit, onChanged: () -> Unit) {
    val entries = pref.entries.orEmpty()
    val values = pref.entryValues.orEmpty().map { it.toString() }
    var selected by remember { mutableStateOf(pref.values.toSet()) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(pref.dialogTitle?.toString() ?: pref.title?.toString().orEmpty()) },
        text = {
            Column(Modifier.heightIn(max = 420.dp).verticalScroll(rememberScrollState())) {
                entries.forEachIndexed { i, entry ->
                    val value = values.getOrNull(i) ?: return@forEachIndexed
                    Row(
                        Modifier.fillMaxWidth().clickable { selected = if (value in selected) selected - value else selected + value },
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Checkbox(checked = value in selected, onCheckedChange = null, modifier = Modifier.padding(12.dp))
                        Text(entry.toString(), style = MaterialTheme.typography.bodyLarge)
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = {
                if (pref.callChangeListener(selected)) pref.values = selected
                onChanged()
                onDismiss()
            }) { Text("Готово") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Отмена") } },
    )
}

@Composable
private fun EditTextDialog(pref: EditTextPreference, onDismiss: () -> Unit, onChanged: () -> Unit) {
    var text by remember { mutableStateOf(pref.text.orEmpty()) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(pref.dialogTitle?.toString() ?: pref.title?.toString().orEmpty()) },
        text = {
            Column {
                pref.dialogMessage?.let { Text(it.toString(), style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(bottom = 8.dp)) }
                OutlinedTextField(text, { text = it }, shape = RoundedCornerShape(corner(14)), modifier = Modifier.fillMaxWidth())
            }
        },
        confirmButton = {
            TextButton(onClick = {
                if (pref.callChangeListener(text)) pref.text = text
                onChanged()
                onDismiss()
            }) { Text("Сохранить") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Отмена") } },
    )
}
