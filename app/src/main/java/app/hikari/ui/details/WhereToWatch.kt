package app.hikari.ui.details

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.animateContentSize
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.OpenInNew
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Extension
import androidx.compose.material.icons.rounded.Layers
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.SearchOff
import androidx.compose.material.icons.rounded.TravelExplore
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.hikari.data.db.EpisodeEntity
import app.hikari.ui.components.CardSurface
import app.hikari.ui.components.DrawableIcon
import app.hikari.ui.components.ProgressLine
import app.hikari.ui.components.SoftButton
import app.hikari.ui.components.Tag
import app.hikari.ui.theme.Hikari
import app.hikari.ui.theme.corner
import app.hikari.util.episodeNumberText
import app.hikari.util.episodesCount
import app.hikari.util.formatTime
import app.hikari.util.plural

/** What the big button of a page does. */
internal data class MainAction(val text: String, val kind: Kind, val icon: ImageVector = Icons.Rounded.PlayArrow) {
    enum class Kind { PLAY, PLAY_MERGED, PICKER, SOURCES, NONE }
}

/** A filter never selects a replacement source or lets the merged list play a hidden source. */
internal fun needsWatchSource(
    filtered: Boolean, showAll: Boolean, linked: Long?, options: List<SourceOption>,
): Boolean = filtered && (showAll || options.none { it.entryId == linked })

internal fun mainAction(state: DetailsState, chooseSource: Boolean = false): MainAction {
    if (chooseSource) return MainAction("Выбрать источник", MainAction.Kind.PICKER, Icons.Rounded.TravelExplore)
    val search = state.search
    if (state.isCatalog && state.showAll) {
        val target = state.mergedTarget
        return when {
            target != null -> MainAction(
                (if (state.mergedTargetIsResume) "Продолжить · " else "Смотреть · ") + episodeLabel(target.episode),
                MainAction.Kind.PLAY_MERGED,
            )
            state.options.any { it.loading } -> MainAction("Загружаем серии…", MainAction.Kind.NONE)
            else -> MainAction("Выбрать источник", MainAction.Kind.PICKER, Icons.Rounded.TravelExplore)
        }
    }
    if (state.isCatalog && state.linked == null) {
        return when {
            search.started && !search.hasSources -> MainAction("Добавить источник", MainAction.Kind.SOURCES, Icons.Rounded.Extension)
            search.running -> MainAction("Ищем серии…", MainAction.Kind.PICKER, Icons.Rounded.TravelExplore)
            else -> MainAction("Где смотреть", MainAction.Kind.PICKER, Icons.Rounded.TravelExplore)
        }
    }
    val target = state.target
    return when {
        target == null -> MainAction(if (state.refreshing) "Загрузка…" else "Нет серий", MainAction.Kind.NONE)
        state.targetIsResume -> MainAction("Продолжить · ${episodeLabel(target)}", MainAction.Kind.PLAY)
        else -> MainAction("Смотреть · ${episodeLabel(target)}", MainAction.Kind.PLAY)
    }
}

internal fun episodeLabel(ep: EpisodeEntity): String =
    episodeNumberText(ep.episodeNumber)?.let { "Серия $it" } ?: ep.name

/** «N серий», «по сезонам», «загружаем…» or the error of a found source. */
internal fun SourceOption.status(): String = when {
    loading && episodes.isEmpty() -> "загружаем…"
    seasons -> "по сезонам"
    error != null && episodes.isEmpty() -> "ошибка"
    episodes.isEmpty() -> "нет серий"
    else -> episodesCount(episodes.size)
}

internal fun searchStatus(search: SourceSearch): String = when {
    !search.started -> "Ищем в ваших источниках…"
    search.running -> "Ищем в ${plural(search.total, "источнике", "источниках", "источниках")}… ${search.done} из ${search.total}"
    search.found == 0 -> "Не нашли ни в одном из ${plural(search.total, "источника", "источников", "источников")}"
    else -> "Нашли в ${search.found} из ${plural(search.total, "источника", "источников", "источников")}"
}

/**
 * Catalogue pages: the sources where the title was found, found on opening the page.
 * «Все» shows every episode once; a source chip shows the episodes of that source.
 */
@Composable
internal fun WhereToWatch(
    state: DetailsState,
    onSelect: (SourceOption) -> Unit,
    onShowAll: () -> Unit,
    onOpenPicker: () -> Unit,
    onOpenPage: () -> Unit,
    onOpenSources: () -> Unit,
    onRetry: () -> Unit,
    sourceScroll: LazyListState,
    modifier: Modifier = Modifier,
    /** A long press on a source: its page in WebView. */
    onOpenOption: (SourceOption) -> Unit = {},
    /** Filtered or sorted for display only. Do not change playback preferences. */
    options: List<SourceOption> = state.options,
    voiceStatus: (@Composable () -> Unit)? = null,
) {
    val search = state.search
    Column(modifier.padding(top = 18.dp).animateContentSize()) {
        Row(Modifier.padding(start = 16.dp, end = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text("Где смотреть", style = MaterialTheme.typography.titleLarge)
                if (search.hasSources && voiceStatus == null) {
                    Text(
                        searchStatus(search),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
            if (search.hasSources) {
                Row(
                    Modifier.widthIn(max = 170.dp).clip(CircleShape).clickable(onClick = onOpenPicker)
                        .padding(horizontal = 10.dp, vertical = 12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Icon(Icons.Rounded.Search, null, tint = Hikari.colors.accent, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(6.dp))
                    Text(
                        "Поиск и сортировка", style = MaterialTheme.typography.labelLarge, color = Hikari.colors.accent,
                        maxLines = 2, overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }
        voiceStatus?.invoke()
        if (voiceStatus == null && search.running && search.hasSources) {
            LinearProgressIndicator(
                progress = { if (search.total == 0) 0f else search.done.toFloat() / search.total },
                modifier = Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, top = 8.dp).height(3.dp).clip(CircleShape),
                color = Hikari.colors.accent,
                trackColor = MaterialTheme.colorScheme.surfaceContainerHigh,
                drawStopIndicator = {},
            )
        }
        when {
            options.isNotEmpty() -> {
                LazyRow(
                    state = sourceScroll,
                    contentPadding = PaddingValues(horizontal = 16.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    modifier = Modifier.padding(top = 10.dp),
                ) {
                    if (voiceStatus == null && state.canShowAll) {
                        item(key = "all") {
                            SourceChip(
                                title = "Все",
                                subtitle = episodesCount(mergedCount(state)),
                                selected = state.showAll,
                                onClick = onShowAll,
                                icon = { AllIcon(selected = state.showAll) },
                            )
                        }
                    }
                    items(options, key = { it.entryId }) { option ->
                        SourceChip(
                            title = option.name,
                            subtitle = option.status(),
                            selected = !state.showAll && option.entryId == state.linked?.id,
                            modifier = if (voiceStatus != null) Modifier.animateItem(fadeOutSpec = null) else Modifier,
                            onClick = { onSelect(option) },
                            onLongClick = { onOpenOption(option) },
                            error = option.error != null && option.episodes.isEmpty() && !option.seasons,
                            icon = { DrawableIcon(option.icon, size = 28.dp, fallbackUrl = option.iconUrl) },
                        )
                    }
                }
                // The page of a source in WebView: a long press on it; only a missing source is spelled out.
                if (voiceStatus == null && !state.showAll && state.linked != null && state.sourceMissing) {
                    Text(
                        "Источник удалён — выберите другой",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error,
                        modifier = Modifier.padding(start = 16.dp, end = 16.dp, top = 6.dp),
                    )
                }
            }
            search.started && !search.hasSources -> NoticeCard(
                icon = Icons.Rounded.Extension,
                title = "Нет источников",
                message = "Серии берутся из модулей Sora и расширений Aniyomi — добавьте хотя бы один, и тайтл найдётся сам.",
                action = "Открыть",
                onAction = onOpenSources,
            )
            voiceStatus == null && !search.running -> NoticeCard(
                icon = Icons.Rounded.SearchOff,
                title = "В ваших источниках нет",
                message = "Ни один источник не нашёл этот тайтл по названиям. Попробуйте поискать вручную.",
                action = "Искать",
                onAction = onOpenPicker,
                secondary = "Повторить",
                onSecondary = onRetry,
            )
        }
    }
}

/** «Все»: as long as the longest source. */
private fun mergedCount(state: DetailsState): Int =
    if (state.showAll) state.merged.size else mergeEpisodes(state.options, state.linked?.id).size

@Composable
private fun AllIcon(selected: Boolean) {
    Box(
        Modifier.size(28.dp).clip(RoundedCornerShape(corner(8))).background(if (selected) Hikari.colors.onCta.copy(alpha = 0.12f) else Hikari.colors.soft),
        contentAlignment = Alignment.Center,
    ) {
        Icon(Icons.Rounded.Layers, null, tint = if (selected) Hikari.colors.onCta else MaterialTheme.colorScheme.onSurface, modifier = Modifier.size(18.dp))
    }
}

/** A source to watch from: icon, name and how many episodes it has. */
@Composable
internal fun SourceChip(
    title: String,
    subtitle: String,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    error: Boolean = false,
    onLongClick: (() -> Unit)? = null,
    icon: @Composable () -> Unit,
) {
    val colors = Hikari.colors
    val background by animateColorAsState(if (selected) colors.cta else MaterialTheme.colorScheme.surfaceContainerHigh, label = "chip")
    val content = if (selected) colors.onCta else MaterialTheme.colorScheme.onSurface
    Row(
        modifier
            .height(52.dp)
            .widthIn(max = 220.dp)
            .clip(RoundedCornerShape(corner(16)))
            .background(background)
            .combinedClickable(onClick = onClick, onLongClick = onLongClick)
            .padding(start = 10.dp, end = 14.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        icon()
        Spacer(Modifier.width(10.dp))
        Column {
            Text(
                title,
                style = MaterialTheme.typography.labelLarge,
                fontWeight = if (selected) FontWeight.Bold else FontWeight.SemiBold,
                color = content,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                subtitle,
                style = MaterialTheme.typography.labelSmall,
                color = when {
                    error && !selected -> MaterialTheme.colorScheme.error
                    selected -> content.copy(alpha = 0.7f)
                    else -> MaterialTheme.colorScheme.onSurfaceVariant
                },
                maxLines = 1,
            )
        }
    }
}

@Composable
private fun NoticeCard(
    icon: ImageVector,
    title: String,
    message: String,
    action: String,
    onAction: () -> Unit,
    secondary: String? = null,
    onSecondary: (() -> Unit)? = null,
) {
    CardSurface(Modifier.padding(start = 16.dp, end = 16.dp, top = 10.dp).fillMaxWidth()) {
        Row(Modifier.padding(horizontal = 14.dp, vertical = 12.dp), verticalAlignment = Alignment.CenterVertically) {
            Box(
                Modifier.size(42.dp).clip(RoundedCornerShape(corner(12))).background(MaterialTheme.colorScheme.surfaceContainerHighest),
                contentAlignment = Alignment.Center,
            ) {
                Icon(icon, null, tint = MaterialTheme.colorScheme.onSurface)
            }
            Spacer(Modifier.width(14.dp))
            Column(Modifier.weight(1f)) {
                Text(title, style = MaterialTheme.typography.titleMedium)
                Text(message, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                if (secondary != null && onSecondary != null) {
                    Text(
                        secondary,
                        style = MaterialTheme.typography.labelLarge,
                        color = Hikari.colors.accent,
                        modifier = Modifier.padding(top = 4.dp).clip(CircleShape).clickable(onClick = onSecondary).padding(vertical = 4.dp),
                    )
                }
            }
            Spacer(Modifier.width(8.dp))
            SoftButton(action, onAction, height = 36.dp)
        }
    }
}

/** Tiny overlapping icons of the sources that have an episode. */
@Composable
internal fun SourceIcons(sources: List<SourceOption>, modifier: Modifier = Modifier) {
    val ring = MaterialTheme.colorScheme.background
    Row(modifier, horizontalArrangement = Arrangement.spacedBy((-5).dp)) {
        sources.take(4).forEach { s ->
            DrawableIcon(
                s.icon,
                size = 16.dp,
                fallbackUrl = s.iconUrl,
                modifier = Modifier.border(1.5.dp, ring, RoundedCornerShape(corner(5))),
            )
        }
        if (sources.size > 4) {
            Text(
                "+${sources.size - 4}",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(start = 8.dp),
            )
        }
    }
}

/** An episode found in several sources: where to watch it. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun EpisodeSourceSheet(
    episode: MergedEpisode,
    preferred: EpisodeVariant?,
    onPick: (EpisodeVariant) -> Unit,
    onDismiss: () -> Unit,
) {
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        containerColor = MaterialTheme.colorScheme.surfaceContainer,
    ) {
        EpisodeSourceContent(episode, preferred, onPick)
    }
}

@Composable
internal fun EpisodeSourceContent(episode: MergedEpisode, preferred: EpisodeVariant?, onPick: (EpisodeVariant) -> Unit) {
    Column(Modifier.navigationBarsPadding().padding(bottom = 12.dp)) {
        Text(episodeLabel(episode.episode), style = MaterialTheme.typography.titleLarge, modifier = Modifier.padding(horizontal = 20.dp))
        Text(
            "Есть в ${plural(episode.variants.size, "источнике", "источниках", "источниках")} — выберите, откуда смотреть",
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(start = 20.dp, end = 20.dp, top = 2.dp, bottom = 8.dp),
        )
        LazyColumn(Modifier.heightIn(max = 520.dp)) {
            items(episode.variants, key = { it.option.entryId }) { v ->
                VariantRow(v, isPreferred = v.option.entryId == preferred?.option?.entryId, onClick = { onPick(v) })
            }
        }
    }
}

@Composable
private fun VariantRow(variant: EpisodeVariant, isPreferred: Boolean, onClick: () -> Unit) {
    val ep = variant.episode
    Row(
        Modifier
            .fillMaxWidth()
            .padding(horizontal = 12.dp, vertical = 3.dp)
            .clip(RoundedCornerShape(corner(16)))
            .then(if (isPreferred) Modifier.background(Hikari.colors.soft) else Modifier)
            .clickable(onClick = onClick)
            .padding(horizontal = 10.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        DrawableIcon(variant.option.icon, size = 36.dp, fallbackUrl = variant.option.iconUrl)
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    variant.option.name,
                    style = MaterialTheme.typography.titleSmall,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f, fill = false),
                )
                if (variant.option.isSora) {
                    Spacer(Modifier.width(6.dp))
                    Tag("Sora")
                }
                if (isPreferred) {
                    Spacer(Modifier.width(6.dp))
                    Tag(if (ep.lastWatchedAt > 0) "Смотрели здесь" else "Выбран")
                }
            }
            val meta = listOfNotNull(
                ep.name.takeIf { it.isNotBlank() },
                ep.scanlator?.takeIf { it.isNotBlank() },
                if (!ep.seen && ep.lastPositionMs > 0) "остановились на ${formatTime(ep.lastPositionMs)}" else null,
            ).joinToString(" · ")
            if (meta.isNotEmpty()) {
                Text(meta, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            if (!ep.seen && ep.progress > 0.01f) {
                Spacer(Modifier.height(5.dp))
                ProgressLine(ep.progress, Modifier.fillMaxWidth(0.6f), height = 3.dp, track = MaterialTheme.colorScheme.surfaceContainerHighest)
            }
        }
        if (ep.seen) {
            Icon(Icons.Rounded.CheckCircle, "Просмотрено", tint = Hikari.colors.accent.copy(alpha = 0.8f), modifier = Modifier.size(20.dp))
        } else {
            Icon(Icons.Rounded.PlayArrow, null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

