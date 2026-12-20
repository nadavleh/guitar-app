package app.guitar.theory.tools

import app.guitar.theory.BUILTIN_BLOCKS
import app.guitar.theory.CagedBox
import app.guitar.theory.CagedMode
import app.guitar.theory.CagedScales
import app.guitar.theory.ChordLibrary
import app.guitar.theory.ChordShape
import app.guitar.theory.ChordShapeGenerator
import app.guitar.theory.DrumBlock
import app.guitar.theory.EarWorkout
import app.guitar.theory.PercussionBuiltins
import app.guitar.theory.PercussionCatalog
import app.guitar.theory.PercussionInstrument
import app.guitar.theory.PercussionMeter
import app.guitar.theory.PercussionPattern
import app.guitar.theory.PercussionTiming
import app.guitar.theory.PitchClass
import app.guitar.theory.Progression
import app.guitar.theory.ScaleSubset
import app.guitar.theory.SwingModel
import app.guitar.theory.Tuning
import app.guitar.theory.Tunings
import app.guitar.theory.VoiceLeading
import app.guitar.theory.VoicingStyle
import app.guitar.theory.WorkoutSession
import app.guitar.theory.cavaquinhoVoicingPool
import app.guitar.theory.encodePresetTrack
import app.guitar.theory.materializedTemplate

/**
 * GOLDEN FIXTURES (backend review G2): the Kotlin theory engine's output for a fixed
 * set of inputs, written as JSON under `tools/goldens/`. The web port's verify area
 * `goldens` (chorect-web/test/verify/goldens.ts) reads the SAME files — inputs and
 * expected outputs — and asserts the TypeScript engine reproduces every value
 * exactly; [GoldensTest] fails the Gradle build when a committed file is stale
 * against this generator. Together they catch the lockstep class CI could not see:
 * a module changed on one platform with no hand-written parity assertion.
 *
 * Every file carries its own INPUTS next to the outputs, so the TS side never
 * re-declares them. Doubles are written as the shortest decimal that round-trips
 * ([shortestRoundTrip]: exact BigDecimal on the JVM, so the text does not depend on the
 * JDK's Double.toString; ECMAScript's shortest Number-to-String on JS), hence
 * `JSON.parse` yields the identical IEEE value.
 *
 * This object is common code: the JVM writes the files (`main` in jvmMain), and the
 * Kotlin/JS library re-renders them so CI can diff Kotlin/JS against the same files.
 *
 * Regenerate after any intended change:  ./gradlew.bat :theory:emitGoldens
 * Do not hand-edit the JSON.
 */
object Goldens {

    /** File name → JSON text, in a fixed order. */
    fun render(): Map<String, String> = linkedMapOf(
        "chord_symbols.json" to Json.render(chordSymbols()),
        "chord_shapes_guitar.json" to Json.render(chordShapesGuitar()),
        "chord_shapes_brute.json" to Json.render(chordShapesBrute()),
        "chord_shapes_cavaquinho.json" to Json.render(chordShapesCavaquinho()),
        "voice_leading.json" to Json.render(voiceLeading()),
        "swing.json" to Json.render(swing()),
        "grooves.json" to Json.render(grooves()),
        "caged.json" to Json.render(caged()),
        "ear_workout.json" to Json.render(earWorkout()),
        // Logic lifted out of the app's state classes (review G1): GoldensQuiz.
        "ear_quiz.json" to Json.render(GoldensQuiz.earQuiz()),
        "ear_settings.json" to Json.render(GoldensQuiz.earSettings()),
        "sessions.json" to Json.render(GoldensQuiz.sessions()),
        "drum_playback.json" to Json.render(GoldensQuiz.drumPlayback()),
        "cavaq_forms.json" to Json.render(GoldensQuiz.cavaqForms()),
    )

    // ---- Shared ------------------------------------------------------------------

    /** Tunings by the name the goldens use (the TS side maps the same names). */
    val TUNINGS: Map<String, Tuning> = linkedMapOf(
        "standard" to Tunings.standard,
        "dropD" to Tunings.dropD,
        "cavaqDgbd" to Tunings.cavaqDgbd,
        "cavaqDgbe" to Tunings.cavaqDgbe,
    )

    /** DISPLAY_FRETS of both apps: the neck every caller generates shapes for. */
    private const val FRETS = 14

    private fun shapeJson(s: ChordShape): List<Any?> =
        listOf(s.chordName, s.frets, s.cagedShape?.name, s.templateName)

    // ---- Chord symbols -------------------------------------------------------------

    private fun chordSymbols(): Map<String, Any?> {
        val qualities = ChordLibrary.qualities.values.map { q -> listOf(q.symbol, q.intervals.map { it.semitones }) }
        val aliases = listOf("4", "2", "M7", "Maj7", "mmaj7", "mMAJ7", "minmaj7", "sus", "7sus", "6/9", "69",
            "4add9", "M", "+", "aug7", "maj", "min", "m7b5", "xyz", "Δ", "-7", "ø")
        val symbols = ArrayList<String>()
        for (root in listOf("C", "F#", "Bb", "e", "Cb", "E#")) {
            for (q in ChordLibrary.qualities.keys) symbols.add(root + q)
        }
        for (a in aliases) symbols.add("G$a")
        symbols.addAll(listOf(
            "C/E", "C/G", "C/Bb", "C/B", "C/D", "C/A", "C/F", "C/F#", "C/Db", "C/Eb", "C/Ab",
            "Am/G", "Am/F#", "D/F#", "Bb/Ab", "G7/F", "G7/A", "Cm/Eb", "Cm/Bb", "Cm/B", "Cm/A",
            "Cmaj7/G", "Cmaj7/D", "Cm7/D", "C7/D", "C6/D", "Cdim/Bb", "Caug/Bb", "Caug/B",
            "C5/E", "C5/Eb", "C5/Bb", "Csus4/Bb", "Cmin/Bb", "Cmaj/B", "Fmaj7#11/E", "C6/9",
            "C6/9/E", "C69/E", "C/X", "C/", "/C", "", "   ", "  Dm7  ", "C / E", "C/ E", "Db/Cb",
            "H", "C#b", "Cmaj7/G/B", "c/e", "Ebm7b5/A", "F#m7/E", "Abmaj9/C", "B7b9/D#",
        ))
        val parses = symbols.map { sym ->
            val p = ChordLibrary.parseFull(sym)
            if (p == null) linkedMapOf<String, Any?>("sym" to sym, "ok" to false)
            else linkedMapOf(
                "sym" to sym, "ok" to true,
                "root" to p.root.value,
                "quality" to p.quality.symbol,
                "bass" to p.bass?.value,
                "effective" to p.effectiveQuality.symbol,
                "effectiveIntervals" to p.effectiveQuality.intervals.map { it.semitones },
                "inversion" to p.inversion,
                "impliesTone" to p.impliesTone,
            )
        }
        return linkedMapOf("qualities" to qualities, "parses" to parses)
    }

    // ---- Chord shapes ----------------------------------------------------------------

    private val ALL_ROOTS = (0..11).toList()
    private val SOME_ROOTS = listOf(0, 1, 4, 5, 7, 10)

    private fun shapeCase(tuning: String, style: VoicingStyle, root: Int, q: String, range: IntRange?): Map<String, Any?> {
        val shapes = ChordShapeGenerator(style = style)
            .shapesFor(PitchClass(root), ChordLibrary.qualities.getValue(q), TUNINGS.getValue(tuning), FRETS, range)
        // "in" = [tuning, style, root, quality, fretRange or null]
        return linkedMapOf(
            "in" to listOf(tuning, style.name, root, q, range?.let { listOf(it.first, it.last) }),
            "shapes" to shapes.map(::shapeJson),
        )
    }

    /** Canonical tables: CAGED (Standard) and jazz drop-2 (Shell) on standard tuning. */
    private fun chordShapesGuitar(): Map<String, Any?> {
        val cases = ArrayList<Map<String, Any?>>()
        for (style in listOf(VoicingStyle.Standard, VoicingStyle.Shell))
            for (q in ChordLibrary.qualities.keys) for (r in SOME_ROOTS) {
                val c = shapeCase("standard", style, r, q, null)
                // Qualities with no table fall to the brute-force generator (dozens of
                // grips each): two roots are enough there, keeping the file small.
                if ((c["shapes"] as List<*>).size <= 12 || r == 0 || r == 7) cases.add(c)
            }
        return linkedMapOf("frets" to FRETS, "cases" to cases)
    }

    /** The brute-force DFS generator: a restricted fret range, and a tuning with no tables. */
    private fun chordShapesBrute(): Map<String, Any?> {
        val cases = ArrayList<Map<String, Any?>>()
        val rangeQualities = listOf("", "m", "7", "maj7", "m7", "m7b5", "dim7", "9", "sus4", "6")
        for (q in rangeQualities) for (r in listOf(0, 9)) cases.add(shapeCase("standard", VoicingStyle.Standard, r, q, 5..9))
        for (q in listOf("", "m", "7", "m7b5")) cases.add(shapeCase("dropD", VoicingStyle.Standard, 2, q, null))
        cases.add(shapeCase("dropD", VoicingStyle.Shell, 2, "", null))
        return linkedMapOf("frets" to FRETS, "cases" to cases)
    }

    private fun chordShapesCavaquinho(): Map<String, Any?> {
        val cases = ArrayList<Map<String, Any?>>()
        for (tuning in listOf("cavaqDgbd", "cavaqDgbe"))
            for (q in ChordLibrary.qualities.keys) for (r in SOME_ROOTS) cases.add(shapeCase(tuning, VoicingStyle.Standard, r, q, null))
        // The comprehensive voice-leading pool (complete + rootless + shell grips).
        val pools = ArrayList<Map<String, Any?>>()
        for (tuning in listOf("cavaqDgbd", "cavaqDgbe"))
            for (q in listOf("", "m", "7", "maj7", "m7", "m7b5", "dim7", "6", "m6", "9", "13", "m9", "7b9"))
                for (r in listOf(0, 2, 7)) {
                    val pool = cavaquinhoVoicingPool(PitchClass(r), ChordLibrary.qualities.getValue(q), TUNINGS.getValue(tuning), FRETS)
                    // "in" = [tuning, root, quality]
                    pools.add(linkedMapOf("in" to listOf(tuning, r, q), "shapes" to pool.map(::shapeJson)))
                }
        return linkedMapOf("frets" to FRETS, "cases" to cases, "pools" to pools)
    }

    // ---- Voice leading ---------------------------------------------------------------

    private fun candidatesFor(sym: String, tuning: String): List<ChordShape> {
        val (root, q) = ChordLibrary.parse(sym) ?: return emptyList()
        val t = TUNINGS.getValue(tuning)
        return if (t.stringCount == 4) cavaquinhoVoicingPool(root, q, t, FRETS)
        else ChordShapeGenerator().shapesFor(root, q, t, FRETS)
    }

    private fun voiceLeading(): Map<String, Any?> {
        val progressions = listOf(
            listOf("C", "Am", "F", "G"),
            listOf("Dm7", "G7", "Cmaj7", "A7"),
            listOf("C", "A7", "Dm", "G7", "C"),
            listOf("Am", "Dm", "E7", "Am", "F", "E7"),
            listOf("Cmaj7", "Fmaj7", "Bm7b5", "E7", "Am7", "D7", "Gmaj7", "Cmaj7"),
            listOf("G", "N.C.", "C", "D7", "G"),
            listOf("Dm", "G7", "C6", "A7", "Dm", "G7", "C6", "G7"),
            listOf("E7", "A7", "E7", "B7", "A7", "E7"),
            listOf("Bb", "Gm", "Eb", "F7"),
            listOf("Fm7", "Bbm7", "Eb7", "Abmaj7", "Dbmaj7", "Dm7b5", "G7", "Cm"),
        )
        val cases = ArrayList<Map<String, Any?>>()
        for (tuning in listOf("standard", "cavaqDgbd")) for (prog in progressions) {
            val cands = prog.map { candidatesFor(it, tuning) }
            for (loop in listOf(false, true)) for (withKeys in listOf(false, true)) for (fixed in listOf(null, 1)) {
                val pick = VoiceLeading.bestPath(cands, loop = loop, fixedFirst = fixed, keys = if (withKeys) prog else null)
                val path = pick.mapIndexed { i, k -> k?.let { cands[i][it] } }
                cases.add(linkedMapOf(
                    "tuning" to tuning, "chords" to prog, "loop" to loop, "keys" to withKeys, "fixedFirst" to fixed,
                    "candidateCounts" to cands.map { it.size },
                    "pick" to pick,
                    "frets" to path.map { it?.frets },
                    "cost" to VoiceLeading.pathCost(path, loop),
                ))
            }
        }
        return linkedMapOf("frets" to FRETS, "cases" to cases)
    }

    // ---- Swing timing ----------------------------------------------------------------

    private fun swing(): Map<String, Any?> {
        val offsets = SwingModel.entries.map { m ->
            linkedMapOf(
                "model" to m.name,
                "rows" to listOf(0, 1, 10, 25, 33, 50, 66, 75, 100).map { p ->
                    listOf(p, (0..3).map { pos -> PercussionTiming.swingOffset(pos, p / 100.0, m) })
                },
            )
        }
        val meters = listOf(listOf(2, 2, 4, 16), listOf(1, 4, 4, 16), listOf(1, 3, 4, 8), listOf(1, 6, 8, 16), listOf(1, 2, 2, 8))
        val cases = ArrayList<Map<String, Any?>>()
        for (mt in meters) {
            val meter = PercussionMeter(mt[0], mt[1], mt[2], mt[3])
            val swingApplies = meter.beatUnit == 4 && meter.division == 16
            val models = if (swingApplies) SwingModel.entries.toList() else listOf(SwingModel.Default)
            val swings = if (swingApplies) listOf(0, 25, 33, 50, 100) else listOf(50)
            for (m in models) for (p in swings) for (bpm in listOf(60, 90, 137)) {
                val n = meter.totalSlots
                cases.add(linkedMapOf(
                    "meter" to mt, "model" to m.name, "swing" to p, "bpm" to bpm,
                    "slotMsExact" to PercussionTiming.slotMsExact(bpm, meter.division),
                    "onsetsExact" to (0..n).map { PercussionTiming.swungOnsetMsExact(it, bpm, p, meter, m) },
                    "slotMs" to (0 until n).map { PercussionTiming.swungSlotMs(it, bpm, p, meter, m) },
                ))
            }
        }
        return linkedMapOf("offsets" to offsets, "cases" to cases)
    }

    // ---- Drum grooves ----------------------------------------------------------------

    private fun instrumentJson(i: PercussionInstrument): Map<String, Any?> = linkedMapOf(
        "id" to i.id, "name" to i.displayName,
        "voices" to i.voices.map { listOf(it.glyph, it.displayName) },
        "selfChoke" to i.selfChoke,
    )

    private fun patternJson(p: PercussionPattern): Map<String, Any?> = linkedMapOf(
        "encoded" to p.encode(),
        "meter" to listOf(p.meter.bars, p.meter.beatsPerBar, p.meter.beatUnit, p.meter.division),
        "tracks" to p.instruments.map { i ->
            linkedMapOf("id" to i.id, "name" to i.displayName, "row" to p.grid.getValue(i.id))
        },
        "trackSwing" to p.instruments.mapNotNull { i -> p.trackSwing[i.id]?.let { listOf(i.id, it) } },
        "trackVolume" to p.instruments.mapNotNull { i -> p.trackVolume[i.id]?.let { listOf(i.id, it) } },
    )

    private fun grooves(): Map<String, Any?> {
        fun builtin(b: PercussionBuiltins.BuiltinPattern) = linkedMapOf(
            "name" to b.name, "bpm" to b.bpm,
            "pattern" to patternJson(b.pattern),
            "opening" to b.opening?.let(::patternJson),
        )
        val presets = PercussionBuiltins.PRESET_TRACKS.map { p ->
            linkedMapOf(
                "label" to p.label, "instrument" to p.instrument.id, "template" to p.template,
                "swing" to p.swing, "note" to p.note, "addsReturnDownbeat" to p.addsReturnDownbeat,
                "encoded" to encodePresetTrack(p),
            )
        }
        val blocks = BUILTIN_BLOCKS.map { enc ->
            val b = requireNotNull(DrumBlock.decode(enc)) { "bad built-in block $enc" }
            linkedMapOf(
                "encoded" to enc, "name" to b.name, "phraseCount" to b.phraseCount,
                "reencoded" to b.encode(),
                "tracks" to b.tracks.map { t ->
                    linkedMapOf(
                        "instrument" to t.instrument.id,
                        "opening" to t.opening?.label,
                        "cells" to t.cells.map { it?.label },
                        // The slot tables block playback actually sounds (return rule applied).
                        "played" to t.cells.indices.map { c ->
                            materializedTemplate(t.cells[c], t.cells[(c - 1 + b.phraseCount) % b.phraseCount])
                        },
                    )
                },
            )
        }
        return linkedMapOf(
            "catalog" to PercussionCatalog.ALL.map(::instrumentJson),
            "defaultKit" to PercussionCatalog.DEFAULT_KIT.map { it.id },
            "builtins" to PercussionBuiltins.ALL.map(::builtin),
            "study" to PercussionBuiltins.STUDY.map(::builtin),
            "presets" to presets,
            "blocks" to blocks,
        )
    }

    // ---- CAGED -----------------------------------------------------------------------

    private fun caged(): Map<String, Any?> {
        val t = Tunings.standard
        val explore = ArrayList<Map<String, Any?>>()
        for (tonic in ALL_ROOTS) for (mode in CagedMode.entries) for (subset in ScaleSubset.entries) {
            explore.add(linkedMapOf(
                "tonic" to tonic, "mode" to mode.name, "subset" to subset.name,
                "positions" to CagedScales.explorePositions(PitchClass(tonic), mode, subset, t).map { p ->
                    listOf(p.index, p.box.name, p.pattern, p.firstFret, p.lastFret,
                        p.notes.map { n -> listOf(n.position.stringIndex, n.position.fret, n.interval.semitones, n.isRoot) })
                },
            ))
        }
        val windows = ArrayList<List<Any?>>()
        for (tonic in ALL_ROOTS) for (box in CagedBox.entries) {
            val w = CagedScales.window(PitchClass(tonic), box, t)
            windows.add(listOf(tonic, box.name, w.first, w.last))
        }
        val triads = ALL_ROOTS.map { tonic ->
            listOf(tonic, CagedScales.triadRun(PitchClass(tonic), t).map { (q, s) ->
                listOf(q, s.strings, s.frets, s.bassInterval.semitones, s.inversion)
            })
        }
        return linkedMapOf(
            "tuning" to "standard",
            "practiceRun" to CagedScales.PRACTICE_RUN.map { listOf(it.box.name, it.mode.name, it.subset.name, it.pattern) },
            "windows" to windows,
            "explore" to explore,
            "triads" to triads,
        )
    }

    // ---- Ear workout -----------------------------------------------------------------

    private fun pairs(l: List<Pair<String, String>>) = l.map { listOf(it.first, it.second) }

    private fun progressionJson(p: Progression?): Any? = p?.let {
        linkedMapOf("mode" to it.mode.name, "degrees" to it.degrees, "dominantBars" to it.dominantBars.sorted())
    }

    private fun sessionJson(s: WorkoutSession): Map<String, Any?> = linkedMapOf(
        "number" to s.number, "title" to s.title,
        "song" to s.song?.let { linkedMapOf("title" to it.title, "artist" to it.artist, "version" to it.version) },
        "songNote" to s.songNote, "caveat" to s.caveat, "focus" to s.focus, "quality" to s.quality,
        "melody" to s.melody, "harmonization" to s.harmonization, "passGoal" to s.passGoal,
        "spoiler" to s.spoiler, "loop" to progressionJson(s.loop),
    )

    private fun earWorkout(): Map<String, Any?> = linkedMapOf(
        "masterGoals" to pairs(EarWorkout.MASTER_GOALS),
        "phases" to pairs(EarWorkout.PHASES),
        "profile" to pairs(EarWorkout.PROFILE),
        "bottlenecks" to EarWorkout.BOTTLENECKS,
        "globalRules" to EarWorkout.GLOBAL_RULES,
        "sessionFrame" to pairs(EarWorkout.SESSION_FRAME),
        "masteryRule" to EarWorkout.MASTERY_RULE,
        "harmonizationLadder" to EarWorkout.HARMONIZATION_LADDER,
        "timeScaling" to pairs(EarWorkout.TIME_SCALING),
        "expectedProgress" to pairs(EarWorkout.EXPECTED_PROGRESS),
        "berklee" to pairs(EarWorkout.BERKLEE),
        "futureGoals" to EarWorkout.FUTURE_GOALS,
        "trainDrills" to pairs(EarWorkout.TRAIN_DRILLS),
        "months" to EarWorkout.MONTHS.map { m ->
            linkedMapOf(
                "number" to m.number, "title" to m.title, "phase" to m.phase, "objective" to m.objective,
                "vocabulary" to m.vocabulary, "scope" to m.scope, "harmonizationRule" to m.harmonizationRule,
                "melodyStage" to m.melodyStage, "trainFocus" to m.trainFocus, "project" to m.project,
                "exam" to linkedMapOf("timeLimit" to m.exam.timeLimit, "requirements" to m.exam.requirements,
                    "passStandard" to m.exam.passStandard),
            )
        },
        "weeks" to EarWorkout.WEEKS.map { w ->
            linkedMapOf(
                "week" to w.week, "month" to w.month, "title" to w.title, "prediction" to w.prediction,
                "notGraded" to w.notGraded, "sessions" to w.sessions.map(::sessionJson),
            )
        },
        "revisionNotes" to EarWorkout.REVISION_NOTES,
    )
}

/**
 * Minimal deterministic JSON writer for the goldens: insertion-ordered objects, a
 * value stays on one line when it fits [WIDTH] columns (so each record is one diff
 * line), non-ASCII text is kept as UTF-8, and doubles use [double].
 */
internal object Json {
    private const val WIDTH = 140

    fun render(v: Any?): String = buildString { write(this, v, 0); append('\n') }

    private fun write(sb: StringBuilder, v: Any?, indent: Int) {
        val flat = compact(v)
        if (indent + flat.length <= WIDTH || (v !is Map<*, *> && v !is List<*>)) { sb.append(flat); return }
        val pad = " ".repeat(indent + 2)
        when (v) {
            is Map<*, *> -> {
                sb.append("{\n")
                v.entries.forEachIndexed { i, (k, value) ->
                    sb.append(pad).append(str(k as String)).append(": ")
                    write(sb, value, indent + 2)
                    sb.append(if (i == v.size - 1) "\n" else ",\n")
                }
                sb.append(" ".repeat(indent)).append('}')
            }
            is List<*> -> {
                sb.append("[\n")
                v.forEachIndexed { i, value ->
                    sb.append(pad)
                    write(sb, value, indent + 2)
                    sb.append(if (i == v.size - 1) "\n" else ",\n")
                }
                sb.append(" ".repeat(indent)).append(']')
            }
        }
    }

    private fun compact(v: Any?): String = when (v) {
        null -> "null"
        is Boolean -> v.toString()
        // Double FIRST: on Kotlin/JS every number passes `is Int` (typeof number), so a
        // Double tested after it printed via JS toString — exponent form for tiny values
        // (-1.13e-13), unlike the JVM's plain text. double() prints integral values as
        // integers, so an Int that lands here on JS renders the same. (drum_playback.json
        // holds such a value; CI's kotlin-js parity job pins this.)
        is Double -> double(v)
        is Int, is Long -> v.toString()
        is String -> str(v)
        is Map<*, *> -> v.entries.joinToString(", ", "{", "}") { (k, value) -> str(k as String) + ": " + compact(value) }
        is List<*> -> v.joinToString(",", "[", "]") { compact(it) }
        else -> error("unsupported golden value ${v::class}")
    }

    /** Shortest decimal that parses back to exactly [d], in plain (non-exponent) form. */
    fun double(d: Double): String {
        require(d.isFinite()) { "non-finite golden value $d" }
        if (d == kotlin.math.round(d) && kotlin.math.abs(d) < 1e15) return d.toLong().toString()
        return shortestRoundTrip(d)
    }

    private fun str(s: String): String = buildString {
        append('"')
        for (c in s) when {
            c == '"' -> append("\\\"")
            c == '\\' -> append("\\\\")
            c == '\n' -> append("\\n")
            c == '\r' -> append("\\r")
            c == '\t' -> append("\\t")
            c < ' ' -> append("\\u").append(c.code.toString(16).padStart(4, '0'))
            else -> append(c)
        }
        append('"')
    }
}

/**
 * Shortest decimal that parses back to exactly [d] (non-integer, finite), written
 * without an exponent. JVM: exact BigDecimal rounding (JDK-independent). JS: the
 * ECMAScript shortest round-trip conversion, expanded to plain form. Both pick the
 * fewest significant digits and, among those, the nearest - so the text is identical.
 */
internal expect fun shortestRoundTrip(d: Double): String
