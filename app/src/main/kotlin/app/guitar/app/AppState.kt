package app.guitar.app

import app.guitar.theory.Kv
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import app.guitar.audio.AudioEngine
import app.guitar.theory.CagedShape
import app.guitar.theory.ChordLibrary
import app.guitar.theory.ChordShape
import app.guitar.theory.ChordShapeGenerator
import app.guitar.theory.ChordTypeLevel
import app.guitar.theory.EarTraining
import app.guitar.theory.FretPosition
import app.guitar.theory.Fretboard
import app.guitar.theory.Instrument
import app.guitar.theory.Midi
import app.guitar.theory.Note
import app.guitar.theory.NoteSpeller
import app.guitar.theory.PitchClass
import app.guitar.theory.TrainingMode
import app.guitar.theory.Tuning
import app.guitar.theory.Tunings
import app.guitar.theory.VoicingStyle
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.roundToInt
import kotlin.math.roundToLong

const val MIDI_MIN = 28   // E1
const val MIDI_MAX = 84   // C6
const val DISPLAY_FRETS = 14

/** Default Play-mode quick-chord palette: the open-chord workhorses. */
val DEFAULT_CHORD_SLOTS = listOf("C", "G", "Am", "F", "D", "Em", "E", "A")

enum class Highlight { Chord, Scale, None }
enum class LabelMode { Notes, Intervals, Empty }

/** What the fretboard is currently lighting up. */
enum class DisplayMode { None, Chord, Scale, Pick }

/** Which bottom sheet (or full-screen route) is currently open (null = none).
 *  Loop and Tuner are full-screen; the others are bottom sheets. */
enum class Sheet { Fretboard, Options, Loop, Tuner, EarTraining, SambaLooper, Decompose, CavaqProgressions, RhythmUnits, Metronome, ScalesTriads, Theory, Songs }

/** UI theme mode (Settings → Personalize). Auto follows the system light/dark
 *  setting (resolved in MainActivity via `isSystemInDarkTheme()`); Dark/Light
 *  are explicit. Replaces the old dark-only boolean pref, which is kept around
 *  purely as a migration fallback (see [SettingsRepository.themeMode]). */
enum class ThemeMode { Dark, Light, Auto }

/** All-notes vs single-position view, for chord & scale display. */
enum class ChordScaleView { AllNotes, Positions }

/** Selectable guitar voice/timbre. Synth = Karplus-Strong (no sample bank needed);
 *  the others load a bundled sample bank (Task 3/4) and fall back to Synth if the
 *  bank is missing (e.g. no assets bundled yet). */
enum class GuitarSound { Synth, Acoustic, Nylon, Electric }

/** Runtime 3-band EQ, one band per slider in the Tone sheet. */
enum class Band { Bass, Mid, Treble }

@Stable
class AppState(
    private val repo: SettingsRepository,
    val scope: CoroutineScope,
    val audio: AudioEngine,
    /** Loads a bundled drum one-shot for (instrument, voice), or null to fall back
     *  to the synth. Supplied by the Activity (needs asset access). */
    private val drumSampleLoader: (app.guitar.theory.PercussionInstrument, Int) -> FloatArray? =
        { _, _ -> null },
    /** Loads a bundled guitar sample bank for a [GuitarSound] id (lowercase name),
     *  or null to fall back to the synth. Supplied by the Activity (needs asset access). */
    private val guitarBankLoader: (String) -> app.guitar.audio.SampleInstrument? = { null },
    /** Speaks a car-mode chord label aloud at a 0..1 volume (empty string = stop).
     *  Supplied by the Activity, which owns the `Speaker` because TextToSpeech binds a
     *  service that has to be shut down with the Activity. */
    private val speak: (String, Float) -> Unit = { _, _ -> },
) {
    var instrument by mutableStateOf(Instrument.Guitar)
    var tuningName by mutableStateOf("Standard")
    var liveTuning by mutableStateOf<Tuning>(Tunings.standard)
    var isEditedTuning by mutableStateOf(false)

    /** Switch the active instrument. Resets the tuning to the new instrument's
     *  default preset (e.g. Guitar→Standard, Cavaquinho→DGBe) and persists. */
    @JvmName("applyInstrument")
    fun setInstrument(value: Instrument) {
        if (instrument == value) return
        instrument = value
        val defaultName = Tunings.defaultNameFor(value)
        val defaultTuning = Tunings.defaultFor(value)
        tuningName = defaultName
        liveTuning = defaultTuning
        isEditedTuning = false
        if (value == Instrument.Cavaquinho) applyCavaquinhoFretboardDefaults()
        else displayMode = DisplayMode.None   // guitar opens with an empty board
        pushInstrumentVolume()   // each instrument carries its own level
        scope.launch {
            repo.setInstrument(value.name)
            repo.setSelected(defaultName)
        }
    }

    /** Cavaquinho opens the fretboard on the G-major chord, shown by position with
     *  interval labels (a useful starting point for the samba/choro repertoire), rather
     *  than the empty board the guitar uses. */
    fun applyCavaquinhoFretboardDefaults() {
        chordInput = "G"
        displayMode = DisplayMode.Chord
        chordView = ChordScaleView.Positions
        labelMode = LabelMode.Intervals
        chordPositionIndex = 0
    }

    /** Selected guitar voice (Task 4). Synth = Karplus-Strong; the others load a
     *  sample bank onto the modern engine's [app.guitar.audio.AudioTrackEngine.voiceInstrument]
     *  (falls back to Synth if no bank is bundled). Persisted. */
    var sound by mutableStateOf(GuitarSound.Synth)
        private set

    /** True while a sample bank is being decoded off-thread for a just-selected sound. */
    var soundLoading by mutableStateOf(false)
        private set

    /** Decoded banks, keyed by lowercase [GuitarSound] name, so switching back to an
     *  already-loaded sound is instant. */
    private val bankCache = HashMap<String, app.guitar.audio.SampleInstrument>()

    @JvmName("applySound")
    fun setSound(s: GuitarSound) {
        sound = s
        scope.launch { repo.setGuitarSound(s.name) }
        val modern = (audio as? app.guitar.audio.AudioTrackEngine)
        pushEq(s)       // (re)apply this sound's saved EQ whenever it becomes current
        pushReverb(s)   // and its saved reverb amount
        if (modern == null) return
        if (s == GuitarSound.Synth) { modern.voiceInstrument = null; return }
        val id = s.name.lowercase()
        bankCache[id]?.let { modern.voiceInstrument = it; return }
        soundLoading = true
        scope.launch(kotlinx.coroutines.Dispatchers.Default) {
            val bank = guitarBankLoader(id)
            withContext(kotlinx.coroutines.Dispatchers.Main) {
                if (bank != null) { bankCache[id] = bank; if (sound == s) modern.voiceInstrument = bank }
                if (sound == s) soundLoading = false   // don't let a stale load clear a newer selection's spinner
            }
        }
    }

    // ---------- Per-sound runtime EQ (Task 3) ----------
    // Default: all flat except Nylon mid = -4 (migrated from the now-removed baked cut
    // in tools/build_guitar_samples.py so the sound doesn't jump on upgrade).
    private val eq = java.util.EnumMap<GuitarSound, app.guitar.audio.EqSettings>(GuitarSound::class.java).apply {
        GuitarSound.entries.forEach { put(it, app.guitar.audio.EqSettings()) }
        put(GuitarSound.Nylon, app.guitar.audio.EqSettings(midDb = -4f))
    }

    /** Bumped on every EQ change so slider composables (keyed off it) recompose. */
    var eqVersion by mutableStateOf(0)
        private set

    fun eqFor(s: GuitarSound): app.guitar.audio.EqSettings = eq[s] ?: app.guitar.audio.EqSettings()

    /** Push [s]'s EQ to the live engine iff [s] is the currently-selected sound. */
    private fun pushEq(s: GuitarSound) {
        if (s != sound) return
        val e = eqFor(s)
        (audio as? app.guitar.audio.AudioTrackEngine)?.setEq(e.bassDb, e.midDb, e.trebleDb)
    }

    fun setEqBand(s: GuitarSound, band: Band, db: Float) {
        val e = eqFor(s)
        eq[s] = when (band) {
            Band.Bass -> e.copy(bassDb = db)
            Band.Mid -> e.copy(midDb = db)
            Band.Treble -> e.copy(trebleDb = db)
        }
        eqVersion++
        pushEq(s)
        scope.launch { repo.setGuitarEq(encodeEq()) }
    }

    fun resetEq(s: GuitarSound) {
        eq[s] = app.guitar.audio.EqSettings()
        eqVersion++
        pushEq(s)
        scope.launch { repo.setGuitarEq(encodeEq()) }
    }

    private fun encodeEq(): String = GuitarSound.entries.joinToString(";") {
        val e = eqFor(it); "${it.name},${e.bassDb},${e.midDb},${e.trebleDb}"
    }

    private fun decodeEq(s: String) {
        s.split(";").forEach { row ->
            val p = row.split(",")
            if (p.size == 4) runCatching {
                eq[GuitarSound.valueOf(p[0])] = app.guitar.audio.EqSettings(p[1].toFloat(), p[2].toFloat(), p[3].toFloat())
            }
        }
    }

    // ---------- Per-sound reverb amount (0..1 send) ----------
    private val reverb = java.util.EnumMap<GuitarSound, Float>(GuitarSound::class.java).apply {
        GuitarSound.entries.forEach { put(it, 0.03f) }   // default: subtle reverb (user: 3% across all sounds/instruments)
    }

    /** Bumped on every reverb change so the slider composable (keyed off it) recomposes. */
    var reverbVersion by mutableStateOf(0)
        private set

    fun reverbFor(s: GuitarSound): Float = reverb[s] ?: 0.03f

    /** Push [s]'s reverb amount to the live engine iff [s] is the currently-selected sound. */
    private fun pushReverb(s: GuitarSound) {
        if (s != sound) return
        (audio as? app.guitar.audio.AudioTrackEngine)?.setReverbSend(reverbFor(s))
    }

    // ---------- Melodic-instrument volume (guitar / cavaquinho) ----------
    // Balances the played instrument against the drum machine, which has its own per-voice
    // volumes. Kept PER INSTRUMENT: the guitar and cavaquinho are voiced and sampled
    // differently, so one shared level would just have to be re-adjusted on every switch.
    // (This is instrument level — distinct from a Timbre's amplitude, which shapes
    // articulation contrast inside the voice.)

    var guitarVolumePct by mutableStateOf(100)
        private set
    var cavaquinhoVolumePct by mutableStateOf(100)
        private set

    /** Volume of whichever instrument is selected, 0..100. */
    val instrumentVolumePct: Int
        get() = if (instrument == Instrument.Cavaquinho) cavaquinhoVolumePct else guitarVolumePct

    /** Push the selected instrument's level to the engine. Call after any change to the
     *  volumes OR to the selected instrument. */
    fun pushInstrumentVolume() {
        (audio as? app.guitar.audio.AudioTrackEngine)
            ?.setVoiceLevel(instrumentVolumePct / 100f)
    }

    fun setInstrumentVolumePct(value: Int) {
        val clamped = value.coerceIn(0, 100)
        if (instrument == Instrument.Cavaquinho) cavaquinhoVolumePct = clamped
        else guitarVolumePct = clamped
        pushInstrumentVolume()
        scope.launch {
            if (instrument == Instrument.Cavaquinho) repo.setCavaquinhoVolumePct(clamped)
            else repo.setGuitarVolumePct(clamped)
        }
    }

    /** Restore persisted volumes on launch (see MainActivity's LaunchedEffect). */
    fun applyPersistedVolumes(guitarPct: Int, cavaquinhoPct: Int) {
        guitarVolumePct = guitarPct.coerceIn(0, 100)
        cavaquinhoVolumePct = cavaquinhoPct.coerceIn(0, 100)
        pushInstrumentVolume()
    }

    fun setReverb(s: GuitarSound, amount: Float) {
        reverb[s] = amount.coerceIn(0f, 1f)
        reverbVersion++
        pushReverb(s)
        scope.launch { repo.setGuitarReverb(encodeReverb()) }
    }

    private fun encodeReverb(): String = GuitarSound.entries.joinToString(";") { "${it.name},${reverbFor(it)}" }

    private fun decodeReverb(str: String) {
        str.split(";").forEach { row ->
            val p = row.split(",")
            if (p.size == 2) runCatching { reverb[GuitarSound.valueOf(p[0])] = p[1].toFloat() }
        }
    }

    init {
        // Restore the persisted sound choice once on startup. Reads the flow's
        // current value a single time (rather than collecting in a composable),
        // so this can't race a stale UI default into overwriting the saved pref.
        scope.launch {
            val raw = repo.guitarSound.first()
            val restored = runCatching { GuitarSound.valueOf(raw) }.getOrDefault(GuitarSound.Synth)
            val eqRaw = repo.guitarEq.first()
            if (eqRaw.isNotBlank()) { decodeEq(eqRaw); eqVersion++ }
            val revRaw = repo.guitarReverb.first()
            if (revRaw.isNotBlank()) { decodeReverb(revRaw); reverbVersion++ }
            setSound(restored)   // also pushes the just-restored (or default) EQ + reverb for `restored`
        }
    }

    /** Signal ACT accent (persisted). MainActivity reads the repo flow directly too
     *  (theme mode/accent must be resolved before the outer [GuitarTheme] wrap,
     *  which exists before this AppState does); this mirror keeps a future
     *  Settings accent-picker in sync with the same value. */
    var accent by mutableStateOf(Accent.Coral)
        private set

    @JvmName("applyAccent")
    fun setAccent(a: Accent) {
        accent = a
        scope.launch { repo.setAccent(a.name) }
    }

    init {
        // Restore the persisted accent once on startup; an unrecognized/invalid
        // stored name (e.g. from a future enum entry the app doesn't know about
        // yet) falls back to the default Coral rather than crashing.
        scope.launch {
            val raw = repo.accent.first()
            accent = runCatching { Accent.valueOf(raw) }.getOrDefault(Accent.Coral)
        }
    }

    /** Configured bottom-tab set + order (Signal M3, [TabDest] — see Shell.kt).
     *  Default Neck/Ear/Rhythm/Loop; a later Settings milestone lets the user pick
     *  any 4 of the six destinations and reorder them. "More" is fixed and not
     *  part of this list. */
    var tabOrder by mutableStateOf(DEFAULT_TAB_ORDER)
        private set

    @JvmName("applyTabOrder")
    fun setTabOrder(order: List<TabDest>) {
        val distinct = order.distinct()
        val resolved = if (distinct.size >= 4) distinct.take(4) else DEFAULT_TAB_ORDER
        tabOrder = resolved
        scope.launch { repo.setTabOrder(resolved.joinToString(",") { it.name }) }
    }

    init {
        // Restore the persisted tab set/order once on startup. Unrecognized names
        // (stale pref, foreign enum entry) are dropped; fewer than 4 valid
        // survivors falls back to the default set rather than showing a ragged bar.
        scope.launch {
            val raw = repo.tabOrder.first()
            val parsed = raw.split(",")
                .map { it.trim() }
                .mapNotNull { name -> runCatching { TabDest.valueOf(name) }.getOrNull() }
                .distinct()
            tabOrder = if (parsed.size >= 4) parsed.take(4) else DEFAULT_TAB_ORDER
        }
    }

    /** UI theme mode (persisted). Like [accent]/[tabOrder], MainActivity reads the
     *  repo flow directly too so the outer [GuitarTheme] wrap has it resolved
     *  before this AppState even exists; this mirror keeps the Settings screen's
     *  segmented control in sync with the same value. */
    var themeMode by mutableStateOf(ThemeMode.Light)   // app defaults to light (v2.1.0)
        private set

    @JvmName("applyThemeMode")
    fun setThemeMode(mode: ThemeMode) {
        themeMode = mode
        scope.launch { repo.setThemeMode(mode.name.lowercase()) }
    }

    init {
        // Restore the persisted theme mode once on startup (repo.themeMode already
        // handles migration from the old dark-only boolean pref — see there).
        scope.launch {
            themeMode = when (repo.themeMode.first()) {
                "light" -> ThemeMode.Light
                "auto" -> ThemeMode.Auto
                else -> ThemeMode.Dark
            }
        }
    }

    /** Transient, unpersisted UI flag: whether the "More" overlay (Shell.kt) is
     *  showing. Not a [Sheet] — it lists destinations rather than being one;
     *  tapping a row inside it opens the real [Sheet] and clears this flag. */
    var moreOpen by mutableStateOf(false)
        private set

    fun openMore() { moreOpen = true }

    /** Settings shown OVER the current screen (the app bar's gear): unlike
     *  openSheet(Sheet.Options) it does not replace the screen you are on. */
    var quickSettingsOpen by mutableStateOf(false)
        private set
    fun openQuickSettings() { moreOpen = false; quickSettingsOpen = true }
    fun closeQuickSettings() { quickSettingsOpen = false }

    /** The app bar chip: one tap switches guitar <-> cavaquinho, applied everywhere at once. */
    fun toggleInstrument() =
        setInstrument(if (instrument == Instrument.Guitar) Instrument.Cavaquinho else Instrument.Guitar)
    fun closeMore() { moreOpen = false }

    var chordInput by mutableStateOf("Cmaj7")
    var selectedShapeIndex by mutableStateOf<Int?>(null)

    var scaleRoot by mutableStateOf("A")
    var scaleType by mutableStateOf("minor pentatonic")

    var highlight by mutableStateOf(Highlight.Chord)
    // Default to interval labels (1, b3, 5…) rather than note names.
    var labelMode by mutableStateOf(LabelMode.Intervals)
    var selectedPosition by mutableStateOf<FretPosition?>(null)
    var leftHanded by mutableStateOf(false)

    /** Settings' "Look & tabs" fold. Lives here (persisted) rather than in a
     *  `remember` inside the sheet so it survives both recomposition and the
     *  sheet being dismissed/reopened — and app restarts. */
    var appearanceExpanded by mutableStateOf(false)

    /** Settings > Look & tabs > "Haptics" (default on) and "Reduce motion" (default off),
     *  GUI_DESIGN.md §5. Read by [FeedbackFx]'s LocalFeedback; persisted in the repository. */
    var hapticsEnabled by mutableStateOf(true)
    var reduceMotion by mutableStateOf(false)

    // v1 GUI state.
    // Start with NOTHING lit on the neck (task #5): the user wants a clean
    // fretboard on launch. Opening the Fretboard tool flips this to Chord (see
    // openSheet), so picking a chord/scale still lights the neck as before.
    var displayMode by mutableStateOf(DisplayMode.None)
    var currentSheet by mutableStateOf<Sheet?>(Sheet.EarTraining)   // app opens on ear training
    /** The last sheet the user explicitly opened. Used by the bottom drag-up affordance
     *  so the user can re-open the same sheet without going through the menu again. */
    var lastSheet by mutableStateOf<Sheet?>(null)
    var chordView by mutableStateOf(ChordScaleView.AllNotes)
    var scaleView by mutableStateOf(ChordScaleView.AllNotes)
    var chordPositionIndex by mutableStateOf(0)
    var scalePositionIndex by mutableStateOf(0)
    var pickedPositions by mutableStateOf<Set<FretPosition>>(emptySet())
    /** Strum-mode muted strings (0 = lowest pitch). Shown as a red ✕ at the nut and
     *  excluded from the strum, like the X strings in a chord diagram. */
    var mutedStrings by mutableStateOf<Set<Int>>(emptySet())

    // Jazz/shell voicing toggle — affects ChordShapeGenerator calls everywhere
    var voicingStyle by mutableStateOf(VoicingStyle.Standard)

    // Tuner / audio configuration
    var a4Hz by mutableStateOf(440f)
    var ringSustainMs by mutableStateOf(1500)

    /** Strum/arpeggio spread in ms between consecutive chord notes. 0 = struck at once.
     *  Global: used by single-strums, the loop, and ear-training. */
    var strumMs by mutableStateOf(30)

    /** Fretboard tap behaviour. false (default) = play on tap-release so a swipe
     *  scrolls the neck without sounding a note; true = play on touch-down. */
    var tapOnTouchDown by mutableStateOf(true)

    @JvmName("applyTapOnTouchDown")
    fun setTapOnTouchDown(value: Boolean) {
        tapOnTouchDown = value
        scope.launch { repo.setTapOnTouchDown(value) }
    }

    @JvmName("applyStrumMs")
    fun setStrumMs(value: Int) {
        val clamped = value.coerceIn(0, 150)
        strumMs = clamped
        scope.launch { repo.setStrumMs(clamped) }
    }

    // ---------- transports (D1) ----------

    private class Transport(val playing: () -> Boolean, val stop: () -> Unit)

    /** Every transport that exists so far (each lazy screen state adds itself when it is
     *  first created). A snapshot list, so [anyTransportPlaying] re-evaluates when a new
     *  state appears, not only when a known one starts. Web twin: AppState.transports. */
    private val transports = androidx.compose.runtime.mutableStateListOf<Transport>()

    private fun registerTransport(playing: () -> Boolean, stop: () -> Unit) {
        transports.add(Transport(playing, stop))
    }

    /** True while any transport plays (snapshot-observable: drives audio focus). */
    val anyTransportPlaying: Boolean
        get() = transports.any { it.playing() }

    /** Stop everything that plays: drums looper, blocks, metronome, rhythm units/phrase,
     *  chord loop, ear-training loops (car mode, drill, library + interval previews),
     *  cavaquinho progression, CAGED trainer. Only playing ones are stopped, so an idle
     *  screen keeps its display. Used on focus loss, headphones pulled and onStop. */
    fun stopAllTransports() {
        for (t in transports.toList()) if (t.playing()) t.stop()
    }

    /**
     * #7: Ear-training state is owned by AppState (app-lifetime) rather than by the
     * EarTrainingScreen composable, so navigating away (e.g. to check yourself on the
     * fretboard) and back preserves the current progression, reveals, and counters
     * instead of regenerating a fresh one. Created lazily on first entry.
     */
    val earTraining: EarTrainingState by lazy {
        // Start the misses mirror now, so it has loaded before the first question is drawn.
        val missesWarm = intervalMissesSnapshot
        EarTrainingState(
            audio = audio,
            scope = scope,
            // Ear training follows the selected instrument: cavaquinho voicings in its own
            // tuning when Cavaco is picked (the voicing cache is keyed by tuning, so a
            // switch re-voices at once).
            tuningProvider = { liveTuning },
            sustainProvider = { ringSustainMs },
            strumProvider = { strumMs },
            onProgressionChallengeComplete = { score, total, durationMs ->
                recordChallengeScore(score, total, durationMs)
            },
            onChallengeComplete = { kind, score, total, durationMs ->
                recordChallengeScore(score, total, durationMs, kind)
            },
            onProgressionMistake = { progKey -> recordProgressionMistake(progKey) },
            progressionMistakesProvider = { progressionMistakesSnapshot.value },
            onProgressionMistakeTake = { progKey, encoded ->
                scope.launch { repo.setProgressionMistakeTake(progKey, encoded) }
            },
            progressionMistakeTakeProvider = { progKey -> progressionMistakeTakesSnapshot.value[progKey] },
            onIntervalMiss = { m -> scope.launch { repo.recordIntervalMiss(m) } },
            intervalMissesProvider = { missesWarm.value },
            onBarConfusions = { list -> scope.launch { repo.recordBarConfusions(list) } },
            barConfusionsProvider = { barConfusionsSnapshot.value },
            speak = speak,
        ).also { ear ->
            registerSession("ear", ear::exportSettings, ear::importSettings)
            registerSession("earRuns", ear::exportRuns, ear::importRuns)   // after the settings: they choose the tab
            registerTransport({ ear.isTransportPlaying }, ear::stopTransports)
        }
    }

    /** Eager in-memory mirror of [progressionMistakes], so question generation (which is
     *  synchronous) can read the Drill pool without suspending. */
    private val progressionMistakesSnapshot by lazy {
        repo.progressionMistakes.stateIn(scope, SharingStarted.Eagerly, emptyMap())
    }

    /** Eager mirror of [SettingsRepository.barConfusions] for the trouble drill. */
    private val barConfusionsSnapshot by lazy {
        repo.barConfusions.stateIn(scope, SharingStarted.Eagerly, emptyList())
    }
    val barConfusions get() = repo.barConfusions
    fun clearBarConfusions() { scope.launch { repo.clearBarConfusions() } }

    /** Eager mirror of [SettingsRepository.intervalMisses] for the "Only my misses" draw. */
    private val intervalMissesSnapshot by lazy {
        repo.intervalMisses.stateIn(scope, SharingStarted.Eagerly, emptyList())
    }

    /** Eager mirror of [SettingsRepository.progressionMistakeTakes] — the drill looper reads
     *  it synchronously when it starts, like the counts above. */
    private val progressionMistakeTakesSnapshot by lazy {
        repo.progressionMistakeTakes.stateIn(scope, SharingStarted.Eagerly, emptyMap())
    }

    /** Persisted challenge results across all ear-training kinds (best first). */
    val challengeScores get() = repo.challengeScores

    /** Save a finished challenge result to the per-kind high-score table. */
    fun recordChallengeScore(score: Int, total: Int, durationMs: Long, kind: String = "progression") {
        scope.launch {
            repo.addChallengeScore(
                ChallengeScore(score, total, durationMs, System.currentTimeMillis(), kind),
            )
        }
    }

    /** Delete every recorded challenge result. */
    fun clearChallengeScores() { scope.launch { repo.clearChallengeScores() } }
    /** Delete every result of one [kind]. */
    fun clearChallengeScoresOfKind(kind: String) { scope.launch { repo.clearChallengeScoresOfKind(kind) } }
    /** Delete a single recorded result. */
    fun deleteChallengeScore(entry: ChallengeScore) { scope.launch { repo.deleteChallengeScore(entry) } }

    /** Progression mistake-drill counts: progressionKey → times missed. */
    val progressionMistakes get() = repo.progressionMistakes

    /** progressionKey → encoded [EarTraining.MissedTake] of the rendition last missed. */
    val progressionMistakeTakes get() = repo.progressionMistakeTakes
    fun recordProgressionMistake(key: String) { scope.launch { repo.recordProgressionMistake(key) } }
    fun clearProgressionMistake(key: String) { scope.launch { repo.clearProgressionMistake(key) } }
    fun clearProgressionMistakes() { scope.launch { repo.clearProgressionMistakes() } }

    /** Saved interval-challenge misses (exact renditions), oldest first. */
    val intervalMisses get() = repo.intervalMisses
    fun clearIntervalMisses() { scope.launch { repo.clearIntervalMisses() } }

    /** App-lifetime samba percussion looper (drum-machine tab). Lazily created so
     *  the pattern you build persists across leaving and returning to the screen. */
    val sambaLooper: SambaLooperState by lazy {
        SambaLooperState(audio = audio, scope = scope, repo = repo, sampleLoader = drumSampleLoader).also {
            registerSession("drums", it::exportSession, it::importSession)
            registerTransport({ it.isPlaying }, it::stop)
        }
    }

    /** App-lifetime cavaquinho Progressions state (functional-sequence looper + neck). */
    val cavaqProg: CavaqProgState by lazy {
        CavaqProgState(
            audio = audio,
            scope = scope,
            // Progressions is a CAVAQUINHO screen: its voicing pool, neck and voice
            // leading only make sense on 4 strings, so it ignores a Guitar setting and
            // always uses a cavaquinho tuning (the live one when the user IS on
            // cavaquinho, so a custom DGBD variant is honoured) and timbre.
            tuningProvider = { if (instrument == Instrument.Cavaquinho) liveTuning else Tunings.defaultFor(Instrument.Cavaquinho) },
            sustainProvider = { ringSustainMs },
            strumProvider = { strumMs },
            timbreProvider = { app.guitar.audio.Timbre.Cavaquinho },
            lyricsLoader = { song -> repo.sheetLyrics(song) },
            lyricsSaver = { song, text -> scope.launch { repo.setSheetLyrics(song, text) } },
        ).also {
            registerSession("cavaq", it::exportSession, it::importSession)
            registerTransport({ it.isPlaying }, it::stop)
        }
    }

    /** App-lifetime guitar CAGED "Scales & Triads" trainer state. */
    val cagedTrainer: CagedTrainerState by lazy { CagedTrainerState(audio = audio, scope = scope).also {
        registerSession("caged", it::exportSession, it::importSession)
        registerTransport({ it.isPlaying }, it::stop)
    } }

    /** App-lifetime Rhythmic Units state (one-beat rhythm trainer looper). */
    val rhythmUnits: RhythmUnitState by lazy { RhythmUnitState(audio = audio, scope = scope).also {
        registerSession("rhythmUnits", it::exportSession, it::importSession)
        registerTransport({ it.isPlaying }, it::stop)
    } }

    /** App-lifetime Rhythmic Phrases state (multi-bar phrase generator + looper). */
    val rhythmPhrase: RhythmPhraseState by lazy { RhythmPhraseState(audio = audio, scope = scope).also {
        registerSession("rhythmPhrase", it::exportSession, it::importSession)
        registerTransport({ it.isPlaying }, it::stop)
    } }

    /** App-lifetime Metronome state (standalone click track). */
    val metronome: MetronomeState by lazy { MetronomeState(audio = audio, scope = scope).also {
        registerSession("metronome", it::exportSession, it::importSession)
        registerTransport({ it.isPlaying }, it::stop)
    } }

    /** App-lifetime Blocks state (the drum machine's phrase sequencer). */
    val drumBlocks: BlocksState by lazy {
        // Blocks is the same screen as the step editor: one master fader for both.
        BlocksState(
            audio = audio, scope = scope, repo = repo, sampleLoader = drumSampleLoader,
            masterVolume = { sambaLooper.masterVolume },
        ).also {
            registerSession("blocks", it::exportSession, it::importSession)
            registerTransport({ it.isPlaying }, it::stop)
        }
    }

    @JvmName("applyA4Hz")
    fun setA4Hz(value: Float) {
        val clamped = value.coerceIn(435f, 445f)
        a4Hz = clamped
        scope.launch { repo.setA4Hz(clamped) }
    }

    @JvmName("applyRingSustainMs")
    fun setRingSustainMs(value: Int) {
        val clamped = value.coerceIn(200, 5000)
        ringSustainMs = clamped
        scope.launch { repo.setRingSustainMs(clamped) }
    }

    fun toggleVoicingStyle(shell: Boolean) {
        voicingStyle = if (shell) VoicingStyle.Shell else VoicingStyle.Standard
        scope.launch { repo.setVoicingShell(shell) }
    }

    /** JVM-name avoids clash with `var labelMode`'s synthetic setter. */
    @JvmName("applyLabelMode")
    fun setLabelMode(mode: LabelMode) {
        labelMode = mode
        scope.launch { repo.setLabelMode(mode.name) }
    }

    // Loop builder state.
    // The progression is a List<List<LoopSlot>>: each inner list is one bar; each slot is one beat.
    // slotsPerBar lets the user split a bar into 1 (whole-note), 2 (half-note), or 4 (quarter-note).
    var bpm by mutableStateOf(150)
    var slotsPerBar by mutableStateOf(1)   // start with one chord per bar (whole-bar slots)
    var loopProgression by mutableStateOf(DEFAULT_PROGRESSION)
    var isLooping by mutableStateOf(false)
    var loopCurrentBar by mutableStateOf(0)
    var loopCurrentSlot by mutableStateOf(0)
    /** The chord shape currently being played by the looper. Observers (the main
     *  fretboard) can use this to display the sounding chord live. Null when the
     *  loop is stopped or the current slot is empty / sustaining. */
    var loopPlayingShape by mutableStateOf<app.guitar.theory.ChordShape?>(null)
        private set
    /** Currently-edited (barIdx, slotIdx) for the slot-edit panel, or null. */
    var loopEditingSlot by mutableStateOf<Pair<Int, Int>?>(null)

    // ---- "Build by degree" panel state ----
    var loopBuildExpanded by mutableStateOf(false)
    var loopBuildKey by mutableStateOf(PitchClass.C)
    var loopBuildMode by mutableStateOf(TrainingMode.Major)
    var loopBuildLevel by mutableStateOf(ChordTypeLevel.Sevenths)
    /** If non-null, this quality symbol overrides the diatonic quality for the
     *  next tapped degree. Lets the user say "add a 13 chord on the V" by
     *  selecting "13" then tapping V. Null = use the diatonic quality at the
     *  current level. */
    var loopBuildOverride by mutableStateOf<String?>(null)
    /** Cursor that advances every time the user taps a degree button without
     *  having an editing slot open. Wraps around the progression. */
    var loopBuildCursor by mutableStateOf(0)

    fun setLoopBuildKeyRandom() {
        loopBuildKey = PitchClass(kotlin.random.Random.nextInt(12))
    }

    /** Compute the diatonic chord symbol for a Roman degree under the panel's
     *  current key/mode/level, then write it into the editing slot (if any) or
     *  into the bar at [loopBuildCursor] (advancing the cursor with wrap). */
    fun applyLoopDegree(degree: Int) {
        require(degree in 1..7)
        val rootPc = EarTraining.degreeRoot(loopBuildKey, degree, loopBuildMode)
        val rootName = NoteSpeller.spell(rootPc)
        val quality: String = loopBuildOverride ?: run {
            val info = (if (loopBuildMode == TrainingMode.Major) EarTraining.MAJOR_DEGREES
                        else EarTraining.MINOR_DEGREES)[degree] ?: return
            when (loopBuildLevel) {
                ChordTypeLevel.Triads   -> info.triadQuality
                ChordTypeLevel.Sevenths -> info.seventhQuality
                ChordTypeLevel.Extended -> info.extendedQuality
            }
        }
        val symbol = "$rootName$quality"
        val target = loopEditingSlot
        if (target != null) {
            setLoopSlotChord(target.first, target.second, symbol)
        } else {
            val barIdx = loopBuildCursor.coerceIn(0, loopProgression.size - 1)
            setLoopSlotChord(barIdx, 0, symbol)
            loopBuildCursor = (barIdx + 1) % loopProgression.size.coerceAtLeast(1)
        }
    }

    fun resetLoopBuildCursor() { loopBuildCursor = 0 }
    private var loopJob: Job? = null
    private val loopShapeGen get() = ChordShapeGenerator(
        style = voicingStyle,
        maxFretSpan = instrument.maxFretSpan,
    )

    val customTunings get() = repo.customTunings
    val savedSelectedName get() = repo.selectedTuningName

    fun selectTuning(name: String, tuning: Tuning) {
        tuningName = name
        liveTuning = tuning
        isEditedTuning = false
        selectedShapeIndex = null
        scope.launch { repo.setSelected(name) }
    }

    fun adjustString(stringIdx: Int, delta: Int) {
        val current = liveTuning.openStrings[stringIdx]
        val newMidi = (current.midi.value + delta).coerceIn(MIDI_MIN, MIDI_MAX)
        if (newMidi == current.midi.value) return
        val newOpenStrings = liveTuning.openStrings.toMutableList().apply {
            this[stringIdx] = Note(Midi(newMidi))
        }
        liveTuning = Tuning(newOpenStrings)
        isEditedTuning = true
    }

    fun saveCustomTuning(name: String) {
        val clean = name.trim()
        if (clean.isBlank() || '|' in clean || ';' in clean) return
        scope.launch {
            repo.saveTuning(clean, liveTuning)
            repo.setSelected(clean)
        }
        tuningName = clean
        isEditedTuning = false
    }

    fun deleteCustomTuning(name: String) {
        scope.launch {
            repo.deleteTuning(name)
            if (tuningName == name) repo.setSelected("Standard")
        }
        if (tuningName == name) {
            tuningName = "Standard"
            liveTuning = Tunings.standard
            isEditedTuning = false
        }
    }

    fun resetTuningToSaved(customTunings: Map<String, Tuning>) {
        liveTuning = Tunings.all[tuningName]
            ?: customTunings[tuningName]
            ?: Tunings.standard
        isEditedTuning = false
    }

    /**
     * Select a position on the fretboard AND play the corresponding note.
     * No-op if [pos] is out of range for the current tuning.
     */
    /** Per-instrument audio timbre. Cavaquinho = brighter, quicker decay. */
    private val timbre: app.guitar.audio.Timbre get() = when (instrument) {
        Instrument.Guitar     -> app.guitar.audio.Timbre.Guitar
        Instrument.Cavaquinho -> app.guitar.audio.Timbre.Cavaquinho
    }

    fun tapPosition(pos: FretPosition) {
        if (pos.stringIndex < 0 || pos.stringIndex >= liveTuning.stringCount) return
        selectedPosition = pos
        val note = Fretboard.noteAt(liveTuning, pos)
        audio.playNote(note.midi.value, durationMillis = ringSustainMs, timbre = timbre)
    }

    /** Tuner-specific: play a pluck at a specific MIDI note under the user's A4 ref,
     *  with the active instrument's timbre. */
    fun playReferencePitch(midi: Int) {
        val freq = (a4Hz.toDouble() * Math.pow(2.0, (midi - 69) / 12.0)).toFloat()
        audio.playFrequency(freq, durationMillis = ringSustainMs, timbre = timbre)
    }


    // ---------- Pick mode ----------

    fun togglePick(pos: FretPosition) {
        if (pos.stringIndex < 0 || pos.stringIndex >= liveTuning.stringCount) return
        // Picking a fret on a string un-mutes it — the two are mutually exclusive.
        if (pos.stringIndex in mutedStrings) mutedStrings = mutedStrings - pos.stringIndex
        pickedPositions = if (pos in pickedPositions) pickedPositions - pos else pickedPositions + pos
        activeChordSlot = -1   // hand-edited grip — no slot owns it anymore
    }

    /** Toggle a string's muted (X) state. Muting clears any picks on that string. */
    fun toggleMutedString(stringIdx: Int) {
        if (stringIdx < 0 || stringIdx >= liveTuning.stringCount) return
        mutedStrings = if (stringIdx in mutedStrings) {
            mutedStrings - stringIdx
        } else {
            pickedPositions = pickedPositions.filterNot { it.stringIndex == stringIdx }.toSet()
            mutedStrings + stringIdx
        }
        activeChordSlot = -1
    }

    fun clearPicked() {
        pickedPositions = emptySet()
        mutedStrings = emptySet()
        activeChordSlot = -1
    }

    // ---------- Play mode: sweep-to-strum + quick chord slots ----------

    /** Quick-chord slots shown in Play (strum) mode — chord symbols the user can
     *  apply to the board with one tap via [applyChordSlot]. Persisted. */
    var chordSlots by mutableStateOf(DEFAULT_CHORD_SLOTS)
        private set
    /** Index of the slot whose grip is currently on the board (highlights its chip);
     *  −1 once the grip is hand-edited or cleared. */
    var activeChordSlot by mutableStateOf(-1)
        private set

    init {
        // Restore persisted quick-chord slots once on startup (unset/invalid → defaults).
        scope.launch {
            repo.chordSlots.first()?.let { saved ->
                if (saved.size == DEFAULT_CHORD_SLOTS.size && saved.all { ChordLibrary.parse(it) != null }) {
                    chordSlots = saved
                }
            }
        }
    }

    /** Sweep-to-strum: pluck [stringIdx] with the current grip — the highest picked
     *  fret on that string, or the open string when nothing is picked (like a real
     *  guitar with a partial grip). Returns the fret that sounded, or null when the
     *  string is muted / out of range (silence). */
    fun pluckString(stringIdx: Int): Int? {
        if (stringIdx < 0 || stringIdx >= liveTuning.stringCount) return null
        if (stringIdx in mutedStrings) return null
        val fret = pickedPositions.filter { it.stringIndex == stringIdx }.maxOfOrNull { it.fret } ?: 0
        val note = Fretboard.noteAt(liveTuning, FretPosition(stringIdx, fret))
        audio.playNote(note.midi.value, durationMillis = ringSustainMs, timbre = timbre)
        return fret
    }

    /** Apply quick-chord slot [index]: set the chord's first voicing on the board as
     *  the picked grip (+ muted ✕ on unplayed strings), ready to strum. */
    fun applyChordSlot(index: Int) {
        val symbol = chordSlots.getOrNull(index) ?: return
        val (root, quality) = ChordLibrary.parse(symbol) ?: return
        val shape = loopShapeGen.shapesFor(root, quality, liveTuning, frets = DISPLAY_FRETS)
            .firstOrNull() ?: return
        pickedPositions = shape.frets
            .mapIndexedNotNull { s, f -> f?.let { FretPosition(s, it) } }
            .toSet()
        mutedStrings = shape.frets
            .mapIndexedNotNull { s, f -> if (f == null) s else null }
            .toSet()
        activeChordSlot = index
    }

    /** Reassign quick-chord slot [index] to [symbol] (must parse as a chord); persisted. */
    fun setChordSlot(index: Int, symbol: String) {
        val trimmed = symbol.trim()
        if (index !in chordSlots.indices) return
        if (ChordLibrary.parse(trimmed) == null) return
        chordSlots = chordSlots.toMutableList().also { it[index] = trimmed }
        if (activeChordSlot == index) activeChordSlot = -1
        scope.launch { repo.setChordSlots(chordSlots) }
    }

    /** Strum the current picked grip. [up] = up-strum (high string sounds first,
     *  high→low pitch); default is a down-strum (low→high). Muted strings excluded. */
    fun strumPicked(up: Boolean = false, arpeggio: Boolean = false) {
        if (pickedPositions.isEmpty()) return
        val ordered = pickedPositions
            .filter { it.stringIndex < liveTuning.stringCount && it.stringIndex !in mutedStrings }
            .sortedWith(compareBy({ it.stringIndex }, { it.fret }))
            .let { if (up) it.asReversed() else it }
        val midis = ordered.map { Fretboard.noteAt(liveTuning, it).midi.value }
        if (midis.isNotEmpty()) {
            audio.playChord(
                midis,
                strumDelayMillis = if (arpeggio) (strumMs * 4).coerceAtLeast(100) else strumMs,
                sustainMillis = ringSustainMs,
                timbre = timbre,
            )
        }
    }

    fun toggleLeftHanded(value: Boolean) {
        leftHanded = value
        scope.launch { repo.setLeftHanded(value) }
    }

    fun toggleAppearanceExpanded(value: Boolean) {
        appearanceExpanded = value
        scope.launch { repo.setAppearanceExpanded(value) }
    }

    fun setHaptics(value: Boolean) {
        hapticsEnabled = value
        scope.launch { repo.setHaptics(value) }
    }

    @JvmName("applyReduceMotion")
    fun setReduceMotion(value: Boolean) {
        reduceMotion = value
        scope.launch { repo.setReduceMotion(value) }
    }

    // ---------- Sheet / display-mode interactions ----------

    fun openSheet(sheet: Sheet) {
        currentSheet = sheet
        lastSheet = sheet
        when (sheet) {
            // Fretboard tool: keep whatever neck mode was last shown. Deliberately does
            // NOT auto-light anything — the board opens empty until the user picks a
            // chord/scale (and "Clear board" returns it to empty).
            Sheet.Fretboard -> {}
            Sheet.Options -> {} // tunings/options doesn't change what's lit
            Sheet.Loop -> {}    // loop sheet plays its own audio; fretboard view unchanged
            Sheet.Tuner -> {}   // tuner reads the mic; fretboard view unchanged
            Sheet.EarTraining -> {} // ear training plays its own audio
            Sheet.SambaLooper -> {} // drum machine plays its own audio
            Sheet.Decompose -> {}   // chord-decomposition reference; plays its own audio
            Sheet.CavaqProgressions -> {} // cavaquinho progressions; plays its own audio
            Sheet.ScalesTriads -> {} // guitar CAGED trainer; plays its own audio
            Sheet.RhythmUnits -> {} // rhythmic-units trainer; plays its own click loop
            Sheet.Metronome -> {}   // metronome; plays its own click loop
            Sheet.Theory -> {}      // static reference sheets; no audio
            Sheet.Songs -> {}       // chord sheets are read-only; no audio
        }
    }

    fun reopenLastSheet() {
        lastSheet?.let { openSheet(it) }
    }

    fun closeSheet() { currentSheet = null }

    fun resetChordPosition() { chordPositionIndex = 0 }
    fun resetScalePosition() { scalePositionIndex = 0 }

    fun stepChordPosition(delta: Int, count: Int) {
        if (count <= 0) return
        chordPositionIndex = ((chordPositionIndex + delta) % count + count) % count
    }
    fun stepScalePosition(delta: Int, count: Int) {
        if (count <= 0) return
        scalePositionIndex = ((scalePositionIndex + delta) % count + count) % count
    }

    // ---------- Loop transport ----------

    /** Replace one slot in the progression. */
    fun setLoopSlot(barIdx: Int, slotIdx: Int, slot: LoopSlot) {
        if (barIdx !in loopProgression.indices) return
        val bar = loopProgression[barIdx]
        if (slotIdx !in bar.indices) return
        loopProgression = loopProgression.toMutableList().also { bars ->
            bars[barIdx] = bar.toMutableList().also { it[slotIdx] = slot }
        }
    }

    /** #2: Replace the loop with the chords currently shown in the ear-training
     *  Progression trainer (one chord per bar), normalize voicings, and jump to the
     *  Looper so the user can keep working with them there. */
    fun loadProgressionIntoLoop(chordSymbols: List<String>) {
        val symbols = chordSymbols.filter { it.isNotBlank() }
        if (symbols.isEmpty()) return
        loopProgression = symbols.map { listOf(LoopSlot(it)) }
        loopCurrentBar = 0
        loopCurrentSlot = 0
        loopBuildCursor = 0
        normalizeLoopVoicings()
        openSheet(Sheet.Loop)
    }

    /** Update only the chord-symbol field of a slot, then re-normalize the whole
     *  progression so voice-leading flows naturally into and out of the change. */
    fun setLoopSlotChord(barIdx: Int, slotIdx: Int, chordSymbol: String?) {
        val current = loopProgression.getOrNull(barIdx)?.getOrNull(slotIdx) ?: return
        val cleaned = chordSymbol?.ifBlank { null }
        if (cleaned == current.chordSymbol) return
        setLoopSlot(barIdx, slotIdx, current.copy(chordSymbol = cleaned, voicingIndex = 0))
        // Re-normalize so the new chord and its neighbors get min-movement voicings.
        normalizeLoopVoicings()
    }

    /** Tracks whether we've already normalized the initial progression's voicings to the
     *  E-shape default for the active tuning/voicing style. */
    var loopNormalized by mutableStateOf(false)

    /**
     * Pick a voicing for every slot in the progression so the sequence flows
     * smoothly: first chord prefers the E-shape (most common movable barre); the
     * rest are chosen together for the least total finger movement around the loop
     * ([app.guitar.theory.VoiceLeading.bestPath], Viterbi, wrap-around included).
     *
     * Idempotent: re-running is safe — the chosen voicings only depend on the
     * chord-symbol sequence, the current tuning, and the current voicing style.
     */
    fun normalizeLoopVoicings() {
        // Flatten the chord slots, solve the whole loop, then write the picks back.
        val where = ArrayList<Pair<Int, Int>>()
        val syms = ArrayList<String>()
        val cands = ArrayList<List<app.guitar.theory.ChordShape>>()
        loopProgression.forEachIndexed { b, bar ->
            bar.forEachIndexed { s, slot ->
                val sym = slot.chordSymbol ?: return@forEachIndexed // sustain / empty
                val (root, q) = ChordLibrary.parse(sym) ?: return@forEachIndexed
                val shapes = loopShapeGen.shapesFor(root, q, liveTuning, frets = DISPLAY_FRETS)
                if (shapes.isEmpty()) return@forEachIndexed
                where.add(b to s); syms.add(sym); cands.add(shapes)
            }
        }
        val first = cands.firstOrNull()
        val eIdx = first?.indexOfFirst { it.cagedShape == CagedShape.E }?.takeIf { it >= 0 } ?: 0
        val pick = app.guitar.theory.VoiceLeading.bestPath(cands, loop = true, fixedFirst = eIdx, keys = syms)
        val newBars = loopProgression.map { it.toMutableList() }
        where.forEachIndexed { k, (b, s) ->
            newBars[b][s] = newBars[b][s].copy(voicingIndex = pick[k] ?: 0)
        }
        loopProgression = newBars
        loopNormalized = true
    }

    /** Change how many slots make up a bar (1 = whole, 2 = half, 4 = quarter). Preserves existing chords. */
    @JvmName("applySlotsPerBar")
    fun setSlotsPerBar(n: Int) {
        val clamped = n.coerceIn(1, 4)
        if (clamped == slotsPerBar) return
        loopProgression = loopProgression.map { bar ->
            // Stretch or compress: keep slot 0; fill the rest with sustain (chord=null) so we don't
            // accidentally duplicate the same chord on every beat.
            val first = bar.firstOrNull() ?: LoopSlot()
            buildList {
                add(first)
                repeat(clamped - 1) { add(LoopSlot()) }
            }
        }
        slotsPerBar = clamped
    }

    fun setBarCount(count: Int) {
        val clamped = count.coerceIn(1, 16)
        val empty = List(slotsPerBar) { LoopSlot() }
        loopProgression = (0 until clamped).map { loopProgression.getOrNull(it) ?: empty }
    }

    /** First playable chord shape in the progression, or null if the loop is empty.
     *  Used to light the neck immediately when "Watch on neck" is pressed, without
     *  waiting for the playback coroutine to reach the first sounding slot. */
    private fun firstLoopShape(): app.guitar.theory.ChordShape? {
        for (bar in loopProgression) {
            for (slot in bar) {
                val parsed = slot.chordSymbol?.let { ChordLibrary.parse(it) } ?: continue
                val (root, q) = parsed
                val shapes = loopShapeGen.shapesFor(root, q, liveTuning, frets = DISPLAY_FRETS)
                if (shapes.isEmpty()) continue
                return shapes.getOrNull(slot.voicingIndex) ?: shapes.first()
            }
        }
        return null
    }

    /** True when the progression has at least one chord to play. */
    val loopHasChords: Boolean
        get() = loopProgression.any { bar -> bar.any { it.chordSymbol != null } }

    fun startLoop() {
        if (isLooping) return
        isLooping = true
        // Seed the neck with the first chord's shape so "Watch on neck" shows notes
        // the instant the user navigates, instead of a blank neck until the first slot.
        loopPlayingShape = firstLoopShape() ?: loopPlayingShape
        loopJob = scope.launch {
            // Absolute onset clock (fractional ms): each slot is scheduled at
            // `nextOnsetMs`, so per-slot work never accumulates as drift.
            var nextOnsetMs = System.nanoTime() / 1e6
            while (isLooping) {
                for (barIdx in loopProgression.indices) {
                    if (!isLooping) break
                    // The progression may shrink mid-pass (bar removed, shorter one loaded).
                    val bar = loopProgression.getOrNull(barIdx) ?: break
                    loopCurrentBar = barIdx
                    nextOnsetMs = playBar(bar, nextOnsetMs)
                }
            }
        }
    }

    fun stopLoop() {
        isLooping = false
        loopJob?.cancel()
        loopJob = null
        loopPlayingShape = null
        audio.stop()
    }

    /** Shapes cached per (symbol, tuning, style, span) so a slot doesn't re-run the
     *  shape generator on every pass. */
    private data class LoopShapeKey(
        val symbol: String, val tuning: Tuning, val style: VoicingStyle, val span: Int,
    )
    private val loopShapeCache = HashMap<LoopShapeKey, List<ChordShape>>()

    private fun loopSlotShape(slot: LoopSlot): ChordShape? {
        val symbol = slot.chordSymbol ?: return null
        val key = LoopShapeKey(symbol, liveTuning, voicingStyle, instrument.maxFretSpan)
        if (loopShapeCache.size > 256) loopShapeCache.clear()
        val shapes = loopShapeCache.getOrPut(key) {
            val parsed = ChordLibrary.parse(symbol)
            if (parsed == null) emptyList()
            else loopShapeGen.shapesFor(parsed.first, parsed.second, liveTuning, frets = DISPLAY_FRETS)
        }
        return shapes.getOrNull(slot.voicingIndex) ?: shapes.firstOrNull()
    }

    /** Plays one bar whose first slot is due at [startOnsetMs] (System.nanoTime ms);
     *  returns the onset of the slot after the bar. */
    private suspend fun playBar(bar: List<LoopSlot>, startOnsetMs: Double): Double {
        var nextOnsetMs = startOnsetMs
        for (slotIdx in bar.indices) {
            if (!isLooping) return nextOnsetMs
            // Each slot is one (whole bar / slotsPerBar) division; read live so tempo edits apply.
            val slotMs = 240_000.0 / bpm.coerceAtLeast(10) / bar.size.coerceAtLeast(1)
            // Fell far behind (e.g. app paused): resync instead of firing a burst.
            val now = System.nanoTime() / 1e6
            if (now - nextOnsetMs > slotMs) nextOnsetMs = now
            val wait = nextOnsetMs - now
            if (wait > 0) delay(wait.roundToLong())
            if (!isLooping) return nextOnsetMs
            loopCurrentSlot = slotIdx
            val slot = bar[slotIdx]
            if (slot.strum != StrumPattern.Sustain) {
                val shape = loopSlotShape(slot)
                if (shape != null) {
                    loopPlayingShape = shape
                    val midis = shape.midis
                    val ordered = if (slot.strum == StrumPattern.Up) midis.asReversed() else midis
                    val strumDelay = when (slot.strum) {
                        StrumPattern.Down -> strumMs
                        StrumPattern.Up -> strumMs
                        StrumPattern.Arpeggio -> (strumMs * 4).coerceAtLeast(100)
                        StrumPattern.Sustain -> 0
                    }
                    // Damp the previous slot's chord before striking this one: a sampled
                    // instrument ignores `sustainMillis` and would ring straight through.
                    // Only struck slots get here — a Sustain slot deliberately lets the
                    // chord before it ring on.
                    audio.chokeChords()
                    audio.playChord(ordered, strumDelayMillis = strumDelay,
                        sustainMillis = (slotMs * 0.9).roundToInt().coerceAtLeast(150),
                        timbre = timbre)
                }
            }
            nextOnsetMs += slotMs
        }
        return nextOnsetMs
    }

    // ---------- Saved session: last screen + every screen's choices (Session.kt) ----------

    /** Parts saved last time, by key. Read once, synchronously, at launch (one small
     *  DataStore string) so every holder restores itself the moment it is created. */
    private val savedSession: MutableMap<String, String> by lazy { kotlinx.coroutines.runBlocking {
        val m = Kv.decodeParts(repo.appSession.first()).toMutableMap()
        // Ear settings were saved on their own before v2.105.0: carry them over once.
        if ("ear" !in m) repo.earSettings.first().takeIf { it.isNotEmpty() }?.let { m["ear"] = it }
        m
    } }
    private val sessionParts by lazy { androidx.compose.runtime.mutableStateListOf<SessionPart>() }

    /** Make [export]/[import] a saved part: restore it now, keep it saved from here on. */
    private fun registerSession(key: String, export: () -> String, import: (String) -> Unit) {
        val part = SessionPart(key, export, import)   // captures the defaults first
        savedSession[key]?.let { runCatching { import(it) } }
        sessionParts.add(part)
    }

    /** Settings → Data → "Reset saved state": every screen back to how a fresh launch
     *  shows it. Statistics, drill lists, misses, saved beats and the older prefs stay. */
    fun resetSavedSession() {
        savedSession.clear()
        for (p in sessionParts.toList()) runCatching { p.import(p.defaults) }
        scope.launch { repo.setAppSession(""); repo.setEarSettings("") }
    }

    // ---------- Settings → Data → Export / Import (review E7) ----------

    /** Every piece of user data as one chorect-user-data JSON file (UserDataBundle). */
    suspend fun exportUserDataJson(): String =
        app.guitar.theory.UserDataBundle.encode(
            repo.exportUserData(java.time.Instant.now().toString(), "android ${BuildConfig.VERSION_NAME}"))

    /** Result of an import: the message to show, and whether the app must restart to
     *  pick up settings / mixer levels (AppState reads those once, at launch). */
    data class ImportResult(val message: String, val ok: Boolean, val needsRestart: Boolean)

    /** MERGE a data file into storage (never wipes anything); see SettingsRepository.importUserData. */
    suspend fun importUserDataJson(text: String): ImportResult =
        when (val r = app.guitar.theory.UserDataBundle.decode(text)) {
            is app.guitar.theory.UserDataBundle.Decoded.Error -> ImportResult(r.message, ok = false, needsRestart = false)
            is app.guitar.theory.UserDataBundle.Decoded.Ok -> {
                repo.importUserData(r.data)
                ImportResult(app.guitar.theory.UserDataBundle.summary(r.data), ok = true,
                    needsRestart = r.data.settings.isNotEmpty() || r.data.drumVolumes.isNotEmpty())
            }
        }

    private fun encodeLoop(p: List<List<LoopSlot>>): String =
        p.joinToString("|") { bar -> bar.joinToString(";") { "${it.chordSymbol ?: ""},${it.voicingIndex},${it.strum.name}" } }

    private fun decodeLoop(raw: String): List<List<LoopSlot>>? = runCatching {
        raw.split("|").map { bar ->
            bar.split(";").map { sl ->
                val f = sl.split(",")
                LoopSlot(f[0].ifEmpty { null }, f[1].toInt(), StrumPattern.valueOf(f[2]))
            }
        }
    }.getOrNull()?.takeIf { it.isNotEmpty() && it.all { b -> b.isNotEmpty() } }

    private fun exportAppSession(): String = Kv.encode(mapOf(
        // Settings is a detour, not a place to land: save the screen behind it.
        "sheet" to ((if (currentSheet == Sheet.Options) lastSheet else currentSheet)?.name ?: ""),
        "chord" to chordInput, "scaleRoot" to scaleRoot, "scaleType" to scaleType,
        "highlight" to highlight.name, "display" to displayMode.name,
        "chordView" to chordView.name, "scaleView" to scaleView.name,
        "chordPos" to "$chordPositionIndex", "scalePos" to "$scalePositionIndex",
        "loopBpm" to "$bpm", "slots" to "$slotsPerBar", "loop" to encodeLoop(loopProgression),
        "buildKey" to "${loopBuildKey.value}", "buildMode" to loopBuildMode.name, "buildLevel" to loopBuildLevel.name,
    ))

    private fun importAppSession(raw: String) {
        val m = Kv.decode(raw)
        m["sheet"]?.let { v -> currentSheet = if (v.isEmpty()) null else Kv.enumOf(v, Sheet.values()) ?: currentSheet }
        m["chord"]?.let { chordInput = it }
        m["scaleRoot"]?.let { scaleRoot = it }
        m["scaleType"]?.let { scaleType = it }
        Kv.enumOf(m["highlight"], Highlight.values())?.let { highlight = it }
        Kv.enumOf(m["display"], DisplayMode.values())?.let { displayMode = it }
        Kv.enumOf(m["chordView"], ChordScaleView.values())?.let { chordView = it }
        Kv.enumOf(m["scaleView"], ChordScaleView.values())?.let { scaleView = it }
        m["chordPos"]?.toIntOrNull()?.let { chordPositionIndex = it }
        m["scalePos"]?.toIntOrNull()?.let { scalePositionIndex = it }
        m["loopBpm"]?.toIntOrNull()?.let { bpm = it }
        m["slots"]?.toIntOrNull()?.let { slotsPerBar = it }
        m["loop"]?.let { decodeLoop(it) }?.let { loopProgression = it }
        m["buildKey"]?.toIntOrNull()?.let { loopBuildKey = PitchClass.of(it) }
        Kv.enumOf(m["buildMode"], TrainingMode.values())?.let { loopBuildMode = it }
        Kv.enumOf(m["buildLevel"], ChordTypeLevel.values())?.let { loopBuildLevel = it }
    }

    init {
        registerSession("app", ::exportAppSession, ::importAppSession)
        registerTransport({ isLooping }, ::stopLoop)
        // Save on every change (debounced), keeping parts whose screen was not opened yet.
        scope.launch {
            androidx.compose.runtime.snapshotFlow {
                val all = LinkedHashMap(savedSession)
                for (p in sessionParts) all[p.key] = p.export()
                Kv.encodeParts(all)
            }.distinctUntilChanged().drop(1).collectLatest { delay(500); repo.setAppSession(it) }
        }
    }
}
