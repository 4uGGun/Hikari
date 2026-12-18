package app.hikari.ui.player

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowRight
import androidx.compose.material.icons.rounded.Public
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.hikari.player.VideoChoices
import app.hikari.torrent.TorrentMeta
import app.hikari.ui.components.DrawableIcon
import app.hikari.ui.theme.corner
import app.hikari.util.plural

/** The two native menus change one track at a time; the other keeps playing from its selected source. */
internal fun LazyListScope.otherSourceLink(
    env: ControlEnv, audio: Boolean, onOpen: (PlayerPanel) -> Unit, onClose: () -> Unit,
) {
    val state = env.state
    val pb = state.playback ?: return
    if (env.shortsMode || (state.episode != null && state.episode.id != pb.episodeId)) return
    val mix = pb.mix
    val selected = (if (audio) mix?.audio else mix?.picture)?.choice
    item(key = "other-source") {
        val active = selected?.takeUnless { it.original }?.let {
            it.sourceName + " · " + if (audio) it.label else it.quality
        }
        NavSetting("Выбрать из другого источника", active, Icons.Rounded.Public) {
            onOpen(if (audio) PlayerPanel.OtherDub else PlayerPanel.OtherQuality)
        }
    }
    if (selected != null && !selected.original) {
        val original = state.localChoices().firstOrNull { it.original }
        if (original != null) item(key = "original-track") {
            OptionRow(if (audio) "Вернуть исходную озвучку" else "Вернуть исходное видео", false, {
                env.actions.applyIncluder(state.includerPair(original, audio))
                onClose()
            }, enabled = state.status == null)
        }
    }
    if (mix != null && mix.audio !== mix.picture) item(key = "align") {
        val actions = env.actions
        val status = actions.syncStatus
        if (status.isNotBlank()) PanelHint(status)
        val generation = actions.audioSyncTrackGeneration
        if (actions.manualAudioSync) {
            OptionRow("Вернуть автоподгонку", false,
                { actions.resetManualAudioOffset(pb.token, generation) },
                enabled = actions.canAdjustAudioSync && state.status == null)
        } else {
            OptionRow(if (actions.syncing) "Подгоняем озвучку…" else "Подогнать озвучку заново",
                false, actions::realign, enabled = !actions.syncing && state.status == null)
        }
        ManualSyncEditor(actions, pb.token, generation, state.status == null)
    }
}

/** The value is an absolute timeline offset: a positive value plays the donor sound earlier. */
private fun syncOffsetLabel(ms: Long): String = when {
    ms > 0 -> "на ${ms} мс раньше"
    ms < 0 -> "на ${-ms} мс позже"
    else -> "без сдвига"
}

@Composable
private fun ManualSyncEditor(actions: PlayerActions, token: Int, generation: Int, ready: Boolean) {
    val applied = actions.appliedAudioOffsetMs
    val manual = actions.manualAudioSync
    val available = ready && actions.canAdjustAudioSync
    var open by remember(token, generation) { mutableStateOf(false) }
    // Never carry an uncommitted adjustment across automatic measurements, episodes or track changes.
    var draft by remember(token, generation, applied, manual) { mutableStateOf(applied) }
    OptionRow("Ручная подгонка", false, {
        draft = applied
        open = !open
    }, subtitle = (if (manual) "Вручную" else "Авто") + " · " + syncOffsetLabel(applied))
    if (!open) return
    if (!available) {
        PanelHint("Подгонка доступна после загрузки на дорожках с перемоткой.")
        return
    }
    Column(Modifier.fillMaxWidth().padding(horizontal = 8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        PanelHint("Если звук запаздывает, выберите «Раньше». Сдвиг изменится только после применения.")
        // Use the same signed convention as the runtime, including for a single 50 ms nudge.
        for (step in listOf(50L, 1_000L)) {
            val label = if (step == 50L) "50 мс" else "1 с"
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                SyncStepButton("Раньше на " + label, Modifier.weight(1f), draft < MANUAL_SYNC_LIMIT_MS) {
                    draft = (draft + step).coerceAtMost(MANUAL_SYNC_LIMIT_MS)
                }
                SyncStepButton("Позже на " + label, Modifier.weight(1f), draft > -MANUAL_SYNC_LIMIT_MS) {
                    draft = (draft - step).coerceAtLeast(-MANUAL_SYNC_LIMIT_MS)
                }
            }
        }
        OptionRow("Применить сдвиг", false, {
            open = false
            actions.applyManualAudioOffset(token, draft, generation)
        }, subtitle = "После применения: " + syncOffsetLabel(draft), enabled = !manual || draft != applied)
    }
}

@Composable
private fun SyncStepButton(text: String, modifier: Modifier, enabled: Boolean, onClick: () -> Unit) {
    Row(modifier.clip(RoundedCornerShape(corner(12))).background(GlassFill)
        .clickable(enabled = enabled, role = Role.Button, onClick = onClick)
        .heightIn(min = 48.dp).padding(horizontal = 4.dp),
        horizontalArrangement = Arrangement.Center, verticalAlignment = Alignment.CenterVertically) {
        Text(text, color = Color.White.copy(alpha = if (enabled) 1f else 0.4f),
            textAlign = TextAlign.Center, style = MaterialTheme.typography.labelLarge)
    }
}

@Composable
internal fun OtherSourcePanel(
    state: PlayerState, actions: PlayerActions, audio: Boolean, onBack: () -> Unit, onClose: () -> Unit,
) {
    val pb = state.playback
    val local = remember(state.hosters, pb, state.sourceId) { state.localChoices() }
    val original = local.firstOrNull { it.original }
    val title = if (audio) PlayerPanel.OtherDub.title else PlayerPanel.OtherQuality.title
    var sourceId by remember(pb?.token, pb?.episodeId, audio) { mutableStateOf<Long?>(null) }
    val back: () -> Unit = { if (sourceId == null) onBack() else sourceId = null }
    BackHandler(onBack = back)
    if (pb == null || original == null || (state.episode != null && state.episode.id != pb.episodeId)) {
        SidePanel(title, onClose, onBack = back) { item { PanelHint("Сначала запустите серию") } }
        return
    }
    val search = state.includer
    LaunchedEffect(pb.episodeId) {
        if (search.shouldSearch(refresh = false)) actions.findIncluder()
    }
    val currentAudio = pb.mix?.audio?.choice ?: original
    val currentPicture = pb.mix?.picture?.choice ?: original
    val id = sourceId
    val options = remember(local, search.options) { (local + search.options).distinct() }
    val bySource = remember(options) { options.groupBy { it.sourceId } }
    val sources = remember(search.sources, bySource, state.sourceId) {
        val known = search.sources.associateBy { it.id }
        val missing = bySource.filterKeys { it !in known }.map { (key, videos) ->
            IncluderSource(key, videos.first().sourceName, loading = false)
        }
        (known.values + missing).sortedBy { source ->
            when {
                source.id == state.sourceId -> 1
                source.id in bySource -> 0
                source.loading -> 2
                else -> 3
            }
        }
    }
    val selectedSource = sources.firstOrNull { it.id == id }
    val available = if (id == null) options else bySource[id].orEmpty()
    val canChoose = state.status == null
    fun choose(choice: IncluderChoice, best: Boolean = false) {
        if (!canChoose) return
        actions.applyIncluder(state.includerPair(choice, audio, best))
        onClose()
    }

    val sourceList = rememberLazyListState()
    key(id) {
        val listState = if (id == null) sourceList else rememberLazyListState()
        SidePanel(selectedSource?.name ?: title, onClose, listState, onBack = back) {
            if (!audio) {
                val best = available.asSequence().filter { it.height > 0 }.maxWithOrNull(
                    compareBy<IncluderChoice> { it.height }
                        .thenBy { it == currentPicture }
                        .thenBy { it.original }
                        .thenBy { it == currentAudio },
                )
                val incomplete = if (id == null) search.searching || state.hosters.any { it.loading }
                    else if (id == state.sourceId) state.hosters.any { it.loading } else selectedSource?.loading == true
                item(key = "best") {
                    OptionRow(
                        "Лучшее качество", best != null && best == currentPicture && pb.mix?.best == true,
                        { best?.let { choose(it, best = true) } },
                        subtitle = when {
                            best != null -> best.quality + (if (incomplete) " · из найденных" else "") + " · " + best.sourceName
                            incomplete -> "Проверяем разрешения…"
                            else -> "Качество не указано"
                        },
                        enabled = canChoose && best != null,
                    )
                }
            }
            if (id != null) {
                val shown = available.sortedWith(compareByDescending<IncluderChoice> { it.height }
                    .thenByDescending { it == currentPicture }.thenByDescending { it == currentAudio })
                    .distinctBy { if (it.torrent) it else it.height }
                items(shown) { choice ->
                    if (choice.torrent) {
                        val video = choice.video
                        // Package IDs are local to a provider. The current source's cache cannot identify another's releases.
                        val cached = if (choice.sourceId == state.sourceId) state.torrentMeta[video.videoUrl] else null
                        val meta = remember(video.videoTitle, video.videoUrl, cached) {
                            cached ?: TorrentMeta.parse(video.videoTitle, video.videoUrl)
                        }
                        TorrentOptionRow(
                            meta = meta, fallbackTitle = choice.sourceName, selected = choice == currentPicture,
                            pictureQuality = choice.quality, enabled = canChoose, onClick = { choose(choice) },
                        )
                    } else {
                        OptionRow(choice.quality, choice == currentPicture, { choose(choice) },
                            subtitle = choice.host.takeIf { it.isNotBlank() }, enabled = canChoose)
                    }
                }
                if (shown.isEmpty()) item {
                    PanelHint(if (search.searching) "Ищем серию…" else selectedSource?.error ?: "Серия не найдена")
                }
                return@SidePanel
            }

            if (search.searching) item(key = "progress") {
                val other = sources.filterNot { it.id == state.sourceId }
                val progress = if (other.isEmpty()) "" else " " + other.count { !it.loading } + " из " + other.size
                PanelHint("Ищем серию в других источниках…" + progress)
            }
            if (audio) {
                // A server or a torrent title is not a studio name. Collapse heights, not providers.
                val dubs = options.mapNotNull { choice -> choice.confirmedDub?.let { it to choice } }
                    .sortedWith(compareByDescending<Pair<String, IncluderChoice>> { it.second == currentAudio }
                        .thenByDescending { it.second.height })
                    .distinctBy { it.second.sourceId to it.first.lowercase() }
                    .groupBy { it.second.sourceId }
                sources.forEach { source ->
                    val tracks = dubs[source.id].orEmpty()
                    if (tracks.isNotEmpty()) {
                        item(key = "dub-source-" + source.id) { DubSourceHeader(source) }
                        items(tracks, key = { (name, _) -> "dub-" + source.id + "-" + name }) { (name, choice) ->
                            OptionRow(name, choice == currentAudio, { choose(choice) }, enabled = canChoose)
                        }
                    }
                }
                if (!search.searching && dubs.keys.none { it != state.sourceId }) item {
                    PanelHint("В других источниках озвучки не найдены")
                }
            } else {
                items(sources, key = { it.id }) { source ->
                    val current = source.id == state.sourceId
                    val row = if (current) source.copy(loading = state.hosters.any { it.loading }) else source
                    QualitySourceRow(row, bySource[source.id].orEmpty(), current) { sourceId = source.id }
                }
            }
            if (!search.searching && search.searched) item(key = "retry") {
                OptionRow("Повторить поиск", false, { actions.findIncluder(true) },
                    subtitle = if (search.failures > 0) "Часть источников не ответила" else null)
            }
        }
    }
}

@Composable
private fun DubSourceHeader(source: IncluderSource) {
    Row(
        Modifier.fillMaxWidth().padding(horizontal = 10.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        DrawableIcon(source.icon, size = 28.dp, fallbackUrl = source.iconUrl)
        Text(source.name, style = MaterialTheme.typography.titleSmall, color = Color.White.copy(alpha = 0.75f),
            maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

@Composable
private fun QualitySourceRow(
    source: IncluderSource, choices: List<IncluderChoice>, original: Boolean, onClick: () -> Unit,
) {
    val ready = choices.isNotEmpty()
    val maxHeight = choices.maxOfOrNull { it.height }?.takeIf { it > 0 }
    val status = when {
        !ready && source.loading -> "Ищем серию…"
        !ready -> source.error ?: "Серия не найдена"
        maxHeight == null -> "Качество не указано"
        original -> "Исходный источник"
        else -> plural(choices.size, "вариант", "варианта", "вариантов")
    }
    Row(
        Modifier.fillMaxWidth().padding(vertical = 3.dp).clip(RoundedCornerShape(corner(16)))
            .background(if (ready) GlassFill else Color.Transparent)
            .clickable(enabled = ready, role = Role.Button, onClick = onClick)
            .padding(horizontal = 10.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        DrawableIcon(source.icon, size = 36.dp, fallbackUrl = source.iconUrl)
        Column(Modifier.weight(1f)) {
            Text(source.name, style = MaterialTheme.typography.titleSmall, color = Color.White, maxLines = 1,
                overflow = TextOverflow.Ellipsis)
            Text(status, style = MaterialTheme.typography.bodySmall, color = Color.White.copy(alpha = 0.65f),
                maxLines = 2, overflow = TextOverflow.Ellipsis)
        }
        if (ready) {
            Text(maxHeight?.let { "до " + VideoChoices.qualityLabel(it) } ?: "Авто",
                style = MaterialTheme.typography.labelLarge, color = Color.White,
                modifier = Modifier.clip(RoundedCornerShape(corner(9))).background(GlassFill)
                    .padding(horizontal = 8.dp, vertical = 5.dp))
        }
        if (source.loading) GradientSpinner(Modifier.size(16.dp).semantics {
            contentDescription = "Загружаем варианты"
        }, stroke = 2.dp)
        else if (ready) Icon(Icons.AutoMirrored.Rounded.KeyboardArrowRight, null,
            tint = Color.White.copy(alpha = 0.75f), modifier = Modifier.size(18.dp))
    }
}
