package app.hikari.ui.player.subtitle

import android.graphics.Color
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
import androidx.media3.common.text.Cue
import java.util.UUID

/**
 * Media3 understands the header and cue geometry but discards inline ASS overrides. Hand its
 * parser the same headers, event timestamps, IDs, layers and position overrides, using a local
 * token to attach styled text to the exact event (including duplicate lines and overlapping cues).
 */
internal class AssInlineStyles(initializationData: List<ByteArray>) {
    private val initialColumns = initializationData.firstOrNull()?.toString(Charsets.UTF_8)?.let(::columns)
    private val initialStyles = initializationData.getOrNull(1)?.toString(Charsets.UTF_8)?.let(::styles).orEmpty()

    fun prepare(source: String): Sample? {
        if ('\\' !in source) return null
        // Avoid possible collision with source prose, even when it contains our normal prefix.
        val prefix = if ("HK_ASS_INLINE_" in source) "${UUID.randomUUID()}_" else "HK_ASS_INLINE_"
        var eventFormat = initialColumns
        var inEvents = initialColumns != null
        val rawEvents = LinkedHashMap<String, Event>()
        val newline = if ("\r\n" in source) "\r\n" else if ('\n' !in source && '\r' in source) "\r" else "\n"
        val updated = source.lineSequence().joinToString(newline) { line ->
            if (line.startsWith('[')) {
                if (line.equals("[Events]", ignoreCase = true)) inEvents = true
                return@joinToString line
            }
            if (!inEvents) return@joinToString line
            if (line.startsWith("Format:")) {
                eventFormat = columns(line)
                return@joinToString line
            }
            if (!line.startsWith("Dialogue:")) return@joinToString line
            val format = eventFormat ?: return@joinToString line
            val parsed = line.substringAfter(':').split(',', limit = format.count)
            if (parsed.size != format.count) return@joinToString line
            val rawText = parsed.last()
            if ('{' !in rawText || '\\' !in rawText) return@joinToString line
            val markup = overrides.findAll(rawText).toList()
            if (markup.none { block -> commands(block.groupValues[1]).any { command(it) != null } }) {
                return@joinToString line
            }
            val key = prefix + rawEvents.size.toString()
            rawEvents[key] = Event(rawText, parsed.getOrNull(format.styleIndex)?.trim())
            line.dropLast(rawText.length) + markup.joinToString("") { it.value } + key
        }
        if (rawEvents.isEmpty()) return null
        val eventStyles = if (initialColumns == null) styles(source) else initialStyles
        return Sample(updated, rawEvents, eventStyles)
    }

    class Sample(val input: String, private val events: Map<String, Event>, private val styles: Map<String, Style>) {
        private val styled = HashMap<String, CharSequence>()
        fun restore(cue: Cue): Cue {
            val text = cue.text ?: return cue
            val key = text.toString()
            val event = events[key] ?: return cue
            val result = styled.getOrPut(key) {
                val spanned = text as? Spanned
                val nativeStyle = spanned?.getSpans(0, text.length, StyleSpan::class.java)?.firstOrNull()?.style ?: 0
                val base = event.style?.let(styles::get) ?: Style(
                    color = spanned?.getSpans(0, text.length, ForegroundColorSpan::class.java)?.firstOrNull()?.foregroundColor,
                    bold = nativeStyle and Typeface.BOLD != 0,
                    italic = nativeStyle and Typeface.ITALIC != 0,
                    underline = spanned?.getSpans(0, text.length, UnderlineSpan::class.java)?.isNotEmpty() == true,
                    strike = spanned?.getSpans(0, text.length, StrikethroughSpan::class.java)?.isNotEmpty() == true,
                )
                val nativeBg = spanned?.getSpans(0, text.length, BackgroundColorSpan::class.java)?.firstOrNull()?.backgroundColor
                render(event.text, base, nativeBg, styles)
            }
            return cue.buildUpon().setText(result).build()
        }
    }

    data class Event(val text: String, val style: String?)
    data class Style(
        val color: Int? = null,
        val bold: Boolean = false,
        val italic: Boolean = false,
        val underline: Boolean = false,
        val strike: Boolean = false,
        val family: String? = null,
        val size: Float? = null,
    )

    private data class Columns(val count: Int, val styleIndex: Int)

    companion object {
        private val overrides = Regex("""\{([^}]*)\}""")
        private val toggle = Regex("""(b|i|u|s|p)([-+]?\d+)?""")
        private val safeNumericSize = Regex("""fs([0-9]+(?:\.[0-9]+)?)?""")

        /**
         * Media3 1.11.1 reads the current style row before peeking for the next section.
         * Without a separator it consumes the last row but never applies it.
         */
        fun repairStyleBoundary(source: String): String? {
            if ("[V4+ Styles]" !in source && "[v4+ styles]" !in source.lowercase()) return null
            val newline = if ("\r\n" in source) "\r\n" else if ('\n' !in source && '\r' in source) "\r" else "\n"
            var inStyles = false
            var previousWasStyle = false
            var changed = false
            val repaired = source.lineSequence().joinToString(newline) { line ->
                val section = line.trimStart('\uFEFF')
                val prependBlank = inStyles && previousWasStyle && section.startsWith('[')
                if (section.startsWith('[')) inStyles = section.equals("[V4+ Styles]", true)
                previousWasStyle = inStyles && line.startsWith("Style:")
                if (prependBlank) {
                    changed = true
                    newline + line
                } else line
            }
            return repaired.takeIf { changed }
        }

        private fun columns(line: String): Columns? {
            if (!line.startsWith("Format:")) return null
            val names = line.substringAfter(':').split(',').map { it.trim().lowercase() }
            if (names.lastOrNull() != "text" || "start" !in names || "end" !in names) return null
            return Columns(names.size, names.indexOf("style"))
        }

        private fun styles(header: String): Map<String, Style> {
            val found = LinkedHashMap<String, Style>()
            var styleSection = false
            var fields = emptyList<String>()
            for (raw in header.lineSequence()) {
                val line = raw.trim().trimStart('\uFEFF')
                if (line.startsWith('[')) {
                    if (line.equals("[Events]", true)) break
                    styleSection = line.equals("[V4+ Styles]", true) || line.equals("[V4 Styles]", true)
                    fields = emptyList()
                } else if (styleSection && line.startsWith("Format:", true)) {
                    fields = line.substringAfter(':').split(',').map { it.trim().lowercase() }
                } else if (styleSection && fields.isNotEmpty() && line.startsWith("Style:", true)) {
                    val values = line.substringAfter(':').split(',').map(String::trim)
                    if (values.size != fields.size) continue
                    fun field(key: String) = values.getOrNull(fields.indexOf(key))
                    val name = field("name")?.takeIf(String::isNotEmpty) ?: continue
                    found[name] = Style(
                        color = field("primarycolour")?.let(::assColor),
                        bold = field("bold")?.toIntOrNull()?.let { it != 0 } == true,
                        italic = field("italic")?.toIntOrNull()?.let { it != 0 } == true,
                        underline = field("underline")?.toIntOrNull()?.let { it != 0 } == true,
                        strike = field("strikeout")?.toIntOrNull()?.let { it != 0 } == true,
                        family = family(field("fontname")),
                        size = size(field("fontsize")),
                    )
                }
            }
            return found
        }

        private fun render(raw: String, base: Style, background: Int?, styles: Map<String, Style>): CharSequence {
            val result = SpannableStringBuilder()
            var state = base
            var drawing = false
            var cursor = 0
            fun append(end: Int) {
                if (drawing || end == cursor) return
                val start = result.length
                result.append(raw.substring(cursor, end).replace("\\N", "\n").replace("\\n", "\n").replace("\\h", "\u00A0"))
                if (result.length == start) return
                fun span(value: Any) = result.setSpan(value, start, result.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                state.color?.let { span(ForegroundColorSpan(it)) }
                background?.let { span(BackgroundColorSpan(it)) }
                val face = (if (state.bold) Typeface.BOLD else 0) or (if (state.italic) Typeface.ITALIC else 0)
                if (face != 0) span(StyleSpan(face))
                if (state.underline) span(UnderlineSpan())
                if (state.strike) span(StrikethroughSpan())
                state.family?.let { span(TypefaceSpan(it)) }
                val factor = (state.size ?: base.size)?.let { px -> base.size?.let { px / it } }
                if (factor != null && factor != 1f && factor in .25f..4f) span(RelativeSizeSpan(factor))
            }
            for (block in overrides.findAll(raw)) {
                append(block.range.first)
                cursor = block.range.last + 1
                for (rawCommand in commands(block.groupValues[1])) {
                    val (name, value) = command(rawCommand) ?: continue
                    val number = value.toIntOrNull()
                    state = when (name) {
                        "b" -> state.copy(bold = number?.let { it != 0 } ?: base.bold)
                        "i" -> state.copy(italic = number?.let { it != 0 } ?: base.italic)
                        "u" -> state.copy(underline = number?.let { it != 0 } ?: base.underline)
                        "s" -> state.copy(strike = number?.let { it != 0 } ?: base.strike)
                        "r" -> (styles[value] ?: base).also { drawing = false }
                        "fn" -> state.copy(family = family(value) ?: base.family)
                        "fs" -> state.copy(size = size(value) ?: base.size)
                        "c", "1c" -> if (value.isEmpty()) state.copy(color = base.color) else assColor(value)?.let { color ->
                            state.copy(color = (color and 0xffffff) or ((state.color ?: Color.WHITE) and 0xff000000.toInt()))
                        } ?: state
                        "1a", "alpha" -> if (value.isEmpty()) state.copy(color = (state.color ?: Color.WHITE) and 0xffffff or
                            ((base.color ?: Color.WHITE) and 0xff000000.toInt())) else hex(value)?.takeIf { it <= 255 }?.let {
                            state.copy(color = (state.color ?: Color.WHITE) and 0xffffff or ((255 - it.toInt()) shl 24))
                        } ?: state
                        "p" -> state.also { drawing = (number ?: 0) > 0 }
                        else -> state
                    }
                }
            }
            append(raw.length)
            return result
        }

        private fun commands(block: String): Sequence<String> = sequence {
            var depth = 0
            var start = -1
            block.forEachIndexed { index, c ->
                when {
                    c == '\\' && depth == 0 -> {
                        if (start >= 0) yield(block.substring(start, index).trim())
                        start = index + 1
                    }
                    c == '(' -> depth++
                    c == ')' && depth > 0 -> depth--
                }
            }
            if (start >= 0) yield(block.substring(start).trim())
        }

        private fun command(raw: String): Pair<String, String>? {
            toggle.matchEntire(raw)?.let { return it.groupValues[1] to it.groupValues[2] }
            safeNumericSize.matchEntire(raw)?.let { return "fs" to it.groupValues[1] }
            for (name in listOf("1c", "c", "1a", "alpha")) {
                if (!raw.startsWith(name)) continue
                val value = raw.substring(name.length).trim()
                if (value.isEmpty() || value.startsWith("&H", true)) return name to value
            }
            if (raw.startsWith("fn")) return "fn" to raw.substring(2).trim()
            if (raw.startsWith('r')) return "r" to raw.substring(1).trim()
            return null
        }

        private fun assColor(value: String): Int? {
            val bits = if (value.startsWith("&H", true)) hex(value) else value.toLongOrNull()?.let {
                if (it in Int.MIN_VALUE.toLong()..0xffffffffL) it and 0xffffffffL else null
            }
            if (bits == null || bits !in 0..0xffffffffL) return null
            return Color.argb(
                255 - ((bits shr 24) and 255).toInt(),
                (bits and 255).toInt(),
                ((bits shr 8) and 255).toInt(),
                ((bits shr 16) and 255).toInt(),
            )
        }

        private fun hex(value: String): Long? =
            value.takeIf { it.startsWith("&H", true) }?.substring(2)?.trimEnd('&')?.toLongOrNull(16)?.takeIf { it >= 0 }

        private fun size(value: String?): Float? = value?.toFloatOrNull()?.takeIf { it.isFinite() && it in 2f..512f }

        private fun family(value: String?): String? = value?.takeIf { name ->
            name.length in 1..64 && name.all { it.isLetterOrDigit() || it in " _-" }
        }
    }
}
