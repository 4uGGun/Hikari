package app.hikari.ui.details

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.foundation.indication
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.material3.ripple
import app.hikari.catalog.CatalogAnime
import app.hikari.catalog.Franchise
import app.hikari.catalog.RelatedAnime
import app.hikari.catalog.Shikimori
import app.hikari.data.RelatedCards
import app.hikari.ui.components.PosterCard
import app.hikari.ui.theme.shelfWidth
import app.hikari.ui.components.CoverImage
import app.hikari.ui.theme.Hikari
import app.hikari.ui.theme.corner
import app.hikari.data.HistoryTitle
import app.hikari.data.db.AnimeCategoryEntity
import app.hikari.data.db.CategoryEntity

/** A title of «Связанные» with what the user did with it. */
data class RelatedTitle(
    val item: RelatedAnime,
    /** Watched to the end (or in «Просмотрено»). */
    val watched: Boolean = false,
    /** «3 из 12», «Запланировано»; null when the user has not touched it. */
    val mark: String? = null,
) {
    val key: Long get() = item.anime.id
}

/**
 * Marks the titles of the franchise: [localIds] — the local Shikimori entry of each (by Shikimori id), [history] — the
 * watch history by titles, [links] and [lists] — the lists of «Избранное».
 */
internal fun markRelated(
    items: List<RelatedAnime>,
    localIds: Map<Long, Long>,
    history: List<HistoryTitle>,
    links: List<AnimeCategoryEntity>,
    lists: List<CategoryEntity>,
): List<RelatedTitle> {
    val byOwner = history.associateBy { it.ownerId }
    val listOf = links.associate { it.animeId to it.categoryId }
    val listById = lists.associateBy { it.id }
    return items.map { item ->
        val local = localIds[item.anime.id]
        val seen = local?.let { byOwner[it] }
        val list = local?.let { listOf[it] }?.let { listById[it] }
        val total = maxOf(item.anime.episodes, seen?.total ?: 0)
        val watched = list?.status == "completed" || (seen != null && total > 0 && seen.seen >= total)
        val mark = when {
            watched -> "Просмотрено"
            seen != null && seen.seen > 0 -> if (total > 0) "${seen.seen} из $total" else "Просмотрено ${seen.seen}"
            list != null -> list.name
            else -> null
        }
        RelatedTitle(item, watched, mark)
    }
}

/** «Связанные» of the anime page: the franchise in watching order, the open title marked, the watched ones ticked. */
@androidx.compose.runtime.Composable
internal fun RelatedRow(
    titles: List<RelatedTitle>,
    cards: RelatedCards,
    onOpen: (RelatedTitle) -> Unit,
    onChooseList: ((CatalogAnime) -> Unit)? = null,
) {
    val current = titles.indexOfFirst { it.item.current }
    val listState = androidx.compose.foundation.lazy.rememberLazyListState(initialFirstVisibleItemIndex = (current - 1).coerceAtLeast(0))
    val watched = titles.count { it.watched }
    Column(Modifier.fillMaxWidth().padding(top = 20.dp)) {
        Text("Связанные", style = MaterialTheme.typography.titleLarge, modifier = Modifier.padding(horizontal = 16.dp))
        Text(
            "По порядку выхода" + if (watched > 0) " · просмотрено $watched из ${titles.size}" else "",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(start = 16.dp, end = 16.dp, top = 2.dp, bottom = 10.dp),
        )
        LazyRow(
            state = listState,
            contentPadding = PaddingValues(horizontal = 16.dp),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            itemsIndexed(titles, key = { _, t -> t.key }) { i, t ->
                val badge = Franchise.badge(t.item, before = current >= 0 && i < current)
                val open = { if (!t.item.current) onOpen(t) }
                val hold = onChooseList?.let { choose -> { choose(t.item.anime) } }
                when (cards) {
                    RelatedCards.OWN -> RelatedCard(t, badge, onClick = open, onLongClick = hold)
                    // Like the posters of «Главная»: the shape, the corners and the captions of «Сетка и карточки».
                    RelatedCards.HOME -> PosterCard(
                        title = t.item.anime.title,
                        cover = t.item.anime.poster ?: t.item.anime.posterLarge,
                        sourceId = Shikimori.SOURCE_ID,
                        onClick = open,
                        onLongClick = hold,
                        modifier = Modifier.width(shelfWidth(112)),
                        badge = if (t.watched && !t.item.current) "✓ $badge" else badge,
                        subtitle = t.mark ?: t.item.anime.year?.toString(),
                    )
                }
            }
        }
    }
}

/**
 * A card of «Свои карточки»: the poster with what the title is (sequel, OVA, film) and a tick when it is watched,
 * the name and the progress under it. Only the poster lights up under the finger: the text is not cut by its corners.
 */
@androidx.compose.runtime.Composable
private fun RelatedCard(t: RelatedTitle, badge: String, onClick: () -> Unit, onLongClick: (() -> Unit)? = null) {
    val anime = t.item.anime
    val accent = Hikari.colors.accent
    val shape = RoundedCornerShape(corner(14))
    val interaction = androidx.compose.runtime.remember { MutableInteractionSource() }
    Column(
        Modifier
            .width(112.dp)
            .then(
                if (onLongClick == null) Modifier.clickable(interactionSource = interaction, indication = null, onClick = onClick)
                else Modifier.combinedClickable(interactionSource = interaction, indication = null, onClick = onClick, onLongClick = onLongClick),
            )
            .semantics(mergeDescendants = true) {},
    ) {
        Box(
            Modifier
                .fillMaxWidth()
                .aspectRatio(0.7f)
                .clip(shape)
                .then(if (t.item.current) Modifier.border(2.dp, accent, shape) else Modifier)
                .indication(interaction, ripple()),
        ) {
            CoverImage(anime.poster ?: anime.posterLarge, Shikimori.SOURCE_ID, Modifier.fillMaxSize())
            if (t.watched) Box(Modifier.fillMaxSize().background(Color.Black.copy(alpha = 0.35f)))
            // What the title is: «Сейчас», «Приквел», «Сиквел», «OVA», «Фильм»…
            Text(
                badge,
                style = MaterialTheme.typography.labelMedium,
                fontWeight = FontWeight.SemiBold,
                color = Color.White,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier
                    .padding(6.dp)
                    .clip(CircleShape)
                    .background(if (t.item.current) accent else Color.Black.copy(alpha = 0.6f))
                    .padding(horizontal = 8.dp, vertical = 2.dp),
            )
            if (t.watched) {
                Box(
                    Modifier.align(Alignment.BottomEnd).padding(6.dp).size(22.dp).clip(CircleShape).background(accent),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(Icons.Rounded.Check, "Просмотрено", tint = Color.White, modifier = Modifier.size(15.dp))
                }
            }
        }
        Text(
            anime.title,
            style = MaterialTheme.typography.labelLarge,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(top = 6.dp),
        )
        listOfNotNull(anime.year?.toString(), anime.episodes.takeIf { it > 0 }?.let { "$it эп." }).joinToString(" · ").takeIf { it.isNotEmpty() }?.let {
            Text(it, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1)
        }
        t.mark?.let {
            Text(it, style = MaterialTheme.typography.labelSmall, color = accent, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }
}

/** What a title of «Похожие» shows on its poster: its score on Shikimori, else what it is (TV, film, OVA). */
internal fun similarBadge(anime: app.hikari.catalog.CatalogAnime): String =
    if (anime.score > 0) "★ " + String.format(java.util.Locale.US, "%.1f", anime.score)
    else Franchise.badge(RelatedAnime(anime), before = false)

/**
 * «Похожие» of the anime page: titles like this one, as the users of Shikimori recommend them, the closest first —
 * in the cards of «Связанные», with the score on the poster and what the user did with each.
 */
@androidx.compose.runtime.Composable
internal fun SimilarRow(
    titles: List<RelatedTitle>,
    cards: RelatedCards,
    onOpen: (RelatedTitle) -> Unit,
    onChooseList: ((CatalogAnime) -> Unit)? = null,
) {
    val watched = titles.count { it.watched }
    Column(Modifier.fillMaxWidth().padding(top = 20.dp)) {
        Text("Похожие", style = MaterialTheme.typography.titleLarge, modifier = Modifier.padding(horizontal = 16.dp))
        Text(
            "Советуют зрители Shikimori" + if (watched > 0) " · просмотрено $watched" else "",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(start = 16.dp, end = 16.dp, top = 2.dp, bottom = 10.dp),
        )
        LazyRow(
            contentPadding = PaddingValues(horizontal = 16.dp),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            itemsIndexed(titles, key = { _, t -> t.key }) { _, t ->
                val badge = similarBadge(t.item.anime)
                val hold = onChooseList?.let { choose -> { choose(t.item.anime) } }
                when (cards) {
                    RelatedCards.OWN -> RelatedCard(t, badge, onClick = { onOpen(t) }, onLongClick = hold)
                    RelatedCards.HOME -> PosterCard(
                        title = t.item.anime.title,
                        cover = t.item.anime.poster ?: t.item.anime.posterLarge,
                        sourceId = Shikimori.SOURCE_ID,
                        onClick = { onOpen(t) },
                        onLongClick = hold,
                        modifier = Modifier.width(shelfWidth(112)),
                        badge = if (t.watched) "✓ $badge" else badge,
                        subtitle = t.mark ?: t.item.anime.year?.toString(),
                    )
                }
            }
        }
    }
}
