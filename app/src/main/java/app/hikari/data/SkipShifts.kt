package app.hikari.data

import android.content.Context
import app.hikari.catalog.SkipShift

/**
 * Hand corrections of the AniSkip marks, per title and dub: a dub keeps the same intro, banner and credits in every
 * episode, so one correction fits the whole title. The quality is not a part of the dub.
 */
class SkipShifts(context: Context) {
    private val prefs = context.getSharedPreferences("skip_shifts", Context.MODE_PRIVATE)

    fun get(animeId: Long, dub: String): SkipShift = decode(prefs.getString(key(animeId, dub), null))

    /** An empty [shift] forgets the correction. */
    fun set(animeId: Long, dub: String, shift: SkipShift) {
        val k = key(animeId, dub)
        val e = prefs.edit()
        if (shift.isEmpty) e.remove(k) else e.putString(k, encode(shift))
        e.apply()
    }

    companion object {
        private val QUALITY = Regex("\\b(\\d{3,4}p|[248]k|hd|fhd|uhd)\\b")
        private val PUNCTUATION = Regex("[^\\p{L}\\p{N}]+")

        fun key(animeId: Long, dub: String): String = animeId.toString() + "|" + dubKey(dub)

        /** «AniLibria 1080p» and «AniLibria · 720p» are the same dub. */
        fun dubKey(name: String): String =
            name.lowercase().replace(QUALITY, " ").replace(PUNCTUATION, " ").trim()

        fun encode(s: SkipShift): String = (s.lead?.toString() ?: "") + ";" + (s.tail?.toString() ?: "")

        fun decode(v: String?): SkipShift {
            if (v.isNullOrEmpty()) return SkipShift()
            val p = v.split(';')
            return SkipShift(p.getOrNull(0)?.toDoubleOrNull(), p.getOrNull(1)?.toDoubleOrNull())
        }
    }
}
