package app.hikari.ui.player

import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Hd
import androidx.compose.material.icons.rounded.RecordVoiceOver
import androidx.compose.material.icons.rounded.VideoLibrary
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import app.hikari.player.DubOption
import app.hikari.player.QualityPick
import app.hikari.player.VideoChoices
import app.hikari.player.VideoVariant
import app.hikari.util.plural

/** The videos the player has, as «dub × quality». */
fun List<HosterItem>.videoChoices(): VideoChoices =
    // A server that failed is not a dub to wait for; one not asked yet or loading is.
    VideoChoices.of(map { it.name to it.videos }, map { it.videos == null && it.error == null })

/**
 * «Качество» of a source with several dubs: «Лучшее» and every quality of the episode — or, right after a dub was
 * chosen in «Озвучка», all the qualities of that dub. A quality chosen here leaves only the dubs that have it in
 * «Озвучка», and it stays for the next episodes.
 */
@Composable
internal fun QualityPickPanel(
    env: ControlEnv,
    actions: PlayerActions,
    onClose: () -> Unit,
    onOpen: (PlayerPanel) -> Unit,
) {
    LaunchedEffect(Unit) { actions.loadAllHosters() }
    val state = env.state
    val choices = env.choices
    val playing = env.playing
    val dub = choices.dub(playing?.dubKey)
    val pick = state.qualityPick
    // The dub was chosen last: its qualities. Otherwise every quality of every dub.
    val ofDub = dub?.takeIf { state.byDub && state.playback?.mix == null }
    val qualities = choices.qualities(ofDub?.key)

    fun chooseBest() {
        play(actions, choices.target(dub?.key, QualityPick.Best, playing?.height), QualityPick.Best, byDub = false)
        onClose()
    }

    fun choose(height: Int) {
        val p = QualityPick.Height(height)
        // The dub playing now, if it has this quality; else the first dub that has it.
        val target = choices.dubWith(height, dub?.key)
        play(actions, choices.target(target?.key, p, playing?.height), p, byDub = false)
        // The dub had to change: the dubs in this quality are shown right away, any of them can be taken.
        if (state.playback?.mix == null && target != null && target.key != dub?.key && choices.dubsWith(height).size > 1) onOpen(PlayerPanel.Dub) else onClose()
    }

    val picture = state.playback?.mix?.picture?.choice
    val localPicture = picture == null || picture.sourceId == state.sourceId
    val bestSelected = state.playback?.mix?.best ?: (pick == QualityPick.Best)
    SidePanel(PlayerPanel.QualityPick.title, onClose) {
        otherSourceLink(env, audio = false, onOpen, onClose)
        item(key = "for") {
            PanelHint(if (ofDub != null) "Все качества озвучки «${ofDub.name}»" else "Все качества серии — после выбора в «Озвучке» останутся озвучки с этим качеством")
        }
        if (qualities.isEmpty()) {
            item(key = "empty") { PanelHint(if (state.status != null) "Источник ещё ищет видео…" else "Видео не найдены") }
        } else {
            item(key = "best") {
                val best = dub?.best ?: qualities.first()
                OptionRow(
                    title = "Лучшее",
                    subtitle = "Самое высокое" + (dub?.let { " у «${it.name}»" } ?: "") + " · " + VideoChoices.qualityLabel(best),
                    selected = localPicture && bestSelected,
                    onClick = { chooseBest() },
                )
            }
        }
        qualities.forEach { height ->
            item(key = "q$height") {
                val servers = ofDub?.variants?.count { it.height == height } ?: 0
                OptionRow(
                    title = VideoChoices.qualityLabel(height),
                    subtitle = listOfNotNull(
                        VideoChoices.qualityName(height) ?: "Как отдаёт сервер",
                        // Every quality is listed: how many dubs have it.
                        if (ofDub == null) "есть у " + plural(choices.dubsWith(height).size, "озвучки", "озвучек", "озвучек") else null,
                        if (servers > 1) "на ${plural(servers, "сервере", "серверах", "серверах")}" else null,
                    ).joinToString(" · "),
                    selected = localPicture && !bestSelected && (picture?.height ?: playing?.height) == height,
                    onClick = { choose(height) },
                )
            }
        }
        loadingHosters(env, actions)
        item(key = "nav") {
            Spacer(Modifier.height(8.dp))
            NavSetting(
                title = "Озвучка",
                subtitle = state.playback?.mix?.audio?.choice?.label ?: dub?.name ?: plural(choices.dubs.size, "озвучка", "озвучки", "озвучек"),
                icon = Icons.Rounded.RecordVoiceOver,
                onClick = { onOpen(PlayerPanel.Dub) },
            )
            AllVideosLink(onOpen)
        }
        if (state.playback != null && state.playback.mix == null) {
            item(key = "external") {
                OptionRow(
                    title = "Открыть в другом плеере",
                    subtitle = "MX Player, VLC и другие",
                    selected = false,
                    onClick = {
                        onClose()
                        actions.openExternal()
                    },
                )
            }
        }
    }
}

/**
 * «Озвучка» of a source with several dubs: every dub — or, after a quality was chosen in «Качество», only the dubs
 * that have it. A dub starts in the chosen quality (or the one playing now, or its best); «Качество» then lists
 * all the qualities of that dub.
 */
@Composable
internal fun DubPanel(
    env: ControlEnv,
    actions: PlayerActions,
    onClose: () -> Unit,
    onOpen: (PlayerPanel) -> Unit,
) {
    LaunchedEffect(Unit) { actions.loadAllHosters() }
    val state = env.state
    val choices = env.choices
    val playing = env.playing
    val pick = state.qualityPick
    // The quality was chosen last: only the dubs in it. An episode without it lists all.
    val only = (pick as? QualityPick.Height)?.height?.takeIf { !state.byDub && state.playback?.mix == null }
    val inQuality = only?.let(choices::dubsWith).orEmpty()
    val shown = inQuality.ifEmpty { choices.dubs }

    fun choose(dub: DubOption) {
        play(actions, choices.target(dub.key, pick, playing?.height), pick, byDub = true)
        onClose()
    }

    val sound = state.playback?.mix?.audio?.choice
    SidePanel(PlayerPanel.Dub.title, onClose) {
        otherSourceLink(env, audio = true, onOpen, onClose)
        if (only != null) {
            val quality = VideoChoices.qualityLabel(only)
            item(key = "only") {
                PanelHint(if (inQuality.isNotEmpty()) "Озвучки с качеством $quality" else "В этой серии нет $quality — все озвучки")
            }
        }
        if (choices.dubs.isEmpty()) {
            item(key = "empty") { PanelHint(if (state.status != null) "Источник ещё ищет видео…" else "Видео не найдены") }
        }
        shown.forEach { dub ->
            item(key = "d_" + dub.key) {
                OptionRow(
                    title = dub.name,
                    subtitle = dubSubtitle(dub, state),
                    selected = (sound == null || sound.sourceId == state.sourceId) && dub.key == (sound?.dubKey ?: playing?.dubKey),
                    onClick = { choose(dub) },
                )
            }
        }
        loadingHosters(env, actions)
        item(key = "nav") {
            Spacer(Modifier.height(8.dp))
            NavSetting(
                title = "Качество",
                subtitle = state.playback?.mix?.picture?.choice?.quality ?: when (pick) {
                    QualityPick.Best -> "Лучшее" + (playing?.let { " · " + VideoChoices.qualityLabel(it.height) } ?: "")
                    else -> playing?.let { VideoChoices.qualityLabel(it.height) } ?: "Выбрать"
                },
                icon = Icons.Rounded.Hd,
                onClick = { onOpen(PlayerPanel.QualityPick) },
            )
            AllVideosLink(onOpen)
        }
    }
}

private fun play(actions: PlayerActions, target: List<VideoVariant>, pick: QualityPick, byDub: Boolean) {
    if (target.isEmpty()) return
    actions.selectVariants(target.map { it.hoster to it.video }, pick, byDub)
}

private fun qualitiesText(dub: DubOption): String = dub.qualities.joinToString(" · ") { VideoChoices.qualityLabel(it) }

/** «1080p · 720p», and for torrents the best seeders of the group: «… · 125 раздают». */
private fun dubSubtitle(dub: DubOption, state: PlayerState): String {
    val seeders = dub.variants.mapNotNull { v ->
        state.hosters.getOrNull(v.hoster)?.videos?.getOrNull(v.video)?.videoUrl?.let { state.torrentMeta[it]?.seeders }
    }.maxOrNull()
    return qualitiesText(dub) + (seeders?.let { " · " + plural(it, "раздаёт", "раздают", "раздают") } ?: "")
}

/** Servers still loading (their dubs are not listed yet) and the ones that failed, with «повторить». */
private fun LazyListScope.loadingHosters(env: ControlEnv, actions: PlayerActions) {
    val hosters = env.state.hosters
    val loading = hosters.count { it.loading }
    if (loading > 0) {
        item(key = "loading") {
            Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
                GradientSpinner(Modifier.size(16.dp), stroke = 2.dp)
                Spacer(Modifier.width(10.dp))
                Text(
                    "Ещё загружаются серверы: $loading",
                    style = MaterialTheme.typography.bodySmall,
                    color = Color.White.copy(alpha = 0.55f),
                )
            }
        }
    }
    hosters.forEachIndexed { h, hoster ->
        if (hoster.error != null) {
            item(key = "err$h") { HosterHeader(hoster, onRetry = { actions.loadHoster(h) }) }
        }
    }
}

@Composable
private fun AllVideosLink(onOpen: (PlayerPanel) -> Unit) {
    NavSetting(
        title = "Все видео по серверам",
        subtitle = "Выбрать конкретный сервер",
        icon = Icons.Rounded.VideoLibrary,
        onClick = { onOpen(PlayerPanel.Quality) },
    )
}
