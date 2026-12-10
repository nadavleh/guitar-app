package app.guitar.theory

import org.junit.jupiter.api.Tag
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

/** Saved-session codecs of the drum looper, block player and cavaquinho progressions (review G1). */
@Tag("drums")
@Tag("cavaq")
class SessionCodecsTest {

    @Test fun `Kv lines and parts`() {
        val raw = Kv.encode(linkedMapOf("a" to "1", "b" to "x=y"))
        assertEquals("a=1\nb=x=y", raw)
        assertEquals(mapOf("a" to "1", "b" to "x=y"), Kv.decode(raw + "\n=skip\nnoequals"))
        val parts = Kv.encodeParts(linkedMapOf("ear" to raw, "drums" to ""))
        assertEquals(mapOf("ear" to raw, "drums" to ""), Kv.decodeParts(parts))
        assertEquals(true, Kv.bool("1")); assertEquals(false, Kv.bool("0")); assertNull(Kv.bool("true"))
        assertEquals(-12, Kv.int("-12")); assertNull(Kv.int("+12")); assertNull(Kv.int("1.0")); assertNull(Kv.int(null))
        assertNull(Kv.int("99999999999"))
    }

    @Test fun `drum looper session round-trips and clamps`() {
        val s = SambaSession("BEAT", "My groove", 120, 40, SwingModel.Brazilian, true, false,
            linkedMapOf("pandeiro" to SwingModel.Hemiola, "surdo" to SwingModel.Default))
        val raw = SambaSessionCodec.encode(s)
        assertEquals(listOf("beat", "name", "bpm", "swing", "swingModel", "metro", "land", "trackModels"),
            raw.split("\n").map { it.substringBefore('=') })
        val p = SambaSessionCodec.decode(raw)
        assertEquals("BEAT", p.beat); assertEquals("My groove", p.name); assertEquals(120, p.bpm)
        assertEquals(40, p.swing); assertEquals(SwingModel.Brazilian, p.swingModel)
        assertEquals(true, p.metronome); assertEquals(false, p.lockLandscape)
        assertEquals(s.trackModels, p.trackModels)
        // No landscape lock (the web twin) = no line.
        assertEquals(null, SambaSessionCodec.decode(SambaSessionCodec.encode(s.copy(lockLandscape = null))).lockLandscape)
        val clamped = SambaSessionCodec.decode("bpm=5\nswing=150\nswingModel=Wobbly\nname=\ntrackModels=a:Static,:Default,b,c:Nope")
        assertEquals(10, clamped.bpm); assertEquals(100, clamped.swing); assertNull(clamped.swingModel)
        assertEquals("", clamped.name, "an empty name line = no name loaded")
        assertEquals(mapOf("a" to SwingModel.Static), clamped.trackModels)
        assertEquals(300, SambaSessionCodec.decode("bpm=999").bpm)
        assertNull(SambaSessionCodec.decode("").trackModels, "no line keeps the models")
    }

    @Test fun `block player session round-trips and clamps`() {
        val raw = BlocksSessionCodec.encode(BlocksSession(132, false, true))
        assertEquals("bpm=132\nmetro=0\ncountIn=1", raw)
        assertEquals(BlocksSessionPatch(132, false, true), BlocksSessionCodec.decode(raw))
        assertEquals(BlocksSessionPatch(10, null, null), BlocksSessionCodec.decode("bpm=1\nmetro=2"))
        assertEquals(300, BlocksSessionCodec.decode("bpm=301").bpm)
    }

    @Test fun `cavaquinho progression session validates and leaves the position to the state`() {
        val id = CavaqSequences.ALL[1].id
        val s = CavaqProgSession(id, 7, -3, 100, 4, 2, "m7")
        val p = CavaqProgSessionCodec.decode(CavaqProgSessionCodec.encode(s))
        assertEquals(CavaqProgSessionPatch(id, 7, -3, 100, 4, 2, "m7"), p)
        val bad = CavaqProgSessionCodec.decode("seq=nope\nkey=12\nbpm=500\npos=99\nformRoot=-1\nformQ=zz")
        assertEquals(CavaqProgSessionPatch(null, null, null, 240, 99, null, null), bad)
        assertEquals(30, CavaqProgSessionCodec.decode("bpm=3").bpm)
        assertEquals("", CavaqProgSessionCodec.decode("formQ=").formQuality, "the major triad is \"\"")
        assertEquals(2, CavaqProgSessionCodec.clampPosition(99, 3))
        assertEquals(0, CavaqProgSessionCodec.clampPosition(-4, 3))
        assertEquals(0, CavaqProgSessionCodec.clampPosition(5, 0))
    }
}
