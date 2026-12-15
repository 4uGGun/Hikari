package app.hikari.ui.player

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.FolderOpen
import androidx.compose.material.icons.rounded.Public
import androidx.compose.material.icons.rounded.SdStorage
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.hikari.torrent.TorrentMeta
import app.hikari.ui.theme.corner
import app.hikari.util.plural

/** How alive a torrent is by its seeders: green — many, amber — a few, red — almost none. */
internal fun seedersColor(seeders: Int?): Color = when {
    seeders == null -> Color.White.copy(alpha = 0.45f)
    seeders >= 20 -> Color(0xFF4ADE80)
    seeders >= 5 -> Color(0xFFFBBF24)
    else -> Color(0xFFF87171)
}

/** «125 раздают · 12 качают», «…» while the trackers are asked, «нет данных» when none answered. */
internal fun peersText(meta: TorrentMeta): String = when {
    meta.seeders != null -> plural(meta.seeders, "раздаёт", "раздают", "раздают") +
        (meta.leechers?.let { " · " + plural(it, "качает", "качают", "качают") } ?: "")
    !meta.peersChecked -> "раздающие…"
    else -> "раздающих: нет данных"
}

/** Other sources advertise counts in their titles; no tracker lookup is pending for these rows. */
internal fun picturePeersText(meta: TorrentMeta): String =
    "Сиды: ${meta.seeders?.takeIf { it >= 0 } ?: "—"} · Пиры: ${meta.leechers?.takeIf { it >= 0 } ?: "—"}"

internal fun pictureSizeText(meta: TorrentMeta): String =
    meta.sizeBytes?.takeIf { it > 0 }?.let { TorrentMeta.sizeText(it) } ?: "Размер: —"

/**
 * A torrent in the list of videos: its name, then chips — the peers (coloured by how alive it is), the size, the
 * site, the release group and the quality. Its audio tracks are chosen in the player once it plays.
 */
@Composable
internal fun TorrentOptionRow(
    meta: TorrentMeta, fallbackTitle: String, selected: Boolean,
    pictureQuality: String? = null, enabled: Boolean = true, onClick: () -> Unit,
) {
    Row(
        Modifier
            .fillMaxWidth()
            .padding(vertical = 2.dp)
            .clip(RoundedCornerShape(corner(16)))
            .background(if (selected) Color.White.copy(alpha = 0.10f) else Color.Transparent)
            .clickable(enabled = enabled, onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(
                displayName(meta).ifBlank { fallbackTitle },
                style = MaterialTheme.typography.bodyMedium,
                color = Color.White,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            Spacer(Modifier.height(6.dp))
            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                if (pictureQuality != null) {
                    TorrentChip(pictureQuality)
                    PeersChip(meta, picturePeersText(meta))
                    TorrentChip(pictureSizeText(meta), Icons.Rounded.SdStorage)
                    meta.group?.let { TorrentChip(it) }
                } else {
                    PeersChip(meta)
                    meta.sizeBytes?.let { TorrentChip(TorrentMeta.sizeText(it), Icons.Rounded.SdStorage) }
                    // A site named like its group (AniLibria) is said once, by the group.
                    meta.site?.takeIf { site -> !site.equals(meta.group, ignoreCase = true) }?.let { TorrentChip(it, Icons.Rounded.Public) }
                    meta.group?.let { TorrentChip(it) }
                    meta.tags.take(4).forEach { TorrentChip(it) }
                    meta.files?.takeIf { it > 1 }?.let { TorrentChip(plural(it, "файл", "файла", "файлов"), Icons.Rounded.FolderOpen) }
                }
            }
        }
        if (selected) {
            Spacer(Modifier.width(8.dp))
            Box(Modifier.size(24.dp).clip(CircleShape).background(Color.White), contentAlignment = Alignment.Center) {
                Icon(Icons.Rounded.Check, contentDescription = null, tint = Color(0xFF0B0B0C), modifier = Modifier.size(16.dp))
            }
        }
    }
}

/** The name without its «[Group]» in front: the group has its own chip. */
internal fun displayName(meta: TorrentMeta): String =
    if (meta.group == null) meta.name else meta.name.replace(Regex("""^\s*\[[^\]]+]\s*"""), "").ifBlank { meta.name }

@Composable
private fun PeersChip(meta: TorrentMeta, text: String = peersText(meta)) {
    val color = seedersColor(meta.seeders)
    Row(
        Modifier
            .height(24.dp)
            .clip(CircleShape)
            .background(color.copy(alpha = 0.16f))
            .padding(horizontal = 8.dp)
            .semantics(mergeDescendants = true) { contentDescription = text },
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.size(7.dp).clip(CircleShape).background(color))
        Spacer(Modifier.width(6.dp))
        Text(text, style = MaterialTheme.typography.labelMedium, color = color, fontWeight = FontWeight.SemiBold, maxLines = 1)
    }
}

@Composable
private fun TorrentChip(text: String, icon: ImageVector? = null, tint: Color = Color.White.copy(alpha = 0.85f)) {
    Row(
        Modifier
            .height(24.dp)
            .clip(CircleShape)
            .background(Color.White.copy(alpha = 0.09f))
            .padding(horizontal = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (icon != null) {
            Icon(icon, contentDescription = null, tint = tint, modifier = Modifier.size(13.dp))
            Spacer(Modifier.width(4.dp))
        }
        Text(text, style = MaterialTheme.typography.labelMedium, color = tint, maxLines = 1)
    }
}
