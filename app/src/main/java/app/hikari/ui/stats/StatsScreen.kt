package app.hikari.ui.stats

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import app.hikari.AppContainer
import app.hikari.container
import app.hikari.data.WatchStats
import app.hikari.data.computeWatchStats
import app.hikari.data.observeHistoryTitles
import app.hikari.data.watchTimeText
import app.hikari.ui.components.CardSurface
import app.hikari.ui.components.ScreenHeader
import app.hikari.util.Diag
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext

private val MONTHS = listOf("янв", "фев", "мар", "апр", "май", "июн", "июл", "авг", "сен", "окт", "ноя", "дек")

@Composable
fun StatsScreen(onBack: () -> Unit) {
    val context = LocalContext.current
    val stats by produceState<WatchStats?>(initialValue = null) {
        value = try {
            withContext(Dispatchers.IO) { loadWatchStats(context.container) }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            Diag.w("Stats", "Не удалось посчитать: " + e.message)
            WatchStats()
        }
    }
    Column(Modifier.fillMaxSize()) {
        ScreenHeader("Статистика", onBack = onBack)
        val s = stats
        if (s == null) {
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { CircularProgressIndicator() }
        } else {
            StatsContent(s)
        }
    }
}

@Composable
internal fun StatsContent(s: WatchStats) {
    Column(
        Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 16.dp)
            .navigationBarsPadding(),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        if (s.isEmpty) {
            CardSurface(Modifier.fillMaxWidth()) {
                Text(
                    "Пока пусто — посмотрите пару серий, и здесь появятся цифры",
                    Modifier.padding(16.dp),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
        TileRow(
            { StatTile("серий просмотрено", s.episodes.toString(), it) },
            { StatTile("за просмотром", watchTimeText(s.watchMs), it) },
        )
        TileRow(
            { StatTile("тайтлов начато", s.titles.toString(), it) },
            { StatTile("досмотрено до конца", s.finishedTitles.toString(), it) },
        )
        TileRow(
            { StatTile("дней подряд", s.streak.toString(), it, hint = "рекорд — " + s.bestStreak) },
            { StatTile("дней с просмотром", s.activeDays30.toString(), it, hint = "за последние 30") },
        )
        if (s.months.any { it.episodes > 0 }) {
            BarsCard("Серии по месяцам", s.months.map { MONTHS[it.month] to it.episodes }, labelWidth = 44.dp)
        }
        if (s.genres.isNotEmpty()) BarsCard("Любимые жанры", s.genres, labelWidth = 120.dp)
        if (s.topTitles.isNotEmpty()) BarsCard("Больше всего серий", s.topTitles, labelWidth = 140.dp)
        Text(
            "В библиотеке: " + s.library + ". Считается по истории на этом устройстве",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(horizontal = 4.dp),
        )
        Spacer(Modifier.height(16.dp))
    }
}

@Composable
private fun TileRow(first: @Composable (Modifier) -> Unit, second: @Composable (Modifier) -> Unit) {
    Row(Modifier.fillMaxWidth().height(IntrinsicSize.Min), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        first(Modifier.weight(1f).fillMaxHeight())
        second(Modifier.weight(1f).fillMaxHeight())
    }
}

@Composable
private fun StatTile(label: String, value: String, modifier: Modifier, hint: String? = null) {
    CardSurface(modifier) {
        Column(Modifier.padding(14.dp)) {
            Text(value, style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.SemiBold, maxLines = 1)
            Text(label, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            if (hint != null) {
                Text(hint, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }
}

@Composable
private fun BarsCard(title: String, rows: List<Pair<String, Int>>, labelWidth: Dp) {
    val max = rows.maxOfOrNull { it.second }?.takeIf { it > 0 } ?: 1
    val shape = RoundedCornerShape(5.dp)
    CardSurface(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text(title, style = MaterialTheme.typography.titleSmall)
            rows.forEach { (label, count) ->
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        label,
                        Modifier.width(labelWidth).padding(end = 8.dp),
                        style = MaterialTheme.typography.bodySmall,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Box(
                        Modifier
                            .weight(1f)
                            .height(10.dp)
                            .clip(shape)
                            .background(MaterialTheme.colorScheme.onSurface.copy(alpha = 0.08f)),
                    ) {
                        if (count > 0) {
                            Box(
                                Modifier
                                    .fillMaxWidth((count.toFloat() / max).coerceIn(0.03f, 1f))
                                    .fillMaxHeight()
                                    .clip(shape)
                                    .background(MaterialTheme.colorScheme.primary),
                            )
                        }
                    }
                    Text(
                        count.toString(),
                        Modifier.width(40.dp),
                        style = MaterialTheme.typography.labelMedium,
                        textAlign = TextAlign.End,
                    )
                }
            }
        }
    }
}

private suspend fun loadWatchStats(c: AppContainer): WatchStats {
    val episodes = c.library.episodeDao.withProgress()
    val anime = c.library.animeDao.all()
    val titles = c.library.observeHistoryTitles().first()
    return computeWatchStats(episodes, anime, System.currentTimeMillis()).copy(
        finishedTitles = titles.count { it.total > 0 && it.seen >= it.total },
        library = anime.count { it.favorite },
    )
}
