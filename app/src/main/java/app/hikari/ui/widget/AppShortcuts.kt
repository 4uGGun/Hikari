package app.hikari.ui.widget

import android.content.Context
import androidx.core.content.pm.ShortcutInfoCompat
import androidx.core.content.pm.ShortcutManagerCompat
import androidx.core.graphics.drawable.IconCompat
import app.hikari.R
import app.hikari.ui.DeepLink
import app.hikari.ui.appLinkIntent
import app.hikari.util.Diag

/** A long press on the app icon: «Продолжить», «Поиск», «Библиотека», «История». */
object AppShortcuts {
    private const val TAG = "Shortcuts"

    @Volatile private var lastKey: String? = null
    private var lastRow: ContinueRow? = null

    /** Android associates the shortcuts with the active launcher alias. */
    @Synchronized
    fun onLauncherChanged(context: Context) {
        lastKey = null
        update(context, lastRow)
    }

    /** [next] is the title for «Продолжить»; without one the shortcut isn't shown. Same set twice — nothing is done. */
    @Synchronized
    fun update(context: Context, next: ContinueRow?) {
        lastRow = next
        val key = next?.let { "${it.ownerId}|${it.title}" }.orEmpty()
        if (key == lastKey) return
        lastKey = key
        val list = buildList {
            if (next != null) {
                add(shortcut(context, "continue", "Продолжить", "Продолжить: " + next.title, R.drawable.ic_shortcut_play, DeepLink.continueLink(next.ownerId), 0))
            }
            add(shortcut(context, "search", "Поиск", "Поиск аниме", R.drawable.ic_shortcut_search, DeepLink.openLink(DeepLink.SCREEN_SEARCH), 1))
            add(shortcut(context, "library", "Библиотека", "Библиотека", R.drawable.ic_shortcut_library, DeepLink.openLink(DeepLink.SCREEN_LIBRARY), 2))
            add(shortcut(context, "history", "История", "История просмотра", R.drawable.ic_shortcut_history, DeepLink.openLink(DeepLink.SCREEN_HISTORY), 3))
        }
        runCatching {
            val max = ShortcutManagerCompat.getMaxShortcutCountPerActivity(context).coerceAtLeast(1)
            ShortcutManagerCompat.setDynamicShortcuts(context, list.take(max))
        }.onFailure {
            lastKey = null
            Diag.w(TAG, "Ярлыки не обновились: " + it.message)
        }
    }

    private fun shortcut(context: Context, id: String, short: String, long: String, icon: Int, link: String, rank: Int) =
        ShortcutInfoCompat.Builder(context, id)
            .setShortLabel(short)
            .setLongLabel(if (long.length > 25) long.take(24) + "…" else long)
            .setIcon(IconCompat.createWithResource(context, icon))
            .setIntent(appLinkIntent(context, link))
            .setRank(rank)
            .build()
}
