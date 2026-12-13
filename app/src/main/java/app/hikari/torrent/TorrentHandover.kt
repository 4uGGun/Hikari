package app.hikari.torrent

/**
 * Closing the torrent of the video played before, as the player moves on to another one.
 *
 * TorrServer keeps a torrent going for about half a minute after the last read of it, and one that never
 * started — forever, so the one left behind is closed by hand. It may only be closed once the player has let go
 * of its stream, or the stream it is still reading would be cut from under it.
 *
 * The player says it let go by reporting itself started on the video it was handed, or failed on it. The video
 * playing before that reports itself too, in the moment between a new one being handed over and the player
 * taking it — its word does not count, which is what [handed] takes the video's number for.
 */
class TorrentHandover {
    /** The torrent the player was handed last, and the number of the video it came with. */
    private var playing: String? = null
    private var token: Int? = null

    /**
     * The torrents played before it, waiting for the player to let their streams go. More than one of them when
     * episodes are switched faster than the player takes them: every one still has to be closed.
     */
    private val waiting = LinkedHashSet<String>()

    /**
     * The player is handed the video [token], streaming [hash] (null — not a torrent). Returns the torrent that
     * started waiting, if any — it is not closed here, but at [released] or [timedOut].
     */
    fun handed(token: Int, hash: String?): String? {
        val before = playing
        playing = hash
        this.token = token
        if (before != null && before != hash) waiting += before
        // Back to a torrent that was waiting: it is being read again, so it stays open.
        if (hash != null) waiting -= hash
        return before?.takeIf { it != hash }
    }

    /** The player started on the video [token], or gave up on it: the torrents to close now. */
    fun released(token: Int): List<String> {
        if (token != this.token) return emptyList()
        val closing = waiting.toList()
        waiting.clear()
        return closing
    }

    /** The player never said so: the torrent to close anyway, or null if it is closed or playing already. */
    fun timedOut(hash: String): String? = hash.takeIf { waiting.remove(it) }
}
