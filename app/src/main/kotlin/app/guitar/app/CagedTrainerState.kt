package app.guitar.app

import app.guitar.theory.Kv
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import app.guitar.audio.AudioEngine
import app.guitar.theory.CagedBox
import app.guitar.theory.CagedMode
import app.guitar.theory.CagedNote
import app.guitar.theory.CagedScales
import app.guitar.theory.CagedShapeTable
import app.guitar.theory.ChordTiming
import app.guitar.theory.DrillStep
import app.guitar.theory.ExplorePosition
import app.guitar.theory.Fretboard
import app.guitar.theory.FretPosition
import app.guitar.theory.PitchClass
import app.guitar.theory.ScaleSubset
import app.guitar.theory.ScriptSource
import app.guitar.theory.ScriptStep
import app.guitar.theory.TriadShape
import app.guitar.theory.Tunings
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlin.random.Random

/**
 * State + play loop for the guitar "Guitar practice" trainer (Android).
 * Mirror of chorect-web/src/app/cagedTrainerState.ts.
 *
 * Two sections, chosen from the dropdown at the top of the screen:
 *  - **Scales** — the CAGED boxes, with tabs Practice (the guided 34-step run),
 *    Challenge (random unscored prompts) and Explore (free position browser).
 *  - **Triads** — the 24 close-voiced triad inversions, top string group first.
 */
enum class TrainerSection { Scales, Triads }
enum class TrainerTab { Practice, Challenge, Explore }
enum class ExploreScale { Major, Minor, Pentatonic }

data class ChallengePrompt(
    val key: PitchClass,
    val box: CagedBox,
    val mode: CagedMode,
    val subset: ScaleSubset,
    val pattern: Int,
)

@Stable
class CagedTrainerState(
    private val audio: AudioEngine,
    private val scope: CoroutineScope,
) {
    val tuning = Tunings.standard

    var section by mutableStateOf(TrainerSection.Scales); private set
    var tab by mutableStateOf(TrainerTab.Practice); private set
    var key by mutableStateOf(PitchClass.G); private set
    var bpm by mutableStateOf(80); private set
    var audioDemo by mutableStateOf(true); private set
    var reveal by mutableStateOf(false); private set
    var isPlaying by mutableStateOf(false); private set
    var stepIndex by mutableStateOf(0); private set
    var challenge by mutableStateOf<ChallengePrompt?>(null); private set
    /** Note currently sounding in a Practice sweep (drives the fretboard highlight). */
    var activeNote by mutableStateOf<FretPosition?>(null); private set
    /** Index 0..23 of the triad currently selected/sounding, or -1. */
    var activeTriad by mutableStateOf(-1); private set
    /** Explore tab: which scale + which position is shown. */
    var exploreScale by mutableStateOf(ExploreScale.Major); private set
    var explorePos by mutableStateOf(0); private set

    private var job: Job? = null

    // ---- Practice derivations (the 5 CAGED boxes, shapes straight off the sheet) ----

    /** The guided run — 34 steps, one per diagram on the sheet. */
    val run: List<DrillStep> get() = CagedScales.PRACTICE_RUN
    val stepCount: Int get() = run.size
    val step: DrillStep get() = run[stepIndex.coerceIn(0, stepCount - 1)]
    val box: CagedBox get() = step.box
    /** Position of the current step within its own box, and that box's length. */
    val drillIndex: Int get() = stepIndex - run.indexOfFirst { it.box == step.box }
    val drillCount: Int get() = run.count { it.box == step.box }

    fun practiceNotes(): List<CagedNote> = practiceNotesFor(stepIndex.coerceIn(0, stepCount - 1))

    /** The notes of drill step [d] of the run (the play loop queues a step ahead). */
    private fun practiceNotesFor(d: Int): List<CagedNote> {
        val st = run[d]
        return CagedScales.resolve(key, st.box, st.mode, st.subset, tuning, pattern = st.pattern)
    }

    /** The fret span the current shape occupies, for the label under the neck. */
    fun practiceWindow(): IntRange =
        CagedScales.window(key, step.box, tuning, step.mode, step.subset, step.pattern)

    fun triadSequence(): List<Pair<String, TriadShape>> = CagedScales.triadRun(key, tuning)

    fun selectSection(s: TrainerSection) { if (s == section) return; stop(); section = s }
    fun selectTab(t: TrainerTab) { if (t == tab) return; stop(); tab = t }
    fun chooseKey(pc: PitchClass) { key = PitchClass.of(pc.value); resetPlayback() }
    fun randomKey() { chooseKey(PitchClass.of(Random.nextInt(12))) }
    fun changeBpm(v: Int) { bpm = v.coerceIn(30, 240) }
    fun toggleAudioDemo() { audioDemo = !audioDemo }
    fun toggleReveal() { reveal = !reveal }
    fun setStep(i: Int) { stepIndex = i.coerceIn(0, stepCount - 1); resetPlayback() }
    fun nudgeStep(d: Int) = setStep(stepIndex + d)
    /** Jump to the first step of a box (the box scroller). */
    fun jumpToBox(box: CagedBox) {
        val i = run.indexOfFirst { it.box == box }
        if (i >= 0) setStep(i)
    }

    fun nextChallenge() {
        val box = CagedBox.entries[Random.nextInt(CagedBox.entries.size)]
        val mode = if (Random.nextBoolean()) CagedMode.Major else CagedMode.Minor
        val subset = if (Random.nextBoolean()) ScaleSubset.FullScale else ScaleSubset.Pentatonic
        challenge = ChallengePrompt(
            key = PitchClass.of(Random.nextInt(12)),
            box = box,
            mode = mode,
            subset = subset,
            pattern = Random.nextInt(CagedShapeTable.patternCount(box, mode, subset)) + 1,
        )
        reveal = false
    }

    private fun resetPlayback() { activeNote = null; activeTriad = -1 }

    /** Manually step a triad (Triads scroller): stop any loop, select, and pluck it. */
    fun setTriad(i: Int) {
        if (isPlaying) stop()
        val seq = triadSequence()
        if (seq.isEmpty()) return
        activeTriad = ((i % seq.size) + seq.size) % seq.size
        pluckTriad(seq[activeTriad].second)
    }
    fun nudgeTriad(d: Int) = setTriad((if (activeTriad < 0) 0 else activeTriad) + d)

    // ---- Explore (browse the SHEET's boxes, the same shapes the Guided run drills) ----
    /** Pentatonic browses the MINOR pentatonic boxes — what the button showed before. */
    private fun exploreModeSubset(): Pair<CagedMode, ScaleSubset> = when (exploreScale) {
        ExploreScale.Major -> CagedMode.Major to ScaleSubset.FullScale
        ExploreScale.Minor -> CagedMode.Minor to ScaleSubset.FullScale
        ExploreScale.Pentatonic -> CagedMode.Minor to ScaleSubset.Pentatonic
    }
    fun explorePositionsList(): List<ExplorePosition> {
        val (mode, subset) = exploreModeSubset()
        return CagedScales.explorePositions(key, mode, subset, tuning)
    }
    fun selectExploreScale(s: ExploreScale) { exploreScale = s; explorePos = 0 }
    fun setExploreIndex(i: Int) {
        val n = explorePositionsList().size
        explorePos = if (n > 0) ((i % n) + n) % n else 0
    }
    fun nudgeExplorePos(d: Int) = setExploreIndex(explorePos + d)

    private fun pluckTriad(shape: TriadShape, atFrame: Long = AudioEngine.NOW) {
        val midis = shape.strings.mapIndexed { k, s -> Fretboard.noteAt(tuning, FretPosition(s, shape.frets[k])).midi.value }
        audio.playChordAt(midis, strumDelayMillis = 18, sustainMillis = 800, atFrame = atFrame)
    }

    /** Playhead cue of the play loop (delivered on Main as each beat sounds). */
    private sealed class Cue {
        class Triad(val i: Int) : Cue()
        class Note(val drill: Int, val pos: FretPosition?) : Cue()
    }

    /** One beat of a Practice drill: a note of the up+down sweep (or a count-in click). */
    private class Beat(val midi: Int, val pos: FretPosition?, val choke: Boolean, val click: Boolean)

    private fun drillBeats(d: Int): List<Beat> {
        if (!audioDemo) return (0 until 4).map { b -> Beat(if (b == 0) 96 else 91, null, choke = false, click = true) }
        val notes = practiceNotesFor(d).sortedBy { Fretboard.noteAt(tuning, it.position).midi.value }
        val sweep = notes + notes.dropLast(1).reversed()
        // A guided-run sweep is one note at a time: each note damps the previous pluck.
        return sweep.map { Beat(Fretboard.noteAt(tuning, it.position).midi.value, it.position, choke = true, click = false) }
    }

    fun toggle() { if (isPlaying) stop() else play() }

    fun stop() {
        isPlaying = false
        job?.cancel(); job = null
        resetPlayback()
        audio.stop()
    }

    /**
     * Play loop on the shared StepSequencer (review C5): one step per beat at an exact
     * fractional-frame length (tempo read per beat), every pluck placed on the audio clock.
     * Triads: the 24 inversions once, then stop. Practice: the current drill (up+down
     * once), then the next step — triad → scale → pentatonic of the leading mode, then the
     * other mode, across every box — and stop after the last.
     */
    fun play() {
        if (isPlaying) return
        val sr = audio.sampleRate
        val beatLen = { ChordTiming.beatFrames(bpm.coerceAtLeast(20), sr) }
        val source: ScriptSource<SeqAction, Cue> = when {
            section == TrainerSection.Triads -> {
                val seq = triadSequence()
                ScriptSource { index ->
                    val i = index.toInt()
                    if (i >= seq.size) return@ScriptSource null
                    ScriptStep(beatLen(), listOf(SeqAction { f -> if (isPlaying) pluckTriad(seq[i].second, f) }), Cue.Triad(i))
                }
            }
            tab == TrainerTab.Practice -> {
                var drill = stepIndex.coerceIn(0, stepCount - 1)
                var pos = 0
                var beats: List<Beat>? = null
                ScriptSource { _ ->
                    var out: ScriptStep<SeqAction, Cue>? = null
                    var done = false
                    while (out == null && !done) {
                        val cur = beats ?: drillBeats(drill).also { beats = it }
                        if (pos < cur.size) {
                            val b = cur[pos++]
                            val len = beatLen()
                            val dur = if (b.click) 30 else ChordTiming.sustainMillis(len, sr, fraction = 0.95, minMs = 150)
                            out = ScriptStep(len, listOf(SeqAction { f ->
                                if (isPlaying) {
                                    if (b.choke) audio.chokeChordsAt(f)
                                    audio.playChordAt(listOf(b.midi), strumDelayMillis = 0, sustainMillis = dur, atFrame = f)
                                }
                            }), Cue.Note(drill, b.pos))
                        } else if (drill >= stepCount - 1) done = true
                        else { drill++; pos = 0; beats = null }
                    }
                    out
                }
            }
            else -> return   // Challenge / Explore have no play loop
        }
        isPlaying = true
        job = scope.launchActionSequencer(audio, source, playing = { isPlaying },
            onCue = { c ->
                when (c) {
                    is Cue.Triad -> activeTriad = c.i
                    is Cue.Note -> {
                        if (stepIndex != c.drill) { stepIndex = c.drill; activeNote = null }
                        if (c.pos != null) activeNote = c.pos
                    }
                }
            },
            onFinished = { if (isPlaying) stop() },
        )
    }

    // ---- Saved session (see Session.kt) ----
    fun exportSession(): String = Kv.encode(mapOf(
        "section" to section.name, "tab" to tab.name, "key" to "${key.value}", "bpm" to "$bpm",
        "demo" to Kv.b(audioDemo), "exScale" to exploreScale.name, "exPos" to "$explorePos"))
    fun importSession(raw: String) {
        val m = Kv.decode(raw)
        Kv.enumOf(m["section"], TrainerSection.entries.toTypedArray())?.let { section = it }
        Kv.enumOf(m["tab"], TrainerTab.entries.toTypedArray())?.let { tab = it }
        m["key"]?.toIntOrNull()?.takeIf { it in 0..11 }?.let { key = PitchClass.of(it) }
        m["bpm"]?.toIntOrNull()?.let { bpm = it }
        Kv.bool(m["demo"])?.let { audioDemo = it }
        Kv.enumOf(m["exScale"], ExploreScale.entries.toTypedArray())?.let { exploreScale = it }
        m["exPos"]?.toIntOrNull()?.let { explorePos = it }
    }

}
