package app.hikari.data

/** Where the catalogue filters of «Главная» are. */
enum class FilterPlacement(val title: String, val description: String) {
    ROW("В ленте", "Кнопка «Фильтры» в ряду подборок"),
    FLOATING("Плавающая", "Круглая кнопка появляется, когда ряд уехал вверх; её можно таскать по углам"),
    TOP("У поиска", "Иконка рядом с поиском, всегда под рукой"),
}

/** The corner the floating filter button sits in; the user drags it there. */
enum class FabCorner(val start: Boolean, val top: Boolean) {
    TOP_START(true, true),
    TOP_END(false, true),
    BOTTOM_START(true, false),
    BOTTOM_END(false, false),
    ;

    companion object {
        /** The corner nearest to the point ([x], [y]) of a box [width] × [height]. */
        fun nearest(x: Float, y: Float, width: Float, height: Float): FabCorner {
            val start = x < width / 2
            val top = y < height / 2
            return entries.first { it.start == start && it.top == top }
        }
    }
}
