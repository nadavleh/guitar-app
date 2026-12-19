// Ear Training screen, ported from app/.../EarTrainingScreen.kt. A self-contained
// view class owning its own (optional) fretboard panel canvas, re-rendered on each
// state change. Native <select> replaces the Compose dropdowns.

import { AppState, ChallengeScore, CHALLENGE_SCORE_ORDER } from "./appState";
import { EarTrainingState, EarSubMode, EarMode, CarPhase } from "./earTrainingState";
import { acquireWakeLock, releaseWakeLock, WakeLockHandle } from "./wakeLock";
import { FretboardCanvas } from "./fretboardCanvas";
import { shapeMarks } from "./marks";
import { el, btn, segmented, switchRow, labelSm, songLinkRow, externalSongRow, slider, appBar, pressable, iconTextButton, prevButton, nextButton, playStopButton, playActionButton, pickerButton, stepButton, checkChip } from "./dom";
import type { AppBarAction, AppBarMenuItem } from "./dom";
import { transportDock, toneSheet } from "./transport";
import { icon } from "./icons";
import { answerFx, verdictHaptics, tweenWidth, fxOnce } from "./fx";
import { renderChallengeStatsOverlay } from "./statsOverlay";
import { intervalRefsContent, intervalSongsContent, selectIntervalRef } from "./theoryUI";
import { MarkKind, FretMark } from "./marks";
import {
  spellPc, noteAt, TrainingMode, ChordTypeLevel, ChordTypeLevelName, PitchClass, decodeMissedTake,
  namedRomanLine, inversionName, n2cAnswerLabel, n2cChordSymbol, n2cTestNoteName,
  parseChord, ChordShapeGenerator, eShapeOrFirst, notesFrom, midiPitchClass, fp, fpKey,
  IntervalDirection, intervalChoiceFor, intervalMissStats, IntervalSource, INTERVAL_BOX_STEPS, intervalStepLabel, allPositions,
  Progression, CarMode, degreeFromMajorRelative,
  MAJOR_PROGRESSIONS, MINOR_PROGRESSIONS, MINOR_HARMONIC_PROGRESSIONS, ADVANCED_PROGRESSIONS, ADVANCED2_PROGRESSIONS,
  SUS_PROGRESSIONS, CIRCLE_WINDOWS, romanLineFor, progressionFromKey, troubleMoveLabel,
  progressionRelativeTonicMode, progressionRelativeTonicBar, progressionHomeIsObvious,
  relativeRomanLineFor, circleRunBars,
  SongExample, songsForDiatonic, songsForHarmonicMinor, songsForAdvanced, songsForCircleWindow,
  ResolvedChord, ChordShape, resolveProgression, resolveNamed, resolveCircleWindow,
  WorkoutSession, WorkoutWeek, WORKOUT_WEEKS, WORKOUT_MONTHS,
  WORKOUT_MASTER_GOALS, WORKOUT_PHASES, WORKOUT_PROFILE, WORKOUT_BOTTLENECKS, WORKOUT_GLOBAL_RULES, WORKOUT_SESSION_FRAME,
  WORKOUT_MASTERY_RULE, WORKOUT_HARMONIZATION_LADDER, WORKOUT_TIME_SCALING, WORKOUT_EXPECTED_PROGRESS,
  WORKOUT_BERKLEE, WORKOUT_FUTURE_GOALS, WORKOUT_TRAIN_DRILLS, WORKOUT_REVISION_NOTES,
} from "../theory";

const DISPLAY_FRETS = 14;

// card backgrounds (Compose container colors → tints of our palette). CSS
// custom properties, not static hexes, so these stay readable in light theme.
const BG_HIDDEN = "var(--surface2)";
const BG_REVEAL = "color-mix(in srgb, var(--scale-tone) 20%, transparent)";
const BG_PRIMARY = "color-mix(in srgb, var(--act) 20%, transparent)";
// The playing-head uses the distinct FEEDBACK (teal) hue so it never reads the
// same as an ACT-coloured user selection (which stays coral/--act).
const BG_PLAYHEAD = "color-mix(in srgb, var(--feedback) 30%, transparent)";
const BG_TEACH = "color-mix(in srgb, var(--chord-tone) 15%, transparent)";
/** Two taps on a car slot inside this window are a double-tap (peek), not two replays. */
const CAR_DOUBLE_TAP_MS = 280;

function select(options: { value: string; label: string }[], value: string, onChange: (v: string) => void): HTMLSelectElement {
  const s = el("select", { class: "et-select" }) as HTMLSelectElement;
  for (const o of options) {
    const opt = el("option", { value: o.value }, [o.label]);
    if (o.value === value) opt.selected = true;
    s.appendChild(opt);
  }
  s.addEventListener("change", () => onChange(s.value));
  return s;
}

function chip(label: string, selected: boolean, onClick: () => void, enabled = true): HTMLButtonElement {
  const b = el("button", { class: selected ? "chip selected" : "chip" }, [label]);
  if (!enabled) b.disabled = true;
  else b.addEventListener("click", onClick);
  return b;
}

function chipsRow(children: HTMLElement[]): HTMLElement {
  return el("div", { class: "chip-row" }, children);
}

/** "0 semitones" / "+3 semitones" / "−2 semitones" for the transpose counters. */
function transposeLabel(n: number): string {
  const unit = Math.abs(n) === 1 ? "semitone" : "semitones";
  const num = n > 0 ? `+${n}` : n < 0 ? `−${-n}` : "0";
  return `${num} ${unit}`;
}

function formatDuration(ms: number): string {
  const total = Math.max(Math.floor(ms / 1000), 0);
  return `${Math.floor(total / 60)}:${String(total % 60).padStart(2, "0")}`;
}
function formatScoreDate(ms: number): string {
  const d = new Date(ms);
  return d.toLocaleString(undefined, { month: "short", day: "numeric", hour: "2-digit", minute: "2-digit" });
}

export class EarTrainingUI {
  private fbCanvasEl: HTMLCanvasElement | null = null;
  private fb: FretboardCanvas | null = null;

  /** Signal restructure (T9): which bar the fixed Challenge answer pad currently
   *  targets (replaces the old per-bar popup keyboard — see [challengeAnswerPad]). */
  private challengeSelectedBar = 0;
  private lastChallengeIndexForPad = -1;
  /** Pending picks for [challengeSelectedBar] (extended/mix mode needs an
   *  extension tap before the guess commits) — reset whenever the target bar
   *  changes, mirroring Android's `remember(bar)` keying. */
  private padPickedBar: number | null = null;
  private padPickedDeg: number | null = null;
  private padPickedRoman: string | null = null;
  private padPickedExt: string | null = null;
  private padPickedDominant = false;   // harmonic-minor V7 key selected
  private padExtOpen = false;
  /** Physical-keyboard handler for the fixed answer pad (1..7 pick a degree,
   *  Enter commits in extension mode, Esc cancels the pending pick) — attached
   *  once for the screen's lifetime and self-guards on whether a Progression
   *  challenge question is actually in flight. */
  private challengeKeyHandler: ((e: KeyboardEvent) => void) | null = null;

  /** Sub-mode chip row's "More ▾" overflow (Flavor/Inversions/AugDim). */
  private subModeMoreOpen = false;
  private subModeOutsideCloser: ((e: Event) => void) | null = null;
  /** The in-flight progression challenge's Setup sheet (GUI review §3.2), opened from
   *  the app bar's Tune action — replaces the old "More tools" header fold. */
  private setupOpen = false;

  /** One shared bottom sheet for the Progression generator/key/level settings
   *  (Signal move — replaces the always-expanded settings block with a
   *  GeneratorSummaryCard → sheet, same content, mirrors GeneratorSettingsSheet). */
  private settingsSheetOpen = false;

  private statsOpen = false;
  private troubleListOpen = false;
  /** The results card shows the high-score table only on request. */
  private highScoresOpen = false;
  private libraryOpen = false;
  private toneSheetOpen = false;
  /** Which progression-library row is expanded (single-open accordion), or null. */
  private libExpandedKey: string | null = null;
  /** Whether the expanded row's follow-along fretboard is shown. */
  private libShowFb = false;
  /** Preserved scrollTop of the library overlay across rerenders (fixes the jump-to-top). */
  private libScrollTop = 0;
  /** Dedicated fretboard canvas for the library overlay (kept separate from the main
   *  view's shared canvas, which stays mounted behind the scrim). */
  private libFbEl: HTMLCanvasElement | null = null;
  private libFb: FretboardCanvas | null = null;

  /** Workout tab: which collapsible groups are open + which spoilers are revealed. */
  private workoutOpen = new Set<string>(["w1"]);
  /** Last Workout scroll offset, kept so navigating away and back returns to the same
   *  session rather than the top of the plan (mirrors EarTrainingState.workoutScroll). */
  private workoutScroll = 0;
  /** Interval trainer scroll position, kept across rerenders (a chip tap rebuilds the DOM). */
  private intervalsScroll = 0;
  /** Scroll position inside the interval song overlays, kept while ▶ buttons rerender. */
  private intervalOverlayScroll = 0;
  private workoutRevealed = new Set<string>();
  /** Interval trainer's "♪ Song refs" overlay (same content as the Theory tab). */
  private intervalRefsOpen = false;
  /** In-challenge ⚙ overlay with every interval setting. */
  private intervalSettingsOpen = false;
  /** Post-answer "♪ Songs for M3" overlay: the answered interval's semitones, or null. */
  private intervalSongsFor: number | null = null;

  constructor(private ear: EarTrainingState, private state: AppState, private onToLooper: (symbols: string[]) => void) {
    this.attachChallengeKeys();
  }

  /** Per-kind challenge stats popup (scrim closes it) — shared with the More
   *  sheet's "Challenge stats" row; see statsOverlay.ts. */
  private statsOverlay(): HTMLElement {
    return renderChallengeStatsOverlay(this.state, () => { this.statsOpen = false; this.rerender(); });
  }

  // ---------- Signal restructure (T9): sub-mode chips, generator summary/sheet,
  // Challenge progress ring + dot strip + fixed answer pad ----------

  private static readonly SUBMODE_LABEL: Record<EarSubMode, string> = {
    [EarSubMode.Progression]: "Progressions",
    [EarSubMode.Note2Chord]: "Note→Chord",
    [EarSubMode.Flavor]: "Flavor",
    [EarSubMode.Inversions]: "Inversions",
    [EarSubMode.AugDim]: "Aug / Dim",
    [EarSubMode.Intervals]: "Intervals",
    [EarSubMode.Drill]: "Drill",
    [EarSubMode.Workout]: "Workout",
  };

  /** Sub-mode chip row (Signal move — replaces the sub-mode <select>):
   *  Progressions/Intervals/Workout/Note→Chord are always-visible chips; Flavor/
   *  Inversions/AugDim live behind a "More ▾" overflow chip which shows the
   *  active sub-mode's name when it IS one of the overflowed ones, so the
   *  current mode is never hidden — mirrors Android's SubModeChipRow. */
  private subModeChipRow(): HTMLElement {
    const ear = this.ear;
    const label = (s: EarSubMode) => EarTrainingUI.SUBMODE_LABEL[s];
    // Workout sits directly after Progressions, in the always-visible row — it's a daily
    // destination, not something to go hunting for behind "More".
    const primary = [EarSubMode.Progression, EarSubMode.Workout, EarSubMode.Intervals, EarSubMode.Note2Chord];
    const overflow = [EarSubMode.Flavor, EarSubMode.Inversions, EarSubMode.AugDim, EarSubMode.Drill];
    const row = el("div", { class: "chip-row" });
    for (const s of primary) row.appendChild(chip(label(s), ear.progSubMode === s, () => ear.switchTab(s)));

    const inOverflow = overflow.includes(ear.progSubMode);
    const wrap = el("div", { class: "et-submode-wrap", style: "position:relative" });
    const moreChip = chip(inOverflow ? label(ear.progSubMode) : "More", inOverflow, () => {
      this.subModeMoreOpen = !this.subModeMoreOpen;
      this.rerender();
    });
    moreChip.classList.add("check-chip");
    moreChip.appendChild(icon("chevronDown", 14));
    wrap.appendChild(moreChip);
    if (this.subModeMoreOpen) {
      const pop = el("div", { class: "et-submenu-pop" });
      for (const s of overflow) {
        const item = el("div", { class: "et-submenu-item" }, [label(s)]);
        item.addEventListener("click", () => { this.subModeMoreOpen = false; ear.switchTab(s); });
        pop.appendChild(item);
      }
      wrap.appendChild(pop);
    }
    row.appendChild(wrap);
    return row;
  }

  /** Short label for the current progression generator. */
  private generatorLabel(): string {
    const ear = this.ear;
    if (ear.advancedMode) return ear.advCategory === "sus" ? "Sus chords" : ear.advCategory === "advanced2" ? "Advanced II" : "Advanced";
    return ear.circleMode ? "Circle of 4ths" : ear.iiiFocusMode ? "I → iii focus"
      : ear.third6FocusMode ? "3rd vs 6th focus" : "Diatonic";
  }

  /** One-line teaching caption for the current progression generator. */
  private generatorCaption(): string {
    const ear = this.ear;
    if (ear.advancedMode && ear.advCategory === "sus") return "Progressions built on suspended (sus2/sus4) chords.";
    if (ear.advancedMode && ear.advCategory === "advanced2") return "Richer colours: major-7th, minor-9th and modal (Dorian/Mixolydian/Lydian/Phrygian).";
    return ear.advancedMode
      ? "Borrowed chords, secondary dominants & jazz turnarounds, each with a note."
      : ear.circleMode
      ? "Circle-of-fourths windows (each root a 4th up, the ii–V–I motion) built around secondary dominants (V7 of the next chord)."
      : ear.iiiFocusMode
      ? "Drill for hearing the I→iii move — every progression opens with I then iii (major)."
      : ear.third6FocusMode
      ? "Drill for telling the 3rd from the 6th — progressions with iii/bIII, mixed with ~30% I→vi (i→bVI) foils."
      : "Standard diatonic progressions in the chosen key & mode.";
  }

  private generatorSelect(): HTMLSelectElement {
    const ear = this.ear;
    const gen = ear.advancedMode
      ? (ear.advCategory === "sus" ? "sus" : ear.advCategory === "advanced2" ? "advanced2" : "advanced")
      : ear.circleMode ? "circle" : ear.iiiFocusMode ? "iiifocus"
      : ear.third6FocusMode ? "third6" : "diatonic";
    return select(
      [
        { value: "diatonic", label: "Generator: Diatonic" },
        { value: "iiifocus", label: "Generator: I → iii focus" },
        { value: "third6", label: "Generator: 3rd vs 6th focus" },
        { value: "advanced", label: "Generator: Advanced (non-diatonic)" },
        { value: "advanced2", label: "Generator: Advanced II (maj7 / min9 / modal)" },
        { value: "sus", label: "Generator: Sus chords" },
        { value: "circle", label: "Generator: Circle of 4ths — secondary dominants" },
      ],
      gen,
      (v) => {
        if (v === "advanced") ear.setAdvancedMode(true);
        else if (v === "advanced2") ear.setAdvancedCategory("advanced2");
        else if (v === "sus") ear.setAdvancedCategory("sus");
        else if (v === "circle") ear.setCircleMode(true);
        else if (v === "iiifocus") ear.setIiiFocusMode(true);
        else if (v === "third6") ear.setThird6FocusMode(true);
        else { ear.setAdvancedMode(false); ear.setCircleMode(false); ear.setIiiFocusMode(false); ear.setThird6FocusMode(false); }
      },
    );
  }

  // ---------- Car mode (hands-free progression drill) ----------

  private carWake: WakeLockHandle | null = null;
  /** Pending single-tap on a car slot, waiting out the double-tap window. */
  private carTapTimer: number | null = null;
  private carTapSlot = -1;
  private carWakePending = false;
  private carWakeUnavailable = false;
  private carVisListener: (() => void) | null = null;

  /** Hold a screen wake lock while car mode is on screen, and release it when it
   *  isn't. Also registers the visibility handler that stops an exercise when the
   *  tab is hidden: background tabs clamp setTimeout to >=1s, which would smear the
   *  bar grid into nonsense. */
  /** Release the wake lock and stop any running exercise — called when the route changes
   *  away from the Ear screen. Car mode renders no Back button, so without this the lock
   *  (and the visibilitychange listener) survived on every other tool indefinitely. */
  leaveCarMode(): void {
    this.ear.stopCarExercise();
    this.applyCarWakeLock(false);
  }

  private applyCarWakeLock(on: boolean): void {
    if (on) {
      // `carWake` is only assigned when the request RESOLVES, so guarding on it alone let
      // two renders inside that window each acquire a sentinel — the second overwrote the
      // first, which then leaked. `carWakeUnavailable` stops re-requesting forever on a
      // browser without the API (car mode re-renders once per bar).
      if (!this.carWake && !this.carWakePending && !this.carWakeUnavailable) {
        this.carWakePending = true;
        void acquireWakeLock().then((h) => {
          this.carWakePending = false;
          if (h) this.carWake = h; else this.carWakeUnavailable = true;
        });
      }
      if (!this.carVisListener) {
        const onVis = () => {
          if (document.hidden) {
            this.ear.stopCarExercise();
            void releaseWakeLock(this.carWake);
            this.carWake = null;
            this.rerender();
          } else if (this.ear.earMode === EarMode.Car && !this.carWake) {
            void acquireWakeLock().then((h) => { this.carWake = h; });
          }
        };
        this.carVisListener = onVis;
        document.addEventListener("visibilitychange", onVis);
      }
      return;
    }
    if (this.carWake) { void releaseWakeLock(this.carWake); this.carWake = null; }
    if (this.carVisListener) {
      document.removeEventListener("visibilitychange", this.carVisListener);
      this.carVisListener = null;
    }
  }

  /**
   * The whole content column while EarMode.Car is active: a read-only generator line,
   * one huge row of chord slots, round dots, three thumb-sized buttons.
   *
   * Everything is sized to be read at a glance from a dash mount, and NOTHING is
   * graded - the reveals are the feedback. Labels are Roman-numeral functions, never
   * chord symbols, and the key is never shown (per the ear-training digest: work
   * directly in function, start each exercise guitarless).
   */
  private carModeView(screen: HTMLElement): void {
    const ear = this.ear;
    const wrap = el("div", { class: "car-screen" });

    // ---- top bar ----
    const where = ear.carExerciseCount === 0 ? ""
      : `Exercise ${ear.carExerciseCount}` +
        (ear.carRound > 0 ? ` \u00b7 play ${ear.carRound}/${CarMode.ROUNDS}` : "");
    wrap.appendChild(el("div", { class: "car-topbar" }, [
      el("span", { class: "car-title" }, ["CAR MODE"]),
      el("span", { class: "car-where" }, [where]),
      btn("Exit", () => { ear.exitCarMode(); this.rerender(); }),
    ]));

    // Read-only: car mode honours the challenge config, but opens no sheets.
    wrap.appendChild(el("div", { class: "et-muted car-gen" },
      [`${this.generatorLabel()}  \u00b7  ${this.levelLabel()}`]));

    if (ear.carPhase === CarPhase.Idle && ear.carRound === 0) {
      // ---- idle: one big Start ----
      const start = btn("Start \u25b6", () => { ear.startCarExercise(); this.rerender(); }, "btn primary");
      start.classList.add("car-start");
      wrap.appendChild(el("div", { class: "car-idle" }, [
        start,
        el("div", { class: "et-muted car-est" }, [
          `\u2248${ear.carExerciseSeconds}s per exercise \u00b7 ${CarMode.ROUNDS} plays \u00b7 ` +
          "one more chord revealed each play \u00b7 tap a slot to hear its chord \u00b7 double-tap to peek at it",
        ]),
      ]));
      screen.appendChild(wrap);
      return;
    }

    // ---- the slots ----
    const slots = Math.max(ear.progResolved.length, 1);
    const row = el("div", { class: "car-slot-row" });
    // Size the label so the LONGEST label in this progression fits the slot width (a
    // bold glyph is ~0.62 em wide), capped by 13vmin so landscape stays sane. Sizing off
    // the longest label rather than each one keeps the type from jumping as reveals come
    // in, and stops "Imaj13" at the extended level being clipped by overflow:hidden.
    const byWidth = (80 / slots) / (0.62 * ear.carLongestLabel);   // in vw
    row.style.setProperty("--car-lab", `min(34vh, ${byWidth.toFixed(2)}vw)`);
    for (let i = 0; i < slots; i++) {
      const sounding = ear.currentBar === i && ear.carPhase === CarPhase.Playing;
      const revealed = ear.carSlotRevealed(i);
      // "(minor)"/"(major)" only for a V that reads the same in both keys — a small
      // second line, so it can never crowd the number you are actually glancing at.
      const tag = ear.carSlotTag(i);
      const cell = el("div", { class: "car-slot" + (sounding ? " sounding" : "") }, [
        el("div", { class: "car-slot-inner" }, [
          el("span", { class: "lab" + (revealed ? "" : " hidden") }, [ear.carSlotLabel(i)]),
          ...(tag ? [el("span", { class: "tag" }, [tag])] : []),
        ]),
      ]);
      // Tap = hear this chord again, double-tap = peek at its function. The whole slot is
      // the target, because at arm's length in a car nothing smaller is hittable. A
      // native dblclick would fire two clicks first (two replays), so a single tap waits
      // out the double-tap window before it plays — the same trade Compose's
      // detectTapGestures makes on Android.
      cell.onclick = () => {
        if (this.carTapTimer !== null && this.carTapSlot === i) {
          clearTimeout(this.carTapTimer);
          this.carTapTimer = null;
          ear.toggleCarSlot(i);
          this.rerender();
          return;
        }
        if (this.carTapTimer !== null) clearTimeout(this.carTapTimer);
        this.carTapSlot = i;
        this.carTapTimer = window.setTimeout(() => {
          this.carTapTimer = null;
          ear.playCarSlot(i);
        }, CAR_DOUBLE_TAP_MS);
      };
      row.appendChild(cell);
    }
    wrap.appendChild(row);

    // ---- round dots ----
    const dots = el("div", { class: "car-dots" });
    for (let r = 1; r <= CarMode.ROUNDS; r++) {
      dots.appendChild(el("span", { class: "dot" + (r <= ear.carRound ? " on" : "") }));
    }
    wrap.appendChild(dots);

    // ---- the thumb-sized actions ----
    const prevCar = btn("\u2190 Prev", () => { ear.previousCarExercise(); this.rerender(); });
    prevCar.disabled = !ear.canGoPrevCar;
    wrap.appendChild(el("div", { class: "car-actions" }, [
      prevCar,
      btn(`Replay ${CarMode.ROUNDS}\u00d7`, () => { ear.replayCarExercise(); this.rerender(); }, "btn primary"),
      btn("Next \u2192", () => { ear.startCarExercise(); this.rerender(); }, "btn primary"),
      btn("Stop", () => { ear.stopCarExercise(); this.rerender(); }),
    ]));

    wrap.appendChild(switchRow(
      ear.carAutoAdvance ? `Auto-advance (${CarMode.GAP_MS / 1000}s gap)` : "Auto-advance off",
      null,
      ear.carAutoAdvance,
      (v) => { ear.setCarAutoAdvance(v); this.rerender(); },
    ));

    // The chord voice. Reads only what the screen already shows, so it never gives away
    // a slot the schedule is still holding back.
    wrap.appendChild(switchRow(
      ear.carSpeakChords ? "Speak each chord as it appears" : "Chord voice off",
      ear.carSpeakChords ? "Over the music — \"4 minor\" for iv, \"4 major\" for IV." : null,
      ear.carSpeakChords,
      (v) => { ear.setCarSpeakChords(v); this.rerender(); },
    ));

    // Level slider. Releasing it speaks a sample so it can be set by ear without waiting
    // for the next chord to come round.
    if (ear.carSpeakChords) {
      const volLabel = labelSm(`Voice level: ${Math.round(ear.carSpeechVolume * 100)}%`);
      const volSlider = slider(
        CarMode.SPEECH_VOLUME_MIN * 100, CarMode.SPEECH_VOLUME_MAX * 100,
        ear.carSpeechVolume * 100,
        (v) => ear.setCarSpeechVolume(v / 100),
        1,
        (v) => { volLabel.textContent = `Voice level: ${Math.round(v)}%`; },
      );
      volSlider.addEventListener("change", () => ear.previewCarSpeech());
      wrap.appendChild(el("div", { style: "margin-top:4px" }, [volLabel]));
      wrap.appendChild(volSlider);
      wrap.appendChild(el("div", { class: "et-muted", style: "font-size:12px" }, [
        "100% is as loud as the voice goes — past that, raise the device volume.",
      ]));
    }

    screen.appendChild(wrap);
  }

  /** Short label for the current chord-type/level pool ("Mix" when Mix-all is on). */
  private levelLabel(): string {
    const ear = this.ear;
    return ear.earMixAll ? "Mix" : ChordTypeLevelName[ear.chordTypeLevel];
  }

  /** One-line "‹Generator› · ‹key/Random› · ‹level› — tap to configure" summary
   *  card (Signal move): replaces the always-expanded generator/key/level block
   *  with a single tappable card opening [generatorSettingsSheet]. Shown by
   *  every Progression sub-mode view (diatonic + advanced/circle), both
   *  Practice and Challenge — mirrors Android's GeneratorSummaryCard. */
  private generatorSummaryCard(onClick: () => void): HTMLElement {
    const ear = this.ear;
    const keyLabel = ear.fixedKey == null ? "Random key" : spellPc(ear.fixedKey);
    const summary = this.generatorLabel() + "  ·  " + keyLabel + (!ear.specialProgMode ? "  ·  " + this.levelLabel() : "");
    const card = el("div", { class: "et-card et-summary-card", style: `background:var(--surface2)` }, [
      el("div", { style: "flex:1;min-width:0" }, [
        el("div", { style: "font-weight:600" }, [summary]),
        el("div", { class: "ans-label" }, ["tap to configure"]),
      ]),
      icon("tune", 20),
    ]);
    card.addEventListener("click", onClick);
    return card;
  }

  /** Settings sheet opened by [generatorSummaryCard]: hosts the generator
   *  select + caption + Library button (always), plus — for the diatonic
   *  generator — the full [progressionSettings] (key/modes/level/voicing), or
   *  — for the advanced/circle generators, which don't use those pools — just
   *  the key picker. Mirrors Android's GeneratorSettingsSheet. */
  private generatorSettingsSheet(onClose: () => void): HTMLElement {
    const ear = this.ear;
    const sheet = el("div", { class: "sheet" });
    sheet.appendChild(el("div", { class: "sheet-grabber" }));
    sheet.appendChild(el("div", { class: "sheet-header" }, [el("h2", {}, ["Progression settings"]), btn("Done", onClose, "btn text")]));
    sheet.appendChild(el("div", { style: "display:flex;gap:8px;align-items:center;margin:4px 0" }, [
      el("div", { style: "flex:1" }, [this.generatorSelect()]),
      btn("Library", () => { this.libraryOpen = true; this.rerender(); }),
    ]));
    sheet.appendChild(el("div", { class: "et-muted", style: "font-size:12px;font-style:italic;margin-bottom:10px" }, [this.generatorCaption()]));
    if (ear.specialProgMode) {
      sheet.appendChild(el("div", { class: "et-row-gap" }, [el("span", { class: "ans-label" }, ["Key"]), this.keySelectInline()]));
    } else {
      this.progressionSettings(sheet);
    }
    const scrim = el("div", { class: "sheet-scrim" }, [sheet]);
    scrim.addEventListener("click", (e) => { if (e.target === scrim) onClose(); });
    return scrim;
  }

  private openSettingsSheet(): void { this.settingsSheetOpen = true; this.rerender(); }

  /** Plain "‹label› · Score: ‹score›" row for the Progression/Advanced
   *  Challenge in-flight screens — Restart/Quit are pinned in the screen
   *  header instead (see render()'s progChallengeInFlight). Other challenge
   *  sub-modes (Note→Chord/Flavor/Inversions/AugDim) keep the inline
   *  [challengeHeader] with its own Restart/Quit buttons. */
  private challengeScoreRow(label: string, score: string): HTMLElement {
    return el("div", { class: "row" }, [
      el("div", { style: "flex:1;font-weight:600" }, [label]),
      el("div", { style: `color:var(--act);font-weight:600` }, [score]),
    ]);
  }

  private resetPad(): void {
    this.padPickedDeg = null; this.padPickedRoman = null; this.padPickedExt = null; this.padPickedDominant = false; this.padExtOpen = false;
  }

  /** Physical 1..7 keys pick a degree in [challengeSelectedBar]'s pad (Enter
   *  commits in extension mode; Esc cancels the pending pick). Attached once
   *  for the UI's lifetime — self-guards on whether a Progression challenge
   *  question is actually in flight, so it's a no-op the rest of the time
   *  (mirrors the always-attached spacebar shortcut in ui.ts). Rewired from
   *  the old popup keyboard's handler onto the same [guessChallengeKeyboard]/
   *  [clearChallengeBar] commit calls the fixed answer pad now uses. */
  private attachChallengeKeys(): void {
    if (this.challengeKeyHandler) return;
    const handler = (e: KeyboardEvent) => {
      const ear = this.ear;
      const active = ear.progSubMode === EarSubMode.Progression && ear.earMode === EarMode.Challenge &&
        !ear.specialProgMode && ear.challengeActive && ear.challengeIndex < ear.challengeTotal;
      if (!active) return;
      const t = e.target as HTMLElement | null;
      if (t && (t.tagName === "INPUT" || t.tagName === "TEXTAREA" || t.isContentEditable)) return;
      const bar = this.challengeSelectedBar;
      if (this.padPickedBar !== bar) { this.padPickedBar = bar; this.resetPad(); }
      const needsExt = ear.challengeNeedsExt && !ear.challengeCombinedMode;
      if (e.key >= "1" && e.key <= "7") {
        const idx = parseInt(e.key, 10) - 1;
        const keys = ear.keyboardKeys();
        if (idx >= keys.length) return;
        e.preventDefault();
        const [majDeg, roman] = keys[idx];
        if (this.padPickedDeg !== majDeg || this.padPickedDominant) { this.padPickedExt = null; this.padExtOpen = false; }
        this.padPickedDeg = majDeg; this.padPickedRoman = roman; this.padPickedDominant = false;
        if (!needsExt) { ear.guessChallengeKeyboard(bar, majDeg, roman, null); this.resetPad(); }
        this.rerender();
      } else if (e.key === "ArrowLeft" || e.key === "ArrowRight") {
        // Move the selected answer bar (and play it) with the arrow keys.
        e.preventDefault();
        const d = e.key === "ArrowLeft" ? -1 : 1;
        this.challengeSelectedBar = Math.min(Math.max(this.challengeSelectedBar + d, 0), 3);
        ear.disarmChallengeFollow();   // an arrow key is a hand-picked bar, same as a tap
        ear.playBarOnce(this.challengeSelectedBar);
        this.rerender();
      } else if (e.key === "Escape") {
        e.preventDefault();
        this.resetPad();
        this.rerender();
      } else if (e.key === "Enter" && !e.shiftKey && needsExt && this.padPickedDeg != null) {
        e.preventDefault();
        ear.guessChallengeKeyboard(bar, this.padPickedDeg, this.padPickedRoman ?? String(this.padPickedDeg), this.padPickedExt, this.padPickedDominant);
        this.resetPad();
        this.rerender();
      }
    };
    this.challengeKeyHandler = handler;
    document.addEventListener("keydown", handler);
  }

  /** The fixed Challenge answer pad for [bar] (Signal move — replaces the old
   *  popup keyboard): a Major/Minor shift, a grid of 7 degree keys (I ii iii
   *  IV V vi vii°), and — when the level uses them, and not fixed-7ths
   *  (combined) mode — a "7th ▾" expander revealing that degree's diatonic
   *  extensions. Triads/fixed-7ths commit on the degree tap; extended/mix
   *  waits for an extension tap. Reuses the exact same
   *  [EarTrainingState.guessChallengeKeyboard]/[EarTrainingState.clearChallengeBar]
   *  commit logic the popup used — only the placement changed. */
  private challengeAnswerPad(bar: number): HTMLElement {
    const ear = this.ear;
    if (this.padPickedBar !== bar) { this.padPickedBar = bar; this.resetPad(); }
    const needsExt = ear.challengeNeedsExt && !ear.challengeCombinedMode;
    const extOptions = this.padPickedDeg != null ? ear.challengeExtOptionsForDegree(this.padPickedDeg) : [];

    const commit = (ext: string | null) => {
      if (this.padPickedDeg == null) return;
      ear.guessChallengeKeyboard(bar, this.padPickedDeg, this.padPickedRoman ?? String(this.padPickedDeg), ext, this.padPickedDominant);
      this.resetPad();
      this.rerender();
    };

    // Major/Minor shift sits on the LEFT; the bar label fills the rest on the right.
    // The chosen side gets a SOLID opaque fill (shift-chip) — the regular selected
    // tint was too subtle to tell which keyboard is active.
    const majorChip = chip("Major", !ear.keyboardMinor, () => { if (ear.keyboardMinor) ear.toggleKeyboardShift(); });
    const minorChip = chip("Minor", ear.keyboardMinor, () => { if (!ear.keyboardMinor) ear.toggleKeyboardShift(); });
    majorChip.classList.add("shift-chip");
    minorChip.classList.add("shift-chip");
    // Clear moved up into the header row (v2.64) — its own bottom row cost a
    // full row of height in the pad.
    const clearBtn = btn("Clear", () => { ear.clearChallengeBar(bar); this.resetPad(); this.rerender(); }, "btn text", `Clear bar ${bar + 1}'s answer`);
    const header = el("div", { class: "row", style: "align-items:center" }, [
      majorChip, minorChip,
      el("span", { class: "ans-label", style: "flex:1;text-align:right" }, [`Bar ${bar + 1}`]),
      clearBtn,
    ]);

    const grid = el("div", { class: "et-pad-grid" }, ear.keyboardKeys().map(([majDeg, roman]) =>
      this.degreeKey(roman, majDeg, this.padPickedDeg === majDeg && !this.padPickedDominant, () => {
        if (this.padPickedDeg !== majDeg || this.padPickedDominant) { this.padPickedExt = null; this.padExtOpen = false; }
        this.padPickedDeg = majDeg; this.padPickedRoman = roman; this.padPickedDominant = false;
        if (!needsExt) commit(null); else this.rerender();
      })));
    // Harmonic-minor dominant: a dedicated "V7"/"V" key (minor row + harmonic toggle on)
    // so a major V is marked distinctly from the natural `v`.
    if (ear.harmonicDominantVisible) {
      const domMajDeg = ear.harmonicDominantMajDeg;
      const domLabel = ear.harmonicDominantLabel();
      grid.appendChild(this.degreeKey(domLabel, domMajDeg, this.padPickedDeg === domMajDeg && this.padPickedDominant, () => {
        if (this.padPickedDeg !== domMajDeg || !this.padPickedDominant) { this.padPickedExt = null; this.padExtOpen = false; }
        this.padPickedDeg = domMajDeg; this.padPickedRoman = domLabel; this.padPickedDominant = true;
        if (!needsExt) commit(null); else this.rerender();
      }));
    }
    if (needsExt) {
      const ext = chip("7th", this.padExtOpen, () => { this.padExtOpen = !this.padExtOpen; this.rerender(); });
      ext.classList.add("check-chip");
      ext.appendChild(icon(this.padExtOpen ? "chevronUp" : "chevronDown", 14));
      grid.appendChild(ext);
    }

    const children: HTMLElement[] = [header, el("div", { class: "v-gap-8" }), grid];
    if (needsExt && this.padExtOpen) {
      if (this.padPickedDeg == null) {
        children.push(el("div", { class: "et-muted", style: "margin-top:8px" }, ["Pick a degree first — its valid extensions appear here."]));
      } else {
        children.push(el("div", { class: "chip-row", style: "margin-top:8px" }, extOptions.map((ext) =>
          chip(ext === "" ? "triad" : ext, this.padPickedExt === ext, () => { this.padPickedExt = ext; commit(ext); }))));
      }
    }
    return el("div", { class: "et-card et-pad-card", style: `background:color-mix(in srgb, var(--surface2) 70%, transparent)` }, children);
  }

  render(container: HTMLElement): void {
    const ear = this.ear;
    const screen = el("div", { class: "tool-screen" });

    // Car mode owns the whole content column (GUI_DESIGN.md §3.2 exception): no app bar —
    // its own CAR MODE banner carries Exit — no mode picker, no sub-mode chips, no
    // answer pad, no transport dock - just huge glanceable slots. Returning here is
    // what guarantees the dispatch below and the dock never run in Car mode (they
    // would fall into their Practice branches). Progressions only, for now.
    if (ear.earMode === EarMode.Car && ear.progSubMode === EarSubMode.Progression) {
      this.carModeView(screen);
      container.appendChild(screen);
      this.applyCarWakeLock(true);
      return;
    }
    this.applyCarWakeLock(false);

    // Shared app bar (GUI_DESIGN.md §3.2) — mirrors Android's AppBar in
    // EarTrainingScreen(). No Back button: browser Back runs the shared chain (car mode /
    // in-flight challenge confirm, then ear.release() + home). Tone sits in the
    // Progression dock's tone chip; the other sub-modes have no dock, so there it stays
    // a bar action. While a challenge runs, the chip shows progress.
    const progChallengeInFlight = ear.progSubMode === EarSubMode.Progression && ear.earMode === EarMode.Challenge &&
      (ear.specialProgMode
        ? ear.advChActive && ear.advChIndex < ear.advChallengeTotal
        : ear.challengeActive && ear.challengeIndex < ear.challengeTotal);
    const barActions: AppBarAction[] = [];
    // In flight (GUI review §3.2): Setup in the bar; Restart / Quit / Car mode / Stats in ⋮.
    if (progChallengeInFlight) {
      barActions.push({ icon: "tune", label: "Setup", onClick: () => { this.setupOpen = true; this.rerender(); } });
    } else {
      barActions.push({ icon: "stats", label: "Stats", onClick: () => { this.statsOpen = true; this.rerender(); } });
    }
    if (ear.progSubMode !== EarSubMode.Progression) {
      barActions.push({ icon: "tune", label: "Tone", onClick: () => { this.toneSheetOpen = true; this.rerender(); } });
    }
    if (!progChallengeInFlight) this.setupOpen = false;   // never let a stale flag reopen it
    const runTotal = ear.specialProgMode ? ear.advChallengeTotal : ear.challengeTotal;
    const restartRun = (): void => { if (ear.specialProgMode) ear.startAdvChallenge(); else ear.startChallenge(); };
    const quitRun = (): void => { if (ear.specialProgMode) ear.exitAdvChallenge(); else ear.exitChallenge(); };
    const askRestartAll = (): void => {
      if (!this.challengeRunHasAnswers() ||
          window.confirm(`Restart all ${runTotal}? This run's answers are dropped and question 1 starts again.`)) restartRun();
    };
    const askQuit = (): void => {
      if (!this.challengeRunHasAnswers() || window.confirm("Quit this challenge? This run ends here.")) quitRun();
    };
    const overflow: AppBarMenuItem[] = !progChallengeInFlight ? [] : [
      { label: "Restart this progression",
        onClick: () => { if (ear.specialProgMode) ear.restartAdvQuestion(); else ear.restartChallengeQuestion(); } },
      { label: `Restart all ${runTotal}`, onClick: askRestartAll },
      { label: "Quit challenge", onClick: askQuit },
      // Car mode leaves the challenge untouched — it is never graded.
      { label: "Car mode", onClick: () => { ear.enterCarMode(); this.rerender(); } },
      { label: "Stats", onClick: () => { this.statsOpen = true; this.rerender(); } },
    ];
    const chip = !progChallengeInFlight ? null
      : ear.specialProgMode ? `Q ${ear.advChIndex + 1}/${ear.advChallengeTotal} · ${ear.advChScore} right`
      : `Q ${ear.challengeIndex + 1}/${ear.challengeTotal} · ${ear.challengeScore()} right`;
    screen.appendChild(appBar({ title: "Ear training", chip, actions: barActions, overflow }));

    // Practice/Challenge segmented control (Signal move — replaces the mode
    // <select>) + sub-mode chip row (replaces the sub-mode <select>). Drill and
    // Workout have no practice/challenge split, so their control is hidden.
    // Both rows stay visible during a challenge too (2026-12-19: hiding them left no
    // visible way to another tab); a run is saved, so leaving and coming back resumes it.
    if (ear.progSubMode !== EarSubMode.Drill && ear.progSubMode !== EarSubMode.Workout) {
      screen.appendChild(el("div", { style: "margin-top:8px" }, [
        segmented(
          [{ value: EarMode.Practice, label: "Practice" }, { value: EarMode.Challenge, label: "Challenge" }],
          ear.earMode,
          (v) => ear.setEarMode(v),
        ),
      ]));
    }
    screen.appendChild(el("div", { style: "margin:8px 0" }, [this.subModeChipRow()]));
    // The run's controls as labelled buttons, not only behind the Setup / ⋮ icons.
    if (progChallengeInFlight) {
      screen.appendChild(el("div", { class: "et-row-gap", style: "margin:0 0 8px" }, [
        btn("Setup", () => { this.setupOpen = true; this.rerender(); }),
        btn(`Restart all ${runTotal}`, askRestartAll),
        btn("Quit challenge", askQuit),
      ]));
    }

    const body = el("div", { class: "et-scroll" });
    screen.appendChild(body);
    // Set once the screen is in the DOM (scrollTop on a detached node is ignored);
    // done synchronously there so the page never paints at the top first.
    let restoreScroll: (() => void) | null = null;

    switch (ear.progSubMode) {
      case EarSubMode.Progression:
        if (ear.specialProgMode) ear.earMode === EarMode.Challenge ? this.advancedChallenge(body) : this.advancedView(body);
        else ear.earMode === EarMode.Challenge ? this.progressionChallenge(body) : this.progressionView(body);
        break;
      case EarSubMode.Note2Chord:
        ear.earMode === EarMode.Challenge ? this.n2cChallenge(body) : this.n2cView(body);
        break;
      case EarSubMode.Flavor:
        ear.earMode === EarMode.Challenge ? this.flavorChallenge(body) : this.flavorView(body);
        break;
      case EarSubMode.Inversions:
        ear.earMode === EarMode.Challenge ? this.invChallenge(body) : this.invView(body);
        break;
      case EarSubMode.AugDim:
        ear.earMode === EarMode.Challenge ? this.augDimChallenge(body) : this.augDimView(body);
        break;
      case EarSubMode.Intervals:   // challenge-only (#6)
        this.intervalsView(body);
        body.addEventListener("scroll", () => { this.intervalsScroll = body.scrollTop; }, { passive: true });
        restoreScroll = () => { body.scrollTop = this.intervalsScroll; };
        break;
      case EarSubMode.Drill:
        this.drillView(body);
        break;
      case EarSubMode.Workout:
        this.workoutView(body);
        // Restore the scroll position. The DOM is rebuilt on every render and destroyed
        // when navigating to the fretboard, which would otherwise dump the user back at the
        // top of a 192-session plan each time they went to try a few notes on the neck.
        requestAnimationFrame(() => { body.scrollTop = this.workoutScroll; });
        body.addEventListener("scroll", () => { this.workoutScroll = body.scrollTop; }, { passive: true });
        break;
    }

    // Transport dock (Signal move #2): replaces the per-view Play ▶/Stop ⏹
    // buttons for every Progression generator (diatonic/advanced/circle/iii-focus)
    // in both Practice and Challenge. progBpm is read once when startLoop()
    // launches its loop, so a live BPM edit restarts it to take effect (mirrors
    // Android's TransportDock wiring in EarTrainingScreen.kt).
    // The five in-question controls, pinned above the dock (GUI review §3.2).
    if (progChallengeInFlight && !ear.specialProgMode) screen.appendChild(this.challengeQuickRow());
    if (ear.progSubMode === EarSubMode.Progression) {
      screen.appendChild(transportDock({
        playing: ear.isLooping,
        onPlayStop: () => { if (ear.isLooping) ear.stopLoop(); else ear.startLoop(); },
        bpm: ear.progBpm,
        onBpm: (v) => {
          ear.progBpm = Math.round(v);
          if (ear.isLooping) { ear.stopLoop(); ear.startLoop(); }
          this.rerender();
        },
        toneLabel: this.state.sound,
        onTone: () => { this.toneSheetOpen = true; this.rerender(); },
      }));
    }

    container.appendChild(screen);
    restoreScroll?.();
    if (this.statsOpen) container.appendChild(this.statsOverlay());
    if (this.troubleListOpen) container.appendChild(this.troubleListOverlay());
    if (this.libraryOpen) container.appendChild(this.libraryOverlay());
    if (this.intervalRefsOpen) container.appendChild(this.intervalRefsOverlay());
    if (this.intervalSettingsOpen) container.appendChild(this.intervalSettingsOverlay());
    if (this.intervalSongsFor !== null) container.appendChild(this.intervalSongsOverlay(this.intervalSongsFor));
    if (this.setupOpen) {
      const closeSetup = (): void => { this.setupOpen = false; this.rerender(); };
      // Advanced / circle runs have no answer pad: their setup IS the generator sheet.
      container.appendChild(ear.specialProgMode ? this.generatorSettingsSheet(closeSetup) : this.challengeSetupSheet(closeSetup));
    }
    if (this.settingsSheetOpen) container.appendChild(this.generatorSettingsSheet(() => { this.settingsSheetOpen = false; this.rerender(); }));
    if (this.toneSheetOpen) container.appendChild(toneSheet(this.state, this.ear, () => { this.toneSheetOpen = false; this.rerender(); }));

    // Close the sub-mode "More ▾" overflow when the next tap lands outside it
    // (same single-tracked-listener pattern as SambaLooperUI's popups).
    if (this.subModeOutsideCloser) {
      document.removeEventListener("pointerdown", this.subModeOutsideCloser, true);
      this.subModeOutsideCloser = null;
    }
    if (this.subModeMoreOpen) {
      const onDoc = (e: Event) => {
        if (!(e.target as HTMLElement).closest(".et-submode-wrap")) {
          document.removeEventListener("pointerdown", onDoc, true);
          if (this.subModeOutsideCloser === onDoc) this.subModeOutsideCloser = null;
          this.subModeMoreOpen = false;
          this.rerender();
        }
      };
      this.subModeOutsideCloser = onDoc;
      setTimeout(() => { if (this.subModeOutsideCloser === onDoc) document.addEventListener("pointerdown", onDoc, true); }, 0);
    }
  }

  /** Progression-library popup: the pools the trainer draws from. Every row is clickable
   *  (▸/▾, single-open accordion) and expands to a Play/Stop button that loops the
   *  progression in a fixed key via the preview player, an optional follow-along
   *  fretboard, and the "Title — Artist" list. Scroll position is preserved across the
   *  full-subtree rerender (see [libScrollTop]). */
  private libraryOverlay(): HTMLElement {
    const ear = this.ear;
    // Cleared each build; re-armed by libFretboard() only when a board is actually shown,
    // so the per-bar hook never fires against a hidden/stale canvas.
    ear.libOnBar = null;
    // The scrollable card — captured so handlers can save its scrollTop before a rerender.
    const body = el("div", { class: "et-card", style: "max-width:520px;max-height:75vh;overflow:auto;margin:auto" }, [
      el("div", { style: "font-weight:700;font-size:16px;margin-bottom:8px" }, ["Progression library"]),
    ]);
    const close = () => { this.libScrollTop = 0; ear.libraryStop(); this.libraryOpen = false; this.rerender(); };
    const saveScroll = () => { this.libScrollTop = body.scrollTop; };
    // A progression with no tonic (no I/i) has nothing anchoring the key, so it's
    // harder to place by ear — append a marker to its row label.
    const tonicMark = (p: Progression): string =>
      progressionHomeIsObvious(p) ? ""
        : progressionRelativeTonicMode(p) === TrainingMode.Minor ? "   ◆ relative minor"
        : progressionRelativeTonicMode(p) === TrainingMode.Major ? "   ◆ relative major"
        : "   ◆ no-tonic (hard)";

    // Expanded detail: play/stop, fretboard toggle + follow-along board, then songs.
    const detail = (key: string, songs: SongExample[], chords: ResolvedChord[]): HTMLElement => {
      const playing = ear.libPlayingId === key;
      const playBtn = playStopButton(playing, () => {
        saveScroll();
        if (playing) ear.libraryStop(); else ear.libraryPlay(key, chords);
        this.rerender();
      });
      const children: HTMLElement[] = [
        el("div", { style: "margin:4px 0" }, [playBtn]),
        switchRow("Show fretboard", null, this.libShowFb, (v) => { saveScroll(); this.libShowFb = v; this.rerender(); }),
      ];
      if (this.libShowFb) children.push(this.libFretboard(key, this.previewShapeWeb(chords[0]?.symbol)));
      if (songs.length) {
        children.push(el("div", { style: "padding:2px 0 6px 8px" },
          songs.map((sg) => songLinkRow(sg.title, sg.artist))));
      } else {
        children.push(el("div", { class: "et-muted", style: "font-size:13px;font-style:italic;padding:2px 0 6px 14px" },
          ["No song examples for this one."]));
      }
      return el("div", { style: "padding-left:8px" }, children);
    };

    // One progression row: label + chevron; tap toggles expansion (single-open).
    const row = (key: string, label: string, songs: SongExample[], chords: ResolvedChord[]): HTMLElement => {
      const open = this.libExpandedKey === key;
      const head = el("div", {
        class: "et-muted",
        style: `font-size:13px;display:flex;gap:8px;align-items:baseline;cursor:pointer`,
      }, [
        el("span", { style: "flex:1" }, [label]),
        el("span", { style: `color:var(--act)` }, [icon(open ? "chevronDown" : "chevronRight", 16)]),
      ]);
      head.addEventListener("click", () => {
        saveScroll();
        // Changing which row is open stops any preview and resets the fretboard toggle.
        ear.libraryStop();
        this.libExpandedKey = open ? null : key;
        this.libShowFb = false;
        this.rerender();
      });
      return el("div", {}, open ? [head, detail(key, songs, chords)] : [head]);
    };

    const section = (title: string, caption: string | null, rows: HTMLElement[]): HTMLElement =>
      el("div", { style: "margin-bottom:10px" }, [
        el("div", { style: `font-weight:700;color:var(--act)` }, [title]),
        ...(caption ? [el("div", { class: "et-muted", style: "font-size:12px;font-style:italic" }, [caption])] : []),
        ...rows,
      ]);

    body.appendChild(section("Major (diatonic)", "Tap a progression for songs + to hear it (fixed key C major).",
      MAJOR_PROGRESSIONS.map((p) => row(`maj:${p.degrees.join(",")}`, romanLineFor(p) + tonicMark(p), songsForDiatonic(p),
        resolveProgression(p, 0, ChordTypeLevel.Triads)))));
    body.appendChild(section("Minor (diatonic)", "Fixed key A minor.",
      MINOR_PROGRESSIONS.map((p) => row(`min:${p.degrees.join(",")}`, romanLineFor(p) + tonicMark(p), songsForDiatonic(p),
        resolveProgression(p, 9, ChordTypeLevel.Triads)))));
    if (ear.earHarmonicMinor) {
      body.appendChild(section("Minor — harmonic (V7 → i)", "Major-V cadences (raised leading tone). Toggle off in the generator settings.",
        MINOR_HARMONIC_PROGRESSIONS.map((p) => row(`minH:${p.degrees.join(",")}:${(p.dominantBars ?? []).join("")}`,
          romanLineFor(p) + tonicMark(p), songsForHarmonicMinor(p), resolveProgression(p, 9, ChordTypeLevel.Triads)))));
    }
    body.appendChild(section("Advanced (non-diatonic)", "Characteristic examples — the signature harmonic move, not always note-for-note.",
      ADVANCED_PROGRESSIONS.map((p) => row(`adv:${p.name}`, `${p.name}:  ${namedRomanLine(p)}`, songsForAdvanced(p.name),
        resolveNamed(p, p.tonicMode === TrainingMode.Major ? 0 : 9)))));
    body.appendChild(section("Advanced II (maj7 / min9 / modal)", "Extended and modal colours — seventh chords and modal vamps.",
      ADVANCED2_PROGRESSIONS.map((p) => row(`adv2:${p.name}`, `${p.name}:  ${namedRomanLine(p)}`, songsForAdvanced(p.name),
        resolveNamed(p, p.tonicMode === TrainingMode.Major ? 0 : 9)))));
    body.appendChild(section("Suspended (sus2 / sus4)", "The tension-and-release of suspended chords.",
      SUS_PROGRESSIONS.map((p) => row(`sus:${p.name}`, `${p.name}:  ${namedRomanLine(p)}`, songsForAdvanced(p.name),
        resolveNamed(p, p.tonicMode === TrainingMode.Major ? 0 : 9)))));
    body.appendChild(section("Circle of fourths", "Draws 4 adjacent chords; the 2nd may become a dominant 7th (except vii°). Characteristic examples.",
      CIRCLE_WINDOWS.map((w) => row(`cof:${w.id}`, w.romanLine, songsForCircleWindow(w.id),
        resolveCircleWindow(w, 0)))));
    body.appendChild(el("div", { style: "text-align:right;margin-top:8px" }, [btn("Close", close, "btn primary")]));

    body.addEventListener("click", (e) => e.stopPropagation());
    // Restore the preserved scroll position after this freshly-built card is mounted.
    requestAnimationFrame(() => { body.scrollTop = this.libScrollTop; });
    const scrim = el("div", { style: "position:fixed;inset:0;background:rgba(0,0,0,0.6);display:flex;padding:16px;z-index:50" }, [body]);
    scrim.addEventListener("click", close);
    return scrim;
  }

  /** Best-effort E-shape (or first) voicing for a chord symbol, for the idle fretboard
   *  preview before playback starts. Null for unvoiceable/exotic chords or empty input. */
  private previewShapeWeb(symbol: string | undefined): ChordShape | null {
    if (!symbol) return null;
    const parsed = parseChord(symbol);
    if (!parsed) return null;
    const [root, q] = parsed;
    const shapes = new ChordShapeGenerator().shapesFor(root, q, this.state.liveTuning, DISPLAY_FRETS);
    return eShapeOrFirst(shapes) ?? null;
  }

  /** The library overlay's own follow-along fretboard (separate canvas from the main
   *  view's). While row [key] is playing it tracks `ear.libShape` live; otherwise it shows
   *  [idleShape]. The draw runs imperatively via `ear.libOnBar` on each preview bar, so the
   *  board follows playback WITHOUT a full-screen rerender (which would flash the overlay). */
  private libFretboard(key: string, idleShape: ChordShape | null): HTMLElement {
    const s = this.state, ear = this.ear;
    if (!this.libFbEl) {
      this.libFbEl = el("canvas", { class: "fretboard" });
      this.libFb = new FretboardCanvas(this.libFbEl, { pageScroll: true });
    }
    const wrap = el("div", { style: "height:200px;position:relative;margin:6px 0" });
    wrap.appendChild(this.libFbEl);
    const draw = () => {
      const shape = ear.libPlayingId === key ? ear.libShape : idleShape;
      const marks = shape ? shapeMarks(shape, s.labelMode) : new Map();
      this.libFb!.setData({
        tuning: s.liveTuning, marks, selectedPosition: null, leftHanded: s.leftHanded,
        numFrets: DISPLAY_FRETS, playOnTouchDown: false, mutedStrings: new Set<number>(),
        onTap: (pos) => s.audio.playNote(noteAt(s.liveTuning, pos).midi, s.ringSustainMs),
      });
    };
    draw();
    ear.libOnBar = draw;  // re-armed here (cleared at the top of libraryOverlay each build)
    return wrap;
  }

  // ---------- shared widgets ----------

  private revealCard(label: string, hidden: boolean, content: string, onToggle: () => void, big = true): HTMLElement {
    const body = el("div", { style: `font-weight:600;${hidden ? "color:var(--text-secondary);font-size:14px" : `font-size:${big ? 22 : 15}px`}` }, [hidden ? "tap to reveal" : content]);
    // Fade-through on reveal / hide, 160 ms (GUI_DESIGN.md §5.2).
    fxOnce(body, "fx-reveal", `reveal:${label}`, hidden ? "hidden" : "shown");
    const c = el("div", { class: "et-card et-reveal", style: `background:${hidden ? BG_HIDDEN : BG_REVEAL}` }, [
      el("div", { class: "ans-label" }, [label]),
      body,
    ]);
    c.addEventListener("click", onToggle);
    return c;
  }

  private rerender(): void { (this.ear as unknown as { deps: { onChange: () => void } }).deps.onChange(); }

  private progressionSettings(parent: HTMLElement): void {
    const ear = this.ear;
    parent.appendChild(labelSm("Key & modes"));
    parent.appendChild(el("div", { class: "et-row-gap" }, [
      this.keySelectInline(),
      checkChip("Major", ear.includeMajor, () => { ear.includeMajor = !ear.includeMajor; this.rerender(); }),
      checkChip("Minor", ear.includeMinor, () => { ear.includeMinor = !ear.includeMinor; this.rerender(); }),
    ]));
    parent.appendChild(labelSm("Chord type"));
    parent.appendChild(el("div", { class: "seg full" }, [ChordTypeLevel.Triads, ChordTypeLevel.Sevenths, ChordTypeLevel.Extended].map((lvl) => {
      const sel = ear.chordTypeLevel === lvl && !ear.earMixAll;
      const b = el("button", { class: sel ? "selected" : "" }, [ChordTypeLevelName[lvl]]);
      b.addEventListener("click", () => { ear.chordTypeLevel = lvl; ear.earMixAll = false; ear.reresolveCurrent(); });
      return b;
    })));
    parent.appendChild(labelSm("Voicing"));
    parent.appendChild(chipsRow([
      chip("Standard", !ear.earShellVoicing && !ear.earMixAll, () => { ear.earShellVoicing = false; ear.earMixAll = false; this.rerender(); }),
      chip("Shell", ear.earShellVoicing && !ear.earMixAll, () => { ear.earShellVoicing = true; ear.earMixAll = false; this.rerender(); }),
      chip("Mix all", ear.earMixAll, () => { ear.earMixAll = !ear.earMixAll; ear.reresolveCurrent(); }),
    ]));
    // Harmonic-minor progressions: add the major-V / V7 → i cadences to the minor
    // generator pool + library (default on). Only affects minor keys.
    parent.appendChild(switchRow("Harmonic minor (V7)", "Add major-V → i cadences to the minor set",
      ear.earHarmonicMinor, (v) => { ear.earHarmonicMinor = v; this.rerender(); }));
  }

  private keySelectInline(): HTMLElement {
    const ear = this.ear;
    const opts = [{ value: "random", label: "Random key" }];
    for (let i = 0; i < 12; i++) opts.push({ value: String(i), label: "Fixed: " + spellPc(i) });
    const wrap = el("div", { style: "min-width:130px" }, [
      select(opts, ear.fixedKey == null ? "random" : String(ear.fixedKey), (v) => { ear.fixedKey = v === "random" ? null : parseInt(v, 10); this.rerender(); }),
    ]);
    return wrap;
  }

  private fretboardPanel(parent: HTMLElement, withSwitch = true): void {
    this.shapeFretboardPanel(parent, this.ear.currentPlayingShape ?? this.ear.lastShownShape, withSwitch);
  }

  /** "Show chord on fretboard" switch + a board for `shape` (null = empty neck) — the
   *  progression trainer's toggle, reused by Advanced, Drill and Workout so every ear tab
   *  can show the board. Mirrors Android's ShapeOnFretboard. */
  private shapeFretboardPanel(parent: HTMLElement, shape: ChordShape | null, withSwitch = true, caption: string | null = null): void {
    const ear = this.ear, s = this.state;
    if (withSwitch) parent.appendChild(switchRow("Show chord on fretboard", null, ear.showFretboard, (v) => { ear.showFretboard = v; this.rerender(); }));
    if (!ear.showFretboard) return;
    if (caption) parent.appendChild(el("div", { class: "et-muted", style: "font-size:12px" }, [caption]));
    if (!this.fbCanvasEl) {
      this.fbCanvasEl = el("canvas", { class: "fretboard" });
      this.fb = new FretboardCanvas(this.fbCanvasEl, { pageScroll: true });
    }
    const wrap = el("div", { style: "height:220px;position:relative;margin:6px 0" });
    wrap.appendChild(this.fbCanvasEl);
    parent.appendChild(wrap);
    const marks = shape ? shapeMarks(shape, s.labelMode) : new Map();
    this.fb!.setData({
      tuning: s.liveTuning, marks, selectedPosition: null, leftHanded: s.leftHanded,
      numFrets: DISPLAY_FRETS, playOnTouchDown: false, mutedStrings: new Set<number>(),
      onTap: (pos) => s.audio.playNote(noteAt(s.liveTuning, pos).midi, s.ringSustainMs),
    });
  }

  /** "Show chord on fretboard" panel for a given chord [symbol] (#2/#3). */
  private chordFretboardPanel(parent: HTMLElement, symbol: string, show: boolean, onToggle: (v: boolean) => void): void {
    const s = this.state;
    parent.appendChild(switchRow("Show chord on fretboard", null, show, onToggle));
    if (!show) return;
    if (!this.fbCanvasEl) {
      this.fbCanvasEl = el("canvas", { class: "fretboard" });
      this.fb = new FretboardCanvas(this.fbCanvasEl, { pageScroll: true });
    }
    const wrap = el("div", { style: "height:220px;position:relative;margin:6px 0" });
    wrap.appendChild(this.fbCanvasEl);
    parent.appendChild(wrap);
    let marks = new Map();
    const parsed = parseChord(symbol);
    if (parsed) {
      const [root, q] = parsed;
      const shapes = new ChordShapeGenerator().shapesFor(root, q, s.liveTuning, DISPLAY_FRETS);
      const shape = eShapeOrFirst(shapes);
      if (shape) {
        // Show ONLY the chord's own tones: some CAGED templates (e.g. the "dim" grip
        // is really a dim7 voicing) carry an extra note, which would otherwise render
        // a phantom extension on the neck for a plain triad.
        const chordPcs = new Set(notesFrom(q, root));
        const full = shapeMarks(shape, s.labelMode);
        shape.frets.forEach((f, str) => {
          if (f == null) return;
          const key = fpKey(fp(str, f));
          const mark = full.get(key);
          if (mark && chordPcs.has(midiPitchClass(noteAt(s.liveTuning, fp(str, f)).midi))) marks.set(key, mark);
        });
      }
    }
    this.fb!.setData({
      tuning: s.liveTuning, marks, selectedPosition: null, leftHanded: s.leftHanded,
      numFrets: DISPLAY_FRETS, playOnTouchDown: false, mutedStrings: new Set<number>(),
      onTap: (pos) => s.audio.playNote(noteAt(s.liveTuning, pos).midi, s.ringSustainMs),
    });
  }

  private challengeHeader(parent: HTMLElement, label: string, score: string, onRestart: () => void, onQuit: () => void): void {
    parent.appendChild(el("div", { class: "row" }, [
      el("div", { style: "flex:1;font-weight:600" }, [label]),
      el("div", { style: `color:var(--act);font-weight:600` }, [score]),
      btn("Restart", onRestart, "btn text"),
      btn("Quit", onQuit, "btn text"),
    ]));
  }

  private simpleDone(parent: HTMLElement, score: number, total: number, onRestart: () => void, onExit: () => void): void {
    parent.appendChild(el("div", { class: "et-card", style: `background:${BG_PRIMARY};text-align:center;padding:20px` }, [
      el("div", { style: "font-weight:600" }, ["Challenge complete!"]),
      el("div", { class: "et-score-big", style: "margin:8px 0" }, [`${score} / ${total}`]),
      el("div", { class: "row", style: "justify-content:center;gap:8px" }, [
        btn("Restart", onRestart, "btn primary"), btn("Exit", onExit),
      ]),
    ]));
  }

  // ---------- Progression (practice) ----------

  /** ±1-semitone transpose clicker for the Progressions practice views. */
  private transposeRow(): HTMLElement {
    const ear = this.ear;
    return el("div", { class: "et-row-gap", style: "margin-top:10px" }, [
      el("span", { class: "ans-label" }, ["Transpose"]),
      btn("−", () => ear.transposeProgression(-1)),
      btn("+", () => ear.transposeProgression(1)),
      el("span", { class: "et-muted" }, [transposeLabel(ear.progTranspose)]),
    ]);
  }

  /** Signal move: reveal cards first, then the action strip, then the
   *  generator summary card (tap to configure) — mirrors Android's
   *  ProgressionView ordering exactly. */
  /** "Songs ♪" button that pops a modal listing famous songs built on the CURRENT
   *  progression (library data). Used in Practice and Challenge, all generators. */
  private songsButton(): HTMLElement {
    return iconTextButton("note", "Songs", () => this.showSongsPopup());
  }

  private showSongsPopup(): void {
    // Curated hits first; PDF-imported extras fold behind a "Show more" button.
    const songs = this.ear.currentProgressionSongs();
    const extra = this.ear.currentProgressionImportedSongs();
    const songRow = (sg: SongExample) => songLinkRow(sg.title, sg.artist);
    const body = el("div", {});
    if (!songs.length && !extra.length) {
      body.appendChild(el("div", { class: "et-muted" }, ["No songs are listed for this progression yet."]));
    } else {
      songs.forEach((sg) => body.appendChild(songRow(sg)));
      if (extra.length) {
        const moreWrap = el("div", {});
        const moreBtn = pickerButton(`Show ${extra.length} more from the songbook`, () => {
          moreWrap.remove();
          if (songs.length) {
            body.appendChild(el("hr", { style: "border:none;border-top:1px solid var(--divider);margin:6px 0" }));
            body.appendChild(el("div", { class: "et-muted", style: "font-size:12px;padding:2px 0" }, ["More from the songbook"]));
          }
          extra.forEach((sg) => body.appendChild(songRow(sg)));
        }, "btn");
        moreWrap.appendChild(el("div", { style: "margin-top:6px" }, [moreBtn]));
        body.appendChild(moreWrap);
      }
    }
    const closeBtn = btn("Close", () => scrim.remove(), "btn primary");
    const card = el("div", { class: "et-card", style: "max-width:480px;max-height:75vh;overflow:auto;margin:auto;background:var(--surface-elev);color:var(--text-primary)" }, [
      el("div", { style: "font-weight:700;font-size:16px;margin-bottom:8px" }, ["Songs with this progression"]),
      body,
      el("div", { style: "text-align:right;margin-top:10px" }, [closeBtn]),
    ]);
    card.addEventListener("click", (e) => e.stopPropagation());
    const scrim = el("div", { style: "position:fixed;inset:0;background:rgba(0,0,0,0.6);display:flex;padding:16px;z-index:60" }, [card]);
    scrim.addEventListener("click", () => scrim.remove());
    document.body.appendChild(scrim);
  }

  /**
   * Prominent note about where a progression's home is, when it isn't where the Roman
   * numbering says.
   *
   * A progression with no I of its own still has a home whenever it CONTAINS the relative
   * tonic — IV–V–iii–vi reaches vi in bar 4 and vi–V–IV–V opens on it, and both vi ARE the
   * relative minor's i. It is simply a minor-key progression wearing major numerals, so the
   * card states the minor reading and says the one useful thing: the tonic is NOT the first
   * chord, it is bar n. When the tonic IS the first chord there is nothing to say — the
   * progression starts at home like any other, so no card appears at all (calling that one
   * "no tonic" was the bug). The hard warning is reserved for a progression holding neither
   * tonic: with no home to measure the other functions against, a wrong key guess stays
   * wrong for all four bars. Shown in Practice and in Challenge, not only in the library.
   *
   * `showRelativeLine` is false on an unanswered challenge question: the relative Roman
   * line names every bar, so it IS the answer. Returns null when neither case applies.
   */
  /**
   * Says so when 3+ consecutive chords move round the circle of fifths (ii–V–I, or the
   * other way, I–V–ii) — read off the actual roots, wrapping across the loop. Styled like
   * the relative-tonic card: information, not a warning. It names bars, so it only
   * appears once every slot is filled (`circleBannerVisible`).
   */
  private circleBanner(): HTMLElement | null {
    const ear = this.ear;
    const run = ear.circleRun;
    if (!ear.circleBannerVisible || !run) return null;
    const bars = circleRunBars(run, ear.progResolved.length);
    const chain = bars.map((b) => ear.barRoman(b)).join(" → ");
    const barList = bars.map((b) => String(b + 1)).join("–");
    return el("div", {
      style: "margin:6px 0;padding:8px 10px;border-radius:8px;background:var(--panel);" +
        "border:1px solid var(--line)",
    }, [
      el("div", { style: "font-weight:800;letter-spacing:0.5px" }, [
        run.fallingFifths ? "◆  CIRCLE OF FOURTHS  ◆" : "◆  CIRCLE OF FIFTHS  ◆"]),
      el("div", { style: "font-size:12px;margin-top:2px" }, [
        `${run.length} chords in a row (bars ${barList}): every root ` +
        (run.fallingFifths ? "moves up a 4th (= down a 5th) — the ii–V–I pull."
                           : "moves up a 5th (= down a 4th) — the opposite direction to ii–V–I."),
      ]),
      el("div", { style: "font-weight:700;margin-top:2px;color:var(--act)" }, [chain]),
    ]);
  }

  private noTonicBanner(showRelativeLine: boolean): HTMLElement | null {
    const p = this.ear.progProgression;
    // Its own I, or the relative tonic in bar 1 — it starts at home, so say nothing.
    if (!p || progressionHomeIsObvious(p)) return null;
    const relativeMode = progressionRelativeTonicMode(p);
    if (relativeMode === null) {
      return el("div", {
        style: "margin:6px 0;padding:8px 10px;border-radius:8px;background:rgba(211,47,47,0.18);" +
          "border:1px solid rgba(211,47,47,0.55)",
      }, [
        el("div", { style: "font-weight:800;letter-spacing:0.5px" }, ["◆  NO TONIC  ◆"]),
        el("div", { style: "font-size:12px;margin-top:2px" }, [
          "This progression holds no tonic at all, in either key — one of the hard ones. " +
          "Don't wait to hear home; judge each chord by its pull instead.",
        ]),
      ]);
    }
    // Information, not a warning — neutral surface so it can't read as "you got it wrong".
    const relWord = relativeMode === TrainingMode.Minor ? "minor" : "major";
    const homeWord = relativeMode === TrainingMode.Minor ? "major" : "minor";
    const bar = progressionRelativeTonicBar(p);
    const kids: HTMLElement[] = [
      el("div", { style: "font-weight:800;letter-spacing:0.5px" },
        [`◆  READS IN THE RELATIVE ${relWord.toUpperCase()}  ◆`]),
      el("div", { style: "font-size:12px;margin-top:2px" }, [
        `No I in this key, and the tonic is not the first chord — it is bar ${bar}, the ` +
        `relative ${relWord}'s i. Hear it from the ${relWord}, not the ${homeWord}.` +
        (showRelativeLine ? ` Relative to the ${relWord} scale it is:` : ""),
      ]),
    ];
    if (showRelativeLine) {
      kids.push(el("div", { style: "font-weight:700;margin-top:2px;color:var(--act)" }, [relativeRomanLineFor(p)]));
    }
    return el("div", {
      style: "margin:6px 0;padding:8px 10px;border-radius:8px;background:var(--panel);" +
        "border:1px solid var(--line)",
    }, kids);
  }

  private progressionView(parent: HTMLElement): void {
    const ear = this.ear;
    if (!ear.hasGenerated) {
      // Initial state: the summary card lets you dial in settings before the
      // first progression is generated (so it honors them from the start).
      parent.appendChild(this.generatorSummaryCard(() => this.openSettingsSheet()));
      parent.appendChild(el("div", { class: "v-gap-12" }));
      parent.appendChild(playActionButton("Generate progression", () => ear.nextProgression()));
      return;
    }

    // ---- Reveal cards first: Key & Mode hint, then the 4 bars ----
    parent.appendChild(this.revealCard("Key & Mode", !ear.keyRevealed,
      spellPc(ear.progKey) + "  " + (ear.progMode === TrainingMode.Major ? "Major" : "Minor"),
      () => ear.toggleKeyModeReveal(), false));
    const practiceNoTonic = this.noTonicBanner(true);
    if (practiceNoTonic) parent.appendChild(practiceNoTonic);
    const practiceCircle = this.circleBanner();
    if (practiceCircle) parent.appendChild(practiceCircle);
    parent.appendChild(el("div", { class: "v-gap-12" }));
    parent.appendChild(this.chordSlots());
    parent.appendChild(el("div", { class: "v-gap-8" }));

    // ---- Action strip directly under the cards ----
    // #7: Prev/Next get transparent red/green tints so they're clearly distinct from
    // the accent Play button (users misclicked Next for Play). ← Prev restores the
    // previously generated progression.
    const prevBtn = prevButton(() => ear.previousProgression());
    prevBtn.disabled = !ear.canGoPrevProgression;
    prevBtn.style.background = "rgba(211,47,47,0.16)";
    prevBtn.style.borderColor = "rgba(211,47,47,0.5)";
    const nextBtn = nextButton(() => ear.nextProgression());
    nextBtn.style.background = "rgba(46,125,50,0.18)";
    nextBtn.style.borderColor = "rgba(46,125,50,0.5)";
    parent.appendChild(el("div", { class: "et-row-gap" }, [
      prevBtn,
      nextBtn,
      btn(`Hear ${ear.progCadenceLabel()}`, () => ear.playProgKeyCadence()),
      iconTextButton("arrowRight", "Looper", () => this.onToLooper(ear.progResolved.map((rc) => rc.symbol)), "btn", true),
      this.songsButton(),
    ]));

    parent.appendChild(this.transposeRow());

    parent.appendChild(el("div", { class: "v-gap-12" }));
    parent.appendChild(this.generatorSummaryCard(() => this.openSettingsSheet()));

    parent.appendChild(el("div", { class: "v-gap-12" }));
    this.fretboardPanel(parent);
  }

  private chordSlots(): HTMLElement {
    const ear = this.ear;
    const row = el("div", { class: "et-slot-row" });
    for (let i = 0; i < 4; i++) {
      const resolved = ear.progResolved[i];
      const isCurrent = ear.isLooping && ear.currentBar === i;
      const hidden = !ear.progBarRevealed.has(i);
      const bg = isCurrent ? BG_PLAYHEAD : hidden ? BG_HIDDEN : BG_REVEAL;
      const slot = el("div", { class: "et-slot", style: `background:${bg}` }, [
        el("div", { class: "ans-label" }, [`Bar ${i + 1}`]),
        el("div", { style: `margin:6px 0;font-weight:600;${hidden ? "font-size:13px;color:var(--text-secondary)" : "font-size:24px"}` }, [hidden ? "tap" : (resolved ? ear.barRoman(i) : "—")]),
        stepButton("play", "Play bar", () => ear.playBarOnce(i)),
      ]);
      slot.querySelector(".ans-label")!.addEventListener("click", () => ear.toggleBarReveal(i));
      (slot.childNodes[1] as HTMLElement).addEventListener("click", () => ear.toggleBarReveal(i));
      row.appendChild(slot);
    }
    return row;
  }

  // ---------- Progression Challenge ----------

  private progressionChallenge(parent: HTMLElement): void {
    const ear = this.ear;
    if (!ear.challengeActive) {
      parent.appendChild(el("div", { class: "et-muted" }, [`A challenge is ${ear.challengeTotal} progressions in a row. Listen, then tap the correct Roman numeral for each bar (and its extension when shown). Each question auto-scores; your total appears at the end.`]));
      parent.appendChild(el("div", { class: "v-gap-12" }));
      parent.appendChild(labelSm("Draw questions from"));
      parent.appendChild(this.challengeSourceRow());
      parent.appendChild(el("div", { class: "v-gap-8" }));
      parent.appendChild(this.generatorSummaryCard(() => this.openSettingsSheet()));
      parent.appendChild(el("div", { class: "v-gap-12" }));
      parent.appendChild(playActionButton("Start challenge", () => ear.startChallenge()));
      // Hands-free car mode. Deliberately HERE and not in the transport dock or the
      // mode picker: this is the screen you sit on before driving, it honours the
      // generator settings shown just above, and it cannot be mis-tapped while you
      // are jabbing at Roman numerals mid-question.
      const carBtn = btn("Car mode — hands-free", () => { ear.enterCarMode(); this.rerender(); }, "btn");
      carBtn.style.cssText = "width:100%;margin-top:12px";
      carBtn.prepend(icon("car", 18));
      parent.appendChild(carBtn);
      parent.appendChild(el("div", { class: "et-muted", style: "font-size:12px;margin-top:4px" },
        ["5 plays per progression, revealing one more chord each play. Not graded."]));
      return;
    }
    if (ear.challengeIndex >= ear.challengeTotal) {
      this.challengeDone(parent);
      return;
    }

    // A fresh question lands the fixed answer pad back on bar 1.
    if (this.lastChallengeIndexForPad !== ear.challengeIndex) {
      this.lastChallengeIndexForPad = ear.challengeIndex;
      this.challengeSelectedBar = 0;
      this.padPickedBar = null;
    }

    // ---- Thin progress bar (GUI review §3.2): "Q 3/10 · 2 right" lives in the app-bar chip. ----
    const pct = Math.round(100 * ear.challengeIndex / Math.max(ear.challengeTotal, 1));
    const progressFill = el("div", { style: "height:3px;background:var(--act)" });
    tweenWidth(progressFill, "prog-challenge", pct);   // value tween, 300 ms (§5.2)
    parent.appendChild(el("div", { style: "height:3px;border-radius:2px;background:var(--surface-elev);overflow:hidden" }, [progressFill]));

    parent.appendChild(el("div", { class: "v-gap-8" }));

    // ---- Compact core (v2.63, tightened v2.64): everything touched on every
    // question fits one screen-high stack — the four answer squares, the answer pad,
    // one nav row. The in-question tools sit in the quick row above the dock
    // (challengeQuickRow), run configuration in the Setup sheet. The seven degree
    // references and the duplicate Play are gone: long-press a pad key to hear it. ----

    // The four bar squares: tap one to target it, answer from the pad below.
    const sqRow = el("div", { class: "et-slot-row" });
    // Follow-the-playhead: while the progression loops, the answer pad walks to the bar
    // being played, so you can answer in time instead of tapping a square first. Any
    // manual tap disarms it for the rest of the question (see challengeFollowArmed).
    if (ear.challengeFollowingPlayhead) this.challengeSelectedBar = ear.currentBar;
    // Confirm / Reject as each bar is judged; re-primed per question (Prev is silent).
    verdictHaptics("prog-bars", String(ear.challengeIndex), [0, 1, 2, 3].map((b) => ear.challengeBarCorrect(b)));
    for (let i = 0; i < 4; i++) {
      sqRow.appendChild(this.barSquare(i, this.challengeSelectedBar, () => {
        this.challengeSelectedBar = i;
        ear.disarmChallengeFollow();
        this.rerender();
      }));
    }
    parent.appendChild(sqRow);
    // A hand-picked square stops the pad following the playhead; this hands it back.
    if (ear.challengeFollowPlayhead && !ear.challengeFollowArmed) {
      const follow = btn("⟲ Follow playhead", () => {
        if (ear.isLooping) this.challengeSelectedBar = ear.currentBar;
        ear.rearmChallengeFollow();
      }, "btn text");
      follow.style.cssText = "display:block;margin:2px auto 0";
      parent.appendChild(follow);
    }

    // The no-tonic warning sits directly under the squares being filled — on top it
    // scrolled away from the answering area, which is where it matters.
    const challengeNoTonic = this.noTonicBanner(ear.challengeAllBarsAnswered);
    if (challengeNoTonic) parent.appendChild(challengeNoTonic);
    const challengeCircle = this.circleBanner();
    if (challengeCircle) parent.appendChild(challengeCircle);

    // Optional fretboard (v2.65: moved up from the bottom of the screen, where
    // checking it meant scrolling down and back up to hit ▶ on the next bar).
    // It answers the bar squares' ▶ buttons, so it belongs right under them. Its
    // switch is right here (it was only in Setup, where it could not be found) and in Setup.
    this.fretboardPanel(parent);

    parent.appendChild(el("div", { class: "v-gap-8" }));
    const coach = this.auditionCoachMark();
    if (coach) parent.appendChild(coach);
    parent.appendChild(this.challengeAnswerPad(this.challengeSelectedBar));

    // Single nav row — the old duplicated top+bottom nav cost a screen of height.
    const tintRed = (b: HTMLElement) => { b.style.background = "#c0392b"; b.style.color = "#fff"; b.style.border = "none"; };
    const tintGreen = (b: HTMLElement) => { b.style.background = "#2e9e4f"; b.style.color = "#fff"; b.style.border = "none"; };
    const lastQ = ear.challengeIndex === ear.challengeTotal - 1;
    const prevBtn = prevButton(() => ear.previousChallengeQuestion());
    prevBtn.style.flex = "1"; tintRed(prevBtn);
    if (!ear.canGoPrevChallenge) prevBtn.disabled = true;
    const nextBtn = nextButton(() => ear.advanceChallenge(), lastQ ? "See score" : "Next", "btn");
    nextBtn.style.flex = "1"; tintGreen(nextBtn);
    parent.appendChild(el("div", { class: "v-gap-8" }));
    parent.appendChild(el("div", { class: "row", style: "gap:8px" }, [prevBtn, nextBtn]));
    // "Mark wrong": got there only after several tries → still send it to the Drill list.
    if (!ear.specialProgMode) {
      const marked = ear.challengeCurrentMarked;
      const markBtn = iconTextButton(marked ? "check" : "close", marked ? "On the Drill list" : "Mark wrong (add to Drill)", () => ear.markCurrentChallengeWrong(), "btn");
      markBtn.style.width = "100%"; markBtn.style.marginTop = "4px";
      if (marked) markBtn.disabled = true;
      parent.appendChild(markBtn);
    }
    parent.appendChild(el("div", { class: "et-muted", style: "margin-top:2px" }, ["Unanswered bars count as correct."]));

    parent.appendChild(el("div", { class: "v-gap-12" }));
  }

  /** The progression run on screen has something to lose: a past question or a bar
   *  answered in the current one. Restart all / Quit (⋮) ask first only then. */
  private challengeRunHasAnswers(): boolean {
    const ear = this.ear;
    return ear.specialProgMode
      ? ear.advChIndex > 0 || ear.advChMarked
      : ear.challengeIndex > 0 || ear.challengeGuessLabel.some((g) => g !== null);
  }

  /** The quick row of the in-flight progression challenge (GUI review §3.2), pinned
   *  above the dock: what a degree key's audition plays (chords / bare roots, a real
   *  two-state control), the 1–5–1 cadence, the Key & mode hint (tap to reveal, the
   *  answer shows in place), Re-roll and Songs. Mirrors Android's ChallengeQuickRow. */
  private challengeQuickRow(): HTMLElement {
    const ear = this.ear;
    const ref = segmented(
      [{ value: "chords", label: "Chords" }, { value: "notes", label: "Notes" }],
      ear.degreeRefChords ? "chords" : "notes",
      (v) => { if ((v === "chords") !== ear.degreeRefChords) ear.toggleDegreeRefChords(); this.rerender(); },
      false,
    );
    ref.title = "What a long-pressed key plays: the full chord, or just its root";
    const key = btn(
      ear.keyRevealed ? `${spellPc(ear.progKey)} ${ear.progMode === TrainingMode.Major ? "Major" : "Minor"}` : "Key ?",
      () => { ear.toggleKeyModeReveal(); this.rerender(); }, "btn", "Key & mode hint — tap to reveal");
    return el("div", { class: "et-quick-row" }, [
      ref,
      btn(`Hear ${ear.progCadenceLabel()}`, () => ear.playProgKeyCadence()),
      key,
      iconTextButton("refresh", "Re-roll", () => ear.rerollChallengeQuestion()),
      this.songsButton(),
    ]);
  }

  /** "This question" / "From the next question" group header inside a Setup sheet. */
  private setupGroup(title: string, caption: string): HTMLElement {
    return el("div", { class: "setup-group" }, [
      el("div", { class: "setup-group-title" }, [title]),
      el("div", { class: "setup-group-caption" }, [caption]),
    ]);
  }

  /** The in-flight progression challenge's ONE Setup sheet (GUI review §3.2), opened from
   *  the app bar's Tune action. Two labelled groups replace the old "(next Q)" /
   *  "(applies to the next question)" suffixes. Mirrors Android's ChallengeSetupSheet. */
  private challengeSetupSheet(onClose: () => void): HTMLElement {
    const ear = this.ear;
    const sheet = el("div", { class: "sheet" });
    sheet.appendChild(el("div", { class: "sheet-grabber" }));
    sheet.appendChild(el("div", { class: "sheet-header" }, [el("h2", {}, ["Setup"]), btn("Done", onClose, "btn text")]));

    sheet.appendChild(this.setupGroup("This question", "Applies now."));
    // Standard / Shell re-voice the current question at once.
    sheet.appendChild(labelSm("Voicing"));
    sheet.appendChild(chipsRow([
      chip("Standard", !ear.earShellVoicing && !ear.earMixAll, () => { ear.setEarVoicing(0); this.rerender(); }),
      chip("Shell", ear.earShellVoicing && !ear.earMixAll, () => { ear.setEarVoicing(1); this.rerender(); }),
    ]));
    // Transpose shifts the key/chords but not the degrees, so it's challenge-safe.
    sheet.appendChild(this.transposeRow());
    sheet.appendChild(switchRow("Show chord on fretboard", null, ear.showFretboard,
      (v) => { ear.showFretboard = v; this.rerender(); }));
    // Answer pad walks with the playhead while the loop runs. Tapping a square by hand
    // still wins for the rest of that question.
    sheet.appendChild(switchRow("Keys follow playhead", null, ear.challengeFollowPlayhead,
      (v) => { ear.challengeFollowPlayhead = v; this.rerender(); }));
    sheet.appendChild(switchRow("Show answer on miss", null, ear.challengeShowAnswerOnMiss,
      (v) => { if (v !== ear.challengeShowAnswerOnMiss) ear.toggleChallengeShowAnswerOnMiss(); this.rerender(); }));
    // Owner decision 2026-12-08: tap answers, long-press hears. This swaps the two.
    sheet.appendChild(switchRow("Tap a key to hear it", "Long-press then answers", ear.degreeKeyTapAuditions,
      (v) => { ear.setDegreeKeyTapAuditions(v); this.rerender(); }));

    sheet.appendChild(this.setupGroup("From the next question", "The question on screen keeps its chords."));
    // Mix changes chord types too, so it cannot re-voice the question on screen.
    sheet.appendChild(switchRow("Mix chord types and voicings", null, ear.earMixAll,
      (v) => { ear.setEarVoicing(v ? 2 : ear.earShellVoicing ? 1 : 0); this.rerender(); }));
    sheet.appendChild(labelSm("Drawn from"));
    sheet.appendChild(this.challengeSourceRow());
    sheet.appendChild(el("div", { class: "v-gap-8" }));
    sheet.appendChild(this.generatorSummaryCard(() => this.openSettingsSheet()));

    const scrim = el("div", { class: "sheet-scrim" }, [sheet]);
    scrim.addEventListener("click", (e) => { if (e.target === scrim) onClose(); });
    return scrim;
  }

  /** One answer-pad degree key (owner decision 2026-12-08): tap = answer, long-press
   *  (~450 ms; Shift+Enter on a focused key) = hear that chord without answering. Setup's
   *  "Tap a key to hear it" swaps the two. Mirrors Android's DegreeKey. */
  private degreeKey(label: string, majorRelativeDegree: number, selected: boolean, onAnswer: () => void): HTMLButtonElement {
    const ear = this.ear;
    const b = el("button", { class: selected ? "chip selected et-degkey" : "chip et-degkey" }, [label]);
    const swap = ear.degreeKeyTapAuditions;
    b.title = swap ? `Tap: hear ${label} · long-press: answer` : `Tap: answer ${label} · long-press: hear it`;
    // The keys carry RELATIVE-MAJOR degrees (both rows name the same seven shared
    // chords), so convert to the progression's own mode before auditioning.
    const hear = (): void => {
      ear.auditionProgDegree(degreeFromMajorRelative(majorRelativeDegree, ear.progMode));
      if (!ear.auditionCoachSeen) ear.markAuditionCoachSeen();
    };
    pressable(b, swap ? hear : onAnswer, swap ? onAnswer : hear);
    return b;
  }

  /** One-time coach mark above the answer pad: how to hear a key. Gone for good once
   *  dismissed or once the user has auditioned a key. */
  private auditionCoachMark(): HTMLElement | null {
    const ear = this.ear;
    if (ear.auditionCoachSeen) return null;
    return el("div", { class: "et-coach" }, [
      el("span", {}, [ear.degreeKeyTapAuditions
        ? "Tap a key to hear it. Long-press answers."
        : "Long-press a key to hear it. Tap answers."]),
      btn("Got it", () => ear.markAuditionCoachSeen(), "btn text"),
    ]);
  }

  /** Generator vs Drill-list question-source chips (start screen + "More tools").
   *  The Drill chip is disabled while nothing is tracked. */
  private challengeSourceRow(): HTMLElement {
    const ear = this.ear;
    const n = ear.drillPoolSize;
    const drill = chip(`Drill list (${n})`, ear.challengeSource === "drill",
      () => { ear.setChallengeSource("drill"); this.rerender(); }, n > 0);
    drill.title = n > 0
      ? "Questions come strictly from the progressions tracked in the Drill tab, most-missed appearing more often"
      : "Nothing tracked yet — progressions you miss in a challenge land in the Drill tab";
    const trouble = ear.troubleList();
    const troubleChip = chip(trouble.length ? `Trouble (${trouble.length})` : "Trouble (empty)", ear.challengeSource === "trouble",
      () => { ear.setChallengeSource("trouble"); this.rerender(); }, trouble.length > 0);
    troubleChip.title = trouble.length
      ? "Progressions built around the chord moves you get wrong most"
      : "Nothing missed yet — wrong bars, missed progressions and interval misses build this list";
    const wrap = el("div", {}, [chipsRow([
      chip("Generator", ear.challengeSource === "generator", () => { ear.setChallengeSource("generator"); this.rerender(); }),
      drill,
      troubleChip,
    ])]);
    // The list itself only on request, so it takes no room in the challenge.
    if (trouble.length) {
      wrap.appendChild(btn("What the Trouble drill trains", () => { this.troubleListOpen = true; this.rerender(); }, "btn text"));
    }
    return wrap;
  }

  /** The trouble list: each progression and the weak move it trains (scrim + card, like Stats). */
  private troubleListOverlay(): HTMLElement {
    const close = (): void => { this.troubleListOpen = false; this.rerender(); };
    const body = el("div", { class: "et-card", style: "max-width:460px;max-height:80vh;overflow:auto;margin:auto;background:var(--surface-elev);box-shadow:0 8px 32px rgba(0,0,0,.35)" });
    body.addEventListener("click", (e) => e.stopPropagation());
    body.appendChild(el("div", { style: "font-weight:700;font-size:16px;margin-bottom:6px" }, ["Trouble drill"]));
    body.appendChild(el("div", { class: "et-muted", style: "font-size:12px;margin-bottom:8px" }, [
      "Built from the chord moves you get wrong (wrong bars, missed progressions, interval misses). " +
      "Choose the Trouble source to be asked these.",
    ]));
    for (const it of this.ear.troubleList()) {
      body.appendChild(el("div", { style: "display:flex;align-items:center;gap:8px;padding:3px 0" }, [
        el("div", { style: "flex:1;font-weight:600" }, [romanLineFor(it.prog)]),
        el("div", { class: "et-muted", style: "font-size:12px" }, [`trains ${troubleMoveLabel(it.topMove)}`]),
      ]));
    }
    body.appendChild(el("div", { style: "text-align:right;margin-top:8px" }, [btn("Close", close, "btn")]));
    const scrim = el("div", { style: "position:fixed;inset:0;background:rgba(0,0,0,0.6);display:flex;padding:16px;z-index:50" }, [body]);
    scrim.addEventListener("click", close);
    return scrim;
  }

  /** One bar's answer square: a tappable tile targeting the fixed answer pad
   *  below it, showing the chosen chord label (or "?") plus a ▶ to hear the
   *  bar. [selected] marks the bar the pad currently answers for. */
  private barSquare(i: number, selectedBar: number, onSelect: () => void): HTMLElement {
    const ear = this.ear;
    const verdict = ear.challengeBarCorrect(i);
    const selected = selectedBar === i;
    const playhead = ear.isLooping && ear.currentBar === i;   // playing "head" highlight
    const label = ear.challengeGuessLabel[i];
    // "(minor)" under the numeral when the answer was the harmonic-minor dominant —
    // a bare "V7" there is indistinguishable from the major key's V7.
    const guessTag = ear.challengeGuessTag(i);
    const border = verdict === true ? "var(--act)" : verdict === false ? "var(--root-tone)" : selected ? "var(--act)" : "var(--line)";
    // Playhead (teal bg + teal ring) is deliberately a different hue from the
    // coral selection border, so a selected bar the playhead is on shows BOTH.
    const bg = playhead ? BG_PLAYHEAD : label == null ? BG_HIDDEN : "var(--surface2)";
    const box = el("div", {
      // A correct square keeps the feedback fill from its centre (style.css .fx-filled).
      class: verdict === true ? "et-barsq fx-filled" : "et-barsq",
      style: `border-color:${border};border-width:${selected && verdict === null ? "3px" : "2px"};background-color:${bg}${playhead ? ";box-shadow:0 0 0 3px var(--feedback)" : ""}`,
    }, guessTag
      ? [el("div", {}, [label ?? "?"]), el("div", { class: "et-barsq-tag" }, [guessTag])]
      : [label ?? "?"]);
    box.addEventListener("click", onSelect);
    // Correct: pulse + fill; wrong: shake — once, as the verdict lands (§5.2). The
    // playhead highlight never tweens (sample-honest).
    answerFx(box, `prog-bar-${i}`, String(ear.challengeIndex), verdict);
    const col = el("div", { class: "et-slot" }, [
      el("div", { class: "ans-label" }, [`Bar ${i + 1}`]),
      box,
      // Playing a bar also selects it, so it becomes the target of the answer keyboard.
      stepButton("play", "Play bar", () => { onSelect(); ear.playBarOnce(i); }),
    ]);
    if (verdict !== null) {
      const answer = ear.challengeAnswerLabel(i);
      col.appendChild(el("div", {
        // line-height so a wrapped, disambiguated answer ("✘ V7 (minor)") stays tidy.
        style: `font-size:11px;font-weight:600;line-height:1.25;margin-top:2px;color:${verdict ? "var(--act)" : "var(--root-tone)"}`,
      }, [verdict ? "✔" : ear.challengeShowAnswerOnMiss ? `✘ ${answer}` : "✘"]));
    }
    return col;
  }

  private challengeDone(parent: HTMLElement): void {
    const ear = this.ear, s = this.state;
    const score = ear.challengeScore(), total = ear.challengeTotal, dur = ear.challengeDurationMs;
    // Only runs on the same scale: older progression runs were scored in bars (/40).
    const sameScale = s.challengeScores.filter((h) => (h.kind ?? "progression") === "progression" && h.total === total);
    const card = el("div", { class: "et-card", style: `background:${BG_PRIMARY};padding:20px;text-align:center` });
    card.appendChild(el("div", { style: "font-weight:600" }, ["Challenge complete!"]));
    card.appendChild(el("div", { class: "et-score-big", style: "margin:6px 0" }, [`${score} / ${total}`]));
    card.appendChild(el("div", { class: "et-muted" }, [`progressions right  ·  ${formatDuration(dur)}`]));
    // per-question dots
    const dots = el("div", { class: "chip-row", style: "justify-content:center;margin:12px 0" });
    ear.challengeAnswers.forEach((a, i) => {
      const color = a === true ? "var(--act)" : a === false ? "var(--root-tone)" : "var(--line)";
      dots.appendChild(el("div", { class: "et-dot", style: `background:${color}` }, [String(i + 1)]));
    });
    card.appendChild(dots);

    // high-score table (merge this run in case persistence hasn't flushed)
    const merged: ChallengeScore[] = sameScale.some((h) => h.score === score && h.durationMs === dur)
      ? sameScale.slice()
      : [...sameScale, { score, total, durationMs: dur, dateMillis: Date.now() }].sort(CHALLENGE_SCORE_ORDER);
    // Only on request: the result card stays about THIS run.
    if (merged.length) {
      card.appendChild(btn(this.highScoresOpen ? "Hide high scores" : "Show high scores",
        () => { this.highScoresOpen = !this.highScoresOpen; this.rerender(); }, "btn text"));
    }
    if (merged.length && this.highScoresOpen) {
      card.appendChild(el("div", { class: "divider-line" }));
      card.appendChild(el("div", { style: "font-weight:600" }, ["High scores"]));
      let highlighted = false;
      merged.slice(0, 5).forEach((hs, rank) => {
        const isThis = !highlighted && hs.score === score && hs.durationMs === dur;
        if (isThis) highlighted = true;
        card.appendChild(el("div", { class: "et-hs-row", style: isThis ? "font-weight:700" : "" }, [
          el("span", { style: "width:24px" }, [`${rank + 1}.`]),
          el("span", { style: "width:56px" }, [`${hs.score}/${hs.total}`]),
          el("span", { style: "width:48px" }, [formatDuration(hs.durationMs)]),
          el("span", { style: "flex:1;text-align:left" }, [formatScoreDate(hs.dateMillis) + (isThis ? "  ← you" : "")]),
        ]));
      });
    }
    card.appendChild(el("div", { class: "row", style: "justify-content:center;gap:8px;margin-top:12px" }, [
      btn("Restart", () => ear.startChallenge(), "btn primary"), btn("Exit", () => ear.exitChallenge()),
    ]));
    parent.appendChild(card);
  }

  // ---------- Advanced progressions ----------

  private advancedBody(parent: HTMLElement): void {
    const ear = this.ear;
    const np = ear.advProg;
    if (!np) return;
    parent.appendChild(labelSm("Chords  (tap ▶ to hear each)"));
    // Always a plain positional number — never reveal quality on the play button;
    // the reveal card below shows the full answer. The button for the bar the
    // loop is currently sounding gets a playing-"head" highlight (mirrors the
    // diatonic chordSlots / barSquare treatment).
    parent.appendChild(el("div", { class: "et-row-gap" }, ear.progResolved.map((_, i) => {
      const b = iconTextButton("play", `${i + 1}`, () => ear.playProgChordDirect(i));
      if (ear.isLooping && ear.currentBar === i) {
        b.style.background = BG_PLAYHEAD;
        b.style.boxShadow = "0 0 0 3px var(--feedback)";
        b.style.fontWeight = "700";
      }
      return b;
    })));
    parent.appendChild(this.revealCardNode(ear.advRevealed, () => ear.toggleAdvReveal(), [
      el("div", { style: "font-weight:700;font-size:17px" }, [np.name]),
      el("div", { style: "font-weight:600" }, [namedRomanLine(np)]),
      el("div", {}, [ear.progResolved.map((rc) => rc.symbol).join("   ")]),
      el("div", { class: "ans-label" }, ["in " + spellPc(ear.progKey) + " " + (ear.progMode === TrainingMode.Major ? "major" : "minor")]),
    ]));
    const advCircle = this.circleBanner();
    if (advCircle) parent.appendChild(advCircle);
    parent.appendChild(el("div", { class: "et-card", style: `background:${BG_TEACH}` }, [
      el("div", { class: "ans-label" }, ["About this progression"]),
      el("div", { class: "et-muted", style: "margin-top:2px" }, [np.explanation]),
    ]));
  }

  private revealCardNode(revealed: boolean, onToggle: () => void, revealedChildren: HTMLElement[]): HTMLElement {
    const c = el("div", { class: "et-card et-reveal", style: `background:${revealed ? BG_REVEAL : BG_HIDDEN};text-align:left` }, [
      el("div", { class: "ans-label" }, ["Answer"]),
      revealed ? el("div", {}, revealedChildren) : el("div", { class: "et-muted" }, ["tap to reveal"]),
    ]);
    c.addEventListener("click", onToggle);
    return c;
  }

  private advancedView(parent: HTMLElement): void {
    const ear = this.ear;
    parent.appendChild(el("div", { class: "et-muted" }, ["Borrowed chords, secondary dominants and chromatic moves. Pick a key, generate one, try to identify it, then reveal the name, Roman numerals and chords."]));
    // Key picker + generator choice + Library now live behind the summary card
    // (Signal move — same treatment as the diatonic Progressions view).
    parent.appendChild(el("div", { class: "v-gap-8" }));
    parent.appendChild(this.generatorSummaryCard(() => this.openSettingsSheet()));
    if (!ear.advProg) {
      parent.appendChild(el("div", { class: "v-gap-8" }));
      parent.appendChild(playActionButton("Generate progression", () => ear.nextAdvancedProgression()));
      return;
    }
    // #7: ← Prev (left of Next) restores the previously generated progression.
    const advPrevBtn = prevButton(() => ear.previousAdvancedProgression());
    advPrevBtn.disabled = !ear.canGoPrevAdvanced;
    parent.appendChild(el("div", { class: "et-row-gap", style: "margin-top:8px" }, [
      advPrevBtn,
      nextButton(() => ear.nextAdvancedProgression()),
      this.songsButton(),
    ]));
    parent.appendChild(this.transposeRow());
    parent.appendChild(el("div", { class: "v-gap-8" }));
    this.advancedBody(parent);
    parent.appendChild(el("div", { class: "v-gap-8" }));
    this.fretboardPanel(parent);
  }

  private advancedChallenge(parent: HTMLElement): void {
    const ear = this.ear;
    if (!ear.advChActive) {
      parent.appendChild(el("div", { class: "et-muted" }, [`${ear.advChallengeTotal} advanced progressions in a row. Listen, try to identify each, then reveal and mark yourself. A teaching note is shown for every one.`]));
      parent.appendChild(el("div", { class: "v-gap-8" }));
      parent.appendChild(this.generatorSummaryCard(() => this.openSettingsSheet()));
      parent.appendChild(el("div", { class: "v-gap-12" }));
      parent.appendChild(playActionButton("Start challenge", () => ear.startAdvChallenge()));
      return;
    }
    if (ear.advChIndex >= ear.advChallengeTotal) {
      this.simpleDone(parent, ear.advChScore, ear.advChallengeTotal, () => ear.startAdvChallenge(), () => ear.exitAdvChallenge());
      return;
    }
    // Restart/Quit are pinned in the screen header while this challenge is in
    // flight (see render()'s progChallengeInFlight) — this row is just the label + score.
    parent.appendChild(this.challengeScoreRow(`Progression ${ear.advChIndex + 1} / ${ear.advChallengeTotal}`, `Score: ${ear.advChScore}`));
    parent.appendChild(el("div", { class: "v-gap-8" }));
    this.advancedBody(parent);
    parent.appendChild(el("div", { class: "v-gap-8" }));
    this.fretboardPanel(parent);
    parent.appendChild(el("div", { class: "v-gap-8" }));
    if (!ear.advChMarked) {
      parent.appendChild(labelSm("Reveal the answer, then mark yourself:"));
      const got = iconTextButton("check", "I got it", () => ear.markAdv(true), "btn primary");
      const missed = iconTextButton("close", "Missed", () => ear.markAdv(false));
      if (!ear.advRevealed) { got.disabled = true; missed.disabled = true; }
      parent.appendChild(el("div", { class: "row" }, [got, missed]));
    } else {
      parent.appendChild(nextButton(() => ear.advanceAdvChallenge(), ear.advChIndex === ear.advChallengeTotal - 1 ? "See score" : "Next", "btn primary"));
      parent.appendChild(this.songsButton());
    }
  }

  // ---------- Note2Chord ----------

  private n2cView(parent: HTMLElement): void {
    const ear = this.ear;
    const c = ear.n2cChallenge;
    parent.appendChild(el("div", { class: "et-muted" }, ["A triad plays, then a single note from its diatonic scale sounds above. Identify the test note's degree relative to the chord (e.g. 9, b7, maj7)."]));
    const replayN2c = playActionButton(ear.n2cPlaying ? "Playing…" : "Replay both", () => ear.playN2c(), "btn primary");
    const prevN2c = prevButton(() => { ear.n2cPrev(); ear.playN2c(true); }); if (!ear.n2cHasPrev) prevN2c.disabled = true;
    const nextN2c = nextButton(() => { ear.n2cNext(); ear.playN2c(true); }); if (!ear.n2cHasNext) nextN2c.disabled = true;
    parent.appendChild(el("div", { class: "et-row-gap", style: "margin-top:10px" }, [
      replayN2c, prevN2c, nextN2c, btn("New +", () => { ear.nextN2cChallenge(); ear.playN2c(true); }),
    ]));
    parent.appendChild(el("div", { class: "et-row-gap", style: "margin-top:8px" }, [
      iconTextButton("play", "Chord", () => ear.playN2cChord()), iconTextButton("play", "Note", () => ear.playN2cNote()),
    ]));
    parent.appendChild(el("div", { class: "v-gap-12" }));
    const revealed = ear.n2cRevealed;
    const content = !c ? "(no challenge yet)" : !revealed ? "tap to reveal" : "";
    const card = el("div", { class: "et-card et-reveal", style: `background:${revealed ? BG_REVEAL : BG_HIDDEN};max-width:340px` }, [
      el("div", { class: "ans-label" }, ["Answer"]),
    ]);
    if (c && revealed) {
      card.appendChild(el("div", { style: "font-size:26px;font-weight:700" }, [n2cAnswerLabel(c)]));
      card.appendChild(el("div", { class: "ans-label" }, [`${n2cChordSymbol(c)}  ·  test note: ${n2cTestNoteName(c)}`]));
    } else {
      card.appendChild(el("div", { class: "et-muted" }, [content]));
    }
    card.addEventListener("click", () => ear.toggleN2cReveal());
    parent.appendChild(card);
    if (c) {
      parent.appendChild(el("div", { class: "v-gap-12" }));
      this.chordFretboardPanel(parent, n2cChordSymbol(c), ear.n2cShowFretboard, (v) => ear.setN2cShowFretboard(v));
    }
  }

  private n2cChallenge(parent: HTMLElement): void {
    const ear = this.ear;
    if (!ear.n2cChActive) {
      parent.appendChild(el("div", { class: "et-muted" }, [`Identify the test note's degree over the chord. ${ear.n2cChallengeTotal} rounds, scored.`]));
      parent.appendChild(el("div", { class: "v-gap-12" }));
      parent.appendChild(playActionButton("Start challenge", () => ear.startN2cChallenge()));
      return;
    }
    if (ear.n2cChIndex >= ear.n2cChallengeTotal) {
      this.simpleDone(parent, ear.n2cChScore, ear.n2cChallengeTotal, () => ear.startN2cChallenge(), () => ear.exitN2cChallenge());
      return;
    }
    this.challengeHeader(parent, `Question ${ear.n2cChIndex + 1} / ${ear.n2cChallengeTotal}`, `Score: ${ear.n2cChScore}`,
      () => ear.startN2cChallenge(), () => ear.exitN2cChallenge());
    parent.appendChild(el("div", { class: "et-row-gap" }, [
      playActionButton(ear.n2cPlaying ? "Playing…" : "Replay both", () => ear.playN2c(), "btn primary"),
      iconTextButton("play", "Chord", () => ear.playN2cChord()), iconTextButton("play", "Note", () => ear.playN2cNote()),
    ]));
    parent.appendChild(el("div", { class: "v-gap-8" }));
    const guess = ear.n2cChGuess;
    const correct = ear.n2cChallenge ? n2cAnswerLabel(ear.n2cChallenge) : null;
    parent.appendChild(chipsRow(ear.n2cAnswerOptions().map((opt) =>
      chip(opt, guess === opt || (guess !== null && opt === correct), () => ear.guessN2c(opt), guess === null))));
    if (guess !== null) {
      parent.appendChild(el("div", { style: "font-weight:600;margin-top:8px" }, [guess === correct ? "✔ correct" : `✘ answer: ${correct}`]));
      parent.appendChild(nextButton(() => ear.advanceN2cChallenge(), ear.n2cChIndex === ear.n2cChallengeTotal - 1 ? "See score" : "Next", "btn primary"));
    }
    if (ear.n2cChallenge) {
      parent.appendChild(el("div", { class: "v-gap-12" }));
      this.chordFretboardPanel(parent, n2cChordSymbol(ear.n2cChallenge), ear.n2cShowFretboard, (v) => ear.setN2cShowFretboard(v));
    }
  }

  // ---------- Flavor ----------

  private flavorView(parent: HTMLElement): void {
    const ear = this.ear;
    parent.appendChild(el("div", { class: "et-muted" }, ['Pick which flavors can appear. Tap "New chord" — a cadence plays to set the key, then a random diatonic chord sounds. Identify its scale degree and flavor.']));
    parent.appendChild(labelSm("Allowed flavors"));
    parent.appendChild(chipsRow(ear.flavorPalette.map((sym) =>
      checkChip(sym === "" ? "maj" : sym, ear.flavorAllowed.has(sym), () => ear.toggleFlavorAllowed(sym)))));
    parent.appendChild(el("div", { class: "et-row-gap", style: "margin-top:6px" }, [
      el("span", { class: "ans-label" }, ["Modes"]),
      chip("Major", ear.flavorIncludeMajor, () => { ear.flavorIncludeMajor = !ear.flavorIncludeMajor; this.rerender(); }),
      chip("Minor", ear.flavorIncludeMinor, () => { ear.flavorIncludeMinor = !ear.flavorIncludeMinor; this.rerender(); }),
    ]));
    parent.appendChild(el("div", { class: "et-row-gap", style: "margin-top:10px" }, [
      playActionButton(ear.flavorPlaying ? "Playing…" : "New chord", () => ear.newFlavorChallenge(), "btn primary"),
      btn(`Replay ${ear.flavorCadenceLabel()}`, () => ear.replayFlavorCadence()),
      btn("Play chord", () => ear.playFlavorChord()),
    ]));
    if (!ear.flavorStarted) return;
    parent.appendChild(labelSm("Degree  (tap to hear & compare)"));
    parent.appendChild(chipsRow([1, 2, 3, 4, 5, 6, 7].map((deg) =>
      chip(String(deg), ear.flavorGuessDegree === deg, () => ear.setFlavorGuessDegree(deg)))));
    parent.appendChild(labelSm("Flavor  (only diatonic flavors for this key)"));
    // #4: only flavors diatonic to the current key/mode (narrowed to the guessed degree).
    parent.appendChild(chipsRow(ear.flavorQualityOptions(ear.flavorGuessDegree).map((sym) =>
      chip(sym === "" ? "maj" : sym, ear.flavorGuessQuality === sym, () => ear.setFlavorGuessQuality(sym)))));
    parent.appendChild(el("div", { class: "v-gap-8" }));
    const revealed = ear.flavorRevealed;
    const card = el("div", { class: "et-card et-reveal", style: `background:${revealed ? BG_REVEAL : BG_HIDDEN};max-width:420px` }, [el("div", { class: "ans-label" }, ["Answer"])]);
    if (revealed) {
      const degOk = ear.flavorGuessDegree === ear.flavorDegree;
      const qualOk = ear.flavorGuessQuality === ear.flavorQuality;
      card.appendChild(el("div", { style: "font-weight:700" }, [`Degree ${ear.flavorDegree} (${ear.flavorDegreeRoman()})  ·  ${ear.flavorQuality === "" ? "maj" : ear.flavorQuality}`]));
      card.appendChild(el("div", { class: "ans-label" }, [`${ear.flavorChordSymbol()} in ${spellPc(ear.flavorKey)} ${ear.flavorMode === TrainingMode.Major ? "major" : "minor"}`]));
      if (ear.flavorGuessDegree !== null || ear.flavorGuessQuality !== null) {
        card.appendChild(el("div", { style: "font-weight:600;margin-top:4px" }, [`you: degree ${degOk ? "✔" : "✘"}  ·  flavor ${qualOk ? "✔" : "✘"}`]));
      }
    } else {
      card.appendChild(el("div", { class: "et-muted" }, ["tap to reveal"]));
    }
    card.addEventListener("click", () => ear.toggleFlavorReveal());
    parent.appendChild(card);
    parent.appendChild(el("div", { class: "v-gap-12" }));
    this.chordFretboardPanel(parent, ear.flavorChordSymbol(), ear.flavorShowFretboard, (v) => ear.setFlavorShowFretboard(v));
  }

  private flavorChallenge(parent: HTMLElement): void {
    const ear = this.ear;
    if (!ear.flavorChActive) {
      parent.appendChild(el("div", { class: "et-muted" }, [`${ear.flavorChallengeTotal} rounds. A cadence sets the key, then a random chord plays — identify its degree and flavor.`]));
      parent.appendChild(labelSm("Allowed flavors"));
      parent.appendChild(chipsRow(ear.flavorPalette.map((sym) =>
        checkChip(sym === "" ? "maj" : sym, ear.flavorAllowed.has(sym), () => ear.toggleFlavorAllowed(sym)))));
      parent.appendChild(el("div", { class: "et-row-gap", style: "margin-top:6px" }, [
        el("span", { class: "ans-label" }, ["Modes"]),
        chip("Major", ear.flavorIncludeMajor, () => { ear.flavorIncludeMajor = !ear.flavorIncludeMajor; this.rerender(); }),
        chip("Minor", ear.flavorIncludeMinor, () => { ear.flavorIncludeMinor = !ear.flavorIncludeMinor; this.rerender(); }),
      ]));
      parent.appendChild(el("div", { class: "v-gap-12" }));
      parent.appendChild(playActionButton("Start challenge", () => ear.startFlavorChallenge()));
      return;
    }
    if (ear.flavorChIndex >= ear.flavorChallengeTotal) {
      this.simpleDone(parent, ear.flavorChScore, ear.flavorChallengeTotal, () => ear.startFlavorChallenge(), () => ear.exitFlavorChallenge());
      return;
    }
    this.challengeHeader(parent, `Round ${ear.flavorChIndex + 1} / ${ear.flavorChallengeTotal}`, `Score: ${ear.flavorChScore}`,
      () => ear.startFlavorChallenge(), () => ear.exitFlavorChallenge());
    parent.appendChild(el("div", { class: "et-row-gap" }, [
      btn(`Replay ${ear.flavorCadenceLabel()}`, () => ear.replayFlavorCadence()),
      btn("Play chord", () => ear.playFlavorChord()),
    ]));
    parent.appendChild(labelSm("Degree  (tap to hear & compare)"));
    parent.appendChild(chipsRow([1, 2, 3, 4, 5, 6, 7].map((deg) =>
      chip(String(deg), ear.flavorGuessDegree === deg, () => ear.setFlavorGuessDegree(deg), !ear.flavorChAnswered))));
    parent.appendChild(labelSm("Flavor  (only diatonic flavors for this key)"));
    parent.appendChild(chipsRow(ear.flavorQualityOptions(ear.flavorGuessDegree).map((sym) =>
      chip(sym === "" ? "maj" : sym, ear.flavorGuessQuality === sym, () => ear.setFlavorGuessQuality(sym), !ear.flavorChAnswered))));
    parent.appendChild(el("div", { class: "v-gap-8" }));
    const flavorVerdict = ear.flavorChAnswered
      ? ear.flavorGuessDegree === ear.flavorDegree && ear.flavorGuessQuality === ear.flavorQuality : null;
    verdictHaptics("flavor", String(ear.flavorChIndex), [flavorVerdict]);
    if (!ear.flavorChAnswered) {
      const b = btn("Submit", () => ear.submitFlavorGuess(), "btn primary");
      if (ear.flavorGuessDegree == null || ear.flavorGuessQuality == null) b.disabled = true;
      parent.appendChild(b);
    } else {
      const degOk = ear.flavorGuessDegree === ear.flavorDegree;
      const qualOk = ear.flavorGuessQuality === ear.flavorQuality;
      const flavorAns = parent.appendChild(el("div", { style: `font-weight:700;color:var(--act)` }, [`Answer: degree ${ear.flavorDegree} (${ear.flavorDegreeRoman()}) · ${ear.flavorQuality === "" ? "maj" : ear.flavorQuality}  [${ear.flavorChordSymbol()}, ${ear.flavorMode === TrainingMode.Major ? "major" : "minor"}]`]));
      answerFx(flavorAns, "flavor-answer", String(ear.flavorChIndex), flavorVerdict);
      parent.appendChild(el("div", { style: "font-weight:600" }, [`you: degree ${degOk ? "✔" : "✘"} · flavor ${qualOk ? "✔" : "✘"}`]));
      parent.appendChild(nextButton(() => ear.advanceFlavorChallenge(), ear.flavorChIndex === ear.flavorChallengeTotal - 1 ? "See score" : "Next", "btn primary"));
    }
    parent.appendChild(el("div", { class: "v-gap-12" }));
    this.chordFretboardPanel(parent, ear.flavorChordSymbol(), ear.flavorShowFretboard, (v) => ear.setFlavorShowFretboard(v));
  }

  // ---------- Inversions ----------

  private invPalette(parent: HTMLElement): void {
    const ear = this.ear;
    parent.appendChild(labelSm("Chord types"));
    parent.appendChild(chipsRow(ear.invPalette.map((sym) =>
      checkChip(sym === "" ? "maj" : sym, ear.invAllowed.has(sym), () => ear.toggleInvAllowed(sym)))));
  }

  private invGuessChips(parent: HTMLElement, enabled: boolean): void {
    const ear = this.ear;
    parent.appendChild(labelSm("Which inversion?  (tap to hear & compare)"));
    const chips: HTMLElement[] = [];
    for (let k = 0; k < ear.invCount(); k++) chips.push(chip(inversionName(k), ear.invGuess === k, () => ear.setInvGuess(k), enabled));
    parent.appendChild(chipsRow(chips));
  }

  private invView(parent: HTMLElement): void {
    const ear = this.ear;
    parent.appendChild(el("div", { class: "et-muted" }, ["A chord plays in some inversion (which chord tone is in the bass). Identify it. Pick which chord types can appear below."]));
    this.invPalette(parent);
    const replay = playActionButton(ear.invPlaying ? "Playing…" : "Replay", () => ear.playInversion(), "btn primary");
    if (!ear.invStarted || ear.invPlaying) replay.disabled = true;
    const prev = prevButton(() => ear.inversionPrev()); if (!ear.invHasPrev) prev.disabled = true;
    const next = nextButton(() => ear.inversionNext()); if (!ear.invHasNext) next.disabled = true;
    parent.appendChild(el("div", { class: "et-row-gap", style: "margin-top:10px" }, [
      replay, prev, next, btn("New chord +", () => ear.newInversion()),
    ]));
    if (!ear.invStarted) return;
    this.invGuessChips(parent, true);
    parent.appendChild(this.revealCard("Answer", !ear.invRevealed,
      inversionName(ear.invInversion) + "  ·  " + spellPc(ear.invRoot) + ear.invQuality,
      () => ear.toggleInvReveal(), false));
    if (ear.invRevealed && ear.invGuess !== null) {
      parent.appendChild(el("div", { style: "font-weight:600;margin-top:6px" }, [ear.invGuessCorrect ? "✔ correct" : `✘ that was the ${inversionName(ear.invGuess).toLowerCase()}`]));
    }
    parent.appendChild(el("div", { class: "v-gap-12" }));
    this.chordFretboardPanel(parent, spellPc(ear.invRoot) + ear.invQuality, ear.invShowFretboard,
      (v) => ear.setInvShowFretboard(v));
  }

  private invChallenge(parent: HTMLElement): void {
    const ear = this.ear;
    if (!ear.invChActive) {
      parent.appendChild(el("div", { class: "et-muted" }, [`${ear.invChallengeTotal} rounds. A chord plays in an inversion — identify which. Choose which chord types can appear:`]));
      this.invPalette(parent);
      parent.appendChild(el("div", { class: "v-gap-12" }));
      parent.appendChild(playActionButton("Start challenge", () => ear.startInvChallenge()));
      return;
    }
    if (ear.invChIndex >= ear.invChallengeTotal) {
      this.simpleDone(parent, ear.invChScore, ear.invChallengeTotal, () => ear.startInvChallenge(), () => ear.exitInvChallenge());
      return;
    }
    this.challengeHeader(parent, `Round ${ear.invChIndex + 1} / ${ear.invChallengeTotal}`, `Score: ${ear.invChScore}`,
      () => ear.startInvChallenge(), () => ear.exitInvChallenge());
    parent.appendChild(playActionButton("Replay", () => ear.playInversion(), "btn"));
    this.invGuessChips(parent, !ear.invChAnswered);
    parent.appendChild(el("div", { class: "v-gap-8" }));
    const invVerdict = ear.invChAnswered ? ear.invGuessCorrect : null;
    verdictHaptics("inv", String(ear.invChIndex), [invVerdict]);
    if (!ear.invChAnswered) {
      const b = btn("Submit", () => ear.submitInvGuess(), "btn primary");
      if (ear.invGuess == null) b.disabled = true;
      parent.appendChild(b);
    } else {
      const ok = ear.invGuessCorrect;
      const invAns = parent.appendChild(el("div", { style: `font-weight:700;color:var(--act)` }, [`${ok ? "✔ correct" : `✘ answer: ${inversionName(ear.invInversion)}`}   (${spellPc(ear.invRoot)}${ear.invQuality})`]));
      answerFx(invAns, "inv-answer", String(ear.invChIndex), invVerdict);
      parent.appendChild(nextButton(() => ear.advanceInvChallenge(), ear.invChIndex === ear.invChallengeTotal - 1 ? "See score" : "Next", "btn primary"));
      // Post-answer only: showing the chord earlier would leak the answer.
      parent.appendChild(el("div", { class: "v-gap-8" }));
      this.chordFretboardPanel(parent, spellPc(ear.invRoot) + ear.invQuality, ear.invShowFretboard,
        (v) => ear.setInvShowFretboard(v));
    }
  }

  // ---------- Aug / Dim ----------

  private augDimLabel(sym: string): string {
    switch (sym) {
      case "aug": return "Augmented (+)";
      case "dim": return "Diminished (°)";
      case "dim7": return "dim7 (°7)";
      case "m7b5": return "m7♭5 (half-dim ø)";
      case "7#5": return "7♯5 (aug 7th)";
      case "maj7#5": return "maj7♯5";
      default: return sym;
    }
  }

  private augDimPalette(parent: HTMLElement): void {
    const ear = this.ear;
    parent.appendChild(labelSm("Chord types"));
    parent.appendChild(chipsRow(ear.augDimPalette.map((sym) =>
      checkChip(this.augDimLabel(sym), ear.augDimAllowed.has(sym), () => ear.toggleAugDimAllowed(sym)))));
  }

  private augDimGuessChips(parent: HTMLElement, enabled: boolean): void {
    const ear = this.ear;
    parent.appendChild(labelSm("Which chord?  (tap to hear & compare)"));
    parent.appendChild(chipsRow(ear.augDimPalette.filter((s) => ear.augDimAllowed.has(s)).map((sym) =>
      chip(this.augDimLabel(sym), ear.adGuess === sym, () => ear.setAdGuess(sym), enabled))));
  }

  private augDimView(parent: HTMLElement): void {
    const ear = this.ear;
    parent.appendChild(el("div", { class: "et-muted" }, ["Tell augmented from diminished by ear. Enable the qualities you want to drill (add 7th/extended forms), then identify each chord."]));
    this.augDimPalette(parent);
    // Replay is primary so it isn't confused with the chord-advancing buttons (#1).
    const replay = playActionButton("Replay", () => ear.playAugDim());
    if (!ear.adStarted) replay.disabled = true;
    const prev = prevButton(() => ear.augDimPrev()); if (!ear.adHasPrev) prev.disabled = true;
    const next = nextButton(() => ear.augDimNext()); if (!ear.adHasNext) next.disabled = true;
    parent.appendChild(el("div", { class: "et-row-gap", style: "margin-top:10px" }, [
      replay, prev, next, btn("New chord +", () => ear.newAugDim()),
    ]));
    if (!ear.adStarted) return;
    this.augDimGuessChips(parent, true);
    parent.appendChild(this.revealCard("Answer", !ear.adRevealed,
      spellPc(ear.adRoot) + ear.adQuality + "  ·  " + ear.augDimFamily(ear.adQuality),
      () => ear.toggleAugDimReveal(), false));
    if (ear.adRevealed && ear.adGuess !== null) {
      parent.appendChild(el("div", { style: "font-weight:600;margin-top:6px" }, [ear.adGuess === ear.adQuality ? "✔ correct" : `✘ it was ${this.augDimLabel(ear.adQuality)}`]));
    }
    parent.appendChild(el("div", { class: "v-gap-12" }));
    this.chordFretboardPanel(parent, spellPc(ear.adRoot) + ear.adQuality, ear.adShowFretboard,
      (v) => ear.setAdShowFretboard(v));
  }

  private augDimChallenge(parent: HTMLElement): void {
    const ear = this.ear;
    if (!ear.adChActive) {
      parent.appendChild(el("div", { class: "et-muted" }, [`${ear.augDimChallengeTotal} rounds. Identify each augmented/diminished chord. Choose which qualities can appear:`]));
      this.augDimPalette(parent);
      parent.appendChild(el("div", { class: "v-gap-12" }));
      const b = playActionButton("Start challenge", () => ear.startAugDimChallenge());
      if (ear.augDimAllowed.size === 0) b.disabled = true;
      parent.appendChild(b);
      return;
    }
    if (ear.adChIndex >= ear.augDimChallengeTotal) {
      this.simpleDone(parent, ear.adChScore, ear.augDimChallengeTotal, () => ear.startAugDimChallenge(), () => ear.exitAugDimChallenge());
      return;
    }
    this.challengeHeader(parent, `Round ${ear.adChIndex + 1} / ${ear.augDimChallengeTotal}`, `Score: ${ear.adChScore}`,
      () => ear.startAugDimChallenge(), () => ear.exitAugDimChallenge());
    parent.appendChild(playActionButton("Replay", () => ear.playAugDim(), "btn"));
    this.augDimGuessChips(parent, !ear.adChAnswered);
    parent.appendChild(el("div", { class: "v-gap-8" }));
    const adVerdict = ear.adChAnswered ? ear.adGuess === ear.adQuality : null;
    verdictHaptics("augdim", String(ear.adChIndex), [adVerdict]);
    if (!ear.adChAnswered) {
      const b = btn("Submit", () => ear.submitAugDimGuess(), "btn primary");
      if (ear.adGuess == null) b.disabled = true;
      parent.appendChild(b);
    } else {
      const ok = ear.adGuess === ear.adQuality;
      const adAns = parent.appendChild(el("div", { style: `font-weight:700;color:var(--act)` }, [`${ok ? "✔ correct" : `✘ answer: ${this.augDimLabel(ear.adQuality)}`}   (${spellPc(ear.adRoot)}${ear.adQuality})`]));
      answerFx(adAns, "augdim-answer", String(ear.adChIndex), adVerdict);
      parent.appendChild(nextButton(() => ear.advanceAugDimChallenge(), ear.adChIndex === ear.augDimChallengeTotal - 1 ? "See score" : "Next", "btn primary"));
      // Post-answer only: showing the chord earlier would leak the answer.
      parent.appendChild(el("div", { class: "v-gap-8" }));
      this.chordFretboardPanel(parent, spellPc(ear.adRoot) + ear.adQuality, ear.adShowFretboard,
        (v) => ear.setAdShowFretboard(v));
    }
  }

  // ---------- #6 Interval identification ----------

  /** Every interval-trainer setting. Shared by the setup screen and the in-challenge
   *  ⚙ overlay, so a running drill can be re-tuned without quitting it. */
  private intervalSettings(parent: HTMLElement, keyName: string): void {
    const ear = this.ear;
    // Only my misses: ask just the intervals you got wrong (Drill tab lists them).
    const missN = ear.intervalMissCount;
    parent.appendChild(switchRow("Only my misses",
      missN > 0 ? `${missN} saved — most-missed asked most (Drill tab lists them)` : "No misses saved yet — the normal draw is used",
      ear.intervalFromMisses, (v) => ear.setIntervalFromMisses(v)));
    parent.appendChild(labelSm("Draw from"));
    parent.appendChild(chipsRow([
      chip("Scale degrees", ear.intervalSource === IntervalSource.Diatonic, () => ear.setIntervalSource(IntervalSource.Diatonic)),
      chip("All 12 (chromatic)", ear.intervalSource === IntervalSource.Chromatic, () => ear.setIntervalSource(IntervalSource.Chromatic)),
    ]));
    if (ear.intervalSource === IntervalSource.Diatonic) {
      parent.appendChild(labelSm("Scale"));
      parent.appendChild(chipsRow([
        ...[TrainingMode.Major, TrainingMode.Minor].map((m) =>
          chip(m === TrainingMode.Major ? "Major" : "Minor", !ear.intervalBoth && ear.intervalMode === m, () => ear.chooseIntervalScale(m))),
        chip("Both", ear.intervalBoth, () => ear.chooseIntervalScale(null)),
      ]));
      parent.appendChild(labelSm("Degrees drawn (tap to switch on or off; 1 = unison, ♭2 = half step, ♭5 = tritone)"));
      // 13 boxes in two rows, so each stays wide enough to tap on a phone.
      const boxes = el("div", { style: "display:grid;grid-template-columns:repeat(7,minmax(0,1fr));gap:4px;margin:4px 0" });
      for (const d of INTERVAL_BOX_STEPS) {
        const on = ear.intervalSteps.has(d);
        const box = el("button", {
          style: `min-width:0;padding:0;height:40px;border-radius:8px;border:1px solid var(--line);font-weight:700;cursor:pointer;white-space:nowrap;` +
            (on ? "background:var(--act);color:var(--on-act, #fff)" : "background:var(--surface2);color:var(--muted, inherit);opacity:0.6"),
          "aria-pressed": String(on),
        }, [intervalStepLabel(d)]);
        box.addEventListener("click", () => ear.toggleIntervalStep(d));
        boxes.appendChild(box);
      }
      parent.appendChild(boxes);
      parent.appendChild(el("div", { class: "et-muted", style: "font-size:12px" }, [
        "Descending plays the same degree an octave below the tonic, so every note stays in the key.",
      ]));
    } else {
      parent.appendChild(switchRow("Include unison", null, ear.intervalIncludeUnison, (v) => ear.setIntervalIncludeUnison(v)));
    }
    parent.appendChild(labelSm("Direction"));
    parent.appendChild(chipsRow([IntervalDirection.Ascending, IntervalDirection.Descending, IntervalDirection.Mixed].map((d) =>
      chip(d, ear.intervalDirection === d, () => ear.setIntervalDirection(d)))));
    parent.appendChild(labelSm("Playback"));
    parent.appendChild(chipsRow([
      chip("Melodic (one after the other)", !ear.intervalHarmonic, () => ear.setIntervalHarmonic(false)),
      chip("Harmonic (together)", ear.intervalHarmonic, () => ear.setIntervalHarmonic(true)),
    ]));
    parent.appendChild(labelSm("Key"));
    parent.appendChild(chipsRow([
      chip("New random key each question", ear.intervalRandomKey, () => ear.setIntervalRandomKey(true)),
      chip("Fixed key", !ear.intervalRandomKey, () => ear.setIntervalRandomKey(false)),
    ]));
    if (!ear.intervalRandomKey) {
      parent.appendChild(el("div", { class: "et-row-gap", style: "margin-top:8px" }, [
        el("span", { class: "ans-label" }, [`Key: ${keyName}`]),
        btn("♭", () => ear.intervalTranspose(-1)),
        btn("♯", () => ear.intervalTranspose(1)),
        el("span", { class: "et-muted" }, [transposeLabel(ear.intervalTransposeSteps)]),
      ]));
    }
    parent.appendChild(switchRow("Play I–V–I before each new key", null, ear.intervalCadence,
      (v) => ear.setIntervalCadence(v)));
  }

  private intervalsView(parent: HTMLElement): void {
    const ear = this.ear;
    const keyName = `${spellPc(ear.intervalKey)} ${ear.intervalKeyMode === TrainingMode.Major ? "major" : "minor"}`;
    const openRefs = () => {
      // Only after answering may it open on the question's interval — before, that is a spoiler.
      if (ear.intervalChActive && ear.intervalChAnswered) selectIntervalRef(ear.intervalSemitones, ear.intervalAscending);
      else selectIntervalRef(1, true);
      this.intervalRefsOpen = true; this.intervalOverlayScroll = 0; this.rerender();
    };
    if (!ear.intervalChActive) {
      parent.appendChild(el("div", { class: "et-muted" }, [
        `${ear.intervalChallengeTotal} questions. The tonic and a note sound — tap the interval you hear. The first tap is your answer, and every tap plays that interval so you can compare it with the real one.`,
      ]));
      parent.appendChild(el("div", { class: "v-gap-8" }));
      parent.appendChild(el("div", { class: "et-row-gap" }, [
        playActionButton("Start challenge", () => ear.startIntervalChallenge()),
        iconTextButton("note", "Song refs", openRefs),
      ]));
      this.intervalSettings(parent, keyName);
      return;
    }
    const openSettings = () => { this.intervalSettingsOpen = true; this.intervalOverlayScroll = 0; this.rerender(); };
    if (ear.intervalChIndex >= ear.intervalChallengeTotal) {
      this.simpleDone(parent, ear.intervalChScore, ear.intervalChallengeTotal,
        () => ear.startIntervalChallenge(), () => ear.exitIntervalChallenge());
      parent.appendChild(el("div", { class: "row", style: "justify-content:center" }, [iconTextButton("gear", "Settings", openSettings)]));
      return;
    }
    // ‹ Prev: back to the previous question as it was (key, notes and your answer).
    const prev = prevButton(() => ear.previousIntervalQuestion(), "Prev", "btn text");
    if (!ear.intervalCanGoBack) prev.disabled = true;
    parent.appendChild(el("div", { class: "row" }, [
      prev,
      el("div", { style: "font-weight:600" }, [`Q ${ear.intervalChIndex + 1} / ${ear.intervalChallengeTotal}`]),
      el("div", { style: "flex:1;color:var(--act);font-weight:600;margin-left:10px" }, [`Score: ${ear.intervalChScore}`]),
      stepButton("gear", "Settings", openSettings, false, "btn text"),
      btn("Restart", () => ear.startIntervalChallenge(), "btn text"),
      btn("Quit", () => ear.exitIntervalChallenge(), "btn text"),
    ]));
    const replay = playActionButton("Replay", () => ear.playIntervalQuestion());
    if (ear.intervalPlaying) replay.disabled = true;
    parent.appendChild(el("div", { class: "et-muted", style: "font-size:12px" }, [`Key: ${keyName}`]));
    parent.appendChild(el("div", { class: "et-row-gap" }, [
      replay,
      iconTextButton("play", "Tonic", () => ear.playIntervalTonic()),
      iconTextButton("play", "Note", () => ear.playIntervalTarget()),
      iconTextButton("play", "Together", () => ear.playIntervalTogether()),
      btn("I–V–I", () => ear.playIntervalTonicCadence()),
      iconTextButton("note", "Songs", openRefs),
    ]));
    parent.appendChild(labelSm(ear.intervalChAnswered ? "Tap any interval to hear it from this tonic" : "Which interval? (tap = answer)"));
    // Pick 1 of up to 13: a fixed 4-column grid, so the answer keys never move (GUI_DESIGN.md §4).
    const ivGrid = el("div", { class: "choice-grid", style: "grid-template-columns:repeat(4,minmax(0,1fr))" });
    verdictHaptics("interval", "iv", [ear.intervalChAnswered ? ear.intervalGuess === ear.intervalSemitones : null]);
    for (const iv of ear.intervalAnswerChoices()) {
      const isAnswer = ear.intervalChAnswered && iv.semitones === ear.intervalSemitones;
      const isWrongPick = ear.intervalChAnswered && iv.semitones === ear.intervalGuess && !isAnswer;
      const c = chip(iv.shortName, isAnswer || isWrongPick, () => ear.chooseIntervalGuess(iv.semitones));
      // The picked key pulses (right) or shakes (wrong) as the answer lands.
      const picked = ear.intervalChAnswered && iv.semitones === ear.intervalGuess;
      answerFx(c, `interval-${iv.semitones}`, "iv", picked ? isAnswer : null);
      if (isAnswer || isWrongPick) { c.classList.add("check-chip"); c.prepend(icon(isAnswer ? "check" : "close", 14)); }
      if (isWrongPick) { c.style.background = "var(--primary-container)"; c.style.color = "var(--text-primary)"; }
      ivGrid.appendChild(c);
    }
    parent.appendChild(ivGrid);
    if (ear.intervalChAnswered) {
      parent.appendChild(el("div", { class: "v-gap-8" }));
      const ok = ear.intervalGuess === ear.intervalSemitones;
      // A unison has no direction, so none is printed for it.
      const dir = ear.intervalAscending ? "ascending" : "descending";
      const parts: string[] = [];
      if (ear.intervalStep !== null) parts.push(`degree ${intervalStepLabel(ear.intervalStep)}`);
      if (ear.intervalSemitones > 0) parts.push(dir);
      const choice = intervalChoiceFor(ear.intervalSemitones);
      parent.appendChild(el("div", { class: "row", style: "align-items:center" }, [
        el("div", { style: `font-weight:700;color:var(--act);flex:1` }, [
          `${ok ? "✔ correct" : `✘ answer: ${choice.longName}`}` + (parts.length ? `  (${parts.join(", ")})` : ""),
        ]),
        // Misclick: take the answer back; the next tap is the answer.
        iconTextButton("undo", "Re-answer", () => ear.changeIntervalAnswer(), "btn text"),
      ]));
      // Songs + Next on one row, right under the chips, so Next needs no scrolling.
      const next = nextButton(() => ear.advanceIntervalChallenge(), ear.intervalChIndex === ear.intervalChallengeTotal - 1 ? "See score" : "Next", "btn primary");
      next.style.flex = "1";
      const row: HTMLElement[] = [];
      if (ear.intervalSemitones > 0) {
        row.push(iconTextButton(ear.intervalAscending ? "arrowUp" : "arrowDown", `Songs for ${choice.shortName}`,
          () => { this.intervalSongsFor = ear.intervalSemitones; this.intervalOverlayScroll = 0; this.rerender(); }));
      }
      row.push(next);
      parent.appendChild(el("div", { class: "et-row-gap", style: "margin-top:6px" }, row));
    }
    // Try it by hand: every tonic on the neck is marked. The switch sits on the page,
    // like the progression trainer's "Show chord on fretboard".
    parent.appendChild(switchRow("Show on fretboard (tonic marked)", null, ear.intervalShowFretboard,
      (v) => ear.setIntervalShowFretboard(v)));
    if (ear.intervalShowFretboard) this.intervalFretboardPanel(parent);
  }

  /** "Your interval misses": every wrong answer is saved on the device; shown per asked
   *  interval + direction, most-missed first, with the wrong pick made most often.
   *  Mirrors Android IntervalMissesCard. */
  private intervalMissesShowAll = false;
  private intervalMissesCard(parent: HTMLElement): void {
    const misses = this.state.intervalMisses;
    if (misses.length === 0) return;
    const stats = intervalMissStats(misses);
    const rows: HTMLElement[] = [
      el("div", { class: "row", style: "align-items:center" }, [
        el("div", { style: "font-weight:700;flex:1" }, [`Intervals — your misses (${misses.length})`]),
        btn("Clear", () => { this.state.clearIntervalMisses(); this.rerender(); }, "btn text"),
      ]),
    ];
    for (const r of this.intervalMissesShowAll ? stats : stats.slice(0, 6)) {
      const arrow = r.ascending ? "↑" : "↓";
      rows.push(el("div", { style: "display:flex;gap:8px;align-items:baseline" }, [
        el("span", { style: "font-weight:700;min-width:64px" }, [`${intervalChoiceFor(r.asked).shortName} ${arrow}`]),
        el("span", { style: "min-width:36px" }, [`${r.count}×`]),
        el("span", { class: "et-muted", style: "font-size:12px" }, [
          `mostly heard as ${intervalChoiceFor(r.topGuess).shortName} ${arrow}` + (r.topGuessCount < r.count ? ` (${r.topGuessCount})` : "")]),
      ]));
    }
    if (stats.length > 6) {
      rows.push(btn(this.intervalMissesShowAll ? "Show fewer" : `Show all ${stats.length}`,
        () => { this.intervalMissesShowAll = !this.intervalMissesShowAll; this.rerender(); }, "btn text"));
    }
    rows.push(el("div", { class: "et-muted", style: "font-size:12px" }, ['Drill them: Intervals → settings → "Only my misses".']));
    parent.appendChild(el("div", { class: "et-card", style: "margin-top:12px" }, rows));
  }

  // ---------- Drill (mistake repetition) ----------

  private drillView(parent: HTMLElement): void {
    const ear = this.ear;
    const entries = Object.entries(this.state.progressionMistakes)
      .map(([key, count]) => ({ key, count, prog: progressionFromKey(key) }))
      .filter((e) => e.prog !== null)
      .sort((a, b) => b.count - a.count);

    parent.appendChild(el("div", { style: "font-weight:700" }, ["Progressions"]));
    parent.appendChild(el("div", { class: "et-muted", style: "margin-bottom:8px" }, [
      "Progressions you've missed in the Progression Challenge, most-missed first. Loop one to drill it by ear — it replays the EXACT rendition you missed (same key, same octaves), and you can still override each chord's voicing to isolate the sound you keep missing.",
    ]));

    if (entries.length === 0) {
      parent.appendChild(el("div", { class: "et-card" }, [
        el("div", { style: "font-weight:700" }, ["No mistakes tracked yet."]),
        el("div", { class: "et-muted", style: "margin-top:4px" }, ["Finish a Progression Challenge; any progression you get wrong lands here to drill."]),
      ]));
    }

    for (const e of entries) {
      const drilling = ear.isDrilling && ear.drillKey === e.key;
      const modeName = e.prog!.mode === TrainingMode.Major ? "Major" : "Minor";
      const row = el("div", { class: "et-card", style: "margin-bottom:8px" });
      row.appendChild(el("div", { style: "display:flex;align-items:center;gap:8px" }, [
        el("div", { style: "flex:1" }, [
          el("div", { style: "font-weight:700" }, [romanLineFor(e.prog!) +
            (progressionHomeIsObvious(e.prog!) ? ""
              : progressionRelativeTonicMode(e.prog!) === TrainingMode.Minor ? "   ◆ relative minor"
              : progressionRelativeTonicMode(e.prog!) === TrainingMode.Major ? "   ◆ relative major"
              : "   ◆ no-tonic (hard)")]),
          el("div", { class: "et-muted", style: "font-size:12px" }, [`${modeName} · missed ${e.count}×${this.heardInSuffix(e.key, e.prog!.mode)}`]),
        ]),
        iconTextButton(drilling ? "stop" : "play", drilling ? "Stop" : "Loop", () => { if (drilling) ear.stopDrill(); else ear.startDrill(e.key); this.rerender(); }, drilling ? "btn primary" : "btn"),
        stepButton("close", "Remove from the Drill list", () => { if (drilling) ear.stopDrill(); this.state.clearProgressionMistake(e.key); this.rerender(); }, false, "btn text"),
      ]));
      if (drilling) {
        row.appendChild(this.drillControls());
        this.shapeFretboardPanel(row, ear.drillBarShape, true,
          "The bar playing, as its standard grip (the drill replays the exact notes you missed).");
      }
      parent.appendChild(row);
    }
    // Interval misses live here too (moved off the Intervals page). Drill them with
    // Intervals → settings → "Only my misses".
    this.intervalMissesCard(parent);
  }

  // ======================================================================================
  // Workout — the first-2-months real-song curriculum (EarWorkout data; spec
  // docs/superpowers/specs/2026-08-03-ear-workout-theory-tab-design.md)
  // ======================================================================================

  /** Collapsible group header (chevron accordion, multi-open). */
  private workoutGroup(key: string, title: string, sub: string | null, build: () => HTMLElement[]): HTMLElement {
    const open = this.workoutOpen.has(key);
    const head = el("div", { style: "display:flex;gap:8px;align-items:baseline;cursor:pointer;padding:6px 0" }, [
      el("span", { style: "flex:1;font-weight:700;color:var(--act)" }, [title]),
      el("span", { style: "color:var(--act)" }, [icon(open ? "chevronDown" : "chevronRight", 16)]),
    ]);
    head.addEventListener("click", () => {
      if (open) this.workoutOpen.delete(key); else this.workoutOpen.add(key);
      this.rerender();
    });
    const children: HTMLElement[] = [head];
    if (sub) children.push(el("div", { class: "et-muted", style: "font-size:12px;font-style:italic" }, [sub]));
    if (open) children.push(...build());
    return el("div", { class: "et-card", style: "margin-bottom:8px" }, children);
  }

  /** Tap-to-reveal spoiler + optional ▶ loop playback (fixed key C / Am). */
  private workoutSpoiler(key: string, spoiler: string, loop: Progression | undefined): HTMLElement {
    const revealed = this.workoutRevealed.has(key);
    const wrap = el("div", { style: "margin-top:4px" });
    const toggle = btn(revealed ? "Hide progression" : "Reveal progression", () => {
      if (revealed) this.workoutRevealed.delete(key); else this.workoutRevealed.add(key);
      this.rerender();
    }, revealed ? "btn" : "btn primary");
    wrap.appendChild(el("div", { class: "et-row-gap" }, [toggle]));
    if (revealed) {
      const children: HTMLElement[] = [el("div", { style: "font-size:14px" }, [spoiler])];
      if (loop) {
        const ear = this.ear;
        const playing = ear.libPlayingId === `workout:${key}`;
        const keyPc = loop.mode === TrainingMode.Major ? 0 : 9;
        children.push(el("div", { style: "margin-top:4px" }, [
          iconTextButton(playing ? "stop" : "play", playing ? "Stop" : "Hear the loop", () => {
            if (playing) ear.libraryStop();
            else ear.libraryPlay(`workout:${key}`, resolveProgression(loop, keyPc, ChordTypeLevel.Triads));
            this.rerender();
          }, "btn"),
        ]));
        // The board follows the loop's chord while it plays (empty neck when stopped).
        const board = el("div");
        this.shapeFretboardPanel(board, playing ? ear.libShape : null);
        children.push(board);
      }
      wrap.appendChild(el("div", {
        style: "margin-top:6px;padding:8px;border-radius:8px;background:color-mix(in srgb, var(--scale-tone) 15%, transparent)",
      }, children));
    }
    return wrap;
  }

  /** "Label: text" line with the label tinted. */
  private workoutLine(label: string, text: string): HTMLElement {
    return el("div", { style: "font-size:13px;margin-top:3px" }, [
      el("span", { style: "font-weight:600;color:var(--act)" }, [`${label}: `]), text,
    ]);
  }

  /**
   * One session: the song, what you're expected to get out of it, and the answer.
   *
   * No "Session n — title" heading: the numbering was noise and the title only restated the
   * month, so the song IS the heading. The focus / quality / melody / harmonize / pass prose
   * is gone too — it repeated the 45-minute frame four times a week. The ▸ caveat line appears
   * ONLY when this session's target genuinely differs from the month scope (an excerpt bound,
   * a required version) — the month scope itself already sits on the month card, visible even
   * folded, so echoing it on all 16 session cards was pure duplication.
   */
  private workoutSessionCard(s: WorkoutSession): HTMLElement {
    const children: HTMLElement[] = [];
    if (s.song) {
      children.push(externalSongRow(s.song.title, s.song.artist, s.song.version ? `  (${s.song.version})` : ""));
    } else {
      children.push(el("div", { style: "font-weight:600" }, ["Your pick — any song that fits this month."]));
    }
    if (s.caveat) children.push(el("div", { style: "font-size:12px;color:var(--act)" }, [`▸ ${s.caveat}`]));
    if (s.songNote) {
      children.push(el("div", { class: "et-muted", style: "font-size:12px;font-style:italic" }, [s.songNote]));
    }
    if (s.spoiler) children.push(this.workoutSpoiler(`s${s.number}`, s.spoiler, s.loop));
    return el("div", { style: "padding:8px 0;border-bottom:1px solid var(--surface2)" }, children);
  }

  /**
   * One month's header: a tinted, foldable summary, FOLDED by default.
   *
   * The months and weeks are what you navigate; the month's prose is reference you read once.
   * Collapsing it turns twelve screens of text into twelve rows. The scope caveat stays
   * visible even when folded — it's the one line you need while working the sessions.
   */
  private workoutMonthCard(month: number): HTMLElement {
    const m = WORKOUT_MONTHS[month - 1];
    const key = `m${m.number}`;
    const open = this.workoutOpen.has(key);
    const head = el("div", { style: "display:flex;gap:8px;align-items:center;cursor:pointer" }, [
      el("div", { style: "flex:1;min-width:0" }, [
        el("div", { style: "font-weight:700;font-size:15px" }, [`MONTH ${m.number} — ${m.title}`]),
        el("div", { class: "et-muted", style: "font-size:11px;letter-spacing:0.5px" }, [m.phase.toUpperCase()]),
      ]),
      el("span", { style: "color:var(--act)" }, [icon(open ? "chevronDown" : "chevronRight", 16)]),
    ]);
    head.addEventListener("click", () => {
      if (open) this.workoutOpen.delete(key); else this.workoutOpen.add(key);
      this.rerender();
    });
    const children: HTMLElement[] = [
      head,
      el("div", { style: "font-size:13px;font-weight:600;margin-top:4px" }, [m.scope]),
    ];
    if (open) {
      children.push(
        el("div", { style: "font-size:13px;margin-top:4px" }, [m.objective]),
        this.workoutLine("Vocabulary", m.vocabulary),
        this.workoutLine("Harmonization", m.harmonizationRule),
        this.workoutLine("Melody stage", m.melodyStage),
        this.workoutLine("Train rides", m.trainFocus),
        el("div", { style: "font-size:13px;margin-top:6px;font-style:italic" }, [m.project]),
        this.workoutGroup(`exam${m.number}`, `Month ${m.number} exam — ${m.exam.timeLimit}`, null, () => [
          ...m.exam.requirements.map((r) => el("div", { style: "font-size:13px;margin-top:2px" }, [`• ${r}`])),
          el("div", { style: "font-size:13px;margin-top:6px;font-weight:600" }, [m.exam.passStandard]),
        ]),
      );
    }
    return el("div", {
      class: "et-card",
      style: "margin:10px 0 6px;background:var(--workout-month-tint)",
    }, children);
  }

  private workoutWeekBody(w: WorkoutWeek): HTMLElement[] {
    return w.sessions.map((s) => this.workoutSessionCard(s));
  }

  /** The Workout tab: the merged, expanded 12-month real-song curriculum. */
  private workoutView(parent: HTMLElement): void {
    // EVERYTHING that explains the plan rather than being the plan — the intro line
    // included — sits behind ONE collapsed row, so opening the tab lands on MONTH 1.
    const sub = (text: string) => el("div", { style: "font-weight:600;margin-top:10px;color:var(--act)" }, [text]);
    const pair = ([k, v]: readonly [string, string]) => el("div", { style: "font-size:13px;margin-top:3px" }, [
      el("span", { style: "font-weight:600;color:var(--act)" }, [`${k}: `]), v,
    ]);
    const bullet = (t: string) => el("div", { style: "font-size:13px;margin-top:4px" }, [`• ${t}`]);
    parent.appendChild(this.workoutGroup("about", "About this plan",
      "12 months · 48 weeks · 192 real songs — tap a song, work it, reveal the answer. " +
      "Inside: goals, phases, your profile, how to practise, the 45-minute frame.", () => [
        sub("What you're aiming at"),
        ...WORKOUT_MASTER_GOALS.map(pair),
        sub("The year in three phases"),
        ...WORKOUT_PHASES.map(pair),
        sub("Where you're starting from"),
        ...WORKOUT_PROFILE.map(pair),
        sub("The three bottlenecks"),
        ...WORKOUT_BOTTLENECKS.map(bullet),
        sub("How to practise"),
        ...WORKOUT_GLOBAL_RULES.map(bullet),
        el("div", { style: "font-size:13px;margin-top:8px;font-weight:600" }, [WORKOUT_MASTERY_RULE]),
        sub("The 45-minute session frame"),
        ...WORKOUT_SESSION_FRAME.map(([t, task]) => el("div", { style: "font-size:13px;margin-top:4px" }, [
          el("span", { style: "font-weight:700;color:var(--act);min-width:48px;display:inline-block" }, [t]), task,
        ])),
        sub("Harmonization constraint ladder"),
        el("div", { style: "font-size:13px;margin-top:4px" }, [WORKOUT_HARMONIZATION_LADDER]),
        sub("Train-ride synthetic drills"),
        el("div", { class: "et-muted", style: "font-size:12px;font-style:italic" }, [
          "Quick reaction, not deep analysis — and never inside a 45-minute session.",
        ]),
        ...WORKOUT_TRAIN_DRILLS.map(pair),
        sub("If you practise more or less"),
        ...WORKOUT_TIME_SCALING.map(pair),
        sub("Honest expected progress"),
        ...WORKOUT_EXPECTED_PROGRESS.map(([k, v]) => bullet(`${k} — ${v}`)),
        sub("Compared with a Berklee-style degree"),
        ...WORKOUT_BERKLEE.map(pair),
        sub("After the twelve months"),
        ...WORKOUT_FUTURE_GOALS.map(bullet),
        sub("Revision notes — what changed and why"),
        ...WORKOUT_REVISION_NOTES.map(bullet),
      ]));

    // ---- The twelve months, each with its four weeks ----
    for (let month = 1; month <= 12; month++) {
      parent.appendChild(this.workoutMonthCard(month));
      for (const w of WORKOUT_WEEKS.filter((x) => x.month === month)) {
        parent.appendChild(this.workoutGroup(`w${w.week}`, `Week ${w.week} — ${w.title}`,
          w.sessions.map((s) => (s.song ? s.song.title : "student choice")).join(" · "),
          () => this.workoutWeekBody(w)));
      }
    }

  }
  /** Try-it-yourself fretboard for the interval trainer: every tonic marked, any fret playable. */
  private intervalFretboardPanel(parent: HTMLElement): void {
    const ear = this.ear, s = this.state;
    if (!this.fbCanvasEl) {
      this.fbCanvasEl = el("canvas", { class: "fretboard" });
      this.fb = new FretboardCanvas(this.fbCanvasEl, { pageScroll: true });
    }
    const wrap = el("div", { style: "height:220px;position:relative;margin:6px 0" });
    wrap.appendChild(this.fbCanvasEl);
    parent.appendChild(wrap);
    const marks = new Map<string, FretMark>();
    const label = spellPc(ear.intervalKey);
    for (const pos of allPositions(s.liveTuning, DISPLAY_FRETS, ear.intervalKey))
      marks.set(fpKey(pos), { label, isRoot: true, kind: MarkKind.Chord });
    this.fb!.setData({
      tuning: s.liveTuning, marks, selectedPosition: null, leftHanded: s.leftHanded,
      numFrets: DISPLAY_FRETS, playOnTouchDown: false, mutedStrings: new Set<number>(),
      onTap: (pos) => s.audio.playNote(noteAt(s.liveTuning, pos).midi, s.ringSustainMs),
    });
  }

  /** Opaque, scroll-preserving card for the interval song overlays. `.et-card` alone has
   *  no background, which left the list unreadable over the dimmed page. */
  private intervalOverlayCard(children: HTMLElement[]): HTMLElement {
    const body = el("div", {
      class: "et-card",
      style: "max-width:520px;width:100%;max-height:80vh;overflow:auto;margin:auto;" +
        "background:var(--surface);border:1px solid var(--line);box-shadow:0 8px 32px rgba(0,0,0,0.5)",
    }, children);
    body.addEventListener("scroll", () => { this.intervalOverlayScroll = body.scrollTop; }, { passive: true });
    // The overlay is attached after this returns; restore on the next frame, before paint.
    requestAnimationFrame(() => { body.scrollTop = this.intervalOverlayScroll; });
    return body;
  }

  /** Post-answer "♪ Songs for …" overlay: just the answered interval's songs. */
  private intervalSongsOverlay(semitones: number): HTMLElement {
    const close = () => { this.ear.stopIntervalPreview(); this.intervalSongsFor = null; this.rerender(); };
    const body = this.intervalOverlayCard([
      el("div", { style: "display:flex;align-items:baseline;gap:8px;margin-bottom:8px" }, [
        prevButton(close, "Back", "btn text"),
        el("div", { style: "font-weight:700;font-size:16px;flex:1" }, [`Songs: ${intervalChoiceFor(semitones).longName}`]),
        btn("Close", close, "btn text"),
      ]),
      intervalSongsContent(this.ear, () => this.rerender(), semitones, this.ear.intervalAscending,
        this.ear.intervalChActive ? this.ear.intervalTonicMidi() : null),
    ]);
    const scrim = el("div", { style: "position:fixed;inset:0;background:rgba(0,0,0,0.6);display:flex;padding:16px;z-index:50" }, [body]);
    scrim.addEventListener("click", (e) => { if (e.target === scrim) close(); });
    return scrim;
  }

  /** In-challenge ⚙ overlay: change any setting mid-drill. It applies from the next
   *  question, or restart at once with it. */
  private intervalSettingsOverlay(): HTMLElement {
    const ear = this.ear;
    const close = () => { this.intervalSettingsOpen = false; this.rerender(); };
    const keyName = `${spellPc(ear.intervalKey)} ${ear.intervalKeyMode === TrainingMode.Major ? "major" : "minor"}`;
    const settings = el("div");
    this.intervalSettings(settings, keyName);
    const body = this.intervalOverlayCard([
      el("div", { style: "display:flex;align-items:baseline;gap:8px;margin-bottom:4px" }, [
        el("div", { style: "font-weight:700;font-size:16px;flex:1" }, ["Interval settings"]),
        btn("Continue", close, "btn text"),
      ]),
      el("div", { class: "et-muted", style: "font-size:12px" }, ["Changes apply from the next question."]),
      settings,
      el("div", { class: "row", style: "justify-content:flex-end;gap:8px;margin-top:10px" }, [
        btn("Restart with these", () => { this.intervalSettingsOpen = false; ear.startIntervalChallenge(); this.rerender(); }, "btn primary"),
      ]),
    ]);
    const scrim = el("div", { style: "position:fixed;inset:0;background:rgba(0,0,0,0.6);display:flex;padding:16px;z-index:50" }, [body]);
    scrim.addEventListener("click", (e) => { if (e.target === scrim) close(); });
    return scrim;
  }

  /** "♪ Song refs" overlay for the interval trainer — same content as the Theory tab. */
  private intervalRefsOverlay(): HTMLElement {
    const close = () => { this.ear.stopIntervalPreview(); this.intervalRefsOpen = false; this.rerender(); };
    const body = this.intervalOverlayCard([
      el("div", { style: "display:flex;align-items:baseline;gap:8px;margin-bottom:8px" }, [
        prevButton(close, "Back", "btn text"),
        el("div", { style: "font-weight:700;font-size:16px;flex:1" }, ["Interval song references"]),
        btn("Close", close, "btn text"),
      ]),
      intervalRefsContent(this.ear, () => this.rerender(), this.ear.intervalChActive ? this.ear.intervalTonicMidi() : null),
    ]);
    const scrim = el("div", { style: "position:fixed;inset:0;background:rgba(0,0,0,0.6);display:flex;padding:16px;z-index:50" }, [body]);
    scrim.addEventListener("click", (e) => { if (e.target === scrim) close(); });
    return scrim;
  }

  /** The voicing + tempo panel shown under the row currently being drilled. */
  private drillControls(): HTMLElement {
    const ear = this.ear;
    const wrap = el("div", { style: "margin-top:10px;border-top:1px solid var(--surface2);padding-top:10px" });

    const bpmVal = el("span", { class: "et-muted", style: "min-width:56px" }, [`${ear.progBpm} BPM`]);
    wrap.appendChild(el("div", { style: "display:flex;align-items:center;gap:8px;margin-bottom:8px" }, [
      labelSm("Tempo"),
      slider(40, 220, ear.progBpm, (v) => { ear.progBpm = Math.round(v); }, 1, (v) => { bpmVal.textContent = `${Math.round(v)} BPM`; }),
      bpmVal,
    ]));

    wrap.appendChild(labelSm("Voicing per chord (tap to cycle)"));
    wrap.appendChild(chipsRow(ear.drillInversions.map((inv, i) =>
      chip(this.drillBarLabel(i, inv), ear.drillBar === i, () => { ear.cycleDrillInversion(i); this.rerender(); }))));

    wrap.appendChild(chipsRow([
      btn("5th in bass (all)", () => { ear.setAllDrillInversions(2); this.rerender(); }, "btn"),
      btn("Root (all)", () => { ear.setAllDrillInversions(0); this.rerender(); }, "btn"),
      btn(ear.drillTake ? "Auto (as heard)" : "Auto (voice-led shell)",
        () => { ear.setAllDrillInversions(null); this.rerender(); }, "btn"),
    ]));
    wrap.appendChild(el("div", { class: "et-muted", style: "font-size:12px;margin-top:6px" }, [
      ear.drillTake
        ? "Auto replays the pitches you actually heard when you missed this — the octaves included. Forcing an inversion plays a full close voicing instead, so the 5th is present and you control whether it sits above or below the root."
        : "Auto uses the app's voice-led shell voicing (no rendition was recorded for this older miss). Forcing an inversion plays a full close voicing, so the 5th is present and you control whether it sits above or below the root.",
    ]));
    return wrap;
  }

  /** " · as heard in F#m" for an entry with a saved take, "" when there is none. */
  private heardInSuffix(progKey: string, mode: TrainingMode): string {
    const raw = this.state.progressionMistakeTakes[progKey];
    const take = raw ? decodeMissedTake(raw) : null;
    if (!take) return "";
    return ` · as heard in ${spellPc(take.keyPc as PitchClass)}${mode === TrainingMode.Minor ? "m" : ""}`;
  }

  private drillBarLabel(i: number, inv: number | null): string {
    const ear = this.ear;
    const parts = ear.drillProg ? romanLineFor(ear.drillProg).split("  –  ") : [];
    const roman = parts[i] ?? String(i + 1);
    const invText = inv == null ? "auto" : inv === 0 ? "root" : inv === 1 ? "3rd bass" : inv === 2 ? "5th bass" : "7th bass";
    return `${roman} · ${invText}`;
  }
}
