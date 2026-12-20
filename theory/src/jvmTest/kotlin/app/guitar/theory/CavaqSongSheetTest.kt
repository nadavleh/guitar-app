package app.guitar.theory

import org.junit.jupiter.api.Tag
import org.junit.jupiter.api.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Trem das Onze: Cifra Club's cavaquinho grips and labels, and its song sheet. The same
 *  expectations are pinned in web verify area "cavaq". */
@Tag("cavaq")
class CavaqSongSheetTest {
    private val intro = CavaqSequences.byId("trem_das_onze_intro")!!
    private val verse = CavaqSequences.byId("trem_das_onze_verse")!!
    private val cavaq = Tunings.cavaqDgbd

    private fun frets(shapes: List<ChordShape?>) = shapes.map { s -> s!!.frets.joinToString(" ") }

    @Test fun `intro plays Cifra's labels and exact grips in A minor`() {
        assertEquals(PitchClass.A, intro.defaultKey)
        assertEquals(listOf("Dm", "Bm7b5", "Am/E", "Am", "Am/G", "F#dim7", "F7", "E7", "E7/B", "Am", "A7"),
            intro.labels(PitchClass.A))
        val pinned = CavaqProgVoicing.pinned(intro, PitchClass.A, cavaq, 14)
        assertNotNull(pinned)
        val shapes = CavaqProgVoicing.shapes(intro.prog.resolve(PitchClass.A), cavaq, 0, 14, pinned)
        assertEquals(listOf("3 2 3 3", "3 2 0 0", "2 2 1 2", "2 2 1 2", "5 5 5 7", "4 2 1 4",
            "3 2 1 1", "2 1 0 0", "2 4 3 6", "2 2 1 2", "2 0 2 2"), frets(shapes))
    }

    @Test fun `every grip sounds its chord's tones`() {
        for (seq in listOf(intro, verse)) {
            val pinned = CavaqProgVoicing.pinned(seq, PitchClass.A, cavaq, 14)!!
            pinned.forEachIndexed { i, sh ->
                val (root, q) = ChordLibrary.parse(seq.prog.resolve(PitchClass.A)[i].symbol)!!
                val bass = seq.bass!![i]?.let { (9 + it) % 12 }
                val tones = q.notesFrom(root).map { it.value }.toSet() + listOfNotNull(bass)
                val heard = sh!!.midis.map { it % 12 }.toSet()
                assertTrue(tones.containsAll(heard), "${seq.id} bar $i ${sh.chordName}: $heard not in $tones")
            }
        }
    }

    @Test fun `grips follow a key change - up by the change, an octave down past the neck`() {
        val inC = CavaqProgVoicing.pinned(intro, PitchClass.C, cavaq, 14)!!
        assertEquals("6 5 6 6", inC[0]!!.frets.joinToString(" "))   // Dm 3233 + 3
        assertEquals("Fm", inC[0]!!.chordName)
        val inG = CavaqProgVoicing.pinned(intro, PitchClass.G, cavaq, 14)!!
        assertEquals("1 0 1 1", inG[0]!!.frets.joinToString(" "))   // 3233 + 10 - 12
        assertNull(CavaqProgVoicing.pinned(intro, PitchClass.A, Tunings.cavaqDgbe, 14))
        assertNull(CavaqProgVoicing.pinned(CavaqSequences.byId("quadradinho_maj")!!, PitchClass.A, cavaq, 14))
    }

    @Test fun `the verse sheet maps every bar once, in order, over 23 lyric lines`() {
        val sheet = verse.sheet!!
        val bars = sheet.rows.flatMap { r -> r.chords.map { it.second } }
        assertEquals((0 until verse.prog.chords.size).toList(), bars)
        assertEquals(42, bars.size)
        assertEquals((0 until 23).toList(), sheet.rows.mapNotNull { it.lyric })
        assertEquals(0, CavaqSheets.rowOfBar(sheet, 0))
        assertEquals(listOf("Am", "Am/C", "Am", "E7", "A7"), verse.labels(PitchClass.A).take(5))
        assertEquals((0 until 11).toList(), intro.sheet!!.rows.flatMap { r -> r.chords.map { it.second } })
    }

    /** A synthetic copy of a Cifra Club page laid out like [sheet] (lyrics "verso N"): every
     *  line starts with the zero-width space the site puts there, a title and key line come
     *  first, labels sit in front of chords, one chord line uses tabs and one no-break
     *  spaces, a tab block, and a second verse ("outra N") follows. */
    private fun syntheticCifra(sheet: CavaqSheet, labels: List<String>, skipSlot: Int? = null): String {
        val z = "\u200B"
        fun cifra(l: String) = l.replace("m7b5", "m7(5-)").replace("dim7", "°")
        fun chordLine(r: SheetRow): String {
            val sb = StringBuilder()
            for ((c, bar) in r.chords) { while (sb.length < c) sb.append(' '); if (sb.isNotEmpty() && sb.length > c) sb.append(' '); sb.append(cifra(labels[bar])) }
            return sb.toString()
        }
        val out = mutableListOf("Trem das Onze", "Adoniran Barbosa", "Tom: Am", "",
            "$z[Intro] Dm  Bm7(5-)  Am/E  Am  Am/G  F#°", "$z         F7  E7  E7/B  Am  A7", "",
            "$z[Tab - Intro]", "", "D|-------3-2-|", "G|---2-------|", "", "$z[Primeira Parte]", "")
        for ((k, r) in sheet.rows.withIndex()) {
            if (r.lyric == skipSlot) continue
            if (r.chords.isNotEmpty()) {
                var line = z + chordLine(r)
                if (k == 3) line = line.replace("  ", "\t")
                if (k == 4) line = line.replace(' ', '\u00A0')
                out.add(line)
            }
            out.add("${z}verso ${r.lyric}")
            if (k % 4 == 3) out.add("")
        }
        out.add("$z[Primeira Parte]")
        for (r in sheet.rows) { if (r.chords.isNotEmpty()) out.add(z + chordLine(r)); out.add("${z}outra ${r.lyric}") }
        return out.joinToString("\r\n")
    }

    @Test fun `a pasted Cifra page lines up under the right chords`() {
        val sheet = verse.sheet!!
        val labels = verse.labels(PitchClass.A)
        assertEquals((0 until 23).map { "verso $it" }, CavaqSheets.lyricsForSlots(sheet, labels, syntheticCifra(sheet, labels)))
        // A line missing from the paste leaves that slot empty; the rest stay in place.
        val gap = CavaqSheets.lyricsForSlots(sheet, labels, syntheticCifra(sheet, labels, skipSlot = 5))
        assertEquals((0 until 23).map { if (it == 5) null else "verso $it" }, gap)
        // Lyrics alone (no chords) are taken in order.
        assertEquals(listOf("um", "dois", null), CavaqSheets.lyricsForSlots(sheet, labels, "um\n\ndois").take(3))
    }

    @Test fun `pasted text keeps only lyric lines`() {
        val text = "\u200B[Intro] Dm  Bm7(5-)  Am/E\n\n   F#°  E7/G#   Am\nEu sou\r\n\u200B  Am\tE7\nBem cedo de manhã\n" +
            "E|--3--|\nE\n\u200B[Primeira Parte]\n\u200BDo outro lado"
        assertEquals(listOf("Eu sou", "Bem cedo de manhã", "Do outro lado"), CavaqSheets.lyricLines(text))
        assertEquals(listOf(listOf(6, 4, 9), listOf(9, 4), listOf()), CavaqSheets.pastedLyrics(text).map { it.roots })
    }
}
