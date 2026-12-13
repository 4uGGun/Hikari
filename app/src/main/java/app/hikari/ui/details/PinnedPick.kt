package app.hikari.ui.details

/** What the pinned sources say about a title that is being looked for in all sources. */
internal sealed interface PinnedPick {
    /** Watch from this entry: the first pinned source that has the title. */
    data class Use(val entryId: Long) : PinnedPick

    /** A pinned source ahead in the order is still searching (or its entry is being prepared). */
    data object Wait : PinnedPick

    /** No pinned source has the title. */
    data object None : PinnedPick
}

/**
 * The pinned source to watch a title from: the first one in the user's [pinned] order that found it and has
 * episodes; if it does not have the title (or its episodes are empty or failed to load) — the next one, and so on.
 * Sources that were not searched (switched off, other languages) and the ones whose entry could not be prepared
 * ([failed]) are skipped. When no pinned source has episodes, the page stays on «Все».
 */
internal fun pinnedPick(
    pinned: List<Long>,
    found: List<FoundSource>,
    options: List<SourceOption>,
    failed: Set<Long> = emptySet(),
    hasEpisodes: (SourceOption) -> Boolean = { it.episodes.isNotEmpty() || it.seasons },
): PinnedPick {
    for (id in pinned) {
        if (id in failed) continue
        val source = found.firstOrNull { it.sourceId == id } ?: continue
        if (source.loading) return PinnedPick.Wait
        if (source.matches.isEmpty()) continue
        val own = options.filter { it.sourceId == id }
        if (own.isEmpty()) return PinnedPick.Wait
        own.firstOrNull { !it.loading && it.error == null && hasEpisodes(it) }?.let { return PinnedPick.Use(it.entryId) }
        if (own.any { it.loading }) return PinnedPick.Wait
    }
    return PinnedPick.None
}
