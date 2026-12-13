package app.hikari.data

/** Order of «Истории»; kept in the settings. [byDays] — the list is split by the day it was watched. */
enum class HistorySort(val title: String, val byDays: Boolean) {
    RECENT("Недавние", true),
    OLDEST("Давние", true),
    TITLE("По названию", false),
    PROGRESS("По прогрессу", false),
}
