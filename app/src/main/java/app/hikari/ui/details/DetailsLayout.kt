package app.hikari.ui.details

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.runtime.remember
import androidx.compose.material3.ripple
import androidx.compose.foundation.indication
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.border
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.BiasAlignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import app.hikari.data.DetailsHeader
import app.hikari.data.DetailsLook
import app.hikari.data.EpisodeNames
import app.hikari.data.named
import app.hikari.data.EpisodeStyle
import app.hikari.data.db.EpisodeEntity
import app.hikari.ui.components.CoverImage
import app.hikari.ui.components.ProgressLine
import app.hikari.ui.theme.Hikari
import app.hikari.ui.theme.corner
import app.hikari.util.episodeNumberText

/**
 * The top of the anime page in the style the user picked. The page and the mock-up of the theme studio both draw
 * it, so the studio shows exactly what the page gets. [top] keeps the poster and the title clear of the status bar
 * and of the back button; [backdrop] is the wide picture behind (blurred when asked), [poster] the cover.
 */
@Composable
internal fun DetailsHeaderLayout(
    style: DetailsHeader,
    top: Dp,
    title: String,
    subtitle: String?,
    chips: @Composable () -> Unit,
    backdrop: @Composable BoxScope.(blur: Boolean) -> Unit,
    poster: @Composable BoxScope.() -> Unit,
    modifier: Modifier = Modifier,
    titleModifier: Modifier = Modifier,
    posterModifier: Modifier = Modifier,
    /** A line under the subtitle: the studio, when «Студия → Под названием». */
    extra: String? = null,
    posterScale: Float = 1f,
    titleScale: Float = 1f,
    /** How much the backdrop is dimmed: 1 — as designed. */
    dim: Float = 1f,
) {
    val background = MaterialTheme.colorScheme.background
    val posterShape = RoundedCornerShape(corner(20))
    fun a(v: Float) = (v * dim).coerceIn(0f, 1f)

    @Composable
    fun Poster(width: Dp) {
        Box(
            posterModifier
                .width(width * posterScale)
                .aspectRatio(2f / 3f)
                .shadow(18.dp, posterShape)
                .clip(posterShape)
                .border(1.dp, Hikari.colors.glassBorder, posterShape),
            content = poster,
        )
    }

    @Composable
    fun Titles(center: Boolean) {
        val style = MaterialTheme.typography.headlineSmall
        Text(
            title,
            style = style.copy(fontSize = style.fontSize * titleScale, lineHeight = style.lineHeight * titleScale),
            maxLines = 4,
            overflow = TextOverflow.Ellipsis,
            color = MaterialTheme.colorScheme.onBackground,
            textAlign = if (center) TextAlign.Center else TextAlign.Start,
            modifier = titleModifier,
        )
        if (subtitle != null) {
            Text(
                subtitle,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                textAlign = if (center) TextAlign.Center else TextAlign.Start,
                modifier = Modifier.padding(top = 4.dp),
            )
        }
        if (extra != null) {
            Text(
                extra,
                style = MaterialTheme.typography.labelLarge,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                textAlign = if (center) TextAlign.Center else TextAlign.Start,
                modifier = Modifier.padding(top = 4.dp),
            )
        }
        Spacer(Modifier.height(10.dp))
        chips()
    }

    when (style) {
        DetailsHeader.BANNER, DetailsHeader.SHARP -> Box(modifier.fillMaxWidth().height(430.dp)) {
            backdrop(style == DetailsHeader.BANNER)
            Box(
                Modifier.fillMaxSize().background(
                    if (style == DetailsHeader.BANNER) {
                        Brush.verticalGradient(0f to background.copy(alpha = a(0.35f)), 0.5f to background.copy(alpha = a(0.55f)), 1f to background)
                    } else {
                        Brush.verticalGradient(0f to background.copy(alpha = a(0.1f)), 0.45f to background.copy(alpha = a(0.15f)), 0.78f to background.copy(alpha = a(0.85f)), 1f to background)
                    },
                ),
            )
            Row(Modifier.align(Alignment.BottomStart).padding(horizontal = 16.dp, vertical = 8.dp), verticalAlignment = Alignment.Bottom) {
                Poster(132.dp)
                Spacer(Modifier.width(16.dp))
                Column(Modifier.weight(1f).padding(bottom = 4.dp)) { Titles(center = false) }
            }
        }
        DetailsHeader.CENTER -> Box(modifier.fillMaxWidth()) {
            Box(Modifier.matchParentSize()) {
                backdrop(true)
                Box(Modifier.fillMaxSize().background(Brush.verticalGradient(0f to background.copy(alpha = a(0.45f)), 0.6f to background.copy(alpha = a(0.8f)), 1f to background)))
            }
            Column(
                Modifier.fillMaxWidth().padding(top = top + 8.dp, start = 24.dp, end = 24.dp, bottom = 8.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Poster(156.dp)
                Spacer(Modifier.height(16.dp))
                Titles(center = true)
            }
        }
        DetailsHeader.PLAIN -> Row(
            modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, top = top + 4.dp, bottom = 8.dp),
            verticalAlignment = Alignment.Top,
        ) {
            Poster(108.dp)
            Spacer(Modifier.width(14.dp))
            Column(Modifier.weight(1f).padding(top = 2.dp)) { Titles(center = false) }
        }
    }
}

/** [this] with a frame from MyAnimeList ([frames] by episode number) when the source gave none. */
internal fun EpisodeEntity.framed(frames: Map<Int, String>): EpisodeEntity {
    if (previewUrl != null || frames.isEmpty()) return this
    val n = episodeNumber
    if (n < 1f || n != n.toInt().toFloat()) return this
    return frames[n.toInt()]?.let { copy(previewUrl = it) } ?: this
}

/** [this] as the page shows it: a frame from MyAnimeList when the source gave none, and the name of the page. */
internal fun EpisodeEntity.shown(frames: Map<Int, String>, titles: Map<Int, String>, names: EpisodeNames): EpisodeEntity =
    framed(frames).named(titles, names)

/** The cover chips of a centred header sit in the middle; elsewhere at the start. */
internal fun chipsArrangement(style: DetailsHeader): Arrangement.Horizontal =
    if (style == DetailsHeader.CENTER) Arrangement.spacedBy(6.dp, Alignment.CenterHorizontally) else Arrangement.spacedBy(6.dp)

/** Episodes in a row of the «Номерами» grid, as usual. */
internal const val EPISODE_TILES = 5

/** Episodes in a row of the «Карточками» grid. */
internal const val EPISODE_CARDS = 2

/**
 * The episodes of the page in the style the user picked: rows, compact rows, a grid of numbers or cards.
 * [episode] gives the episode of an item, [content] draws a row (the «Списком» style keeps its own row).
 */
internal fun <T> LazyListScope.episodeItems(
    look: DetailsLook,
    list: List<T>,
    key: (T) -> Any,
    episode: (T) -> EpisodeEntity,
    isTarget: (T) -> Boolean,
    onClick: (T) -> Unit,
    onSeen: (T, Boolean) -> Unit,
    row: @Composable (T) -> Unit,
) {
    // The episodes fade in when they come (in place of the placeholder); they do not slide when the list changes.
    when (val style = look.episodes) {
        EpisodeStyle.ROWS -> items(list, key = key) {
            Box(Modifier.animateItem(fadeInSpec = APPEAR, placementSpec = null, fadeOutSpec = null)) { row(it) }
        }
        EpisodeStyle.COMPACT -> items(list, key = key) { item ->
            EpisodeCompactRow(
                episode(item), isTarget(item), { onClick(item) }, { onSeen(item, it) },
                modifier = Modifier.animateItem(fadeInSpec = APPEAR, placementSpec = null, fadeOutSpec = null),
                dimSeen = look.dimSeen,
            )
        }
        EpisodeStyle.GRID, EpisodeStyle.CARDS -> {
            val n = if (style == EpisodeStyle.GRID) look.tileColumns else EPISODE_CARDS
            items(list.chunked(n), key = { chunk -> "row:" + key(chunk.first()) }) { chunk ->
                EpisodeGridRow(
                    look, chunk.map(episode), chunk.map(isTarget), { onClick(chunk[it]) }, { i, seen -> onSeen(chunk[i], seen) },
                    modifier = Modifier.animateItem(fadeInSpec = APPEAR, placementSpec = null, fadeOutSpec = null),
                )
            }
        }
    }
}

private val APPEAR = androidx.compose.animation.core.tween<Float>(280)

/** One row of the «Номерами» or «Карточками» grid; the row is filled up with empty places. */
@Composable
internal fun EpisodeGridRow(
    look: DetailsLook,
    episodes: List<EpisodeEntity>,
    targets: List<Boolean>,
    onClick: (Int) -> Unit,
    onSeen: (Int, Boolean) -> Unit,
    modifier: Modifier = Modifier,
) {
    val style = look.episodes
    val n = if (style == EpisodeStyle.GRID) look.tileColumns else EPISODE_CARDS
    Row(
        modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = if (style == EpisodeStyle.GRID) 4.dp else 6.dp),
        horizontalArrangement = Arrangement.spacedBy(if (style == EpisodeStyle.GRID) 8.dp else 12.dp),
    ) {
        episodes.forEachIndexed { i, ep ->
            val m = Modifier.weight(1f)
            if (style == EpisodeStyle.GRID) {
                EpisodeTile(ep, targets[i], { onClick(i) }, { onSeen(i, it) }, m, dimSeen = look.dimSeen)
            } else {
                EpisodeCard(ep, targets[i], { onClick(i) }, { onSeen(i, it) }, m, thumbs = look.episodeThumbs, dimSeen = look.dimSeen)
            }
        }
        repeat(n - episodes.size) { Spacer(Modifier.weight(1f)) }
    }
}

/**
 * «Компактно»: a clean line — the number in a small badge (a tick once seen, filled for the next one), the title,
 * a word about the progress, and a thin progress line under the title of a started episode.
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun EpisodeCompactRow(ep: EpisodeEntity, isTarget: Boolean, onClick: () -> Unit, onSeen: (Boolean) -> Unit, modifier: Modifier = Modifier, dimSeen: Boolean = true) {
    val colors = Hikari.colors
    val scheme = MaterialTheme.colorScheme
    val dim = if (ep.seen && dimSeen && !isTarget) 0.5f else 1f
    val started = !ep.seen && ep.progress > 0.01f
    Row(
        modifier
            .fillMaxWidth()
            .padding(horizontal = 12.dp, vertical = 2.dp)
            .clip(RoundedCornerShape(corner(14)))
            .background(if (isTarget) colors.soft else androidx.compose.ui.graphics.Color.Transparent)
            .combinedClickable(onClick = onClick, onLongClick = { onSeen(!ep.seen) })
            .padding(horizontal = 8.dp, vertical = 7.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            Modifier
                .size(34.dp)
                .clip(RoundedCornerShape(corner(10)))
                .background(
                    when {
                        isTarget -> colors.cta
                        ep.seen -> colors.accent.copy(alpha = 0.16f)
                        else -> scheme.surfaceContainerHigh
                    },
                ),
            contentAlignment = Alignment.Center,
        ) {
            if (ep.seen && !isTarget) {
                Icon(Icons.Rounded.Check, "Просмотрено", tint = colors.accent, modifier = Modifier.size(18.dp))
            } else {
                Text(
                    episodeNumberText(ep.episodeNumber) ?: "•",
                    style = MaterialTheme.typography.labelLarge,
                    color = if (isTarget) colors.onCta else scheme.onSurface,
                    maxLines = 1,
                )
            }
        }
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f).alpha(dim)) {
            Text(
                ep.name,
                style = MaterialTheme.typography.bodyMedium,
                fontWeight = if (isTarget) androidx.compose.ui.text.font.FontWeight.SemiBold else null,
                color = scheme.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            if (started) {
                Spacer(Modifier.height(5.dp))
                ProgressLine(ep.progress, Modifier.fillMaxWidth(0.55f), height = 2.dp, track = scheme.surfaceContainerHighest)
            }
        }
        if (isTarget) {
            Spacer(Modifier.width(8.dp))
            Text(
                if (started) "Продолжить" else "Дальше",
                style = MaterialTheme.typography.labelMedium,
                color = colors.accent,
            )
            Icon(Icons.Rounded.PlayArrow, null, tint = colors.accent, modifier = Modifier.size(18.dp))
        }
    }
}

/** «Номерами»: a tile with the number; the next one to watch is filled, the seen ones are faded with a tick. */
@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun EpisodeTile(ep: EpisodeEntity, isTarget: Boolean, onClick: () -> Unit, onSeen: (Boolean) -> Unit, modifier: Modifier = Modifier, dimSeen: Boolean = true) {
    val colors = Hikari.colors
    val scheme = MaterialTheme.colorScheme
    val shape = RoundedCornerShape(corner(14))
    Box(
        modifier
            .height(54.dp)
            .clip(shape)
            .background(if (isTarget) colors.cta else scheme.surfaceContainerHigh)
            .combinedClickable(onClick = onClick, onLongClick = { onSeen(!ep.seen) }),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            episodeNumberText(ep.episodeNumber) ?: "•",
            style = MaterialTheme.typography.titleMedium,
            color = if (isTarget) colors.onCta else scheme.onSurface,
            maxLines = 1,
            modifier = Modifier.alpha(if (ep.seen && !isTarget && dimSeen) 0.45f else 1f),
        )
        if (ep.seen) {
            Icon(
                Icons.Rounded.Check,
                "Просмотрено",
                tint = if (isTarget) colors.onCta else colors.accent,
                modifier = Modifier.align(Alignment.TopEnd).padding(4.dp).size(12.dp),
            )
        }
        if (!ep.seen && ep.progress > 0.01f) {
            ProgressLine(
                ep.progress,
                Modifier.align(Alignment.BottomCenter).padding(horizontal = 8.dp, vertical = 6.dp).fillMaxWidth(),
                height = 3.dp,
                track = scheme.surfaceContainerHighest,
            )
        }
    }
}

/**
 * «Карточками»: the frame of the episode (or its number on a gradient) in its own rounded box, the title under
 * it outside the box. A press lights up the frame only; the title still answers to a tap.
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun EpisodeCard(
    ep: EpisodeEntity,
    isTarget: Boolean,
    onClick: () -> Unit,
    onSeen: (Boolean) -> Unit,
    modifier: Modifier = Modifier,
    thumbs: Boolean = true,
    dimSeen: Boolean = true,
) {
    val colors = Hikari.colors
    val scheme = MaterialTheme.colorScheme
    val dim = if (ep.seen && dimSeen) 0.5f else 1f
    val shape = RoundedCornerShape(corner(16))
    val press = remember { MutableInteractionSource() }
    Column(modifier.combinedClickable(interactionSource = press, indication = null, onClick = onClick, onLongClick = { onSeen(!ep.seen) })) {
        Box(
            Modifier
                .fillMaxWidth()
                .aspectRatio(16f / 9f)
                .clip(shape)
                .background(
                    Brush.linearGradient(
                        listOf(
                            if (isTarget) colors.accent.copy(alpha = 0.55f) else scheme.surfaceContainerHigh,
                            scheme.surfaceContainerHighest,
                        ),
                    ),
                )
                .then(if (isTarget) Modifier.border(2.dp, colors.accent, shape) else Modifier)
                .indication(press, ripple()),
            contentAlignment = Alignment.Center,
        ) {
            if (ep.previewUrl != null && thumbs) {
                CoverImage(ep.previewUrl, null, Modifier.fillMaxSize().alpha(dim))
                Text(
                    episodeNumberText(ep.episodeNumber) ?: "",
                    style = MaterialTheme.typography.labelMedium,
                    color = androidx.compose.ui.graphics.Color.White,
                    modifier = Modifier
                        .align(Alignment.BottomStart)
                        .padding(6.dp)
                        .clip(RoundedCornerShape(corner(6)))
                        .background(androidx.compose.ui.graphics.Color.Black.copy(alpha = 0.55f))
                        .padding(horizontal = 6.dp, vertical = 2.dp),
                )
            } else {
                Text(
                    episodeNumberText(ep.episodeNumber) ?: "•",
                    style = MaterialTheme.typography.headlineMedium,
                    color = scheme.onSurface.copy(alpha = dim),
                )
            }
            if (isTarget) {
                Box(
                    Modifier.align(BiasAlignment(0.85f, 0.75f)).size(30.dp).clip(CircleShape).background(colors.cta),
                    contentAlignment = Alignment.Center,
                ) { Icon(Icons.Rounded.PlayArrow, null, tint = colors.onCta, modifier = Modifier.size(18.dp)) }
            }
            if (ep.seen) {
                Icon(Icons.Rounded.CheckCircle, "Просмотрено", tint = colors.accent, modifier = Modifier.align(Alignment.TopEnd).padding(6.dp).size(18.dp))
            }
            if (!ep.seen && ep.progress > 0.01f) {
                ProgressLine(ep.progress, Modifier.align(Alignment.BottomCenter).fillMaxWidth(), height = 3.dp, track = scheme.surfaceContainerHighest)
            }
        }
        Spacer(Modifier.height(6.dp))
        // The number is on the frame already; a name like «Серия 3» says nothing more.
        Text(
            ep.name,
            style = MaterialTheme.typography.labelLarge,
            color = scheme.onSurface.copy(alpha = dim),
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(horizontal = 2.dp),
        )
    }
}

/** The chips of the header in a flow that keeps the arrangement of the header style. */
@Composable
internal fun HeaderChips(style: DetailsHeader, content: @Composable () -> Unit) {
    FlowRow(
        horizontalArrangement = chipsArrangement(style),
        verticalArrangement = Arrangement.spacedBy(6.dp),
        modifier = if (style == DetailsHeader.CENTER) Modifier.fillMaxWidth() else Modifier,
    ) { content() }
}
