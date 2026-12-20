package app.hikari.ui.settings

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import app.hikari.container
import app.hikari.net.DnsProvider
import app.hikari.net.NetCheck
import app.hikari.net.NetSettings
import app.hikari.net.ProxyKind
import app.hikari.net.TunnelState
import app.hikari.net.TunnelSourceMode
import app.hikari.net.Warp
import app.hikari.net.WgConfig
import app.hikari.ui.components.CardSurface
import app.hikari.ui.components.ScreenHeader
import app.hikari.ui.components.SoftButton
import app.hikari.ui.theme.corner
import app.hikari.util.readableMessage
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * «Настройки → Сеть»: DNS-over-HTTPS, a SOCKS5 / HTTP proxy and the WireGuard / AmneziaWG tunnel (WARP or the
 * user's own «.conf»). Installed supported sources can use a separate policy for the built-in tunnel.
 */
@Composable
fun NetworkScreen(onBack: () -> Unit) {
    val context = LocalContext.current
    val container = context.container
    val all by container.settings.state.collectAsState()
    val tunnelState by container.net.tunnel.state.collectAsState()
    val systemVpn by container.net.systemVpnActive.collectAsState()
    val entries by container.sources.entries.collectAsState()
    val sourceOptions = remember(entries) { installedTunnelSources(entries) }

    NetworkScreenContent(
        net = all.network,
        tunnelState = tunnelState,
        systemVpn = systemVpn,
        sourceOptions = sourceOptions,
        onBack = onBack,
        save = container.settings::updateNetwork,
        checkNetwork = { NetCheck.run(container.network.genericClient).text },
        generateWarp = {
            val (private, public) = container.net.tunnel.generateKeys()
            Warp.register(container.network.genericNonCloudflareClient, private, public)
        },
        vpnIsActive = { container.net.systemVpnActive.value },
    )
}

@Composable
internal fun NetworkScreenContent(
    net: NetSettings,
    tunnelState: TunnelState,
    systemVpn: Boolean,
    sourceOptions: List<TunnelSourceOption>,
    onBack: () -> Unit,
    save: ((NetSettings) -> NetSettings) -> Unit,
    checkNetwork: suspend () -> String,
    generateWarp: suspend () -> String,
    vpnIsActive: () -> Boolean,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()

    var check by remember { mutableStateOf<String?>(null) }
    var checking by remember { mutableStateOf(false) }
    var editConfig by remember { mutableStateOf(false) }
    var editSourceRouting by remember { mutableStateOf(false) }
    var editProxy by remember { mutableStateOf(false) }
    var editDoh by remember { mutableStateOf(false) }
    var warpBusy by remember { mutableStateOf(false) }
    var message by remember { mutableStateOf<String?>(null) }

    val pickFile = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        scope.launch {
            val result = withContext(Dispatchers.IO) {
                runCatching {
                    val text = context.contentResolver.openInputStream(uri)!!.use { it.readBytes().take(MAX_CONFIG).toByteArray().decodeToString() }
                    WgConfig.parse(text)
                    val name = uri.lastPathSegment?.substringAfterLast('/')?.substringBeforeLast('.')?.takeIf { it.isNotBlank() } ?: "Свой"
                    text to name
                }
            }
            result.onSuccess { (text, name) -> save { it.copy(tunnelConfig = text, tunnelName = name, tunnel = true) } }
                .onFailure { message = "Файл не подошёл: ${it.message}" }
        }
    }

    Column(Modifier.fillMaxSize()) {
        ScreenHeader("Сеть", onBack = onBack)
        LazyColumn(
            Modifier.fillMaxSize().navigationBarsPadding(),
            contentPadding = PaddingValues(start = 16.dp, end = 16.dp, bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            item {
                CardSurface(Modifier.fillMaxWidth()) {
                    Column(Modifier.padding(16.dp)) {
                        Text("Сейчас: " + routeText(net, tunnelState, systemVpn), style = MaterialTheme.typography.titleSmall)
                        Text(
                            check ?: if (systemVpn) {
                                "Встроенный туннель и прокси Hikari не используются, пока активен VPN Android."
                            } else if (net.tunnelActive && net.tunnelSourceMode != TunnelSourceMode.ALL) {
                                "Проверка ниже относится к общему соединению Hikari. Для источников действуют отдельные правила."
                            } else ("Каталог, источники, плеер и WebView идут этим путём. " +
                                if (net.torrents && (net.tunnelActive || net.proxyActive)) "Торренты — тоже." else "Торренты — мимо него."),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(top = 4.dp),
                        )
                        Spacer(Modifier.padding(top = 10.dp))
                        SoftButton(if (checking) "Проверяю…" else "Проверить", enabled = !checking, onClick = {
                            checking = true
                            scope.launch {
                                check = try {
                                    checkNetwork()
                                } catch (e: CancellationException) {
                                    throw e
                                } catch (e: Throwable) {
                                    "Нет связи: " + e.readableMessage()
                                }
                                checking = false
                            }
                        })
                    }
                }
            }
            item {
                Group("Туннель WireGuard / AmneziaWG") {
                    SwitchRow(
                        "Туннель",
                        if (net.tunnelConfig.isBlank()) "Сначала добавьте конфигурацию или получите WARP" else if (systemVpn && net.tunnelActive) "Приостановлен: активен VPN Android" else tunnelText(net, tunnelState),
                        net.tunnelActive,
                        enabled = net.tunnelConfig.isNotBlank(),
                    ) { enabled -> save { it.copy(tunnel = enabled) } }
                    NavRow("Источники через туннель", tunnelSourceSummary(net, sourceOptions)) { editSourceRouting = true }
                    NavRow(
                        if (warpBusy) "Получаю WARP…" else "Получить WARP",
                        "Бесплатный Cloudflare WARP с обфускацией AmneziaWG — конфигурация создастся сама",
                    ) {
                        if (warpBusy) return@NavRow
                        warpBusy = true
                        scope.launch {
                            try {
                                val conf = generateWarp()
                                save { it.copy(tunnelConfig = conf, tunnelName = "WARP", tunnel = true) }
                                message = if (vpnIsActive()) {
                                    "WARP настроен. Туннель запустится после отключения VPN Android."
                                } else "WARP готов, туннель включён"
                            } catch (e: CancellationException) {
                                throw e
                            } catch (e: Throwable) {
                                message = "Не удалось получить WARP: ${e.readableMessage()}. " +
                                    "Можно взять конфигурацию в генераторе WARP или в Amnezia и добавить её вручную."
                            } finally {
                                warpBusy = false
                            }
                        }
                    }
                    NavRow(
                        "Конфигурация",
                        if (net.tunnelConfig.isBlank()) "Вставить текст «.conf» — WireGuard, AmneziaWG, WARP" else net.tunnelName.ifBlank { "Своя" } + " · изменить",
                    ) { editConfig = true }
                    NavRow("Из файла", "Открыть «.conf» на телефоне") { pickFile.launch(arrayOf("*/*")) }
                }
            }
            item {
                Group("Прокси") {
                    ChoiceRow(
                        "Тип",
                        ProxyKind.entries.map { it.title },
                        ProxyKind.entries.indexOf(net.proxy),
                        description = if (net.tunnelActive) "Прокси не используется для запросов через встроенный туннель" else
                            "SOCKS5 или HTTP-прокси для всего приложения. MTProto — протокол только для Telegram, приложениям он не подходит",
                    ) { selected -> save { it.copy(proxy = ProxyKind.entries[selected]) } }
                    if (net.proxy != ProxyKind.NONE) {
                        NavRow(
                            "Сервер",
                            if (net.proxyHost.isBlank()) "Не задан" else "${net.proxyHost}:${net.proxyPort}" + if (net.proxyUser.isNotEmpty()) " · с логином" else "",
                        ) { editProxy = true }
                    }
                }
            }
            item {
                Group("Торренты") {
                    val way = net.tunnelActive || net.proxyActive
                    SwitchRow(
                        "Торренты через туннель или прокси",
                        when {
                            !way -> "Сначала включите туннель или прокси"
                            else -> "Встроенный TorrServer пускает трекеры и соединения с пирами " +
                                (if (net.tunnelActive) "через туннель" else "через прокси") +
                                ". UDP (DHT, uTP) прокси не передаёт — пиров может быть меньше, скорость ниже"
                        },
                        net.torrents && way,
                        enabled = way,
                    ) { enabled -> save { it.copy(torrents = enabled) } }
                }
            }
            item {
                Group("Обход Cloudflare") {
                    SwitchRow(
                        "Обходить проверку Cloudflare",
                        "Автоматическая проверка браузера выполняется в WebView. Для источников Hikari запрос " +
                            "повторяется один раз после получения новой сессии. Интерактивную капчу нужно пройти вручную через вход на сайт.",
                        net.cfBypass,
                    ) { enabled -> save { it.copy(cfBypass = enabled) } }
                }
            }
            item {
                Group("DNS") {
                    ChoiceRow(
                        "DNS-over-HTTPS",
                        DnsProvider.entries.map { it.title },
                        DnsProvider.entries.indexOf(net.dns),
                        description = "Адреса сайтов спрашиваются по HTTPS — провайдер не подменит ответ. " +
                            "Через туннель и SOCKS5 адреса определяет их сервер",
                    ) { i ->
                        val provider = DnsProvider.entries[i]
                        save { it.copy(dns = provider) }
                        if (provider == DnsProvider.CUSTOM && net.customDoh.isBlank()) editDoh = true
                    }
                    if (net.dns == DnsProvider.CUSTOM) {
                        NavRow("Свой сервер", net.customDoh.ifBlank { "Не задан" }) { editDoh = true }
                    }
                }
            }
        }
    }

    if (editSourceRouting) {
        TunnelSourceRulesDialog(
            initialMode = net.tunnelSourceMode, initialIds = net.tunnelSourceIds,
            sources = sourceOptions, onDismiss = { editSourceRouting = false },
            onSave = { mode, ids ->
                save { it.copy(tunnelSourceMode = mode, tunnelSourceIds = ids) }
                editSourceRouting = false
            },
        )
    }
    if (editConfig) {
        ConfigDialog(
            initial = net.tunnelConfig,
            onDismiss = { editConfig = false },
            onDelete = if (net.tunnelConfig.isBlank()) null else {
                {
                    save { it.copy(tunnelConfig = "", tunnelName = "", tunnel = false) }
                    editConfig = false
                }
            },
            onSave = { text ->
                save { current ->
                    val name = if (text == current.tunnelConfig) current.tunnelName else "Своя"
                    current.copy(tunnelConfig = text, tunnelName = name, tunnel = true)
                }
                editConfig = false
            },
        )
    }
    if (editProxy) {
        ProxyDialog(net, onDismiss = { editProxy = false }) { edit ->
            save { it.copy(proxyHost = edit.proxyHost, proxyPort = edit.proxyPort,
                proxyUser = edit.proxyUser, proxyPassword = edit.proxyPassword) }
            editProxy = false
        }
    }
    if (editDoh) {
        DohDialog(net.customDoh, onDismiss = { editDoh = false }) { url ->
            save { it.copy(customDoh = url, dns = DnsProvider.CUSTOM) }
            editDoh = false
        }
    }
    message?.let { text ->
        AlertDialog(
            onDismissRequest = { message = null },
            text = { Text(text) },
            confirmButton = { TextButton(onClick = { message = null }) { Text("OK") } },
        )
    }
}

/** «через туннель WARP», «через SOCKS5 1.2.3.4:1080», «напрямую · DNS Cloudflare». */
internal fun routeText(net: NetSettings, tunnel: TunnelState, systemVpn: Boolean = false): String = when {
    systemVpn -> "через VPN Android"
    net.tunnelActive -> "через туннель " + net.tunnelName.ifBlank { "WireGuard" } + when (tunnel) {
        is TunnelState.Running -> ""
        is TunnelState.Failed -> " (не работает)"
        else -> " (запускается)"
    } + if (net.tunnelSourceMode == TunnelSourceMode.ALL) "" else " · фильтр источников"
    net.proxyActive -> "через ${net.proxy.title} ${net.proxyHost}:${net.proxyPort}"
    else -> "напрямую" + if (net.dohUrl != null) " · DNS ${if (net.dns == DnsProvider.CUSTOM) "свой" else net.dns.title}" else ""
}

/** The line under the switch of the tunnel. */
internal fun tunnelText(net: NetSettings, state: TunnelState, now: Long = System.currentTimeMillis() / 1000): String {
    val name = net.tunnelName.ifBlank { "Своя конфигурация" }
    if (!net.tunnelActive) return "$name · выключен"
    return name + " · " + when (state) {
        TunnelState.Off, TunnelState.Starting -> "запускается…"
        is TunnelState.Running -> state.handshakeAt?.let { at ->
            val ago = (now - at).coerceAtLeast(0)
            if (ago > 180) "нет ответа от сервера ${ago / 60} мин" else "подключено"
        } ?: "ждёт ответа сервера…"
        is TunnelState.Failed -> "ошибка: ${state.message}"
    }
}

@Composable
private fun ConfigDialog(initial: String, onDismiss: () -> Unit, onDelete: (() -> Unit)?, onSave: (String) -> Unit) {
    var text by remember { mutableStateOf(initial) }
    val error = remember(text) { if (text.isBlank()) null else runCatching { WgConfig.parse(text) }.exceptionOrNull()?.message }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Конфигурация туннеля") },
        text = {
            Column {
                Text(
                    "Текст «.conf» WireGuard или AmneziaWG: [Interface] и [Peer]. Параметры AmneziaWG (Jc, Jmin, Jmax, S1–S4, H1–H4, I1–I5) поддерживаются. " +
                        "Не включайте этот же конфиг одновременно в другом VPN-приложении: сервер увидит один ключ с двух адресов, и оба соединения будут рваться.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(bottom = 8.dp),
                )
                OutlinedTextField(
                    text,
                    { text = it },
                    textStyle = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
                    shape = RoundedCornerShape(corner(14)),
                    isError = error != null,
                    supportingText = error?.let { { Text(it) } },
                    modifier = Modifier.fillMaxWidth().heightIn(min = 160.dp, max = 320.dp),
                )
            }
        },
        confirmButton = {
            TextButton(onClick = { onSave(text.trim()) }, enabled = text.isNotBlank() && error == null) { Text("Сохранить") }
        },
        dismissButton = {
            Row {
                if (onDelete != null) TextButton(onClick = onDelete) { Text("Удалить", color = MaterialTheme.colorScheme.error) }
                TextButton(onClick = onDismiss) { Text("Отмена") }
            }
        },
    )
}

@Composable
private fun ProxyDialog(net: NetSettings, onDismiss: () -> Unit, onSave: (NetSettings) -> Unit) {
    var host by remember { mutableStateOf(net.proxyHost) }
    var port by remember { mutableStateOf(net.proxyPort.toString()) }
    var user by remember { mutableStateOf(net.proxyUser) }
    var password by remember { mutableStateOf(net.proxyPassword) }
    val portValue = port.toIntOrNull()?.takeIf { it in 1..65535 }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Прокси ${net.proxy.title}") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                val shape = RoundedCornerShape(corner(14))
                Row {
                    OutlinedTextField(host, { host = it.trim() }, label = { Text("Адрес") }, singleLine = true, shape = shape, modifier = Modifier.weight(1f))
                    Spacer(Modifier.width(8.dp))
                    OutlinedTextField(
                        port, { port = it.filter(Char::isDigit).take(5) }, label = { Text("Порт") }, singleLine = true, shape = shape,
                        isError = portValue == null, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                        modifier = Modifier.width(96.dp),
                    )
                }
                OutlinedTextField(user, { user = it }, label = { Text("Логин (если нужен)") }, singleLine = true, shape = shape, modifier = Modifier.fillMaxWidth())
                OutlinedTextField(
                    password, { password = it }, label = { Text("Пароль") }, singleLine = true, shape = shape,
                    visualTransformation = PasswordVisualTransformation(), modifier = Modifier.fillMaxWidth(),
                )
            }
        },
        confirmButton = {
            TextButton(
                onClick = { onSave(net.copy(proxyHost = host, proxyPort = portValue ?: net.proxyPort, proxyUser = user, proxyPassword = password)) },
                enabled = host.isNotBlank() && portValue != null,
            ) { Text("Сохранить") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Отмена") } },
    )
}

@Composable
private fun DohDialog(initial: String, onDismiss: () -> Unit, onSave: (String) -> Unit) {
    var url by remember { mutableStateOf(initial.ifBlank { "https://" }) }
    val valid = url.startsWith("https://") && url.length > "https://x.y".length && ' ' !in url
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Свой DNS-over-HTTPS") },
        text = {
            Column {
                Text(
                    "Адрес сервера целиком, например https://dns.comss.one/dns-query",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(bottom = 8.dp),
                )
                OutlinedTextField(
                    url, { url = it.trim() }, singleLine = true, isError = !valid, shape = RoundedCornerShape(corner(14)),
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri), modifier = Modifier.fillMaxWidth(),
                )
            }
        },
        confirmButton = { TextButton(onClick = { onSave(url) }, enabled = valid) { Text("Сохранить") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Отмена") } },
    )
}

/** A «.conf» is a few hundred bytes: anything much bigger is not one. */
private const val MAX_CONFIG = 64 * 1024
