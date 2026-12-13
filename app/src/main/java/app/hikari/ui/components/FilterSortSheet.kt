package app.hikari.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.FilterList
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.hikari.ui.theme.Hikari

/**
 * One group of chips in the sheet: «Просмотр», «Когда смотрели», the order. One option of a group is on;
 * [default] means «no filter». An empty [title] — no heading.
 */
class SheetChoice(
    val title: String,
    val options: List<String>,
    val selected: Int,
    val onSelect: (Int) -> Unit,
    val default: Int = 0,
) {
    val active: Boolean get() = selected != default
}

fun List<SheetChoice>.activeCount(): Int = count { it.active }

/** Turns every filter off. */
fun List<SheetChoice>.resetAll() = forEach { if (it.active) it.onSelect(it.default) }

/**
 * The one header button for filters and the order: opens a sheet with two tabs of chips, «Фильтры» and
 * «Сортировка»; a badge shows how many filters are on. [shownCount] — how many titles the filters leave,
 * shown on the sheet's button.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun FilterSortButton(
    filters: List<SheetChoice>,
    sorts: List<SheetChoice>,
    modifier: Modifier = Modifier,
    size: Dp = 42.dp,
    shownCount: Int? = null,
) {
    var open by rememberSaveable { mutableStateOf(false) }
    var page by rememberSaveable { mutableIntStateOf(0) }
    val count = filters.activeCount()
    Box(modifier) {
        GlassIconButton(
            Icons.Rounded.FilterList,
            if (count > 0) "Фильтры и сортировка, включено " + count else "Фильтры и сортировка",
            onClick = { open = true },
            size = size,
            highlighted = count > 0,
        )
        if (count > 0) {
            Box(
                Modifier
                    .align(Alignment.TopEnd)
                    .size(16.dp)
                    .clip(CircleShape)
                    .background(Hikari.colors.cta),
                contentAlignment = Alignment.Center,
            ) {
                Text(count.toString(), color = Hikari.colors.onCta, fontSize = 10.sp, fontWeight = FontWeight.Bold)
            }
        }
    }
    if (open) {
        ModalBottomSheet(
            onDismissRequest = { open = false },
            sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
            containerColor = MaterialTheme.colorScheme.surfaceContainer,
        ) {
            FilterSortContent(filters, sorts, page, onPage = { page = it }, onDone = { open = false }, shownCount = shownCount)
        }
    }
}

/** The search button: the rightmost one in the header, as on every tab. */
@Composable
fun HeaderSearchButton(active: Boolean, onClick: () -> Unit, modifier: Modifier = Modifier, size: Dp = 42.dp) {
    GlassIconButton(
        if (active) Icons.Rounded.Close else Icons.Rounded.Search,
        if (active) "Закрыть поиск" else "Поиск",
        onClick = onClick,
        modifier = modifier,
        size = size,
        highlighted = active,
    )
}

/** The filters that are on, as chips under the header: a tap turns one off; with two or more — «Сбросить». */
@Composable
fun ActiveFilters(
    filters: List<SheetChoice>,
    modifier: Modifier = Modifier,
    contentPadding: PaddingValues = PaddingValues(horizontal = 16.dp),
) {
    val on = filters.filter { it.active }
    if (on.isEmpty()) return
    LazyRow(modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp), contentPadding = contentPadding) {
        items(on.size) { i ->
            val group = on[i]
            Pill(
                group.options[group.selected],
                selected = true,
                onClick = { group.onSelect(group.default) },
                icon = Icons.Rounded.Close,
            )
        }
        if (on.size > 1) {
            item { Pill("Сбросить", selected = false, onClick = { filters.resetAll() }) }
        }
    }
}

@Composable
fun FilterSortContent(
    filters: List<SheetChoice>,
    sorts: List<SheetChoice>,
    page: Int,
    onPage: (Int) -> Unit,
    onDone: () -> Unit,
    modifier: Modifier = Modifier,
    shownCount: Int? = null,
) {
    val count = filters.activeCount()
    Column(
        modifier
            .fillMaxWidth()
            .navigationBarsPadding()
            .padding(start = 20.dp, end = 20.dp, bottom = 20.dp),
    ) {
        SegmentedTabs(
            titles = listOf(if (count > 0) "Фильтры · " + count else "Фильтры", "Сортировка"),
            selected = page,
            onSelect = onPage,
        )
        Column(
            Modifier
                .weight(1f, fill = false)
                .verticalScroll(rememberScrollState()),
        ) {
            (if (page == 0) filters else sorts).forEach { ChipGroup(it) }
        }
        Row(
            Modifier
                .fillMaxWidth()
                .padding(top = 24.dp),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            if (page == 0 && count > 0) {
                OutlinedButton(onClick = { filters.resetAll() }, modifier = Modifier.weight(1f)) { Text("Сбросить") }
            }
            Button(onClick = onDone, modifier = Modifier.weight(1f)) {
                Text(if (shownCount != null) "Показать " + shownCount else "Готово")
            }
        }
    }
}

@Composable
private fun ChipGroup(group: SheetChoice) {
    if (group.title.isNotEmpty()) {
        Text(
            group.title,
            style = MaterialTheme.typography.labelLarge,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(start = 2.dp, top = 20.dp, bottom = 10.dp),
        )
    } else {
        Spacer(Modifier.height(20.dp))
    }
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        group.options.forEachIndexed { i, name ->
            Pill(name, selected = i == group.selected, onClick = { group.onSelect(i) })
        }
    }
}
