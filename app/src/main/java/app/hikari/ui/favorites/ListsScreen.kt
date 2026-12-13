package app.hikari.ui.favorites

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.DragIndicator
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material.icons.rounded.Sync
import androidx.compose.material.icons.rounded.Visibility
import androidx.compose.material.icons.rounded.VisibilityOff
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.hikari.catalog.ShikimoriAccount
import app.hikari.container
import app.hikari.data.db.CategoryEntity
import app.hikari.ui.LocalSnackbar
import app.hikari.ui.components.ReorderScroll
import app.hikari.ui.components.ReorderableColumn
import app.hikari.ui.components.ScreenHeader
import app.hikari.ui.settings.SwitchRow
import app.hikari.ui.theme.Hikari
import app.hikari.ui.theme.corner
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

/** «Вкладки и списки»: which tabs «Библиотека» shows and in what order, own lists, and the sync with Shikimori.rip. */
@Composable
fun ListsScreen(onBack: () -> Unit) {
    val c = LocalContext.current.container
    val snackbar = LocalSnackbar.current
    val scope = rememberCoroutineScope()
    LaunchedEffect(Unit) { c.library.ensureCategories() }
    val categories by remember { c.library.categoryDao.observeAll() }.collectAsStateWithLifecycle(emptyList())
    val links by remember { c.library.categoryDao.observeLinks() }.collectAsStateWithLifecycle(emptyList())
    val user by c.shikimoriAccount.user.collectAsStateWithLifecycle()
    val syncing by c.listSync.running.collectAsStateWithLifecycle()
    val settings by c.settings.state.collectAsStateWithLifecycle()
    val counts = remember(links) { links.groupingBy { it.categoryId }.eachCount() }
    var creating by remember { mutableStateOf(false) }
    var renaming by remember { mutableStateOf<CategoryEntity?>(null) }
    var deleting by remember { mutableStateOf<CategoryEntity?>(null) }

    ListsContent(
        categories = categories,
        counts = counts,
        account = user?.nickname,
        syncing = syncing,
        hidden = settings.libraryHiddenTabs,
        onToggleTab = { key, hide -> c.settings.setLibraryTabHidden(key, hide) },
        onBack = onBack,
        onMove = { moved -> scope.launch { c.library.reorderCategories(moved.map { it.id }) } },
        onCreate = { creating = true },
        onRename = { renaming = it },
        onDelete = { deleting = it },
        onSync = {
            scope.launch {
                val message = try {
                    c.listSync.sync()?.message ?: (ShikimoriAccount.TITLE + ": всё уже совпадает")
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Throwable) {
                    ShikimoriAccount.TITLE + ": не удалось синхронизировать — " + (e.message ?: "ошибка сети")
                }
                snackbar.showSnackbar(message)
            }
        },
    )

    if (creating) {
        ListNameDialog(
            title = "Новый список",
            taken = categories.map { it.name },
            confirmLabel = "Создать",
            onConfirm = { name ->
                creating = false
                scope.launch { c.listSync.createList(name) }
            },
            onDismiss = { creating = false },
        )
    }
    renaming?.let { list ->
        ListNameDialog(
            title = "Переименовать",
            taken = categories.map { it.name },
            confirmLabel = "Готово",
            initial = list.name,
            onConfirm = { name ->
                renaming = null
                scope.launch { c.listSync.renameList(list.id, name) }
            },
            onDismiss = { renaming = null },
        )
    }
    deleting?.let { list ->
        AlertDialog(
            onDismissRequest = { deleting = null },
            title = { Text("Удалить «" + list.name + "»?") },
            text = {
                Text(
                    "Тайтлы останутся в библиотеке — без списка." +
                        (if (list.remoteId != null) " Список удалится и на " + ShikimoriAccount.TITLE + "." else ""),
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    deleting = null
                    scope.launch { c.listSync.deleteList(list.id) }
                }) { Text("Удалить", color = MaterialTheme.colorScheme.error) }
            },
            dismissButton = { TextButton(onClick = { deleting = null }) { Text("Отмена") } },
        )
    }
}

@Composable
fun ListsContent(
    categories: List<CategoryEntity>,
    counts: Map<Long, Int>,
    account: String?,
    syncing: Boolean,
    onBack: () -> Unit,
    onMove: (List<CategoryEntity>) -> Unit,
    onCreate: () -> Unit,
    onRename: (CategoryEntity) -> Unit,
    onDelete: (CategoryEntity) -> Unit,
    onSync: () -> Unit,
    hidden: Set<String> = emptySet(),
    onToggleTab: (key: String, hide: Boolean) -> Unit = { _, _ -> },
) {
    val list = rememberLazyListState()
    val reorder = remember(list) { ReorderScroll(list) }
    val navInset = WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()
    Column(Modifier.fillMaxSize()) {
        ScreenHeader("Вкладки и списки", onBack = onBack, subtitle = "Библиотека")
        LazyColumn(
            state = list,
            modifier = reorder.modifier.fillMaxSize(),
            contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 4.dp, bottom = navInset + 24.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            item(key = "sync") { SyncCard(account, syncing, onSync) }
            item(key = "tabs") {
                Column {
                    Label("Вкладки", null)
                    Column(
                        Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(corner(18)))
                            .background(MaterialTheme.colorScheme.surfaceContainer),
                    ) {
                        SwitchRow("Все", "Вся библиотека одной вкладкой", checked = TAB_ALL !in hidden) { onToggleTab(TAB_ALL, !it) }
                        SwitchRow("Без списка", "Тайтлы, которые не лежат ни в одном списке", checked = TAB_NONE !in hidden) { onToggleTab(TAB_NONE, !it) }
                    }
                }
            }
            item(key = "lists") {
                Column {
                    Label("Списки", if (categories.isEmpty()) null else categories.size.toString())
                    ReorderableColumn(
                        items = categories,
                        keyOf = { it.id },
                        onMove = onMove,
                        scroll = reorder,
                    ) { category, dragging, dragModifier ->
                        ListRow(
                            category = category,
                            count = counts[category.id] ?: 0,
                            synced = account != null,
                            dragging = dragging,
                            modifier = dragModifier,
                            onRename = { onRename(category) },
                            onDelete = { onDelete(category) },
                            visible = tabKey(category) !in hidden,
                            onToggleVisible = { onToggleTab(tabKey(category), tabKey(category) !in hidden) },
                        )
                    }
                    Row(
                        Modifier
                            .padding(top = 10.dp)
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(corner(18)))
                            .clickable(onClick = onCreate)
                            .padding(horizontal = 14.dp, vertical = 12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Icon(Icons.Rounded.Add, null, tint = Hikari.colors.accent, modifier = Modifier.size(20.dp))
                        Spacer(Modifier.width(10.dp))
                        Text("Новый список", style = MaterialTheme.typography.titleSmall, color = Hikari.colors.accent)
                    }
                    Hint(
                        "Удерживайте список и перетащите, чтобы поменять порядок вкладок. " +
                            "Глазик прячет вкладку из библиотеки — тайтлы никуда не денутся, их найдёт поиск. " +
                            "Списки совпадают с " + ShikimoriAccount.TITLE + ": свои тоже создаются, переименовываются и удаляются на сайте.",
                    )
                }
            }
        }
    }
}

@Composable
private fun SyncCard(account: String?, syncing: Boolean, onSync: () -> Unit) {
    Row(
        Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(corner(18)))
            .background(MaterialTheme.colorScheme.surfaceContainer)
            .padding(start = 14.dp, end = 8.dp, top = 12.dp, bottom = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(ShikimoriAccount.TITLE, style = MaterialTheme.typography.titleSmall)
            Text(
                if (account != null) "Списки совпадают с аккаунтом " + account else "Войдите в настройках — и списки будут такими же, как на сайте",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        if (account != null) {
            if (syncing) {
                Box(Modifier.size(44.dp), contentAlignment = Alignment.Center) {
                    CircularProgressIndicator(Modifier.size(22.dp), strokeWidth = 2.dp, color = Hikari.colors.accent)
                }
            } else {
                TextButton(onClick = onSync) {
                    Icon(Icons.Rounded.Sync, null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(6.dp))
                    Text("Синхронизировать")
                }
            }
        }
    }
}

@Composable
private fun ListRow(
    category: CategoryEntity,
    count: Int,
    synced: Boolean,
    dragging: Boolean,
    modifier: Modifier,
    onRename: () -> Unit,
    onDelete: () -> Unit,
    visible: Boolean = true,
    onToggleVisible: () -> Unit = {},
) {
    Row(
        modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(corner(18)))
            .background(if (dragging) MaterialTheme.colorScheme.surfaceContainerHigh else MaterialTheme.colorScheme.surfaceContainer)
            .padding(start = 6.dp, end = 10.dp, top = 10.dp, bottom = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(
            Icons.Rounded.DragIndicator,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.7f),
            modifier = Modifier.size(20.dp),
        )
        Spacer(Modifier.width(8.dp))
        Column(Modifier.weight(1f)) {
            Text(
                category.name,
                style = MaterialTheme.typography.titleSmall,
                color = if (visible) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                listOfNotNull(
                    count.toString(),
                    when {
                        !category.own -> "Shikimori"
                        category.remoteId != null -> "свой, на Shikimori"
                        synced -> "только в Hikari"
                        else -> null
                    },
                    if (visible) null else "вкладка скрыта",
                ).joinToString(" · "),
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        RoundAction(
            if (visible) Icons.Rounded.Visibility else Icons.Rounded.VisibilityOff,
            (if (visible) "Скрыть вкладку «" else "Показать вкладку «") + category.name + "»",
            onToggleVisible,
        )
        if (category.own) {
            Spacer(Modifier.width(6.dp))
            RoundAction(Icons.Rounded.Edit, "Переименовать «" + category.name + "»", onRename)
            Spacer(Modifier.width(6.dp))
            RoundAction(Icons.Rounded.Delete, "Удалить «" + category.name + "»", onDelete)
        }
    }
}

@Composable
private fun RoundAction(icon: ImageVector, description: String, onClick: () -> Unit) {
    Box(
        Modifier
            .size(36.dp)
            .clip(CircleShape)
            .background(MaterialTheme.colorScheme.surfaceContainerHighest)
            .clickable(onClickLabel = description, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Icon(icon, contentDescription = description, tint = MaterialTheme.colorScheme.onSurface, modifier = Modifier.size(18.dp))
    }
}

@Composable
private fun Label(title: String, trailing: String?) {
    Row(Modifier.fillMaxWidth().padding(start = 6.dp, end = 6.dp, top = 6.dp, bottom = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(title, style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.weight(1f))
        if (trailing != null) Text(trailing, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

@Composable
private fun Hint(text: String) {
    Text(
        text,
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.padding(start = 6.dp, end = 6.dp, top = 8.dp),
    )
}
