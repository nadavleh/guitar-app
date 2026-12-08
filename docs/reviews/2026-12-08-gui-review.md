# Chorect GUI review and refinement proposal — 2026-12-08

Scope: GUI only (information architecture, layout, gestures, feedback, consistency, discoverability, portrait + landscape, web port). App version reviewed: v2.104.1, both platforms.

Method: static read of the Compose sources in `app/src/main/kotlin/app/guitar/app/`, the web twin in `chorect-web/src/app/` + `chorect-web/src/style.css`, `GUI_DESIGN.md`, the Signal spec (`docs/superpowers/specs/2026-07-10-signal-gui-redesign-design.md`) and `docs/SUGGESTIONS.md`. **The app was not run and no screenshots were taken** — every layout statement below is derived from code, so pixel-level claims (what wraps, what is clipped) should be confirmed on a device before they drive a decision. Line numbers refer to v2.104.1.

Note: `docs/ARCHITECTURE.md`, which `CLAUDE.md` names as the place to start, does not exist in the repo.

---

## 1. Executive summary

The app has outgrown its shell. It started as "a fretboard with tools" and is now thirteen destinations, one of which (Ear training) holds eight sub-modes times three modes, and another (Drums) is a small DAW. The Signal redesign (v2.0.0) gave it a coherent palette and a 4+More tab bar, but everything added since has been fitted in locally — a fold here, an overflow menu there — and the cost now shows in six places.

1. **Navigation is flat and the important things are two taps deep.** Thirteen destinations compete for four tab slots; the other eight or nine sit in an unsorted "More" list together with Settings and Challenge stats. Related tools are split (Drums / Rhythm units / Metronome are three destinations; Loop / Cavaquinho progressions / Decompose are three more).

2. **Each screen draws its own header, and they disagree.** Nine screens carry an ALL-CAPS title plus an outlined `Back` button that duplicates the tab bar. Some have a Tone icon, some a Stats icon, one a Rotate button, one a section dropdown. There is no shared app bar.

3. **System Back is not handled at all on Android.** There is no `BackHandler` anywhere in `app/src/main` — pressing Back on any screen leaves the app. The web has the same gap: `location.hash` is read once at load, never written, and there is no `popstate` listener, so the browser Back button leaves the site.

4. **Controls are buried, and in different ways on every screen.** The progression challenge hides about fifteen controls in a 300 dp `DropdownMenu` labelled "… More tools" (`ChallengeModeFold`, `EarTrainingScreen.kt:322`). Drums hides Save, Undo, loop length, time signature and the gesture help in a "⋯" menu, and puts Swing / Tap tempo / Metronome *below* the grid. Interval settings are an `AlertDialog`; progression settings are a bottom sheet; flavor settings are inline.

5. **There is no component grammar.** `FilterChip` (73 uses) plays five roles: navigation tab, single-choice, multi-choice, on/off toggle, and command button. Segmented controls come in two implementations (16 stock M3, 6 Signal `SegmentedRow`). On/off is a `Switch` in one place, a chip in another, and a filled-vs-outlined button reading "Metronome ✓" in a third. There are 159 `OutlinedButton`s. Direction arrows are typed as text in four glyph families (`◀ ▶`, `← →`, `‹ ›`, `▲ ▼`). Emoji survive in the transport dock and the drum menus although the Signal spec banned them.

6. **The app gives no physical feedback.** Zero haptics, zero animations (no `animate*`, `AnimatedVisibility`, `Crossfade`), no pager, no swipe navigation. Right/wrong answers, step toggles and tab switches all redraw instantly and silently.

Also: `GUI_DESIGN.md` calls itself the single source of truth but still describes the pre-Signal amber/NavRail design (its token table, §4.1 wireframe and §6 "single dark theme only" are all wrong today). It needs a rewrite as step zero, per its own rule.

**The proposal in one paragraph.** Group the thirteen destinations into four fixed *areas* — **Neck, Ear, Rhythm, Harmony** — plus a fifth **Library** slot (Songs, Theory, Tuner, Stats, Settings). Give every screen the same three-band frame: a 48 dp **app bar** (title, context chip, at most three actions, one overflow), a scrollable **body**, and one persistent **transport dock** that follows you between screens. Replace per-screen folds, dialogs and overflow menus with a single pattern: a **"Setup" bottom sheet** per screen, opened from the same app-bar icon everywhere, with the three or four most-used options promoted to an always-visible **quick row**. Move global preferences to a full-screen, searchable **Settings** page. Add a gesture layer (swipe between sub-modes and questions, long-press for secondary actions, drag-paint on the step grid, system Back), a small motion and haptics vocabulary, and a seven-component design system that each control must map to.

---

## 2. Proposed navigation map

### 2.1 Today (for reference)

```
Tab bar (4 user-picked + More)          default: Fretboard · Ear · DrumLoop · Tuner · More
  Fretboard   -> home neck + FretboardSheet (Chord | Scale | Strum) as a modal sheet
  Ear         -> 8 sub-modes (4 chips + "More" dropdown) x Practice/Challenge (+ Car)
  DrumLoop    -> Beat | Blocks
  Loop, Tuner, Decompose, Rhythm, Metronome, Theory, Songs, Practice (guitar), Progressions
  More (modal sheet) -> every untabbed destination, then Challenge stats, then Settings
```

Problems: tab labels collide in meaning ("DrumLoop" / "Loop" / "Rhythm" / "Progressions" / "Practice"); tapping the selected Fretboard tab opens a sheet rather than going home; Settings has no fixed place; Challenge stats is reachable from More and from the Ear header but not from the screens that produce other stats.

### 2.2 Proposed tree

Five fixed areas. The bar still shows five items, but they are *areas*, not a user-picked subset of thirteen, so nothing is ever "in More". The user's customisation moves down one level: each area remembers its last-used tool and lets the user pin a default.

```
[Neck]  [Ear]  [Rhythm]  [Harmony]  [Library]

Neck                                   (home; the instrument)
 ├─ Explore            chord | scale | strum on the free neck      (was Fretboard + FretboardSheet)
 ├─ Practice           CAGED scales + triads (guitar)              (was ScalesTriads)
 │                     Shapes / forms (cavaquinho)                 (was CavaqProgressions > Shapes)
 └─ Decompose          shell + upper triad                          (was Decompose)

Ear
 ├─ Workout            the daily plan — landing page of the area    (was sub-mode chip)
 ├─ Progressions       Practice | Challenge | Car
 │    └─ generator: Diatonic / Advanced / Circle / iii-focus / Library / Drill list
 ├─ Intervals          Challenge (+ Song refs)
 ├─ Chords             Note→Chord | Flavor | Inversions | Aug/Dim   (four sub-modes become one page with a type selector)
 └─ Review             Drill list + Interval misses + Challenge stats (was Drill chip, misses card, stats dialog)

Rhythm
 ├─ Drums              Pattern | Mixer | Blocks                     (was Beat | Blocks; Mixer was a per-track popup)
 ├─ Rhythm reading     Units | Phrases                              (was RhythmUnits)
 └─ Metronome          also available as a dock toggle everywhere

Harmony
 ├─ Looper             chord-progression looper                     (was Loop)
 └─ Sequences          functional sequences on the neck             (was CavaqProgressions > Sequences)

Library
 ├─ Songs              chord sheets
 ├─ Theory             interval song references, reference sheets
 ├─ Tuner              also reachable from the app-bar tuning chip on Neck
 └─ Settings           full-screen, sectioned, searchable (see §3.9)
```

Rules that make the tree work:

- **Area switch = bottom bar (portrait) / left rail (landscape, web >= 720 px).** Five fixed items, same order everywhere. Tapping the already-selected area returns to that area's landing tool and scrolls it to top (standard double-duty).
- **Tool switch inside an area = a tab strip directly under the app bar** (2–5 text tabs, underline indicator, horizontally swipeable — see §4.1). This replaces: the Ear sub-mode chip row + "More" dropdown, the Drums `Beat|Blocks` header pill, the Guitar-practice section dropdown, the Cavaq `Sequences|Shapes` chips and the Rhythm `Units|Phrases` chips. One mechanism instead of five.
- **Mode inside a tool = a segmented control in the body's first row** (Practice | Challenge; Chord | Scale | Strum; Pattern | Mixer | Blocks). Never more than four segments.
- **The landing tool of each area is the last one used**, persisted. Settings > Navigation lets the user pin one instead.
- **Instrument gating stays** (`TabDest.availableFor`): Neck > Practice shows CAGED for guitar and Shapes for cavaquinho; nothing disappears from the bar.
- **Persisted `tab_order` pref** is migrated, not dropped: its first entry decides which area opens at launch. The `TabDest` enum names stay (they are persisted).
- **Tuner** is the one tool people need from anywhere. Besides Library > Tuner, the tuning summary chip in the Neck app bar opens it, and long-press on the Neck area icon jumps to it.

Depth check — taps from a cold start to the five most frequent tasks:

| task | today | proposed |
|---|---|---|
| start a progression challenge | Ear tab, Challenge segment, Start = 3 | Ear, (Progressions is last-used), Start = 2 |
| daily workout | Ear, Workout chip = 2 | Ear = 1 (landing page) |
| load a saved beat and play | DrumLoop, Load…, pick, Play = 4 | Rhythm, beat-name chip, pick, Play = 4 (no change, but Load is no longer in a toolbar that scrolls away) |
| metronome | More, Metronome = 2 (+ sheet dismiss animation) | Rhythm, Metronome tab = 2, or long-press Play on any dock = 1 |
| settings | More, Settings = 2, opens as a half-height modal | Library, Settings = 2, full screen |

---

## 3. Per-screen recommendations

### 3.0 The shared frame (applies to every screen)

```
portrait                                   landscape
┌──────────────────────────────────────┐   ┌────┬────────────────────────────────────────────┐
│ app bar 48dp                         │   │rail│ app bar 40dp   | tool tabs inline in the bar │
│  Title  [context chip]     a1 a2 [⋮] │   │ 64 ├────────────────────────────────────────────┤
├──────────────────────────────────────┤   │ dp │ body                                         │
│ tool tabs 40dp  (if the area has >1) │   │    │                                              │
├──────────────────────────────────────┤   │    │                                              │
│ body (scrolls)                       │   │    ├────────────────────────────────────────────┤
│                                      │   │    │ dock 48dp (single tier)                      │
├──────────────────────────────────────┤   └────┴────────────────────────────────────────────┘
│ quick row 44dp (optional, pinned)    │
│ transport dock 56dp (if tool sounds) │
│ area bar 60dp                        │
└──────────────────────────────────────┘
```

- **App bar** replaces all nine hand-built headers. Left: the tool title in sentence case, `titleMedium`, text colour (not act colour — the act colour should mean "press me"). Then an optional **context chip** that states the one piece of state the user always wants to see (Neck: tuning; Ear: `Q 3/10 · 2 right`; Drums: beat name; Looper: key). Right: at most three icon actions, then a `⋮` overflow. No `Back` button: the area bar is always visible, and system Back works (§4.6).
- **Fixed action slots**, same icon, same position on every screen that has them: `Setup` (Tune icon — opens that screen's setup sheet), `Tone` moves into the dock (it already has a tone chip there; the duplicate header icon goes), `Help` lives in `⋮`.
- **Tool tabs** as described in §2.2.
- **Quick row** is the home of what is today hidden in folds: three to five small controls that are used *during* the activity. Pinned above the dock so they never scroll away. Each screen's quick row is listed below.
- **Transport dock** is one component with one layout (§4.4).
- In landscape the tool tabs fold into the app bar (the title becomes the first tab) and the quick row merges into the dock's free middle, so the body keeps at least 60 % of the short axis. Today a landscape phone (about 360 dp tall) loses 8 dp padding + ~48 dp header + up to two chip rows + dock before content starts.

### 3.1 Neck > Explore (home fretboard)

Today (`MainActivity.kt:367–402`, `Screens.kt:98–326`): StatusBar (wordmark, tuning summary, `↑ LastTool`, Stop, AudioQuick, Tone) → neck → selected-position line → ContextBar. Chord/scale choice is a modal bottom sheet that covers the neck you are choosing for; closing it is the only way to see the result at full size.

Proposed:

```
┌──────────────────────────────────────────────┐
│ Chorect   [Standard · E A D G B e]   ⚙setup ⋮│  app bar; tuning chip -> Tuner / tuning picker
├──────────────────────────────────────────────┤
│ [ Chord | Scale | Strum | Free ]             │  segmented, was hidden in the sheet
├──────────────────────────────────────────────┤
│                                              │
│                 N E C K                      │
│                                              │
│  3   5   7   9   12            fret numbers  │  SUGGESTIONS.md #16
├──────────────────────────────────────────────┤
│ ‹  C  ›  [maj7 ▾]   Positions 2/6  ‹ ›   Aa  │  quick row: root stepper, quality, position, labels
└──────────────────────────────────────────────┘
```

- **Promote the mode selector out of the sheet** onto the screen. `DisplayMode.None` gets a visible name ("Free").
- **Replace the modal sheet with a non-modal, two-detent bottom panel.** Collapsed = the quick row above (root, quality, position stepper, label mode). Dragging it up (or tapping the quality chip) expands to the full root/quality grid at about 45 % height while the neck above shrinks but stays live, so every chip tap is visible on the neck immediately. Web: at >= 960 px the same panel is a right-hand side column.
- **Root as a stepper + 12-chip row, quality as a grouped grid** (Triads / 7ths / Extended / Sus-add) instead of one 16-chip FlowRow that reflows differently per width.
- **Selected-position line merges into the quick row** as a transient replacement (tap a fret → row shows `string 3 · fret 5 · A · 3rd of C` for 3 s, then reverts). Saves a permanent 24 dp line.
- **Remove `↑ LastTool`** — the area bar with last-used tools makes it redundant. The loop `Stop` moves to the mini-dock (§4.4).
- **Strum mode**: per-string mute chips sit on the nut end of each string (tap the string's open-note label on the canvas) instead of a separate chip row; the Strum / Arp / Clear buttons become the dock (Play = strum, long-press Play = arpeggio).
- Gestures: §4.2.

### 3.2 Ear > Progressions (the most-used screen)

Today's header stack in portrait before any content (`EarTrainingScreen.kt:144–200`): title row with up to six controls (Restart, Quit, Stats, Tone, Back) → Practice/Challenge segmented → sub-mode chips that wrap to two rows (the code comment at `:264` says so). In a challenge this collapses to one chip, "Progressions · Challenge · More tools ▾", whose dropdown holds: mode switch, sub-mode chips, Car mode, Hear cadence, Re-roll, Songs, chords/notes toggle, Keys follow playhead, Show answer on miss, Restart all, Voicing (3), Drawn from, generator card, Transpose, Key & mode reveal.

That dropdown is the single worst discoverability problem in the app: the control that changes what the seven reference buttons *sound like* (`♪ chords` / `♪ notes`) is three levels from the buttons it affects, and its chip is always drawn `selected = true` so it does not read as a toggle at all.

Proposed in-flight challenge (portrait):

```
┌──────────────────────────────────────────────┐
│ Progressions  [Q 3/10 · 2✓]        ⚙  ⋮      │  ⋮ = Restart all, Quit, Car mode, Stats
├──────────────────────────────────────────────┤
│ ▸▸▸░░░░░░░   thin progress bar 3dp           │
├──────────────────────────────────────────────┤
│ ┌──────┐ ┌──────┐ ┌──────┐ ┌──────┐          │
│ │  I   │ │  ?   │ │  ?   │ │  ?   │   4 bar squares, playhead border
│ └──────┘ └──────┘ └──────┘ └──────┘          │
│ (no-tonic banner, when relevant)             │
│                                              │
│ ANSWER PAD                                   │
│ [Major|minor]                  Bar 2   Clear │
│ [ I ][ ii ][iii ][ IV ]                      │
│ [ V ][ vi ][vii°][ 7th▾ ]                    │
│                                              │
│ ‹ Prev      Mark wrong            Next ›     │
├──────────────────────────────────────────────┤
│ quick: [Ref: chords▾] [I–V–I] [Key ?] [↻] [♪]│  reference palette mode, cadence, key hint, re-roll, songs
│ dock:  ▶  96 BPM            Nylon            │
└──────────────────────────────────────────────┘
```

- **The quick row holds the five things used during a question**: reference mode (chords/notes, as a real two-state control), Hear cadence, Key & mode hint (tap to reveal, shows the answer in place), Re-roll, Songs.
- **Everything that configures the *run*** (source/generator, voicing, chord type, key and modes, harmonic minor, follow playhead, show answer on miss, transpose, fretboard on/off) goes to one **Setup sheet** opened by the same Tune icon as on every other screen. The sheet has two labelled groups: "This question" (applies now) and "From the next question" — today the same information is carried by parenthesised suffixes such as "Mix (next Q)" and "(tap to change — applies to the next question)".
- **Restart / Quit leave the title row** for the `⋮` menu and require a confirm when the run has answered questions. Today the two icons sit next to Stats and Tone with no confirmation; the Settings > Data comment in `GUI_DESIGN.md` §3.5 records that exactly this kind of adjacency already cost a history once.
- **The seven degree-reference buttons** currently share a row with Play (`:1650` area). Move them into the answer pad itself: **long-press a degree key = hear it, tap = answer** (with a one-time coach mark, and a Setup option to swap the two for users who prefer tap-to-hear). This removes a whole row and the duplicate Play button (the dock already has Play).
- **"Show chord on fretboard"** becomes a bottom-edge peek panel (drag up or tap the handle) rather than a `Switch` + inline neck that pushes the nav row off screen. Landscape/web wide: neck is a permanent right column.
- **Config screen** (before Start): one card "What you will be asked" (the existing `GeneratorSummaryCard`, expanded to show source, level, voicing, key policy as four tappable rows), a large Start button, and Car mode as a secondary button under it — as today, that placement is right.
- **Practice mode** gets the same frame: bar cards, then `‹ Prev progression | Next progression ›` as the nav row, quick row = Hear cadence, Key hint, `→ Looper`, Songs. The red/green tints on Prev/Next (added because users mis-hit Next for Play) become unnecessary once Play exists only in the dock.
- **Advanced (non-diatonic) switch** stops being a body-level `Switch`: it is a generator choice in Setup, alongside Circle and iii-focus, which is what it is in the state model already.
- **Done card**: score ring animating up, per-bar breakdown, and three buttons with fixed order — `Review misses` (opens Ear > Review filtered to this run), `Again`, `Done`.

### 3.3 Ear > Intervals, Chords, Workout, Review, Car

- **Intervals.** Settings are an `AlertDialog` with about fourteen controls and two footers ("Restart with these" / "Continue") — move to the standard Setup sheet with the same "now / next question" grouping. The in-question button strip (`Replay`, `♪ Tonic`, `♪ Note`, `♪ Together`, `I–V–I`, `♪ Songs`, `↶ Re-answer`) is seven text buttons; make Replay the dock's Play, and put Tonic / Note / Together in the quick row as three icon+label keys, `I–V–I` and Songs after them, Re-answer in the answer area next to the given answer. The 12 or 13 interval answer chips become a fixed 4-column grid with stable positions (a FlowRow reflows when chips are disabled, which moves targets between questions).
- **Chords (merged page).** Note→Chord, Flavor, Inversions and Aug/Dim share one question shape: play a chord, pick from a palette. One page, a `Type` segmented control at the top (four segments), Practice | Challenge beneath it, identical layout below: Play (dock), reference row, answer grid, `‹ Prev | Next ›`. Their per-type options ("Allowed flavors", Major/Minor switches) move to Setup. This removes three sub-mode chips and the "More" dropdown entirely.
- **Workout.** Becomes the Ear landing page: today's plan as a checklist card on top ("Day 12 · Month 2 — 25 min"), each item a row with a `Start` button that deep-links into the right tool with the right settings, and the month/curriculum text collapsed below it. Spoilers stay behind `Reveal answer` (a hard preference in the ear-training digest).
- **Review.** One page with three tabs: `Drill list` (today's Drill view), `Interval misses` (today a card inside Intervals), `Stats` (today a dialog reachable from two unrelated places). Stats stays read-only; deletion stays in Settings > Data only.
- **Car mode.** Right as designed (no chrome, entry from the config screen). Two additions: the whole upper two-thirds of the screen is one tap target for Replay and the lower third for Next, so no aiming is needed; and system Back asks before exiting.

### 3.4 Rhythm > Drums

Today (portrait, top to bottom; `SambaLooperScreen.kt:154–850`): header (`DRUMS`, `Beat|Blocks`, Rotate, Back) → toolbar (Erase, Accent, Dyn, Load…, + Add, ⋯) → beat name + tempo, + Opening → optional notes → optional legend → optional loop setup → grid → card with Tap tempo, Metronome, Reset zoom, Swing, Playhead lead, Swing model → palette bar (when a track is selected) → two-tier dock. The "⋯" menu holds Save, Undo, Clear all, Remove all tracks, Export WAV, Export beat, Import, and the toggles for Notes, Loop settings and Gesture help.

Issues: Undo and Save are two taps away; loop length and time signature are invisible until you know to look in "⋯"; performance controls (Swing, Tap tempo, Metronome) are below the grid, so on a tall kit they are off screen while you play; three mutually exclusive tool toggles (Erase / Accent / Dyn) plus a fourth brush system in the palette bar (Cycle / voice / Erase) give two different "erase" modes; the Signal spec's `Pattern / Mixer / Kit` segments were never built, so mixing is a popup per track.

Proposed (portrait):

```
┌──────────────────────────────────────────────┐
│ Drums  [Samba partido alto ▾]   ↶  ⚙  ⋮      │  beat chip = Load/Save/Rename; Undo always visible
├──────────────────────────────────────────────┤
│ [ Pattern | Mixer | Blocks ]                 │
├──────────────────────────────────────────────┤
│ 2 bars · 2/4 · 16ths ▾        Swing 35% ▾    │  meter chip and swing chip, one line, each opens a small popover
├──────────────────────────────────────────────┤
│ Surdo    M S │■ · · ■│· · ■ ·║■ · · ■│· · ■ ·│
│ Tamborim M S │■ · ■ ·│■ · · ■║· ■ · ■│· ■ · ·│   GRID (pinch = zoom, 2-finger drag = pan)
│ Pandeiro M S │● ○ ✦ ○│● ○ ✦ ○║● ○ ✦ ○│● ○ ✦ ○│
│ + track                                      │
├──────────────────────────────────────────────┤
│ tool: [Draw][Accent][Dynamics][Erase] | voices: ↻ ● ◐ ·   │  one tool row, replaces toolbar toggles + palette brushes
│ dock:  ▶  100 BPM  −  +  [tap]  [click]  vol ▁▃▅  Nylon   │
└──────────────────────────────────────────────┘
```

- **One tool model.** A single radio row: `Draw` (default; uses the selected voice or Cycle), `Accent`, `Dynamics`, `Erase`. The voice chips to its right appear when a track is selected. This removes the duplicate Erase and the three independent booleans that the code has to keep mutually exclusive by hand (`:433–435`).
- **Undo in the app bar**, with Redo on long-press. Shake-to-undo is not worth it; a visible button is.
- **Meter chip + Swing chip** on one line above the grid make the two most important hidden facts visible. Meter popover: bars stepper, time signature, division, Shift (translate) controls. Swing popover: amount slider, model selector.
- **Tap tempo and Metronome go into the dock** (they are transport functions). Playhead lead is a per-device calibration → Settings > Audio & latency.
- **Mixer segment**: one row per track — name, volume slider, pan if any, M, S, swing-model override, voice audition — instead of the per-track popup (`:1700–1740`) which shows one track at a time and covers the grid.
- **Track label column**: tap = select (as today), long-press = track menu (Duplicate, Save as phrase, Remove, Move up/down). This empties the palette bar of `Mixer / ⧉ Dup / save / ✕` so it can be a pure tool row.
- **`⋮` menu** shrinks to file operations: Save as…, Export beat, Export audio, Import, Clear cells, Remove all tracks, Notes, Gesture help.
- **Opening** (intro section): a `+ Opening` chip in the meter line when absent; when present, the grid shows it as a visually distinct leading block with its own bar count in its header — as today, but the add control stops living next to the beat name.
- **Rotate button**: keep (this screen deliberately does not auto-rotate), but move it to `⋮` > "Lock landscape" as a persistent toggle, and offer it once as a hint the first time the grid is wider than the screen.
- **Gesture legend**: replace the dismissible card with first-run coach marks plus a permanent one-line hint under the grid that changes with the tool ("Draw: tap to cycle voices, drag to paint, long-press to clear").
- **Blocks**: its toolbar is eleven buttons in a FlowRow (`:1026–1101`: Save block, Load…, Merge with…, Export, Import, Clear, Metronome, Count-in, Grid, + Track). Apply the same split: block-name chip (Load / Save / Rename) in the app bar, file operations in `⋮`, Metronome and Count-in in the dock, Grid as a view toggle icon.
- **Landscape**: tool row becomes a vertical strip on the right edge; dock is one tier; meter/swing chips move into the app bar. The grid gets the whole remaining height.

### 3.5 Rhythm > Rhythm reading and Metronome

- **Rhythm reading**: `Units | Phrases` becomes the standard segmented control; both use the shared dock for tempo instead of an in-body slider each (`${ru.bpm} BPM` and `${rp.bpm} BPM` are separate sliders today). "Metronome ✓" filled-button toggle becomes the dock's click toggle.
- **Metronome**: the screen is a title, a slider, ± buttons, Tap tempo and a FlowRow of time signatures. Make it worth a screen: a large BPM numeral (drag vertically on it to change, double-tap to type — the `NumericValueText` behaviour already exists), a beat-dot row that pulses, time signature as a segmented row of the common four plus `More`, Tap tempo as a big pad. And expose the same metronome as the **dock click toggle** on every screen with a tempo, so the standalone screen is rarely needed.

### 3.6 Harmony > Looper and Sequences

- **Looper** (`Screens.kt:856–1366`): keep the bar lane. Changes: `Slots/bar` and `Bars` move into a meter chip like Drums (same popover component); "Build by degree" stops being a collapsed panel and becomes the default *input mode* of the slot editor — a segmented `Degree | Name` at the top of the editor, where Degree shows the seven Roman keys in the current key and Name shows the text field. The slot editor is a bottom panel in portrait (it is a right-hand column today, which on a 412 dp phone leaves the bar lane very little) and a right column in landscape/web. Drag a bar card to reorder; long-press a bar = Duplicate / Clear / Delete; swipe a bar card up = delete with Undo snackbar.
- **"Watch on neck"**: a peek panel showing the neck with the sounding chord, same component as the Ear fretboard peek (§3.2), instead of navigating away to home.
- **Sequences** (cavaquinho functional sequences): `Sequence ▾` dropdown becomes a searchable bottom-sheet picker with the sequence family as section headers; `Key − + Reset to G` becomes the shared key stepper (§5.4); tempo goes to the dock; the `◀ ▶` position steppers become a swipe on the neck plus a page indicator.

### 3.7 Neck > Practice (CAGED / triads / cavaquinho shapes) and Decompose

- **Practice**: the section dropdown in the header becomes tool tabs (`Scales | Triads` — when a third section arrives it still fits; at five, the strip scrolls). `Guided run | Challenge | Explore` is the mode segmented control. The Key row (`− + Random`) is the shared key stepper with a dice icon (no emoji). Tempo goes to the dock. Step `◀ 3/12 ▶` becomes swipe-on-neck + a dot/number indicator + the two arrow buttons kept as the accessible fallback.
- **Decompose**: the `Guide` button becomes the standard Help entry in `⋮`; `Shell → triad | Shell | Triad | Full chord` is an action row of four play buttons — make it one segmented "what you hear" selector plus the dock Play. `Send to Loop` goes in `⋮` or as a trailing icon on the chord title.

### 3.8 Library > Songs, Theory, Tuner

- **Songs**: list → detail is already master-detail. Add: sticky search field, alphabetical fast-scroll, and on the detail page a quick row with transpose stepper, `Degrees` toggle, text size (pinch also changes it), and auto-scroll speed tied to the dock's tempo. `Refresh` and `Forget` (pack management) move to `⋮` — `Forget` is destructive and currently sits in the header.
- **Theory**: the master-detail layout documented in `GUI_DESIGN.md` §4.2 is good. Swipe left/right on the detail = next/previous interval (the `‹ ›` buttons stay). On web >= 960 px show the 12 intervals as a permanent left list.
- **Tuner**: the A4 reference slider lives in Settings while the Tuner header shows `A4 = 440 Hz` as plain text — make that text a chip that opens a small stepper popover. Add haptic tick when crossing into ±5 cents and keep the screen awake while the tuner is open (only Car mode sets `keepScreenOn` today).

### 3.9 Settings (was the Options sheet)

Today (`Screens.kt:496–850`): one scrolling modal sheet with a `Done` footer. Order: Personalize (only Left-handed), Instrument + Tuning + the string editor, Behavior (labels, touch-down, shell voicings), Sound level, Tuner (A4), Data, then "Look & tabs" collapsed at the bottom. A separate Tone sheet holds Sound, EQ, Reverb, Strum spread, Ring sustain and "Boost root note" (which is stored on the ear-training state but shown for every screen). Per-device audio settings (playhead lead, latency panel) are on other screens.

Proposed: a **full-screen page** under Library with a search field and seven sections, each a card list that drills in one level only where needed.

```
Settings                                   [search]
 Instrument & tuning
   Instrument            Guitar | Cavaquinho
   Tuning                Standard ›          -> picker page: presets, My tunings, string editor
   Left-handed           switch
   Chord voicings        Standard | Shell
 Neck display
   Labels on dots        Notes | Intervals | Empty
   Play on touch-down    switch (+ one-line explanation)
   Fret numbers          switch
 Sound
   Instrument sound      Synth | Acoustic | Nylon | Electric
   Volume, EQ, Reverb    ›                   -> the Tone sheet's content, same component
   Strum spread, Ring sustain
 Audio & latency
   A4 reference          440 Hz stepper
   Playhead lead         80 ms
   Output latency        › (AudioLatencyPanel)
 Ear training defaults
   Boost root note, Show answer on miss, Keys follow playhead, Reference plays chords/notes
 Appearance
   Theme                 Dark | Light | Auto
   Accent                5 swatches
   Start screen          Neck | Ear | Rhythm | Harmony | last used
   Haptics               switch      Reduce motion    switch
 Data
   Challenge stats — N runs      Delete single runs… / Delete all
   Drill list — N tracked        Clear
   Export / import all data      (beats, blocks, phrases, tunings, scores in one file)
 About                   version, licences, gesture guide
```

- The **Tone sheet stays** as the quick route from the dock, but it is the *same composable* as Settings > Sound, so a slider cannot exist in one and not the other.
- "Look & tabs" disappears as a concept: theme/accent go to Appearance; the tab editor is replaced by "Start screen" (the five areas are fixed).
- Every per-screen Setup sheet ends with a text link "More in Settings > <section>" so the two levels are connected.
- Web: at >= 960 px Settings is a two-pane page (section list left, content right).

---

## 4. Gestures and interactions

Nothing in this section exists today except pinch/pan on the neck and the drum grid, long-press-to-clear on a drum cell, strum-sweep on the neck, double-tap-to-type on numeric values, and keyboard shortcuts on web.

### 4.1 Gesture map

| gesture | where | effect | accessible fallback |
|---|---|---|---|
| horizontal swipe on body | any area with tool tabs | previous / next tool tab (pager) | tap the tab |
| horizontal swipe on question card | Ear challenges, Theory detail, Practice steps, Sequences | previous / next question / interval / step | `‹ ›` buttons |
| swipe down on a sheet handle | all sheets | dismiss (already M3 default; make the non-modal Neck panel and the peek panels behave the same) | close icon in sheet header |
| drag up on peek handle | Ear, Looper | reveal fretboard peek panel; two detents (peek 96 dp, half) | handle tap |
| long-press | degree key (Ear) | audition without answering | Setup option to swap tap/long-press |
| long-press | Play in dock | secondary transport: Neck = arpeggio, elsewhere = toggle metronome click | dock click icon |
| long-press | area icon | jump menu of that area's tools; on Neck: straight to Tuner | tool tabs |
| long-press | drum track label, loop bar card, saved beat row, tuning chip | context menu (duplicate / rename / delete / move) | `⋮` on the row |
| long-press | drum cell | clear (as today) | Erase tool |
| drag across cells | drum grid, Draw / Erase / Accent tool | paint the tool across every cell touched; direction locks to the row after 8 dp | tap each cell |
| two-finger pinch / drag | drum grid, neck | zoom / pan (as today) | zoom buttons in `⋮` > View |
| double-tap | neck, drum grid | toggle fit-all / last zoom | "Reset zoom" in `⋮` |
| double-tap | any numeric readout | type a value (exists via `NumericValueText`; apply to every BPM, key, bars count) | stepper buttons |
| vertical drag on big numeral | BPM in dock and Metronome | scrub the value, 1 unit per 6 dp, with detent haptics | slider / steppers |
| drag | loop bar cards, drum tracks, Blocks phrases | reorder | Move up / down in the context menu |
| swipe left on list row | saved beats, blocks, tunings, drill list | reveal Delete (with Undo snackbar, never a confirm dialog for a single item) | row `⋮` |
| drag on neck across strings | Neck Strum mode | strum (exists) | Play in dock |
| drag along one string | Neck, Free/Chord/Scale | slide: retrigger the note per fret crossed | — (enhancement) |

Conflict rules (must be written into both platforms the same way):

- A horizontal pager swipe starts only from the body area outside any horizontally scrollable or zoomable child. The drum grid, the neck canvas, sliders and chip scrollers consume horizontal drags. On Drums and Neck > Explore, therefore, the pager is effectively off and the tab strip is the way to switch — acceptable, since those screens have at most three tabs.
- A 24 dp inset on both vertical screen edges is left to the system back gesture; no swipe target starts there.
- Drag-paint on the drum grid applies only when zoom is 1x on that axis, or always for one finger when a paint tool other than the default Cycle is active; when zoomed, one finger pans (today's rule) unless a paint tool is armed. Make the armed state obvious (tool chip filled + hint line).

### 4.2 Fretboard-specific

- Tap = select and sound (existing). Tap an already-selected dot = deselect.
- Long-press a fret = "What is this?" popover: note, interval in the current chord/scale, the same pitch's other positions highlighted for 2 s.
- Drag from a selected dot to another fret = show and name the interval between them (a natural bridge to the interval trainer).
- Double-tap = fit whole neck / return to last zoom. Pinch as today; add a small fret-range scrollbar under the neck that doubles as a position indicator when zoomed.
- Chord/scale Positions view: horizontal swipe on the quick row (not on the neck, which pans) steps position.

### 4.3 Feedback vocabulary: haptics

Android `HapticFeedbackConstants` / web `navigator.vibrate` (where supported; silently absent on iOS Safari and desktop). All behind Settings > Appearance > Haptics.

| event | haptic |
|---|---|
| step cell placed / cleared, chip toggled, segmented change | `CLOCK_TICK` (light) |
| value scrub detent (BPM, key stepper wrap) | `CLOCK_TICK` |
| correct answer | `CONFIRM` (single crisp) |
| wrong answer | `REJECT` (double) |
| long-press recognised (context menu, audition) | `LONG_PRESS` |
| drag-reorder pickup / drop | `GESTURE_START` / `GESTURE_END` |
| tuner enters ±5 cents | `CONFIRM`, once per entry |
| destructive action committed | `REJECT` |

Never fire haptics on the audio beat while a loop is playing: the vibration motor is audible and its timing would fight the click.

### 4.4 Transport dock

One component, three sizes, same order of elements everywhere:

```
full   (portrait):   [▶]  96 BPM  [−][+]   ·····quick-slot·····   [click] [tone: Nylon]
tall   (Drums only): full + second tier:  tempo slider ─────────  vol ▁▃▅ 80%
mini   (when the sounding tool is not the visible one):  [■] Looper · Cmaj7 → Dm7   96 BPM   [open]
```

- **Play is always the leftmost, 44 dp, act-filled circle.** Nothing else on any screen is an act-filled circle. This is why Ear practice no longer needs tinted Prev/Next.
- **BPM**: tap opens the slider popover (existing); vertical drag scrubs; double-tap types; `−`/`+` step by 1, long-press repeats and accelerates (today they step by 5 with no fine control except typing).
- **Click** (metronome) toggle and **Tap tempo** are dock members wherever there is a tempo. Tap tempo appears in the BPM popover on the full dock and inline on the tall dock.
- **Tone chip** as today; the duplicate Tone icon in screen headers is removed.
- **Mini dock = global "now playing".** Today, leaving a screen stops its audio (`DisposableEffect` in Ear, explicit `stop()` in the Drums Back handler), except the chord Loop, which keeps playing and shows a `Stop` in the home StatusBar only. Proposed rule: loops that are *backing tracks* (Drums, Looper, Metronome) keep playing across navigation and show the mini dock above the area bar on every other screen; loops that are *questions* (Ear) stop on leave. This is the behaviour change with the largest practical payoff: play a drum beat and look at a chord shape on the neck.
- If two backing sources run (Drums + Looper), the mini dock shows both as two stop chips and one shared Stop-all.
- Web: Space = Play/Stop of the focused dock (exists); add `M` = click, `T` = tap tempo, `[`/`]` = BPM −/+.

### 4.5 Motion

Small, fast, and all disabled by "Reduce motion" (and by the OS setting: `Settings.Global.ANIMATOR_DURATION_SCALE == 0`, CSS `prefers-reduced-motion`, which the stylesheet does not consult today).

| element | motion | duration / easing |
|---|---|---|
| tool-tab change | horizontal slide following the finger (pager) | 220 ms, decelerate |
| area change | cross-fade | 120 ms |
| sheet / peek panel | spring to detent | M3 default |
| answer correct | square fills teal from centre, 1.04 scale pulse | 180 ms |
| answer wrong | 3-cycle 4 dp horizontal shake, error outline | 240 ms |
| reveal card | vertical flip or fade-through | 160 ms |
| drum cell place | 0.85 → 1.0 scale pop | 90 ms |
| playhead column | no tween (must stay sample-honest); current column highlight only | — |
| progress bar / score ring | value tween | 300 ms |
| fretboard marks change (new chord) | old dots fade 80 ms, new dots fade in staggered low → high string, 20 ms apart | <= 200 ms |
| chip / segmented selection | background colour tween | 100 ms |

### 4.6 Back, history and state

- **Android**: add one `BackHandler` in `App()` with this priority: open popover/dialog → open sheet or peek panel → in-flight challenge (confirm) → non-landing tool tab → landing tool of area → Neck → exit. Predictive-back preview for sheets.
- **Web**: write `location.hash` on every area/tool change (`#ear/progressions`), listen for `popstate`, and use the same priority list for the browser Back button. `Escape` closes the top overlay.
- **Unsaved-work guard**: leaving Drums with unsaved edits shows a dot on the beat-name chip rather than a blocking dialog; the edit buffer is kept (it already is, in `SambaLooperState`).
- **Rotation** must not lose transient UI state: sheet open/closed, Setup scroll position, zoom. (`EarTrainingScreen.kt:103` notes that rotation disposes and recreates the composable; hoist the remaining `remember`ed flags — `toneSheetOpen`, `settingsOpen`, `legendShown`, `loopOpen`, `blocksMode` — into state holders or `rememberSaveable`.)

### 4.7 Discoverability

- **Coach marks**, once per feature, dismissible, re-playable from Settings > About > Gesture guide: long-press to audition; drag to paint; swipe between questions; drag up for the neck.
- **Hint line** under gesture-heavy canvases (drum grid, neck), one line, muted, changes with the active tool.
- **Empty states** carry the next action as a button ("No saved beats yet — Save this one"), never only a sentence.
- Every icon-only button has a `contentDescription` / `aria-label` and, on web, a `title` tooltip with the shortcut.

---

## 5. Visual system

The Signal tokens are sound; what is missing is rules for using them. First action: rewrite `GUI_DESIGN.md` §2–§4 to match the code (Signal palette, tab shell, three theme modes, five accents), then add the following.

### 5.1 Colour tokens (as built — keep)

| token | dark | light | role |
|---|---|---|---|
| `bg` | `#10141E` | `#F3EDDF` | screen ground |
| `surface` | `#191F2E` | `#FBF7EC` | cards, sheets, dock |
| `surface2` | `#20283C` | `#EAE1CD` | insets, selected rows, popovers |
| `line` | `#273049` | `#DCD1B8` | hairlines, outlines |
| `text` | `#EAEEF7` | `#2B241A` | primary text |
| `muted` | `#7C86A2` | `#7C7159` | secondary text, unselected icons |
| `act` | `#FF5C57` (Coral; or Amber `#FFB454`, Teal `#3DDCC8`, Blue `#8AA3FF`, Purple `#C98ADF`) | `#E03E39` (etc.) | the one primary action per view, selection |
| `feedback` | `#3DDCC8` (Blue when act is Teal) | `#159C8B` | correct, in tune, current tone, accents |
| `error` | fixed red, not tied to `act` | `#B3282E` | wrong, destructive |
| scale tone | `#8AA3FF` | `#3D5CC7` | fretboard scale dots |

Additions needed:

- `warning` (amber `#FFB454` / `#B8720E`) for "unsaved edits", "applies from next question", no-tonic banner — these currently borrow `error` or plain text.
- `actContainer` = act at 20 % (exists on web as `--primary-container`; add to `SignalPalette`) for selected chips and segmented thumbs, so selection does not use full-strength act and compete with Play.
- **Colour-role rule:** full-strength `act` fill is reserved for (a) the Play button and (b) at most one primary button per screen (Start challenge, Generate, Save). Selection states use `actContainer` + act-coloured text. Screen titles use `text`. With coral as act, destructive actions must not also be coral-filled: destructive = `error` outline + text, never filled.
- When the accent is Coral, `act` and `error` are near neighbours (`#FF5C57` vs the error red). Wrong-answer states must therefore always pair colour with an icon (cross) and the shake, and correct with a tick — never colour alone.
- Remove the `GuitarColors` compatibility object once the last call sites are moved to `LocalSignal`; it pins the default dark/Coral values and silently ignores the user's theme and accent.

### 5.2 Typography

System sans; the Material scale in `Theme.kt:193–206` is fine. Usage rules:

| role | style | size | notes |
|---|---|---|---|
| screen title (app bar) | titleMedium | 16 sp semibold | sentence case, `text` colour; drop ALL-CAPS titles |
| section label | labelMedium | 12 sp medium, `muted`, letter-spacing +0.5 sp, caps | the only place caps are used (`SectionLabel` exists) |
| control label | bodyMedium | 14 sp | |
| helper / caption | bodySmall | 12 sp, `muted` | max two lines; longer explanations go behind an info icon |
| answer keys, Roman numerals, chord symbols | titleLarge | 18–22 sp semibold | tabular figures; these are the content, they should be the largest text on screen |
| big numerals (BPM, tuner note, car mode) | displaySmall+ | 22–64 sp bold | |
| minimum anywhere | — | 11 sp | the 10 sp tab label goes to 11 sp |

Musical symbols: use real `♭ ♯ °` glyphs in one helper per platform, never ad-hoc `b`/`#`.

### 5.3 Spacing, size, shape

- Grid: `4 · 8 · 12 · 16 · 24 · 32`. Screen edge padding **16 dp portrait, 12 dp landscape** (screens use 8 dp today, which reads as cramped next to 16 dp sheets). Between groups 16; inside a group 8; label to its control 4.
- **Touch targets >= 44 dp** in both axes, including chips. Today: `SUBMODE_CHIP_H = 30.dp`, drum toolbar buttons at `STEP_MOD` height, 36 dp header pills, `M`/`S` tags. Visual height can stay 32 dp if the hit area is padded to 44.
- Heights: app bar 48 (40 landscape) · tool tabs 40 · quick row 44 · dock 56 (48 landscape) · area bar 60 · list row 56 · sheet header 48.
- Radii: chips and pills 999 · buttons 12 · cards and panels 16 · sheets 24 top · drum cells 6 · popovers 12.
- Elevation by colour, not shadow: `bg` < `surface` < `surface2`; hairline `line` border on anything floating.
- Icons: Material Outlined on Android / the `icons.ts` SVG set on web, 22 dp in bars, 18 dp in chips. **No emoji and no text glyphs as icons** — replace the speaker, dice, floppy, headphones emoji and the typed `◀ ▶ ← → ‹ › ▲ ▼ ✕ ⋯ ↶ ⟲ ↻` with icons (ChevronLeft/Right, ArrowUpward/Downward, Close, MoreVert, Undo, Refresh, Casino, VolumeUp, Save, Headphones).

### 5.4 Component rules — one control per job

| job | component | not |
|---|---|---|
| switch tool within an area | **Tab strip** (text, underline, swipeable) | chips, dropdown, header pill |
| pick 1 of 2–4, always visible | **Segmented** — the Signal `SegmentedRow` only; migrate the 16 stock `SingleChoiceSegmentedButtonRow` uses | two chips |
| pick 1 of 5–12 | **Choice chips** in a fixed grid (stable positions), single-select style: `actContainer` fill | FlowRow that reflows |
| pick 1 of many / long names | **Picker row** (`Label    Value ›`) opening a bottom-sheet list with search | `DropdownMenu` anchored to a button |
| pick many | **Filter chips** with a leading check when on | the same chip style as single-select |
| on / off setting | **Switch** in a labelled row (label left, optional one-line helper, switch right) | chip, or filled-vs-outlined button with a tick in its label |
| on / off *tool* in a toolbar | **Icon toggle** (filled background when on) | text button |
| numeric value | **Stepper** `[−] value [+]` (tap value to type, long-press repeats); add a slider only when the range is > 20 steps | separate bespoke rows per screen |
| key selection | **Key stepper**: `‹ G ›` with a 12-key grid popover and a dice icon for random — one component for Ear, Practice, Sequences, Looper | four different key rows |
| primary action | **Filled button**, one per screen | several filled buttons |
| secondary action | **Tonal button** (`surface2` fill) | outlined (reserve outlined for destructive) |
| tertiary / inline | **Text button** | |
| destructive | **Outlined, error-coloured**, confirm only if not undoable; single-item deletes use Undo snackbar | adjacent to a non-destructive action without a gap |
| command with an icon in a bar | **Icon button** 44 dp | text glyph |
| reveal hidden answer | **Reveal card** (exists) | |
| transient result | **Snackbar** above the dock, with Undo where relevant | silent state change |
| options for the current screen | **Setup sheet** (bottom sheet; right-hand panel on wide web) | AlertDialog, DropdownMenu with a Column inside, inline collapsible |
| confirm / name something | **Dialog** — only for destructive confirms and text entry | settings |

Labels: `Prev` / `Next` everywhere (not "← Prev progression", "◀ Prev", "‹ Prev"); the icon carries the direction. Sentence case on all buttons. Trailing `…` only when a dialog follows; `▾` never typed — pickers show a chevron icon.

### 5.5 Layout breakpoints

| class | width | shell | body |
|---|---|---|---|
| compact portrait | < 600 dp | bottom area bar | single column; panels as bottom sheets |
| compact landscape (phone) | height < 480 dp | left rail 64 dp | app bar 40, tabs inline, single-tier dock; neck/grid take full height; panels as right-side drawers 320 dp |
| medium (tablet, small browser) | 600–959 | left rail with labels | two columns where a neck or editor exists (content + 320 dp panel) |
| expanded (desktop web) | >= 960 | left rail expanded (icon + label, 200 px), tool tabs become the rail's second level | three zones: nav, content (max 960 px), persistent right panel (Setup / neck / slot editor) |

The web stylesheet has a single breakpoint at 720 px and one content cap (`max-width: 720px` at `style.css:538`); on a desktop monitor most screens are a phone column in a wide window. The expanded class is where the web port can be better than the phone: keep Setup permanently open on the right, show the neck beside the Ear challenge, show Mixer beside Pattern.

### 5.6 Web-port specifics

- Hash routing + `popstate` (§4.6).
- Keyboard: extend the existing shortcut set and show it in a `?` overlay (exists) *and* as tooltips. Add `1–5` = areas, `g` then letter = tools, arrow keys on the drum grid with Enter to toggle, `Tab` order that follows visual order, visible `:focus-visible` rings (only one rule uses it today).
- Hover: rows and cells get a hover state; sliders already take the wheel (`dom.ts:85`) — add the same to steppers.
- Pointer: drum drag-paint with the mouse held down; right-click on a cell = clear, on a track label = context menu.
- `prefers-reduced-motion` and `prefers-contrast` honoured.
- Installability: add a web manifest + icons so the phone browser can install it; screen wake lock is already there (`wakeLock.ts`) — apply it to Tuner and any playing dock, as on Android.
- Performance prerequisite for gestures and motion: the web UI rebuilds the tool DOM on each state change (`SUGGESTIONS.md` #19). Drag-paint, scrub and pager swipes need element-level patching on those paths first, or they will stutter.

### 5.7 Accessibility baseline

- Contrast: `muted` on `surface` in dark is about 4.5:1 (computed from the hex values) — acceptable for 12 sp+ secondary text, not for disabled-looking primary controls; unselected tab labels should use `text` at 70 % rather than `muted`.
- Every state has a non-colour cue (icon, weight, shape); the tab bar already does this.
- TalkBack / screen reader: drum cells announce "Surdo, beat 1, open, accented"; answer squares announce bar number and state; the neck exposes selected position as live region text.
- Font scale 1.3x must not clip: fixed-height rows (`ROW_HEIGHT_DP`, 30 dp chips, 36 dp pills) need `heightIn(min = …)` instead of `height(…)`.

---

## 6. Mockup brief (for the static HTML mockup)

Build at 412 x 915 (portrait phone), 915 x 412 (landscape phone) and 1280 x 800 (desktop web), dark theme with Coral accent as default plus a theme/accent switcher. Screens to draw, in priority order:

1. Shell: area bar / rail with the five areas, app bar, tool tabs, dock (full, tall, mini).
2. Ear > Progressions — config screen, in-flight challenge (wireframe in §3.2), Setup sheet open, done card.
3. Rhythm > Drums — Pattern (wireframe in §3.4), Mixer, meter popover, track context menu.
4. Neck > Explore — collapsed panel and expanded panel (§3.1).
5. Settings page (§3.9), portrait and two-pane desktop.
6. Ear landing (Workout checklist) and Ear > Chords merged page.
7. Harmony > Looper with bottom slot editor.
8. Component sheet: every row of the table in §5.4 in all states (default, selected, disabled, pressed, focus), with the tokens of §5.1–5.3.
9. A before/after pair for the progression challenge header and the drum toolbar, to make the gain visible.

Use the exact hex values in §5.1 and the heights in §5.3. Sample content: key G major, progression `I – vi – IV – V`, beat "Samba partido alto", 2 bars of 2/4 in sixteenths, tracks Surdo / Tamborim / Pandeiro / Agogô, 100 BPM, tone "Nylon".

---

## 7. Implementation notes (both platforms, lockstep)

- Build the shared pieces first, as new files, and migrate screens onto them one at a time: `AppBar`, `ToolTabs`, `QuickRow`, `TransportDock` (extend the existing one), `SetupSheet`, `PickerRow`, `Stepper`, `KeyStepper`, `ChoiceGrid`, `IconToggle`, haptics helper, motion helper. Android: a new `Components.kt` beside `Transport.kt`. Web: extend `dom.ts` and `icons.ts`, tokens in `style.css`.
- Navigation: add an `Area` enum and an area → tools map on top of the existing `Sheet` enum; keep `Sheet` and `TabDest` names (persisted). `openSheet` stays the single entry point; areas are a view over it, as `TabDest` already is.
- No state-model changes are needed for most of §3 — the controls move, the `EarTrainingState` / `SambaLooperState` members they bind to stay. Exceptions: merged Ear > Chords page (a type selector over four existing sub-modes — still no model change), cross-screen backing playback (needs the stop-on-leave calls removed for Drums and a global "what is sounding" query for the mini dock), and the single drum tool enum replacing three booleans plus `Brush`.
- `app/` has no test source set, so each migrated screen is verified by build + install + screenshot in both orientations; the web side by CI (`tsc`, `npm run verify`) plus a manual pass, since there is no Node locally.
- Each migrated screen is a user-visible change → version-bump ritual, and `GUI_DESIGN.md` updated first.

---

## 8. Prioritised top 15

Effort: S = under a day for one agent on both platforms, M = one to three days, L = more, or needs sequencing.

| # | change | why first | effort |
|---|---|---|---|
| 1 | **Handle Back**: `BackHandler` on Android with the priority chain; hash routing + `popstate` on web (§4.6) | today Back exits the app / site from every screen | S |
| 2 | **Rewrite `GUI_DESIGN.md`** to the as-built Signal system and add the component rules of §5.4 | the source of truth is two redesigns stale; everything else depends on it | S |
| 3 | **Shared app bar + remove per-screen `Back` buttons and ALL-CAPS titles** (§3.0) | nine divergent headers; frees a row on every screen | M |
| 4 | **Dissolve the "More tools" fold in the progression challenge**: quick row + Setup sheet + `⋮` for Restart/Quit with confirm (§3.2) | worst discoverability problem on the most-used screen | M |
| 5 | **Drums toolbar rework**: Undo and beat chip in the app bar, meter + swing chips above the grid, single tool row, Tap tempo and click in the dock (§3.4) | hidden Undo/Save/meter; performance controls below the grid | M |
| 6 | **Component consolidation pass**: one segmented, switch-for-on/off, choice-grid vs filter-chip, icons for every typed glyph and emoji, `Prev`/`Next` wording (§5.4) | mechanical, high visible payoff, unblocks the mockup-to-code step | M |
| 7 | **Haptics + answer/toggle micro-animations** with the Settings switches (§4.3, §4.5) | the app currently gives no physical feedback at all | S |
| 8 | **Five-area navigation** with tool tabs and last-used memory; retire the More sheet and the tab editor (§2.2) | fixes the flat 13-item IA; larger because every screen moves | L |
| 9 | **Unified transport dock** incl. mini "now playing" dock and backing loops that survive navigation (§4.4) | lets a drum beat or loop play under the neck and the ear trainer | L |
| 10 | **Full-screen Settings** with the seven sections and search; Tone sheet shares its Sound section (§3.9) | settings are split across Options, Tone, and per-screen cards | M |
| 11 | **Neck > Explore**: mode selector on screen, non-modal two-detent panel, fret numbers, long-press inspect (§3.1, §4.2) | choosing a chord currently hides the neck it changes | M |
| 12 | **Swipe layer**: pager between tool tabs, swipe between questions / intervals / steps, swipe-to-delete with Undo (§4.1) | expected phone behaviour; needs #3 and #8's tab strip | M |
| 13 | **Drum grid drag-paint + track long-press menu + Mixer segment** (§3.4, §4.1) | biggest speed-up for beat entry | M |
| 14 | **Ear restructure**: Workout as landing page, merged Chords page, Review (Drill + misses + stats) (§3.3) | eight sub-modes down to five tabs; consult `docs/ear-training-conversation-digest.md` before touching Workout | L |
| 15 | **Responsive web**: 600 / 960 breakpoints, persistent right panel, expanded rail, focus rings, reduced-motion, manifest (§5.5, §5.6) | desktop web is a phone column today; depends on element-level DOM patching for the gesture work | L |

Suggested order: 1, 2, then the component files for 3 and 6, then 4 and 5 (the two screens that hurt most), 7, then the structural trio 8–9–10, then the rest. Items 1–7 are independently shippable and do not depend on agreeing the new navigation; 8 onward should wait for the HTML mockup to be approved.

### Owner decisions (2026-12-08)

- **Tabs: KEEP user-picked tabs.** Do not build five fixed areas. Use the fallback: 4 picked tabs + More, More sorted into the Neck/Ear/Rhythm/Harmony/Library groups with headers, Settings as a gear in the app bar.
- **Long-press-to-audition: YES.** Tap answers, long-press plays the chord.
- **Loops keep playing across screens: YES.** Build the cross-screen mini dock.

### Open questions for the owner (answered above)

- Five fixed areas removes the "pick your own 4 tabs" feature. If that freedom matters more than tidiness, the fallback is: keep 4+More, but sort More into the same four groups with headers and move Settings to a gear in the app bar.
- Long-press-to-audition on answer keys changes a core habit in the progression challenge; it is specified with a swap option, but it is the one proposal here that could be unwelcome.
- Backing loops that keep playing across screens (item 9) is a behaviour change, not only chrome — it should be confirmed before the mockup assumes a mini dock.
