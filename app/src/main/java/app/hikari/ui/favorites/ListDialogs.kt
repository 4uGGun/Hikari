package app.hikari.ui.favorites

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.hikari.catalog.CatalogAnime
import app.hikari.catalog.Shikimori
import app.hikari.catalog.ShikimoriListSync
import app.hikari.data.LIST_NAME_MAX
import app.hikari.data.LibraryRepository
import app.hikari.data.db.CategoryEntity
import app.hikari.ui.LocalSnackbar
import app.hikari.ui.launchCatching
import app.hikari.ui.theme.Hikari
import app.hikari.ui.theme.corner
import kotlinx.coroutines.launch
import kotlinx.coroutines.Job

private data class CatalogListMenu(
    val item: CatalogAnime,
    val categories: List<CategoryEntity>,
    val current: Long?,
)

/** The feed and «Похожие» act on the held card, independently of the open details page. */
@Composable
internal fun rememberCatalogListPicker(
    library: LibraryRepository,
    sync: ShikimoriListSync,
    synced: Boolean,
): (CatalogAnime) -> Unit {
    val scope = rememberCoroutineScope()
    val snackbar = LocalSnackbar.current
    var loading by remember { mutableStateOf<Job?>(null) }
    var menu by remember { mutableStateOf<CatalogListMenu?>(null) }

    menu?.let { selection ->
        val item = selection.item
        ListPickerDialog(
            title = "Куда добавить «${item.title}»?",
            categories = selection.categories,
            current = selection.current,
            synced = synced,
            onPick = { categoryId ->
                menu = null
                scope.launchCatching(snackbar) {
                    val localId = library.getOrInsert(Shikimori.SOURCE_ID, item.toSAnime())
                    sync.putInList(localId, categoryId)
                }
            },
            onCreate = sync::createList,
            onDismiss = { menu = null },
        )
    }
    return { item ->
        loading?.cancel()
        loading = scope.launchCatching(snackbar) {
            // Looking up the current list must not insert a title: the user may cancel.
            val categories = library.ensureCategories()
            val existing = library.animeDao.find(Shikimori.SOURCE_ID, item.url)
            val current = existing?.let { library.categoryDao.linkOf(it.id)?.categoryId }
            menu = CatalogListMenu(item, categories, current)
        }
    }
}

/**
 * «Куда добавить?» — the lists of «Избранное», like the menu on Shikimori: one tap puts the title there.
 * [current] is marked; [onRemove] — «Убрать из избранного» for a title that is already there.
 * [synced] — logged into Shikimori.rip: own lists get a note that they stay in the app.
 */
@Composable
fun ListPickerDialog(
    title: String,
    categories: List<CategoryEntity>,
    current: Long?,
    onPick: (Long) -> Unit,
    onCreate: suspend (String) -> Long,
    onDismiss: () -> Unit,
    onRemove: (() -> Unit)? = null,
    synced: Boolean = false,
) {
    var creating by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    if (creating) {
        ListNameDialog(
            title = "Новый список",
            taken = categories.map { it.name },
            confirmLabel = "Создать и добавить",
            onConfirm = { name ->
                creating = false
                scope.launch { onPick(onCreate(name)) }
            },
            onDismiss = { creating = false },
        )
        return
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title, maxLines = 2, overflow = TextOverflow.Ellipsis) },
        text = {
            Column(
                Modifier.heightIn(max = 420.dp).verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                categories.forEach { c ->
                    PickRow(
                        text = c.name,
                        selected = c.id == current,
                        hint = if (synced && c.own && c.remoteId == null) "только в Hikari" else null,
                        onClick = { onPick(c.id) },
                    )
                }
                HorizontalDivider(Modifier.padding(vertical = 6.dp))
                PickRow(
                    text = "Создать новый список",
                    selected = false,
                    icon = Icons.Rounded.Add,
                    color = Hikari.colors.accent,
                    onClick = { creating = true },
                )
                if (onRemove != null) {
                    PickRow(
                        text = "Убрать из библиотеки",
                        selected = false,
                        icon = Icons.Rounded.Delete,
                        color = MaterialTheme.colorScheme.error,
                        onClick = onRemove,
                    )
                }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text("Отмена") } },
    )
}

@Composable
private fun PickRow(
    text: String,
    selected: Boolean,
    onClick: () -> Unit,
    icon: ImageVector? = null,
    color: Color = Color.Unspecified,
    hint: String? = null,
) {
    val accent = Hikari.colors.accent
    val textColor = when {
        color != Color.Unspecified -> color
        selected -> accent
        else -> MaterialTheme.colorScheme.onSurface
    }
    Row(
        Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(corner(12)))
            .background(if (selected) accent.copy(alpha = 0.14f) else Color.Transparent)
            .clickable(onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 11.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (icon != null) {
            Icon(icon, null, tint = textColor, modifier = Modifier.size(20.dp))
            Spacer(Modifier.width(12.dp))
        }
        Text(
            text,
            style = MaterialTheme.typography.bodyLarge,
            color = textColor,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f),
        )
        if (hint != null) {
            Text(hint, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        if (selected) {
            Spacer(Modifier.width(8.dp))
            Icon(Icons.Rounded.Check, "Сейчас здесь", tint = accent, modifier = Modifier.size(18.dp))
        }
    }
}

/** The name of a new or renamed list; [taken] — the names already used (any case). */
@Composable
fun ListNameDialog(
    title: String,
    taken: List<String>,
    confirmLabel: String,
    onConfirm: (String) -> Unit,
    onDismiss: () -> Unit,
    initial: String = "",
) {
    var name by remember { mutableStateOf(initial) }
    val clean = name.trim()
    val error = listNameError(clean, taken, initial)
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = {
            OutlinedTextField(
                value = name,
                onValueChange = { name = it.take(LIST_NAME_MAX) },
                singleLine = true,
                label = { Text("Название") },
                isError = error != null,
                supportingText = { if (error != null) Text(error) },
                modifier = Modifier.fillMaxWidth(),
            )
        },
        confirmButton = {
            TextButton(onClick = { onConfirm(clean) }, enabled = clean.isNotEmpty() && error == null) { Text(confirmLabel) }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Отмена") } },
    )
}

/** Null — the name is fine (an empty one only disables the button). */
internal fun listNameError(name: String, taken: List<String>, initial: String = ""): String? {
    val clean = name.trim()
    if (clean.isEmpty() || clean.equals(initial.trim(), ignoreCase = true)) return null
    return if (taken.any { it.trim().equals(clean, ignoreCase = true) }) "Такой список уже есть" else null
}
