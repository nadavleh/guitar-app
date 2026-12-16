package app.guitar.theory

import org.junit.jupiter.api.Tag
import org.junit.jupiter.api.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.test.assertFalse
import kotlin.test.assertNull

@Tag("ear")
class EarTrainingTest {

    // ----- relative major/minor degree equivalence (#6 answer keyboard) -----

    @Test fun `major and relative-minor degrees map to the same shared chords`() {
        // The user's example: major 1-4-5 reads as minor 3-6-7.
        assertEquals(1, EarTraining.majorRelativeDegree(3, TrainingMode.Minor))
        assertEquals(4, EarTraining.majorRelativeDegree(6, TrainingMode.Minor))
        assertEquals(5, EarTraining.majorRelativeDegree(7, TrainingMode.Minor))
        // minor i sits on the major key's 6th degree.
        assertEquals(6, EarTraining.majorRelativeDegree(1, TrainingMode.Minor))
        // Major mode is the identity.
        for (d in 1..7) assertEquals(d, EarTraining.majorRelativeDegree(d, TrainingMode.Major))
    }

    @Test fun `degreeFromMajorRelative inverts majorRelativeDegree`() {
        for (mode in TrainingMode.entries) {
            for (d in 1..7) {
                val rel = EarTraining.majorRelativeDegree(d, mode)
                assertEquals(d, EarTraining.degreeFromMajorRelative(rel, mode))
            }
        }
    }

    @Test fun `equivalent-degree roots resolve to the same pitch class`() {
        // A minor i (A) and C major vi (A) are the same chord; their relative-major
        // degree is 6, and resolving it in either parent key lands on A.
        val cMajVi = EarTraining.degreeRoot(PitchClass.C, 6, TrainingMode.Major)
        val aMinI = EarTraining.degreeRoot(PitchClass.A, 1, TrainingMode.Minor)
        assertEquals(cMajVi, aMinI)
        assertEquals(6, EarTraining.majorRelativeDegree(1, TrainingMode.Minor))
    }

    // ----- degreeRefMidi (degree-reference "♪ notes" octave anchoring) -----

    @Test fun `degree-reference notes ascend from the tonic in every key`() {
        // The v2.63 bug: G major mapped 3=B to 63 but 4=C to 52 — the scale dropped
        // an octave at the pc wrap point. Anchored to the tonic, degree 1 is always
        // the lowest note and 2..7 ascend strictly within the octave above it.
        for (mode in TrainingMode.entries) {
            for (pc in 0..11) {
                val key = PitchClass.of(pc)
                val midis = (1..7).map { EarTraining.degreeRefMidi(key, it, mode) }
                assertEquals(52 + key.value, midis.first())
                for (i in 1 until midis.size) {
                    assertTrue(midis[i] > midis[i - 1],
                        "degree ${i + 1} must sound above degree $i in $key $mode, got $midis")
                }
                assertTrue(midis.last() < midis.first() + 12)
            }
        }
    }

    @Test fun `G major reference puts 1=G below 7=F#`() {
        val g = EarTraining.degreeRefMidi(PitchClass.G, 1, TrainingMode.Major)
        val fs = EarTraining.degreeRefMidi(PitchClass.G, 7, TrainingMode.Major)
        assertEquals(59, g)   // G3, mid guitar register
        assertEquals(70, fs)  // F#4, a major 7th above — no octave drop mid-scale
        assertTrue(g < fs)
    }

    // ----- degreeRoot -----

    @Test fun `I in C major is C`() {
        assertEquals(PitchClass.C, EarTraining.degreeRoot(PitchClass.C, 1, TrainingMode.Major))
    }

    @Test fun `V in C major is G`() {
        assertEquals(PitchClass.G, EarTraining.degreeRoot(PitchClass.C, 5, TrainingMode.Major))
    }

    @Test fun `vi in C major is A`() {
        assertEquals(PitchClass.A, EarTraining.degreeRoot(PitchClass.C, 6, TrainingMode.Major))
    }

    @Test fun `i in A minor is A`() {
        assertEquals(PitchClass.A, EarTraining.degreeRoot(PitchClass.A, 1, TrainingMode.Minor))
    }

    @Test fun `VI in A minor is F`() {
        assertEquals(PitchClass.F, EarTraining.degreeRoot(PitchClass.A, 6, TrainingMode.Minor))
    }

    @Test fun `VII in A minor is G`() {
        assertEquals(PitchClass.G, EarTraining.degreeRoot(PitchClass.A, 7, TrainingMode.Minor))
    }

    // ----- resolve -----

    @Test fun `I in C major triad`() {
        val r = EarTraining.resolve(1, PitchClass.C, TrainingMode.Major, ChordTypeLevel.Triads)
        assertEquals("C", r.symbol)
        assertEquals("I", r.romanLabel)
    }

    @Test fun `ii in C major triad`() {
        val r = EarTraining.resolve(2, PitchClass.C, TrainingMode.Major, ChordTypeLevel.Triads)
        assertEquals("Dm", r.symbol)
        assertEquals("ii", r.romanLabel)
    }

    @Test fun `vii° in C major triad is Bdim`() {
        val r = EarTraining.resolve(7, PitchClass.C, TrainingMode.Major, ChordTypeLevel.Triads)
        assertEquals("Bdim", r.symbol)
        assertEquals("vii°", r.romanLabel)
    }

    @Test fun `Imaj7 in C major`() {
        val r = EarTraining.resolve(1, PitchClass.C, TrainingMode.Major, ChordTypeLevel.Sevenths)
        assertEquals("Cmaj7", r.symbol)
        assertEquals("Imaj7", r.romanLabel)
    }

    @Test fun `V7 in C major`() {
        val r = EarTraining.resolve(5, PitchClass.C, TrainingMode.Major, ChordTypeLevel.Sevenths)
        assertEquals("G7", r.symbol)
        assertEquals("V7", r.romanLabel)
    }

    @Test fun `ii7 in C major strips redundant m`() {
        val r = EarTraining.resolve(2, PitchClass.C, TrainingMode.Major, ChordTypeLevel.Sevenths)
        assertEquals("Dm7", r.symbol)
        assertEquals("ii7", r.romanLabel)    // not "iim7"
    }

    @Test fun `viiø7 in C major is Bm7b5`() {
        val r = EarTraining.resolve(7, PitchClass.C, TrainingMode.Major, ChordTypeLevel.Sevenths)
        assertEquals("Bm7b5", r.symbol)
        assertEquals("viiø7", r.romanLabel)   // half-diminished, not the dim7 "°7"
    }

    @Test fun `i in A minor triad is Am`() {
        val r = EarTraining.resolve(1, PitchClass.A, TrainingMode.Minor, ChordTypeLevel.Triads)
        assertEquals("Am", r.symbol)
        assertEquals("i", r.romanLabel)
    }

    @Test fun `v in A minor triad is natural-minor Em`() {
        // Minor mode is labeled relative to the major scale and uses natural-minor
        // qualities: the 5th is a minor v (Em in A minor), not a harmonic-minor V.
        val r = EarTraining.resolve(5, PitchClass.A, TrainingMode.Minor, ChordTypeLevel.Triads)
        assertEquals("Em", r.symbol)
        assertEquals("v", r.romanLabel)
    }

    @Test fun `v7 in A minor is Em7`() {
        val r = EarTraining.resolve(5, PitchClass.A, TrainingMode.Minor, ChordTypeLevel.Sevenths)
        assertEquals("Em7", r.symbol)
        assertEquals("v7", r.romanLabel)
    }

    @Test fun `iiø7 in A minor is Bm7b5`() {
        val r = EarTraining.resolve(2, PitchClass.A, TrainingMode.Minor, ChordTypeLevel.Sevenths)
        assertEquals("Bm7b5", r.symbol)
        assertEquals("iiø7", r.romanLabel)
    }

    @Test fun `bIIImaj7 in A minor is Cmaj7`() {
        val r = EarTraining.resolve(3, PitchClass.A, TrainingMode.Minor, ChordTypeLevel.Sevenths)
        assertEquals("Cmaj7", r.symbol)
        assertEquals("bIIImaj7", r.romanLabel)
    }

    @Test fun `I extended uses an allowed diatonic extension`() {
        val r = EarTraining.resolve(1, PitchClass.C, TrainingMode.Major, ChordTypeLevel.Extended)
        assertTrue(r.symbol in setOf("C6", "Cadd9", "Cmaj9", "Cmaj13"), "unexpected ${r.symbol}")
        assertTrue(r.romanLabel in setOf("I6", "Iadd9", "Imaj9", "Imaj13"), "unexpected ${r.romanLabel}")
        assertTrue(ChordLibrary.parse(r.symbol) != null, "unparseable ${r.symbol}")
    }

    @Test fun `V extended uses an allowed diatonic extension`() {
        val r = EarTraining.resolve(5, PitchClass.C, TrainingMode.Major, ChordTypeLevel.Extended)
        assertTrue(r.symbol in setOf("G6", "G9", "G11", "G13"), "unexpected ${r.symbol}")
        assertTrue(r.romanLabel in setOf("V6", "V9", "V11", "V13"), "unexpected ${r.romanLabel}")
        assertTrue(ChordLibrary.parse(r.symbol) != null, "unparseable ${r.symbol}")
    }

    @Test fun `ii extended strips m in roman and stays diatonic`() {
        val r = EarTraining.resolve(2, PitchClass.C, TrainingMode.Major, ChordTypeLevel.Extended)
        assertTrue(r.symbol in setOf("Dm6", "Dm9", "Dm11"), "unexpected ${r.symbol}")
        assertTrue(r.romanLabel in setOf("ii6", "ii9", "ii11"), "unexpected ${r.romanLabel}")
        assertTrue(ChordLibrary.parse(r.symbol) != null, "unparseable ${r.symbol}")
    }

    @Test fun `every major degree at extended level is parseable`() {
        // Guards the bug where extended symbols (maj9, m9, ...) weren't in ChordLibrary.
        repeat(50) {
            for (deg in 1..7) {
                val r = EarTraining.resolve(deg, PitchClass.C, TrainingMode.Major, ChordTypeLevel.Extended)
                assertTrue(ChordLibrary.parse(r.symbol) != null, "unparseable ${r.symbol} (degree $deg)")
            }
        }
    }

    @Test fun `minor extended chords stay inside natural or harmonic minor`() {
        // v at Extended was m9 and the harmonic V was 9: both add F# in A minor.
        val a = PitchClass.A
        val natural = setOf(0, 2, 3, 5, 7, 8, 10).map { PitchClass.of(a.value + it) }.toSet()
        val harmonic = setOf(0, 2, 3, 5, 7, 8, 11).map { PitchClass.of(a.value + it) }.toSet()
        repeat(50) {
            for (deg in 1..7) {
                val r = EarTraining.resolve(deg, a, TrainingMode.Minor, ChordTypeLevel.Extended)
                val (root, q) = ChordLibrary.parse(r.symbol)!!
                assertTrue(q.notesFrom(root).all { it in natural }, "${r.symbol} leaves A natural minor")
            }
        }
        val v = EarTraining.resolve(5, a, TrainingMode.Minor, ChordTypeLevel.Extended)
        assertEquals("Em7", v.symbol)
        assertEquals("v7", v.romanLabel)
        val dom = EarTraining.resolve(5, a, TrainingMode.Minor, ChordTypeLevel.Extended, asDominant = true)
        assertEquals("E7b9", dom.symbol)
        assertEquals("V7b9", dom.romanLabel)
        val (root, q) = ChordLibrary.parse(dom.symbol)!!
        assertTrue(q.notesFrom(root).all { it in harmonic }, "${dom.symbol} leaves A harmonic minor")
    }

    @Test fun `diatonic chords are spelled by the key`() {
        // F major's IV is Bb (not A#); C minor's bIII is Eb, its bVI Ab, its bVII Bb.
        assertEquals("Bb", EarTraining.resolve(4, PitchClass.F, TrainingMode.Major, ChordTypeLevel.Triads).symbol)
        assertEquals("Ebmaj7", EarTraining.resolve(3, PitchClass.C, TrainingMode.Minor, ChordTypeLevel.Sevenths).symbol)
        assertEquals("Abmaj7", EarTraining.resolve(6, PitchClass.C, TrainingMode.Minor, ChordTypeLevel.Sevenths).symbol)
        // Sharp keys keep sharps.
        assertEquals("F#m", EarTraining.resolve(3, PitchClass.D, TrainingMode.Major, ChordTypeLevel.Triads).symbol)
        assertEquals("C#dim", EarTraining.resolve(2, PitchClass.B, TrainingMode.Minor, ChordTypeLevel.Triads).symbol)
        // Every key/mode/degree/level still parses back to the right root.
        for (k in 0 until 12) for (mode in TrainingMode.entries) for (deg in 1..7) for (lvl in ChordTypeLevel.entries) {
            val r = EarTraining.resolve(deg, PitchClass.of(k), mode, lvl)
            val parsed = ChordLibrary.parse(r.symbol)
            assertTrue(parsed != null && parsed.first == r.root, "unparseable or wrong root: ${r.symbol}")
        }
    }

    @Test fun `half-diminished suffix joins and splits around the degree sign`() {
        assertEquals("viiø7", EarTraining.joinRoman("vii°", "ø7"))
        assertEquals("V7", EarTraining.joinRoman("V", "7"))
        assertEquals("ø7", EarTraining.romanSuffix("vii°", "viiø7"))
        assertEquals("7", EarTraining.romanSuffix("V", "V7"))
        assertEquals("", EarTraining.romanSuffix("vii°", "vii°"))
        assertNull(EarTraining.romanSuffix("V", "iv7"))
    }

    @Test fun `drill labels come from the saved symbols`() {
        val p = Progression(TrainingMode.Minor, listOf(1, 2, 5, 1), dominantBars = setOf(2))
        assertEquals("i", EarTraining.romanLabelForQuality(p, 0, "m"))
        assertEquals("i7", EarTraining.romanLabelForQuality(p, 0, "m7"))
        assertEquals("iiø7", EarTraining.romanLabelForQuality(p, 1, "m7b5"))
        assertEquals("V7", EarTraining.romanLabelForQuality(p, 2, "7"))
        val maj = Progression(TrainingMode.Major, listOf(1, 2, 7, 1))
        assertEquals("ii6", EarTraining.romanLabelForQuality(maj, 1, "m6"))
        assertEquals("viiø7", EarTraining.romanLabelForQuality(maj, 2, "m7b5"))
        assertEquals("Imaj9", EarTraining.romanLabelForQuality(maj, 3, "maj9"))
    }

    // ----- progression library -----

    @Test fun `all major progressions resolve to parseable chord symbols`() {
        for (p in EarTraining.MAJOR_PROGRESSIONS) {
            val chords = EarTraining.resolveProgression(p, PitchClass.C, ChordTypeLevel.Sevenths)
            assertEquals(4, chords.size)
            for (c in chords) {
                assertTrue(
                    ChordLibrary.parse(c.symbol) != null,
                    "ChordLibrary couldn't parse '${c.symbol}' from $p"
                )
            }
        }
    }

    @Test fun `all minor progressions resolve to parseable chord symbols`() {
        for (p in EarTraining.MINOR_PROGRESSIONS) {
            val chords = EarTraining.resolveProgression(p, PitchClass.A, ChordTypeLevel.Sevenths)
            for (c in chords) {
                assertTrue(
                    ChordLibrary.parse(c.symbol) != null,
                    "ChordLibrary couldn't parse '${c.symbol}' from $p"
                )
            }
        }
    }

    @Test fun `every degree resolves to a parseable triad`() {
        for (deg in 1..7) {
            val maj = EarTraining.resolve(deg, PitchClass.C, TrainingMode.Major, ChordTypeLevel.Triads)
            assertTrue(ChordLibrary.parse(maj.symbol) != null, "couldn't parse ${maj.symbol}")
            val min = EarTraining.resolve(deg, PitchClass.A, TrainingMode.Minor, ChordTypeLevel.Triads)
            assertTrue(ChordLibrary.parse(min.symbol) != null, "couldn't parse ${min.symbol}")
        }
    }

    @Test fun `randomProgression returns one of the library entries`() {
        val rng = kotlin.random.Random(42)
        val p = EarTraining.randomProgression(TrainingMode.Major, rng)
        assertTrue(p in EarTraining.MAJOR_PROGRESSIONS)
    }

    // ---- Circle of fifths ----

    @Test fun `circle of fifths yields 4 adjacent descending-fifths chords`() {
        val cycle = EarTraining.CIRCLE_OF_FIFTHS
        assertEquals(7, cycle.size)
        // Roots fall by a fifth around the cycle — a PERFECT fifth (+5 semitones up
        // = fifth down) at every step except the single diatonic DIMINISHED fifth
        // into vii° (F→B°, +6), which is what makes that chord diminished.
        var tritones = 0
        for (i in cycle.indices) {
            val next = cycle[(i + 1) % cycle.size]
            val step = ((next.semitone - cycle[i].semitone) % 12 + 12) % 12
            assertTrue(step == 5 || step == 6, "root ${cycle[i].roman}→${next.roman} step $step not a fifth")
            if (step == 6) tritones++
        }
        assertEquals(1, tritones, "diatonic cycle should have exactly one diminished-fifth link")
        val rng = kotlin.random.Random(7)
        repeat(30) {
            val p = EarTraining.randomCircleOfFifths(rng)
            assertEquals(4, p.chords.size)
            // The 4 chords are a contiguous window of the cycle. Identify the start by
            // root semitone (robust to any dom-7 recolouring of a chord's quality).
            val start = cycle.indexOfFirst { it.semitone == p.chords[0].semitone }
            assertTrue(start >= 0)
            var doms = 0
            for (k in 0 until 4) {
                val expected = cycle[(start + k) % cycle.size]
                assertEquals(expected.semitone, p.chords[k].semitone, "window position $k root")
                if (p.chords[k].quality == "7") {
                    doms++
                    // A secondary dominant never sits on the diminished cycle chord and
                    // never on the last window chord (it needs a following target).
                    assertTrue(expected.quality != "dim", "diminished chord domified at $k")
                    assertTrue(k < 3, "last window chord domified (no resolution target)")
                }
            }
            // Every draw features at least one secondary dominant (the drill's promise).
            assertTrue(doms >= 1, "circle-of-fifths draw had no secondary dominant")
        }
    }

    // ---- Interval trainer (#6) ----

    @Test fun `interval trainer offers 13 intervals from unison to octave`() {
        val iv = IntervalTrainer.INTERVALS
        assertEquals(13, iv.size)
        assertEquals((0..12).toList(), iv.map { it.semitones })
        assertEquals("unison", iv.first().longName)
        assertEquals("octave", iv.last().longName)
        // semitones are unique and ascending
        assertEquals(iv.map { it.semitones }.sorted(), iv.map { it.semitones })
    }

    @Test fun `targetMidi goes above for ascending and below for descending`() {
        val tonic = 60
        assertEquals(67, IntervalTrainer.targetMidi(tonic, 7, ascending = true))   // P5 up
        assertEquals(53, IntervalTrainer.targetMidi(tonic, 7, ascending = false))  // P5 down
        assertEquals(tonic, IntervalTrainer.targetMidi(tonic, 0, ascending = true))    // unison
        assertEquals(72, IntervalTrainer.targetMidi(tonic, 12, ascending = true))      // octave up
    }

    @Test fun `diatonic degrees map to the major and natural-minor scale steps`() {
        assertEquals(listOf(0, 2, 4, 5, 7, 9, 11, 12),
            IntervalTrainer.DEGREES.map { IntervalTrainer.degreeSemitones(TrainingMode.Major, it) })
        assertEquals(listOf(0, 2, 3, 5, 7, 8, 10, 12),
            IntervalTrainer.DEGREES.map { IntervalTrainer.degreeSemitones(TrainingMode.Minor, it) })
        assertEquals(listOf("1", "2", "♭3", "4", "5", "♭6", "♭7", "8"),
            IntervalTrainer.DEGREES.map { IntervalTrainer.degreeLabel(TrainingMode.Minor, it) })
        assertEquals("3", IntervalTrainer.degreeLabel(TrainingMode.Major, 3))
    }

    @Test fun `descending diatonic target is the same degree an octave lower`() {
        val M = TrainingMode.Major
        assertEquals(4, IntervalTrainer.diatonicSemitones(M, 3, ascending = true))    // M3 up
        assertEquals(8, IntervalTrainer.diatonicSemitones(M, 3, ascending = false))   // m6 down
        assertEquals(5, IntervalTrainer.diatonicSemitones(M, 5, ascending = false))   // P4 down
        assertEquals(0, IntervalTrainer.diatonicSemitones(M, 1, ascending = false))   // unison
        assertEquals(12, IntervalTrainer.diatonicSemitones(M, 8, ascending = false))  // octave
        // Every diatonic answer is a real interval choice.
        for (mode in TrainingMode.entries) for (d in IntervalTrainer.DEGREES) for (up in listOf(true, false))
            IntervalTrainer.choiceFor(IntervalTrainer.diatonicSemitones(mode, d, up))
    }

    @Test fun `diatonic answer set follows the enabled degrees and direction`() {
        val M = TrainingMode.Major
        assertEquals(listOf(4, 7), IntervalTrainer.diatonicAnswerSet(M, setOf(3, 5), IntervalDirection.Ascending))
        assertEquals(listOf(5, 8), IntervalTrainer.diatonicAnswerSet(M, setOf(3, 5), IntervalDirection.Descending))
        assertEquals(listOf(4, 5, 7, 8), IntervalTrainer.diatonicAnswerSet(M, setOf(3, 5), IntervalDirection.Mixed))
        // All degrees of major, ascending: no m2/m3/TT/m6/m7.
        assertEquals(listOf(0, 2, 4, 5, 7, 9, 11, 12),
            IntervalTrainer.diatonicAnswerSet(M, IntervalTrainer.DEGREES.toSet(), IntervalDirection.Ascending))
    }

    @Test fun `every half step has a box - the scale picks which start on`() {
        assertEquals("1 ♭2 2 ♭3 3 4 ♭5 5 ♭6 6 ♭7 7 8",
            IntervalTrainer.BOX_STEPS.joinToString(" ") { IntervalTrainer.stepLabel(it) })
        assertEquals(setOf(2, 4, 5, 7, 9, 11, 12), IntervalTrainer.scaleSteps(TrainingMode.Major, false))
        assertEquals(setOf(2, 3, 5, 7, 8, 10, 12), IntervalTrainer.scaleSteps(TrainingMode.Minor, false))
        assertEquals(IntervalTrainer.DEFAULT_STEPS, IntervalTrainer.scaleSteps(TrainingMode.Minor, true))
        assertTrue(IntervalTrainer.TRITONE_STEP !in IntervalTrainer.DEFAULT_STEPS)
        assertTrue(IntervalTrainer.HALF_STEP !in IntervalTrainer.DEFAULT_STEPS)
        assertEquals(listOf(1), IntervalTrainer.stepAnswerSet(setOf(1), IntervalDirection.Ascending))
        assertEquals(null, IntervalTrainer.stepMode(1))
        assertEquals(8, IntervalTrainer.stepSemitones(4, ascending = false))   // 3 down = m6
        assertEquals(6, IntervalTrainer.stepSemitones(6, ascending = false))   // tritone either way
        assertEquals(listOf(4, 6, 8), IntervalTrainer.stepAnswerSet(setOf(4, 6), IntervalDirection.Mixed))
        assertEquals(TrainingMode.Minor, IntervalTrainer.stepMode(8))
        assertEquals(TrainingMode.Major, IntervalTrainer.stepMode(9))
        assertEquals(null, IntervalTrainer.stepMode(6))
        // The step draw agrees with the degree draw on each scale's own steps.
        for (mode in TrainingMode.entries) for (d in IntervalTrainer.DEGREES) for (up in listOf(true, false))
            assertEquals(IntervalTrainer.diatonicSemitones(mode, d, up),
                IntervalTrainer.stepSemitones(IntervalTrainer.degreeSemitones(mode, d), up))
    }

    @Test fun `every interval has a reference row in both directions`() {
        for (st in 1..12) for (up in listOf(true, false))
            assertEquals(st, IntervalSongs.refFor(st, up)?.semitones)
    }

    @Test fun `song count is pinned (web verify pins the same number)`() {
        assertEquals(66, (IntervalSongs.ASCENDING + IntervalSongs.DESCENDING).sumOf { it.songs.size })
    }

    @Test fun `every song snippet actually sounds its interval in its direction`() {
        for (r in IntervalSongs.ASCENDING + IntervalSongs.DESCENDING) for (song in r.songs) {
            val notes = IntervalSongs.melodyNotes(song.melody)
            assertTrue(notes.size in 6..12, "${song.title}: enough notes to recognise the tune, not a transcription")
            assertTrue(notes.all { it.eighths > 0 }, "${song.title}: lengths")
            assertTrue(IntervalSongs.melodyContains(song.melody, r.semitones, r.ascending),
                "${song.title} does not contain ${r.interval} ${if (r.ascending) "up" else "down"}")
            // Centred near F#4 so nothing sounds too low or shrill.
            assertTrue(notes.all { it.midi in 54..80 }, "${song.title}: range")
        }
    }

    @Test fun `melody parsing centres the snippet and keeps lengths`() {
        val n = IntervalSongs.melodyNotes("0/2 5/1.5 5/0.5", centerMidi = 66)
        assertEquals(listOf(64, 69, 69), n.map { it.midi })
        assertEquals(listOf(2.0, 1.5, 0.5), n.map { it.eighths })
        assertTrue(IntervalSongs.melodyContains("0/4 12/4 11/2", 11, ascending = true))   // 1st→3rd
        assertFalse(IntervalSongs.melodyContains("0/4 12/4 11/2", 11, ascending = false))
    }

    @Test fun `anchored melody puts the leap on the question's tonic`() {
        assertEquals(listOf(62, 67, 67),
            IntervalSongs.melodyNotesAnchored("0/2 5/1.5 5/0.5", 5, true, 62).map { it.midi })
        assertEquals(listOf(60, 72, 71),
            IntervalSongs.melodyNotesAnchored("0/4 12/4 11/2", 11, true, 60).map { it.midi })
        assertEquals(listOf(48, 60, 59, 55),
            IntervalSongs.melodyNotesAnchored("0/4 12/4 11/2 7/1", 1, false, 60).map { it.midi })
    }

    @Test fun `choiceFor maps semitones to the right interval`() {
        assertEquals("M3", IntervalTrainer.choiceFor(4).shortName)
        assertEquals("TT", IntervalTrainer.choiceFor(6).shortName)
        assertEquals("Unison", IntervalTrainer.choiceFor(0).shortName)
        assertEquals("Octave", IntervalTrainer.choiceFor(12).shortName)
    }

    @Test fun `drawAvoiding never repeats the previous interval while another exists`() {
        val rng = kotlin.random.Random(7)
        var prev: Int? = null
        repeat(500) {
            val st = IntervalTrainer.drawAvoiding(prev, { it }) { rng.nextInt(3) }
            assertTrue(st != prev)
            prev = st
        }
        // A pool of one cannot avoid itself — it must still return, not loop.
        assertEquals(4, IntervalTrainer.drawAvoiding(4, { it }) { 4 })
    }

    @Test fun `randomOtherKey always changes the key and reaches all 11 others`() {
        val rng = kotlin.random.Random(3)
        val seen = mutableSetOf<Int>()
        repeat(500) {
            val k = IntervalTrainer.randomOtherKey(PitchClass.C, rng)
            assertTrue(k != PitchClass.C)
            seen += k.value
        }
        assertEquals(11, seen.size)
    }

    // ---- Mistake-drill progression keys (#drill) ----

    @Test fun `progressionKey round-trips major minor and harmonic-minor`() {
        val cases = listOf(
            Progression(TrainingMode.Major, listOf(1, 5, 6, 4)),
            Progression(TrainingMode.Minor, listOf(1, 6, 3, 7)),
            Progression(TrainingMode.Minor, listOf(1, 4, 5, 1), dominantBars = setOf(2)),
        )
        for (p in cases) {
            val key = EarTraining.progressionKey(p)
            val back = EarTraining.progressionFromKey(key)
            assertEquals(p.mode, back?.mode)
            assertEquals(p.degrees, back?.degrees)
            assertEquals(p.dominantBars, back?.dominantBars)
        }
        assertEquals("maj:1,5,6,4", EarTraining.progressionKey(cases[0]))
        assertEquals("min:1,4,5,1@2", EarTraining.progressionKey(cases[2]))
    }

    // ---- Missed TAKES: the rendition saved when a progression is missed ----

    @Test fun `MissedTake round-trips the key and every bar's pitches`() {
        // A minor i–bVII–bVI–v where the last two bars sit an OCTAVE below the bVII —
        // exactly the case a regenerated drill voicing would silently "fix".
        val take = EarTraining.MissedTake(
            keyPc = 9,
            bars = listOf(
                EarTraining.MissedBar("Am", listOf(57, 60, 64)),
                EarTraining.MissedBar("G", listOf(67, 71, 74)),
                EarTraining.MissedBar("F", listOf(53, 57, 60)),
                EarTraining.MissedBar("Em", listOf(52, 55, 59)),
            ),
        )
        val enc = take.encode()
        assertEquals("9|Am:57.60.64|G:67.71.74|F:53.57.60|Em:52.55.59", enc)
        val back = EarTraining.MissedTake.decode(enc!!)
        assertEquals(take, back)
        // The octave difference survives: bar 2's bVII is an octave above bar 3's bVI root.
        assertEquals(67, back!!.bars[1].midis.first())
        assertEquals(53, back.bars[2].midis.first())
    }

    @Test fun `MissedTake refuses to encode anything a flat store can't read back`() {
        val bars = listOf(EarTraining.MissedBar("Am", listOf(57, 60, 64)))
        // Separator characters of the preference stores, and out-of-range values.
        assertNull(EarTraining.MissedTake(9, listOf(EarTraining.MissedBar("A=m", listOf(57)))).encode())
        assertNull(EarTraining.MissedTake(9, listOf(EarTraining.MissedBar("A;m", listOf(57)))).encode())
        assertNull(EarTraining.MissedTake(9, listOf(EarTraining.MissedBar("A|m", listOf(57)))).encode())
        assertNull(EarTraining.MissedTake(9, listOf(EarTraining.MissedBar("Am", emptyList()))).encode())
        assertNull(EarTraining.MissedTake(12, bars).encode())
        assertNull(EarTraining.MissedTake(9, emptyList()).encode())
        assertNull(EarTraining.MissedTake(9, listOf(EarTraining.MissedBar("Am", listOf(200)))).encode())
    }

    @Test fun `MissedTake decode rejects junk instead of half-reading it`() {
        assertNull(EarTraining.MissedTake.decode(""))
        assertNull(EarTraining.MissedTake.decode("9"))              // key only, no bars
        assertNull(EarTraining.MissedTake.decode("9|Am"))           // bar with no pitches
        assertNull(EarTraining.MissedTake.decode("9|:57.60"))       // pitches with no symbol
        assertNull(EarTraining.MissedTake.decode("13|Am:57"))       // key out of range
        assertNull(EarTraining.MissedTake.decode("x|Am:57"))
        assertNull(EarTraining.MissedTake.decode("|Am:57"))         // empty key
        assertNull(EarTraining.MissedTake.decode("9|Am:"))          // empty pitch list
        assertNull(EarTraining.MissedTake.decode("9|Am:1e1"))       // not an integer token
    }

    @Test fun `natural and harmonic minor with same degrees get distinct keys`() {
        val natural = Progression(TrainingMode.Minor, listOf(1, 4, 5, 1))
        val harmonic = Progression(TrainingMode.Minor, listOf(1, 4, 5, 1), dominantBars = setOf(2))
        assertTrue(EarTraining.progressionKey(natural) != EarTraining.progressionKey(harmonic))
    }

    @Test fun `progressionFromKey rejects malformed keys`() {
        assertEquals(null, EarTraining.progressionFromKey("maj:1,5,6"))     // only 3 degrees
        assertEquals(null, EarTraining.progressionFromKey("maj:1,5,6,8"))   // degree out of range
        assertEquals(null, EarTraining.progressionFromKey("xyz:1,5,6,4"))   // bad prefix
    }

    // ---- Major/minor-ambiguous Roman labels (challenge answer disambiguation) ----

    @Test fun `only the dominant V family reads the same in major and minor`() {
        // Every label the harmonic-minor dominant can print, at every chord level.
        for (r in listOf("V", "V7", "V9", "V6", "V11", "V13")) {
            assertTrue(EarTraining.romanIsModeAmbiguous(r), "$r should be ambiguous")
        }
        // Every other degree of both rows is separated by case or an accidental.
        val unambiguous = (EarTraining.MAJOR_DEGREES.values.map { it.roman } +
            EarTraining.MINOR_DEGREES.values.map { it.roman }).filter { it != "V" }
        for (r in unambiguous) {
            assertTrue(!EarTraining.romanIsModeAmbiguous(r), "$r should not be ambiguous")
        }
        // Near-misses that start with V but are a different numeral.
        for (r in listOf("VI7", "vi", "v7", "bVII", "bVI", "")) {
            assertTrue(!EarTraining.romanIsModeAmbiguous(r), "$r should not be ambiguous")
        }
    }

    @Test fun `both readings of an ambiguous Roman are tagged`() {
        // Tagging only the minor one left "✘ V7" looking self-explanatory next to a
        // guess reading "V7 (minor)" — the pair has to say which is which.
        assertEquals("(minor)", EarTraining.romanModeTag(minorReading = true))
        assertEquals("(major)", EarTraining.romanModeTag(minorReading = false))
    }

    @Test fun `harmonic-minor dominant and major V print the same bare label`() {
        val minorV7 = EarTraining.resolve(5, PitchClass.A, TrainingMode.Minor, ChordTypeLevel.Sevenths, asDominant = true)
        val majorV7 = EarTraining.resolve(5, PitchClass.C, TrainingMode.Major, ChordTypeLevel.Sevenths)
        assertEquals("V7", minorV7.romanLabel)
        assertEquals("V7", majorV7.romanLabel)   // identical — hence the "(minor)" marker
        assertEquals("E7", minorV7.symbol)
        assertEquals("G7", majorV7.symbol)       // ...but different chords entirely
    }

    // ----- 3rd-vs-6th discrimination drill -----

    @Test fun `every 3rd-vs-6th primary entry contains degree 3`() {
        for (mode in TrainingMode.entries) {
            val pool = EarTraining.thirdSixthPrimaryPool(mode)
            assertTrue(pool.isNotEmpty(), "$mode primary pool is empty")
            for (p in pool) {
                assertEquals(mode, p.mode)
                assertTrue(3 in p.degrees, "$mode ${p.degrees} has no degree 3")
            }
        }
    }

    @Test fun `every 3rd-vs-6th contrast entry makes a 1-6 move and has no degree 3`() {
        for (mode in TrainingMode.entries) {
            val pool = EarTraining.thirdSixthContrastPool(mode)
            assertTrue(pool.isNotEmpty(), "$mode contrast pool is empty")
            for (p in pool) {
                assertEquals(mode, p.mode)
                assertTrue(3 !in p.degrees, "$mode ${p.degrees} should not contain degree 3")
                assertTrue(EarTraining.hasOneSixStep(p.degrees), "$mode ${p.degrees} has no 1↔6 step")
            }
        }
    }

    @Test fun `the 1-6 step counts the loop wrap from the last bar back to the first`() {
        assertTrue(EarTraining.hasOneSixStep(listOf(1, 6, 4, 5)))        // interior 1→6
        assertTrue(EarTraining.hasOneSixStep(listOf(6, 1, 4, 5)))        // interior 6→1
        assertTrue(EarTraining.hasOneSixStep(listOf(1, 2, 5, 6)))        // wrap 6→1 (I-ii-V-vi)
        assertTrue(EarTraining.hasOneSixStep(listOf(6, 2, 5, 1)))        // wrap 1→6 (vi-ii-V-I)
        assertTrue(!EarTraining.hasOneSixStep(listOf(1, 5, 6, 4)))       // 1 and 6 never adjacent
        assertTrue(!EarTraining.hasOneSixStep(listOf(1, 4, 6, 5)))
    }

    @Test fun `the drill entries put degree 3 and degree 6 on adjacent bars`() {
        // The whole point of the hand-written pool: the two confusable chords are
        // compared back-to-back inside one hearing, not across separate questions.
        for (p in EarTraining.THIRD_SIXTH_DRILL_PROGRESSIONS) {
            val adjacent = p.degrees.indices.any { i ->
                val a = p.degrees[i]
                val b = p.degrees[(i + 1) % p.degrees.size]
                (a == 3 && b == 6) || (a == 6 && b == 3)
            }
            assertTrue(adjacent, "${p.mode} ${p.degrees} has no adjacent 3↔6 pair")
        }
        // Both modes are drilled (iii↔vi and bIII↔bVI).
        assertTrue(EarTraining.THIRD_SIXTH_DRILL_PROGRESSIONS.any { it.mode == TrainingMode.Major })
        assertTrue(EarTraining.THIRD_SIXTH_DRILL_PROGRESSIONS.any { it.mode == TrainingMode.Minor })
    }

    @Test fun `3rd-vs-6th pools are deduped and disjoint`() {
        for (mode in TrainingMode.entries) {
            val primary = EarTraining.thirdSixthPrimaryPool(mode)
            val contrast = EarTraining.thirdSixthContrastPool(mode)
            val key = { p: Progression -> "${p.degrees.joinToString(",")}|${p.dominantBars.sorted()}" }
            assertEquals(primary.size, primary.map(key).toSet().size, "$mode primary has duplicates")
            assertEquals(contrast.size, contrast.map(key).toSet().size, "$mode contrast has duplicates")
            // Degree 3 present vs absent — the two pools can never overlap.
            assertTrue(primary.map(key).toSet().intersect(contrast.map(key).toSet()).isEmpty())
        }
    }

    @Test fun `turning harmonic minor off drops its entries from both 3rd-vs-6th pools`() {
        val onP = EarTraining.thirdSixthPrimaryPool(TrainingMode.Minor, includeHarmonicMinor = true)
        val offP = EarTraining.thirdSixthPrimaryPool(TrainingMode.Minor, includeHarmonicMinor = false)
        assertTrue(onP.any { it.dominantBars.isNotEmpty() }, "harmonic entries missing when the toggle is on")
        assertTrue(offP.none { it.dominantBars.isNotEmpty() }, "harmonic entries survived the toggle")
        assertTrue(offP.size < onP.size)
        val onC = EarTraining.thirdSixthContrastPool(TrainingMode.Minor, includeHarmonicMinor = true)
        val offC = EarTraining.thirdSixthContrastPool(TrainingMode.Minor, includeHarmonicMinor = false)
        assertTrue(onC.any { it.dominantBars.isNotEmpty() })
        assertTrue(offC.none { it.dominantBars.isNotEmpty() })
    }

    @Test fun `the 3rd-vs-6th draw mixes in roughly 30 percent contrast foils`() {
        for (mode in TrainingMode.entries) {
            val rng = kotlin.random.Random(20260818)
            val contrastKeys = EarTraining.thirdSixthContrastPool(mode)
                .map { it.degrees.joinToString(",") + "|" + it.dominantBars.sorted() }.toSet()
            val n = 4000
            var foils = 0
            repeat(n) {
                val p = EarTraining.randomProgression(mode, rng, ProgFocus.ThirdVsSixth)
                val k = p.degrees.joinToString(",") + "|" + p.dominantBars.sorted()
                // Every draw is one of the two pools, nothing else.
                assertTrue(3 in p.degrees || k in contrastKeys, "$mode ${p.degrees} is in neither pool")
                if (3 !in p.degrees) foils++
            }
            val share = foils.toDouble() / n
            assertTrue(share > 0.26 && share < 0.34, "$mode contrast share was $share, expected ~0.30")
        }
    }

    @Test fun `the I-iii drill is unaffected by the new focus enum`() {
        val rng = kotlin.random.Random(7)
        repeat(200) {
            val p = EarTraining.randomProgression(TrainingMode.Minor, rng, ProgFocus.Iiii)
            assertEquals(TrainingMode.Major, p.mode)      // the drill is major-only
            assertEquals(listOf(1, 3), p.degrees.take(2)) // and always opens I–iii
        }
    }

    @Test fun `no 3rd-vs-6th pool is degenerate in any mode or toggle combination`() {
        // The library alone gave the minor CONTRAST pool exactly one entry once harmonic
        // minor was off, so 30 % of questions were the same progression over and over.
        // Every combination must stay varied enough to be a drill.
        for (mode in TrainingMode.entries) {
            for (hm in listOf(true, false)) {
                val primary = EarTraining.thirdSixthPrimaryPool(mode, hm)
                val contrast = EarTraining.thirdSixthContrastPool(mode, hm)
                assertTrue(primary.size >= 6, "$mode hm=$hm primary pool only has ${primary.size}")
                assertTrue(contrast.size >= 4, "$mode hm=$hm contrast pool only has ${contrast.size}")
            }
        }
    }

    @Test fun `every contrast drill entry is a 1-6 move with no degree 3`() {
        for (p in EarTraining.THIRD_SIXTH_CONTRAST_DRILL) {
            assertTrue(EarTraining.hasOneSixStep(p.degrees), "${p.mode} ${p.degrees} has no 1↔6 step")
            assertTrue(3 !in p.degrees, "${p.mode} ${p.degrees} is a foil, so it must not contain degree 3")
            assertTrue(p.dominantBars.isEmpty(), "${p.mode} ${p.degrees} — drill foils use the natural mode")
        }
        assertTrue(EarTraining.THIRD_SIXTH_CONTRAST_DRILL.any { it.mode == TrainingMode.Major })
        assertTrue(EarTraining.THIRD_SIXTH_CONTRAST_DRILL.any { it.mode == TrainingMode.Minor })
    }

    // ---- relative-tonic reading (a "no tonic" progression that resolves in the other key) ----

    @Test fun `IV-V-iii-vi resolves in the relative minor as bVI-bVII-v-i`() {
        // The Royal Road: no I of its own, but it lands on vi, which IS the relative
        // minor's tonic. Flagging it "no tonic" was wrong — it resolves perfectly.
        val royalRoad = Progression(TrainingMode.Major, listOf(4, 5, 3, 6))
        assertTrue(EarTraining.progressionLacksTonic(royalRoad))
        assertEquals(TrainingMode.Minor, EarTraining.progressionRelativeTonicMode(royalRoad))
        assertEquals(4, EarTraining.progressionRelativeTonicBar(royalRoad))
        // Bar 4, not bar 1 — so the banner has something to say about it.
        assertFalse(EarTraining.progressionHomeIsObvious(royalRoad))
        assertEquals("bVI  –  bVII  –  v  –  i", EarTraining.relativeRomanLineFor(royalRoad))
    }

    @Test fun `vi-V-IV-V OPENS on the relative tonic - so nothing is flagged`() {
        // Nadav: "the progression which has 6 5 4 5 indicates it's without a tonic where in
        // fact it does have the minor 1" — vi IS the relative minor's i, and it is bar 1.
        // "If it is the first one, don't indicate a thing": the progression starts at home,
        // so it gets NO banner and NO marker, exactly like one with its own I.
        val hanging = Progression(TrainingMode.Major, listOf(6, 5, 4, 5))
        assertTrue(EarTraining.progressionLacksTonic(hanging))
        assertEquals(TrainingMode.Minor, EarTraining.progressionRelativeTonicMode(hanging))
        assertEquals(1, EarTraining.progressionRelativeTonicBar(hanging))
        assertTrue(EarTraining.progressionHomeIsObvious(hanging))
        assertEquals("i  –  bVII  –  bVI  –  bVII", EarTraining.relativeRomanLineFor(hanging))
    }

    @Test fun `a progression with its own I is never flagged`() {
        for (p in EarTraining.MAJOR_PROGRESSIONS + EarTraining.MINOR_PROGRESSIONS) {
            if (!EarTraining.progressionLacksTonic(p)) {
                assertTrue(EarTraining.progressionHomeIsObvious(p), EarTraining.romanLineFor(p))
            }
        }
    }

    // ---- answers named from the relative tonic when bar 1 IS that tonic ----

    @Test fun `a major progression opening on vi7 is answered in minor numerals`() {
        // Nadav: "if the chord should've been bIIImaj7 don't show Imaj7" — bar 1 is heard as i7.
        val p = Progression(TrainingMode.Major, listOf(6, 4, 1, 5))
        assertEquals(TrainingMode.Minor, EarTraining.openingRelativeMode(p))
        assertEquals("i7", EarTraining.openingRelativeLabel(p, 0, "vi7"))
        assertEquals("bVImaj7", EarTraining.openingRelativeLabel(p, 1, "IVmaj7"))
        assertEquals("bIIImaj7", EarTraining.openingRelativeLabel(p, 2, "Imaj7"))
        assertEquals("bVII7", EarTraining.openingRelativeLabel(p, 3, "V7"))
        assertEquals("bIII", EarTraining.openingRelativeLabel(p, 2, "I"))
    }

    @Test fun `a minor progression opening on bIII is answered in major numerals`() {
        val p = Progression(TrainingMode.Minor, listOf(3, 2, 5, 1), dominantBars = setOf(2))
        assertEquals(TrainingMode.Major, EarTraining.openingRelativeMode(p))
        assertEquals("Imaj7", EarTraining.openingRelativeLabel(p, 0, "bIIImaj7"))
        assertEquals("viiø7", EarTraining.openingRelativeLabel(p, 1, "iiø7"))
        assertEquals("III7", EarTraining.openingRelativeLabel(p, 2, "V7"))   // harmonic dominant
        assertEquals("vi7", EarTraining.openingRelativeLabel(p, 3, "i7"))
    }

    @Test fun `a progression opening anywhere else keeps its own numerals`() {
        val p = Progression(TrainingMode.Major, listOf(1, 6, 4, 5))
        assertNull(EarTraining.openingRelativeMode(p))
        assertEquals("vi7", EarTraining.openingRelativeLabel(p, 1, "vi7"))
    }

    // ---- circle-of-fifths runs ----

    @Test fun `ii-V-I is a falling-fifths run of three`() {
        // C major vi ii V I: A D G C — every step a 4th up.
        val r = EarTraining.circleRun(listOf(9, 2, 7, 0))!!
        assertTrue(r.fallingFifths)
        assertEquals(4, r.length)
        assertEquals(listOf(0, 1, 2, 3), r.bars(4))
        val iiVI = EarTraining.circleRun(listOf(0, 2, 7, 0))!!   // I ii V I
        assertEquals(listOf(1, 2, 3), iiVI.bars(4))
    }

    @Test fun `circle runs wrap across the loop and read both directions`() {
        // I IV iii V: G→C wraps (V→I→IV) — falling fifths across the bar line.
        val wrap = EarTraining.circleRun(listOf(0, 5, 4, 7))!!
        assertEquals(listOf(3, 0, 1), wrap.bars(4))
        // I V ii vi: C G D A — rising fifths.
        val up = EarTraining.circleRun(listOf(0, 7, 2, 9))!!
        assertFalse(up.fallingFifths)
        assertEquals(4, up.length)
    }

    @Test fun `no circle run in I-vi-IV-V or with only two linked chords`() {
        assertNull(EarTraining.circleRun(listOf(0, 9, 5, 7)))
        assertNull(EarTraining.circleRun(listOf(0, 5, 0, 5)))      // back and forth, not a chain
        // IV vii° iii vi: the IV→vii° tritone is not a perfect 5th, so the run is vii°–iii–vi only.
        assertEquals(listOf(1, 2, 3), EarTraining.circleRun(listOf(5, 11, 4, 9))!!.bars(4))
    }

    @Test fun `only a progression holding neither tonic is truly tonic-less`() {
        // ii-V-IV-V has no I and no vi, so neither reading gives it a home.
        val none = Progression(TrainingMode.Major, listOf(2, 5, 4, 5))
        assertTrue(EarTraining.progressionLacksTonic(none))
        assertNull(EarTraining.progressionRelativeTonicMode(none))
        assertEquals(0, EarTraining.progressionRelativeTonicBar(none))
        assertFalse(EarTraining.progressionHomeIsObvious(none))
        assertEquals("", EarTraining.relativeRomanLineFor(none))
    }

    @Test fun `a progression with its own tonic has no relative reading`() {
        for (p in EarTraining.MAJOR_PROGRESSIONS + EarTraining.MINOR_PROGRESSIONS) {
            if (!EarTraining.progressionLacksTonic(p)) {
                assertNull(EarTraining.progressionRelativeTonicMode(p),
                    "${EarTraining.romanLineFor(p)} already has a tonic")
            }
        }
    }

    @Test fun `the relative reading keeps the same chord roots, only renumbered`() {
        val royalRoad = Progression(TrainingMode.Major, listOf(4, 5, 3, 6))
        val rel = EarTraining.progressionInRelativeKey(royalRoad)!!
        // C major and A minor are the same seven chords: F G Em Am either way.
        val cMajor = royalRoad.degrees.map { EarTraining.degreeRoot(PitchClass.C, it, TrainingMode.Major) }
        val aMinor = rel.degrees.map { EarTraining.degreeRoot(PitchClass.A, it, TrainingMode.Minor) }
        assertEquals(cMajor, aMinor)
    }

    @Test fun `a minor progression ending on bIII reads in the relative major`() {
        val p = Progression(TrainingMode.Minor, listOf(4, 5, 6, 3))
        assertEquals(TrainingMode.Major, EarTraining.progressionRelativeTonicMode(p))
        assertEquals("ii  –  iii  –  IV  –  I", EarTraining.relativeRomanLineFor(p))
    }
    // ----- "Mix all" keeps the harmonic-minor dominant -----

    @Test fun `mix-all resolution plays dominant bars as a major V`() {
        val p = Progression(TrainingMode.Minor, listOf(1, 4, 5, 1), dominantBars = setOf(2))
        val rng = kotlin.random.Random(7)
        repeat(200) {
            val bars = EarTraining.resolveProgressionMixed(p, PitchClass.A, rng)
            val (root, q) = ChordLibrary.parse(bars[2].symbol)!!
            assertEquals(PitchClass.E, root)
            // Major third (G#) present: never the natural-minor v.
            assertTrue(4 in q.intervals.map { it.semitones }, "bar 3 was ${bars[2].symbol}")
            assertTrue(bars[2].romanLabel.startsWith("V"), bars[2].romanLabel)
        }
    }

    // ---- Interval misses (pinned in chorect-web test/verify/intervals.ts) ----

    private val sampleMisses = listOf(
        IntervalMiss(4, false, 5, 62, 1000L), IntervalMiss(4, false, 5, 57, 2000L),
        IntervalMiss(4, false, 3, 60, 3000L), IntervalMiss(7, true, 5, 64, 4000L),
        IntervalMiss(3, false, 4, 61, 5000L), IntervalMiss(3, true, 4, 61, 6000L),
    )

    @Test fun `interval misses round-trip and skip junk rows`() {
        val raw = IntervalMisses.encode(sampleMisses)
        assertEquals("4,0,5,62,1000;4,0,5,57,2000;4,0,3,60,3000;7,1,5,64,4000;3,0,4,61,5000;3,1,4,61,6000", raw)
        assertEquals(sampleMisses, IntervalMisses.decode(raw))
        assertEquals(listOf(IntervalMiss(2, true, 1, 60, 7L)), IntervalMisses.decode("x;13,1,2,60,1;2,1,1,60,7;2,2,1,60,1;"))
    }

    @Test fun `interval miss stats are most-missed first with the top wrong pick`() {
        val s = IntervalMisses.stats(sampleMisses)
        assertEquals(listOf(IntervalMissStat(4, false, 3, 5, 2), IntervalMissStat(3, true, 1, 4, 1),
            IntervalMissStat(3, false, 1, 4, 1), IntervalMissStat(7, true, 1, 5, 1)), s)
    }

    @Test fun `only-my-misses draw is weighted by miss count`() {
        val s = IntervalMisses.stats(sampleMisses)   // counts 3,1,1,1
        val pick = { r: Double -> IntervalMisses.weightedPick(s, r)!!.let { "${it.asked}${if (it.ascending) "u" else "d"}" } }
        assertEquals(listOf("4d", "4d", "3u", "3d", "7u"), listOf(0.0, 0.49, 0.5, 0.7, 0.99).map(pick))
        assertEquals(null, IntervalMisses.weightedPick(emptyList(), 0.3))
    }

    @Test fun `interval misses keep only the newest`() {
        var list = emptyList<IntervalMiss>()
        for (i in 0 until IntervalMisses.MAX_KEPT + 3) list = IntervalMisses.append(list, IntervalMiss(1, true, 2, 60, i.toLong()))
        assertEquals(IntervalMisses.MAX_KEPT, list.size)
        assertEquals(3L, list.first().dateMillis)
    }
}
