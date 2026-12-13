package app.hikari.ui.browse

import android.graphics.drawable.Drawable
import android.net.Uri
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import app.hikari.AppContainer
import app.hikari.extension.AvailableExtension
import app.hikari.extension.FailedExtension
import app.hikari.extension.InstallStep
import app.hikari.extension.InstalledExtension
import app.hikari.extension.UntrustedExtension
import app.hikari.sora.SoraModule
import app.hikari.sora.SoraModuleManager
import app.hikari.sora.SoraRepo
import app.hikari.sora.SoraRepoEntry
import eu.kanade.tachiyomi.animesource.AnimeCatalogueSource
import eu.kanade.tachiyomi.animesource.ConfigurableAnimeSource
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

data class ExtensionsState(
    val updates: List<InstalledExtension> = emptyList(),
    val installed: List<InstalledExtension> = emptyList(),
    val untrusted: List<UntrustedExtension> = emptyList(),
    val failed: List<FailedExtension> = emptyList(),
    /** What can be installed (languages switched off are left out unless searching). */
    val available: List<AvailableExtension> = emptyList(),
    /** The version an update brings: package → version name. */
    val newVersions: Map<String, String> = emptyMap(),
    val steps: Map<String, InstallStep> = emptyMap(),
    val refreshing: Boolean = false,
    val hasRepos: Boolean = false,
    val repoErrors: Map<String, String> = emptyMap(),
    val query: String = "",
    val loaded: Boolean = false,
)

data class SourceItem(
    val id: Long,
    val name: String,
    val lang: String,
    val icon: Drawable?,
    val supportsLatest: Boolean,
    val pinned: Boolean,
    val configurable: Boolean,
    val iconUrl: String? = null,
    val isSora: Boolean = false,
    /** Repository the source came from (for grouping by repositories). */
    val repo: String = "",
    /** When the source was last opened, 0 — never. */
    val openedAt: Long = 0,
)

data class SourcesState(
    /** Pinned sources in the user's order. */
    val pinned: List<SourceItem> = emptyList(),
    /** Everything else; grouped on screen by [app.hikari.data.SourcesSort]. */
    val sources: List<SourceItem> = emptyList(),
    val loaded: Boolean = false,
    /** Installed sources hidden because their language is switched off. */
    val hiddenByLanguage: Int = 0,
) {
    val isEmpty: Boolean get() = pinned.isEmpty() && sources.isEmpty()
}

/** Sorting, folded groups and the flag filter of the «Источники» screen. */
data class BrowseOptions(
    val sourcesSort: app.hikari.data.SourcesSort = app.hikari.data.SourcesSort.LANGUAGE,
    val addonsSort: app.hikari.data.AddonsSort = app.hikari.data.AddonsSort.REPO,
    val collapsed: Set<String> = emptySet(),
    /** Language chosen in the flag filter; null — all. */
    val langFilter: String? = null,
)

data class ModuleItem(
    val id: Long,
    val name: String,
    val version: String,
    val lang: String,
    val language: String,
    val author: String,
    val iconUrl: String?,
    val manifestUrl: String,
    val enabled: Boolean,
    val updating: Boolean,
    /** A newer version on the server, if there is one. */
    val updateVersion: String? = null,
)

/** A module of a library that is not added yet. */
data class RepoModuleItem(val entry: SoraRepoEntry, val adding: Boolean)

/** One Sora module library in «Расширения»: what can be added from it. */
data class ModuleRepoSection(
    val url: String,
    val name: String,
    val modules: List<RepoModuleItem>,
    /** Manga, novels and modules closed by their authors — shown on request. */
    val hidden: Int,
)

data class ModulesState(
    val modules: List<ModuleItem> = emptyList(),
    val loaded: Boolean = false,
    val repos: List<ModuleRepoSection> = emptyList(),
    val repoErrors: Map<String, String> = emptyMap(),
    val refreshing: Boolean = false,
    val showHidden: Boolean = false,
    /** Checking the installed modules for updates. */
    val checking: Boolean = false,
) {
    val updates: List<ModuleItem> get() = modules.filter { it.updateVersion != null }
}

class BrowseViewModel(private val c: AppContainer) : ViewModel() {
    val query = MutableStateFlow("")
    private val ext = c.extensions

    private val installedGroup = combine(ext.installed, ext.untrusted, ext.failed) { i, u, f -> Triple(i, u, f) }
    private val meta = combine(ext.installSteps, ext.isRefreshing, ext.repos, ext.repoErrors, ext.ready) { steps, refreshing, repos, errors, ready ->
        Meta(steps, refreshing, repos.isNotEmpty(), errors, ready)
    }

    private data class Meta(
        val steps: Map<String, InstallStep>,
        val refreshing: Boolean,
        val hasRepos: Boolean,
        val errors: Map<String, String>,
        val ready: Boolean,
    )

    val extensions: StateFlow<ExtensionsState> = combine(installedGroup, ext.available, c.settings.state, query, meta) { (installed, untrusted, failed), available, settings, q, m ->
        val installedPkgs = installed.map { it.pkgName }.toSet() + untrusted.map { it.pkgName }
        val needle = q.trim().lowercase()
        fun matches(name: String) = needle.isEmpty() || name.lowercase().contains(needle)
        val notInstalled = available.filter { it.pkgName !in installedPkgs && (settings.showNsfw || !it.isNsfw) }
        val shown = notInstalled.filter { matches(it.name) && (needle.isNotEmpty() || languageEnabled(it.lang, settings.languages)) }
        val remote = available.associateBy { it.pkgName }
        ExtensionsState(
            updates = installed.filter { it.hasUpdate && matches(it.name) },
            installed = installed.filter { !it.hasUpdate && matches(it.name) },
            untrusted = untrusted.filter { matches(it.name) },
            failed = failed.filter { matches(it.name) },
            available = shown,
            newVersions = installed.filter { it.hasUpdate }.mapNotNull { e -> remote[e.pkgName]?.let { e.pkgName to it.versionName } }.toMap(),
            steps = m.steps,
            refreshing = m.refreshing,
            hasRepos = m.hasRepos,
            repoErrors = m.errors,
            query = q,
            loaded = m.ready,
        )
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), ExtensionsState())

    private val repoNames = combine(ext.repos, c.soraRepos.repos) { extRepos, soraRepos ->
        RepoNames(
            extensions = extRepos.associate { it.baseUrl to it.name },
            modules = soraRepos.flatMap { r -> r.modules.map { sameModule(it.manifestUrl) to r.name } }.toMap(),
        )
    }

    private data class RepoNames(val extensions: Map<String, String>, val modules: Map<String, String>)

    val sources: StateFlow<SourcesState> = combine(c.sources.entries, c.settings.state, ext.ready, repoNames) { entries, settings, ready, repos ->
        val all = entries.values
            .filter { it.source is AnimeCatalogueSource && it.source.id.toString() !in settings.hiddenSources }
            .map { e ->
                val s = e.source as AnimeCatalogueSource
                SourceItem(
                    id = s.id,
                    name = s.name,
                    lang = s.lang,
                    icon = e.icon,
                    pinned = s.id.toString() in settings.pinnedSources,
                    configurable = s is ConfigurableAnimeSource,
                    iconUrl = e.iconUrl,
                    isSora = e.isSora,
                    // Sora modules have no catalogue of their own: «Популярное» and «Новое» come from Shikimori.
                    supportsLatest = s.supportsLatest || e.isSora,
                    repo = when {
                        e.hikari != null -> "Hikari Sources"
                        e.module != null -> repos.modules[sameModule(e.module.manifestUrl)] ?: "Модули Sora по ссылке"
                        else -> e.extension?.repoUrl?.let { url -> repos.extensions[url] ?: url } ?: NO_REPO
                    },
                    openedAt = settings.sourceOpenedAt[s.id.toString()] ?: 0L,
                )
            }
            .sortedBy { it.name.lowercase() }
        val visible = all.filter { it.pinned || languageEnabled(it.lang, settings.languages) }
        val order = settings.pinnedOrder
        SourcesState(
            pinned = visible.filter { it.pinned }
                .sortedBy { item -> order.indexOf(item.id.toString()).let { if (it < 0) Int.MAX_VALUE else it } },
            sources = visible.filter { !it.pinned },
            loaded = ready,
            hiddenByLanguage = all.size - visible.size,
        )
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), SourcesState())

    private val addingModules = MutableStateFlow<Set<String>>(emptySet())
    val showHiddenModules = MutableStateFlow(false)

    private data class RepoMeta(
        val repos: List<SoraRepo>,
        val errors: Map<String, String>,
        val refreshing: Boolean,
        val adding: Set<String>,
        val showHidden: Boolean,
    )

    private val repoMeta = combine(c.soraRepos.repos, c.soraRepos.errors, c.soraRepos.refreshing, addingModules, showHiddenModules) { r, e, refreshing, adding, show ->
        RepoMeta(r, e, refreshing, adding, show)
    }

    private data class ModuleMeta(val updating: Set<Long>, val updates: Map<Long, String>, val checking: Boolean, val loaded: Boolean)

    private val moduleMeta = combine(c.sora.updating, c.sora.updates, c.sora.checking, c.sora.loaded) { updating, updates, checking, loaded ->
        ModuleMeta(updating, updates, checking, loaded)
    }

    val modules: StateFlow<ModulesState> = combine(c.sora.modules, moduleMeta, repoMeta, query) { list, mm, meta, q ->
        val updating = mm.updating
        val loaded = mm.loaded
        // A library may already list a newer version than the one installed.
        val listed = meta.repos.flatMap { it.modules }.associate { sameModule(it.manifestUrl) to it.version }
        val installed = list.map { sameModule(it.manifestUrl) }.toSet()
        val needle = q.trim().lowercase()
        val seen = HashSet<String>()
        val sections = meta.repos.map { repo ->
            val left = repo.modules.filter { e ->
                val key = sameModule(e.manifestUrl)
                key !in installed && seen.add(key) && (needle.isEmpty() || e.name.lowercase().contains(needle))
            }
            val (usual, odd) = left.partition { it.isVideo && !it.discontinued }
            val shown = if (meta.showHidden) usual + odd else usual
            ModuleRepoSection(
                url = repo.url,
                name = repo.name,
                modules = shown.map { RepoModuleItem(it, sameModule(it.manifestUrl) in meta.adding) },
                hidden = if (meta.showHidden) 0 else odd.size,
            )
        }
        ModulesState(
            repos = sections,
            repoErrors = meta.errors,
            refreshing = meta.refreshing,
            showHidden = meta.showHidden,
            checking = mm.checking,
            modules = list.sortedBy { it.displayName.lowercase() }.map { m ->
                ModuleItem(
                    id = m.id,
                    name = m.displayName,
                    version = m.manifest.version,
                    lang = m.lang,
                    language = m.manifest.language,
                    author = m.manifest.authorName,
                    iconUrl = m.manifest.iconUrl.takeIf { it.isNotBlank() },
                    manifestUrl = m.manifestUrl,
                    enabled = m.enabled,
                    updating = m.id in updating,
                    updateVersion = mm.updates[m.id]
                        ?: listed[sameModule(m.manifestUrl)]?.takeIf { SoraModuleManager.isNewerVersion(it, m.manifest.version) },
                )
            },
            loaded = loaded,
        )
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), ModulesState())

    val languageOptions: StateFlow<List<String>> = combine(ext.available, c.sources.entries, c.sora.modules, c.settings.state) { available, entries, modules, settings ->
        app.hikari.ui.components.languageOptions(
            available.map { it.lang },
            entries.values.map { it.source.lang },
            modules.map { it.lang },
            settings.languages,
        )
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    /** Language chosen in the flag filter — the same for both tabs, kept while the screen lives. */
    val langFilter = MutableStateFlow<String?>(null)

    val options: StateFlow<BrowseOptions> = combine(c.settings.state, langFilter) { settings, lang ->
        BrowseOptions(settings.sourcesSort, settings.addonsSort, settings.collapsedGroups, lang)
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), BrowseOptions())

    fun setSourcesSort(v: app.hikari.data.SourcesSort) = c.settings.setSourcesSort(v)
    fun setAddonsSort(v: app.hikari.data.AddonsSort) = c.settings.setAddonsSort(v)
    fun setGroupsCollapsed(keys: Collection<String>, collapsed: Boolean) = c.settings.setGroupsCollapsed(keys, collapsed)
    fun setPinnedOrder(ids: List<Long>) = c.settings.setPinnedOrder(ids)

    /** «Обновить все»: extensions with updates and modules with newer versions. */
    suspend fun updateEverything(): Pair<Int, List<String>> {
        ext.updateAll()
        val ids = modules.value.updates.map { it.id }.toSet()
        return if (ids.isEmpty()) 0 to emptyList() else c.sora.updateAll(ids)
    }

    suspend fun checkModuleUpdates(): Int = c.sora.checkUpdates()

    suspend fun addModule(url: String) = c.sora.add(url)

    /** Adds a module listed by a library; the row shows progress meanwhile. */
    suspend fun addRepoModule(e: SoraRepoEntry): SoraModule {
        val key = sameModule(e.manifestUrl)
        addingModules.update { it + key }
        try {
            return c.sora.add(e.manifestUrl)
        } finally {
            addingModules.update { it - key }
        }
    }
    suspend fun updateModule(id: Long): Boolean = c.sora.update(id)
    suspend fun updateAllModules(): Pair<Int, List<String>> = c.sora.updateAll()
    suspend fun removeModule(id: Long) = c.sora.remove(id)
    suspend fun setModuleEnabled(id: Long, enabled: Boolean) = c.sora.setEnabled(id, enabled)

    fun install(e: AvailableExtension) = ext.install(e)
    fun update(e: InstalledExtension) {
        ext.available.value.firstOrNull { it.pkgName == e.pkgName }?.let { ext.install(it) }
    }
    fun updateAll() = ext.updateAll()
    fun trust(e: UntrustedExtension) = ext.trust(e)
    fun uninstall(pkg: String, shared: Boolean) = ext.uninstall(pkg, shared)
    fun refresh() {
        ext.refreshAsync()
        c.soraRepos.refreshAsync()
        viewModelScope.launch { runCatching { c.sora.checkUpdates() } }
    }
    fun togglePin(id: Long) = c.settings.togglePinned(id)
    fun toggleLanguage(lang: String) = c.settings.toggleLanguage(lang)
    suspend fun installFromUri(uri: Uri): String = ext.installFromUri(uri)
}

/** Manifest links compared the way they are saved. */
private fun sameModule(url: String): String = runCatching { SoraModuleManager.normalizeUrl(url) }.getOrDefault(url)

/** A source is shown when its language is enabled; multi-language sources follow the "all" switch. */
fun languageEnabled(lang: String, enabled: Set<String>): Boolean {
    val l = lang.lowercase().ifBlank { "all" }
    return l in enabled || l.substringBefore('-') in enabled || (l == "other" && "all" in enabled)
}
