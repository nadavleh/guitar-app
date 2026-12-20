# Chorect — GUI Design

The **single source of truth** for look, feel and interaction, on BOTH platforms (Compose `app/` and `chorect-web/src/app/` + `style.css`). Update this doc **before** changing visual code.

Status: **Signal** (shipped v2.0.0, rewritten here to the as-built state of v2.105) plus the **target rules** adopted from the 2026-12-08 GUI review (`docs/reviews/2026-12-08-gui-review.md`). Sections marked **(target)** are rules new and touched code must follow; untouched code may still lag. The original Signal spec is `docs/superpowers/specs/2026-07-10-signal-gui-redesign-design.md`.

> **v2.115.0 (2026-12-20) — layout reverted to 6 Dec (v2.103.1).** The owner rejected the
> 10 Dec layout (every screen taller; the progression challenge no longer fit a OnePlus 13
> without scrolling). GUI review items 3–7 are UNDONE in code: the shared app bar (§3.2),
> the dissolved challenge "More tools" fold, the Drums toolbar rework (§11), the component
> consolidation (§4) and the Drums component pass. Every screen is back on its 6 Dec
> header (ALL-CAPS title + text buttons + Back) and its 6 Dec controls and sizes; the
> sections below that describe those items are NOT the as-built state. Kept: haptics +
> motion (§5) and their Settings switches, long-press to audition a degree key (same 28 dp
> key), the system Back chain. The Guitar/Cavaco chip + Settings gear sit in each 6 Dec
> header (32 dp chip, 36 dp gear: no header gets taller); in a running progression
> challenge only the gear fits, and the instrument switch is in the "More tools" fold.
> Rule from now on: **no change may make an existing screen taller** — measure y on the
> emulator, old vs new, before shipping a layout change.

---

## 1. Vision

> An instrument, not a textbook.

- The fretboard (Neck) is the **home** screen; every tool is one tap from the tab bar and one Back from home.
- Indigo ground, dark-first, with a matching warm-cream light theme. Two accents with fixed meaning: **act** = "press me / selected", **feedback** = "correct / in tune / now sounding".
- Every screen opens on its primary action; configuration folds behind sheets and summary rows.
- Brand wordmark **Chorect**: the `c` carries strong negative letter-spacing so "ct" reads as one `d`-like glyph (winks at "chord").

---

## 2. Design tokens (as built)

### 2.1 Colour

Android: `SignalColors` + `Accent` + `SignalPalette` in `Theme.kt`, read via `LocalSignal` (and mapped onto the M3 `ColorScheme`). Web: CSS custom properties in `style.css` `:root`, `:root.light`, `[data-accent]`. The two must stay byte-identical.

| token | dark | light | role |
|---|---|---|---|
| `bg` | `#10141E` | `#F3EDDF` | screen ground |
| `surface` | `#191F2E` | `#FBF7EC` | cards, sheets, dock |
| `surface2` | `#20283C` | `#EAE1CD` | insets, answer keys, selected rows, popovers |
| `line` | `#273049` | `#DCD1B8` | hairlines, outlines |
| `text` | `#EAEEF7` | `#2B241A` | primary text |
| `muted` | `#7C86A2` | `#7C7159` | secondary text, unselected icons |
| `act` | Coral `#FF5C57` | `#E03E39` | Play, the one primary action, selection |
| `onAct` | `#2A0A09` | `#FFFFFF` | text on act (fixed per theme, not per accent) |
| `actContainer` | act @ 20 % | act @ 18 % | selected chips / segmented thumbs (web `--primary-container`) |
| `feedback` | `#3DDCC8` | `#159C8B` | correct, in tune, current tone, drum accents |
| `error` | `#D34D52` | `#B3282E` | wrong, destructive — never tied to `act` |
| scale tone | `#8AA3FF` | `#3D5CC7` | fretboard scale dots |

- **Accent picker** (Settings > Personalize): `act` is one of Coral `#FF5C57`/`#E03E39`, Amber `#FFB454`/`#B8720E`, Teal `#3DDCC8`/`#159C8B`, Blue `#8AA3FF`/`#3D5CC7`, Purple `#C98ADF`/`#9C4FBD` (dark/light). When act is Teal, feedback falls back to Blue.
- **Theme**: Dark / Light / Auto (follows the system live). Persisted with the accent.
- **Fretboard wood** is non-token art (`BoardColors.Dark` walnut / `.Light` maple), chosen by `SignalPalette.isDark`.
- Legacy: Android `GuitarColors` and web `--root-tone/--chord-tone/--tuned` are fixed compat aliases at the default dark/Coral values. Do not add call sites; move them to `LocalSignal` / `--act`/`--feedback` when touched.
- **(target)** add `warning` (`#FFB454` / `#B8720E`) for "unsaved edits", "applies from next question" banners.
- **(target) Colour-role rule:** full-strength `act` fill is only for (a) the Play button and (b) at most one primary button per screen. Selection uses `actContainer` + act text. Screen titles use `text`, never `act`. Destructive = `error` outline + text, never filled. Right/wrong always pair colour with an icon (tick / cross) — never colour alone (Coral and error are neighbours).

### 2.2 Typography

System sans (`FontFamily.SansSerif` / `system-ui`). Scale in `Theme.kt` `GuitarTypography`.

| role | style | size | notes |
|---|---|---|---|
| screen title (app bar) | titleMedium | 16 sp semibold | **sentence case, `text` colour** (target: no ALL-CAPS titles) |
| section label | labelMedium | 12 sp, `muted`, +0.5 sp tracking, caps | `SectionLabel` — the only place caps are used |
| control label | bodyMedium | 14 sp | |
| helper / caption | bodySmall | 12 sp, `muted` | max two lines; longer text behind an info icon |
| answer keys, Roman numerals, chord symbols | titleLarge | 18–22 sp semibold | the content — largest text on screen |
| big numerals (BPM, tuner note, car mode) | displaySmall+ | 22–64 sp bold | tabular figures |
| minimum anywhere | labelSmall | 11 sp | |

Musical symbols: real `♭ ♯ °` glyphs from one helper per platform, never ad-hoc `b`/`#` in display text.

### 2.3 Spacing, size, shape

- Grid `4 · 8 · 12 · 16 · 24 · 32`. **(target)** screen edge padding 16 dp portrait, 12 dp landscape; between groups 16, inside a group 8, label to control 4.
- **Touch targets ≥ 44 dp** both axes (visual height may be 32 dp with padded hit area). Use `heightIn(min=…)`, not fixed `height(…)`, so 1.3× font scale does not clip.
- Heights: tab bar 60 (`--tabbar-h`) · app bar 48 (40 landscape) · transport dock 56 · list row 56 · sheet header 48.
- Radii: chips/pills 999 · buttons 12 · cards/panels 16 · sheets 24 top · drum cells 6 · popovers 12.
- Elevation by colour, not shadow: `bg` < `surface` < `surface2`; a hairline `line` border on anything floating.
- Icons: Material Outlined/Rounded (Android, `ShellIcons` for custom ones) and the `icons.ts` SVG set (web), 22 dp in bars, 18 dp in chips. **No emoji and no typed glyphs as icons** (`◀ ▶ ← → ‹ › ▲ ▼ ✕ ⋯ ↶ ⟲ ↻`): use ChevronLeft/Right, ArrowUpward/Downward, Close, MoreVert, Undo, Refresh, Casino, VolumeUp, Save, Headphones.

---

## 3. Shell and navigation

### 3.1 Tabs (as built; owner decision 2026-12-08: KEEP)

- **4 user-picked tabs + More.** `TabDest` enum + `SignalTabBar` (portrait, bottom) / `SignalTabRail` (landscape, left) in `Shell.kt`; web `renderNav()` in `ui.ts`. Both share one item renderer. Default Neck / Ear / Rhythm / Tuner; set and order edited in Settings > Personalize (`TabOrderEditor`), persisted as enum names (never rename `TabDest` entries).
- **More** lists every destination not tabbed (filtered by instrument via `availableFor`), plus Challenge stats and Settings. **(target)** sort More into Neck / Ear / Rhythm / Harmony / Library groups with headers; Settings becomes a gear in the app bar.
- Routing is the single `Sheet` enum + `AppState.openSheet / closeSheet`. `currentSheet == null` is home (the Neck). `Fretboard` and `Options` (Settings) open as modal bottom sheets over the neck; every other sheet is a full-screen route in the content area. The More overlay is a transient flag (`moreOpen`), not a route.
- The app restores the last screen and its choices on launch (`session` export/import).

### 3.2 Screen frame (target, review §3.0)

- One shared **app bar** per screen (`AppBar` in `Components.kt`, web `appBar()` in `dom.ts`): title (sentence case, `text`), optional context chip (the one piece of state always wanted, e.g. `Q 3/10 · 2 right`), an optional **middle slot** for one compact in-bar control (e.g. Drums' `Beat | Blocks` pill; it takes the free width after the chip), at most three icon actions, then `⋮` (holds `overflow` plus any actions past three). **No per-screen Back button** — the tab bar is always visible and system Back works (§3.3).
- **Global controls (every bar, 2026-12-19).** Before the screen's own actions every app bar (and the Fretboard home status bar) carries the **instrument chip** (`Guitar ⇄` / `Cavaco ⇄`; one tap switches instrument, applied everywhere at once — ear training re-voices for the new instrument) and a **Settings gear** that opens the full Settings sheet *over* the current screen (closing it returns you exactly where you were; Settings from More still works as before). Provided once at the root (`LocalGlobalBar` / `setGlobalBarHooks`), so a screen does nothing to get them. **Opt-out** (`instrumentSwitch = false`) only on screens tied to one instrument: cavaquinho Progressions and the guitar CAGED trainer. They do not count toward the three-action limit.
- Fixed action slots: Setup (Tune icon) opens that screen's setup sheet; Tone lives in the transport dock's tone chip — **on a screen with no dock, Tone stays a bar action** (Tune icon; e.g. Ear's Intervals / Note→Chord / Flavor / Inversions / Aug-Dim, which have no dock, and which also have no Setup action, so the icon is never ambiguous); Help in `⋮`.
- **Exception — car mode**: Ear's car mode owns the whole screen. It shows **no shared app bar**; its own `CAR MODE` banner (exercise · play counter + `Exit`) is the only chrome, so nothing glanceable competes with the slots.
- Body scrolls; an optional pinned quick row; the **transport dock** (`TransportDock` / `transport.ts`: Play leftmost 44 dp act-filled circle, BPM, tone chip) at the bottom on screens that sound.
- **Quick row + Setup sheet pattern (as built for the progression challenge, review §3.2).** A screen splits its controls by *when* they are used:
  - **Quick row** — at most five controls used *during* a question, pinned directly above the dock (scrolls sideways on a narrow phone, never wraps). A two-state choice is a real segmented control, never a chip drawn permanently "selected".
  - **Setup sheet** — everything that *configures the run*, in ONE bottom sheet opened by the bar's Tune action, in two labelled groups: **"This question"** (applies at once) and **"From the next question"** (source, generator, key, chord types). The groups replace parenthesised suffixes such as "(next Q)". A deeper editor (e.g. the generator settings) opens from a summary card inside the sheet.
  - **`⋮`** — run-level and rare actions (Restart, Quit, Car mode, Stats). **Restart all and Quit confirm** when the run has answered questions; with nothing answered they act at once.
  - No folds or "More tools" dropdowns in the body.

### 3.3 Back (as built since v2.106; review §4.6)

One priority chain, the same on both platforms. Each Back press handles exactly one level:

1. an open popover / dialog / menu closes;
2. an open sheet or panel closes (Fretboard, Settings, More, Tone, stats, setup sheets);
3. **Ear car mode**: asks "Leave car mode?" before exiting it;
4. **in-flight ear challenge** — any scored run on the sub-mode on screen with Q < total: progressions (diatonic or advanced), Intervals, Note→Chord, Flavor, Inversions, Aug/Dim (`earChallengeInFlight`, `MainActivity.kt` / `route.ts`): asks "Quit this challenge?"; Quit ends the run and stays on Ear;
5. a non-home screen goes home (the Neck), stopping its audio exactly like leaving by the tab bar;
6. on home, Back exits the app / leaves the site.

- **Android**: one `BackHandler` in `App()` (`MainActivity.kt`) for levels 3–5; levels 1–2 are dialogs, menus and `ModalBottomSheet`s, which are their own windows and consume Back first. Disabled on home, so the system exits.
- **Web**: `location.hash` is written on every screen change (`#neck`, `#ear/progressions`, `#drums`, `#loop`, `#tuner`, `#settings`, …). A two-entry history (home entry + one "deep" entry while anything is open) makes the browser Back button run the same chain via `popstate`; `Escape` closes the topmost overlay. A hash on load deep-links (new slugs and the legacy `#EarTraining`-style Sheet names).
- **(target)** predictive-back preview for sheets; rotation keeps transient UI state (`rememberSaveable` / state holders).

### 3.4 Future work (owner decision 2026-12-08, not built yet)

- **Loops keep playing across screens: YES.** Backing tracks (Drums, Looper, Metronome) keep sounding when you navigate away, with a mini "now playing" dock above the tab bar; question loops (Ear) still stop on leave. Today every screen stops its audio when left.
- Review items 8–15 (unified/mini dock, full-screen Settings with search, swipe layer, Ear restructure, responsive web) wait for the mockup `docs/design/2026-12-08-redesign-mockup.html` to be approved.

---

## 4. Component rules — one control per job (target, review §5.4)

| job | component | not |
|---|---|---|
| switch tool within a screen | **Tab strip** (text, underline) | chips, dropdown, header pill |
| pick 1 of 2–4, always visible | **Segmented** — the Signal `SegmentedRow` / web `segmented()` only | stock `SingleChoiceSegmentedButtonRow`, two chips |
| pick 1 of 5–12 | **Choice chips** in a fixed grid, `actContainer` fill when selected | FlowRow that reflows |
| pick 1 of many / long names | **Picker row** (`Label    Value ›`) opening a bottom-sheet list | `DropdownMenu` anchored to a button |
| pick many | **Filter chips** with a leading check when on | the single-select chip style |
| on / off setting | **Switch** in a labelled row (label left, helper, switch right) | chip, or a button with a tick in its label |
| on / off tool in a toolbar | **Icon toggle** (filled background when on) | text button |
| numeric value | **Stepper** `[−] value [+]` (tap value to type, long-press repeats); slider only when > 20 steps | bespoke rows |
| key selection | **Key stepper** `‹ G ›` + 12-key grid popover + dice for random | four different key rows |
| primary action | **Filled button**, one per screen | several filled buttons |
| secondary action | **Tonal button** (`surface2` fill) | outlined (reserved for destructive) |
| tertiary / inline | **Text button** | |
| destructive | **Outlined, error-coloured**; confirm only if not undoable; single deletes use an Undo snackbar | next to a safe action without a gap |
| command with an icon in a bar | **Icon button** 44 dp with `contentDescription` / `aria-label` + `title` | text glyph |
| reveal hidden answer | **Reveal card** | |
| transient result | **Snackbar** above the dock, Undo where relevant | silent state change |
| options for the current screen | **Setup sheet** (bottom sheet) | AlertDialog, DropdownMenu holding a Column, inline fold |
| confirm / name something | **Dialog** — destructive confirms and text entry only | settings |

- Labels: `Prev` / `Next` everywhere; the icon carries the direction. Sentence case on every button. Trailing `…` only when a dialog follows; never a typed `▾` — pickers show a chevron icon.
- **No typed glyphs or emoji in button / chip / menu labels** (◀ ▶ ← → ‹ › ▲ ▼ ▾ ▸ ■, ♪ ⚙ ✔ ✘ ✓ ✗ ↻ ↶ ✎ ✕ 🎲 🔊 …). An arrow *between two words* is harmonic notation (`I → iii focus`, `V7 → i`) and stays; musical accidentals ♭ ♯ are text. Verdict / status text (`✔ correct`) is not a label.
- **Shared pieces (as built).** Android `Components.kt`: `SegmentedRow` (the only user of the stock M3 segmented row), `TonalButton`, `DangerButton`, `IconLabel` (button content: leading/trailing icon + text), `PrevButton` / `NextButton` / `PlayStopButton` / `PlayActionButton` / `ForwardButton` / `PickerButton`, `StepPrevButton` / `StepNextButton` (icon-only steppers), `SwitchSettingRow`, `CheckChip`, `ChoiceGrid`, `DeleteIconButton`, and the `UiIcons` set. Web `dom.ts`: `segmented`, `switchRow` / `inlineSwitch`, `checkChip`, `choiceGrid`, `iconTextButton`, `prevButton` / `nextButton` / `playStopButton` / `playActionButton` / `pickerButton`, `stepButton`; `.btn` is the tonal button, `.btn.primary` filled, `.btn.text` text, `.btn.danger` outlined error; icons in `icons.ts`.
- Fixed grids in use: 12 roots (Fretboard chord / scale sheet) and the Theory interval picker in 6 columns; the interval-trainer answer chips in 4 columns.
- Pinned by `theory/src/test/.../ComponentLintTest.kt` (tag `gui`): no `SingleChoiceSegmentedButtonRow` outside `Components.kt`, no typed glyph / emoji in a label on either platform. Every screen is scanned — the Drums screen too since its consolidation pass (2026-12-10: icons for every row action and picker, tonal buttons, `SegmentedRow` for the tool / swing-model / export-length picks, a Switch row for Seamless loop); the allow-list is empty and must stay so.
- **Answer keys (owner decision: YES):** tap answers; **long-press plays the chord** (audition without answering), with a `LONG_PRESS` haptic.
- Web keyboard parity: Space = Play/Stop, `?` = shortcuts, `1–7` answer keys where the pad is visible, `Escape` closes the top overlay.

---

## 5. Feedback: haptics and motion (as built 2026-12-10; review §4.3, §4.5)

**One helper per platform.** Android `FeedbackFx.kt` (`rememberFeedback().haptic(kind)`, `Modifier.answerFx` / `answerFill` / `cellPop`, `animatedProgress`, `selectionColor`, `FadeThrough`, `VerdictHaptics`, provided by `ProvideFeedback` in `MainActivity`); web `src/app/fx.ts` (`haptic`, `answerFx`, `verdictHaptics`, `fxOnce`, `selectionFx`, `tweenWidth`, plus the `fx-*` classes in `style.css`). The shared spec — durations, shake / pulse curves, the tuner and verdict edge detectors — is `theory/.../FeedbackSpec.kt` / `src/theory/feedbackSpec.ts`, pinned by `FeedbackSpecTest` (tag `gui`) and the web `feedback` verify area, which also forbid any haptic outside the helper or from state / sequencer / audio code. Both switches live in **Settings > Look & tabs** and are persisted (Android DataStore, web localStorage) and carried in the user-data export (`settings.haptics`, `settings.reduceMotion`). Because the web DOM is rebuilt on every state change, its one-shot effects fire only when a slot's token changes (a new verdict, a new selection), never on a plain re-render.

### 5.1 Haptics

Android `HapticFeedbackConstants`; web `navigator.vibrate` where supported (absent on iOS Safari and desktop — silently). All behind **Settings > Look & tabs > Haptics** (on by default). Wired: `SegmentedRow` / `segmented()`, `CheckChip` / `checkChip()` / `chipRow()`, drum step cells, M / S / mixer toggles and palette chips (tick); answer verdicts in the progression challenge, intervals, inversions, aug / dim and flavor (confirm / reject, once per newly judged answer, silent when Prev lands on an answered question); the answer pad's long-press-to-audition, the web `pressable()` and the drum hold-to-clear (long press); the tuner (confirm once per entry into ±5 ¢, exit hysteresis 8 ¢, not while locked to the reference tone); destructive commits — `DangerButton`, `DeleteIconButton`, the Settings data confirms, drum track / phrase / beat / block deletes (reject). Android maps CONFIRM / REJECT to VIRTUAL_KEY / LONG_PRESS below API 30.

| event | haptic |
|---|---|
| step cell placed / cleared, chip toggled, segmented change | `CLOCK_TICK` (light) |
| value scrub detent (BPM, key stepper wrap) | `CLOCK_TICK` |
| correct answer | `CONFIRM` |
| wrong answer | `REJECT` |
| long-press recognised (audition, context menu) | `LONG_PRESS` |
| drag-reorder pickup / drop | `GESTURE_START` / `GESTURE_END` |
| tuner enters ±5 cents | `CONFIRM`, once per entry |
| destructive action committed | `REJECT` |

Never fire a haptic on the audio beat while a loop plays: the motor is audible and fights the click.

### 5.2 Motion

Small and fast; all of it off under **Settings > Look & tabs > Reduce motion** (off by default) and under the OS setting (Android animator duration scale 0, CSS `prefers-reduced-motion`, which `style.css` now consults). Built: answer pulse / shake (bar squares, the picked interval key, the single-answer verdict lines), the correct square's centre fill, the drum cell place pop (only after a tap, never on a load or a playhead pass), the challenge progress bar tween, segmented / check-chip selection tween, reveal card fade-through. Not built yet: screen cross-fade and sheet spring (they belong to the navigation refactor, review items 8–15).

| element | motion | duration |
|---|---|---|
| screen change | cross-fade | 120 ms |
| sheet / panel | spring to detent | M3 default |
| answer correct | fill `feedback` from centre + 1.04 scale pulse | 180 ms |
| answer wrong | 3-cycle 4 dp horizontal shake + error outline | 240 ms |
| reveal card | fade-through | 160 ms |
| drum cell place | 0.85 → 1.0 scale pop | 90 ms |
| playhead column | **no tween** (sample-honest); highlight only | — |
| progress bar / score ring | value tween | 300 ms |
| chip / segmented selection | background colour tween | 100 ms |

---

## 6. `FretboardView` — the centerpiece

`FretboardView.kt` (single `Canvas`) / `fretboardCanvas.ts`. Dot colours: root = coral (`--root-tone`), chord tone = teal, scale tone = blue (scale-tone token), picked = act outline ring; wood from `BoardColors`.

Fills the home screen's content area between the status bar and the context bar. Horizontal orientation.

- **`DISPLAY_FRETS` = 14 frets** drawn (frets 1–14, plus the open-string column). There is **no horizontal scroll** and no 24-fret extension — the whole 14-fret neck is always present; the user reaches detail by zooming/panning instead.
- **Empty on launch.** With no tool yet used, the neck renders with **nothing lit** — no chord, scale, or picked notes. Notes light up only once the user opens the Fretboard tool and selects a chord/scale/strum.
- **Fixed aspect ratio, letterboxed.** The neck is *always* drawn at a fixed long-horizontal / short-vertical aspect ratio (`neckAspect`, computed from `numFrets × 72 + 100` width units over `stringCount × 42 + 18` height units). It is centered and letterboxed inside whatever box the caller gives it, so the viewport's shape never stretches it. In a tall portrait viewport the short neck simply has empty space above and below it; in landscape it fills more of the width. This holds in **both orientations** (the app runs in `fullSensor`, not locked to landscape). In **portrait** the view **starts zoomed in on the first frets** at a larger size, so the neck doesn't open as a tiny letterboxed sliver.
- **Pinch-to-zoom + drag-pan**, within that fixed frame, via `detectTransformGestures` on a render-only `graphicsLayer` (layout size never changes):
  - **scale 1** = the whole neck exactly fits the viewport.
  - **minScale 0.5** = neck shrinks to half the viewport (zoom out).
  - **maxScale ≈ stringCount / 2** (≥ 1.5) = zoom in until ~2 strings fill the height.
  - Pinch is **focal-point** (content under the centroid stays put); drag pans, clamped so the neck can't be pulled off-screen.
  - The gesture detector covers the **whole box allotted to the fretboard** — including the empty letterbox margins above/below the neck — so pinch and drag work anywhere in the area, not only on the thin neck.
  - Because the transform is render-only, tap hit-testing still uses the un-transformed Canvas coordinates — Compose maps pointer coords back through the layer.
- **Strings ordered low-to-high from bottom to top**:
  - Row 0 (bottom)  = string 6 = lowest pitch (string index 0)
  - Row 5 (top)     = string 1 = highest pitch
- **Open-string column** on the left (~8% of width) holds the open-note letters and fret-0 marks; a faint separator line, then the **nut** (thin black bar). In **left-handed** mode the whole neck is mirrored horizontally (nut on the right, frets ascend right-to-left).
- **Fret wires**: nickel-colored vertical lines, drawn after the wood.
- **Inlays**: pearl dots at frets 3, 5, 7, 9 (single) and 12 (double); the 15/17/19/21/24 inlays only appear if `numFrets` reaches them (it doesn't at 14).
- **Open-string letters**: drawn at the left edge of the open column, amber, SemiBold. Convention: the **highest** string is lowercase, the rest uppercase — standard tuning reads `E A D G B e`.
- **Fret numbers below**: a dark strip under the wood with caption-color digits centered under each fret, plus a `0` under the open column.

### 6.1 Strings — realistic rendering

The bottom 3 strings (E2, A2, D3 in standard tuning — indices 0, 1, 2) are **wound bass strings**. The top 3 (G3, B3, E4 — indices 3, 4, 5) are **plain steel**.

```
Wound string visualization (bottom 3):
   ─/─/─/─/─/─/─/─/─/─/─/─/─/─/─/─/─/─/─/─/─/─/─/─/─/─/─/─/─/─/─/─
   ↑ tilted 1-pixel hatches every ~3 dp, alternating slightly lighter/darker
   ↑ underlying string is a wider stroke (~3.5 px on bottom, tapering to 3.0)

Plain string visualization (top 3):
   ──────────────────────────────────────────────────────────────────
   ↑ smooth gradient line (1.2-1.8 px), bright steel highlight
   ↑ slight specular gradient running its full length
```

String thickness gradient (bottom to top):
```
string 6 (low E)  ─── 3.5 px, wound, bronze base
string 5 (A)      ─── 3.2 px, wound, bronze base
string 4 (D)      ─── 2.8 px, wound, bronze base
string 3 (G)      ─── 2.0 px, plain, bright steel
string 2 (B)      ─── 1.6 px, plain, bright steel
string 1 (high E) ─── 1.4 px, plain, bright steel
```

This matches a standard light gauge (.010-.046) acoustic/electric set. We don't model "string color affected by tuning" — strings keep their thickness regardless of what they're tuned to.

### 6.2 Tap behavior

- **Default (`tapOnTouchDown` off):** a note fires on **tap-release** only, so a drag is claimed by the pan/zoom gesture and **dragging the neck never sounds a note**. Toggleable in Settings.
- **`tapOnTouchDown` on:** a note fires the instant you touch down (more immediate, but a swipe-start also sounds).
- Tap a fret cell → that position is **selected & sounded** (and inspected in the info line below the neck) in Chord/Scale modes.
- In **Strum (Pick)** mode, tap → toggles that position's inclusion in the strum set.

### 6.3 Wound vs plain strings

The neck draws realistic strings; the wound/plain split depends on string count, not on tuning.

- **Guitar (6 strings):** the bottom half (low E/A/D, indices 0–2) are **wound** — a bronze base line with a dashed darker-bronze hatch overlay and a thin bright highlight; thickness `4.0 − 0.5·s` px. The top half (G/B/e, indices 3–5) are **plain** — a single bright-steel line with a specular highlight; thickness `2.1 − 0.3·plainIdx` px.
- **Cavaquinho (4 strings):** all strings render **plain** (no wound bronze), reflecting its short scale and similar-gauge nylon/steel set.

Dot and label sizes are scaled by the *smaller* of string-spacing and fret-spacing, so they stay round and sensible at any letterboxed aspect (a tall portrait neck has huge string spacing but the dots don't balloon).

---

## 7. `ScalePosition` algorithm

Pure-Kotlin function in the `theory` module.

**Where it is used:** Fretboard mode's scale overlay only. It is deliberately
*not* used by the Guitar-practice Explore tab (§13.1), which serves the CAGED
sheet's own diagrams instead. The reason: this algorithm keeps every scale tone
inside a 5-fret window, and because the B string sits a major 3rd (not a 4th)
above the G string, one PITCH lands twice in such a window — G-string fret *n*
and B-string fret *n*−4 are the same note. That is fine for "show me the scale
around here" and wrong for "here is the fingering".

```kotlin
data class ScalePosition(
    val anchorFret: Int,        // fret on the lowest string where the position is anchored
    val anchorPitchClass: PitchClass,   // which scale degree this position is built around
    val firstFret: Int,         // lowest fret in the position
    val lastFret: Int,          // highest fret in the position (≤ firstFret + 4)
    val positions: List<FretPosition>,   // every (string, fret) in this position that belongs to the scale
    val rootCount: Int,
)

fun Scale.positionsFor(
    root: PitchClass,
    tuning: Tuning,
    numFrets: Int,
    maxFretSpan: Int = 4,        // 4-fret-gap = 5-fret span (frets N to N+4 inclusive)
    minRootInstances: Int = 2,
): List<ScalePosition>
```

**Algorithm** for each scale degree `i` (anchors the position):

1. Compute `anchorPitchClass = root + scale.intervals[i]`.
2. Find the lowest fret on the bottom string (index 0) where `anchorPitchClass` occurs in `0..numFrets`. Call it `anchor`.
3. Define window `[anchor .. anchor + maxFretSpan]` (5 frets total).
4. Collect every `(s, f)` in the window where `Fretboard.noteAt(tuning, FretPosition(s, f)).pitchClass` is in the scale's PC set.
5. Count root instances among collected positions.
6. If `rootCount >= minRootInstances`, emit `ScalePosition`. Otherwise skip (rare for diatonic scales; can happen for degenerate cases).

The number of emitted positions equals the number of scale degrees that satisfy the root-count constraint. For:
- 7-note diatonic ⇒ 7 positions
- 5-note pentatonic ⇒ 5 positions
- 6-note blues ⇒ 6 positions

**Edge cases**:
- Anchor pitch class not present on string 0 (e.g., capo above the highest occurrence) → skip that degree.
- Window extends past `numFrets` → truncate.
- < `minRootInstances` roots in window → skip.

Tests will assert (for C major, standard tuning):
- exactly 7 positions returned
- each has span ≤ 5 frets
- each has ≥ 2 roots
- position 1 anchor = C on low E string fret 8

---

---

## 8. Decisions in force

- Dark / Light / Auto theme, five accents, user-picked tabs — all persisted on both platforms.
- 6-string guitar + 4-string cavaquinho (Settings > Instrument); wound/plain split is computed from string count.
- No emoji anywhere in the UI.
- The neck rendering stays as-is (only recoloured by the palette).
- Owner decisions 2026-12-08: keep user-picked tabs; long-press-to-audition on answer keys; loops keep playing across screens (future, §3.4).

---

> Sections 9–13 are per-screen detail. Their header descriptions (ALL-CAPS titles, `Back` buttons, AudioQuick) predate §3.2 and are being replaced screen by screen; §3–§5 win where they disagree.

## 9. Tuner screen (`TunerScreen.kt`)

A full-screen route. Layout (column inside the content area):

- **Top bar**: `TUNER` title, `A4 = NNN Hz` read-out, AudioQuick, `Back`.
- **On-the-fly tuning chips**: a FlowRow of the current instrument's preset tunings + the user's saved custom tunings, so the tuning can be changed without opening Options. The active tuning is selected.
- **Center dial**: a quarter-ring (90° sweep, apex at north) spanning ±50 cents, with major/minor/micro cent ticks and a pivoting needle. The big detected-note label sits in the middle and turns **green + "IN TUNE"** within ±10¢. The note label is **tappable** → plays the equal-tempered reference tone and locks the dial to "spot on" for the ring-sustain duration. In **portrait** the dial is constrained to a compact **1.1:1** box and centered; in landscape it fills the space. The ring's radius is `min(0.66 * w, 0.72 * h)` and every stroke, tick and the needle scale with it (`k = radius / 450`), so the gauge keeps its proportions at any size. Both numbers were retuned in v2.72.4 after measuring on a phone: at the old 1.5:1 box and `0.46 * w` radius, a 90° arc spans only `1.41 * r` — about 65% of the width — which read as a thin sliver floating in a mostly empty column. If the mic permission is missing, a `MicPermissionPanel` with a Retry button shows instead of the dial.
- **Reference row** (bottom): one `OutlinedButton` per open string of the current tuning (low→high), each showing `S<n>` + note+octave; tapping plays that string's reference tone and locks the dial.

---

## 10. Ear training screen (`EarTrainingScreen.kt`)

A full-screen route. Header: `EAR TRAINING` + AudioQuick + `Back`. Below it:

1. **Sub-mode + mode selectors** — two **compact side-by-side dropdowns** (`DropdownMenu`s): the **sub-mode** dropdown (`Progressions` · `Note→Chord` · `Flavor` · `Inversions` · `Aug / Dim`) and the **Practice / Challenge** dropdown. This replaced the earlier wrapping 5-`FilterChip` row plus the full-width Practice/Challenge segmented bar: the two-dropdown header is much shorter, so the header no longer dominates the screen and the freed vertical space goes to the scrollable body. Every sub-mode still has both Practice and Challenge.

The body switches on (sub-mode × mode). The **Progressions** sub-mode also shows an **"Advanced (non-diatonic) progressions"** `Switch` above the body (§10.1).

### 10.0 Progressions (diatonic)

Highlights of the **Progression Challenge** (the most elaborate view):

- A challenge is **15 progressions**. Config screen explains the rules + a `Start challenge ▶` button (with the shared `ProgressionSettings`).
- **In-flight frame (GUI review §3.2, 2026-12-10).** App bar: `Ear training` + chip `Q k/10 · n right` + Setup (Tune) + `⋮` (`Restart this progression`, `Restart all 10`, `Quit challenge`, `Car mode`, `Stats`; Restart all / Quit confirm once anything is answered). The Practice/Challenge and sub-mode rows stay visible while a run is in flight (2026-12-19, owner: hiding them read as missing buttons), followed by a row of labelled buttons `Setup` · `Restart all 10` · `Quit challenge` (same actions as the icons); a 3 dp progress bar sits on top of the body. `Show chord on fretboard` is also a switch right under the bar squares, not only in Setup. **Every ear tab and challenge has a `Show chord on fretboard` switch** (Progressions, Advanced, Note→Chord, Flavor, Inversions, Aug/Dim, Intervals, Drill, Workout; not car mode, which is hands-free). **Ear-training boards let the page scroll:** a mostly-vertical one-finger drag scrolls the page, a horizontal drag pans the neck, two fingers pinch; on the web the wheel scrolls the page unless Ctrl is held. The main Fretboard screen keeps every drag/wheel for the neck. **Quick row** above the dock: reference sound `Chords | Notes` (segmented), `Hear 1–5–1`, `Key ?` (tap reveals key & mode in place), `↻ Re-roll`, `Songs ♪`. **Setup sheet** — *This question*: Voicing Standard/Shell, Transpose, Show chord on fretboard, Keys follow playhead, Show answer on miss, Tap a key to hear it (swap); *From the next question*: Mix chord types and voicings, Drawn from (Generator / Drill list), generator summary card → generator settings. Advanced/circle runs have no quick row; their Setup is the generator sheet. The old `Challenge · More tools ▾` fold is gone.
- **Per-question history + Prev/Next.** The challenge keeps a per-question history. `← Prev` returns to an earlier question and **restores its saved answers** (so an accidental `Next` is recoverable); `Next →` advances. These are pinned at the **top** — previously only a bottom `Next` button existed.
- **Hear a degree = long-press its answer key** (owner decision 2026-12-08). Tap a degree key = answer; long-press (~450 ms; web also Shift+Enter on a focused key) = play that chord *in the hidden key* without answering — the full chord, or its bare root when the quick row says `Notes`. A one-time coach mark above the pad ("Long-press a key to hear it") disappears once dismissed or once a key is auditioned; Setup's `Tap a key to hear it` swaps tap and long-press. This replaced the separate row of seven plain-numbered reference buttons and its duplicate `▶ Play` (the dock has Play). Selecting an answer still never plays a chord.
- **Per-bar degree keyboard (default answering tool):** each of the 4 bars is rendered as a **square** the user taps to open a degree **keyboard** — a row of scale-degree keys with a Major/Minor **shift** that relabels the same seven shared diatonic chords, so relative-major/minor answers (e.g. major I–IV–V vs minor III–VI–VII) are accepted as **equivalent**. An **extensions row** is shown only when the level uses 7ths/extensions; triads get a simplified keyboard. The bar **auto-scores** on selection — the square turns green/red and reveals `✔/✘ answer`. (This replaced the earlier inline answer chips.)
- **Answer keyboard follows the playhead (v2.74).** While the progression loops, the bar the keyboard answers for **walks with the playhead**, so a hand already on the keys can answer each bar as it sounds instead of tapping its square first. Armed at the start of every question and **disarmed by the first manual pick** (a square tap, its `▶`, or a web arrow key) — choosing a bar by hand means "I want to work this one", and having the target walk away mid-answer on the next bar boundary is exactly the frustration this must not cause. The **next question re-arms it**, so a disarm never outlives the progression that caused it. Toggle: `Keys follow playhead` in the Setup sheet's *This question* group.
- **"Next question → / See score →"** is **always enabled**; any bar left unanswered is **credited as correct** (caption: "Unanswered bars count as correct.").
- **"✗ Mark wrong (add to Drill)"** — full-width outlined button under Prev/Next (diatonic generator only). Sends the current progression + its exact take to the Drill list even if every box ends correct (for answers reached after several tries); the score is untouched. Once marked it reads "✓ On the Drill list", disabled.
- **Tonic banner.** Shown directly under the bar squares, and **only when the progression does not start at home** (v2.78.2 — `progressionHomeIsObvious`). Three cases, in order:
  - **Its own `I`, or the relative tonic in bar 1** → **nothing at all**: no card, no marker. `vi–V–IV–V` is `i – bVII – bVI – bVII`, a minor vamp that *opens* on its `i`; the ear has an anchor from the first chord, so there is nothing to say. (Flagging it `◆ NO TONIC ◆` was the bug; keying the card on whether it *ended* on the tonic was the half-fix.)
  - **Relative tonic present but not first** (`IV–V–iii–vi` reaches `vi` in bar 4) → **neutral** `◆ READS IN THE RELATIVE MINOR ◆` card (`… MAJOR` for a minor progression carrying `bIII`), whose body says the one useful thing: *"the tonic is not the first chord — it is bar 4, the relative minor's i"*, then the relative reading `bVI – bVII – v – i`. Library/drill marker `◆ relative minor` / `◆ relative major`.
  - **Neither tonic anywhere** (e.g. `ii–V–IV–V`) → **error-tinted** `◆ NO TONIC ◆` warning and the `◆ no-tonic (hard)` marker.

  The relative Roman line names every bar, so it **is the answer** — printed in Practice and the library, and in Challenge only once every bar already carries a verdict (`challengeAllBarsAnswered`).
- **Circle-of-fifths banner (v2.82).** When 3+ consecutive chords move round the circle in one direction — every root a perfect 4th up (`ii–V–I`, "falls a 5th") or a perfect 5th up (`I–V–ii`) — a card styled exactly like the neutral relative-tonic card appears under the tonic banner: `◆ CIRCLE OF FIFTHS ◆`, a line naming the bars and the direction, then the chain (`ii7 → V7 → Imaj7`) in the act colour. Read off the **resolved roots** (`EarTraining.circleRun`), so it works for every generator; steps wrap across the loop (`V` in bar 4 → `I` in bar 1 counts); the diatonic `IV→vii°` tritone does **not** count. It names bars, so it appears **only once every slot is filled**: Challenge — every bar answered; Practice — every bar revealed; Advanced — the answer card open.
- **Answers named from the opening tonic (v2.82).** When bar 1 **is** the relative tonic — a major progression opening on `vi`, a minor one opening on `bIII` — the ear takes it as home, so every revealed answer (Challenge answer, Practice slot, Car slot + its spoken label) is numbered from **there**: a major `vi7–IVmaj7–Imaj7–V7` reads `i7 – bVImaj7 – bIIImaj7 – bVII7`, never `Imaj7` for a chord heard as `bIIImaj7`. Scoring is unchanged — both keyboard rows already score as the same chord (`EarTraining.openingRelativeLabel`).
- Optional fretboard (switch in Setup) renders a 220-dp `FretboardView` of the current/last shape under the bar squares.
- **Compact density (Android, v2.72.1).** The three blocks you touch on every question are deliberately tighter than stock Material so the whole answering loop — references, squares, keyboard — fits one phone screen without scrolling: a bar square is a **44 dp** box with a 19 sp numeral and a **26 dp** `▶`, and every answer-pad chip is **28 dp** (Major/Minor shift chips 30 dp) inside a 6 dp card with 3 dp grid gaps. Web needs none of this — its chips are already 4 px-padded and its rows flow at text height.
- **Score screen** (`ChallengeDoneCard`): big `score / total` bars-correct, duration, a **wrapping per-question dot strip** (15 numbered squares, green/red/outline), and a **High-scores table** — best first, ties broken by faster completion time (`CHALLENGE_SCORE_ORDER`), each row showing rank, `score/total`, time, and date; the current run is **bold + "← you"**. The just-finished run is merged in locally so it shows even before the async DataStore write lands. `Restart` / `Exit`.

The config screen also carries the entry to **Car mode** (see §10.4).

Practice (Progression) mode mirrors the transport and settings but reveals answers via `RevealCard`s and adds a `→ Looper` button that pushes the current progression into the Loop tool. Note→Chord and Flavor sub-modes follow the same Practice/Challenge pattern with their own question types.

### 10.1 Progressions — Advanced (non-diatonic)

When the **"Advanced (non-diatonic) progressions"** `Switch` is on (only shown for the Progressions sub-mode), the diatonic generator is swapped for a curated library of borrowed chords, secondary dominants and jazz turnarounds. Both Practice and Challenge share one body (`AdvancedProgressionBody`):

- A **key picker** (`KeyDropdown` — Random or a fixed key) and **Play ▶ / Stop ⏹** + **Next →** transport.
- A **per-chord ▶ row** — one `OutlinedButton` per chord, labelled with **plain numbers** (`▶ 1`, `▶ 2`, … positional) rather than Roman numerals, so auditioning a chord doesn't reveal the key's quality. Once revealed, the reveal card (below) shows the Roman-numeral line.
- A **reveal card** that, when tapped open, shows the progression **name**, the **Roman-numeral line**, the **chord symbols**, and the **key** (e.g. "in C major").
- An **always-visible "About this progression"** teaching-note card (secondary-container tint) explaining the harmonic device — shown even while quizzing.

The **Advanced Challenge** runs a fixed number of progressions and is **self-marked**: you reveal, then tap **✔ I got it / ✘ Missed** (both enabled only after revealing), then **Next → / See score →**. It ends on the shared `SimpleDoneCard`.

### 10.1b Drill — replaying the renditions you missed

The Drill tab lists every progression missed in a Progression Challenge, most-missed first, each with `▶ Loop` / `✕`.

A miss now saves the **rendition**, not just the progression: the key it was played in and the exact MIDI pitches of every bar (`EarTraining.MissedTake`, stored beside the miss counts). `▶ Loop` replays **that** take verbatim — same key, same octaves — and each row's caption says which key it was heard in (`Minor · missed 3× · as heard in F♯m`). The reason is that the octave placement is often the whole difficulty: `i–bVII–bVI–v` is a different puzzle when the last two chords sit an octave off the `bVII`, and a drill that re-voices from scratch quietly drills the easy version instead.

The per-bar voicing chips still override it, and with a take loaded the reset button reads **`Auto (as heard)`** rather than `Auto (voice-led shell)`. A miss recorded before takes existed (or one whose bars can't be voiced) falls back to the old behavior — canonical key, freshly voice-led shell — and the caption says so. Clearing a row (`✕`, or `Clear drill list`) drops its take with it. The **Drill-list challenge source** deliberately keeps drawing a random key and a fresh voicing: that is a re-test, and re-testing the identical rendition would train recognition of one recording rather than of the harmony.

### 10.2 Inversions

Practice (`InversionsView`): a **"Chord types"** palette (`FilterChip`s over `invPalette` — maj, m, sus2/4, aug, dim, 7, maj7, m7, m7♭5, dim7, 6, m6, 9, …) to enable which qualities can appear; **New chord ▶ / Replay**; a **"Which inversion?"** guess-chip row (`Root position / 1st inversion / 2nd … / 3rd …`, count depends on the chord) where **tapping a chip auditions that inversion** so you can compare; then a **reveal card** (inversion name + root+quality) with a `✔/✘` line once revealed.

Challenge (`InversionsChallengeView`): same palette on the config screen, then scored rounds — `Round k / N`, running `Score`, `Restart`, `Quit`; **Replay ▶**, the same guess chips (disabled after answering), a **Submit** button, the correct/answer line, and **Next → / See score →**. Ends on `SimpleDoneCard`.

### 10.3 Aug / Dim

Practice (`AugDimView`): a **"Chord types"** palette over `augDimPalette` — `Augmented (+)`, `Diminished (°)`, `dim7 (°7)`, `m7♭5 (half-dim ø)`, `7♯5 (aug 7th)`, `maj7♯5` — to enable qualities (default: Augmented + Diminished); **New chord ▶ / Replay**; a **"Which chord?"** guess-chip row (only the *enabled* qualities) where **tapping a chip auditions it**; then a **reveal card** (root + quality + family) with a `✔/✘` line.

Challenge (`AugDimChallengeView`): same palette on the config screen (Start is disabled until at least one quality is enabled), then scored rounds (`Restart` / `Quit` in the header) with **Replay ▶**, the guess chips, **Submit**, the answer line, and **Next → / See score →**. Ends on `SimpleDoneCard`.

### 10.4 Progressions — Car mode (hands-free)

A **hands-free** variant of the Progression challenge, for practising while driving. `EarMode` has a third value, `Car`, alongside `Practice`/`Challenge`.

**Entry point.** A full-width secondary `Car mode — hands-free` button on the Progression **Challenge config screen**, directly under `Start challenge ▶`, with the caption "5 plays per progression, revealing one more chord each play. Not graded." It lives there deliberately: that is the screen you sit on *before* driving, it inherits the generator settings shown immediately above it, and it is unreachable while answering, so it cannot be mis-tapped mid-question. It adds **no permanent chrome** — no new tab, no dock button, and it is **not** a third segment in the Practice/Challenge picker (both platforms now pass `Practice, Challenge` explicitly instead of `EarMode.entries`, or a Car segment would appear labelled "Challenge").

**One exercise** (all timings from `theory/CarMode`, mirrored in `chorect-web/src/theory/carMode.ts`):

| step | timing |
|---|---|
| 3 lead-in beeps announcing a new exercise | onsets at 0 / 500 / 1000 ms, scheduled on the **audio clock** so the spacing is sample-accurate |
| first chord | 1500 ms — one more gap after beep 3, giving "3-2-1-go" |
| the progression sounds 5 times | one chord per bar, the same voice-led `soundBar` path the practice looper uses |
| silent self-assessment gap | 4000 ms, then auto-advance draws the next exercise |

The beep is an 880 Hz sine, 140 ms, 5 ms linear attack then exponential decay — **synthesised** by `audio/CueBeep`, so no asset ships. 880 Hz sits above the progression voicings (MIDI 45-70 ≈ 110-490 Hz) and above the sub-500 Hz road-noise hump, so it cuts through a car cabin.

**Reveal ramp.** Round 1 reveals nothing (guess blind); each later round reveals one more slot. For a 4-chord progression: `? ? ? ?` → `I ? ? ?` → `I V ? ?` → `I V vi ?` → `I V vi IV`. Three-chord advanced/circle progressions clamp. The count is **derived** (`CarMode.revealedSlots(round, slotCount)`), never stored, so it cannot go stale.

**The reveal waits for the playhead.** A round's newly-earned slot lights up **when the chord under it sounds**, not at the top of the round — you hear the chord and read its function in the same instant, instead of reading ahead of the sound. Slots earned in earlier rounds stay up, so nothing ever un-reveals mid-exercise. Still derived, from round *and* playhead: `CarMode.revealedSlotsAt(round, playheadSlot, slotCount)`.

**Tap a slot to hear it, double-tap to peek (v2.82).** Every slot is a target for its whole area (nothing smaller is hittable at arm's length in a car). A **single tap replays that slot's chord** — the same cached voicing the exercise plays, without moving the playhead (the reveals read it). A **double-tap shows a hidden slot's function** immediately, ahead of the schedule — for when you have committed to an answer and want it now; double-tapping a peeked slot re-hides it, so a stray thumb is undoable, and a slot the schedule has already revealed stays revealed, because that answer is spent. The single tap waits out the double-tap window (~280 ms web, the platform timeout on Android) so a peek never also fires two replays; web slots carry `touch-action: manipulation` so a double-tap never zooms.

**← Prev (v2.82).** Steps back to the previous car exercise — the same chords in the same key, so the same voicing — and replays it from the lead-in. Car mode keeps its own 20-deep history; it never touches the Practice ← Prev stack of the view it borrowed. Peeks belong to **one exercise**: every draw, replay and auto-advance clears them.

**Layout.** Car mode owns the whole content column — the tab bar (portrait) / tab rail (landscape) stays, per the Studio invariant, but the sub-mode chips, mode picker, answer pad, degree-reference row, fretboard, transport dock and generator card are all gone:

```
CAR MODE     Exercise 7 - play 3/5                 Exit
Diatonic  -  7th chords                          (read-only)
+---------+  +---------+  +---------+  +---------+
|    I    |  |   V7    |  |    ?    |  |    ?    |   slots fill all
+---------+  +---------+  +---------+  +---------+   remaining height
              * * * o o   (round dots)
[← Prev] [ Replay 5x ] [   Next   ] [   Stop   ]     56dp; Prev narrower
[x] Auto-advance (4 s gap)
[x] Speak each chord as it appears
    Over the music - "4 minor" for iv, "4 major" for IV.
Voice level: 90%
[=================o----]                             releasing speaks a sample
100% is as loud as the voice goes - past that, raise the device volume.
```

- Slot labels are sized off the **shorter** viewport edge (`clamp(40px, 13vmin, 132px)` web; `min(width/slots, height) * 0.42` on Android), so **one layout serves both orientations** — landscape simply makes the slots taller.
- The sounding slot takes the accent fill + inset ring, so a glance shows *where* in the bar cycle you are.
- Hidden slots show `?` at 45% opacity, and are tappable (see the peek rule above). Labels are **Roman-numeral functions only** — never chord symbols, and the key is **never** shown (per the ear-training digest: work directly in function).
- Idle state: one 72dp `Start ▶` plus an "≈N s per exercise" estimate from `CarMode.exerciseMs`, and the line "tap a slot to hear its chord - double-tap to peek at it".
- Existing tokens only (`--surface2`, `--act`, `--line`, `--muted`), so both themes work with no new palette entries.

**Chord voice (v2.74).** A TTS voice reads each slot's function **at the instant that slot appears** — as the playhead-gated schedule uncovers it, or when you tap one to peek — never before. The words come from the pure `CarMode.speechFor`, so both platforms say the same thing and it is unit-tested: the numeral becomes a *degree number* and the case becomes a spoken *quality*, because over road noise "four" alone is useless — `IV` → "4 major", `iv` → "4 minor", `bVImaj7` → "flat 6 major 7", `V7` → "5 dominant 7", `vii°` → "7 diminished".

It is an **overdub, not a replacement**: it plays alongside the chord and neither platform ducks or takes audio focus — the point of the drill is to hear the chord. Its level is a **slider** (`Voice level: N%`, `CarMode.SPEECH_VOLUME_MIN`…`_MAX` = 0.1–1.0, default `CarMode.SPEECH_VOLUME` = **0.9**), not a constant: it shipped at 0.35 on "sit under the music" reasoning and was simply inaudible in a moving car, so the slider is what trades intelligibility against masking. Releasing the slider **speaks a sample** so it can be set by ear without waiting for the next chord. 1.0 is a hard ceiling on both platforms (Android `KEY_PARAM_VOLUME` and `SpeechSynthesisUtterance.volume` are each capped there) — louder than that is a device-volume problem, and the caption says so. Each label is spoken **once per exercise**, and every utterance cancels the previous one, so a fast tempo truncates rather than building a backlog that drifts behind the playhead. A device with no TTS engine simply stays silent. Android: `Speaker.kt` (owned by the Activity, shut down in `onDestroy`); web: `speech.ts` over `speechSynthesis`. Both are injected into the ear state as a `(String) -> Unit` where the **empty string means "stop talking"**, so the state layer stays Context- and DOM-free.

*Default: ON, for road-testing. Flip to OFF before this ships (`TODO(car-voice)` in both state files).*

**Not graded.** Car mode never touches `challengeActive`, `challengeLog`, the guess arrays or `reportChallengeDone`, so a half-finished challenge survives a drive intact. The reveals *are* the feedback; you self-assess during the gap.

**Cancellation, wake and rotation.**

- `stopLoop()` is the single cancellation point for both the practice looper and the car driver, so `switchTab`, `release`, the transport dock's Stop and the Android `onDispose` guard all cancel a running exercise for free. A cancelled exercise **freezes** its reveals rather than spoiling the rest.
- The screen is kept awake by `keepScreenOn` (Android — no manifest permission needed) and the **Screen Wake Lock API** on web, re-acquired on `visibilitychange`; a browser without the API still runs car mode, it just lets the screen sleep.
- **Rotation does not cancel** — the driver job lives on `AppState.scope`, not on the composable. **Navigating away does.** On web, hiding the tab stops the exercise, because background tabs clamp `setTimeout` to ≥1 s and would smear the bar grid.

All generators apply (diatonic / I→iii focus / 3rd-vs-6th focus / advanced / advanced II / sus / circle), including the key and chord-level settings, because car mode draws through the existing `nextProgression()` / `nextAdvancedProgression()`.

---

## 11. Drums screen (`SambaLooperScreen.kt`)

A full-screen route — a step-sequencer drum machine. The **whole page is vertically scrollable** (`verticalScroll`) so it fits short-height (landscape) layouts.

- **Voice audio**: the drum voices now sound from **bundled recorded one-shot samples** (WAV assets under `assets/drums/<instrument>_<voice>.wav`, decoded once and cached), with the on-device synth as a **fallback** when a sample is absent. The on-screen behavior — cell cycling, the `▾` voice-audition popup, M/S, save/load, pinch/scroll — is **unchanged**.

- **Layout (portrait, top to bottom; GUI review §3.4, both platforms)**: app bar → notes (when open) → meter + swing line → grid → `＋ Track ▾` + one-line tool hint → tool row → two-tier dock.
- **App bar** (shared `AppBar` / `appBar()`): title `Drums`; the **beat-name chip** (`Samba partido alto ▾`, `Untitled beat ▾` after an edit) opens **Load… / Save… / Rename…** (Rename saves under the new name and drops the old saved copy; a built-in stays); the `Beat | Blocks` pill in the middle slot; **Undo** icon, always visible, greyed when there is nothing to undo — **long-press = Redo** (web: also right-click, Ctrl+Shift+Z / Ctrl+Y; a new edit clears the redo stack); `⋮` holds **file operations only**: Save as…, Export beat…, Export audio (WAV)…, Import…, Clear cells, Remove all tracks, Notes, Gesture help, and on Android **Lock landscape** (a persistent toggle saved with the drums session; the screen never auto-rotates — web has no orientation lock). On web, Load… scrolls and flashes the always-open beats side panel.
- **Meter + swing line** (one line above the grid): the **meter chip** `2 bars · 2/4 · 16ths ▾` opens a popover with the bars stepper, time signature, division, the Shift (translate) control and, when the beat has no opening, `＋ Opening ▾`; the **swing chip** `Swing 35% ▾` (`Swing off ▾` at 0, `Swing –` off a 1/16 grid) opens the amount slider + swing-model selector with its formula.
- **Meter** (in the meter popover): a **bars stepper** (± the number of bars) plus two dropdowns — **time signature** (2/4, 3/4, 4/4, 6/8, …) and **division** (1/4, 1/8, 1/16, 1/32). The default is **2 bars of 2/4 in sixteenths (16 slots)**. Changing any of these reshapes the step grid, the beat/bar separators, and the caption; playback timing is **division-aware**. The popover edits whichever section (opening or loop) was touched last and says which.
- **Swing**: Brazilian 16th-note swing (0 = straight) — only meaningful on a 1/16 grid; elsewhere the slider is disabled and the popover says why.
- **Translate (Shift)** (in the meter popover): rotates the loop by ±n slots with **wrap-around** — `◀` / `▶` shift by one slot, or type an amount and press **Go**. With a **track selected** it rotates **that row alone** and the label names it — `Shift · Tamborim`.
- **Tool row** (pinned above the dock, always visible): ONE radio `Draw | Accent | Dynamics | Erase` (state: a single `DrumTool` enum — it replaced the three hand-kept-exclusive Erase/Accent/Dyn toggles and the palette's own Cycle/voice/Erase brush, so there is one Erase). With a track selected, its name and **voice chips** follow: `↻` (cycle, the default) and one chip per voice — tapping a voice previews it and switches to Draw, after which a tap on that track's cells places the voice (a same-voice cell clears). The track's Mixer / ⧉ Dup / 💾 phrase / ✕ deselect chips sit at the row's end until the track long-press menu (review item 13) replaces them. The row scrolls horizontally on narrow screens.
- **Tool hint**: one muted line under the grid that changes with the tool (`Draw: tap a cell to cycle its voices · hold = clear …`, `Erase: tap any cell to clear it`, …). The full gesture legend is a dismissible card shown from `⋮ > Gesture help`.
- **Dock**: Play/Stop, BPM readout + ±5 steppers, then the **Tap** (tap tempo) and **Click** (metronome, filled when on) chips, the tone chip; second tier: tempo slider + master fader.
- **Playhead lead** lives in **Settings** (Options sheet, under Audio latency): `Drums playhead lead: N ms`, 0–250 ms (step 10, default 80). The grid highlight moves this much before its hit sounds; per device, saved with the mixer levels.
- **Master fader** (in the transport dock, next to the tempo — drum machine only): `🔊` + a short slider + a `nn %` readout, one output level for the step grid, Blocks **and** the metronome click. It is a **monitoring** level, not part of the beat: it is stored per device beside the per-voice trims (reserved key `~master`), so saved/exported beats and the WAV render are unaffected by it. Every other screen's dock omits the block entirely.
- **Grid**: one row per `PercussionInstrument`, each row a step grid sized to the current meter (default 16 cells = 2 bars of 2/4 in sixteenths), with thicker gaps after each beat and a wider bar gap at each bar boundary — both derived from the selected time signature and division. The grid uses **fixed-height rows** (`ROW_HEIGHT_DP`, not weight) so each track's name, `▾` voice popup, and **M/S** toggles always have room and never get clipped in either orientation.
  - **Gestures** (on the grid container, render-only `graphicsLayer`, so cell taps still hit and tap-testing maps back through the layer):
    - **2 fingers** → **independent X/Y zoom** + pan. `scaleX` and `scaleY` are decoupled, so a two-finger spread can change the grid's **aspect ratio** (stretch wider or taller) — handy in portrait where the default grid looks squished. Both axes clamp to `0.4`–`4`; pan is focal-point and clamped so the grid can't be pulled off-screen. The pinch consumes its events so it doesn't trigger scroll or taps.
    - **1 finger, when zoomed** (either axis > 1) → **drag-pans** the grid (clamped).
    - **1 finger, when not zoomed** → **not consumed**, so it falls through to the page's vertical scroll, and **cell taps still toggle steps**.
  - Tapping a cell **cycles through all of that instrument's voices** (silent → v1 → v2 → … → silent); **long-press clears** the cell. Filled cells show the voice glyph; a tinted/bordered column tracks the playhead while looping. Voice counts differ per instrument: **Surdo 3** (open ring `●`, muted bass `◐`, tap `·`), **Tamborim 3** (clack `●`, muted clack `◐`, tap `·`), **Pandeiro 5** (bass open `●`, bass muted `◐`, slap `✦`, jingle `○`, jingle hi `◌`), **Agogô 2** (low bell `▼`, high bell `▲`). What a tap does depends on the **tool** (see Tool row); cycling is Draw's default.
- **Per-track controls** (left of each row, `ROW_LABEL_DP` wide): the instrument name with a `▾` — **tapping it opens a voice-audition popup** (`DropdownMenu`) listing **each of that instrument's voices** (glyph + name); tapping a voice previews it (popup stays open to compare). The popup also holds a per-instrument **volume slider** (0–100 %), applied as a per-voice gain at mix time. Below the name, **M (mute)** and **S (solo)** toggle tags (outlined off, filled on — error-red for mute, amber for solo). Rows that aren't audible (muted, or not soloed when something else is) are dimmed to 40%.
- **Under the grid**: `＋ Track ▾` (track presets, then catalog instruments not yet in the kit) and, when zoomed, `Reset zoom`.
- **Blocks view** (same split): the **block-name chip** opens Load block… / Save block / Rename…; the app bar's **Grid** icon toggles the mini phrase grids; `⋮` = Export block…, Import…, Clear block; the dock carries **Click** and **Count-in** chips; the body keeps only the `Phrases − n +` stepper, `Merge with…` and `+ Track ▾`.

---

## 12. Songs screen (`SongsScreen.kt` / `songsUI.ts`)

A full-screen route showing the **sideloaded chord sheets**. The pack is a folder the
device owner keeps themselves — it is never in the APK, the repo, or the deployed
site — so the screen has two distinct states and both must read well.

- **Header**: `SONGS` title, `Back`.
- **Pack bar** (always visible, above everything): `Open song folder…` (or
  `Change folder…` once loaded), then `Refresh` and `Forget` once a pack exists. A
  small muted status line sits under the row and carries the only feedback the
  screen gives — `104 songs loaded and cached`, `the folder is not reachable —
  showing the cached copy`, `cache cleared`. A cancelled picker says **nothing**: an
  aborted file dialog is a normal action, not an error worth shouting about.
- **Empty state**: muted body text explaining where the folder comes from and that
  the songs are cached afterwards. The web variant additionally explains that a
  local folder needs desktop Chrome/Edge; on a browser that cannot do it at all,
  that is stated plainly rather than showing a button that fails.
- **List**: a search field (title or artist), then one row per song — title in
  semibold, and a muted second line of `artist · key · capo N · chords only`. The
  metadata parts are omitted when absent rather than shown empty. Tapping a row
  opens the sheet and **resets transposition to 0**.
- **Sheet view**:
  - Back-to-list button reading `← Songs`, then title and muted artist.
  - A muted key line: `Key G · capo 2 · transposed +3`, each part present only when
    it applies.
  - **Controls row**: `−` / `+` (transpose by a semitone, wrapping at the octave),
    `Reset`, and a `Degrees` toggle which reads `Chords` while degrees are showing.
    When a song has no detected key the toggle is still present but a muted note
    reads `no key detected — degrees unavailable` — the control never silently
    does nothing.
  - **The sheet itself** is **monospace** (13sp / 13px), because the chords are
    positioned by column over the lyric beneath them and any proportional font
    destroys that alignment. Section labels (`Verse`, `Chorus`) are bold in the
    accent colour; chord lines are in the accent colour, lyric lines in the body
    colour. Each line pair scrolls **horizontally on its own** so a long line never
    forces the whole page sideways.
  - **Hebrew sheets** (`rtl: true` in the pack) are laid out right-aligned; the
    source sheets pad the chord line to the lyric line's exact width, so the
    alignment carries over as long as the font stays monospace.

**Transposition redraws the chord line rather than reusing it.** A symbol changes
width when transposed (`C` → `C#m7`) or relabelled as a degree, so each chord is
re-placed at its recorded column when there is room and pushed right by a single
space when it would otherwise collide. Reusing the original spacing would let one
chord swallow the next.

**Deliberately absent**: playback, chord shapes, and fretboard positions. The screen
shows, transposes, and relabels — nothing sounds.

---

## 13. Guitar practice screen (`ScalesTriadsScreen.kt` / `cagedTrainerUI.ts`)

A guitar-only full-screen route. The header carries the title **Guitar practice**
and, on the right, a **section dropdown** — the top-level split. Sections are
`Scales` and `Triads`; a section owns the whole body below the shared key/tempo
row, and only `Scales` brings a tab row of its own. The dropdown, not a tab, is
the split because sections are expected to keep arriving; tab rows do not survive
being widened indefinitely on a phone.

Everything below the dropdown is shared by both sections: the **Key** row
(`−` / `+` / `🎲 Random`), the **Tempo** slider, and — at the bottom — one
`FretboardView` (22 frets) that every section paints into. There is never a
second neck on the screen.

### 13.1 Scales

Tabs: **Guided run · Challenge · Explore**. (The tab is named *Guided run*, not
*Practice*, so it does not collide with the screen's own name in the nav bar.)

- **Guided run** — walks the 34 diagrams of Nadav's CAGED sheet
  (`docs/caged-shapes-source.md`) in order. Transport is `Play ▶` / `Stop ■` plus
  a `◀ n/34 ▶` stepper. Two lines of readout: a bold
  `Box 3/5 (C shape) · Major scale` and, muted beneath it,
  `Frets 7–10 · step 2 of 6 in this box`. Under those sits a row of five box
  buttons (`1 2 3 4 5`) that jump straight to a box's first step — the current
  box is filled, the rest outlined. The `pattern 1` / `pattern 2` suffix appears
  **only** on boxes 1 and 4, the only ones the sheet draws twice; showing
  `pattern 1` everywhere would imply a second fingering that does not exist.
  A switch toggles *Audio demo* (sweep the notes) against metronome-only.
- **Challenge** — `Next` and `Reveal on neck`, then a card naming the key,
  quality, subset and `Box 4 (A shape) — root on string 5 (A)`. The neck stays
  empty until Reveal.
- **Explore** — Major / Minor / Pentatonic chips and a `◀ n/m ▶` position
  scroller over **the sheet's own boxes** — the same shapes the Guided run drills,
  ordered low to high the neck, captioned `Box 4 (A shape) pattern 2 · frets
  10–14`. Major and Minor scroll 7 diagrams (the 5 boxes, with a second fingering
  on boxes 1 and 4); Pentatonic scrolls the 5 minor-pentatonic boxes. It does
  **not** use the generic scale-position engine of §7 any more: that engine takes
  every scale tone inside a 5-fret window, which is not a fingering (see §7's
  note). This tab is a browser, not a drill: `Play` does nothing here, and the
  space bar is inert.

Roots are ringed on the neck; every other note carries its interval name.

### 13.2 Triads

No tab row — a single drill. `Play ▶` / `Stop ■` and a `◀ n/24 ▶` stepper over
the 24 close-voiced inversions, in the order Nadav drills them: the three
inversions on **strings 1-2-3**, then 2-3-4, 3-4-5, 4-5-6 — all major, then the
whole run again minor. The bold line reads `G · strings 2-3-4 · 1st inversion`.
The neck shows the three sounding notes as chord marks (not scale marks), so the
Triads section reads visually different from Scales at a glance.

The space bar maps to `Play/Stop` in both sections, except on Explore where it is
inert and on Challenge where it means `Next`.

---
