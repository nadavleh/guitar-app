# Chorect — architecture map

Three parts: (1) the Kotlin ↔ TypeScript file-pair map, (2) the big-file section index, (3) a domain glossary.

> **Line ranges drift with every edit.** Section 2 is generated: run `python tools/arch_index.py --write` from the repo root to refresh it (`--check` exits 1 when it is stale). Sections 1 and 3 are hand-maintained: when you add, rename or delete a source file, update its row in section 1 in the same commit.

Paths are relative to these roots:

| Short | Kotlin root | Short | Web root |
|---|---|---|---|
| `theory/` | `theory/src/main/kotlin/app/guitar/theory/` | `web/theory/` | `chorect-web/src/theory/` |
| `audio/` | `audio/src/main/kotlin/app/guitar/audio/` | `web/audio/` | `chorect-web/src/audio/` |
| `app/` | `app/src/main/kotlin/app/guitar/app/` | `web/app/` | `chorect-web/src/app/` |

Tests: Kotlin in `theory/src/test/` and `audio/src/test/` (JUnit, tagged); web in `chorect-web/test/verify/<area>.ts` (runner `chorect-web/test/verify.ts`). `app/` has no test source set.

---

## 1. File-pair map

File names are not 1:1. Several Kotlin files collapse into one TS file (`chords.ts`, `core.ts`, `ui.ts`, `percussion.ts`). "—" = no twin; the reason is given.

### 1a. Theory engine (pure, no UI, no Android)

| Kotlin (`theory/`) | Web (`web/theory/`) | Purpose |
|---|---|---|
| `PitchClass.kt`, `Interval.kt`, `Note.kt`, `NoteSpeller.kt`, `Accidental.kt`, `Fretboard.kt`, `Tuning.kt`, `Instrument.kt` | `core.ts` | Value types: pitch class, interval, MIDI note, spelling, fret positions, tuning, instrument (fret-span policy). |
| `Tunings.kt` | `tunings.ts` | Preset and default tunings per instrument (guitar, cavaquinho DGBe / DGBD). |
| `TuningCodec.kt` | — | Text codec for persisting a custom tuning in DataStore. Web persists tunings as JSON in `appState.ts`, so it needs no codec. |
| `UserDataBundle.kt` | `userData.ts` | Settings → Data export/import file (`chorect-user-data` v1, review E7): one JSON of all user data, the same bytes on both platforms (shared fixture `tools/fixtures/user-data-v1.json`), plus its summary and score/miss merges. `MiniJson` (Kotlin only) is its reader/writer. Storage mapping: `TuningRepository.exportUserData/importUserData` ↔ `AppState.exportUserData/importUserData` (web). |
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
| `Percussion.kt`, `PercussionPattern.kt` | `percussion.ts` | Percussion instruments/voices, the pattern model (meter, cells, accent/dyn encoding), built-in grooves and study rhythms, beat/phrase/block file formats, swing timing. |
| `DrumBlocks.kt` | `drumBlocks.ts` | Blocks: tracks × phrase columns for the drum machine. |
| `PercussionRender.kt`, `WavFile.kt` | `percussionRender.ts` | Offline mixdown of a loop + 16-bit WAV writer ("Export WAV"). |
| — | `random.ts` | Injectable RNG mirroring the slice of `kotlin.random.Random` the ear-training code uses (Kotlin has it built in). |
| — | `index.ts` | Barrel re-export of the theory modules (TS module plumbing; Kotlin needs none). |
| `tools/EmitCavacoShapes.kt` | — | JVM CLI: emits cavaquinho G-shapes JSON for `tools/build_cavaco_chord_pdf.py` (`./gradlew.bat :theory:emitCavacoShapes`). Build tool, not app code. |
| `tools/RenderPercussion.kt` | — | JVM CLI front-end for `PercussionRender`: pattern → WAV without a device. Build tool, not app code. |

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
| `TuningRepository.kt` | `appState.ts` (persistence section) | Persistence (DataStore): settings, challenge results/high scores. Despite its name it stores every setting (see backend review G5). Web uses `localStorage`. |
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

`app/src/main/kotlin/app/guitar/app/EarTrainingScreen.kt` — 3734 lines

| Lines | Section |
|---|---|
| 1–581 | _(preamble: imports, top-level declarations)_ |
| 582–1065 | Progression view |
| 1067–1161 | Note2Chord view |
| 1163–1309 | Chord Flavor view (#5) |
| 1311–1509 | Per-tab Challenge views (#3) |
| 1511–2182 | Progression Challenge view |
| 2184–2357 | #2  Advanced (non-diatonic) progressions |
| 2359–2497 | #3  Inversions trainer |
| 2499–2647 | #4  Augmented vs Diminished trainer |
| 2649–2987 | #6  Interval identification (ascending / descending) |
| 2989–3090 | Drill — repeat progressions the user misses most, with voicing control |
| 3092–3165 | Stats — per-kind challenge history (recorded on every completed challenge) |
| 3167–3734 | Progression library — the pools the trainer draws from (major / minor / advance… |

`app/src/main/kotlin/app/guitar/app/EarWorkoutView.kt` — 313 lines

_(no section markers)_

**Web**

`chorect-web/src/app/earTrainingUI.ts` — 2603 lines

| Lines | Section |
|---|---|
| 1–162 | _(preamble: imports, top-level declarations)_ |
| 163–262 | Signal restructure (T9): sub-mode chips, generator summary/sheet, |
| 264–970 | Car mode (hands-free progression drill) |
| 335–362 | ↳ top bar |
| 364–407 | ↳ the slots |
| 409–414 | ↳ round dots |
| 416–462 | ↳ the thumb-sized actions |
| 972–1098 | shared widgets |
| 1100–1311 | Progression (practice) |
| 1253–1263 | ↳ Reveal cards first: Key & Mode hint, then the 4 bars |
| 1265–1291 | ↳ Action strip directly under the cards |
| 1313–1616 | Progression Challenge |
| 1350–1356 | ↳ Plain one-line counter (v2.64): the progress ring + per-question dot |
| 1358–1437 | ↳ Compact core (v2.63, tightened v2.64): everything touched on every |
| 1618–1716 | Advanced progressions |
| 1718–1780 | Note2Chord |
| 1782–1872 | Flavor |
| 1874–1946 | Inversions |
| 1948–2034 | Aug / Dim |
| 2036–2228 | #6 Interval identification |
| 2230–2273 | Drill (mistake repetition) |
| 2275–2603 | Workout — the first-2-months real-song curriculum (EarWorkout data; spec docs/s… |
| 2455–2465 | ↳ The twelve months, each with its four weeks |

### EarTrainingState.kt  ↔  earTrainingState.ts

**Kotlin**

`app/src/main/kotlin/app/guitar/app/EarTrainingState.kt` — 3054 lines

| Lines | Section |
|---|---|
| 1–96 | _(preamble: imports, top-level declarations)_ |
| 97–129 | Voicing / variety options (apply to progression playback & generation) |
| 130–263 | Progression trainer |
| 265–442 | ← Previous history (practice only) |
| 444–592 | Library preview player |
| 594–599 | Mistake Drill |
| 601–808 | Workout tab view state |
| 810–922 | Note2Chord trainer |
| 924–960 | Note2Chord Challenge (scored rounds) |
| 962–1070 | Progression Challenge ([challengeTotal]-question quiz) |
| 1072–1132 | #8/#9: gamified per-bar answering |
| 1134–1409 | #4/#5: question history so the user can step back and forward |
| 1411–1516 | #6: degree-keyboard answering |
| 1518–1715 | #5 Chord Flavor trainer |
| 1717–1750 | Flavor Challenge (scored rounds) |
| 1752–1805 | #2 Advanced (non-diatonic) progressions |
| 1807–2242 | Car mode (hands-free progression drill) |
| 2244–2392 | #3 Inversions trainer |
| 2394–2516 | #4 Augmented vs Diminished trainer |
| 2518–2638 | #6 Interval identification (ascending/descending) |
| 2640–2947 | Interval REFERENCE playback (Theory tab / song-refs dialog) |
| 2949–3041 | Saved settings (restored on launch) |

**Web**

`chorect-web/src/app/earTrainingState.ts` — 2718 lines

| Lines | Section |
|---|---|
| 1–203 | _(preamble: imports, top-level declarations)_ |
| 204–455 | Progression trainer |
| 457–534 | Library preview player |
| 536–738 | Mistake Drill |
| 740–835 | Note2Chord |
| 837–861 | Note2Chord Challenge |
| 863–1002 | Progression Challenge |
| 1004–1278 | question history so the user can step back and forward |
| 1280–1356 | degree-keyboard answering |
| 1358–1524 | Chord Flavor |
| 1526–1580 | Advanced progressions |
| 1582–1985 | Car mode (hands-free progression drill) |
| 1987–2094 | Inversions |
| 2096–2187 | Aug vs Dim |
| 2189–2365 | #6 Interval identification |
| 2367–2599 | Interval REFERENCE playback (Theory tab / song-refs sheet) |
| 2601–2625 | shared playback helpers |
| 2627–2718 | Saved settings (restored on launch) |

### EarWorkout.kt  ↔  earWorkout.ts

**Kotlin**

`theory/src/main/kotlin/app/guitar/theory/EarWorkout.kt` — 2093 lines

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

`theory/src/main/kotlin/app/guitar/theory/EarTraining.kt` — 1163 lines

| Lines | Section |
|---|---|
| 1–276 | _(preamble: imports, top-level declarations)_ |
| 277–442 | Common progressions |
| 444–964 | Advanced (non-diatonic) progressions |
| 1007–1067 | Diatonic source: the target is a scale degree of the key |
| 1069–1112 | Scale-STEP boxes: a target named by its semitones above the tonic (0..12) |

**Web**

`chorect-web/src/theory/eartraining.ts` — 1049 lines

| Lines | Section |
|---|---|
| 1–394 | _(preamble: imports, top-level declarations)_ |
| 395–851 | Advanced (non-diatonic) progressions |
| 853–968 | Interval-identification trainer (#6) |
| 970–1004 | Diatonic source: the target is a scale degree of the key |
| 1006–1049 | Scale-STEP boxes: a target named by its semitones above the tonic (0..12) |

### SambaLooperScreen.kt  ↔  sambaLooperUI.ts

**Kotlin**

`app/src/main/kotlin/app/guitar/app/SambaLooperScreen.kt` — 2067 lines

| Lines | Section |
|---|---|
| 1–287 | _(preamble: imports, top-level declarations)_ |
| 288–2067 | PATTERN section |
| 310–363 | ↳ Section header: Save / Clear / Erase / Accent / Notes |
| 365–411 | ↳ Beat header: current beat name + tempo (set by Load / Save / Import) |
| 413–424 | ↳ Notes: free text saved + exported with the beat; auto-shown when the |
| 426–529 | ↳ Compact single-row toolbar |
| 531–565 | ↳ Gesture legend (hidden by default — "Show gesture help" in ⋯ More) |
| 567–576 | ↳ Loop setup: bars / time signature / division + translate — collapsed by |
| 578–598 | ↳ Opening section header (the opening grid renders above the loop) |
| 600–748 | ↳ Grid |
| 750–843 | ↳ Compact card: swing / tap-tempo / zoom |

**Web**

`chorect-web/src/app/sambaLooperUI.ts` — 1507 lines

| Lines | Section |
|---|---|
| 1–82 | _(preamble: imports, top-level declarations)_ |
| 83–429 | rectangle select + copy/paste of strikes (web only) |
| 431–881 | PATTERN section |
| 539–607 | ↳ grids: the opening (when present) sits ON TOP, separated from the |
| 883–1507 | BLOCKS view |

### Screens.kt + Shell.kt + MainActivity.kt  ↔  ui.ts + loopUI.ts

**Kotlin**

`app/src/main/kotlin/app/guitar/app/Screens.kt` — 1420 lines

| Lines | Section |
|---|---|
| 1–89 | _(preamble: imports, top-level declarations)_ |
| 90–140 | FRETBOARD SHEET (Chord / Scale / Strum in one) |
| 142–222 | CHORD CONTROLS |
| 224–294 | SCALE CONTROLS |
| 296–325 | STRUM (PICK) CONTROLS |
| 327–867 | SETTINGS SHEET (Sheet.Options) |
| 869–1382 | LOOP SCREEN (full-screen, not a sheet) |
| 1384–1420 | helpers |

`app/src/main/kotlin/app/guitar/app/Shell.kt` — 492 lines

_(no section markers)_

`app/src/main/kotlin/app/guitar/app/MainActivity.kt` — 740 lines

| Lines | Section |
|---|---|
| 1–237 | _(preamble: imports, top-level declarations)_ |
| 238–406 | RECORD_AUDIO runtime permission |
| 408–440 | Tool bottom sheets (drag up from the bottom; scrollable) |

**Web**

`chorect-web/src/app/ui.ts` — 1811 lines

| Lines | Section |
|---|---|
| 1–363 | _(preamble: imports, top-level declarations)_ |
| 364–377 | ↳ derived |
| 379–429 | ↳ saved session (session.ts) |
| 431–737 | ↳ render |
| 739–784 | ↳ nav: 4 tabs + More, shared by the wide rail and narrow tab bar |
| 786–982 | ↳ fretboard view |
| 984–994 | ↳ Tone sheet access |
| 996–1039 | ↳ More sheet |
| 1041–1392 | ↳ control sheets |
| 1237–1244 | ↳ ↳ Personalize (theme / accent / tabs & order moved into the collapsed |
| 1246–1281 | ↳ ↳ Instrument (unchanged) |
| 1283–1299 | ↳ ↳ Behavior (unchanged, minus the dark-theme switch — moved to Personalize) |
| 1301–1315 | ↳ ↳ Instrument volume: balances the played instrument against the drum machine, |
| 1317–1323 | ↳ ↳ Tuner (A4 reference only; ring sustain/strum spread moved to Tone sheet in T6) |
| 1325–1328 | ↳ ↳ Data (the ONLY place recorded practice history can be deleted) |
| 1330–1332 | ↳ ↳ Look & tabs (collapsed by default; last section on purpose) |
| 1603–1761 | ↳ tuner screen |
| 1763–1811 | tuner dial drawing (ported from TunerScreen.drawDial) |

`chorect-web/src/app/loopUI.ts` — 286 lines

_(no section markers)_

### AppState.kt  ↔  appState.ts + loopState.ts

**Kotlin**

`app/src/main/kotlin/app/guitar/app/AppState.kt` — 1217 lines

| Lines | Section |
|---|---|
| 1–160 | _(preamble: imports, top-level declarations)_ |
| 161–212 | Per-sound runtime EQ (Task 3) |
| 214–229 | Per-sound reverb amount (0..1 send) |
| 231–621 | Melodic-instrument volume (guitar / cavaquinho) |
| 623–749 | "Build by degree" panel state |
| 752–778 | Pick mode |
| 780–868 | Play mode: sweep-to-strum + quick chord slots |
| 870–911 | Sheet / display-mode interactions |
| 913–1134 | Loop transport |
| 1136–1217 | Saved session: last screen + every screen's choices (Session.kt) |

**Web**

`chorect-web/src/app/appState.ts` — 980 lines

| Lines | Section |
|---|---|
| 1–293 | _(preamble: imports, top-level declarations)_ |
| 294–303 | reactivity |
| 305–461 | persistence |
| 463–610 | Saved session: last screen + every screen's choices (session.ts) |
| 612–616 | timbre |
| 618–692 | instrument / tuning |
| 694–751 | simple setters |
| 753–797 | sound (sampled-guitar bank selection) |
| 799–823 | per-sound EQ |
| 825–837 | per-sound reverb |
| 839–850 | position scroller |
| 852–863 | sheets |
| 865–878 | audio actions |
| 880–910 | pick mode |
| 912–970 | play mode: sweep-to-strum + quick chord slots |
| 972–977 | derived |

`chorect-web/src/app/loopState.ts` — 324 lines

| Lines | Section |
|---|---|
| 1–74 | _(preamble: imports, top-level declarations)_ |
| 75–165 | editing |
| 167–282 | transport |
| 284–324 | build by degree |

### PercussionPattern.kt + Percussion.kt  ↔  percussion.ts

**Kotlin**

`theory/src/main/kotlin/app/guitar/theory/PercussionPattern.kt` — 1079 lines

| Lines | Section |
|---|---|
| 1–545 | _(preamble: imports, top-level declarations)_ |
| 546–716 | Study rhythms. 2 bars of 2/4 on a 16th grid unless noted; single |

`theory/src/main/kotlin/app/guitar/theory/Percussion.kt` — 122 lines

| Lines | Section |
|---|---|
| 1–47 | _(preamble: imports, top-level declarations)_ |
| 48–66 | Kit instruments — voices match the bundled WAVs. |
| 68–112 | Brazilian + Latin additions (sourced from the Latin Percussion pack). |

**Web**

`chorect-web/src/theory/percussion.ts` — 948 lines

| Lines | Section |
|---|---|
| 1–26 | _(preamble: imports, top-level declarations)_ |
| 27–43 | The original four (default kit) — voices match the bundled WAVs. |
| 45–528 | Brazilian + Latin additions (sourced from the Latin Percussion pack). |
| 530–776 | Northeastern-Brazilian grooves (xote / baião / forró / xaxado / arrasta-pé). |
| 778–786 | Study rhythms. 2 bars of 2/4 on a 16th grid unless noted; single |
| 788–826 | Beat file (export / import) |
| 828–948 | Timing |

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
