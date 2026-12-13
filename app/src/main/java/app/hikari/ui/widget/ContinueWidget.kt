package app.hikari.ui.widget

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.view.View
import android.widget.RemoteViews
import app.hikari.R
import app.hikari.container
import app.hikari.data.HistoryTitle
import app.hikari.data.observeHistoryTitles
import app.hikari.ui.DeepLink
import app.hikari.ui.appLinkIntent
import app.hikari.util.Diag
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

/** One line of the widget: the title and where it stopped. */
data class ContinueRow(val ownerId: Long, val title: String, val line: String)

internal fun continueRows(titles: List<HistoryTitle>, markPercent: Float, limit: Int = 3): List<ContinueRow> =
    titles.take(limit).map { ContinueRow(it.ownerId, it.title, continueLine(it, markPercent)) }

/** «Серия 5 · осталось 12 мин · 4/12» or «Серия 5 · просмотрена · 5/12». */
internal fun continueLine(t: HistoryTitle, markPercent: Float): String {
    val ep = t.last
    val n = ep.episodeNumber
    val name = when {
        n >= 0f && n % 1f == 0f -> "Серия " + n.toInt()
        n >= 0f -> "Серия $n"
        else -> ep.name.ifBlank { "Серия" }
    }
    val state = when {
        !t.isUnfinished(markPercent) -> " · просмотрена"
        ep.durationMs > 0 -> " · осталось " + ((ep.durationMs - ep.lastPositionMs) / 60_000).coerceAtLeast(1) + " мин"
        else -> ""
    }
    val progress = if (t.total > 0) " · ${t.seen}/${t.total}" else ""
    return name + state + progress
}

/**
 * The home screen widget «Продолжить просмотр»: the last three titles of the history. A tap on a line opens the
 * title, ▶ starts the next episode. While the app runs it is redrawn by the history (AppContainer).
 */
class ContinueWidget : AppWidgetProvider() {
    override fun onUpdate(context: Context, appWidgetManager: AppWidgetManager, appWidgetIds: IntArray) {
        val app = context.applicationContext
        val pending = goAsync()
        app.container.scope.launch {
            try {
                appWidgetManager.updateAppWidget(appWidgetIds, views(app, loadRows(app)))
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                Diag.w(TAG, "Виджет не обновился: " + e.message)
            } finally {
                pending.finish()
            }
        }
    }

    companion object {
        private const val TAG = "Widget"
        private val ROWS = intArrayOf(R.id.widget_row1, R.id.widget_row2, R.id.widget_row3)
        private val TITLES = intArrayOf(R.id.widget_title1, R.id.widget_title2, R.id.widget_title3)
        private val LINES = intArrayOf(R.id.widget_line1, R.id.widget_line2, R.id.widget_line3)
        private val PLAYS = intArrayOf(R.id.widget_play1, R.id.widget_play2, R.id.widget_play3)

        private suspend fun loadRows(context: Context): List<ContinueRow> {
            val c = context.container
            c.settings.awaitLoaded()
            return continueRows(c.library.observeHistoryTitles(60).first(), c.settings.current.markSeenPercent / 100f)
        }

        /** Redraws the widgets on the home screen, if there are any. */
        fun refresh(context: Context, rows: List<ContinueRow>) {
            val manager = AppWidgetManager.getInstance(context) ?: return
            val ids = manager.getAppWidgetIds(ComponentName(context, ContinueWidget::class.java))
            if (ids == null || ids.isEmpty()) return
            manager.updateAppWidget(ids, views(context, rows))
        }

        private fun views(context: Context, rows: List<ContinueRow>): RemoteViews {
            val v = RemoteViews(context.packageName, R.layout.widget_continue)
            v.setOnClickPendingIntent(R.id.widget_header, pending(context, DeepLink.openLink(DeepLink.SCREEN_HISTORY), 1))
            v.setViewVisibility(R.id.widget_empty, if (rows.isEmpty()) View.VISIBLE else View.GONE)
            for (i in ROWS.indices) {
                val row = rows.getOrNull(i)
                if (row == null) {
                    v.setViewVisibility(ROWS[i], View.GONE)
                    continue
                }
                v.setViewVisibility(ROWS[i], View.VISIBLE)
                v.setTextViewText(TITLES[i], row.title)
                v.setTextViewText(LINES[i], row.line)
                v.setOnClickPendingIntent(ROWS[i], pending(context, DeepLink.animeLink(row.ownerId), 10 + i))
                v.setOnClickPendingIntent(PLAYS[i], pending(context, DeepLink.continueLink(row.ownerId), 20 + i))
            }
            return v
        }

        private fun pending(context: Context, link: String, code: Int): PendingIntent =
            PendingIntent.getActivity(
                context,
                code,
                appLinkIntent(context, link).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
            )
    }
}
