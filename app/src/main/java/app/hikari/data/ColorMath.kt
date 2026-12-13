package app.hikari.data

import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.roundToInt

/**
 * Small colour helpers on ARGB ints. No Android or Compose classes here, so the theme maths is
 * unit-tested on the plain JVM.
 */
object ColorMath {
    const val WHITE: Int = -0x1 // 0xFFFFFFFF
    const val BLACK: Int = -0x1000000 // 0xFF000000

    fun alpha(c: Int): Int = (c ushr 24) and 0xFF
    fun red(c: Int): Int = (c shr 16) and 0xFF
    fun green(c: Int): Int = (c shr 8) and 0xFF
    fun blue(c: Int): Int = c and 0xFF

    fun argb(a: Int, r: Int, g: Int, b: Int): Int =
        ((a and 0xFF) shl 24) or ((r and 0xFF) shl 16) or ((g and 0xFF) shl 8) or (b and 0xFF)

    private fun linear(v: Int): Double {
        val s = v / 255.0
        return if (s <= 0.04045) s / 12.92 else ((s + 0.055) / 1.055).pow(2.4)
    }

    /** Relative luminance (WCAG), 0..1. The alpha is not looked at. */
    fun luminance(c: Int): Double = 0.2126 * linear(red(c)) + 0.7152 * linear(green(c)) + 0.0722 * linear(blue(c))

    /** WCAG contrast ratio of two colours, 1..21. */
    fun contrast(a: Int, b: Int): Double {
        val la = luminance(a)
        val lb = luminance(b)
        return (max(la, lb) + 0.05) / (min(la, lb) + 0.05)
    }

    /** [a] moved towards [b] by [t] (0..1), alpha too. */
    fun lerp(a: Int, b: Int, t: Float): Int {
        val k = t.coerceIn(0f, 1f)
        fun mix(x: Int, y: Int) = (x + (y - x) * k).roundToInt().coerceIn(0, 255)
        return argb(mix(alpha(a), alpha(b)), mix(red(a), red(b)), mix(green(a), green(b)), mix(blue(a), blue(b)))
    }

    /** Hue 0..360, saturation 0..1, lightness 0..1. */
    fun toHsl(c: Int): FloatArray {
        val r = red(c) / 255f
        val g = green(c) / 255f
        val b = blue(c) / 255f
        val mx = maxOf(r, g, b)
        val mn = minOf(r, g, b)
        val l = (mx + mn) / 2f
        val d = mx - mn
        if (d == 0f) return floatArrayOf(0f, 0f, l)
        val s = d / (1f - abs(2f * l - 1f))
        return floatArrayOf(hue(r, g, b, mx, d), s.coerceIn(0f, 1f), l)
    }

    fun fromHsl(h: Float, s: Float, l: Float, alpha: Int = 255): Int {
        val ll = l.coerceIn(0f, 1f)
        val c = (1f - abs(2f * ll - 1f)) * s.coerceIn(0f, 1f)
        return fromChroma(h, c, ll - c / 2f, alpha)
    }

    /** Hue 0..360, saturation 0..1, value 0..1 (the colour picker works in these). */
    fun toHsv(c: Int): FloatArray {
        val r = red(c) / 255f
        val g = green(c) / 255f
        val b = blue(c) / 255f
        val mx = maxOf(r, g, b)
        val d = mx - minOf(r, g, b)
        val h = if (d == 0f) 0f else hue(r, g, b, mx, d)
        val s = if (mx == 0f) 0f else d / mx
        return floatArrayOf(h, s, mx)
    }

    fun fromHsv(h: Float, s: Float, v: Float, alpha: Int = 255): Int {
        val vv = v.coerceIn(0f, 1f)
        val c = vv * s.coerceIn(0f, 1f)
        return fromChroma(h, c, vv - c, alpha)
    }

    private fun hue(r: Float, g: Float, b: Float, mx: Float, d: Float): Float = 60f * when (mx) {
        r -> ((g - b) / d).mod(6f)
        g -> (b - r) / d + 2f
        else -> (r - g) / d + 4f
    }

    private fun fromChroma(h: Float, c: Float, m: Float, alpha: Int): Int {
        val hp = h.mod(360f) / 60f
        val x = c * (1f - abs(hp.mod(2f) - 1f))
        val r: Float
        val g: Float
        val b: Float
        when {
            hp < 1f -> { r = c; g = x; b = 0f }
            hp < 2f -> { r = x; g = c; b = 0f }
            hp < 3f -> { r = 0f; g = c; b = x }
            hp < 4f -> { r = 0f; g = x; b = c }
            hp < 5f -> { r = x; g = 0f; b = c }
            else -> { r = c; g = 0f; b = x }
        }
        fun ch(v: Float) = ((v + m) * 255f).roundToInt().coerceIn(0, 255)
        return argb(alpha, ch(r), ch(g), ch(b))
    }

    /**
     * [fg] made lighter or darker (the hue stays) just enough to reach [ratio] against [bg]; it goes the
     * way that can reach it — to white on dark backgrounds, to black on light ones.
     */
    fun ensureContrast(fg: Int, bg: Int, ratio: Double): Int {
        if (contrast(fg, bg) >= ratio) return fg
        val lighten = contrast(WHITE, bg) >= contrast(BLACK, bg)
        val hsl = toHsl(fg)
        var lo = hsl[2]
        var hi = if (lighten) 1f else 0f
        val a = alpha(fg)
        if (contrast(fromHsl(hsl[0], hsl[1], hi, a), bg) < ratio) return fromHsl(hsl[0], hsl[1], hi, a)
        repeat(24) {
            val mid = (lo + hi) / 2f
            if (contrast(fromHsl(hsl[0], hsl[1], mid, a), bg) >= ratio) hi = mid else lo = mid
        }
        return fromHsl(hsl[0], hsl[1], hi, a)
    }

    /** «#8AB4F8». */
    fun toHex(c: Int): String = "#" + (c and 0xFFFFFF).toString(16).uppercase().padStart(6, '0')

    /** «#RGB», «RRGGBB» or «AARRGGBB», with or without «#»; null — not a colour. */
    fun parseHex(text: String): Int? {
        val t = text.trim().removePrefix("#")
        if (t.isEmpty() || !t.all { it in '0'..'9' || it.lowercaseChar() in 'a'..'f' }) return null
        return when (t.length) {
            3 -> (0xFF000000L or t.map { "$it$it" }.joinToString("").toLong(16)).toInt()
            6 -> (0xFF000000L or t.toLong(16)).toInt()
            8 -> t.toLong(16).toInt()
            else -> null
        }
    }
}

/** An ARGB value of the settings as an int of [ColorMath]. */
fun Long.argb(): Int = toInt()

/** An int of [ColorMath] as the ARGB value the settings keep. */
fun Int.argbLong(): Long = toLong() and 0xFFFFFFFFL
