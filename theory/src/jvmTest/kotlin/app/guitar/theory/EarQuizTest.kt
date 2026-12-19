package app.guitar.theory

import org.junit.jupiter.api.Tag
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * A [Random] that replays a script: nextInt(until) / nextBoolean() / nextDouble() each pop
 * their own queue (and fail loudly when a draw is not scripted or out of range), so a
 * test pins exactly which draws a function makes and in what order.
 */
class ScriptedRandom(
    ints: List<Int> = emptyList(),
    bools: List<Boolean> = emptyList(),
    doubles: List<Double> = emptyList(),
) : Random() {
    private val ints = ArrayDeque(ints)
    private val bools = ArrayDeque(bools)
    private val doubles = ArrayDeque(doubles)
    val intBounds = ArrayList<Int>()
    override fun nextBits(bitCount: Int): Int = error("unscripted nextBits")
    override fun nextInt(until: Int): Int {
        intBounds.add(until)
        val v = ints.removeFirstOrNull() ?: error("unscripted nextInt($until)")
        require(v in 0 until until) { "scripted $v out of 0 until $until" }
        return v
    }
    override fun nextBoolean(): Boolean = bools.removeFirstOrNull() ?: error("unscripted nextBoolean")
    override fun nextDouble(): Double = doubles.removeFirstOrNull() ?: error("unscripted nextDouble")
    fun exhausted() = ints.isEmpty() && bools.isEmpty() && doubles.isEmpty()
}

/** Pure ear-training quiz logic (review G1): grading, drawing, misses, drills. */
@Tag("ear")
class EarQuizTest {

    private val major = Progression(TrainingMode.Major, listOf(1, 4, 5, 1))
    private val minorDom = Progression(TrainingMode.Minor, listOf(1, 4, 5, 1), dominantBars = setOf(2))
    private val c = PitchClass.of(0)
    private val a = PitchClass.of(9)

    private fun grader(
        prog: Progression?, level: ChordTypeLevel, deg: List<Int?>, ext: List<String?> = List(4) { null },
        dom: List<Boolean> = List(4) { false }, mixAll: Boolean = false,
    ): EarQuiz.BarGrader {
        val mode = prog?.mode ?: TrainingMode.Major
        val resolved = prog?.let { EarTraining.resolveProgression(it, if (mode == TrainingMode.Major) c else a, level) } ?: emptyList()
        return EarQuiz.BarGrader(prog, mode, resolved, EarQuiz.needsExt(mixAll, level), deg, ext, dom)
    }

    // ---- grading ----

    @Test fun `needsExt and combinedMode follow level and mix`() {
        assertFalse(EarQuiz.needsExt(false, ChordTypeLevel.Triads))
        assertTrue(EarQuiz.needsExt(true, ChordTypeLevel.Triads))
        assertTrue(EarQuiz.needsExt(false, ChordTypeLevel.Sevenths))
        assertTrue(EarQuiz.combinedMode(false, ChordTypeLevel.Sevenths))
        assertFalse(EarQuiz.combinedMode(true, ChordTypeLevel.Sevenths))
        assertFalse(EarQuiz.combinedMode(false, ChordTypeLevel.Extended))
    }

    @Test fun `triad bars grade on degree alone`() {
        val g = grader(major, ChordTypeLevel.Triads, listOf(1, 4, 6, null))
        assertEquals(true, g.barCorrect(0))
        assertEquals(true, g.barCorrect(1))
        assertEquals(false, g.barCorrect(2))
        assertNull(g.barCorrect(3))
        assertNull(g.barCorrect(4))   // out of range
        assertFalse(g.allAnswered())
        // skip = credit: bars 0,1 right + bar 3 unanswered; bar 2 wrong.
        assertEquals(3, g.skipCreditCount())
        assertNull(g.autoMarkCount())
    }

    @Test fun `seventh bars need the right extension before they count`() {
        val noExt = grader(major, ChordTypeLevel.Sevenths, listOf(1, 4, 5, 1))
        assertNull(noExt.barCorrect(0), "extension missing = not answered")
        val good = grader(major, ChordTypeLevel.Sevenths, listOf(1, 4, 5, 1), listOf("maj7", "maj7", "7", "maj7"))
        assertEquals(listOf("maj7", "maj7", "7", "maj7"), (0..3).map { good.correctExtLabel(it) })
        assertTrue(good.allAnswered())
        assertEquals(4, good.autoMarkCount())
        val badExt = grader(major, ChordTypeLevel.Sevenths, listOf(1, 4, 5, 1), listOf("maj7", "7", "7", "maj7"))
        assertEquals(false, badExt.barCorrect(1))
        assertEquals(3, badExt.autoMarkCount())
        assertEquals(3, badExt.skipCreditCount())
    }

    @Test fun `harmonic dominant bar needs the V7 key, natural v must not use it`() {
        val asDominant = grader(minorDom, ChordTypeLevel.Triads, listOf(1, 4, 5, 1), dom = listOf(false, false, true, false))
        assertTrue(EarQuiz.barIsDominant(minorDom, TrainingMode.Minor, 2))
        assertEquals(true, asDominant.barCorrect(2))
        val asNatural = grader(minorDom, ChordTypeLevel.Triads, listOf(1, 4, 5, 1))
        assertEquals(false, asNatural.barCorrect(2), "degree right but plain v chosen")
        val natural = Progression(TrainingMode.Minor, listOf(1, 4, 5, 1))
        val wrongDom = grader(natural, ChordTypeLevel.Triads, listOf(1, 4, 5, 1), dom = listOf(false, false, true, false))
        assertEquals(false, wrongDom.barCorrect(2), "V7 key on a natural v bar")
        // The dominant bar's extension strips the V: "7" at the 7ths level.
        val r = EarTraining.resolveProgression(minorDom, a, ChordTypeLevel.Sevenths)
        assertEquals("7", EarQuiz.correctExtLabel(minorDom, TrainingMode.Minor, r, 2))
    }

    @Test fun `no progression grades nothing`() {
        val g = grader(null, ChordTypeLevel.Triads, listOf(1, 1, 1, 1))
        assertNull(g.barCorrect(0)); assertFalse(g.allAnswered())
        assertNull(g.skipCreditCount()); assertNull(g.autoMarkCount())
        assertEquals("", EarQuiz.correctExtLabel(null, TrainingMode.Major, emptyList(), 0))
    }

    @Test fun `score excludes questions sent to the drill list`() {
        val answers = listOf(true, false, true, null, true)
        assertEquals(3, EarQuiz.score(answers, emptySet()))
        assertEquals(2, EarQuiz.score(answers, setOf(2, 1)))
    }

    @Test fun `a miss is recorded once, on a wrong diatonic question in range`() {
        val answers = listOf(true, false, null)
        assertTrue(EarQuiz.shouldRecordMiss(false, 1, 10, emptySet(), answers))
        assertFalse(EarQuiz.shouldRecordMiss(false, 1, 10, setOf(1), answers), "already recorded")
        assertFalse(EarQuiz.shouldRecordMiss(true, 1, 10, emptySet(), answers), "special progressions never")
        assertFalse(EarQuiz.shouldRecordMiss(false, 0, 10, emptySet(), answers), "right answer")
        assertFalse(EarQuiz.shouldRecordMiss(false, 2, 10, emptySet(), answers), "not finalized")
        assertFalse(EarQuiz.shouldRecordMiss(false, 10, 10, emptySet(), answers), "score screen")
        assertTrue(EarQuiz.canMarkWrong(false, true, 0, 10, emptySet()))
        assertFalse(EarQuiz.canMarkWrong(false, false, 0, 10, emptySet()))
        assertFalse(EarQuiz.canMarkWrong(false, true, 0, 10, setOf(0)))
        assertFalse(EarQuiz.canMarkWrong(true, true, 0, 10, emptySet()))
    }

    // ---- options + keyboard ----

    @Test fun `extension options per level`() {
        assertEquals(emptyList(), EarQuiz.extOptions(TrainingMode.Major, ChordTypeLevel.Triads, false, false))
        val sev = EarQuiz.extOptions(TrainingMode.Major, ChordTypeLevel.Sevenths, false, false)
        assertEquals(sev.sorted(), sev); assertEquals(sev.distinct(), sev)
        assertTrue("maj7" in sev && "7" in sev && "" !in sev)
        val mix = EarQuiz.extOptions(TrainingMode.Major, ChordTypeLevel.Triads, true, false)
        assertEquals("", mix.first(), "mix offers the triad answer")
        assertTrue(mix.containsAll(sev))
        val ext = EarQuiz.extOptions(TrainingMode.Minor, ChordTypeLevel.Extended, false, true)
        assertTrue("7b9" in ext, "harmonic dominant's suffix joins when in play")
        assertFalse("7b9" in EarQuiz.extOptions(TrainingMode.Minor, ChordTypeLevel.Extended, false, false))
    }

    @Test fun `per-degree extension options`() {
        assertEquals(listOf("6", "add9", "maj9", "maj7#11", "maj13"),
            EarQuiz.extOptionsForDegree(4, TrainingMode.Major, ChordTypeLevel.Extended, false, false))
        val minorFive = EarQuiz.majorRelativeOf(5)
        assertEquals(listOf("7", "7b9"),
            EarQuiz.extOptionsForDegree(minorFive, TrainingMode.Minor, ChordTypeLevel.Extended, false, true))
        // Not Extended: the full option row.
        assertEquals(EarQuiz.extOptions(TrainingMode.Major, ChordTypeLevel.Sevenths, false, false),
            EarQuiz.extOptionsForDegree(4, TrainingMode.Major, ChordTypeLevel.Sevenths, false, false))
    }

    private fun EarQuiz.majorRelativeOf(minorDegree: Int) = EarTraining.majorRelativeDegree(minorDegree, TrainingMode.Minor)

    @Test fun `keyboard rows map to the relative major and show 7ths in combined mode`() {
        val maj = EarQuiz.keyboardKeys(minor = false, combined = false)
        assertEquals((1..7).toList(), maj.map { it.first })
        assertEquals(listOf("I", "ii", "iii", "IV", "V", "vi", "vii°"), maj.map { it.second })
        val min = EarQuiz.keyboardKeys(minor = true, combined = false)
        assertEquals(6, min[0].first, "minor i is the relative major's vi")
        assertEquals("i", min[0].second)
        val comb = EarQuiz.keyboardKeys(minor = false, combined = true)
        assertEquals("V7", comb[4].second)
    }

    @Test fun `keyboard answers store degree, extension and label per mode`() {
        val triad = EarQuiz.keyboardAnswer(5, "V", "ignored", false, TrainingMode.Major, combined = false, needsExt = false)
        assertEquals(EarQuiz.KeyboardAnswer(5, null, "V"), triad)
        val comb = EarQuiz.keyboardAnswer(5, "V7", null, false, TrainingMode.Major, combined = true, needsExt = true)
        assertEquals(EarQuiz.KeyboardAnswer(5, "7", "V7"), comb)
        val ext = EarQuiz.keyboardAnswer(2, "ii", "9", false, TrainingMode.Major, combined = false, needsExt = true)
        assertEquals(5, EarTraining.degreeFromMajorRelative(3, TrainingMode.Minor))
        assertEquals("9", ext.ext); assertEquals(EarTraining.joinRoman("ii", "9"), ext.label)
        // Minor key: relative-major 3 is minor degree 5; the dominant key stores the major V's 7.
        val dom = EarQuiz.keyboardAnswer(3, "V7", null, true, TrainingMode.Minor, combined = true, needsExt = true)
        assertEquals(5, dom.degree); assertEquals("7", dom.ext)
    }

    // ---- drawing ----

    @Test fun `fresh question mode honors flags and the iii drill draws nothing`() {
        assertEquals(listOf(TrainingMode.Major), EarQuiz.questionModes(false, false))
        val r = ScriptedRandom(ints = listOf(1))
        assertEquals(TrainingMode.Minor, EarQuiz.freshQuestionMode(true, true, false, r))
        assertEquals(listOf(2), r.intBounds)
        val none = ScriptedRandom()
        assertEquals(TrainingMode.Major, EarQuiz.freshQuestionMode(true, true, true, none))
        assertEquals(PitchClass.of(4), EarQuiz.questionKey(PitchClass.of(4), none))
        assertTrue(none.intBounds.isEmpty())
        assertEquals(PitchClass.of(7), EarQuiz.questionKey(null, ScriptedRandom(ints = listOf(7))))
    }

    @Test fun `drill-list draw is weighted, skips bad entries and avoids the last one`() {
        val p1 = Progression(TrainingMode.Major, listOf(1, 4, 5, 1))
        val p2 = Progression(TrainingMode.Major, listOf(1, 6, 4, 5))
        val k1 = EarTraining.progressionKey(p1); val k2 = EarTraining.progressionKey(p2)
        val pool = listOf("garbage" to 5, k1 to 1, k2 to 3, "x" to 0)
        // total weight 4 (garbage dropped): r = 0 -> k1, r = 1..3 -> k2.
        assertEquals(k1, EarQuiz.pickDrillProgression(pool, null, ScriptedRandom(ints = listOf(0)))?.first)
        val r = ScriptedRandom(ints = listOf(3))
        val picked = EarQuiz.pickDrillProgression(pool, null, r)
        assertEquals(k2, picked?.first); assertEquals(p2, picked?.second)
        assertEquals(listOf(4), r.intBounds)
        // Avoid the last asked: only k2 left, weight 3.
        val r2 = ScriptedRandom(ints = listOf(0))
        assertEquals(k2, EarQuiz.pickDrillProgression(pool, k1, r2)?.first)
        assertEquals(listOf(3), r2.intBounds)
        // A one-entry pool may repeat.
        assertEquals(k1, EarQuiz.pickDrillProgression(listOf(k1 to 2), k1, ScriptedRandom(ints = listOf(1)))?.first)
        assertNull(EarQuiz.pickDrillProgression(listOf("garbage" to 1), null, ScriptedRandom()))
    }

    // ---- misses: exact rendition + drill replay ----

    @Test fun `a missed take keeps the key and the exact pitches heard`() {
        val heard = listOf(listOf(48, 52, 55, 60), listOf(53, 57, 60), null, listOf(36, 43, 52, 60, 64))
        val take = EarQuiz.missedTake(2, listOf("D", "G", "A7", "D"), heard)
        assertNotNull(take)
        assertEquals(2, take.keyPc)
        assertEquals(heard[0], take.bars[0].midis, "octaves as heard, not regenerated")
        assertEquals(heard[3], take.bars[3].midis)
        assertEquals(listOf(61, 65, 68, 71), take.bars[2].midis, "no shape: block tones from 52 + root")
        // It survives storage verbatim.
        assertEquals(take, EarTraining.MissedTake.decode(take.encode()!!))
        assertNull(EarQuiz.missedTake(0, listOf("C", "Xyz"), listOf(listOf(60), null)), "unvoiceable bar")
    }

    @Test fun `the drill replays a stored take verbatim`() {
        val prog = major
        val take = EarTraining.MissedTake(7, listOf(
            EarTraining.MissedBar("Gmaj7", listOf(43, 50, 54, 59)),
            EarTraining.MissedBar("C", listOf(48, 52, 55)),
            EarTraining.MissedBar("D7", listOf(50, 54, 57, 60)),
            EarTraining.MissedBar("G", listOf(55, 59, 62)),
        ))
        val raw = take.encode()
        assertEquals(take, EarQuiz.drillTake(raw, prog))
        assertNull(EarQuiz.drillTake(null, prog))
        assertNull(EarQuiz.drillTake(EarTraining.MissedTake(7, take.bars.take(3)).encode(), prog), "bar count must match")
        assertEquals(PitchClass.of(7), EarQuiz.drillTonic(prog, take))
        assertEquals(PitchClass.of(0), EarQuiz.drillTonic(prog, null))
        assertEquals(PitchClass.of(9), EarQuiz.drillTonic(Progression(TrainingMode.Minor, listOf(1, 4, 5, 1)), null))

        val fresh = EarTraining.resolveProgression(prog, PitchClass.of(7), ChordTypeLevel.Triads)
        val resolved = EarQuiz.drillResolve(fresh, prog, take)
        assertEquals(listOf("Gmaj7", "C", "D7", "G"), resolved.map { it.symbol })
        assertEquals("Imaj7", resolved[0].romanLabel, "Roman re-derived from the heard symbol")
        assertEquals(fresh, EarQuiz.drillResolve(fresh, prog, null))

        val shapes: List<String?> = listOf("s0", "s1", null, "s3")
        val auto = EarQuiz.drillBarMidis(resolved, List(4) { null }, shapes, take) { error("take wins") }
        assertEquals(take.bars.take(2).map { it.midis }, auto.take(2))
        assertEquals(listOf(54, 58, 61, 64), auto[2], "no shape: block tones even with a take")
        assertEquals(take.bars[3].midis, auto[3])
        val forced = EarQuiz.drillBarMidis(resolved, listOf(1, null, null, null), shapes, take) { emptyList() }
        assertEquals(Inversions.midis(48 + 7, ChordLibrary.parse("Gmaj7")!!.second, 1), forced[0])
        val noTake = EarQuiz.drillBarMidis(fresh, List(4) { null }, shapes, null) { s -> listOf(s.length) }
        assertEquals(listOf(2), noTake[0], "no take: the voice-led shape's pitches")
    }

    @Test fun `drill inversion cycling and clamping`() {
        assertEquals(0, EarQuiz.nextDrillInversion(null, 3))
        assertEquals(2, EarQuiz.nextDrillInversion(1, 3))
        assertNull(EarQuiz.nextDrillInversion(2, 3))
        assertEquals(2, EarQuiz.clampDrillInversion(3, 3))
        assertEquals(0, EarQuiz.clampDrillInversion(2, 0))
        assertNull(EarQuiz.clampDrillInversion(null, 4))
        assertEquals(4, EarQuiz.inversionCountOf("G7"))
        assertEquals(0, EarQuiz.inversionCountOf("??"))
    }

    // ---- intervals ----

    private fun q(semitones: Int, guess: Int?, answered: Boolean, recorded: Boolean = false) =
        EarQuiz.IntervalQuestion(c, TrainingMode.Major, semitones, true, null, guess, answered, recorded)

    @Test fun `interval scoring and miss recording`() {
        val log = listOf(q(7, 7, true), q(5, 4, true), q(3, null, false), q(9, 9, false))
        assertEquals(1, EarQuiz.intervalScore(log))
        assertTrue(EarQuiz.intervalMissToRecord(log[1]))
        assertFalse(EarQuiz.intervalMissToRecord(log[0]))
        assertFalse(EarQuiz.intervalMissToRecord(log[2]))
        assertFalse(EarQuiz.intervalMissToRecord(q(5, 4, true, recorded = true)))
        assertFalse(EarQuiz.intervalMissToRecord(null))
        assertEquals(60, EarQuiz.intervalTonicMidi(0))
        assertEquals(65, EarQuiz.intervalTonicMidi(5))
        assertEquals(54, EarQuiz.intervalTonicMidi(6))
        assertEquals(59, EarQuiz.intervalTonicMidi(11))
    }

    @Test fun `active steps - any box counts, none falls back to the scale`() {
        val scale = IntervalTrainer.scaleSteps(TrainingMode.Major, false)
        assertEquals(setOf(1, 3, 7), EarQuiz.intervalActiveSteps(setOf(1, 3, 7), scale))
        assertEquals(scale, EarQuiz.intervalActiveSteps(emptySet(), scale))
    }

    @Test fun `interval draws - misses, diatonic steps, chromatic, no repeat`() {
        val stats = IntervalMisses.stats(listOf(IntervalMiss(7, false, 5, 60, 0L)))
        val fromMiss = EarQuiz.drawInterval(IntervalSource.Diatonic, IntervalDirection.Ascending, setOf(4), false,
            stats, null, ScriptedRandom(doubles = listOf(0.3)))
        assertEquals(EarQuiz.IntervalDraw(false, 7, IntervalTrainer.stepSemitones(7, false)), fromMiss)

        val diatonic = ScriptedRandom(ints = listOf(1), bools = listOf(false), doubles = listOf(0.0))
        val d = EarQuiz.drawInterval(IntervalSource.Diatonic, IntervalDirection.Mixed, setOf(9, 4), false,
            emptyList(), null, diatonic)
        assertEquals(EarQuiz.IntervalDraw(false, IntervalTrainer.stepSemitones(9, false), 9), d)
        assertTrue(diatonic.exhausted())

        val chroma = ScriptedRandom(ints = listOf(0), doubles = listOf(0.0))
        val ch = EarQuiz.drawInterval(IntervalSource.Chromatic, IntervalDirection.Ascending, emptySet(), false,
            emptyList(), null, chroma)
        assertEquals(EarQuiz.IntervalDraw(true, 1, null), ch, "unison excluded: lowest is a minor 2nd")
        assertEquals(listOf(12), chroma.intBounds)

        // Previous was 1: the first draw (1) is thrown away, the second (3) kept.
        val again = ScriptedRandom(ints = listOf(0, 2), doubles = listOf(0.0, 0.0))
        val second = EarQuiz.drawInterval(IntervalSource.Chromatic, IntervalDirection.Ascending, emptySet(), false,
            emptyList(), 1, again)
        assertEquals(3, second.semitones)
    }

    // ---- flavor / inversions / aug-dim / n2c ----

    @Test fun `flavor candidates are diatonic and options keep the palette order`() {
        val all = EarQuiz.flavorCandidates(TrainingMode.Major, null)
        assertTrue(5 to "7" in all && 2 to "m7" in all)
        assertFalse(5 to "m7" in all, "no v-m7 in major")
        val palette = listOf("", "m", "7", "maj7", "m7")
        assertEquals(listOf("", "7"), EarQuiz.flavorQualityOptions(palette, TrainingMode.Major, setOf("", "7", "m"), 5))
        assertEquals(listOf("", "m", "7"), EarQuiz.flavorQualityOptions(palette, TrainingMode.Major, setOf("", "7", "m"), null))
        assertEquals(listOf("maj7"), EarQuiz.flavorQualityOptions(palette, TrainingMode.Major, setOf("maj7"), 2), "fallback: enabled palette")
        assertTrue(EarQuiz.flavorGuessCorrect(4, "maj7", 4, "maj7"))
        assertFalse(EarQuiz.flavorGuessCorrect(4, "7", 4, "maj7"))
        assertFalse(EarQuiz.flavorGuessCorrect(null, "maj7", 4, "maj7"))
    }

    @Test fun `flavor draw order - key, mode, chord - and the all-diatonic fallback`() {
        val r = ScriptedRandom(ints = listOf(3, 0, 0))
        val d = EarQuiz.drawFlavor(null, true, false, setOf("aug"), r)
        assertEquals(PitchClass.of(3), d.key)
        assertEquals(TrainingMode.Major, d.mode)
        assertEquals(EarQuiz.flavorCandidates(TrainingMode.Major, null)[0], d.degree to d.quality)
        assertEquals(listOf(12, 1, EarQuiz.flavorCandidates(TrainingMode.Major, null).size), r.intBounds)
        val fixed = ScriptedRandom(ints = listOf(1, 0))
        val f = EarQuiz.drawFlavor(PitchClass.of(5), true, true, setOf("m7"), fixed)
        assertEquals(PitchClass.of(5), f.key); assertEquals(TrainingMode.Minor, f.mode)
        assertEquals(1 to "m7", f.degree to f.quality)
    }

    @Test fun `inversion and aug-dim draws`() {
        val r = ScriptedRandom(ints = listOf(1, 4, 3))
        assertEquals(EarQuiz.InversionDraw(PitchClass.of(4), "7", 3), EarQuiz.drawInversion(linkedSetOf("", "7"), r))
        assertEquals(listOf(2, 12, 4), r.intBounds)
        assertEquals(EarQuiz.InversionDraw(PitchClass.of(0), "", 2), EarQuiz.drawInversion(emptySet(), ScriptedRandom(ints = listOf(0, 0, 2))))
        assertEquals(3, EarQuiz.invCount("unknown"))
        assertTrue(EarQuiz.inversionGuessCorrect(2, "aug", 0), "aug inversions all sound alike")
        assertFalse(EarQuiz.inversionGuessCorrect(2, "", 0))
        assertFalse(EarQuiz.inversionGuessCorrect(null, "", 0))
        assertEquals(PitchClass.of(11) to "dim", EarQuiz.drawAugDim(emptySet(), ScriptedRandom(ints = listOf(1, 11))))
        assertEquals("Augmented", EarQuiz.augDimFamily("maj7#5"))
        assertEquals("Diminished", EarQuiz.augDimFamily("m7b5"))
        assertEquals(listOf(54, 58, 62), EarQuiz.qualityMidis(2, "aug"))
        assertEquals(emptyList(), EarQuiz.qualityMidis(2, "nope"))
    }

    @Test fun `note2chord helpers`() {
        val opts = EarQuiz.n2cAnswerOptions()
        assertEquals(opts.distinct(), opts)
        assertEquals((N2cChallenge.MAJOR_TEST_OFFSETS + N2cChallenge.MINOR_TEST_OFFSETS).distinct().size, opts.size)
        // Highest chord note 64: target 68 (G#), searched up first.
        assertEquals(68, EarQuiz.nearestMidiAboveChord(8, listOf(52, 59, 64)))
        assertEquals(67, EarQuiz.nearestMidiAboveChord(7, listOf(52, 59, 64)))
        assertEquals(64, EarQuiz.nearestMidiAboveChord(4, emptyList()))
    }

    @Test fun `history push truncates forward entries and caps the depth`() {
        val h = mutableListOf(1, 2, 3)
        assertEquals(2, EarQuiz.pushHistory(h, 1, 9))
        assertEquals(listOf(1, 2, 9), h)
        val big = (0 until EarQuiz.HISTORY_CAP).toMutableList()
        assertEquals(EarQuiz.HISTORY_CAP - 1, EarQuiz.pushHistory(big, big.lastIndex, 99))
        assertEquals(1, big.first()); assertEquals(99, big.last())
        val empty = mutableListOf<Int>()
        assertEquals(0, EarQuiz.pushHistory(empty, -1, 5))
    }

    private fun rc(vararg syms: String) = syms.map { s -> ResolvedChord(s, "?", ChordLibrary.parse(s)!!.first) }

    @Test fun `fresh question - chords the ear remembers, and what a candidate gives away`() {
        assertEquals(19, EarQuiz.heardChordId("Am7"))   // A minor: Am, Am7, Am9 alike
        assertEquals(19, EarQuiz.heardChordId("Am"))
        assertEquals(18, EarQuiz.heardChordId("A7"))
        assertEquals(0, EarQuiz.heardChordId("Cmaj7"))
        assertNull(EarQuiz.heardChordId("??"))
        val prog = Progression(TrainingMode.Major, listOf(6, 2, 5, 1))
        val cand = rc("Am", "Dm", "G7", "C")
        assertEquals(3, EarQuiz.freshQuestionCost(prog, cand, emptySet(), rc("C", "F", "G", "Am7")))
        assertEquals(0, EarQuiz.freshQuestionCost(prog, cand, setOf("maj:1,4,5,1"), rc("E", "B", "C#m", "A")))
        assertEquals(100, EarQuiz.freshQuestionCost(prog, cand, setOf(EarTraining.progressionKey(prog)), emptyList()))
    }

    @Test fun `fresh question - the first free draw wins, else the cheapest`() {
        var n = 0
        assertEquals(2, EarQuiz.drawFresh({ n++ }) { listOf(3, 2, 0, 5)[it] })
        assertEquals(3, n)
        n = 0
        assertEquals(1, EarQuiz.drawFresh({ n++ }) { if (it == 1 || it == 7) 1 else 4 })
        assertEquals(EarQuiz.FRESH_DRAW_TRIES, n)
    }
}
