package app.hikari.util

import eu.kanade.tachiyomi.animesource.model.SAnime
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale

val RU: Locale = Locale.forLanguageTag("ru")

/**
 * The flag of the country a language is mostly spoken in, as an emoji: 🇷🇺 for "ru", 🇧🇷 for "pt-BR",
 * 🌐 for multi-language sources and for languages without an obvious country.
 */
fun flagEmoji(code: String): String {
    val c = code.trim().lowercase().replace('_', '-')
    val region = c.substringAfter('-', "").takeIf { it.length == 2 && it.all { ch -> ch in 'a'..'z' } }
    val country = region ?: when (c.substringBefore('-')) {
        "ru" -> "ru"; "en" -> "gb"; "ja" -> "jp"; "uk" -> "ua"; "be" -> "by"; "kk" -> "kz"
        "es" -> if (c == "es-419") "mx" else "es"
        "pt" -> "pt"; "fr" -> "fr"; "de" -> "de"; "it" -> "it"; "tr" -> "tr"; "ar" -> "sa"; "id" -> "id"
        "vi" -> "vn"; "th" -> "th"; "zh" -> if ("hant" in c || c.endsWith("tw")) "tw" else "cn"; "ko" -> "kr"
        "pl" -> "pl"; "hi" -> "in"; "bn" -> "bd"; "fa" -> "ir"; "he" -> "il"; "ms" -> "my"; "fil", "tl" -> "ph"
        "nl" -> "nl"; "cs" -> "cz"; "ro" -> "ro"; "hu" -> "hu"; "el" -> "gr"; "sv" -> "se"; "fi" -> "fi"
        "da" -> "dk"; "no", "nb" -> "no"; "bg" -> "bg"; "sr" -> "rs"; "hr" -> "hr"; "ka" -> "ge"; "uz" -> "uz"
        "ta", "te", "ml", "mr" -> "in"; "ur" -> "pk"; "my" -> "mm"; "km" -> "kh"; "lt" -> "lt"; "lv" -> "lv"
        else -> null
    } ?: return "\uD83C\uDF10"
    return country.uppercase().map { ch -> String(Character.toChars(0x1F1E6 + (ch - 'A'))) }.joinToString("")
}

/** "🇷🇺 Русский". */
fun languageLabel(code: String): String = "${flagEmoji(code)}\u00A0${languageName(code)}"

fun languageName(code: String): String = when (code.lowercase()) {
    "all" -> "Многоязычные"
    "other", "" -> "Другие"
    else -> {
        val locale = Locale.forLanguageTag(code)
        locale.getDisplayName(RU).replaceFirstChar { it.titlecase(RU) }.ifBlank { code.uppercase() }
    }
}

fun plural(n: Int, one: String, few: String, many: String): String {
    val n10 = n % 10
    val n100 = n % 100
    val word = when {
        n10 == 1 && n100 != 11 -> one
        n10 in 2..4 && n100 !in 12..14 -> few
        else -> many
    }
    return "$n $word"
}

fun episodesCount(n: Int) = plural(n, "серия", "серии", "серий")

fun formatTime(ms: Long): String {
    val total = (ms / 1000).coerceAtLeast(0)
    val h = total / 3600
    val m = (total % 3600) / 60
    val s = total % 60
    return if (h > 0) "%d:%02d:%02d".format(h, m, s) else "%d:%02d".format(m, s)
}

fun remainingText(positionMs: Long, durationMs: Long): String? {
    if (durationMs <= 0 || positionMs <= 0) return null
    val left = ((durationMs - positionMs) / 60_000).toInt()
    return if (left <= 0) "почти досмотрено" else "осталось ${plural(left, "минута", "минуты", "минут")}"
}

fun relativeDay(timestamp: Long, now: Long = System.currentTimeMillis()): String {
    val cal = Calendar.getInstance().apply { timeInMillis = now }
    val today = cal.get(Calendar.YEAR) * 1000 + cal.get(Calendar.DAY_OF_YEAR)
    cal.timeInMillis = timestamp
    val day = cal.get(Calendar.YEAR) * 1000 + cal.get(Calendar.DAY_OF_YEAR)
    val sameYear = cal.get(Calendar.YEAR) == Calendar.getInstance().apply { timeInMillis = now }.get(Calendar.YEAR)
    return when {
        day == today -> "Сегодня"
        day == today - 1 -> "Вчера"
        sameYear -> SimpleDateFormat("d MMMM", RU).format(Date(timestamp))
        else -> SimpleDateFormat("d MMMM yyyy", RU).format(Date(timestamp))
    }
}

/** "сегодня в 17:15", "завтра в 17:15", "8 ноября". */
fun upcomingDay(timestamp: Long, now: Long = System.currentTimeMillis()): String {
    val cal = Calendar.getInstance().apply { timeInMillis = now }
    val today = cal.get(Calendar.YEAR) * 1000 + cal.get(Calendar.DAY_OF_YEAR)
    cal.add(Calendar.DAY_OF_YEAR, 1)
    val tomorrow = cal.get(Calendar.YEAR) * 1000 + cal.get(Calendar.DAY_OF_YEAR)
    cal.timeInMillis = timestamp
    val day = cal.get(Calendar.YEAR) * 1000 + cal.get(Calendar.DAY_OF_YEAR)
    val time = SimpleDateFormat("HH:mm", RU).format(Date(timestamp))
    return when (day) {
        today -> "сегодня в $time"
        tomorrow -> "завтра в $time"
        else -> SimpleDateFormat("d MMMM", RU).format(Date(timestamp))
    }
}

fun shortDate(timestamp: Long): String = SimpleDateFormat("d MMM yyyy", RU).format(Date(timestamp))

fun clockTime(timestamp: Long): String = SimpleDateFormat("HH:mm", RU).format(Date(timestamp))

fun statusName(status: Int): String? = when (status) {
    SAnime.ONGOING -> "Онгоинг"
    SAnime.COMPLETED -> "Завершён"
    SAnime.LICENSED -> "Лицензирован"
    SAnime.PUBLISHING_FINISHED -> "Выпуск завершён"
    SAnime.CANCELLED -> "Отменён"
    SAnime.ON_HIATUS -> "На паузе"
    else -> null
}

fun episodeNumberText(number: Float): String? {
    if (number < 0) return null
    return if (number % 1f == 0f) number.toInt().toString() else number.toString()
}

/**
 * «5. Название»: the number before the name of an episode whose number gave way to its frame. A name that already
 * begins with the number («Серия 5», «5 серия. …», «Episode 05: …») stays as it is; an episode without a number too.
 */
fun numberedEpisodeName(name: String, number: Float): String {
    val n = episodeNumberText(number) ?: return name
    val s = name.trim()
    if (s.isEmpty()) return "Серия $n"
    val head = Regex("^(?:(?:серия|эпизод|episode|ep|e)\\.?\\s*[#№]?\\s*)?0*" + Regex.escape(n) + "(?!\\d|[.,]\\d)", RegexOption.IGNORE_CASE)
    return if (head.containsMatchIn(s)) s else "$n. $s"
}

fun Throwable.readableMessage(): String {
    val msg = message?.takeIf { it.isNotBlank() }
    return when {
        this is java.net.UnknownHostException -> "Нет соединения с сервером. Проверьте интернет."
        this is java.net.SocketTimeoutException -> "Сервер не отвечает (таймаут)."
        msg != null && msg.contains("HTTP error 403") -> "Доступ запрещён (403). Возможно, нужна проверка Cloudflare — откройте источник в WebView."
        msg != null && msg.contains("HTTP error 503") -> "Сервер недоступен (503). Попробуйте открыть в WebView."
        msg != null -> msg
        else -> javaClass.simpleName
    }
}
