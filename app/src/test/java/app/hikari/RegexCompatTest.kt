package app.hikari

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File
import java.util.concurrent.TimeUnit

/**
 * Android compiles regular expressions with ICU, which is stricter than the JVM used by the other tests:
 * an unescaped "}" outside a character class crashes the app (Hikari 1.1.0, TitleMatcher) while the JVM
 * accepts it. This test finds the regex literals in the sources and checks them with ICU's rules.
 * With ICUCHECK=/path/to/icucheck (tools/icucheck.c) the patterns are also compiled by real ICU.
 */
class RegexCompatTest {
    private val roots = listOf(File("src/main/java"), File("../source-api/src/main/java"))

    private val raw = Regex("(?:Regex|Pattern\\.compile)\\(\\s*\"\"\"(.*?)\"\"\"", RegexOption.DOT_MATCHES_ALL)
    private val quoted = Regex("(?:Regex|Pattern\\.compile)\\(\\s*\"(?!\"\")((?:[^\"\\\\\\n]|\\\\.)*)\"")
    private val rawTo = Regex("\"\"\"(.*?)\"\"\"\\.toRegex\\(", RegexOption.DOT_MATCHES_ALL)
    private val quotedTo = Regex("(?<!\")\"((?:[^\"\\\\\\n]|\\\\.)*)\"\\.toRegex\\(")
    private val template = Regex("\\$\\{[^}]*\\}|\\$[A-Za-z_][A-Za-z0-9_]*")

    private fun unescape(s: String): String {
        val out = StringBuilder()
        var i = 0
        while (i < s.length) {
            val c = s[i]
            if (c == '\\' && i + 1 < s.length) {
                when (val n = s[i + 1]) {
                    'n' -> out.append('\n')
                    't' -> out.append('\t')
                    'r' -> out.append('\r')
                    'u' -> { out.append(s.substring(i + 2, i + 6).toInt(16).toChar()); i += 4 }
                    else -> out.append(n)
                }
                i += 2
            } else {
                out.append(c)
                i++
            }
        }
        return out.toString()
    }

    private fun patterns(): List<Pair<String, String>> = roots.filter { it.isDirectory }.flatMap { root ->
        root.walkTopDown().filter { it.extension == "kt" }.flatMap { file ->
            val text = file.readText()
            val where = file.relativeTo(root).path
            // Templates are constants made of plain alternatives; a group stands in for them.
            val found = (raw.findAll(text) + rawTo.findAll(text)).map { it.groupValues[1].replace(template, "(?:x)") } +
                (quoted.findAll(text) + quotedTo.findAll(text)).map { unescape(it.groupValues[1].replace(template, "(?:x)")) }
            found.map { where to it }.toList()
        }.toList()
    }

    /** ICU-only syntax errors the JVM does not report. */
    internal fun icuProblems(p: String): List<String> {
        val problems = mutableListOf<String>()
        var depth = 0
        var i = 0
        while (i < p.length) {
            val c = p[i]
            when {
                c == '\\' -> {
                    val n = p.getOrNull(i + 1)
                    i += if (n != null && n in "pPxN" && p.getOrNull(i + 2) == '{') p.indexOf('}', i).let { if (it < 0) p.length else it + 1 - i } else 2
                    continue
                }
                depth > 0 -> when (c) {
                    '[' -> depth++
                    ']' -> depth--
                    '&' -> if (p.getOrNull(i + 1) == '&') problems += "«&&» in a class at $i"
                    '-' -> if (p.getOrNull(i + 1) == '-') problems += "«--» in a class at $i"
                }
                c == '[' -> {
                    depth = 1
                    // "]" right after "[" or "[^" is a literal in both engines.
                    if (p.getOrNull(i + 1) == '^') i++
                    if (p.getOrNull(i + 1) == ']') i++
                }
                c == '{' -> {
                    val q = Regex("\\{\\d+(?:,\\d*)?\\}").matchAt(p, i)
                    if (q == null) problems += "unescaped «{» at $i" else i = q.range.last
                }
                c == '}' -> problems += "unescaped «}» at $i"
            }
            i++
        }
        return problems
    }

    @Test
    fun checkerFindsTheOldCrash() {
        assertEquals(1, icuProblems("""\[[^\]]*]|\([^)]*\)|\{[^}]*}""").size)
        assertTrue(icuProblems("""\[[^\]]*\]|\([^)]*\)|\{[^}]*\}|【[^】]*】""").isEmpty())
        assertTrue(icuProblems("""(?<![\p{L}\p{N}])(\d{1,2})\s*сезон\p{L}*\n{3,}""").isEmpty())
    }

    @Test
    fun patternsAreValidOnAndroid() {
        val all = patterns()
        assertTrue("regex literals were not found (${all.size})", all.size >= 15)
        val bad = all.mapNotNull { (file, p) ->
            val jvm = runCatching { Regex(p) }.exceptionOrNull()?.message?.lineSequence()?.first()
            val icu = icuProblems(p)
            if (jvm == null && icu.isEmpty()) null else "$file: $p — ${listOfNotNull(jvm).plus(icu).joinToString()}"
        }
        assertTrue(bad.joinToString("\n"), bad.isEmpty())
    }

    @Test
    fun patternsCompileWithIcu() {
        val tool = System.getenv("ICUCHECK")?.let(::File)
        assumeTrue("ICUCHECK is not set", tool != null && tool.canExecute())
        val list = File.createTempFile("patterns", ".txt")
        list.writeText(patterns().joinToString("\n") { it.second.replace("\n", "\\n") } + "\n")
        val process = ProcessBuilder(tool!!.path, list.path).redirectErrorStream(true).start()
        val output = process.inputStream.bufferedReader().readText()
        process.waitFor(30, TimeUnit.SECONDS)
        assertEquals(output, 0, process.exitValue())
    }
}
