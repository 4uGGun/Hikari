package app.hikari.ui.shorts

/**
 * Opening the gear alone is not a playback action. Only a changed feed carries play/pause intent
 * across its player replacement and blocks the replacement's autoplay while the sheet is open.
 */
internal class ShortsQuickPrefsPlayback {
    private var showing = false
    private var changedWhileShowing = false
    private var replacementWantsPlay: Boolean? = null

    val mayAutoplay: Boolean
        get() = replacementWantsPlay?.let { it && !showing } ?: true

    fun open() { showing = true }

    fun replacementRequested(wasPlaying: Boolean) {
        if (!changedWhileShowing) replacementWantsPlay = wasPlaying
        changedWhileShowing = showing
    }

    fun close(resumePrevious: Boolean): Boolean {
        if (!showing) return false
        showing = false
        val changed = changedWhileShowing
        changedWhileShowing = false
        if (changed && !resumePrevious) replacementWantsPlay = false
        return changed && resumePrevious && replacementWantsPlay == true
    }

    fun userTookControl() { replacementWantsPlay = null }

    fun reset() {
        showing = false
        changedWhileShowing = false
        replacementWantsPlay = null
    }
}
