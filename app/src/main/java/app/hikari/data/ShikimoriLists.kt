package app.hikari.data

/** The longest name of an own list. */
const val LIST_NAME_MAX = 40

/** The lists of Shikimori: «Избранное» has the same ones and keeps them in sync with the site. */
object ShikimoriLists {
    data class Status(val key: String, val title: String)

    /** In the order of the menu on the site. */
    val ALL = listOf(
        Status("planned", "Запланировано"),
        Status("watching", "Смотрю"),
        Status("rewatching", "Пересматриваю"),
        Status("completed", "Просмотрено"),
        Status("on_hold", "Отложено"),
        Status("dropped", "Брошено"),
    )

    fun title(key: String?): String? = ALL.firstOrNull { it.key == key }?.title
}
