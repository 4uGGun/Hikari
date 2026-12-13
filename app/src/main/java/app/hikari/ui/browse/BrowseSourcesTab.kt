package app.hikari.ui.browse

import android.content.ClipData
import android.content.ClipboardManager
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.Crossfade
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGesturesAfterLongPress
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.rememberLazyListState
import app.hikari.ui.components.topEdgeFade
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.ArrowForward
import androidx.compose.material.icons.automirrored.rounded.Sort
import androidx.compose.material.icons.outlined.PushPin
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.ArrowDropDown
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.ChevronRight
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material.icons.rounded.Extension
import androidx.compose.material.icons.rounded.FileOpen
import androidx.compose.material.icons.rounded.Link
import androidx.compose.material.icons.rounded.NewReleases
import androidx.compose.material.icons.rounded.Public
import androidx.compose.material.icons.rounded.PushPin
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.Shield
import androidx.compose.material.icons.rounded.Translate
import androidx.compose.material.icons.rounded.UnfoldLess
import androidx.compose.material.icons.rounded.UnfoldMore
import androidx.compose.material.icons.rounded.Warning
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.zIndex
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import app.hikari.container
import app.hikari.data.AddonsSort
import app.hikari.data.SourcesSort
import app.hikari.extension.AvailableExtension
import app.hikari.extension.InstallStep
import app.hikari.extension.InstalledExtension
import app.hikari.extension.UntrustedExtension
import app.hikari.sora.soraCategoryText
import app.hikari.sora.soraLanguageCode
import app.hikari.ui.LocalBottomBarPadding
import app.hikari.ui.LocalSnackbar
import app.hikari.ui.components.AccentBadge
import app.hikari.ui.components.CardSurface
import app.hikari.ui.components.ReorderScroll
import app.hikari.ui.components.ReorderableColumn
import app.hikari.ui.components.DrawableIcon
import app.hikari.ui.components.EmptyState
import app.hikari.ui.components.GlassIconButton
import app.hikari.ui.components.InfoChip
import app.hikari.ui.components.LanguagesDialog
import app.hikari.ui.components.Pill
import app.hikari.ui.components.PrimaryButton
import app.hikari.ui.components.SegmentedTabs
import app.hikari.ui.components.SoftButton
import app.hikari.ui.components.Tag
import app.hikari.ui.components.bleed
import app.hikari.ui.launchCatching
import app.hikari.ui.search.SearchField
import app.hikari.ui.theme.Hikari
import app.hikari.ui.theme.corner
import app.hikari.util.flagEmoji
import app.hikari.util.languageLabel
import app.hikari.util.languageName
import kotlinx.coroutines.launch

@Composable
internal fun SourcesTab(
    state: SourcesState,
    options: BrowseOptions,
    onOpenSource: (Long, Boolean) -> Unit,
    onOpenSearch: () -> Unit,
    onTogglePin: (Long) -> Unit,
    onGoExtensions: () -> Unit,
    onLanguages: () -> Unit,
    onSort: (SourcesSort) -> Unit,
    onGroupsCollapsed: (Collection<String>, Boolean) -> Unit,
    onLangFilter: (String?) -> Unit,
    onPinnedOrder: (List<Long>) -> Unit,
) {
    val bottom = LocalBottomBarPadding.current
    if (state.loaded && state.isEmpty) {
        if (state.hiddenByLanguage > 0) {
            EmptyState(
                icon = Icons.Rounded.Translate,
                title = "Все источники скрыты",
                message = "Установлено источников: ${state.hiddenByLanguage}, но их языки выключены.",
                actionLabel = "Выбрать языки",
                onAction = onLanguages,
            )
        } else {
            EmptyState(
                icon = Icons.Rounded.Extension,
                title = "Источников пока нет",
                message = "Источники появляются после установки расширений или модулей Sora. Добавьте репозиторий расширений или модуль по ссылке.",
                actionLabel = "Добавить источники",
                onAction = onGoExtensions,
            )
        }
        return
    }
    val chips = remember(state) { langChips((state.pinned + state.sources).map { it.lang }) }
    // A language that is gone (its last source removed) does not keep the list empty.
    val filter = options.langFilter?.takeIf { f -> chips.any { it.lang == f } }
    val pinned = state.pinned.filter { langMatches(it.lang, filter) }
    val sections = remember(state.sources, options.sourcesSort, filter) { sourceSections(state.sources, options.sourcesSort, filter) }
    val foldable = sections.mapNotNull { it.key }
    val listState = rememberLazyListState()
    // The bottom bar covers the end of the list: the edge that scrolls the list is above it.
    val reorder = remember(listState, bottom) { ReorderScroll(listState, bottomInset = bottom) }
    LazyColumn(
        // Scrolled rows melt away under the «Мои источники | Расширения» switch instead of being cut at its edge.
        modifier = reorder.modifier.topEdgeFade(listState),
        state = listState,
        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 12.dp, bottom = bottom),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        item(key = "search") {
            CardSurface(Modifier.fillMaxWidth(), onClick = onOpenSearch) {
                Row(Modifier.padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
                    Box(Modifier.size(42.dp).clip(CircleShape).background(MaterialTheme.colorScheme.surfaceContainerHighest), contentAlignment = Alignment.Center) {
                        Icon(Icons.Rounded.Search, null, tint = MaterialTheme.colorScheme.onSurface)
                    }
                    Spacer(Modifier.width(14.dp))
                    Column(Modifier.weight(1f)) {
                        Text("Поиск в источниках", style = MaterialTheme.typography.titleMedium)
                        Text("Во всех источниках сразу", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    Icon(Icons.AutoMirrored.Rounded.ArrowForward, null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
        }
        if (chips.size > 1) item(key = "langs") { LangFilterRow(chips, filter, onLangFilter) }
        item(key = "sort") {
            SortBar(
                options = SourcesSort.entries.map { it.title },
                selected = options.sourcesSort.ordinal,
                onSelect = { onSort(SourcesSort.entries[it]) },
                foldable = foldable,
                collapsed = options.collapsed,
                onGroupsCollapsed = onGroupsCollapsed,
            )
        }
        if (pinned.isNotEmpty()) {
            item(key = "pinned_h") {
                GroupHeader(
                    title = "Закреплённые",
                    count = pinned.size,
                    subtitle = if (pinned.size > 1) "Зажмите и перетащите, чтобы поменять порядок" else null,
                )
            }
            item(key = "pinned") {
                ReorderableColumn(
                    items = pinned,
                    keyOf = { it.id },
                    onMove = { moved -> onPinnedOrder(mergeOrder(state.pinned.map { it.id }, moved.map { it.id })) },
                    scroll = reorder,
                ) { item, dragging, dragModifier ->
                    SourceRow(item, onOpenSource, onTogglePin, modifier = dragModifier, dragging = dragging)
                }
            }
        }
        sections.forEach { section ->
            val key = section.key
            val expanded = key == null || key !in options.collapsed
            item(key = "h_" + (key ?: section.title)) {
                GroupHeader(
                    title = section.title,
                    count = section.items.size,
                    lang = section.lang,
                    expanded = expanded,
                    onToggle = key?.let { k -> { onGroupsCollapsed(listOf(k), expanded) } },
                )
            }
            if (expanded) {
                items(section.items, key = { "s_" + it.id }) { SourceRow(it, onOpenSource, onTogglePin) }
            }
        }
        if (filter != null && pinned.isEmpty() && sections.isEmpty()) {
            item(key = "nothing") {
                Text(
                    "Нет источников на этом языке",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(16.dp),
                )
            }
        }
        if (state.hiddenByLanguage > 0) {
            item(key = "hidden") {
                TextButton(onClick = onLanguages, modifier = Modifier.fillMaxWidth()) {
                    Text(
                        "Скрыто на других языках: ${state.hiddenByLanguage} · Языки",
                        style = MaterialTheme.typography.labelLarge,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }
    }
}

/** Flags of the languages in the list: one tap shows only that language, «Все» — everything again. */
@Composable
internal fun LangFilterRow(chips: List<LangChip>, selected: String?, onSelect: (String?) -> Unit) {
    LazyRow(
        modifier = Modifier.bleed(16.dp),
        contentPadding = PaddingValues(horizontal = 16.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        item(key = "*") { Pill("Все · ${chips.sumOf { it.count }}", selected == null, { onSelect(null) }) }
        items(chips, key = { it.lang }) { chip ->
            Pill(
                "${flagEmoji(chip.lang)} ${languageName(chip.lang)} · ${chip.count}",
                selected == chip.lang,
                { onSelect(if (selected == chip.lang) null else chip.lang) },
            )
        }
    }
}

/** «⇅ По языку ▾» on the left, «Свернуть все» / «Развернуть все» on the right. */
@Composable
internal fun SortBar(
    options: List<String>,
    selected: Int,
    onSelect: (Int) -> Unit,
    foldable: List<String>,
    collapsed: Set<String>,
    onGroupsCollapsed: (Collection<String>, Boolean) -> Unit,
) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Box {
            var open by remember { mutableStateOf(false) }
            Row(
                Modifier
                    .clip(CircleShape)
                    .clickable { open = true }
                    .semantics { contentDescription = "Сортировка: ${options[selected]}" }
                    .padding(start = 6.dp, end = 4.dp, top = 6.dp, bottom = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(Icons.AutoMirrored.Rounded.Sort, null, modifier = Modifier.size(18.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
                Spacer(Modifier.width(8.dp))
                Text(options[selected], style = MaterialTheme.typography.labelLarge)
                Icon(Icons.Rounded.ArrowDropDown, null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            DropdownMenu(expanded = open, onDismissRequest = { open = false }, shape = RoundedCornerShape(corner(16))) {
                options.forEachIndexed { i, title ->
                    DropdownMenuItem(
                        text = { Text(title) },
                        trailingIcon = { if (i == selected) Icon(Icons.Rounded.Check, null) },
                        onClick = { open = false; onSelect(i) },
                    )
                }
            }
        }
        Spacer(Modifier.weight(1f))
        if (foldable.isNotEmpty()) {
            val allFolded = foldable.all { it in collapsed }
            TextButton(onClick = { onGroupsCollapsed(foldable, !allFolded) }) {
                Icon(if (allFolded) Icons.Rounded.UnfoldMore else Icons.Rounded.UnfoldLess, null, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(6.dp))
                Text(if (allFolded) "Развернуть все" else "Свернуть все", style = MaterialTheme.typography.labelLarge)
            }
        }
    }
}

/** Title of a group; groups with [onToggle] fold and unfold on tap. */
@Composable
internal fun GroupHeader(
    title: String,
    count: Int,
    lang: String? = null,
    subtitle: String? = null,
    expanded: Boolean = true,
    onToggle: (() -> Unit)? = null,
    trailing: @Composable (RowScope.() -> Unit)? = null,
) {
    val turn by animateFloatAsState(if (expanded) 0f else -90f, label = "fold")
    Row(
        Modifier
            .fillMaxWidth()
            .padding(top = 6.dp)
            .clip(RoundedCornerShape(corner(12)))
            .then(if (onToggle != null) Modifier.clickable(onClick = onToggle) else Modifier)
            .semantics { if (onToggle != null) stateDescription = if (expanded) "Развёрнуто" else "Свёрнуто" }
            .padding(start = 4.dp, end = 2.dp, top = 6.dp, bottom = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (lang != null) {
            Text(flagEmoji(lang), fontSize = 18.sp)
            Spacer(Modifier.width(8.dp))
        }
        Column(Modifier.weight(1f)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(title, style = MaterialTheme.typography.titleSmall, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f, fill = false))
                Text(" · $count", style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            if (subtitle != null) {
                Text(subtitle, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
        trailing?.invoke(this)
        if (onToggle != null) {
            Icon(
                Icons.Rounded.ExpandMore,
                null,
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(start = 4.dp).rotate(turn),
            )
        }
    }
}

@Composable
private fun SourceRow(
    item: SourceItem,
    onOpen: (Long, Boolean) -> Unit,
    onTogglePin: (Long) -> Unit,
    modifier: Modifier = Modifier,
    dragging: Boolean = false,
) {
    CardSurface(modifier.fillMaxWidth(), onClick = { onOpen(item.id, false) }) {
        Row(Modifier.padding(horizontal = 14.dp, vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
            DrawableIcon(item.icon, size = 42.dp, fallbackUrl = item.iconUrl)
            Spacer(Modifier.width(14.dp))
            Column(Modifier.weight(1f)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        item.name,
                        style = MaterialTheme.typography.titleMedium,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f, fill = false),
                    )
                    if (item.isSora) {
                        Spacer(Modifier.width(6.dp))
                        Tag("Sora")
                    }
                }
                Text(
                    languageLabel(item.lang),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            if (item.supportsLatest && !dragging) {
                TextButton(onClick = { onOpen(item.id, true) }) { Text("Новое") }
            }
            IconButton(onClick = { onTogglePin(item.id) }) {
                Icon(
                    if (item.pinned) Icons.Rounded.PushPin else Icons.Outlined.PushPin,
                    if (item.pinned) "Открепить" else "Закрепить",
                    tint = if (item.pinned) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}
