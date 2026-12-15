package app.hikari.ui.details

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowRight
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Layers
import androidx.compose.material.icons.rounded.Extension
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.ExpandLess
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material.icons.rounded.FilterList
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.hikari.data.safeTitle
import app.hikari.data.safeUrl
import app.hikari.ui.components.CoverImage
import app.hikari.ui.components.DrawableIcon
import app.hikari.ui.components.EmptyState
import app.hikari.ui.components.SoftButton
import app.hikari.ui.components.Tag
import app.hikari.ui.search.SearchField
import app.hikari.ui.theme.Hikari
import app.hikari.ui.theme.corner
import app.hikari.util.languageLabel
import app.hikari.util.episodesCount
import app.hikari.util.plural
import eu.kanade.tachiyomi.animesource.model.SAnime

/**
 * «Где смотреть»: every source with the result of the automatic search — a source has the title
 * or it does not. Found sources are picked as a whole; a manual search is the fallback.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun SourcePickerSheet(
    title: String,
    auto: FinderState,
    manual: FinderState,
    options: List<SourceOption>,
    selected: Long?,
    showAll: Boolean,
    onSelect: (SourceOption) -> Unit,
    onShowAll: () -> Unit,
    onPick: (FoundSource, SAnime) -> Unit,
    onRetry: () -> Unit,
    onManualSearch: (String) -> Unit,
    onOpenSources: () -> Unit,
    onDismiss: () -> Unit,
    search: WatchSearchUi,
    order: WatchOrderUi,
) {
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        containerColor = MaterialTheme.colorScheme.surfaceContainer,
    ) {
        SourcePickerContent(
            title, auto, manual, options, selected, showAll, onSelect, onShowAll, onPick, onRetry,
            onManualSearch, onOpenSources, search, order,
        )
    }
}

@Composable
internal fun SourcePickerContent(
    title: String,
    auto: FinderState,
    manual: FinderState,
    options: List<SourceOption>,
    selected: Long?,
    showAll: Boolean,
    onSelect: (SourceOption) -> Unit,
    onShowAll: () -> Unit,
    onPick: (FoundSource, SAnime) -> Unit,
    onRetry: () -> Unit,
    onManualSearch: (String) -> Unit,
    onOpenSources: () -> Unit,
    search: WatchSearchUi = WatchSearchUi(manual.manualQuery ?: title),
    order: WatchOrderUi = WatchOrderUi(),
) {
    val focus = LocalFocusManager.current
    val listState = rememberLazyListState()
    val query = search.query
    val showResults = search.shows(manual)
    val filter = order.filterStatus(auto, options)
    LaunchedEffect(showResults, manual.manualQuery, order.voice) { listState.scrollToItem(0) }
    val submit = {
        val text = query.trim()
        if (text.isNotEmpty()) {
            focus.clearFocus()
            search.onChange(text, true)
            onManualSearch(text)
        }
    }
    Column(Modifier.navigationBarsPadding().padding(bottom = 8.dp)) {
        Row(Modifier.padding(horizontal = 20.dp), verticalAlignment = Alignment.CenterVertically) {
            Text("Где смотреть", style = MaterialTheme.typography.titleLarge)
            Spacer(Modifier.width(10.dp))
            Text(
                title, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f),
            )
        }
        if (auto.started && !auto.hasSources) {
            EmptyState(
                icon = Icons.Rounded.Extension,
                title = "Нет источников",
                message = "Добавьте пакет Hikari, модуль Sora или расширение Aniyomi, чтобы найти серии.",
                actionLabel = "Открыть источники",
                onAction = onOpenSources,
            )
            return@Column
        }
        // Keep the search reachable even when many sources are still loading.
        Row(
            Modifier.fillMaxWidth().padding(start = 20.dp, end = 20.dp, top = 10.dp, bottom = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            SearchField(
                value = query,
                onValueChange = { search.onChange(it, false) },
                onSearch = submit,
                placeholder = "Название в источниках…",
                modifier = Modifier.weight(1f),
            )
            Spacer(Modifier.width(8.dp))
            SoftButton("Найти", onClick = submit, enabled = query.isNotBlank(), height = 48.dp)
        }
        val rows = remember(options, auto.sources, selected, order.active, filter != null) {
            pickerSources(options, auto, selected, order.active, confirmedOnly = filter != null)
        }
        val total = auto.sources.size
        LazyColumn(Modifier.heightIn(max = 620.dp), state = listState) {
            if (showResults) {
                item(key = "manual") {
                    Row(
                        Modifier.fillMaxWidth().padding(start = 20.dp, end = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            when {
                                manual.running -> "Ищем по названию: ${manual.done} из ${manual.sources.size}"
                                manual.matched == 0 && manual.sources.any { it.error != null } ->
                                    "Поиск по названию: не все источники ответили"
                                manual.matched == 0 -> "По названию ничего не найдено"
                                else -> "По названию: ${plural(manual.matched, "источник", "источника", "источников")}"
                            },
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.weight(1f),
                        )
                        TextButton(onClick = { search.onChange(query, false) }) { Text("К источникам") }
                    }
                }
                if (filter != null && manual.matched > 0) {
                    item(key = "manual_unchecked") {
                        Column(Modifier.padding(horizontal = 20.dp)) {
                            Text(
                                "Для результатов ручного поиска озвучка не проверена.",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                            TextButton(onClick = { order.onChange(null, order.quality) }) { Text("Показать без фильтра") }
                        }
                    }
                } else if (filter == null) {
                    manual.ordered.filter { it.matches.isNotEmpty() }.forEach { src ->
                        item(key = "mh_${src.sourceId}") { SourceHeader(src) }
                        items(src.matches, key = { "mm_${src.sourceId}_${it.safeUrl()}" }) { anime ->
                            Candidate(anime, src, selected = false) { onPick(src, anime) }
                        }
                    }
                }
            }
            item(key = "sort") { WatchOrderControls(order) }
            item(key = "status") {
                if (filter != null) {
                    VoiceFilterNotice(filter, onRetry = order.onRetry)
                    return@item
                }
                Row(
                    Modifier.fillMaxWidth().padding(start = 20.dp, end = 10.dp, top = 4.dp, bottom = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        (if (showResults) "Автопоиск: " else "") +
                            searchStatus(SourceSearch(auto.started, !auto.started || auto.running, auto.hasSources, auto.done, total, auto.matched)),
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.weight(1f),
                    )
                    if (auto.started && !auto.running) {
                        TextButton(onClick = onRetry) {
                            Icon(Icons.Rounded.Refresh, null, modifier = Modifier.size(18.dp))
                            Spacer(Modifier.width(6.dp))
                            Text("Повторить поиск")
                        }
                    }
                }
                if (!auto.started || auto.running) {
                    LinearProgressIndicator(
                        progress = { if (total == 0) 0f else auto.done.toFloat() / total },
                        modifier = Modifier.fillMaxWidth().padding(horizontal = 20.dp).height(3.dp).clip(CircleShape),
                        color = Hikari.colors.accent,
                        trackColor = MaterialTheme.colorScheme.surfaceContainerHigh,
                        drawStopIndicator = {},
                    )
                }
            }
            if (filter == null && options.size >= 2) {
                item(key = "all") {
                    PickerRow(
                        title = "Все источники вместе",
                        status = "${episodesCount(mergeEpisodes(options, selected).size)} · источник выбирается для серии",
                        selected = showAll,
                        onClick = onShowAll,
                        icon = {
                            Box(
                                Modifier.size(36.dp).clip(RoundedCornerShape(corner(10))).background(Hikari.colors.soft),
                                contentAlignment = Alignment.Center,
                            ) { Icon(Icons.Rounded.Layers, null, modifier = Modifier.size(20.dp)) }
                        },
                    )
                }
            }
            items(rows, key = { it.key }) { (src, option) ->
                PickerRow(
                    title = src?.name ?: requireNotNull(option).name,
                    status = when {
                        option != null -> option.status()
                        src?.loading == true -> "Ищем…"
                        !src?.matches.isNullOrEmpty() -> "Найдено, загружаем…"
                        src?.error != null -> src.error
                        else -> "Не найдено"
                    },
                    details = option?.let(order::describe),
                    modifier = if (filter != null) Modifier.animateItem(fadeOutSpec = null) else Modifier,
                    selected = option != null && !showAll && option.entryId == selected,
                    onClick = option?.let { { onSelect(it) } },
                    isSora = src?.isSora ?: (option?.isSora == true),
                    lang = src?.lang ?: option?.lang,
                    error = option == null && src?.loading == false && src.error != null,
                    dim = option == null && src?.loading == false,
                    icon = {
                        DrawableIcon(src?.icon ?: option?.icon, size = 36.dp, fallbackUrl = src?.iconUrl ?: option?.iconUrl)
                    },
                )
            }
        }
    }
}

/** Entries chosen manually or from a different season may have no automatic search row. */
internal data class PickerSource(val source: FoundSource?, val option: SourceOption?) {
    val key: String = source?.let { "s_${it.sourceId}" } ?: "x_${requireNotNull(option).entryId}"
}

internal fun pickerSources(
    options: List<SourceOption>,
    auto: FinderState,
    selected: Long?,
    sorted: Boolean,
    confirmedOnly: Boolean = false,
): List<PickerSource> {
    val bySource = options.groupBy { it.sourceId }
    val automaticIds = auto.sources.mapTo(mutableSetOf()) { it.sourceId }
    val extra = options.filterNot { it.sourceId in automaticIds }.map { PickerSource(null, it) }
    val rows = extra + auto.ordered.mapNotNull { src ->
        val found = bySource[src.sourceId].orEmpty()
        // The finder contains every installed source. Never resurrect an unconfirmed row.
        if (confirmedOnly && found.isEmpty()) return@mapNotNull null
        PickerSource(src, found.firstOrNull { it.entryId == selected } ?: found.firstOrNull())
    }
    if (!sorted) return rows
    val rank = options.withIndex().associate { it.value.entryId to it.index }
    return rows.sortedBy { it.option?.let { option -> rank[option.entryId] } ?: Int.MAX_VALUE }
}

/** Hide stale results as soon as the draft changes. Keep the draft and visibility when reopening. */
internal data class WatchSearchUi(
    val query: String,
    val manualVisible: Boolean = true,
    val onChange: (String, Boolean) -> Unit = { _, _ -> },
) {
    fun shows(manual: FinderState): Boolean =
        manualVisible && manual.started && query.isNotBlank() && query.trim() == manual.manualQuery
}

/** Do not flash the previous search's final count or empty state while the new check starts. */
internal fun WatchMetaProgress.awaitingVoice(selected: String?): Boolean =
    !selected.isNullOrBlank() && selected != voice && (voice == null || !sameVoice(voice, selected))

/** UI state only: the chosen priority never changes the preferred source or player settings. */
internal data class WatchOrderUi(
    val voice: String? = null,
    val quality: Int? = null,
    val voices: List<String> = emptyList(),
    val metadata: Map<Long, WatchMeta> = emptyMap(),
    val loading: Boolean = false,
    val catalogLoading: Boolean = false,
    val progress: WatchMetaProgress = WatchMetaProgress(),
    val onRetry: () -> Unit = {},
    val expanded: Boolean = false,
    val onExpand: (Boolean) -> Unit = {},
    val onChange: (String?, Int?) -> Unit = { _, _ -> },
) {
    val active: Boolean get() = voice != null || quality != null

    // A late catalogue response can replace a source's label with another spelling of the same dub.
    val displayVoice: String? get() = voice?.let { selected ->
        if (selected in voices) selected else voices.firstOrNull { sameVoice(it, selected) } ?: selected
    }

    fun pickVoice(value: String?) {
        if (value == voice || (value != null && voice != null && sameVoice(value, voice))) return
        onChange(value, quality)
    }

    fun filterStatus(auto: FinderState, confirmed: List<SourceOption>): VoiceFilterStatus? {
        val label = displayVoice?.takeUnless { it.isBlank() } ?: return null
        return VoiceFilterStatus(
            voice = label,
            count = confirmed.distinctBy { it.sourceId }.size,
            progress = progress,
            checking = loading || !auto.started || auto.running || progress.completed < progress.total,
            sourceErrors = auto.sources.any { it.error != null },
            titleSearch = when {
                !auto.started -> "Подбираем источники…"
                auto.running -> "Поиск тайтла: ${auto.done} из ${auto.sources.size}"
                else -> null
            },
        )
    }

    fun describe(option: SourceOption): String? {
        val sample = metadata[option.entryId] ?: return null
        val voices = if (voice == null) sample.voices else {
            if (!sample.hasVoice(voice)) return null
            sample.voices.filter { sameVoice(it, voice) }.ifEmpty { listOf(voice) }
        }
        val heights = sample.heightsFor(voice).distinct().sortedDescending()
        return listOfNotNull(
            heights.takeIf { it.isNotEmpty() }?.joinToString(", ", limit = 3) { "${it}p" },
            voices.takeIf { it.isNotEmpty() }?.joinToString(", ", limit = 3),
        ).joinToString(" · ").ifBlank { null }
    }
}

/** The filter is about availability in sampled episodes, never a request to change the player's track. */
internal data class VoiceFilterStatus(
    val voice: String,
    val count: Int,
    val progress: WatchMetaProgress,
    val checking: Boolean,
    val sourceErrors: Boolean,
    val titleSearch: String?,
) {
    val partial: Boolean get() = progress.incomplete > 0 || sourceErrors
    val counter: String? get() = with(progress) {
        when {
            total == 0 -> null
            checking && count > completed - incomplete -> "Завершено проверок: $completed из $total"
            incomplete > 0 -> "Полностью проверено: ${completed - incomplete} из $total"
            else -> "Проверено: $completed из $total"
        }
    }
    val title: String get() = when {
        checking && count == 0 -> "Ищем озвучку «$voice»…"
        checking -> "Нашли «$voice»: $count. Ищем дальше…"
        count > 0 -> "Озвучка «$voice» · найдено: $count"
        partial && progress.completed <= progress.incomplete -> "Не удалось проверить озвучки"
        partial -> "Озвучка «$voice» пока не подтверждена"
        progress.total == 0 -> "Нет серий для проверки"
        else -> "Озвучка «$voice» не найдена в проверенных сериях"
    }
}

@Composable
internal fun VoiceFilterNotice(
    status: VoiceFilterStatus,
    onRetry: () -> Unit,
    onClear: (() -> Unit)? = null,
) {
    val progress = status.progress
    Column(
        Modifier.fillMaxWidth().padding(horizontal = if (onClear == null) 20.dp else 16.dp, vertical = 6.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text(status.title, style = MaterialTheme.typography.titleSmall, modifier = Modifier.weight(1f))
            if (onClear != null) TextButton(onClick = onClear) { Text("Снять фильтр") }
        }
        if (status.checking) {
            val bar = Modifier.fillMaxWidth().height(3.dp).clip(CircleShape)
            if (progress.completed in 1 until progress.total) {
                LinearProgressIndicator(
                    progress = { progress.completed.toFloat() / progress.total },
                    modifier = bar, color = Hikari.colors.accent, drawStopIndicator = {},
                )
            } else {
                LinearProgressIndicator(modifier = bar, color = Hikari.colors.accent)
            }
        }
        status.titleSearch?.let {
            Text(it, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        status.counter?.let {
            Text(it, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        if (status.count > 0) {
            Text(
                "Озвучка есть хотя бы в одной серии. Дорожку выбираете в плеере.",
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        if (status.partial && !status.checking) {
            Text("Не все варианты удалось проверить", style = MaterialTheme.typography.bodySmall)
            TextButton(onClick = onRetry) {
                Icon(Icons.Rounded.Refresh, null, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(6.dp))
                Text("Повторить проверку")
            }
        }
    }
}

private fun qualityName(value: Int): String = when (value) {
    -1 -> "Сначала высокое"
    -2 -> "Сначала низкое"
    else -> "${value}p"
}

@Composable
private fun WatchOrderControls(order: WatchOrderUi) {
    Column(Modifier.padding(horizontal = 20.dp)) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Row(
                Modifier.weight(1f).clip(RoundedCornerShape(corner(12)))
                    .clickable { order.onExpand(!order.expanded) }.heightIn(min = 48.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(Icons.Rounded.FilterList, null, modifier = Modifier.size(20.dp))
                Spacer(Modifier.width(8.dp))
                Column(Modifier.weight(1f)) {
                    Text("Сортировка", style = MaterialTheme.typography.titleSmall)
                    if (order.active && !order.expanded) {
                        Text(
                            listOfNotNull(order.displayVoice, order.quality?.let(::qualityName)).joinToString(" · "),
                            style = MaterialTheme.typography.labelMedium, color = Hikari.colors.accent,
                            maxLines = 1, overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
                Icon(
                    if (order.expanded) Icons.Rounded.ExpandLess else Icons.Rounded.ExpandMore,
                    if (order.expanded) "Свернуть" else "Развернуть",
                )
            }
            if (order.active) {
                TextButton(onClick = { order.onChange(null, null) }) { Text("Сбросить") }
            }
        }
        if (order.expanded) {
            val heights = remember(order.metadata, order.voice) {
                order.metadata.values.flatMap { it.heightsFor(order.voice) }.distinct().sortedDescending()
            }
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                PriorityMenu(
                    title = "Озвучка", choice = order.displayVoice, choices = order.voices,
                    label = { it }, onPick = order::pickVoice,
                    modifier = Modifier.weight(1f), loading = order.loading || order.catalogLoading,
                    defaultLabel = "Все озвучки",
                )
                PriorityMenu(
                    title = "Качество", choice = order.quality, choices = listOf(-1, -2) + heights,
                    label = ::qualityName, onPick = { order.onChange(order.voice, it) },
                    modifier = Modifier.weight(1f),
                )
            }
            Text(
                when {
                    order.voice != null ->
                        "Проверка начинается с ближайшей к вашему прогрессу серии."
                    order.loading -> "Проверяем озвучки и качество в источниках…"
                    order.catalogLoading -> "Загружаем список озвучек с Shikimori.rip…"
                    order.voices.isEmpty() && heights.isEmpty() -> "Источники не указали озвучку и качество."
                    order.quality != null && heights.isEmpty() -> "В проверенных сериях качество не указано."
                    order.quality != null && order.quality > 0 && order.quality !in heights ->
                        "В проверенных сериях нет ${order.quality}p. Выше источники с ближайшим качеством."
                    else -> "Озвучки с Shikimori.rip и из источников. Выберите студию, чтобы оставить только подтверждённые варианты."
                },
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(top = 6.dp),
            )
        }
    }
}

@Composable
private fun <T : Any> PriorityMenu(
    title: String,
    choice: T?,
    choices: List<T>,
    label: (T) -> String,
    onPick: (T?) -> Unit,
    modifier: Modifier = Modifier,
    loading: Boolean = false,
    defaultLabel: String = "Без приоритета",
) {
    var open by remember { mutableStateOf(false) }
    val enabled = choices.isNotEmpty() || choice != null
    Box(modifier) {
        Row(
            Modifier.fillMaxWidth().clip(RoundedCornerShape(corner(14)))
                .background(if (choice == null) MaterialTheme.colorScheme.surfaceContainerHigh else Hikari.colors.soft)
                .clickable(enabled = enabled) { open = true }.padding(horizontal = 12.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(Modifier.weight(1f)) {
                Text(title, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Text(
                    choice?.let(label) ?: when {
                        enabled -> defaultLabel
                        loading -> "Загрузка…"
                        else -> "Нет данных"
                    },
                    style = MaterialTheme.typography.titleSmall,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            if (enabled) Icon(Icons.Rounded.ExpandMore, null, modifier = Modifier.size(18.dp))
        }
        DropdownMenu(expanded = open, onDismissRequest = { open = false }, modifier = Modifier.heightIn(max = 320.dp)) {
            (listOf(null) + choices).forEach { value ->
                DropdownMenuItem(
                    text = { Text(value?.let(label) ?: defaultLabel) },
                    trailingIcon = { if (value == choice) Icon(Icons.Rounded.Check, "Выбрано", tint = Hikari.colors.accent) },
                    onClick = {
                        open = false
                        onPick(value)
                    },
                )
            }
        }
    }
}

@Composable
private fun PickerRow(
    title: String,
    status: String,
    selected: Boolean,
    onClick: (() -> Unit)?,
    icon: @Composable () -> Unit,
    isSora: Boolean = false,
    lang: String? = null,
    error: Boolean = false,
    dim: Boolean = false,
    details: String? = null,
    modifier: Modifier = Modifier,
) {
    Row(
        modifier
            .fillMaxWidth()
            .padding(horizontal = 10.dp, vertical = 2.dp)
            .clip(RoundedCornerShape(corner(16)))
            .then(if (selected) Modifier.background(Hikari.colors.soft) else Modifier)
            .then(if (onClick != null) Modifier.clickable(onClick = onClick) else Modifier)
            .padding(horizontal = 10.dp, vertical = 10.dp)
            .alpha(if (dim) 0.55f else 1f),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        icon()
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(title, style = MaterialTheme.typography.titleSmall, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f, fill = false))
                if (isSora) {
                    Spacer(Modifier.width(6.dp))
                    Tag("Sora")
                }
            }
            Text(
                listOfNotNull(lang?.let(::languageLabel), status).joinToString(" · "),
                style = MaterialTheme.typography.bodySmall,
                color = if (error) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            if (details != null) {
                Text(
                    details, style = MaterialTheme.typography.bodySmall, color = Hikari.colors.accent,
                    maxLines = 2, overflow = TextOverflow.Ellipsis,
                )
            }
        }
        if (selected) {
            Spacer(Modifier.width(8.dp))
            Icon(Icons.Rounded.CheckCircle, "Выбрано", tint = Hikari.colors.accent, modifier = Modifier.size(20.dp))
        } else if (onClick != null) {
            Spacer(Modifier.width(8.dp))
            Icon(Icons.AutoMirrored.Rounded.KeyboardArrowRight, null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

@Composable
private fun SourceHeader(src: FoundSource) {
    Row(
        Modifier.fillMaxWidth().padding(start = 20.dp, end = 20.dp, top = 12.dp, bottom = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        DrawableIcon(src.icon, size = 28.dp, fallbackUrl = src.iconUrl)
        Spacer(Modifier.width(10.dp))
        Column(Modifier.weight(1f)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(src.name, style = MaterialTheme.typography.titleSmall, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f, fill = false))
                if (src.isSora) {
                    Spacer(Modifier.width(6.dp))
                    Tag("Sora")
                }
            }
            val status = when {
                src.loading -> "Ищем…"
                src.matches.isNotEmpty() -> "Найдено: ${src.matches.size}"
                src.error != null -> src.error
                else -> "Не найдено"
            }
            Text(
                "${languageLabel(src.lang)} · $status",
                style = MaterialTheme.typography.bodySmall,
                color = if (src.error != null && !src.loading) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

@Composable
private fun Candidate(anime: SAnime, src: FoundSource, selected: Boolean, onClick: () -> Unit) {
    Row(
        Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(start = 58.dp, end = 20.dp, top = 6.dp, bottom = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        CoverImage(
            anime.thumbnail_url,
            src.sourceId,
            Modifier.width(40.dp).height(58.dp).clip(RoundedCornerShape(corner(9))).background(MaterialTheme.colorScheme.surfaceContainerHigh),
        )
        Spacer(Modifier.width(12.dp))
        Text(
            anime.safeTitle().orEmpty(),
            style = MaterialTheme.typography.bodyMedium,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f),
        )
        if (selected) {
            Spacer(Modifier.width(8.dp))
            Icon(Icons.Rounded.CheckCircle, "Выбрано", tint = Hikari.colors.accent, modifier = Modifier.size(20.dp))
        }
    }
}
