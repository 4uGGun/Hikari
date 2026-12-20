package app.hikari.ui.home

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Block
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.ExpandLess
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.RangeSlider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.unit.dp
import app.hikari.catalog.CatalogFilter
import app.hikari.catalog.CatalogGenre
import app.hikari.catalog.CatalogGenres
import app.hikari.catalog.CatalogOptions
import app.hikari.catalog.CatalogOrder
import app.hikari.catalog.CatalogStudios
import app.hikari.catalog.CatalogYears
import app.hikari.catalog.seasonOptions
import app.hikari.data.LibraryKeys
import app.hikari.data.db.CategoryEntity
import app.hikari.ui.components.Pill
import app.hikari.ui.components.PrimaryButton
import app.hikari.ui.components.SoftButton
import app.hikari.ui.search.SearchField
import app.hikari.ui.theme.Hikari
import kotlin.math.roundToInt

/** Filters of the home feed — the ones of Shikimori. Applied with «Показать». */
@Composable
internal fun CatalogFilterSheet(
    filter: CatalogFilter,
    onApply: (CatalogFilter) -> Unit,
    onDismiss: () -> Unit,
    adult: Boolean = false,
    lists: List<CategoryEntity> = emptyList(),
) {
    var draft by remember(filter) { mutableStateOf(filter) }
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        containerColor = MaterialTheme.colorScheme.surfaceContainer,
    ) {
        CatalogFilterContent(
            filter = draft,
            onChange = { draft = it },
            onReset = { draft = draft.withoutSheetFilters() },
            onApply = { onApply(draft) },
            adult = adult,
            lists = lists,
        )
    }
}

/** Limits already enforced by the embedding feed, without changing Home's filter controls. */
internal data class CatalogFilterConstraints(
    val selectionDescription: String,
    val allowedStatuses: Set<String>,
    val minScore: Int? = null,
    val allowSortOverride: Boolean = false,
    val excludedKinds: Set<String> = emptySet(),
)

@Composable
internal fun CatalogFilterContent(
    filter: CatalogFilter,
    onChange: (CatalogFilter) -> Unit,
    onReset: () -> Unit,
    onApply: () -> Unit,
    modifier: Modifier = Modifier,
    adult: Boolean = false,
    scroll: Boolean = true,
    /** The lists of «Избранное» for «Моя библиотека». */
    lists: List<CategoryEntity> = emptyList(),
    constraints: CatalogFilterConstraints? = null,
) {
    val seasons = remember { seasonOptions() }
    val maxYear = remember { CatalogYears.max() }
    Column(modifier.navigationBarsPadding()) {
        Row(Modifier.padding(horizontal = 20.dp), verticalAlignment = Alignment.CenterVertically) {
            Text("Подборка и фильтры", style = MaterialTheme.typography.titleLarge, modifier = Modifier.weight(1f))
            if (filter.activeCount > 0) {
                Text(
                    "Выбрано: ${filter.activeCount}",
                    style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
        Column(
            Modifier
                .weight(1f, fill = false)
                .then(if (scroll) Modifier.verticalScroll(rememberScrollState()) else Modifier)
                .padding(horizontal = 20.dp),
        ) {
            if (constraints == null) {
                FilterGroup("Подборка") {
                    app.hikari.catalog.CatalogListing.entries.forEach { listing ->
                        Pill(listing.title, selected = filter.listing == listing, onClick = { onChange(filter.copy(listing = listing)) })
                    }
                }
            } else {
                Text(
                    constraints.selectionDescription,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(vertical = 10.dp),
                )
            }
            if (constraints == null || constraints.allowSortOverride) {
                FilterGroup("Сортировка") {
                    CatalogOrder.entries.forEach { order ->
                        Pill(order.title, selected = filter.order == order, onClick = { onChange(filter.copy(order = order)) })
                    }
                }
            }
            val statuses = CatalogOptions.STATUSES.filter { constraints == null || it.value in constraints.allowedStatuses }
            if (statuses.isNotEmpty()) FilterGroup("Статус") {
                statuses.forEach { o ->
                    CheckPill(o.title, o.value in filter.statuses) { onChange(filter.copy(statuses = filter.statuses.toggle(o.value))) }
                }
            }
            FilterGroup("Тип") {
                val kinds = if (filter.standaloneMovie) emptySet() else filter.allKinds
                // Any other kind and «Одиночный фильм» do not go together: picking one drops the other.
                fun set(value: Set<String>) =
                    onChange(filter.copy(kind = app.hikari.catalog.CatalogKind.ALL, kinds = value, standaloneMovie = false))
                CatalogOptions.KINDS.filterNot { it.value in constraints?.excludedKinds.orEmpty() }.forEach { o ->
                    CheckPill(o.title, o.value in kinds) {
                        // «TV-сериал» covers its short, average and long ones.
                        val lengths = CatalogOptions.TV_LENGTHS.map { it.value }.toSet()
                        set(if (o.value == "tv") kinds.toggle("tv") - lengths else kinds.toggle(o.value))
                    }
                    if (o.value == "tv") {
                        CatalogOptions.TV_LENGTHS.forEach { l ->
                            CheckPill("TV · ${l.title.lowercase()}", l.value in kinds) { set(kinds.toggle(l.value) - "tv") }
                        }
                    }
                    if (o.value == "movie") {
                        CheckPill(STANDALONE_MOVIE, filter.standaloneMovie) {
                            onChange(
                                filter.copy(
                                    kind = app.hikari.catalog.CatalogKind.ALL,
                                    kinds = emptySet(),
                                    standaloneMovie = !filter.standaloneMovie,
                                ),
                            )
                        }
                    }
                }
            }
            if (filter.standaloneMovie) {
                Text(
                    "Фильмы, у которых во всей франшизе нет сериала: не фильм по сериалу, а фильм сам по себе. " +
                        "OVA, спешлы и другие фильмы рядом с ним могут быть.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(top = 8.dp),
                )
            }
            LibraryGroup(filter, lists, onChange)

            FilterTitle("Сезон и год")
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Pill("Любой", selected = filter.season == null && !filter.hasYears, onClick = {
                    onChange(filter.copy(season = null, yearFrom = null, yearTo = null, quarters = emptySet()))
                })
                seasons.forEach { s ->
                    val selected = filter.season == s.value && !filter.hasYears
                    Pill(s.title, selected = selected, onClick = {
                        onChange(filter.copy(season = if (selected) null else s.value, yearFrom = null, yearTo = null, quarters = emptySet()))
                    })
                }
            }
            Spacer(Modifier.height(14.dp))
            val from = filter.yearFrom ?: CatalogYears.MIN
            val to = filter.yearTo ?: maxYear
            StepRangeSlider(
                label = "Период",
                value = yearsText(filter.yearFrom, filter.yearTo, maxYear),
                steps = (CatalogYears.MIN..maxYear).toList(),
                from = from,
                to = to,
                onChange = { a, b ->
                    val single = a == b
                    onChange(
                        filter.copy(
                            season = null,
                            yearFrom = a.takeIf { it != CatalogYears.MIN || single },
                            yearTo = b.takeIf { it != maxYear || single },
                            quarters = if (single) filter.quarters else emptySet(),
                        ),
                    )
                },
            )
            if (filter.hasYears && filter.yearFrom != null && filter.yearFrom == filter.yearTo) {
                Spacer(Modifier.height(4.dp))
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    CatalogOptions.QUARTERS.forEach { q ->
                        CheckPill("${q.title} ${filter.yearFrom}", q.value in filter.quarters) {
                            onChange(filter.copy(quarters = filter.quarters.toggle(q.value)))
                        }
                    }
                }
            }

            FilterGroup("Оценка") {
                val floor = constraints?.minScore
                val selected = filter.minScore?.takeIf { floor == null || it > floor }
                Pill(if (floor == null) "Любая" else "От $floor по режиму", selected = selected == null,
                    onClick = { onChange(filter.copy(minScore = null)) })
                CatalogOptions.SCORES.filter { floor == null || it > floor }.forEach { s ->
                    Pill("★ $s+", selected = selected == s, onClick = { onChange(filter.copy(minScore = if (selected == s) null else s)) })
                }
            }

            FilterTitle("Серии")
            val durations = CatalogOptions.DURATION_STEPS
            StepRangeSlider(
                label = "Длительность серии",
                value = rangeText(filter.durationFrom, filter.durationTo, "мин") ?: "любая",
                steps = durations,
                from = filter.durationFrom ?: durations.first(),
                to = filter.durationTo ?: durations.last(),
                lastIsOpen = true,
                onChange = { a, b ->
                    onChange(filter.copy(durationFrom = a.takeIf { it != durations.first() }, durationTo = b.takeIf { it != durations.last() }))
                },
            )
            val counts = CatalogOptions.EPISODE_STEPS
            StepRangeSlider(
                label = "Количество серий",
                value = rangeText(filter.episodesFrom, filter.episodesTo, "эп.") ?: "любое",
                steps = counts,
                from = filter.episodesFrom ?: counts.first(),
                to = filter.episodesTo ?: counts.last(),
                lastIsOpen = true,
                onChange = { a, b ->
                    onChange(filter.copy(episodesFrom = a.takeIf { it != counts.first() }, episodesTo = b.takeIf { it != counts.last() }))
                },
            )

            FilterGroup("Возрастной рейтинг") {
                CatalogOptions.RATINGS.forEach { o ->
                    CheckPill(o.title, o.value in filter.ratings) { onChange(filter.copy(ratings = filter.ratings.toggle(o.value))) }
                }
            }
            FilterGroup("Аудитория") {
                Pill("Любая", selected = filter.demographic == null, onClick = { onChange(filter.copy(demographic = null)) })
                CatalogGenres.demographics.forEach { g ->
                    Pill(g.title, selected = filter.demographic == g.id, onClick = {
                        onChange(filter.copy(demographic = if (filter.demographic == g.id) null else g.id))
                    })
                }
            }
            GenreGroup(
                title = "Жанры",
                genres = CatalogGenres.genres + if (adult) CatalogGenres.adult else emptyList(),
                filter = filter,
                onChange = onChange,
                collapsedCount = Int.MAX_VALUE,
            )
            GenreGroup(title = "Темы", genres = CatalogGenres.themes, filter = filter, onChange = onChange, collapsedCount = 14)
            FilterGroup("Первоисточник") {
                CatalogOptions.ORIGINS.forEach { o ->
                    CheckPill(o.title, o.value in filter.origins) { onChange(filter.copy(origins = filter.origins.toggle(o.value))) }
                }
            }
            StudioGroup(filter, onChange)
            Spacer(Modifier.height(8.dp))
        }
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            SoftButton("Сбросить", onReset, height = 48.dp)
            Spacer(Modifier.width(10.dp))
            PrimaryButton("Показать", onApply, height = 48.dp, modifier = Modifier.weight(1f))
        }
    }
}

/** «Любой год», «2014–2016», «2016», «до 1960–1990». */
internal fun yearsText(from: Int?, to: Int?, maxYear: Int): String {
    if (from == null && to == null) return "любой"
    val a = from?.toString() ?: "до ${CatalogYears.MIN}"
    val b = to ?: maxYear
    return if (from != null && from == b) "$from" else "$a–$b"
}

private fun <T> Set<T>.toggle(value: T): Set<T> = if (value in this) this - value else this + value

/** Genres or themes: a tap — must have, one more — must not have, one more — either. */
@Composable
private fun GenreGroup(
    title: String,
    genres: List<CatalogGenre>,
    filter: CatalogFilter,
    onChange: (CatalogFilter) -> Unit,
    collapsedCount: Int,
) {
    var expanded by rememberSaveable(title) { mutableStateOf(false) }
    val picked = genres.filter { it.id in filter.genres || it.id in filter.excludedGenres }
    val shown = if (expanded || genres.size <= collapsedCount) genres else (genres.take(collapsedCount) + picked).distinct()
    FilterTitle(title, hint = "Нажмите ещё раз, чтобы исключить")
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        shown.forEach { g ->
            val state = when (g.id) {
                in filter.genres -> TriState.ON
                in filter.excludedGenres -> TriState.EXCLUDED
                else -> TriState.OFF
            }
            TriPill(g.title, state) {
                onChange(
                    when (state) {
                        TriState.OFF -> filter.copy(genres = filter.genres + g.id)
                        TriState.ON -> filter.copy(genres = filter.genres - g.id, excludedGenres = filter.excludedGenres + g.id)
                        TriState.EXCLUDED -> filter.copy(excludedGenres = filter.excludedGenres - g.id)
                    },
                )
            }
        }
        if (genres.size > collapsedCount) {
            Pill(
                if (expanded) "Свернуть" else "Ещё ${genres.size - shown.size}",
                selected = false,
                onClick = { expanded = !expanded },
                icon = if (expanded) Icons.Rounded.ExpandLess else Icons.Rounded.ExpandMore,
            )
        }
    }
}

/**
 * «Моя библиотека»: «В избранном», «Начатые» and every list of «Избранное». A tap — only the titles in it (several
 * picked — in any of them), one more — not in it («нет в Просмотрено»), one more — either.
 */
@Composable
private fun LibraryGroup(filter: CatalogFilter, lists: List<CategoryEntity>, onChange: (CatalogFilter) -> Unit) {
    FilterTitle("Моя библиотека", hint = "Нажмите ещё раз, чтобы исключить")
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        libraryOptions(lists).forEach { (key, title) ->
            val state = when (key) {
                in filter.libraryIn -> TriState.ON
                in filter.libraryOut -> TriState.EXCLUDED
                else -> TriState.OFF
            }
            TriPill(title, state) {
                onChange(
                    when (state) {
                        TriState.OFF -> filter.copy(libraryIn = filter.libraryIn + key)
                        TriState.ON -> filter.copy(libraryIn = filter.libraryIn - key, libraryOut = filter.libraryOut + key)
                        TriState.EXCLUDED -> filter.copy(libraryOut = filter.libraryOut - key)
                    },
                )
            }
        }
    }
}

/** The pills of «Моя библиотека» in order: key → title. */
internal fun libraryOptions(lists: List<CategoryEntity>): List<Pair<Long, String>> =
    listOf(LibraryKeys.FAVORITES to "В избранном", LibraryKeys.STARTED to "Начатые") + lists.map { it.id to it.name }

internal const val STANDALONE_MOVIE = "Одиночный фильм"

/** One studio: Shikimori shows titles made by all the listed studios together, so more than one gives nothing. */
@Composable
private fun StudioGroup(filter: CatalogFilter, onChange: (CatalogFilter) -> Unit) {
    var query by rememberSaveable { mutableStateOf("") }
    FilterTitle("Студия")
    SearchField(query, { query = it }, onSearch = {}, placeholder = "Название студии")
    Spacer(Modifier.height(10.dp))
    val found = remember(query) { CatalogStudios.search(query).take(if (query.isBlank()) 18 else 40) }
    val selected = filter.studio
    val list = (listOfNotNull(selected) + found).distinctBy { it.id }
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Pill("Любая", selected = selected == null, onClick = { onChange(filter.copy(studio = null)) })
        list.forEach { s ->
            val on = selected?.id == s.id
            CheckPill(s.name, on) { onChange(filter.copy(studio = if (on) null else s)) }
        }
        if (found.isEmpty()) {
            Text(
                "Такой студии нет среди известных",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(vertical = 8.dp),
            )
        }
    }
}

/** A range over fixed [steps]; with [lastIsOpen] the last step reads «N+». */
@Composable
private fun StepRangeSlider(
    label: String,
    value: String,
    steps: List<Int>,
    from: Int,
    to: Int,
    onChange: (Int, Int) -> Unit,
    lastIsOpen: Boolean = false,
) {
    val colors = Hikari.colors
    fun index(v: Int) = steps.indexOfFirst { it >= v }.let { if (it < 0) steps.lastIndex else it }
    Column(Modifier.fillMaxWidth()) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(label, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f))
            Text(value, style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.SemiBold)
        }
        RangeSlider(
            value = index(from).toFloat()..index(to).toFloat(),
            onValueChange = { r ->
                val a = r.start.roundToInt().coerceIn(0, steps.lastIndex)
                val b = r.endInclusive.roundToInt().coerceIn(a, steps.lastIndex)
                if (steps[a] != from || steps[b] != to) onChange(steps[a], steps[b])
            },
            valueRange = 0f..steps.lastIndex.toFloat(),
            steps = (steps.size - 2).coerceAtLeast(0),
            colors = SliderDefaults.colors(
                thumbColor = colors.cta,
                activeTrackColor = colors.cta,
                inactiveTrackColor = MaterialTheme.colorScheme.surfaceContainerHighest,
                activeTickColor = Color.Transparent,
                inactiveTickColor = Color.Transparent,
            ),
        )
        Row {
            val first = steps.first().toString()
            val last = steps.last().toString() + if (lastIsOpen) "+" else ""
            Text(first, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.weight(1f))
            Text(last, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Spacer(Modifier.height(6.dp))
    }
}

private enum class TriState { OFF, ON, EXCLUDED }

@Composable
private fun CheckPill(text: String, selected: Boolean, onClick: () -> Unit) =
    Pill(text, selected = selected, onClick = onClick, icon = if (selected) Icons.Rounded.Check else null)

/** A pill that can also be «not this»: crossed out on the error colours. */
@Composable
private fun TriPill(text: String, state: TriState, onClick: () -> Unit) {
    if (state != TriState.EXCLUDED) {
        CheckPill(text, state == TriState.ON, onClick)
        return
    }
    val content = MaterialTheme.colorScheme.onErrorContainer
    PillShape(MaterialTheme.colorScheme.errorContainer, onClick) {
        Icon(Icons.Rounded.Block, null, modifier = Modifier.size(16.dp), tint = content)
        Spacer(Modifier.width(6.dp))
        Text(
            text,
            style = MaterialTheme.typography.labelLarge,
            color = content,
            fontWeight = FontWeight.SemiBold,
            textDecoration = TextDecoration.LineThrough,
            maxLines = 1,
        )
    }
}

@Composable
private fun PillShape(background: Color, onClick: () -> Unit, content: @Composable () -> Unit) {
    Row(
        Modifier
            .height(36.dp)
            .clip(CircleShape)
            .background(background)
            .clickable(onClick = onClick)
            .padding(horizontal = 14.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) { content() }
}

@Composable
private fun FilterTitle(title: String, hint: String? = null) {
    Row(Modifier.padding(top = 18.dp, bottom = 10.dp), verticalAlignment = Alignment.Bottom) {
        Text(title, style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        if (hint != null) {
            Spacer(Modifier.width(8.dp))
            Text(
                hint,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.7f),
            )
        }
    }
}

@Composable
private fun FilterGroup(title: String, content: @Composable () -> Unit) {
    FilterTitle(title)
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        content()
    }
}
