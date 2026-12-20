package app.hikari.extension

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.net.Uri
import androidx.core.content.ContextCompat
import app.hikari.data.ExtensionInstallerMode
import app.hikari.data.SettingsRepository
import app.hikari.data.db.RepoDao
import app.hikari.data.db.RepoEntity
import eu.kanade.tachiyomi.network.GET
import eu.kanade.tachiyomi.network.NetworkHelper
import eu.kanade.tachiyomi.network.awaitSuccess
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import app.hikari.util.Diag
import java.io.File

sealed interface ExtensionEvent {
    data class Installed(val name: String, val pkgName: String, val updated: Boolean) : ExtensionEvent
    data class Failed(val name: String, val message: String) : ExtensionEvent
    /** Installed, but its signature is not the repository's key: the user has to confirm it explicitly. */
    data class NeedsTrust(val name: String, val pkgName: String) : ExtensionEvent
    data class NeedsInstallPermission(val name: String) : ExtensionEvent
}

private const val TAG = "Extensions"

class ExtensionManager(
    private val context: Context,
    private val network: NetworkHelper,
    private val settings: SettingsRepository,
    private val repoDao: RepoDao,
    private val repoApi: RepoApi,
    private val scope: CoroutineScope,
) {
    private val loadMutex = Mutex()

    private val _rawInstalled = MutableStateFlow<List<InstalledExtension>>(emptyList())
    private val _untrusted = MutableStateFlow<List<UntrustedExtension>>(emptyList())
    private val _failed = MutableStateFlow<List<FailedExtension>>(emptyList())
    private val _available = MutableStateFlow<List<AvailableExtension>>(emptyList())
    private val _repoErrors = MutableStateFlow<Map<String, String>>(emptyMap())
    private val _installSteps = MutableStateFlow<Map<String, InstallStep>>(emptyMap())
    private val _refreshing = MutableStateFlow(false)
    private val _ready = MutableStateFlow(false)
    private val _events = MutableSharedFlow<ExtensionEvent>(extraBufferCapacity = 16)
    private val systemInstaller by lazy { SystemInstaller(context) }

    /** One-off results of install requests, shown as snackbars by the UI. */
    val events: SharedFlow<ExtensionEvent> = _events.asSharedFlow()

    val untrusted: StateFlow<List<UntrustedExtension>> = _untrusted.asStateFlow()
    val failed: StateFlow<List<FailedExtension>> = _failed.asStateFlow()
    val available: StateFlow<List<AvailableExtension>> = _available.asStateFlow()
    val repoErrors: StateFlow<Map<String, String>> = _repoErrors.asStateFlow()
    val installSteps: StateFlow<Map<String, InstallStep>> = _installSteps.asStateFlow()
    val isRefreshing: StateFlow<Boolean> = _refreshing.asStateFlow()
    val ready: StateFlow<Boolean> = _ready.asStateFlow()
    val repos: StateFlow<List<RepoEntity>> = repoDao.observeAll().stateIn(scope, SharingStarted.Eagerly, emptyList())

    /** Installed extensions enriched with update information from the repositories. */
    val installed: StateFlow<List<InstalledExtension>> = combine(_rawInstalled, _available) { installed, available ->
        val byPkg = available.associateBy { it.pkgName }
        installed.map { ext ->
            val remote = byPkg[ext.pkgName]
            ext.copy(
                hasUpdate = remote != null && remote.versionCode > ext.versionCode,
                repoUrl = remote?.repoUrl,
                iconUrl = remote?.iconUrl,
                isObsolete = available.isNotEmpty() && remote == null,
            )
        }
    }.stateIn(scope, SharingStarted.Eagerly, emptyList())

    fun init() {
        scope.launch(Dispatchers.IO) {
            reloadInstalled()
            _ready.value = true
            refreshAvailable()
        }
        registerPackageReceiver()
    }

    suspend fun awaitReady() {
        ready.first { it }
    }

    suspend fun reloadInstalled() = loadMutex.withLock {
        withContext(Dispatchers.IO) {
            val fingerprints = repoDao.getAll().map { it.fingerprint.lowercase() }.filter { it.isNotBlank() }.toSet()
            val trusted = settings.current.trustedExtensions
            val results = ExtensionLoader.loadAll(context) { pkg, signatures ->
                signatures.any { it in fingerprints } || signatures.any { "$pkg:$it" in trusted }
            }
            _rawInstalled.value = results.filterIsInstance<ExtensionLoader.Result.Success>()
                .map { it.extension }
                .sortedBy { it.name.lowercase() }
            _untrusted.value = results.filterIsInstance<ExtensionLoader.Result.Untrusted>().map { it.extension }
            _failed.value = results.filterIsInstance<ExtensionLoader.Result.Error>().map { it.extension }
            Diag.i(TAG, "Загружено расширений: ${_rawInstalled.value.size}, требуют подтверждения: ${_untrusted.value.size}, с ошибкой: ${_failed.value.size}")
            _failed.value.forEach { Diag.w(TAG, "${it.name} (${it.pkgName} ${it.versionName}): ${it.message}") }
        }
    }

    suspend fun refreshAvailable() {
        _refreshing.value = true
        try {
            val repos = repoDao.getAll()
            val errors = mutableMapOf<String, String>()
            val lists = withContext(Dispatchers.IO) {
                repos.map { repo ->
                    async {
                        try {
                            repoApi.fetchExtensions(repo)
                        } catch (e: CancellationException) {
                            throw e
                        } catch (e: Throwable) {
                            Diag.w(TAG, "Репозиторий ${repo.baseUrl} недоступен", e)
                            synchronized(errors) { errors[repo.baseUrl] = e.message ?: e.javaClass.simpleName }
                            emptyList()
                        }
                    }
                }.awaitAll()
            }
            _available.value = lists.flatten()
                .groupBy { it.pkgName }
                .values
                .map { list -> list.maxBy { it.versionCode } }
                .sortedBy { it.name.lowercase() }
            _repoErrors.value = errors
        } finally {
            _refreshing.value = false
        }
    }

    fun refreshAsync(): Job = scope.launch { refreshAvailable() }

    fun install(ext: AvailableExtension): Job = scope.launch(Dispatchers.IO) {
        val pkg = ext.pkgName
        if (_installSteps.value[pkg].let { it != null && it !is InstallStep.Failed }) return@launch
        val updating = _rawInstalled.value.any { it.pkgName == pkg }
        setStep(pkg, InstallStep.Downloading(0f))
        Diag.i(TAG, "Установка ${ext.name} ${ext.versionName} (${ext.repoName}): ${ext.apkUrl}")
        val tmp = File(context.cacheDir, "ext-download/$pkg.apk").apply { parentFile?.mkdirs() }
        try {
            network.genericClient.newCall(GET(ext.apkUrl)).awaitSuccess().use { response ->
                val body = response.body
                val total = body.contentLength().takeIf { it > 0 }
                body.byteStream().use { input ->
                    tmp.outputStream().use { output ->
                        val buffer = ByteArray(64 * 1024)
                        var read: Int
                        var done = 0L
                        var lastEmit = 0L
                        while (input.read(buffer).also { read = it } >= 0) {
                            output.write(buffer, 0, read)
                            done += read
                            if (total != null && done - lastEmit > 32 * 1024) {
                                lastEmit = done
                                setStep(pkg, InstallStep.Downloading(done.toFloat() / total))
                            }
                        }
                    }
                }
            }
            setStep(pkg, InstallStep.Installing)
            val apk = ExtensionLoader.inspect(context, tmp)
            if (apk.pkgName != pkg) Diag.w(TAG, "Пакет в APK (${apk.pkgName}) отличается от указанного в репозитории ($pkg)")
            if (settings.current.extensionInstaller == ExtensionInstallerMode.SYSTEM) {
                systemInstaller.install(tmp, apk.pkgName)
                delay(600)
            } else {
                ExtensionLoader.installPrivate(context, tmp)
            }
            reloadInstalled()
            report(apk.pkgName, ext.name, updating)
            clearStep(pkg)
        } catch (e: CancellationException) {
            clearStep(pkg)
            throw e
        } catch (e: SystemInstaller.PermissionRequired) {
            clearStep(pkg)
            _events.emit(ExtensionEvent.NeedsInstallPermission(ext.name))
        } catch (e: SystemInstaller.Cancelled) {
            Diag.i(TAG, "${ext.name}: установка отменена пользователем")
            clearStep(pkg)
        } catch (e: Throwable) {
            val message = e.message ?: e.javaClass.simpleName
            Diag.e(TAG, "Не удалось установить ${ext.name}", e)
            _events.emit(ExtensionEvent.Failed(ext.name, message))
            setStep(pkg, InstallStep.Failed(message))
            delay(6000)
            clearStep(pkg)
        } finally {
            tmp.delete()
        }
    }

    /** Emits the outcome of an install by looking at what the loader produced for [pkg]. */
    private suspend fun report(pkg: String, name: String, updated: Boolean) {
        val installed = _rawInstalled.value.firstOrNull { it.pkgName == pkg }
        val failed = _failed.value.firstOrNull { it.pkgName == pkg }
        val untrusted = _untrusted.value.firstOrNull { it.pkgName == pkg }
        val event = when {
            installed != null -> ExtensionEvent.Installed(installed.name, pkg, updated)
            untrusted != null -> ExtensionEvent.NeedsTrust(untrusted.name, pkg)
            failed != null -> ExtensionEvent.Failed(name, failed.message)
            else -> ExtensionEvent.Failed(name, "Расширение установлено, но Hikari не видит его. Перезапустите приложение")
        }
        when (event) {
            is ExtensionEvent.Installed -> Diag.i(TAG, "${installed?.name} ${installed?.versionName} установлено: источников ${installed?.sources?.size}")
            is ExtensionEvent.NeedsTrust -> Diag.w(TAG, "$name: подпись ${untrusted?.signatureHash?.take(16)}… не совпадает с ключом репозитория — нужно подтверждение")
            is ExtensionEvent.Failed -> Diag.w(TAG, "$name: ${event.message}")
            else -> Unit
        }
        _events.emit(event)
    }

    fun updateAll() {
        installed.value.filter { it.hasUpdate }.forEach { ext ->
            available.value.firstOrNull { it.pkgName == ext.pkgName }?.let { install(it) }
        }
    }

    /** Installs an APK picked by the user. Returns the package name. */
    suspend fun installFromUri(uri: Uri): String = withContext(Dispatchers.IO) {
        val tmp = File(context.cacheDir, "ext-download/picked-${System.currentTimeMillis()}.apk").apply { parentFile?.mkdirs() }
        try {
            context.contentResolver.openInputStream(uri)?.use { input ->
                tmp.outputStream().use { input.copyTo(it) }
            } ?: error("Не удалось открыть файл")
            val updating = _rawInstalled.value.any { it.pkgName == ExtensionLoader.inspect(context, tmp).pkgName }
            val pkg = ExtensionLoader.installPrivate(context, tmp)
            Diag.i(TAG, "Установка из файла: $pkg")
            reloadInstalled()
            report(pkg, pkg.substringAfterLast('.'), updating)
            pkg
        } finally {
            tmp.delete()
        }
    }

    /** Returns true when the extension was removed immediately (private install). */
    fun uninstall(pkgName: String, isShared: Boolean): Boolean {
        if (ExtensionLoader.isPrivate(context, pkgName)) {
            ExtensionLoader.uninstallPrivate(context, pkgName)
            scope.launch { reloadInstalled() }
            return true
        }
        if (isShared) {
            val intent = Intent(Intent.ACTION_DELETE, Uri.parse("package:$pkgName"))
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            context.startActivity(intent)
        }
        return false
    }

    fun trust(ext: UntrustedExtension): Job = scope.launch {
        Diag.i(TAG, "Пользователь подтвердил ${ext.pkgName}, подпись ${ext.signatureHash}")
        settings.trustExtension("${ext.pkgName}:${ext.signatureHash}")
        reloadInstalled()
        report(ext.pkgName, ext.name, updated = false)
    }

    suspend fun addRepo(input: String): RepoEntity {
        val base = RepoApi.normalize(input) ?: error("Некорректная ссылка")
        val repo = withContext(Dispatchers.IO) { repoApi.fetchRepo(base) }
        repoDao.upsert(repo)
        scope.launch {
            reloadInstalled()
            refreshAvailable()
        }
        return repo
    }

    fun removeRepo(baseUrl: String) = scope.launch {
        repoDao.delete(baseUrl)
        _available.update { list -> list.filterNot { it.repoUrl == baseUrl } }
        reloadInstalled()
    }

    fun openInstallPermissionSettings() {
        if (android.os.Build.VERSION.SDK_INT < 26) return
        val intent = Intent(android.provider.Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:${context.packageName}"))
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        runCatching { context.startActivity(intent) }
    }

    private fun setStep(pkg: String, step: InstallStep) = _installSteps.update { it + (pkg to step) }
    private fun clearStep(pkg: String) = _installSteps.update { it - pkg }

    private fun registerPackageReceiver() {
        val receiver = object : BroadcastReceiver() {
            private var job: Job? = null
            override fun onReceive(ctx: Context, intent: Intent) {
                job?.cancel()
                job = scope.launch {
                    delay(500)
                    reloadInstalled()
                }
            }
        }
        val filter = IntentFilter().apply {
            addAction(Intent.ACTION_PACKAGE_ADDED)
            addAction(Intent.ACTION_PACKAGE_REPLACED)
            addAction(Intent.ACTION_PACKAGE_REMOVED)
            addDataScheme("package")
        }
        runCatching { ContextCompat.registerReceiver(context, receiver, filter, ContextCompat.RECEIVER_EXPORTED) }
    }
}
