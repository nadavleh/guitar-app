package app.guitar.theory

import kotlin.random.Random

/**
 * The pure question logic of the ear-training quizzes, lifted out of the app's
 * `EarTrainingState` so it is unit-testable without a UI or an audio engine (backend
 * review G1): question drawing, grading, miss recording (incl. the "save the exact
 * rendition on a miss" rule) and the small helpers the challenges share. The state class
 * keeps the observable fields and the audio jobs, and calls these.
 *
 * Draws take the caller's [Random] and consume it in exactly the order the state did, so
 * a seeded run is unchanged by the move.
 *
 * Mirror: chorect-web/src/theory/earQuiz.ts (`quiz*` functions, `QuizBarGrader`).
 */
object EarQuiz {

    /** Previous/Next history depth of the Note2Chord / Inversions / Aug-Dim trainers. */
    const val HISTORY_CAP = 32

    /** The base MIDI note of the block-tone fallback (a bar with no guitar voicing). */
    const val BLOCK_BASE_MIDI = 52

    fun degreesFor(mode: TrainingMode): Map<Int, DegreeInfo> =
        if (mode == TrainingMode.Major) EarTraining.MAJOR_DEGREES else EarTraining.MINOR_DEGREES

    // ---------------------------------------------------------------------------------
    // Progression challenge: answer options + grading
    // ---------------------------------------------------------------------------------

    /** The challenge asks for an extension (mix mode always does: bars vary in level). */
    fun needsExt(mixAll: Boolean, level: ChordTypeLevel): Boolean = mixAll || level != ChordTypeLevel.Triads

    /** Fixed 7ths (not mix): one key per degree carries the whole answer ("V7"). */
    fun combinedMode(mixAll: Boolean, level: ChordTypeLevel): Boolean = !mixAll && level == ChordTypeLevel.Sevenths

    /** Bar [i] sounds the harmonic-minor dominant (a major V / V7 in a minor key). */
    fun barIsDominant(prog: Progression?, mode: TrainingMode, i: Int): Boolean =
        mode == TrainingMode.Minor && prog?.dominantBars?.contains(i) == true

    /** The harmonic-minor dominant can be a bar, so its suffixes join the options. */
    fun dominantInPlay(mode: TrainingMode, harmonicMinor: Boolean, prog: Progression?): Boolean =
        mode == TrainingMode.Minor && (harmonicMinor || prog?.dominantBars?.isNotEmpty() == true)

    /** The extension suffix [info]'s degree takes with [quality] ("7", "maj9", "ø7"…). */
    fun extSuffix(info: DegreeInfo, quality: String): String =
        EarTraining.romanSuffix(info.roman, EarTraining.romanLabel(info.roman, quality)) ?: ""

    private fun extDegreeInfos(mode: TrainingMode, dominantInPlay: Boolean): List<DegreeInfo> =
        degreesFor(mode).values.toList() + (if (dominantInPlay) listOf(EarTraining.MINOR_DOMINANT) else emptyList())

    /** Distinct extension-label options for [mode] + [level]. Mix spans triad ("") + 7th +
     *  extended suffixes so every possible bar is answerable. Empty when none is asked. */
    fun extOptions(mode: TrainingMode, level: ChordTypeLevel, mixAll: Boolean, dominantInPlay: Boolean): List<String> {
        if (!needsExt(mixAll, level)) return emptyList()
        val infos = extDegreeInfos(mode, dominantInPlay)
        if (mixAll) {
            val labels = linkedSetOf("")   // "" = triad / no extension
            for (info in infos) {
                labels.add(extSuffix(info, info.seventhQuality))
                if (info.extendedOptions.isNotEmpty()) info.extendedOptions.forEach { labels.add(it.second) }
                else labels.add(extSuffix(info, info.extendedQuality))
            }
            return labels.sorted()
        }
        return infos.flatMap { info ->
            when (level) {
                ChordTypeLevel.Sevenths -> listOf(extSuffix(info, info.seventhQuality))
                ChordTypeLevel.Extended ->
                    if (info.extendedOptions.isNotEmpty()) info.extendedOptions.map { it.second }
                    else listOf(extSuffix(info, info.extendedQuality))
                else -> emptyList()
            }
        }.filter { it.isNotEmpty() }.distinct().sorted()
    }

    /** Extension suffixes offered after picking keyboard key [majorRelativeDegree] in
     *  Extended mode: only what is diatonic on THAT chord. Mix keeps the full union. */
    fun extOptionsForDegree(
        majorRelativeDegree: Int, mode: TrainingMode, level: ChordTypeLevel,
        mixAll: Boolean, dominantInPlay: Boolean,
    ): List<String> {
        if (mixAll || level != ChordTypeLevel.Extended) return extOptions(mode, level, mixAll, dominantInPlay)
        val deg = EarTraining.degreeFromMajorRelative(majorRelativeDegree, mode)
        val info = degreesFor(mode)[deg] ?: return emptyList()
        val own = if (info.extendedOptions.isNotEmpty()) info.extendedOptions.map { it.second }.distinct()
            else listOf(extSuffix(info, info.extendedQuality))
        // Degree 5 in minor may be the harmonic dominant (V7b9): offer its suffix too.
        if (deg != 5 || !dominantInPlay) return own
        val dom = EarTraining.MINOR_DOMINANT
        return (own + extSuffix(dom, dom.extendedQuality)).distinct()
    }

    /** Correct extension label of bar [i] (suffix of its Roman label), or "" if none. A
     *  harmonic-minor dominant bar strips the "V" prefix ("" / "7" / "7b9"). */
    fun correctExtLabel(prog: Progression?, mode: TrainingMode, resolved: List<ResolvedChord>, i: Int): String {
        val deg = prog?.degrees?.getOrNull(i) ?: return ""
        val info = if (barIsDominant(prog, mode, i)) EarTraining.MINOR_DOMINANT else degreesFor(mode)[deg] ?: return ""
        return resolved.getOrNull(i)?.romanLabel?.let { EarTraining.romanSuffix(info.roman, it) } ?: ""
    }

    /**
     * Grades the bars of ONE challenge question against the user's per-bar guesses
     * (degree 1..7 in the key's own mode, extension suffix, harmonic-dominant flag).
     */
    class BarGrader(
        val prog: Progression?,
        val mode: TrainingMode,
        val resolved: List<ResolvedChord>,
        val needsExt: Boolean,
        val guessDegree: List<Int?>,
        val guessExt: List<String?>,
        val guessDominant: List<Boolean>,
    ) {
        fun correctExtLabel(i: Int): String = correctExtLabel(prog, mode, resolved, i)

        /** null = bar not fully answered yet; true/false = correct/incorrect. The degree
         *  must match AND the major-V / natural-v choice must match the bar. */
        fun barCorrect(i: Int): Boolean? {
            val deg = prog?.degrees?.getOrNull(i) ?: return null
            val g = guessDegree.getOrNull(i) ?: return null
            if (needsExt && guessExt.getOrNull(i) == null) return null
            val degOk = g == deg && (guessDominant.getOrNull(i) == true) == barIsDominant(prog, mode, i)
            val extOk = !needsExt || guessExt.getOrNull(i) == correctExtLabel(i)
            return degOk && extOk
        }

        /** Every bar carries a verdict (false with no progression). */
        fun allAnswered(): Boolean {
            val n = prog?.degrees?.size ?: return false
            return (0 until n).all { barCorrect(it) != null }
        }

        /** Bars counted right when the question is finalized on Next / Prev: the
         *  "skip = credit" rule — a bar is right if answered correctly OR left with no
         *  degree at all. Null with no progression. */
        fun skipCreditCount(): Int? {
            val degrees = prog?.degrees ?: return null
            return degrees.indices.count { i -> barCorrect(i) == true || guessDegree.getOrNull(i) == null }
        }

        /** Once every bar is answered: the number right (the auto-mark). Null while any
         *  bar is still open, or with no progression. */
        fun autoMarkCount(): Int? {
            val degrees = prog?.degrees ?: return null
            for (i in degrees.indices) if (barCorrect(i) == null) return null
            return degrees.indices.count { barCorrect(it) == true }
        }
    }

    /** Progressions right out of the round: every bar right AND not sent to the Drill
     *  list ("Mark wrong" counts as a miss). */
    fun score(answers: List<Boolean?>, missed: Set<Int>): Int =
        answers.indices.count { answers[it] == true && it !in missed }

    /** The question at [index] is counted as a miss on Next: a diatonic question, in
     *  range, not yet recorded, and finalized wrong. */
    fun shouldRecordMiss(special: Boolean, index: Int, total: Int, recorded: Set<Int>, answers: List<Boolean?>): Boolean =
        !special && index in 0 until total && index !in recorded && answers.getOrNull(index) == false

    /** "Mark wrong" may put the current question on the Drill list. */
    fun canMarkWrong(special: Boolean, active: Boolean, index: Int, total: Int, recorded: Set<Int>): Boolean =
        !special && active && index in 0 until total && index !in recorded

    // ---------------------------------------------------------------------------------
    // Degree keyboard
    // ---------------------------------------------------------------------------------

    /** The 7 keys of the shown Roman row, each paired with the relative-major degree it
     *  answers as. In fixed-7ths mode the key shows the 7th (the key IS the answer). */
    fun keyboardKeys(minor: Boolean, combined: Boolean): List<Pair<Int, String>> {
        val mode = if (minor) TrainingMode.Minor else TrainingMode.Major
        val map = degreesFor(mode)
        return (1..7).map { pos ->
            val info = map[pos]
            val roman = info?.roman ?: pos.toString()
            val label = if (combined && info != null) EarTraining.romanLabel(info.roman, info.seventhQuality) else roman
            EarTraining.majorRelativeDegree(pos, mode) to label
        }
    }

    /** A committed keyboard answer: the degree in the key's own mode, the extension to
     *  store ([ext] null = leave the bar's extension as it was) and the square's label. */
    data class KeyboardAnswer(val degree: Int, val ext: String?, val label: String)

    fun keyboardAnswer(
        majorRelativeDegree: Int, roman: String, ext: String?, dominant: Boolean,
        mode: TrainingMode, combined: Boolean, needsExt: Boolean,
    ): KeyboardAnswer {
        val deg = EarTraining.degreeFromMajorRelative(majorRelativeDegree, mode)
        val info = if (dominant) EarTraining.MINOR_DOMINANT else degreesFor(mode)[deg]
        return when {
            // roman already carries the 7th in combined mode (keyboardKeys).
            combined -> KeyboardAnswer(deg, if (info != null) extSuffix(info, info.seventhQuality) else "", roman)
            needsExt -> KeyboardAnswer(deg, ext ?: "", EarTraining.joinRoman(roman, ext ?: ""))
            else -> KeyboardAnswer(deg, null, roman)
        }
    }

    // ---------------------------------------------------------------------------------
    // Question drawing
    // ---------------------------------------------------------------------------------

    /** The modes a fresh question may be in (Major when both are off). */
    fun questionModes(includeMajor: Boolean, includeMinor: Boolean): List<TrainingMode> = buildList {
        if (includeMajor) add(TrainingMode.Major)
        if (includeMinor) add(TrainingMode.Minor)
    }.ifEmpty { listOf(TrainingMode.Major) }

    /** A fresh question's mode: the I→iii drill is major-only (no draw), otherwise a
     *  random allowed mode. */
    fun freshQuestionMode(includeMajor: Boolean, includeMinor: Boolean, iiiFocus: Boolean, rng: Random): TrainingMode {
        val candidates = questionModes(includeMajor, includeMinor)
        return if (iiiFocus) TrainingMode.Major else candidates[rng.nextInt(candidates.size)]
    }

    /** The question key: the fixed key, else a random one. */
    fun questionKey(fixedKey: PitchClass?, rng: Random): PitchClass = fixedKey ?: PitchClass(rng.nextInt(12))

    /**
     * Weighted draw from the tracked Drill list ([pool] = progression key → miss count, in
     * the store's order): missed 3× is three times as likely as once. Avoids [lastKey]
     * when the pool allows. Null when nothing usable is tracked.
     */
    fun pickDrillProgression(pool: List<Pair<String, Int>>, lastKey: String?, rng: Random): Pair<String, Progression>? {
        val usablePool = pool.mapNotNull { (k, count) ->
            val prog = EarTraining.progressionFromKey(k)
            if (prog != null && count > 0) Triple(k, count, prog) else null
        }
        if (usablePool.isEmpty()) return null
        val usable = if (usablePool.size >= 2) usablePool.filter { it.first != lastKey } else usablePool
        val total = usable.sumOf { it.second }
        var r = rng.nextInt(total)
        var picked = usable.last()
        for (e in usable) { if (r < e.second) { picked = e; break }; r -= e.second }
        return picked.first to picked.third
    }

    // ---------------------------------------------------------------------------------
    // Fresh questions: never one already asked, never chords just heard
    // ---------------------------------------------------------------------------------

    /** Draws tried before settling for the least revealing one. */
    const val FRESH_DRAW_TRIES = 200

    /** A chord as the ear remembers it: root pitch class × 2, + 1 when its third is minor
     *  (Am, Am7 and Am9 are one chord to the ear; A and A7 another). Null if unparsable. */
    fun heardChordId(symbol: String): Int? {
        val (root, q) = ChordLibrary.parse(symbol) ?: return null
        val semis = q.intervals.map { it.semitones % 12 }
        return root.value * 2 + if (3 in semis && 4 !in semis) 1 else 0
    }

    /** How much a candidate question gives away: 100 when its progression was already
     *  asked ([usedKeys]), plus 1 per chord it shares with the question just heard. */
    fun freshQuestionCost(prog: Progression, resolved: List<ResolvedChord>, usedKeys: Set<String>, previous: List<ResolvedChord>): Int {
        val prev = previous.mapNotNull { heardChordId(it.symbol) }.toSet()
        val shared = resolved.mapNotNull { heardChordId(it.symbol) }.toSet().count { it in prev }
        return (if (EarTraining.progressionKey(prog) in usedKeys) 100 else 0) + shared
    }

    /** [draw] until a candidate costs 0, at most [FRESH_DRAW_TRIES] times; else the
     *  cheapest one (the first on ties). With a fixed key the tonic is usually shared. */
    fun <T> drawFresh(draw: () -> T, cost: (T) -> Int): T {
        var best = draw()
        var bestCost = cost(best)
        var tries = 1
        while (bestCost > 0 && tries < FRESH_DRAW_TRIES) {
            val c = draw()
            val k = cost(c)
            if (k < bestCost) { best = c; bestCost = k }
            tries++
        }
        return best
    }

    // ---------------------------------------------------------------------------------
    // Misses: the take actually heard, and the drill that replays it
    // ---------------------------------------------------------------------------------

    /** Close-position block tones of [symbol] from [base] + root; null if unparseable. */
    fun blockMidis(symbol: String, base: Int = BLOCK_BASE_MIDI): List<Int>? {
        val (root, q) = ChordLibrary.parse(symbol) ?: return null
        val rootMidi = base + root.value
        return q.intervals.map { rootMidi + it.semitones }
    }

    /**
     * The rendition of a missed question exactly as it sounded: its key and, per bar, the
     * resolved symbol + the pitches the loop played ([voiced] = the voice-led shape's
     * pitches, null where the bar had no shape and fell back to block tones). Null when a
     * bar can't be voiced at all. Saving THIS (not the progression alone) is the
     * "save exact rendition on miss" rule: octave placement is often the whole difficulty.
     */
    fun missedTake(keyPc: Int, symbols: List<String>, voiced: List<List<Int>?>): EarTraining.MissedTake? {
        val bars = symbols.mapIndexed { i, sym ->
            val midis = voiced.getOrNull(i) ?: blockMidis(sym) ?: return null
            EarTraining.MissedBar(sym, midis)
        }
        return EarTraining.MissedTake(keyPc, bars)
    }

    /** The stored take for a drill, when it decodes and matches the progression's bars. */
    fun drillTake(raw: String?, prog: Progression): EarTraining.MissedTake? =
        raw?.let { EarTraining.MissedTake.decode(it) }?.takeIf { it.bars.size == prog.degrees.size }

    /** The drill's key: the take's (as heard), else the canonical C major / A minor. */
    fun drillTonic(prog: Progression, take: EarTraining.MissedTake?): PitchClass =
        take?.let { PitchClass.of(it.keyPc) }
            ?: if (prog.mode == TrainingMode.Major) PitchClass.of(0) else PitchClass.of(9)

    /** [fresh] (the progression resolved today) with each bar's SYMBOL replaced by the
     *  take's, and its Roman re-derived from that symbol — an extension the quiz rolled
     *  is drilled as heard. Without a take, [fresh] unchanged. */
    fun drillResolve(fresh: List<ResolvedChord>, prog: Progression, take: EarTraining.MissedTake?): List<ResolvedChord> {
        if (take == null) return fresh
        return fresh.mapIndexed { i, rc ->
            val sym = take.bars[i].symbol
            ChordLibrary.parse(sym)?.let { (root, q) ->
                rc.copy(symbol = sym, root = root,
                    romanLabel = EarTraining.romanLabelForQuality(prog, i, q.symbol) ?: rc.romanLabel)
            } ?: rc
        }
    }

    /**
     * The pitches each drill bar plays: a forced inversion ([inversions] non-null) is a
     * close voicing from 48 + root; "auto" is the take's pitches AS HEARD when there are
     * any, else [earMidis] of the voice-led [shapes] entry, else block tones.
     */
    fun <S> drillBarMidis(
        resolved: List<ResolvedChord>, inversions: List<Int?>, shapes: List<S?>,
        take: EarTraining.MissedTake?, earMidis: (S) -> List<Int>,
    ): List<List<Int>> = resolved.mapIndexed { i, rc ->
        val parsed = ChordLibrary.parse(rc.symbol) ?: return@mapIndexed emptyList()
        val (root, q) = parsed
        val inv = inversions.getOrNull(i)
        if (inv != null) return@mapIndexed Inversions.midis(48 + root.value, q, inv)
        val shape = shapes.getOrNull(i) ?: return@mapIndexed q.intervals.map { BLOCK_BASE_MIDI + root.value + it.semitones }
        take?.bars?.getOrNull(i)?.midis?.takeIf { it.isNotEmpty() } ?: earMidis(shape)
    }

    /** Inversions of [symbol]'s chord (root..n-1); 0 if unparseable. */
    fun inversionCountOf(symbol: String): Int =
        ChordLibrary.parse(symbol)?.let { Inversions.count(it.second) } ?: 0

    /** A drill bar's override cycle: auto → root → 1st → … → last → auto. */
    fun nextDrillInversion(cur: Int?, count: Int): Int? =
        if (cur == null) 0 else if (cur + 1 >= count) null else cur + 1

    /** "All bars to inversion [inv]", clamped to what a bar with [count] inversions has. */
    fun clampDrillInversion(inv: Int?, count: Int): Int? =
        if (inv == null) null else minOf(inv, maxOf(count - 1, 0))

    // ---------------------------------------------------------------------------------
    // Interval challenge
    // ---------------------------------------------------------------------------------

    /** One asked interval question as it stands — kept so ‹ Prev can revisit it. */
    data class IntervalQuestion(
        val key: PitchClass, val questionMode: TrainingMode, val semitones: Int, val ascending: Boolean,
        val step: Int?, val guess: Int?, val answered: Boolean, val missRecorded: Boolean = false,
    )

    /** One interval draw: direction, heard size, and the scale step (null = chromatic). */
    data class IntervalDraw(val ascending: Boolean, val semitones: Int, val step: Int?)

    /** Score of an interval round: answered questions whose guess is the asked size. */
    fun intervalScore(log: List<IntervalQuestion>): Int = log.count { it.answered && it.guess == it.semitones }

    /** [q] was answered wrong and its miss is not saved yet. */
    fun intervalMissToRecord(q: IntervalQuestion?): Boolean {
        if (q == null) return false
        val g = q.guess
        return q.answered && g != null && g != q.semitones && !q.missRecorded
    }

    /** Tonic MIDI of key [keyPc], anchored near C4 (F#3..F4) so both directions stay audible. */
    fun intervalTonicMidi(keyPc: Int): Int = 60 + ((keyPc + 6) % 12 - 6)

    /** The selected steps that apply to the shown boxes (the defaults when none do). */
    fun intervalActiveSteps(steps: Set<Int>, scaleSteps: Set<Int>): Set<Int> =
        steps.intersect(IntervalTrainer.BOX_STEPS.toSet()).ifEmpty { scaleSteps }

    /**
     * Draw the next interval question (never the same size as [previous] when avoidable):
     * from the saved misses ([missStats], weighted, in the direction each was missed) when
     * that list is non-empty, else from the active scale steps (diatonic) or all sizes
     * (chromatic) in [direction].
     */
    fun drawInterval(
        source: IntervalSource, direction: IntervalDirection, activeSteps: Set<Int>, includeUnison: Boolean,
        missStats: List<IntervalMissStat>, previous: Int?, rng: Random,
    ): IntervalDraw = IntervalTrainer.drawAvoiding(previous, { it.semitones }) {
        IntervalMisses.weightedPick(missStats, rng.nextDouble())?.let { m ->
            // Diatonic keeps the key's scale step (stepSemitones is its own inverse).
            val step = if (source == IntervalSource.Diatonic) IntervalTrainer.stepSemitones(m.asked, m.ascending) else null
            return@drawAvoiding IntervalDraw(m.ascending, m.asked, step)
        }
        val up = when (direction) {
            IntervalDirection.Ascending -> true
            IntervalDirection.Descending -> false
            IntervalDirection.Mixed -> rng.nextBoolean()
        }
        if (source == IntervalSource.Diatonic) {
            val pool = activeSteps.sorted()
            val step = pool[rng.nextInt(pool.size)]
            IntervalDraw(up, IntervalTrainer.stepSemitones(step, up), step)
        } else {
            val lo = if (includeUnison) 0 else 1
            IntervalDraw(up, lo + rng.nextInt(IntervalTrainer.INTERVALS.size - lo), null)   // lo..12
        }
    }

    // ---------------------------------------------------------------------------------
    // Chord flavor, inversions, aug/dim, Note2Chord
    // ---------------------------------------------------------------------------------

    /** Diatonic (degree, quality) pairs of [mode] — triad, 7th and extended per degree —
     *  keeping only [allowed] qualities when given. */
    fun flavorCandidates(mode: TrainingMode, allowed: Set<String>?): List<Pair<Int, String>> {
        val out = ArrayList<Pair<Int, String>>()
        for ((deg, info) in degreesFor(mode)) {
            val quals = linkedSetOf(info.triadQuality, info.seventhQuality)
            if (info.extendedOptions.isNotEmpty()) info.extendedOptions.forEach { quals.add(it.first) }
            else quals.add(info.extendedQuality)
            for (q in quals) if (allowed == null || q in allowed) out.add(deg to q)
        }
        return out
    }

    /** Guess/audition flavors: diatonic in [mode], enabled, for [forDegree] when given,
     *  in [palette] order; the whole enabled palette when that is empty. */
    fun flavorQualityOptions(palette: List<String>, mode: TrainingMode, allowed: Set<String>, forDegree: Int?): List<String> {
        val candidates = flavorCandidates(mode, allowed)
        val diatonic = (if (forDegree != null) candidates.filter { it.first == forDegree } else candidates)
            .map { it.second }.toSet()
        val ordered = palette.filter { it in diatonic }
        return ordered.ifEmpty { palette.filter { it in allowed } }
    }

    data class FlavorDraw(val key: PitchClass, val mode: TrainingMode, val degree: Int, val quality: String)

    /** A flavor question: key, then mode, then a diatonic chord the user enabled (all
     *  diatonic chords when the palette excludes every one). */
    fun drawFlavor(
        fixedKey: PitchClass?, includeMajor: Boolean, includeMinor: Boolean, allowed: Set<String>, rng: Random,
    ): FlavorDraw {
        val key = questionKey(fixedKey, rng)
        val modes = questionModes(includeMajor, includeMinor)
        val mode = modes[rng.nextInt(modes.size)]
        val candidates = flavorCandidates(mode, allowed).ifEmpty { flavorCandidates(mode, null) }
        val (deg, qual) = candidates[rng.nextInt(candidates.size)]
        return FlavorDraw(key, mode, deg, qual)
    }

    fun flavorGuessCorrect(guessDegree: Int?, guessQuality: String?, degree: Int, quality: String): Boolean =
        guessDegree == degree && guessQuality == quality

    /** Inversions of quality [symbol] (3 for an unknown one, like the trainer's default). */
    fun invCount(symbol: String): Int = ChordLibrary.qualities[symbol]?.let { Inversions.count(it) } ?: 3

    data class InversionDraw(val root: PitchClass, val quality: String, val inversion: Int)

    /** An inversions question: quality from [allowed] (root triad when empty), root, inversion. */
    fun drawInversion(allowed: Set<String>, rng: Random): InversionDraw {
        val pool = allowed.ifEmpty { setOf("") }.toList()
        val quality = pool[rng.nextInt(pool.size)]
        val root = PitchClass(rng.nextInt(12))
        return InversionDraw(root, quality, rng.nextInt(invCount(quality)))
    }

    /** Right: exact, or any inversion of a symmetric chord. False with no guess. */
    fun inversionGuessCorrect(guess: Int?, quality: String, inversion: Int): Boolean {
        val g = guess ?: return false
        val q = ChordLibrary.qualities[quality] ?: return g == inversion
        return Inversions.isCorrectGuess(q, g, inversion)
    }

    /** An aug/dim question: quality from [allowed] (aug + dim when empty), then root. */
    fun drawAugDim(allowed: Set<String>, rng: Random): Pair<PitchClass, String> {
        val pool = allowed.ifEmpty { setOf("aug", "dim") }.toList()
        val quality = pool[rng.nextInt(pool.size)]
        return PitchClass(rng.nextInt(12)) to quality
    }

    /** "Augmented" / "Diminished" family of an aug/dim-trainer quality. */
    fun augDimFamily(sym: String): String =
        if (sym.startsWith("aug") || sym == "7#5" || sym == "maj7#5") "Augmented" else "Diminished"

    /** Close tones of quality [symbol] on [rootPc] from [BLOCK_BASE_MIDI]; empty if unknown. */
    fun qualityMidis(rootPc: Int, symbol: String): List<Int> {
        val q = ChordLibrary.qualities[symbol] ?: return emptyList()
        return q.intervals.map { BLOCK_BASE_MIDI + rootPc + it.semitones }
    }

    /** Note2Chord answer labels across major + minor diatonic test notes. */
    fun n2cAnswerOptions(): List<String> =
        (N2cChallenge.MAJOR_TEST_OFFSETS + N2cChallenge.MINOR_TEST_OFFSETS).distinct().sorted().map { N2cChallenge.label(it) }

    /** The pitch of [testPc] that sits just above the chord (highest note + 4, searched
     *  outward, up first). */
    fun nearestMidiAboveChord(testPc: Int, chordMidis: List<Int>): Int {
        val target = (chordMidis.maxOrNull() ?: 60) + 4
        for (delta in 0..12) {
            for (sign in intArrayOf(+1, -1)) {
                val candidate = target + sign * delta
                if (candidate in 0..127 && ((candidate % 12) + 12) % 12 == testPc) return candidate
            }
        }
        return 60 + testPc
    }

    /**
     * Append [item] to a Previous/Next [history] whose cursor is [index]: forward entries
     * past the cursor are dropped (we branched off), the oldest falls off past
     * [HISTORY_CAP]. Returns the new cursor (the last entry).
     */
    fun <T> pushHistory(history: MutableList<T>, index: Int, item: T): Int {
        while (history.lastIndex > index && history.isNotEmpty()) history.removeAt(history.lastIndex)
        history.add(item)
        if (history.size > HISTORY_CAP) history.removeAt(0)
        return history.lastIndex
    }
}
