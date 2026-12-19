package app.guitar.app

import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import app.guitar.audio.AudioEngine
import app.guitar.audio.Timbre
import app.guitar.theory.CavaqSequence
import app.guitar.theory.CavaqSheet
import app.guitar.theory.CavaqSheets
import app.guitar.theory.CavaqSequences
import app.guitar.theory.CavaqProgSession
import app.guitar.theory.CavaqProgSessionCodec
import app.guitar.theory.CavaqProgVoicing
import app.guitar.theory.ChordLibrary
import app.guitar.theory.ChordShape
import app.guitar.theory.ChordTiming
import app.guitar.theory.ScriptSource
import app.guitar.theory.ScriptStep
import app.guitar.theory.NoteSpeller
import app.guitar.theory.PitchClass
import app.guitar.theory.ResolvedChord
import app.guitar.theory.Tuning
import app.guitar.theory.VoiceLeading
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

/**
 * State + looper for the cavaquinho **Progressions** screen. Plays a functional
 * [CavaqSequence] (e.g. the quadradinho I VI7 ii V7) in a chosen key on a bar loop,
 * and exposes voice-led chord shapes across the neck: the FIRST chord's voicing is
 * picked by [positionIndex] (a neck-region scroller), and every later chord is the
 * least-motion path over the whole loop ([VoiceLeading.bestPath]) — so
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
    /** Device-only lyrics of a song sheet ("artist|title" → pasted text). */
    private val lyricsLoader: suspend (String) -> String = { "" },
    private val lyricsSaver: (String, String) -> Unit = { _, _ -> },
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

    /** The tuning this screen actually plays on — always a cavaquinho one, whatever
     *  the global instrument setting says. The neck must be drawn from THIS, not
     *  AppState.liveTuning, or a 6-string guitar neck gets 4-string voicings. */
    val tuning: Tuning get() = tuningProvider()

    val sequence: CavaqSequence
        get() = CavaqSequences.byId(sequenceId) ?: CavaqSequences.ALL.first()

    /** The sequence realised in the current key: (symbol, roman, root) per bar. */
    val resolved: List<ResolvedChord>
        get() = sequence.prog.resolve(key)

    /** Chord names per bar, slash basses included ("Am/E"). */
    val labels: List<String> get() = sequence.labels(key)

    /** The song's own grips (a sequence taught from a song sheet), or null. */
    private fun pinned(): List<ChordShape?>? =
        CavaqProgVoicing.pinned(sequence, key, tuningProvider(), DISPLAY_FRETS)

    /** True when the sequence plays the song's own grips (no position choice). */
    val usesSongGrips: Boolean get() = pinned() != null

    /** How many neck-region positions the current sequence offers (>= 1 when playable). */
    val positionCount: Int get() =
        if (usesSongGrips) 1 else CavaqProgVoicing.positionCount(resolved, tuningProvider(), DISPLAY_FRETS)

    // ---- Song sheet (chords over lyrics) ----

    /** The current sequence's song sheet, or null. */
    val sheet: CavaqSheet? get() = sequence.sheet
    private fun sheetSong(s: CavaqSheet) = "${s.artist}|${s.title}"

    /** The pasted lyric text of the current sheet's song ("" = none yet). */
    var lyricsText by mutableStateOf("")
        private set
    private var lyricsFor: String? = null

    /** The pasted lyric line under each lyric slot of the sheet (see [CavaqSheets.lyricsForSlots]). */
    val slotLyrics: List<String?> get() = sheet?.let { CavaqSheets.lyricsForSlots(it, labels, lyricsText) } ?: emptyList()

    /** Load the current sheet's lyrics from the device (once per song). */
    fun loadLyrics() {
        val s = sheet ?: return
        val song = sheetSong(s)
        if (song == lyricsFor) return
        lyricsFor = song
        lyricsText = ""
        scope.launch { lyricsText = lyricsLoader(song) }
    }

    fun saveLyrics(text: String) {
        val s = sheet ?: return
        lyricsText = text
        lyricsFor = sheetSong(s)
        lyricsSaver(sheetSong(s), text)
    }

    /** Voice-led shapes for the whole sequence, from the chosen [positionIndex]. Entries
     *  are null for any (rare) chord with no playable cavaquinho voicing.
     *
     *  The whole loop is solved at once ([VoiceLeading.bestPath], Viterbi): the first bar
     *  is the chosen position, the wrap-around back to it is charged, and a chord that
     *  comes back (the first and last C, a second Dm) keeps the grip it had the first time
     *  unless voice leading clearly wants another (Nadav, 2026-12-08). The pure logic is
     *  [CavaqProgVoicing] (theory). */
    fun shapes(): List<ChordShape?> =
        CavaqProgVoicing.shapes(resolved, tuningProvider(), positionIndex, DISPLAY_FRETS, pinned())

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
        // On the shared StepSequencer (review C5): one strum (one beat) per chord — a whole
        // 4/4 bar each was far too slow to hear the progression as a whole — at an exact
        // fractional-frame beat (tempo read per chord), each strum on the audio clock.
        val sr = audio.sampleRate
        val source = ScriptSource<SeqAction, Int> { index ->
            val shs = shapes()
            if (shs.isEmpty()) return@ScriptSource null
            val i = (index % shs.size).toInt()
            val len = ChordTiming.beatFrames(bpm.coerceAtLeast(10), sr)
            val sustain = ChordTiming.sustainMillis(len, sr)
            val midis = shs[i]?.notes?.mapNotNull { it?.midi?.value } ?: emptyList()
            ScriptStep(len, listOf(SeqAction { f ->
                if (isPlaying && midis.isNotEmpty()) {
                    audio.chokeChordsAt(f)   // one bar's chord must not ring into the next
                    audio.playChordAt(midis, strumDelayMillis = strumProvider(),
                        sustainMillis = sustain, timbre = timbreProvider(), atFrame = f)
                }
            }), i)
        }
        loopJob = scope.launchActionSequencer(audio, source, playing = { isPlaying },
            onCue = { i -> currentBar = i; currentShape = shapes().getOrNull(i) },
            onFinished = { if (isPlaying) stop() })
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
        audio.chokeChords()   // D6: direct, no fire-and-forget coroutine
        audio.playChord(midis, strumDelayMillis = strumProvider(),
            sustainMillis = sustainProvider(), timbre = timbreProvider())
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
        formsGen++
        formsJob?.cancel()
        formsJob = null
        formPlaying = -1
    }
    private var formsGen = 0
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
        playFormAt(sh, AudioEngine.NOW)
    }

    private fun playFormAt(sh: ChordShape, atFrame: Long) {
        val midis = sh.midis
        if (atFrame == AudioEngine.NOW) audio.chokeChords() else audio.chokeChordsAt(atFrame)
        audio.playChordAt(midis, strumDelayMillis = strumProvider(),
            sustainMillis = sustainProvider(), timbre = timbreProvider(), atFrame = atFrame)
    }

    /** Strum each form in turn, up the neck, two beats apart at the screen tempo (exact,
     *  on the audio clock — C5), then stop. */
    fun playAllForms() {
        formsJob?.cancel()
        val gen = ++formsGen
        val sr = audio.sampleRate
        val n = forms().size
        val source = ScriptSource<SeqAction, Int>(endCue = -1) { index ->
            val i = index.toInt()
            if (i >= n) return@ScriptSource null
            val sh = formShape(i)
            ScriptStep(ChordTiming.barFrames(bpm.coerceAtLeast(10), sr, beats = 2),
                listOf(SeqAction { f -> if (formsGen == gen && sh != null) playFormAt(sh, f) }), i)
        }
        formsJob = scope.launchActionSequencer(audio, source, playing = { formsGen == gen },
            onCue = { i -> formPlaying = i })
    }

    // ---- Saved session (see Session.kt) ----
    fun exportSession(): String = CavaqProgSessionCodec.encode(CavaqProgSession(
        sequenceId, key.value, transpose, bpm, positionIndex, formRoot.value, formQuality))

    /** Restore [exportSession] output (validation/clamping: [CavaqProgSessionCodec]). A
     *  running loop or "Play all" stops first, like the web twin. */
    fun importSession(raw: String) {
        val p = CavaqProgSessionCodec.decode(raw)
        if (isPlaying) stop()
        stopForms()
        p.sequenceId?.let { sequenceId = it }
        p.key?.let { key = PitchClass.of(it) }
        p.transpose?.let { transpose = it }
        p.bpm?.let { bpm = it }
        p.position?.let { positionIndex = CavaqProgSessionCodec.clampPosition(it, positionCount) }
        p.formRoot?.let { formRoot = PitchClass.of(it) }
        p.formQuality?.let { formQuality = it }
        formPick = emptyMap()
        resetPreview()
    }

}
