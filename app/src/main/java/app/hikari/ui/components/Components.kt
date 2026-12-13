package app.hikari.ui.components

import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.offset
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.Star
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.BiasAlignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.layout.layout
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.hikari.ui.theme.Hikari
import app.hikari.ui.theme.HikariLook
import app.hikari.ui.theme.corner
import app.hikari.ui.theme.posterCorner
import app.hikari.ui.theme.shelfWidth
import app.hikari.data.GridLook
import app.hikari.data.PosterCaption

@Composable
fun PosterCard(
    title: String,
    cover: String?,
    sourceId: Long?,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    badge: String? = null,
    subtitle: String? = null,
    inLibrary: Boolean = false,
    onLongClick: (() -> Unit)? = null,
    /** The score ("8.4"): the badge when there is no other one, while «Оценка на постерах» is on. */
    score: String? = null,
    /** The user's own score (1–10): an accent star in the top corner. */
    myScore: Int? = null,
) {
    PosterFrame(
        title = title,
        badge = badge ?: score?.takeIf { HikariLook.posterScore }?.let { "★ $it" },
        subtitle = subtitle?.takeIf { HikariLook.posterSubtitle },
        inLibrary = inLibrary,
        myScore = myScore,
        modifier = modifier,
        onClick = onClick,
        onLongClick = onLongClick,
    ) {
        CoverImage(cover, sourceId, Modifier.fillMaxSize())
    }
}

/**
 * A poster laid out as «Сетка и карточки» ([look]) says: the cover in its shape and corners, the badges, the title
 * under it, over it or nowhere. The editor of the grid draws its mock-up with it too, so the mock-up is exactly what
 * the grids get; there the parts one can tap get [badgeModifier], [titleModifier] and [subtitleModifier].
 */
@Composable
fun PosterFrame(
    title: String,
    badge: String?,
    subtitle: String?,
    inLibrary: Boolean,
    modifier: Modifier = Modifier,
    look: GridLook = HikariLook.grid,
    onClick: (() -> Unit)? = null,
    onLongClick: (() -> Unit)? = null,
    badgeModifier: Modifier = Modifier,
    titleModifier: Modifier = Modifier,
    subtitleModifier: Modifier = Modifier,
    /** The user's own score (1–10): an accent star in the top corner. */
    myScore: Int? = null,
    cover: @Composable BoxScope.() -> Unit,
) {
    val caption = look.caption
    Column(modifier) {
        Box(
            Modifier
                .fillMaxWidth()
                .aspectRatio(1f / look.ratio)
                .clip(RoundedCornerShape(posterCorner(look)))
                .background(MaterialTheme.colorScheme.surfaceContainerHigh)
                .then(if (onClick != null) Modifier.combinedClickable(onClick = onClick, onLongClick = onLongClick) else Modifier)
                // Without a title under or over it the poster still says what it is.
                .then(if (caption == PosterCaption.NONE) Modifier.semantics { contentDescription = title } else Modifier),
        ) {
            cover()
            if (caption == PosterCaption.OVER) {
                Box(
                    Modifier.matchParentSize().background(
                        Brush.verticalGradient(0.4f to Color.Transparent, 1f to Color.Black.copy(alpha = 0.82f)),
                    ),
                )
                Column(
                    Modifier
                        .align(Alignment.BottomStart)
                        .fillMaxWidth()
                        .padding(8.dp),
                ) {
                    Text(
                        title,
                        style = MaterialTheme.typography.titleSmall,
                        color = Color.White,
                        maxLines = look.titleLines,
                        overflow = TextOverflow.Ellipsis,
                        modifier = titleModifier,
                    )
                    if (subtitle != null) {
                        Text(
                            subtitle,
                            style = MaterialTheme.typography.bodySmall,
                            color = Color.White.copy(alpha = 0.75f),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = subtitleModifier,
                        )
                    }
                }
            }
            if (badge != null) {
                AccentBadge(badge, badgeModifier.align(Alignment.TopStart).padding(7.dp))
            }
            if (myScore != null && myScore in 1..10) {
                val colors = Hikari.colors
                Row(
                    Modifier
                        .align(Alignment.TopEnd)
                        .padding(7.dp)
                        .clip(RoundedCornerShape(corner(8)))
                        .background(colors.accent)
                        .semantics { contentDescription = "Моя оценка $myScore" }
                        .padding(horizontal = 6.dp, vertical = 2.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Icon(Icons.Rounded.Star, null, tint = colors.onAccent, modifier = Modifier.size(12.dp))
                    Spacer(Modifier.width(2.dp))
                    Text("$myScore", style = MaterialTheme.typography.labelMedium, color = colors.onAccent, fontWeight = FontWeight.Bold)
                }
            } else if (inLibrary) {
                Box(
                    Modifier
                        .align(Alignment.TopEnd)
                        .padding(7.dp)
                        .size(24.dp)
                        .clip(CircleShape)
                        .background(Color.Black.copy(alpha = 0.55f)),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(Icons.Rounded.Star, null, tint = Color.White, modifier = Modifier.size(14.dp))
                }
            }
        }
        if (caption == PosterCaption.BELOW) {
            Spacer(Modifier.height(8.dp))
            Text(
                title,
                style = MaterialTheme.typography.titleSmall,
                maxLines = look.titleLines,
                overflow = TextOverflow.Ellipsis,
                color = MaterialTheme.colorScheme.onBackground,
                modifier = titleModifier,
            )
            if (subtitle != null) {
                Text(
                    subtitle,
                    style = MaterialTheme.typography.bodySmall,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = subtitleModifier,
                )
            }
        }
    }
}

@Composable
fun ContinueCard(
    title: String,
    subtitle: String,
    cover: String?,
    sourceId: Long?,
    progress: Float,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    onLongClick: (() -> Unit)? = null,
) {
    ContinueFrame(title, subtitle, progress, modifier, onClick = onClick, onLongClick = onLongClick) {
        CoverImage(cover, sourceId, Modifier.fillMaxSize(), alignment = BiasAlignment(0f, -0.4f))
    }
}

/**
 * A card of «Продолжить просмотр» around any [cover], [width] wide as «Полки» of «Сетка и карточки» says;
 * the editor of the grid draws its mock-up with it.
 */
@Composable
fun ContinueFrame(
    title: String,
    subtitle: String,
    progress: Float,
    modifier: Modifier = Modifier,
    width: Dp = shelfWidth(288),
    onClick: (() -> Unit)? = null,
    onLongClick: (() -> Unit)? = null,
    cover: @Composable BoxScope.() -> Unit,
) {
    Box(
        modifier
            .width(width)
            .aspectRatio(16f / 9.6f)
            .clip(RoundedCornerShape(corner(18)))
            .background(MaterialTheme.colorScheme.surfaceContainerHigh)
            .then(if (onClick != null) Modifier.combinedClickable(onClick = onClick, onLongClick = onLongClick) else Modifier),
    ) {
        cover()
        Box(
            Modifier.fillMaxSize().background(
                Brush.verticalGradient(0.3f to Color.Transparent, 1f to Color.Black.copy(alpha = 0.85f)),
            ),
        )
        Box(
            Modifier
                .align(Alignment.TopEnd)
                .padding(12.dp)
                .size(36.dp)
                .clip(CircleShape)
                .background(Color.White.copy(alpha = 0.92f)),
            contentAlignment = Alignment.Center,
        ) {
            Icon(Icons.Rounded.PlayArrow, null, tint = Color(0xFF0B0B0C), modifier = Modifier.size(21.dp))
        }
        Column(Modifier.align(Alignment.BottomStart).padding(horizontal = 14.dp, vertical = 12.dp)) {
            Text(title, style = MaterialTheme.typography.titleMedium, color = Color.White, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(
                subtitle,
                style = MaterialTheme.typography.bodySmall,
                color = Color.White.copy(alpha = 0.72f),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Spacer(Modifier.height(10.dp))
            ProgressLine(progress, Modifier.fillMaxWidth(), height = 3.dp)
        }
    }
}

/** Thin progress bar in the accent colour. */
@Composable
fun ProgressLine(progress: Float, modifier: Modifier = Modifier, height: Dp = 4.dp, track: Color = Color.White.copy(alpha = 0.2f)) {
    val color = Hikari.colors.accent
    Box(
        modifier
            .height(height)
            .clip(CircleShape)
            .background(track),
    ) {
        Box(
            Modifier
                .fillMaxWidth(progress.coerceIn(0f, 1f))
                .height(height)
                .clip(CircleShape)
                .background(color),
        )
    }
}

/** Small label on covers and lists (episode counts, "new", source counts). */
@Composable
fun AccentBadge(text: String, modifier: Modifier = Modifier) {
    Text(
        text,
        style = MaterialTheme.typography.labelSmall,
        color = Color.White,
        maxLines = 1,
        modifier = modifier
            .clip(RoundedCornerShape(corner(7)))
            .background(Color.Black.copy(alpha = 0.62f))
            .padding(horizontal = 7.dp, vertical = 3.dp),
    )
}

/** The main action of a screen: white pill with dark text (dark theme) or the inverse (light theme). */
@Composable
fun PrimaryButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    icon: ImageVector? = null,
    enabled: Boolean = true,
    height: Dp = 50.dp,
) {
    val colors = Hikari.colors
    Box(
        modifier
            .height(height)
            .alpha(if (enabled) 1f else 0.4f)
            .clip(RoundedCornerShape(height / 2))
            .background(colors.cta)
            .clickable(enabled = enabled, onClick = onClick)
            .padding(horizontal = 22.dp),
        contentAlignment = Alignment.Center,
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            if (icon != null) {
                Icon(icon, null, tint = colors.onCta, modifier = Modifier.size(21.dp))
                Spacer(Modifier.width(8.dp))
            }
            Text(text, style = MaterialTheme.typography.labelLarge, color = colors.onCta, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }
}

/** Secondary action: translucent fill. */
@Composable
fun SoftButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    icon: ImageVector? = null,
    enabled: Boolean = true,
    height: Dp = 44.dp,
) {
    Surface(
        onClick = onClick,
        enabled = enabled,
        shape = RoundedCornerShape(height / 2),
        color = Hikari.colors.soft,
        contentColor = MaterialTheme.colorScheme.onSurface,
        modifier = modifier.height(height).alpha(if (enabled) 1f else 0.5f),
    ) {
        Row(
            Modifier.padding(horizontal = 18.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.Center,
        ) {
            if (icon != null) {
                Icon(icon, null, modifier = Modifier.size(20.dp))
                Spacer(Modifier.width(8.dp))
            }
            Text(text, style = MaterialTheme.typography.labelLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }
}

@Composable
fun GlassIconButton(
    icon: ImageVector,
    contentDescription: String?,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    tint: Color = MaterialTheme.colorScheme.onSurface,
    size: Dp = 44.dp,
    highlighted: Boolean = false,
) {
    val colors = Hikari.colors
    Box(
        modifier
            .size(size)
            .clip(CircleShape)
            .background(if (highlighted) colors.cta else colors.glass)
            .border(BorderStroke(1.dp, if (highlighted) Color.Transparent else colors.glassBorder), CircleShape)
            .clickable(onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Icon(icon, contentDescription, tint = if (highlighted) colors.onCta else tint, modifier = Modifier.size(size * 0.5f))
    }
}

@Composable
fun SectionHeader(
    title: String,
    modifier: Modifier = Modifier,
    action: String? = null,
    onAction: (() -> Unit)? = null,
    startPadding: Dp = 20.dp,
) {
    Row(
        modifier.fillMaxWidth().padding(start = startPadding, end = 8.dp, top = 8.dp, bottom = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(title, style = MaterialTheme.typography.titleLarge, modifier = Modifier.weight(1f), color = MaterialTheme.colorScheme.onBackground)
        if (action != null && onAction != null) {
            TextButton(onClick = onAction) {
                Text(action, style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }
}

@Composable
fun ScreenHeader(
    title: String,
    modifier: Modifier = Modifier,
    subtitle: String? = null,
    onBack: (() -> Unit)? = null,
    actions: @Composable RowScope.() -> Unit = {},
) {
    Row(
        modifier
            .fillMaxWidth()
            .statusBarsPadding()
            .padding(start = if (onBack != null) 12.dp else 20.dp, end = 12.dp, top = 10.dp, bottom = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (onBack != null) {
            GlassIconButton(Icons.AutoMirrored.Rounded.ArrowBack, "Назад", onBack, size = 42.dp)
            Spacer(Modifier.width(12.dp))
        }
        Column(Modifier.weight(1f)) {
            Text(
                title,
                style = if (onBack != null) MaterialTheme.typography.titleLarge else MaterialTheme.typography.headlineMedium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                color = MaterialTheme.colorScheme.onBackground,
            )
            if (subtitle != null) {
                Text(subtitle, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1)
            }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically, content = actions)
    }
}

@Composable
fun EmptyState(
    icon: ImageVector,
    title: String,
    message: String,
    modifier: Modifier = Modifier,
    actionLabel: String? = null,
    onAction: (() -> Unit)? = null,
    secondaryLabel: String? = null,
    onSecondary: (() -> Unit)? = null,
) {
    Column(
        modifier.fillMaxWidth().padding(horizontal = 32.dp, vertical = 40.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Box(
            Modifier.size(64.dp).clip(CircleShape).background(MaterialTheme.colorScheme.surfaceContainerHigh),
            contentAlignment = Alignment.Center,
        ) {
            Icon(icon, null, tint = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.size(28.dp))
        }
        Spacer(Modifier.height(18.dp))
        Text(title, style = MaterialTheme.typography.titleLarge, textAlign = TextAlign.Center, color = MaterialTheme.colorScheme.onBackground)
        Spacer(Modifier.height(8.dp))
        Text(
            message,
            style = MaterialTheme.typography.bodyMedium,
            textAlign = TextAlign.Center,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        if (actionLabel != null && onAction != null) {
            Spacer(Modifier.height(20.dp))
            PrimaryButton(actionLabel, onAction, height = 46.dp)
        }
        if (secondaryLabel != null && onSecondary != null) {
            Spacer(Modifier.height(4.dp))
            TextButton(onClick = onSecondary) {
                Text(secondaryLabel, style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }
}

@Composable
fun ErrorState(
    message: String,
    onRetry: () -> Unit,
    modifier: Modifier = Modifier,
    secondaryLabel: String? = null,
    onSecondary: (() -> Unit)? = null,
) {
    EmptyState(
        icon = Icons.Rounded.Refresh,
        title = "Что-то пошло не так",
        message = message,
        modifier = modifier,
        actionLabel = "Повторить",
        onAction = onRetry,
        secondaryLabel = secondaryLabel,
        onSecondary = onSecondary,
    )
}

fun Modifier.shimmer(): Modifier = composed {
    val transition = rememberInfiniteTransition(label = "shimmer")
    val x by transition.animateFloat(
        initialValue = -1f,
        targetValue = 2f,
        animationSpec = infiniteRepeatable(tween(1300, easing = LinearEasing), RepeatMode.Restart),
        label = "shimmerX",
    )
    val base = MaterialTheme.colorScheme.surfaceContainerHigh
    val highlight = MaterialTheme.colorScheme.surfaceContainerHighest
    drawBehind {
        val w = size.width
        drawRect(
            Brush.linearGradient(
                listOf(base, highlight, base),
                start = Offset(w * x - w, 0f),
                end = Offset(w * x, size.height),
            ),
        )
    }
}

@Composable
fun PosterPlaceholder(modifier: Modifier = Modifier) {
    val look = HikariLook.grid
    Column(modifier) {
        Box(Modifier.fillMaxWidth().aspectRatio(1f / look.ratio).clip(RoundedCornerShape(posterCorner(look))).shimmer())
        if (look.caption == PosterCaption.BELOW) {
            Spacer(Modifier.height(8.dp))
            Box(Modifier.fillMaxWidth(0.8f).height(12.dp).clip(CircleShape).shimmer())
            Spacer(Modifier.height(6.dp))
            Box(Modifier.fillMaxWidth(0.5f).height(10.dp).clip(CircleShape).shimmer())
        }
    }
}

@Composable
fun Pill(
    text: String,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    icon: ImageVector? = null,
    onLongClick: (() -> Unit)? = null,
) {
    val colors = Hikari.colors
    val content = if (selected) colors.onCta else MaterialTheme.colorScheme.onSurface
    Row(
        modifier
            .height(36.dp)
            .clip(CircleShape)
            .background(if (selected) colors.cta else MaterialTheme.colorScheme.surfaceContainerHigh)
            .combinedClickable(onClick = onClick, onLongClick = onLongClick)
            .padding(horizontal = 14.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (icon != null) {
            Icon(icon, null, modifier = Modifier.size(16.dp), tint = if (selected) content else MaterialTheme.colorScheme.onSurfaceVariant)
            Spacer(Modifier.width(6.dp))
        }
        Text(
            text,
            style = MaterialTheme.typography.labelLarge,
            color = content,
            fontWeight = if (selected) FontWeight.Bold else FontWeight.SemiBold,
            maxLines = 1,
        )
    }
}

@Composable
fun InfoChip(text: String, modifier: Modifier = Modifier, icon: ImageVector? = null) {
    Row(
        modifier
            .clip(RoundedCornerShape(corner(10)))
            .background(Hikari.colors.soft)
            .padding(horizontal = 10.dp, vertical = 5.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (icon != null) {
            Icon(icon, null, modifier = Modifier.size(14.dp), tint = MaterialTheme.colorScheme.onSurface)
            Spacer(Modifier.width(5.dp))
        }
        Text(text, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurface, maxLines = 1)
    }
}

@Composable
fun CardSurface(modifier: Modifier = Modifier, onClick: (() -> Unit)? = null, content: @Composable BoxScope.() -> Unit) {
    Box(
        modifier
            .clip(RoundedCornerShape(corner(18)))
            .background(MaterialTheme.colorScheme.surfaceContainer)
            .then(if (onClick != null) Modifier.clickable(onClick = onClick) else Modifier),
        content = content,
    )
}

/** Small neutral tag, e.g. "Sora" next to a source name. */
@Composable
fun Tag(text: String, modifier: Modifier = Modifier) {
    Text(
        text,
        style = MaterialTheme.typography.labelSmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        maxLines = 1,
        modifier = modifier
            .clip(RoundedCornerShape(corner(6)))
            .background(Hikari.colors.soft)
            .padding(horizontal = 6.dp, vertical = 2.dp),
    )
}

/** Wordmark "hikari". */
@Composable
fun Wordmark(modifier: Modifier = Modifier) {
    Text(
        "hikari",
        style = MaterialTheme.typography.headlineMedium.copy(fontWeight = FontWeight.ExtraBold, letterSpacing = (-0.8).sp),
        color = MaterialTheme.colorScheme.onBackground,
        modifier = modifier,
    )
}

/** Lets a child (for example a horizontal carousel) extend over the parent's horizontal padding. */
fun Modifier.bleed(horizontal: Dp): Modifier = layout { measurable, constraints ->
    val extra = horizontal.roundToPx()
    val maxW = if (constraints.hasBoundedWidth) constraints.maxWidth + extra * 2 else constraints.maxWidth
    val placeable = measurable.measure(constraints.copy(minWidth = maxW.coerceAtMost(maxW), maxWidth = maxW))
    val width = (placeable.width - extra * 2).coerceIn(constraints.minWidth, constraints.maxWidth)
    layout(width, placeable.height) { placeable.place(-extra, 0) }
}

/** Two or three equal segments with a sliding thumb, e.g. «Каталог | В источниках». */
@Composable
fun SegmentedTabs(titles: List<String>, selected: Int, onSelect: (Int) -> Unit, modifier: Modifier = Modifier) {
    BoxWithConstraints(
        modifier
            .fillMaxWidth()
            .height(46.dp)
            .clip(RoundedCornerShape(corner(23)))
            .background(MaterialTheme.colorScheme.surfaceContainerHigh)
            .padding(4.dp),
    ) {
        val itemWidth = maxWidth / titles.size
        val offset by animateFloatAsState(selected.toFloat(), spring(dampingRatio = 0.8f, stiffness = 600f), label = "seg")
        Box(
            Modifier
                .offset(x = itemWidth * offset)
                .width(itemWidth)
                .fillMaxHeight()
                .clip(RoundedCornerShape(corner(19)))
                .background(MaterialTheme.colorScheme.surfaceBright),
        )
        Row(Modifier.fillMaxSize()) {
            titles.forEachIndexed { index, title ->
                Box(
                    Modifier
                        .weight(1f)
                        .fillMaxHeight()
                        .clip(RoundedCornerShape(corner(19)))
                        .selectable(selected = index == selected, role = Role.Tab, onClick = { onSelect(index) }),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        title,
                        style = MaterialTheme.typography.labelLarge,
                        color = if (index == selected) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }
    }
}
