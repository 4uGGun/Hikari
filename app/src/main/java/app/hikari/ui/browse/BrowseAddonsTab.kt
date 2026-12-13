package app.hikari.ui.browse

import android.content.ClipData
import android.content.ClipboardManager
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.Crossfade
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGesturesAfterLongPress
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.rememberLazyListState
import app.hikari.ui.components.topEdgeFade
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.ArrowForward
import androidx.compose.material.icons.automirrored.rounded.Sort
import androidx.compose.material.icons.outlined.PushPin
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.ArrowDropDown
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.ChevronRight
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material.icons.rounded.Extension
import androidx.compose.material.icons.rounded.FileOpen
import androidx.compose.material.icons.rounded.Link
import androidx.compose.material.icons.rounded.NewReleases
import androidx.compose.material.icons.rounded.Public
import androidx.compose.material.icons.rounded.PushPin
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.Shield
import androidx.compose.material.icons.rounded.Translate
import androidx.compose.material.icons.rounded.UnfoldLess
import androidx.compose.material.icons.rounded.UnfoldMore
import androidx.compose.material.icons.rounded.Warning
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState

import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.zIndex
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import app.hikari.container
import app.hikari.data.AddonsSort
import app.hikari.data.SourcesSort
import app.hikari.extension.AvailableExtension
import app.hikari.extension.InstallStep
import app.hikari.extension.InstalledExtension
import app.hikari.extension.UntrustedExtension
import app.hikari.sora.soraCategoryText
import app.hikari.sora.soraLanguageCode
import app.hikari.sources.HikariSourceManager
import app.hikari.ui.LocalBottomBarPadding
import app.hikari.ui.LocalSnackbar
import app.hikari.ui.components.AccentBadge
import app.hikari.ui.components.CardSurface
import app.hikari.ui.components.ReorderScroll
import app.hikari.ui.components.ReorderableColumn
import app.hikari.ui.components.DrawableIcon
import app.hikari.ui.components.EmptyState
import app.hikari.ui.components.GlassIconButton
import app.hikari.ui.components.InfoChip
import app.hikari.ui.components.LanguagesDialog
import app.hikari.ui.components.Pill
import app.hikari.ui.components.PrimaryButton
import app.hikari.ui.components.SegmentedTabs
import app.hikari.ui.components.SoftButton
import app.hikari.ui.components.Tag
import app.hikari.ui.components.bleed
import app.hikari.ui.launchCatching
import app.hikari.ui.search.SearchField
import app.hikari.ui.theme.Hikari
import app.hikari.util.flagEmoji
import app.hikari.util.languageLabel
import app.hikari.util.languageName
import kotlinx.coroutines.launch

/** Installed add-ons in one list, sorted by name. */
private sealed interface Installed {
    val sortKey: String

    data class Ext(val e: InstalledExtension) : Installed {
        override val sortKey: String get() = e.name.lowercase()
    }

    data class Mod(val m: ModuleItem) : Installed {
        override val sortKey: String get() = m.name.lowercase()
    }

    data class Hikari(val source: HikariSourceManager.Installed) : Installed {
        override val sortKey: String get() = source.manifest.name.lowercase()
    }
}

@Composable
internal fun AddonsTab(
    state: ExtensionsState,
    modules: ModulesState,
    options: BrowseOptions,
    onQuery: (String) -> Unit,
    onInstall: (AvailableExtension) -> Unit,
    onUpdate: (InstalledExtension) -> Unit,
    onUpdateAll: () -> Unit,
    onTrust: (UntrustedExtension) -> Unit,
    onUninstall: (String, Boolean) -> Unit,
    onRefresh: () -> Unit,
    onOpenExtension: (String) -> Unit,
    onOpenRepos: () -> Unit,
    onUpdateModule: (ModuleItem) -> Unit,
    onOpenSoraDetails: (Long) -> Unit,
    onAddRepoModule: (RepoModuleItem) -> Unit,
    onShowHiddenModules: (Boolean) -> Unit,
    onSort: (AddonsSort) -> Unit,
    onGroupsCollapsed: (Collection<String>, Boolean) -> Unit,
    onLangFilter: (String?) -> Unit,

    hikariPackages: List<HikariSourceManager.Installed> = emptyList(),
    onManageHikari: (Long) -> Unit = {},
) {
    val bottom = LocalBottomBarPadding.current
    val needle = state.query.trim().lowercase()

    val allModules = modules.modules.filter { needle.isEmpty() || it.name.lowercase().contains(needle) }
    val hikariMatches = hikariPackages.filter { needle.isEmpty() || it.manifest.name.lowercase().contains(needle) }
    // Every language of the tab, installed or not, gets a flag.
    val chips = remember(state, modules, hikariMatches) {
        langChips(
            state.installed.map { it.lang } + state.updates.map { it.lang } + allModules.map { it.lang } +
                hikariMatches.map { it.manifest.lang } + state.available.map { it.lang } + modules.repos.flatMap { r -> r.modules.map { soraLanguageCode(it.entry.language) } },
        )
    }
    val filter = options.langFilter?.takeIf { f -> chips.any { it.lang == f } }
    val shownModules = allModules.filter { langMatches(it.lang, filter) }
    val shownHikari = hikariMatches.filter { langMatches(it.manifest.lang, filter) }
    val extUpdates = state.updates.filter { langMatches(it.lang, filter) }
    val modUpdates = shownModules.filter { it.updateVersion != null }
    val installed = buildList<Installed> {
        state.installed.filter { langMatches(it.lang, filter) }.forEach { add(Installed.Ext(it)) }
        shownModules.forEach { add(Installed.Mod(it)) }
        shownHikari.forEach { add(Installed.Hikari(it)) }
    }.sortedBy { it.sortKey }
    val sections = remember(state.available, modules.repos, options.addonsSort, filter) {
        addonSections(state.available, modules.repos, options.addonsSort, filter)
    }
    // While searching every group is open: the results must be seen.
    fun open(key: String) = needle.isNotEmpty() || key !in options.collapsed
    val foldable = listOfNotNull(GroupKeys.INSTALLED.takeIf { installed.isNotEmpty() }) + sections.map { it.key }
    val listState = rememberLazyListState()
    // The bottom bar covers the end of the list: the edge that scrolls the list is above it.
    val reorder = remember(listState, bottom) { ReorderScroll(listState, bottomInset = bottom) }
    LazyColumn(
        // Scrolled rows melt away under the «Мои источники | Расширения» switch instead of being cut at its edge.
        modifier = reorder.modifier.topEdgeFade(listState),
        state = listState,
        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 12.dp, bottom = bottom),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        item(key = "search") {
            Row(verticalAlignment = Alignment.CenterVertically) {
                SearchField(state.query, onQuery, onSearch = {}, placeholder = "Найти расширение или источник", modifier = Modifier.weight(1f))
                Spacer(Modifier.width(8.dp))
                Box(contentAlignment = Alignment.Center) {
                    GlassIconButton(Icons.Rounded.Refresh, "Обновить списки и проверить обновления", onRefresh, size = 48.dp)
                    if (state.refreshing || modules.refreshing || modules.checking) {
                        CircularProgressIndicator(Modifier.size(48.dp), strokeWidth = 2.dp, color = Hikari.colors.accent)
                    }
                }
            }
        }
        if (chips.size > 1) item(key = "langs") { LangFilterRow(chips, filter, onLangFilter) }
        if (sections.isNotEmpty() || installed.isNotEmpty()) {
            item(key = "sort") {
                SortBar(
                    options = AddonsSort.entries.map { it.title },
                    selected = options.addonsSort.ordinal,
                    onSelect = { onSort(AddonsSort.entries[it]) },
                    foldable = if (needle.isEmpty()) foldable else emptyList(),
                    collapsed = options.collapsed,
                    onGroupsCollapsed = onGroupsCollapsed,
                )
            }
        }
        if (!state.hasRepos && state.installed.isEmpty() && state.updates.isEmpty() && state.untrusted.isEmpty() && modules.modules.isEmpty() && modules.repos.isEmpty() && hikariPackages.isEmpty()) {
            item(key = "norepo") {
                EmptyState(
                    icon = Icons.Rounded.Link,
                    title = "Добавьте источники",
                    message = "Hikari не содержит встроенных источников. Вставьте ссылку на репозиторий расширений Aniyomi (index.min.json), на модуль Sora или на каталог модулей — в одно поле, Hikari сам поймёт, что это. Расширение можно установить и из APK-файла — кнопка «+» сверху.",
                    actionLabel = "Добавить по ссылке",
                    onAction = onOpenRepos,
                )
            }
        }
        (state.repoErrors + modules.repoErrors).forEach { (url, error) ->
            item(key = "err_$url") {
                CardSurface(Modifier.fillMaxWidth(), onClick = onOpenRepos) {
                    Row(Modifier.padding(14.dp), verticalAlignment = Alignment.CenterVertically) {
                        Icon(Icons.Rounded.Warning, null, tint = MaterialTheme.colorScheme.error)
                        Spacer(Modifier.width(12.dp))
                        Text("Не удалось загрузить $url: $error", style = MaterialTheme.typography.bodySmall)
                    }
                }
            }
        }
        if (extUpdates.isNotEmpty() || modUpdates.isNotEmpty()) {
            item(key = "updates_h") {
                GroupHeader(title = "Обновления", count = extUpdates.size + modUpdates.size) {
                    TextButton(onClick = onUpdateAll, enabled = modUpdates.none { it.updating }) { Text("Обновить все") }
                }
            }
            items(extUpdates, key = { "u_" + it.pkgName }) { e ->
                ExtensionRow(
                    icon = { DrawableIcon(e.icon, size = 44.dp, fallbackUrl = e.iconUrl) },
                    title = e.name,
                    subtitle = listOfNotNull(
                        state.newVersions[e.pkgName]?.let { "${e.versionName} → $it" } ?: e.versionName,
                        languageLabel(e.lang),
                    ).joinToString(" · "),
                    nsfw = e.isNsfw,
                    step = state.steps[e.pkgName],
                    onClick = { onOpenExtension(e.pkgName) },
                    action = "Обновить",
                    onAction = { onUpdate(e) },
                    tag = "Aniyomi",
                )
            }
            items(modUpdates, key = { "mu_" + it.id }) { m ->
                ExtensionRow(
                    icon = { DrawableIcon(null, size = 44.dp, fallbackUrl = m.iconUrl) },
                    title = m.name,
                    subtitle = listOfNotNull(
                        "${versionText(m.version)} → ${versionText(m.updateVersion.orEmpty())}",
                        moduleLanguage(m),
                    ).joinToString(" · "),
                    nsfw = false,
                    step = if (m.updating) InstallStep.Installing else null,
                    onClick = { onOpenSoraDetails(m.id) },
                    action = "Обновить",
                    onAction = { onUpdateModule(m) },
                    tag = "Sora",
                )
            }
        }
        if (state.untrusted.isNotEmpty()) {
            item(key = "untrusted_h") {
                Column {
                    SectionTitle("Требуют подтверждения")
                    Text(
                        "Подпись этих расширений не совпадает с ключом из ваших репозиториев. Они не запускаются, пока вы не подтвердите доверие.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(start = 4.dp, bottom = 4.dp),
                    )
                }
            }
            items(state.untrusted, key = { "t_" + it.pkgName }) { e ->
                var ask by remember { mutableStateOf(false) }
                ExtensionRow(
                    icon = { DrawableIcon(e.icon, size = 44.dp) },
                    title = e.name,
                    subtitle = "${e.versionName} · подпись не из ваших репозиториев",
                    nsfw = false,
                    step = null,
                    onClick = { ask = true },
                    action = "Доверять",
                    onAction = { ask = true },
                    leadingBadge = Icons.Rounded.Shield,
                )
                if (ask) {
                    AlertDialog(
                        onDismissRequest = { ask = false },
                        title = { Text("Доверять расширению?") },
                        text = { Text("«${e.name}» подписано ключом, которого нет в добавленных репозиториях.\n\nОтпечаток: ${e.signatureHash.take(16)}…\n\nРасширения выполняют код внутри приложения. Доверяйте только тем, в источнике которых уверены.") },
                        confirmButton = { TextButton(onClick = { onTrust(e); ask = false }) { Text("Доверять") } },
                        dismissButton = {
                            TextButton(onClick = { onUninstall(e.pkgName, e.isShared); ask = false }) { Text("Удалить") }
                        },
                    )
                }
            }
        }
        if (installed.isNotEmpty()) {
            val expanded = open(GroupKeys.INSTALLED)
            item(key = "installed_h") {
                GroupHeader(
                    title = "Установлены",
                    count = installed.size,
                    subtitle = "Касание — настройки и обновление",
                    expanded = expanded,
                    onToggle = { onGroupsCollapsed(listOf(GroupKeys.INSTALLED), expanded) },
                )
            }
            if (expanded) {
                items(installed, key = { item ->
                    when (item) {
                        is Installed.Ext -> "i_${item.e.pkgName}"
                        is Installed.Mod -> "m_${item.m.id}"
                        is Installed.Hikari -> "hikari_${item.source.manifest.sourceId}"
                    }
                }) { item ->
                    when (item) {
                        is Installed.Ext -> {
                            val e = item.e
                            ExtensionRow(
                                icon = { DrawableIcon(e.icon, size = 44.dp, fallbackUrl = e.iconUrl) },
                                title = e.name,
                                subtitle = listOfNotNull(
                                    e.versionName,
                                    languageLabel(e.lang),
                                    if (e.isShared) "системное" else null,
                                    if (e.isObsolete) "нет в репозиториях" else null,
                                ).joinToString(" · "),
                                nsfw = e.isNsfw,
                                step = state.steps[e.pkgName],
                                onClick = { onOpenExtension(e.pkgName) },
                                action = null,
                                onAction = null,
                                chevron = true,
                                tag = "Aniyomi",
                            )
                        }
                        is Installed.Mod -> {
                            val m = item.m
                            ExtensionRow(
                                icon = { DrawableIcon(null, size = 44.dp, fallbackUrl = m.iconUrl) },
                                title = m.name,
                                subtitle = listOfNotNull(
                                    m.version.takeIf { it.isNotBlank() }?.let(::versionText),
                                    moduleLanguage(m),
                                    m.author.takeIf { it.isNotBlank() },
                                    "Выключен".takeUnless { m.enabled },
                                ).joinToString(" - "),
                                nsfw = false,
                                step = if (m.updating) InstallStep.Installing else null,
                                onClick = { onOpenSoraDetails(m.id) },
                                action = null,
                                onAction = null,
                                chevron = true,
                                tag = "Sora",
                            )
                        }
                        is Installed.Hikari -> {
                            val source = item.source
                            val manifest = source.manifest
                            ExtensionRow(
                                icon = { DrawableIcon(null, size = 44.dp) },
                                title = manifest.name,
                                subtitle = listOfNotNull(
                                    "v${manifest.version}",
                                    languageLabel(manifest.lang),
                                    "Выключен".takeUnless { source.enabled },
                                ).joinToString(" - "),
                                nsfw = false,
                                step = null,
                                onClick = { onManageHikari(manifest.sourceId) },
                                action = null,
                                onAction = null,
                                chevron = true,
                                tag = "Hikari Source",
                            )
                        }
                    }
                }
            }
        }

        if (state.failed.isNotEmpty()) {
            item(key = "failed_h") { SectionTitle("Не удалось загрузить") }
            items(state.failed, key = { "f_" + it.pkgName }) { e ->
                ExtensionRow(
                    icon = { DrawableIcon(null, size = 44.dp) },
                    title = e.name,
                    subtitle = e.message,
                    nsfw = false,
                    step = null,
                    onClick = {},
                    action = "Удалить",
                    onAction = { onUninstall(e.pkgName, e.isShared) },
                    leadingBadge = Icons.Rounded.Warning,
                )
            }
        }
        sections.forEach { section ->
            val expanded = open(section.key)
            val repo = section.moduleRepo
            item(key = "h_" + section.key) {
                GroupHeader(
                    title = section.title,
                    count = section.items.size,
                    lang = section.lang,
                    subtitle = section.kind,
                    expanded = expanded,
                    onToggle = { onGroupsCollapsed(listOf(section.key), expanded) },
                )
            }
            if (!expanded) return@forEach
            if (repo != null && section.items.isEmpty()) {
                item(key = "e_" + section.key) {
                    Text(
                        when {
                            state.query.isNotBlank() -> "Ничего не нашлось"
                            filter != null -> "Нет модулей на этом языке"
                            else -> "Все модули этого каталога уже добавлены"
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(start = 4.dp, bottom = 4.dp),
                    )
                }
            }
            items(section.items, key = { it.key }) { entry ->
                when (entry) {
                    is AddonEntry.Ext -> {
                        val e = entry.e
                        ExtensionRow(
                            icon = { DrawableIcon(null, size = 44.dp, fallbackUrl = e.iconUrl) },
                            title = e.name,
                            subtitle = listOfNotNull(
                                e.versionName,
                                languageLabel(e.lang),
                                e.repoName.takeIf { options.addonsSort != AddonsSort.REPO && it.isNotBlank() },
                            ).joinToString(" · "),
                            nsfw = e.isNsfw,
                            step = state.steps[e.pkgName],
                            onClick = { onInstall(e) },
                            action = "Установить",
                            onAction = { onInstall(e) },
                        )
                    }
                    is AddonEntry.Mod -> {
                        val e = entry.m.entry
                        ExtensionRow(
                            icon = { DrawableIcon(null, size = 44.dp, fallbackUrl = e.iconUrl.ifBlank { null }) },
                            title = e.name,
                            subtitle = listOfNotNull(
                                soraCategoryText(e.category).ifBlank { null },
                                "${flagEmoji(soraLanguageCode(e.language))}\u00A0${e.language.ifBlank { languageName(soraLanguageCode(e.language)) }}",
                                e.version.ifBlank { null },
                                if (e.discontinued) "закрыт автором" else null,
                                if (!e.isVideo) "не видео — может не работать" else null,
                            ).joinToString(" · "),
                            nsfw = false,
                            step = if (entry.m.adding) InstallStep.Installing else null,
                            onClick = { onAddRepoModule(entry.m) },
                            action = "Добавить",
                            onAction = { onAddRepoModule(entry.m) },
                            tag = "Sora".takeIf { options.addonsSort != AddonsSort.REPO },
                        )
                    }
                }
            }
            if (repo != null && (repo.hidden > 0 || modules.showHidden)) {
                item(key = "more_" + section.key) {
                    TextButton(onClick = { onShowHiddenModules(repo.hidden > 0) }) {
                        Text(if (repo.hidden > 0) "Показать ещё ${repo.hidden}: манга, новеллы, закрытые" else "Только видео")
                    }
                }
            }
        }
        if (options.addonsSort != AddonsSort.REPO && sections.isNotEmpty()) {
            val hidden = modules.repos.sumOf { it.hidden }
            if (hidden > 0 || modules.showHidden) {
                item(key = "more_modules") {
                    TextButton(onClick = { onShowHiddenModules(hidden > 0) }) {
                        Text(if (hidden > 0) "Показать ещё модулей: $hidden (манга, новеллы, закрытые)" else "Модули: только видео")
                    }
                }
            }
        }
        if (modules.modules.isNotEmpty() || modules.repos.isNotEmpty()) {
            item(key = "modules_note") {
                Text(
                    "Модули Sora ищут по названию, а «Популярное» и «Новое» у них — подборки Shikimori, найденные в модуле. Скрипт модуля выполняется в изолированной среде, но добавляйте только модули, которым доверяете.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(start = 4.dp, end = 4.dp, top = 8.dp),
                )
            }
        }
        if (state.hasRepos && state.available.isEmpty() && state.loaded && !state.refreshing && state.query.isBlank()) {
            item(key = "allinstalled") {
                Text(
                    "Нет доступных расширений для выбранных языков. Измените языки кнопкой «Языки» сверху.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(16.dp),
                )
            }
        }
    }
}

internal fun versionText(v: String): String = if (v.isBlank()) "?" else "v" + v.removePrefix("v")

internal fun moduleLanguage(m: ModuleItem): String = "${flagEmoji(m.lang)}\u00A0${m.language.ifBlank { languageName(m.lang) }}"

@Composable
private fun SectionTitle(text: String) {
    Text(
        text,
        style = MaterialTheme.typography.labelLarge,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.padding(start = 4.dp, top = 14.dp, bottom = 2.dp),
    )
}

@Composable
private fun ExtensionRow(
    icon: @Composable () -> Unit,
    title: String,
    subtitle: String,
    nsfw: Boolean,
    step: InstallStep?,
    onClick: () -> Unit,
    action: String?,
    onAction: (() -> Unit)?,
    leadingBadge: androidx.compose.ui.graphics.vector.ImageVector? = null,
    /** Opens details: a chevron at the end instead of a button. */
    chevron: Boolean = false,
    /** Small tag after the title, e.g. "Sora". */
    tag: String? = null,
) {
    CardSurface(Modifier.fillMaxWidth(), onClick = onClick) {
        Row(Modifier.padding(horizontal = 14.dp, vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
            icon()
            Spacer(Modifier.width(14.dp))
            Column(Modifier.weight(1f)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    if (leadingBadge != null) {
                        Icon(leadingBadge, null, tint = MaterialTheme.colorScheme.error, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(4.dp))
                    }
                    Text(title, style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f, fill = false))
                    if (tag != null) {
                        Spacer(Modifier.width(6.dp))
                        Tag(tag)
                    }
                    if (nsfw) {
                        Spacer(Modifier.width(6.dp))
                        AccentBadge("18+")
                    }
                }
                val stepText = when (step) {
                    is InstallStep.Downloading -> "Загрузка… ${(step.progress * 100).toInt()}%"
                    InstallStep.Installing -> "Установка…"
                    is InstallStep.Failed -> "Ошибка: ${step.message}"
                    null -> null
                }
                Text(
                    stepText ?: subtitle,
                    style = MaterialTheme.typography.bodySmall,
                    color = if (step is InstallStep.Failed) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            Spacer(Modifier.width(8.dp))
            when (step) {
                is InstallStep.Downloading -> CircularProgressIndicator(
                    progress = { step.progress },
                    modifier = Modifier.size(30.dp),
                    strokeWidth = 3.dp,
                    color = Hikari.colors.accent,
                    trackColor = MaterialTheme.colorScheme.surfaceContainerHighest,
                )
                InstallStep.Installing -> CircularProgressIndicator(Modifier.size(30.dp), strokeWidth = 3.dp, color = Hikari.colors.accent)
                else -> if (chevron) {
                    Icon(Icons.Rounded.ChevronRight, null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
                } else if (action != null && onAction != null) {
                    SoftButton(
                        action,
                        onAction,
                        height = 36.dp,
                        icon = when (action) {
                            "Установить" -> Icons.Rounded.Download
                            "Обновить" -> Icons.Rounded.NewReleases
                            "Добавить" -> Icons.Rounded.Add
                            else -> null
                        },
                    )
                }
            }
        }
    }
}
