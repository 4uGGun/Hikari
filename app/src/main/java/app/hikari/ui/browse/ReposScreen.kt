package app.hikari.ui.browse

import android.content.ClipboardManager
import android.content.Context
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.ContentPaste
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material.icons.rounded.Link
import androidx.compose.material.icons.rounded.Public
import androidx.compose.material.icons.rounded.Verified
import androidx.compose.material.icons.rounded.Warning
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.hikari.container
import app.hikari.data.db.RepoEntity
import app.hikari.extension.SourceLinks
import app.hikari.sora.SoraModule
import app.hikari.sora.SoraRepo
import app.hikari.ui.components.CardSurface
import app.hikari.ui.components.DrawableIcon
import app.hikari.ui.components.EmptyState
import app.hikari.ui.components.PrimaryButton
import app.hikari.ui.components.ScreenHeader
import app.hikari.ui.search.SearchField
import app.hikari.ui.theme.Hikari
import app.hikari.ui.theme.corner
import app.hikari.util.readableMessage
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

/** What happened to one pasted link. */
@Immutable
data class LinkResult(val link: String, val ok: Boolean, val text: String, val webPage: String? = null)

/**
 * «Репозитории и модули»: one field for every link — Aniyomi extension repositories, Sora modules
 * (manifest or sora://module) and Sora module libraries (sora://default_page). Several links can be pasted at once.
 */
@Composable
fun ReposScreen(onBack: () -> Unit, initialUrl: String?, onOpenLibrary: (String) -> Unit = {}) {
    val context = LocalContext.current
    val c = context.container
    val ext = c.extensions
    val repos by ext.repos.collectAsStateWithLifecycle()
    val errors by ext.repoErrors.collectAsStateWithLifecycle()
    val modules by c.sora.modules.collectAsStateWithLifecycle()
    val moduleRepos by c.soraRepos.repos.collectAsStateWithLifecycle()
    val moduleRepoErrors by c.soraRepos.errors.collectAsStateWithLifecycle()
    val settings by c.settings.state.collectAsStateWithLifecycle()
    val scope = rememberCoroutineScope()
    var input by rememberSaveable { mutableStateOf(initialUrl.orEmpty()) }
    var adding by remember { mutableStateOf(false) }
    var results by remember { mutableStateOf<List<LinkResult>>(emptyList()) }
    var toDelete by remember { mutableStateOf<RepoEntity?>(null) }
    var moduleToDelete by remember { mutableStateOf<SoraModule?>(null) }
    var moduleRepoToDelete by remember { mutableStateOf<SoraRepo?>(null) }

    suspend fun addOne(kind: SourceLinks.Kind, url: String): LinkResult = when (kind) {
        SourceLinks.Kind.Repo -> LinkResult(url, true, "Репозиторий расширений «${ext.addRepo(url).name}»")
        SourceLinks.Kind.Module -> LinkResult(url, true, "Модуль Sora «${c.sora.add(url).manifest.sourceName}»")
        SourceLinks.Kind.Library -> {
            val repo = c.soraRepos.add(url)
            LinkResult(url, true, "Каталог модулей «${repo.name}» — ${modulesCount(repo.modules.size)}, они в «Источники → Расширения»")
        }
    }

    /** A sora://default_page link always works: without a list on the page it stays a web page, as before. */
    suspend fun addLibraryPage(url: String): LinkResult = try {
        addOne(SourceLinks.Kind.Library, url)
    } catch (e: CancellationException) {
        throw e
    } catch (e: Throwable) {
        c.settings.setModuleLibraryUrl(url)
        LinkResult(url, true, "Страница каталога: списка модулей на ней нет, она откроется как сайт", webPage = url)
    }

    fun add() {
        if (input.isBlank() || adding) return
        val links = SourceLinks.split(input)
        if (links.isEmpty()) {
            results = listOf(LinkResult(input.trim(), false, "Это не похоже на ссылку"))
            return
        }
        adding = true
        results = emptyList()
        scope.launch {
            val out = mutableListOf<LinkResult>()
            for (raw in links) {
                val link = SourceLinks.classify(raw)
                if (link == null) {
                    out += LinkResult(raw, false, "Не похоже на репозиторий, модуль или каталог")
                    continue
                }
                if (link.kind == SourceLinks.Kind.Library && link.sure) {
                    out += addLibraryPage(link.url)
                    continue
                }
                out += try {
                    addOne(link.kind, link.url)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Throwable) {
                    var result: LinkResult? = null
                    for (other in link.fallbacks) {
                        result = try {
                            addOne(other, link.url)
                        } catch (e2: CancellationException) {
                            throw e2
                        } catch (_: Throwable) {
                            null
                        }
                        if (result != null) break
                    }
                    result ?: if (link.fallbacks.isEmpty()) {
                        LinkResult(raw, false, e.readableMessage())
                    } else {
                        LinkResult(raw, false, "Не похоже ни на репозиторий, ни на модуль или каталог Sora: ${e.readableMessage()}")
                    }
                }
            }
            results = out
            // Links that failed stay in the field so they can be fixed and sent again.
            input = out.filterNot { it.ok }.joinToString("\n") { it.link }
            adding = false
            val page = out.firstNotNullOfOrNull { it.webPage }
            if (page != null && links.size == 1) onOpenLibrary(page)
        }
    }

    ReposContent(
        repos = repos,
        errors = errors,
        modules = modules,
        moduleRepos = moduleRepos,
        moduleRepoErrors = moduleRepoErrors,
        onDeleteModuleRepo = { moduleRepoToDelete = it },
        libraryUrl = settings.moduleLibraryUrl,
        input = input,
        adding = adding,
        results = results,
        onInput = {
            input = it
            if (results.isNotEmpty()) results = emptyList()
        },
        onPaste = {
            val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
            cm.primaryClip?.takeIf { it.itemCount > 0 }?.getItemAt(0)?.coerceToText(context)?.toString()?.let { input = it.trim() }
        },
        onAdd = ::add,
        onDelete = { toDelete = it },
        onDeleteModule = { moduleToDelete = it },
        onOpenLibrary = { settings.moduleLibraryUrl?.let(onOpenLibrary) },
        onRemoveLibrary = { c.settings.setModuleLibraryUrl(null) },
        onBack = onBack,
    )

    toDelete?.let { repo ->
        AlertDialog(
            onDismissRequest = { toDelete = null },
            title = { Text("Удалить репозиторий?") },
            text = { Text("«${repo.name}» будет удалён. Установленные расширения останутся, но перестанут получать обновления.") },
            confirmButton = {
                TextButton(onClick = {
                    ext.removeRepo(repo.baseUrl)
                    toDelete = null
                }) { Text("Удалить") }
            },
            dismissButton = { TextButton(onClick = { toDelete = null }) { Text("Отмена") } },
        )
    }
    moduleRepoToDelete?.let { repo ->
        AlertDialog(
            onDismissRequest = { moduleRepoToDelete = null },
            title = { Text("Удалить каталог?") },
            text = { Text("«${repo.name}» исчезнет из списка. Уже добавленные из него модули останутся.") },
            confirmButton = {
                TextButton(onClick = {
                    moduleRepoToDelete = null
                    scope.launch { runCatching { c.soraRepos.remove(repo.url) } }
                }) { Text("Удалить") }
            },
            dismissButton = { TextButton(onClick = { moduleRepoToDelete = null }) { Text("Отмена") } },
        )
    }
    moduleToDelete?.let { m ->
        AlertDialog(
            onDismissRequest = { moduleToDelete = null },
            title = { Text("Удалить модуль?") },
            text = { Text("«${m.displayName}» исчезнет из источников. Тайтлы в библиотеке останутся, но смотреть их из этого модуля будет нельзя.") },
            confirmButton = {
                TextButton(onClick = {
                    moduleToDelete = null
                    scope.launch { runCatching { c.sora.remove(m.id) } }
                }) { Text("Удалить") }
            },
            dismissButton = { TextButton(onClick = { moduleToDelete = null }) { Text("Отмена") } },
        )
    }
}

@Composable
fun ReposContent(
    repos: List<RepoEntity>,
    errors: Map<String, String>,
    input: String,
    adding: Boolean,
    onInput: (String) -> Unit,
    onPaste: () -> Unit,
    onAdd: () -> Unit,
    onDelete: (RepoEntity) -> Unit,
    onBack: () -> Unit,
    modules: List<SoraModule> = emptyList(),
    libraryUrl: String? = null,
    results: List<LinkResult> = emptyList(),
    onDeleteModule: (SoraModule) -> Unit = {},
    onOpenLibrary: () -> Unit = {},
    onRemoveLibrary: () -> Unit = {},
    moduleRepos: List<SoraRepo> = emptyList(),
    moduleRepoErrors: Map<String, String> = emptyMap(),
    onDeleteModuleRepo: (SoraRepo) -> Unit = {},
) {
    Column(Modifier.fillMaxSize()) {
        ScreenHeader("Репозитории и модули", onBack = onBack, subtitle = "Расширения Aniyomi и модули Sora — по ссылке")
        LazyColumn(
            contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 4.dp, bottom = 32.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
            modifier = Modifier.navigationBarsPadding(),
        ) {
            item(key = "add") {
                CardSurface(Modifier.fillMaxWidth()) {
                    Column(Modifier.padding(16.dp)) {
                        Text("Добавить по ссылке", style = MaterialTheme.typography.titleMedium)
                        Spacer(Modifier.height(4.dp))
                        Text(
                            "Вставьте любую ссылку — Hikari сам поймёт, что это. Можно сразу несколько, через пробел или с новой строки. Hikari не поставляет источники — вы сами решаете, что подключать.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        Spacer(Modifier.height(10.dp))
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            KindHint("Репозиторий · index.min.json")
                            KindHint("Модуль Sora · …json или sora://module")
                            KindHint("Каталог модулей · sora://default_page или modules.json")
                        }
                        Spacer(Modifier.height(12.dp))
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            SearchField(input, onInput, onSearch = onAdd, placeholder = "https://… или sora://…", modifier = Modifier.weight(1f))
                            IconButton(onClick = onPaste) { Icon(Icons.Rounded.ContentPaste, "Вставить") }
                        }
                        Spacer(Modifier.height(12.dp))
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            PrimaryButton("Добавить", onAdd, enabled = input.isNotBlank() && !adding, height = 46.dp, icon = Icons.Rounded.Link)
                            if (adding) {
                                Spacer(Modifier.width(14.dp))
                                CircularProgressIndicator(Modifier.size(26.dp), strokeWidth = 3.dp, color = Hikari.colors.accent)
                                Spacer(Modifier.width(10.dp))
                                Text("Проверяем ссылку…", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                        }
                        if (results.isNotEmpty()) {
                            Spacer(Modifier.height(12.dp))
                            results.forEach { r -> ResultLine(r) }
                        }
                    }
                }
            }
            if (repos.isEmpty() && modules.isEmpty() && libraryUrl == null && moduleRepos.isEmpty()) {
                item(key = "empty") {
                    EmptyState(
                        icon = Icons.Rounded.Link,
                        title = "Пока ничего нет",
                        message = "После добавления расширения из репозиториев и модули Sora появятся в разделе «Источники → Расширения».",
                    )
                }
            }
            if (repos.isNotEmpty()) {
                item(key = "repos_h") { ListTitle("Репозитории расширений", repos.size) }
            }
            items(repos, key = { "r_" + it.baseUrl }) { repo ->
                CardSurface(Modifier.fillMaxWidth()) {
                    Row(Modifier.padding(start = 16.dp, top = 12.dp, bottom = 12.dp, end = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Text(repo.name, style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f, false))
                                if (repo.fingerprint.isNotBlank()) {
                                    Spacer(Modifier.width(6.dp))
                                    Icon(Icons.Rounded.Verified, "Подписан", tint = Hikari.colors.accent, modifier = Modifier.size(16.dp))
                                }
                            }
                            Text(repo.baseUrl, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 2, overflow = TextOverflow.Ellipsis)
                            errors[repo.baseUrl]?.let { err ->
                                Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(top = 4.dp)) {
                                    Icon(Icons.Rounded.Warning, null, tint = MaterialTheme.colorScheme.error, modifier = Modifier.size(14.dp))
                                    Spacer(Modifier.width(4.dp))
                                    Text(err, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error, maxLines = 2)
                                }
                            }
                        }
                        IconButton(onClick = { onDelete(repo) }) { Icon(Icons.Rounded.Delete, "Удалить", tint = MaterialTheme.colorScheme.onSurfaceVariant) }
                    }
                }
            }
            if (moduleRepos.isNotEmpty()) {
                item(key = "mrepos_h") { ListTitle("Каталоги модулей Sora", moduleRepos.size) }
            }
            items(moduleRepos, key = { "mr_" + it.url }) { repo ->
                CardSurface(Modifier.fillMaxWidth()) {
                    Row(Modifier.padding(start = 16.dp, top = 12.dp, bottom = 12.dp, end = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                        Box(
                            Modifier.size(42.dp).clip(RoundedCornerShape(corner(12))).background(Hikari.colors.accent.copy(alpha = 0.16f)),
                            contentAlignment = Alignment.Center,
                        ) { Icon(Icons.Rounded.Public, null, tint = Hikari.colors.accent) }
                        Spacer(Modifier.width(12.dp))
                        Column(Modifier.weight(1f)) {
                            Text(repo.name, style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            Text(modulesCount(repo.modules.size), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            Text(repo.url, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.7f), maxLines = 1, overflow = TextOverflow.Ellipsis)
                            moduleRepoErrors[repo.url]?.let { err ->
                                Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(top = 4.dp)) {
                                    Icon(Icons.Rounded.Warning, null, tint = MaterialTheme.colorScheme.error, modifier = Modifier.size(14.dp))
                                    Spacer(Modifier.width(4.dp))
                                    Text(err, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error, maxLines = 2)
                                }
                            }
                        }
                        IconButton(onClick = { onDeleteModuleRepo(repo) }) { Icon(Icons.Rounded.Delete, "Удалить", tint = MaterialTheme.colorScheme.onSurfaceVariant) }
                    }
                }
            }
            if (modules.isNotEmpty() || libraryUrl != null) {
                item(key = "modules_h") { ListTitle("Модули Sora", modules.size) }
            }
            if (libraryUrl != null) {
                item(key = "library") {
                    CardSurface(Modifier.fillMaxWidth(), onClick = onOpenLibrary) {
                        Row(Modifier.padding(start = 16.dp, top = 12.dp, bottom = 12.dp, end = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                            Box(
                                Modifier.size(42.dp).clip(RoundedCornerShape(corner(12))).background(Hikari.colors.accent.copy(alpha = 0.16f)),
                                contentAlignment = Alignment.Center,
                            ) { Icon(Icons.Rounded.Public, null, tint = Hikari.colors.accent) }
                            Spacer(Modifier.width(12.dp))
                            Column(Modifier.weight(1f)) {
                                Text("Страница каталога", style = MaterialTheme.typography.titleMedium)
                                Text(libraryUrl, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            }
                            IconButton(onClick = onRemoveLibrary) { Icon(Icons.Rounded.Delete, "Убрать каталог", tint = MaterialTheme.colorScheme.onSurfaceVariant) }
                        }
                    }
                }
            }
            items(modules, key = { "m_" + it.manifestUrl }) { m ->
                CardSurface(Modifier.fillMaxWidth()) {
                    Row(Modifier.padding(start = 16.dp, top = 12.dp, bottom = 12.dp, end = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                        DrawableIcon(null, size = 42.dp, fallbackUrl = m.manifest.iconUrl.takeIf { it.isNotBlank() })
                        Spacer(Modifier.width(12.dp))
                        Column(Modifier.weight(1f)) {
                            Text(m.displayName, style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            Text(
                                listOf(m.manifest.version, m.manifest.language).filter { it.isNotBlank() }.joinToString(" · ").ifBlank { "Модуль Sora" } +
                                    if (!m.enabled) " · выключен" else "",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                            Text(m.manifestUrl, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.7f), maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                        IconButton(onClick = { onDeleteModule(m) }) { Icon(Icons.Rounded.Delete, "Удалить", tint = MaterialTheme.colorScheme.onSurfaceVariant) }
                    }
                }
            }
        }
    }
}

@Composable
private fun KindHint(text: String) {
    Text(
        text,
        style = MaterialTheme.typography.labelMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier
            .clip(CircleShape)
            .background(MaterialTheme.colorScheme.onSurface.copy(alpha = 0.06f))
            .padding(horizontal = 10.dp, vertical = 5.dp),
    )
}

@Composable
private fun ListTitle(text: String, count: Int) {
    Row(Modifier.padding(start = 4.dp, top = 10.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(text, style = MaterialTheme.typography.titleMedium)
        Spacer(Modifier.width(8.dp))
        Text("$count", style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

@Composable
private fun ResultLine(r: LinkResult) {
    Row(Modifier.fillMaxWidth().padding(vertical = 3.dp), verticalAlignment = Alignment.Top) {
        Icon(
            if (r.ok) Icons.Rounded.CheckCircle else Icons.Rounded.ErrorOutline,
            contentDescription = null,
            tint = if (r.ok) Hikari.colors.accent else MaterialTheme.colorScheme.error,
            modifier = Modifier.size(18.dp),
        )
        Spacer(Modifier.width(8.dp))
        Column(Modifier.weight(1f)) {
            Text(if (r.ok) "Добавлено: ${r.text}" else r.text, style = MaterialTheme.typography.bodySmall, color = if (r.ok) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.error)
            Text(r.link, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }
}

/** «1 модуль», «3 модуля», «12 модулей». */
fun modulesCount(n: Int): String {
    val word = when {
        n % 100 in 11..14 -> "модулей"
        n % 10 == 1 -> "модуль"
        n % 10 in 2..4 -> "модуля"
        else -> "модулей"
    }
    return "$n $word"
}
