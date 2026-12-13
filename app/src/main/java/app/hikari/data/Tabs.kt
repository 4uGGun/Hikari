package app.hikari.data

/** Screens that can be tabs of the bottom bar. */
enum class AppTab(val title: String, val description: String) {
    HOME("Главная", "Лента Shikimori и «Продолжить просмотр»"),
    SEARCH("Поиск", "Каталог и источники"),
    SOURCES("Источники", "Мои источники, расширения и модули"),
    FAVORITES("Библиотека", "Сохранённые тайтлы, списки и новые серии"),
    ACTIVITY("Активность", "Новые серии и история — на одной вкладке"),
    UPDATES("Новое", "Новые серии из библиотеки по дням"),
    HISTORY("История", "Что смотрели — по тайтлам"),
    SHORTS("Шортсы", "Случайные короткие моменты из серий"),
    SETTINGS("Другое", "Настройки приложения и полезные разделы"),
    ;

    /** «Другое» stays reachable: this tab cannot be removed. */
    val required: Boolean get() = this == SETTINGS

    companion object {
        val DEFAULT = listOf(HOME, SEARCH, FAVORITES, ACTIVITY, SETTINGS)
        const val MAX = 5
        const val MIN = 2

        fun decode(raw: String?): List<AppTab> {
            if (raw.isNullOrBlank()) return DEFAULT
            val list = raw.split(',').mapNotNull { v -> entries.firstOrNull { it.name == v.trim() } }.distinct()
            return normalize(list)
        }

        /** At most [MAX] tabs, «Другое» always among them. */
        fun normalize(list: List<AppTab>): List<AppTab> {
            var tabs = list.distinct()
            if (SETTINGS !in tabs) tabs = tabs.take(MAX - 1) + SETTINGS
            if (tabs.size > MAX) tabs = (tabs - SETTINGS).take(MAX - 1) + SETTINGS
            // Only «Другое» left: «Главная» comes back.
            if (tabs.size < MIN) tabs = listOf(HOME) + tabs
            return tabs
        }

        /**
         * Tabs saved before «Активность»: «Уведомления» and «История» together become it, and the freed place
         * goes to «Поиск». Null — nothing was saved (the default applies).
         */
        fun migrate(raw: String?): String? {
            if (raw.isNullOrBlank()) return null
            val list = decode(raw).toMutableList()
            if (UPDATES !in list || HISTORY !in list) return raw
            val at = list.indexOfFirst { it == UPDATES || it == HISTORY }
            list.removeAll { it == UPDATES || it == HISTORY }
            list.add(at.coerceAtMost(list.size), ACTIVITY)
            if (SEARCH !in list && list.size < MAX) list.add(if (list.firstOrNull() == HOME) 1 else 0, SEARCH)
            return encode(normalize(list))
        }

        /** «Новое» and «История» are on the bar on their own, without «Активность». */
        fun isSplit(list: List<AppTab>): Boolean = ACTIVITY !in list && (UPDATES in list || HISTORY in list)

        /** There is room for two tabs instead of «Активность»; on a full bar «Поиск» gives its place while «Главная» has the search. */
        fun canSplit(list: List<AppTab>): Boolean = ACTIVITY in list && (list.size < MAX || (HOME in list && SEARCH in list))

        /** «Активность» becomes «Новое» and «История» in its place. */
        fun split(list: List<AppTab>): List<AppTab> {
            if (!canSplit(list)) return list
            val tabs = list.toMutableList()
            var at = tabs.indexOf(ACTIVITY)
            tabs.removeAt(at)
            tabs.removeAll { it == UPDATES || it == HISTORY }
            if (tabs.size + 2 > MAX) {
                val search = tabs.indexOf(SEARCH)
                tabs.removeAt(search)
                if (search < at) at--
            }
            tabs.add(at.coerceAtMost(tabs.size), HISTORY)
            tabs.add(at.coerceAtMost(tabs.size), UPDATES)
            return normalize(tabs)
        }

        /** «Новое» and «История» come back together as «Активность»; the freed place goes to «Поиск» again. */
        fun join(list: List<AppTab>): List<AppTab> {
            if (!isSplit(list)) return list
            val tabs = list.toMutableList()
            val at = tabs.indexOfFirst { it == UPDATES || it == HISTORY }
            tabs.removeAll { it == UPDATES || it == HISTORY }
            tabs.add(at.coerceAtMost(tabs.size), ACTIVITY)
            if (SEARCH !in tabs && tabs.size < MAX) tabs.add(if (tabs.firstOrNull() == HOME) 1 else 0, SEARCH)
            return normalize(tabs)
        }

        fun encode(list: List<AppTab>): String = list.joinToString(",") { it.name }
    }
}

/** How the bottom bar looks. */
enum class NavBarStyle(val title: String) {
    FLOATING("Плавающая"),
    FULL("Во всю ширину"),
}

/** Which tabs show their names. */
enum class NavLabels(val title: String) {
    ALWAYS("Всегда"),
    SELECTED("У выбранной"),
    NEVER("Без подписей"),
}
