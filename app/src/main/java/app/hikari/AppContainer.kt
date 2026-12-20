package app.hikari

import app.hikari.torrent.TorrServerManager
import app.hikari.torrent.TorrServerService
import app.hikari.torrent.TorrentInspector
import app.hikari.torrent.TrackerScrape
import app.hikari.torrent.TorrServerClient
import app.hikari.data.OfflineCovers
import app.hikari.net.NetworkSetup
import app.hikari.net.SourceNetworkUnsupported
import app.hikari.net.SOURCE_TORRENT_UNSUPPORTED
import app.hikari.data.MyScores
import app.hikari.data.SkipShifts
import app.hikari.backup.BackupManager
import app.hikari.backup.BackupWorker
import app.hikari.catalog.AniSkip
import app.hikari.catalog.CatalogLinker
import app.hikari.catalog.ShikimoriAccount
import app.hikari.catalog.Shikimori
import android.app.Application
import app.hikari.data.LibraryRepository
import app.hikari.data.SettingsRepository
import app.hikari.data.db.HikariDatabase
import app.hikari.extension.ExtensionManager
import app.hikari.extension.RepoApi
import app.hikari.sora.SoraModuleManager
import app.hikari.sora.SoraRepoManager
import app.hikari.sora.WebViewSniffer
import app.hikari.source.SourceManager
import app.hikari.sources.HikariCloudflareBypass
import app.hikari.sources.HikariCloudflareSolver
import app.hikari.sources.HikariSource
import app.hikari.sources.HikariSourceManager
import app.hikari.updates.LibraryUpdater
import app.hikari.updates.UpdateWorker
import eu.kanade.tachiyomi.animesource.online.AnimeHttpSource
import eu.kanade.tachiyomi.network.JavaScriptEngine
import eu.kanade.tachiyomi.network.NetworkHelper
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.serialization.json.Json
import kotlinx.serialization.protobuf.ProtoBuf
import okhttp3.Call
import okhttp3.OkHttpClient
import java.util.concurrent.TimeUnit
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.InjektModule
import uy.kohesive.injekt.api.InjektRegistrar
import uy.kohesive.injekt.api.addSingleton
import uy.kohesive.injekt.api.addSingletonFactory
import app.hikari.catalog.ShikimoriListSync
import app.hikari.catalog.ExternalCatalogs
import app.hikari.data.observeHistoryTitles
import app.hikari.ui.widget.AppShortcuts
import app.hikari.ui.widget.ContinueWidget
import app.hikari.ui.widget.continueRows
import app.hikari.util.Diag
import app.hikari.ui.shorts.ShortsModels

class AppContainer(val app: Application) {
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    /** Same configuration that Aniyomi provides to extensions. */
    val json = Json {
        ignoreUnknownKeys = true
        explicitNulls = false
    }

    /** «Настройки → Сеть»: DNS-over-HTTPS, a proxy or the tunnel — for every client below and for extensions. */
    val net: NetworkSetup by lazy { NetworkSetup(app, scope) { settings.current.network } }

    val network: NetworkHelper by lazy {
        NetworkHelper(
            app, dns = net.dns, proxySelector = net.proxySelector, proxyAuthenticator = net.proxyAuthenticator,
            cloudflareBypass = { settings.current.network.cfBypass },
        ).apply { installSourceRouting(net::bindSource, net::filteredSourceRouting) }
    }

    /**
     * Client for video streams: shares connections and cookies with [network], but has no HTTP cache,
     * no Cloudflare interceptor and no total call limit (a long video is one call).
     */
    val videoClient: OkHttpClient by lazy {
        network.genericNonCloudflareClient.newBuilder()
            .cache(null)
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(20, TimeUnit.SECONDS)
            .callTimeout(0, TimeUnit.SECONDS)
            // A TorrServer stream waits for the pieces of the episode from the peers: the player waits with it.
            .addInterceptor { chain ->
                val request = chain.request()
                if (TorrServerClient.isStream(request.url)) chain.withReadTimeout(2, TimeUnit.MINUTES).proceed(request) else chain.proceed(request)
            }
            .build()
    }
    /** Bound transport only: never a substitute for .hikari restricted-client authority. */
    internal fun videoClientFor(sourceId: Long?): OkHttpClient =
        if (sourceId == null) videoClient else network.sourceClient(sourceId, videoClient)

    /**
     * The player's client for TorrServer streams: the video and the dub and subtitle files of a torrent are all open at
     * once, and all at 127.0.0.1 — under the common limit of 5 requests a host the rest would wait forever.
     */
    val torrentStreamClient: OkHttpClient by lazy {
        videoClient.newBuilder()
            .dispatcher(okhttp3.Dispatcher().apply { maxRequests = 64; maxRequestsPerHost = 64 })
            .addInterceptor { chain ->
                if (!net.sourceTorrentAllowed(null))
                    throw SourceNetworkUnsupported(SOURCE_TORRENT_UNSUPPORTED)
                chain.proceed(chain.request())
            }
            .build()
    }
    val database: HikariDatabase by lazy { HikariDatabase.build(app) }
    val settings: SettingsRepository by lazy { SettingsRepository(app, scope) }
    internal val shortsModels by lazy { ShortsModels(this) }
    val library: LibraryRepository by lazy { LibraryRepository(database) }
    val repoApi: RepoApi by lazy { RepoApi(network, json) }
    val extensions: ExtensionManager by lazy {
        ExtensionManager(app, network, settings, database.repoDao(), repoApi, scope)
    }
    val sora: SoraModuleManager by lazy {
        SoraModuleManager(app, network.genericClient, scope, runCatching { WebViewSniffer(app) }.getOrNull(),
            clientForSource = { sourceId -> network.sourceClient(sourceId) },
            webViewAllowed = net::sourceWebViewAllowed)
    }
    val soraRepos: SoraRepoManager by lazy { SoraRepoManager(java.io.File(app.filesDir, "sora"), scope, sora::fetchPage) }
    val hikariSources: HikariSourceManager by lazy {
        val webUserAgent = { runCatching { android.webkit.WebSettings.getDefaultUserAgent(app) }.getOrNull() }
        HikariSourceManager(
            java.io.File(app.filesDir, "hikari-sources"),
            scope,
            catalogue = { id -> shikimori.details(id) },
            webUserAgent = webUserAgent,
            restrictedSourceAllowed = net::restrictedSourceAllowed,
            webViewAllowed = net::sourceWebViewAllowed,
            cloudflareBypass = { sessions ->
                val solver = HikariCloudflareSolver(app, sessions, webUserAgent)
                HikariCloudflareBypass(
                    enabled = { settings.current.network.cfBypass },
                    webUserAgent = webUserAgent,
                    report = { message -> Diag.w("Hikari Sources", message) },
                    scope = scope,
                    solver = solver::solve,
                )
            },
        )
    }
    val sources: SourceManager by lazy { SourceManager(extensions, sora, hikariSources, scope) }
    val shikimori: Shikimori by lazy {
        Shikimori(network.genericClient, java.io.File(app.filesDir, "standalone_movies.json")) { settings.current.shikimoriMirror }
    }
    val aniSkip: AniSkip by lazy { AniSkip(network.genericClient) }

    /** TorrServer for torrent extensions: built in, or the user's own. */
    /** Peers, size and dubs of torrent videos before they are opened. */
    val torrentInspector: TorrentInspector by lazy {
        TorrentInspector(TrackerScrape(network.genericClient))
    }

    val torrServer: TorrServerManager by lazy {
        TorrServerManager(
            app.filesDir, { settings.current }, TorrServerClient(network.genericClient), scope,
            proxyUrl = { net.torrentProxyUrl() },
        )
    }

    /** MyAnimeList (Jikan) and AniList: scores and descriptions by the Shikimori id (= the MyAnimeList id). */
    val external: ExternalCatalogs by lazy {
        ExternalCatalogs(
            network.genericClient,
            { ids -> shikimori.scores(ids) },
            java.io.File(app.filesDir, "external_scores.json"),
            shikimoriInfo = { id -> shikimori.details(id) },
            tmdbKey = BuildConfig.TMDB_API_KEY,
            guideDir = java.io.File(app.cacheDir, "episode_guide"),
        )
    }

    /** Hand corrections of the AniSkip marks, per title and dub. */
    val skipShifts: SkipShifts by lazy { SkipShifts(app) }
    /** shikimori.rip: the only site logged into; the catalog needs no account. */
    val shikimoriAccount: ShikimoriAccount by lazy {
        ShikimoriAccount(app, network.genericClient, BuildConfig.SHIKIMORI_RIP_CLIENT_ID, BuildConfig.SHIKIMORI_RIP_CLIENT_SECRET)
    }
    val backup: BackupManager by lazy { BackupManager(app, database, settings, { extensions }, { sora }) }

    val updater: LibraryUpdater by lazy { LibraryUpdater(library, sources, settings) }
    /** «Избранное» ↔ the lists on Shikimori.rip. */
    val listSync: ShikimoriListSync by lazy { ShikimoriListSync(shikimoriAccount, library, scope, myScores) }

    /** The own Shikimori scores, for the posters of «Избранное». */
    val myScores: MyScores by lazy { MyScores(java.io.File(app.filesDir, "my_scores.json"), scope) }

    /** The covers of «Избранное» on the phone. */
    val offlineCovers: OfflineCovers by lazy {
        OfflineCovers(
            java.io.File(app.filesDir, "covers"),
            fetch = { url, sourceId ->
                val builder = okhttp3.Request.Builder().url(url)
                if (sourceId != null) {
                    (runCatching { sources.get(sourceId) }.getOrNull() as? AnimeHttpSource)?.let { s ->
                        runCatching { s.headers }.getOrNull()?.forEach { (k, v) -> builder.header(k, v) }
                    }
                    builder.header(SOURCE_HEADER, sourceId.toString())
                }
                builder.build()
            },
            calls = coverCallFactory,
        )
    }

    val catalogLinker: CatalogLinker by lazy {
        CatalogLinker(library, scope, { q: String -> shikimori.search(q, limit = 10, censored = !settings.current.showNsfw).items })
    }

    /** Image requests carry the source id so covers are fetched with the source's own client. */
    val coverCallFactory = Call.Factory { request ->
        val sourceId = request.header(SOURCE_HEADER)?.toLongOrNull()
        val client = when (val source = sourceId?.let(sources::get)) {
            is HikariSource -> source.mediaClient
            is AnimeHttpSource -> network.sourceClient(source.id, source.client)
            null -> {
                if (sourceId != null && sourceId != Shikimori.SOURCE_ID && net.requiresSourceTunnel(sourceId))
                    throw SourceNetworkUnsupported("Источник обложки недоступен для выбранного маршрута.")
                network.genericClient
            }
            else -> network.sourceClient(source.id)
        }
        client.newCall(request.newBuilder().removeHeader(SOURCE_HEADER).build())
    }

    fun init() {
        val container = this
        Injekt.importModule(
            object : InjektModule {
                override fun InjektRegistrar.registerInjectables() {
                    addSingleton(app)
                    addSingletonFactory { container.network }
                    addSingletonFactory { container.json }
                    addSingletonFactory<ProtoBuf> { ProtoBuf }
                    addSingletonFactory { JavaScriptEngine(app) }
                }
            },
        )
        // The tunnel starts with the app when it is on; the settings are read off the main thread.
        scope.launch(Dispatchers.IO) {
            settings.awaitLoaded()
            net.start(network, settings.state.map { it.network })
        }
        // «Торренты через туннель»: a running built-in TorrServer gets the new way at once (it reconnects).
        scope.launch(Dispatchers.IO) {
            settings.awaitLoaded()
            net.torrentProxyChanges(settings.state.map { it.network }).drop(1).collect { torrServer.applySettings() }
        }
        // Torrent extensions ask what a magnet holds: TorrServer answers (and is started for it when needed).
        eu.kanade.tachiyomi.torrentutils.TorrentUtils.backend = { url, title ->
            val sourceId = eu.kanade.tachiyomi.network.SourceRequestScope.currentSourceId
            if (!net.sourceTorrentAllowed(sourceId))
                throw SourceNetworkUnsupported(SOURCE_TORRENT_UNSUPPORTED)
            torrServer.info(url, title)
        }
        // While the built-in TorrServer runs, its notification is shown (and keeps it alive for another player).
        scope.launch {
            torrServer.status.map { it.running && it.local }.distinctUntilChanged().collect { on ->
                if (on) TorrServerService.start(app)
            }
        }
        extensions.init()
        sora.init()
        hikariSources.init()
        // The covers of «Избранное» are kept on the phone as the library changes.
        scope.launch {
            library.animeDao.observeLibrary()
                .map { list -> list.mapNotNull { i -> i.anime.thumbnailUrl?.let { it to i.anime.source } }.toMap() }
                .distinctUntilChanged()
                .collect { runCatching { offlineCovers.keep(it) } }
        }
        // The settings file is still being read here: what needs the values waits for it off the main thread.
        scope.launch {
            settings.awaitLoaded()
            soraRepos.init(settings.current.moduleLibraryUrl, onLegacyConverted = { settings.setModuleLibraryUrl(null) })
        }
        // The background check follows its setting.
        scope.launch {
            settings.awaitLoaded()
            settings.state.map { it.updateIntervalHours }.distinctUntilChanged().collect { hours ->
                UpdateWorker.schedule(app, hours)
            }
        }
        // The daily backup runs while it is on and a folder is picked.
        scope.launch {
            settings.awaitLoaded()
            settings.state.map { it.autoBackup && it.backupFolder != null }.distinctUntilChanged().collect { on ->
                BackupWorker.schedule(app, on)
            }
        }
        // The widget «Продолжить просмотр» and the app shortcuts follow the history.
        scope.launch {
            settings.awaitLoaded()
            library.observeHistoryTitles(60)
                .map { continueRows(it, settings.current.markSeenPercent / 100f) }
                .distinctUntilChanged()
                .collect { rows ->
                    runCatching { ContinueWidget.refresh(app, rows) }
                        .onFailure { Diag.w("Widget", "Виджет не обновился: " + it.message) }
                    AppShortcuts.update(app, rows.firstOrNull())
                }
        }
    }

    companion object {
        const val SOURCE_HEADER = "X-Hikari-Source"
    }
}
