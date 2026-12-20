package app.hikari.ui.settings

import android.webkit.CookieManager
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowForward
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material.icons.rounded.Palette
import androidx.compose.material.icons.rounded.Apps
import androidx.compose.material.icons.rounded.TravelExplore
import androidx.compose.material.icons.rounded.Extension
import androidx.compose.material.icons.rounded.Notifications
import androidx.compose.material.icons.rounded.Backup
import androidx.compose.material.icons.rounded.Storage
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material.icons.rounded.History
import androidx.compose.material.icons.rounded.CloudDownload
import androidx.compose.material.icons.rounded.QueryStats
import androidx.compose.material.icons.rounded.ViewCarousel
import androidx.compose.material.icons.rounded.Wifi
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import app.hikari.data.ExtensionInstallerMode
import app.hikari.catalog.Shikimori
import app.hikari.ui.theme.corner
import app.hikari.util.plural
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Remove
import androidx.compose.runtime.mutableIntStateOf
import kotlin.math.roundToInt
import app.hikari.ui.player.nearestIndex
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.hikari.container
import app.hikari.data.AppSettings
import app.hikari.data.SettingsRepository
import app.hikari.data.UPDATE_INTERVALS
import app.hikari.ui.updates.rememberNotificationPermission
import app.hikari.ui.LocalBottomBarPadding
import app.hikari.ui.LocalSnackbar
import app.hikari.ui.components.Pill
import app.hikari.ui.components.ScreenHeader
import app.hikari.ui.theme.Accents
import app.hikari.ui.theme.Hikari
import coil3.SingletonImageLoader
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import android.content.Intent
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.TextButton
import app.hikari.backup.Backup
import app.hikari.backup.BackupManager
import app.hikari.util.readableMessage
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import app.hikari.catalog.ShikimoriAccount
import app.hikari.data.InfoSource
import app.hikari.data.RatingSource

@Composable
fun SettingsScreen(
    onOpenSources: () -> Unit,
    onOpenRepos: () -> Unit,
    onOpenAbout: () -> Unit,
    onOpenJournal: () -> Unit,
    onOpenModuleLibrary: (String) -> Unit,
    onOpenTabs: () -> Unit = {},
    onOpenTheme: () -> Unit = {},
    onOpenStats: () -> Unit = {},
    onOpenNetwork: () -> Unit = {},
    category: SettingsCategory? = null,
    onBack: (() -> Unit)? = null,
    onOpenCategory: (SettingsCategory) -> Unit = {},
) {
    val context = LocalContext.current
    val repo = context.container.settings
    val settings by repo.state.collectAsStateWithLifecycle()
    val snackbar = LocalSnackbar.current
    val scope = rememberCoroutineScope()
    val c = context.container
    val installed by c.extensions.installed.collectAsStateWithLifecycle()
    val modules by c.sora.modules.collectAsStateWithLifecycle()
    val permission = rememberNotificationPermission()

    // Backups run in the app scope: leaving the screen must not stop them halfway.
    fun inBackground(block: suspend () -> String) {
        c.scope.launch(Dispatchers.Main) { snackbar.showSnackbar(block()) }
    }
    var pendingRestore by remember { mutableStateOf<Backup?>(null) }
    val exportBackup = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument(BackupManager.MIME)) { uri ->
        if (uri != null) {
            inBackground {
                runCatching { c.backup.exportTo(uri) }.fold(
                    { "Копия сохранена: ${plural(it.anime.size, "тайтл", "тайтла", "тайтлов")}" },
                    { "Не удалось сохранить копию: ${it.readableMessage()}" },
                )
            }
        }
    }
    val importBackup = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            scope.launch {
                runCatching { c.backup.read(uri) }
                    .onSuccess { pendingRestore = it }
                    .onFailure { snackbar.showSnackbar("Не удалось прочитать копию: ${it.readableMessage()}") }
            }
        }
    }
    val pickBackupFolder = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        if (uri != null) {
            val flags = Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
            val resolver = context.contentResolver
            if (runCatching { resolver.takePersistableUriPermission(uri, flags) }.isFailure) {
                scope.launch { snackbar.showSnackbar("Нет доступа к этой папке — выберите другую") }
            } else {
                settings.backupFolder?.takeIf { it != uri.toString() }?.let { old ->
                    runCatching { resolver.releasePersistableUriPermission(Uri.parse(old), flags) }
                }
                repo.setBackupFolder(uri.toString())
                repo.setAutoBackup(true)
                inBackground {
                    runCatching { c.backup.writeToFolder(uri) }.fold(
                        { name ->
                            repo.saveLastBackupAt(System.currentTimeMillis())
                            "Автокопия включена, первая уже в папке: $name"
                        },
                        { "Папка выбрана, но записать в неё не вышло: ${it.readableMessage()}" },
                    )
                }
            }
        }
    }
    val shikimoriUser by c.shikimoriAccount.user.collectAsStateWithLifecycle()
    var confirmShikimoriLogout by remember { mutableStateOf(false) }
    if (confirmShikimoriLogout) {
        AlertDialog(
            onDismissRequest = { confirmShikimoriLogout = false },
            title = { Text("Выйти из ${ShikimoriAccount.TITLE}?") },
            text = { Text("Серии перестанут отмечаться в списке. Сам список на сайте не изменится.") },
            confirmButton = {
                TextButton(onClick = {
                    confirmShikimoriLogout = false
                    c.shikimoriAccount.logout()
                }) { Text("Выйти") }
            },
            dismissButton = { TextButton(onClick = { confirmShikimoriLogout = false }) { Text("Отмена") } },
        )
    }
    pendingRestore?.let { backup ->
        RestoreDialog(
            backup = backup,
            onDismiss = { pendingRestore = null },
            onConfirm = {
                pendingRestore = null
                inBackground {
                    runCatching { c.backup.restore(backup) }.fold(
                        { "Восстановлено — ${it.summary()}" },
                        { "Не удалось восстановить: ${it.readableMessage()}" },
                    )
                }
            },
        )
    }
    SettingsContent(
        category = category,
        onBack = onBack,
        onOpenCategory = onOpenCategory,
        settings = settings,
        torrents = { TorrentGroup(settings, repo, c.torrServer) },
        notificationsAllowed = permission.granted,
        onAllowNotifications = permission::request,
        repo = repo,
        sourcesSummary = sourcesSummary(installed.size, modules.size),
        onOpenSources = onOpenSources,
        onOpenModuleLibrary = { settings.moduleLibraryUrl?.let(onOpenModuleLibrary) },
        onOpenRepos = onOpenRepos,
        onOpenAbout = onOpenAbout,
        onOpenJournal = onOpenJournal,
        onOpenTabs = onOpenTabs,
        onOpenTheme = onOpenTheme,
        onOpenStats = onOpenStats,
        onOpenNetwork = onOpenNetwork,
        networkSummary = run {
            val tunnel by c.net.tunnel.state.collectAsStateWithLifecycle()
            val systemVpn by c.net.systemVpnActive.collectAsStateWithLifecycle()
            "Сейчас " + routeText(settings.network, tunnel, systemVpn)
        },
        onClearImages = {
            scope.launch {
                withContext(Dispatchers.IO) {
                    SingletonImageLoader.get(context).diskCache?.clear()
                    SingletonImageLoader.get(context).memoryCache?.clear()
                }
                snackbar.showSnackbar("Кэш обложек очищен")
            }
        },
        onCleanup = {
            scope.launch {
                val n = withContext(Dispatchers.IO) { context.container.library.animeDao.deleteUnused() }
                snackbar.showSnackbar("Удалено записей: $n")
            }
        },
        onClearCookies = {
            CookieManager.getInstance().removeAllCookies(null)
            scope.launch { snackbar.showSnackbar("Cookies удалены") }
        },
        onExportBackup = { exportBackup.launch(BackupManager.fileName()) },
        onImportBackup = { importBackup.launch(arrayOf("*/*")) },
        onPickBackupFolder = { pickBackupFolder.launch(settings.backupFolder?.let(Uri::parse)) },
        shikimoriAvailable = c.shikimoriAccount.available,
        shikimoriUser = shikimoriUser?.nickname,
        onShikimoriLogin = {
            val opened = runCatching {
                val page = Intent(Intent.ACTION_VIEW, Uri.parse(c.shikimoriAccount.authorizeUrl()))
                context.startActivity(page.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            }.isSuccess
            if (!opened) scope.launch { snackbar.showSnackbar("Не нашлось браузера, чтобы открыть ${ShikimoriAccount.TITLE}") }
        },
        onShikimoriLogout = { confirmShikimoriLogout = true },
    )
}

@Composable
private fun RestoreDialog(backup: Backup, onDismiss: () -> Unit, onConfirm: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Восстановить из копии?") },
        text = { Text(restoreDescription(backup)) },
        confirmButton = { TextButton(onClick = onConfirm) { Text("Восстановить") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Отмена") } },
    )
}

internal fun restoreDescription(backup: Backup): String = buildString {
    if (backup.createdAt > 0) {
        append("Копия от ")
        append(SimpleDateFormat("d MMMM yyyy, HH:mm", Locale.forLanguageTag("ru")).format(Date(backup.createdAt)))
        if (backup.appVersion.isNotBlank()) append(" (Hikari ${backup.appVersion})")
        append(".\n")
    }
    append("В ней ")
    append(
        listOfNotNull(
            plural(backup.favorites, "тайтл", "тайтла", "тайтлов") + " в библиотеке",
            plural(backup.episodes.size, "серия", "серии", "серий") + " с историей",
            backup.modules.size.takeIf { it > 0 }?.let { plural(it, "модуль", "модуля", "модулей") },
            backup.extensions.size.takeIf { it > 0 }?.let { plural(it, "расширение", "расширения", "расширений") },
        ).joinToString(", "),
    )
    append(".\n\nТекущие данные не удаляются — копия добавится к ним. Настройки станут как в копии.")
}

internal fun backupStatus(lastBackupAt: Long): String =
    if (lastBackupAt <= 0) "Копий ещё не было"
    else "Последняя: " + SimpleDateFormat("d MMM, HH:mm", Locale.forLanguageTag("ru")).format(Date(lastBackupAt))

internal fun sourcesSummary(extensions: Int, modules: Int): String =
    listOfNotNull(
        extensions.takeIf { it > 0 }?.let { plural(it, "расширение", "расширения", "расширений") },
        modules.takeIf { it > 0 }?.let { plural(it, "модуль Sora", "модуля Sora", "модулей Sora") },
    ).joinToString(", ").ifEmpty { "Пока не добавлены — без них серии не найти" }

@Composable
fun SettingsContent(
    settings: AppSettings,
    repo: SettingsRepository?,
    /** Kept for screenshot/test callers; language selection lives in «Источники». */
    languages: List<String> = emptyList(),
    onOpenRepos: () -> Unit,
    onOpenAbout: () -> Unit,
    onOpenJournal: () -> Unit,
    onClearImages: () -> Unit,
    onCleanup: () -> Unit,
    onClearCookies: () -> Unit,
    onOpenSources: () -> Unit = {},
    onOpenModuleLibrary: () -> Unit = {},
    sourcesSummary: String? = null,
    onOpenTabs: () -> Unit = {},
    onOpenTheme: () -> Unit = {},
    onOpenStats: () -> Unit = {},
    /** «Сеть»: DNS, a proxy, the tunnel; [networkSummary] — which way the app goes now. */
    onOpenNetwork: () -> Unit = {},
    networkSummary: String? = null,
    notificationsAllowed: Boolean = true,
    onAllowNotifications: () -> Unit = {},
    onExportBackup: () -> Unit = {},
    onImportBackup: () -> Unit = {},
    onPickBackupFolder: () -> Unit = {},
    shikimoriAvailable: Boolean = false,
    shikimoriUser: String? = null,
    onShikimoriLogin: () -> Unit = {},
    onShikimoriLogout: () -> Unit = {},
    /** «Торренты»: TorrServer and its state (needs the running app). */
    torrents: (@Composable () -> Unit)? = null,
    category: SettingsCategory? = null,
    onBack: (() -> Unit)? = null,
    onOpenCategory: (SettingsCategory) -> Unit = {},
) {
    val bottom = LocalBottomBarPadding.current
    Column(Modifier.fillMaxSize()) {
        ScreenHeader(category?.title ?: "Настройки", onBack = onBack)
        if (category == SettingsCategory.ICON) {
            LauncherIconPicker(bottom)
            return@Column
        }
        LazyColumn(
            contentPadding = PaddingValues(start = 16.dp, end = 16.dp, bottom = bottom),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            if (category == null) {
                item {
                    Group("Разделы настроек") {
                        NavRow("Сеть", networkSummary ?: "DNS, прокси и туннель", onOpenNetwork)
                        SettingsCategory.entries.forEach { section ->
                            NavRow(section.title, section.description) {
                                when (section) {
                                    SettingsCategory.APPEARANCE -> onOpenTheme()
                                    SettingsCategory.APP -> onOpenJournal()
                                    else -> onOpenCategory(section)
                                }
                            }
                        }
                    }
                }
            }
            if (category == SettingsCategory.APPEARANCE) item {
                Group("Оформление") {
                    ThemeRow(settings, onOpenTheme)
                }
            }
            if (category == SettingsCategory.TORRENTS && torrents != null) item { torrents() }
            if (category == SettingsCategory.CATALOG) item {
                Group("Каталог") {
                    val mirrors = Shikimori.MIRRORS
                    ChoiceRow(
                        "Зеркало Shikimori",
                        mirrors,
                        mirrors.indexOf(settings.shikimoriMirror),
                        description = "Откуда загружаются лента, поиск и описания. Если зеркало недоступно, Hikari сам попробует остальные.",
                    ) { repo?.setShikimoriMirror(mirrors[it]) }
                    val ripSite = ShikimoriAccount.TITLE
                    when {
                        shikimoriUser != null -> NavRow("Аккаунт $ripSite", "$shikimoriUser — нажмите, чтобы выйти", onShikimoriLogout)
                        shikimoriAvailable -> NavRow("Войти в $ripSite", "Досмотренные серии будут отмечаться в вашем списке на сайте", onShikimoriLogin)
                        else -> NavRow("Аккаунт $ripSite", "В этой сборке вход выключен: нет ключа приложения $ripSite (как добавить — в README)") {}
                    }
                    SwitchRow(
                        "Отмечать просмотренное",
                        if (shikimoriUser == null) "Нужен вход в $ripSite" else "Досмотренная серия — в «Смотрю», последняя — в «Просмотрено»",
                        settings.shikimoriSync && shikimoriUser != null,
                        enabled = shikimoriUser != null,
                    ) { repo?.setShikimoriSync(it) }
                }
            }
            if (category == SettingsCategory.NOTIFICATIONS) item {
                Group("Уведомления") {
                    val hours = settings.updateIntervalHours
                    ChoiceRow(
                        "Проверять новые серии",
                        UPDATE_INTERVALS.map { if (it == 0) "Вручную" else "$it ч" },
                        UPDATE_INTERVALS.indexOf(hours),
                        description = if (hours == 0) {
                            "Только по кнопке на вкладке «Уведомления» или в «Библиотеке»"
                        } else {
                            "Тайтлы из библиотеки проверяются в фоне раз в $hours ч, когда есть интернет"
                        },
                    ) { repo?.setUpdateInterval(UPDATE_INTERVALS[it]) }
                    SwitchRow(
                        "Уведомлять о новых сериях",
                        when {
                            hours == 0 -> "Нужна автопроверка"
                            settings.notifyNewEpisodes && !notificationsAllowed -> "Уведомления запрещены в Android — нажмите, чтобы разрешить"
                            else -> "Сообщение, когда у тайтла из библиотеки выходит серия"
                        },
                        settings.notifyNewEpisodes && notificationsAllowed && hours > 0,
                        enabled = hours > 0,
                    ) { on ->
                        repo?.setNotifyNewEpisodes(on)
                        if (on && !notificationsAllowed) onAllowNotifications()
                    }
                }
            }
            if (category == SettingsCategory.TABS) item {
                Group("Активность") {
                    SwitchRow(
                        "Действия свайпом",
                        "В «Новое» и «Истории»: смотреть, отметить просмотренным, добавить в библиотеку или удалить. Действия в меню карточки останутся доступны.",
                        settings.activityCardSwipes,
                    ) { repo?.setActivityCardSwipes(it) }
                }
                Group("Библиотека") {
                    SwitchRow(
                        "Счётчик серий на постерах",
                        "Показывать просмотренные серии из известного количества, например 8 из 12.",
                        settings.libraryShowProgress,
                    ) { repo?.setLibraryShowProgress(it) }
                    SwitchRow(
                        "Переключать списки свайпом",
                        "Проводите влево или вправо по библиотеке, чтобы перейти к соседнему списку.",
                        settings.libraryTabSwipes,
                    ) { repo?.setLibraryTabSwipes(it) }
                }
                Group("Нижняя панель") {
                    NavRow("Порядок и вид вкладок приложения", "Выберите вкладки и настройте панель навигации", onOpenTabs)
                }
            }
            if (category == SettingsCategory.SOURCES) item {
                Group("Источники") {
                    NavRow("Источники и расширения", sourcesSummary ?: "Расширения Aniyomi и модули Sora", onOpenSources)
                    settings.moduleLibraryUrl?.let { url ->
                        NavRow("Каталог модулей Sora", url.toHttpUrlOrNull()?.host ?: url, onOpenModuleLibrary)
                    }
                    SwitchRow(
                        "Выбирать закреплённый источник",
                        "На странице аниме сразу брать первый закреплённый источник, где есть тайтл, а если его там нет — следующий",
                        settings.preferPinnedSource,
                    ) { repo?.setPreferPinnedSource(it) }
                    NavRow("Репозитории и модули", "Одно поле для ссылок: репозитории Aniyomi и модули Sora", onOpenRepos)
                    ChoiceRow(
                        "Установка расширений",
                        ExtensionInstallerMode.entries.map { it.title },
                        ExtensionInstallerMode.entries.indexOf(settings.extensionInstaller),
                        description = settings.extensionInstaller.description,
                    ) { repo?.setExtensionInstaller(ExtensionInstallerMode.entries[it]) }
                    SwitchRow("Показывать 18+", "Расширения и тайтлы каталога для взрослых", settings.showNsfw) { repo?.setShowNsfw(it) }
                }
            }
            if (category == SettingsCategory.CATALOG) item {
                Group("Оценки и описание") {
                    ChoiceRow(
                        "Оценка",
                        RatingSource.entries.map { it.title },
                        RatingSource.entries.indexOf(settings.scoreSource),
                        description = "Чья оценка на постерах Главной, на странице аниме и в сортировке библиотеки «По оценке». MyAnimeList и AniList подгружаются чуть позже",
                    ) { repo?.setScoreSource(RatingSource.entries[it]) }
                    ChoiceRow(
                        "Описание и жанры",
                        InfoSource.entries.map { it.title },
                        InfoSource.entries.indexOf(settings.infoSource),
                        description = if (settings.infoSource == InfoSource.SHIKIMORI) "На русском"
                        else "На английском: русских описаний там нет. Название остаётся с Shikimori",
                    ) { repo?.setInfoSource(InfoSource.entries[it]) }
                }
            }
            if (category == SettingsCategory.BACKUP) item {
                Group("Резервная копия") {
                    NavRow("Сохранить копию", "Библиотека, история, репозитории, модули и настройки — в один файл", onExportBackup)
                    NavRow("Восстановить из копии", "Данные из файла добавятся к текущим", onImportBackup)
                    val folder = settings.backupFolder
                    SwitchRow(
                        "Автокопия раз в день",
                        if (folder == null) "Нужно выбрать папку — там хранятся последние ${BackupManager.KEEP_AUTO} копий"
                        else "Последние ${BackupManager.KEEP_AUTO} копий в папке «${BackupManager.folderName(folder)}»",
                        settings.autoBackup && folder != null,
                    ) { on -> if (on && folder == null) onPickBackupFolder() else repo?.setAutoBackup(on) }
                    if (folder != null) NavRow("Папка для автокопий", backupStatus(settings.lastBackupAt), onPickBackupFolder)
                }
            }
            if (category == SettingsCategory.DATA) item {
                Group("Данные") {
                    NavRow("Очистить кэш обложек", null, onClearImages)
                    NavRow("Удалить неиспользуемые тайтлы", "Не в библиотеке и без истории", onCleanup)
                    NavRow("Удалить cookies WebView", "Если источник «застрял» на проверке", onClearCookies)
                }
            }
            if (category == SettingsCategory.APP) item {
                Group("Журнал") {
                    NavRow("Журнал", "Ошибки и события — пригодится, если что-то не работает", onOpenJournal)
                }
            }
        }
    }
}

/** «Тема и раскладка»: a small picture of the theme, its name and the mode — the way into the theme studio. */
@Composable
private fun ThemeRow(settings: AppSettings, onClick: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().clickable(onClick = onClick).padding(horizontal = 16.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        ThemeSwatches(settings.theme, Hikari.colors.isDark, Modifier.width(76.dp).height(46.dp))
        Spacer(Modifier.width(14.dp))
        Column(Modifier.weight(1f)) {
            Text("Тема и раскладка", style = MaterialTheme.typography.titleSmall)
            Text(
                "${settings.theme.name} · ${settings.themeMode.title.lowercase()}" + if (settings.amoled) " · AMOLED" else "",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
            )
        }
        Icon(Icons.AutoMirrored.Rounded.ArrowForward, null, tint = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.size(20.dp))
    }
}

@Composable
fun Group(title: String, content: @Composable ColumnScope.() -> Unit) {
    Column {
        Text(
            title,
            style = MaterialTheme.typography.labelLarge,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(start = 6.dp, bottom = 8.dp, top = 6.dp),
        )
        Column(
            Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(corner(22)))
                .background(MaterialTheme.colorScheme.surfaceContainer)
                .padding(vertical = 6.dp),
            content = content,
        )
    }
}

@Composable
fun SwitchRow(title: String, subtitle: String?, checked: Boolean, enabled: Boolean = true, onChange: (Boolean) -> Unit) {
    Row(
        Modifier.fillMaxWidth().clickable(enabled = enabled) { onChange(!checked) }.padding(horizontal = 16.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.onSurface.copy(alpha = if (enabled) 1f else 0.5f))
            if (subtitle != null) Text(subtitle, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Spacer(Modifier.width(12.dp))
        Switch(
            checked = checked,
            onCheckedChange = onChange,
            enabled = enabled,
            colors = SwitchDefaults.colors(uncheckedBorderColor = Color.Transparent, uncheckedTrackColor = MaterialTheme.colorScheme.surfaceContainerHighest),
        )
    }
}

@Composable
fun NavRow(title: String, subtitle: String?, onClick: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().clickable(onClick = onClick).padding(horizontal = 16.dp, vertical = 14.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        val icon = when (title) {
            "Оформление" -> Icons.Rounded.Palette
            SettingsCategory.ICON.title -> Icons.Rounded.Apps
            "Сеть" -> Icons.Rounded.Wifi
            "Каталог и профиль" -> Icons.Rounded.TravelExplore
            "Источники" -> Icons.Rounded.Extension
            "Торренты", "Резервные копии" -> Icons.Rounded.CloudDownload
            "Уведомления" -> Icons.Rounded.Notifications
            "Активность" -> Icons.Rounded.History
            "Вкладки" -> Icons.Rounded.ViewCarousel
            "Данные и память" -> Icons.Rounded.Storage
            "Приложение" -> Icons.Rounded.Info
            "Настройки" -> Icons.Rounded.Settings
            "Вкладки и панель" -> Icons.Rounded.Settings
            "Источники и расширения", "Каталог модулей Sora" -> Icons.Rounded.Extension
            "Репозитории и модули" -> Icons.Rounded.CloudDownload
            "Статистика" -> Icons.Rounded.QueryStats
            "Сохранить копию", "Восстановить из копии", "Папка для автокопий" -> Icons.Rounded.Backup
            "Очистить кэш обложек", "Удалить неиспользуемые тайтлы", "Удалить cookies WebView" -> Icons.Rounded.Storage
            "Журнал", "О приложении" -> Icons.Rounded.Info
            else -> null
        }
        if (icon != null) {
            Box(
                Modifier.size(42.dp).clip(RoundedCornerShape(14.dp)).background(MaterialTheme.colorScheme.primaryContainer),
                contentAlignment = Alignment.Center,
            ) { Icon(icon, null, Modifier.size(21.dp), tint = MaterialTheme.colorScheme.onPrimaryContainer) }
            Spacer(Modifier.width(14.dp))
        }
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.titleSmall)
            if (subtitle != null) Text(subtitle, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Icon(Icons.AutoMirrored.Rounded.ArrowForward, null, tint = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.size(20.dp))
    }
}

/** Many values: a slider for the rough value, −/+ for the exact one; saved when the finger is lifted. */
@Composable
fun SliderRow(
    title: String,
    description: String?,
    values: List<Int>,
    value: Int,
    valueText: (Int) -> String,
    startLabel: String? = null,
    endLabel: String? = null,
    onChange: (Int) -> Unit,
) {
    var shown by remember(values, value) { mutableIntStateOf(nearestIndex(values, value)) }
    val colors = Hikari.colors
    fun stepBy(delta: Int) {
        val next = (shown + delta).coerceIn(0, values.lastIndex)
        if (next == shown) return
        shown = next
        onChange(values[next])
    }

    @Composable
    fun StepIcon(icon: ImageVector, label: String, enabled: Boolean, delta: Int) {
        Box(
            Modifier
                .size(36.dp)
                .clip(CircleShape)
                .background(MaterialTheme.colorScheme.surfaceContainerHigh)
                .clickable(enabled = enabled, onClickLabel = label) { stepBy(delta) }
                .alpha(if (enabled) 1f else 0.35f),
            contentAlignment = Alignment.Center,
        ) { Icon(icon, contentDescription = label, modifier = Modifier.size(20.dp), tint = MaterialTheme.colorScheme.onSurface) }
    }

    Column(Modifier.fillMaxWidth().padding(vertical = 10.dp)) {
        Row(Modifier.padding(horizontal = 16.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(title, style = MaterialTheme.typography.titleSmall)
                if (description != null) {
                    Text(description, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
            Spacer(Modifier.width(10.dp))
            Text(valueText(values[shown]), style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
        }
        Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            StepIcon(Icons.Rounded.Remove, "Меньше", shown > 0, -1)
            Slider(
                value = shown.toFloat(),
                onValueChange = { shown = it.roundToInt().coerceIn(0, values.lastIndex) },
                onValueChangeFinished = { if (values[shown] != value) onChange(values[shown]) },
                valueRange = 0f..values.lastIndex.toFloat(),
                colors = SliderDefaults.colors(
                    thumbColor = colors.cta,
                    activeTrackColor = colors.cta,
                    inactiveTrackColor = MaterialTheme.colorScheme.surfaceContainerHigh,
                ),
                modifier = Modifier
                    .weight(1f)
                    .padding(horizontal = 6.dp)
                    .semantics { stateDescription = valueText(values[shown]) },
            )
            StepIcon(Icons.Rounded.Add, "Больше", shown < values.lastIndex, 1)
        }
        if (startLabel != null || endLabel != null) {
            Row(Modifier.fillMaxWidth().padding(horizontal = 58.dp)) {
                Text(startLabel.orEmpty(), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Spacer(Modifier.weight(1f))
                Text(endLabel.orEmpty(), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }
}

@Composable
fun ChoiceRow(title: String, options: List<String>, selected: Int, description: String? = null, onSelect: (Int) -> Unit) {
    Column(Modifier.fillMaxWidth().padding(vertical = 10.dp)) {
        Text(title, style = MaterialTheme.typography.titleSmall, modifier = Modifier.padding(horizontal = 16.dp))
        if (description != null) {
            Text(
                description,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(horizontal = 16.dp),
            )
        }
        Spacer(Modifier.height(10.dp))
        LazyRow(contentPadding = PaddingValues(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            items(options.size) { i -> Pill(options[i], selected = i == selected, onClick = { onSelect(i) }) }
        }
    }
}
