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
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Grade
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.hikari.ui.components.Pill
import app.hikari.ui.theme.Hikari
import app.hikari.ui.theme.corner

/** The own score of a title on Shikimori.rip. [busy] — it is being sent. */
data class RateState(val score: Int = 0, val inList: Boolean = false, val busy: Boolean = false)

/** Names of the scores as on Shikimori. */
internal fun scoreLabel(score: Int): String = when (score) {
    10 -> "Шедевр"
    9 -> "Великолепно"
    8 -> "Очень хорошо"
    7 -> "Хорошо"
    6 -> "Неплохо"
    5 -> "Нормально"
    4 -> "Не очень"
    3 -> "Плохо"
    2 -> "Ужасно"
    1 -> "Хуже некуда"
    else -> ""
}

/** The text of the score chip on the title page. */
internal fun scoreChipText(score: Int): String =
    if (score in 1..10) "Моя оценка: " + score + " · " + scoreLabel(score) else "Поставить оценку"

/** What a tap on the score [n] makes of the current [score]: the same one again takes it off. */
internal fun pickScore(score: Int, n: Int): Int = if (n == score) 0 else n.coerceIn(1, 10)

@Composable
fun ScoreChip(rate: RateState, onClick: () -> Unit, modifier: Modifier = Modifier) {
    Pill(
        text = scoreChipText(rate.score),
        selected = rate.score > 0,
        onClick = onClick,
        modifier = modifier,
        icon = Icons.Rounded.Grade,
    )
}

/** «Моя оценка»: 1–10 and the list of the title, both kept on Shikimori.rip. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ScoreSheet(
    rate: RateState,
    listName: String?,
    onPick: (Int) -> Unit,
    onChangeList: () -> Unit,
    onDismiss: () -> Unit,
) {
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        containerColor = MaterialTheme.colorScheme.surfaceContainer,
    ) {
        Column(
            Modifier
                .fillMaxWidth()
                .padding(horizontal = 20.dp)
                .padding(bottom = 24.dp),
        ) {
            Text("Моя оценка", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.SemiBold)
            Text(
                if (rate.score > 0) rate.score.toString() + " · " + scoreLabel(rate.score) else "Сохранится на Shikimori.rip",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(top = 4.dp, bottom = 16.dp),
            )
            for (row in listOf(1..5, 6..10)) {
                Row(
                    Modifier
                        .fillMaxWidth()
                        .padding(bottom = 8.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    for (n in row) {
                        ScoreCell(
                            n = n,
                            selected = n == rate.score,
                            enabled = !rate.busy,
                            onClick = { onPick(pickScore(rate.score, n)) },
                            modifier = Modifier.weight(1f),
                        )
                    }
                }
            }
            Spacer(Modifier.height(8.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text("Список", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    Text(listName ?: "Не в библиотеке", style = MaterialTheme.typography.bodyLarge)
                }
                TextButton(onClick = onChangeList) { Text(if (listName == null) "Добавить" else "Изменить") }
            }
            if (!rate.inList && rate.score == 0) {
                Text(
                    "Тайтла нет в ваших списках на Shikimori: с оценкой он попадёт в «Просмотрено».",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(top = 4.dp),
                )
            }
            if (rate.score > 0) {
                TextButton(onClick = { onPick(0) }, enabled = !rate.busy) { Text("Убрать оценку") }
            }
        }
    }
}

@Composable
private fun ScoreCell(n: Int, selected: Boolean, enabled: Boolean, onClick: () -> Unit, modifier: Modifier = Modifier) {
    val bg = if (selected) Hikari.colors.cta else MaterialTheme.colorScheme.surfaceContainerHigh
    val fg = if (selected) Hikari.colors.onCta else MaterialTheme.colorScheme.onSurface
    Box(
        modifier
            .height(48.dp)
            .clip(RoundedCornerShape(corner(14)))
            .background(bg)
            .clickable(enabled = enabled, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Text(n.toString(), color = fg, fontWeight = FontWeight.SemiBold, fontSize = 17.sp)
    }
}
