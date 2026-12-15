package app.hikari.ui.settings

/** Top-level groups shown inside the «Настройки» screen. */
enum class SettingsCategory(val title: String, val description: String) {
    APPEARANCE("Оформление", "Тема и цвета"),
    ICON("Иконка приложения", "Значок на рабочем столе"),
    CATALOG("Каталог и профиль", "Shikimori, оценки и описание"),
    SOURCES("Источники", "Расширения и поиск"),
    TORRENTS("Торренты", "TorrServer и загрузки"),
    TABS("Вкладки", "Активность и библиотека"),
    NOTIFICATIONS("Уведомления", "Проверка новых серий"),
    BACKUP("Резервные копии", "Сохранение и восстановление"),
    DATA("Данные и память", "Кэш, cookies и очистка"),
    APP("Приложение", "Журнал и диагностика"),
}
