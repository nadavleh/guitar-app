package app.guitar.theory.tools

import app.guitar.theory.BUILTIN_BLOCKS
import app.guitar.theory.BlocksSession
import app.guitar.theory.BlocksSessionCodec
import app.guitar.theory.CavaqForms
import app.guitar.theory.CavaqProgSession
import app.guitar.theory.CavaqProgSessionCodec
import app.guitar.theory.CavaqProgVoicing
import app.guitar.theory.CavaqSequences
import app.guitar.theory.ChordLibrary
import app.guitar.theory.ChordShape
import app.guitar.theory.ChordTypeLevel
import app.guitar.theory.DrumBlock
import app.guitar.theory.DrumPlayback
import app.guitar.theory.EarQuiz
import app.guitar.theory.EarSettings
import app.guitar.theory.EarSettingsCodec
import app.guitar.theory.EarTraining
import app.guitar.theory.IntervalDirection
import app.guitar.theory.IntervalMiss
import app.guitar.theory.IntervalMisses
import app.guitar.theory.IntervalSource
import app.guitar.theory.IntervalTrainer
import app.guitar.theory.PercussionBuiltins
import app.guitar.theory.PercussionMeter
import app.guitar.theory.PitchClass
import app.guitar.theory.Progression
import app.guitar.theory.ResolvedChord
import app.guitar.theory.SambaSession
import app.guitar.theory.SambaSessionCodec
import app.guitar.theory.SwingModel
import app.guitar.theory.TrainingMode
import kotlin.random.Random

/**
 * Golden fixtures for the logic lifted out of the app's state classes (backend review G1):
 * ear-training quiz grading / drawing / misses, the ear settings codec, the saved-session
 * codecs, the drum looper / block player scheduling rules, and the cavaquinho Shapes
 * forms + progression voicing. Rendered by [Goldens.render]; checked against the TS port
 * by chorect-web's verify area `goldensquiz`.
 *
 * Random draws are recorded as they happen ([RecordingRandom]), so the TS side replays the
 * very same values and also proves it makes the same draws in the same order.
 */
internal object GoldensQuiz {

    // ---- shared -----------------------------------------------------------------------

    /**
     * A seeded [Random] that logs every draw: ["i", bound, value] for nextInt(bound),
     * ["b", value] for nextBoolean, ["d", k] for nextDouble = k / 1e6 (quantised so the
     * web port — which draws a uniform as int(1e6) / 1e6 — reproduces it exactly).
     */
    private class RecordingRandom(seed: Int) : Random() {
        private val r = Random(seed)
        val log = ArrayList<List<Any>>()
        override fun nextBits(bitCount: Int): Int = error("unrecorded nextBits")
        override fun nextInt(until: Int): Int = r.nextInt(until).also { log.add(listOf("i", until, it)) }
        override fun nextBoolean(): Boolean = r.nextBoolean().also { log.add(listOf("b", it)) }
        override fun nextDouble(): Double {
            val k = r.nextInt(1_000_000)
            log.add(listOf("d", k))
            return k / 1_000_000.0
        }
    }

    private fun progJson(p: Progression) = listOf(p.mode.name, p.degrees, p.dominantBars.sorted())
    private fun rcJson(rc: ResolvedChord) = listOf(rc.symbol, rc.romanLabel, rc.root.value)
    private fun shapeRow(s: ChordShape): List<Any?> = listOf(s.chordName, s.frets, s.cagedShape?.name, s.templateName)

    // ---- ear_quiz.json ------------------------------------------------------------------

    private val PROGS: List<Progression> = listOf(
        Progression(TrainingMode.Major, listOf(1, 4, 5, 1)),
        Progression(TrainingMode.Major, listOf(2, 5, 1, 6)),
        Progression(TrainingMode.Major, listOf(3, 6, 2, 5)),
        Progression(TrainingMode.Major, listOf(1, 7, 4, 5)),
        Progression(TrainingMode.Minor, listOf(1, 4, 5, 1), setOf(2)),
        Progression(TrainingMode.Minor, listOf(1, 6, 3, 7)),
        Progression(TrainingMode.Minor, listOf(4, 5, 1, 5), setOf(1, 3)),
        Progression(TrainingMode.Minor, listOf(1, 2, 5, 1)),
    )

    private fun grading(): List<Map<String, Any?>> {
        val out = ArrayList<Map<String, Any?>>()
        var seed = 1
        for (prog in PROGS) for (keyPc in listOf(0, 10)) for ((level, mixAll) in listOf(
            ChordTypeLevel.Triads to false, ChordTypeLevel.Sevenths to false,
            ChordTypeLevel.Extended to false, ChordTypeLevel.Triads to true,
        )) {
            val rng = Random(seed++)
            val resolved = if (mixAll) EarTraining.resolveProgressionMixed(prog, PitchClass(keyPc), rng)
                else EarTraining.resolveProgression(prog, PitchClass(keyPc), level, rng)
            val needsExt = EarQuiz.needsExt(mixAll, level)
            val n = prog.degrees.size
            val correctExt = (0 until n).map { EarQuiz.correctExtLabel(prog, prog.mode, resolved, it) }
            val rightDeg: List<Int?> = prog.degrees
            val rightExt: List<String?> = correctExt
            val rightDom = (0 until n).map { EarQuiz.barIsDominant(prog, prog.mode, it) }
            val variants: List<Triple<List<Int?>, List<String?>, List<Boolean>>> = listOf(
                Triple(rightDeg, rightExt, rightDom),
                Triple(rightDeg.mapIndexed { i, d -> if (i == 1) d!! % 7 + 1 else d }, rightExt, rightDom),
                Triple(rightDeg.mapIndexed { i, d -> if (i == 2) null else d }, rightExt.mapIndexed { i, e -> if (i == 2) null else e }, rightDom),
                Triple(rightDeg, rightExt.mapIndexed { i, e -> if (i == 0) "zz" else e }, rightDom),
                Triple(rightDeg, rightExt, rightDom.map { !it }),
                Triple(List(n) { null }, List(n) { null }, List(n) { false }),
                Triple(rightDeg, List(n) { null }, rightDom),
            )
            val guesses = variants.map { (deg, ext, dom) ->
                val g = EarQuiz.BarGrader(prog, prog.mode, resolved, needsExt, deg, ext, dom)
                linkedMapOf(
                    "deg" to deg, "ext" to ext, "dom" to dom,
                    "barCorrect" to (0..n).map { g.barCorrect(it) },
                    "all" to g.allAnswered(), "skip" to g.skipCreditCount(), "auto" to g.autoMarkCount(),
                )
            }
            out.add(linkedMapOf(
                "prog" to progJson(prog), "level" to level.name, "mixAll" to mixAll, "needsExt" to needsExt,
                "resolved" to resolved.map(::rcJson), "correctExt" to correctExt,
                "dominant" to rightDom, "dominantInPlay" to listOf(false, true).map { EarQuiz.dominantInPlay(prog.mode, it, prog) },
                "guesses" to guesses,
            ))
        }
        return out
    }

    private fun options(): Map<String, Any?> {
        val ext = ArrayList<Map<String, Any?>>()
        val perDegree = ArrayList<Map<String, Any?>>()
        for (mode in TrainingMode.entries) for (level in ChordTypeLevel.entries) for (mix in listOf(false, true))
            for (dom in listOf(false, true)) {
                ext.add(linkedMapOf("in" to listOf(mode.name, level.name, mix, dom), "out" to EarQuiz.extOptions(mode, level, mix, dom)))
                perDegree.add(linkedMapOf("in" to listOf(mode.name, level.name, mix, dom),
                    "out" to (1..7).map { EarQuiz.extOptionsForDegree(it, mode, level, mix, dom) }))
            }
        val keys = listOf(false, true).flatMap { minor -> listOf(false, true).map { comb ->
            linkedMapOf("in" to listOf(minor, comb), "out" to EarQuiz.keyboardKeys(minor, comb).map { listOf(it.first, it.second) })
        } }
        val answers = ArrayList<Map<String, Any?>>()
        for (mode in TrainingMode.entries) for (rel in 1..7) for (dominant in listOf(false, true))
            for ((comb, needs) in listOf(false to false, true to true, false to true)) for (e in listOf("9", null)) {
                val roman = EarQuiz.keyboardKeys(mode == TrainingMode.Minor, comb)[rel - 1].second
                val a = EarQuiz.keyboardAnswer(rel, roman, e, dominant, mode, comb, needs)
                answers.add(linkedMapOf("in" to listOf(rel, roman, e, dominant, mode.name, comb, needs),
                    "out" to listOf(a.degree, a.ext, a.label)))
            }
        return linkedMapOf("ext" to ext, "perDegree" to perDegree, "keyboardKeys" to keys, "keyboardAnswers" to answers)
    }

    private fun scoring(): Map<String, Any?> {
        val answers = listOf(listOf(true, false, null, true), listOf(null, null), listOf(false, false, true), emptyList())
        val missed = listOf(emptyList(), listOf(0), listOf(1, 3), listOf(0, 1, 2, 3))
        val score = answers.flatMap { a -> missed.map { m ->
            linkedMapOf("in" to listOf(a, m), "out" to EarQuiz.score(a, m.toSet()))
        } }
        val record = ArrayList<Map<String, Any?>>()
        for (special in listOf(false, true)) for (index in listOf(-1, 0, 1, 2, 3, 10)) for (rec in listOf(emptyList(), listOf(1)))
            for (active in listOf(false, true)) {
                val a = listOf(true, false, null, false)
                record.add(linkedMapOf("in" to listOf(special, index, 10, rec, a, active),
                    "out" to listOf(EarQuiz.shouldRecordMiss(special, index, 10, rec.toSet(), a),
                        EarQuiz.canMarkWrong(special, active, index, 10, rec.toSet()))))
            }
        return linkedMapOf("score" to score, "record" to record)
    }

    private fun misses(): Map<String, Any?> {
        val takes = ArrayList<Map<String, Any?>>()
        val cases: List<Triple<Int, List<String>, List<List<Int>?>>> = listOf(
            Triple(0, listOf("C", "F", "G", "C"), listOf(listOf(48, 52, 55, 60, 64), listOf(53, 57, 60, 65), listOf(43, 47, 50, 55, 59, 67), listOf(48, 55, 60, 64))),
            Triple(9, listOf("Am7", "Dm7", "E7", "Am7"), listOf(null, listOf(50, 57, 60, 65), null, listOf(45, 52, 55, 60))),
            Triple(6, listOf("F#m", "Bm", "C#7", "F#m"), listOf(null, null, null, null)),
            Triple(2, listOf("D", "Xq", "A", "D"), listOf(listOf(50, 57, 62, 66), null, listOf(45, 52, 57, 61), listOf(50, 57, 62))),
            Triple(10, listOf("Bbmaj7", "Gm9", "Cm11", "F13"), listOf(listOf(46, 53, 57, 62), null, listOf(48, 58, 63, 65), null)),
        )
        for ((key, syms, voiced) in cases) {
            val t = EarQuiz.missedTake(key, syms, voiced)
            takes.add(linkedMapOf("in" to listOf(key, syms, voiced), "encoded" to t?.encode()))
        }
        // The drill: decode a stored take against a progression, re-derive the symbols'
        // Romans, and voice each bar (inversion overrides / take pitches / shape / blocks).
        val drills = ArrayList<Map<String, Any?>>()
        val drillProgs = listOf(PROGS[0], PROGS[4], PROGS[6])
        for ((pi, prog) in drillProgs.withIndex()) {
            val take = cases[pi % 3].let { (k, s, v) -> EarQuiz.missedTake(k, s, v) }
            val raws = listOf(take?.encode(), null, "garbage")
            for (raw in raws) {
                val t = EarQuiz.drillTake(raw, prog)
                val tonic = EarQuiz.drillTonic(prog, t)
                val fresh = EarTraining.resolveProgression(prog, tonic, ChordTypeLevel.Sevenths)
                val resolved = EarQuiz.drillResolve(fresh, prog, t)
                val shapes: List<List<Int>?> = listOf(listOf(40, 47, 52, 56), null, listOf(43, 47, 50, 55), listOf(48, 52, 55))
                val voicings = listOf(List(4) { null }, listOf(0, null, 2, 1), listOf(3, 3, 3, 3)).map { inv ->
                    linkedMapOf("inv" to inv, "midis" to EarQuiz.drillBarMidis(resolved, inv, shapes, t) { it })
                }
                drills.add(linkedMapOf(
                    "prog" to progJson(prog), "raw" to raw, "take" to (t?.encode()), "tonic" to tonic.value,
                    "fresh" to fresh.map(::rcJson), "resolved" to resolved.map(::rcJson), "shapes" to shapes,
                    "voicings" to voicings, "invCounts" to resolved.map { EarQuiz.inversionCountOf(it.symbol) },
                ))
            }
        }
        val cycle = (0..5).flatMap { n -> listOf<Int?>(null, 0, 1, 2, 3, 4).map { cur ->
            listOf(cur, n, EarQuiz.nextDrillInversion(cur, n), EarQuiz.clampDrillInversion(cur, n))
        } }
        return linkedMapOf("takes" to takes, "drills" to drills, "inversionCycle" to cycle)
    }

    private fun intervals(): Map<String, Any?> {
        val active = ArrayList<Map<String, Any?>>()
        for (mode in TrainingMode.entries) for (both in listOf(false, true))
            for (steps in listOf(setOf(4, 7), setOf(1, 6), setOf(0, 3, 8, 12), emptySet(), IntervalTrainer.DEFAULT_STEPS)) {
                val box = IntervalTrainer.scaleSteps(mode, both)
                active.add(linkedMapOf("in" to listOf(steps.sorted(), box.sorted()), "out" to EarQuiz.intervalActiveSteps(steps, box).sorted()))
            }
        fun q(s: Int, g: Int?, ans: Boolean, rec: Boolean) =
            EarQuiz.IntervalQuestion(PitchClass(0), TrainingMode.Major, s, true, null, g, ans, rec)
        val qs = listOf(q(7, 7, true, false), q(5, 4, true, false), q(3, null, false, false), q(9, 2, true, true),
            q(12, 12, false, false), q(0, 1, true, false))
        val log = qs.map { listOf(it.semitones, it.guess, it.answered, it.missRecorded) }
        return linkedMapOf(
            "tonicMidi" to (0..11).map { EarQuiz.intervalTonicMidi(it) },
            "active" to active,
            "log" to log,
            "score" to (0..qs.size).map { EarQuiz.intervalScore(qs.take(it)) },
            "missToRecord" to qs.map { EarQuiz.intervalMissToRecord(it) },
        )
    }

    private fun draws(): Map<String, Any?> {
        val interval = ArrayList<Map<String, Any?>>()
        val missLists = listOf(
            emptyList(),
            listOf(IntervalMiss(7, false, 5, 60, 1L), IntervalMiss(7, false, 5, 62, 2L), IntervalMiss(3, true, 4, 57, 3L),
                IntervalMiss(11, true, 10, 60, 4L)),
        )
        var seed = 100
        for (source in IntervalSource.entries) for (dir in IntervalDirection.entries) for (unison in listOf(false, true))
            for ((mi, misses) in missLists.withIndex()) for (prev in listOf(null, 4, 5)) for (rep in 0 until 2) {
                val steps = if (rep == 0) setOf(2, 4, 5, 7, 9, 11, 12) else setOf(4)
                val rng = RecordingRandom(seed++)
                val stats = IntervalMisses.stats(misses)
                val d = EarQuiz.drawInterval(source, dir, steps, unison, stats, prev, rng)
                interval.add(linkedMapOf("in" to listOf(source.name, dir.name, steps.sorted(), unison, mi, prev),
                    "rng" to rng.log, "out" to listOf(d.ascending, d.semitones, d.step)))
            }
        val flavor = ArrayList<Map<String, Any?>>()
        for (fixed in listOf(null, 5)) for ((maj, min) in listOf(true to true, true to false, false to true, false to false))
            for (allowed in listOf(setOf("", "m", "7", "maj7", "m7"), setOf("aug"), setOf("m7b5", "dim", "9"))) {
                val rng = RecordingRandom(seed++)
                val d = EarQuiz.drawFlavor(fixed?.let { PitchClass(it) }, maj, min, allowed, rng)
                flavor.add(linkedMapOf("in" to listOf(fixed, maj, min, allowed.toList()), "rng" to rng.log,
                    "out" to listOf(d.key.value, d.mode.name, d.degree, d.quality)))
            }
        val inversion = ArrayList<Map<String, Any?>>()
        val augDim = ArrayList<Map<String, Any?>>()
        for (allowed in listOf(emptySet(), setOf(""), setOf("", "m", "7"), setOf("maj7", "aug", "dim7", "9"))) for (rep in 0 until 3) {
            val rng = RecordingRandom(seed++)
            val d = EarQuiz.drawInversion(allowed, rng)
            inversion.add(linkedMapOf("in" to allowed.toList(), "rng" to rng.log, "out" to listOf(d.root.value, d.quality, d.inversion)))
        }
        for (allowed in listOf(emptySet(), setOf("aug"), setOf("aug", "dim", "dim7", "m7b5", "7#5", "maj7#5"))) for (rep in 0 until 3) {
            val rng = RecordingRandom(seed++)
            val (root, q) = EarQuiz.drawAugDim(allowed, rng)
            augDim.add(linkedMapOf("in" to allowed.toList(), "rng" to rng.log, "out" to listOf(root.value, q)))
        }
        val modes = ArrayList<Map<String, Any?>>()
        for (maj in listOf(false, true)) for (min in listOf(false, true)) for (iii in listOf(false, true)) for (fixed in listOf(null, 3)) {
            val rng = RecordingRandom(seed++)
            val m = EarQuiz.freshQuestionMode(maj, min, iii, rng)
            val k = EarQuiz.questionKey(fixed?.let { PitchClass(it) }, rng)
            modes.add(linkedMapOf("in" to listOf(maj, min, iii, fixed), "rng" to rng.log, "out" to listOf(m.name, k.value)))
        }
        val keys = PROGS.map { EarTraining.progressionKey(it) }
        val pools = listOf(
            listOf(keys[0] to 1, keys[1] to 3, keys[4] to 2),
            listOf("nonsense" to 4, keys[2] to 0, keys[5] to 1),
            listOf(keys[3] to 5),
            listOf("x" to 1),
            emptyList(),
        )
        val drill = ArrayList<Map<String, Any?>>()
        for (pool in pools) for (last in listOf(null, keys[0], keys[3])) for (rep in 0 until 2) {
            val rng = RecordingRandom(seed++)
            val picked = EarQuiz.pickDrillProgression(pool, last, rng)
            drill.add(linkedMapOf("in" to listOf(pool.map { listOf(it.first, it.second) }, last), "rng" to rng.log,
                "out" to picked?.let { listOf(it.first, progJson(it.second)) }))
        }
        return linkedMapOf("misses" to missLists.map { l -> l.map { listOf(it.asked, it.ascending, it.guess, it.tonicMidi, it.dateMillis.toInt()) } },
            "interval" to interval, "flavor" to flavor, "inversion" to inversion, "augDim" to augDim,
            "modes" to modes, "drill" to drill)
    }

    private val FLAVOR_PALETTE = listOf("", "m", "dim", "aug", "sus2", "sus4", "6", "m6", "7", "maj7", "m7", "m7b5",
        "add9", "9", "m9", "maj9", "11", "13")

    private fun misc(): Map<String, Any?> {
        val flavor = ArrayList<Map<String, Any?>>()
        for (mode in TrainingMode.entries) for (allowed in listOf(setOf("", "m", "7", "maj7", "m7"), setOf("aug"), FLAVOR_PALETTE.toSet(), setOf("m7b5", "9")))
            flavor.add(linkedMapOf("in" to listOf(mode.name, allowed.toList()),
                "candidates" to EarQuiz.flavorCandidates(mode, allowed).map { listOf(it.first, it.second) },
                "options" to (listOf<Int?>(null) + (1..7)).map { EarQuiz.flavorQualityOptions(FLAVOR_PALETTE, mode, allowed, it) }))
        val quals = ChordLibrary.qualities.keys.toList()
        val nearest = ArrayList<List<Any>>()
        for (pc in 0..11) for (chord in listOf(emptyList(), listOf(52, 59, 64), listOf(40, 47, 52, 56, 59, 64), listOf(120, 124, 127)))
            nearest.add(listOf(pc, chord, EarQuiz.nearestMidiAboveChord(pc, chord)))
        val history = ArrayList<Map<String, Any?>>()
        for (size in listOf(0, 3, EarQuiz.HISTORY_CAP)) for (index in listOf(-1, 0, 1, size - 1)) {
            if (index >= size) continue
            val h = (0 until size).toMutableList()
            val cursor = EarQuiz.pushHistory(h, index, 99)
            history.add(linkedMapOf("in" to listOf(size, index), "out" to listOf(cursor, h.size, h.first(), h.last())))
        }
        return linkedMapOf(
            "palette" to FLAVOR_PALETTE, "flavor" to flavor,
            "invCount" to (quals + "nope").map { listOf(it, EarQuiz.invCount(it)) },
            "inversionGuess" to listOf("", "aug", "dim7", "7", "nope").flatMap { q -> (0..3).flatMap { g -> (0..3).map { a ->
                listOf(q, g, a, EarQuiz.inversionGuessCorrect(g, q, a)) } } },
            "augDimFamily" to listOf("aug", "dim", "dim7", "m7b5", "7#5", "maj7#5").map { listOf(it, EarQuiz.augDimFamily(it)) },
            "qualityMidis" to listOf("aug", "dim", "dim7", "m7b5", "7#5", "maj7#5", "nope").flatMap { q ->
                listOf(0, 5, 11).map { r -> listOf(r, q, EarQuiz.qualityMidis(r, q)) } },
            "n2cOptions" to EarQuiz.n2cAnswerOptions(),
            "nearest" to nearest,
            "history" to history,
            "flavorGuess" to listOf(listOf(4, "maj7", 4, "maj7"), listOf(4, "7", 4, "maj7"), listOf(null, "", 1, ""), listOf(2, null, 2, "m7"))
                .map { it + EarQuiz.flavorGuessCorrect(it[0] as Int?, it[1] as String?, it[2] as Int, it[3] as String) },
        )
    }

    fun earQuiz(): Map<String, Any?> = linkedMapOf(
        "grading" to grading(),
        "options" to options(),
        "scoring" to scoring(),
        "misses" to misses(),
        "intervals" to intervals(),
        "draws" to draws(),
        "misc" to misc(),
    )

    // ---- ear_settings.json ----------------------------------------------------------------

    private fun patchJson(p: app.guitar.theory.EarSettingsPatch): Map<String, Any?> = linkedMapOf(
        "bools" to EarSettingsCodec.BOOL_KEYS.filter { it in p.bools }.map { listOf(it, p.bools.getValue(it)) },
        "bpm" to p.bpm, "carVolume" to p.carVolume?.toDouble(), "level" to p.level?.name, "tab" to p.tab, "source" to p.source,
        "intervalDirection" to p.intervalDirection?.name, "intervalSource" to p.intervalSource?.name,
        "intervalMode" to p.intervalMode?.name, "advCategory" to p.advCategory,
        "fixedKeyPresent" to p.fixedKeyPresent, "fixedKey" to p.fixedKey,
        "flavorAllowed" to p.flavorAllowed?.sorted(), "invAllowed" to p.invAllowed?.sorted(),
        "augDimAllowed" to p.augDimAllowed?.sorted(), "intervalSteps" to p.intervalSteps?.sorted(),
    )

    /** Car-voice volumes are exact binary fractions other than 0 / 1: a Float prints as
     *  "1.0" on the JVM but "1" in JS, so those would make the platforms' texts differ
     *  (each platform reads both forms back; only the golden text must agree). */
    fun earSettings(): Map<String, Any?> {
        val keys = EarSettingsCodec.BOOL_KEYS
        val settings = listOf(
            EarSettings(keys.associateWith { false }, 90, 0.5f, ChordTypeLevel.Triads, "Progression", "Generator",
                IntervalDirection.Descending, IntervalSource.Diatonic, TrainingMode.Major, "advanced", null,
                linkedSetOf("", "m", "7", "maj7", "m7"), linkedSetOf("", "m", "7"), linkedSetOf("aug", "dim"), setOf(2, 4, 5, 7, 9, 11, 12)),
            EarSettings(keys.withIndex().associate { (i, k) -> k to (i % 2 == 0) }, 220, 0.25f, ChordTypeLevel.Extended, "Intervals", "DrillList",
                IntervalDirection.Mixed, IntervalSource.Chromatic, TrainingMode.Minor, "sus", 11,
                linkedSetOf("m7b5"), emptySet(), linkedSetOf("maj7#5", "dim7"), setOf(12, 0, 6)),
            EarSettings(keys.associateWith { true }, 40, 0.75f, ChordTypeLevel.Sevenths, "Drill", "x",
                IntervalDirection.Ascending, IntervalSource.Diatonic, TrainingMode.Minor, "advanced2", 0,
                emptySet(), linkedSetOf("9"), emptySet(), setOf(3)),
        )
        val encode = settings.map { s ->
            linkedMapOf(
                "in" to linkedMapOf(
                    "bools" to keys.map { listOf(it, s.bools.getValue(it)) }, "bpm" to s.bpm, "carVolume" to s.carVolume.toDouble(),
                    "level" to s.level.name, "tab" to s.tab, "source" to s.source,
                    "intervalDirection" to s.intervalDirection.name, "intervalSource" to s.intervalSource.name,
                    "intervalMode" to s.intervalMode.name, "advCategory" to s.advCategory, "fixedKey" to s.fixedKey,
                    "flavorAllowed" to s.flavorAllowed.toList(), "invAllowed" to s.invAllowed.toList(),
                    "augDimAllowed" to s.augDimAllowed.toList(), "intervalSteps" to s.intervalSteps.toList(),
                ),
                "out" to EarSettingsCodec.encode(s),
            )
        }
        val raws = settings.map { EarSettingsCodec.encode(it) } + listOf(
            "",
            "shell=1\nmix=yes\nbpm=39\ncarVol=1.5\nlevel=Ninths\ntab=Nowhere\nivDir=Up\nadvCat=jazz\nfixedKey=12\nivSteps=13,x,",
            "bpm=+90\ncarVol=\nfixedKey=\nflAllowed=\ninvAllowed=~\nadAllowed=aug|~dim\nivSteps=,4,4,7",
            "bpm=220\ncarVol=2.5E-1\nfixedKey=-1\nivSource=Chromatic\nivMode=Major\n=1\njunk\nunknown=1",
            "bpm= 90\ncarVol=1\nlevel=Triads\nsource=DrillList",
            "carVol=0\nbpm=40\nt6=0\nt6=1",
        )
        return linkedMapOf("boolKeys" to keys, "encode" to encode,
            "decode" to raws.map { linkedMapOf("in" to it, "out" to patchJson(EarSettingsCodec.decode(it))) })
    }

    // ---- sessions.json -------------------------------------------------------------------

    fun sessions(): Map<String, Any?> {
        val kvInts = listOf("0", "-12", "+12", "1.0", "", " 5", "99999999999", "2147483647", "abc", "007")
        val sambaEnc = listOf(
            SambaSession("BEAT|x", "My groove", 120, 40, SwingModel.Brazilian, true, null,
                linkedMapOf("pandeiro" to SwingModel.Hemiola, "surdo" to SwingModel.Default)),
            SambaSession("", null, 10, 0, SwingModel.Default, false, null, emptyMap()),
        ).map { s ->
            linkedMapOf("in" to listOf(s.beat, s.name, s.bpm, s.swing, s.swingModel.name, s.metronome,
                s.trackModels.entries.map { listOf(it.key, it.value.name) }), "out" to SambaSessionCodec.encode(s))
        }
        val sambaDec = listOf(
            SambaSessionCodec.encode(SambaSession("B", "n", 99, 33, SwingModel.Static, false, null, linkedMapOf("a" to SwingModel.Brazilian))),
            "bpm=5\nswing=150\nswingModel=Wobbly\nname=\ntrackModels=a:Static,:Default,b,c:Nope,d:Hemiola:x",
            "bpm=999\nswing=-3\nmetro=2\nbeat=xyz\ntrackModels=",
            "",
        ).map { raw ->
            val p = SambaSessionCodec.decode(raw)
            linkedMapOf("in" to raw, "out" to listOf(p.beat, p.name, p.bpm, p.swing, p.swingModel?.name, p.metronome,
                p.trackModels?.entries?.map { listOf(it.key, it.value.name) }))
        }
        val blocks = listOf(
            BlocksSessionCodec.encode(BlocksSession(132, false, true)), "bpm=1\nmetro=2", "bpm=301\ncountIn=0\nmetro=1", "",
        ).map { raw ->
            val p = BlocksSessionCodec.decode(raw)
            linkedMapOf("in" to raw, "out" to listOf(p.bpm, p.metronome, p.countIn))
        }
        val cavaqEnc = listOf(
            CavaqProgSession(CavaqSequences.ALL[1].id, 7, -3, 100, 4, 2, "m7"),
            CavaqProgSession(CavaqSequences.ALL[0].id, 0, 0, 30, 0, 11, ""),
        ).map { s ->
            linkedMapOf("in" to listOf(s.sequenceId, s.key, s.transpose, s.bpm, s.position, s.formRoot, s.formQuality),
                "out" to CavaqProgSessionCodec.encode(s))
        }
        val cavaqDec = listOf(
            "seq=${CavaqSequences.ALL[2].id}\nkey=5\ntranspose=17\nbpm=120\npos=2\nformRoot=9\nformQ=7b9",
            "seq=nope\nkey=12\nbpm=500\npos=-4\nformRoot=-1\nformQ=zz",
            "bpm=3\nformQ=\ntranspose=x", "",
        ).map { raw ->
            val p = CavaqProgSessionCodec.decode(raw)
            linkedMapOf("in" to raw, "out" to listOf(p.sequenceId, p.key, p.transpose, p.bpm, p.position, p.formRoot, p.formQuality))
        }
        val clamp = listOf(-4, 0, 2, 99).flatMap { pos -> listOf(0, 1, 3).map { n -> listOf(pos, n, CavaqProgSessionCodec.clampPosition(pos, n)) } }
        return linkedMapOf(
            "kvInt" to kvInts.map { listOf(it, app.guitar.theory.Kv.int(it)) },
            "sambaEncode" to sambaEnc, "sambaDecode" to sambaDec, "blocksDecode" to blocks,
            "cavaqEncode" to cavaqEnc, "cavaqDecode" to cavaqDec, "cavaqClamp" to clamp,
        )
    }

    // ---- drum_playback.json -----------------------------------------------------------

    fun drumPlayback(): Map<String, Any?> {
        val m = PercussionMeter.DEFAULT
        val offsets = ArrayList<List<Any>>()
        for (bpm in listOf(90, 123)) for (swing in listOf(0, 25, 50, 75, 100)) {
            offsets.add(listOf(bpm, swing, (0 until 16).map { DrumPlayback.blockHitOffsetMs(it, bpm, swing, m) }))
        }
        val prefixes = ArrayList<List<Any>>()
        for (bpm in listOf(100, 141)) for (ts in listOf(0, 40, 80)) for (tm in SwingModel.entries) for (gs in listOf(0, 30))
            for (gm in listOf(SwingModel.Default, SwingModel.Brazilian)) {
                prefixes.add(listOf(bpm, ts, tm.name, gs, gm.name,
                    DrumPlayback.trackOnsetDeltaPrefix(m, bpm, m.totalSlots, ts, tm, gs, gm).toList()))
            }
        // Blocks: the built-ins plus one with an opening and a return-rule phrase.
        val ret = PercussionBuiltins.PRESET_TRACKS.first { it.addsReturnDownbeat }
        val other = PercussionBuiltins.PRESET_TRACKS.first { it.instrument == ret.instrument && !it.addsReturnDownbeat }
        val synthetic = DrumBlock.empty("Golden", 3).withTrack(ret.instrument)
            .withCell(0, 0, other).withCell(0, 1, ret).withOpeningCell(0, ret)
            .withTrack(other.instrument).withCell(1, 2, ret)
        val blocks = (BUILTIN_BLOCKS + synthetic.encode()).map { enc ->
            val b = requireNotNull(DrumBlock.decode(enc)) { "bad block $enc" }
            linkedMapOf("encoded" to enc, "lanes" to b.tracks.map { t ->
                (0 until 2 * b.phraseCount + 1).map { ci ->
                    listOf(DrumPlayback.blockPhraseAt(t, ci, b.phraseCount)?.label, DrumPlayback.blockLaneTemplate(t, ci, b.phraseCount))
                }
            })
        }
        return linkedMapOf("offsets" to offsets, "prefixes" to prefixes, "blocks" to blocks)
    }

    // ---- cavaq_forms.json -------------------------------------------------------------

    fun cavaqForms(): Map<String, Any?> {
        val forms = ArrayList<Map<String, Any?>>()
        for (tuning in listOf("cavaqDgbd", "cavaqDgbe")) for (q in CavaqForms.QUALITIES) for (r in listOf(0, 2, 5, 7, 10)) {
            val f = CavaqForms.formsFor(PitchClass(r), ChordLibrary.qualities.getValue(q), Goldens.TUNINGS.getValue(tuning), 14)
            forms.add(linkedMapOf("in" to listOf(tuning, r, q), "forms" to f.map { form ->
                listOf(form.bass, shapeRow(form.shape), form.branches.map(::shapeRow))
            }))
        }
        val voicing = ArrayList<Map<String, Any?>>()
        for (tuning in listOf("cavaqDgbd", "standard")) for (seq in CavaqSequences.ALL) for (key in listOf(7, 0, 2)) {
            val resolved = seq.prog.resolve(PitchClass(key))
            val t = Goldens.TUNINGS.getValue(tuning)
            voicing.add(linkedMapOf("in" to listOf(tuning, seq.id, key),
                "positionCount" to CavaqProgVoicing.positionCount(resolved, t, 14),
                "positions" to listOf(0, 1, 2, 50).map { pos -> CavaqProgVoicing.shapes(resolved, t, pos, 14).map { it?.frets } }))
        }
        return linkedMapOf("frets" to 14, "forms" to forms, "progVoicing" to voicing)
    }
}
