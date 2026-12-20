# Chorect redesign v2 — rationale and implementation plan (2026-12-10)

Companion to `docs/design/2026-12-10-redesign-v2.html` (the clickable mockup). Inputs: the GUI review `docs/reviews/2026-12-08-gui-review.md` (its "Owner decisions" are binding), the v1 mockup `docs/design/2026-12-08-redesign-mockup.html`, the current screens on both platforms (v2.105.0), and `docs/ear-training-conversation-digest.md`.

Method tags used throughout: **FITTS** (Fitts's law, thumb zone) · **HICK** (Hick's law, progressive disclosure) · **RECOG** (recognition over recall) · **1TAP** (one-tap path to a core loop) · **MODES** (minimal modes) · **PLACE** (consistent placement) · **FEED** (immediate audio + haptic feedback) · **UNDO** (error prevention + undo) · **A11Y** (accessibility) · **LAND** (landscape play-along).

---

## 1. What changed from v1, and why

| # | Area | v1 (2026-12-08) | v2 (2026-12-10) | Why (method) |
|---|---|---|---|---|
| 1 | Navigation | Five fixed areas (Neck, Ear, Rhythm, Harmony, Library) replacing the user's tabs | **Owner decision kept:** 4 user-picked tabs + More. More is a launcher: Recent row, search, five group headers, and **Edit tabs** (pins) inside it. Long-press any tab opens More in edit mode. | Owner decision; RECOG (recent + groups), HICK (5 groups of 1–4 instead of 12 flat rows), MODES (no separate tab editor) |
| 2 | Settings | Library > Settings page + per-screen Tune icon + Setup sheet | **One gear** in every app bar. It opens this screen's setup first; the last row is "All settings" (the full searchable page). | PLACE (one icon, one spot), HICK (screen options first, global options one level down) |
| 3 | Frame | App bar, tool tabs, body, quick row, dock, area bar | Same bands, but the **quick row is gone**: in-activity controls moved into a bottom "act zone" directly above the dock (answer pad, Next lane, root/quality strips, drum tool row). The top holds status only. | FITTS (everything you press during an activity is in the thumb arc) |
| 4 | Ear entry | Workout checklist as landing page | **Today** tab: a **Continue** card (resumes the last drill, plays Q1 immediately), the 45-min session frame from the digest as a timed checklist, the owner's named bottleneck drill, and **Train ride** for synthetic drills. | 1TAP; RECOG; digest hard preferences (sessions = real songs, synthetic = train only, spoilers behind Reveal) |
| 5 | Progression question | Pad mid-screen; Next in a row above a five-chip quick row; Play in the dock | Read zone on top (progress + 4 bars), act zone at the bottom: **4 × 2 degree pad (58 dp keys)**, then lane `Clear bar · I–V–I · Next` with **Next as the widest button at the right thumb**, then dock with Replay. **Auto-play** each question; **auto-check** after the last bar; Undo snackbar. | FITTS, FEED, UNDO, 1TAP |
| 6 | Practice vs Challenge | Segmented control (two modes) | **One screen**; the status chip toggles `Q 3/10 · 2 ✓` (Scored) ↔ `Free practice`. Car mode becomes **Train ride**. | MODES |
| 7 | Secondary dominants | "7th ▾" key | **V/x** key opens a 5-key row (V/ii … V/vi, with chord names) only when needed; the "Plain chord vs dominant arrow" drill on Today targets the digest's bottleneck (iii/III7, vi/VI7, ii/II7). | HICK; digest |
| 8 | Neck portrait | Horizontal 13-fret neck (~30 × 26 dp cells), chord picker in a two-detent panel | **Vertical 5-fret position window** (58 × 54 dp cells — about 4× the target area), root strip and quality strip **always visible** under it, position ‹ › stepper, tap line names the note and its function. | FITTS, A11Y, 1TAP (any chord in 2 taps, neck never covered) |
| 9 | Neck landscape | Same screen, wider | **Play-along stage**: full 15-fret neck (current window lit, rest dimmed) plus a 150 × 290 dp **NOW / NEXT** panel showing the Looper progression; tapping anywhere on it steps the chord; it follows the Looper by itself when playing. | LAND, FITTS |
| 10 | One degree pad | Separate controls in Ear and Looper | The **same Roman-numeral pad component** answers progressions, fills Looper bars (with chord names) and drives the play-along. | PLACE, RECOG |
| 11 | Mini dock | Proposed, "needs confirmation" | **Owner decision kept**: Drums, Looper, Metronome keep playing across screens; mini dock (44 dp) above the tabs with Open and Stop; Stop shows "Undo" for 3 s. Ear questions still stop on leave. | 1TAP, UNDO |
| 12 | Drums | Tool row + chips + Undo in app bar | Kept from v1; tool row and dock both in the thumb zone; drag paints rows. | FITTS, UNDO |
| 13 | Intervals / Chords | Fixed grid; merged Chords page | Kept; plus long-press audition on every answer key, and the miss card names a song reference. | PLACE, RECOG, FEED |
| 14 | Left-handed | Not covered | Left-handed setting mirrors the action lane and dock (Next and Play swap sides). | FITTS, A11Y |
| 15 | Accessibility | 44 dp targets | **48 dp** minimum hit area everywhere (keys 58 dp), state never by colour alone (✓/✗ + shake + text), Reduce motion follows OS, haptics switchable. | A11Y |

---

## 2. Top user flows — taps before and after

"Today" = the current app v2.105.0, counted from the code. A tap = one deliberate touch; v2's auto-play and auto-check remove the Play and Check taps.

| Flow | Today (v2.105.0) | Taps | v2 | Taps |
|---|---|---|---|---|
| Start a progression challenge and hear Q1 | Ear tab · Challenge · Start · Play | 4 | Ear tab · Continue (auto-play) | 2 |
| Answer one 4-bar question and move on | 4 degrees · Next · Play | 6 | 4 degrees (auto-check) · Next (auto-play) | 5 |
| Hear a degree before answering | More tools · chords/notes · reference button | 3 | long-press the key | 1 |
| Show Cmaj7 on the neck | Fretboard tab (opens sheet) · Chord · C · maj7 · close | 5 | C · maj7 (strips under the neck) | 2 |
| Play a drum beat and look at a chord shape | impossible (leaving Drums stops the beat) | — | Play · Neck tab | 2 |
| Turn on a click while practising | More · Metronome · Play | 3 | click icon in the dock | 1 |
| Open settings for this screen | dialog / sheet / More tools, varies | 2–3 | gear | 1 |
| Undo a drum edit | ⋯ · Undo | 2 | Undo in the app bar | 1 |
| Put Looper in the tab bar | More · Settings · Look & tabs · edit | 4 | long-press a tab · pin Looper | 2 |
| Train-ride drill one-handed | Ear · Challenge · Car mode · Start | 4 | Ear · Train ride | 2 |
| A 10-question challenge, start to score | 4 + 10 × 6 = 64 | 64 | 2 + 10 × 5 = 52 | 52 |

---

## 3. Prioritised implementation list (both platforms, lockstep)

Effort: **S** = under a day for one agent on both platforms, **M** = 1–3 days, **L** = more.

**Precondition.** A parallel run ("chorect-backend-fixes") is implementing GUI-review items 1–7: Back handling (Android `BackHandler`, web hash routing — `chorect-web/src/app/route.ts` already exists), the `GUI_DESIGN.md` rewrite, a shared app bar, dissolving the progression "More tools" fold, the Drums toolbar rework, component consolidation and haptics. **Batch 0 must read what landed** and only fill gaps; later batches build on those components (`AppBar`, `SetupSheet`, haptics helper) rather than duplicating them.

Each batch builds, passes `./gradlew.bat test :app:assembleDebug` and the web CI (`tsc --noEmit` + `npm run verify`), and ships on its own, in this order, one branch per batch (`redesign-v2/NN-name`).

| Batch | Title | Effort | Android (Kotlin, `app/src/main/kotlin/app/guitar/app/`) | Web (TypeScript, `chorect-web/src/`) | Done when |
|---|---|---|---|---|---|
| 00 | Baseline + GUI_DESIGN v2 | S | Audit what the backend run shipped for review items 1–7; no code unless a gap. | Same audit for `app/`, `style.css`. | `GUI_DESIGN.md` describes v2 (frame, act zone, gear, More launcher, degree pad, mini dock, tokens, 48 dp rule, method per rule). |
| 01 | Shared components | M | New `Components.kt` (or extend what batch 00 found): `ActZone` container, `DegreePad` (I–vii° + V/x row, tap = answer, long-press = audition, `names` flag), `ActionLane` (Clear · secondary · Next, mirrors when left-handed), `StatusChip`, 48 dp min hit modifier; haptics helper hooked to `CONFIRM/REJECT/TICK/LONG_PRESS`. | Same in `app/dom.ts` (+ `icons.ts` for gear, pin, train, V/x chevron), tokens and `.key/.lane/.actzone` classes in `style.css`. | Components used by at least one screen each side; `prefers-reduced-motion` + `ANIMATOR_DURATION_SCALE` honoured. |
| 02 | One gear + More launcher | M | `Shell.kt` (More overlay → grouped launcher with Recent, search, Edit-tabs pins, long-press on `TabBarItem` opens edit mode; group = `TabDest` → group map, enum names unchanged), `MainActivity.kt` (gear in the app bar opens the current screen's setup sheet with "All settings" row), `Screens.kt` (Options sheet becomes the full Settings page with search + 7 sections), `AppState.kt` (recent list pref). | `app/ui.ts` (tab bar, More overlay, gear, settings page), `app/appState.ts` (recent pref), `app/route.ts` (settings route). | Settings reachable only via gear; tab order pref migrates unchanged; max-4 pin guard. |
| 03 | Ear: Today tab + tool tabs | M | `EarTrainingScreen.kt` (sub-mode chips → tool tabs Today · Progressions · Intervals · Chords · Review; Car → "Train ride"), `EarWorkoutView.kt` (Today: Continue card, session frame checklist, bottleneck drill card, Train ride card; spoilers stay behind Reveal), `EarTrainingState.kt` (last-drill memory for Continue; bottleneck-drill preset = plain vs dominant-arrow progressions). **Read the digest first.** | `app/earTrainingUI.ts` (`workoutView()` + tab strip), `app/earTrainingState.ts` (same fields). `theory/earWorkout.ts` only if the session frame needs new data (mirror `EarWorkout.kt`). | Ear tab → Continue plays Q1 (2 taps); every sub-mode reachable from the tabs; verify area `ear` green. |
| 04 | Ear: progression act zone | M | `EarTrainingScreen.kt` progression question: bars in the read zone, `DegreePad` + `ActionLane` at the bottom, Replay in the dock, auto-play per question (new pref, default on), auto-check after the last bar + Undo snackbar, tap a bar to re-answer, Scored/Free chip replaces Practice/Challenge segment (state keeps `EarMode`; chip maps to it), Restart/Quit in ⋮ with confirm. `EarTrainingState.kt`: `autoPlay` pref, `undoLastAnswer()`. | `app/earTrainingUI.ts`, `app/earTrainingState.ts` same. Add verify checks for `undoLastAnswer` + auto-check scoring in `test/verify/ear.ts`. | Skip = credit rule unchanged; Kotlin test + web verify for undo/auto-check. |
| 05 | Ear: Intervals, Chords, Review on the act zone | M | `EarTrainingScreen.kt`: Intervals fixed 4×3 grid with long-press audition, song ref in the miss card; Chords page with Type segmented (Note→Chord, Flavor, Inversions, Aug/Dim) over the existing sub-modes; Review = Drill list · Misses · Stats tabs (stats dialog content moves here). | `app/earTrainingUI.ts`, `app/statsOverlay.ts` (content reused in Review). | No sub-mode lost; stats deletion only in Settings › Data. |
| 06 | Neck portrait: vertical window + strips | L | `FretboardView.kt` (vertical orientation: strings as columns, 5-fret window, position stepper, vertical swipe moves the window; left-handed mirrors columns), `Screens.kt` (`FretboardSheet` → on-screen Chord/Scale/Strum/Free segmented + root strip + quality strip in the act zone; sheet removed), `MainActivity.kt` (home layout, tap line). | `app/fretboardCanvas.ts` (vertical mode), `app/ui.ts` (home screen strips), `app/marks.ts` if mark positions need the window. | Any chord in 2 taps; landscape still horizontal; screenshot both orientations. |
| 07 | Mini dock + backing loops across screens | L | `Transport.kt` (mini dock composable; global "what is sounding" query), `MainActivity.kt` (show above the tab bar when the sounding source ≠ current screen), `SambaLooperScreen.kt` / `MetronomeScreen.kt` / `Screens.kt` Loop (remove stop-on-leave for backing sources; Ear keeps stop-on-leave), Stop → Undo snackbar. | `app/transport.ts`, `app/ui.ts`, `app/sambaLooperUI.ts`, `app/metronomeUI.ts`, `app/loopUI.ts`. | Drums play under Neck; two sources show two stop chips + Stop all; wake lock while any source plays. |
| 08 | Looper on the degree pad | M | `Screens.kt` Loop section: bar lane on top, `DegreePad(names = true)` fills the selected bar and advances; long-press bar = duplicate / clear / delete; "Watch on neck" opens the neck peek. | `app/loopUI.ts`, `app/loopState.ts`. | Free-text chord entry still available (Name mode). |
| 09 | Neck landscape play-along | M | `MainActivity.kt` / `Screens.kt` landscape home: full neck + NOW/NEXT panel bound to the Looper progression (tap = next chord; follows playback when playing); rail replaces the tab bar. | `app/ui.ts` (landscape ≥ 720 px wide and height < 480 px), `style.css`. | Panel ≥ 150 × 290 dp; works with Looper stopped (manual step) and playing (auto). |
| 10 | Ear landscape + left-handed mirroring | S | `EarTrainingScreen.kt` landscape: bars left, pad right, Next bottom-right; `ActionLane`/dock mirror on left-handed. | `app/earTrainingUI.ts`, `style.css` (`.lefty` mirroring). | Screenshots both orientations, both handedness. |
| 11 | Drums, Metronome, Tuner, Songs polish | M | `SambaLooperScreen.kt` (tool row in the act zone, drag-paint rows), `MetronomeScreen.kt` (big drag BPM, tap pad), `TunerScreen.kt` (A4 chip stepper, ±5 cent haptic once, keep screen on), `SongsScreen.kt` (concept grouping header, performer shown). | `app/sambaLooperUI.ts`, `app/metronomeUI.ts`, `app/ui.ts` (tuner), `app/songsUI.ts`, `app/wakeLock.ts`. | Only if batch 00 shows the backend run did not already cover the drums part. |
| 12 | Coach marks + gesture guide + version | S | One-time coach marks (long-press to audition, V/x, mini dock, swipe the neck), Settings › About › Gesture guide replays them; version bump. | `app/ui.ts`, `app/earTrainingUI.ts`, `style.css`; version in `appState.ts` + `package.json`. | `app/build.gradle.kts`, `appState.ts`, `package.json` bumped together; APK copied to `releases/` with `-redesign`. |

Notes for the implementer:

- **Tests.** `app/` has no test source set: Compose screens are verified by build + install + screenshot (portrait and landscape). State changes (auto-play pref, `undoLastAnswer`, last-drill memory, recent list, Scored chip → `EarMode`) get unit tests in `theory/` or `audio/` only if they live there; otherwise add web `npm run verify` checks that pin the TS ports to the Kotlin behaviour.
- **Persisted names stay.** `TabDest`, `Sheet`, `EarSubMode`, `EarMode` enum names are persisted; v2 renames labels only ("Car" → "Train ride", "Fretboard" stays the tab label).
- **Ear-training constraints** (digest): no rhythmic dictation, no solfège, no key-centre drill; synthetic progressions are train-ride work; spoilers only behind Reveal; session text never names major/minor.
- **Owner decisions** (review, 2026-12-08): user-picked tabs stay; long-press auditions, tap answers; backing loops play across screens with a mini dock.
