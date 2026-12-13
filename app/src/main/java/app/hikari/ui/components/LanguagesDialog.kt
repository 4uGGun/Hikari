package app.hikari.ui.components

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Checkbox
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.unit.dp
import app.hikari.data.AppSettings
import app.hikari.ui.theme.corner
import app.hikari.util.languageName

/** Languages of sources, extensions and modules that are shown in Hikari. */
fun languageOptions(vararg sources: Collection<String>): List<String> =
    (sources.flatMap { it } + AppSettings.DEFAULT_LANGUAGES + "uk")
        .map { it.lowercase() }
        .filter { it.isNotBlank() }
        .distinct()
        .sortedWith(compareBy({ it != "all" }, { it != "ru" }, { it != "en" }, { it != "ja" }, { languageName(it) }))

@Composable
fun LanguagesDialog(languages: List<String>, enabled: Set<String>, onToggle: (String) -> Unit, onDismiss: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Языки источников") },
        text = {
            Column {
                Text(
                    "Источники, расширения и модули на других языках скрываются в разделе «Источники» и не участвуют в поиске.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Spacer(Modifier.height(10.dp))
                LazyColumn(Modifier.heightIn(max = 380.dp)) {
                    items(languages, key = { it }) { lang ->
                        Row(
                            Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(corner(12)))
                                .clickable { onToggle(lang) }
                                .padding(vertical = 2.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Checkbox(checked = lang in enabled, onCheckedChange = { onToggle(lang) })
                            Text(app.hikari.util.languageLabel(lang), style = MaterialTheme.typography.bodyLarge)
                        }
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text("Готово") } },
    )
}
