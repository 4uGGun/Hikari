package app.hikari.source

import android.graphics.drawable.Drawable
import app.hikari.extension.ExtensionManager
import app.hikari.extension.InstalledExtension
import app.hikari.sora.SoraModule
import app.hikari.sora.SoraModuleManager
import app.hikari.sources.HikariManifest
import app.hikari.sources.HikariSourceManager
import eu.kanade.tachiyomi.animesource.AnimeCatalogueSource
import eu.kanade.tachiyomi.animesource.AnimeSource
import eu.kanade.tachiyomi.animesource.model.Hoster
import eu.kanade.tachiyomi.animesource.model.SAnime
import eu.kanade.tachiyomi.animesource.model.SEpisode
import eu.kanade.tachiyomi.animesource.model.Video
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.withTimeoutOrNull

class SourceManager(
    private val extensions: ExtensionManager,
    private val sora: SoraModuleManager,
    private val hikari: HikariSourceManager,
    scope: CoroutineScope,
) {

    /** A source together with the package or module that supplies it. */
    data class Entry(
        val source: AnimeSource,
        val extension: InstalledExtension? = null,
        val module: SoraModule? = null,
        val hikari: HikariManifest? = null,
    ) {
        val icon: Drawable? get() = extension?.icon
        val iconUrl: String? get() = module?.manifest?.iconUrl?.takeIf { it.isNotBlank() } ?: extension?.iconUrl
        val isSora: Boolean get() = module != null
    }

    val entries: StateFlow<Map<Long, Entry>> = combine(extensions.installed, sora.sources, hikari.sources) { installed, modules, plugins ->
        val map = LinkedHashMap<Long, Entry>()
        installed.forEach { ext -> ext.sources.forEach { map[it.id] = Entry(it, extension = ext) } }
        modules.forEach { s -> map.putIfAbsent(s.id, Entry(s, module = s.module)) }
        plugins.forEach { s -> map.putIfAbsent(s.id, Entry(s, hikari = s.manifest)) }
        map as Map<Long, Entry>
    }.stateIn(scope, SharingStarted.Eagerly, emptyMap())

    fun get(id: Long): AnimeSource? = entries.value[id]?.source

    fun entry(id: Long): Entry? = entries.value[id]

    fun extensionOf(id: Long): InstalledExtension? = entries.value[id]?.extension

    suspend fun awaitReady() {
        extensions.awaitReady()
        sora.awaitReady()
        hikari.awaitReady()
    }

    suspend fun await(id: Long): AnimeSource? {
        awaitReady()
        get(id)?.let { return it }
        // The combined map is built asynchronously; give it a moment to catch up.
        return withTimeoutOrNull(1_500) { entries.first { it.containsKey(id) } }?.get(id)?.source
    }

    fun getOrStub(id: Long): AnimeSource = get(id) ?: StubSource(id)

    fun catalogueSources(): List<AnimeCatalogueSource> =
        entries.value.values.map { it.source }.filterIsInstance<AnimeCatalogueSource>()

    fun name(id: Long): String =
        if (id == app.hikari.catalog.Shikimori.SOURCE_ID) "Shikimori" else get(id)?.let { displayName(it) } ?: "Источник не установлен"

    companion object {
        fun displayName(source: AnimeSource): String =
            if (source.lang.isBlank() || source.lang == "all") source.name else "${source.name} · ${source.lang.uppercase()}"
    }
}

class SourceMissingException(id: Long) :
        Exception("Источник ($id) не установлен. Добавьте его в «Другое → Источники» или выберите другой источник.")

class StubSource(override val id: Long) : AnimeSource {
    override val name: String = "Источник не установлен"
    override val lang: String = ""
    override suspend fun getAnimeDetails(anime: SAnime): SAnime = throw SourceMissingException(id)
    override suspend fun getEpisodeList(anime: SAnime): List<SEpisode> = throw SourceMissingException(id)
    override suspend fun getSeasonList(anime: SAnime): List<SAnime> = throw SourceMissingException(id)
    override suspend fun getHosterList(episode: SEpisode): List<Hoster> = throw SourceMissingException(id)
    override suspend fun getVideoList(hoster: Hoster): List<Video> = throw SourceMissingException(id)
    override suspend fun getVideoList(episode: SEpisode): List<Video> = throw SourceMissingException(id)
}
