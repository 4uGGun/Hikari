package app.hikari.ui.player.subtitle

import android.graphics.Typeface
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.style.BackgroundColorSpan
import android.text.style.ForegroundColorSpan
import android.text.style.RelativeSizeSpan
import android.text.style.StrikethroughSpan
import android.text.style.StyleSpan
import android.text.style.TypefaceSpan
import android.text.style.UnderlineSpan
import androidx.media3.common.util.ColorParser
import java.util.ArrayDeque

/** An allowlist, not a document renderer: no URLs, CSS selectors, executable markup or entity recursion. */
internal object InlineSubtitleHtml {
    private val tag = Regex("""<(/?)([A-Za-z]+)([ \t][^<>\r\n]{0,192}|[ \t]*\/?)>""")
    private val attribute = Regex("""[ \t]+([a-zA-Z-]+)[ \t]*=[ \t]*(?:"([^"]{0,160})"|'([^']{0,160})'|([^\s"'=<>]{1,160}))""")
    private val aliases = mapOf("strong" to "b", "em" to "i", "strike" to "s", "del" to "s")
    private val extensions = setOf("font", "span", "strong", "em", "s", "strike", "del", "br")
    private val known = setOf("b", "i", "u", "s", "font", "span", "br")

    private val escapedTag = Regex("""&lt;/?[A-Za-z]+[^<>\r\n]{0,192}?&gt;""")
    private val escapedQuote = Regex("""&(?:quot|#34|#x22|apos|#39|#x27);""", RegexOption.IGNORE_CASE)

    fun escapeVttExtensions(text: String): String {
        val rawEscaped = tag.replace(text) { match ->
            val name = match.groupValues[2].lowercase()
            if (name !in extensions || token(match) == null) match.value
            else "&lt;" + match.value.substring(1, match.value.lastIndex) + "&gt;"
        }
        // WebVTT recognizes &lt;/&gt; but not HTML quote entities; retain quotes only within our tags.
        return escapedTag.replace(rawEscaped) { match ->
            val value = escapedQuote.replace(match.value) { entity ->
                when (entity.value.lowercase()) {
                    "&quot;", "&#34;", "&#x22;" -> "\""
                    else -> "'"
                }
            }
            val decoded = "<" + value.substring(4, value.length - 4) + ">"
            if (tag.matchEntire(decoded)?.let(::token) != null) value else match.value
        }
    }

    /** Stock parsers leave escaped HTML text literal after one entity decode. Render balanced known tags only. */
    fun format(text: CharSequence): Spanned? {
        if ('<' !in text) return null
        val tokens = tag.findAll(text).mapNotNull(::token).toList()
        if (tokens.isEmpty()) return null
        val openings = ArrayDeque<Int>()
        val matched = BooleanArray(tokens.size)
        tokens.forEachIndexed { index, item ->
            if (item.name == "br") matched[index] = true
            else if (!item.closing) openings.push(index)
            else if (openings.isNotEmpty() && tokens[openings.peek()].name == item.name) {
                val open = openings.pop()
                matched[open] = true
                matched[index] = true
            }
        }
        if (matched.none { it }) return null
        val builder = SpannableStringBuilder(text)
        val active = ArrayDeque<Pair<Token, Int>>()
        val ranges = ArrayList<Range>()
        var removed = 0
        tokens.forEachIndexed { index, item ->
            if (!matched[index]) return@forEachIndexed
            val start = item.start - removed
            val length = item.end - item.start
            if (item.name == "br") {
                builder.replace(start, start + length, "\n")
                removed += length - 1
            } else {
                builder.delete(start, start + length)
                removed += length
                if (!item.closing) active.push(item to start)
                else {
                    val (open, from) = active.pop()
                    if (from < start) ranges += Range(open, from, start)
                }
            }
        }
        // Like HTML inheritance: a more deeply nested font/color wins over enclosing styles.
        for ((item, start, end) in ranges.sortedBy { it.token.start }) {
            for (span in item.spans) builder.setSpan(span, start, end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        }
        return builder
    }

    private data class Token(val name: String, val start: Int, val end: Int, val closing: Boolean, val spans: List<Any>)
    private data class Range(val token: Token, val start: Int, val end: Int)

    private fun token(match: MatchResult): Token? {
        val name = match.groupValues[2].lowercase().let { aliases[it] ?: it }
        if (name !in known) return null
        val close = match.groupValues[1].isNotEmpty()
        val suffix = match.groupValues[3]
        val spans = when {
            name == "br" -> if (!close && suffix.trim() in setOf("", "/")) emptyList() else return null
            close -> if (suffix.isBlank()) emptyList() else return null
            name == "b" -> if (suffix.isBlank()) listOf(StyleSpan(Typeface.BOLD)) else return null
            name == "i" -> if (suffix.isBlank()) listOf(StyleSpan(Typeface.ITALIC)) else return null
            name == "u" -> if (suffix.isBlank()) listOf(UnderlineSpan()) else return null
            name == "s" -> if (suffix.isBlank()) listOf(StrikethroughSpan()) else return null
            else -> attributes(suffix, name).takeIf { it.isNotEmpty() } ?: return null
        }
        return Token(name, match.range.first, match.range.last + 1, close, spans)
    }

    private fun attributes(text: String, name: String): List<Any> {
        val spans = ArrayList<Any>()
        var end = 0
        for (pair in attribute.findAll(text)) {
            if (text.substring(end, pair.range.first).isNotBlank()) return emptyList()
            end = pair.range.last + 1
            val key = pair.groupValues[1].lowercase()
            val value = pair.groupValues.drop(2).firstOrNull(String::isNotBlank)?.trim() ?: continue
            when (key) {
                "style" -> declarations(value, spans)
                "color" -> if (name == "font") color(value)?.let { spans += ForegroundColorSpan(it) }
                "face" -> if (name == "font") safeFamily(value)?.let { spans += TypefaceSpan(it) }
                "size" -> if (name == "font") value.toIntOrNull()?.takeIf { it in 1..7 }?.let {
                    spans += RelativeSizeSpan(floatArrayOf(.65f, .8f, 1f, 1.15f, 1.35f, 1.6f, 2f)[it - 1])
                }
            }
        }
        if (text.substring(end).isNotBlank()) return emptyList()
        return spans
    }

    private fun declarations(value: String, spans: MutableList<Any>) {
        value.split(';').forEach { declaration ->
            val colon = declaration.indexOf(':')
            if (colon < 0) return@forEach
            val content = declaration.substring(colon + 1).trim()
            when (declaration.substring(0, colon).trim().lowercase()) {
                "color" -> color(content)?.let { spans += ForegroundColorSpan(it) }
                "background-color" -> color(content)?.let { spans += BackgroundColorSpan(it) }
                "font-style" -> if (content.lowercase() in setOf("italic", "oblique")) spans += StyleSpan(Typeface.ITALIC)
                "font-weight" -> if (content.equals("bold", true) || (content.toIntOrNull() ?: 0) in 600..900) {
                    spans += StyleSpan(Typeface.BOLD)
                }
                "font-family" -> safeFamily(content)?.let { spans += TypefaceSpan(it) }
                "font-size" -> ratio(content)?.let { spans += RelativeSizeSpan(it) }
                "text-decoration" -> content.lowercase().split(Regex("""\s+""")).forEach {
                    if (it == "underline") spans += UnderlineSpan()
                    if (it == "line-through") spans += StrikethroughSpan()
                }
            }
        }
    }

    private fun ratio(value: String): Float? {
        val lower = value.lowercase()
        val number = when {
            lower.endsWith('%') -> lower.dropLast(1).toFloatOrNull()?.div(100f)
            lower.endsWith("em") -> lower.dropLast(2).toFloatOrNull()
            else -> null
        }
        return number?.takeIf { it.isFinite() && it in .25f..4f }
    }

    private fun safeFamily(value: String): String? =
        value.substringBefore(',').trim().trim('\'', '"').takeIf { family ->
            family.isNotBlank() && family.length <= 64 && family.all { it.isLetterOrDigit() || it in " _-" }
        }

    private fun color(value: String): Int? {
        val v = value.lowercase()
        val expanded = if (v.length in 4..5 && v[0] == '#') buildString {
            append('#')
            v.drop(1).forEach { append(it); append(it) }
        } else v
        return runCatching { ColorParser.parseCssColor(expanded) }.getOrNull()
    }
}
