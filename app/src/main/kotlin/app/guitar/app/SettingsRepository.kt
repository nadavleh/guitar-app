package app.guitar.app

import app.guitar.theory.IntervalMiss
import app.guitar.theory.IntervalMisses
import android.content.Context
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.floatPreferencesKey
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import app.guitar.theory.Tuning
import app.guitar.theory.TuningCodec
import androidx.datastore.preferences.core.Preferences
import app.guitar.theory.PersistedEntries
import app.guitar.theory.UserDataBundle
import androidx.datastore.preferences.core.MutablePreferences
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map

private val Context.tuningDataStore by preferencesDataStore(name = "guitar_prefs")

/**
 * One progression-challenge result for the high-score table.
 *
 * @param score        bars answered correctly (0..[total])
 * @param total        maximum possible bars (challengeTotal × 4)
 * @param durationMs   wall-clock time taken to finish the challenge
 * @param dateMillis   epoch ms when the challenge finished
 */
data class ChallengeScore(
    val score: Int,
    val total: Int,
    val durationMs: Long,
    val dateMillis: Long,
    /** Which trainer produced this result ("progression", "inversions", "augdim",
     *  "flavor", "intervals", "note2chord"). Legacy rows decode as "progression". */
    val kind: String = "progression",
)

/** Ranking: higher score first; ties broken by the faster (smaller) completion time. */
val CHALLENGE_SCORE_ORDER: Comparator<ChallengeScore> =
    compareByDescending<ChallengeScore> { it.score }.thenBy { it.durationMs }

class SettingsRepository(private val context: Context) {
    /** One flow per preference that re-emits (and re-decodes) only when ITS value
     *  changes. Any DataStore write re-emits the whole `data`, so a plain
     *  `data.map { decode(it[key]) }` re-parsed every saved beat, score and preset on
     *  every unrelated write, e.g. each mixer-slider tick (review E4). */
    private fun <K, T> pref(key: Preferences.Key<K>, decode: (K?) -> T): Flow<T> =
        context.tuningDataStore.data.map { it[key] }.distinctUntilChanged().map { decode(it) }

    private val keyCustom = stringPreferencesKey("custom_tunings")
    private val keySelected = stringPreferencesKey("selected_tuning")
    private val keyLeftHanded = booleanPreferencesKey("left_handed")
    private val keyAppearanceExpanded = booleanPreferencesKey("settings_appearance_expanded")
    private val keyHaptics = booleanPreferencesKey("haptics")
    private val keyReduceMotion = booleanPreferencesKey("reduce_motion")

    /** Custom tunings. An entry this build cannot decode is skipped here (not the
     *  whole map), and kept verbatim in storage by [saveTuning]/[deleteTuning] (E6). */
    val customTunings: Flow<Map<String, Tuning>> =
        pref(keyCustom) { raw ->
            PersistedEntries.decodeLenient(raw ?: "", TUNING_SEP) { TuningCodec.decodeNamed(it) }
        }

    val selectedTuningName: Flow<String> =
        pref(keySelected) { it ?: "Standard" }

    suspend fun saveTuning(name: String, tuning: Tuning) {
        val entry = TuningCodec.encodeNamed(name, tuning)
        // Edit the raw entries, never a decoded map: an undecodable tuning is kept as is,
        // and a decode failure can no longer replace the whole map with empty (E6).
        context.tuningDataStore.edit { prefs ->
            prefs[keyCustom] = PersistedEntries.upsert(prefs[keyCustom] ?: "", TUNING_SEP, TUNING_DELIM, name, entry)
        }
    }

    suspend fun deleteTuning(name: String) {
        context.tuningDataStore.edit { prefs ->
            prefs[keyCustom] = PersistedEntries.remove(prefs[keyCustom] ?: "", TUNING_SEP, TUNING_DELIM, name)
        }
    }

    suspend fun setSelected(name: String) {
        context.tuningDataStore.edit { prefs ->
            prefs[keySelected] = name
        }
    }

    val leftHanded: Flow<Boolean> =
        pref(keyLeftHanded) { it ?: false }

    suspend fun setLeftHanded(value: Boolean) {
        context.tuningDataStore.edit { prefs ->
            prefs[keyLeftHanded] = value
        }
    }

    /** Whether Settings' "Look & tabs" fold is open. Persisted (not just remembered
     *  for the session) so the fold stays however it was left across app restarts. */
    val appearanceExpanded: Flow<Boolean> =
        pref(keyAppearanceExpanded) { it ?: false }

    suspend fun setAppearanceExpanded(value: Boolean) {
        context.tuningDataStore.edit { prefs ->
            prefs[keyAppearanceExpanded] = value
        }
    }

    /** Lyrics the owner pasted for a song sheet (key "artist|title"). Device-only: never
     *  exported, never in the repo — the cavaquinho Progressions sheet reads them. */
    private fun sheetLyricsKey(song: String) = stringPreferencesKey("sheet_lyrics:$song")

    suspend fun sheetLyrics(song: String): String = pref(sheetLyricsKey(song)) { it ?: "" }.first()

    suspend fun setSheetLyrics(song: String, text: String) {
        context.tuningDataStore.edit { prefs -> prefs[sheetLyricsKey(song)] = text }
    }

    /** Settings > Look & tabs > "Haptics" (GUI_DESIGN.md §5.1). On by default. */
    val haptics: Flow<Boolean> = pref(keyHaptics) { it ?: true }

    suspend fun setHaptics(value: Boolean) {
        context.tuningDataStore.edit { prefs -> prefs[keyHaptics] = value }
    }

    /** Settings > Look & tabs > "Reduce motion" (GUI_DESIGN.md §5.2). Off by default; the OS
     *  "Remove animations" setting turns motion off as well. */
    val reduceMotion: Flow<Boolean> = pref(keyReduceMotion) { it ?: false }

    suspend fun setReduceMotion(value: Boolean) {
        context.tuningDataStore.edit { prefs -> prefs[keyReduceMotion] = value }
    }

    /** Legacy pre-Signal boolean theme pref — no longer read/written directly
     *  (superseded by [keyThemeMode]); kept only as [themeMode]'s migration
     *  fallback for installs from before that pref existed. */
    private val keyDarkTheme = booleanPreferencesKey("dark_theme")

    private val keyThemeMode = stringPreferencesKey("theme_mode")

    /** UI theme mode: "dark" / "light" / "auto" (Settings → Personalize). Migration-
     *  safe: if `theme_mode` was never written (installs from before this pref
     *  existed), fall back to the old [keyDarkTheme] boolean mapped onto "dark"/
     *  "light" rather than defaulting blindly to dark. */
    val themeMode: Flow<String> =
        context.tuningDataStore.data.map { prefs ->
            // Never-configured installs default to LIGHT (user decision, v2.1.0);
            // pre-theme_mode installs keep whatever dark_theme they had chosen.
            prefs[keyThemeMode] ?: prefs[keyDarkTheme]?.let { if (it) "dark" else "light" } ?: "light"
        }.distinctUntilChanged()

    suspend fun setThemeMode(value: String) {
        context.tuningDataStore.edit { prefs -> prefs[keyThemeMode] = value }
    }

    private val keyVoicingShell = booleanPreferencesKey("voicing_shell")

    val voicingShell: Flow<Boolean> =
        pref(keyVoicingShell) { it ?: false }

    suspend fun setVoicingShell(value: Boolean) {
        context.tuningDataStore.edit { prefs ->
            prefs[keyVoicingShell] = value
        }
    }

    private val keyLabelMode = stringPreferencesKey("label_mode")

    val labelMode: Flow<String> =
        pref(keyLabelMode) { it ?: "Intervals" }

    suspend fun setLabelMode(value: String) {
        context.tuningDataStore.edit { prefs ->
            prefs[keyLabelMode] = value
        }
    }

    private val keyA4 = floatPreferencesKey("a4_hz")

    /** Reference A4 frequency in Hz (default 440). Range 435..445 in UI. */
    val a4Hz: Flow<Float> =
        pref(keyA4) { it ?: 440f }

    suspend fun setA4Hz(value: Float) {
        context.tuningDataStore.edit { prefs ->
            prefs[keyA4] = value
        }
    }

    private val keyRingSustain = intPreferencesKey("ring_sustain_ms")

    // Melodic-instrument output level, per instrument (guitar and cavaquinho are voiced and
    // mixed differently, so one shared slider would be wrong). Stored 0..100.
    private val keyGuitarVolume = intPreferencesKey("guitar_volume_pct")
    private val keyCavaquinhoVolume = intPreferencesKey("cavaquinho_volume_pct")

    /** Ring sustain in milliseconds (default 1500 = 1.5 s). */
    val ringSustainMs: Flow<Int> =
        pref(keyRingSustain) { it ?: 1500 }

    suspend fun setRingSustainMs(value: Int) {
        context.tuningDataStore.edit { prefs ->
            prefs[keyRingSustain] = value
        }
    }

    val guitarVolumePct: Flow<Int> =
        pref(keyGuitarVolume) { it ?: 100 }

    suspend fun setGuitarVolumePct(value: Int) {
        context.tuningDataStore.edit { prefs -> prefs[keyGuitarVolume] = value }
    }

    val cavaquinhoVolumePct: Flow<Int> =
        pref(keyCavaquinhoVolume) { it ?: 100 }

    suspend fun setCavaquinhoVolumePct(value: Int) {
        context.tuningDataStore.edit { prefs -> prefs[keyCavaquinhoVolume] = value }
    }

    private val keyStrumMs = intPreferencesKey("strum_ms")

    /** Strum/arpeggio spread in ms between consecutive chord notes (default 30). */
    val strumMs: Flow<Int> =
        pref(keyStrumMs) { it ?: 30 }

    suspend fun setStrumMs(value: Int) {
        context.tuningDataStore.edit { prefs ->
            prefs[keyStrumMs] = value
        }
    }

    private val keyChordSlots = stringPreferencesKey("chord_slots")

    /** Play-mode quick-chord slots, comma-joined chord symbols; null when never set
     *  (caller falls back to the built-in defaults). */
    val chordSlots: Flow<List<String>?> =
        pref(keyChordSlots) { raw -> raw?.split(",")?.map { it.trim() } }

    suspend fun setChordSlots(slots: List<String>) {
        context.tuningDataStore.edit { prefs ->
            prefs[keyChordSlots] = slots.joinToString(",")
        }
    }

    private val keyTapOnTouchDown = booleanPreferencesKey("tap_on_touch_down")

    /** Whether tapping the fretboard plays on touch-down (true) or tap-release
     *  (false, default — lets horizontal swipes scroll without sounding a note). */
    val tapOnTouchDown: Flow<Boolean> =
        pref(keyTapOnTouchDown) { it ?: true }

    suspend fun setTapOnTouchDown(value: Boolean) {
        context.tuningDataStore.edit { prefs -> prefs[keyTapOnTouchDown] = value }
    }

    private val keyInstrument = stringPreferencesKey("instrument")

    /** Selected instrument (Guitar / Cavaquinho). Default Guitar. */
    val instrument: Flow<String> =
        pref(keyInstrument) { it ?: app.guitar.theory.Instrument.Guitar.name }

    suspend fun setInstrument(value: String) {
        context.tuningDataStore.edit { prefs -> prefs[keyInstrument] = value }
    }

    private val keyGuitarSound = stringPreferencesKey("guitar_sound")

    /** Selected guitar voice/timbre (GuitarSound enum name). Default "Synth". */
    val guitarSound: Flow<String> =
        pref(keyGuitarSound) { it ?: "Synth" }

    suspend fun setGuitarSound(value: String) {
        context.tuningDataStore.edit { prefs -> prefs[keyGuitarSound] = value }
    }

    private val keyGuitarEq = stringPreferencesKey("guitar_eq")

    /** Encoded per-sound EQ ("Name,bass,mid,treble;..."). Empty = use code defaults. */
    val guitarEq: Flow<String> =
        pref(keyGuitarEq) { it ?: "" }

    suspend fun setGuitarEq(value: String) {
        context.tuningDataStore.edit { prefs -> prefs[keyGuitarEq] = value }
    }

    private val keyAccent = stringPreferencesKey("accent")

    /** Selected ACT accent (Accent enum name). Default "Coral". */
    val accent: Flow<String> =
        pref(keyAccent) { it ?: Accent.Coral.name }

    suspend fun setAccent(value: String) {
        context.tuningDataStore.edit { prefs -> prefs[keyAccent] = value }
    }

    private val keyTabOrder = stringPreferencesKey("tab_order")

    /** Configured bottom-tab set + order, comma-joined (e.g. "Neck,Ear,Rhythm,Tuner").
     *  "More" is fixed and not part of this list. Consumed by the Signal tab bar (M3). */
    val tabOrder: Flow<String> =
        pref(keyTabOrder) { it ?: "Neck,Ear,Rhythm,Tuner" }

    suspend fun setTabOrder(value: String) {
        context.tuningDataStore.edit { prefs -> prefs[keyTabOrder] = value }
    }

    private val keyGuitarReverb = stringPreferencesKey("guitar_reverb")

    /** Encoded per-sound reverb amount ("Name,amount;..."). Empty = use code defaults. */
    val guitarReverb: Flow<String> =
        pref(keyGuitarReverb) { it ?: "" }

    suspend fun setGuitarReverb(value: String) {
        context.tuningDataStore.edit { prefs -> prefs[keyGuitarReverb] = value }
    }

    // ---------- Progression-challenge high scores ----------

    private val keyChallengeScores = stringPreferencesKey("challenge_scores")
    private val maxScoresKept = 10

    /** Top progression-challenge results, best first (score desc, time asc). */
    val challengeScores: Flow<List<ChallengeScore>> =
        pref(keyChallengeScores) { decodeScores(it ?: "") }

    /** Insert a result; keep the top [maxScoresKept] PER KIND by [CHALLENGE_SCORE_ORDER]. */
    suspend fun addChallengeScore(entry: ChallengeScore) {
        context.tuningDataStore.edit { prefs ->
            val current = decodeScores(prefs[keyChallengeScores] ?: "")
            val updated = (current + entry)
                .groupBy { it.kind }
                .flatMap { (_, rows) -> rows.sortedWith(CHALLENGE_SCORE_ORDER).take(maxScoresKept) }
            prefs[keyChallengeScores] = encodeScores(updated)
        }
    }

    /** Delete every recorded challenge result. */
    suspend fun clearChallengeScores() {
        context.tuningDataStore.edit { prefs -> prefs[keyChallengeScores] = "" }
    }

    /** Delete every result of one [kind]. */
    suspend fun clearChallengeScoresOfKind(kind: String) {
        context.tuningDataStore.edit { prefs ->
            val kept = decodeScores(prefs[keyChallengeScores] ?: "").filter { it.kind != kind }
            prefs[keyChallengeScores] = encodeScores(kept)
        }
    }

    /** Delete one result matching [entry] on all fields (removes a single row). */
    suspend fun deleteChallengeScore(entry: ChallengeScore) {
        context.tuningDataStore.edit { prefs ->
            val current = decodeScores(prefs[keyChallengeScores] ?: "")
            var removed = false
            val kept = current.filter {
                if (!removed && it == entry) { removed = true; false } else true
            }
            prefs[keyChallengeScores] = encodeScores(kept)
        }
    }

    /** Serialize as "score,total,durationMs,dateMillis,kind" rows joined by ';'
     *  (kind added later — 4-field legacy rows decode as "progression"). */
    private fun encodeScores(list: List<ChallengeScore>): String =
        list.joinToString(";") { "${it.score},${it.total},${it.durationMs},${it.dateMillis},${it.kind}" }

    private fun decodeScores(raw: String): List<ChallengeScore> =
        raw.split(";").mapNotNull { row ->
            val p = row.split(",")
            if (p.size !in 4..5) return@mapNotNull null
            val s = p[0].toIntOrNull() ?: return@mapNotNull null
            val t = p[1].toIntOrNull() ?: return@mapNotNull null
            val d = p[2].toLongOrNull() ?: return@mapNotNull null
            val dt = p[3].toLongOrNull() ?: return@mapNotNull null
            ChallengeScore(s, t, d, dt, p.getOrNull(4) ?: "progression")
        }.sortedWith(CHALLENGE_SCORE_ORDER)

    // ---------- Interval challenge misses ----------

    private val keyIntervalMisses = stringPreferencesKey("interval_misses")

    /** Every saved interval-challenge miss, oldest first (newest [IntervalMisses.MAX_KEPT]). */
    val intervalMisses: Flow<List<IntervalMiss>> =
        pref(keyIntervalMisses) { IntervalMisses.decode(it ?: "") }

    suspend fun recordIntervalMiss(m: IntervalMiss) {
        context.tuningDataStore.edit { prefs ->
            prefs[keyIntervalMisses] = IntervalMisses.encode(
                IntervalMisses.append(IntervalMisses.decode(prefs[keyIntervalMisses] ?: ""), m))
        }
    }
    suspend fun clearIntervalMisses() {
        context.tuningDataStore.edit { prefs -> prefs.remove(keyIntervalMisses) }
    }

    // ---------- Wrong progression bars (the trouble drill's evidence) ----------

    private val keyBarConfusions = stringPreferencesKey("bar_confusions")

    /** Every saved wrong progression bar, oldest first (newest [app.guitar.theory.TroubleDrill.MAX_KEPT]). */
    val barConfusions: Flow<List<app.guitar.theory.BarConfusion>> =
        pref(keyBarConfusions) { app.guitar.theory.TroubleDrill.decode(it ?: "") }

    suspend fun recordBarConfusions(list: List<app.guitar.theory.BarConfusion>) {
        context.tuningDataStore.edit { prefs ->
            var all = app.guitar.theory.TroubleDrill.decode(prefs[keyBarConfusions] ?: "")
            for (c in list) all = app.guitar.theory.TroubleDrill.append(all, c)
            prefs[keyBarConfusions] = app.guitar.theory.TroubleDrill.encode(all)
        }
    }
    suspend fun clearBarConfusions() {
        context.tuningDataStore.edit { prefs -> prefs.remove(keyBarConfusions) }
    }

    // ---------- Progression mistake-drill counts ----------

    private val keyProgMistakes = stringPreferencesKey("progression_mistakes")

    /** progressionKey → number of times the user missed it in a Progression Challenge. */
    val progressionMistakes: Flow<Map<String, Int>> =
        pref(keyProgMistakes) { decodeMistakes(it ?: "") }

    suspend fun recordProgressionMistake(key: String) {
        if (key.isEmpty() || key.any { it in "=;" }) return
        context.tuningDataStore.edit { prefs ->
            val m = decodeMistakes(prefs[keyProgMistakes] ?: "").toMutableMap()
            m[key] = (m[key] ?: 0) + 1
            prefs[keyProgMistakes] = encodeMistakes(m)
        }
    }
    suspend fun clearProgressionMistake(key: String) {
        context.tuningDataStore.edit { prefs ->
            val m = decodeMistakes(prefs[keyProgMistakes] ?: "").toMutableMap()
            m.remove(key)
            prefs[keyProgMistakes] = encodeMistakes(m)
            // The saved take goes with the count — an untracked progression has nothing to replay.
            val t = decodeTakes(prefs[keyProgMistakeTakes] ?: "").toMutableMap()
            t.remove(key)
            prefs[keyProgMistakeTakes] = encodeTakes(t)
        }
    }
    suspend fun clearProgressionMistakes() {
        context.tuningDataStore.edit { prefs ->
            prefs[keyProgMistakes] = ""
            prefs[keyProgMistakeTakes] = ""
        }
    }

    // ---------- Ear-training settings (EarTrainingState.exportSettings) ----------

    private val keyEarSettings = stringPreferencesKey("ear_settings")
    /** The last ear-training settings, "key=value" lines; "" before anything was saved. */
    private val keyAppSession = stringPreferencesKey("app_session")
    /** Every saved session part (last screen + per-screen choices); "" when none. */
    val appSession: Flow<String> = pref(keyAppSession) { it ?: "" }
    suspend fun setAppSession(raw: String) {
        context.tuningDataStore.edit { prefs -> prefs[keyAppSession] = raw }
    }

    val earSettings: Flow<String> = pref(keyEarSettings) { it ?: "" }
    suspend fun setEarSettings(raw: String) {
        context.tuningDataStore.edit { prefs -> prefs[keyEarSettings] = raw }
    }

    // ---------- Missed-progression TAKES (the rendition actually heard) ----------

    private val keyProgMistakeTakes = stringPreferencesKey("progression_mistake_takes")

    /** progressionKey → [EarTraining.MissedTake] encoding of the LAST rendition the user
     *  missed: the key it was played in and the exact pitches per bar. Kept beside
     *  [progressionMistakes] rather than folded into it, so the counts need no migration
     *  and a missing take simply means "drill regenerates a voicing", as it always did. */
    val progressionMistakeTakes: Flow<Map<String, String>> =
        pref(keyProgMistakeTakes) { decodeTakes(it ?: "") }

    /** Store (replacing) the take for [key]. The newest miss wins: it is the rendition
     *  that just fooled the ear, so it is the one worth drilling. */
    suspend fun setProgressionMistakeTake(key: String, encoded: String) {
        if (key.isEmpty() || key.any { it in "=;" } || encoded.any { it in "=;" }) return
        context.tuningDataStore.edit { prefs ->
            val t = decodeTakes(prefs[keyProgMistakeTakes] ?: "").toMutableMap()
            t[key] = encoded
            prefs[keyProgMistakeTakes] = encodeTakes(t)
        }
    }

    private fun encodeTakes(m: Map<String, String>): String =
        m.entries.filter { it.value.isNotEmpty() }.joinToString(";") { "${it.key}=${it.value}" }
    private fun decodeTakes(raw: String): Map<String, String> =
        raw.split(";").mapNotNull { row ->
            val k = row.substringBefore('=', "")
            val v = row.substringAfter('=', "")
            if (k.isEmpty() || v.isEmpty()) null else k to v
        }.toMap()

    private fun encodeMistakes(m: Map<String, Int>): String =
        m.entries.filter { it.value > 0 }.joinToString(";") { "${it.key}=${it.value}" }
    private fun decodeMistakes(raw: String): Map<String, Int> =
        raw.split(";").mapNotNull { row ->
            if (row.isBlank()) return@mapNotNull null
            val idx = row.lastIndexOf('=')
            if (idx <= 0) return@mapNotNull null
            val v = row.substring(idx + 1).toIntOrNull() ?: return@mapNotNull null
            if (v > 0) row.substring(0, idx) to v else null
        }.toMap()

    // ---------- Drum-machine mixer volumes ----------

    private val keyDrumVolumes = stringPreferencesKey("drum_volumes")

    /** Per-instrument and per-voice playback volumes, keyed by "<instId>" (global)
     *  or "<instId>:<voiceIndex>" (single voice), plus the reserved "~master" key
     *  (SambaLooperState.MASTER_VOLUME_KEY, the drum machine's output fader);
     *  value in 0f..1f. Absent keys use
     *  their code default (1f, or 0.5f for the two soft tamborim voices). Persisted
     *  so the mix survives closing the app. */
    val drumVolumes: Flow<Map<String, Float>> =
        pref(keyDrumVolumes) { decodeVolumes(it ?: "") }

    /** Set one volume entry (global or per-voice) and persist the whole map. */
    suspend fun setDrumVolume(key: String, value: Float) = setDrumVolumes(mapOf(key to value))

    /** Set several volume entries in ONE DataStore write (the debounced mixer flush, E5). */
    suspend fun setDrumVolumes(entries: Map<String, Float>) {
        val valid = entries.filterKeys { k -> k.isNotEmpty() && k.none { it in "=;" } }
        if (valid.isEmpty()) return
        context.tuningDataStore.edit { prefs ->
            val current = decodeVolumes(prefs[keyDrumVolumes] ?: "").toMutableMap()
            for ((k, v) in valid) current[k] = v.coerceIn(0f, 1f)
            prefs[keyDrumVolumes] = encodeVolumes(current)
        }
    }

    /** Entries "key=value" joined by ';'. Keys never contain '=' or ';'. */
    private fun encodeVolumes(map: Map<String, Float>): String =
        map.entries.joinToString(";") { (k, v) -> "$k=$v" }

    private fun decodeVolumes(raw: String): Map<String, Float> {
        val out = LinkedHashMap<String, Float>()
        for (entry in raw.split(";")) {
            val eq = entry.indexOf('=')
            if (eq <= 0) continue
            val value = entry.substring(eq + 1).toFloatOrNull() ?: continue
            out[entry.substring(0, eq)] = value.coerceIn(0f, 1f)
        }
        return out
    }

    // ---------- Saved drum-machine beats ----------

    private val keyDrumPatterns = stringPreferencesKey("drum_patterns")

    /** User-saved drum beats (loop + optional opening), by name (insertion order
     *  preserved). */
    val drumPatterns: Flow<Map<String, app.guitar.theory.SavedBeat>> =
        pref(keyDrumPatterns) { decodeDrumMap(it ?: "") }

    /** Save/overwrite a beat under [name]. Names with reserved chars are rejected. */
    suspend fun saveDrumPattern(name: String, beat: app.guitar.theory.SavedBeat) {
        val clean = name.trim()
        if (clean.isEmpty() || clean.any { it in "=;|,~" }) return
        // Edit the raw lines, not a decoded map: a beat this build cannot decode (codec
        // regression, older APK from releases/) must survive the save untouched (E6).
        context.tuningDataStore.edit { prefs ->
            prefs[keyDrumPatterns] = PersistedEntries.upsert(
                prefs[keyDrumPatterns] ?: "", LINE_SEP, KEY_DELIM, clean, "$clean=${beat.encode()}")
        }
    }

    suspend fun deleteDrumPattern(name: String) {
        context.tuningDataStore.edit { prefs ->
            prefs[keyDrumPatterns] = PersistedEntries.remove(prefs[keyDrumPatterns] ?: "", LINE_SEP, KEY_DELIM, name)
        }
    }

    private val keyDrumBlocks = stringPreferencesKey("drum_blocks")

    /** User-saved drum BLOCKS as RAW encoded lines ([app.guitar.theory.DrumBlock.encode]
     *  values, which embed the name). Decoding happens in BlocksState, where the
     *  custom phrase library is available to resolve user-defined phrase labels. */
    val drumBlockLines: Flow<List<String>> =
        pref(keyDrumBlocks) { raw -> (raw ?: "").split("\n").filter { it.contains('=') } }

    /** Save/overwrite a block (keyed by the name embedded before '='). */
    suspend fun saveDrumBlock(encoded: String) {
        val name = encoded.substringBefore('=')
        if (name.isEmpty()) return
        context.tuningDataStore.edit { prefs ->
            prefs[keyDrumBlocks] = PersistedEntries.upsert(prefs[keyDrumBlocks] ?: "", LINE_SEP, KEY_DELIM, name, encoded)
        }
    }

    suspend fun deleteDrumBlock(name: String) {
        context.tuningDataStore.edit { prefs ->
            prefs[keyDrumBlocks] = PersistedEntries.remove(prefs[keyDrumBlocks] ?: "", LINE_SEP, KEY_DELIM, name)
        }
    }

    private val keyDrumTrackPresets = stringPreferencesKey("drum_track_presets")

    /** USER-DEFINED phrases (custom track presets), label → decoded PresetTrack.
     *  Stored one [app.guitar.theory.encodePresetTrack] value per line; a line this
     *  build cannot decode is skipped here and kept verbatim by the edits below (E6). */
    val drumTrackPresets: Flow<Map<String, app.guitar.theory.PercussionBuiltins.PresetTrack>> =
        pref(keyDrumTrackPresets) { raw ->
            val out = LinkedHashMap<String, app.guitar.theory.PercussionBuiltins.PresetTrack>()
            for (line in (raw ?: "").split("\n")) {
                val p = runCatching { app.guitar.theory.decodePresetTrack(line) }.getOrNull() ?: continue
                out[p.label] = p
            }
            out
        }

    suspend fun saveDrumTrackPreset(encoded: String) {
        val label = encoded.substringBefore('=')
        if (label.isEmpty()) return
        context.tuningDataStore.edit { prefs ->
            prefs[keyDrumTrackPresets] = PersistedEntries.upsert(
                prefs[keyDrumTrackPresets] ?: "", LINE_SEP, KEY_DELIM, label, encoded)
        }
    }

    suspend fun deleteDrumTrackPreset(label: String) {
        context.tuningDataStore.edit { prefs ->
            prefs[keyDrumTrackPresets] = PersistedEntries.remove(
                prefs[keyDrumTrackPresets] ?: "", LINE_SEP, KEY_DELIM, label)
        }
    }

    /** Saved beats are "name=<encodedBeat>" entries joined by newline. A newline is
     *  used (not ';') because an encoded pattern itself contains ';' and '|'/'=' — only
     *  a newline is guaranteed absent from both encode() output and (single-line) beat
     *  names. The value is [app.guitar.theory.SavedBeat.encode] — the plain pattern
     *  string, or "main~opening" when the beat has an opening. Read-only decode: edits
     *  go through [PersistedEntries] so undecodable lines are never dropped. */
    private fun decodeDrumMap(raw: String): Map<String, app.guitar.theory.SavedBeat> =
        PersistedEntries.decodeLenient(raw, LINE_SEP) { entry ->
            val name = PersistedEntries.keyOf(entry, KEY_DELIM) ?: return@decodeLenient null
            app.guitar.theory.SavedBeat.decode(entry.substring(name.length + 1))?.let { name to it }
        }

    // ---------- Export / import of ALL user data (review E7) ----------
    // The file format, its per-entry rules, the summary and the score/miss merges live in
    // theory/.../UserDataBundle.kt (web twin: chorect-web/src/theory/userData.ts); this is
    // only the mapping between that canonical form and the DataStore strings.

    /** Everything the user made or set, in the cross-platform canonical form. Entries this
     *  build cannot decode (kept verbatim in storage, E6) are exported raw, never lost. */
    suspend fun exportUserData(exportedAt: String, app: String): UserDataBundle.UserData {
        val p = context.tuningDataStore.data.first()
        val kept = LinkedHashMap<String, Map<String, Any?>>()

        val tunings = LinkedHashMap<String, List<Int>>()
        val badTunings = LinkedHashMap<String, Any?>()
        for (e in PersistedEntries.entries(p[keyCustom] ?: "", TUNING_SEP)) {
            val nt = runCatching { TuningCodec.decodeNamed(e) }.getOrNull()
            if (nt != null) tunings[nt.first] = nt.second.openStrings.map { it.midi.value }
            else badTunings[PersistedEntries.keyOf(e, TUNING_DELIM) ?: e] = e
        }
        if (badTunings.isNotEmpty()) kept["customTunings"] = badTunings

        fun lines(key: Preferences.Key<String>, whole: Boolean): Map<String, String> {
            val out = LinkedHashMap<String, String>()
            for (e in PersistedEntries.entries(p[key] ?: "", LINE_SEP)) {
                val name = PersistedEntries.keyOf(e, KEY_DELIM) ?: continue
                out[name] = if (whole) e else e.substring(name.length + 1)
            }
            return out
        }
        // Float -> Double through its decimal text, so 0.85f exports as 0.85 (not 0.8500000238).
        fun dbl(f: Float): Double = f.toString().toDouble()

        val settings = LinkedHashMap<String, Any?>()
        settings["instrument"] = instrument.first()
        settings["tuning"] = selectedTuningName.first()
        settings["labelMode"] = labelMode.first()
        settings["leftHanded"] = leftHanded.first()
        settings["themeMode"] = themeMode.first()
        settings["haptics"] = haptics.first()
        settings["reduceMotion"] = reduceMotion.first()
        settings["accent"] = accent.first().lowercase()
        settings["tabOrder"] = tabOrder.first().split(",").map { it.trim() }.filter { it.isNotEmpty() }
        settings["voicingShell"] = voicingShell.first()
        settings["a4Hz"] = dbl(a4Hz.first())
        settings["ringSustainMs"] = ringSustainMs.first().toDouble()
        settings["strumMs"] = strumMs.first().toDouble()
        settings["tapOnTouchDown"] = tapOnTouchDown.first()
        settings["guitarVolumePct"] = guitarVolumePct.first().toDouble()
        settings["cavaquinhoVolumePct"] = cavaquinhoVolumePct.first().toDouble()
        settings["sound"] = guitarSound.first()
        val eq = LinkedHashMap<String, Any?>()
        for (row in guitarEq.first().split(";")) {
            val f = row.split(",")
            if (f.size != 4) continue
            val b = f[1].toFloatOrNull() ?: continue
            val m = f[2].toFloatOrNull() ?: continue
            val t = f[3].toFloatOrNull() ?: continue
            eq[f[0]] = linkedMapOf<String, Any?>("bass" to dbl(b), "mid" to dbl(m), "treble" to dbl(t))
        }
        if (eq.isNotEmpty()) settings["eq"] = eq
        val reverb = LinkedHashMap<String, Any?>()
        for (row in guitarReverb.first().split(";")) {
            val f = row.split(",")
            if (f.size == 2) f[1].toFloatOrNull()?.let { reverb[f[0]] = dbl(it) }
        }
        if (reverb.isNotEmpty()) settings["reverb"] = reverb
        chordSlots.first()?.let { settings["chordSlots"] = it }

        return UserDataBundle.UserData(
            exportedAt = exportedAt,
            app = app,
            settings = settings,
            customTunings = tunings,
            savedBeats = lines(keyDrumPatterns, whole = false),
            drumBlocks = lines(keyDrumBlocks, whole = true),
            userPhrases = lines(keyDrumTrackPresets, whole = true),
            drumVolumes = decodeVolumes(p[keyDrumVolumes] ?: "").mapValues { dbl(it.value) },
            challengeScores = decodeScores(p[keyChallengeScores] ?: "").map {
                UserDataBundle.ScoreRow(it.score, it.total, it.durationMs, it.dateMillis, it.kind)
            },
            progressionMistakes = decodeMistakes(p[keyProgMistakes] ?: ""),
            progressionMistakeTakes = decodeTakes(p[keyProgMistakeTakes] ?: ""),
            intervalMisses = p[keyIntervalMisses] ?: "",
            kept = kept,
        )
    }

    /**
     * MERGE [d] into storage in one DataStore transaction: entries are added, or overwrite
     * the entry of the same name; nothing that is not in the file is removed. Scores and
     * interval misses are merged (UserDataBundle.mergeScores / mergeIntervalMisses).
     * Settings in the file overwrite the stored ones; AppState reads those at launch, so
     * the caller restarts the activity when [d] has settings or mixer levels.
     */
    suspend fun importUserData(d: UserDataBundle.UserData) {
        context.tuningDataStore.edit { prefs ->
            var tun = prefs[keyCustom] ?: ""
            for ((name, midis) in d.customTunings) {
                val entry = runCatching {
                    TuningCodec.encodeNamed(name, Tuning(midis.map { app.guitar.theory.Note(app.guitar.theory.Midi(it)) }))
                }.getOrNull() ?: continue
                tun = PersistedEntries.upsert(tun, TUNING_SEP, TUNING_DELIM, name, entry)
            }
            prefs[keyCustom] = tun

            fun upsertLines(key: Preferences.Key<String>, m: Map<String, String>, line: (String, String) -> String) {
                var raw = prefs[key] ?: ""
                for ((name, v) in m) raw = PersistedEntries.upsert(raw, LINE_SEP, KEY_DELIM, name, line(name, v))
                prefs[key] = raw
            }
            upsertLines(keyDrumPatterns, d.savedBeats) { n, v -> "$n=$v" }
            upsertLines(keyDrumBlocks, d.drumBlocks) { _, v -> v }
            upsertLines(keyDrumTrackPresets, d.userPhrases) { _, v -> v }

            if (d.drumVolumes.isNotEmpty()) {
                val vols = decodeVolumes(prefs[keyDrumVolumes] ?: "").toMutableMap()
                for ((k, v) in d.drumVolumes) vols[k] = v.toFloat().coerceIn(0f, 1f)
                prefs[keyDrumVolumes] = encodeVolumes(vols)
            }
            if (d.challengeScores.isNotEmpty()) {
                val current = decodeScores(prefs[keyChallengeScores] ?: "")
                    .map { UserDataBundle.ScoreRow(it.score, it.total, it.durationMs, it.dateMillis, it.kind) }
                prefs[keyChallengeScores] = encodeScores(UserDataBundle.mergeScores(current, d.challengeScores, maxScoresKept)
                    .map { ChallengeScore(it.score, it.total, it.durationMs, it.dateMillis, it.kind) })
            }
            if (d.progressionMistakes.isNotEmpty()) {
                prefs[keyProgMistakes] = encodeMistakes(decodeMistakes(prefs[keyProgMistakes] ?: "") + d.progressionMistakes)
            }
            if (d.progressionMistakeTakes.isNotEmpty()) {
                prefs[keyProgMistakeTakes] = encodeTakes(decodeTakes(prefs[keyProgMistakeTakes] ?: "") + d.progressionMistakeTakes)
            }
            if (d.intervalMisses.isNotEmpty()) {
                prefs[keyIntervalMisses] = UserDataBundle.mergeIntervalMisses(prefs[keyIntervalMisses] ?: "", d.intervalMisses)
            }
            importSettings(prefs, d.settings)
        }
    }

    /** Write the canonical settings of a data file over the stored prefs; a value of the
     *  wrong type or out of range is ignored (the stored one stays). */
    private fun importSettings(prefs: MutablePreferences, s: Map<String, Any?>) {
        fun str(k: String) = s[k] as? String
        fun bool(k: String) = s[k] as? Boolean
        fun num(k: String) = (s[k] as? Double)?.takeIf { it.isFinite() }
        fun strings(k: String) = (s[k] as? List<*>)?.takeIf { l -> l.isNotEmpty() && l.all { it is String } }?.map { it as String }

        str("instrument")?.takeIf { n -> app.guitar.theory.Instrument.entries.any { it.name == n } }?.let { prefs[keyInstrument] = it }
        str("tuning")?.takeIf { it.isNotBlank() }?.let { prefs[keySelected] = it }
        str("labelMode")?.takeIf { n -> LabelMode.entries.any { it.name == n } }?.let { prefs[keyLabelMode] = it }
        bool("leftHanded")?.let { prefs[keyLeftHanded] = it }
        str("themeMode")?.lowercase()?.takeIf { it in setOf("dark", "light", "auto") }?.let { prefs[keyThemeMode] = it }
        bool("haptics")?.let { prefs[keyHaptics] = it }
        bool("reduceMotion")?.let { prefs[keyReduceMotion] = it }
        str("accent")?.let { a -> Accent.entries.firstOrNull { it.name.equals(a, ignoreCase = true) } }?.let { prefs[keyAccent] = it.name }
        strings("tabOrder")?.let { prefs[keyTabOrder] = it.joinToString(",") }
        bool("voicingShell")?.let { prefs[keyVoicingShell] = it }
        num("a4Hz")?.let { prefs[keyA4] = it.toFloat().coerceIn(435f, 445f) }
        num("ringSustainMs")?.let { prefs[keyRingSustain] = it.toInt().coerceIn(200, 5000) }
        num("strumMs")?.let { prefs[keyStrumMs] = it.toInt().coerceIn(0, 150) }
        bool("tapOnTouchDown")?.let { prefs[keyTapOnTouchDown] = it }
        num("guitarVolumePct")?.let { prefs[keyGuitarVolume] = it.toInt().coerceIn(0, 100) }
        num("cavaquinhoVolumePct")?.let { prefs[keyCavaquinhoVolume] = it.toInt().coerceIn(0, 100) }
        str("sound")?.takeIf { n -> GuitarSound.entries.any { it.name == n } }?.let { prefs[keyGuitarSound] = it }
        (s["eq"] as? Map<*, *>)?.let { incoming ->
            val rows = LinkedHashMap<String, String>()
            for (row in (prefs[keyGuitarEq] ?: "").split(";")) if (row.count { it == ',' } == 3) rows[row.substringBefore(',')] = row
            for ((name, v) in incoming) {
                if (GuitarSound.entries.none { it.name == name }) continue
                val e = v as? Map<*, *> ?: continue
                val b = (e["bass"] as? Double)?.toFloat() ?: continue
                val m = (e["mid"] as? Double)?.toFloat() ?: continue
                val t = (e["treble"] as? Double)?.toFloat() ?: continue
                rows[name as String] = "$name,$b,$m,$t"
            }
            prefs[keyGuitarEq] = rows.values.joinToString(";")
        }
        (s["reverb"] as? Map<*, *>)?.let { incoming ->
            val rows = LinkedHashMap<String, String>()
            for (row in (prefs[keyGuitarReverb] ?: "").split(";")) if (row.count { it == ',' } == 1) rows[row.substringBefore(',')] = row
            for ((name, v) in incoming) {
                if (GuitarSound.entries.none { it.name == name }) continue
                val r = (v as? Double)?.toFloat()?.coerceIn(0f, 1f) ?: continue
                rows[name as String] = "$name,$r"
            }
            prefs[keyGuitarReverb] = rows.values.joinToString(";")
        }
        strings("chordSlots")?.takeIf { l -> l.none { it.contains(',') } }?.let { prefs[keyChordSlots] = it.joinToString(",") }
    }

    private companion object {
        /** Saved beats, blocks and user phrases: one "name=value" entry per line. */
        const val LINE_SEP = '\n'
        const val KEY_DELIM = '='
        /** Custom tunings: "name|notes" entries joined by ';' ([TuningCodec.encodeMap]). */
        const val TUNING_SEP = ';'
        const val TUNING_DELIM = '|'
    }
}
