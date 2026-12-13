package app.hikari.ui.source

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ArrowDownward
import androidx.compose.material.icons.rounded.ArrowUpward
import androidx.compose.material.icons.rounded.CheckBox
import androidx.compose.material.icons.rounded.CheckBoxOutlineBlank
import androidx.compose.material.icons.rounded.DisabledByDefault
import androidx.compose.material.icons.rounded.ExpandLess
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material.icons.rounded.UnfoldMore
import androidx.compose.material3.Checkbox
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.unit.dp
import app.hikari.ui.components.PrimaryButton
import app.hikari.ui.components.SoftButton
import app.hikari.ui.theme.Hikari
import app.hikari.ui.theme.corner
import eu.kanade.tachiyomi.animesource.model.AnimeFilter
import eu.kanade.tachiyomi.animesource.model.AnimeFilterList

@Composable
fun FilterSheet(
    filters: AnimeFilterList,
    version: Int,
    onChanged: () -> Unit,
    onReset: () -> Unit,
    onApply: () -> Unit,
    onDismiss: () -> Unit,
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = MaterialTheme.colorScheme.surfaceContainer,
    ) {
        Column(Modifier.navigationBarsPadding()) {
            Row(Modifier.fillMaxWidth().padding(horizontal = 20.dp), verticalAlignment = Alignment.CenterVertically) {
                Text("Фильтры", style = MaterialTheme.typography.titleLarge, modifier = Modifier.weight(1f))
                SoftButton("Сбросить", onReset, height = 38.dp)
                Spacer(Modifier.width(8.dp))
                PrimaryButton("Применить", onApply, height = 38.dp)
            }
            Spacer(Modifier.padding(4.dp))
            // Filters are mutated in place; passing [version] down makes the rows recompose.
            LazyColumn(Modifier.fillMaxWidth().padding(bottom = 12.dp)) {
                itemsIndexed(filters.list) { _, filter -> FilterItem(filter, version, onChanged) }
            }
        }
    }
}

@Composable
private fun FilterItem(filter: AnimeFilter<*>, version: Int, onChanged: () -> Unit, nested: Boolean = false) {
    val pad = if (nested) 32.dp else 20.dp
    when (filter) {
        is AnimeFilter.Header -> Text(
            filter.name,
            style = MaterialTheme.typography.labelLarge,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(start = pad, end = 20.dp, top = 14.dp, bottom = 4.dp),
        )
        is AnimeFilter.Separator -> HorizontalDivider(Modifier.padding(horizontal = 20.dp, vertical = 8.dp), color = MaterialTheme.colorScheme.outlineVariant)
        is AnimeFilter.CheckBox -> Row(
            Modifier.fillMaxWidth().clickable { filter.state = !filter.state; onChanged() }.padding(start = pad - 12.dp, end = 20.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Checkbox(checked = filter.state, onCheckedChange = { filter.state = it; onChanged() })
            Text(filter.name, style = MaterialTheme.typography.bodyLarge)
        }
        is AnimeFilter.TriState -> Row(
            Modifier
                .fillMaxWidth()
                .clickable {
                    filter.state = when (filter.state) {
                        AnimeFilter.TriState.STATE_IGNORE -> AnimeFilter.TriState.STATE_INCLUDE
                        AnimeFilter.TriState.STATE_INCLUDE -> AnimeFilter.TriState.STATE_EXCLUDE
                        else -> AnimeFilter.TriState.STATE_IGNORE
                    }
                    onChanged()
                }
                .padding(start = pad, end = 20.dp, top = 12.dp, bottom = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            val (icon, tint) = when (filter.state) {
                AnimeFilter.TriState.STATE_INCLUDE -> Icons.Rounded.CheckBox to Hikari.colors.accent
                AnimeFilter.TriState.STATE_EXCLUDE -> Icons.Rounded.DisabledByDefault to MaterialTheme.colorScheme.error
                else -> Icons.Rounded.CheckBoxOutlineBlank to MaterialTheme.colorScheme.onSurfaceVariant
            }
            Icon(icon, null, tint = tint)
            Spacer(Modifier.width(16.dp))
            Text(filter.name, style = MaterialTheme.typography.bodyLarge)
        }
        is AnimeFilter.Text -> OutlinedTextField(
            value = filter.state,
            onValueChange = { filter.state = it; onChanged() },
            label = { Text(filter.name) },
            singleLine = true,
            shape = RoundedCornerShape(corner(14)),
            modifier = Modifier.fillMaxWidth().padding(horizontal = pad, vertical = 6.dp),
        )
        is AnimeFilter.Select<*> -> SelectFilter(filter, version, onChanged, pad)
        is AnimeFilter.Sort -> SortFilter(filter, version, onChanged, pad)
        is AnimeFilter.Group<*> -> GroupFilter(filter, version, onChanged, pad)
        is AnimeFilter.AutoComplete -> OutlinedTextField(
            value = filter.state.joinToString(", "),
            onValueChange = { v -> filter.state = v.split(',').map { it.trim() }.filter { it.isNotEmpty() }; onChanged() },
            label = { Text(filter.name) },
            placeholder = { Text(filter.hint) },
            shape = RoundedCornerShape(corner(14)),
            modifier = Modifier.fillMaxWidth().padding(horizontal = pad, vertical = 6.dp),
        )
    }
}

@Composable
private fun SelectFilter(filter: AnimeFilter.Select<*>, version: Int, onChanged: () -> Unit, pad: androidx.compose.ui.unit.Dp) {
    var open by remember { mutableStateOf(false) }
    val values = filter.values
    Row(
        Modifier.fillMaxWidth().clickable { open = true }.padding(start = pad, end = 20.dp, top = 10.dp, bottom = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(filter.name, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Text(values.getOrNull(filter.state)?.toString().orEmpty(), style = MaterialTheme.typography.bodyLarge)
        }
        Icon(Icons.Rounded.UnfoldMore, null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
        DropdownMenu(open, onDismissRequest = { open = false }, shape = RoundedCornerShape(corner(16))) {
            values.forEachIndexed { index, v ->
                DropdownMenuItem(
                    text = {
                        Text(
                            v.toString(),
                            color = if (index == filter.state) Hikari.colors.accent else MaterialTheme.colorScheme.onSurface,
                        )
                    },
                    onClick = {
                        filter.state = index
                        open = false
                        onChanged()
                    },
                )
            }
        }
    }
}

@Composable
private fun SortFilter(filter: AnimeFilter.Sort, version: Int, onChanged: () -> Unit, pad: androidx.compose.ui.unit.Dp) {
    var expanded by remember { mutableStateOf(false) }
    Column {
        ExpandHeader(filter.name, expanded, pad) { expanded = !expanded }
        AnimatedVisibility(expanded) {
            Column {
                filter.values.forEachIndexed { index, name ->
                    val selected = filter.state?.index == index
                    Row(
                        Modifier
                            .fillMaxWidth()
                            .clickable {
                                val asc = if (selected) !(filter.state?.ascending ?: false) else false
                                filter.state = AnimeFilter.Sort.Selection(index, asc)
                                onChanged()
                            }
                            .padding(start = pad + 12.dp, end = 20.dp, top = 12.dp, bottom = 12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            name,
                            style = MaterialTheme.typography.bodyLarge,
                            modifier = Modifier.weight(1f),
                            color = if (selected) Hikari.colors.accent else MaterialTheme.colorScheme.onSurface,
                        )
                        if (selected) {
                            Icon(
                                if (filter.state?.ascending == true) Icons.Rounded.ArrowUpward else Icons.Rounded.ArrowDownward,
                                null,
                                tint = Hikari.colors.accent,
                                modifier = Modifier.size(20.dp),
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun GroupFilter(filter: AnimeFilter.Group<*>, version: Int, onChanged: () -> Unit, pad: androidx.compose.ui.unit.Dp) {
    var expanded by remember { mutableStateOf(false) }
    Column {
        ExpandHeader(filter.name, expanded, pad) { expanded = !expanded }
        AnimatedVisibility(expanded) {
            Column(verticalArrangement = Arrangement.spacedBy(0.dp)) {
                filter.state.filterIsInstance<AnimeFilter<*>>().forEach { FilterItem(it, version, onChanged, nested = true) }
            }
        }
    }
}

@Composable
private fun ExpandHeader(title: String, expanded: Boolean, pad: androidx.compose.ui.unit.Dp, onClick: () -> Unit) {
    Row(
        Modifier
            .fillMaxWidth()
            .padding(horizontal = 12.dp)
            .clip(RoundedCornerShape(corner(14)))
            .clickable(onClick = onClick)
            .padding(start = pad - 12.dp, end = 8.dp, top = 14.dp, bottom = 14.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(title, style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f))
        Icon(if (expanded) Icons.Rounded.ExpandLess else Icons.Rounded.ExpandMore, null)
    }
}
