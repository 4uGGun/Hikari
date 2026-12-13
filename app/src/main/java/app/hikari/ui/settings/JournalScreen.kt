package app.hikari.ui.settings

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.automirrored.rounded.ReceiptLong
import androidx.compose.material.icons.rounded.Share
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.FileProvider
import app.hikari.R
import app.hikari.ui.LocalSnackbar
import app.hikari.ui.components.EmptyState
import app.hikari.ui.components.GlassIconButton
import app.hikari.ui.components.ScreenHeader
import app.hikari.util.Diag
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

/** Settings → Журнал: recent errors and events, to copy or send when something does not work. */
@Composable
fun JournalScreen(onBack: () -> Unit) {
    val context = LocalContext.current
    val snackbar = LocalSnackbar.current
    val scope = rememberCoroutineScope()
    val version by Diag.changes.collectAsState()
    val lines = remember(version) { Diag.lines().asReversed() }
    var confirmClear by remember { mutableStateOf(false) }
    val copied = stringResource(R.string.journal_copied)
    val shortened = stringResource(R.string.journal_copied_part)

    Column(Modifier.fillMaxSize()) {
        ScreenHeader(stringResource(R.string.journal_title), subtitle = stringResource(R.string.journal_subtitle), onBack = onBack) {
            GlassIconButton(Icons.Rounded.ContentCopy, stringResource(R.string.action_copy), {
                scope.launch {
                    val whole = withContext(Dispatchers.IO) { Diag.export() }.let { copy(context, it) }
                    snackbar.showSnackbar(if (whole) copied else shortened)
                }
            }, size = 40.dp)
            GlassIconButton(Icons.Rounded.Share, stringResource(R.string.action_share), {
                scope.launch { share(context, withContext(Dispatchers.IO) { Diag.export() }) }
            }, size = 40.dp)
            GlassIconButton(Icons.Rounded.DeleteOutline, stringResource(R.string.action_clear), { confirmClear = true }, size = 40.dp)
        }
        if (lines.isEmpty()) {
            EmptyState(
                icon = Icons.AutoMirrored.Rounded.ReceiptLong,
                title = stringResource(R.string.journal_empty_title),
                message = stringResource(R.string.journal_empty_message),
            )
        } else {
            LazyColumn(
                Modifier.fillMaxWidth(),
                contentPadding = PaddingValues(start = 16.dp, end = 16.dp, bottom = 24.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                itemsIndexed(lines, key = { i, _ -> i }) { _, line ->
                    val level = line.substringAfter(' ').substringAfter(' ').firstOrNull()
                    Text(
                        line,
                        fontFamily = FontFamily.Monospace,
                        fontSize = 11.sp,
                        lineHeight = 15.sp,
                        color = when (level) {
                            'E' -> MaterialTheme.colorScheme.error
                            'W' -> MaterialTheme.colorScheme.onSurface
                            else -> MaterialTheme.colorScheme.onSurfaceVariant
                        },
                    )
                }
                item { Text("", Modifier.navigationBarsPadding()) }
            }
        }
    }

    if (confirmClear) {
        AlertDialog(
            onDismissRequest = { confirmClear = false },
            title = { Text(stringResource(R.string.journal_clear_title)) },
            text = { Text(stringResource(R.string.journal_clear_message)) },
            confirmButton = {
                TextButton(onClick = {
                    Diag.clear()
                    confirmClear = false
                }) { Text(stringResource(R.string.action_clear)) }
            },
            dismissButton = { TextButton(onClick = { confirmClear = false }) { Text(stringResource(R.string.action_cancel)) } },
        )
    }
}

/**
 * Puts the journal on the clipboard and says what actually got there.
 *
 * A clipboard is not a place for hundreds of kilobytes: the clip travels through Binder, and the clipboards of
 * some phones keep only the beginning of a long text. So a journal past [MAX_CLIP] is cut down here, knowingly
 * and from the old end — the newest records are the ones a report needs, and the two lines that say which build
 * it came from are kept whatever happens (cutting the tail off the text, as this used to, dropped exactly them).
 * The whole journal goes out through «Поделиться», which sends it as a file and loses nothing.
 */
private fun copy(context: Context, text: String): Boolean {
    val cm = context.getSystemService(ClipboardManager::class.java) ?: return false
    cm.setPrimaryClip(ClipData.newPlainText(context.getString(R.string.journal_file_title), journalClip(Diag.about(), text)))
    return text.length <= MAX_CLIP
}

/** [text] as it fits on a clipboard: whole, or its newest part under [about], which is never cut away. */
internal fun journalClip(about: String, text: String, max: Int = MAX_CLIP): String {
    if (text.length <= max) return text
    val head = about + "\n\n" + CUT + "\n"
    return head + text.takeLast((max - head.length).coerceAtLeast(0))
}

/** The journal as a file: no limit on its size, and nothing of it is left out. */
private suspend fun share(context: Context, text: String) {
    val uri = withContext(Dispatchers.IO) {
        runCatching {
            val dir = File(context.cacheDir, "journal").apply { mkdirs() }
            val file = File(dir, "hikari-journal.txt")
            file.writeText(text)
            FileProvider.getUriForFile(context, "${context.packageName}.files", file)
        }.getOrNull()
    }
    val send = Intent(Intent.ACTION_SEND)
        .setType("text/plain")
        .putExtra(Intent.EXTRA_SUBJECT, context.getString(R.string.journal_file_title))
    // A file when it could be written; the text itself otherwise, so the button still does something.
    if (uri != null) {
        send.putExtra(Intent.EXTRA_STREAM, uri).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    } else {
        send.putExtra(Intent.EXTRA_TEXT, text.takeLast(MAX_CLIP))
    }
    runCatching {
        context.startActivity(Intent.createChooser(send, context.getString(R.string.journal_send)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    }
}

/** What a clipboard carries without a phone of its own deciding to shorten it. */
private const val MAX_CLIP = 60_000
private const val CUT = "…старые записи опущены, весь журнал — кнопкой «Поделиться»…"
