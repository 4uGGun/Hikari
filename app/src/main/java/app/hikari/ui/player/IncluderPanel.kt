package app.hikari.ui.player

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowForward
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Hd
import androidx.compose.material.icons.rounded.Link
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.RecordVoiceOver
import androidx.compose.material.icons.rounded.TravelExplore
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.unit.dp
import app.hikari.data.safeName
import app.hikari.data.safeTitle
import app.hikari.ui.search.SearchField
import app.hikari.ui.source.Listing
import app.hikari.util.episodeNumberText
import app.hikari.util.languageLabel

internal fun LazyListScope.includerLink(env: ControlEnv, open: (PlayerPanel) -> Unit) {
    val pb = env.state.playback ?: return
    if (!env.shortsMode) item(key = "includer") {
        NavSetting("Инклудер", pb.mix?.summary ?: "Видео и озвучка из разных источников", Icons.Rounded.Link) {
            open(PlayerPanel.Includer)
        }
    }
}

private enum class Picker(val title: String) { Main("Инклудер"), Sound("Озвучка"), Picture("Видео") }

@Composable
internal fun IncluderPanel(state: PlayerState, actions: PlayerActions, onClose: () -> Unit) {
    val pb = state.playback
    val local = remember(state.hosters, pb) { state.localChoices() }
    val current = local.firstOrNull { it.original }
    if (pb == null || current == null) {
        SidePanel("Инклудер", onClose) { item { PanelHint("Сначала запустите серию") } }
        return
    }
    DisposableEffect(pb.token) {
        actions.browseIncluder(IncluderRequest.Sources)
        onDispose { actions.browseIncluder(IncluderRequest.Cancel) }
    }
    val mix = pb.mix
    var picker by remember(pb.token) { mutableStateOf(Picker.Main) }
    var browsing by remember(pb.token) { mutableStateOf(false) }
    var sound by remember(pb.token) { mutableStateOf(true) }
    var audio by remember(pb.token) { mutableStateOf(mix?.audio?.choice ?: current) }
    var picture by remember(pb.token) { mutableStateOf(mix?.picture?.choice ?: current) }
    var keep by remember(pb.token) { mutableStateOf(mix?.remember ?: false) }
    val canRemember = audio.canRemember && picture.canRemember
    val browser = state.includerBrowser
    val back: () -> Unit = {
        when {
            browsing && browser.step != IncluderStep.Sources -> actions.browseIncluder(IncluderRequest.Back)
            browsing -> {
                browsing = false
                sound = picker != Picker.Picture
            }
            else -> picker = Picker.Main
        }
    }
    BackHandler(enabled = browsing || picker != Picker.Main, onBack = back)
    val choose: (IncluderChoice) -> Unit = { choice ->
        if (browser.loading && browsing) actions.browseIncluder(IncluderRequest.Cancel)
        if (sound) audio = choice else picture = choice
        browsing = false
        picker = Picker.Main
    }
    if (browsing) {
        IncluderSourcePanel(state, local, sound, { sound = it }, if (sound) audio else picture,
            actions::browseIncluder, choose, back, onClose)
        return
    }

    val search = state.includer
    val options = remember(local, search.options, browser.choices, audio, picture) {
        // Keep the last manually picked episode handy for the other half of the pair.
        val recent = browser.choices.takeIf { audio in it || picture in it }.orEmpty()
        (local + search.options + recent + listOf(audio, picture)).distinct()
    }
    key(picker) {
        SidePanel(picker.title, onClose, onBack = if (picker != Picker.Main) back else null) {
            item {
                val note = state.episodeTitle.takeIf { picker == Picker.Main && it.isNotBlank() }
                    ?: "Поиск по названию, сезоны и серии"
                NavSetting("Выбрать источник", note, Icons.Rounded.TravelExplore) {
                    if (browser.step != IncluderStep.Sources) actions.browseIncluder(IncluderRequest.Sources)
                    sound = picker != Picker.Picture
                    browsing = true
                }
            }
            if (picker == Picker.Main) {
                item {
                    NavSetting("Озвучка", audio.description(true), Icons.Rounded.RecordVoiceOver) {
                        sound = true
                        picker = Picker.Sound
                    }
                    NavSetting("Видео", picture.description(false), Icons.Rounded.Hd) {
                        sound = false
                        picker = Picker.Picture
                    }
                    if (!(audio.original && picture.original) && state.status == null) {
                        Box(Modifier.fillMaxWidth().padding(8.dp), contentAlignment = Alignment.Center) {
                            ActionChip("Смотреть · " + picture.quality, Icons.Rounded.PlayArrow, {
                                actions.applyIncluder(IncluderPair(audio, picture, keep && canRemember))
                                onClose()
                            }, primary = true)
                        }
                    }
                    if (canRemember) {
                        ToggleSetting("Запомнить для следующих серий", null, keep, { keep = it })
                    } else {
                        PanelHint("Номера серий не совпадают или неизвестны. Выбор действует только для этой серии.")
                    }
                    if (mix != null && mix.audio !== mix.picture && audio == mix.audio.choice && picture == mix.picture.choice) {
                        OptionRow(if (actions.syncing) "Подгоняем звук…" else "Подогнать звук заново",
                            false, actions::realign, subtitle = actions.syncStatus, enabled = !actions.syncing)
                    }
                }
                if (mix != null) item {
                    OptionRow("Вернуть исходное видео и звук", false, { actions.applyIncluder(null); onClose() })
                }
            } else {
                streamRows(options, sound, if (sound) audio else picture, choose)
            }
            when {
                search.searching -> item { PanelHint("Ищем серию в других источниках…") }
                !search.searched -> item {
                    OptionRow("Найти серию во всех источниках", false, { actions.findIncluder() })
                }
                else -> {
                    if (search.options.isEmpty()) item { PanelHint("В других источниках серия не найдена") }
                    item {
                        OptionRow("Повторить поиск", false, { actions.findIncluder(true) },
                            subtitle = if (search.failures > 0) "Часть источников не ответила" else null)
                    }
                }
            }
        }
    }
}

private fun IncluderChoice.description(sound: Boolean): String =
    listOfNotNull(if (sound) label else quality, sourceName, manualTitle?.safeTitle(), manualEpisode)
        .distinct().joinToString(" · ")

private fun LazyListScope.streamRows(
    options: List<IncluderChoice>, sound: Boolean, selected: IncluderChoice, onChoose: (IncluderChoice) -> Unit,
) {
    val ordered = options.sortedByDescending { it.height }
    val shown = if (sound) {
        ordered.sortedWith(compareByDescending<IncluderChoice> { it == selected }.thenByDescending { it.original })
            .distinctBy { if (it.torrent) it else listOf(it.sourceId, it.titleUrl, it.manualEpisode, it.dubKey) }
    } else ordered
    items(shown) { choice ->
        val description = listOfNotNull(choice.sourceName, choice.manualEpisode, choice.manualTitle?.safeTitle(),
            if (sound) choice.quality else choice.label.takeIf { it != choice.sourceName },
            if (choice.original) "Исходное" else null).joinToString(" · ")
        OptionRow(if (sound) choice.label else choice.quality, choice == selected, { onChoose(choice) }, subtitle = description)
    }
}

@Composable
private fun IncluderSourcePanel(
    state: PlayerState,
    local: List<IncluderChoice>,
    sound: Boolean,
    onSound: (Boolean) -> Unit,
    selected: IncluderChoice,
    request: (IncluderRequest) -> Unit,
    onChoose: (IncluderChoice) -> Unit,
    onBack: () -> Unit,
    onClose: () -> Unit,
) {
    val browser = state.includerBrowser
    val source = browser.sources.firstOrNull { it.id == browser.sourceId }
    val focus = LocalFocusManager.current
    var sourceFilter by remember { mutableStateOf("") }
    var query by remember(browser.sourceId, browser.listing, browser.query) { mutableStateOf(browser.query) }
    var episodeFilter by remember(browser.title, browser.season) { mutableStateOf("") }
    var showCurrent by remember(browser.sourceId, browser.listing, browser.query) { mutableStateOf(false) }
    val submit: () -> Unit = {
        focus.clearFocus()
        if (query.isNotBlank()) request(IncluderRequest.Search(query.trim()))
    }
    val heading = when (browser.step) {
        IncluderStep.Sources -> "Источники"
        IncluderStep.Titles -> source?.name ?: "Поиск в источнике"
        IncluderStep.Seasons -> "Сезоны"
        IncluderStep.Episodes -> "Серии"
        IncluderStep.Choices -> "Выбор потока"
    }
    // A long season or a paged search should reopen at the same row on Back.
    val sourcesList = rememberLazyListState()
    val titlesList = key(browser.sourceId, browser.listing, browser.query) { rememberLazyListState() }
    val seasonsList = key(browser.title) { rememberLazyListState() }
    val episodesList = key(browser.title, browser.season) { rememberLazyListState() }
    val choicesList = key(browser.episode, sound) { rememberLazyListState() }
    val list = when (browser.step) {
        IncluderStep.Sources -> sourcesList
        IncluderStep.Titles -> titlesList
        IncluderStep.Seasons -> seasonsList
        IncluderStep.Episodes -> episodesList
        IncluderStep.Choices -> choicesList
    }
    val ready = !browser.loading && browser.error == null
    SidePanel(heading, onClose, list, onBack) {
        when (browser.step) {
            IncluderStep.Sources -> {
                if (browser.sources.size > 5) item {
                    SearchField(sourceFilter, { sourceFilter = it }, { focus.clearFocus() }, "Поиск источника")
                }
                val matching = browser.sources.filter { it.name.contains(sourceFilter.trim(), ignoreCase = true) }
                items(matching, key = { it.id }) { src ->
                    val note = listOfNotNull(
                        if (src.id == state.sourceId) "Сейчас смотрите здесь" else null,
                        src.lang.takeIf { it.isNotBlank() }?.let(::languageLabel),
                    ).joinToString(" · ")
                    OptionRow(src.name, false, {
                        focus.clearFocus()
                        request(IncluderRequest.Select(src.id))
                    }, subtitle = note.takeIf { it.isNotBlank() })
                }
                if (ready && matching.isEmpty()) item {
                    PanelHint(if (browser.sources.isEmpty()) "Нет доступных источников. Добавьте их в разделе «Источники»."
                        else "Такого источника нет. Измените запрос.")
                }
            }
            IncluderStep.Titles -> {
                item {
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        SearchField(query, { query = it }, submit, "Название аниме", Modifier.weight(1f))
                        RoundButton(Icons.AutoMirrored.Rounded.ArrowForward, "Найти", submit, enabled = query.isNotBlank())
                    }
                    if (source != null && (source.supportsPopular || source.supportsLatest)) {
                        Row(Modifier.padding(vertical = 6.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            if (source.supportsPopular) GlassChip("Популярное", Icons.Rounded.Check.takeIf { browser.listing == Listing.POPULAR }) {
                                focus.clearFocus()
                                query = ""
                                request(IncluderRequest.Popular)
                            }
                            if (source.supportsLatest) GlassChip("Новое", Icons.Rounded.Check.takeIf { browser.listing == Listing.LATEST }) {
                                focus.clearFocus()
                                query = ""
                                request(IncluderRequest.Latest)
                            }
                        }
                    }
                }
                if (browser.sourceId == state.sourceId && local.isNotEmpty()) {
                    item {
                        OptionRow("Текущая серия", showCurrent, { showCurrent = !showCurrent }, subtitle = state.episodeTitle)
                    }
                    if (showCurrent) {
                        item { StreamRole(sound, onSound) }
                        streamRows(local, sound, selected, onChoose)
                    }
                }
                if (query.trim() != browser.query.trim()) {
                    item { PanelHint(if (query.isBlank()) "Введите название аниме" else "Нажмите «Найти» для поиска по новому запросу") }
                    return@SidePanel
                }
                items(browser.titles) { title ->
                    OptionRow(title.safeTitle().orEmpty(), false, {
                        focus.clearFocus()
                        request(IncluderRequest.Title(title))
                    })
                }
                if (ready && browser.hasNext) item {
                    OptionRow("Показать ещё", false, { request(IncluderRequest.More) })
                }
                if (ready && browser.titles.isEmpty()) item {
                    PanelHint(if (browser.query.isBlank() && browser.listing == Listing.SEARCH) "Введите название аниме"
                        else "Ничего не найдено. Попробуйте другое название.")
                }
            }
            IncluderStep.Seasons -> {
                browser.title?.safeTitle()?.let { item { PanelHint(it) } }
                items(browser.seasons) { season ->
                    OptionRow(season.safeTitle().orEmpty(), false, { request(IncluderRequest.Title(season)) })
                }
                if (ready && browser.seasons.isEmpty()) item { PanelHint("В источнике нет сезонов") }
            }
            IncluderStep.Episodes -> {
                (browser.season ?: browser.title)?.safeTitle()?.let { item { PanelHint(it) } }
                if (browser.episodes.size > 12) item {
                    SearchField(episodeFilter, { episodeFilter = it }, { focus.clearFocus() }, "Номер или название серии")
                }
                val number = state.episode?.episodeNumber?.takeIf { it >= 0f }
                val filter = episodeFilter.trim()
                val visible = browser.episodes.filter { episode ->
                    filter.isEmpty() || episode.safeName().orEmpty().contains(filter, true) ||
                        episodeNumberText(episode.episode_number).orEmpty().contains(filter)
                }
                itemsIndexed(visible) { index, episode ->
                    val label = episodeNumberText(episode.episode_number)
                    val name = episode.safeName()?.takeIf { it.isNotBlank() } ?: "Серия " + (label ?: (index + 1))
                    val note = listOfNotNull(
                        if (episode.episode_number == number) "Номер совпадает" else null,
                        episode.scanlator?.takeIf { it.isNotBlank() },
                    ).joinToString(" · ")
                    OptionRow(name, false, {
                        focus.clearFocus()
                        request(IncluderRequest.Episode(episode))
                    }, subtitle = note.takeIf { it.isNotBlank() }, leading = label)
                }
                if (ready && visible.isEmpty()) item {
                    PanelHint(if (filter.isEmpty()) "В источнике нет серий" else "Ничего не найдено")
                }
            }
            IncluderStep.Choices -> {
                item {
                    PanelHint(listOfNotNull((browser.season ?: browser.title)?.safeTitle(),
                        browser.episode?.safeName()).joinToString(" · "))
                    StreamRole(sound, onSound)
                }
                streamRows(browser.choices, sound, selected, onChoose)
                if (ready && browser.choices.isEmpty()) item { PanelHint("В этой серии нет доступных потоков") }
            }
        }
        if (browser.loading) item { PanelHint("Загружаем…") }
        browser.error?.let { error ->
            item {
                PanelHint(error)
                OptionRow("Повторить", false, { request(IncluderRequest.Retry) })
            }
        }
    }
}

@Composable
private fun StreamRole(sound: Boolean, onSound: (Boolean) -> Unit) {
    Row(Modifier.padding(horizontal = 8.dp, vertical = 6.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        GlassChip("Озвучка", Icons.Rounded.Check.takeIf { sound }) { onSound(true) }
        GlassChip("Видео", Icons.Rounded.Check.takeUnless { sound }) { onSound(false) }
    }
}
