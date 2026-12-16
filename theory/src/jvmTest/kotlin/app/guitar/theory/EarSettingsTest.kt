package app.guitar.theory

import org.junit.jupiter.api.Tag
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** The ear-training settings line format (review G1: settings encode/decode out of the state). */
@Tag("ear")
class EarSettingsTest {

    private val sample = EarSettings(
        bools = EarSettingsCodec.BOOL_KEYS.mapIndexed { i, k -> k to (i % 3 == 0) }.toMap(),
        bpm = 96, carVolume = 0.5f, level = ChordTypeLevel.Sevenths, tab = "Intervals", source = "DrillList",
        intervalDirection = IntervalDirection.Mixed, intervalSource = IntervalSource.Chromatic,
        intervalMode = TrainingMode.Minor, advCategory = "sus", fixedKey = 7,
        flavorAllowed = linkedSetOf("", "m7"), invAllowed = linkedSetOf("7"), augDimAllowed = linkedSetOf("aug", "dim7"),
        intervalSteps = setOf(12, 3, 7),
    )

    @Test fun `bool keys are the 31 saved toggles, unique`() {
        assertEquals(31, EarSettingsCodec.BOOL_KEYS.size)
        assertEquals(EarSettingsCodec.BOOL_KEYS.distinct(), EarSettingsCodec.BOOL_KEYS)
    }

    @Test fun `encode writes every line in the fixed order`() {
        val lines = EarSettingsCodec.encode(sample).split("\n")
        assertEquals(EarSettingsCodec.BOOL_KEYS + listOf("bpm", "carVol", "level", "tab", "source", "ivDir",
            "ivSource", "ivMode", "advCat", "fixedKey", "flAllowed", "invAllowed", "adAllowed", "ivSteps", "ivAll"),
            lines.map { it.substringBefore('=') })
        assertTrue("shell=1" in lines && "mix=0" in lines)
        assertTrue("flAllowed=~|~m7" in lines, "the empty quality survives behind its ~")
        assertTrue("ivSteps=3,7,12" in lines)
        assertTrue("carVol=0.5" in lines && "fixedKey=7" in lines)
        assertTrue("fixedKey=" in EarSettingsCodec.encode(sample.copy(fixedKey = null)).split("\n"))
    }

    @Test fun `decode round-trips encode`() {
        val p = EarSettingsCodec.decode(EarSettingsCodec.encode(sample))
        assertEquals(sample.bools, p.bools)
        assertEquals(96, p.bpm); assertEquals(0.5f, p.carVolume); assertEquals(ChordTypeLevel.Sevenths, p.level)
        assertEquals("Intervals", p.tab); assertEquals("DrillList", p.source)
        assertEquals(IntervalDirection.Mixed, p.intervalDirection); assertEquals(IntervalSource.Chromatic, p.intervalSource)
        assertEquals(TrainingMode.Minor, p.intervalMode); assertEquals("sus", p.advCategory)
        assertTrue(p.fixedKeyPresent); assertEquals(7, p.fixedKey)
        assertEquals(setOf("", "m7"), p.flavorAllowed); assertEquals(setOf("7"), p.invAllowed)
        assertEquals(setOf("aug", "dim7"), p.augDimAllowed); assertEquals(setOf(3, 7, 12), p.intervalSteps)
    }

    @Test fun `bad or missing values keep the current setting`() {
        val p = EarSettingsCodec.decode(listOf(
            "shell=yes", "mix=1", "bpm=300", "carVol=1.5", "level=Ninths", "ivDir=Up", "advCat=jazz",
            "flAllowed=", "ivSteps=13,x", "junk", "=1", "unknown=1",
        ).joinToString("\n"))
        assertEquals(mapOf("mix" to true), p.bools)
        assertNull(p.bpm); assertNull(p.carVolume); assertNull(p.level); assertNull(p.intervalDirection)
        assertNull(p.advCategory); assertNull(p.flavorAllowed); assertNull(p.intervalSteps)
        assertFalse(p.fixedKeyPresent); assertNull(p.tab)
    }

    @Test fun `a fixedKey line without a valid key clears it, strict integers only`() {
        val cleared = EarSettingsCodec.decode("fixedKey=")
        assertTrue(cleared.fixedKeyPresent); assertNull(cleared.fixedKey)
        assertNull(EarSettingsCodec.decode("fixedKey=12").fixedKey)
        assertNull(EarSettingsCodec.decode("bpm=+90").bpm)
        assertNull(EarSettingsCodec.decode("bpm= 90").bpm)
        assertEquals(40, EarSettingsCodec.decode("bpm=40").bpm)
        assertEquals(220, EarSettingsCodec.decode("bpm=220").bpm)
        assertNull(EarSettingsCodec.decode("carVol=").carVolume)
        assertEquals(0f, EarSettingsCodec.decode("carVol=0").carVolume)
        assertEquals(1f, EarSettingsCodec.decode("carVol=1.0").carVolume)
        assertEquals(1e-4f, EarSettingsCodec.decode("carVol=1.0E-4").carVolume)
    }

    @Test fun `steps saved before every half step had a box lose the hidden ones`() {
        val old = "ivMode=Major\nivSteps=2,3,4,6,7,10"
        assertEquals(setOf(2, 4, 6, 7), EarSettingsCodec.decode("ivBoth=0\n$old").intervalSteps)
        assertEquals(setOf(2, 3, 4, 6, 7, 10), EarSettingsCodec.decode("ivBoth=1\n$old").intervalSteps)
        assertEquals(setOf(2, 3, 4, 6, 7, 10), EarSettingsCodec.decode("ivBoth=0\n$old\nivAll=1").intervalSteps)
    }
}
