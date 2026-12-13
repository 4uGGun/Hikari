package app.hikari

import app.hikari.data.AppTheme
import app.hikari.data.ClassicAccents
import app.hikari.data.ColorMath
import app.hikari.data.HomeSection
import app.hikari.data.LookLayout
import app.hikari.data.Motion
import app.hikari.data.SavedLook
import app.hikari.data.SavedLooks
import app.hikari.data.SeasonEffect
import app.hikari.data.ThemeCodes
import app.hikari.data.ThemeColors
import app.hikari.data.ThemeFont
import app.hikari.data.ThemePresets
import app.hikari.data.argb
import app.hikari.data.argbLong
import app.hikari.data.isNightHour
import java.util.Base64
import java.util.zip.Deflater
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The theme model on the plain JVM: colour maths, codes and links, ranges, the schedule and «Главная». */
class ThemeTest {
    private val samples: List<Int> = (
        ClassicAccents.flatMap { listOf(it.dark, it.light) } +
            listOf(0xFF000000, 0xFFFFFFFF, 0xFF808080, 0xFFFF0000, 0xFF00FF00, 0xFF0000FF, 0xFFFFFF00, 0xFF07060F, 0xFFF3EFE6, 0xFF00000A)
        ).map { it.argb() }

    private val codeChars = Regex("[A-Za-z0-9_-]+")

    @Test
    fun hexText() {
        assertEquals("#8AB4F8", ColorMath.toHex(0xFF8AB4F8.argb()))
        assertEquals("#00000A", ColorMath.toHex(0xFF00000A.argb()))
        assertEquals(0xFF8AB4F8.argb(), ColorMath.parseHex("#8ab4f8"))
        assertEquals(0xFF8AB4F8.argb(), ColorMath.parseHex("  8AB4F8 "))
        assertEquals(0xFFAABBCC.argb(), ColorMath.parseHex("#ABC"))
        assertEquals(0x808AB4F8.argb(), ColorMath.parseHex("808AB4F8"))
        assertNull(ColorMath.parseHex(""))
        assertNull(ColorMath.parseHex("#"))
        assertNull(ColorMath.parseHex("#12345"))
        assertNull(ColorMath.parseHex("#GG0000"))
        for (c in samples) assertEquals(c, ColorMath.parseHex(ColorMath.toHex(c)))
        assertEquals(0xFF8AB4F8, 0xFF8AB4F8.argb().argbLong())
    }

    @Test
    fun hsvAndHslComeBackToTheSameColour() {
        for (c in samples) {
            val hsv = ColorMath.toHsv(c)
            assertEquals(ColorMath.toHex(c), ColorMath.toHex(ColorMath.fromHsv(hsv[0], hsv[1], hsv[2])))
            val hsl = ColorMath.toHsl(c)
            assertEquals(ColorMath.toHex(c), ColorMath.toHex(ColorMath.fromHsl(hsl[0], hsl[1], hsl[2])))
        }
        assertEquals(0xFFFF0000.argb(), ColorMath.fromHsv(0f, 1f, 1f))
        assertEquals(0xFF00FF00.argb(), ColorMath.fromHsv(120f, 1f, 1f))
        assertEquals(0xFF0000FF.argb(), ColorMath.fromHsv(240f, 1f, 1f))
        assertEquals(0xFFFF0000.argb(), ColorMath.fromHsv(360f, 1f, 1f))
        assertEquals(0x80FFFFFF.argb(), ColorMath.fromHsv(0f, 0f, 1f, alpha = 128))
    }

    @Test
    fun contrastFollowsWcag() {
        assertEquals(21.0, ColorMath.contrast(ColorMath.WHITE, ColorMath.BLACK), 1e-6)
        assertEquals(1.0, ColorMath.contrast(0xFF8AB4F8.argb(), 0xFF8AB4F8.argb()), 1e-9)
        // #767676 on white is the well-known 4.54:1, just over the WCAG text threshold.
        assertEquals(4.54, ColorMath.contrast(0xFF767676.argb(), ColorMath.WHITE), 0.01)
        val sky = 0xFF2F64C8.argb()
        assertEquals(ColorMath.contrast(sky, ColorMath.WHITE), ColorMath.contrast(ColorMath.WHITE, sky), 1e-12)
        assertEquals(0xFF808080.argb(), ColorMath.lerp(ColorMath.BLACK, ColorMath.WHITE, 0.5f))
        assertEquals(ColorMath.WHITE, ColorMath.lerp(ColorMath.BLACK, ColorMath.WHITE, 3f))
    }

    @Test
    fun ensureContrastMovesOnlyAsFarAsNeeded() {
        val night = 0xFF121212.argb()
        val day = 0xFFF6F6F7.argb()
        val lifted = ColorMath.ensureContrast(0xFF3A3A40.argb(), night, 4.5)
        assertTrue(ColorMath.contrast(lifted, night) >= 4.5)
        assertTrue(ColorMath.contrast(lifted, night) < 5.0)
        val pale = 0xFFE0E0E6.argb()
        val deepened = ColorMath.ensureContrast(pale, day, 4.5)
        assertTrue(ColorMath.contrast(deepened, day) >= 4.5)
        assertTrue(ColorMath.luminance(deepened) < ColorMath.luminance(pale))
        assertEquals(ColorMath.WHITE, ColorMath.ensureContrast(ColorMath.WHITE, night, 4.5))
        val sky = 0xFF2F64C8.argb()
        val brighter = ColorMath.ensureContrast(sky, night, 4.5)
        assertTrue(ColorMath.contrast(brighter, night) >= 4.5)
        assertEquals(ColorMath.toHsl(sky)[0], ColorMath.toHsl(brighter)[0], 2f)
    }

    @Test
    fun codesAndLinksGiveTheSameTheme() {
        val mine = AppTheme(
            name = "Моя тема",
            accent = 0xFF6FF3FF,
            corners = 0f,
            font = ThemeFont.MONO,
            weight = -100,
            textScale = 1.2f,
            uiScale = 0.9f,
            glass = 0.6f,
            glassBorder = false,
            effect = SeasonEffect.AUTO,
            motion = Motion.FAST,
            light = ThemeColors(cta = 0xFF123456),
        )
        // Default values are not written, so the default theme is the shortest code of all.
        assertEquals("{}", AppTheme().toJson())
        for (theme in ThemePresets + mine) {
            val code = ThemeCodes.encode(theme)
            assertTrue(code, codeChars.matches(code))
            assertEquals(theme.name, theme.normalized(), ThemeCodes.decode(code))
            assertEquals(theme.name, theme.normalized(), ThemeCodes.decode("  $code  "))
            val link = ThemeCodes.link(theme)
            assertTrue(link.startsWith(ThemeCodes.LINK_PREFIX))
            assertEquals(theme.name, theme.normalized(), ThemeCodes.decode(link))
            assertEquals(theme.name, theme.normalized(), ThemeCodes.decode("Тема для Hikari: $link — попробуй!"))
            assertEquals(theme.name, theme.normalized(), ThemeCodes.decode("hikari://theme?v=2&d=$code"))
        }
    }

    @Test
    fun brokenCodesGiveNothing() {
        assertNull(ThemeCodes.decode(""))
        assertNull(ThemeCodes.decode("   "))
        assertNull(ThemeCodes.decode("просто текст без кода"))
        assertNull(ThemeCodes.decode("Hikari"))
        assertNull(ThemeCodes.decode("hikari://theme?d=AAAAAAAAAAAAAAAAAAAA"))
        assertNull(ThemeCodes.decode(ThemeCodes.encode(ThemePresets[1]).dropLast(6)))
        assertNull(ThemeCodes.decode(pack("{not json")))
        // Far more than any theme: never unpacked to the end.
        assertNull(ThemeCodes.decode(pack(" ".repeat(64 * 1024))))
    }

    @Test
    fun codesFromOtherVersionsAreKeptInRange() {
        val theme = requireNotNull(
            ThemeCodes.decode(pack("""{"name":"  Ночь  ","corners":9,"glass":0.1,"weight":900,"textScale":0,"font":"COMIC","effect":"RAIN","future":true}""")),
        )
        assertEquals("Ночь", theme.name)
        assertEquals(AppTheme.MAX_CORNERS, theme.corners, 0f)
        assertEquals(AppTheme.MIN_GLASS, theme.glass, 0f)
        assertEquals(AppTheme.MAX_WEIGHT, theme.weight)
        assertEquals(AppTheme.MIN_TEXT, theme.textScale, 0f)
        assertEquals(ThemeFont.MANROPE, theme.font)
        assertEquals(SeasonEffect.OFF, theme.effect)
    }

    @Test
    fun normalizedKeepsEveryValueInRange() {
        val wild = AppTheme(
            name = "   ",
            accent = 0x008AB4F8,
            colorful = Float.NaN,
            tint = 5f,
            corners = -1f,
            weight = -999,
            textScale = Float.POSITIVE_INFINITY,
            uiScale = 0.1f,
            glass = 3f,
            dark = ThemeColors(background = 0x00102030),
        ).normalized()
        assertEquals(AppTheme.DEFAULT_NAME, wild.name)
        assertEquals(0xFF8AB4F8, wild.accent)
        assertEquals(0f, wild.colorful, 0f)
        assertEquals(1f, wild.tint, 0f)
        assertEquals(0f, wild.corners, 0f)
        assertEquals(-AppTheme.MAX_WEIGHT, wild.weight)
        assertEquals(1f, wild.textScale, 0f)
        assertEquals(AppTheme.MIN_UI, wild.uiScale, 0f)
        assertEquals(1f, wild.glass, 0f)
        assertEquals(0xFF102030, wild.dark.background)
        assertEquals("x".repeat(AppTheme.MAX_NAME), AppTheme(name = "x".repeat(100)).normalized().name)
        for (preset in ThemePresets) assertEquals(preset.name, preset, preset.normalized())
        assertEquals(AppTheme(), AppTheme.classic(0))
        assertEquals(AppTheme(), AppTheme.classic(99))
        assertTrue(ThemePresets[1].looksLike(ThemePresets[1].copy(name = "Другое имя")))
        assertFalse(AppTheme().looksLike(ThemePresets[1]))
    }

    @Test
    fun nightHoursCrossMidnight() {
        assertTrue(isNightHour(21, 21, 7))
        assertTrue(isNightHour(23, 21, 7))
        assertTrue(isNightHour(0, 21, 7))
        assertTrue(isNightHour(6, 21, 7))
        assertFalse(isNightHour(7, 21, 7))
        assertFalse(isNightHour(12, 21, 7))
        assertFalse(isNightHour(20, 21, 7))
        assertTrue(isNightHour(1, 1, 5))
        assertTrue(isNightHour(4, 1, 5))
        assertFalse(isNightHour(5, 1, 5))
        assertFalse(isNightHour(0, 1, 5))
        assertFalse(isNightHour(10, 10, 10))
        assertFalse(isNightHour(0, 0, 0))
    }

    @Test
    fun homeRowsKeepTheirOrder() {
        assertEquals(HomeSection.DEFAULT, HomeSection.decode(null))
        // An empty text is a choice too: every row is hidden.
        assertEquals(emptyList<HomeSection>(), HomeSection.decode(""))
        assertEquals(listOf(HomeSection.LISTING, HomeSection.CONTINUE), HomeSection.decode("LISTING, CONTINUE"))
        assertEquals(listOf(HomeSection.LISTING), HomeSection.decode("LISTING,OLD_ROW,LISTING"))
        assertEquals("CONTINUE,LISTING", HomeSection.encode(listOf(HomeSection.CONTINUE, HomeSection.LISTING, HomeSection.CONTINUE)))
        for (rows in listOf(HomeSection.DEFAULT, HomeSection.DEFAULT.reversed(), listOf(HomeSection.LISTING), emptyList())) {
            assertEquals(rows, HomeSection.decode(HomeSection.encode(rows)))
        }
    }

    @Test
    fun seasonEffectFollowsTheMonths() {
        assertNull(SeasonEffect.OFF.resolve(1))
        val winter = SeasonEffect.SNOW
        val spring = SeasonEffect.SAKURA
        val summer = SeasonEffect.FIREFLIES
        val autumn = SeasonEffect.LEAVES
        assertEquals(
            listOf(winter, winter, spring, spring, spring, summer, summer, summer, autumn, autumn, autumn, winter),
            (1..12).map { SeasonEffect.AUTO.resolve(it) },
        )
        for (effect in listOf(spring, winter, autumn, summer)) {
            for (month in 1..12) assertEquals(effect, effect.resolve(month))
        }
    }

    @Test
    fun savedLooksKeepTheirOwnSettings() {
        val looks = listOf(
            SavedLook(
                name = "  Вечер  ",
                theme = ThemePresets[2],
                layout = LookLayout(tabs = "HOME,SEARCH", home = "LISTING", posterScore = false),
                savedAt = 1_700_000_000_000,
            ),
            SavedLook(name = "Только цвета", theme = ThemePresets[3]),
        )
        assertEquals(looks.map { it.copy(name = it.name.trim()) }, SavedLooks.decode(SavedLooks.encode(looks)))
        assertEquals(emptyList<SavedLook>(), SavedLooks.decode(null))
        assertEquals(emptyList<SavedLook>(), SavedLooks.decode(""))
        assertEquals(emptyList<SavedLook>(), SavedLooks.decode("не JSON"))
        val many = (1..20).map { SavedLook(name = "Вид $it", theme = AppTheme()) }
        assertEquals(SavedLooks.MAX, SavedLooks.decode(SavedLooks.encode(many)).size)
        val odd = SavedLooks.decode(SavedLooks.encode(listOf(SavedLook(name = "я".repeat(100), theme = AppTheme(corners = 7f))))).single()
        assertEquals(AppTheme.MAX_NAME, odd.name.length)
        assertEquals(AppTheme.MAX_CORNERS, odd.theme.corners, 0f)
    }

    /** [text] packed the way [ThemeCodes.encode] packs a theme, for codes no theme would give. */
    private fun pack(text: String): String {
        val deflater = Deflater(Deflater.BEST_COMPRESSION)
        try {
            deflater.setInput(text.toByteArray(Charsets.UTF_8))
            deflater.finish()
            val out = java.io.ByteArrayOutputStream()
            val buffer = ByteArray(1024)
            while (!deflater.finished()) out.write(buffer, 0, deflater.deflate(buffer))
            return Base64.getUrlEncoder().withoutPadding().encodeToString(out.toByteArray())
        } finally {
            deflater.end()
        }
    }
}
