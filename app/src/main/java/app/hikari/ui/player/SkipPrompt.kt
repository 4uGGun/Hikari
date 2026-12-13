package app.hikari.ui.player

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.FastForward
import androidx.compose.material.icons.rounded.SkipNext
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import app.hikari.data.AppSettings
import app.hikari.ui.theme.Hikari
import app.hikari.util.formatTime
import eu.kanade.tachiyomi.animesource.model.ChapterType
import eu.kanade.tachiyomi.animesource.model.TimeStamp
import kotlinx.coroutines.delay

/** How long the «Пропустить» button stays without the controls: then it waits for a tap on the screen. */
internal const val SKIP_PROMPT_MS = 8_000L

/** The countdown before an opening or ending is skipped by itself; a tap cancels it. */
internal const val AUTO_SKIP_MS = 2_500

/** How long «Опенинг пропущен · Вернуть» stays. */
internal const val SKIPPED_NOTE_MS = 5_000L

/** The part [type] is skipped without a tap: openings (and recaps) and endings each by their own switch. */
internal fun autoSkips(type: ChapterType, settings: AppSettings): Boolean = when (type) {
    ChapterType.Opening, ChapterType.MixedOp, ChapterType.Recap -> settings.autoSkipOpening
    ChapterType.Ending -> settings.autoSkipEnding
    ChapterType.Other -> false
}

/** «Автопропуск» is offered for the parts that have a switch. */
internal fun canAutoSkip(type: ChapterType): Boolean = type != ChapterType.Other

internal fun skipLabel(stamp: TimeStamp): String = when (stamp.type) {
    ChapterType.Opening, ChapterType.MixedOp -> "Пропустить опенинг"
    ChapterType.Ending -> "Пропустить эндинг"
    ChapterType.Recap -> "Пропустить пересказ"
    ChapterType.Other -> "Пропустить «${stamp.name.ifBlank { "фрагмент" }}»"
}

internal fun skippingLabel(stamp: TimeStamp): String = when (stamp.type) {
    ChapterType.Opening, ChapterType.MixedOp -> "Пропускаем опенинг"
    ChapterType.Ending -> "Пропускаем эндинг"
    ChapterType.Recap -> "Пропускаем пересказ"
    ChapterType.Other -> "Пропускаем фрагмент"
}

internal fun skippedLabel(stamp: TimeStamp): String = when (stamp.type) {
    ChapterType.Opening, ChapterType.MixedOp -> "Опенинг пропущен"
    ChapterType.Ending -> "Эндинг пропущен"
    ChapterType.Recap -> "Пересказ пропущен"
    ChapterType.Other -> "Фрагмент пропущен"
}

/** «Автопропуск опенингов включён» when the switch of the corner is turned. */
internal fun autoSkipFlash(type: ChapterType, on: Boolean): String =
    "Автопропуск " + (if (type == ChapterType.Ending) "эндингов" else "опенингов") + if (on) " включён" else " выключен"

/** «Следующая серия через 3». */
internal fun nextInLabel(leftMs: Int): String = "Следующая серия через " + nextUpSeconds(leftMs)

/** What the corner over the controls shows. */
internal sealed interface SkipCorner {
    /**
     * A part to skip by a tap, with the «Автопропуск» switch beside it ([auto] — it is on). [next] — the ending of an
     * episode with «Автовоспроизведение»: the button goes to the next episode. Without a tap the button hides after
     * [SKIP_PROMPT_MS] and comes back with the controls.
     */
    data class Manual(val stamp: TimeStamp, val auto: Boolean, val next: Boolean) : SkipCorner

    /** Skipped by itself in a moment: the pill fills up, «✕» leaves this one, the switch turns it off for good. */
    data class Counting(val stamp: TimeStamp, val next: Boolean) : SkipCorner

    /** Just skipped by itself: «Опенинг пропущен · 1:28» and «Вернуть». */
    data class Skipped(val stamp: TimeStamp) : SkipCorner

    /** The last minute and a half of the episode: «Следующая серия». */
    data object Next : SkipCorner

    /** The episode is over: the next one starts in a few seconds, «✕» stays. */
    data class Ended(val key: String) : SkipCorner
}

/**
 * The skip corner of the player, at the bottom right above the controls. Openings and endings look and work alike:
 * with «Автопропуск» on they are skipped after a short countdown (an ending with «Автовоспроизведение» goes to the
 * next episode), without it there is a button that stays for [SKIP_PROMPT_MS] and then comes back with the controls.
 * [interactive] — false on a locked screen: only the countdown to the next episode is shown, without buttons.
 */
@Composable
internal fun SkipCornerView(
    corner: SkipCorner?,
    controlsVisible: Boolean,
    playing: Boolean,
    onSkip: (TimeStamp, next: Boolean) -> Unit,
    onCancel: (TimeStamp) -> Unit,
    onUndo: (TimeStamp) -> Unit,
    onNext: () -> Unit,
    onDismissEnded: () -> Unit,
    modifier: Modifier = Modifier,
    interactive: Boolean = true,
) {
    // The button of a part (or «Следующая серия») shows by itself for a while, then only with the controls.
    val promptKey = when (corner) {
        is SkipCorner.Manual -> "m" + corner.stamp.start + corner.auto
        SkipCorner.Next -> "next"
        else -> null
    }
    var expired by remember(promptKey) { mutableStateOf(false) }
    LaunchedEffect(promptKey) {
        if (promptKey == null) return@LaunchedEffect
        delay(SKIP_PROMPT_MS)
        expired = true
    }
    val visible = when (corner) {
        null -> false
        is SkipCorner.Manual, SkipCorner.Next -> !expired || controlsVisible
        else -> true
    }
    val bottom by animateDpAsState(if (controlsVisible) 112.dp else 28.dp, label = "skipCorner")
    AnimatedVisibility(
        visible = visible,
        enter = fadeIn() + slideInHorizontally { it / 3 },
        exit = fadeOut() + slideOutHorizontally { it / 3 },
        modifier = modifier
            .windowInsetsPadding(WindowInsets.displayCutout.only(WindowInsetsSides.End))
            .padding(end = 24.dp, bottom = bottom),
    ) {
        // The last corner shown stays while it fades out.
        var last by remember { mutableStateOf(corner) }
        if (corner != null) last = corner
        AnimatedContent(last, transitionSpec = { fadeIn() togetherWith fadeOut() }, label = "skipCornerState") { shown ->
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                when (shown) {
                    is SkipCorner.Manual -> {
                        AccentPill(
                            if (shown.next) "Следующая серия" else skipLabel(shown.stamp),
                            Icons.Rounded.SkipNext,
                            onClick = { onSkip(shown.stamp, shown.next) },
                        )
                    }
                    is SkipCorner.Counting -> {
                        CloseCircle("Не пропускать в этот раз") { onCancel(shown.stamp) }
                        CountdownPill(
                            key = "c" + shown.stamp.start,
                            durationMs = if (shown.next) NEXT_UP_MS else AUTO_SKIP_MS,
                            running = playing,
                            label = { left -> if (shown.next) nextInLabel(left) else skippingLabel(shown.stamp) },
                            icon = if (shown.next) Icons.Rounded.SkipNext else Icons.Rounded.FastForward,
                            onDone = { onSkip(shown.stamp, shown.next) },
                        )
                    }
                    is SkipCorner.Skipped -> SkippedNote(shown.stamp, onUndo)
                    SkipCorner.Next -> AccentPill("Следующая серия", Icons.Rounded.SkipNext, onClick = onNext)
                    is SkipCorner.Ended -> {
                        if (interactive) CloseCircle("Остаться на этой серии", onDismissEnded)
                        CountdownPill(
                            key = shown.key,
                            durationMs = NEXT_UP_MS,
                            running = true,
                            label = ::nextInLabel,
                            icon = Icons.Rounded.SkipNext,
                            onDone = onNext,
                        )
                    }
                    null -> Unit
                }
            }
        }
    }
}

@Composable
private fun CloseCircle(description: String, onClick: () -> Unit) {
    Box(
        Modifier
            .size(44.dp)
            .clip(CircleShape)
            .background(PlayerPanelBackground)
            .border(1.dp, GlassStroke, CircleShape)
            .clickable(onClick = onClick)
            .semantics { contentDescription = description },
        contentAlignment = Alignment.Center,
    ) {
        Icon(Icons.Rounded.Close, contentDescription = null, tint = Color.White, modifier = Modifier.size(20.dp))
    }
}

/**
 * A countdown in the accent: the pill fills up from the left while [running], then [onDone]. A tap does it at once.
 */
@Composable
private fun CountdownPill(
    key: String,
    durationMs: Int,
    running: Boolean,
    label: (leftMs: Int) -> String,
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    onDone: () -> Unit,
) {
    var left by remember(key) { mutableIntStateOf(durationMs) }
    var fired by remember(key) { mutableStateOf(false) }
    val done by rememberUpdatedState(onDone)
    LaunchedEffect(key, running) {
        // A paused video does not count down.
        while (running && left > 0) {
            delay(40)
            left = (left - 40).coerceAtLeast(0)
        }
        if (left <= 0 && !fired) {
            fired = true
            done()
        }
    }
    val progress = 1f - left / durationMs.toFloat()
    val accent = Hikari.colors.accent
    val text = label(left)
    Box(
        Modifier
            .height(44.dp)
            .clip(CircleShape)
            // The accent pill, the part still to go a shade darker: the filled part grows from the left.
            .drawBehind {
                drawRect(accent)
                val doneWidth = size.width * progress
                drawRect(Color.Black.copy(alpha = 0.24f), topLeft = Offset(doneWidth, 0f), size = Size(size.width - doneWidth, size.height))
            }
            .clickable {
                if (!fired) {
                    fired = true
                    done()
                }
            }
            .semantics { contentDescription = "$text, нажмите, чтобы сразу" },
        contentAlignment = Alignment.CenterStart,
    ) {
        Row(Modifier.padding(horizontal = 18.dp), verticalAlignment = Alignment.CenterVertically) {
            Icon(icon, contentDescription = null, tint = Hikari.colors.onAccent, modifier = Modifier.size(20.dp))
            Spacer(Modifier.width(8.dp))
            Text(text, style = MaterialTheme.typography.labelLarge, color = Hikari.colors.onAccent, fontWeight = FontWeight.Bold)
        }
    }
}

/** «Опенинг пропущен · 1:28» with «Вернуть». */
@Composable
private fun SkippedNote(stamp: TimeStamp, onUndo: (TimeStamp) -> Unit) {
    val accent = Hikari.colors.accent
    Row(
        Modifier
            .height(44.dp)
            .clip(CircleShape)
            .background(PlayerPanelBackground)
            .border(1.dp, GlassStroke, CircleShape)
            .padding(start = 6.dp, end = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.size(32.dp).clip(CircleShape).background(accent), contentAlignment = Alignment.Center) {
            Icon(Icons.Rounded.FastForward, contentDescription = null, tint = Hikari.colors.onAccent, modifier = Modifier.size(18.dp))
        }
        Spacer(Modifier.width(10.dp))
        Text(skippedLabel(stamp), style = MaterialTheme.typography.labelLarge, color = Color.White, fontWeight = FontWeight.Bold)
        Text(
            " · " + formatTime(((stamp.end - stamp.start) * 1000).toLong().coerceAtLeast(0)),
            style = MaterialTheme.typography.labelLarge,
            color = Color.White.copy(alpha = 0.6f),
        )
        Spacer(Modifier.width(6.dp))
        Box(Modifier.width(1.dp).height(20.dp).background(GlassStroke))
        Text(
            "Вернуть",
            style = MaterialTheme.typography.labelLarge,
            color = accent,
            fontWeight = FontWeight.Bold,
            modifier = Modifier
                .clip(CircleShape)
                .clickable { onUndo(stamp) }
                .padding(horizontal = 12.dp, vertical = 10.dp),
        )
    }
}

@Composable
private fun AccentPill(text: String, icon: androidx.compose.ui.graphics.vector.ImageVector, onClick: () -> Unit) {
    Row(
        Modifier
            .height(44.dp)
            .clip(CircleShape)
            .background(Hikari.colors.accent)
            .clickable(onClick = onClick)
            .padding(horizontal = 18.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(text, style = MaterialTheme.typography.labelLarge, color = Hikari.colors.onAccent, fontWeight = FontWeight.Bold)
        Spacer(Modifier.width(8.dp))
        Icon(icon, contentDescription = null, tint = Hikari.colors.onAccent, modifier = Modifier.size(20.dp))
    }
}
