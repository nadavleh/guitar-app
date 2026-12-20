package app.guitar.app

import app.guitar.theory.DrumPlayback
import app.guitar.theory.SambaSession
import app.guitar.theory.SambaSessionCodec
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import app.guitar.audio.AudioEngine
import app.guitar.audio.PercussionSynth
import app.guitar.theory.PercussionCatalog
import app.guitar.theory.PercussionInstrument
import app.guitar.theory.PercussionMeter
import app.guitar.theory.PercussionBuiltins
import app.guitar.theory.PercussionPattern
import app.guitar.theory.PercussionRender
import app.guitar.theory.PercussionTiming
import app.guitar.theory.WavFile
import app.guitar.theory.SavedBeat
import app.guitar.theory.StepSink
import app.guitar.theory.StepSource
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import java.util.concurrent.ConcurrentHashMap
import kotlin.math.roundToInt

/**
 * State + scheduler for the samba percussion looper (drum-machine tab).
 *
 * Holds the editable [pattern], transport ([bpm], [isPlaying], [currentSlot]),
 * and a per-voice buffer cache. Each kit's voices are decoded once on [Dispatchers.IO]
 * as soon as the kit changes — a bundled one-shot sample via [sampleLoader], falling back
 * to [PercussionSynth] — so the scheduler only ever pushes ready buffers (review C3).
 *
 * App-lifetime (owned by AppState), so leaving the screen and coming back keeps
 * the pattern you built.
 */
@Stable
class SambaLooperState(
    private val audio: AudioEngine,
    private val scope: CoroutineScope,
    private val repo: SettingsRepository,
    /** Loads a bundled one-shot sample for (instrument, voice), or null to fall
     *  back to the built-in synth. Injected so the pure state stays Context-free. */
    private val sampleLoader: (PercussionInstrument, Int) -> FloatArray? = { _, _ -> null },
) {
    // Open on a CLEAN SLATE — no tracks at all. Build a beat with "+ Add" or by
    // loading a groove / track preset from the beats popup.
    var pattern by mutableStateOf(PercussionBuiltins.ALL[0].pattern)   // open on the first groove
        private set

    /** Optional one-shot "opening" (entrada) played once before the loop starts. */
    var opening by mutableStateOf<PercussionPattern?>(null)
        private set

    /** Which pattern the grid is editing: the loop (false) or the opening (true). */
    var editingOpening by mutableStateOf(false)
        private set

    /** True while the scheduler is sounding the opening pass (drives the playhead). */
    var playingOpening by mutableStateOf(false)
        private set

    /** The pattern the grid is currently editing (loop or opening). */
    val editPattern: PercussionPattern
        get() = if (editingOpening) opening ?: pattern else pattern

    /** Create an empty opening (same kit + meter as the loop) and start editing it. */
    fun addOpening() {
        if (opening == null) {
            opening = PercussionPattern.empty(pattern.instruments, pattern.meter)
        }
        editingOpening = true
    }

    /** Create an opening pre-filled with a preset track (e.g. an entrada chunk). */
    fun addOpeningFromPreset(p: PercussionBuiltins.PresetTrack) {
        pushUndo()
        opening = PercussionPattern.empty(emptyList(), pattern.meter)
            .withPresetTrack(p.instrument, p.template, p.swing)
        editingOpening = false
    }

    /** Delete the opening and return to editing the loop. */
    fun removeOpening() {
        if (opening == null) return
        pushUndo()
        opening = null
        editingOpening = false
    }

    /** Switch which section (loop or opening) edits target. Both grids are always
     *  visible; interacting with a section's rows calls this first, so header
     *  tools (meter, palette, add) follow the section you touched last. Clears
     *  the track selection on a switch so the draw voice can't leak across sections. */
    fun editOpening(on: Boolean) {
        if (on && opening == null) { addOpening(); return }
        val target = on && opening != null
        if (editingOpening == target) return
        editingOpening = target
        selectedTrackId = null
        drawVoice = null
    }

    /** Name of the most recently loaded/saved beat (for the header caption); null = unnamed. */
    var loadedName by mutableStateOf<String?>(PercussionBuiltins.ALL[0].name)
        private set

    /** Free-text notes attached to the current beat (saved + exported with it). */
    var beatNotes by mutableStateOf("")

    /** Overlay a wood-click metronome on the loop (higher click on each bar's "1"). */
    var metronomeOn by mutableStateOf(false)
        private set
    fun toggleMetronome() { metronomeOn = !metronomeOn }

    // ---- track selection + the ONE cell tool (GUI review §3.4) ----

    /** Id of the selected track (tap its name), or null. Selecting shows the voice
     *  chips in the tool row; with [tool] = Draw, cells of the selected track paint
     *  [drawVoice] instead of cycling. */
    var selectedTrackId by mutableStateOf<String?>(null)
        private set

    /** What a cell tap does. Replaces the three hand-kept-exclusive toolbar booleans
     *  (Erase / Accent / Dyn) and the palette's own Cycle / voice / Erase brush. Not
     *  persisted (a fresh screen starts on Draw). */
    var tool by mutableStateOf(DrumTool.Draw)
        private set
    fun changeTool(t: DrumTool) { tool = t }

    /** Draw's voice on the SELECTED track: null = cycle the voices (the classic tap),
     *  else place this voice (tapping a same-voice cell clears it). Other tracks
     *  always cycle. Reset to null whenever the selection changes. */
    var drawVoice by mutableStateOf<Int?>(null)
        private set
    /** Pick the draw voice (null = cycle); also switches the tool to Draw. */
    fun changeDrawVoice(v: Int?) { drawVoice = v; tool = DrumTool.Draw }

    /** Toggle track selection; a fresh selection resets the draw voice to cycle. */
    fun selectTrack(id: String) {
        if (selectedTrackId == id) selectedTrackId = null
        else { selectedTrackId = id; drawVoice = null; if (tool == DrumTool.Erase) tool = DrumTool.Draw }
    }

    /** The 6 Dec voice palette's brush (Cycle / Erase / a voice), on top of [tool] +
     *  [drawVoice]: Erase = [DrumTool.Erase], a voice = [drawVoice], Cycle = neither. */
    sealed interface Brush {
        object Cycle : Brush
        object Erase : Brush
        data class Voice(val index: Int) : Brush
    }
    val brush: Brush get() = when {
        tool == DrumTool.Erase -> Brush.Erase
        drawVoice != null -> Brush.Voice(drawVoice!!)
        else -> Brush.Cycle
    }
    // Named changeBrush (not setBrush) to avoid clashing with a generated setter.
    fun changeBrush(b: Brush) = when (b) {
        is Brush.Erase -> { drawVoice = null; tool = DrumTool.Erase }
        is Brush.Voice -> changeDrawVoice(b.index)
        is Brush.Cycle -> changeDrawVoice(null)
    }
    /** Apply the current brush to a cell of the selected track (the palette's taps). */
    fun applyBrush(instrument: PercussionInstrument, slot: Int) {
        when (val b = brush) {
            is Brush.Cycle -> toggleSlot(instrument, slot)
            is Brush.Erase -> clearCell(instrument, slot)
            is Brush.Voice -> {
                if (editPattern.voiceAt(instrument, slot) == b.index) { clearCell(instrument, slot); return }
                commit(editPattern.withCell(instrument, slot, b.index))
                if (!isPlaying) audio.playSamples(bufferNow(instrument, b.index), effectiveGain(instrument, b.index))
            }
        }
    }

    /** Apply the current [tool] to one cell: the grid's single tap handler. */
    fun tapCell(instrument: PercussionInstrument, slot: Int) {
        when (tool) {
            DrumTool.Erase -> clearCell(instrument, slot)
            DrumTool.Accent -> toggleAccent(instrument, slot)
            DrumTool.Dynamics -> dynCycle(instrument, slot)
            DrumTool.Draw -> {
                val v = drawVoice
                if (v == null || selectedTrackId != instrument.id) { toggleSlot(instrument, slot); return }
                if (editPattern.voiceAt(instrument, slot) == v) { clearCell(instrument, slot); return }
                commit(editPattern.withCell(instrument, slot, v))
                if (!isPlaying) audio.playSamples(bufferNow(instrument, v), effectiveGain(instrument, v))
            }
        }
    }

    /** Persistent "Lock landscape" (the overflow menu): the drum screen never
     *  auto-rotates, so this is its only orientation switch. Saved with the session. */
    var lockLandscape by mutableStateOf(false)

    private val mClick: FloatArray by lazy { synthClick(2000.0, 45) }
    private val mAccent: FloatArray by lazy { synthClick(2800.0, 45) }
    private fun synthClick(freqHz: Double, ms: Int, sr: Int = audio.sampleRate): FloatArray {
        val n = sr * ms / 1000
        val buf = FloatArray(n)
        val w = 2.0 * Math.PI * freqHz / sr
        for (i in 0 until n) buf[i] = (Math.sin(w * i) * Math.exp(-6.0 * i / n) * 0.7).toFloat()
        return buf
    }

    // Undo stack (Ctrl-Z / Undo button). Every edit pushes a snapshot of BOTH
    // patterns via [commit], so undo restores loop + opening together.
    private val undoStack = ArrayDeque<Pair<PercussionPattern, PercussionPattern?>>()
    var canUndo by mutableStateOf(false)
        private set

    // Redo: filled by undo(), emptied by any new edit (pushUndo).
    private val redoStack = ArrayDeque<Pair<PercussionPattern, PercussionPattern?>>()
    var canRedo by mutableStateOf(false)
        private set

    private fun pushUndo() {
        undoStack.addLast(pattern to opening)
        while (undoStack.size > 50) undoStack.removeFirst()
        canUndo = true
        redoStack.clear()
        canRedo = false
    }

    /** Apply an edit to whichever pattern the grid is editing (loop or opening),
     *  recording the previous state for undo. */
    private fun commit(next: PercussionPattern) {
        if (next == editPattern) return
        pushUndo()
        if (editingOpening && opening != null) opening = next else pattern = next
        preloadKit()
        loadedName = null   // an edit means it's no longer the named beat (load/save re-sets)
    }

    /** Undo the last edit (restores both loop and opening). */
    fun undo() {
        val prev = undoStack.removeLastOrNull() ?: return
        redoStack.addLast(pattern to opening)
        pattern = prev.first
        opening = prev.second
        if (opening == null) editingOpening = false
        canUndo = undoStack.isNotEmpty()
        canRedo = true
        preloadKit()
    }

    /** Re-apply the last undone edit (app-bar Undo, long-press). */
    fun redo() {
        val next = redoStack.removeLastOrNull() ?: return
        undoStack.addLast(pattern to opening)
        pattern = next.first
        opening = next.second
        if (opening == null) editingOpening = false
        canUndo = true
        canRedo = redoStack.isNotEmpty()
        preloadKit()
    }

    /** Reorder the kit: move the track at [from] to index [to]. */
    fun reorderInstrument(from: Int, to: Int) { commit(editPattern.movedInstrument(from, to)) }
    var bpm by mutableStateOf(PercussionBuiltins.ALL[0].bpm ?: 80)
    /** Brazilian 16th-note swing, 0..100 % (0 = straight). */
    var swing by mutableStateOf(0)
    /** Which 16th-note swing feel the looper uses (a test toggle; not persisted). */
    var swingModel by mutableStateOf(app.guitar.theory.SwingModel.Default)
    var isPlaying by mutableStateOf(false)
        private set

    private val taps = TapTempo()
    fun tapTempo(nowMs: Long = System.currentTimeMillis()) { taps.tap(nowMs)?.let { bpm = it } }
    /** Slot currently sounding (0..15), or -1 when stopped. Drives the playhead. */
    var currentSlot by mutableStateOf(-1)
        private set

    /** Tracks muted instruments and soloed instruments. Audible = not muted AND
     *  (no solo active OR this instrument is soloed). */
    var muted by mutableStateOf<Set<PercussionInstrument>>(emptySet())
        private set
    var soloed by mutableStateOf<Set<PercussionInstrument>>(emptySet())
        private set

    fun toggleMute(inst: PercussionInstrument) {
        muted = if (inst in muted) muted - inst else muted + inst
    }

    fun toggleSolo(inst: PercussionInstrument) {
        soloed = if (inst in soloed) soloed - inst else soloed + inst
    }

    fun isAudible(inst: PercussionInstrument): Boolean =
        inst !in muted && (soloed.isEmpty() || inst in soloed)

    /** Mixer volumes, 0f..1f, keyed by "<instId>" (global instrument level) or
     *  "<instId>:<voiceIndex>" (a single voice). Applied as a gain at mix time so
     *  the cached one-shot buffers are never mutated. Effective gain of a hit is
     *  global × per-voice. Loaded from and written through to [repo] so the mix
     *  survives closing the app; unset keys fall back to [defaultVoiceVolume]. */
    var volumes by mutableStateOf<Map<String, Float>>(emptyMap())
        private set

    init {
        // Load the persisted mix once at startup (state is app-scoped, built once).
        scope.launch { runCatching { volumes = repo.drumVolumes.first() } }
    }

    /** Per (track id, voice): the mixer key and default level, built once — the hot
     *  path asks for them on every hit and must not build strings there. */
    private class VoiceSlot(val key: String, val defaultVolume: Float)
    // Concurrent: the scheduler (Dispatchers.Default) reads it on every hit.
    private val voiceSlots = ConcurrentHashMap<String, ConcurrentHashMap<Int, VoiceSlot>>()
    private fun voiceSlot(inst: PercussionInstrument, voiceIndex: Int): VoiceSlot =
        voiceSlots.getOrPut(inst.id) { ConcurrentHashMap() }.getOrPut(voiceIndex) {
            VoiceSlot("${inst.id}:$voiceIndex", defaultVoiceVolume(PercussionCatalog.baseId(inst.id), voiceIndex))
        }

    private fun voiceKey(inst: PercussionInstrument, voiceIndex: Int) = voiceSlot(inst, voiceIndex).key

    /** TRACK level (0..1): lives on the pattern (PercussionPattern.trackVolume),
     *  so balance travels WITH the beat — saved, exported, undone. */
    fun volumeOf(inst: PercussionInstrument): Float = editPattern.trackVolumeOf(inst.id) / 100f

    /** Level of one voice (default full, or 50% for the soft tamborim voices);
     *  per-voice trims stay per-device (persisted). */
    fun voiceVolumeOf(inst: PercussionInstrument, voiceIndex: Int): Float {
        val s = voiceSlot(inst, voiceIndex)
        return volumes[s.key] ?: s.defaultVolume
    }

    /** MASTER level (0..1): one output fader for the whole drum machine — hits,
     *  previews and the metronome click alike. Per-device like the voice trims
     *  (it rides in the same persisted map under a reserved key, so it can never
     *  collide with an instrument id), NOT part of the beat: it is a monitoring
     *  level, so saved/exported beats and the WAV render are unaffected by it. */
    val masterVolume: Float get() = volumes[MASTER_VOLUME_KEY] ?: 1f

    fun setMasterVolume(value: Float) {
        val v = value.coerceIn(0f, 1f)
        volumes = volumes + (MASTER_VOLUME_KEY to v)
        persistVolume(MASTER_VOLUME_KEY, v)
    }

    /** Mixer entries changed since the last write; flushed in ONE DataStore write
     *  [VOLUME_PERSIST_DEBOUNCE_MS] after the last change, so a slider drag no longer
     *  rewrites the whole preferences file per drag event (review E5). */
    private val pendingVolumes = LinkedHashMap<String, Float>()
    private var volumeFlush: Job? = null

    private fun persistVolume(key: String, v: Float) {
        pendingVolumes[key] = v
        volumeFlush?.cancel()
        volumeFlush = scope.launch {
            delay(VOLUME_PERSIST_DEBOUNCE_MS)
            val batch = LinkedHashMap(pendingVolumes)
            pendingVolumes.clear()
            // Once taken off the pending map the batch must land even if a newer
            // change cancels this job mid-write.
            withContext(NonCancellable) { repo.setDrumVolumes(batch) }
        }
    }

    /** PLAYHEAD LEAD (ms): the highlight moves this much BEFORE its hit's audio
     *  onset. The scheduler is exact, but the screen (frame + compositor + display)
     *  and the eye answer later than the ear, so an on-time playhead LOOKS late —
     *  most visibly at slow tempi. Per-device, like the master fader. */
    val playheadLeadMs: Int
        get() = volumes[PLAYHEAD_LEAD_KEY]?.let { Math.round(it * 1000) } ?: PLAYHEAD_LEAD_DEFAULT_MS

    fun setPlayheadLeadMs(ms: Int) {
        val v = ms.coerceIn(0, PLAYHEAD_LEAD_MAX_MS) / 1000f
        volumes = volumes + (PLAYHEAD_LEAD_KEY to v)
        persistVolume(PLAYHEAD_LEAD_KEY, v)
    }

    /** Combined gain a hit of [voiceIndex] actually plays at: master × track (from [pat]) × per-voice. */
    fun effectiveGain(inst: PercussionInstrument, voiceIndex: Int, pat: PercussionPattern = editPattern): Float =
        masterVolume * (pat.trackVolumeOf(inst.id) / 100f) * voiceVolumeOf(inst, voiceIndex)

    fun setVolume(inst: PercussionInstrument, value: Float) {
        commit(editPattern.withTrackVolume(inst.id, (value.coerceIn(0f, 1f) * 100).roundToInt()))
    }

    fun setVoiceVolume(inst: PercussionInstrument, voiceIndex: Int, value: Float) {
        val v = value.coerceIn(0f, 1f)
        val key = voiceKey(inst, voiceIndex)
        volumes = volumes + (key to v)
        persistVolume(key, v)
    }

    companion object {
        /** Silence for a voice still loading (playSamples no-ops on an empty buffer). */
        private val SILENT = FloatArray(0)

        /** Reserved key for the master fader inside the persisted mixer map.
         *  Instrument ids are catalog slugs (`surdo`, `tamborim#2`, …), so a
         *  leading "~" can never collide with one — and an old build simply
         *  ignores the unknown key. */
        const val MASTER_VOLUME_KEY = "~master"

        /** Quiet time after the last mixer change before it is written to disk (E5). */
        const val VOLUME_PERSIST_DEBOUNCE_MS = 300L

        /** Per-device PLAYHEAD LEAD, stored in the same map (seconds, 0..0.25). */
        const val PLAYHEAD_LEAD_KEY = "~playheadLead"
        const val PLAYHEAD_LEAD_DEFAULT_MS = 80
        const val PLAYHEAD_LEAD_MAX_MS = 250

        /** Voices that should start quieter than full. The tamborim "muted clack"
         *  (voice 1) and "tap" (voice 2) are much softer than its open clack, so
         *  they default to 50% until the user dials them in. */
        private val SOFT_VOICE_DEFAULTS = mapOf(
            "tamborim:1" to 0.5f,
            "tamborim:2" to 0.5f,
        )

        fun defaultVoiceVolume(instId: String, voiceIndex: Int): Float =
            SOFT_VOICE_DEFAULTS["$instId:$voiceIndex"] ?: 1f
    }

    // ---- WAV export ----

    /** How many times the loop repeats in an exported file. */
    var exportCycles by mutableStateOf(4)
    /** true = the file is exactly [exportCycles] cycles and loops seamlessly (a hit's
     *  ring-out wraps onto the start); false = the last ring-out is appended instead. */
    var exportLoopExact by mutableStateOf(true)

    /** One rendered file: the WAV bytes, a suggested name, and the render's own report. */
    data class ExportedWav(
        val fileName: String,
        val bytes: ByteArray,
        val result: PercussionRender.Result,
    )

    /**
     * Render the current LOOP offline to a 16-bit WAV.
     *
     * [onlyTrack] null exports the full kit exactly as you hear it (mute/solo, track and
     * voice volumes, accents and per-slot dynamics all applied); an instrument id exports
     * that track alone as a stem — deliberately ignoring mute/solo, since you named it.
     *
     * This is a RENDER, not a recording: [PercussionRender] places every hit from the
     * pattern, so the file is identical every time and unaffected by audio glitches.
     */
    fun exportWav(onlyTrack: String? = null): ExportedWav {
        val spec = PercussionRender.Spec(
            pattern = pattern,
            bpm = bpm,
            swing = swing,
            swingModel = swingModel,
            trackSwingModel = { id -> effectiveTrackSwingModel(id) },
            onlyTrack = onlyTrack,
            includeTrack = { id -> pattern.instruments.firstOrNull { it.id == id }?.let { isAudible(it) } ?: true },
            cycles = exportCycles,
            loopExact = exportLoopExact,
            sampleRate = audio.sampleRate,
            voiceGain = { id, voice ->
                pattern.instruments.firstOrNull { it.id == id }?.let { voiceVolumeOf(it, voice) } ?: 1f
            },
        )
        val result = PercussionRender.render(spec) { id, voice ->
            // The kit's own instance, so the buffer cache hits (a clone id like
            // "surdo#2" resolves to a fresh copy each call otherwise).
            val inst = pattern.instruments.firstOrNull { it.id == id } ?: PercussionCatalog.resolve(id)
            inst?.let { bufferNow(it, voice).takeIf { b -> b.isNotEmpty() } }
        }
        return ExportedWav(exportFileName(onlyTrack), WavFile.encodeMono16(result.samples, result.sampleRate), result)
    }

    /** e.g. "Partido-Alto-Groove_surdo_90bpm_4x.wav" — safe on every filesystem. */
    private fun exportFileName(onlyTrack: String?): String {
        val beat = (loadedName ?: "beat").replace(Regex("[^A-Za-z0-9]+"), "-").trim('-').take(40)
        val track = onlyTrack?.replace('#', '-') ?: "full-mix"
        return "${beat.ifEmpty { "beat" }}_${track}_${bpm}bpm_${exportCycles}x.wav"
    }

    private var job: Job? = null
    private val synth = PercussionSynth(audio.sampleRate)
    /** Keyed on track id → voice (not the whole instrument data class, which would
     *  be hashed on every hit). Kit ids are unique per track. */
    // Concurrent: filled on Dispatchers.IO, read by the scheduler thread.
    private val cache = ConcurrentHashMap<String, ConcurrentHashMap<Int, FloatArray>>()
    private val requestedKits = ConcurrentHashMap.newKeySet<String>()

    /** Decode (or fetch from the cache) one voice — on the CALLER's thread. Used by user
     *  previews (one voice, on a tap) and the WAV export, never by the scheduler. */
    private fun bufferNow(instrument: PercussionInstrument, voiceIndex: Int): FloatArray =
        cache.getOrPut(instrument.id) { ConcurrentHashMap() }.getOrPut(voiceIndex) {
            // Prefer a bundled sample; fall back to the on-device synth if absent.
            val raw = sampleLoader(instrument, voiceIndex) ?: synth.synthesize(instrument, voiceIndex)
            // Pandeiro voices are high-passed + brightened so they clear the surdo's
            // low band (mirror of the web pandeiroEq). Applied once, then cached.
            if (PercussionCatalog.baseId(instrument.id) == "pandeiro") pandeiroEq(raw, audio.sampleRate) else raw
        }

    /** The scheduler's lookup (review C3): the decoded voice, or SILENCE while it is still
     *  loading (as the web does) — never an asset read / decode / EQ on the scheduling
     *  thread, which used to hitch the first pass of every groove at each new voice. */
    private fun buffer(instrument: PercussionInstrument, voiceIndex: Int): FloatArray =
        cache[instrument.id]?.get(voiceIndex) ?: run { preload(listOf(instrument)); SILENT }

    /** Decode every voice of [insts] on [Dispatchers.IO], once per track id. */
    private fun preload(insts: Iterable<PercussionInstrument>) {
        val todo = insts.filter { requestedKits.add(it.id) }
        if (todo.isEmpty()) return
        scope.launch(Dispatchers.IO) { for (i in todo) for (v in i.voices.indices) bufferNow(i, v) }
    }

    /** Preload the loop's and the opening's kits (init, edits, loads, undo, session). */
    private fun preloadKit() {
        preload(pattern.instruments)
        opening?.let { preload(it.instruments) }
    }

    init { preloadKit() }

    /** Cycle a cell's voice and, if it became audible, preview the new voice. */
    fun toggleSlot(instrument: PercussionInstrument, slot: Int) {
        commit(editPattern.cycled(instrument, slot))
        val v = editPattern.voiceAt(instrument, slot)
        if (v != null && !isPlaying) audio.playSamples(bufferNow(instrument, v), effectiveGain(instrument, v))
    }

    /** Audition a single voice (used by the row-label tap). */
    fun preview(instrument: PercussionInstrument, voiceIndex: Int) {
        audio.playSamplesAt(bufferNow(instrument, voiceIndex), effectiveGain(instrument, voiceIndex),
            0, if (instrument.selfChoke) instrument.id else null)
    }

    /** Toggle the accent on a non-silent cell (Accent tool). */
    fun toggleAccent(instrument: PercussionInstrument, slot: Int) {
        commit(editPattern.accentToggled(instrument, slot))
    }

    /** Cycle a hit's per-slot volume 100 → 75 → 50 → 25 % (Dyn tool). */
    fun dynCycle(instrument: PercussionInstrument, slot: Int) {
        commit(editPattern.dynCycled(instrument, slot))
    }

    /** Clear a single cell (long-press) without cycling through the voices. */
    fun clearCell(instrument: PercussionInstrument, slot: Int) {
        commit(editPattern.withCell(instrument, slot, null))
    }

    fun clearAll() {
        commit(PercussionPattern.empty(editPattern.instruments, editPattern.meter))
    }

    // ---- Kit: add / remove instruments ----

    /** Catalog instruments not yet in the kit, in catalog order (for the picker). */
    fun instrumentsToAdd(): List<PercussionInstrument> =
        PercussionCatalog.ALL.filter { !editPattern.hasInstrument(it) }

    /** Add [inst] to the kit (silent row) and audition its first voice. */
    fun addInstrument(inst: PercussionInstrument) {
        commit(editPattern.addInstrument(inst))
        if (!isPlaying) audio.playSamples(bufferNow(inst, 0), effectiveGain(inst, 0))
    }

    /** Duplicate [inst]'s track — same sound + a copy of its row, no re-picking the
     *  instrument or re-painting (the new track is a clone, e.g. "Surdo 2"). */
    fun duplicateTrack(inst: PercussionInstrument) {
        commit(editPattern.duplicatedTrack(inst))
    }

    /** One-press preset track (marcação surdo / teleco-teco tamborim): adds the
     *  instrument (cloned if present) with its row pre-filled, and auditions it. */
    fun addPresetTrack(p: PercussionBuiltins.PresetTrack) {
        // The phrase's own swing lands on the new TRACK (audible while global is 0).
        commit(editPattern.withPresetTrack(p.instrument, p.template, p.swing))
        if (!isPlaying) audio.playSamples(bufferNow(p.instrument, 0), effectiveGain(p.instrument, 0))
    }

    /** Replace the whole beat with JUST this phrase as one looping track — the
     *  quickest way to loop a presaved phrase on its own. The other tracks, the
     *  opening and the notes go away (Undo restores them); the beat takes the
     *  phrase's name and swing. */
    fun loadPresetAsBeat(p: PercussionBuiltins.PresetTrack) {
        // The phrase's swing rides on the TRACK (global swing reset to 0), so
        // adding more tracks later doesn't inherit it.
        val solo = PercussionPattern.empty(emptyList(), pattern.meter)
            .withPresetTrack(p.instrument, p.template, p.swing)
        loadPattern(solo, p.label, swing = 0)
        if (!isPlaying) audio.playSamples(bufferNow(p.instrument, 0), effectiveGain(p.instrument, 0))
    }

    // ---- Per-track swing (see PercussionPattern.trackSwing) ----

    /** Per-track swing MODEL (a track's own swing uses this; default V2). Runtime
     *  toggle keyed by track id, like the global [swingModel]. */
    val trackSwingModel = androidx.compose.runtime.mutableStateMapOf<String, app.guitar.theory.SwingModel>()
    fun effectiveTrackSwingModel(id: String): app.guitar.theory.SwingModel =
        trackSwingModel[id] ?: app.guitar.theory.SwingModel.Default
    fun setTrackSwingModel(id: String, m: app.guitar.theory.SwingModel) { trackSwingModel[id] = m }

    /** The swing a track actually plays with: global overrides when nonzero. */
    fun effectiveTrackSwing(snapshot: PercussionPattern, id: String): Int =
        DrumPlayback.effectiveTrackSwing(swing, snapshot.trackSwing[id] ?: 0)

    /** Set one track's own swing (audible only while the global swing is 0).
     *  Part of the pattern → undo/save/export carry it. */
    fun setTrackSwing(inst: PercussionInstrument, v: Int) {
        commit(editPattern.withTrackSwing(inst.id, v))
    }

    /** Onset shift (ms, ≤ 0) of a track's slot vs the master clock's. The track term
     *  uses the TRACK's model (default V2); the master term uses the global one (and
     *  is straight whenever the global swing is 0, which is when this applies). */
    private fun trackOnsetDeltaMs(snapshot: PercussionPattern, id: String, slot: Int): Double {
        val s = effectiveTrackSwing(snapshot, id)
        if (s == swing) return 0.0
        val tm = effectiveTrackSwingModel(id)
        // Exact, so a track's own feel isn't quantised to whole milliseconds on top of
        // the master clock's rounding (the two errors used to compound). Prefix sums
        // per (meter, tempo, swings, models): O(1) per hit, same summation order.
        val key = OnsetDeltaKey(snapshot.meter, bpm, s, tm, swing, swingModel)
        var prefix = onsetDeltaCache[key]
        if (prefix == null) {
            if (onsetDeltaCache.size > 64) onsetDeltaCache.clear()
            prefix = DrumPlayback.trackOnsetDeltaPrefix(snapshot.meter, bpm, snapshot.slots, s, tm, swing, swingModel)
            onsetDeltaCache[key] = prefix
        }
        return prefix[slot.coerceIn(0, prefix.size - 1)]
    }

    private data class OnsetDeltaKey(
        val meter: PercussionMeter, val bpm: Int,
        val trackSwing: Int, val trackModel: app.guitar.theory.SwingModel,
        val swing: Int, val model: app.guitar.theory.SwingModel,
    )
    private val onsetDeltaCache = ConcurrentHashMap<OnsetDeltaKey, DoubleArray>()

    /** MULTIPLE PLAYHEADS: tracks with their own swing carry their own playhead
     *  slot (they anticipate the master clock); straight tracks follow [currentSlot]. */
    var trackPlayhead by mutableStateOf<Map<String, Int>>(emptyMap())
        private set

    /** The slot [inst]'s playhead is on right now (grid highlight). */
    fun playheadSlotFor(inst: PercussionInstrument): Int = trackPlayhead[inst.id] ?: currentSlot

    /** Remove EVERY track from the edited section (clean slate; the meter and
     *  the opening/loop split stay). Undo restores them. */
    fun removeAllTracks() {
        commit(PercussionPattern.empty(emptyList(), editPattern.meter))
        muted = emptySet()
        soloed = emptySet()
        selectedTrackId = null
        drawVoice = null
    }

    /** Remove [inst] from the kit, also clearing its mute/solo/selection state. */
    fun removeInstrument(inst: PercussionInstrument) {
        commit(editPattern.removeInstrument(inst))
        muted = muted - inst
        soloed = soloed - inst
        if (selectedTrackId == inst.id) { selectedTrackId = null; drawVoice = null }
    }

    // ---- Meter (bars / time signature / division) ----

    /** Meter of the pattern the grid is editing (opening can differ from the loop). */
    val meter get() = editPattern.meter

    /** Re-fit the edited pattern onto [newMeter] (cells preserved by slot index). */
    fun setMeter(newMeter: PercussionMeter) {
        commit(editPattern.withMeter(newMeter))
    }

    fun setBars(bars: Int) =
        setMeter(meter.copy(bars = bars.coerceIn(1, 8)))

    /** Set the time signature. If the new beat unit can't host the current
     *  division (division must be a multiple of beatUnit), bump the division up to
     *  the beat unit so the meter stays valid. */
    fun setTimeSignature(beatsPerBar: Int, beatUnit: Int) {
        val beats = beatsPerBar.coerceIn(1, 12)
        val unit = if (beatUnit in PercussionMeter.BEAT_UNITS) beatUnit else 4
        val div = if (meter.division % unit == 0) meter.division
                  else PercussionMeter.DIVISIONS.first { it % unit == 0 && it >= unit }
        setMeter(meter.copy(beatsPerBar = beats, beatUnit = unit, division = div))
    }

    fun setDivision(division: Int) {
        if (division !in PercussionMeter.DIVISIONS) return
        if (division % meter.beatUnit != 0) return
        setMeter(meter.copy(division = division))
    }

    /** The selected track's instrument in the edited pattern, or null. */
    val selectedInstrument: PercussionInstrument?
        get() = selectedTrackId?.let { id -> editPattern.instruments.firstOrNull { it.id == id } }

    /** Translate (rotate) by [n] slots with wrap-around: the SELECTED track alone
     *  while one is selected, otherwise the whole edited pattern. */
    fun translate(n: Int) {
        val inst = selectedInstrument
        commit(if (inst != null) editPattern.translatedRow(inst, n) else editPattern.translated(n))
    }

    // ---- Save / load user beats ----

    /** User-saved beats (loop + optional opening), by name (observe in the UI). */
    val savedPatterns get() = repo.drumPatterns

    /** Save the current beat (loop + opening + notes) under [name]. */
    fun saveCurrent(name: String) {
        val snapshot = SavedBeat(pattern, opening, beatNotes)
        scope.launch { repo.saveDrumPattern(name, snapshot) }
        loadedName = name
    }

    /** Replace the editable beat with a saved/loaded one (loop + optional opening
     *  + notes), optionally naming it (caption) and setting its tempo / swing.
     *  Editing returns to the loop grid. */
    fun loadPattern(
        p: PercussionPattern, name: String? = null,
        bpm: Int? = null, swing: Int? = null,
        opening: PercussionPattern? = null,
        notes: String = "",
    ) {
        pushUndo()
        pattern = p
        this.opening = opening
        editingOpening = false
        loadedName = name
        beatNotes = notes
        if (bpm != null) this.bpm = bpm.coerceIn(10, 300)
        if (swing != null) this.swing = swing.coerceIn(0, 100)
        preloadKit()
    }

    fun deleteSaved(name: String) {
        scope.launch { repo.deleteDrumPattern(name) }
    }

    /** Frames until a buffer first reaches 90 % of its peak. Aligned hits sit at
     *  ~3 ms; crescendo articulations (shake rolls, long scrapes) bloom much later
     *  and are started early so their accent lands on the grid. */
    private val peakOffsetCache = ConcurrentHashMap<String, ConcurrentHashMap<Int, Int>>()
    private fun peakOffsetFrames(inst: PercussionInstrument, voiceIndex: Int, buf: FloatArray): Int =
        if (buf.isEmpty()) 0 else peakOffsetCache.getOrPut(inst.id) { ConcurrentHashMap() }.getOrPut(voiceIndex) {
            var peak = 0f
            for (s in buf) { val a = kotlin.math.abs(s); if (a > peak) peak = a }
            if (peak <= 0f) return@getOrPut 0
            val th = peak * 0.9f
            var i = 0
            while (i < buf.size && kotlin.math.abs(buf[i]) < th) i++
            i
        }

    /**
     * Playback runs on the shared [app.guitar.theory.StepSequencer] (review C6), one step per
     * slot: exact frames on the engine's clock (C4), a ~150 ms horizon on a background
     * thread (C2) and a stall guard that skips missed slots instead of bursting them (C1).
     * Each slot's cells are read only as it enters the horizon, so a live edit sounds on
     * the next beat. Crescendo voices (peak later than ~20 ms) start early so their peak
     * lands on the beat.
     */
    fun start() {
        if (isPlaying) return
        preloadKit()
        isPlaying = true
        val op = opening?.takeIf { !it.isEmpty() }
        playingOpening = op != null
        job = scope.launchSequencer(audio, GrooveSource(op), playing = { isPlaying }, onCue = ::applyCue)
    }

    /** Playhead updates, applied on Main at (onset − [playheadLeadMs]). */
    private sealed class Cue {
        class Master(val slot: Int, val opening: Boolean) : Cue()
        /** MULTIPLE PLAYHEADS: tracks with their own swing move at THEIR onset. */
        class Tracks(val ids: List<String>, val slot: Int) : Cue()
        object ClearTracks : Cue()
    }

    private fun applyCue(c: Cue) {
        when (c) {
            is Cue.Master -> { currentSlot = c.slot; if (!c.opening && playingOpening) playingOpening = false }
            is Cue.Tracks -> trackPlayhead = trackPlayhead + c.ids.associateWith { c.slot }
            Cue.ClearTracks -> if (trackPlayhead.isNotEmpty()) trackPlayhead = emptyMap()
        }
    }

    /** The groove as steps: one pass of the (non-empty) [op]ening, then the loop forever.
     *  A loop pass keeps its timing on the pattern read at its first slot, while each
     *  slot's CELLS come from the live pattern whenever its meter still matches — so a
     *  cell toggled mid-pass sounds on its next slot, not after up to 8 bars. */
    private inner class GrooveSource(private val op: PercussionPattern?) : StepSource<SeqHit, Cue> {
        private val sr = audio.sampleRate
        private var inOpening = op != null
        private var pos = 0
        private var snapshot: PercussionPattern = op ?: pattern

        private fun baseSlotFrames(m: PercussionMeter) = PercussionTiming.slotMsExact(bpm, m.division) / 1000.0 * sr
        private fun crescendoCap(m: PercussionMeter) = minOf(baseSlotFrames(m), 0.25 * sr)
        private fun leadFrames() = playheadLeadMs / 1000.0 * sr

        /** Track-swing anticipation (≤ 0.4 slot) + crescendo pre-roll + playhead lead. */
        override fun maxEarlyFrames(): Double {
            val m = snapshot.meter
            return 0.4 * baseSlotFrames(m) + crescendoCap(m) + leadFrames()
        }

        override fun step(index: Long, onsetFrame: Double, sink: StepSink<SeqHit, Cue>): Double {
            if (inOpening && op != null) {
                val slot = pos
                emit(op, slot, onsetFrame, op.meter, true, sink)
                val len = PercussionTiming.swungSlotMsExact(slot, bpm, swing, op.meter, swingModel)
                if (++pos >= op.slots) { inOpening = false; pos = 0 }
                return len / 1000.0 * sr
            }
            if (pos == 0) snapshot = pattern            // a new pass: meter edits take effect
            val slot = pos
            val live = pattern
            val cells = if (slot == 0 || (live.meter == snapshot.meter && slot < live.slots)) live else snapshot
            emit(cells, slot, onsetFrame, snapshot.meter, false, sink)
            val len = PercussionTiming.swungSlotMsExact(slot, bpm, swing, snapshot.meter, swingModel)
            pos = (slot + 1) % snapshot.slots
            return len / 1000.0 * sr
        }

        private fun emit(
            cells: PercussionPattern, slot: Int, onset: Double, timing: PercussionMeter,
            opening: Boolean, sink: StepSink<SeqHit, Cue>,
        ) {
            val lead = leadFrames()
            sink.cue(onset - lead, Cue.Master(slot, opening))
            if (slot >= cells.slots) return
            // Metronome click track: one click per beat, higher click on each bar's "1".
            if (metronomeOn) {
                val m = cells.meter
                if (slot % m.slotsPerBeat == 0) {
                    val barDown = slot % m.slotsPerBar == 0
                    sink.event(onset, SeqHit(if (barDown) mAccent else mClick, masterVolume * (if (barDown) 0.9f else 0.6f)))
                }
            }
            val cap = crescendoCap(timing)
            for (inst in cells.instruments) {
                if (!isAudible(inst)) continue
                val v = cells.voiceAt(inst, slot) ?: continue
                // Per-TRACK swing: the master clock walks the GLOBAL swing grid; a track
                // with its own swing (honored while global is 0) shifts each hit by its
                // clock's onset difference — ≤ 0.4 slot of ANTICIPATION.
                val at = onset + trackOnsetDeltaMs(cells, inst.id, slot) / 1000.0 * sr
                val buf = buffer(inst, v)
                val peak = peakOffsetFrames(inst, v, buf)
                val advance = if (peak > sr / 50) minOf(peak.toDouble(), cap) else 0.0
                // Accented hits play ~1.4× louder (mixer clamps overall); per-slot
                // dynamics scale the hit down (100/75/50/25 %).
                val gain = effectiveGain(inst, v, cells) *
                    (if (cells.isAccented(inst, slot)) 1.4f else 1f) *
                    app.guitar.theory.PERCUSSION_DYN_FACTORS[cells.dynLevelAt(inst, slot)]
                // Self-choking instruments (pandeiro): each hit damps the track's
                // previous one at its own onset (kit ids are unique per track).
                sink.event(at - advance, SeqHit(buf, gain, if (inst.selfChoke) inst.id else null))
            }
            // MULTIPLE PLAYHEADS (only while the global swing is 0).
            if (swing > 0) { sink.cue(onset - lead, Cue.ClearTracks); return }
            val groups = HashMap<Int, MutableList<String>>()
            for (inst in cells.instruments) {
                val s = cells.trackSwing[inst.id] ?: 0
                if (s > 0) groups.getOrPut(s) { mutableListOf() }.add(inst.id)
            }
            for ((_, ids) in groups) {
                sink.cue(onset + trackOnsetDeltaMs(cells, ids[0], slot) / 1000.0 * sr - lead, Cue.Tracks(ids, slot))
            }
        }
    }

    fun stop() {
        isPlaying = false
        trackPlayhead = emptyMap()
        job?.cancel()
        job = null
        currentSlot = -1
        playingOpening = false
        audio.stop()
    }

    fun release() {
        stop()
    }

    // ---- Saved session (see Session.kt): the beat on screen and its feel ----
    fun exportSession(): String = SambaSessionCodec.encode(SambaSession(
        beat = app.guitar.theory.SavedBeat(pattern, opening, beatNotes).encode(),
        name = loadedName, bpm = bpm, swing = swing, swingModel = swingModel,
        metronome = metronomeOn, lockLandscape = lockLandscape, trackModels = trackSwingModel.toMap()))

    /** Restore [exportSession] output (validation/clamping: [SambaSessionCodec]). */
    fun importSession(raw: String) {
        val p = SambaSessionCodec.decode(raw)
        p.beat?.let { app.guitar.theory.SavedBeat.decode(it) }?.let { b ->
            pattern = b.main; opening = b.opening; beatNotes = b.notes; editingOpening = false
            preloadKit()
        }
        p.name?.let { loadedName = it.ifEmpty { null } }
        p.bpm?.let { bpm = it }
        p.swing?.let { swing = it }
        p.swingModel?.let { swingModel = it }
        p.metronome?.let { metronomeOn = it }
        p.lockLandscape?.let { lockLandscape = it }
        p.trackModels?.let { tm -> trackSwingModel.clear(); trackSwingModel.putAll(tm) }
    }

}

/** The drum grid's one cell tool (GUI review §3.4): a single radio in the tool row. */
enum class DrumTool { Draw, Accent, Dynamics, Erase }
