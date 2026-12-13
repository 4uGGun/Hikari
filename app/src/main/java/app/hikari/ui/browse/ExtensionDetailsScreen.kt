package app.hikari.ui.browse

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.hikari.container
import app.hikari.ui.components.DrawableIcon
import app.hikari.util.languageLabel
import eu.kanade.tachiyomi.animesource.AnimeCatalogueSource
import eu.kanade.tachiyomi.animesource.ConfigurableAnimeSource

@Composable
fun ExtensionDetailsScreen(
    pkgName: String,
    onBack: () -> Unit,
    onOpenSource: (Long) -> Unit,
    onOpenPrefs: (Long) -> Unit,
) {
    val manager = LocalContext.current.container.extensions
    val installed by manager.installed.collectAsStateWithLifecycle()
    val steps by manager.installSteps.collectAsStateWithLifecycle()
    val ext = installed.firstOrNull { it.pkgName == pkgName }
    var confirmUninstall by rememberSaveable(pkgName) { mutableStateOf(false) }
    var uninstallRequested by rememberSaveable(pkgName) { mutableStateOf(false) }
    LaunchedEffect(ext == null, uninstallRequested) {
        if (ext == null && uninstallRequested) onBack()
    }
    if (ext == null) {
        AddonNotFound(onBack)
        return
    }

    val updating = steps[ext.pkgName] != null
    AddonDetailsContent(
        name = ext.name,
        kind = "Aniyomi",
        version = ext.versionName.takeIf { it.isNotBlank() }?.let(::versionText),
        language = languageLabel(ext.lang),
        description = ext.pkgName,
        badges = listOfNotNull(if (ext.isShared) "Системное" else "Внутреннее", "18+".takeIf { ext.isNsfw }),
        icon = { DrawableIcon(ext.icon, size = 56.dp, fallbackUrl = ext.iconUrl) },
        onBack = onBack,
        onRemove = { confirmUninstall = true },
        busy = updating,
        update = if (ext.hasUpdate) AddonUpdate(
            label = if (updating) "Обновляется..." else "Обновить",
            busy = updating,
            available = true,
            onClick = { manager.available.value.firstOrNull { it.pkgName == pkgName }?.let { manager.install(it) } },
        ) else null,
        sources = ext.sources.map { source ->
            AddonSourceAction(
                id = source.id,
                name = source.name,
                language = languageLabel(source.lang),
                onOpen = if (source is AnimeCatalogueSource) ({ onOpenSource(source.id) }) else null,
                onSettings = if (source is ConfigurableAnimeSource) ({ onOpenPrefs(source.id) }) else null,
            )
        },
    )

    if (confirmUninstall) {
        ConfirmAddonRemoval(ext.name, onDismiss = { confirmUninstall = false }) {
            confirmUninstall = false
            uninstallRequested = true
            manager.uninstall(ext.pkgName, ext.isShared)
        }
    }
}
