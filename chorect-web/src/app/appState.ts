// Reactive app state, ported from app/.../AppState.kt (Phase 1 subset: Fretboard,
// Tuner, Options). Persistence uses localStorage in place of Android DataStore.
//
// State is a plain observable: mutating methods change fields then call notify(),
// and the UI subscribes via subscribe() to re-render. (No framework — the Kotlin
// app's Compose recomposition is replaced by an explicit render pass.)

import {
  Instrument, InstrumentInfo, Tuning, note, FretPosition, fp, fpKey,
  noteAt, stringCount, parseNote,
  VoicingStyle, parseChord, ChordShapeGenerator,
  IntervalMiss, encodeIntervalMisses, decodeIntervalMisses, appendIntervalMiss,
  BarConfusion, encodeBarConfusions, decodeBarConfusions, appendBarConfusion,
  TrainingMode, ChordTypeLevel, AudioSessionPolicy,
} from "../theory";
import * as Tunings from "../theory/tunings";
import {
  emptyUserData, encodeUserData, decodeUserData, userDataSummary, mergeScores, mergeIntervalMisses, ScoreRow,
} from "../theory/userData";
import { WebAudioEngine, Timbre, Timbres, midiToFreqA4, SampleBank } from "../audio";
import { LoopState, LoopSlot, StrumPattern } from "./loopState";
import { Kv } from "./session";
import { setFeedbackPrefs } from "./fx";
import {
  SCHEMA_VERSION, StoredBlob, backupKey, parseBlob, applyFields, decodeEntries, decodeRows, withKept,
  unknownFields, safeSetItem, isRecord, DebouncedSaver,
} from "./persist";

export const DISPLAY_FRETS = 14;
/** App version shown beside the header wordmark. Keep in sync with package.json on release. */
export const APP_VERSION = "2.111.0";
const MIDI_MIN = 28; // E1
const MIDI_MAX = 84; // C6

export interface ChallengeScore {
  score: number;
  total: number;
  durationMs: number;
  dateMillis: number;
  /** Which trainer produced this ("progression" | "inversions" | "augdim" |
   *  "flavor" | "intervals" | "note2chord"). Legacy rows load as "progression". */
  kind?: string;
}

/** Higher score first; ties broken by faster (smaller) completion time. */
export const CHALLENGE_SCORE_ORDER = (a: ChallengeScore, b: ChallengeScore): number =>
  b.score - a.score || a.durationMs - b.durationMs;

export enum DisplayMode { None = "None", Chord = "Chord", Scale = "Scale", Pick = "Pick" }
export enum LabelMode { Notes = "Notes", Intervals = "Intervals", Empty = "Empty" }
export enum Sheet { Fretboard = "Fretboard", Options = "Options", Tuner = "Tuner", Loop = "Loop", EarTraining = "EarTraining", SambaLooper = "SambaLooper", Decompose = "Decompose", CavaqProgressions = "CavaqProgressions", RhythmUnits = "RhythmUnits", Metronome = "Metronome", ScalesTriads = "ScalesTriads", Theory = "Theory", Songs = "Songs" }
export enum ChordScaleView { AllNotes = "AllNotes", Positions = "Positions" }

/** Selectable guitar sound: "Synth" is the Karplus-Strong synth voice (always
 *  available); the others are sampled banks fetched on demand (Task 1 assets
 *  not shipped yet, so those fetches currently fail and fall back to Synth). */
export type SoundName = "Synth" | "Acoustic" | "Nylon" | "Electric";

/** One EQ band's runtime gain, in dB (±12 typical range). */
export type EqBand = "bass" | "mid" | "treble";

/** Per-sound runtime EQ applied on the modern chain's biquad EQ (bass =
 *  low-shelf, mid = peaking, treble = high-shelf). Mirrors AppState.EqSettings
 *  on Android. */
export interface EqSettings {
  bass: number;
  mid: number;
  treble: number;
}

const FLAT_EQ: EqSettings = { bass: 0, mid: 0, treble: 0 };

/** Default per-sound EQ map: flat for every sound except Nylon, which gets a
 *  slight mid scoop (mirrors the Android default). */
function defaultEq(): Record<SoundName, EqSettings> {
  return {
    Synth: { ...FLAT_EQ },
    Acoustic: { ...FLAT_EQ },
    Nylon: { bass: 0, mid: -4, treble: 0 },
    Electric: { ...FLAT_EQ },
  };
}

function defaultReverb(): Record<SoundName, number> {
  return { Synth: 0.03, Acoustic: 0.03, Nylon: 0.03, Electric: 0.03 }; // default 3% reverb (all sounds/instruments)
}

const LS_KEY = "chorect-web.v1";

/** Progression loop for the saved session: bars "|"-joined, slots ";"-joined, each slot
 *  "chord,voicingIndex,strum". Mirror of AppState.kt encodeLoop/decodeLoop. */
function encodeLoop(p: readonly (readonly LoopSlot[])[]): string {
  return p.map((bar) => bar.map((s) => `${s.chordSymbol ?? ""},${s.voicingIndex},${s.strum}`).join(";")).join("|");
}
function decodeLoop(raw: string): LoopSlot[][] | null {
  const strums = Object.values(StrumPattern) as StrumPattern[];
  const bars: LoopSlot[][] = [];
  for (const barRaw of raw.split("|")) {
    const bar: LoopSlot[] = [];
    for (const sl of barRaw.split(";")) {
      const f = sl.split(",");
      if (f.length !== 3) return null;
      const vi = Kv.int(f[1]);
      const strum = Kv.oneOf(f[2], strums);
      if (vi === null || vi < 0 || strum === null) return null;
      const sym = f[0] === "" ? null : f[0];
      if (sym !== null && parseChord(sym) === null) return null;
      bar.push({ chordSymbol: sym, voicingIndex: vi, strum });
    }
    if (bar.length < 1 || bar.length > 4) return null;
    bars.push(bar);
  }
  if (bars.length < 1 || bars.length > 16 || bars.some((b) => b.length !== bars[0].length)) return null;
  return bars;
}

/** Default Play-mode quick-chord palette: the open-chord workhorses. */
export const DEFAULT_CHORD_SLOTS: readonly string[] = ["C", "G", "Am", "F", "D", "Em", "E", "A"];

/** The 5 user-swappable ACT accents (see style.css `[data-accent]` overrides
 *  and app/.../Theme.kt `Accent`). "coral" is the default and maps to no
 *  `data-accent` attribute at all. */
export type AccentName = "coral" | "amber" | "teal" | "blue" | "purple";
export const ALL_ACCENTS: readonly AccentName[] = ["coral", "amber", "teal", "blue", "purple"];

/** UI theme mode (Settings' Personalize section). "Auto" follows the OS/browser
 *  `prefers-color-scheme` live (see ui.ts's `matchMedia` listener); mirrors
 *  Android's `ThemeMode` enum + `theme_mode` pref exactly, so the persisted
 *  string round-trips identically on both platforms. */
export type ThemeMode = "Dark" | "Light" | "Auto";
export const ALL_THEME_MODES: readonly ThemeMode[] = ["Dark", "Light", "Auto"];
function isThemeMode(v: unknown): v is ThemeMode {
  return typeof v === "string" && (ALL_THEME_MODES as readonly string[]).includes(v);
}

/** One user-configurable tab destination — names mirror Android's `TabDest`
 *  enum (Shell.kt) EXACTLY, so a tab-order value round-trips identically on
 *  both platforms. "More" is not a TabDest; it's the fixed 5th nav item. */
export type TabDestName = "Neck" | "Ear" | "Rhythm" | "Loop" | "Tuner" | "Decompose" | "CavaqProgressions" | "RhythmUnits" | "Metronome" | "ScalesTriads" | "Theory" | "Songs";
export const ALL_TAB_DESTS: readonly TabDestName[] = ["Neck", "Ear", "Rhythm", "Loop", "Tuner", "Decompose", "CavaqProgressions", "RhythmUnits", "Metronome", "ScalesTriads", "Theory", "Songs"];
/** Default tab set/order for a fresh install (matches Android's DEFAULT_TAB_ORDER). */
export const DEFAULT_TAB_ORDER: readonly TabDestName[] = ["Neck", "Ear", "Rhythm", "Tuner"];
function isTabDestName(v: unknown): v is TabDestName {
  return typeof v === "string" && (ALL_TAB_DESTS as readonly string[]).includes(v);
}

interface Persisted {
  instrument: string;
  tuningName: string;
  labelMode: string;
  leftHanded: boolean;
  appearanceExpanded?: boolean;
  /** Settings > Look & tabs > Haptics / Reduce motion (GUI_DESIGN.md §5); absent before v2.10x. */
  haptics?: boolean;
  reduceMotion?: boolean;
  darkTheme: boolean;
  themeMode: string;
  accent: string;
  tabOrder: string[];
  voicingShell: boolean;
  a4Hz: number;
  ringSustainMs: number;
  strumMs: number;
  tapOnTouchDown: boolean;
  guitarVolumePct?: number;
  cavaquinhoVolumePct?: number;
  sound: string;
  eq: Record<SoundName, EqSettings>;
  reverb: Record<SoundName, number>;
  customTunings: Record<string, number[]>;
  challengeScores: ChallengeScore[];
  progressionMistakes: Record<string, number>;
  progressionMistakeTakes?: Record<string, string>;
  /** Interval-challenge misses, IntervalMisses-encoded (same rows as Android's DataStore). */
  intervalMisses?: string;
  /** Wrong progression bars (TroubleDrill-encoded, same rows as Android's DataStore). */
  barConfusions?: string;
  /** Last ear-training settings (EarTrainingState.exportSettings "key=value" lines). */
  earSettings?: string;
  /** Saved session: every SessionPart (last screen + per-screen choices), Kv.encodeParts. */
  appSession?: string;
  drumPatterns: Record<string, string>;
  drumBlocks: Record<string, string>;
  drumTrackPresets: Record<string, string>;
  drumVolumes: Record<string, number>;
  chordSlots?: string[];
  /** Layout version of this blob (persist.ts SCHEMA_VERSION); absent before E1. */
  schemaVersion?: number;
}

/** Quiet time after the last change before the state is written (E2). */
const SAVE_DEBOUNCE_MS = 300;

/** One stored challengeScores row, or null when it is not one this build can read. */
function decodeChallengeScore(x: unknown): ChallengeScore | null {
  if (!isRecord(x)) return null;
  const { score, total, durationMs, dateMillis, kind } = x;
  if (typeof score !== "number" || typeof total !== "number" ||
      typeof durationMs !== "number" || typeof dateMillis !== "number") return null;
  if (kind !== undefined && typeof kind !== "string") return null;
  return kind === undefined ? { score, total, durationMs, dateMillis } : { score, total, durationMs, dateMillis, kind };
}

export class AppState {
  instrument = Instrument.Guitar;
  tuningName = "Standard";
  liveTuning: Tuning = Tunings.standard;
  isEditedTuning = false;

  chordInput = "Cmaj7";
  scaleRoot = "A";
  scaleType = "minor pentatonic";

  labelMode = LabelMode.Intervals;
  selectedPosition: FretPosition | null = null;
  leftHanded = false;
  /** Settings' "Look & tabs" fold. Persisted rather than held in the UI layer so
   *  it survives the sheet being dismissed/reopened and page reloads, mirroring
   *  Android's AppState.appearanceExpanded. */
  appearanceExpanded = false;
  /** Settings > Look & tabs > "Haptics" (default on) and "Reduce motion" (default off),
   *  GUI_DESIGN.md §5; pushed to fx.ts on every load / change. Android twin:
   *  AppState.hapticsEnabled / reduceMotion. */
  haptics = true;
  reduceMotion = false;
  /** UI theme; dark is the original look. Dead now that `themeMode` drives the
   *  UI (Settings' Theme segmented) — kept only as the migration fallback's
   *  source (see `load()`), mirroring Android's AppState.darkTheme. */
  darkTheme = true;
  /** UI theme mode (Settings' Personalize section): Dark/Light/Auto. "Auto"
   *  resolves against `prefers-color-scheme` in ui.ts's render(). Fresh
   *  installs default to Light (v2.1.0); a never-configured profile falls
   *  back through the `darkTheme` migration in `load()`, so existing users
   *  keep whatever they already had. */
  themeMode: ThemeMode = "Light";
  /** ACT accent (Personalize / Settings). "coral" is the default. */
  accent: AccentName = "coral";
  /** User-configurable tab set + order (Settings' "Tabs & order" editor); the
   *  fixed 5th nav item ("More") isn't part of this list. */
  tabOrder: TabDestName[] = [...DEFAULT_TAB_ORDER];

  displayMode = DisplayMode.None;
  currentSheet: Sheet | null = Sheet.SambaLooper;   // web opens on the drum loop (Android opens on ear training)
  lastSheet: Sheet | null = null;
  chordView = ChordScaleView.AllNotes;
  scaleView = ChordScaleView.AllNotes;
  chordPositionIndex = 0;
  scalePositionIndex = 0;

  pickedPositions = new Set<string>(); // fpKey strings
  mutedStrings = new Set<number>();
  /** Play-mode quick-chord slots (chord symbols), applied via applyChordSlot. Persisted. */
  chordSlots: string[] = [...DEFAULT_CHORD_SLOTS];
  /** Index of the slot whose grip is currently on the board (highlights its chip);
   *  −1 once the grip is hand-edited or cleared. */
  activeChordSlot = -1;

  voicingStyle = VoicingStyle.Standard;

  a4Hz = 440;
  ringSustainMs = 1500;

  // Melodic-instrument volume, PER INSTRUMENT (guitar and cavaquinho are voiced and mixed
  // differently, so one shared level would just need re-adjusting on every switch). Balances
  // the played instrument against the drum machine, which has its own per-voice volumes.
  guitarVolumePct = 100;
  cavaquinhoVolumePct = 100;
  strumMs = 30;
  tapOnTouchDown = true;

  /** Selected guitar sound; "Synth" plays through the plucked-string synth,
   *  the rest through a fetched sampled bank (see `setSound`). */
  sound: SoundName = "Synth";
  /** Per-sound runtime EQ (bass/mid/treble dB), applied to the modern chain's
   *  biquad EQ whenever the matching sound is active. */
  eq: Record<SoundName, EqSettings> = defaultEq();
  /** Per-sound reverb send (0..1), applied to the modern chain when the sound is active. */
  reverb: Record<SoundName, number> = defaultReverb();
  /** True while a sampled bank fetch triggered by `setSound` is in flight. */
  soundLoading = false;
  /** Sampled banks already fetched this session, keyed by lowercase id. */
  private bankCache = new Map<string, SampleBank>();

  customTunings = new Map<string, Tuning>();
  challengeScores: ChallengeScore[] = [];
  /** Progression mistake-drill counts: progressionKey → number of times missed. */
  progressionMistakes: Record<string, number> = {};
  /** progressionKey → encoded MissedTake of the rendition last missed: the key it was
   *  played in and the exact pitches per bar, so the drill can replay it verbatim.
   *  Kept beside the counts (not folded into them) so old saves need no migration and a
   *  missing take just means "the drill regenerates a voicing", as it did before. */
  progressionMistakeTakes: Record<string, string> = {};
  /** Saved interval-challenge misses (exact renditions), oldest first. */
  intervalMisses: IntervalMiss[] = [];
  /** Saved wrong progression bars — the trouble drill's evidence, oldest first. */
  barConfusions: BarConfusion[] = [];
  /** Last ear-training settings, restored on launch (EarTrainingState.importSettings). */
  earSettings = "";
  /** Saved session (session.ts): every screen's choices + the last screen; "" when none. */
  appSession = "";
  /** The screen Settings was opened from: Settings is a detour, so the session saves
   *  the screen behind it (Android: lastSheet while on Options). */
  private sheetBeforeOptions: Sheet | null = null;
  /** Saved drum beats: name → encoded PercussionPattern string (insertion order). */
  drumPatterns = new Map<string, string>();
  /** Saved drum BLOCKS (phrase sequences), name -> DrumBlock.encode(). */
  drumBlocks = new Map<string, string>();
  /** USER-DEFINED phrases (custom track presets), label -> encodePresetTrack(). */
  drumTrackPresets = new Map<string, string>();
  /** Drum mixer volumes: "<instId>" (global) or "<instId>:<voice>" → 0..1. */
  drumVolumes = new Map<string, number>();

  private listeners = new Set<() => void>();

  constructor(public readonly audio: WebAudioEngine) {
    this.load();
    this.listenToPage();
    this.pushInstrumentVolume();   // restore the persisted level for the loaded instrument
    // Cavaquinho opens on the G-major chord (by position, intervals); the display
    // state isn't persisted, so this seeds the default each launch for cavaquinho.
    if (this.instrument === Instrument.Cavaquinho) this.applyCavaquinhoFretboardDefaults();
    if (this.sound !== "Synth") {
      this.applySound(this.sound);
    } else {
      const e = this.eq.Synth;
      this.audio.setEq(e.bass, e.mid, e.treble);
      this.audio.setReverbSend(this.reverb.Synth);
    }
  }

  // ---------- reactivity ----------

  subscribe(fn: () => void): () => void {
    this.listeners.add(fn);
    return () => this.listeners.delete(fn);
  }

  private notify(): void {
    for (const fn of this.listeners) fn();
  }

  // ---------- persistence ----------

  /** Coalesces saves (E2): a slider drag used to serialize the whole state per tick. */
  private readonly saver = new DebouncedSaver(() => this.writeStorage(), SAVE_DEBOUNCE_MS);
  /** Entries of map-valued fields this build could not decode, RAW, per field; written
   *  back unchanged so a codec regression or an older build never deletes them (E6). */
  private keptEntries: Record<string, Record<string, unknown>> = {};
  /** challengeScores rows this build could not decode, kept raw the same way. */
  private keptScoreRows: unknown[] = [];
  /** Stored fields this build does not know (a newer version's); kept on save. */
  private extraFields: StoredBlob = {};
  /** True when the last localStorage write failed (quota exceeded, private mode). */
  saveFailed = false;

  private load(): void {
    let raw: string | null = null;
    try { raw = localStorage.getItem(LS_KEY); } catch { return; }
    if (!raw) return;
    if (!this.applyStored(raw, false)) {
      // Something could not be read and will be lost on the next save: keep the
      // untouched original beside the live key BEFORE any save can run (E1).
      safeSetItem(localStorage, backupKey(LS_KEY), raw);
    }
  }

  /** Flush on page hide, and follow saves made by other tabs. */
  // ---------- transports (D3) ----------

  /** Stop functions of every transport (loopers, metronome, blocks, rhythm, chord loop,
   *  ear-training loops, cavaquinho progression, CAGED), registered by ui.ts which owns
   *  those states. Android twin: AppState.stopAllTransports(). */
  private readonly transports: { readonly playing: () => boolean; readonly stop: () => void }[] = [];

  registerTransport(playing: () => boolean, stop: () => void): void {
    this.transports.push({ playing, stop });
  }

  /** True while any registered transport plays. */
  anyTransportPlaying(): boolean {
    return this.transports.some((t) => t.playing());
  }

  /** Stop everything that plays (only those that do: an idle screen keeps its display).
   *  Each state's stop() notifies its own UI, so every play button shows stopped.
   *  No background play: see AudioSessionPolicy. */
  stopAllTransports(): void {
    let stopped = false;
    for (const t of this.transports) {
      if (t.playing()) { t.stop(); stopped = true; }
    }
    if (stopped) this.notify();
  }

  private listenToPage(): void {
    if (typeof window === "undefined") return;
    window.addEventListener("pagehide", () => this.saver.flush());
    document.addEventListener("visibilitychange", () => {
      if (document.visibilityState === "hidden") this.saver.flush();
      const ev = AudioSessionPolicy.eventForVisibility(document.visibilityState !== "hidden");
      if (AudioSessionPolicy.stopsTransports(ev)) this.stopAllTransports();
    });
    // iOS Safari moves the context to "interrupted" after a call / screen lock; any
    // non-running state would leave the sequencers "playing" into silence.
    this.audio.onStateChange((st) => {
      if (AudioSessionPolicy.stopsTransports(AudioSessionPolicy.eventForContextState(st))) this.stopAllTransports();
    });
    window.addEventListener("storage", (e) => this.onStorage(e));
  }

  /** Another tab saved (E3): take its state, rather than overwrite it with ours on our
   *  next save (whole-blob last-writer-wins). A change of ours still waiting in the
   *  debounce is dropped in favour of theirs. Per-tab session fields (screen, ear
   *  settings) stay this tab's own, so two open tabs cannot ping-pong saves. */
  private onStorage(e: StorageEvent): void {
    if (e.key !== LS_KEY || e.newValue === null || e.storageArea !== localStorage) return;
    this.saver.cancel();
    this.applyStored(e.newValue, true);
    this.pushInstrumentVolume();
    this.applySound(this.sound);
    this.notify();
  }

  /** Apply a stored blob field by field (E1): each field under its own guard, map
   *  fields entry by entry (E6). Returns false when a field could not be read at all. */
  private applyStored(raw: string, fromOtherTab: boolean): boolean {
    const p = parseBlob(raw);
    if (p === null) return false;
    const kept: Record<string, Record<string, unknown>> = {};
    let keptRows: unknown[] = [];
    const num = (set: (n: number) => void) => (v: unknown): void => { if (typeof v === "number" && Number.isFinite(v)) set(v); };
    const bool = (set: (b: boolean) => void) => (v: unknown): void => { if (typeof v === "boolean") set(v); };
    const strMap = (field: string, set: (m: Map<string, string>) => void) => (v: unknown): void => {
      const m = new Map<string, string>();
      kept[field] = decodeEntries<string>(v, (x) => (typeof x === "string" ? x : null), (k, s) => { m.set(k, s); });
      set(m);
    };
    const appliers: Record<string, (v: unknown) => void> = {
      instrument: (v) => { if (typeof v === "string" && v in InstrumentInfo) this.instrument = v as Instrument; },
      labelMode: (v) => { if (typeof v === "string" && v in LabelMode) this.labelMode = v as LabelMode; },
      leftHanded: bool((b) => { this.leftHanded = b; }),
      appearanceExpanded: bool((b) => { this.appearanceExpanded = b; }),
      haptics: bool((b) => { this.haptics = b; }),
      reduceMotion: bool((b) => { this.reduceMotion = b; }),
      darkTheme: bool((b) => { this.darkTheme = b; }),
      // themeMode migration: prefer the new field; a profile that predates it falls back
      // to the old boolean below (mirrors Android's theme_mode/dark_theme fallback).
      themeMode: (v) => { if (isThemeMode(v)) this.themeMode = v; },
      accent: (v) => { if (typeof v === "string" && (ALL_ACCENTS as readonly string[]).includes(v)) this.accent = v as AccentName; },
      tabOrder: (v) => {
        if (!Array.isArray(v)) return;
        const valid = (v as unknown[]).filter(isTabDestName);
        if (valid.length === 4 && new Set(valid).size === 4) this.tabOrder = valid;
      },
      voicingShell: bool((b) => { this.voicingStyle = b ? VoicingStyle.Shell : VoicingStyle.Standard; }),
      a4Hz: num((n) => { this.a4Hz = n; }),
      ringSustainMs: num((n) => { this.ringSustainMs = n; }),
      guitarVolumePct: num((n) => { this.guitarVolumePct = n; }),
      cavaquinhoVolumePct: num((n) => { this.cavaquinhoVolumePct = n; }),
      strumMs: num((n) => { this.strumMs = n; }),
      tapOnTouchDown: bool((b) => { this.tapOnTouchDown = b; }),
      sound: (v) => { if (v === "Synth" || v === "Acoustic" || v === "Nylon" || v === "Electric") this.sound = v; },
      eq: (v) => {
        if (!isRecord(v)) throw new Error("eq");
        for (const key of Object.keys(this.eq) as SoundName[]) {
          const e = v[key];
          if (!isRecord(e)) continue;
          const { bass, mid, treble } = e;
          if (typeof bass === "number" && typeof mid === "number" && typeof treble === "number") {
            this.eq[key] = { bass, mid, treble };
          }
        }
      },
      reverb: (v) => {
        if (!isRecord(v)) throw new Error("reverb");
        for (const key of Object.keys(this.reverb) as SoundName[]) {
          const r = v[key];
          if (typeof r === "number") this.reverb[key] = Math.max(0, Math.min(1, r));
        }
      },
      customTunings: (v) => {
        const m = new Map<string, Tuning>();
        kept.customTunings = decodeEntries<Tuning>(v, (x) =>
          Array.isArray(x) && x.length > 0 && (x as unknown[]).every((n) => typeof n === "number" && Number.isInteger(n))
            ? { openStrings: (x as number[]).map((n) => note(n)) }
            : null,
        (k, t) => { m.set(k, t); });
        this.customTunings = m;
      },
      challengeScores: (v) => {
        const r = decodeRows<ChallengeScore>(v, decodeChallengeScore);
        this.challengeScores = r.rows;
        keptRows = r.kept;
      },
      progressionMistakes: (v) => {
        const m: Record<string, number> = {};
        kept.progressionMistakes = decodeEntries<number>(v, (x) => (typeof x === "number" ? x : null), (k, n) => { if (n > 0) m[k] = n; });
        this.progressionMistakes = m;
      },
      progressionMistakeTakes: (v) => {
        const m: Record<string, string> = {};
        kept.progressionMistakeTakes = decodeEntries<string>(v, (x) => (typeof x === "string" ? x : null), (k, s) => { if (s) m[k] = s; });
        this.progressionMistakeTakes = m;
      },
      intervalMisses: (v) => { if (typeof v === "string") this.intervalMisses = decodeIntervalMisses(v); },
      barConfusions: (v) => { if (typeof v === "string") this.barConfusions = decodeBarConfusions(v); },
      earSettings: (v) => { if (!fromOtherTab && typeof v === "string") this.earSettings = v; },
      appSession: (v) => { if (!fromOtherTab && typeof v === "string") this.appSession = v; },
      drumPatterns: strMap("drumPatterns", (m) => { this.drumPatterns = m; }),
      drumBlocks: strMap("drumBlocks", (m) => { this.drumBlocks = m; }),
      drumTrackPresets: strMap("drumTrackPresets", (m) => { this.drumTrackPresets = m; }),
      drumVolumes: (v) => {
        const m = new Map<string, number>();
        kept.drumVolumes = decodeEntries<number>(v, (x) => (typeof x === "number" && Number.isFinite(x) ? x : null),
          (k, n) => { m.set(k, Math.min(Math.max(n, 0), 1)); });
        this.drumVolumes = m;
      },
      chordSlots: (v) => {
        if (Array.isArray(v) && v.length === DEFAULT_CHORD_SLOTS.length &&
            (v as unknown[]).every((s) => typeof s === "string" && parseChord(s) !== null)) {
          this.chordSlots = (v as string[]).slice();
        }
      },
      tuningName: () => { /* resolved below, after instrument and customTunings */ },
      schemaVersion: () => { /* informational: fields are read by shape, not by version */ },
    };
    const failed = applyFields(p, appliers);
    setFeedbackPrefs(this.haptics, this.reduceMotion);
    try {
      if (!isThemeMode(p.themeMode) && typeof p.darkTheme === "boolean") this.themeMode = p.darkTheme ? "Dark" : "Light";
    } catch { failed.push("themeMode"); }
    try {
      // Resolve the saved tuning name against presets + customs for the current
      // instrument; another tab's save does not throw away a tuning being edited here.
      if (!(fromOtherTab && this.isEditedTuning)) {
        const name = typeof p.tuningName === "string" ? p.tuningName : Tunings.defaultNameFor(this.instrument);
        this.tuningName = name;
        this.liveTuning = Tunings.allPresets.get(name) ?? this.customTunings.get(name) ?? Tunings.defaultFor(this.instrument);
      }
    } catch { failed.push("tuningName"); }
    this.keptEntries = kept;
    this.keptScoreRows = keptRows;
    this.extraFields = unknownFields(p, new Set(Object.keys(appliers)));
    return failed.length === 0;
  }

  /** Mark the state dirty: it is written SAVE_DEBOUNCE_MS after the last change (E2). */
  private save(): void {
    this.saver.schedule();
  }

  /** Write now, including any change still waiting in the debounce. */
  private saveNow(): void {
    this.saver.schedule();
    this.saver.flush();
  }

  private writeStorage(): void {
    let json: string;
    try { json = JSON.stringify(this.toBlob()); } catch { this.saveFailed = true; return; }
    this.saveFailed = !safeSetItem(localStorage, LS_KEY, json);
  }

  // ---------- Settings → Data → Export / Import (review E7) ----------
  // Format, entry rules, summary and merges: ../theory/userData.ts (Kotlin twin
  // UserDataBundle.kt). This is only the mapping to and from this state's fields.

  /** Every piece of user data as one chorect-user-data JSON file. Entries this build
   *  could not decode (kept raw, E6) are exported raw, never lost. */
  exportUserData(): string {
    const d = emptyUserData();
    d.exportedAt = new Date().toISOString();
    d.app = `web ${APP_VERSION}`;
    d.settings = {
      instrument: this.instrument,
      tuning: this.tuningName,
      labelMode: this.labelMode,
      leftHanded: this.leftHanded,
      themeMode: this.themeMode.toLowerCase(),
      haptics: this.haptics,
      reduceMotion: this.reduceMotion,
      accent: this.accent,
      tabOrder: [...this.tabOrder],
      voicingShell: this.voicingStyle === VoicingStyle.Shell,
      a4Hz: this.a4Hz,
      ringSustainMs: this.ringSustainMs,
      strumMs: this.strumMs,
      tapOnTouchDown: this.tapOnTouchDown,
      guitarVolumePct: this.guitarVolumePct,
      cavaquinhoVolumePct: this.cavaquinhoVolumePct,
      sound: this.sound,
      eq: { ...this.eq },
      reverb: { ...this.reverb },
      chordSlots: [...this.chordSlots],
    };
    for (const [name, t] of this.customTunings) d.customTunings[name] = t.openStrings.map((n) => n.midi);
    d.savedBeats = Object.fromEntries(this.drumPatterns);
    d.drumBlocks = Object.fromEntries(this.drumBlocks);
    d.userPhrases = Object.fromEntries(this.drumTrackPresets);
    d.drumVolumes = Object.fromEntries(this.drumVolumes);
    d.challengeScores = this.challengeScores.map((s) => ({
      score: s.score, total: s.total, durationMs: s.durationMs, dateMillis: s.dateMillis, kind: s.kind ?? "progression",
    }));
    d.keptScores = [...this.keptScoreRows];
    d.progressionMistakes = { ...this.progressionMistakes };
    d.progressionMistakeTakes = { ...this.progressionMistakeTakes };
    d.intervalMisses = encodeIntervalMisses(this.intervalMisses);
    // Stored field -> file section, for the raw entries this build could not decode.
    const sectionOf: Record<string, string> = {
      customTunings: "customTunings", drumPatterns: "savedBeats", drumBlocks: "drumBlocks",
      drumTrackPresets: "userPhrases", drumVolumes: "drumVolumes",
      progressionMistakes: "progressionMistakes", progressionMistakeTakes: "progressionMistakeTakes",
    };
    for (const field of Object.keys(this.keptEntries)) {
      const section = sectionOf[field];
      const kept = this.keptEntries[field];
      if (section !== undefined && Object.keys(kept).length > 0) d.kept[section] = { ...kept };
    }
    return encodeUserData(d);
  }

  /** MERGE a data file into the state: entries are added, or overwrite the entry of the
   *  same name; nothing absent from the file is removed. Scores and interval misses are
   *  merged; settings in the file overwrite the current ones (applied live). */
  importUserData(text: string): { ok: boolean; message: string } {
    const r = decodeUserData(text);
    if (!r.ok) return { ok: false, message: r.message };
    const d = r.data;
    const blob = this.toBlob();
    const rec = (field: string): Record<string, unknown> => {
      const v = blob[field];
      const out: Record<string, unknown> = isRecord(v) ? { ...v } : {};
      blob[field] = out;
      return out;
    };
    const tunings = rec("customTunings");
    for (const name of Object.keys(d.customTunings)) tunings[name] = [...d.customTunings[name]];
    Object.assign(rec("drumPatterns"), d.savedBeats);
    Object.assign(rec("drumBlocks"), d.drumBlocks);
    Object.assign(rec("drumTrackPresets"), d.userPhrases);
    const vols = rec("drumVolumes");
    for (const k of Object.keys(d.drumVolumes)) vols[k] = Math.min(Math.max(d.drumVolumes[k], 0), 1);
    if (d.challengeScores.length > 0) {
      const current: ScoreRow[] = this.challengeScores.map((s) => ({
        score: s.score, total: s.total, durationMs: s.durationMs, dateMillis: s.dateMillis, kind: s.kind ?? "progression",
      }));
      blob.challengeScores = [...mergeScores(current, d.challengeScores), ...this.keptScoreRows];
    }
    Object.assign(rec("progressionMistakes"), d.progressionMistakes);
    Object.assign(rec("progressionMistakeTakes"), d.progressionMistakeTakes);
    if (d.intervalMisses !== "") {
      blob.intervalMisses = mergeIntervalMisses(encodeIntervalMisses(this.intervalMisses), d.intervalMisses);
    }
    this.importSettings(blob, d.settings);
    // A tuning being edited survives, unless the file picks a tuning or instrument.
    const keepEdit = !("tuning" in d.settings) && !("instrument" in d.settings);
    this.saver.cancel();
    this.applyStored(JSON.stringify(blob), keepEdit);
    if (!keepEdit) this.isEditedTuning = false;
    this.saveNow();
    this.pushInstrumentVolume();
    this.applySound(this.sound);
    this.notify();
    return { ok: true, message: userDataSummary(d) };
  }

  /** The canonical settings of a data file, written over the stored-blob fields. Values
   *  are validated by applyStored's appliers; numbers are clamped like Android's setters. */
  private importSettings(blob: StoredBlob, s: Readonly<Record<string, unknown>>): void {
    const num = (k: string): number | null => (typeof s[k] === "number" && Number.isFinite(s[k]) ? (s[k] as number) : null);
    const clampTo = (k: string, field: string, lo: number, hi: number, round: boolean): void => {
      const n = num(k);
      if (n !== null) blob[field] = Math.min(Math.max(round ? Math.trunc(n) : n, lo), hi);
    };
    const copy = (k: string, field: string): void => { if (s[k] !== undefined && s[k] !== null) blob[field] = s[k]; };
    copy("instrument", "instrument");
    if (typeof s.tuning === "string" && s.tuning.trim() !== "") blob.tuningName = s.tuning;
    copy("labelMode", "labelMode");
    copy("leftHanded", "leftHanded");
    if (typeof s.themeMode === "string") {
      const t = s.themeMode.toLowerCase();
      const mode = ALL_THEME_MODES.find((m) => m.toLowerCase() === t);
      if (mode !== undefined) blob.themeMode = mode;
    }
    if (typeof s.accent === "string") blob.accent = s.accent.toLowerCase();
    copy("haptics", "haptics");
    copy("reduceMotion", "reduceMotion");
    copy("tabOrder", "tabOrder");
    copy("voicingShell", "voicingShell");
    clampTo("a4Hz", "a4Hz", 435, 445, false);
    clampTo("ringSustainMs", "ringSustainMs", 200, 5000, true);
    clampTo("strumMs", "strumMs", 0, 150, true);
    copy("tapOnTouchDown", "tapOnTouchDown");
    clampTo("guitarVolumePct", "guitarVolumePct", 0, 100, true);
    clampTo("cavaquinhoVolumePct", "cavaquinhoVolumePct", 0, 100, true);
    copy("sound", "sound");
    for (const field of ["eq", "reverb"]) {
      const incoming = s[field];
      if (!isRecord(incoming)) continue;
      const cur = blob[field];
      blob[field] = { ...(isRecord(cur) ? cur : {}), ...incoming };
    }
    copy("chordSlots", "chordSlots");
  }

  /** The whole persisted blob, as written to localStorage. */
  private toBlob(): StoredBlob {
    const customTunings: Record<string, number[]> = {};
    for (const [name, t] of this.customTunings) customTunings[name] = t.openStrings.map((n) => n.midi);
    const p: Persisted = {
      instrument: this.instrument,
      tuningName: this.tuningName,
      labelMode: this.labelMode,
      leftHanded: this.leftHanded,
      appearanceExpanded: this.appearanceExpanded,
      haptics: this.haptics,
      reduceMotion: this.reduceMotion,
      darkTheme: this.darkTheme,
      themeMode: this.themeMode,
      accent: this.accent,
      tabOrder: this.tabOrder,
      voicingShell: this.voicingStyle === VoicingStyle.Shell,
      a4Hz: this.a4Hz,
      ringSustainMs: this.ringSustainMs,
      strumMs: this.strumMs,
      tapOnTouchDown: this.tapOnTouchDown,
      guitarVolumePct: this.guitarVolumePct,
      cavaquinhoVolumePct: this.cavaquinhoVolumePct,
      sound: this.sound,
      eq: this.eq,
      reverb: this.reverb,
      customTunings,
      challengeScores: this.challengeScores,
      progressionMistakes: this.progressionMistakes,
      progressionMistakeTakes: this.progressionMistakeTakes,
      intervalMisses: encodeIntervalMisses(this.intervalMisses),
      barConfusions: encodeBarConfusions(this.barConfusions),
      earSettings: this.earSettings,
      appSession: this.appSession,
      drumPatterns: Object.fromEntries(this.drumPatterns),
      drumBlocks: Object.fromEntries(this.drumBlocks),
      drumTrackPresets: Object.fromEntries(this.drumTrackPresets),
      drumVolumes: Object.fromEntries(this.drumVolumes),
      chordSlots: this.chordSlots,
      schemaVersion: SCHEMA_VERSION,
    };
    const out: StoredBlob = { ...this.extraFields, ...p };
    for (const field of Object.keys(this.keptEntries)) {
      const cur = out[field];
      if (isRecord(cur)) out[field] = withKept(cur, this.keptEntries[field]);
    }
    if (this.keptScoreRows.length > 0) out.challengeScores = [...this.challengeScores, ...this.keptScoreRows];
    return out;
  }

  /** Record a finished challenge result (best first, keep top 10 PER KIND). */
  recordChallengeScore(score: number, total: number, durationMs: number, kind = "progression"): void {
    this.commit(() => {
      const all = [...this.challengeScores, { score, total, durationMs, dateMillis: Date.now(), kind }];
      const byKind = new Map<string, ChallengeScore[]>();
      for (const s of all) {
        const k = s.kind ?? "progression";
        if (!byKind.has(k)) byKind.set(k, []);
        byKind.get(k)!.push(s);
      }
      this.challengeScores = [...byKind.values()].flatMap((rows) => rows.sort(CHALLENGE_SCORE_ORDER).slice(0, 10));
    });
  }

  /** Delete every recorded challenge result (undoable). */
  clearChallengeScores(): void {
    this.commit(() => { this.challengeScores = []; });
  }

  /** Delete one recorded result by identity, or every result of one kind (undoable). */
  deleteChallengeScore(entry: ChallengeScore): void {
    this.commit(() => { this.challengeScores = this.challengeScores.filter((s) => s !== entry); });
  }
  clearChallengeScoresOfKind(kind: string): void {
    this.commit(() => { this.challengeScores = this.challengeScores.filter((s) => (s.kind ?? "progression") !== kind); });
  }

  /** Remember the ear-training settings. Saves only on a real change and never re-renders
   *  (ui.ts calls this from inside render). */
  setEarSettings(raw: string): void {
    if (raw === this.earSettings) return;
    this.earSettings = raw;
    this.save();
  }

  // ---------- Saved session: last screen + every screen's choices (session.ts) ----------

  /** Remember the session blob. Saves only on a real change and never re-renders
   *  (ui.ts calls this from a debounced timer after renders). */
  setAppSession(raw: string): void {
    if (raw === this.appSession) return;
    this.appSession = raw;
    // Written at once, not debounced: ui.ts already debounces it, and calls this from
    // its own pagehide flush, which runs AFTER this state's pagehide flush.
    this.saveNow();
  }

  /** Settings → Data → "Reset saved state": forget the saved blob and the older
   *  separately-saved ear settings (ui.ts re-imports every part's defaults). */
  clearSavedSession(): void {
    this.appSession = "";
    this.earSettings = "";
    this.saveNow();
  }

  /** The "app" part: the screen you were on + Fretboard and progression-loop choices. */
  exportAppSession(loop: LoopState): string {
    // Settings is a detour, not a place to land: save the screen behind it.
    const sheet = this.currentSheet === Sheet.Options ? this.sheetBeforeOptions : this.currentSheet;
    return Kv.encode({
      sheet: sheet ?? "",
      chord: this.chordInput, scaleRoot: this.scaleRoot, scaleType: this.scaleType,
      display: this.displayMode,
      chordView: this.chordView, scaleView: this.scaleView,
      chordPos: `${this.chordPositionIndex}`, scalePos: `${this.scalePositionIndex}`,
      loopBpm: `${loop.bpm}`, slots: `${loop.slotsPerBar}`, loop: encodeLoop(loop.progression),
      buildKey: `${loop.buildKey}`, buildMode: loop.buildMode, buildLevel: loop.buildLevel,
    });
  }

  /** Restore the "app" part. Validates every value; never throws on bad input. Does not
   *  notify (ui.ts renders after restoring all parts). */
  importAppSession(raw: string, loop: LoopState): void {
    const m = Kv.decode(raw);
    const sheet = m.get("sheet");
    if (sheet !== undefined) {
      if (sheet === "") this.currentSheet = null;
      else {
        const s = Kv.oneOf(sheet, Object.values(Sheet) as Sheet[]);
        if (s !== null && s !== Sheet.Options) { this.currentSheet = s; this.lastSheet = s; }
      }
    }
    const chord = m.get("chord");
    if (chord !== undefined) this.chordInput = chord;
    const scaleRoot = m.get("scaleRoot");
    if (scaleRoot !== undefined) this.scaleRoot = scaleRoot;
    const scaleType = m.get("scaleType");
    if (scaleType !== undefined) this.scaleType = scaleType;
    const display = Kv.oneOf(m.get("display"), Object.values(DisplayMode) as DisplayMode[]);
    if (display !== null) this.displayMode = display;
    const views = Object.values(ChordScaleView) as ChordScaleView[];
    const chordView = Kv.oneOf(m.get("chordView"), views);
    if (chordView !== null) this.chordView = chordView;
    const scaleView = Kv.oneOf(m.get("scaleView"), views);
    if (scaleView !== null) this.scaleView = scaleView;
    const chordPos = Kv.int(m.get("chordPos"));
    if (chordPos !== null && chordPos >= 0) this.chordPositionIndex = chordPos;
    const scalePos = Kv.int(m.get("scalePos"));
    if (scalePos !== null && scalePos >= 0) this.scalePositionIndex = scalePos;

    if (loop.isLooping) loop.stopLoop();
    const loopBpm = Kv.int(m.get("loopBpm"));
    if (loopBpm !== null) loop.bpm = Math.min(Math.max(loopBpm, 10), 300);
    const slots = Kv.int(m.get("slots"));
    const loopRaw = m.get("loop");
    const prog = loopRaw !== undefined ? decodeLoop(loopRaw) : null;
    if (prog) {
      loop.progression = prog;
      loop.slotsPerBar = Math.min(Math.max(prog[0].length, 1), 4);
      loop.currentBar = 0;
      loop.currentSlot = 0;
      loop.buildCursor = 0;
      loop.editingSlot = null;
      loop.normalized = false;
    } else if (slots !== null) {
      loop.setSlotsPerBar(slots);
    }
    const buildKey = Kv.int(m.get("buildKey"));
    if (buildKey !== null && buildKey >= 0 && buildKey <= 11) loop.buildKey = buildKey;
    const buildMode = Kv.oneOf(m.get("buildMode"), Object.values(TrainingMode) as TrainingMode[]);
    if (buildMode !== null) loop.buildMode = buildMode;
    const buildLevel = Kv.oneOf(m.get("buildLevel"), Object.values(ChordTypeLevel) as ChordTypeLevel[]);
    if (buildLevel !== null) loop.buildLevel = buildLevel;
  }

  /** Save one interval-challenge miss (only the newest INTERVAL_MISSES_MAX_KEPT are kept). */
  recordIntervalMiss(m: IntervalMiss): void {
    this.commit(() => { this.intervalMisses = appendIntervalMiss(this.intervalMisses, m); });
  }
  clearIntervalMisses(): void {
    this.commit(() => { this.intervalMisses = []; });
  }

  /** Save the wrong bars of one missed question (only the newest TROUBLE_MAX_KEPT are kept). */
  recordBarConfusions(list: BarConfusion[]): void {
    this.commit(() => { for (const c of list) this.barConfusions = appendBarConfusion(this.barConfusions, c); });
  }
  clearBarConfusions(): void {
    this.commit(() => { this.barConfusions = []; });
  }

  /** Increment the mistake count for a progression (its progressionKey). */
  recordProgressionMistake(key: string): void {
    this.commit(() => { this.progressionMistakes = { ...this.progressionMistakes, [key]: (this.progressionMistakes[key] ?? 0) + 1 }; });
  }
  /** Store (replacing) the rendition last missed for a progression. The newest miss
   *  wins: it is the take that just fooled the ear, so it is the one worth drilling. */
  setProgressionMistakeTake(key: string, encoded: string): void {
    this.commit(() => { this.progressionMistakeTakes = { ...this.progressionMistakeTakes, [key]: encoded }; });
  }
  /** Drop one progression from the drill list (resets its count, and its saved take —
   *  an untracked progression has nothing left to replay). */
  clearProgressionMistake(key: string): void {
    this.commit(() => {
      const m = { ...this.progressionMistakes }; delete m[key]; this.progressionMistakes = m;
      const t = { ...this.progressionMistakeTakes }; delete t[key]; this.progressionMistakeTakes = t;
    });
  }
  /** Reset every progression mistake count (and every saved take). */
  clearProgressionMistakes(): void {
    this.commit(() => { this.progressionMistakes = {}; this.progressionMistakeTakes = {}; });
  }

  saveDrumTrackPreset(name: string, encoded: string): void {
    this.commit(() => { this.drumTrackPresets.set(name, encoded); });
  }
  deleteDrumTrackPreset(name: string): void {
    this.commit(() => { this.drumTrackPresets.delete(name); });
  }
  saveDrumBlock(name: string, encoded: string): void {
    this.commit(() => { this.drumBlocks.set(name, encoded); });
  }
  deleteDrumBlock(name: string): void {
    this.commit(() => { this.drumBlocks.delete(name); });
  }
  saveDrumPattern(name: string, encoded: string): void {
    this.commit(() => { this.drumPatterns.set(name, encoded); });
  }
  deleteDrumPattern(name: string): void {
    this.commit(() => { this.drumPatterns.delete(name); });
  }

  /** Persist one drum mixer volume entry (global or per-voice). */
  setDrumVolume(key: string, value: number): void {
    this.commit(() => { this.drumVolumes.set(key, Math.min(Math.max(value, 0), 1)); });
  }

  /** Mutate + re-render + persist in one shot. The UI updates first, and always: a
   *  failing save (quota, private mode) used to throw before notify() ran (E2). The
   *  save itself is debounced, so a slider drag writes once, after it settles. */
  private commit(mutate: () => void): void {
    mutate();
    try {
      this.notify();
    } finally {
      this.save();
    }
  }

  // ---------- timbre ----------

  private get timbre(): Timbre {
    return this.instrument === Instrument.Guitar ? Timbres.Guitar : Timbres.Cavaquinho;
  }

  // ---------- instrument / tuning ----------

  setInstrument(value: Instrument): void {
    if (this.instrument === value) return;
    this.commit(() => {
      this.instrument = value;
      this.tuningName = Tunings.defaultNameFor(value);
      this.liveTuning = Tunings.defaultFor(value);
      this.isEditedTuning = false;
      this.chordPositionIndex = 0;
      if (value === Instrument.Cavaquinho) this.applyCavaquinhoFretboardDefaults();
      else this.displayMode = DisplayMode.None;   // guitar opens with an empty board
    });
    this.pushInstrumentVolume();   // each instrument carries its own level
  }

  /** Cavaquinho opens the fretboard on the G-major chord, shown by position with
   *  interval labels, rather than the empty board the guitar uses. */
  applyCavaquinhoFretboardDefaults(): void {
    this.chordInput = "G";
    this.displayMode = DisplayMode.Chord;
    this.chordView = ChordScaleView.Positions;
    this.labelMode = LabelMode.Intervals;
    this.chordPositionIndex = 0;
  }

  selectTuning(name: string, tuning: Tuning): void {
    this.commit(() => {
      this.tuningName = name;
      this.liveTuning = tuning;
      this.isEditedTuning = false;
      this.chordPositionIndex = 0;
    });
  }

  adjustString(stringIdx: number, delta: number): void {
    const current = this.liveTuning.openStrings[stringIdx];
    const newMidi = Math.min(Math.max(current.midi + delta, MIDI_MIN), MIDI_MAX);
    if (newMidi === current.midi) return;
    this.commit(() => {
      const open = this.liveTuning.openStrings.slice();
      open[stringIdx] = note(newMidi);
      this.liveTuning = { openStrings: open };
      this.isEditedTuning = true;
    });
  }

  saveCustomTuning(name: string): void {
    const clean = name.trim();
    if (clean.length === 0 || clean.includes("|") || clean.includes(";")) return;
    this.commit(() => {
      this.customTunings.set(clean, { openStrings: this.liveTuning.openStrings.slice() });
      this.tuningName = clean;
      this.isEditedTuning = false;
    });
  }

  deleteCustomTuning(name: string): void {
    this.commit(() => {
      this.customTunings.delete(name);
      if (this.tuningName === name) {
        this.tuningName = "Standard";
        this.liveTuning = Tunings.standard;
        this.isEditedTuning = false;
      }
    });
  }

  resetTuningToSaved(): void {
    this.commit(() => {
      this.liveTuning =
        Tunings.allPresets.get(this.tuningName) ?? this.customTunings.get(this.tuningName) ?? Tunings.standard;
      this.isEditedTuning = false;
    });
  }

  // ---------- simple setters ----------

  setChordInput(symbol: string): void { this.commit(() => { this.chordInput = symbol; this.chordPositionIndex = 0; }); }
  setScaleRoot(name: string): void { this.commit(() => { this.scaleRoot = name; this.scalePositionIndex = 0; }); }
  setScaleType(name: string): void { this.commit(() => { this.scaleType = name; this.scalePositionIndex = 0; }); }
  setDisplayMode(m: DisplayMode): void { this.commit(() => { this.displayMode = m; }); }
  setChordView(v: ChordScaleView): void { this.commit(() => { this.chordView = v; }); }
  setScaleView(v: ChordScaleView): void { this.commit(() => { this.scaleView = v; }); }
  setLabelMode(m: LabelMode): void { this.commit(() => { this.labelMode = m; }); }
  toggleLeftHanded(v: boolean): void { this.commit(() => { this.leftHanded = v; }); }
  setAppearanceExpanded(v: boolean): void { this.commit(() => { this.appearanceExpanded = v; }); }
  setHaptics(v: boolean): void {
    this.commit(() => { this.haptics = v; });
    setFeedbackPrefs(this.haptics, this.reduceMotion);
  }
  setReduceMotion(v: boolean): void {
    this.commit(() => { this.reduceMotion = v; });
    setFeedbackPrefs(this.haptics, this.reduceMotion);
  }
  /** Persist the chosen Theme mode (Personalize's segmented Dark/Light/Auto).
   *  Resolving "Auto" against the live system preference happens in ui.ts's
   *  render() (a DOM/`matchMedia` concern, not state). */
  setThemeMode(m: ThemeMode): void { this.commit(() => { this.themeMode = m; }); }
  /** Persist the chosen ACT accent and apply it immediately: coral (the
   *  default) clears `[data-accent]` entirely (style.css's un-attributed
   *  `:root` rules already are coral); any other accent sets the attribute so
   *  the matching style.css `[data-accent="..."]` override takes effect. */
  setAccent(a: AccentName): void {
    this.commit(() => { this.accent = a; });
    if (a === "coral") delete document.documentElement.dataset.accent;
    else document.documentElement.dataset.accent = a;
  }
  /** Persist the user's chosen tab set/order (Settings' "Tabs & order"
   *  editor). Invalid input (wrong count, dupes, unknown names) resets to
   *  the default 4 — mirrors Android's AppState.setTabOrder guard. */
  setTabOrder(order: readonly string[]): void {
    const valid = order.filter(isTabDestName);
    const unique = [...new Set(valid)];
    const next: TabDestName[] = unique.length === 4 ? unique : [...DEFAULT_TAB_ORDER];
    this.commit(() => { this.tabOrder = next; });
  }
  setTapOnTouchDown(v: boolean): void { this.commit(() => { this.tapOnTouchDown = v; }); }
  setA4Hz(v: number): void { this.commit(() => { this.a4Hz = Math.min(Math.max(Math.round(v), 435), 445); }); }
  /** Volume of whichever instrument is selected, 0..100. */
  get instrumentVolumePct(): number {
    return this.instrument === Instrument.Cavaquinho ? this.cavaquinhoVolumePct : this.guitarVolumePct;
  }

  /** Push the selected instrument's level to the engine. Call after any volume change OR
   *  after switching instrument (each instrument carries its own level). */
  pushInstrumentVolume(): void {
    this.audio.setVoiceLevel(this.instrumentVolumePct / 100);
  }

  setInstrumentVolumePct(v: number): void {
    const clamped = Math.min(100, Math.max(0, Math.round(v)));
    this.commit(() => {
      if (this.instrument === Instrument.Cavaquinho) this.cavaquinhoVolumePct = clamped;
      else this.guitarVolumePct = clamped;
    });
    this.pushInstrumentVolume();
  }

  setRingSustainMs(v: number): void { this.commit(() => { this.ringSustainMs = Math.min(Math.max(Math.round(v), 300), 4000); }); }
  setStrumMs(v: number): void { this.commit(() => { this.strumMs = Math.min(Math.max(Math.round(v), 0), 150); }); }
  toggleVoicingStyle(shell: boolean): void { this.commit(() => { this.voicingStyle = shell ? VoicingStyle.Shell : VoicingStyle.Standard; this.chordPositionIndex = 0; }); }

  // ---------- sound (sampled-guitar bank selection) ----------

  setSound(s: SoundName): void {
    if (this.sound === s) return;
    this.commit(() => { this.sound = s; });
    this.applySound(s);
  }

  /** Apply `s` to the audio engine: clear the bank for Synth, otherwise fetch
   *  (or reuse a cached) sampled bank. If the fetch fails — expected until the
   *  sample assets ship — the engine falls back to synth voices. Also pushes
   *  `s`'s EQ settings, independent of whether the bank fetch succeeds. */
  private applySound(s: SoundName): void {
    const e = this.eq[s];
    this.audio.setReverbSend(this.reverb[s]);
    if (s === "Synth") {
      this.audio.setInstrument(null);
      this.audio.setEq(e.bass, e.mid, e.treble);
      return;
    }
    const id = s.toLowerCase();
    const cached = this.bankCache.get(id);
    if (cached) {
      this.audio.setInstrument(cached);
      this.audio.setEq(e.bass, e.mid, e.treble);
      return;
    }
    this.soundLoading = true;
    this.notify();
    this.audio.setEq(e.bass, e.mid, e.treble);
    this.audio
      .loadBank(id)
      .then((bank) => {
        this.bankCache.set(id, bank);
        if (this.sound === s) this.audio.setInstrument(bank);
      })
      .catch(() => {
        // Load failed: leave the previously-active bank in place (matches Android),
        // rather than forcing playback back to synth.
      })
      .finally(() => {
        if (this.sound === s) this.soundLoading = false;
        this.notify();
      });
  }

  // ---------- per-sound EQ ----------

  /** `sound`'s current EQ (bass/mid/treble dB). */
  eqFor(sound: SoundName): EqSettings {
    return this.eq[sound];
  }

  /** Update one EQ band for `sound`, persist, and — if `sound` is the active
   *  sound — push the new settings to the audio engine immediately. */
  setEqBand(sound: SoundName, band: EqBand, db: number): void {
    const clamped = Math.min(Math.max(Math.round(db), -12), 12);
    const next: EqSettings = { ...this.eq[sound] };
    if (band === "bass") next.bass = clamped;
    else if (band === "mid") next.mid = clamped;
    else next.treble = clamped;
    this.commit(() => { this.eq[sound] = next; });
    if (sound === this.sound) this.audio.setEq(next.bass, next.mid, next.treble);
  }

  /** Reset `sound`'s EQ to flat (0/0/0). */
  resetEq(sound: SoundName): void {
    const next: EqSettings = { ...FLAT_EQ };
    this.commit(() => { this.eq[sound] = next; });
    if (sound === this.sound) this.audio.setEq(next.bass, next.mid, next.treble);
  }

  // ---------- per-sound reverb ----------

  /** `sound`'s current reverb amount (0..1). */
  reverbFor(sound: SoundName): number {
    return this.reverb[sound];
  }

  /** Update `sound`'s reverb amount, persist, and — if active — push to the engine. */
  setReverb(sound: SoundName, amount: number): void {
    const clamped = Math.max(0, Math.min(1, amount));
    this.commit(() => { this.reverb[sound] = clamped; });
    if (sound === this.sound) this.audio.setReverbSend(clamped);
  }

  // ---------- position scroller ----------

  resetChordPosition(): void { this.chordPositionIndex = 0; }
  resetScalePosition(): void { this.scalePositionIndex = 0; }
  stepChordPosition(delta: number, count: number): void {
    if (count <= 0) return;
    this.commit(() => { this.chordPositionIndex = (((this.chordPositionIndex + delta) % count) + count) % count; });
  }
  stepScalePosition(delta: number, count: number): void {
    if (count <= 0) return;
    this.commit(() => { this.scalePositionIndex = (((this.scalePositionIndex + delta) % count) + count) % count; });
  }

  // ---------- sheets ----------

  openSheet(sheet: Sheet): void {
    this.commit(() => {
      if (sheet === Sheet.Options && this.currentSheet !== Sheet.Options) this.sheetBeforeOptions = this.currentSheet;
      this.currentSheet = sheet;
      this.lastSheet = sheet;
      // Fretboard opens EMPTY until the user picks a chord/scale (no auto-Chord).
    });
  }
  closeSheet(): void { this.commit(() => { this.currentSheet = null; }); }
  reopenLastSheet(): void { if (this.lastSheet) this.openSheet(this.lastSheet); }

  // ---------- audio actions ----------

  tapPosition(pos: FretPosition): void {
    if (pos.stringIndex < 0 || pos.stringIndex >= stringCount(this.liveTuning)) return;
    this.selectedPosition = pos;
    const n = noteAt(this.liveTuning, pos);
    this.audio.playNote(n.midi, this.ringSustainMs, this.timbre);
    this.notify();
  }

  playReferencePitch(midi: number): void {
    const freq = midiToFreqA4(midi, this.a4Hz);
    this.audio.playFrequency(freq, this.ringSustainMs, this.timbre);
  }

  // ---------- pick mode ----------

  togglePick(pos: FretPosition): void {
    if (pos.stringIndex < 0 || pos.stringIndex >= stringCount(this.liveTuning)) return;
    this.commit(() => {
      if (this.mutedStrings.has(pos.stringIndex)) this.mutedStrings.delete(pos.stringIndex);
      const key = fpKey(pos);
      if (this.pickedPositions.has(key)) this.pickedPositions.delete(key);
      else this.pickedPositions.add(key);
      this.activeChordSlot = -1;   // hand-edited grip — no slot owns it anymore
    });
  }

  toggleMutedString(stringIdx: number): void {
    if (stringIdx < 0 || stringIdx >= stringCount(this.liveTuning)) return;
    this.commit(() => {
      if (this.mutedStrings.has(stringIdx)) {
        this.mutedStrings.delete(stringIdx);
      } else {
        for (const key of [...this.pickedPositions]) {
          if (parseInt(key.split(",")[0], 10) === stringIdx) this.pickedPositions.delete(key);
        }
        this.mutedStrings.add(stringIdx);
      }
      this.activeChordSlot = -1;
    });
  }

  clearPicked(): void {
    this.commit(() => { this.pickedPositions.clear(); this.mutedStrings.clear(); this.activeChordSlot = -1; });
  }

  // ---------- play mode: sweep-to-strum + quick chord slots ----------

  /** Sweep-to-strum: pluck [stringIdx] with the current grip — the highest picked
   *  fret on that string, or the open string when nothing is picked (like a real
   *  guitar with a partial grip). Returns the fret that sounded, or null when the
   *  string is muted / out of range (silence). */
  pluckString(stringIdx: number): number | null {
    if (stringIdx < 0 || stringIdx >= stringCount(this.liveTuning)) return null;
    if (this.mutedStrings.has(stringIdx)) return null;
    let fret = 0;
    for (const key of this.pickedPositions) {
      const [s, f] = key.split(",").map((x) => parseInt(x, 10));
      if (s === stringIdx && f > fret) fret = f;
    }
    const n = noteAt(this.liveTuning, fp(stringIdx, fret));
    this.audio.playNote(n.midi, this.ringSustainMs, this.timbre);
    return fret;
  }

  /** Apply quick-chord slot [index]: set the chord's first voicing on the board as
   *  the picked grip (+ muted ✕ on unplayed strings), ready to strum. */
  applyChordSlot(index: number): void {
    const symbol = this.chordSlots[index];
    if (symbol === undefined) return;
    const parsed = parseChord(symbol);
    if (!parsed) return;
    const shape = this.chordGenerator().shapesFor(parsed[0], parsed[1], this.liveTuning, DISPLAY_FRETS)[0];
    if (!shape) return;
    this.commit(() => {
      this.pickedPositions = new Set(shape.frets.flatMap((f, s) => (f === null ? [] : [fpKey(fp(s, f))])));
      this.mutedStrings = new Set(shape.frets.flatMap((f, s) => (f === null ? [s] : [])));
      this.activeChordSlot = index;
    });
  }

  /** Reassign quick-chord slot [index] to [symbol] (must parse as a chord); persisted. */
  setChordSlot(index: number, symbol: string): void {
    const trimmed = symbol.trim();
    if (index < 0 || index >= this.chordSlots.length) return;
    if (!parseChord(trimmed)) return;
    this.commit(() => {
      this.chordSlots[index] = trimmed;
      if (this.activeChordSlot === index) this.activeChordSlot = -1;
    });
  }

  /** Strum the current picked grip. `up` = up-strum (high string first, high→low
   *  pitch); default down-strum (low→high). Muted strings excluded. */
  strumPicked(up = false, arpeggio = false): void {
    const positions = [...this.pickedPositions]
      .map((k) => fp(parseInt(k.split(",")[0], 10), parseInt(k.split(",")[1], 10)))
      .filter((p) => p.stringIndex < stringCount(this.liveTuning) && !this.mutedStrings.has(p.stringIndex))
      .sort((a, b) => (a.stringIndex - b.stringIndex) || (a.fret - b.fret));
    if (up) positions.reverse();
    const midis = positions.map((p) => noteAt(this.liveTuning, p).midi);
    if (midis.length) {
      this.audio.playChord(midis, arpeggio ? Math.max(this.strumMs * 4, 100) : this.strumMs, this.ringSustainMs, this.timbre);
    }
  }

  // ---------- derived ----------

  chordGenerator(): ChordShapeGenerator {
    return new ChordShapeGenerator(InstrumentInfo[this.instrument].maxFretSpan, true, 3, this.voicingStyle);
  }
}

// Re-export parseChord for the UI without a separate import line.
export { parseChord, parseNote };
