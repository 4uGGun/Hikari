package app.hikari.ui.player.subtitle

import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import androidx.media3.common.text.Cue
import androidx.media3.common.util.Consumer
import androidx.media3.extractor.text.CuesWithTiming
import androidx.media3.extractor.text.DefaultSubtitleParserFactory
import androidx.media3.extractor.text.SubtitleParser
import java.nio.charset.Charset

/** Keep Media3's extraction, timing, layout, CSS and native cues. Add only missing inline styles. */
internal object HikariSubtitleParserFactory : SubtitleParser.Factory {
    private val stock = DefaultSubtitleParserFactory()

    override fun supportsFormat(format: Format) = stock.supportsFormat(format)

    override fun getCueReplacementBehavior(format: Format) = stock.getCueReplacementBehavior(format)

    override fun create(format: Format): SubtitleParser {
        val codecPrivate = if (format.sampleMimeType == MimeTypes.TEXT_SSA) format.initializationData.getOrNull(1) else null
        val fixedHeader = codecPrivate?.toString(Charsets.UTF_8)?.let(AssInlineStyles::repairStyleBoundary)
        val nativeFormat = if (fixedHeader == null) format else format.buildUpon().setInitializationData(
            format.initializationData.mapIndexed { index, bytes ->
                if (index == 1) fixedHeader.toByteArray(Charsets.UTF_8) else bytes
            },
        ).build()
        val parser = stock.create(nativeFormat)
        return when (format.sampleMimeType) {
            MimeTypes.APPLICATION_SUBRIP, MimeTypes.TEXT_VTT, MimeTypes.APPLICATION_MP4VTT,
            MimeTypes.TEXT_SSA -> InlineStylesParser(parser, format)
            else -> parser
        }
    }
}

private class InlineStylesParser(
    private val stock: SubtitleParser,
    private val format: Format,
) : SubtitleParser {
    private val ass = if (format.sampleMimeType == MimeTypes.TEXT_SSA) {
        AssInlineStyles(format.initializationData)
    } else null

    override fun getCueReplacementBehavior() = stock.cueReplacementBehavior

    override fun reset() = stock.reset()

    override fun parse(
        data: ByteArray,
        offset: Int,
        length: Int,
        outputOptions: SubtitleParser.OutputOptions,
        output: Consumer<CuesWithTiming>,
    ) {
        var input: ByteArray? = null
        var assSample: AssInlineStyles.Sample? = null
        if (ass != null || format.sampleMimeType == MimeTypes.TEXT_VTT) {
            val charset = subtitleCharset(data, offset, length)
            val original = String(data, offset, length, charset)
            if (ass != null) {
                val headerFixed = AssInlineStyles.repairStyleBoundary(original)
                assSample = ass.prepare(headerFixed ?: original)
                input = (assSample?.input ?: headerFixed)?.toByteArray(charset)
            } else {
                input = webVttWithInlineHtml(original)?.toByteArray(charset)
            }
        }
        val replace: (Cue) -> Cue = { cue ->
            val withAss = assSample?.restore(cue) ?: cue
            val text = withAss.text
            val styled = text?.let(InlineSubtitleHtml::format)
            if (styled == null) withAss else withAss.buildUpon().setText(styled).build()
        }
        val transform = Consumer<CuesWithTiming> { group ->
            val updated = group.cues.map(replace)
            output.accept(
                if (group.cues.indices.all { group.cues[it] === updated[it] }) group
                else CuesWithTiming(updated, group.startTimeUs, group.durationUs),
            )
        }
        if (input == null) stock.parse(data, offset, length, outputOptions, transform)
        else stock.parse(input, 0, input.size, outputOptions, transform)
    }
}

private fun subtitleCharset(data: ByteArray, offset: Int, length: Int): Charset {
    if (length >= 2) {
        val b0 = data[offset].toInt() and 255
        val b1 = data[offset + 1].toInt() and 255
        if (b0 == 0xff && b1 == 0xfe) return Charsets.UTF_16LE
        if (b0 == 0xfe && b1 == 0xff) return Charsets.UTF_16BE
    }
    return Charsets.UTF_8
}

// Only in cue bodies. The official VTT tags/settings, regions, NOTE blocks and STYLE/CSS remain untouched.
private val vttTiming = Regex("""^(?:\d+:)?\d{2}:\d{2}\.\d{3}[ \t]+-->[ \t]+(?:\d+:)?\d{2}:\d{2}\.\d{3}(?:[ \t].*)?$""")

private fun webVttWithInlineHtml(original: String): String? {
    if ('<' !in original && "&lt;" !in original) return null
    var cueBody = false
    var nonCueBlock = false
    var changed = false
    val newline = if ("\r\n" in original) "\r\n" else if ('\n' !in original && '\r' in original) "\r" else "\n"
    val result = original.lineSequence().joinToString(newline) { line ->
        if (line.isBlank()) {
            cueBody = false
            nonCueBlock = false
        } else if (!cueBody && (line == "STYLE" || line == "REGION" || line == "NOTE" || line.startsWith("NOTE ") || line.startsWith("NOTE\t"))) {
            nonCueBlock = true
        } else if (!cueBody && !nonCueBlock && vttTiming.matches(line)) {
            cueBody = true
        } else if (cueBody) {
            val encoded = InlineSubtitleHtml.escapeVttExtensions(line)
            if (encoded != line) changed = true
            return@joinToString encoded
        }
        line
    }
    return result.takeIf { changed }
}
