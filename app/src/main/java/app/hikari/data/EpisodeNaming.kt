package app.hikari.data

import app.hikari.data.db.EpisodeEntity
import app.hikari.util.episodeNumberText

/**
 * [this] under the name the page gives it: unless it is [EpisodeNames.SOURCE], the title in the chosen language
 * ([titles] by number), otherwise «Серия N» — so an episode is called the same whichever source plays it. An episode
 * without a number keeps the name of its source: there is nothing to match it by.
 */
fun EpisodeEntity.named(titles: Map<Int, String>, names: EpisodeNames): EpisodeEntity {
    if (names == EpisodeNames.SOURCE) return this
    val number = episodeNumberText(episodeNumber) ?: return this
    val n = episodeNumber
    val title = if (n == n.toInt().toFloat()) titles[n.toInt()] else null
    val name = title ?: "Серия $number"
    return if (name == this.name) this else copy(name = name)
}
