package app.guitar.theory

import app.guitar.theory.tools.Goldens
import app.guitar.theory.tools.Json
import org.junit.jupiter.api.Tag
import org.junit.jupiter.api.Test
import java.io.File
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.test.fail

/**
 * Backend review G2: the committed golden fixtures in tools/goldens/ must equal what the
 * generator produces NOW. A Kotlin change that moves any golden value without
 * regenerating fails here (Gradle / Kotlin CI); a TS port that diverges from the
 * committed files fails chorect-web's verify area `goldens` (web CI).
 *
 * Fix a failure here by running `./gradlew.bat :theory:emitGoldens` — after checking the
 * change is intended — and committing the JSON together with the TS mirror change.
 */
@Tag("theory-core")
class GoldensTest {

    private val dir = File("../tools/goldens")

    @Test
    fun committedGoldensMatchTheGenerator() {
        assertTrue(dir.isDirectory, "missing ${dir.absolutePath}: run ./gradlew.bat :theory:emitGoldens")
        val expected = Goldens.render()
        val onDisk = dir.listFiles { f -> f.name.endsWith(".json") }!!.map { it.name }.toSet()
        assertEquals(expected.keys, onDisk, "golden file set differs: run ./gradlew.bat :theory:emitGoldens")
        val stale = expected.filter { (name, text) ->
            File(dir, name).readText(Charsets.UTF_8).replace("\r\n", "\n") != text
        }.keys
        if (stale.isNotEmpty()) fail("stale goldens $stale: run ./gradlew.bat :theory:emitGoldens and port the change to chorect-web")
    }

    @Test
    fun goldensStaySmall() {
        for ((name, text) in Goldens.render()) {
            val kb = text.toByteArray(Charsets.UTF_8).size / 1024
            assertTrue(kb < 300, "$name is $kb KB; keep each golden under ~300 KB (trim its input set)")
        }
    }

    @Test
    fun doublesAreShortestRoundTrip() {
        for (d in listOf(0.1, 1.0 / 3, 166.66666666666666, 2.0 / 3 * 1000, -0.25, 1e-7, 123456.789)) {
            val s = Json.double(d)
            assertEquals(d, s.toDouble(), "Json.double($d) = $s must parse back exactly")
        }
        assertEquals("0.1", Json.double(0.1))
        assertEquals("3", Json.double(3.0))
        assertEquals("0", Json.double(-0.0))
        // The shortest decimal can be a NEIGHBOUR of the nearest rounding (16 digits here,
        // where rounding the exact value to 16 gives ...801, which does not parse back):
        // ECMAScript prints this one, so the JVM must too (kotlin-js goldens parity).
        assertEquals("0.00000000000005684341886080802", Json.double(5.684341886080802e-14))
    }
}
