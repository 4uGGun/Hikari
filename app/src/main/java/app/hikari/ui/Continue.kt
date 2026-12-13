package app.hikari.ui

import android.content.Context
import android.content.Intent
import android.net.Uri
import app.hikari.MainActivity
import app.hikari.container
import app.hikari.data.HistoryTitle
import app.hikari.data.continueTarget
import app.hikari.data.db.EpisodeEntity
import app.hikari.data.observeHistoryTitles
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext

/** What «Продолжить» starts: [title] null — nothing in the history; [episode] null — everything is watched. */
internal data class ContinuePick(val title: HistoryTitle?, val episode: EpisodeEntity?)

/** The next episode of the title [ownerId] — or of the last watched title when it is null. */
internal suspend fun pickContinue(context: Context, ownerId: Long?): ContinuePick = withContext(Dispatchers.IO) {
    val c = context.container
    c.settings.awaitLoaded()
    val titles = c.library.observeHistoryTitles(60).first()
    val title = if (ownerId == null) titles.firstOrNull() else titles.firstOrNull { it.ownerId == ownerId }
    val episode = title?.let { c.library.continueTarget(it, c.settings.current.markSeenPercent / 100f) }
    ContinuePick(title, episode)
}

/** An explicit intent for MainActivity with a hikari:// link: app shortcuts and the widget. */
internal fun appLinkIntent(context: Context, link: String): Intent =
    Intent(Intent.ACTION_VIEW, Uri.parse(link), context, MainActivity::class.java)
