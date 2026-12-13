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
import androidx.compose.runtime.saveable.rememberSaveable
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
import app.hikari.ui.theme.corner
import app.hikari.util.flagEmoji
import app.hikari.util.languageLabel
import app.hikari.util.languageName
import kotlinx.coroutines.launch

@Composable
fun BrowseScreen(
    onOpenSource: (Long, Boolean) -> Unit,
    onOpenExtension: (String) -> Unit,
    onOpenRepos: () -> Unit,
    onOpenSearch: () -> Unit,
    onOpenModuleLibrary: (String) -> Unit = {},
    onBack: (() -> Unit)? = null,
    initialTab: Int = 0,
    /** Shown as a page of the home screen, under its «Главная | Источники» switch. */
    embedded: Boolean = false,
    onOpenHikariDetails: (Long) -> Unit = {},
    onOpenSoraDetails: (Long) -> Unit = {},
) {
    val context = LocalContext.current
    val vm: BrowseViewModel = viewModel { BrowseViewModel(context.container) }
    val sources by vm.sources.collectAsStateWithLifecycle()
    val extensions by vm.extensions.collectAsStateWithLifecycle()
    val modules by vm.modules.collectAsStateWithLifecycle()
    val hikariManager = context.container.hikariSources
    val hikariPackages by hikariManager.installed.collectAsStateWithLifecycle()
    val hikariActions = rememberHikariPackageActions(hikariManager)
    val options by vm.options.collectAsStateWithLifecycle()
    val languageOptions by vm.languageOptions.collectAsStateWithLifecycle()
    val settings by context.container.settings.state.collectAsStateWithLifecycle()
    var tab by rememberSaveable { mutableStateOf(initialTab.coerceIn(0, 1)) }
    val snackbar = LocalSnackbar.current
    val scope = rememberCoroutineScope()
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            scope.launchCatching(snackbar) {
                val pkg = vm.installFromUri(uri)
                snackbar.showSnackbar("Расширение установлено: $pkg")
            }
        }
    }
    var showLanguages by remember { mutableStateOf(false) }

    BrowseContent(
        sources = sources,
        extensions = extensions,
        modules = modules,
        tab = tab,
        onTab = { tab = it },
        onOpenSource = onOpenSource,
        onOpenSearch = onOpenSearch,
        onTogglePin = vm::togglePin,
        onQuery = { vm.query.value = it },
        onInstall = vm::install,
        onUpdate = vm::update,
        onUpdateAll = {
            scope.launchCatching(snackbar) {
                val modulesToUpdate = modules.updates.size
                val (updated, errors) = vm.updateEverything()
                if (modulesToUpdate > 0) {
                    snackbar.showSnackbar(
                        when {
                            errors.isNotEmpty() -> "Модулей обновлено: $updated, ошибок: ${errors.size}. Подробности — в журнале"
                            else -> "Модулей обновлено: $updated"
                        },
                    )
                }
            }
        },
        onTrust = vm::trust,
        onUninstall = vm::uninstall,
        onRefresh = { vm.refresh() },
        onOpenExtension = onOpenExtension,
        onOpenRepos = onOpenRepos,
        onLanguages = { showLanguages = true },
        onPickApk = { picker.launch(arrayOf("application/vnd.android.package-archive", "application/octet-stream")) },
        onAddModule = onOpenRepos,
        hikariPackages = hikariPackages,
        onPickHikari = hikariActions.pickFile,
        onLinkHikari = hikariActions.enterLink,
        onManageHikari = onOpenHikariDetails,
        onOpenSoraDetails = onOpenSoraDetails,
        onUpdateModule = { m ->
            scope.launchCatching(snackbar) {
                val changed = vm.updateModule(m.id)
                snackbar.showSnackbar(if (changed) "Модуль «${m.name}» обновлён" else "«${m.name}»: обновлений нет")
            }
        },
        onAddRepoModule = { item ->
            scope.launchCatching(snackbar) {
                val m = vm.addRepoModule(item.entry)
                snackbar.showSnackbar("Модуль «${m.manifest.sourceName}» добавлен — он в «Моих источниках»")
            }
        },
        onShowHiddenModules = { vm.showHiddenModules.value = it },
        libraryUrl = settings.moduleLibraryUrl,
        onOpenLibrary = { settings.moduleLibraryUrl?.let(onOpenModuleLibrary) },
        onBack = onBack,
        embedded = embedded,
        options = options,
        onSourcesSort = vm::setSourcesSort,
        onAddonsSort = vm::setAddonsSort,
        onGroupsCollapsed = vm::setGroupsCollapsed,
        onLangFilter = { vm.langFilter.value = it },
        onPinnedOrder = vm::setPinnedOrder,
    )

    if (showLanguages) {
        LanguagesDialog(
            languages = languageOptions,
            enabled = settings.languages,
            onToggle = vm::toggleLanguage,
            onDismiss = { showLanguages = false },
        )
    }
}

@Composable
fun BrowseContent(
    sources: SourcesState,
    extensions: ExtensionsState,
    modules: ModulesState,
    tab: Int,
    onTab: (Int) -> Unit,
    onOpenSource: (Long, Boolean) -> Unit,
    onOpenSearch: () -> Unit,
    onTogglePin: (Long) -> Unit,
    onQuery: (String) -> Unit,
    onInstall: (AvailableExtension) -> Unit,
    onUpdate: (InstalledExtension) -> Unit,
    onUpdateAll: () -> Unit,
    onTrust: (UntrustedExtension) -> Unit,
    onUninstall: (String, Boolean) -> Unit,
    onRefresh: () -> Unit,
    onOpenExtension: (String) -> Unit,
    onOpenRepos: () -> Unit,
    onLanguages: () -> Unit,
    onPickApk: () -> Unit,
    onAddModule: () -> Unit = {},
    onUpdateModule: (ModuleItem) -> Unit = {},
    onOpenSoraDetails: (Long) -> Unit = {},
    onAddRepoModule: (RepoModuleItem) -> Unit = {},
    onShowHiddenModules: (Boolean) -> Unit = {},
    libraryUrl: String? = null,
    onOpenLibrary: () -> Unit = {},
    onBack: (() -> Unit)? = null,
    embedded: Boolean = false,
    options: BrowseOptions = BrowseOptions(),
    onSourcesSort: (SourcesSort) -> Unit = {},
    onAddonsSort: (AddonsSort) -> Unit = {},
    onGroupsCollapsed: (Collection<String>, Boolean) -> Unit = { _, _ -> },
    onLangFilter: (String?) -> Unit = {},
    onPinnedOrder: (List<Long>) -> Unit = {},
    hikariPackages: List<HikariSourceManager.Installed> = emptyList(),
    onPickHikari: (() -> Unit)? = null,
    onLinkHikari: (() -> Unit)? = null,
    onManageHikari: (Long) -> Unit = {},
) {
    val updates = extensions.updates.size + modules.updates.size
    Column(Modifier.fillMaxSize()) {
        if (embedded) {
            // Under the home switch: no title, the tabs share one row with the buttons.
            Row(Modifier.padding(start = 16.dp, end = 16.dp, top = 6.dp, bottom = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                SegmentedTabs(
                    titles = listOf("Мои источники", "Расширения" + if (updates > 0) " · $updates" else ""),
                    selected = tab,
                    onSelect = onTab,
                    modifier = Modifier.weight(1f),
                )
                Spacer(Modifier.width(8.dp))
                GlassIconButton(Icons.Rounded.Translate, "Языки", onLanguages, size = 40.dp)
                Spacer(Modifier.width(8.dp))
                AddMenuButton(
                    hasLibrary = libraryUrl != null,
                    onAddModule = onAddModule,
                    onOpenLibrary = onOpenLibrary,
                    onOpenRepos = onOpenRepos,
                    onPickApk = onPickApk,
                    onPickHikari = onPickHikari,
                    onLinkHikari = onLinkHikari,
                )
            }
        } else Column(Modifier.statusBarsPadding().padding(start = if (onBack != null) 12.dp else 16.dp, end = 16.dp, top = 12.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                if (onBack != null) {
                    GlassIconButton(Icons.AutoMirrored.Rounded.ArrowBack, "Назад", onBack, size = 42.dp)
                    Spacer(Modifier.width(12.dp))
                }
                Text("Источники", style = MaterialTheme.typography.headlineMedium, modifier = Modifier.weight(1f))
                GlassIconButton(Icons.Rounded.Translate, "Языки", onLanguages, size = 40.dp)
                Spacer(Modifier.width(8.dp))
                AddMenuButton(
                    hasLibrary = libraryUrl != null,
                    onAddModule = onAddModule,
                    onOpenLibrary = onOpenLibrary,
                    onOpenRepos = onOpenRepos,
                    onPickApk = onPickApk,
                    onPickHikari = onPickHikari,
                    onLinkHikari = onLinkHikari,
                )
            }
            Spacer(Modifier.height(14.dp))
            SegmentedTabs(
                titles = listOf("Мои источники", "Расширения и модули" + if (updates > 0) " · $updates" else ""),
                selected = tab,
                onSelect = onTab,
                modifier = Modifier.padding(bottom = 4.dp),
            )
        }
        Crossfade(tab, label = "browseTab") { t ->
            if (t == 0) {
                SourcesTab(
                    state = sources,
                    options = options,
                    onOpenSource = onOpenSource,
                    onOpenSearch = onOpenSearch,
                    onTogglePin = onTogglePin,
                    onGoExtensions = { onTab(1) },
                    onLanguages = onLanguages,
                    onSort = onSourcesSort,
                    onGroupsCollapsed = onGroupsCollapsed,
                    onLangFilter = onLangFilter,
                    onPinnedOrder = onPinnedOrder,
                )
            } else {
                AddonsTab(
                    state = extensions,
                    modules = modules,
                    options = options,
                    onQuery = onQuery,
                    onInstall = onInstall,
                    onUpdate = onUpdate,
                    onUpdateAll = onUpdateAll,
                    onTrust = onTrust,
                    onUninstall = onUninstall,
                    onRefresh = onRefresh,
                    onOpenExtension = onOpenExtension,
                    onOpenRepos = onOpenRepos,
                    onUpdateModule = onUpdateModule,
                    onOpenSoraDetails = onOpenSoraDetails,
                    onAddRepoModule = onAddRepoModule,
                    onShowHiddenModules = onShowHiddenModules,
                    onSort = onAddonsSort,
                    onGroupsCollapsed = onGroupsCollapsed,
                    onLangFilter = onLangFilter,
                    hikariPackages = hikariPackages,
                    onManageHikari = onManageHikari,
                )
            }
        }
    }
}

/** «+»: everything that adds sources — modules, the module library, repositories and APK files. */
@Composable
private fun AddMenuButton(
    hasLibrary: Boolean,
    onAddModule: () -> Unit,
    onOpenLibrary: () -> Unit,
    onOpenRepos: () -> Unit,
    onPickApk: () -> Unit,
    onPickHikari: (() -> Unit)?,
    onLinkHikari: (() -> Unit)?,
) {
    var open by remember { mutableStateOf(false) }
    Box {
        GlassIconButton(Icons.Rounded.Add, "Добавить", { open = true }, size = 40.dp)
        DropdownMenu(expanded = open, onDismissRequest = { open = false }, shape = RoundedCornerShape(corner(16))) {
            DropdownMenuItem(
                text = {
                    Column {
                        Text("Добавить по ссылке")
                        Text("Репозиторий расширений или модуль Sora", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                },
                leadingIcon = { Icon(Icons.Rounded.Link, null) },
                onClick = { open = false; onOpenRepos() },
            )
            if (hasLibrary) {
                DropdownMenuItem(
                    text = { Text("Каталог модулей") },
                    leadingIcon = { Icon(Icons.Rounded.Public, null) },
                    onClick = { open = false; onOpenLibrary() },
                )
            }
            DropdownMenuItem(
                text = { Text("Расширение из APK-файла") },
                leadingIcon = { Icon(Icons.Rounded.FileOpen, null) },
                onClick = { open = false; onPickApk() },
            )
            if (onPickHikari != null) {
                DropdownMenuItem(
                    text = { Text("Hikari Source из файла .hikari") },
                    leadingIcon = { Icon(Icons.Rounded.FileOpen, null) },
                    onClick = { open = false; onPickHikari() },
                )
            }
            if (onLinkHikari != null) {
                DropdownMenuItem(
                    text = { Text("Hikari Source по HTTPS-ссылке") },
                    leadingIcon = { Icon(Icons.Rounded.Link, null) },
                    onClick = { open = false; onLinkHikari() },
                )
            }
        }
    }
}
