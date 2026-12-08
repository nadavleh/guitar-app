package app.guitar.app

import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import app.guitar.audio.AudioEngine
import app.guitar.audio.Timbre
import app.guitar.theory.CavaqSequence
import app.guitar.theory.CavaqSequences
import app.guitar.theory.ChordLibrary
import app.guitar.theory.ChordQuality
import app.guitar.theory.ChordShape
import app.guitar.theory.ChordShapeGenerator
import app.guitar.theory.cavaquinhoVoicingPool
import app.guitar.theory.NoteSpeller
import app.guitar.theory.PitchClass
import app.guitar.theory.ResolvedChord
import app.guitar.theory.Tuning
import app.guitar.theory.VoiceLeading
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * State + looper for the cavaquinho **Progressions** screen. Plays a functional
 * [CavaqSequence] (e.g. the quadradinho I VI7 ii V7) in a chosen key on a bar loop,
 * and exposes voice-led chord shapes across the neck: the FIRST chord's voicing is
 * picked by [positionIndex] (a neck-region scroller), and every later chord is the
 * least-motion voicing from the previous one ([VoiceLeading.pickMinMovement]) — so
 * scrolling the position moves the whole sequence up/down the neck coherently.
 */
@Stable
class CavaqProgState(
    private val audio: AudioEngine,
    private val scope: CoroutineScope,
    private val tuningProvider: () -> Tuning,
    private val sustainProvider: () -> Int,
    private val strumProvider: () -> Int,
    private val timbreProvider: () -> Timbre,
) {
    var sequenceId by mutableStateOf(CavaqSequences.ALL.first().id)
        private set
    /** Tonic the sequence is transposed to (starts in G — the common cavaquinho key). */
    var key by mutableStateOf(PitchClass.G)
        private set
    /** Net semitones transposed from C (for the counter display). */
    var transpose by mutableStateOf(0)
        private set
    var bpm by mutableStateOf(100)
        private set
    /** Which starting voicing of the first chord (neck region) drives the voice-leading. */
    var positionIndex by mutableStateOf(0)
        private set
    var isPlaying by mutableStateOf(false)
        private set
    var currentBar by mutableStateOf(-1)
        private set
    /** The shape currently sounding (or previewed) — drives the follow-along fretboard. */
    var currentShape by mutableStateOf<ChordShape?>(null)
        private set

    private var loopJob: Job? = null
    private val gen = ChordShapeGenerator()

    /** The tuning this screen actually plays on — always a cavaquinho one, whatever
     *  the global instrument setting says. The neck must be drawn from THIS, not
     *  AppState.liveTuning, or a 6-string guitar neck gets 4-string voicings. */
    val tuning: Tuning get() = tuningProvider()

    val sequence: CavaqSequence
        get() = CavaqSequences.byId(sequenceId) ?: CavaqSequences.ALL.first()

    /** The sequence realised in the current key: (symbol, roman, root) per bar. */
    val resolved: List<ResolvedChord>
        get() = sequence.prog.resolve(key)

    private fun minFret(sh: ChordShape) = sh.frets.filterNotNull().minOrNull() ?: 0

    /** All candidate voicings for a chord. On the 4-string cavaquinho this is the
     *  comprehensive pool (complete + rootless + no-5th shell) so the voice-leader
     *  can pick smooth rootless/shell grips; other tunings use the CAGED generator. */
    private fun voicings(root: PitchClass, q: ChordQuality, tuning: Tuning): List<ChordShape> =
        if (tuning.stringCount == 4) cavaquinhoVoicingPool(root, q, tuning, maxFret = DISPLAY_FRETS)
        else gen.shapesFor(root, q, tuning, frets = DISPLAY_FRETS)

    /** Candidate starting voicings for the first chord, sorted low → high on the neck. */
    private fun firstShapes(): List<ChordShape> {
        val first = resolved.firstOrNull() ?: return emptyList()
        val (root, q) = ChordLibrary.parse(first.symbol) ?: return emptyList()
        // An open-string copy of another grip (Dm 0 2 3 3 vs 3 2 3 3) is not a new position.
        return app.guitar.theory.CavaqForms.dropOpenStringCopies(
            voicings(root, q, tuningProvider()).sortedBy { minFret(it) })
    }

    /** How many neck-region positions the current sequence offers (>= 1 when playable). */
    val positionCount: Int get() = firstShapes().size.coerceAtLeast(1)

    private companion object {
        /** How much more movement (VoiceLeading.movementCost units) a repeated chord's
         *  earlier grip may cost than the smoothest grip and still be reused. */
        const val REPEAT_GRIP_SLACK = 2
    }

    /** Voice-led shapes for the whole sequence, from the chosen [positionIndex]. Entries
     *  are null for any (rare) chord with no playable cavaquinho voicing. */
    fun shapes(): List<ChordShape?> {
        val tuning = tuningProvider()
        val starts = firstShapes()
        var prev: ChordShape? = null
        // A chord that comes back (the first and last C, a second Dm) keeps the grip it
        // had the first time — no needless shape change between repeats (Nadav, 2026-12-08).
        val firstGrip = HashMap<String, ChordShape>()
        return resolved.mapIndexed { i, rc ->
            val parsed = ChordLibrary.parse(rc.symbol) ?: return@mapIndexed null
            val (root, q) = parsed
            val again = firstGrip[rc.symbol]?.takeIf { g ->
                // …unless real voice leading wants another grip: reuse only while the old grip
                // moves at most REPEAT_GRIP_SLACK more than the smoothest candidate would.
                val p = prev ?: return@takeIf true
                val shs = voicings(root, q, tuning)
                if (shs.isEmpty()) return@takeIf true
                val best = VoiceLeading.movementCost(p, shs[VoiceLeading.pickMinMovement(p, shs)])
                VoiceLeading.movementCost(p, g) <= best + REPEAT_GRIP_SLACK
            }
            val chosen: ChordShape? = again ?: if (i == 0) {
                if (starts.isEmpty()) null else starts[positionIndex.coerceIn(0, starts.size - 1)]
            } else {
                val shs = voicings(root, q, tuning)
                when {
                    shs.isEmpty() -> null
                    prev == null -> shs.sortedBy { minFret(it) }.first()
                    else -> shs[VoiceLeading.pickMinMovement(prev!!, shs)]
                }
            }
            if (chosen != null) { prev = chosen; firstGrip.putIfAbsent(rc.symbol, chosen) }
            chosen
        }
    }

    fun setSequence(id: String) {
        if (id == sequenceId) return
        sequenceId = id
        positionIndex = 0
        sequence.defaultKey?.let { chooseKey(it) }
        resetPreview()
    }

    /** Scroll to the previous/next sequence in the list (wraps around). */
    fun stepSequence(delta: Int) {
        val all = CavaqSequences.ALL
        val i = all.indexOfFirst { it.id == sequenceId }.coerceAtLeast(0)
        setSequence(all[((i + delta) % all.size + all.size) % all.size].id)
    }

    fun chooseKey(pc: PitchClass) {
        transpose += ((pc.value - key.value) % 12 + 12) % 12
        key = pc
        resetPreview()
    }

    fun shiftKey(semitones: Int) {
        key = PitchClass.of(key.value + semitones)
        transpose += semitones
        resetPreview()
    }

    fun setPosition(i: Int) {
        positionIndex = i.coerceIn(0, positionCount - 1)
        resetPreview()
    }

    fun nudgePosition(delta: Int) = setPosition(positionIndex + delta)

    fun changeBpm(v: Int) { bpm = v.coerceIn(30, 240) }

    /** Refresh the idle fretboard preview (first chord's chosen shape) when not looping. */
    private fun resetPreview() {
        if (!isPlaying) {
            currentBar = -1
            currentShape = shapes().firstOrNull()
        }
    }

    fun toggle() { if (isPlaying) stop() else play() }

    fun play() {
        if (isPlaying) return
        isPlaying = true
        loopJob = scope.launch {
            while (isPlaying) {
                val shs = shapes()
                for (i in shs.indices) {
                    if (!isPlaying) break
                    // One strum (one beat) per chord — a whole 4/4 bar each was far too
                    // slow to hear the progression as a whole. Tempo is read live.
                    val beatMs = (60_000L / bpm.coerceAtLeast(10))
                    val sustain = (beatMs * 0.9).toInt().coerceAtLeast(200)
                    currentBar = i
                    val sh = shs[i]
                    currentShape = sh
                    val midis = sh?.notes?.mapNotNull { it?.midi?.value } ?: emptyList()
                    if (midis.isNotEmpty()) {
                        audio.chokeChords()   // one bar's chord must not ring into the next
                        audio.playChord(midis, strumDelayMillis = strumProvider(),
                            sustainMillis = sustain, timbre = timbreProvider())
                    }
                    delay(beatMs)
                }
            }
        }
    }

    fun stop() {
        stopForms()
        isPlaying = false
        loopJob?.cancel()
        loopJob = null
        currentBar = -1
        audio.stop()
        currentShape = shapes().firstOrNull()
    }

    /** Play a single bar's chord once (for tapping a chord to hear it). */
    fun playBar(i: Int) {
        val sh = shapes().getOrNull(i) ?: return
        currentBar = i
        currentShape = sh
        val midis = sh.midis
        if (midis.isEmpty()) return
        scope.launch {
            audio.chokeChords()
            audio.playChord(midis, strumDelayMillis = strumProvider(),
                sustainMillis = sustainProvider(), timbre = timbreProvider())
        }
    }

    /** Label like "C" / "A♭" for the current key. */
    fun keyLabel(): String = NoteSpeller.spell(key)

    // ---------- Shapes tab: the cavaquinho's movable forms of one chord ----------

    /** Which tab of the screen is showing: the sequence looper or the chord-forms view. */
    var showShapes: Boolean
        get() = showShapesState
        set(v) { if (!v) stopForms(); showShapesState = v }
    private var showShapesState by mutableStateOf(false)
    var formRoot by mutableStateOf(PitchClass.C)
        private set
    var formQuality by mutableStateOf("")
        private set
    /** Per form index, which grip is shown: 0 = the main form, k = its k-th branch-out. */
    var formPick by mutableStateOf<Map<Int, Int>>(emptyMap())
        private set
    /** The form index currently sounding in "Play all" (or last tapped), -1 = none. */
    var formPlaying by mutableStateOf(-1)
        private set
    private var formsCache: Pair<String, List<app.guitar.theory.CavaqForm>>? = null
    private var formsJob: Job? = null

    fun forms(): List<app.guitar.theory.CavaqForm> {
        val t = tuningProvider()
        val sig = "${formRoot.value}|$formQuality|${t.openStrings.joinToString(",") { it.midi.value.toString() }}"
        formsCache?.let { if (it.first == sig) return it.second }
        val q = ChordLibrary.qualities[formQuality] ?: return emptyList()
        val f = app.guitar.theory.CavaqForms.formsFor(formRoot, q, t, maxFret = DISPLAY_FRETS)
        formsCache = sig to f
        return f
    }

    fun chooseFormRoot(pc: PitchClass) { stopForms(); formRoot = pc; formPick = emptyMap() }
    fun chooseFormQuality(sym: String) { stopForms(); formQuality = sym; formPick = emptyMap() }

    /** Cancel a running "Play all" (stop, tab switch, new root/quality, leaving the screen). */
    private fun stopForms() {
        formsJob?.cancel()
        formsJob = null
        formPlaying = -1
    }
    fun shiftFormRoot(d: Int) = chooseFormRoot(PitchClass.of(formRoot.value + d))

    /** The grip shown for form [i] (main or the picked branch-out). */
    fun formShape(i: Int): ChordShape? {
        val f = forms().getOrNull(i) ?: return null
        val k = formPick[i] ?: 0
        return if (k == 0) f.shape else f.branches.getOrNull(k - 1) ?: f.shape
    }

    /** Show (and sound) grip [k] of form [i]: 0 = main, k ≥ 1 = branch-out k. */
    fun pickForm(i: Int, k: Int) {
        formPick = formPick + (i to k)
        playForm(i)
    }

    fun playForm(i: Int) {
        val sh = formShape(i) ?: return
        formPlaying = i
        val midis = sh.midis
        scope.launch {
            audio.chokeChords()
            audio.playChord(midis, strumDelayMillis = strumProvider(),
                sustainMillis = sustainProvider(), timbre = timbreProvider())
        }
    }

    /** Strum each form in turn, up the neck (at the screen tempo), then stop. */
    fun playAllForms() {
        formsJob?.cancel()
        formsJob = scope.launch {
            val n = forms().size
            for (i in 0 until n) {
                playForm(i)
                delay(60_000L / bpm.coerceAtLeast(10) * 2)
            }
            formPlaying = -1
        }
    }

    // ---- Saved session (see Session.kt) ----
    fun exportSession(): String = Kv.encode(mapOf(
        "seq" to sequenceId, "key" to "${key.value}", "transpose" to "$transpose", "bpm" to "$bpm",
        "pos" to "$positionIndex", "formRoot" to "${formRoot.value}", "formQ" to formQuality))
    fun importSession(raw: String) {
        val m = Kv.decode(raw)
        m["seq"]?.takeIf { CavaqSequences.byId(it) != null }?.let { sequenceId = it }
        m["key"]?.toIntOrNull()?.takeIf { it in 0..11 }?.let { key = PitchClass.of(it) }
        m["transpose"]?.toIntOrNull()?.let { transpose = it }
        m["bpm"]?.toIntOrNull()?.let { bpm = it }
        m["pos"]?.toIntOrNull()?.let { positionIndex = it }
        m["formRoot"]?.toIntOrNull()?.takeIf { it in 0..11 }?.let { formRoot = PitchClass.of(it) }
        m["formQ"]?.let { formQuality = it }
    }

}
