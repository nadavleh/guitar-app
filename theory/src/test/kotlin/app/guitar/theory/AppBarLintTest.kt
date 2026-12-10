package app.guitar.theory

import org.junit.jupiter.api.Tag
import org.junit.jupiter.api.Test
import java.io.File
import kotlin.test.assertTrue

/**
 * Source lint for the shared app bar (GUI_DESIGN.md §3.2, GUI review §3.0 / top-15 #3).
 * Every full-screen tool draws its header through the one `AppBar` (Android
 * `Components.kt`) / `appBar()` (web `dom.ts`): no hand-built ALL-CAPS title rows and no
 * per-screen `Back` buttons — system/browser Back and the tab bar own navigation. The
 * app module has no test source set, so the scan lives here; the web twin is checked by
 * chorect-web/test/verify/version.ts as well.
 */
@Tag("gui")
class AppBarLintTest {

    private val androidDir = File("../app/src/main/kotlin/app/guitar/app")
    private val webDir = File("../chorect-web/src/app")

    /** Android screen file -> the screen composable it defines. */
    private val androidScreens = mapOf(
        "CavaqProgressionsScreen.kt" to "CavaqProgressionsScreen",
        "DecomposeScreen.kt" to "DecomposeScreen",
        "EarTrainingScreen.kt" to "EarTrainingScreen",
        "MetronomeScreen.kt" to "MetronomeScreen",
        "RhythmUnitsScreen.kt" to "RhythmUnitsScreen",
        "SambaLooperScreen.kt" to "SambaLooperScreen",
        "ScalesTriadsScreen.kt" to "ScalesTriadsScreen",
        "SongsScreen.kt" to "SongsScreen",
        "TheoryScreen.kt" to "TheoryScreen",
        "TunerScreen.kt" to "TunerScreen",
        "Screens.kt" to "LoopScreen",
    )

    private val webScreens = listOf(
        "cavaqProgUI.ts", "decomposeUI.ts", "earTrainingUI.ts", "metronomeUI.ts", "rhythmUnitsUI.ts",
        "sambaLooperUI.ts", "cagedTrainerUI.ts", "songsUI.ts", "theoryUI.ts", "loopUI.ts", "ui.ts",
    )

    @Test fun `every Android tool screen uses the shared AppBar`() {
        for ((file, fn) in androidScreens) {
            val src = File(androidDir, file).readText()
            assertTrue(src.contains("fun $fn("), "$file no longer defines $fn")
            assertTrue(src.contains("AppBar("), "$file: $fn must draw its header with AppBar()")
        }
    }

    @Test fun `no per-screen Back buttons on either platform`() {
        for (f in androidDir.listFiles { x -> x.extension == "kt" }!!) {
            assertTrue(!f.readText().contains("Text(\"Back\")"), "${f.name}: per-screen Back button")
        }
        for (f in webDir.listFiles { x -> x.extension == "ts" }!!) {
            assertTrue(!f.readText().contains("btn(\"Back\""), "${f.name}: per-screen Back button")
        }
    }

    @Test fun `no ALL-CAPS screen titles`() {
        // An ALL-CAPS literal styled as a title (section labels in labelSmall/Medium caps are fine).
        val capsTitle = Regex("""Text\(\s*"[A-Z][A-Z ]{2,}"[^)]{0,160}typography\.title""")
        // Exempt: car mode's banner — a glanceable driving display, not a screen header.
        for (f in androidDir.listFiles { x -> x.extension == "kt" }!!) {
            val hit = capsTitle.findAll(f.readText()).firstOrNull { !it.value.contains("\"CAR MODE\"") }
            assertTrue(hit == null, "${f.name}: ALL-CAPS title ${hit?.value?.take(40)}")
        }
        for (name in webScreens) {
            val src = File(webDir, name).readText()
            assertTrue(!src.contains("class: \"tool-title\""), "$name: hand-built tool-title header")
            assertTrue(!src.contains("class: \"tool-topbar\""), "$name: hand-built tool-topbar header")
        }
        val web = File(webDir, "dom.ts").readText()
        assertTrue(web.contains("export function appBar("), "dom.ts must export appBar()")
    }
}
