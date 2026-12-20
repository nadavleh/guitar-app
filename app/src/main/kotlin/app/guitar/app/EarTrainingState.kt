package app.guitar.app

import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import app.guitar.audio.AudioEngine
import app.guitar.audio.ChordGains
import app.guitar.audio.CueBeep
import app.guitar.audio.Timbre
import app.guitar.theory.BarConfusion
import app.guitar.theory.CarMode
import app.guitar.theory.TroubleDrill
import app.guitar.theory.TroubleItem
import app.guitar.theory.CarSchedule
import app.guitar.theory.CarStep
import app.guitar.theory.ChordTiming
import app.guitar.theory.ScriptSource
import app.guitar.theory.ScriptStep
import app.guitar.theory.ChordLibrary
import app.guitar.theory.ChordShapeGenerator
import app.guitar.theory.ChordTypeLevel
import app.guitar.theory.EarTraining
import app.guitar.theory.EarQuiz
import app.guitar.theory.EarSettings
import app.guitar.theory.EarSettingsCodec
import app.guitar.theory.EarRuns
import app.guitar.theory.EarRunsCodec
import app.guitar.theory.IntervalChoice
import app.guitar.theory.IntervalRun
import app.guitar.theory.ProgRun
import app.guitar.theory.ProgRunQuestion
import app.guitar.theory.ScoreRun
import app.guitar.theory.IntervalDirection
import app.guitar.theory.IntervalMiss
import app.guitar.theory.IntervalMisses
import app.guitar.theory.IntervalSongs
import app.guitar.theory.IntervalSource
import app.guitar.theory.IntervalTrainer
import app.guitar.theory.NoteSpeller
import app.guitar.theory.PitchClass
import app.guitar.theory.ProgFocus
import app.guitar.theory.Progression
import app.guitar.theory.ResolvedChord
import app.guitar.theory.TrainingMode
import app.guitar.theory.Tuning
import app.guitar.theory.VoicingStyle
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.random.Random
import app.guitar.theory.eShapeOrFirst

/**
 * State + scheduler for the Ear-Training screen.
 *
 * Holds two independent sub-states:
 *   - Progression trainer: a 4-bar Roman-numeral progression that loops at BPM
 *     until the user requests "next". Per-slot reveal flags control whether
 *     each chord's label is shown to the user.
 *   - Note2Chord trainer: a single (triad, test-note) challenge. The chord
 *     plays as a block, then ~700 ms later the test note plays on top. The
 *     user reveals the answer label after attempting to identify it.
 */
@Stable
class EarTrainingState(
    private val audio: AudioEngine,
    private val scope: CoroutineScope,
    /** Returns the current tuning — used to find a guitar-friendly voicing. */
    private val tuningProvider: () -> Tuning,
    /** Returns the current ring-sustain ms — used for the test-note duration. */
    private val sustainProvider: () -> Int,
    /** Returns the current strum spread in ms (0 = struck at once). */
    private val strumProvider: () -> Int = { 30 },
    /** Called once when a progression challenge finishes, with the final bar score,
     *  the max possible bar score, and the wall-clock duration in ms. */
    private val onProgressionChallengeComplete: (score: Int, total: Int, durationMs: Long) -> Unit =
        { _, _, _ -> },
    /** Called once when any OTHER challenge finishes (kind = "inversions" / "augdim" /
     *  "flavor" / "intervals" / "note2chord") — feeds the per-kind stats. */
    private val onChallengeComplete: (kind: String, score: Int, total: Int, durationMs: Long) -> Unit =
        { _, _, _, _ -> },
    /** Called once per wrongly-answered progression when a Progression Challenge ends. */
    private val onProgressionMistake: (progKey: String) -> Unit = { },
    /** Snapshot of the tracked mistake counts (progressionKey → times missed) — the pool
     *  the "Drill list" challenge source draws from. */
    private val progressionMistakesProvider: () -> Map<String, Int> = { emptyMap() },
    /** Called with the same progKey as [onProgressionMistake], carrying the rendition the
     *  user actually heard ([EarTraining.MissedTake], encoded) so the drill can replay the
     *  exact key + octaves rather than re-voicing from scratch. */
    private val onProgressionMistakeTake: (progKey: String, encoded: String) -> Unit = { _, _ -> },
    /** The stored take for a progKey, or null when none was ever recorded (drill then
     *  falls back to generating a voicing, as it did before takes existed). */
    private val progressionMistakeTakeProvider: (progKey: String) -> String? = { null },
    /** Called once per wrongly-answered interval question (on Next / finish / quit), with
     *  the exact rendition heard — saved on the device for the misses list. */
    private val onIntervalMiss: (IntervalMiss) -> Unit = { },
    /** Snapshot of every saved interval miss — the pool the "Only my misses" draw uses. */
    private val intervalMissesProvider: () -> List<IntervalMiss> = { emptyList() },
    /** Called with the wrong bars of a question counted as a miss (the trouble drill's evidence). */
    private val onBarConfusions: (List<BarConfusion>) -> Unit = { },
    /** Snapshot of every saved wrong bar. */
    private val barConfusionsProvider: () -> List<BarConfusion> = { emptyList() },
    /** Speaks a chord label aloud in car mode at a 0..1 volume (see `Speaker`), or does
     *  nothing on a device with no TTS engine. An EMPTY string means "stop talking now".
     *  Injected rather than constructed here so this class stays Context-free. */
    private val speak: (String, Float) -> Unit = { _, _ -> },
) {
    /** Per-kind challenge start time, for duration in the recorded stats. */
    private val kindChallengeStart = HashMap<String, Long>()
    /** Time spent on each running challenge up to its last Next — what is saved, so the time
     *  the app was closed does not count. Set on question changes only, never ticking. */
    private val kindElapsed = HashMap<String, Long>()
    private fun markChallengeStart(kind: String, elapsedMs: Long = 0L) {
        kindChallengeStart[kind] = System.currentTimeMillis() - elapsedMs
        kindElapsed[kind] = elapsedMs
    }
    private fun markElapsed(kind: String) {
        kindChallengeStart[kind]?.let { kindElapsed[kind] = System.currentTimeMillis() - it }
    }
    private fun reportChallengeDone(kind: String, score: Int, total: Int) {
        val started = kindChallengeStart.remove(kind) ?: System.currentTimeMillis()
        onChallengeComplete(kind, score, total, System.currentTimeMillis() - started)
    }

    // ---- Voicing / variety options (apply to progression playback & generation) ----
    /** Use shell (jazz drop-2) voicings for ear-training chords. */
    var earShellVoicing by mutableStateOf(true)   // shell voicings (root+3rd+7th) default for now
    /** Mix everything: randomize chord-type level (triad/7th/extended) per bar AND
     *  randomize voicing (standard/shell) per chord. Overrides the single selections. */
    var earMixAll by mutableStateOf(false)

    /** Include the harmonic-minor progressions (major V / V7 → i cadences) in the minor
     *  generator pool + library. Default on. When off, minor uses only the natural-minor set. */
    var earHarmonicMinor by mutableStateOf(true)

    /** Voicing pick usable mid-challenge: 0 Standard, 1 Shell, 2 Mix all. Standard / Shell
     *  re-voice the current progression at once (same chords, so the answers stay valid).
     *  Mix also randomizes chord types, so during a challenge it applies from the next
     *  question; outside one it re-resolves the current progression too. */
    fun setEarVoicing(choice: Int) {
        when (choice) {
            0 -> { earShellVoicing = false; earMixAll = false }
            1 -> { earShellVoicing = true; earMixAll = false }
            else -> {
                earMixAll = true
                if (!challengeActive) reresolveCurrent()
            }
        }
        ensureProgShapes()
    }

    /** Voicing style for the next chord, honoring shell / mix settings. */
    private fun earStyle(): VoicingStyle = when {
        earMixAll -> if (rng.nextBoolean()) VoicingStyle.Shell else VoicingStyle.Standard
        earShellVoicing -> VoicingStyle.Shell
        else -> VoicingStyle.Standard
    }
    // ---------- Progression trainer ----------

    var progSubMode by mutableStateOf(EarSubMode.Intervals)   // opens on the descending major+minor interval challenge

    /** Practice (free play) vs Challenge (scored rounds) — applies to the active tab. */
    var earMode by mutableStateOf(EarMode.Challenge)

    /** Switch tabs: reset to Practice and stop any audio so modes don't bleed together. */
    fun switchTab(sub: EarSubMode) {
        progSubMode = sub
        // Progressions and Intervals land on the scored Challenge; every other tab on Practice.
        earMode = if (sub == EarSubMode.Progression || sub == EarSubMode.Intervals) EarMode.Challenge else EarMode.Practice
        stopLoop()
        stopDrill()
        libraryStop()   // Workout's "Hear the loop" must not play on over other tabs
    }

    /** Whether the user wants Major mode in the rotation. */
    var includeMajor by mutableStateOf(true)
    /** Whether the user wants Minor mode in the rotation. Default off: the app
     *  opens in major-triads-only for the simplest starting point. */
    var includeMinor by mutableStateOf(true)
    /** Triads vs Sevenths vs Extended. Default Triads (simplest). */
    var chordTypeLevel by mutableStateOf(ChordTypeLevel.Sevenths)
    /** Null = random key each round. Non-null = always use this key. */
    var fixedKey by mutableStateOf<PitchClass?>(null)
    /** BPM for progression loop. */
    var progBpm by mutableStateOf(140)

    /** Current progression state. */
    var progKey by mutableStateOf(PitchClass.C)
    var progMode by mutableStateOf(TrainingMode.Major)
    /** Net semitones the current progression has been transposed from its generated
     *  key (0 = as generated). Reset when a fresh progression/question is drawn. */
    var progTranspose by mutableStateOf(0)
        private set
    var progProgression by mutableStateOf<Progression?>(null)
    var progResolved by mutableStateOf<List<ResolvedChord>>(emptyList())
    var progBarRevealed by mutableStateOf<Set<Int>>(emptySet())  // indices 0..3
    var keyRevealed by mutableStateOf(false)
    var modeRevealed by mutableStateOf(false)
    var isLooping by mutableStateOf(false)
    var currentBar by mutableStateOf(0)

    /** How many progressions have been generated in normal Progression training
     *  (excludes Challenge re-rolls). Shown as a small counter to the user. */
    var progressionCount by mutableStateOf(0)
        private set

    private var loopJob: Job? = null
    private val rng = Random.Default

    /** Voice-led shapes for the CURRENT progression, one per bar — built once (per
     *  progression/voicing/tuning) so the loop AND every slot button sound the identical
     *  voicing. See [ensureProgShapes]. */
    private var progShapes: List<app.guitar.theory.ChordShape?> = emptyList()
    private var progShapesSig: String = ""

    /** Live broadcast: the shape currently being played by the progression looper.
     *  Compose can observe this to display the chord on the fretboard. */
    var currentPlayingShape by mutableStateOf<app.guitar.theory.ChordShape?>(null)
        private set

    /** The most-recently-sounded shape, persisted across stopLoop() so the optional
     *  fretboard panel keeps showing what was last heard. Updated by both the loop
     *  and per-bar play taps. */
    var lastShownShape by mutableStateOf<app.guitar.theory.ChordShape?>(null)
        private set

    /** Whether the fretboard panel under the progression cards is visible. */
    var showFretboard by mutableStateOf(false)

    /** Zoom/pan camera for the progression fretboard panel — hoisted here so the
     *  view keeps its zoom across the show/hide toggle (and screen re-entry). */
    val progFretboardCamera = FretboardCamera()

    /** Boost the ROOT of each ear-training chord: it is played separately and louder
     *  than the other voices, so the bass note stands out of the strum. */
    var earBoostTonic by mutableStateOf(false)

    // Always-on subtle bass-string emphasis for ear-training chords (independent of
    // the earBoostTonic root-emphasis toggle): the lowest note of a voicing is ~40%
    // louder, tapering to none at the top, so chords sit on a fuller low end.
    private val EAR_BASS_BOOST = 0.4f
    /** The boosted tonic's level: a lone note at this synth amplitude (was a separate playNote). */
    private val EAR_TONIC_AMP = 0.95

    /** Ear-training voicing candidates: the full CAGED grips, as a guitarist plays them
     *  (dropping the 6-string ones threw away every E- and G-shape), preferring those whose
     *  bass sits at or above ~A2 (MIDI 45); falls back rather than emptying the list. */
    private fun earShapes(shapes: List<app.guitar.theory.ChordShape>): List<app.guitar.theory.ChordShape> =
        shapes.filter { sh -> (sh.midis.minOrNull() ?: 0) >= 45 }.ifEmpty { shapes }

    /** The pitches of an ear-training voicing: the CAGED grip exactly as a guitarist
     *  strums it (octave doublings kept — thinning them to one note per pitch class gave
     *  odd spread voicings), only exact unisons removed. */
    private fun earMidis(shape: app.guitar.theory.ChordShape): List<Int> =
        shape.midis.distinct().sorted()

    /** Sound [midis] as an ear-training chord, at [atFrame] on the audio clock
     *  ([AudioEngine.NOW] = immediately; the loops pass their exact bar onset, C5).
     *  When [earBoostTonic] is on, the lowest note matching [rootPc] is lifted to a lone
     *  note's level INSIDE the one strummed chord (D5: it used to be a separate playNote,
     *  so it sounded together with the next string instead of one strum step apart). */
    private fun playEarChord(midis: List<Int>, rootPc: Int, sustainMillis: Int, atFrame: Long = AudioEngine.NOW) {
        if (midis.isEmpty()) return
        // Damp the previous chord first. `sustainMillis` is honoured only by the
        // synthesized voices — a sampled instrument rings its whole buffer out — so
        // without this the last chord of a progression bleeds into the next one and
        // smears the very harmony the drill asks you to name.
        if (atFrame == AudioEngine.NOW) audio.chokeChords() else audio.chokeChordsAt(atFrame)
        audio.playChordAt(midis, strumDelayMillis = strumProvider(), sustainMillis = sustainMillis,
            timbre = Timbre.Clarity, bassBoost = EAR_BASS_BOOST, noteGains = earChordGains(midis, rootPc),
            atFrame = atFrame)
    }

    /** Per-note gains for the tonic boost (null = off, or no note of [rootPc]). */
    private fun earChordGains(midis: List<Int>, rootPc: Int): List<Float>? {
        if (!earBoostTonic) return null
        var idx = -1
        midis.forEachIndexed { i, m -> if (((m % 12) + 12) % 12 == rootPc && (idx < 0 || m < midis[idx])) idx = i }
        if (idx < 0) return null
        return ChordGains.tonicEmphasis(midis, idx, EAR_BASS_BOOST, EAR_TONIC_AMP, Timbre.Clarity.amplitude)
    }

    /**
     * Loop bars on the shared [app.guitar.theory.StepSequencer] (review C5): every bar is
     * placed on the audio clock at an exact fractional-frame onset (no `60_000L / bpm`
     * truncation, no accumulated wake-up overshoot). The bar length is read from [progBpm]
     * when each bar is queued, so a tempo edit applies from the next bar. [sound] runs on
     * the sequencer thread (audio only) and plays bar i at its frame; [onBar] runs on Main
     * when bar i starts sounding (playhead + shapes).
     */
    private fun launchBarLoop(
        barCount: () -> Int,
        playing: () -> Boolean,
        sound: (i: Int, sustain: Int, frame: Long) -> Unit,
        onBar: (Int) -> Unit,
    ): Job {
        val sr = audio.sampleRate
        val source = ScriptSource<SeqAction, Int> { index ->
            val n = barCount()
            if (n <= 0) return@ScriptSource null
            val i = (index % n).toInt()
            val len = ChordTiming.barFrames(progBpm.coerceAtLeast(10), sr)
            val sustain = ChordTiming.sustainMillis(len, sr)
            ScriptStep(len, listOf(SeqAction { f ->
                if (playing()) { audio.cutReverbAt(f); sound(i, sustain, f) }
            }), i)
        }
        return scope.launchActionSequencer(audio, source, playing = playing, onCue = { if (playing()) onBar(it) })
    }

    /** True once the user has clicked "Generate progression" for the first time
     *  this session. We use this to gate the initial reveal cards behind an
     *  explicit user action so the very first progression honors the
     *  major/minor/sevenths settings the user has just chosen. */
    var hasGenerated by mutableStateOf(false)
        private set

    // ---------- ← Previous history (practice only) ----------
    // Each "Next" pushes the outgoing progression, so ← Prev can bring it back
    // (reveals reset — it returns as a fresh quiz). Challenge questions are NOT
    // recorded: the challenge has its own per-question Prev.

    /** Snapshot of a generated diatonic practice progression. */
    private data class DiatonicSnapshot(
        val prog: Progression,
        val key: PitchClass,
        val mode: TrainingMode,
        val resolved: List<ResolvedChord>,
    )

    private val diatonicHistory = ArrayDeque<DiatonicSnapshot>()
    var canGoPrevProgression by mutableStateOf(false)
        private set

    /** Restore the previously generated diatonic practice progression. */
    fun previousProgression() {
        val snap = diatonicHistory.removeLastOrNull() ?: return
        canGoPrevProgression = diatonicHistory.isNotEmpty()
        progKey = snap.key
        progMode = snap.mode
        progProgression = snap.prog
        progResolved = snap.resolved
        progTranspose = 0
        progBarRevealed = emptySet()
        keyRevealed = false
        modeRevealed = false
        currentBar = 0
        if (isLooping) { stopLoop(); startLoop() }
    }

    fun nextProgression() {
        // Record the outgoing progression for ← Prev (practice only; cap the stack).
        if (earMode == EarMode.Practice) {
            progProgression?.let { cur ->
                diatonicHistory.addLast(DiatonicSnapshot(cur, progKey, progMode, progResolved))
                while (diatonicHistory.size > 20) diatonicHistory.removeFirst()
                canGoPrevProgression = true
            }
        }
        // Pick a mode honoring the include flags
        // The I→iii drill is major-only; otherwise honor the Major/Minor include flags
        // (the 3rd-vs-6th drill has both major and minor entries, so it honors them too).
        // Never the progression just heard, and as few of its chords as possible.
        val prevResolved = progResolved
        val used = progProgression?.let { setOf(EarTraining.progressionKey(it)) } ?: emptySet()
        val q = EarQuiz.drawFresh({ generatedQuestion() }) { EarQuiz.freshQuestionCost(it.prog, it.resolved, used, prevResolved) }
        progKey = q.key
        progMode = q.mode
        progProgression = q.prog
        progResolved = q.resolved
        progTranspose = 0
        // Hide all reveals for the new round
        progBarRevealed = emptySet()
        keyRevealed = false
        modeRevealed = false
        currentBar = 0
        hasGenerated = true
        // Count only progressions generated in normal Progression training.
        if (progSubMode == EarSubMode.Progression) progressionCount++
        // If we're currently playing, restart cleanly so the new progression begins immediately
        if (isLooping) {
            stopLoop()
            startLoop()
        }
    }

    /** Resolve the current progression's chords, honoring the mix-all setting
     *  (random chord-type level per bar) or the single [chordTypeLevel]. */
    private fun resolveCurrent(prog: Progression, key: PitchClass): List<ResolvedChord> =
        if (earMixAll) {
            EarTraining.resolveProgressionMixed(prog, key, rng)
        } else {
            EarTraining.resolveProgression(prog, key, chordTypeLevel, rng)
        }

    /** Re-resolve the current progression in place (e.g. after changing level / mix). */
    fun reresolveCurrent() {
        val prog = progProgression ?: return
        progResolved = resolveCurrent(prog, progKey)
    }

    /**
     * Transpose the current Progressions-practice progression by [n] semitones:
     * shift the key and every chord's root, keeping the SAME chords/qualities and
     * Roman degrees (so it isn't re-randomized). Works for the diatonic generator
     * and the advanced (non-diatonic) library alike, since both feed [progResolved].
     */
    fun transposeProgression(n: Int) {
        if (progResolved.isEmpty()) return
        progTranspose += n
        progKey = PitchClass.of(progKey.value + n)
        progResolved = progResolved.map { rc ->
            val parsed = ChordLibrary.parse(rc.symbol) ?: return@map rc
            val (root, q) = parsed
            val newRoot = PitchClass.of(root.value + n)
            ResolvedChord(NoteSpeller.spell(newRoot, EarTraining.keyAccidental(progKey, progMode)) + q.symbol,
                rc.romanLabel, newRoot)
        }
        if (isLooping) { stopLoop(); startLoop() }
    }

    /** Rebuild the per-bar voice-led shapes only when the progression / voicing / tuning
     *  changed, so the loop and slot buttons keep sounding the identical cached voicings. */
    private fun ensureProgShapes() {
        val t = tuningProvider()
        val sig = progResolved.joinToString(",") { it.symbol } +
            "|" + (if (earMixAll) "mix" else if (earShellVoicing) "shell" else "std") +
            "|" + t.openStrings.joinToString(",") { it.midi.value.toString() }
        if (sig != progShapesSig) { buildProgShapes(); progShapesSig = sig }
    }

    private fun buildProgShapes() {
        progShapes = voiceLeadLoop(progResolved.map { it.symbol })
    }

    /**
     * Voice-led ear-training shapes for a WHOLE looped progression, chosen together
     * ([app.guitar.theory.VoiceLeading.bestPath], Viterbi, wrap-around charged) instead of
     * greedily bar by bar: the first voiceable bar takes the E-shape grip (or the first
     * candidate), a chord that comes back keeps its grip. Null = unparsable / no voicing.
     */
    private fun voiceLeadLoop(symbols: List<String>): List<app.guitar.theory.ChordShape?> {
        val style = earStyle()
        val tuning = tuningProvider()
        val cands = symbols.map { sym ->
            val parsed = ChordLibrary.parse(sym) ?: return@map emptyList()
            val (root, q) = parsed
            earShapes(ChordShapeGenerator(style = style).shapesFor(root, q, tuning, frets = DISPLAY_FRETS))
        }
        val first = cands.firstOrNull { it.isNotEmpty() }
        val eIdx = first?.indexOfFirst { it.cagedShape == app.guitar.theory.CagedShape.E }?.takeIf { it >= 0 } ?: 0
        val pick = app.guitar.theory.VoiceLeading.bestPath(cands, loop = true, fixedFirst = eIdx, keys = symbols)
        return cands.mapIndexed { i, c -> pick[i]?.let { c[it] } }
    }

    /** Sound bar [idx] using its precomputed voice-led shape (block-tone fallback), shared
     *  by the loop and every slot button so they always sound the same voicing. */
    private fun soundBar(idx: Int, sustain: Int) {
        if (progResolved.getOrNull(idx) == null) return
        showBarShape(idx)
        playBarAt(idx, sustain, AudioEngine.NOW)
    }

    /** UI half of [soundBar] (Main): the fretboard follows bar [idx]'s shape. */
    private fun showBarShape(idx: Int) {
        val shape = progShapes.getOrNull(idx)
        currentPlayingShape = shape
        if (shape != null) lastShownShape = shape
    }

    /** Audio half of [soundBar]: sound bar [idx] at [atFrame] (safe off Main: reads only). */
    private fun playBarAt(idx: Int, sustain: Int, atFrame: Long) {
        val rc = progResolved.getOrNull(idx) ?: return
        val parsed = ChordLibrary.parse(rc.symbol)
        val rootPc = parsed?.first?.value ?: 0
        val shape = progShapes.getOrNull(idx)
        if (shape != null) {
            playEarChord(earMidis(shape), rootPc, sustain, atFrame)
        } else if (parsed != null) {
            val rootMidi = 52 + rootPc
            playEarChord(parsed.second.intervals.map { rootMidi + it.semitones }, rootPc, sustain, atFrame)
        }
    }

    /** Play the [idx]-th chord once — same voice-led shape the loop uses for that bar. */
    fun playBarOnce(idx: Int) {
        ensureProgShapes()
        currentBar = idx
        soundBar(idx, sustainProvider())
    }

    /** Famous songs built on the CURRENT progression (from the library data), for the
     *  "Songs" popup available in both Practice and Challenge. Best-effort across
     *  generators: diatonic by degrees, advanced by name, circle by matching window. */
    fun currentProgressionSongs(): List<app.guitar.theory.SongExample> = when {
        advancedMode -> advProg?.let { app.guitar.theory.ProgressionSongs.forAdvanced(it.name) } ?: emptyList()
        circleMode -> advProg?.let { np ->
            app.guitar.theory.EarTraining.CIRCLE_WINDOWS.firstOrNull { it.romanLine == np.romanLine }
                ?.let { app.guitar.theory.ProgressionSongs.forCircleWindow(it.id) }
        } ?: emptyList()
        else -> progProgression?.let {
            if (it.dominantBars.isNotEmpty()) app.guitar.theory.ProgressionSongs.forHarmonicMinor(it)
            else app.guitar.theory.ProgressionSongs.forDiatonic(it)
        } ?: emptyList()
    }

    /** PDF-imported EXTRA songs for the current progression, shown behind "Show more"
     *  in the Songs popup. Diatonic only (advanced/circle have no imported extras). */
    fun currentProgressionImportedSongs(): List<app.guitar.theory.SongExample> = when {
        advancedMode || circleMode -> emptyList()
        else -> progProgression?.let { app.guitar.theory.ProgressionSongs.importedForDiatonic(it) } ?: emptyList()
    }

    // ---------- Library preview player ----------
    // A SEPARATE, self-contained looper for the progression-library dialog. It never
    // touches the quiz looper's state (progResolved / currentBar / currentPlayingShape /

    /** Which library row is currently previewing (its key, e.g. "maj:1,5,6,4"), or null. */
    var libPlayingId by mutableStateOf<String?>(null)
        private set
    /** Index of the bar the library preview is currently sounding. */
    var libBar by mutableStateOf(0)
        private set
    /** The shape the library preview is currently sounding — drives the follow-along
     *  fretboard in the expanded library row. Null for block-voiced (unvoiceable) chords. */
    var libShape by mutableStateOf<app.guitar.theory.ChordShape?>(null)
        private set

    private var libLoopJob: Job? = null

    /** Loop [chords] as a library preview tagged [id] (fixed key baked into the passed-in
     *  chords). Voice-leads like the quiz looper, with a block-tone fallback for exotic
     *  chords, but on its own independent state. Loops until [libraryStop]. Calling this
     *  while another row plays cleanly switches to the new row. */
    fun libraryPlay(id: String, chords: List<ResolvedChord>) {
        libraryStop()
        if (chords.isEmpty()) return
        libPlayingId = id
        libBar = 0
        // The whole preview is known up front: voice-lead it as one loop (Viterbi).
        val shapes = voiceLeadLoop(chords.map { it.symbol })
        libLoopJob = launchBarLoop(
            barCount = { chords.size },
            playing = { libPlayingId == id },
            sound = { i, sustain, f -> libPlayChordAt(chords[i].symbol, shapes[i], sustain, f) },
            onBar = { i -> libBar = i; libShape = shapes[i] },
        )
    }

    /** Stop the library preview loop and silence its notes. */
    fun libraryStop() {
        libPlayingId = null
        libLoopJob?.cancel()
        libLoopJob = null
        libShape = null
        audio.stop()
    }

    /** Sound one library chord at [atFrame]: its voice-led [shape], or — an exotic chord
     *  with no playable guitar voicing — the chord tones as a block. */
    private fun libPlayChordAt(symbol: String, shape: app.guitar.theory.ChordShape?, sustain: Int, atFrame: Long) {
        val parsed = ChordLibrary.parse(symbol) ?: return
        val (root, q) = parsed
        if (shape == null) {
            val rootMidi = 52 + root.value
            playEarChord(q.intervals.map { rootMidi + it.semitones }, root.value, sustain, atFrame)
            return
        }
        // Deduped voicing (never a full barre) + optional root boost.
        playEarChord(earMidis(shape), root.value, sustain, atFrame)
    }

    private var cadenceJob: Job? = null

    /** Cadence label for the progression key. Plain DIGITS ("1–5–1") on purpose:
     *  the challenge is to identify major vs minor by ear, so the reference button
     *  must not reveal the mode (Roman case would).  */
    fun progCadenceLabel(): String = "1–5–1"

    /** #1: play a I-V-I (major) / i-V-i (minor) cadence in the current progression
     *  key so the user can hear the tonic before identifying the progression. */
    fun playProgKeyCadence() {
        cadenceJob?.cancel()
        val map = if (progMode == TrainingMode.Major) EarTraining.MAJOR_DEGREES else EarTraining.MINOR_DEGREES
        cadenceJob = scope.launch {
            for (deg in listOf(1, 5, 1)) {
                val root = EarTraining.degreeRoot(progKey, deg, progMode)
                playSymbolOnce(NoteSpeller.spell(root) + (map[deg]?.triadQuality ?: ""), 600)
                delay(650)
            }
        }
    }

    fun toggleBarReveal(idx: Int) {
        progBarRevealed = if (idx in progBarRevealed) progBarRevealed - idx else progBarRevealed + idx
    }

    /** Reveal/hide key and mode together — they share a single card in the UI. */
    fun toggleKeyModeReveal() { val v = !keyRevealed; keyRevealed = v; modeRevealed = v }

    fun startLoop() {
        if (isLooping) return
        if (progResolved.isEmpty()) nextProgression()
        ensureProgShapes()
        isLooping = true
        // One chord per 4-beat bar, on the audio clock (C5); cutReverbAt keeps the previous
        // chord's reverb from ringing over this one.
        loopJob = launchBarLoop(
            barCount = { progResolved.size },
            playing = { isLooping },
            sound = { i, sustain, f -> playBarAt(i, sustain, f) },
            onBar = { i -> currentBar = i; showBarShape(i) },
        )
    }

    /** The SINGLE cancellation point for both the practice looper and the Car-mode
     *  driver. Everything that already calls this — [switchTab], [release], the
     *  transport dock's Stop, `applyChallengeQuestion`, the generator setters —
     *  therefore cancels a running car exercise for free, with no new call sites. */
    fun stopLoop() {
        isLooping = false
        loopJob?.cancel()
        loopJob = null
        carJob?.cancel()
        carJob = null
        // A cancelled exercise FREEZES its reveals (carRound is kept) rather than
        // spoiling the rest — nothing is graded, so there is nothing to lose.
        if (carPhase == CarPhase.Beeps || carPhase == CarPhase.Playing) carPhase = CarPhase.Idle
        currentPlayingShape = null
        audio.stop()
    }

    /** Play the [idx]-th chord once — same voice-led shape the loop uses for that bar. */
    fun playProgChordDirect(idx: Int) {
        playBarOnce(idx)
    }

    // ---------- Mistake Drill ----------
    // A self-contained looper (never touches the quiz looper) repeating ONE missed
    // progression with per-bar voicing control. Default per bar is the voice-led
    // SHELL shape (identical to the quiz loop); an override forces a close-voiced
    // inversion so the 5th's position (above/below the root) is controllable —
    // shell drops the 5th, so the override switches to a fuller voicing.

    // ---------- Workout tab view state ----------
    // Held here, not remembered inside WorkoutView, because navigating to the fretboard to
    // try a few notes disposes the ear screen. Losing the open sections and the scroll
    // position would dump the user back at the top of a 192-session plan every time they
    // went to touch the neck — so it lives with the state that outlives the screen.

    /** Keys of the expanded accordion sections. */
    var workoutOpen by mutableStateOf(setOf("w1"))
    /** Keys of the sessions whose answer is currently revealed. */
    var workoutRevealed by mutableStateOf(setOf<String>())
    /** Last vertical scroll offset, in pixels. */
    var workoutScroll by mutableStateOf(0)

    fun toggleWorkoutOpen(key: String) {
        workoutOpen = if (key in workoutOpen) workoutOpen - key else workoutOpen + key
    }

    fun toggleWorkoutReveal(key: String) {
        workoutRevealed = if (key in workoutRevealed) workoutRevealed - key else workoutRevealed + key
    }

    var drillKey by mutableStateOf<String?>(null)
        private set
    var drillProg by mutableStateOf<Progression?>(null)
        private set
    private var drillResolved: List<ResolvedChord> = emptyList()
    /** Per-bar inversion override: null = auto (voice-led shell), 0..n-1 = forced. */
    var drillInversions by mutableStateOf<List<Int?>>(emptyList())
        private set
    private var drillMidis: List<List<Int>> = emptyList()
    /** The voice-led grip of each drill bar (what the fretboard shows). */
    private var drillShapes by mutableStateOf<List<app.guitar.theory.ChordShape?>>(emptyList())
    /** The grip of the drill bar playing (bar 1 before the loop starts). */
    val drillBarShape: app.guitar.theory.ChordShape? get() = drillShapes.getOrNull(maxOf(drillBar, 0))
    /** The rendition being replayed (null = none recorded, so the drill regenerates). */
    var drillTake by mutableStateOf<EarTraining.MissedTake?>(null)
        private set
    var drillBar by mutableStateOf(-1)
        private set
    private var drillJob: Job? = null

    val isDrilling: Boolean get() = drillKey != null

    /** Question indices already counted as a mistake this challenge (dedupe so
     *  stepping back/forward can't re-count the same progression). */
    private val challengeMistakesRecorded = HashSet<Int>()

    /** Count the CURRENT question as a miss the moment the user advances past it
     *  (press Next), if any bar was wrong — once per question. Accumulates through
     *  the challenge instead of all-at-the-end (early exits still count answered). */
    private fun recordCurrentMistakeIfWrong() {
        if (EarQuiz.shouldRecordMiss(specialProgMode, challengeIndex, challengeTotal, challengeMistakesRecorded, challengeAnswers))
            recordCurrentMistake()
    }

    /** Bumped whenever [challengeMistakesRecorded] changes (a plain set isn't observable). */
    private var challengeMarkTick by mutableStateOf(0)

    /** The current question is already on the Drill list from this round. */
    val challengeCurrentMarked: Boolean
        get() { challengeMarkTick; return challengeIndex in challengeMistakesRecorded }

    /** "Mark wrong": put the current progression on the Drill list even though every box
     *  ends up correct — for when it took several tries to get there. It also costs the
     *  question its point in [challengeScore]. Diatonic only, like misses. */
    fun markCurrentChallengeWrong() {
        if (!EarQuiz.canMarkWrong(specialProgMode, challengeActive, challengeIndex, challengeTotal, challengeMistakesRecorded)) return
        recordCurrentMistake()
    }

    private fun recordCurrentMistake() {
        val i = challengeIndex
        challengeMistakesRecorded.add(i)
        challengeMarkTick++
        challengeLog.getOrNull(i)?.let { q ->
            val key = EarTraining.progressionKey(q.prog)
            onProgressionMistake(key)
            // Which moves fooled you: the wrong bars, with the chord move into each.
            val guesses = if (i == challengeIndex) challengeGuessDegree else q.guessDeg
            TroubleDrill.confusionsOf(q.prog, guesses, System.currentTimeMillis())
                .takeIf { it.isNotEmpty() }?.let { onBarConfusions(it) }
            // Save the rendition too: the octaves are often the whole difficulty, and
            // they are what a regenerated drill voicing throws away. This runs on Next,
            // while the current progression state IS still this question's.
            currentTake(q)?.encode()?.let { onProgressionMistakeTake(key, it) }
        }
    }

    /** The take for question [q] as it is sounding right now: its key, and per bar the
     *  resolved symbol + the exact pitches the loop plays ([earMidis] of the voice-led
     *  shape, or the block-tone fallback). Null when the bars can't be voiced at all. */
    private fun currentTake(q: QState): EarTraining.MissedTake? {
        if (progResolved.size != q.resolved.size) return null
        ensureProgShapes()
        return EarQuiz.missedTake(q.key.value, progResolved.map { it.symbol },
            progResolved.indices.map { i -> progShapes.getOrNull(i)?.let { earMidis(it) } })
    }

    /** Start (or restart) looping the missed progression identified by [progKey].
     *
     *  When a take was recorded for it (see [onProgressionMistakeTake]) the loop replays
     *  THAT rendition: its key, its chord symbols and its exact pitches — the octave
     *  placement is usually why the progression fooled the ear, so regenerating a voicing
     *  here would drill a different puzzle. With no take (older misses) it falls back to
     *  the canonical key + a freshly voice-led shell, as it always did. */
    fun startDrill(progKey: String) {
        val prog = EarTraining.progressionFromKey(progKey) ?: return
        stopLoop()
        stopDrill()
        val take = EarQuiz.drillTake(progressionMistakeTakeProvider(progKey), prog)
        val tonic = EarQuiz.drillTonic(prog, take)
        drillKey = progKey
        drillProg = prog
        drillTake = take
        // The SYMBOLS come from the take, so an extension the quiz rolled (Imaj7 vs I) is
        // drilled as heard — and the Roman labels are derived from those symbols, not from
        // today's chord-type level.
        drillResolved = EarQuiz.drillResolve(EarTraining.resolveProgression(prog, tonic, chordTypeLevel, rng), prog, take)
        drillInversions = drillResolved.map { null }
        rebuildDrillVoicing()
        drillBar = 0
        // BPM is read per bar, so an edit applies from the next bar; drillMidis is read per
        // bar too, so an inversion override is heard on its next pass.
        drillJob = launchBarLoop(
            barCount = { drillResolved.size },
            playing = { isDrilling && drillKey == progKey },
            sound = { i, sustain, f ->
                val rootPc = ChordLibrary.parse(drillResolved[i].symbol)?.first?.value ?: 0
                val midis = drillMidis.getOrNull(i) ?: emptyList()
                if (midis.isNotEmpty()) playEarChord(midis, rootPc, sustain, f)
            },
            onBar = { i -> drillBar = i },
        )
    }

    fun stopDrill() {
        if (drillKey == null) return
        drillKey = null
        drillTake = null
        drillBar = -1
        drillJob?.cancel()
        drillJob = null
        audio.stop()
    }

    /** Number of inversions of bar [i]'s chord (root..n-1); 0 if unresolvable. */
    fun drillInversionCount(i: Int): Int {
        val rc = drillResolved.getOrNull(i) ?: return 0
        return EarQuiz.inversionCountOf(rc.symbol)
    }

    /** Cycle bar [i]'s override: auto → root → 1st → … → last → auto. */
    fun cycleDrillInversion(i: Int) {
        if (i !in drillInversions.indices) return
        val next = EarQuiz.nextDrillInversion(drillInversions[i], drillInversionCount(i))
        drillInversions = drillInversions.toMutableList().also { it[i] = next }
        rebuildDrillVoicing()
    }

    /** Force every bar to the same inversion (2 = 5th in bass), or null = auto. */
    fun setAllDrillInversions(inv: Int?) {
        drillInversions = drillInversions.indices.map { i -> EarQuiz.clampDrillInversion(inv, drillInversionCount(i)) }
        rebuildDrillVoicing()
    }

    private fun rebuildDrillVoicing() {
        // The auto shapes are voice-led over the whole loop at once (Viterbi), regardless
        // of the overrides, so a bar the user forces back to auto still flows from its
        // neighbours.
        // "auto" means AS HEARD when a take exists (EarQuiz.drillBarMidis).
        val shapes = voiceLeadLoop(drillResolved.map { it.symbol })
        drillShapes = shapes
        drillMidis = EarQuiz.drillBarMidis(drillResolved, drillInversions, shapes, drillTake) { earMidis(it) }
    }

    // ---------- Note2Chord trainer ----------

    var n2cChallenge by mutableStateOf<app.guitar.theory.N2cChallenge?>(null)
    var n2cRevealed by mutableStateOf(false)
    var n2cPlaying by mutableStateOf(false)
    /** Show the current Note2Chord triad on the fretboard (#3). */
    var n2cShowFretboard by mutableStateOf(false)

    private var n2cJob: Job? = null

    // Drawn-challenge history for Previous/Next (#3).
    private val n2cHistory = ArrayList<app.guitar.theory.N2cChallenge>()
    private var n2cHistIndex by mutableStateOf(-1)
    val n2cHasPrev: Boolean get() = n2cHistIndex > 0
    val n2cHasNext: Boolean get() = n2cHistIndex in 0 until n2cHistory.lastIndex

    fun nextN2cChallenge() {
        val c = app.guitar.theory.N2cChallenge.random(rng)
        n2cChallenge = c
        n2cRevealed = false
        n2cHistIndex = EarQuiz.pushHistory(n2cHistory, n2cHistIndex, c)
    }

    fun n2cPrev() {
        if (!n2cHasPrev) return
        n2cHistIndex--
        n2cChallenge = n2cHistory[n2cHistIndex]; n2cRevealed = false
    }
    fun n2cNext() {
        if (!n2cHasNext) return
        n2cHistIndex++
        n2cChallenge = n2cHistory[n2cHistIndex]; n2cRevealed = false
    }

    fun toggleN2cReveal() { n2cRevealed = !n2cRevealed }

    /** Plays the triad, waits, then plays the test note on top. A plain replay is
     *  ignored while one is sounding; [restart] (a NEW question) cuts it off instead —
     *  otherwise the new question would stay silent. */
    fun playN2c(restart: Boolean = false) {
        val c = n2cChallenge ?: run { nextN2cChallenge(); n2cChallenge!! }
        if (n2cPlaying && !restart) return
        n2cJob?.cancel()
        n2cPlaying = true
        // The cancelled job's finally runs after this; only the newest may clear the flag.
        val gen = ++n2cGen
        n2cJob = scope.launch {
            try {
                // Find a guitar voicing for the triad in the current tuning
                val parsed = ChordLibrary.parse(c.chordSymbol) ?: return@launch
                val (root, q) = parsed
                val tuning = tuningProvider()
                val shapes = ChordShapeGenerator().shapesFor(root, q, tuning, frets = DISPLAY_FRETS)
                val shape = shapes.eShapeOrFirst() ?: return@launch
                val midis = shape.midis
                val sustain = sustainProvider()
                audio.chokeChords()   // only here: the test note below is MEANT to ring over the triad
                audio.playChord(midis, strumDelayMillis = 0, sustainMillis = sustain)
                delay(800)
                // Pick the test note in a useful octave: the closest tuning string fret
                // that produces the right pitch class, biased to the higher strings.
                val testMidi = nearestMidiAboveChord(c.testNote, midis)
                audio.playNote(testMidi, durationMillis = sustain)
            } finally {
                if (gen == n2cGen) n2cPlaying = false
            }
        }
    }
    private var n2cGen = 0

    /** Midis of the current Note2Chord triad's E-shape (or first) voicing. */
    private fun n2cShapeMidis(): List<Int> {
        val c = n2cChallenge ?: return emptyList()
        val parsed = ChordLibrary.parse(c.chordSymbol) ?: return emptyList()
        val (root, q) = parsed
        val shapes = ChordShapeGenerator().shapesFor(root, q, tuningProvider(), frets = DISPLAY_FRETS)
        val shape = shapes.eShapeOrFirst() ?: return emptyList()
        return shape.midis
    }

    /** #2: play just the triad (no test note). */
    fun playN2cChord() {
        val midis = n2cShapeMidis()
        if (midis.isEmpty()) return
        audio.chokeChords()
        audio.playChord(midis, strumDelayMillis = 0, sustainMillis = sustainProvider())
    }

    /** #2: play just the test note (placed above the triad's register). */
    fun playN2cNote() {
        val c = n2cChallenge ?: return
        val midis = n2cShapeMidis().ifEmpty { listOf(60) }
        audio.playNote(nearestMidiAboveChord(c.testNote, midis), durationMillis = sustainProvider())
    }

    /** Pick a MIDI note for the given pitch class that sits above the chord cluster
     *  (so the test note rings clearly on top). */
    private fun nearestMidiAboveChord(testPc: PitchClass, chordMidis: List<Int>): Int =
        EarQuiz.nearestMidiAboveChord(testPc.value, chordMidis)

    // ---------- Note2Chord Challenge (scored rounds) ----------

    val n2cChallengeTotal: Int = 10
    var n2cChActive by mutableStateOf(false)
        private set
    var n2cChIndex by mutableStateOf(0)
        private set
    var n2cChScore by mutableStateOf(0)
        private set
    var n2cChGuess by mutableStateOf<String?>(null)
        private set

    /** Distinct answer-label options across major + minor diatonic test notes. */
    fun n2cAnswerOptions(): List<String> = EarQuiz.n2cAnswerOptions()

    fun startN2cChallenge() {
        n2cChActive = true; n2cChIndex = 0; n2cChScore = 0; n2cChGuess = null
        markChallengeStart("note2chord")
        nextN2cChallenge(); playN2c(restart = true)
    }
    fun guessN2c(label: String) {
        if (!n2cChActive || n2cChGuess != null) return
        n2cChGuess = label
        if (label == n2cChallenge?.answerLabel) n2cChScore++
    }
    fun advanceN2cChallenge() {
        if (!n2cChActive) return
        if (n2cChIndex >= n2cChallengeTotal - 1) {
            n2cChIndex = n2cChallengeTotal
            reportChallengeDone("note2chord", n2cChScore, n2cChallengeTotal)
            return
        }
        markElapsed("note2chord")
        n2cChIndex++; n2cChGuess = null; nextN2cChallenge(); playN2c(restart = true)
    }
    fun exitN2cChallenge() { n2cChActive = false; n2cChIndex = 0; n2cChGuess = null }

    // ---------- Progression Challenge ([challengeTotal]-question quiz) ----------

    /** Length of one challenge session. */
    val challengeTotal: Int = 10

    /** Per-question answer state: null = not yet marked, true = right, false = wrong. */
    var challengeAnswers by mutableStateOf<List<Boolean?>>(emptyList())
        private set
    /** Per-question count of correctly-identified bars (0..4) — enables partial credit. */
    var challengeBarsCorrect by mutableStateOf<List<Int>>(emptyList())
        private set
    var challengeIndex by mutableStateOf(0)
        private set
    /** Whether a challenge session is currently in flight (vs. on the title/score screen). */
    var challengeActive by mutableStateOf(false)
        private set
    /** Whether the user has revealed the current question's answer.
     *  Right/Wrong buttons are only enabled after reveal. */
    var challengeRevealed by mutableStateOf(false)

    /** Wall-clock start of the current challenge (for the high-score time tiebreak). */
    private var challengeStartMs = 0L
    /** Time spent up to the last Next (see [kindElapsed]). */
    private var challengeElapsedMs = 0L
    /** Duration of the just-finished challenge in ms (valid on the score screen). */
    var challengeDurationMs by mutableStateOf(0L)
        private set

    fun startChallenge() {
        challengeAnswers = List(challengeTotal) { null }
        challengeBarsCorrect = List(challengeTotal) { 0 }
        challengeIndex = 0
        challengeRevealed = false
        challengeActive = true
        challengeStartMs = System.currentTimeMillis()
        challengeElapsedMs = 0L
        challengeDurationMs = 0L
        challengeMistakesRecorded.clear()
        challengeMarkTick++
        // Fresh question history; generate the first question honoring current settings.
        challengeLog.clear()
        val q = freshChallengeQuestion()
        challengeLog.add(q)
        applyChallengeQuestion(q)
    }

    fun markChallenge(correct: Boolean) {
        if (!challengeActive || challengeIndex >= challengeTotal) return
        challengeAnswers = challengeAnswers.toMutableList().also { it[challengeIndex] = correct }
    }

    /**
     * Finalize the current question's score. Per the "skip = credit" rule: a bar
     * counts correct if it was answered correctly OR left completely unanswered
     * (no degree chosen). A bar with a wrong (or partial) guess counts incorrect.
     */
    private fun finalizeCurrentQuestion() {
        if (!challengeActive || challengeIndex >= challengeTotal) return
        val degrees = progProgression?.degrees ?: return
        val correctCount = challengeGrader().skipCreditCount() ?: return
        if (challengeIndex < challengeBarsCorrect.size) {
            challengeBarsCorrect = challengeBarsCorrect.toMutableList().also { it[challengeIndex] = correctCount }
        }
        challengeAnswers = challengeAnswers.toMutableList().also { it[challengeIndex] = (correctCount == degrees.size) }
    }

    /** Advance to the next question. Always allowed — any unanswered bars in the
     *  current question are credited as correct. If we were on the last one, score
     *  the session and hand it to the high-score table, then show the score screen. */
    fun advanceChallenge() {
        if (!challengeActive) return
        saveChallengeGuesses()
        finalizeCurrentQuestion()
        recordCurrentMistakeIfWrong()   // count THIS progression now (on Next)
        if (challengeIndex >= challengeTotal - 1) {
            // Stay on `challengeActive = true` but `challengeIndex == total` signals "done".
            challengeIndex = challengeTotal
            challengeDurationMs = System.currentTimeMillis() - challengeStartMs
            stopLoop()
            onProgressionChallengeComplete(challengeScore, challengeTotal, challengeDurationMs)
            return
        }
        challengeElapsedMs = System.currentTimeMillis() - challengeStartMs
        val next = challengeIndex + 1
        if (next < challengeLog.size) {
            // Revisiting a question we've already seen — restore it (and its answers).
            challengeIndex = next
            applyChallengeQuestion(challengeLog[next])
        } else {
            val q = freshChallengeQuestion()
            challengeLog.add(q)
            challengeIndex = next
            applyChallengeQuestion(q)
        }
    }

    fun exitChallenge() {
        challengeActive = false
        challengeRevealed = false
        challengeIndex = 0
        stopLoop()
    }

    /** Score = progressions right out of [challengeTotal]. A progression scores only when
     *  every bar is right AND it was not sent to the Drill list ("Mark wrong" counts as a
     *  miss — it took several tries). Bars no longer score on their own. */
    val challengeScore: Int
        get() {
            challengeMarkTick
            return EarQuiz.score(challengeAnswers, challengeMistakesRecorded)
        }

    // ---- #8/#9: gamified per-bar answering ----

    /** Per-bar degree guesses (1..7); null = unanswered. */
    var challengeGuessDegree by mutableStateOf<List<Int?>>(List(4) { null })
        private set
    /** Per-bar extension-label guesses; null = unanswered. */
    var challengeGuessExt by mutableStateOf<List<String?>>(List(4) { null })
        private set
    /** #6: per-bar display label of the user's keyboard answer (e.g. "V7", "iv"),
     *  in whatever Roman system they entered it; null = the bar's square is empty. */
    var challengeGuessLabel by mutableStateOf<List<String?>>(List(4) { null })
        private set
    /** Per-bar flag: the user answered the HARMONIC-MINOR dominant (major V / V7) for
     *  this bar, not the natural-minor `v`. Only settable from the minor keyboard's
     *  dedicated "V7" key (shown when the harmonic-minor toggle is on). Scoring requires
     *  it to match whether the bar actually is a [Progression.dominantBars] bar. */
    var challengeGuessDominant by mutableStateOf<List<Boolean>>(List(4) { false })
        private set

    /**
     * #6: the answer pad follows the PLAYHEAD, so a hand on the keyboard can answer each
     * bar as it sounds instead of tapping the square first.
     *
     * Armed per question and disarmed by the first manual square tap: choosing a slot by
     * hand says "I want to work this bar", and having the pad walk away mid-answer on the
     * next bar boundary is exactly the frustration this must not cause. The next question
     * re-arms it (see [applyChallengeQuestion]), so the disarm never outlives the
     * progression that caused it.
     */
    var challengeFollowPlayhead by mutableStateOf(true)

    /** False once the user has hand-picked a bar in the CURRENT question. */
    var challengeFollowArmed by mutableStateOf(true)
        private set

    /** True when the answer pad should currently track [currentBar]. */
    val challengeFollowingPlayhead: Boolean
        get() = challengeFollowPlayhead && challengeFollowArmed && isLooping

    /** A manual bar pick — stops the pad following for the rest of this question. */
    fun disarmChallengeFollow() { challengeFollowArmed = false }

    /** Undo [disarmChallengeFollow]: hand the answer pad back to the playhead. */
    fun rearmChallengeFollow() { challengeFollowArmed = true }

    /** Whether a wrong bar also prints the correct chord under its ✘. Off by default —
     *  a miss should send you back to listening, not hand you the answer. */
    var challengeShowAnswerOnMiss by mutableStateOf(false)

    /** #6: answer-keyboard "shift" state — false shows the MAJOR Roman row
     *  (I ii iii IV V vi vii°), true shows the MINOR row (i ii° III iv v VI VII).
     *  Both rows label the same seven shared diatonic chords; see
     *  [EarTraining.majorRelativeDegree]. */
    var keyboardMinor by mutableStateOf(false)

    private fun resetChallengeGuesses() {
        challengeGuessDegree = List(4) { null }
        challengeGuessExt = List(4) { null }
        challengeGuessLabel = List(4) { null }
        challengeGuessDominant = List(4) { false }
    }

    // ---- #4/#5: question history so the user can step back and forward ----

    /** One challenge question: the generated progression + the user's saved guesses. */
    private class QState(
        val key: PitchClass,
        val mode: TrainingMode,
        val prog: Progression,
        val resolved: List<ResolvedChord>,
        var guessDeg: List<Int?>,
        var guessExt: List<String?>,
        var guessLabel: List<String?>,
        var guessDom: List<Boolean>,
    )

    private val challengeLog = ArrayList<QState>()

    /** Question source. DrillList draws strictly from the tracked Drill list (weighted by
     *  miss count, no auto-retire — the list only changes via normal miss tracking and ✕);
     *  it falls back to the generator whenever the list is empty. Switchable mid-challenge;
     *  applies from the next question on. */
    var challengeSource by mutableStateOf(ChallengeSource.Generator)

    /** Number of progressions currently in the Drill pool (tracked mistakes). */
    val drillPoolSize: Int get() = progressionMistakesProvider().size

    /** The trouble list: the curated progressions that train the moves you get wrong most
     *  (wrong bars, missed progressions, interval misses), honouring Major/Minor. */
    fun troubleList(): List<TroubleItem> = TroubleDrill.build(
        TroubleDrill.moveWeights(barConfusionsProvider(), progressionMistakesProvider(), intervalMissesProvider()),
        TroubleDrill.candidates(includeMajor, includeMinor),
    )

    /** A weighted draw from [troubleList] in a fresh key; null when nothing is known yet. */
    private fun troubleSourceQuestion(): QState? {
        val lastKey = challengeLog.lastOrNull()?.let { EarTraining.progressionKey(it.prog) }
        val prog = TroubleDrill.pick(troubleList(), lastKey, rng)?.prog ?: return null
        val key = EarQuiz.questionKey(fixedKey, rng)
        return QState(key, prog.mode, prog, resolveCurrent(prog, key),
            List(4) { null }, List(4) { null }, List(4) { null }, List(4) { false })
    }

    /** Weighted draw from the tracked Drill list: a progression missed 3× is three times as
     *  likely as one missed once. Avoids the same progression twice in a row when the pool
     *  allows. Returns null when nothing is tracked (caller falls back to the generator). */
    private fun drillSourceQuestion(): QState? {
        val lastKey = challengeLog.lastOrNull()?.let { EarTraining.progressionKey(it.prog) }
        val (_, prog) = EarQuiz.pickDrillProgression(progressionMistakesProvider().toList(), lastKey, rng) ?: return null
        val key = EarQuiz.questionKey(fixedKey, rng)
        return QState(key, prog.mode, prog, resolveCurrent(prog, key),
            List(4) { null }, List(4) { null }, List(4) { null }, List(4) { false })
    }

    /** The next challenge question: never one already asked in this challenge, and (as far
     *  as the settings allow) none of the chords of the question just heard. */
    private fun freshChallengeQuestion(): QState {
        val used = challengeLog.map { EarTraining.progressionKey(it.prog) }.toSet()
        val previous = challengeLog.lastOrNull()?.resolved ?: emptyList()
        return EarQuiz.drawFresh({ drawChallengeQuestion() }) { EarQuiz.freshQuestionCost(it.prog, it.resolved, used, previous) }
    }

    private fun drawChallengeQuestion(): QState {
        if (challengeSource == ChallengeSource.DrillList) {
            drillSourceQuestion()?.let { return it }
        }
        if (challengeSource == ChallengeSource.Trouble) {
            troubleSourceQuestion()?.let { return it }
        }
        return generatedQuestion()
    }

    /** One draw from the generator, honoring the current settings. */
    private fun generatedQuestion(): QState {
        // The I→iii drill is major-only; otherwise honor the Major/Minor include flags
        // (the 3rd-vs-6th drill has both major and minor entries, so it honors them too).
        val mode = EarQuiz.freshQuestionMode(includeMajor, includeMinor, iiiFocusMode, rng)
        val key = EarQuiz.questionKey(fixedKey, rng)
        val prog = EarTraining.randomProgression(mode, rng, focus = progFocus, includeHarmonicMinor = earHarmonicMinor)
        return QState(key, mode, prog, resolveCurrent(prog, key),
            List(4) { null }, List(4) { null }, List(4) { null }, List(4) { false })
    }

    /** Make [q] the live question (prog* + guesses), resetting reveals. */
    private fun applyChallengeQuestion(q: QState) {
        progKey = q.key
        progMode = q.mode
        progProgression = q.prog
        progResolved = q.resolved
        progTranspose = 0
        challengeGuessDegree = q.guessDeg
        challengeGuessExt = q.guessExt
        challengeGuessLabel = q.guessLabel
        challengeGuessDominant = q.guessDom
        progBarRevealed = emptySet()
        keyRevealed = false
        modeRevealed = false
        currentBar = 0
        challengeRevealed = false
        challengeFollowArmed = true   // a fresh progression re-arms follow-the-playhead
        // A different progression is now loaded, so the loop always STOPS — it used to
        // carry over and start sounding the next question the instant you hit Next,
        // before you were ready to listen. Every question is played on demand.
        stopLoop()
    }

    /** Persist the live guesses back into the log for the current index. */
    private fun saveChallengeGuesses() {
        challengeLog.getOrNull(challengeIndex)?.let {
            it.guessDeg = challengeGuessDegree
            it.guessExt = challengeGuessExt
            it.guessLabel = challengeGuessLabel
            it.guessDom = challengeGuessDominant
        }
    }

    /** True when stepping back to an earlier question is possible. */
    val canGoPrevChallenge: Boolean get() = challengeActive && challengeIndex in 1 until challengeTotal

    /** #4/#5: step back to the previous question, restoring its saved answers. */
    fun previousChallengeQuestion() {
        if (!canGoPrevChallenge) return
        saveChallengeGuesses()
        finalizeCurrentQuestion()
        challengeIndex--
        applyChallengeQuestion(challengeLog[challengeIndex])
    }

    /** Whether the challenge should ask for an extension (mix mode always does, since
     *  bars can be 7ths/extended; triad bars are answered with the "none" option). */
    val challengeNeedsExt: Boolean get() = EarQuiz.needsExt(earMixAll, chordTypeLevel)

    private fun degreesMap() = EarQuiz.degreesFor(progMode)

    /** The harmonic-minor dominant can be a bar: its suffixes (Extended "7b9") join the options. */
    private val dominantInPlay: Boolean get() = EarQuiz.dominantInPlay(progMode, earHarmonicMinor, progProgression)

    /** Distinct extension-label options for the current mode + level (see [EarQuiz.extOptions]). */
    fun challengeExtOptions(): List<String> =
        EarQuiz.extOptions(progMode, chordTypeLevel, earMixAll, dominantInPlay)

    /** The pure grader of the live question and its guesses. */
    private fun challengeGrader() = EarQuiz.BarGrader(
        progProgression, progMode, progResolved, challengeNeedsExt,
        challengeGuessDegree, challengeGuessExt, challengeGuessDominant,
    )

    /** Correct extension label for bar [i] (suffix of its Roman label), or "" if none.
     *  A harmonic-minor dominant bar strips the "V" prefix ("" / "7" / "7b9"). */
    fun correctExtLabel(i: Int): String = EarQuiz.correctExtLabel(progProgression, progMode, progResolved, i)

    /** null = bar not fully answered yet; true/false = correct/incorrect. */
    fun challengeBarCorrect(i: Int): Boolean? = challengeGrader().barCorrect(i)

    /** True once EVERY bar of the current question carries a verdict — i.e. the user has
     *  committed an answer everywhere, so naming the progression outright can no longer
     *  spoil it. Gates the relative-minor reading in the tonic banner. */
    val challengeAllBarsAnswered: Boolean
        get() = challengeGrader().allAnswered()

    /** True when bar [i] of the current progression sounds the harmonic-minor dominant
     *  (a major V / V7 in a minor key) rather than a natural diatonic degree. */
    fun challengeBarIsDominant(i: Int): Boolean = EarQuiz.barIsDominant(progProgression, progMode, i)

    /** Bar [i]'s Roman as the ANSWER should read it: named from the relative tonic when
     *  the progression opens on it (a major vi7 opener is heard as i7, so its I chord is
     *  bIIImaj7, not Imaj7 — see [EarTraining.openingRelativeLabel]). */
    fun barRoman(i: Int): String {
        val label = progResolved.getOrNull(i)?.romanLabel ?: return ""
        val prog = progProgression ?: return label
        return EarTraining.openingRelativeLabel(prog, i, label)
    }

    /** The longest run of 3+ chords moving round the circle of fifths in the CURRENT
     *  progression (any generator — read off the resolved roots), or null. */
    val circleRun: EarTraining.CircleRun?
        get() = EarTraining.circleRun(progResolved.map { it.root.value })

    /** Show the circle-motion banner only once every slot is filled — it names bars, so
     *  before that it would be a spoiler. Practice: every bar revealed (diatonic) or the
     *  answer card open (advanced/circle). Challenge: every bar answered. */
    val circleBannerVisible: Boolean
        get() {
            if (circleRun == null) return false
            if (progProgression == null) return advRevealed
            return if (earMode == EarMode.Challenge) challengeAllBarsAnswered
                   else progResolved.indices.all { it in progBarRevealed }
        }

    /**
     * The revealed correct Roman for bar [i], marked "(major)" or "(minor)" whenever the
     * numeral alone is ambiguous — a minor key's harmonic dominant prints exactly like
     * the major key's "V7", so an unmarked answer looked identical to the wrong guess
     * beside it. Unambiguous numerals (iv vs IV, iii vs bIII) are returned untouched —
     * see [EarTraining.romanIsModeAmbiguous].
     */
    fun challengeAnswerLabel(i: Int): String {
        val roman = barRoman(i).ifEmpty { return "" }
        return if (EarTraining.romanIsModeAmbiguous(roman))
            "$roman ${EarTraining.romanModeTag(challengeBarIsDominant(i))}" else roman
    }

    /** "(major)"/"(minor)" for bar [i]'s ANSWER — which Roman system the key you tapped
     *  belongs to; null when the label needs no disambiguating. Only the major row's
     *  degree 5 and the harmonic-dominant key can produce an ambiguous label. */
    fun challengeGuessTag(i: Int): String? {
        val label = challengeGuessLabel.getOrNull(i) ?: return null
        if (!EarTraining.romanIsModeAmbiguous(label)) return null
        return EarTraining.romanModeTag(challengeGuessDominant.getOrNull(i) == true)
    }

    /**
     * #3: When the level is fixed Sevenths (not mix), each scale degree has exactly
     * ONE diatonic 7th (ii→ii7, V→V7, etc.), so the user shouldn't pick degree and
     * extension separately — a single combined choice ("V7") encodes both. (Triads
     * have no extension; mix mode varies the level per bar, so both keep the
     * separate degree+extension pickers.)
     */
    val challengeCombinedMode: Boolean
        get() = EarQuiz.combinedMode(earMixAll, chordTypeLevel)

    /** #3: labels for the dedicated "hear the degrees" reference palette — PLAIN
     *  Arabic numbers 1..7, never Roman numerals / qualities, so hearing a degree
     *  doesn't visually give away whether the key is major or minor (that's for the
     *  user to identify). Played, in the hidden key, via [auditionProgDegree]. */
    fun challengeReferenceLabels(): List<Pair<Int, String>> =
        degreesMap().keys.sorted().map { it to it.toString() }

    /** Re-roll the current question's progression and clear its guesses. */
    /** Header ↻: start the CURRENT question over — same progression, its answers
     *  cleared, playhead back to bar 1. Restarting all [challengeTotal] questions lives
     *  in the "More tools" fold. */
    fun restartChallengeQuestion() {
        if (!challengeActive || challengeIndex >= challengeTotal) return
        val q = challengeLog.getOrNull(challengeIndex) ?: return
        q.guessDeg = List(4) { null }
        q.guessExt = List(4) { null }
        q.guessLabel = List(4) { null }
        q.guessDom = List(4) { false }
        applyChallengeQuestion(q)
    }

    fun rerollChallengeQuestion() {
        if (!challengeActive) { resetChallengeGuesses(); nextProgression(); return }
        val q = freshChallengeQuestion()
        if (challengeIndex in challengeLog.indices) challengeLog[challengeIndex] = q
        else challengeLog.add(q)
        applyChallengeQuestion(q)
    }

    // ---- #6: degree-keyboard answering ----

    /** Roman labels for the 7 keyboard keys in the currently-shown system, paired
     *  with the relative-major degree (1..7) each key represents. The minor row's
     *  keys map to the SAME shared chords as the major row (see
     *  [EarTraining.majorRelativeDegree]); both are accepted as equivalent. */
    fun keyboardKeys(): List<Pair<Int, String>> = EarQuiz.keyboardKeys(keyboardMinor, challengeCombinedMode)

    /**
     * Diatonic extension suffixes to offer for a keyboard key ([majorRelativeDegree])
     * in Extended mode, in the actual key's mode — so after picking a degree the
     * extension row shows only what's valid on THAT chord (e.g. IV→9/♯11/13,
     * ii→9/11, V→9/11/13). Mix mode keeps the full union (level varies per bar).
     */
    fun challengeExtOptionsForDegree(majorRelativeDegree: Int): List<String> =
        EarQuiz.extOptionsForDegree(majorRelativeDegree, progMode, chordTypeLevel, earMixAll, dominantInPlay)

    fun toggleKeyboardShift() { keyboardMinor = !keyboardMinor }

    /** Show the dedicated harmonic-minor dominant ("V7") answer key: only on the minor
     *  keyboard row, and only when the harmonic-minor option is on. Lets the user mark a
     *  major V distinctly from the natural `v` (which the plain degree-5 key answers). */
    val harmonicDominantVisible: Boolean get() = keyboardMinor && earHarmonicMinor
    /** The relative-major degree the harmonic-dominant key answers as (minor degree 5). */
    val harmonicDominantMajDeg: Int get() = EarTraining.majorRelativeDegree(5, TrainingMode.Minor)
    /** Label for the harmonic-dominant answer key ("V7" in fixed-7ths mode, else "V"). */
    fun harmonicDominantLabel(): String = if (challengeCombinedMode) "V7" else "V"

    /**
     * Commit a keyboard answer for [bar]: [majorRelativeDegree] is the relative-major
     * degree the tapped key stands for (so a major-row and the equivalent minor-row
     * key produce the same answer). The degree is converted into the actual key's
     * mode for scoring, so identifying I–IV–V or its minor III–VI–VII both score.
     * [roman] is the tapped key's label in the user's chosen system (used to build
     * the square's display). [ext] is the chosen extension suffix when the level
     * needs one (ignored for triads; forced to the diatonic 7th in fixed-7ths mode).
     */
    fun guessChallengeKeyboard(bar: Int, majorRelativeDegree: Int, roman: String, ext: String?, dominant: Boolean = false) {
        if (!challengeActive || bar !in 0..3) return
        // The harmonic dominant answers with MINOR_DOMINANT (major V) rather than the
        // natural `v`; the label is what shows in the square (EarQuiz.keyboardAnswer).
        val a = EarQuiz.keyboardAnswer(majorRelativeDegree, roman, ext, dominant, progMode,
            challengeCombinedMode, challengeNeedsExt)
        challengeGuessDegree = challengeGuessDegree.toMutableList().also { it[bar] = a.degree }
        challengeGuessDominant = challengeGuessDominant.toMutableList().also { it[bar] = dominant }
        a.ext?.let { e -> challengeGuessExt = challengeGuessExt.toMutableList().also { it[bar] = e } }
        challengeGuessLabel = challengeGuessLabel.toMutableList().also { it[bar] = a.label }
        maybeAutoMarkChallenge()
    }

    /** Clear bar [bar]'s keyboard answer (empties its square). */
    fun clearChallengeBar(bar: Int) {
        if (bar !in 0..3) return
        challengeGuessDegree = challengeGuessDegree.toMutableList().also { it[bar] = null }
        challengeGuessExt = challengeGuessExt.toMutableList().also { it[bar] = null }
        challengeGuessLabel = challengeGuessLabel.toMutableList().also { it[bar] = null }
        challengeGuessDominant = challengeGuessDominant.toMutableList().also { it[bar] = false }
    }

    /** Once every bar is fully answered, auto-score the question (all bars right = a point). */
    private fun maybeAutoMarkChallenge() {
        if (!challengeActive || challengeIndex >= challengeTotal) return
        if (challengeAnswers.getOrNull(challengeIndex) != null) return
        val degrees = progProgression?.degrees ?: return
        val correctCount = challengeGrader().autoMarkCount() ?: return
        if (challengeIndex < challengeBarsCorrect.size) {
            challengeBarsCorrect = challengeBarsCorrect.toMutableList().also { it[challengeIndex] = correctCount }
        }
        markChallenge(correctCount == degrees.size)
    }

    // ---------- #5 Chord Flavor trainer ----------

    /** Palette of chord flavors the user may enable for the random pool. */
    val flavorPalette: List<String> = listOf(
        "", "m", "dim", "aug", "sus2", "sus4",
        "6", "m6", "7", "maj7", "m7", "m7b5",
        "add9", "9", "m9", "maj9", "11", "13",
    )

    /** Flavors currently enabled (chord-quality symbols). */
    var flavorAllowed by mutableStateOf(setOf("", "m", "7", "maj7", "m7"))

    /** Which key-center modes may appear in the flavor trainer. */
    var flavorIncludeMajor by mutableStateOf(true)
    var flavorIncludeMinor by mutableStateOf(true)

    var flavorKey by mutableStateOf(PitchClass.C)
        private set
    /** Diatonic scale degree (1..7) the drawn chord's root sits on. */
    var flavorDegree by mutableStateOf(1)
        private set
    /** Quality of the drawn chord (a member of [flavorAllowed]). */
    var flavorQuality by mutableStateOf("")
        private set
    var flavorRevealed by mutableStateOf(false)
    /** Show the drawn flavor chord on the fretboard (#3). */
    var flavorShowFretboard by mutableStateOf(false)
    var flavorGuessDegree by mutableStateOf<Int?>(null)
    var flavorGuessQuality by mutableStateOf<String?>(null)
    var flavorPlaying by mutableStateOf(false)
        private set
    /** True once the user has generated the first flavor chord this session. */
    var flavorStarted by mutableStateOf(false)
        private set

    private var flavorJob: Job? = null
    /** Each flavor challenge picks a major or minor key; the cadence is I-V-I (major)
     *  or i-V-i (minor, harmonic-minor major V). */
    var flavorMode by mutableStateOf(TrainingMode.Major)
        private set

    fun toggleFlavorAllowed(sym: String) {
        flavorAllowed = if (sym in flavorAllowed) flavorAllowed - sym else flavorAllowed + sym
    }

    private fun flavorRootPc(): PitchClass = EarTraining.degreeRoot(flavorKey, flavorDegree, flavorMode)
    fun flavorChordSymbol(): String = NoteSpeller.spell(flavorRootPc()) + flavorQuality
    private fun flavorDegreesMap() = EarQuiz.degreesFor(flavorMode)

    /** Roman base for the drawn degree (e.g. "IV"/"iv"), for the reveal. */
    fun flavorDegreeRoman(): String = flavorDegreesMap()[flavorDegree]?.roman ?: "$flavorDegree"

    /** Mode-aware cadence label for the flavor key-setter: "I–V–I" / "i–V–i". */
    fun flavorCadenceLabel(): String = if (flavorMode == TrainingMode.Major) "I–V–I" else "i–V–i"

    /**
     * Qualities to present as guess/audition options (#4): only flavors that are
     * diatonic in the current key/mode and enabled — never a flavor that doesn't fit
     * the key ([EarQuiz.flavorQualityOptions]).
     */
    fun flavorQualityOptions(forDegree: Int? = null): List<String> =
        EarQuiz.flavorQualityOptions(flavorPalette, flavorMode, flavorAllowed, forDegree)

    /** Draw a fresh challenge (new random key + mode, then a DIATONIC chord whose
     *  flavor the user enabled), play the cadence, then sound the chord. */
    fun newFlavorChallenge() {
        drawFlavorQuestion()
        flavorJob?.cancel()
        flavorPlaying = true
        // A cancelled job's `finally` runs after this one set flavorPlaying=true: only
        // the newest job may clear it (else Replay would cut the new question short).
        val gen = ++flavorGen
        flavorJob = scope.launch {
            try {
                playCadenceInline()
                delay(400)
                playSymbolOnce(flavorChordSymbol(), sustainProvider())
            } finally { if (gen == flavorGen) flavorPlaying = false }
        }
    }

    private fun drawFlavorQuestion() {
        // Only diatonic chords: pick a (degree, diatonic-quality) the user allowed;
        // if their palette excludes every diatonic chord, fall back to all diatonic.
        val d = EarQuiz.drawFlavor(fixedKey, flavorIncludeMajor, flavorIncludeMinor, flavorAllowed, rng)
        flavorKey = d.key
        flavorMode = d.mode
        flavorDegree = d.degree
        flavorQuality = d.quality
        flavorRevealed = false
        flavorGuessDegree = null
        flavorGuessQuality = null
        flavorStarted = true
    }
    private var flavorGen = 0

    /** Replay just the I-V-I cadence (does not redraw the chord). */
    fun replayFlavorCadence() {
        if (flavorPlaying) return
        flavorJob?.cancel()
        flavorPlaying = true
        val gen = ++flavorGen
        flavorJob = scope.launch { try { playCadenceInline() } finally { if (gen == flavorGen) flavorPlaying = false } }
    }

    /** Replay the currently-drawn flavor chord. */
    fun playFlavorChord() {
        flavorJob?.cancel()
        flavorJob = scope.launch { playSymbolOnce(flavorChordSymbol(), sustainProvider()) }
    }

    fun toggleFlavorReveal() { flavorRevealed = !flavorRevealed }

    /** Audition degree [deg] at the currently-drawn flavor, in the current key —
     *  lets the user compare candidate degrees (e.g. ii vs iii vs vi) by ear when
     *  guessing. */
    fun auditionFlavorDegree(deg: Int) {
        playSymbolOnce(
            NoteSpeller.spell(EarTraining.degreeRoot(flavorKey, deg, flavorMode)) + flavorQuality,
            sustainProvider(),
        )
    }

    /** Audition the current degree at quality [qual] — compare flavors by ear. */
    fun auditionFlavorQuality(qual: String) {
        playSymbolOnce(NoteSpeller.spell(flavorRootPc()) + qual, sustainProvider())
    }

    /** Audition degree [deg]'s diatonic chord in the progression key (challenge
     *  per-bar guessing) so the user can compare candidates. */
    /** Play a diatonic-degree reference for the challenge palette. Conforms to the
     *  progression's voicings: if [deg] appears in the current progression, play that
     *  bar's EXACT cached voice-led shape; otherwise voice the degree with the SAME
     *  ear-training style (shell/standard, earShapes/earMidis + bass boost) the
     *  progression uses — so a reference chord never sounds like a different voicing
     *  than the progression. Never mutates the fretboard (no answer reveal). */
    /** Degree reference palette plays full chords (default) or single root notes. */
    var degreeRefChords by mutableStateOf(true)

    /** Answer-pad gesture swap (GUI review §3.2, owner decision 2026-12-08): false
     *  (default) = tap a degree key answers, long-press plays it without answering;
     *  true = tap plays, long-press answers. Persisted. */
    var degreeKeyTapAuditions by mutableStateOf(false)

    /** The one-time "Long-press a key to hear it" coach mark was dismissed (or the
     *  user already long-pressed a key). Persisted so it shows once per install. */
    var auditionCoachSeen by mutableStateOf(false)

    fun auditionProgDegree(deg: Int) {
        // Note mode: just the degree's root, mid guitar register — the bare scale step,
        // no quality information at all.
        if (!degreeRefChords) {
            val parsed = ChordLibrary.parse(
                EarTraining.resolve(deg, progKey, progMode, ChordTypeLevel.Triads, rng).symbol) ?: return
            val root = parsed.first.value
            // Anchored to the tonic so 1 is always the lowest and 2..7 ascend above it
            // (52 + root put the octave at the mercy of the pc wrap point).
            playEarChord(listOf(EarTraining.degreeRefMidi(progKey, deg, progMode)), root, sustainProvider())
            return
        }
        ensureProgShapes()
        val progIdx = progProgression?.degrees?.indexOf(deg) ?: -1
        val cached = if (progIdx >= 0) progShapes.getOrNull(progIdx) else null
        if (cached != null) {
            val rootPc = ChordLibrary.parse(progResolved[progIdx].symbol)?.first?.value ?: 0
            playEarChord(earMidis(cached), rootPc, sustainProvider())
            return
        }
        val level = if (earMixAll) ChordTypeLevel.Sevenths else chordTypeLevel
        val parsed = ChordLibrary.parse(EarTraining.resolve(deg, progKey, progMode, level, rng).symbol) ?: return
        val (root, q) = parsed
        val shapes = earShapes(ChordShapeGenerator(style = earStyle()).shapesFor(root, q, tuningProvider(), frets = DISPLAY_FRETS))
        val shape = shapes.eShapeOrFirst()
        if (shape != null) playEarChord(earMidis(shape), root.value, sustainProvider())
        else playEarChord(q.intervals.map { 52 + root.value + it.semitones }, root.value, sustainProvider())
    }

    // ---- Flavor Challenge (scored rounds) ----
    val flavorChallengeTotal: Int = 10
    var flavorChActive by mutableStateOf(false)
        private set
    var flavorChIndex by mutableStateOf(0)
        private set
    var flavorChScore by mutableStateOf(0)
        private set
    var flavorChAnswered by mutableStateOf(false)
        private set

    fun startFlavorChallenge() {
        flavorChActive = true; flavorChIndex = 0; flavorChScore = 0; flavorChAnswered = false
        markChallengeStart("flavor")
        newFlavorChallenge()
    }
    /** Lock in the current degree+flavor guess and score it. */
    fun submitFlavorGuess() {
        if (!flavorChActive || flavorChAnswered) return
        if (flavorGuessDegree == null || flavorGuessQuality == null) return
        flavorChAnswered = true
        flavorRevealed = true
        if (EarQuiz.flavorGuessCorrect(flavorGuessDegree, flavorGuessQuality, flavorDegree, flavorQuality)) flavorChScore++
    }
    fun advanceFlavorChallenge() {
        if (!flavorChActive) return
        if (flavorChIndex >= flavorChallengeTotal - 1) {
            flavorChIndex = flavorChallengeTotal
            reportChallengeDone("flavor", flavorChScore, flavorChallengeTotal)
            return
        }
        markElapsed("flavor")
        flavorChIndex++; flavorChAnswered = false; newFlavorChallenge()
    }
    fun exitFlavorChallenge() { flavorChActive = false; flavorChIndex = 0; flavorChAnswered = false }

    // ---------- #2 Advanced (non-diatonic) progressions ----------

    /** Whether the Progression sub-mode is showing advanced named progressions. */
    var advancedMode by mutableStateOf(false)
    /** Whether the Progression sub-mode is drawing 4-chord circle-of-fifths windows.
     *  Reuses the advanced play/reveal flow; mutually exclusive with [advancedMode]. */
    var circleMode by mutableStateOf(false)
    /** Whether the Progression sub-mode is running the I→iii recognition drill. Unlike
     *  advanced/circle, this stays in the DIATONIC multiple-choice flow (best for ear
     *  recognition) — it just swaps the draw pool to [EarTraining.III_FOCUS_PROGRESSIONS]. */
    var iiiFocusMode by mutableStateOf(false)
    /** Whether the Progression sub-mode is running the 3rd-vs-6th discrimination drill.
     *  Like [iiiFocusMode] it stays in the DIATONIC multiple-choice flow and only swaps
     *  the draw pool — see [EarTraining.thirdSixthPrimaryPool]. */
    var third6FocusMode by mutableStateOf(false)

    /** The draw pool the diatonic generator should use, from the focus-drill flags. */
    val progFocus: ProgFocus get() = when {
        iiiFocusMode -> ProgFocus.Iiii
        third6FocusMode -> ProgFocus.ThirdVsSixth
        else -> ProgFocus.None
    }

    /** True when a "special" generator (advanced or circle) is active — both use the
     *  advanced-style self-marked views. The I→iii drill is NOT special (diatonic view). */
    val specialProgMode: Boolean get() = advancedMode || circleMode

    /** Which advanced pool [advancedMode] draws from: "advanced" (non-diatonic),
     *  "sus" (suspended chords), or "advanced2" (maj7 / min9 / modal colours). */
    var advCategory by mutableStateOf("advanced")
        private set

    /** Enter an advanced category (sets [advancedMode]); [cat] picks the draw pool. */
    fun chooseAdvancedCategory(cat: String) {
        advCategory = cat; advancedMode = true; circleMode = false; iiiFocusMode = false; third6FocusMode = false; stopLoop()
    }

    fun chooseAdvancedMode(on: Boolean) { advancedMode = on; if (on) { advCategory = "advanced"; circleMode = false; iiiFocusMode = false; third6FocusMode = false }; stopLoop() }
    fun chooseCircleMode(on: Boolean) { circleMode = on; if (on) { advancedMode = false; iiiFocusMode = false; third6FocusMode = false }; stopLoop() }
    /** Enter/leave the I→iii drill; clears the special generators and returns to the
     *  diatonic view. */
    fun chooseIiiFocusMode(on: Boolean) {
        iiiFocusMode = on
        if (on) { advancedMode = false; circleMode = false; third6FocusMode = false }
        stopLoop()
    }

    /** Enter/leave the 3rd-vs-6th drill; clears the other generators and returns to the
     *  diatonic view. */
    fun chooseThird6FocusMode(on: Boolean) {
        third6FocusMode = on
        if (on) { advancedMode = false; circleMode = false; iiiFocusMode = false }
        stopLoop()
    }

    // ---------- Car mode (hands-free progression drill) ----------
    // One exercise: CarMode.BEEPS lead-in beeps, then the progression sounds
    // CarMode.ROUNDS times, revealing one more chord slot per round from the 2nd on.
    // NEVER graded — it touches none of the challenge scoring state, so a half-finished
    // challenge survives a drive intact.

    var carPhase by mutableStateOf(CarPhase.Idle)
        private set

    /** 0 = not started; 1..[CarMode.ROUNDS] while running. */
    var carRound by mutableStateOf(0)
        private set

    /** Exercises drawn this car session (header readout only). */
    var carExerciseCount by mutableStateOf(0)
        private set

    var carAutoAdvance by mutableStateOf(true)
        private set

    /** Speak each chord's function aloud as it is revealed.
     *
     *  TODO(car-voice): default to FALSE once this has been road-tested — it is on now
     *  only so the feature is exercised without having to find the switch first. */
    var carSpeakChords by mutableStateOf(true)
        private set

    /** Level of the spoken label, 0..1. A slider rather than a constant: "under the
     *  music" and "audible in a moving car" are not the same level, and which one you
     *  want depends on the car. */
    var carSpeechVolume by mutableStateOf(CarMode.SPEECH_VOLUME)
        private set

    /** Slots already spoken in THIS exercise, so a label is voiced once as it appears and
     *  not again on every following bar. Cleared by [beginCarExercise] along with the
     *  tapped-slot peeks. */
    private val carSpokenSlots = HashSet<Int>()

    private var carJob: Job? = null
    private var carBeep: FloatArray? = null
    private var carBeepRate = 0

    /** Slots the driver peeked at by TAPPING, for this exercise only. Cleared by every
     *  [beginCarExercise] — draw, replay and the auto-advance chain all go through it —
     *  so a peek can never leak into the next progression. */
    var carTappedSlots by mutableStateOf(emptySet<Int>())
        private set

    /** Slots the SCHEDULE has revealed right now — DERIVED, never stored, so it cannot
     *  go stale. Gated on the playhead: a round's new slot lights up when the chord
     *  under it actually sounds, not at the top of the round. */
    val carRevealedSlots: Int
        get() = CarMode.revealedSlotsAt(carRound, currentBar, progResolved.size)

    /** Is slot [i] showing its function — either the schedule reached it, or you tapped
     *  it to peek early? */
    fun carSlotRevealed(i: Int): Boolean = i < carRevealedSlots || i in carTappedSlots

    /** TAP a slot: hear its chord again — the same cached voicing the exercise plays.
     *  Deliberately leaves [currentBar] alone: the schedule's reveals read the playhead,
     *  so moving it would uncover slots. */
    fun playCarSlot(i: Int) {
        if (i < 0 || i >= progResolved.size) return
        ensureProgShapes()
        val sr = audio.sampleRate
        audio.cutReverb()
        soundBar(i, ChordTiming.sustainMillis(ChordTiming.barFrames(progBpm.coerceAtLeast(10), sr), sr))
    }

    /** DOUBLE-TAP a slot to peek at its function before the schedule gets there. Doing it
     *  again hides it, so a stray thumb on the wheel is undoable; a slot the schedule has
     *  already revealed stays revealed — that answer is spent. */
    fun toggleCarSlot(i: Int) {
        if (i < 0 || i >= progResolved.size || i < carRevealedSlots) return
        carTappedSlots = if (i in carTappedSlots) carTappedSlots - i else carTappedSlots + i
        if (i in carTappedSlots) speakCarSlot(i) else carSpokenSlots.remove(i)
    }

    /** The big glanceable slot label: a Roman-numeral FUNCTION once revealed, else "?".
     *  Never a chord symbol and never the key — the drill is function recognition. */
    fun carSlotLabel(i: Int): String {
        if (!carSlotRevealed(i)) return "?"
        return barRoman(i).ifEmpty { "—" }
    }

    /** "(minor)" / "(major)" for a revealed slot whose Roman reads the same in both keys
     *  — the V family. Empty otherwise. Car mode never shows the key, so a bare "V" is
     *  even more ambiguous here than on the challenge pad, where this marker was added
     *  (v2.69.2). Rendered as a small second line so it can't crowd the big label. */
    fun carSlotTag(i: Int): String {
        if (!carSlotRevealed(i)) return ""
        val roman = barRoman(i).ifEmpty { return "" }
        if (!EarTraining.romanIsModeAmbiguous(roman)) return ""
        // Advanced/circle progressions carry no dominantBars (progProgression is null),
        // so fall back to the progression's own tonic mode — otherwise the Andalusian
        // Cadence's minor V reads "(major)". Diatonic keeps the per-bar predicate.
        val minorReading =
            if (progProgression != null) challengeBarIsDominant(i)
            else progMode == TrainingMode.Minor
        return EarTraining.romanModeTag(minorReading = minorReading)
    }

    /** Longest Roman label in the CURRENT progression (min 1). The car view sizes every
     *  slot off this, not off each label, so the type stays put as reveals come in — and
     *  so an "Imaj13" at the extended level is scaled to fit instead of being clipped. */
    val carLongestLabel: Int
        get() = progResolved.indices.maxOfOrNull { barRoman(it).length }?.coerceAtLeast(1) ?: 1

    /** Seconds one exercise takes at the current tempo, for the on-screen estimate. */
    val carExerciseSeconds: Int
        get() {
            val slots = if (progResolved.isEmpty()) 4 else progResolved.size
            return ((CarMode.exerciseMs(progBpm, slots) + CarMode.GAP_MS) / 1000).toInt()
        }

    /** The progression-view state car mode borrows and must give back. Drawing an exercise
     *  overwrites the LIVE progression, and challenge grading reads that live progression
     *  ([challengeBarCorrect]) rather than [challengeLog] — so without this, running one
     *  car exercise mid-challenge and returning would score your remaining bars against
     *  the car-mode progression. The guess arrays themselves were never the problem. */
    private data class CarSaved(
        val prog: Progression?,
        val resolved: List<ResolvedChord>,
        val key: PitchClass,
        val mode: TrainingMode,
        val transpose: Int,
        val advProg: EarTraining.NamedProgression?,
        val advRevealed: Boolean,
        val barRevealed: Set<Int>,
        val keyRevealed: Boolean,
        val modeRevealed: Boolean,
        val currentBar: Int,
        val hasGenerated: Boolean,
        val progressionCount: Int,
    )

    private var carSaved: CarSaved? = null

    fun enterCarMode() {
        // Borrow the progression view, remembering everything an exercise will clobber.
        carSaved = CarSaved(
            prog = progProgression,
            resolved = progResolved,
            key = progKey,
            mode = progMode,
            transpose = progTranspose,
            advProg = advProg,
            advRevealed = advRevealed,
            barRevealed = progBarRevealed.toSet(),
            keyRevealed = keyRevealed,
            modeRevealed = modeRevealed,
            currentBar = currentBar,
            hasGenerated = hasGenerated,
            progressionCount = progressionCount,
        )
        earMode = EarMode.Car
        carPhase = CarPhase.Idle
        carRound = 0
        carExerciseCount = 0
        carTappedSlots = emptySet()
        carHistory.clear()
        canGoPrevCar = false
        stopLoop()
    }

    fun exitCarMode() {
        stopCarExercise()
        carSaved?.let { sv ->
            progProgression = sv.prog
            progResolved = sv.resolved
            progKey = sv.key
            progMode = sv.mode
            progTranspose = sv.transpose
            advProg = sv.advProg
            advRevealed = sv.advRevealed
            progBarRevealed = sv.barRevealed
            keyRevealed = sv.keyRevealed
            modeRevealed = sv.modeRevealed
            currentBar = sv.currentBar
            hasGenerated = sv.hasGenerated
            // Car exercises are not practice: they must not inflate the practice counter.
            progressionCount = sv.progressionCount
            carSaved = null
        }
        earMode = EarMode.Challenge
    }

    /** Exercises already driven past this session, for ← Prev (car mode never touches the
     *  practice history — that one belongs to the progression view it borrowed). */
    private data class CarSnapshot(
        val prog: Progression?,
        val advProg: EarTraining.NamedProgression?,
        val key: PitchClass,
        val mode: TrainingMode,
        val resolved: List<ResolvedChord>,
    )

    private val carHistory = ArrayDeque<CarSnapshot>()
    var canGoPrevCar by mutableStateOf(false)
        private set

    /** Back to the previous exercise — the SAME chords in the same key (and so the same
     *  cached voicing), replayed from the lead-in. */
    fun previousCarExercise() {
        val snap = carHistory.removeLastOrNull() ?: return
        canGoPrevCar = carHistory.isNotEmpty()
        stopLoop()
        progProgression = snap.prog
        advProg = snap.advProg
        progKey = snap.key
        progMode = snap.mode
        progResolved = snap.resolved
        progTranspose = 0
        carExerciseCount = (carExerciseCount - 1).coerceAtLeast(1)
        beginCarExercise(draw = false, cancelExisting = true)
    }

    fun startCarExercise() = beginCarExercise(draw = true, cancelExisting = true)
    fun replayCarExercise() = beginCarExercise(draw = false, cancelExisting = true)
    fun chooseCarAutoAdvance(v: Boolean) { carAutoAdvance = v }
    fun chooseCarSpeakChords(v: Boolean) {
        carSpeakChords = v
        if (!v) speak("", 0f)   // empty = stop, so a label in flight is cut off
    }

    /** Set the spoken-label level and demo it, so the slider can be set by ear without
     *  waiting for the next chord to come round. */
    fun chooseCarSpeechVolume(v: Float) {
        carSpeechVolume = CarMode.clampSpeechVolume(v)
    }

    /** Speak a sample label at the current level — the slider's "how loud is that?". */
    fun previewCarSpeech() {
        speak(CarMode.speechFor(progResolved.firstOrNull()?.romanLabel ?: "IV"), carSpeechVolume)
    }

    /** Voice slot [i]'s function, once per exercise. Called the instant the slot becomes
     *  readable — by the schedule as the playhead lands on it, or by a tap-to-peek — so
     *  the word and the chord arrive together, which is the whole point of the drill.
     *  Silent while the slot still reads "?". */
    private fun speakCarSlot(i: Int) {
        if (!carSpeakChords || !carSlotRevealed(i)) return
        if (!carSpokenSlots.add(i)) return
        speak(CarMode.speechFor(barRoman(i).ifEmpty { return }), carSpeechVolume)
    }

    fun stopCarExercise() {
        stopLoop()              // cancels carJob → the driver unwinds at its next delay
        carPhase = CarPhase.Idle
        speak("", 0f)           // a label still in flight would name a bar nothing is playing
    }

    private fun cachedCarBeep(): FloatArray {
        val sr = audio.sampleRate
        val cached = carBeep
        if (cached == null || carBeepRate != sr) {
            val fresh = CueBeep.render(
                CarMode.BEEP_HZ, CarMode.BEEP_MS, sr, CarMode.BEEP_PEAK, CarMode.BEEP_ATTACK_MS,
            )
            carBeep = fresh
            carBeepRate = sr
            return fresh
        }
        return cached
    }

    /** Draw (or keep) a progression and run one exercise.
     *  [cancelExisting] is FALSE only on the auto-advance chain, which is called from
     *  inside the driver — cancelling there would cancel the very coroutine making the
     *  call at its next suspension point. */
    private fun beginCarExercise(draw: Boolean, cancelExisting: Boolean) {
        if (cancelExisting) stopLoop() else audio.stop()
        if (draw) {
            if (carExerciseCount > 0 && progResolved.isNotEmpty()) {
                carHistory.addLast(CarSnapshot(progProgression, advProg, progKey, progMode, progResolved))
                while (carHistory.size > 20) carHistory.removeFirst()
                canGoPrevCar = true
            }
            if (specialProgMode) nextAdvancedProgression() else nextProgression()
            carExerciseCount++
        }
        carRound = 0
        carTappedSlots = emptySet()   // a peek belongs to ONE exercise
        carSpokenSlots.clear()
        carPhase = CarPhase.Beeps
        isLooping = true        // keeps the playhead + "is playing" chrome truthful
        carJob = scope.launch { runCarExercise() }
    }

    private suspend fun runCarExercise() {
        ensureProgShapes()
        val slots = progResolved.size
        if (slots == 0) { carPhase = CarPhase.Idle; isLooping = false; return }

        // ONE sequence on the audio clock (C5, [CarSchedule]): the three lead-in beeps and
        // every chord are sequencer steps, so chord 1 lands exactly one gap after beep 3
        // (both sample-scheduled) and no bar drifts.
        val beep = cachedCarBeep()
        val sr = audio.sampleRate
        val inCar = { earMode == EarMode.Car }
        var roundLen = 0.0
        var roundSustain = 0
        val source = ScriptSource<SeqAction, CarStep>(endCue = CarStep.End) { index ->
            when (val st = CarSchedule.stepAt(index, slots)) {
                is CarStep.Beep -> ScriptStep(ChordTiming.msFrames(CarMode.BEEP_GAP_MS, sr),
                    listOf(SeqAction { f -> audio.playSamplesAtFrame(beep, 0.9f, f) }), null)
                is CarStep.Bar -> {
                    // Re-read the tempo each round so a BPM edit applies from the next round.
                    if (st.slot == 0 || roundLen <= 0.0) {
                        roundLen = ChordTiming.barFrames(progBpm.coerceAtLeast(10), sr)
                        roundSustain = ChordTiming.sustainMillis(roundLen, sr)
                    }
                    val sustain = roundSustain
                    ScriptStep(roundLen, listOf(SeqAction { f ->
                        // the SAME voicing path the looper uses
                        if (inCar()) { audio.cutReverbAt(f); playBarAt(st.slot, sustain, f) }
                    }), st)
                }
                CarStep.End -> null
            }
        }
        var ended = false
        coroutineScope {
            launchActionSequencer(audio, source, playing = inCar,
                onCue = { st ->
                    if (st is CarStep.Bar) {
                        carRound = st.round      // round 1 → 0 revealed … round 5 → 4 revealed
                        carPhase = CarPhase.Playing
                        currentBar = st.slot
                        showBarShape(st.slot)
                        // AFTER currentBar moves: carSlotRevealed reads the playhead, so the
                        // schedule has only just uncovered this slot. Spoken over the chord,
                        // not instead of it — the voice is mixed well under it.
                        speakCarSlot(st.slot)
                    }
                },
                onFinished = { ended = true },
            )
        }
        if (!ended || earMode != EarMode.Car) return

        carRound = CarMode.ROUNDS     // keep the full reveal on screen
        carPhase = CarPhase.Between
        isLooping = false
        currentPlayingShape = null
        if (!carAutoAdvance) return
        delay(CarMode.GAP_MS.toLong())   // silent self-assessment gap
        if (earMode != EarMode.Car) return
        beginCarExercise(draw = true, cancelExisting = false)   // chain
    }

    /** The currently-drawn advanced progression (null until generated). */
    var advProg by mutableStateOf<app.guitar.theory.EarTraining.NamedProgression?>(null)
        private set
    /** Whether the advanced answer (name + Roman line + chords) is revealed. */
    var advRevealed by mutableStateOf(false)

    /** Draw a fresh advanced/circle progression (random named progression + key),
     *  load it into [progResolved] for the shared looper, and reset the reveal. */
    /** Snapshot of a generated advanced/circle practice progression, for ← Prev. */
    private data class AdvSnapshot(
        val np: app.guitar.theory.EarTraining.NamedProgression,
        val key: PitchClass,
        val resolved: List<ResolvedChord>,
    )

    private val advHistory = ArrayDeque<AdvSnapshot>()
    var canGoPrevAdvanced by mutableStateOf(false)
        private set

    /** Restore the previously generated advanced/circle practice progression. */
    fun previousAdvancedProgression() {
        val snap = advHistory.removeLastOrNull() ?: return
        canGoPrevAdvanced = advHistory.isNotEmpty()
        advProg = snap.np
        progKey = snap.key
        progMode = snap.np.tonicMode
        progProgression = null
        progResolved = snap.resolved
        progTranspose = 0
        advRevealed = false
        if (isLooping) { stopLoop(); startLoop() }
    }

    fun nextAdvancedProgression() {
        // Record the outgoing progression for ← Prev (practice only; cap the stack).
        if (earMode == EarMode.Practice) {
            advProg?.let { cur ->
                advHistory.addLast(AdvSnapshot(cur, progKey, progResolved))
                while (advHistory.size > 20) advHistory.removeFirst()
                canGoPrevAdvanced = true
            }
        }
        val np = when {
            circleMode -> EarTraining.randomCircleOfFifths(rng)
            advCategory == "sus" -> EarTraining.randomSus(rng)
            advCategory == "advanced2" -> EarTraining.randomAdvanced2(rng)
            else -> EarTraining.randomAdvanced(rng)
        }
        val key = fixedKey ?: PitchClass(rng.nextInt(12))
        advProg = np
        progKey = key
        progMode = np.tonicMode
        progProgression = null
        progResolved = np.resolve(key)
        progTranspose = 0
        advRevealed = false
        hasGenerated = true
        // In a CHALLENGE the loop always stops on a new progression — you play each
        // question explicitly. Practice keeps looping so you can browse hands-free.
        // Challenge AND Car stop; only Practice carries a running loop over.
        if (earMode != EarMode.Practice) stopLoop()
        else if (isLooping) { stopLoop(); startLoop() }
    }

    fun toggleAdvReveal() { advRevealed = !advRevealed }

    // Advanced challenge: self-marked (chromatic chords make multiple-choice impractical).
    val advChallengeTotal: Int = 10
    var advChActive by mutableStateOf(false)
        private set
    var advChIndex by mutableStateOf(0)
        private set
    var advChScore by mutableStateOf(0)
        private set
    var advChMarked by mutableStateOf(false)
        private set

    // No startLoop() here — the first question is played on demand like every other
    // one, matching the diatonic challenge.
    fun startAdvChallenge() {
        advChActive = true; advChIndex = 0; advChScore = 0; advChMarked = false
        nextAdvancedProgression()
    }
    fun markAdv(correct: Boolean) {
        if (!advChActive || advChMarked) return
        advChMarked = true
        advRevealed = true
        if (correct) advChScore++
    }
    fun advanceAdvChallenge() {
        if (!advChActive) return
        if (advChIndex >= advChallengeTotal - 1) { advChIndex = advChallengeTotal; stopLoop(); return }
        advChIndex++; advChMarked = false
        nextAdvancedProgression()
    }
    fun exitAdvChallenge() { advChActive = false; advChIndex = 0; stopLoop() }
    /** Header ↻ for the advanced challenge: hide the current answer again (unless it's
     *  already been marked) and stop — same progression, not a new challenge. */
    fun restartAdvQuestion() {
        if (!advChActive || advChIndex >= advChallengeTotal) return
        if (!advChMarked) advRevealed = false
        stopLoop()
    }

    // ---------- #3 Inversions trainer ----------

    /** Chord qualities selectable for the inversions trainer. */
    val invPalette: List<String> = listOf(
        "", "m", "sus2", "sus4", "aug", "dim",
        "7", "maj7", "m7", "m7b5", "dim7", "6", "m6", "9", "maj9", "m9",
    )
    var invAllowed by mutableStateOf(setOf("", "m", "7"))

    var invRoot by mutableStateOf(PitchClass.C)
        private set
    var invQuality by mutableStateOf("")
        private set
    var invInversion by mutableStateOf(0)
        private set
    var invRevealed by mutableStateOf(false)
    var invGuess by mutableStateOf<Int?>(null)
    var invStarted by mutableStateOf(false)
        private set
    var invPlaying by mutableStateOf(false)
        private set
    /** Show the current inversion's chord on the fretboard (#3). */
    var invShowFretboard by mutableStateOf(false)
    private var invJob: Job? = null

    // Drawn-chord history (root, quality, inversion) for Previous/Next (#3).
    private val invHistory = ArrayList<Triple<PitchClass, String, Int>>()
    private var invHistIndex by mutableStateOf(-1)
    val invHasPrev: Boolean get() = invHistIndex > 0
    val invHasNext: Boolean get() = invHistIndex in 0 until invHistory.lastIndex

    fun toggleInvAllowed(sym: String) {
        invAllowed = if (sym in invAllowed) invAllowed - sym else invAllowed + sym
    }

    /** Number of inversions the current chord quality has (3 for triads, 4 for 7ths). */
    fun invCount(): Int = EarQuiz.invCount(invQuality)

    private fun invMidis(inversion: Int): List<Int> {
        val q = ChordLibrary.qualities[invQuality] ?: return emptyList()
        val rootMidi = 52 + invRoot.value   // E3-ish base register
        return app.guitar.theory.Inversions.midis(rootMidi, q, inversion)
    }

    /** Draw a new chord (random allowed quality, root, and inversion) and play it. */
    fun newInversion() {
        drawInversionQuestion()
        playInversion()
    }

    private fun drawInversionQuestion() {
        val d = EarQuiz.drawInversion(invAllowed, rng)
        invQuality = d.quality
        invRoot = d.root
        invInversion = d.inversion
        invRevealed = false
        invGuess = null
        invStarted = true
        invHistIndex = EarQuiz.pushHistory(invHistory, invHistIndex, Triple(invRoot, invQuality, invInversion))
    }

    fun inversionPrev() {
        if (!invHasPrev) return
        invHistIndex--
        val (r, q, inv) = invHistory[invHistIndex]
        invRoot = r; invQuality = q; invInversion = inv; invRevealed = false; invGuess = null
        playInversion()
    }
    fun inversionNext() {
        if (!invHasNext) return
        invHistIndex++
        val (r, q, inv) = invHistory[invHistIndex]
        invRoot = r; invQuality = q; invInversion = inv; invRevealed = false; invGuess = null
        playInversion()
    }

    /** Replay the current chord in its (hidden) inversion. */
    fun playInversion() {
        val midis = invMidis(invInversion)
        if (midis.isEmpty()) return
        // D6: two non-suspending engine calls — no coroutine wrapper (it only added a frame).
        invJob?.cancel()
        invJob = null
        audio.chokeChords()
        audio.playChord(midis, strumDelayMillis = strumProvider(),
            sustainMillis = sustainProvider(), timbre = Timbre.Clarity)
        invPlaying = false
    }

    /** Audition inversion [k] of the current chord — lets the user compare by ear. */
    fun auditionInversion(k: Int) {
        val midis = invMidis(k)
        if (midis.isNotEmpty()) {
            audio.chokeChords()
            audio.playChord(midis, strumDelayMillis = strumProvider(),
                sustainMillis = sustainProvider(), timbre = Timbre.Clarity)
        }
    }

    fun toggleInvReveal() { invRevealed = !invRevealed }

    /** The current guess is right: exact, or any inversion of a symmetric chord (aug,
     *  dim7 — every inversion sounds the same). False with no guess. */
    val invGuessCorrect: Boolean get() = EarQuiz.inversionGuessCorrect(invGuess, invQuality, invInversion)

    // Inversions challenge (scored).
    val invChallengeTotal: Int = 10
    var invChActive by mutableStateOf(false)
        private set
    var invChIndex by mutableStateOf(0)
        private set
    var invChScore by mutableStateOf(0)
        private set
    var invChAnswered by mutableStateOf(false)
        private set

    fun startInvChallenge() {
        invChActive = true; invChIndex = 0; invChScore = 0; invChAnswered = false
        markChallengeStart("inversions")
        newInversion()
    }
    fun submitInvGuess() {
        if (!invChActive || invChAnswered) return
        val g = invGuess ?: return
        invChAnswered = true; invRevealed = true
        if (invGuessCorrect) invChScore++
    }
    fun advanceInvChallenge() {
        if (!invChActive) return
        if (invChIndex >= invChallengeTotal - 1) {
            invChIndex = invChallengeTotal
            reportChallengeDone("inversions", invChScore, invChallengeTotal)
            return
        }
        markElapsed("inversions")
        invChIndex++; invChAnswered = false; newInversion()
    }
    fun exitInvChallenge() { invChActive = false; invChIndex = 0 }

    // ---------- #4 Augmented vs Diminished trainer ----------

    /** Qualities selectable for the aug/dim trainer (triads + their 7th/extended forms). */
    val augDimPalette: List<String> = listOf("aug", "dim", "dim7", "m7b5", "7#5", "maj7#5")
    var augDimAllowed by mutableStateOf(setOf("aug", "dim"))

    var adRoot by mutableStateOf(PitchClass.C)
        private set
    var adQuality by mutableStateOf("aug")
        private set
    var adRevealed by mutableStateOf(false)
    var adGuess by mutableStateOf<String?>(null)
    var adStarted by mutableStateOf(false)
        private set
    /** Show the current aug/dim chord on the fretboard (#2). */
    var adShowFretboard by mutableStateOf(false)
    private var adJob: Job? = null

    // Drawn-chord history so Previous/Next revisit chords without re-randomizing (#1).
    private val adHistory = ArrayList<Pair<PitchClass, String>>()
    private var adHistIndex by mutableStateOf(-1)
    val adHasPrev: Boolean get() = adHistIndex > 0
    val adHasNext: Boolean get() = adHistIndex in 0 until adHistory.lastIndex

    fun toggleAugDimAllowed(sym: String) {
        augDimAllowed = if (sym in augDimAllowed) augDimAllowed - sym else augDimAllowed + sym
    }

    /** True family ("Augmented" / "Diminished") of a quality symbol, for grouping/feedback. */
    fun augDimFamily(sym: String): String = EarQuiz.augDimFamily(sym)

    private fun adMidis(quality: String): List<Int> = EarQuiz.qualityMidis(adRoot.value, quality)

    fun newAugDim() {
        drawAugDimQuestion()
        playAugDim()
    }

    private fun drawAugDimQuestion() {
        val (root, quality) = EarQuiz.drawAugDim(augDimAllowed, rng)
        adQuality = quality
        adRoot = root
        adRevealed = false; adGuess = null; adStarted = true
        // Append to history (dropping any forward entries if we'd branched off).
        adHistIndex = EarQuiz.pushHistory(adHistory, adHistIndex, adRoot to adQuality)
    }

    /** Revisit the previous drawn chord (no re-randomize). Resets the guess/reveal. */
    fun augDimPrev() {
        if (!adHasPrev) return
        adHistIndex--
        val (r, q) = adHistory[adHistIndex]
        adRoot = r; adQuality = q; adRevealed = false; adGuess = null
        playAugDim()
    }
    fun augDimNext() {
        if (!adHasNext) return
        adHistIndex++
        val (r, q) = adHistory[adHistIndex]
        adRoot = r; adQuality = q; adRevealed = false; adGuess = null
        playAugDim()
    }
    fun playAugDim() {
        val midis = adMidis(adQuality)
        if (midis.isEmpty()) return
        adJob?.cancel()
        adJob = null
        audio.chokeChords()
        audio.playChord(midis, strumDelayMillis = strumProvider(),
            sustainMillis = sustainProvider(), timbre = Timbre.Clarity)
    }
    /** Audition quality [sym] at the current root — compare aug vs dim sounds. */
    fun auditionAugDim(sym: String) {
        val midis = adMidis(sym)
        if (midis.isNotEmpty()) {
            audio.chokeChords()
            audio.playChord(midis, strumDelayMillis = strumProvider(),
                sustainMillis = sustainProvider(), timbre = Timbre.Clarity)
        }
    }
    fun toggleAugDimReveal() { adRevealed = !adRevealed }

    // Aug/Dim challenge (scored).
    val augDimChallengeTotal: Int = 10
    var adChActive by mutableStateOf(false)
        private set
    var adChIndex by mutableStateOf(0)
        private set
    var adChScore by mutableStateOf(0)
        private set
    var adChAnswered by mutableStateOf(false)
        private set

    fun startAugDimChallenge() {
        adChActive = true; adChIndex = 0; adChScore = 0; adChAnswered = false
        markChallengeStart("augdim")
        newAugDim()
    }
    fun submitAugDimGuess() {
        if (!adChActive || adChAnswered) return
        val g = adGuess ?: return
        adChAnswered = true; adRevealed = true
        if (g == adQuality) adChScore++
    }
    fun advanceAugDimChallenge() {
        if (!adChActive) return
        if (adChIndex >= augDimChallengeTotal - 1) {
            adChIndex = augDimChallengeTotal
            reportChallengeDone("augdim", adChScore, augDimChallengeTotal)
            return
        }
        markElapsed("augdim")
        adChIndex++; adChAnswered = false; newAugDim()
    }
    fun exitAugDimChallenge() { adChActive = false; adChIndex = 0 }

    // ---------- #6 Interval identification (ascending/descending) ----------

    val intervalChallengeTotal: Int = 10
    /** Major key the I–V–I reference + tonic are built from (transposable). */
    var intervalKey by mutableStateOf(PitchClass.C)
        private set
    /** Net semitones the interval key has been transposed from C (0 = C). */
    var intervalTransposeSteps by mutableStateOf(0)
        private set
    var intervalDirection by mutableStateOf(IntervalDirection.Descending)
    /** Play the I–V–I cadence before the first question and on every key change. Off by
     *  default: a bare tonic is enough reference for interval work. */
    var intervalCadence by mutableStateOf(false)
    /** Chromatic draw may ask a unison (off by default — it is a giveaway). */
    var intervalIncludeUnison by mutableStateOf(false)
    /** Draw from the key's scale degrees (default) or from all 13 chromatic intervals. */
    var intervalSource by mutableStateOf(IntervalSource.Diatonic)
    /** Scale the diatonic draw uses — also picks the I–V–I vs i–V–i cadence. */
    var intervalMode by mutableStateOf(TrainingMode.Major)
    /** Draw from major AND minor together: 3 and ♭3, 6 and ♭6, 7 and ♭7. */
    var intervalBoth by mutableStateOf(true)
    /** Target STEPS (semitones above the tonic, 0..12) the diatonic draw may pick. All have
     *  a box; the unison, half step and tritone are off by default. */
    var intervalSteps by mutableStateOf(IntervalTrainer.DEFAULT_STEPS)
        private set
    /** Choose the scale (null = both): switches on exactly that scale's boxes. Any other
     *  box can then be added. Choosing the current scale again changes nothing. */
    fun chooseIntervalScale(mode: TrainingMode?) {
        if (if (mode == null) intervalBoth else !intervalBoth && mode == intervalMode) return
        intervalBoth = mode == null
        if (mode != null) intervalMode = mode
        intervalSteps = IntervalTrainer.scaleSteps(intervalMode, intervalBoth)
    }
    private val intervalActiveSteps: Set<Int>
        get() = EarQuiz.intervalActiveSteps(intervalSteps, IntervalTrainer.scaleSteps(intervalMode, intervalBoth))
    /** In Both, the scale the current question's cadence is played in. */
    private var intervalQuestionMode by mutableStateOf(TrainingMode.Major)
    /** Show a fretboard under the question with every tonic marked, to try it by hand. */
    var intervalShowFretboard by mutableStateOf(false)
    val intervalFretboardCamera = FretboardCamera()
    /** Scale step the current diatonic question targets (null in chromatic mode). */
    var intervalStep by mutableStateOf<Int?>(null)
        private set

    /** Mode the key is heard in: the chosen scale when diatonic, else major. */
    val intervalKeyMode: TrainingMode
        get() = when {
            intervalSource != IntervalSource.Diatonic -> TrainingMode.Major
            intervalBoth -> intervalQuestionMode
            else -> intervalMode
        }

    /** Switch a step box on/off; the last box left on stays on. */
    fun toggleIntervalStep(step: Int) {
        val next = if (step in intervalSteps) intervalSteps - step else intervalSteps + step
        if (next.isNotEmpty()) intervalSteps = next
    }

    /** Draw questions ONLY from the saved interval misses (weighted most-missed first),
     *  in the direction each was missed. Falls back to the normal draw while there are none. */
    var intervalFromMisses by mutableStateOf(false)
    /** How many interval misses are saved (for the toggle's label). */
    val intervalMissCount: Int get() = intervalMissesProvider().size
    /** The misses draw is live: the toggle is on AND there is something to draw. */
    private val intervalMissDrawActive: Boolean
        get() = intervalFromMisses && intervalMissesProvider().isNotEmpty()

    /** The answer chips: every chromatic interval, or only what the diatonic draw can produce.
     *  The misses draw can ask any interval, so it offers the full chromatic set. */
    fun intervalAnswerChoices(): List<IntervalChoice> =
        if (intervalSource == IntervalSource.Chromatic || intervalMissDrawActive)
            IntervalTrainer.INTERVALS.filter { intervalIncludeUnison || it.semitones > 0 }
        else IntervalTrainer.stepAnswerSet(intervalActiveSteps, intervalDirection)
            .map { IntervalTrainer.choiceFor(it) }
    /** Harmonic mode: sound tonic + target TOGETHER (else melodic: one after the other). */
    var intervalHarmonic by mutableStateOf(false)
    /** A new random key for every question (default); off = stay in [intervalKey]. */
    var intervalRandomKey by mutableStateOf(true)
    var intervalChActive by mutableStateOf(false)
        private set
    var intervalChIndex by mutableStateOf(0)
        private set
    var intervalChScore by mutableStateOf(0)
        private set
    var intervalChAnswered by mutableStateOf(false)
        private set
    /** Current question: interval size (semitones) and the direction it's played. */
    var intervalSemitones by mutableStateOf(0)
        private set
    var intervalAscending by mutableStateOf(true)
        private set
    var intervalGuess by mutableStateOf<Int?>(null)
    var intervalPlaying by mutableStateOf(false)
        private set
    private var intervalJob: Job? = null

    /** Tonic MIDI for the current key, anchored near C4 so intervals stay audible
     *  in both directions. */
    fun intervalTonicMidi(): Int = EarQuiz.intervalTonicMidi(intervalKey.value)

    fun intervalTranspose(n: Int) {
        intervalKey = PitchClass(((intervalKey.value + n) % 12 + 12) % 12)
        intervalTransposeSteps += n
        if (!intervalChActive) return
        if (intervalCadence) playIntervalTonicCadence() else playIntervalQuestion()
    }

    /** I–V–I in major, i–V–i (harmonic-minor dominant) in minor. */
    private suspend fun playIntervalCadenceInline() {
        val mode = intervalKeyMode
        for (deg in listOf(1, 5, 1)) {
            val root = EarTraining.degreeRoot(intervalKey, deg, mode)
            val q = when {
                mode == TrainingMode.Major -> EarTraining.MAJOR_DEGREES[deg]?.triadQuality
                deg == 5 -> EarTraining.MINOR_DOMINANT.triadQuality
                else -> EarTraining.MINOR_DEGREES[deg]?.triadQuality
            } ?: ""
            playSymbolOnce(NoteSpeller.spell(root) + q, 600)
            delay(650)
        }
    }

    /** Play the key's cadence to anchor the tonic. */
    fun playIntervalTonicCadence() = launchIntervalSound { playIntervalCadenceInline() }

    // ---------- Interval REFERENCE playback (Theory tab / song-refs dialog) ----------
    // Independent of the challenge's key and harmonic settings: a fixed C4 base so every
    // row sounds alike. Plays the leap melodically, then both notes together, because the
    // stacked version is what makes the interval's colour unmistakable.

    /** Which reference row is currently sounding (drives the ▶/■ button), or null. */
    var intervalPreviewId by mutableStateOf<String?>(null)
        private set
    private var intervalPreviewJob: Job? = null
    /** Bumped per preview launch: a cancelled preview's `finally` only clears the ▶/■
     *  state while it is still the newest one (the replacement already set its own id). */
    private var intervalPreviewGen = 0

    /** [baseMidi] is the reference note: C4 on the Theory tab, the question's tonic in
     *  the trainer's dialogs. */
    fun playIntervalPreview(id: String, semitones: Int, ascending: Boolean, baseMidi: Int = 60) {
        intervalPreviewJob?.cancel()
        intervalPreviewId = id
        val gen = ++intervalPreviewGen
        intervalPreviewJob = scope.launch {
            try {
                audio.chokeChords()   // start of a phrase; the notes inside it may overlap
                val base = baseMidi
                val target = if (ascending) base + semitones else base - semitones
                soundInterval(base, target, harmonic = false)
                delay(150)
                soundInterval(base, target, harmonic = true)
            } finally {
                if (gen == intervalPreviewGen) intervalPreviewId = null
            }
        }
    }

    /** Play a song's few-note [melody] snippet (see [IntervalSongs.melodyNotes]); shares the
     *  ▶/■ state with [playIntervalPreview], so starting one stops the other. */
    /** With [anchorMidi], the snippet's leap of [semitones] ([ascending]) starts on that
     *  note — the trainer plays songs on the pitches of the question just asked. */
    fun playMelodySnippet(id: String, melody: String, semitones: Int = 0, ascending: Boolean = true,
                          anchorMidi: Int? = null) {
        intervalPreviewJob?.cancel()
        intervalPreviewId = id
        val gen = ++intervalPreviewGen
        intervalPreviewJob = scope.launch {
            try {
                audio.chokeChords()
                val notes = if (anchorMidi == null) IntervalSongs.melodyNotes(melody)
                    else IntervalSongs.melodyNotesAnchored(melody, semitones, ascending, anchorMidi)
                for (n in notes) {
                    val ms = (n.eighths * IntervalSongs.EIGHTH_MS).toLong()
                    // Gated just short of the next onset: detached, dry, no ring-over.
                    audio.playNote(n.midi, durationMillis = (ms * 0.9).toInt().coerceAtLeast(60), timbre = Timbre.Soft)
                    delay(ms)
                }
                delay(200)
            } finally {
                if (gen == intervalPreviewGen) intervalPreviewId = null
            }
        }
    }

    fun stopIntervalPreview() {
        intervalPreviewJob?.cancel()
        intervalPreviewGen++
        intervalPreviewId = null
    }

    /** Interval notes are short, soft and dry ([Timbre.Soft]) so the two pitches stay distinct. */
    private val intervalNoteMs = 600

    /** Sound [tonic] and [target]: one after the other, or together when [harmonic]. */
    private suspend fun soundInterval(tonic: Int, target: Int, harmonic: Boolean) {
        if (harmonic) {
            audio.playChord(listOf(tonic, target), strumDelayMillis = 0,
                sustainMillis = 1000, timbre = Timbre.Soft)
            delay(1050)
        } else {
            audio.playNote(tonic, durationMillis = intervalNoteMs, timbre = Timbre.Soft)
            delay(650)
            audio.playNote(target, durationMillis = intervalNoteMs, timbre = Timbre.Soft)
            delay(650)
        }
    }

    private fun intervalTargetMidi(semitones: Int = intervalSemitones): Int =
        IntervalTrainer.targetMidi(intervalTonicMidi(), semitones, intervalAscending)

    /** Run one interval-trainer sound job, cancelling whatever was playing. */
    private fun launchIntervalSound(block: suspend () -> Unit) {
        intervalJob?.cancel()
        intervalPlaying = true
        // The cancelled job's `finally` runs after this one set intervalPlaying=true:
        // only the newest job may clear it.
        val gen = ++intervalSoundGen
        intervalJob = scope.launch {
            try { audio.chokeChords(); block() } finally { if (gen == intervalSoundGen) intervalPlaying = false }
        }
    }
    private var intervalSoundGen = 0

    /** Re-sound just the tonic note (the reference). */
    fun playIntervalTonic() = launchIntervalSound {
        audio.playNote(intervalTonicMidi(), durationMillis = intervalNoteMs, timbre = Timbre.Soft)
    }

    /** Sound only the question's second note, without the tonic. */
    fun playIntervalTarget() = launchIntervalSound {
        audio.playNote(intervalTargetMidi(), durationMillis = intervalNoteMs, timbre = Timbre.Soft)
    }

    /** Sound tonic and target together, whatever the playback setting. */
    fun playIntervalTogether() = launchIntervalSound {
        soundInterval(intervalTonicMidi(), intervalTargetMidi(), harmonic = true)
    }

    /** Play the current interval question: tonic then target (melodic), or both
     *  together (harmonic mode). */
    fun playIntervalQuestion() = launchIntervalSound {
        soundInterval(intervalTonicMidi(), intervalTargetMidi(), intervalHarmonic)
    }

    /** Semitones of the question before this one, so the next draw can avoid it. */
    private var lastIntervalSemitones: Int? = null

    /** Draw the next question. Returns true when the key changed (the cadence should
     *  re-anchor it before the question sounds). */
    private fun drawIntervalQuestion(): Boolean {
        val oldKey = intervalKey
        val oldMode = intervalKeyMode
        if (intervalRandomKey) intervalKey = IntervalTrainer.randomOtherKey(intervalKey, rng)
        val missStats = if (intervalFromMisses) IntervalMisses.stats(intervalMissesProvider()) else emptyList()
        val d = EarQuiz.drawInterval(intervalSource, intervalDirection, intervalActiveSteps, intervalIncludeUnison,
            missStats, lastIntervalSemitones, rng)
        intervalAscending = d.ascending
        intervalSemitones = d.semitones
        intervalStep = d.step
        // Both: anchor the key in the scale the target belongs to (♭3 → minor, 3 → major);
        // a shared step (or the half step / tritone) keeps whichever scale the last question used.
        if (intervalBoth) d.step?.let { IntervalTrainer.stepMode(it) }?.let { intervalQuestionMode = it }
        lastIntervalSemitones = d.semitones
        intervalGuess = null
        intervalChAnswered = false
        return intervalKey != oldKey || intervalKeyMode != oldMode
    }

    /** Every question of this challenge so far, index = [intervalChIndex]. */
    private val intervalLog = mutableListOf<EarQuiz.IntervalQuestion>()

    /** Write the live question back into the log (keeping whether its miss was saved). */
    private fun saveIntervalQuestion() {
        val q = EarQuiz.IntervalQuestion(intervalKey, intervalQuestionMode, intervalSemitones, intervalAscending,
            intervalStep, intervalGuess, intervalChAnswered,
            intervalLog.getOrNull(intervalChIndex)?.missRecorded ?: false)
        if (intervalChIndex < intervalLog.size) intervalLog[intervalChIndex] = q else intervalLog.add(q)
        intervalChScore = EarQuiz.intervalScore(intervalLog)
    }

    private fun applyIntervalQuestion(q: EarQuiz.IntervalQuestion) {
        intervalKey = q.key; intervalQuestionMode = q.questionMode
        intervalSemitones = q.semitones; intervalAscending = q.ascending; intervalStep = q.step
        intervalGuess = q.guess; intervalChAnswered = q.answered
    }

    /** Save the current question's miss on the device, once, if it was answered wrong. */
    private fun recordIntervalMissIfWrong() {
        val q = intervalLog.getOrNull(intervalChIndex) ?: return
        if (!EarQuiz.intervalMissToRecord(q)) return
        onIntervalMiss(IntervalMiss(q.semitones, q.ascending, q.guess!!, intervalTonicMidi(), System.currentTimeMillis()))
        intervalLog[intervalChIndex] = q.copy(missRecorded = true)
    }

    /** ‹ Prev is possible from the 2nd question on (not on the score screen). */
    val intervalCanGoBack: Boolean
        get() = intervalChActive && intervalChIndex in 1 until intervalChallengeTotal

    /** Back to the previous question, as it was (same key and notes, your answer kept). */
    fun previousIntervalQuestion() {
        if (!intervalCanGoBack) return
        saveIntervalQuestion()
        intervalChIndex--
        applyIntervalQuestion(intervalLog[intervalChIndex])
        launchIntervalSound { soundInterval(intervalTonicMidi(), intervalTargetMidi(), intervalHarmonic) }
    }

    /** Misclick: take the answer back so the next tap counts as the answer instead. */
    fun changeIntervalAnswer() {
        if (!intervalChActive || !intervalChAnswered) return
        intervalGuess = null
        intervalChAnswered = false
        saveIntervalQuestion()
    }

    fun startIntervalChallenge() {
        intervalChActive = true; intervalChIndex = 0; intervalChScore = 0
        markChallengeStart("intervals")
        intervalLog.clear()
        drawIntervalQuestion()
        saveIntervalQuestion()
        // Anchor the key (when the cadence is on), then sound the first interval.
        launchIntervalSound {
            if (intervalCadence) {
                playIntervalCadenceInline()
                delay(300)
                audio.chokeChords()   // the anchoring cadence must stop before the question
            }
            soundInterval(intervalTonicMidi(), intervalTargetMidi(), intervalHarmonic)
        }
    }

    /**
     * Tap an answer chip. The first tap of a question IS the answer (no Submit): it is
     * graded at once. Every tap, before or after answering, sounds the chosen interval
     * from this question's tonic in its direction, so a wrong pick can be compared
     * against the real one by ear.
     */
    fun chooseIntervalGuess(semitones: Int) {
        if (!intervalChActive) return
        if (!intervalChAnswered) {
            intervalGuess = semitones
            intervalChAnswered = true
            saveIntervalQuestion()
        }
        launchIntervalSound { soundInterval(intervalTonicMidi(), intervalTargetMidi(semitones), intervalHarmonic) }
    }

    fun advanceIntervalChallenge() {
        if (!intervalChActive) return
        saveIntervalQuestion()
        recordIntervalMissIfWrong()
        if (intervalChIndex >= intervalChallengeTotal - 1) {
            intervalChIndex = intervalChallengeTotal
            reportChallengeDone("intervals", intervalChScore, intervalChallengeTotal)
            return
        }
        markElapsed("intervals")
        intervalChIndex++
        if (intervalChIndex < intervalLog.size) {
            // Forward again after ‹ Prev: the question as it was.
            applyIntervalQuestion(intervalLog[intervalChIndex])
            launchIntervalSound { soundInterval(intervalTonicMidi(), intervalTargetMidi(), intervalHarmonic) }
            return
        }
        val keyChanged = drawIntervalQuestion()
        saveIntervalQuestion()
        // A new key in diatonic mode is re-anchored by its cadence; a chromatic interval
        // needs no key, so it sounds straight away.
        launchIntervalSound {
            if (intervalCadence && keyChanged && intervalSource == IntervalSource.Diatonic) {
                playIntervalCadenceInline()
                delay(300)
                audio.chokeChords()
            }
            soundInterval(intervalTonicMidi(), intervalTargetMidi(), intervalHarmonic)
        }
    }

    fun exitIntervalChallenge() {
        if (intervalChActive && intervalChIndex < intervalChallengeTotal) { saveIntervalQuestion(); recordIntervalMissIfWrong() }
        intervalChActive = false; intervalChIndex = 0; intervalChAnswered = false
    }

    private suspend fun playCadenceInline() {
        val map = flavorDegreesMap()
        for (deg in listOf(1, 5, 1)) {
            val root = EarTraining.degreeRoot(flavorKey, deg, flavorMode)
            val symbol = NoteSpeller.spell(root) + (map[deg]?.triadQuality ?: "")
            playSymbolOnce(symbol, 600)
            delay(650)
        }
    }

    /** Voice [symbol] (E-shape preferred) and strum it once with the clarity timbre. */
    private fun playSymbolOnce(symbol: String, sustainMs: Int) {
        val parsed = ChordLibrary.parse(symbol) ?: return
        val (root, q) = parsed
        val tuning = tuningProvider()
        val shapes = ChordShapeGenerator().shapesFor(root, q, tuning, frets = DISPLAY_FRETS)
        val shape = shapes.eShapeOrFirst() ?: return
        val midis = shape.midis
        if (midis.isEmpty()) return
        audio.chokeChords()      // one chord at a time — see playEarChord
        audio.playChord(midis, strumDelayMillis = strumProvider(), sustainMillis = sustainMs, timbre = Timbre.Clarity)
    }

    // ---------- Saved settings (restored on launch) ----------

    /**
     * Every user-chosen ear-training setting as "key=value" lines — voicing, chord type,
     * generator, tempo, interval options, toggles. Reading it inside a snapshotFlow makes
     * any change observable, so AppState saves on change. Questions, scores and other
     * per-run state are deliberately NOT here. Mirror of web EarTrainingState.exportSettings.
     */
    fun exportSettings(): String = EarSettingsCodec.encode(EarSettings(
        bools = settingBools.associate { it.key to it.get() },
        bpm = progBpm, carVolume = carSpeechVolume, level = chordTypeLevel,
        tab = progSubMode.name, source = challengeSource.name,
        intervalDirection = intervalDirection, intervalSource = intervalSource, intervalMode = intervalMode,
        advCategory = advCategory, fixedKey = fixedKey?.value,
        flavorAllowed = flavorAllowed, invAllowed = invAllowed, augDimAllowed = augDimAllowed,
        intervalSteps = intervalSteps,
    ))

    /** The on/off settings: saved key, getter, setter — in [EarSettingsCodec.BOOL_KEYS]
     *  order (restore applies them in that order). Checked against it at construction. */
    private class BoolSetting(val key: String, val get: () -> Boolean, val set: (Boolean) -> Unit)
    private val settingBools: List<BoolSetting> = listOf(
        BoolSetting("shell", { earShellVoicing }, { v -> earShellVoicing = v }),
        BoolSetting("mix", { earMixAll }, { v -> earMixAll = v }),
        BoolSetting("harmMinor", { earHarmonicMinor }, { v -> earHarmonicMinor = v }),
        BoolSetting("incMajor", { includeMajor }, { v -> includeMajor = v }),
        BoolSetting("incMinor", { includeMinor }, { v -> includeMinor = v }),
        BoolSetting("fret", { showFretboard }, { v -> showFretboard = v }),
        BoolSetting("boostTonic", { earBoostTonic }, { v -> earBoostTonic = v }),
        BoolSetting("follow", { challengeFollowPlayhead }, { v -> challengeFollowPlayhead = v }),
        BoolSetting("showAnsMiss", { challengeShowAnswerOnMiss }, { v -> challengeShowAnswerOnMiss = v }),
        BoolSetting("kbMinor", { keyboardMinor }, { v -> keyboardMinor = v }),
        BoolSetting("flMajor", { flavorIncludeMajor }, { v -> flavorIncludeMajor = v }),
        BoolSetting("flMinor", { flavorIncludeMinor }, { v -> flavorIncludeMinor = v }),
        BoolSetting("flFret", { flavorShowFretboard }, { v -> flavorShowFretboard = v }),
        BoolSetting("refChords", { degreeRefChords }, { v -> degreeRefChords = v }),
        BoolSetting("carAuto", { carAutoAdvance }, { v -> carAutoAdvance = v }),
        BoolSetting("carSpeak", { carSpeakChords }, { v -> carSpeakChords = v }),
        BoolSetting("tapAudition", { degreeKeyTapAuditions }, { v -> degreeKeyTapAuditions = v }),
        BoolSetting("lpCoach", { auditionCoachSeen }, { v -> auditionCoachSeen = v }),
        BoolSetting("invFret", { invShowFretboard }, { v -> invShowFretboard = v }),
        BoolSetting("adFret", { adShowFretboard }, { v -> adShowFretboard = v }),
        BoolSetting("ivCadence", { intervalCadence }, { v -> intervalCadence = v }),
        BoolSetting("ivUnison", { intervalIncludeUnison }, { v -> intervalIncludeUnison = v }),
        BoolSetting("ivBoth", { intervalBoth }, { v -> intervalBoth = v }),
        BoolSetting("ivFret", { intervalShowFretboard }, { v -> intervalShowFretboard = v }),
        BoolSetting("ivMisses", { intervalFromMisses }, { v -> intervalFromMisses = v }),
        BoolSetting("ivHarm", { intervalHarmonic }, { v -> intervalHarmonic = v }),
        BoolSetting("ivRandKey", { intervalRandomKey }, { v -> intervalRandomKey = v }),
        BoolSetting("adv", { advancedMode }, { v -> advancedMode = v }),
        BoolSetting("circle", { circleMode }, { v -> circleMode = v }),
        BoolSetting("iii", { iiiFocusMode }, { v -> iiiFocusMode = v }),
        BoolSetting("t6", { third6FocusMode }, { v -> third6FocusMode = v }),
    ).also { t -> check(t.map { it.key } == EarSettingsCodec.BOOL_KEYS) { "ear setting keys out of sync" } }

    private fun <E : Enum<E>> enumNamed(name: String?, values: Array<E>): E? = values.firstOrNull { it.name == name }

    /** Restore [exportSettings] output. Unknown keys and bad values are ignored (each
     *  field keeps its default), so an older or newer saved string never breaks launch. */
    fun importSettings(raw: String) {
        val p = EarSettingsCodec.decode(raw)
        for (b in settingBools) p.bools[b.key]?.let { b.set(it) }
        p.bpm?.let { progBpm = it }
        p.carVolume?.let { carSpeechVolume = it }
        p.level?.let { chordTypeLevel = it }
        enumNamed(p.tab, EarSubMode.entries.toTypedArray())?.let { switchTab(it) }
        enumNamed(p.source, ChallengeSource.entries.toTypedArray())?.let { challengeSource = it }
        p.intervalDirection?.let { intervalDirection = it }
        p.intervalSource?.let { intervalSource = it }
        p.intervalMode?.let { intervalMode = it }
        p.advCategory?.let { advCategory = it }
        if (p.fixedKeyPresent) fixedKey = p.fixedKey?.let { PitchClass(it) }
        p.flavorAllowed?.let { flavorAllowed = it }
        p.invAllowed?.let { invAllowed = it }
        p.augDimAllowed?.let { augDimAllowed = it }
        p.intervalSteps?.let { intervalSteps = it }
    }

    // ---------- Challenges in progress (restored on launch) ----------

    /**
     * Every challenge in progress ([EarRunsCodec] text; "" = none), saved like the settings
     * so closing the app does not lose the score. A finished challenge is not here: its
     * result is already in the high-score table. Mirror of web EarTrainingState.exportRuns.
     */
    fun exportRuns(): String {
        fun score(kind: String, active: Boolean, index: Int, score: Int, answered: Boolean): Pair<String, ScoreRun>? =
            if (active && index < EarRunsCodec.TOTAL) kind to ScoreRun(index, score, answered, kindElapsed[kind] ?: 0L) else null
        return EarRunsCodec.encode(EarRuns(
            progression = exportProgRun(),
            interval = if (intervalChActive && intervalChIndex < intervalChallengeTotal) {
                // Read the live fields: the log itself is not observable.
                intervalGuess; intervalChAnswered; intervalChScore
                IntervalRun(intervalChIndex, kindElapsed["intervals"] ?: 0L, intervalLog.toList())
            } else null,
            scores = listOfNotNull(
                score("note2chord", n2cChActive, n2cChIndex, n2cChScore, n2cChGuess != null),
                score("flavor", flavorChActive, flavorChIndex, flavorChScore, flavorChAnswered),
                score("advanced", advChActive, advChIndex, advChScore, advChMarked),
                score("inversions", invChActive, invChIndex, invChScore, invChAnswered),
                score("augdim", adChActive, adChIndex, adChScore, adChAnswered),
            ).toMap(),
        ))
    }

    private fun exportProgRun(): ProgRun? {
        if (!challengeActive || challengeIndex >= challengeTotal) return null
        challengeMarkTick; progProgression; progResolved   // observed: Mark wrong, re-roll
        return ProgRun(
            challengeIndex, challengeElapsedMs, challengeAnswers, challengeBarsCorrect, challengeMistakesRecorded.toSet(),
            challengeLog.mapIndexed { i, q ->
                // The open question's guesses reach the log only on Next / Prev.
                if (i == challengeIndex) ProgRunQuestion(q.key.value, q.prog, q.resolved,
                    challengeGuessDegree, challengeGuessExt, challengeGuessLabel, challengeGuessDominant)
                else ProgRunQuestion(q.key.value, q.prog, q.resolved, q.guessDeg, q.guessExt, q.guessLabel, q.guessDom)
            },
        )
    }

    /** Restore [exportRuns] output: each challenge continues where it was, silently (Play
     *  sounds the question). A kind with no saved run is closed — what "" (reset) does. */
    fun importRuns(raw: String) {
        val r = EarRunsCodec.decode(raw)
        restoreProgRun(r.progression)
        restoreIntervalRun(r.interval)
        restoreScoreRun("note2chord", r.scores) { on, i, s ->
            n2cChActive = on; n2cChIndex = i; n2cChScore = s; n2cChGuess = null
            if (on) nextN2cChallenge()
        }
        restoreScoreRun("flavor", r.scores) { on, i, s ->
            flavorChActive = on; flavorChIndex = i; flavorChScore = s; flavorChAnswered = false
            if (on) drawFlavorQuestion()
        }
        restoreScoreRun("inversions", r.scores) { on, i, s ->
            invChActive = on; invChIndex = i; invChScore = s; invChAnswered = false
            if (on) drawInversionQuestion()
        }
        restoreScoreRun("augdim", r.scores) { on, i, s ->
            adChActive = on; adChIndex = i; adChScore = s; adChAnswered = false
            if (on) drawAugDimQuestion()
        }
        // Shares prog* with the progression challenge: draw only when it is the one on screen.
        restoreScoreRun("advanced", r.scores) { on, i, s ->
            advChActive = on; advChIndex = i; advChScore = s; advChMarked = false
            if (on && specialProgMode) nextAdvancedProgression()
        }
        // Land in the restored challenge (switchTab puts these tabs on Practice).
        if (when (progSubMode) {
                EarSubMode.Note2Chord -> n2cChActive
                EarSubMode.Flavor -> flavorChActive
                EarSubMode.Inversions -> invChActive
                EarSubMode.AugDim -> adChActive
                else -> false
            }) earMode = EarMode.Challenge
    }

    /** [apply] gets (running, question index, score). A run closed after answering its last
     *  question goes to the score screen and is recorded, as Next would have done. */
    private fun restoreScoreRun(kind: String, runs: Map<String, ScoreRun>, apply: (Boolean, Int, Int) -> Unit) {
        val run = runs[kind]
        if (run == null) { apply(false, 0, 0); return }
        markChallengeStart(kind, run.elapsedMs)
        apply(true, run.resumeIndex, run.score)
        if (run.resumeIndex >= EarRunsCodec.TOTAL && kind != "advanced")
            scope.launch { reportChallengeDone(kind, run.score, EarRunsCodec.TOTAL) }
    }

    private fun restoreProgRun(run: ProgRun?) {
        if (run == null) { if (challengeActive) exitChallenge(); return }
        challengeAnswers = run.answers
        challengeBarsCorrect = run.bars
        challengeMistakesRecorded.clear()
        challengeMistakesRecorded.addAll(run.missed)
        challengeMarkTick++
        challengeLog.clear()
        run.questions.mapTo(challengeLog) {
            QState(PitchClass(it.key), it.prog.mode, it.prog, it.resolved, it.guessDeg, it.guessExt, it.guessLabel, it.guessDom)
        }
        challengeElapsedMs = run.elapsedMs
        challengeStartMs = System.currentTimeMillis() - run.elapsedMs
        challengeDurationMs = 0L
        challengeIndex = run.index
        challengeActive = true
        applyChallengeQuestion(challengeLog[run.index])
    }

    private fun restoreIntervalRun(run: IntervalRun?) {
        if (run == null) { intervalChActive = false; intervalChIndex = 0; intervalChAnswered = false; return }
        markChallengeStart("intervals", run.elapsedMs)
        intervalLog.clear()
        intervalLog.addAll(run.questions)
        intervalChIndex = run.index
        intervalChActive = true
        applyIntervalQuestion(intervalLog[run.index])
        lastIntervalSemitones = intervalLog.last().semitones
        intervalChScore = EarQuiz.intervalScore(intervalLog)
    }

    /** Stop every looping sound this screen owns (practice loop / car mode, drill, library
     *  preview, interval preview), for AppState.stopAllTransports (D1). Unlike [release]
     *  it leaves one-shot challenge playback alone. Web twin: stopTransports(). */
    fun stopTransports() {
        if (carRunning) stopCarExercise()
        else if (isLooping) stopLoop()
        if (drillKey != null) stopDrill()
        if (libPlayingId != null) libraryStop()
        if (intervalPreviewId != null) stopIntervalPreview()
    }

    /** A car exercise is sounding, or waiting its gap before auto-chaining the next one. */
    private val carRunning: Boolean
        get() = carPhase == CarPhase.Beeps || carPhase == CarPhase.Playing ||
            (carPhase == CarPhase.Between && carAutoAdvance)

    /** True while any of the sounds [stopTransports] stops is running (snapshot-observable). */
    val isTransportPlaying: Boolean
        get() = isLooping || carRunning || drillKey != null ||
            libPlayingId != null || intervalPreviewId != null

    /** Leaving the screen (system Back, tab switch): stop every sound it owns — loops,
     *  library preview, drill, interval preview — then cancel the one-shot jobs (D4; the
     *  web twin's release() runs the same list). */
    fun release() {
        stopLoop()
        libraryStop()
        stopDrill()
        stopIntervalPreview()
        n2cJob?.cancel()
        n2cJob = null
        flavorJob?.cancel()
        flavorJob = null
        cadenceJob?.cancel()
        cadenceJob = null
        invJob?.cancel()
        invJob = null
        adJob?.cancel()
        adJob = null
        intervalJob?.cancel()
        intervalJob = null
    }
}

enum class EarSubMode { Progression, Note2Chord, Flavor, Inversions, AugDim, Intervals, Drill, Workout }

/** Where Progression Challenge questions come from: the generator settings (normal), or
 *  strictly the progressions tracked in the Drill tab, weighted most-missed-first. */
/** Where challenge questions come from: the generator, the Drill list (progressions
 *  missed), or the trouble list (progressions built around the moves you miss). */
enum class ChallengeSource { Generator, DrillList, Trouble }

/** Within any tab: free Practice or scored Challenge rounds. */
enum class EarMode { Practice, Challenge, Car }

/** Where a Car-mode exercise is: [Idle] (nothing running), [Beeps] (lead-in),
 *  [Playing] (a round is sounding), [Between] (finished, awaiting replay / auto-advance). */
enum class CarPhase { Idle, Beeps, Playing, Between }
