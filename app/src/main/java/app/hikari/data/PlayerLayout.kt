package app.hikari.data

/** Where a player button sits. */
enum class PlayerZone(val key: String, val title: String) {
    Top("top", "Сверху"),
    Center("center", "В центре"),
    SeekStart("seekStart", "Над полосой слева"),
    SeekEnd("seekEnd", "Над полосой справа"),
    BottomStart("bottomStart", "Снизу слева"),
    BottomEnd("bottomEnd", "Снизу справа"),
}

/**
 * Every button the player can show; [defaultZone] is where it goes back from «Ещё».
 * [labeled] buttons are chips with text that can also be shown as a bare icon.
 */
enum class PlayerControl(
    val key: String,
    val title: String,
    val defaultZone: PlayerZone,
    val hint: String? = null,
    val labeled: Boolean = false,
) {
    Quality("quality", "Видео и качество", PlayerZone.Top, "Видна, когда источник нашёл видео", labeled = true),
    Dub("dub", "Озвучка", PlayerZone.Top, "Видна, если у источника несколько озвучек", labeled = true),
    Includer("includer", "Инклудер", PlayerZone.Top, "Видео и озвучка из разных источников", labeled = true),
    Audio("audio", "Аудиодорожка", PlayerZone.Top, "Видна, если в видео несколько дорожек"),
    Subtitles("subs", "Субтитры", PlayerZone.Top),
    Speed("speed", "Скорость", PlayerZone.Top, labeled = true),
    Pip("pip", "Картинка в картинке", PlayerZone.Top),
    Settings("settings", "Настройки плеера", PlayerZone.Top),
    Prev("prev", "Предыдущая серия", PlayerZone.Center),
    Rewind("rewind", "Назад", PlayerZone.Center, "На шаг перемотки"),
    PlayPause("play", "Пауза и просмотр", PlayerZone.Center),
    Forward("forward", "Вперёд", PlayerZone.Center, "На шаг перемотки"),
    Next("next", "Следующая серия", PlayerZone.Center),
    Time("time", "Время", PlayerZone.BottomStart, "Нажатие в плеере переключает «сколько осталось»"),
    Skip("skip", "Пропустить", PlayerZone.BottomStart, "Перематывает опенинг или эндинг", labeled = true),
    Resize("resize", "Формат кадра", PlayerZone.BottomStart, labeled = true),
    Episodes("episodes", "Список серий", PlayerZone.BottomEnd, "Видна, если серий больше одной", labeled = true),
    NextLabeled("nextLabeled", "«Следующая» с подписью", PlayerZone.BottomEnd),
    Lock("lock", "Блокировка экрана", PlayerZone.Top, "Защита от случайных касаний"),
    Mute("mute", "Без звука", PlayerZone.Top),
    Rotate("rotate", "Перевернуть экран", PlayerZone.Top),
    External("external", "Другой плеер", PlayerZone.Top, "MX Player, VLC и другие"),
    More("more", "Ещё", PlayerZone.Top, "Открывает все кнопки, которых нет на экране"),
    ;

    companion object {
        fun of(key: String): PlayerControl? = entries.firstOrNull { it.key == key }
    }
}

/**
 * Which buttons the player shows and in what order, zone by zone. A button that is in no zone is not on the
 * screen: it waits in the «Ещё» menu ([overflow]) unless it is [off] — hidden completely ([removed]).
 * [iconOnly] — chips shown without their text. Stored as `v=4;top=a,b;center=c;…;icons=d;off=e`.
 */
data class PlayerLayout(
    val zones: Map<PlayerZone, List<PlayerControl>>,
    val iconOnly: Set<PlayerControl> = emptySet(),
    val off: Set<PlayerControl> = emptySet(),
) {

    fun items(zone: PlayerZone): List<PlayerControl> = zones[zone].orEmpty()

    fun zoneOf(control: PlayerControl): PlayerZone? = zones.entries.firstOrNull { control in it.value }?.key

    /** Everything that is not on the screen: in «Ещё» or hidden completely. */
    val hidden: List<PlayerControl> get() = PlayerControl.entries.filter { zoneOf(it) == null }

    /** What the «Ещё» button lists: buttons that are not on the screen and not hidden completely. */
    val overflow: List<PlayerControl> get() = hidden.filter { it != PlayerControl.More && it !in off }

    /** Hidden completely — neither on the screen nor in «Ещё». «Ещё» itself off the screen is here too. */
    val removed: List<PlayerControl> get() = hidden.filter { it == PlayerControl.More || it in off }

    fun isRemoved(control: PlayerControl): Boolean = zoneOf(control) == null && (control == PlayerControl.More || control in off)

    val shownCount: Int get() = zones.values.sumOf { it.size }

    fun isIconOnly(control: PlayerControl): Boolean = control.labeled && control in iconOnly

    /** Moves [control] to the end of [zone]; `null` sends it to «Ещё» («Ещё» itself — away). */
    fun move(control: PlayerControl, zone: PlayerZone?): PlayerLayout {
        if (zone != null && zoneOf(control) == zone) return this
        return insert(control, zone, Int.MAX_VALUE)
    }

    /**
     * Puts [control] into [zone] at [index] (counted without the control itself) — what a drop does.
     * `null` zone sends it to «Ещё».
     */
    fun insert(control: PlayerControl, zone: PlayerZone?, index: Int): PlayerLayout {
        val cleaned = PlayerZone.entries.associateWith { z -> items(z) - control }
        if (zone == null) return copy(zones = cleaned, off = off - control)
        val list = cleaned.getValue(zone).toMutableList()
        list.add(index.coerceIn(0, list.size), control)
        return copy(zones = cleaned + (zone to list), off = off - control)
    }

    /** Hides [control] completely: it leaves the screen and is not listed in «Ещё». */
    fun remove(control: PlayerControl): PlayerLayout =
        copy(zones = PlayerZone.entries.associateWith { z -> items(z) - control }, off = off + control)

    /** Puts a button that is not on the screen back where it came from (the end of its [PlayerControl.defaultZone]). */
    fun restore(control: PlayerControl): PlayerLayout = if (zoneOf(control) != null) this else move(control, control.defaultZone)

    /** Moves [control] one place earlier (`-1`) or later (`+1`) inside its zone. */
    fun shift(control: PlayerControl, delta: Int): PlayerLayout {
        val zone = zoneOf(control) ?: return this
        val list = items(zone).toMutableList()
        val from = list.indexOf(control)
        val to = (from + delta).coerceIn(0, list.lastIndex)
        if (from == to) return this
        list.removeAt(from)
        list.add(to, control)
        return copy(zones = zones + (zone to list))
    }

    fun canShift(control: PlayerControl, delta: Int): Boolean {
        val zone = zoneOf(control) ?: return false
        val i = items(zone).indexOf(control) + delta
        return i in items(zone).indices
    }

    fun withIconOnly(control: PlayerControl, iconOnly: Boolean): PlayerLayout =
        copy(iconOnly = if (iconOnly) this.iconOnly + control else this.iconOnly - control)

    fun encode(): String = buildList {
        add("v=$VERSION")
        PlayerZone.entries.forEach { z -> add(z.key + "=" + items(z).joinToString(",") { it.key }) }
        if (iconOnly.isNotEmpty()) add("icons=" + PlayerControl.entries.filter { it in iconOnly }.joinToString(",") { it.key })
        val gone = PlayerControl.entries.filter { it in off && zoneOf(it) == null && it != PlayerControl.More }
        if (gone.isNotEmpty()) add("off=" + gone.joinToString(",") { it.key })
    }.joinToString(";")

    companion object {
        private const val VERSION = 4

        val Default = PlayerLayout(
            mapOf(
                PlayerZone.Top to listOf(
                    PlayerControl.Quality, PlayerControl.Dub, PlayerControl.Includer, PlayerControl.Audio, PlayerControl.Subtitles, PlayerControl.Speed,
                    PlayerControl.Pip, PlayerControl.Settings, PlayerControl.More,
                ),
                PlayerZone.Center to listOf(PlayerControl.Prev, PlayerControl.Rewind, PlayerControl.PlayPause, PlayerControl.Forward, PlayerControl.Next),
                PlayerZone.SeekStart to emptyList(),
                PlayerZone.SeekEnd to emptyList(),
                PlayerZone.BottomStart to listOf(PlayerControl.Time, PlayerControl.Skip, PlayerControl.Resize),
                PlayerZone.BottomEnd to listOf(PlayerControl.Episodes, PlayerControl.NextLabeled),
            ),
        )

        /**
         * Unknown zones and buttons are skipped, a button is kept only in its first zone; broken text gives [Default].
         * Layouts saved before «Ещё» existed get the button at the end of the top bar; layouts saved before «Озвучка»
         * get it right after «Видео и качество» (in «Ещё» or hidden, if that one is there).
         */
        fun decode(text: String?): PlayerLayout {
            if (text.isNullOrBlank() || '=' !in text) return Default
            val seen = HashSet<PlayerControl>()
            val zones = HashMap<PlayerZone, List<PlayerControl>>()
            var version = 1
            var icons = emptySet<PlayerControl>()
            var off = emptySet<PlayerControl>()
            text.split(';').forEach { part ->
                val key = part.substringBefore('=').trim()
                val value = part.substringAfter('=')
                when (key) {
                    "v" -> version = value.trim().toIntOrNull() ?: 1
                    "icons" -> icons = value.split(',').mapNotNull { PlayerControl.of(it.trim()) }.filter { it.labeled }.toSet()
                    "off" -> off = value.split(',').mapNotNull { PlayerControl.of(it.trim()) }.toSet()
                    else -> {
                        val zone = PlayerZone.entries.firstOrNull { it.key == key } ?: return@forEach
                        zones[zone] = value.split(',')
                            .mapNotNull { PlayerControl.of(it.trim()) }
                            .filter { seen.add(it) }
                    }
                }
            }
            if (zones.isEmpty()) return Default
            if (version < 2 && PlayerControl.More !in seen) {
                zones[PlayerZone.Top] = zones[PlayerZone.Top].orEmpty() + PlayerControl.More
            }
            if (version < 3 && PlayerControl.Dub !in seen && PlayerControl.Dub !in off) {
                val zone = zones.entries.firstOrNull { PlayerControl.Quality in it.value }?.key
                if (zone != null) {
                    val list = zones.getValue(zone).toMutableList()
                    list.add(list.indexOf(PlayerControl.Quality) + 1, PlayerControl.Dub)
                    zones[zone] = list
                    seen += PlayerControl.Dub
                } else if (PlayerControl.Quality in off) {
                    off = off + PlayerControl.Dub
                }
                if (PlayerControl.Quality in icons) icons = icons + PlayerControl.Dub
            }
            return PlayerLayout(zones, icons, (off - seen - PlayerControl.More))
        }
    }
}

/** What a double tap does. */
enum class TapAction(val title: String) {
    Seek("Перемотка"),
    PlayPause("Пауза"),
    Resize("Формат кадра"),
    None("Ничего"),
}
