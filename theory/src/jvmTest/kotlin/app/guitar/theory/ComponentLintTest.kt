package app.guitar.theory

import org.junit.jupiter.api.Tag
import org.junit.jupiter.api.Test
import java.io.File
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * Source lint for the component rules (GUI_DESIGN.md §4, GUI review §5.4 / top-15 #6):
 * one segmented control (the Signal `SegmentedRow` in Components.kt, web `segmented()`),
 * and no typed arrow glyphs or emoji in button / chip labels — an icon carries the
 * meaning (Android `UiIcons` + `IconLabel`, web `icons.ts` + `iconTextButton` & co).
 * The app module has no test source set, so the scan lives here and reads both
 * platforms' sources.
 */
@Tag("gui")
class ComponentLintTest {

    private val androidDir = File("../app/src/main/kotlin/app/guitar/app")
    private val webDir = File("../chorect-web/src/app")

    /**
     * Drums is being reworked separately (GUI review top-15 #5); its consolidation pass
     * comes later. Remove these entries once that screen is migrated.
     */
    private val allowList = setOf("SambaLooperScreen.kt", "sambaLooperUI.ts")

    /** Typed direction / disclosure glyphs that an icon must replace in a label. */
    private val glyphs = "◀▶←→‹›▲▼▾▴▸■"

    /** Emoji / pictographs used as button glyphs. Musical accidentals (♭ ♯) are text. */
    private val emoji = "♪♫⚙✔✘✓✗↻↶✎✕⏱⌨⧉"

    /** An arrow BETWEEN two words is harmonic notation ("I → iii focus", "V7 → i"), not a
     *  direction glyph standing in for an icon; it is allowed. */
    private val notationArrow = Regex("""\w ?[→←] ?\w""")

    private fun badChar(s: String): Char? =
        notationArrow.replace(s, "").firstOrNull { it in glyphs || it in emoji || Character.isSurrogate(it) }

    private val stringLit = Regex(""""(?:[^"\\]|\\.)*"|`(?:[^`\\]|\\.)*`""")

    private fun isComment(line: String): Boolean {
        val t = line.trimStart()
        return t.startsWith("//") || t.startsWith("*") || t.startsWith("/*")
    }

    /** Android: a `Text("…")` / `IconLabel("…")` that is a button or chip label. */
    internal fun androidViolations(name: String, src: String): List<String> {
        val lines = src.lines()
        val out = mutableListOf<String>()
        for ((i, line) in lines.withIndex()) {
            if (isComment(line)) continue
            val call = Regex("""(?:Text|IconLabel)\(\s*(?:if \([^"]*\)\s*)?("(?:[^"\\]|\\.)*")""").find(line) ?: continue
            val lit = call.groupValues[1]
            val bad = badChar(lit) ?: continue
            val before = lines.subList(maxOf(0, i - 3), i).joinToString("\n")
            val isLabel = line.contains("{ Text(") || line.contains("{ IconLabel(") ||
                line.contains("label = {") ||
                (lines.getOrNull(i - 1)?.trimEnd()?.endsWith("{") == true &&
                    Regex("""(Button|Chip)\(""").containsMatchIn(before))
            if (isLabel) out += "$name:${i + 1}: '$bad' in label $lit"
        }
        return out
    }

    /** Web: the label argument of btn()/chip()/iconTextButton()/… or a button's children. */
    internal fun webViolations(name: String, src: String): List<String> {
        val out = mutableListOf<String>()
        val call = Regex("""(?<![\w.])(btn|chip|checkChip|iconTextButton|prevButton|nextButton|playActionButton|pickerButton)\(([^;]*)""")
        for ((i, line) in src.lines().withIndex()) {
            if (isComment(line)) continue
            for (m in call.findAll(line)) {
                // The label is the first string literal of the call's argument list.
                val lit = stringLit.find(m.groupValues[2])?.value ?: continue
                val bad = badChar(lit) ?: continue
                out += "$name:${i + 1}: '$bad' in ${m.groupValues[1]}() label $lit"
            }
            if (line.contains("el(\"button\"")) {
                // Only the children array (after the attrs object) holds label text.
                val children = line.substringAfter("el(\"button\"").substringAfter("[", "")
                for (lit in stringLit.findAll(children)) {
                    val bad = badChar(lit.value) ?: continue
                    out += "$name:${i + 1}: '$bad' in a <button> child ${lit.value}"
                }
            }
        }
        return out
    }

    @Test fun `only Components kt uses the stock M3 segmented row`() {
        for (f in androidDir.listFiles { x -> x.extension == "kt" }!!) {
            if (f.name == "Components.kt" || f.name in allowList) continue
            assertTrue(!f.readText().contains("SingleChoiceSegmentedButtonRow"),
                "${f.name}: use SegmentedRow (Components.kt), not SingleChoiceSegmentedButtonRow")
        }
        val comp = File(androidDir, "Components.kt").readText()
        assertTrue(comp.contains("fun <T> SegmentedRow("), "Components.kt must define SegmentedRow")
        assertTrue(File(webDir, "dom.ts").readText().contains("export function segmented<"), "dom.ts must export segmented()")
    }

    @Test fun `no typed arrow glyphs or emoji in Android button and chip labels`() {
        val all = androidDir.listFiles { x -> x.extension == "kt" }!!
            .filter { it.name !in allowList }
            .flatMap { androidViolations(it.name, it.readText()) }
        assertTrue(all.isEmpty(), "Use an icon (UiIcons + IconLabel), not a typed glyph:\n" + all.joinToString("\n"))
    }

    @Test fun `no typed arrow glyphs or emoji in web button and chip labels`() {
        val all = webDir.listFiles { x -> x.extension == "ts" }!!
            .filter { it.name !in allowList }
            .flatMap { webViolations(it.name, it.readText()) }
        assertTrue(all.isEmpty(), "Use an icon (icons.ts + iconTextButton & co), not a typed glyph:\n" + all.joinToString("\n"))
    }

    /** A picker marker typed into ANY string (not only a Button's label) — the app bar's
     *  chip once slipped through the label scanners as `"$chip ▾"`. Comments are ignored. */
    @Test fun `no typed dropdown marker in any string on either platform`() {
        val files = (androidDir.listFiles { x -> x.extension == "kt" }!! + webDir.listFiles { x -> x.extension == "ts" }!!)
            .filter { it.name !in allowList }
        val hits = files.flatMap { f ->
            f.readLines().mapIndexedNotNull { i, line ->
                val code = line.trimStart()
                if (code.startsWith("//") || code.startsWith("*") || code.startsWith("/*")) null
                else if (Regex("""["'`][^"'`]*▾[^"'`]*["'`]""").containsMatchIn(line)) "${f.name}:${i + 1}: ${line.trim()}" else null
            }
        }
        assertTrue(hits.isEmpty(), "Use a chevron icon, not a typed marker:\n" + hits.joinToString("\n"))
    }

    @Test fun `the scanners catch what they are meant to catch`() {
        // Guards against a scanner that silently matches nothing.
        val kt = """
            Button(onClick = { go() }) { Text("Play ▶") }
            TonalButton(onClick = { r() }) { Text("🎲 Random") }
            FilterChip(selected = s, onClick = {}, label = { Text("7th ▾") })
            Button(
                onClick = { x() },
            ) {
                Text("Next →")
            }
            Text("Shell → triad notes, low → high")
        """.trimIndent()
        assertEquals(4, androidViolations("t.kt", kt).size, androidViolations("t.kt", kt).joinToString())
        val ts = """
            btn("◀ Prev", () => p());
            row.push(btn(`♪ Songs for ${'$'}{x}`, f));
            const b = el("button", { class: "chip" }, ["✎"]);
            chip((on ? "✔ " : "") + name, on, f);
            labelSm("low → high");
            btn("Save", f, "btn primary");
        """.trimIndent()
        assertEquals(4, webViolations("t.ts", ts).size, webViolations("t.ts", ts).joinToString())
    }
}
