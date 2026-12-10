package app.guitar.theory

import org.junit.jupiter.api.Tag
import org.junit.jupiter.api.Test
import kotlin.test.assertEquals

/** E6: editing a persisted entry list must never drop entries this build cannot decode. */
@Tag("theory-core")
class PersistedEntriesTest {

    private val beats = "Good=x...|x...\nFuture=@v9:unknown-format\nOther=..x.|..x."

    @Test fun `upsert of a new key keeps undecodable entries byte for byte`() {
        val out = PersistedEntries.upsert(beats, '\n', '=', "New", "New=x.x.")
        assertEquals(beats + "\nNew=x.x.", out)
    }

    @Test fun `upsert of an existing key replaces it in place`() {
        val out = PersistedEntries.upsert(beats, '\n', '=', "Good", "Good=....")
        assertEquals("Good=....\nFuture=@v9:unknown-format\nOther=..x.|..x.", out)
    }

    @Test fun `upsert collapses duplicate keys to the first position`() {
        val out = PersistedEntries.upsert("A=1;B=2;A=3", ';', '=', "A", "A=9")
        assertEquals("A=9;B=2", out)
    }

    @Test fun `remove drops only the named key`() {
        val out = PersistedEntries.remove(beats, '\n', '=', "Good")
        assertEquals("Future=@v9:unknown-format\nOther=..x.|..x.", out)
    }

    @Test fun `blank entries are dropped, keyless garbage is kept`() {
        val out = PersistedEntries.upsert("\n\ngarbage\nA=1\n", '\n', '=', "B", "B=2")
        assertEquals("garbage\nA=1\nB=2", out)
    }

    @Test fun `tunings - one bad entry does not empty the map, and an edit keeps it`() {
        val raw = "Open G|D2,G2,D3,G3,B3,D4;Broken|Q9,zz;Drop D|D2,A2,D3,G3,B3,E4"
        val decoded = PersistedEntries.decodeLenient(raw, ';') { TuningCodec.decodeNamed(it) }
        assertEquals(listOf("Open G", "Drop D"), decoded.keys.toList())
        val edited = PersistedEntries.upsert(raw, ';', '|', "Mine", TuningCodec.encodeNamed("Mine", Tunings.dadgad))
        assert(edited.contains("Broken|Q9,zz")) { edited }
        assert(edited.endsWith("Mine|" + TuningCodec.encode(Tunings.dadgad))) { edited }
    }

    @Test fun `decodeLenient skips entries whose decoder returns null`() {
        val m = PersistedEntries.decodeLenient("a=1\nb=x\nc=3", '\n') { e ->
            val k = PersistedEntries.keyOf(e, '=') ?: return@decodeLenient null
            e.substringAfter('=').toIntOrNull()?.let { k to it }
        }
        assertEquals(mapOf("a" to 1, "c" to 3), m)
    }
}
