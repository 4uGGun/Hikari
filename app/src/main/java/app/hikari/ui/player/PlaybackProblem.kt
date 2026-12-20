package app.hikari.ui.player

import eu.kanade.tachiyomi.network.HttpException
import app.hikari.net.SOURCE_TORRENT_UNSUPPORTED
import app.hikari.net.SourceRouteChanged
import app.hikari.net.SourceTunnelUnavailable
import app.hikari.net.SourceNetworkUnsupported
import app.hikari.sources.HikariRestrictedRouteException
import java.net.SocketException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import javax.net.ssl.SSLException

enum class PlayerRecovery {
    Retry,
    RefreshLink,
    ChooseVideo,
    Back,
}

enum class PlaybackProblem(val message: String, val recovery: PlayerRecovery = PlayerRecovery.Retry) {
    SourceMissing("Источник не установлен. Можно вернуться и попробовать другой источник.", PlayerRecovery.Back),
    SourceTimeout("Источник не ответил вовремя."),
    SourceUnavailable("Не удалось получить видео от источника."),
    Network("Не удалось подключиться. Проверьте подключение к интернету."),
    VideoServerTimeout("Сервер видео не ответил вовремя."),
    VideoServerUnavailable("Сервер видео недоступен или не отдал видео."),
    VideoLinkUnavailable("Ссылка на видео больше не работает или доступ к ней закрыт.", PlayerRecovery.RefreshLink),
    VideoFormat("Сервер прислал данные в неподдерживаемом формате.", PlayerRecovery.ChooseVideo),
    DamagedVideo("Похоже, файл видео неполный или повреждён.", PlayerRecovery.ChooseVideo),
    VideoCodec("Устройство не смогло декодировать это видео.", PlayerRecovery.ChooseVideo),
    AudioCodec("Устройство не смогло декодировать звук этого видео.", PlayerRecovery.ChooseVideo),
    ProtectedVideo("Не удалось воспроизвести защищённое видео.", PlayerRecovery.ChooseVideo),
    NoVariants("Для этой серии нет доступных вариантов. Можно вернуться и попробовать другой источник.", PlayerRecovery.Back),
    NoPlayableVariants("Ни один из найденных вариантов не удалось открыть.", PlayerRecovery.ChooseVideo),
    SourceTorrentRouting(SOURCE_TORRENT_UNSUPPORTED, PlayerRecovery.ChooseVideo),
    SourceMediaRouting("Этот поток не поддерживает маршрут источника Hikari.", PlayerRecovery.ChooseVideo),
    TunnelUnavailable("Туннель для этого источника не запущен."),
    RouteChanged("Маршрут источника изменился. Повторите запрос."),
    TorrentTimeout("Торрент не загрузился вовремя. Возможно, его сейчас никто не раздаёт."),
    TorrentUnavailable("Не удалось открыть торрент.", PlayerRecovery.ChooseVideo),
    TorrentEpisodeMissing("В этой раздаче не найден файл выбранной серии. Попробуйте другую раздачу.", PlayerRecovery.ChooseVideo),
    TorrentsOff("Торренты выключены. Включите TorrServer: Другое → Торренты.", PlayerRecovery.Back),
    Unknown("Не удалось воспроизвести видео."),
}

internal fun primaryPlayerRecovery(recommended: PlayerRecovery, hasVideoChoices: Boolean): PlayerRecovery =
    if (recommended == PlayerRecovery.ChooseVideo && !hasVideoChoices) PlayerRecovery.Retry else recommended

internal fun networkProblem(error: Throwable?, timeout: PlaybackProblem): PlaybackProblem? {
    val causes = generateSequence(error) { it.cause }.toList()
    return when {
        causes.any { it is SourceTunnelUnavailable } -> PlaybackProblem.TunnelUnavailable
        causes.any { it is SourceRouteChanged } -> PlaybackProblem.RouteChanged
        causes.any { it is SourceNetworkUnsupported || it is HikariRestrictedRouteException } -> PlaybackProblem.SourceMediaRouting
        causes.any { it is SocketTimeoutException } -> timeout
        causes.any { it is UnknownHostException || it is SocketException || it is SSLException } -> PlaybackProblem.Network
        else -> null
    }
}

internal fun sourceLoadingProblem(error: Throwable): PlaybackProblem =
    when (httpCode(error)) {
        408, 504 -> PlaybackProblem.SourceTimeout
        null -> networkProblem(error, PlaybackProblem.SourceTimeout) ?: PlaybackProblem.SourceUnavailable
        else -> PlaybackProblem.SourceUnavailable
    }

internal fun videoLoadingProblem(error: Throwable, resolvingLink: Boolean = true): PlaybackProblem {
    val code = httpCode(error)
    return when {
        code == null -> networkProblem(error, PlaybackProblem.VideoServerTimeout) ?: PlaybackProblem.VideoServerUnavailable
        resolvingLink -> videoHttpProblem(code)
        code == 408 || code == 504 -> PlaybackProblem.VideoServerTimeout
        else -> PlaybackProblem.VideoServerUnavailable
    }
}

private fun httpCode(error: Throwable): Int? =
    generateSequence(error) { it.cause }.filterIsInstance<HttpException>().firstOrNull()?.code

internal fun videoHttpProblem(code: Int): PlaybackProblem = when (code) {
    401, 403, 404, 410 -> PlaybackProblem.VideoLinkUnavailable
    408, 504 -> PlaybackProblem.VideoServerTimeout
    416 -> PlaybackProblem.DamagedVideo
    else -> PlaybackProblem.VideoServerUnavailable
}

/** StreamProbe currently reports a fixed diagnostic string, not a status or media type. */
internal fun probeProblem(reason: String): PlaybackProblem = when (reason) {
    PlaybackProblem.TunnelUnavailable.message -> PlaybackProblem.TunnelUnavailable
    PlaybackProblem.RouteChanged.message -> PlaybackProblem.RouteChanged
    PlaybackProblem.SourceMediaRouting.message -> PlaybackProblem.SourceMediaRouting
    "сервер ответил 401" -> videoHttpProblem(401)
    "сервер ответил 403" -> videoHttpProblem(403)
    "сервер ответил 404" -> videoHttpProblem(404)
    "сервер ответил 410" -> videoHttpProblem(410)
    "вместо видео пришла веб-страница", "вместо видео пришёл ответ API" -> PlaybackProblem.VideoFormat
    else -> PlaybackProblem.VideoServerUnavailable
}

internal fun exhaustedVideoProblem(problems: List<PlaybackProblem>): PlaybackProblem =
    if (problems.isEmpty()) PlaybackProblem.NoVariants
    else problems.distinct().singleOrNull() ?: PlaybackProblem.NoPlayableVariants
