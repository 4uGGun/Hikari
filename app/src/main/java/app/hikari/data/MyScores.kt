package app.hikari.data

import java.io.File
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.serialization.builtins.MapSerializer
import kotlinx.serialization.builtins.serializer

/**
 * The user's own scores on Shikimori (MyAnimeList id → 1–10), kept on the phone: «Избранное» shows them on the
 * posters without asking the site. They come from the list sync and from the anime page.
 */
class MyScores(private val file: File, private val scope: CoroutineScope) {
    private val _state = MutableStateFlow(read())
    val state: StateFlow<Map<Long, Int>> = _state.asStateFlow()

    /** [score] 0 — no score. */
    fun put(malId: Long, score: Int) = putAll(mapOf(malId to score))

    fun putAll(scores: Map<Long, Int>) {
        if (scores.isEmpty()) return
        var changed = false
        _state.update { old ->
            val next = old.toMutableMap()
            for ((id, s) in scores) {
                if (s in 1..10) next[id] = s else next.remove(id)
            }
            changed = next != old
            next
        }
        if (changed) save()
    }

    private fun read(): Map<Long, Int> = runCatching {
        if (!file.exists()) return emptyMap()
        ThemeCodes.json.decodeFromString(MapSerializer(Long.serializer(), Int.serializer()), file.readText())
    }.getOrDefault(emptyMap())

    private fun save() {
        val snapshot = _state.value
        scope.launch(Dispatchers.IO) {
            runCatching {
                val tmp = File(file.parentFile, file.name + ".tmp")
                tmp.writeText(ThemeCodes.json.encodeToString(MapSerializer(Long.serializer(), Int.serializer()), snapshot))
                tmp.renameTo(file)
            }
        }
    }
}
