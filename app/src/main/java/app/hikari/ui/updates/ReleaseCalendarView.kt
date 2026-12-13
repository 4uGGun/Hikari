package app.hikari.ui.updates

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.CalendarMonth
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.offset
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowLeft
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowRight
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.style.TextAlign
import app.hikari.data.db.ReleaseRow
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import kotlinx.coroutines.launch
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.hikari.catalog.Schedule
import app.hikari.data.CalendarDay
import app.hikari.data.CalendarItem
import app.hikari.data.ReleaseCalendar
import app.hikari.data.ReleaseForecast
import app.hikari.ui.LocalBottomBarPadding
import app.hikari.ui.components.CardSurface
import app.hikari.ui.components.CoverImage
import app.hikari.ui.components.EmptyState
import app.hikari.ui.components.GlassIconButton
import app.hikari.ui.theme.Hikari
import app.hikari.ui.theme.corner
import app.hikari.util.RU
import app.hikari.util.clockTime
import java.text.SimpleDateFormat
import java.util.Date

/** A line of the calendar list: a day, a title on it, or a day with nothing. */
private sealed interface Entry {
    val day: Long
    val key: String

    data class Header(override val day: Long) : Entry {
        override val key get() = "h_$day"
    }

    data class Card(override val day: Long, val item: CalendarItem) : Entry {
        override val key get() = "c_" + item.key
    }

    data class Nothing(override val day: Long) : Entry {
        override val key get() = "n_$day"
    }
}

/**
 * The calendar of «Новое»: a strip of days (a week back and a week ahead) over the list of those days — what came out
 * in the sources the favourites are watched from, and what is expected there by the rhythm of the source. The list
 * opens on today; a day of the strip scrolls to it, and the strip follows the list.
 */
@Composable
fun ReleaseCalendarView(
    rows: List<ReleaseRow>?,
    month: Boolean,
    sourceName: (Long) -> String?,
    onOpen: (CalendarItem) -> Unit,
    onPlay: (CalendarItem) -> Unit,
    now: Long = System.currentTimeMillis(),
) {
    if (month) {
        MonthCalendar(rows, sourceName, onOpen, onPlay, now)
        return
    }
    val calendar by produceState<ReleaseCalendar?>(null, rows) {
        value = rows?.let { list -> withContext(Dispatchers.Default) { ReleaseForecast.calendar(list, now) } }
    }
    WeekCalendar(calendar, sourceName, onOpen, onPlay, now)
}

/** A week back and a week ahead: the strip of days over the list of them. */
@Composable
private fun WeekCalendar(
    calendar: ReleaseCalendar?,
    sourceName: (Long) -> String?,
    onOpen: (CalendarItem) -> Unit,
    onPlay: (CalendarItem) -> Unit,
    now: Long,
) {
    val bottom = LocalBottomBarPadding.current
    if (calendar == null) {
        Box(Modifier.fillMaxWidth().padding(top = 48.dp), contentAlignment = Alignment.Center) {
            CircularProgressIndicator(Modifier.size(32.dp), strokeWidth = 3.dp, color = Hikari.colors.accent)
        }
        return
    }
    val today = Schedule.startOfDay(now)
    val entries = remember(calendar, today) {
        buildList {
            calendar.days.forEach { d ->
                if (d.items.isEmpty() && d.day != today) return@forEach
                add(Entry.Header(d.day))
                if (d.items.isEmpty()) add(Entry.Nothing(d.day)) else d.items.forEach { add(Entry.Card(d.day, it)) }
            }
        }
    }
    val headerIndex = remember(entries) { entries.withIndex().filter { it.value is Entry.Header }.associate { it.value.day to it.index } }
    val list = rememberLazyListState(initialFirstVisibleItemIndex = headerIndex[today] ?: 0)
    val scope = rememberCoroutineScope()
    val shownDay by remember(entries) { derivedStateOf { entries.getOrNull(list.firstVisibleItemIndex)?.day ?: today } }
    Column(Modifier.fillMaxSize()) {
        DayStrip(
            calendar.days,
            selected = shownDay,
            today = today,
            onSelect = { day -> headerIndex[day]?.let { scope.launch { list.animateScrollToItem(it) } } },
        )
        LazyColumn(
            state = list,
            contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 4.dp, bottom = bottom + 8.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            if (entries.size <= 2 && calendar.days.all { it.items.isEmpty() }) {
                item(key = "empty") {
                    EmptyState(
                        Icons.Rounded.CalendarMonth,
                        "Календарь пока пустой",
                        "Здесь по дням появятся серии тайтлов из избранного — когда они вышли в источнике, где вы их " +
                            "смотрите, и когда ждать следующую: Hikari узнаёт день по прошлым сериям.",
                    )
                }
                return@LazyColumn
            }
            items(entries, key = { it.key }) { entry ->
                when (entry) {
                    is Entry.Header -> Text(
                        Schedule.dayTitle(entry.day, now),
                        style = MaterialTheme.typography.titleSmall,
                        color = if (entry.day == today) Hikari.colors.accent else MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(start = 4.dp, top = 10.dp),
                    )
                    is Entry.Nothing -> Text(
                        "Сегодня новых серий не ждём",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(start = 4.dp),
                    )
                    is Entry.Card -> CalendarCard(
                        entry.item,
                        sourceName(entry.item.title.entrySource),
                        now,
                        onOpen = { onOpen(entry.item) },
                        onPlay = { onPlay(entry.item) },
                    )
                }
            }
            if (calendar.unknown > 0) {
                item(key = "unknown") {
                    Text(
                        "Ещё у ${app.hikari.util.plural(calendar.unknown, "тайтла", "тайтлов", "тайтлов")} пока мало серий с датами — " +
                            "прогноз появится после пары новых серий.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(horizontal = 4.dp, vertical = 8.dp),
                    )
                }
            }
        }
    }
}

@Composable
private fun DayStrip(days: List<CalendarDay>, selected: Long, today: Long, onSelect: (Long) -> Unit) {
    val todayIndex = days.indexOfFirst { it.day == today }.coerceAtLeast(0)
    val state = rememberLazyListState(initialFirstVisibleItemIndex = (todayIndex - 2).coerceAtLeast(0))
    // The day shown below stays in sight on the strip.
    val selectedIndex = days.indexOfFirst { it.day == selected }
    androidx.compose.runtime.LaunchedEffect(selectedIndex) {
        if (selectedIndex < 0) return@LaunchedEffect
        val visible = state.layoutInfo.visibleItemsInfo.map { it.index }
        if (visible.isNotEmpty() && (selectedIndex <= visible.first() || selectedIndex >= visible.last())) {
            state.animateScrollToItem((selectedIndex - 2).coerceAtLeast(0))
        }
    }
    val weekday = SimpleDateFormat("EE", RU)
    LazyRow(
        state = state,
        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 6.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        itemsIndexed(days, key = { _, d -> d.day }) { _, d ->
            val isSelected = d.day == selected
            val isToday = d.day == today
            val accent = Hikari.colors.accent
            val released = d.items.count { it.forecast == null }
            val expected = d.items.size - released
            val label = Schedule.dayTitle(d.day, today) + (if (d.items.isNotEmpty()) ", серий: ${d.items.size}" else "")
            Column(
                Modifier
                    .width(52.dp)
                    .clip(RoundedCornerShape(corner(16)))
                    .background(if (isSelected) accent else MaterialTheme.colorScheme.surfaceContainer)
                    .then(if (isToday && !isSelected) Modifier.border(1.5.dp, accent, RoundedCornerShape(corner(16))) else Modifier)
                    .clickable(enabled = d.items.isNotEmpty() || isToday) { onSelect(d.day) }
                    .semantics(mergeDescendants = true) {
                        role = Role.Tab
                        this.selected = isSelected
                        contentDescription = label
                    }
                    .padding(vertical = 8.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                val ink = when {
                    isSelected -> Hikari.colors.onAccent
                    d.items.isEmpty() && !isToday -> MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.5f)
                    else -> MaterialTheme.colorScheme.onSurface
                }
                Text(
                    weekday.format(Date(d.day)).replaceFirstChar { it.titlecase(RU) },
                    style = MaterialTheme.typography.labelSmall,
                    color = if (isSelected) ink else MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Text(
                    SimpleDateFormat("d", RU).format(Date(d.day)),
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold,
                    color = ink,
                )
                Spacer(Modifier.height(4.dp))
                // A dot per kind: filled — came out, ringed — expected.
                Row(horizontalArrangement = Arrangement.spacedBy(3.dp), modifier = Modifier.height(6.dp)) {
                    if (released > 0) Box(Modifier.size(6.dp).clip(CircleShape).background(if (isSelected) ink else MaterialTheme.colorScheme.onSurfaceVariant))
                    if (expected > 0) Box(Modifier.size(6.dp).clip(CircleShape).border(1.5.dp, if (isSelected) ink else accent, CircleShape))
                }
            }
        }
    }
}

@Composable
private fun CalendarCard(item: CalendarItem, source: String?, now: Long, onOpen: () -> Unit, onPlay: () -> Unit) {
    val forecast = item.forecast
    val accent = Hikari.colors.accent
    CardSurface(Modifier.fillMaxWidth(), onClick = onOpen) {
        Row(Modifier.padding(10.dp), verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.width(48.dp).height(68.dp).clip(RoundedCornerShape(corner(10)))) {
                CoverImage(item.title.cover, item.title.coverSource, Modifier.fillMaxSize())
            }
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Text(item.title.title, style = MaterialTheme.typography.titleSmall, maxLines = 2, overflow = TextOverflow.Ellipsis)
                Spacer(Modifier.height(2.dp))
                if (forecast == null) {
                    Text(releasedText(item), style = MaterialTheme.typography.bodyMedium, maxLines = 1)
                    Text(
                        listOfNotNull(source, if (item.timeKnown) clockTime(item.at) else null).joinToString(" · "),
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                    )
                } else {
                    Text(
                        if (forecast.overdue) {
                            (forecast.episode?.let { "Серия $it" } ?: "Новая серия") + " задерживается"
                        } else {
                            "Ожидается " + (forecast.episode?.let { "серия $it" } ?: "новая серия")
                        },
                        style = MaterialTheme.typography.bodyMedium,
                        color = if (forecast.overdue) MaterialTheme.colorScheme.error else accent,
                        maxLines = 1,
                    )
                    Text(
                        listOfNotNull(
                            source,
                            if (forecast.overdue) "ждали " + Schedule.dayText(forecast.at, now) else ReleaseForecast.rhythmText(forecast.pattern),
                        ).joinToString(" · "),
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
            Spacer(Modifier.width(8.dp))
            when {
                forecast == null -> GlassIconButton(Icons.Rounded.PlayArrow, "Смотреть", onPlay, size = 40.dp, highlighted = true)
                forecast.pattern.timeKnown && !forecast.overdue -> Text(
                    "~" + clockTime(item.at),
                    style = MaterialTheme.typography.titleSmall,
                    color = accent,
                    modifier = Modifier.padding(end = 6.dp),
                )
            }
        }
    }
}

/**
 * The big calendar: a month as a grid (Mon–Sun) with the covers of what came out or is expected on each day — an
 * expected one is faded and ringed with the accent. A tap on a day lists it under the grid; the arrows turn the months.
 */
@Composable
private fun MonthCalendar(
    rows: List<ReleaseRow>?,
    sourceName: (Long) -> String?,
    onOpen: (CalendarItem) -> Unit,
    onPlay: (CalendarItem) -> Unit,
    now: Long,
) {
    val bottom = LocalBottomBarPadding.current
    val today = Schedule.startOfDay(now)
    var shift by rememberSaveable { mutableIntStateOf(0) }
    val grid = remember(shift, today) { monthGrid(today, shift) }
    val calendar by produceState<ReleaseCalendar?>(null, rows, grid) {
        value = rows?.let { list ->
            withContext(Dispatchers.Default) {
                ReleaseForecast.calendar(
                    list,
                    now,
                    back = Schedule.daysBetween(grid.first, now),
                    ahead = Schedule.daysBetween(now, grid.last),
                )
            }
        }
    }
    val byDay = remember(calendar) { calendar?.days?.associateBy { it.day }.orEmpty() }
    var selected by rememberSaveable(shift) { mutableLongStateOf(if (shift == 0) today else grid.monthStart) }
    val day = byDay[selected]
    LazyColumn(
        contentPadding = PaddingValues(start = 12.dp, end = 12.dp, top = 4.dp, bottom = bottom + 8.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        item(key = "month") {
            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                GlassIconButton(Icons.AutoMirrored.Rounded.KeyboardArrowLeft, "Прошлый месяц", { shift-- }, size = 40.dp)
                Text(
                    SimpleDateFormat("LLLL yyyy", RU).format(Date(grid.monthStart)).replaceFirstChar { it.titlecase(RU) },
                    style = MaterialTheme.typography.titleMedium,
                    textAlign = TextAlign.Center,
                    modifier = Modifier.weight(1f),
                )
                if (shift != 0) {
                    Text(
                        "Сегодня",
                        style = MaterialTheme.typography.labelLarge,
                        color = Hikari.colors.accent,
                        modifier = Modifier.clip(CircleShape).clickable { shift = 0 }.padding(horizontal = 10.dp, vertical = 8.dp),
                    )
                }
                GlassIconButton(Icons.AutoMirrored.Rounded.KeyboardArrowRight, "Следующий месяц", { shift++ }, size = 40.dp)
            }
        }
        item(key = "weekdays") {
            Row(Modifier.fillMaxWidth()) {
                listOf("Пн", "Вт", "Ср", "Чт", "Пт", "Сб", "Вс").forEach {
                    Text(
                        it,
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        textAlign = TextAlign.Center,
                        modifier = Modifier.weight(1f),
                    )
                }
            }
        }
        item(key = "grid") {
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                grid.days.chunked(7).forEach { week ->
                    Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                        week.forEach { d ->
                            MonthCell(
                                day = d,
                                items = byDay[d]?.items.orEmpty(),
                                inMonth = d >= grid.monthStart && d < grid.monthEnd,
                                today = d == today,
                                selected = d == selected,
                                loading = calendar == null,
                                onClick = { selected = d },
                                modifier = Modifier.weight(1f),
                            )
                        }
                    }
                }
            }
        }
        item(key = "dayTitle") {
            Text(
                Schedule.dayTitle(selected, now),
                style = MaterialTheme.typography.titleSmall,
                color = if (selected == today) Hikari.colors.accent else MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(start = 4.dp, top = 8.dp),
            )
        }
        val items = day?.items.orEmpty()
        if (items.isEmpty() && calendar != null) {
            item(key = "nothing") {
                Text(
                    if (selected < today) "В этот день ничего не вышло" else "В этот день новых серий не ждём",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(start = 4.dp),
                )
            }
        }
        items(items, key = { "m_" + it.key }) { item ->
            CalendarCard(item, sourceName(item.title.entrySource), now, onOpen = { onOpen(item) }, onPlay = { onPlay(item) })
        }
    }
}

/** The days of a month grid: from the Monday on or before the 1st to the Sunday on or after the last day. */
internal data class MonthGrid(val monthStart: Long, val monthEnd: Long, val days: List<Long>) {
    val first: Long get() = days.first()
    val last: Long get() = days.last()
}

/** The grid of the month [shift] months from the one of [today]. */
internal fun monthGrid(today: Long, shift: Int): MonthGrid {
    val cal = java.util.Calendar.getInstance().apply {
        timeInMillis = today
        set(java.util.Calendar.DAY_OF_MONTH, 1)
        add(java.util.Calendar.MONTH, shift)
    }
    val monthStart = Schedule.startOfDay(cal.timeInMillis)
    cal.add(java.util.Calendar.MONTH, 1)
    val monthEnd = Schedule.startOfDay(cal.timeInMillis)
    // Monday-first weeks: how many days the 1st is after Monday.
    val dow = java.util.Calendar.getInstance().apply { timeInMillis = monthStart }.get(java.util.Calendar.DAY_OF_WEEK)
    val lead = (dow + 5) % 7
    val first = Schedule.addDays(monthStart, -lead)
    val count = Schedule.daysBetween(first, monthEnd)
    val total = ((count + 6) / 7) * 7
    return MonthGrid(monthStart, monthEnd, (0 until total).map { Schedule.addDays(first, it) })
}

/**
 * A day of the big calendar: the cover of its first title fills the whole cell, the number over it. An expected
 * episode is darker and framed with the accent; «+2» — more titles that day.
 */
@Composable
private fun MonthCell(
    day: Long,
    items: List<CalendarItem>,
    inMonth: Boolean,
    today: Boolean,
    selected: Boolean,
    loading: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val accent = Hikari.colors.accent
    val shape = RoundedCornerShape(corner(12))
    val label = Schedule.dayTitle(day, day) + (if (items.isNotEmpty()) ", серий: ${items.size}" else "")
    val first = items.firstOrNull()
    val expected = first?.forecast != null
    Box(
        modifier
            .height(80.dp)
            .clip(shape)
            .background(MaterialTheme.colorScheme.surfaceContainer)
            .clickable(onClick = onClick)
            .semantics(mergeDescendants = true) { contentDescription = label }
            .alpha(if (inMonth) 1f else 0.4f),
    ) {
        if (first != null) {
            CoverImage(first.title.cover, first.title.coverSource, Modifier.fillMaxSize())
            // Not out yet: the cover is dimmed.
            if (expected) Box(Modifier.matchParentSize().background(Color.Black.copy(alpha = 0.5f)))
            // A shade under the number keeps it readable on any cover.
            Box(
                Modifier
                    .fillMaxWidth()
                    .height(32.dp)
                    .background(Brush.verticalGradient(listOf(Color.Black.copy(alpha = 0.7f), Color.Transparent))),
            )
        } else if (loading) {
            Box(Modifier.align(Alignment.Center).size(6.dp).clip(CircleShape).background(MaterialTheme.colorScheme.outlineVariant))
        }
        Box(
            Modifier
                .align(Alignment.TopCenter)
                .padding(top = 4.dp)
                .size(24.dp)
                .clip(CircleShape)
                .background(if (today) accent else Color.Transparent),
            contentAlignment = Alignment.Center,
        ) {
            Text(
                SimpleDateFormat("d", RU).format(Date(day)),
                style = MaterialTheme.typography.labelLarge,
                fontWeight = if (today || first != null) FontWeight.Bold else FontWeight.Normal,
                color = when {
                    today -> Hikari.colors.onAccent
                    first != null -> Color.White
                    else -> MaterialTheme.colorScheme.onSurface
                },
            )
        }
        if (items.size > 1) {
            Text(
                "+${items.size - 1}",
                style = MaterialTheme.typography.labelSmall,
                color = Color.White,
                fontWeight = FontWeight.Bold,
                modifier = Modifier
                    .align(Alignment.BottomEnd)
                    .padding(4.dp)
                    .clip(CircleShape)
                    .background(Color.Black.copy(alpha = 0.7f))
                    .padding(horizontal = 5.dp, vertical = 1.dp),
            )
        }
        // The frames go over the cover: the accent — expected, a bright one — the day chosen.
        when {
            selected -> Box(Modifier.matchParentSize().border(2.5.dp, MaterialTheme.colorScheme.onSurface, shape))
            expected -> Box(Modifier.matchParentSize().border(1.5.dp, accent, shape))
        }
    }
}

/** «Вышла серия 7», «Вышли серии 7–8». */
internal fun releasedText(item: CalendarItem): String {
    val numbers = item.released.map { it.episodeNumber }.filter { it >= 0 }.sorted()
    fun n(f: Float) = app.hikari.util.episodeNumberText(f) ?: f.toInt().toString()
    return when {
        numbers.isEmpty() -> if (item.released.size == 1) "Вышла новая серия" else "Вышли новые серии: ${item.released.size}"
        numbers.size == 1 -> "Вышла серия ${n(numbers[0])}"
        else -> "Вышли серии ${n(numbers.first())}–${n(numbers.last())}"
    }
}
