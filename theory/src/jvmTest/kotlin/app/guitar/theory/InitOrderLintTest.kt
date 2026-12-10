package app.guitar.theory

import org.junit.jupiter.api.Tag
import java.io.File
import kotlin.test.Test
import kotlin.test.assertTrue

/**
 * Kotlin runs property initialisers and `init {}` blocks in declaration order. An `init {}`
 * that (directly, or through member functions it calls) touches a property declared BELOW it
 * sees that property as null — BlocksState.preload() did exactly that on 2026-12-10 and
 * crashed the Drums screen on open (a `by lazy` field is no fix: the delegate is null too).
 *
 * Heuristic scan of the app state classes: members at 4-space indent, functions followed up
 * to 4 calls deep. Lambdas are included on purpose (viewModelScope runs Main.immediate).
 */
@Tag("gui")
class InitOrderLintTest {
    private val appDir = File("../app/src/main/kotlin/app/guitar/app")

    private data class Block(val start: Int, val body: String)

    private fun blockAt(lines: List<String>, start: Int): Block {
        var depth = 0
        val sb = StringBuilder()
        var i = start
        var opened = false
        while (i < lines.size) {
            val l = lines[i]
            sb.appendLine(l)
            for (c in l) { if (c == '{') { depth++; opened = true } else if (c == '}') depth-- }
            if (opened && depth <= 0) break
            if (!opened && i > start + 3) break   // expression-bodied fun: take a few lines
            i++
        }
        return Block(start, sb.toString())
    }

    fun violations(name: String, text: String): List<String> {
        val lines = text.lines()
        val propDecl = Regex("""^    (?:(?:private|internal|protected|override)\s+)*(?:val|var)\s+(\w+)\b(.*)$""")
        val funDecl = Regex("""^    (?:(?:private|internal|protected|override|inline)\s+)*fun\s+(\w+)\s*\(""")
        val props = HashMap<String, Int>()
        val funs = HashMap<String, String>()
        val inits = ArrayList<Block>()
        lines.forEachIndexed { i, l ->
            propDecl.find(l)?.let { m ->
                val rest = m.groupValues[2]
                // Only properties with a backing initialiser can be seen uninitialised.
                if (Regex("""^\s*(:[^=]*)?(=|by\b)""").containsMatchIn(rest) &&
                    !Regex("""^\s*(:[^=]*)?\s*get\(\)""").containsMatchIn(rest) &&
                    !rest.contains(" get() ")
                ) props.putIfAbsent(m.groupValues[1], i)
            }
            funDecl.find(l)?.let { m -> funs[m.groupValues[1]] = blockAt(lines, i).body }
            if (Regex("""^    init\s*\{""").containsMatchIn(l)) inits += blockAt(lines, i)
        }
        val ident = Regex("""\b[A-Za-z_]\w*\b""")
        val out = ArrayList<String>()
        for (b in inits) {
            val seenFuns = HashSet<String>()
            var frontier = listOf(b.body)
            val idents = HashSet<String>()
            repeat(4) {
                val next = ArrayList<String>()
                for (body in frontier) for (m in ident.findAll(body)) {
                    val id = m.value
                    idents += id
                    if (id in funs && seenFuns.add(id)) next += funs.getValue(id)
                }
                frontier = next
            }
            for (id in idents) {
                val declLine = props[id] ?: continue
                if (declLine > b.start) out += "$name:${b.start + 1}: init {} reaches `$id`, declared later at line ${declLine + 1}"
            }
        }
        return out
    }

    @Test fun `no init block touches a property declared below it`() {
        val all = appDir.listFiles { f -> f.extension == "kt" }!!.sortedBy { it.name }
            .flatMap { violations(it.name, it.readText()) }
        assertTrue(all.isEmpty(), "Initialisation-order hazard (move the init {} below the property):\n" + all.joinToString("\n"))
    }

    @Test fun `the scanner catches the BlocksState crash shape`() {
        val src = "class S {\n    init {\n        preload()\n    }\n    private val requested = HashSet<String>()\n    private fun preload() { requested.add(\"x\") }\n}\n"
        assertTrue(violations("S.kt", src).isNotEmpty())
    }
}
