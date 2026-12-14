package app.hikari.ui.player

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Hd
import androidx.compose.material.icons.rounded.Link
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.RecordVoiceOver
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp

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
    LaunchedEffect(pb.episodeId) { actions.findIncluder() }
    val mix = pb.mix
    var picker by remember(pb.token) { mutableStateOf(Picker.Main) }
    var audio by remember(pb.token) { mutableStateOf(mix?.audio?.choice ?: current) }
    var picture by remember(pb.token) { mutableStateOf(mix?.picture?.choice ?: current) }
    var keep by remember(pb.token) { mutableStateOf(mix?.remember ?: false) }
    val search = state.includer
    val options = remember(local, search.options, mix) {
        (local + search.options + listOfNotNull(mix?.audio?.choice, mix?.picture?.choice)).distinct()
            .sortedByDescending { it.height }
    }
    val back = { picker = Picker.Main }
    BackHandler(enabled = picker != Picker.Main, onBack = back)
    key(picker) {
        SidePanel(picker.title, onClose, onBack = if (picker != Picker.Main) back else null) {
            item { PanelHint(state.episodeTitle) }
            if (picker == Picker.Main) {
                item {
                    NavSetting("Озвучка", listOf(audio.label, audio.sourceName).distinct().joinToString(" · "), Icons.Rounded.RecordVoiceOver) {
                        picker = Picker.Sound
                    }
                    NavSetting("Видео", picture.quality + " · " + picture.sourceName, Icons.Rounded.Hd) {
                        picker = Picker.Picture
                    }
                    ToggleSetting("Запомнить для следующих серий", null, keep, { keep = it })
                    if (mix != null && mix.audio !== mix.picture && audio == mix.audio.choice && picture == mix.picture.choice) {
                        OptionRow(if (actions.syncing) "Подгоняем звук…" else "Подогнать звук заново",
                            false, actions::realign, subtitle = actions.syncStatus, enabled = !actions.syncing)
                    }
                }
                if (!(audio.original && picture.original) && state.status == null) item {
                    Box(Modifier.fillMaxWidth().padding(8.dp), contentAlignment = Alignment.Center) {
                        ActionChip("Смотреть · " + picture.quality, Icons.Rounded.PlayArrow, {
                            actions.applyIncluder(IncluderPair(audio, picture, keep))
                            onClose()
                        }, primary = true)
                    }
                }
                if (mix != null) item {
                    OptionRow("Вернуть исходное видео и звук", false, { actions.applyIncluder(null); onClose() })
                }
            } else {
                val sound = picker == Picker.Sound
                val selected = if (sound) audio else picture
                val shown = if (sound) options.sortedWith(compareByDescending<IncluderChoice> { it == selected }.thenByDescending { it.original })
                    .distinctBy { if (it.torrent) it else Triple(it.sourceId, it.titleUrl, it.dubKey) } else options
                shown.forEach { choice ->
                    item {
                        val description = listOfNotNull(choice.sourceName,
                            if (sound) choice.quality else choice.label.takeIf { it != choice.sourceName },
                            if (choice.original) "Исходное" else null).joinToString(" · ")
                        OptionRow(if (sound) choice.label else choice.quality, choice == selected, {
                            if (sound) audio = choice else picture = choice
                            back()
                        }, subtitle = description)
                    }
                }
            }
            if (search.searching) item { PanelHint("Ищем серию в других источниках…") }
            else if (search.searched) {
                if (search.options.isEmpty()) item { PanelHint("В других источниках серия не найдена") }
                if (search.failures > 0 || search.options.isEmpty() || picker != Picker.Main) item {
                    OptionRow("Повторить поиск", false, { actions.findIncluder(true) },
                        subtitle = if (search.failures > 0) "Часть источников не ответила" else null)
                }
            }
        }
    }
}
