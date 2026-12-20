# Chorect — architecture map

Three parts: (1) the Kotlin ↔ TypeScript file-pair map, (2) the big-file section index, (3) a domain glossary.

> **Line ranges drift with every edit.** Section 2 is generated: run `python tools/arch_index.py --write` from the repo root to refresh it (`--check` exits 1 when it is stale). Sections 1 and 3 are hand-maintained: when you add, rename or delete a source file, update its row in section 1 in the same commit.

Paths are relative to these roots:

| Short | Kotlin root | Short | Web root |
|---|---|---|---|
| `theory/` | `theory/src/commonMain/kotlin/app/guitar/theory/` | `web/theory/` | `chorect-web/src/theory/` |
| `audio/` | `audio/src/main/kotlin/app/guitar/audio/` | `web/audio/` | `chorect-web/src/audio/` |
| `app/` | `app/src/main/kotlin/app/guitar/app/` | `web/app/` | `chorect-web/src/app/` |

Tests: Kotlin in `theory/src/jvmTest/` and `audio/src/test/` (JUnit, tagged); web in `chorect-web/test/verify/<area>.ts` (runner `chorect-web/test/verify.ts`). `app/` has no test source set.

---

## 1. File-pair map

File names are not 1:1. Several Kotlin files collapse into one TS file (`chords.ts`, `core.ts`, `ui.ts`, `percussion.ts`). "—" = no twin; the reason is given.

### 1a. Theory engine (pure, no UI, no Android)

| Kotlin (`theory/`) | Web (`web/theory/`) | Purpose |
|---|---|---|
| `PitchClass.kt`, `Interval.kt`, `Note.kt`, `NoteSpeller.kt`, `Accidental.kt`, `Fretboard.kt`, `Tuning.kt`, `Instrument.kt` | `core.ts` | Value types: pitch class, interval, MIDI note, spelling, fret positions, tuning, instrument (fret-span policy). |
| `Tunings.kt` | `tunings.ts` | Preset and default tunings per instrument (guitar, cavaquinho DGBe / DGBD). |
| `TuningCodec.kt` | — | Text codec for persisting a custom tuning in DataStore. Web persists tunings as JSON in `appState.ts`, so it needs no codec. |
| `UserDataBundle.kt` | `userData.ts` | Settings → Data export/import file (`chorect-user-data` v1, review E7): one JSON of all user data, the same bytes on both platforms (shared fixture `tools/fixtures/user-data-v1.json`), plus its summary and score/miss merges. `MiniJson` (Kotlin only) is its reader/writer. Storage mapping: `SettingsRepository.exportUserData/importUserData` ↔ `AppState.exportUserData/importUserData` (web). |
| `ChordQuality.kt`, `ChordLibrary.kt`, `ChordShape.kt`, `CagedShapes.kt`, `CavaquinhoShapes.kt`, `JazzShellVoicings.kt`, `Voicing.kt`, `ChordShapeGenerator.kt`, `Fingering.kt` | `chords.ts` | Chord qualities and formulas, the chord library, shapes (CAGED templates, cavaquinho voicings, jazz shells, drop voicings), the shape generator and suggested fingering. |
| `VoiceLeading.kt` | `voiceLeading.ts` | Picks the next voicing that minimises finger movement from the previous one. |
| `Inversions.kt` | `inversions.ts` | Inversion voicings for the ear-training Inversions trainer. |
| `ChordDecomposition.kt` | `chordDecomposition.ts` | Splits an extended chord into shell (root + guide tones) + upper-structure triad. |
| `Scale.kt`, `ScaleLibrary.kt`, `ScalePosition.kt` | `scales.ts` | Scale formulas, the scale library, playable fret-window positions. |
| `FretboardOverlay.kt` | `overlay.ts` | Scans the neck for chord/scale tones to highlight. |
| `CagedScales.kt` | `cagedScales.ts` | Guitar CAGED 5-position system for the Scales & Triads trainer. |
| `CagedShapeTable.kt` | `cagedShapeTable.ts` | The 34 hand-transcribed CAGED shapes (source: `docs/caged-shapes-source.md`). |
| `CavaqForms.kt` | `cavaqForms.ts` | Movable cavaquinho chord forms, named by the bass note above the root. |
| `CavaqSequences.kt` | `cavaqSequences.ts` | Functional cavaquinho sequences (Betto Correa), e.g. the quadradinho. |
| `CavaqSongs.kt` | `cavaqSongs.ts` | Famous samba songs tagged by the functional family of their progression. |
| `EarTraining.kt` | `eartraining.ts` | Roman-numeral roles, the progression library (diatonic, advanced, focus pools), interval-ID trainer data, resolver to concrete chords. |
| `EarWorkout.kt` | `earWorkout.ts` | The 12-month real-song ear-training curriculum (months, weeks, sessions). See `docs/ear-training-conversation-digest.md` before editing. |
| `CarMode.kt` | `carMode.ts` | Timing and reveal schedule for hands-free Car mode. |
| `Note2Chord.kt` | `note2chord.ts` | Note-over-chord drill: label the non-chord tone played over a chord. |
| `IntervalSongs.kt` | `intervalSongs.ts` | Interval → reference-song lookup (descending from Nadav's sheet, ascending generated). |
| `ProgressionSongs.kt` | `progressionSongs.ts` | Famous-song examples per progression in the ear-training library. |
| `SongLibrary.kt` | `songLibrary.ts` | **Generated** by `tools/build_song_library.py` — bookmarked songs with chord data. Do not hand-edit. |
| `SongSheet.kt` | `songSheet.ts` | Transposes chord symbols and names them by function in a key (Songs tab). |
| `RhythmUnits.kt` | `rhythmUnits.ts` | One-beat rhythmic units (notation types, slot grids). |
| `RhythmPhrases.kt` | `rhythmPhrases.ts` | Multi-bar phrase generator built from rhythmic units. |
| `StepSequencer.kt` | `stepSequencer.ts` | The one sequencer clock (review C6): exact frame schedule, ~150 ms horizon, stall guard. Drives drums, Blocks, metronome, rhythm phrases, chord loops. |
| `ChordLoop.kt` | `chordLoop.ts` | Chord loops on the StepSequencer (review C5): exact bar/beat frames (`ChordTiming`), `ScriptSource` step-function source, Car-mode beeps-then-rounds timeline (`CarSchedule`). |
| `EarQuiz.kt` | `earQuiz.ts` (`quiz*`, `QuizBarGrader`) | Pure ear-training quiz logic lifted out of EarTrainingState (review G1): challenge grading (skip = credit, harmonic-dominant key), answer options + degree keyboard, question draws (Drill-list weighted pick, interval / flavor / inversion / aug-dim), misses — the exact take heard (`missedTake`) and the drill that replays it verbatim (`drillResolve`, `drillBarMidis`). Tests: `EarQuizTest`; web: verify `goldensquiz`, `earstate`. |
| `TroubleDrill.kt` | `troubleDrill.ts` | The Trouble challenge source: wrong progression bars (`BarConfusion`, stored as `bar_confusions`), move weights from those + the Drill list + interval misses, and the 10 curated progressions that train the weakest moves. Tests: `TroubleDrillTest`; web: verify `trouble`. |
| `EarSettings.kt` | `earSettings.ts` | The ear-training settings line codec (`EarSettingsCodec.encode/decode` → patch); the state keeps only the field bindings. |
| `SessionCodecs.kt` | `sessionCodecs.ts` | `Kv` (the saved-session "key=value" lines; `app/session.ts` re-exports it) + the drum looper / Blocks / cavaquinho-progression session codecs (validation, clamps). |
| `DrumPlayback.kt` | `drumPlayback.ts` | Drum looper / block player scheduling rules (track-swing onset prefix, block opening + return-rule lanes, hit offsets, cell gain) and `CavaqProgVoicing` (the cavaquinho loop's voice-led grips). |
| `Percussion.kt`, `PercussionPattern.kt` | `percussion.ts` | Percussion instruments/voices, the pattern model (meter, cells, accent/dyn encoding), built-in grooves and study rhythms, beat/phrase/block file formats, swing timing. |
| `DrumBlocks.kt` | `drumBlocks.ts` | Blocks: tracks × phrase columns for the drum machine. |
| `PercussionRender.kt`, `WavFile.kt` | `percussionRender.ts` | Offline mixdown of a loop + 16-bit WAV writer ("Export WAV"). |
| — | `random.ts` | Injectable RNG mirroring the slice of `kotlin.random.Random` the ear-training code uses (Kotlin has it built in). |
| — | `index.ts` | Barrel re-export of the theory modules (TS module plumbing; Kotlin needs none). |
| `tools/EmitCavacoShapes.kt` | — | JVM CLI: emits cavaquinho G-shapes JSON for `tools/build_cavaco_chord_pdf.py` (`./gradlew.bat :theory:emitCavacoShapes`). Build tool, not app code. |
| `tools/RenderPercussion.kt` | — | JVM CLI front-end for `PercussionRender`: pattern → WAV without a device. Build tool, not app code. |
| `tools/Goldens.kt` (common) + `tools/EmitGoldens.kt` (jvmMain) | `test/verify/goldens.ts` | Golden fixtures (review G2): the engine's output for fixed inputs → `tools/goldens/*.json`. `GoldensTest` pins the JVM to them, the verify area `goldens` pins the TS port, `tools/kmp-goldens-parity.cjs` pins the Kotlin/JS build. |
| `MathCompat.kt` (+ `.jvm.kt` / `.js.kt` actuals) | — | Common stand-ins for the JVM-only calls the engine used (`javaRound` = `Math.round`, `plainDecimal`, `hex4`). Kotlin-only plumbing of the KMP move (G3). |
| `tools/GoldensExport.kt` (jsMain) | — | The `@JsExport` surface of the Kotlin/JS library (today: `goldenNames()` / `goldenJson()`). |

### 1a′. One theory engine (KMP) — how the migration continues

`:theory` is a **Kotlin Multiplatform** module (backend review G3, step 1, 2026-12-10): `jvm` + `js(IR)` targets.

- `src/commonMain` — the whole engine. No `java.*`, `String.format`, `Math.*`, `synchronized` — use `kotlin.math`, `floorDiv`, `MathCompat.kt`. `src/jvmMain` — file-writing tools and the BigDecimal actuals. `src/jsMain` — JS actuals + `@JsExport` API. `src/jvmTest` — every unit test (JUnit 5, `@Tag`, `-Ptags` works; `:theory:test` is an alias of `jvmTest`).
- `:audio` and `:app` consume the `jvm` variant exactly as before.
- JS library: `./gradlew.bat :theory:jsNodeProductionLibraryDistribution` → `theory/build/dist/js/productionLibrary/chorect-theory.js` + `.d.ts` (the Gradle plugin downloads its own Node into `~/.gradle/nodejs`, so this works locally too).
- CI (`kotlin-tests.yml`, job `kotlin-js`) builds it and runs `node tools/kmp-goldens-parity.cjs`: every golden must come out of Kotlin/JS byte-identical.
- **The TS mirror in `chorect-web/src/theory/` is still the one the web app ships; the lockstep rule still applies.** Next steps, one module at a time: (1) `@JsExport` a module's API from jsMain (thin wrappers where Kotlin types — `List`, value classes, `Pair` — do not cross the boundary cleanly); (2) make chorect-web import `chorect-theory` (build it in `deploy-web.yml` before `tsc`) and replace the TS file with a re-export that adapts types; (3) keep its `verify` area green against the Kotlin/JS-backed module; (4) delete the TS twin and its row in section 1. Start with leaf modules with plain-data APIs (`ChordLibrary`, `NoteSpeller`, `SwingModel`), end with the ones the UI mutates (`EarWorkout`, `PercussionPattern`).
- Known HashMap caveat: Kotlin/JS `HashMap` iterates in insertion order, the JVM by hash. Never let `HashMap`/`HashSet` iteration order reach output — use `LinkedHashMap` or sort (`CavaqForms` now sorts its bass keys explicitly; the TS twin `cavaqForms.ts` still iterates in insertion order, so its form order may differ from the JVM; no golden covers it yet).

### 1b. Audio

The two engines differ by platform: Android renders every sample itself into an `AudioTrack`; the web hands buffers to the Web Audio graph, so several Kotlin DSP files map to Web Audio nodes inside `engine.ts`.

| Kotlin (`audio/`) | Web (`web/audio/`) | Purpose |
|---|---|---|
| `AudioEngine.kt` | `engine.ts` (`WebAudioEngine`), `index.ts` | Engine interface: play notes/buffers, stop, release groups, sample rate. `index.ts` is the barrel export. |
| `AudioTrackEngine.kt` | `engine.ts` | The concrete output engine (continuous `AudioTrack` stream vs Web Audio graph). |
| `VoiceMixer.kt`, `VoiceSource.kt`, `AmpEnvelope.kt`, `OutputBlock.kt` | `engine.ts` | Per-voice mixing, pull sources, declick envelope, block rendering. Web: one `AudioBufferSourceNode` + `GainNode` per voice. |
| `SoftLimiter.kt` | `engine.ts` | Bus limiter. Web: `DynamicsCompressorNode`. |
| `ThreeBandEq.kt` | `engine.ts` | 3-band per-sound tone EQ. Web: three `BiquadFilterNode`s. |
| `Freeverb.kt` | `reverbIR.ts` (+ `ConvolverNode` in `engine.ts`) | Reverb. Kotlin: algorithmic Freeverb; web: a synthetic impulse response through a convolver. |
| `AudioRates.kt` | — | Android native output rate / buffer size for the low-latency path. Web: `AudioContext.sampleRate` is used directly. |
| `AudioLatencyReport.kt` | — (web: `audioLatencyPanel()` in `web/app/ui.ts`) | Engine-side latency numbers. The browser exposes `outputLatency`/`baseLatency` instead. |
| `WavDecoder.kt` | — (web: `decodeAudioData` in `engine.ts`) | RIFF/WAVE → mono float at engine rate. The browser decodes natively. |
| `PluckedSynth.kt` | `pluckedSynth.ts` | Karplus-Strong plucked string. |
| `KarplusStrongSource.kt` | — (web keeps whole-buffer synthesis) | Streaming KS voice rendered block by block in `VoiceMixer`; `PluckedSynth.synthesize` drains it. |
| `PitchedVoices.kt` | `engine.ts` (`playNote`/`playChord`, `brightnessFor`, `strumStartTimes`) | Builds the melodic-bus mixer voices (strum onsets, gate, per-timbre brightness). |
| `Timbre.kt` | `timbre.ts` | Tone parameters for the plucked synth (guitar vs cavaquinho). |
| `SampleInstrument.kt` | `sampleInstrument.ts` | Multisample banks: nearest-root pick + repitch. |
| `PercussionSynth.kt` | `percussionSynth.ts` | Synthesised samba percussion one-shots (fallback when no WAV). |
| `Panner.kt` | `panner.ts` | Constant-power pan and pitch-based spread. |
| `CueBeep.kt` | `cueBeep.ts` | Car-mode lead-in beep. |
| `ChordGains.kt` | `chordGains.ts` | Per-note chord gains (`playChordAt`/`playChord` `noteGains`): the ear trainer's tonic lift inside one strum (review D5). |
| `PitchDetector.kt` | `pitchDetector.ts` | YIN pitch detection for the tuner. |
| `PitchAnalysis.kt` | `pitchAnalysis.ts` | Hz ↔ MIDI ↔ cents with configurable A4. |
| `MicInput.kt` | `micInput.ts` | Microphone capture into analysis windows. |

### 1c. App (state + UI)

Android: Jetpack Compose. Web: hand-rolled DOM, no framework.

| Kotlin (`app/`) | Web (`web/app/`) | Purpose |
|---|---|---|
| `MainActivity.kt` | `ui.ts`, `web/main.ts` | Entry point: builds the engine and state, permission flow (mic), bottom tool sheets. Web `main.ts` wires `WebAudioEngine` + `AppState` + `App`. |
| `Shell.kt` | `ui.ts` (nav section), `icons.ts` | App shell: nav rail / tab bar, More sheet, nav glyphs. |
| `Screens.kt` | `ui.ts`, `loopUI.ts` | Fretboard tool sheet (Chord / Scale / Strum), Settings sheet, Loop screen. Loop screen → `loopUI.ts`; the rest → `ui.ts`. |
| `AppState.kt` | `appState.ts`, `loopState.ts` | Root app state: instrument, tuning, sound, EQ/reverb, play/pick modes, sheets, saved session. Loop transport section → `loopState.ts`. |
| `Loop.kt` | `loopState.ts` | Loop model: `LoopSlot`, `StrumPattern`, default progression. |
| `SettingsRepository.kt` | `appState.ts` (persistence section) | Persistence (DataStore): settings, challenge results/high scores. Every app setting (renamed from TuningRepository, backend review G5; the DataStore file is still `guitar_prefs`). Web uses `localStorage`. |
| `Session.kt` | `session.ts` | Saved session: last screen + each screen's `SessionPart`. |
| `Common.kt` | `marks.ts`, `dom.ts` | Overlay → fretboard marks; shared small widgets (string-mute chips etc.). |
| `FretboardView.kt` | `fretboardCanvas.ts` | Fretboard renderer (Compose Canvas / HTML canvas). |
| `Theme.kt` | `theme.ts` (+ `chorect-web/src/style.css`) | Signal design tokens: palette, accents, typography. |
| `Transport.kt` | `transport.ts` | Shared transport dock + Tone sheet for Ear / Rhythm / Loop. |
| `NumericValue.kt` | `dom.ts` (`valueSlider`, dblclick entry) | Double-tap a number to type an exact value. |
| `AudioLatencyPanel.kt` | `ui.ts` (`audioLatencyPanel()`) | On-screen touch-to-sound latency budget. |
| `InputLatencyProbe.kt` | `inputLatencyProbe.ts` | Measures touch-dispatch delay. |
| `OutputRoute.kt` | — | Android-only: watches speaker vs wired/Bluetooth output. The browser does not expose the route. |
| `Speaker.kt` | `speech.ts` | Car-mode chord voice (Android TextToSpeech / Web Speech API). |
| `GuitarBankLoader.kt` | `engine.ts` / `appState.ts` (bank fetch) | Loads a sampled guitar bank (manifest + WAVs) from assets / over HTTP. |
| `TunerState.kt` | `tunerState.ts` | Tuner pipeline: mic → YIN → smoothing → tap-to-lock. |
| `TunerScreen.kt` | `ui.ts` (tuner screen + dial sections) | Tuner screen and needle dial. |
| `EarTrainingState.kt` | `earTrainingState.ts` | Ear-training state + scheduler for every sub-mode (Progression, Note2Chord, Flavor, Inversions, Aug/Dim, Intervals, Drill, Workout, Car mode, challenges). |
| `EarTrainingScreen.kt` | `earTrainingUI.ts` | Ear-training screen. Physical layout differs: Car mode is near the top of `earTrainingUI.ts` but inside `EarTrainingScreen.kt`. |
| `EarWorkoutView.kt` | `earTrainingUI.ts` (Workout section) | Workout tab view of the 12-month curriculum. |
| `EarTrainingScreen.kt` (`EarStatsDialog`) | `statsOverlay.ts` | Challenge-stats popup, opened from Ear and the More sheet. |
| `SambaLooperState.kt` | `sambaLooperState.ts` | Drum machine: pattern, transport, per-voice buffers, lookahead scheduler, mixer. |
| `SambaLooperScreen.kt` | `sambaLooperUI.ts` | Drum-machine screen: grid, toolbar, Blocks view, mixer/kit. Rectangle select + copy/paste is web-only. |
| `BlocksState.kt` | `blocksState.ts` | Blocks phrase-sequencer state + scheduler. |
| `PandeiroEq.kt` | `pandeiroEq.ts` | Offline EQ for pandeiro one-shots. |
| `WavExport.kt` | `sambaLooperUI.ts` (download helpers) | Saves a rendered WAV (MediaStore Downloads / browser download). |
| — | `drumSamples.ts` | Loads optional drum WAVs, falls back to the synth. Kotlin decodes the bundled drum WAVs in `MainActivity.kt` via `audio/WavDecoder.kt`. |
| `RhythmUnitState.kt` | `rhythmUnitState.ts` | Loops one rhythmic unit with a wood click. |
| `RhythmPhraseState.kt` | `rhythmPhraseState.ts` | Loops a generated multi-bar phrase. |
| `RhythmUnitsScreen.kt` | `rhythmUnitsUI.ts` | Rhythm screen (Units / Phrases). |
| — | `woodClick.ts` | Shared wood-click synth. Kotlin duplicates a private `synthClick` in `MetronomeState`, `RhythmUnitState`, `RhythmPhraseState`, `SambaLooperState`. |
| `SequencerDriver.kt` | `sequencerDriver.ts` | StepSequencer platform glue: engine frame clock, Android scheduler on Dispatchers.Default, web Worker wake-ups. `SeqAction` events (scheduled engine calls: `playChordAt` / `playChord(…, when)`, `chokeChordsAt`, `cutReverbAt`) for the chord loops. |
| `MetronomeState.kt` | `metronomeState.ts` | Standalone metronome (a StepSequencer source). |
| `MetronomeScreen.kt` | `metronomeUI.ts` | Metronome screen. |
| `CagedTrainerState.kt` | `cagedTrainerState.ts` | Scales & Triads ("Guitar practice") trainer state + play loop. |
| `ScalesTriadsScreen.kt` | `cagedTrainerUI.ts` | Scales & Triads screen. |
| `CavaqProgState.kt` | `cavaqProgState.ts` | Cavaquinho Progressions: voice-led shapes + looper. |
| `CavaqProgressionsScreen.kt` | `cavaqProgUI.ts` | Cavaquinho Progressions screen. |
| `DecomposeScreen.kt` | `decomposeUI.ts` | Shell + upper-structure chord reference on the fretboard. |
| `TheoryScreen.kt` | `theoryUI.ts` | Theory tab: interval → song references. |
| `SongPackStore.kt` | `songPack.ts` | Sideloaded song-pack loading + caching (lyrics never ship in the app). |
| `SongsScreen.kt` | `songsUI.ts` | Songs tab: chord sheets. |
| `EarTrainingScreen.kt` (`keepScreenOn`) | `wakeLock.ts` | Keep the screen awake during hands-free drills (Compose `view.keepScreenOn` / Screen Wake Lock API). |
| — | `chorect-web/src/tool/sampleTool.ts` | Dev-only in-browser drum-sample cutter served at `/tool.html`; not part of the app. |
| — | `chorect-web/src/vite-env.d.ts` | Vite type declarations (TS build plumbing). |

---

## 2. Big-file section index

Every source file of about 1000+ lines on either platform, with its twin(s), and the section markers inside. Markers are `// ---------- Title ----------`-style dash headers and `// ====` banner blocks, at most 4 spaces deep. `↳` = a marker nested inside the previous section (a function or class body). Gaps between rows are unmarked code. To read one region: `sed -n 'A,Bp' <file>`.

The twins mostly carry the same markers in the same order, but not always the same physical layout — compare titles, not positions.

<!-- arch_index:begin (generated by tools/arch_index.py; do not hand-edit) -->

### EarTrainingScreen.kt + EarWorkoutView.kt  ↔  earTrainingUI.ts

**Kotlin**

`app/src/main/kotlin/app/guitar/app/EarTrainingScreen.kt` — 3857 lines

| Lines | Section |
|---|---|
| 1–635 | _(preamble: imports, top-level declarations)_ |
| 636–1110 | Progression view |
| 1112–1206 | Note2Chord view |
| 1208–1351 | Chord Flavor view (#5) |
| 1353–1553 | Per-tab Challenge views (#3) |
| 1555–2299 | Progression Challenge view |
| 2301–2474 | #2  Advanced (non-diatonic) progressions |
| 2476–2612 | #3  Inversions trainer |
| 2614–2760 | #4  Augmented vs Diminished trainer |
| 2762–3110 | #6  Interval identification (ascending / descending) |
| 3112–3213 | Drill — repeat progressions the user misses most, with voicing control |
| 3215–3288 | Stats — per-kind challenge history (recorded on every completed challenge) |
| 3290–3857 | Progression library — the pools the trainer draws from (major / minor / advance… |

`app/src/main/kotlin/app/guitar/app/EarWorkoutView.kt` — 316 lines

_(no section markers)_

**Web**

`chorect-web/src/app/earTrainingUI.ts` — 2671 lines

| Lines | Section |
|---|---|
| 1–163 | _(preamble: imports, top-level declarations)_ |
| 164–266 | Signal restructure (T9): sub-mode chips, generator summary/sheet, |
| 268–988 | Car mode (hands-free progression drill) |
| 339–366 | ↳ top bar |
| 368–411 | ↳ the slots |
| 413–418 | ↳ round dots |
| 420–466 | ↳ the thumb-sized actions |
| 990–1119 | shared widgets |
| 1121–1332 | Progression (practice) |
| 1274–1284 | ↳ Reveal cards first: Key & Mode hint, then the 4 bars |
| 1286–1312 | ↳ Action strip directly under the cards |
| 1334–1669 | Progression Challenge |
| 1371–1377 | ↳ Thin progress bar (GUI review §3.2): "Q 3/10 · 2 right" lives in the app-bar ch… |
| 1379–1451 | ↳ Compact core (v2.63, tightened v2.64): everything touched on every |
| 1671–1769 | Advanced progressions |
| 1771–1833 | Note2Chord |
| 1835–1929 | Flavor |
| 1931–2006 | Inversions |
| 2008–2097 | Aug / Dim |
| 2099–2296 | #6 Interval identification |
| 2298–2341 | Drill (mistake repetition) |
| 2343–2671 | Workout — the first-2-months real-song curriculum (EarWorkout data; spec docs/s… |
| 2523–2533 | ↳ The twelve months, each with its four weeks |

### EarTrainingState.kt  ↔  earTrainingState.ts

**Kotlin**

`app/src/main/kotlin/app/guitar/app/EarTrainingState.kt` — 3057 lines

| Lines | Section |
|---|---|
| 1–120 | _(preamble: imports, top-level declarations)_ |
| 121–153 | Voicing / variety options (apply to progression playback & generation) |
| 154–312 | Progression trainer |
| 314–508 | ← Previous history (practice only) |
| 510–632 | Library preview player |
| 634–639 | Mistake Drill |
| 641–805 | Workout tab view state |
| 807–905 | Note2Chord trainer |
| 907–942 | Note2Chord Challenge (scored rounds) |
| 944–1054 | Progression Challenge ([challengeTotal]-question quiz) |
| 1056–1116 | #8/#9: gamified per-bar answering |
| 1118–1345 | #4/#5: question history so the user can step back and forward |
| 1347–1416 | #6: degree-keyboard answering |
| 1418–1593 | #5 Chord Flavor trainer |
| 1595–1629 | Flavor Challenge (scored rounds) |
| 1631–1684 | #2 Advanced (non-diatonic) progressions |
| 1686–2139 | Car mode (hands-free progression drill) |
| 2141–2278 | #3 Inversions trainer |
| 2280–2394 | #4 Augmented vs Diminished trainer |
| 2396–2519 | #6 Interval identification (ascending/descending) |
| 2521–2802 | Interval REFERENCE playback (Theory tab / song-refs dialog) |
| 2804–2880 | Saved settings (restored on launch) |
| 2882–3044 | Challenges in progress (restored on launch) |

**Web**

`chorect-web/src/app/earTrainingState.ts` — 2726 lines

| Lines | Section |
|---|---|
| 1–218 | _(preamble: imports, top-level declarations)_ |
| 219–501 | Progression trainer |
| 503–563 | Library preview player |
| 565–718 | Mistake Drill |
| 720–805 | Note2Chord |
| 807–829 | Note2Chord Challenge |
| 831–967 | Progression Challenge |
| 969–1190 | question history so the user can step back and forward |
| 1192–1247 | degree-keyboard answering |
| 1249–1411 | Chord Flavor |
| 1413–1467 | Advanced progressions |
| 1469–1887 | Car mode (hands-free progression drill) |
| 1889–1987 | Inversions |
| 1989–2076 | Aug vs Dim |
| 2078–2256 | #6 Interval identification |
| 2258–2474 | Interval REFERENCE playback (Theory tab / song-refs sheet) |
| 2476–2500 | shared playback helpers |
| 2502–2576 | Saved settings (restored on launch) |
| 2578–2726 | Challenges in progress (restored on launch) |

### EarWorkout.kt  ↔  earWorkout.ts

**Kotlin**

`theory/src/commonMain/kotlin/app/guitar/theory/EarWorkout.kt` — 2093 lines

| Lines | Section |
|---|---|
| 1–91 | _(preamble: imports, top-level declarations)_ |
| 92–229 | Where you are, what you're aiming at, how to practise |
| 231–389 | The twelve months |
| 391–407 | Helpers |
| 409–2093 | The 48 weeks / 192 sessions |

**Web**

`chorect-web/src/theory/earWorkout.ts` — 2062 lines

| Lines | Section |
|---|---|
| 1–61 | _(preamble: imports, top-level declarations)_ |
| 62–188 | Where you are, what you're aiming at, how to practise |
| 190–350 | The twelve months |
| 352–372 | Helpers |
| 374–2062 | The 48 weeks / 192 sessions |

### EarTraining.kt  ↔  eartraining.ts

**Kotlin**

`theory/src/commonMain/kotlin/app/guitar/theory/EarTraining.kt` — 1168 lines

| Lines | Section |
|---|---|
| 1–276 | _(preamble: imports, top-level declarations)_ |
| 277–442 | Common progressions |
| 444–964 | Advanced (non-diatonic) progressions |
| 1007–1067 | Diatonic source: the target is a scale degree of the key |
| 1069–1117 | Scale-STEP boxes: a target named by its semitones above the tonic (0..12) |

**Web**

`chorect-web/src/theory/eartraining.ts` — 1054 lines

| Lines | Section |
|---|---|
| 1–394 | _(preamble: imports, top-level declarations)_ |
| 395–851 | Advanced (non-diatonic) progressions |
| 853–968 | Interval-identification trainer (#6) |
| 970–1004 | Diatonic source: the target is a scale degree of the key |
| 1006–1054 | Scale-STEP boxes: a target named by its semitones above the tonic (0..12) |

### SambaLooperScreen.kt  ↔  sambaLooperUI.ts

**Kotlin**

`app/src/main/kotlin/app/guitar/app/SambaLooperScreen.kt` — 2122 lines

| Lines | Section |
|---|---|
| 1–501 | _(preamble: imports, top-level declarations)_ |
| 502–2122 | PATTERN section |
| 520–531 | ↳ Notes: free text saved + exported with the beat; auto-shown when the |
| 533–535 | ↳ Meter + swing line: the two most important hidden facts, one line, |
| 537–575 | ↳ Gesture legend (hidden by default — "Gesture help" in ⋮) |
| 577–597 | ↳ Opening section header (the opening grid renders above the loop) |
| 599–742 | ↳ Grid |
| 744–767 | ↳ Under the grid: + Track, Reset zoom, and the one-line tool hint |

**Web**

`chorect-web/src/app/sambaLooperUI.ts` — 1611 lines

| Lines | Section |
|---|---|
| 1–116 | _(preamble: imports, top-level declarations)_ |
| 117–565 | rectangle select + copy/paste of strikes (web only) |
| 567–1009 | PATTERN section |
| 622–663 | ↳ grids: the opening (when present) sits ON TOP, separated from the |
| 1011–1611 | BLOCKS view |

### Screens.kt + Shell.kt + MainActivity.kt  ↔  ui.ts + loopUI.ts

**Kotlin**

`app/src/main/kotlin/app/guitar/app/Screens.kt` — 1404 lines

| Lines | Section |
|---|---|
| 1–88 | _(preamble: imports, top-level declarations)_ |
| 89–135 | FRETBOARD SHEET (Chord / Scale / Strum in one) |
| 137–209 | CHORD CONTROLS |
| 211–273 | SCALE CONTROLS |
| 275–304 | STRUM (PICK) CONTROLS |
| 306–869 | SETTINGS SHEET (Sheet.Options) |
| 871–1366 | LOOP SCREEN (full-screen, not a sheet) |
| 1368–1404 | helpers |

`app/src/main/kotlin/app/guitar/app/Shell.kt` — 492 lines

_(no section markers)_

`app/src/main/kotlin/app/guitar/app/MainActivity.kt` — 799 lines

| Lines | Section |
|---|---|
| 1–197 | _(preamble: imports, top-level declarations)_ |
| 198–366 | RECORD_AUDIO runtime permission |
| 368–412 | System Back (GUI_DESIGN.md §3.3) |
| 414–446 | Tool bottom sheets (drag up from the bottom; scrollable) |

**Web**

`chorect-web/src/app/ui.ts` — 2068 lines

| Lines | Section |
|---|---|
| 1–382 | _(preamble: imports, top-level declarations)_ |
| 383–531 | ↳ Back button, URL hash, Escape (GUI_DESIGN.md §3.3) |
| 533–546 | ↳ derived |
| 548–598 | ↳ saved session (session.ts) |
| 600–933 | ↳ render |
| 935–980 | ↳ nav: 4 tabs + More, shared by the wide rail and narrow tab bar |
| 982–1179 | ↳ fretboard view |
| 1181–1191 | ↳ Tone sheet access |
| 1193–1236 | ↳ More sheet |
| 1238–1641 | ↳ control sheets |
| 1435–1442 | ↳ ↳ Personalize (theme / accent / tabs & order moved into the collapsed |
| 1444–1480 | ↳ ↳ Instrument (unchanged) |
| 1482–1507 | ↳ ↳ Behavior (unchanged, minus the dark-theme switch — moved to Personalize) |
| 1509–1523 | ↳ ↳ Instrument volume: balances the played instrument against the drum machine, |
| 1525–1531 | ↳ ↳ Tuner (A4 reference only; ring sustain/strum spread moved to Tone sheet in T6) |
| 1533–1536 | ↳ ↳ Data (the ONLY place recorded practice history can be deleted) |
| 1538–1540 | ↳ ↳ Look & tabs (collapsed by default; last section on purpose) |
| 1857–2018 | ↳ tuner screen |
| 2020–2068 | tuner dial drawing (ported from TunerScreen.drawDial) |

`chorect-web/src/app/loopUI.ts` — 291 lines

_(no section markers)_

### AppState.kt  ↔  appState.ts + loopState.ts

**Kotlin**

`app/src/main/kotlin/app/guitar/app/AppState.kt` — 1296 lines

| Lines | Section |
|---|---|
| 1–161 | _(preamble: imports, top-level declarations)_ |
| 162–213 | Per-sound runtime EQ (Task 3) |
| 215–230 | Per-sound reverb amount (0..1 send) |
| 232–456 | Melodic-instrument volume (guitar / cavaquinho) |
| 458–679 | transports (D1) |
| 681–807 | "Build by degree" panel state |
| 810–836 | Pick mode |
| 838–937 | Play mode: sweep-to-strum + quick chord slots |
| 939–980 | Sheet / display-mode interactions |
| 982–1190 | Loop transport |
| 1192–1217 | Saved session: last screen + every screen's choices (Session.kt) |
| 1219–1296 | Settings → Data → Export / Import (review E7) |

**Web**

`chorect-web/src/app/appState.ts` — 1316 lines

| Lines | Section |
|---|---|
| 1–325 | _(preamble: imports, top-level declarations)_ |
| 326–335 | reactivity |
| 337–362 | persistence |
| 363–556 | transports (D3) |
| 558–782 | Settings → Data → Export / Import (review E7) |
| 784–938 | Saved session: last screen + every screen's choices (session.ts) |
| 940–944 | timbre |
| 946–1020 | instrument / tuning |
| 1022–1087 | simple setters |
| 1089–1133 | sound (sampled-guitar bank selection) |
| 1135–1159 | per-sound EQ |
| 1161–1173 | per-sound reverb |
| 1175–1186 | position scroller |
| 1188–1199 | sheets |
| 1201–1214 | audio actions |
| 1216–1246 | pick mode |
| 1248–1306 | play mode: sweep-to-strum + quick chord slots |
| 1308–1313 | derived |

`chorect-web/src/app/loopState.ts` — 324 lines

| Lines | Section |
|---|---|
| 1–74 | _(preamble: imports, top-level declarations)_ |
| 75–165 | editing |
| 167–282 | transport |
| 284–324 | build by degree |

### PercussionPattern.kt + Percussion.kt  ↔  percussion.ts

**Kotlin**

`theory/src/commonMain/kotlin/app/guitar/theory/PercussionPattern.kt` — 1079 lines

| Lines | Section |
|---|---|
| 1–545 | _(preamble: imports, top-level declarations)_ |
| 546–716 | Study rhythms. 2 bars of 2/4 on a 16th grid unless noted; single |

`theory/src/commonMain/kotlin/app/guitar/theory/Percussion.kt` — 122 lines

| Lines | Section |
|---|---|
| 1–47 | _(preamble: imports, top-level declarations)_ |
| 48–66 | Kit instruments — voices match the bundled WAVs. |
| 68–112 | Brazilian + Latin additions (sourced from the Latin Percussion pack). |

**Web**

`chorect-web/src/theory/percussion.ts` — 951 lines

| Lines | Section |
|---|---|
| 1–26 | _(preamble: imports, top-level declarations)_ |
| 27–43 | The original four (default kit) — voices match the bundled WAVs. |
| 45–528 | Brazilian + Latin additions (sourced from the Latin Percussion pack). |
| 530–776 | Northeastern-Brazilian grooves (xote / baião / forró / xaxado / arrasta-pé). |
| 778–786 | Study rhythms. 2 bars of 2/4 on a 16th grid unless noted; single |
| 788–826 | Beat file (export / import) |
| 828–951 | Timing |

<!-- arch_index:end -->

---

## 3. Domain glossary

**Instruments and tunings**
- **Cavaquinho / cavaco** — small 4-string Brazilian/Portuguese guitar used in samba and choro. Two tunings in the app: **DGBe** (Portuguese; same intervals as the guitar's top 4 strings, an octave up) and **DGBD** (Brazilian, D4 G4 B4 D5; the code calls it re-entrant: the top string falls back to D instead of continuing to E).
- **Re-entrant tuning** — a string tuned back down instead of continuing the regular interval pattern.
- **A4 reference** — tuner pitch standard, configurable (default 440 Hz).

**Chords and voicings**
- **Voicing** — a concrete choice of which notes/strings/frets sound a chord. `ChordShape` holds one (frets per string, −1 = muted).
- **CAGED** — the guitar system of five movable shapes named after the open C, A, G, E, D chords; also the five scale **positions** / **boxes** derived from them (`CagedShapes.kt`, `CagedScales.kt`).
- **Position / box** — a fret window on the neck holding a full scale or shape.
- **Triad** — 3-note chord; the triads drill groups them by 3-string sets.
- **Inversion** — which chord tone is in the bass (root position, 1st, 2nd, 3rd).
- **Shell voicing** — root + 3rd + 7th (no 5th); jazz comping skeleton.
- **Guide tones** — the 3rd and 7th of a chord.
- **Upper-structure triad** — a triad played on top of a shell to give the extensions (`ChordDecomposition`).
- **Drop-2** — a close voicing with the 2nd-highest note dropped an octave.
- **Form (cavaquinho)** — a movable cavaquinho chord shape, named by its bass note ("3 in the bass") (`CavaqForms`).
- **Voice leading** — choosing successive voicings with minimal finger movement.

**Harmony and ear training**
- **Degree / Roman numeral** — a chord's scale step in the key (I, ii, V7…). The app answers in degrees, not letter names.
- **Function** — a chord's harmonic role (tonic, subdominant, dominant); songs and sequences are grouped by functional family.
- **Diatonic / advanced (non-diatonic)** — progressions inside the key vs. with borrowed/secondary chords.
- **Quadradinho** — the samba/choro "little square" sequence I – VI7 – ii – V7.
- **Pool / focus** — which set the progression generator draws from (`ProgFocus`: standard, I↔iii, iii vs vi contrast).
- **Practice / Challenge** — untimed exploration vs. a scored, fixed-length quiz with a high-score table.
- **Reveal** — showing a slot's answer card after the user commits a guess.
- **Drill** — the Ear tab that replays the progressions the user missed most, verbatim.
- **Rendition** — the exact key + per-bar pitches the user heard; saved on a miss so the drill replays it unchanged.
- **Workout** — the 12-month real-song ear-training curriculum (`EarWorkout`): months → weeks → sessions.
- **Spiral curriculum** — topics recur at rising difficulty, rather than one-and-done.
- **Note2Chord** — drill: a chord, then a single non-chord tone on top; name its degree label.
- **Flavor** — drill: name the chord type/extension (maj7, m7, 9…) heard on a degree.
- **Aug/Dim** — drill: augmented vs. diminished triad.
- **Car mode** — hands-free ear-training loop with spoken answers and a lead-in beep.

**Rhythm and drums**
- **Slot** — one cell of a time grid. In the drum machine, one 16th (or the meter's division) step; in the looper, one beat (`LoopSlot`) of a bar.
- **Meter / division** — bars, beats per bar and steps per beat of a percussion loop (`PercussionMeter`).
- **Cell value (raw)** — a pattern cell packs voice + accent + dynamics: `raw = voice + 100·accent + 1000·dynLevel`.
- **Voice** — one sound of an instrument (e.g. surdo open / muted bass / tap).
- **Accent / dyn (dynamics)** — articulation contrast within one track (ghost, normal, accent). Not track balance — that is the mixer's track volume.
- **Swing / swing model** — micro-timing offsets per step (`SwingModel`: Default, Hemiola, Brazilian, Static).
- **Opening (entrada)** — a one-shot intro pattern played once before the loop.
- **Block** — a grid of tracks × phrase columns; playback steps column by column (`DrumBlocks`).
- **Phrase** — one instrument's chunk of a preset (one block cell); also a generated multi-bar rhythm in the Rhythm tab (`RhythmPhrases`).
- **Rhythmic unit** — a one-beat figure (e.g. 8th + two 16ths) taught in the Rhythm tab.
- **Lookahead scheduler** — wakes ahead of each onset and queues audio at an exact sample time, so UI jitter never moves a hit.
- **Surdo** — large bass drum, the samba pulse (strong beat on 2).
- **Pandeiro** — Brazilian frame drum with jingles.
- **Tamborim** — small high frame drum played with a stick; carries the teleco-teco.
- **Teleco-teco** — the classic samba tamborim/cavaquinho rhythmic figure.
- **Partido alto** — a samba style and its characteristic syncopated rhythm pattern.
- **Agogô, cuíca, caxixi, ganzá (shaker), reco-reco (guiro)** — other Brazilian kit instruments; the kit also has Latin percussion (conga, bongo, timbales, claves, cowbell …).
- **Clave / tresillo** — the Afro-Cuban 3-2/2-3 key pattern and its 3+3+2 cell.
- **Xote / baião / forró / xaxado / arrasta-pé** — Northeastern-Brazilian grooves in the built-in library.

**App structure**
- **Sheet** — a bottom sheet (Fretboard tools, Settings, Tone, More).
- **Transport dock** — the shared Play/Stop + tempo strip on Ear / Rhythm / Loop.
- **Session / SessionPart** — the saved last screen + each screen's choices.
- **Song pack** — the user's sideloaded folder of song JSONs (lyrics); never shipped in the APK or the site.
- **Lockstep** — every behaviour change lands on Android and web in the same commit (see `CLAUDE.md`).
