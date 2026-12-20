# Chorect backend review — 2026-12-08

Scope: audio engine and synth models, sequencer timing, theory engine, state, persistence, tests, cross-platform duplication. No GUI/visual items. Read-only review at commit `c177e46` (v2.104.1); nothing was built or run, so every finding is from reading the code. Items marked **(verify)** rest on hand calculation or on a code path I did not trace end to end.

Sampled, not exhaustive: both audio engines and their DSP helpers, the drum looper scheduler on both platforms, the other sequencers' clock code, `ChordShapeGenerator`, `VoiceLeading`, `ChordLibrary.parse`, `TuningRepository.kt`, web `appState.ts` persistence, the timing/lifecycle parts of `EarTrainingState`. Not read: `EarWorkout`, `CagedShapes`, `CavaquinhoShapes`, `ProgressionSongs`, `PercussionPattern` codecs, the song-pack store, the UI files.

Paths are relative to `E:\dev\guitar_app\`. Kotlin audio = `audio/src/main/kotlin/app/guitar/audio/`, Kotlin app = `app/src/main/kotlin/app/guitar/app/`, Kotlin theory = `theory/src/main/kotlin/app/guitar/theory/`, web = `chorect-web/src/`.

Severity: **bug** (wrong behaviour), **perf** (latency, CPU, jank, timing accuracy), **quality** (sound quality, robustness, maintainability). Effort: S < 1 h, M = a few hours, L = a day or more.

---

## Executive summary

1. **The Karplus-Strong synth is out of tune, on both platforms.** The delay line is rounded to an integer and the half-sample delay of the loop's averaging filter is not compensated, so notes run sharp by a pitch-dependent amount (roughly +1 to +20 cents, worst on the cavaquinho's upper range). Chord tones are mistuned against each other, which matters most in the ear-training modes.
2. **The drum looper has no catch-up guard and only one slot of lookahead**, and on Android it runs on the main thread and loads samples lazily inside the scheduling loop. A stall (jank, backgrounded tab, first use of a sample) produces late hits and then a burst of catch-up hits. The metronome already has the guard; the looper does not.
3. **Chord loops (ear progressions, cavaquinho progressions, CAGED trainer) are timed with relative `delay(barMs)`**, with integer-truncated beat lengths. They drift and jitter, unlike the drum machine's absolute schedule.
4. **Android synthesizes every note as a whole buffer before it can sound.** A streaming Karplus-Strong voice would remove the synthesis latency, fix strum spacing, and stop the per-bar multi-megabyte allocations.
5. **Lifecycle gaps:** Android has no audio focus handling, no pause/stop handling, and keeps all app state in a `remember {}` that dies on any non-rotation configuration change. The web app does not react to tab visibility or AudioContext interruption.
6. **Persistence is fragile on both sides:** web load is all-or-nothing inside one `try`, save is unguarded and runs on every slider tick; Android re-decodes every preference on every write and silently drops undecodable saved beats on the next save.
7. **Five sequencers each carry their own copy of the lookahead clock**, and the 3000-line ear-training state has no tests on either platform. A shared, pure, virtual-time-testable sequencer core would remove most of the timing bugs above in one place.
8. `CLAUDE.md` tells every agent to start at `docs/ARCHITECTURE.md`. **That file does not exist** in the tree or in git history.

---

## A. Guitar synth (Karplus-Strong)

### A1. Pitch error from integer delay length — bug — M
- Kotlin `PluckedSynth.kt:52` (`n = (sampleRate / freqHz).roundToInt()`), loop at `:94-106`.
- Web `audio/pluckedSynth.ts:49`, same code.
- The loop writes `damping * 0.5 * (cur + nxt)`, i.e. `x[k] = 0.5·d·(x[k-n] + x[k-n+1])`. The true loop period is therefore `n − 0.5` samples, not `n`. With rounding on top, the period is short by 0 to 1 sample, so the pitch is sharp by up to `1731 / period_in_samples` cents. Hand-computed at 48 kHz **(verify with a test)**: A4 ≈ +9 cents, B4 ≈ +12, G5 ≈ +21, D6 ≈ +15, E2 ≈ +3, E4 ≈ +1. The error changes note to note, so intervals inside a chord are off by up to ~20 cents relative to each other, and the synth disagrees with the sampled banks and the tuner.
- Fix: standard fractional-delay tuning. Target loop delay `D = sampleRate / freq`. Use `n = floor(D − 0.5 − ε)` and put a first-order allpass in the loop with coefficient `C = (1 − δ) / (1 + δ)`, where `δ = D − 0.5 − n` (keep δ in about 0.1..1.1 for stability). The allpass is `y = C·x + x_prev − C·y_prev`, applied to the value written back into the buffer.
- Test to add (both platforms): for MIDI 40..96, synthesize 1 s, estimate pitch (the existing YIN detector with parabolic interpolation, or zero-crossing count over a long window) and assert within ±2 cents. `PluckedSynthTest.kt` and `test/verify/audio.ts` currently only check bounds and determinism.

### A2. Decay time falls steeply with pitch — quality — S/M
- `PluckedSynth.kt:102`, `pluckedSynth.ts` same loop. `damping` (default 0.997, per `Timbre`) is applied once per period, so the amplitude time constant is `−1 / (f · ln d)`: about 4 s at E2 but about 0.28 s at D6, before the averaging filter's own loss. High cavaquinho notes die almost at once while low guitar notes ring far past the bar.
- Fix: specify decay as a T60 in seconds per timbre and derive `d = 10^(−3 / (f · T60))`, optionally with a mild pitch tilt (e.g. T60 ∝ f^−0.3) for realism. Clamp `d ≤ 0.9995`.

### A3. Brightness envelope is tied to note length, not to time — quality — S
- `PluckedSynth.kt:97-99`: `prog = i / numSamples`. The same pluck darkens four times faster when asked for 500 ms than for 2 s, so tone changes with the sustain setting and with tempo in the loopers.
- Fix: drive `extra` from elapsed seconds with a per-timbre time constant (e.g. `extra = bright + (1 − bright)·exp(−t/τ)`).

### A4. Whole-buffer synthesis before playback (Android) — perf — M/L
- `AudioTrackEngine.kt:231-284` (`playNote`), `:311-346` (`playChord`).
- Each note is rendered completely on the single `GuitarAudio-synth` thread, then handed to the mixer. A six-note chord at a 2 s bar is roughly 500k samples of double-precision work and ~2 MB of fresh `FloatArray` per bar. Consequences: (a) the chord starts late by the synthesis time of its first note; (b) strum spacing is wrong, because `delayFrames = strumFrames * i` is counted from the moment each voice is *added*, and voice *i* is added only after voices 0..i have been synthesized — real spacing = strum delay + synthesis time per note; (c) steady allocation pressure during loops.
- Fix: a streaming `KarplusStrongSource : VoiceSource` that keeps the delay line and filter state and renders block by block inside `VoiceMixer.mixBlock`. Excitation setup is one period of samples, so a voice can be added immediately; no large buffers. Then `playChord` adds all voices in one synchronized call, making the strum sample-accurate. Keep `PluckedSynth.synthesize` as a thin wrapper that drains the source, so existing tests and the WAV export keep working.
- Web `engine.ts:329-356` has a milder version: `startNow` is captured before the synchronous synthesis loop, so note 0 starts late while later notes keep their absolute times, shortening the first strum gap. Cheap fix: synthesize all buffers first, then read `ctx.currentTime` and schedule. A proper fix is an `AudioWorklet` voice, which is a larger job.

### A5. Tuner reference tone ignores the A4 setting when a sample bank is active — bug — S
- Kotlin `AudioTrackEngine.kt:290-296`: `playFrequency` rounds to the nearest MIDI note in sample mode.
- Web `engine.ts:316-320`: same.
- With A4 = 432 or 445 Hz and any sampled sound selected, the reference pitch plays at 440-based tuning.
- Fix: compute the playback rate from the exact frequency: `rate = freqHz / midiToFreq(rootMidi)`. Kotlin `SampleSource` needs a constructor taking a rate; web passes the rate straight to `playModernSampleVoice`.

---

## B. Mixer, effects, output (Android) and Web Audio graph

### B1. Output thread is not at audio priority — perf — S
- `AudioTrackEngine.kt:130-136` uses `Thread.MAX_PRIORITY` (nice −8). Android audio threads normally run at `THREAD_PRIORITY_URGENT_AUDIO` (−19).
- Fix: first line of `runOutputLoop()`: `Process.setThreadPriority(Process.THREAD_PRIORITY_URGENT_AUDIO)`. Likely reduces the underrun-driven buffer growth at `:200-209`.

### B2. Voice cap of 16 counts scheduled and releasing voices — bug (audible voice stealing) — S
- `AudioTrackEngine.kt:461` (`MAX_VOICES = 16`), `VoiceMixer.kt:96-106` (`capVoices`).
- A six-string chord, its predecessor still in its release ramp, a handful of drum tails and the next slot's pre-queued hits exceed 16 easily. `capVoices` then releases the "quietest" voice, which can be an audible chord tone or a long surdo tail. Voices still waiting on `remainingDelay` are protected from stealing but still count toward the cap.
- Fix: raise the cap to 48 (mixing cost is trivial), and count only voices with `remainingDelay == 0` and not already releasing when deciding to steal. Add a `VoiceMixerTest` case: 6 pitched + 12 delayed drum voices, assert nothing audible is released.

### B3. Reverb send also raises the dry level — quality — S
- `VoiceMixer.kt:159-169` with `Freeverb.kt:232-244`. The send buses hold a dry copy scaled by `send`; `Freeverb.process` adds its wet signal *into* those buffers; the mixer then adds the whole send bus to the output. Result: output = dry·(1 + send) + wet. The Reverb control changes the dry level too, unlike the web graph (`engine.ts:258-265`, convolver returns wet only).
- Fix: have `Freeverb.process` overwrite the buffers with wet only (or give it separate in/out arrays). Re-balance `wet` afterwards. Update `FreeverbTest`.

### B4. `cutReverb()` hard-clears the tail every bar — quality/perf — S
- Kotlin `VoiceMixer.kt:94` → `Freeverb.clear()` zeroes all comb and allpass state instantly; called every bar from `EarTrainingState.kt:564`, `:2120` and others. A discontinuity in a ringing tail is a click.
- Web `engine.ts:88-93` reassigns the `ConvolverNode` buffer every bar. That forces the browser to rebuild the convolver's internal FFT state each time and also cuts abruptly.
- Fix: add a reverb-return gain and duck it (ramp to 0 over ~10 ms, clear, ramp back) on Android; on web ramp a return `GainNode` to 0 and back over ~15 ms instead of touching the buffer.

### B5. Lock shared between the audio thread and callers — perf — M
- `VoiceMixer.kt`: `mixBlock`, `addAndCap`, `setEq`, `releaseGroup` are all `@Synchronized`. The UI thread or synth thread holding the monitor (for example inside `capVoices`' `minByOrNull`) blocks the output thread. `mixBlock` also allocates an iterator per block (`:124`).
- Fix: single-consumer command queue (`ConcurrentLinkedQueue<MixerCommand>` drained at the top of `mixBlock`), voices owned only by the output thread, index-based loop with swap-remove. Smaller step: keep the lock but replace the iterator with an index loop.

### B6. 16-bit conversion truncates toward zero — quality — S
- `OutputBlock.kt:29-30`: `(l[i] * 32767f).toInt()`. Truncation adds a small distortion on quiet tails.
- Fix: `roundToInt()`, or switch the track to `ENCODING_PCM_FLOAT` and write the float buffers directly, which also removes the conversion loop.

### B7. Limiter attacks instantly — quality — M
- `SoftLimiter.kt:22`: the gain drops to target within one sample, which distorts transients (drum hits over a chord). No look-ahead.
- Fix: 1–2 ms look-ahead delay line with a short attack ramp. Low priority; only audible on loud mixes.

### B8. Per-note logging on the synth thread — perf — S
- `AudioTrackEngine.kt:273-282` builds and logs a string for every note, including a call to `track.playbackHeadPosition`. Gate behind a debug flag or `Log.isLoggable`.

### B9. EQ coefficient changes are abrupt — quality — S
- `ThreeBandEq.kt:74-84`: new coefficients are swapped in mid-stream while a slider is dragged, producing zipper noise. Smooth the gain values over ~20 ms or cross-fade between old and new chains. Web is fine apart from using `.value =` (`engine.ts:190-192`); `setTargetAtTime` would be smoother.

### B10. Sample pitch-shifting uses linear interpolation — quality — S
- `SampleInstrument.kt:41-42`. The WAV decoder was already moved to Catmull-Rom for audible reasons (`WavDecoder.kt:83-91`); the per-voice shifter still uses linear. Use the same 4-point cubic. Web uses the browser's resampler, so this is Android-only (`Lockstep: n/a`).

### B11. Web limiter adds latency — perf — S
- `engine.ts:140-146`: `DynamicsCompressorNode` has a fixed look-ahead (about 6 ms in Chromium) on every sound. If touch-to-sound latency matters more than limiting, replace it with a `WaveShaperNode` soft clip, or bypass it for single-note taps. Measure before changing.

---

## C. Sequencers and timing

### C1. Drum looper has no catch-up guard — bug — S
- Kotlin `SambaLooperState.kt:693-768`: `nextOnsetNanos` only ever advances by slot lengths. After any stall longer than a slot, `delayNanos` clamps to 0 and the loop schedules every missed slot back to back with `delay(0)` — a burst of hits until it has caught up.
- Web `sambaLooperState.ts:755-806`: same; `playSamples` starts past-due hits immediately (`engine.ts:420,435`).
- `MetronomeState.kt:79` already has the guard (`if (now − nextBeat > beat) nextBeat = now`). Port that to the looper on both platforms, and to `BlocksState.kt:232-314` and `RhythmPhraseState.kt:96-108` **(verify those two)**.

### C2. One-slot lookahead on a throttled or busy thread — perf — M
- Kotlin: the scheduler coroutine runs on `rememberCoroutineScope()` (`MainActivity.kt:148`, passed at `AppState.kt:550`), i.e. the main thread. At 140 BPM with swing the shortest slot is well under 100 ms; a recomposition or GC pause longer than that makes hits late.
- Web: the loop sleeps with `setTimeout` (`sambaLooperState.ts:16`). Background tabs clamp timers to 1 s or more, so the groove falls apart as soon as the tab loses focus or the phone screen locks.
- Fix (both): schedule by horizon rather than by slot — each wake-up queues every slot whose onset is earlier than `now + ~150 ms`, remembering the last slot queued. Keep the horizon short so live cell edits still take effect on the next beat. Kotlin: run the scheduling loop on `Dispatchers.Default` and post only playhead updates to Main (Compose snapshot state is safe to read off-thread). Web: drive the wake-ups from a tiny Web Worker `setInterval` (not throttled the same way) and pause cleanly on `visibilitychange` if the tab is hidden for long.

### C3. Drum samples are loaded inside the scheduling loop (Android) — perf — S
- `SambaLooperState.kt:394-401`: `buffer()` reads the asset, decodes, resamples and (for pandeiro) EQs on first use — on the main thread, from inside `scheduleSlot`. The first pass of any groove hitches at each new voice.
- Fix: preload on `Dispatchers.IO` whenever the pattern or track list changes (`loadPattern`, `addInstrument`, `addPresetTrack`, state init), and have `buffer()` return silence for a voice that is still loading, as the web already does (`sambaLooperState.ts:296-305`).

### C4. Scheduling relative to "whenever the mixer next runs" (Android) — perf — M
- `playSamplesAt(delayFrames)` (`AudioTrackEngine.kt:353-356`) counts the delay from the first `mixBlock` after the voice is added. The scheduler computes that delay from `System.nanoTime()`. The two clocks are tied only loosely, so every hit carries a jitter of up to one output burst plus thread wake-up time. On devices whose burst is 20 ms that is audible on sixteenths.
- Fix: expose a monotonically increasing `framesMixed` counter from `VoiceMixer` and add `playSamplesAtFrame(absoluteFrame)`. The sequencer then keeps its schedule in frames and never touches the wall clock except to decide when to wake. This is the same model the web already has with `AudioContext.currentTime`.

### C5. Chord loops drift — bug — M
- Kotlin `EarTrainingState.kt:555-568` (progression loop), `:472-481`, `:739-750`, `:2112-2127` (car mode), `CavaqProgState.kt:198-209`, `:314`, `CagedTrainerState.kt:179-203`.
- Web `earTrainingState.ts:389`, `:496`, `:676`, `:1894` and the cavaquinho/CAGED twins.
- Two errors: `beatMs = 60_000L / bpm` truncates (140 BPM → 428 ms, 0.13 % fast), and each bar waits a relative `delay(barMs)`, so every wake-up overshoot accumulates. The car-mode lead-in beeps are sample-scheduled (`:2104-2107`) but the chords that follow are not, so chord 1 does not land exactly one gap after beep 3.
- Fix: absolute schedule (`nextBarNanos += exactBarNanos; delay(nextBar − now)`), plus `playChordAt(..., delayFrames)` in `AudioEngine` / a `when` parameter on the web `playChord`, so the chord onset itself is on the audio clock. Best done as part of C6.

### C6. Five copies of the clock — quality — L
- `SambaLooperState`, `MetronomeState`, `BlocksState`, `RhythmPhraseState` each re-implement "absolute schedule + lookahead + playhead lead", with small differences (only the metronome resyncs; `BlocksState.kt:239` quantises to whole milliseconds). The chord loopers use none of it.
- Fix: one pure `StepSequencer` in `theory/` (and its TS twin) that takes a clock interface (`nowFrames()`, `scheduleAt(frame, event)`, `sleepUntil(frame)`) and an event source. It is unit-testable with a virtual clock: assert exact onset frames across tempo changes, swing, stalls and resync. The platform classes shrink to event sources and playhead observers.

---

## D. Lifecycle and state management

### D1. No audio focus, no pause handling (Android) — bug — M
- No match for `AudioFocus`, `onPause`, `onStop`, `ACTION_AUDIO_BECOMING_NOISY` anywhere under `app/` or `audio/`. A phone call or another music app plays on top of the looper; pulling headphones keeps the groove going on the speaker; pressing Home leaves loops running on a main-thread coroutine that the system may freeze.
- Fix: request `AUDIOFOCUS_GAIN` when a transport starts and stop all transports on loss; register a `BECOMING_NOISY` receiver; stop transports in `onStop` (or add a foreground media service if background play is wanted — a product decision).

### D2. App state does not survive configuration changes (Android) — bug — M
- `MainActivity.kt:179`: `remember { AppState(...) }`. The manifest handles `orientation|screenSize|screenLayout|smallestScreenSize|keyboardHidden` only. A dark-mode switch (`uiMode`), font-scale, locale or density change recreates the Activity: the audio engine is closed, an ear-training challenge in progress and unsaved looper edits are lost.
- Fix: host `AppState` and the engine in a `ViewModel` (scope = `viewModelScope`), release in `onCleared`. As a stopgap add `uiMode|fontScale|density|locale|layoutDirection` to `configChanges`.

### D3. Tab visibility and AudioContext interruption are ignored (web) — bug — S
- No `visibilitychange` or `statechange` listener in `chorect-web/src`. On iOS Safari the context goes to `interrupted` after a call or screen lock and sequencers keep "playing" silently; `ensure()` (`engine.ts:175`) only handles `suspended`.
- Fix: on `statechange` to a non-running state, stop transports and show the play buttons as stopped; on `visibilitychange` → hidden, stop (or rely on C2's worker clock if background play is wanted).

### D4. `release()` differs between platforms (ear training) — bug — S
- Kotlin `EarTrainingState.kt:3025-3040` does not call `libraryStop()`; web `earTrainingState.ts:2707-2717` does. Neither calls `stopIntervalPreview()`. Leaving the screen while a library preview or interval preview is looping keeps it running on Android **(verify the call site of `release()`)**.
- Fix: make both `release()` bodies call `stopLoop`, `libraryStop`, `stopDrill`, `stopIntervalPreview`, then cancel the remaining jobs.

### D5. Tonic-boost path shifts the strum — bug (minor) — S
- `EarTrainingState.kt:242-251` (and the web twin): with `earBoostTonic`, the tonic is played with `playNote` and the remaining notes with `playChord`, whose strum index restarts at 0. The tonic and the next string sound together instead of one strum step apart, and on Android they pass through the synth queue as two jobs.
- Fix: add an optional per-note gain list to `playChord` and send one chord.

### D6. Fire-and-forget audition coroutines — quality — S
- `EarTrainingState.kt:2343`, `:2476` launch untracked jobs wrapping two non-suspending calls. The `scope.launch` adds a frame of latency for no benefit; call the audio methods directly.

---

## E. Persistence

### E1. Web load is all-or-nothing — bug — S
- `app/appState.ts:270-349`: one `try` around every field. A single malformed value (for example `customTunings` whose entry is not an array, which throws at `:318`) aborts the rest of the load: saved beats, blocks, mixer volumes and chord slots stay at defaults. The next `commit()` then writes those defaults back, permanently erasing the user's data.
- Fix: guard each field separately; on any failure copy the raw string to `LS_KEY + ".bak"` before the first save. Add a `schemaVersion` field.

### E2. Web save is unguarded and runs on every change — bug/perf — S
- `appState.ts:479-483`: `commit` = mutate → `save()` → `notify()`. `localStorage.setItem` (`:386`) throws on quota or in some private modes; when it does, `notify()` never runs and the UI stops updating. It also serializes the entire state (all saved beats, misses, scores) synchronously on every slider tick (`setDrumVolume` at `:475`, EQ, reverb).
- Fix: `try/catch` around `setItem`; move `notify()` before the save; debounce saves (~300 ms) and flush on `pagehide`.

### E3. Two tabs overwrite each other (web) — bug (minor) — S
- Whole-blob last-writer-wins. Listen for the `storage` event and reload, or at least merge the map-valued fields.

### E4. Android re-decodes everything on every write — perf — S
- `TuningRepository.kt`: every flow is `dataStore.data.map { decode(prefs[key]) }` (e.g. `:47`, `:297`, `:467`, `:501`, `:527`, `:555`). Any preference write re-emits `data`, so every collected flow re-parses its string — saved beats, scores, presets — even when its own key did not change.
- Fix: `data.map { it[key] }.distinctUntilChanged().map(::decode)` for each flow.

### E5. Slider drags write the DataStore file per event — perf — S
- `SambaLooperState.kt:273-304` (`setMasterVolume`, `setPlayheadLeadMs`, `setVoiceVolume`) launch a `repo.setDrumVolume` per drag event; each is a decode–modify–encode and a full file rewrite, and each triggers E4. Debounce (persist on drag end, or ~300 ms after the last change).

### E6. Undecodable entries are dropped on the next save — bug — S
- `TuningRepository.kt:591-601` (`decodeDrumMap` skips entries that fail `SavedBeat.decode`), then `saveDrumPattern` (`:505-513`) re-encodes only what decoded. One codec regression, or installing an older APK from `releases/`, silently deletes saved beats on the next save. The same pattern applies to tunings (`:57-65`, where a decode failure of the whole map falls back to empty and is then written), blocks and track presets.
- Fix: keep raw lines that fail to decode and write them back unchanged; never replace a map with empty on decode failure — abort the edit instead.

### E7. No export/import of user data — quality — M
- Saved beats, blocks, presets, tunings, scores and the ear-training miss history live only in app storage, in two different formats (delimiter strings on Android, JSON on web). Add one versioned JSON export/import shared by both platforms; it also gives a migration path between the two.

---

## F. Theory engine

### F1. Voice leading is greedy and prices open strings as distance — quality — M
- `VoiceLeading.kt:24-54` (web twin in `theory/chords.ts` or its caller). `pickMinMovement` chooses each chord from the previous one only, so an early cheap move can force an expensive one later. `movementCost` counts `|a − b|` even when one side is an open string, which costs no finger travel.
- Fix: Viterbi over the whole progression (states = candidate shapes per bar, at most ~5 each, so the cost is negligible); for loops, close the cycle by also charging last → first. Treat fret 0 as a fixed small cost rather than a distance. The recent "repeated chords keep their grip" rule becomes a zero-cost self-transition. Add tests comparing total path cost against the greedy result.

### F2. Brute-force generator: latent range bug and no playability filter — bug (latent) / quality — S/M
- `ChordShapeGenerator.kt:64-66`, web `theory/chords.ts:815-817`: `maxAnchor = (lastFret − maxFretSpan).coerceAtLeast(0)` can be below `anchorStart`, so a window exactly `maxFretSpan` frets wide (e.g. 5..8) yields no shapes. No caller currently passes `fretRange` to `shapesFor`, so this is dormant. Fix: `coerceAtLeast(anchorStart)`.
- `isValid` (`:133-188`) accepts shapes with muted strings in the middle of the grip and more than four separately fretted notes. Add: at most one interior mute, and a finger-count check via the existing `Fingering` logic. Only matters where the curated tables have no entry.
- The enumeration (`:190-213`) allocates a list per combination and a `HashSet` per validity check; a 13th chord is on the order of 10^5 combinations. Replace with a depth-first search that prunes on span and uses a pitch-class bitmask. Low priority while curated tables cover the common cases.

### F3. "6/9" chord symbols are rejected — bug (minor) — S
- `ChordLibrary.kt:176-192`: the first `/` is always treated as a slash-bass separator, so `C6/9` fails (bass "9" is not a note). Only `6add9` is recognised (`:48`). Fix: before splitting, test whether the text after the slash parses as a pitch class; if not, try the whole string as a quality, and add `"6/9"` and `"69"` to `ALIASES`. Mirror in `chords.ts`.

### F4. Tuner pitch detector cost — perf — S
- `PitchDetector.kt:38-48`: the YIN difference function is O(window × tauMax), about 3 M multiply-adds per call at a 4096 window and 50 Hz floor. Fine at the current call rate; if the tuner refresh is raised, compute the difference function via FFT autocorrelation or decimate by 2–4 for low strings.

---

## G. Tests and cross-platform duplication

### G1. The largest stateful code has no tests — quality — L
- `EarTrainingState.kt` (3054 lines) and `earTrainingState.ts` (2718), `SambaLooperState`, `BlocksState`, `CavaqProgState` are outside every test source set: `app/` has none, and `test/verify/*.ts` imports only `src/theory`, `src/audio` and one `src/app/woodClick`.
- Fix: move question drawing, grading, miss recording and settings encode/decode out of the state classes into pure functions in `theory/` (both platforms), leaving the state classes as thin holders. The web state classes take injected deps already, so they can also be exercised directly from `verify` with a fake audio engine and fake timers.

### G2. Parity is asserted by hand-written twin tests — quality — M
- The only machine-generated shared fixture is `tools/cavaco_g_shapes.json`. Generalise it: a Gradle task that emits golden JSON (chord shapes per quality and tuning, swing onset tables, built-in grooves, voice-leading picks, ear-workout curriculum) and a `verify` area that asserts the TS engine reproduces each file exactly. This catches the "module with no parity assertion" class that CI cannot see today.

### G3. Longer term: one theory engine — quality — L
- The theory layer exists twice, by hand, at roughly 15k lines each. Compiling the Kotlin `theory` module to JavaScript (Kotlin Multiplatform, already noted as planned for iOS) would remove the TS mirror and the lockstep rule for that layer. Large migration; G2 is the cheap interim.

### G4. Audio tests that are missing — quality — S each
- Pitch accuracy of the synth (A1). Voice cap behaviour with delayed voices (B2). Reverb send leaves dry level unchanged (B3). Sequencer resync after a stall (C1, once C6 exists).

### G5. Housekeeping — quality — S
- `CLAUDE.md` and the memory notes point to `docs/ARCHITECTURE.md` as the file-pair map and big-file index; it is not in the repository. Either restore it or remove the references — agents are currently told to consult a file that is not there.
- `chorect-web/src/app/appState.ts:5` has a mojibake sequence in a comment (a mis-encoded dash).
- `TuningRepository` now stores every setting in the app; rename or split when next touched.

---

## Prioritized top 15

| # | Item | Severity | Effort | Ref |
|---|------|----------|--------|-----|
| 1 | Fractional-delay tuning for the Karplus-Strong synth, with a pitch-accuracy test on both platforms | bug | M | A1 |
| 2 | Catch-up guard in the drum looper (and blocks / rhythm-phrase sequencers) on both platforms | bug | S | C1 |
| 3 | Preload drum samples off the main thread on Android | perf | S | C3 |
| 4 | Web load per-field guards + backup; guard and debounce save | bug | S | E1, E2 |
| 5 | Android: stop dropping undecodable saved beats/tunings on save | bug | S | E6 |
| 6 | Absolute scheduling for chord loops, exact beat lengths, `playChordAt` | bug | M | C5 |
| 7 | Horizon-based lookahead; scheduler off the main thread (Android) and worker-driven (web) | perf | M | C2 |
| 8 | Audio focus, becoming-noisy and `onStop` handling (Android); `statechange` / `visibilitychange` (web) | bug | M | D1, D3 |
| 9 | Streaming Karplus-Strong voice on Android (latency, strum accuracy, allocations) | perf | M/L | A4 |
| 10 | Raise the voice cap and stop counting delayed/releasing voices | bug | S | B2 |
| 11 | `URGENT_AUDIO` priority for the output thread; gate per-note logging | perf | S | B1, B8 |
| 12 | Move `AppState` and the engine into a `ViewModel` | bug | M | D2 |
| 13 | `distinctUntilChanged` on repository flows; debounce slider persistence | perf | S | E4, E5 |
| 14 | Wet-only reverb return and click-free `cutReverb` on both platforms | quality | S | B3, B4 |
| 15 | Shared pure `StepSequencer` with virtual-clock tests; golden-fixture parity tests | quality | L | C6, G2 |

Smaller fixes worth batching with the above: A5 (tuner reference in sample mode), D4 (`release()` parity), F3 (`6/9`), F2 (anchor range), B6 (rounding), G5 (missing `ARCHITECTURE.md`).
