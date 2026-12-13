package app.hikari.ui.shorts

internal object WhisperNative {
    init { System.loadLibrary("hikari_whisper") }

    external fun open(path: String): Long
    external fun recognize(handle: Long, pcm: FloatArray): ByteArray?
    external fun cancel(handle: Long)
    external fun resetCancellation(handle: Long)
    external fun close(handle: Long)
}

internal data class CaptionWord(val text: String, val start: Long, val end: Long)

internal fun captionWords(bytes: ByteArray, offset: Long, duration: Long): List<CaptionWord> = buildList<CaptionWord> {
    for (line in bytes.decodeToString().lineSequence()) {
        val parts = line.split('\t', limit = 3)
        if (parts.size != 3 || parts[2].isBlank()) continue
        // Adjacent short words can share a Whisper timestamp. Give both a visible turn.
        val earliest = lastOrNull()?.let { it.start - offset + 65 } ?: 0L
        val start = (parts[0].toLongOrNull() ?: continue).coerceAtLeast(earliest)
        val end = (parts[1].toLongOrNull() ?: continue).coerceAtLeast(start + 80).coerceAtMost(duration)
        if (start >= end) continue
        add(CaptionWord(parts[2], offset + start, offset + end))
    }
}

internal fun captionLines(words: List<CaptionWord>): List<List<CaptionWord>> = buildList {
    var line = mutableListOf<CaptionWord>()
    for (word in words) {
        val previous = line.lastOrNull()
        if (previous != null && (word.start - previous.end > 450L || line.size >= 4 ||
                line.sumOf { it.text.length + 1 } + word.text.length > 27 || previous.text.last() in ".!?…")
        ) {
            add(line)
            line = mutableListOf()
        }
        line += word
    }
    if (line.isNotEmpty()) add(line)
}
