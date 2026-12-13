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
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowRight
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Layers
import androidx.compose.material.icons.rounded.Extension
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.hikari.data.safeTitle
import app.hikari.data.safeUrl
import app.hikari.ui.components.CoverImage
import app.hikari.ui.components.DrawableIcon
import app.hikari.ui.components.EmptyState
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
) {
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        containerColor = MaterialTheme.colorScheme.surfaceContainer,
    ) {
        SourcePickerContent(title, auto, manual, options, selected, showAll, onSelect, onShowAll, onPick, onRetry, onManualSearch, onOpenSources)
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
) {
    var manualOpen by rememberSaveable { mutableStateOf(manual.started) }
    var query by rememberSaveable { mutableStateOf(manual.manualQuery ?: title) }
    Column(Modifier.navigationBarsPadding().padding(bottom = 8.dp)) {
        Text("Где смотреть", style = MaterialTheme.typography.titleLarge, modifier = Modifier.padding(horizontal = 20.dp))
        Text(
            title,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(start = 20.dp, end = 20.dp, top = 2.dp),
        )
        if (auto.started && !auto.hasSources) {
            EmptyState(
                icon = Icons.Rounded.Extension,
                title = "Нет источников",
                message = "Серии берутся из ваших источников — модулей Sora и расширений Aniyomi. Добавьте хотя бы один, и тайтл найдётся сам.",
                actionLabel = "Открыть источники",
                onAction = onOpenSources,
            )
            return@Column
        }
        val total = auto.sources.size
        Text(
            searchStatus(SourceSearch(auto.started, !auto.started || auto.running, auto.hasSources, auto.done, total, auto.matched)),
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(start = 20.dp, end = 20.dp, top = 10.dp, bottom = 6.dp),
        )
        if (!auto.started || auto.running) {
            LinearProgressIndicator(
                progress = { if (total == 0) 0f else auto.done.toFloat() / total },
                modifier = Modifier.fillMaxWidth().padding(horizontal = 20.dp).height(3.dp).clip(CircleShape),
                color = Hikari.colors.accent,
                trackColor = MaterialTheme.colorScheme.surfaceContainerHigh,
                drawStopIndicator = {},
            )
        }
        val bySource = options.groupBy { it.sourceId }
        // A manual pick or another season of a source that the automatic search did not list.
        val extra = options.filter { o -> auto.sources.none { it.sourceId == o.sourceId } }
        LazyColumn(Modifier.heightIn(max = 620.dp).padding(top = 6.dp)) {
            if (options.size >= 2) {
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
            items(extra, key = { "x_${it.entryId}" }) { option ->
                PickerRow(
                    title = option.name,
                    status = option.status(),
                    selected = !showAll && option.entryId == selected,
                    onClick = { onSelect(option) },
                    isSora = option.isSora,
                    icon = { DrawableIcon(option.icon, size = 36.dp, fallbackUrl = option.iconUrl) },
                )
            }
            items(auto.ordered, key = { "s_${it.sourceId}" }) { src ->
                val found = bySource[src.sourceId].orEmpty()
                val option = found.firstOrNull { it.entryId == selected } ?: found.firstOrNull()
                PickerRow(
                    title = src.name,
                    status = when {
                        option != null -> option.status()
                        src.loading -> "Ищем…"
                        src.matches.isNotEmpty() -> "Найдено, загружаем…"
                        src.error != null -> src.error
                        else -> "Не найдено"
                    },
                    selected = option != null && !showAll && option.entryId == selected,
                    onClick = option?.let { { onSelect(it) } },
                    isSora = src.isSora,
                    lang = src.lang,
                    error = option == null && !src.loading && src.error != null,
                    dim = option == null && !src.loading,
                    icon = { DrawableIcon(src.icon, size = 36.dp, fallbackUrl = src.iconUrl) },
                )
            }
            item(key = "actions") {
                Row(
                    Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp),
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    if (!manualOpen) {
                        TextButton(onClick = { manualOpen = true }) {
                            Icon(Icons.Rounded.Search, null, modifier = Modifier.size(18.dp))
                            Spacer(Modifier.width(6.dp))
                            Text("Искать вручную")
                        }
                    }
                    if (auto.started && !auto.running) {
                        TextButton(onClick = onRetry) {
                            Icon(Icons.Rounded.Refresh, null, modifier = Modifier.size(18.dp))
                            Spacer(Modifier.width(6.dp))
                            Text("Повторить поиск")
                        }
                    }
                }
            }
            if (manualOpen) {
                item(key = "manual") {
                    Column(Modifier.padding(top = 4.dp)) {
                        Text("Поиск вручную", style = MaterialTheme.typography.titleMedium, modifier = Modifier.padding(horizontal = 20.dp))
                        Text(
                            "Если тайтл в источнике называется иначе — найдите его сами",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(horizontal = 20.dp),
                        )
                        SearchField(
                            value = query,
                            onValueChange = { query = it },
                            onSearch = { onManualSearch(query) },
                            placeholder = "Название в источниках…",
                            modifier = Modifier.padding(horizontal = 20.dp, vertical = 8.dp),
                            autoFocus = !manual.started,
                        )
                        if (manual.started) {
                            Text(
                                when {
                                    manual.running -> "Ищем «${manual.manualQuery}»… ${manual.done} из ${manual.sources.size}"
                                    manual.matched == 0 -> "По запросу «${manual.manualQuery}» ничего не нашлось"
                                    else -> "Результаты в ${plural(manual.matched, "источнике", "источниках", "источниках")}"
                                },
                                style = MaterialTheme.typography.labelMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.padding(horizontal = 20.dp),
                            )
                        }
                    }
                }
                manual.ordered.filter { it.matches.isNotEmpty() }.forEach { src ->
                    item(key = "mh_${src.sourceId}") { SourceHeader(src) }
                    items(src.matches, key = { "mm_${src.sourceId}_${it.safeUrl()}" }) { anime ->
                        Candidate(anime, src, selected = false) {
                            onPick(src, anime)
                        }
                    }
                }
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
) {
    Row(
        Modifier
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
