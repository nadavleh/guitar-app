package app.guitar.theory

import org.junit.jupiter.api.Tag
import org.junit.jupiter.api.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull

/** Review F3: "6/9" is a quality written with a slash, not a slash chord. */
@Tag("chords")
class ChordSymbolSixNineTest {
    @Test fun `C6 over 9 parses as C 6add9 with no bass`() {
        for (sym in listOf("C6/9", "C69", "C6add9")) {
            val p = assertNotNull(ChordLibrary.parseFull(sym), sym)
            assertEquals(PitchClass.C, p.root, sym)
            assertEquals("6add9", p.quality.symbol, sym)
            assertNull(p.bass, sym)
        }
    }

    @Test fun `6 over 9 with a real bass after a second slash`() {
        val p = assertNotNull(ChordLibrary.parseFull("F6/9/A"))
        assertEquals(PitchClass.F, p.root)
        assertEquals("6add9", p.quality.symbol)
        assertEquals(PitchClass.A, p.bass)
    }

    @Test fun `ordinary slash chords and bad basses are unchanged`() {
        assertEquals(PitchClass(6), ChordLibrary.parseFull("D/F#")!!.bass)
        assertNull(ChordLibrary.parseFull("C/9"))
        assertNull(ChordLibrary.parseFull("C/xyz"))
    }
}
