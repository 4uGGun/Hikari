package app.hikari.ui.browse

import android.content.ClipData
import android.content.ClipboardManager
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import app.hikari.container
import app.hikari.ui.LocalSnackbar
import app.hikari.ui.components.DrawableIcon
import app.hikari.ui.launchCatching
import app.hikari.util.languageLabel
import kotlinx.coroutines.launch

@Composable
internal fun HikariAddonDetailsScreen(
    sourceId: Long,
    onBack: () -> Unit,
    onOpenSource: (Long) -> Unit,
    onOpenPrefs: (Long) -> Unit,
) {
    val manager = LocalContext.current.container.hikariSources
    val installed by manager.installed.collectAsStateWithLifecycle()
    val item = installed.firstOrNull { it.manifest.sourceId == sourceId }
    if (item == null) {
        AddonNotFound(onBack)
        return
    }

    val manifest = item.manifest
    val scope = rememberCoroutineScope()
    val snackbar = LocalSnackbar.current
    var busy by remember(sourceId) { mutableStateOf(false) }
    var confirmRemove by rememberSaveable(sourceId) { mutableStateOf(false) }

    fun runAction(action: suspend () -> Unit) {
        if (busy) return
        busy = true
        scope.launchCatching(snackbar) {
            try {
                action()
            } finally {
                busy = false
            }
        }
    }

    val language = languageLabel(manifest.lang)
    val hasSettings = manifest.settings.isNotEmpty() || manifest.loginUrl != null
    AddonDetailsContent(
        name = manifest.name,
        kind = "Hikari Source",
        version = "v${manifest.version}",
        language = language,
        description = manifest.author?.takeIf { it.isNotBlank() }?.let { "Автор: $it" } ?: manifest.id,
        info = manifest.domains.takeIf { it.isNotEmpty() }?.joinToString("\n", prefix = "Разрешённые HTTPS-домены:\n"),
        icon = { DrawableIcon(null, size = 56.dp) },
        enabled = item.enabled,
        onToggle = { enabled -> runAction { manager.setEnabled(sourceId, enabled) } },
        onBack = onBack,
        onRemove = { confirmRemove = true },
        busy = busy,
        sources = listOf(
            AddonSourceAction(
                id = sourceId,
                name = manifest.name,
                language = language,
                onOpen = if (item.enabled) ({ onOpenSource(sourceId) }) else null,
                onSettings = if (hasSettings) ({ onOpenPrefs(sourceId) }) else null,
                settingsSummary = if (manifest.loginUrl != null) "Вход на сайт" else null,
            ),
        ),
    )
    if (confirmRemove) {
        ConfirmAddonRemoval(manifest.name, onDismiss = { confirmRemove = false }) {
            confirmRemove = false
            runAction {
                manager.remove(sourceId)
                onBack()
            }
        }
    }
}

@Composable
internal fun SoraAddonDetailsScreen(
    moduleId: Long,
    onBack: () -> Unit,
    onOpenSource: (Long) -> Unit,
) {
    val context = LocalContext.current
    val vm: BrowseViewModel = viewModel { BrowseViewModel(context.container) }
    val modules by vm.modules.collectAsStateWithLifecycle()
    val module = modules.modules.firstOrNull { it.id == moduleId }
    if (module == null) {
        AddonNotFound(onBack)
        return
    }

    val scope = rememberCoroutineScope()
    val snackbar = LocalSnackbar.current
    var busy by remember(moduleId) { mutableStateOf(false) }
    var confirmRemove by rememberSaveable(moduleId) { mutableStateOf(false) }

    fun runAction(action: suspend () -> Unit) {
        if (busy) return
        busy = true
        scope.launchCatching(snackbar) {
            try {
                action()
            } finally {
                busy = false
            }
        }
    }

    val language = moduleLanguage(module)
    AddonDetailsContent(
        name = module.name,
        kind = "Sora",
        version = module.version.takeIf { it.isNotBlank() }?.let(::versionText),
        language = language,
        description = module.author.takeIf { it.isNotBlank() }?.let { "Автор: $it" },
        info = module.manifestUrl,
        icon = { DrawableIcon(null, size = 56.dp, fallbackUrl = module.iconUrl) },
        enabled = module.enabled,
        onToggle = { enabled -> runAction { vm.setModuleEnabled(moduleId, enabled) } },
        onBack = onBack,
        onRemove = { confirmRemove = true },
        busy = busy,
        onCopyLink = {
            context.getSystemService(ClipboardManager::class.java)?.setPrimaryClip(ClipData.newPlainText(module.name, module.manifestUrl))
            scope.launch { snackbar.showSnackbar("Ссылка на манифест скопирована") }
        },
        update = AddonUpdate(
            label = when {
                module.updating -> "Обновляется..."
                module.updateVersion != null -> "Обновить до ${versionText(module.updateVersion)}"
                else -> "Проверить обновление"
            },
            busy = module.updating,
            available = module.updateVersion != null,
            onClick = {
                scope.launchCatching(snackbar) {
                    val updated = vm.updateModule(moduleId)
                    snackbar.showSnackbar(if (updated) "Модуль обновлён" else "Обновлений нет")
                }
            },
        ),
        sources = listOf(
            AddonSourceAction(
                id = moduleId,
                name = module.name,
                language = language,
                onOpen = if (module.enabled) ({ onOpenSource(moduleId) }) else null,
            ),
        ),
    )
    if (confirmRemove) {
        ConfirmAddonRemoval(module.name, onDismiss = { confirmRemove = false }) {
            confirmRemove = false
            runAction {
                vm.removeModule(moduleId)
                onBack()
            }
        }
    }
}