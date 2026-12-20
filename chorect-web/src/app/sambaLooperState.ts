// State + scheduler for the samba percussion looper, ported from
// app/.../SambaLooperState.kt. The Kotlin coroutine loop becomes a token-guarded
// async loop; voices are synthesized once and cached, then replayed each tick.

import {
  PercussionInstrument, PercussionCatalog, basePercussionId, PresetTrack,
  PercussionMeter, PercussionPattern, swungSlotMsExact, SwingModel, voiceCount, BUILTIN_PATTERNS,
  BEAT_UNITS, DIVISIONS, PERCUSSION_DYN_FACTORS, PERCUSSION_ACCENT,
  renderPercussion, encodeWavMono16, PercussionRenderResult, slotMsExact, StepSink, StepSource,
  drumPlaybackTrackSwing, drumPlaybackOnsetDeltaPrefix, encodeSambaSession, decodeSambaSession,
} from "../theory";
import { WebAudioEngine, PercussionSynth } from "../audio";
import { clickAt, ACCENT_CLICK_HZ, BEAT_CLICK_HZ } from "./woodClick";
import { TapTempo } from "./metronomeState";
import { pandeiroEq } from "./pandeiroEq";
import { runSequencer, SeqHit } from "./sequencerDriver";

/** Playhead updates, applied at (onset − playheadLeadMs). Mirror of SambaLooperState.Cue. */
type SambaCue =
  | { readonly kind: "master"; readonly slot: number; readonly opening: boolean }
  /** MULTIPLE PLAYHEADS: tracks with their own swing move at THEIR onset. */
  | { readonly kind: "tracks"; readonly ids: readonly string[]; readonly slot: number }
  | { readonly kind: "clearTracks" };

export interface SambaDeps {
  audio: WebAudioEngine;
  onChange: () => void;
  /** Lightweight per-tick playhead update (no full DOM rebuild) — keeps scrolling
   *  smooth during playback. Falls back to onChange when absent. */
  onPlayhead?: () => void;
  getSaved: () => Map<string, string>;       // name → encoded pattern
  save: (name: string, encoded: string) => void;
  del: (name: string) => void;
  /** Load a bundled one-shot sample for (instrument, voice), or null → synth fallback. */
  loadSample: (inst: PercussionInstrument, voice: number) => Promise<Float32Array | null>;
  /** Persisted mixer volumes, keyed by "<instId>" or "<instId>:<voice>" → 0..1. */
  getVolumes: () => Map<string, number>;
  saveVolume: (key: string, value: number) => void;
}

/** Separator between the main pattern, opening pattern, and notes in a saved
 *  beat's encoded value ("main~opening~notes"; empty middle part when the beat
 *  has notes but no opening). '~' never appears in PercussionPattern.encode()
 *  and is escaped out of the notes; older app versions fail to decode the
 *  combined string and simply skip the beat rather than mis-reading it. */
export const OPENING_SEP = "~";

/** Escape free-text notes for the '~'-separated beat value (newline-safe too,
 *  since Android's saved-beats store is newline-delimited). */
function escapeNotes(s: string): string {
  return s.replace(/%/g, "%25").replace(/~/g, "%7E").replace(/\r/g, "%0D").replace(/\n/g, "%0A");
}
function unescapeNotes(s: string): string {
  return s.replace(/%0A/g, "\n").replace(/%0D/g, "\r").replace(/%7E/g, "~").replace(/%25/g, "%");
}

/** A saved beat: the loop, an optional one-shot opening, and free-text notes. */
export interface SavedBeatValue { main: PercussionPattern; opening: PercussionPattern | null; notes: string; }

/** Encode a beat for persistence: "main", "main~opening", or "main~opening~notes". */
export function encodeBeatPatterns(main: PercussionPattern, opening: PercussionPattern | null, notes = ""): string {
  let out = main.encode();
  if (opening || notes) out += OPENING_SEP + (opening ? opening.encode() : "");
  if (notes) out += OPENING_SEP + escapeNotes(notes);
  return out;
}

/** Decode a persisted beat value; null if the main pattern is unreadable. A bad
 *  opening part is dropped, not fatal. */
export function decodeBeatPatterns(s: string): SavedBeatValue | null {
  const parts = s.split(OPENING_SEP);
  const main = PercussionPattern.decode(parts[0]);
  if (!main) return null;
  const opening = parts.length > 1 && parts[1] ? PercussionPattern.decode(parts[1]) : null;
  const notes = parts.length > 2 ? unescapeNotes(parts.slice(2).join(OPENING_SEP)) : "";
  return { main, opening, notes };
}

/** Reserved key for the master fader inside the persisted mixer map. Instrument
 *  ids are catalog slugs (`surdo`, `tamborim#2`, …), so a leading "~" can never
 *  collide with one — and an old build simply ignores the unknown key. */
export const MASTER_VOLUME_KEY = "~master";
/** Per-device PLAYHEAD LEAD, stored in the volume map (seconds, 0..0.25) under a
 *  reserved key. Mirror of Kotlin SambaLooperState.PLAYHEAD_LEAD_KEY. */
export const PLAYHEAD_LEAD_KEY = "~playheadLead";

/** The drum grid's one cell tool (GUI review §3.4): a single radio in the tool row.
 *  Mirrors Kotlin `DrumTool`. */
export type DrumTool = "draw" | "accent" | "dynamics" | "erase";
export const PLAYHEAD_LEAD_DEFAULT_MS = 80;
export const PLAYHEAD_LEAD_MAX_MS = 250;

export class SambaLooperState {
  // Web opens with a single "Pandeiro — Reta" track at 0 % TRACK swing, so the
  // Open with the FIRST built-in groove loaded (both platforms).
  pattern: PercussionPattern = BUILTIN_PATTERNS[0].pattern;
  /** Optional one-shot "opening" (entrada) played once before the loop starts. */
  opening: PercussionPattern | null = null;
  /** Which pattern the grid is editing: the loop (false) or the opening (true). */
  editingOpening = false;
  /** True while the scheduler is sounding the opening pass (drives the playhead). */
  playingOpening = false;
  bpm = BUILTIN_PATTERNS[0].bpm ?? 80;
  swing = 0;
  /** Which 16th-note swing feel the beat looper uses (a test toggle; not persisted). */
  swingModel: SwingModel = SwingModel.Default;
  isPlaying = false;
  currentSlot = -1;
  /** Name of the most recently loaded/saved beat (for the header caption); null = unnamed. */
  loadedName: string | null = BUILTIN_PATTERNS[0].name;
  /** Free-text notes attached to the current beat (saved + exported with it). */
  beatNotes = "";

  /** The pattern the grid is currently editing (loop or opening). */
  get editPattern(): PercussionPattern {
    return this.editingOpening && this.opening ? this.opening : this.pattern;
  }

  /** Create an empty opening (same kit + meter as the loop) and start editing it. */
  addOpening() {
    if (!this.opening) {
      this.opening = PercussionPattern.empty(this.pattern.instruments, this.pattern.meter);
    }
    this.editingOpening = true;
    this.notify();
  }

  /** Create an opening pre-filled with a preset track (e.g. an entrada chunk). */
  addOpeningFromPreset(p: PresetTrack) {
    this.pushUndo();
    this.opening = PercussionPattern.empty([], this.pattern.meter).withPresetTrack(p.instrument, p.template, p.swing ?? 0);
    this.editingOpening = false;
    this.notify();
  }

  /** Delete the opening and return to editing the loop. */
  removeOpening() {
    if (!this.opening) return;
    this.pushUndo();
    this.opening = null;
    this.editingOpening = false;
    this.notify();
  }

  /** Switch which section (loop or opening) edits target. Both grids are always
   *  visible; interacting with a section's rows calls this first, so header
   *  tools (meter, palette, add) follow the section you touched last. Clears the
   *  track selection on a switch so the draw voice can't leak across sections. */
  editOpening(on: boolean) {
    if (on && !this.opening) { this.addOpening(); return; }
    const target = on && this.opening !== null;
    if (this.editingOpening === target) return;
    this.editingOpening = target;
    this.selectedTrackId = null;
    this.drawVoice = null;
    this.notify();
  }
  /** Overlay a wood-click metronome on the loop (higher click on each bar's "1"). */
  metronomeOn = false;
  /** Clicks are built lazily at the ENGINE's rate — see clickAt(). */
  private get mClick(): Float32Array { return clickAt(BEAT_CLICK_HZ, 45, this.deps.audio.sampleRate); }
  private get mAccent(): Float32Array { return clickAt(ACCENT_CLICK_HZ, 45, this.deps.audio.sampleRate); }
  toggleMetronome() { this.metronomeOn = !this.metronomeOn; this.notify(); }

  // ---- track selection + the ONE cell tool (GUI review §3.4) ----

  /** Id of the selected track (tap its name), or null. Selecting shows the voice
   *  chips in the tool row; with `tool` = "draw", cells of the selected track paint
   *  `drawVoice` instead of cycling. */
  selectedTrackId: string | null = null;
  /** What a cell tap does. Replaces the three hand-kept-exclusive toolbar booleans
   *  (Erase / Accent / Dyn) and the palette's own Cycle / voice / Erase brush. Not
   *  persisted (a fresh screen starts on Draw). */
  tool: DrumTool = "draw";
  setTool(t: DrumTool) { this.tool = t; this.notify(); }
  /** Draw's voice on the SELECTED track: null = cycle the voices (the classic tap),
   *  else place this voice (tapping a same-voice cell clears it). Other tracks
   *  always cycle. Reset to null whenever the selection changes. */
  drawVoice: number | null = null;
  /** Pick the draw voice (null = cycle); also switches the tool to Draw. */
  setDrawVoice(v: number | null) { this.drawVoice = v; this.tool = "draw"; this.notify(); }

  /** Toggle track selection; a fresh selection resets the draw voice to cycle. */
  selectTrack(id: string) {
    if (this.selectedTrackId === id) { this.selectedTrackId = null; }
    else { this.selectedTrackId = id; this.drawVoice = null; if (this.tool === "erase") this.tool = "draw"; }
    this.notify();
  }

  /** Apply the current tool to one cell: the grid's single tap handler. */
  /** The 6 Dec voice palette's brush on top of `tool` + `drawVoice`: "erase" = the Erase
   *  tool, a voice index = `drawVoice`, "cycle" = neither. Mirrors Kotlin's Brush. */
  get brush(): number | "cycle" | "erase" {
    if (this.tool === "erase") return "erase";
    return this.drawVoice ?? "cycle";
  }
  setBrush(b: number | "cycle" | "erase") {
    if (b === "erase") { this.drawVoice = null; this.tool = "erase"; this.notify(); }
    else this.setDrawVoice(b === "cycle" ? null : b);
  }
  /** Apply the current brush to a cell of the selected track (the palette's taps). */
  applyBrush(instrument: PercussionInstrument, slot: number) {
    const b = this.brush;
    if (b === "cycle") { this.toggleSlot(instrument, slot); return; }
    if (b === "erase") { this.clearCell(instrument, slot); return; }
    // A voice brush = tool Draw + drawVoice on the selected track: tapCell's Draw branch.
    this.tapCell(instrument, slot);
  }

  tapCell(instrument: PercussionInstrument, slot: number) {
    switch (this.tool) {
      case "erase": this.clearCell(instrument, slot); return;
      case "accent": this.toggleAccent(instrument, slot); return;
      case "dynamics": this.dynCycle(instrument, slot); return;
      case "draw": {
        const v = this.drawVoice;
        if (v === null || this.selectedTrackId !== instrument.id) { this.toggleSlot(instrument, slot); return; }
        if (this.editPattern.voiceAt(instrument, slot) === v) { this.clearCell(instrument, slot); return; }
        this.ensureSamplesLoaded();
        this.commit(this.editPattern.withCell(instrument, slot, v));
        if (!this.isPlaying) this.deps.audio.playSamples(this.buffer(instrument, v), this.effectiveGain(instrument, v));
        return;
      }
    }
  }

  // Undo stack (Ctrl-Z / Undo). Every edit pushes a snapshot of BOTH patterns via
  // commit(), so undo restores loop + opening together.
  private undoStack: { main: PercussionPattern; opening: PercussionPattern | null }[] = [];
  get canUndo(): boolean { return this.undoStack.length > 0; }
  // Redo: filled by undo(), emptied by any new edit (pushUndo).
  private redoStack: { main: PercussionPattern; opening: PercussionPattern | null }[] = [];
  get canRedo(): boolean { return this.redoStack.length > 0; }

  private pushUndo() {
    this.undoStack.push({ main: this.pattern, opening: this.opening });
    while (this.undoStack.length > 50) this.undoStack.shift();
    this.redoStack = [];
  }

  /** Apply an edit to whichever pattern the grid is editing (loop or opening),
   *  recording the previous state for undo. */
  private commit(next: PercussionPattern) {
    if (next === this.editPattern) return;
    this.pushUndo();
    if (this.editingOpening && this.opening) this.opening = next;
    else this.pattern = next;
    this.ensureSamplesLoaded();   // a new track starts decoding now, not on its first hit
    this.loadedName = null;   // an edit means it's no longer the named beat (load/save re-sets)
    this.notify();
  }

  /** Undo the last edit (restores both loop and opening). */
  undo() {
    const prev = this.undoStack.pop();
    if (!prev) return;
    this.redoStack.push({ main: this.pattern, opening: this.opening });
    this.pattern = prev.main;
    this.opening = prev.opening;
    if (!this.opening) this.editingOpening = false;
    this.ensureSamplesLoaded();
    this.notify();
  }

  /** Re-apply the last undone edit (app-bar Undo, long-press). */
  redo() {
    const next = this.redoStack.pop();
    if (!next) return;
    this.undoStack.push({ main: this.pattern, opening: this.opening });
    this.pattern = next.main;
    this.opening = next.opening;
    if (!this.opening) this.editingOpening = false;
    this.notify();
  }

  /** Reorder the kit: move the track at `from` to index `to`. */
  reorderInstrument(from: number, to: number) { this.commit(this.editPattern.movedInstrument(from, to)); }

  private taps = new TapTempo();
  tapTempo(nowMs: number = Date.now()) {
    const bpm = this.taps.tap(nowMs);
    if (bpm !== null) this.bpm = bpm;
    this.notify();
  }
  /** Seconds until a buffer first reaches 90% of its peak (crescendos bloom late). */
  private peakOffsetCache = new Map<string, number>();
  private peakOffsetSec(inst: PercussionInstrument, voiceIndex: number, buf: Float32Array): number {
    if (buf.length === 0) return 0;   // still loading: never cache the silence's 0
    const k = this.key(inst, voiceIndex);
    const hit = this.peakOffsetCache.get(k);
    if (hit !== undefined) return hit;
    let peak = 0;
    for (const s of buf) { const a = Math.abs(s); if (a > peak) peak = a; }
    let i = 0;
    if (peak > 0) { const th = peak * 0.9; while (i < buf.length && Math.abs(buf[i]) < th) i++; }
    // Kotlin's peakOffsetFrames stays in frames and compares against sr/50; using a
    // fixed 44100 here overestimated the crescendo pre-roll by 8.8 % on a 48 kHz engine.
    const sec = i / this.deps.audio.sampleRate;
    this.peakOffsetCache.set(k, sec);
    return sec;
  }

  // Keyed by instrument id (string) so add/remove can't trip object-identity.
  muted = new Set<string>();
  soloed = new Set<string>();
  volumes = new Map<string, number>();

  private token = 0;
  // Lazily built at the ENGINE's rate (Kotlin: PercussionSynth(audio.sampleRate)). The
  // default made the synthesised fallback voices 8.8 % sharp on a 48 kHz context.
  private synthAt: { sr: number; synth: PercussionSynth } | null = null;
  private get synth(): PercussionSynth {
    const sr = this.deps.audio.sampleRate;
    if (!this.synthAt || this.synthAt.sr !== sr) this.synthAt = { sr, synth: new PercussionSynth(sr) };
    return this.synthAt.synth;
  }
  private synthCache = new Map<string, Float32Array>();
  private loadedSamples = new Map<string, Float32Array>();
  private requestedSampleKits = new Set<string>();
  /** Voice keys whose WAV is still decoding — played as silence, not the synth. */
  private pendingSamples = new Set<string>();
  /** Empty buffer = silence (playSamples no-ops on length 0). */
  private static readonly SILENCE = new Float32Array(0);

  constructor(private deps: SambaDeps) {
    // Load the persisted mix so it survives reloads / closing the tab.
    this.volumes = new Map(deps.getVolumes());
  }

  /** Voices that start quieter than full: the tamborim "muted clack" (1) and
   *  "tap" (2) are much softer than its open clack, so default them to 50%. */
  private static readonly SOFT_VOICE_DEFAULTS: Record<string, number> = {
    "tamborim:1": 0.5,
    "tamborim:2": 0.5,
  };
  static defaultVoiceVolume(instId: string, voiceIndex: number): number {
    return SambaLooperState.SOFT_VOICE_DEFAULTS[`${instId}:${voiceIndex}`] ?? 1;
  }
  private voiceKey(inst: PercussionInstrument, voiceIndex: number): string {
    return `${inst.id}:${voiceIndex}`;
  }

  private notify() { this.deps.onChange(); }
  /** Per-tick playhead refresh: a lightweight class-only DOM update when the host
   *  provides [onPlayhead]; otherwise a full render. Keeps scrolling smooth. */
  private playTick() { if (this.deps.onPlayhead) this.deps.onPlayhead(); else this.notify(); }

  private key(instrument: PercussionInstrument, voiceIndex: number): string {
    return `${instrument.id}:${voiceIndex}`;
  }

  /** raw pandeiro buffer -> EQ'd version (high-pass + high-shelf), cached by identity. */
  private pandeiroEqCache = new Map<Float32Array, Float32Array>();

  /** Prefer a loaded one-shot sample; otherwise the synthesized voice (cached).
   *  Pandeiro voices are high-passed + brightened so they clear the surdo's low
   *  band (see pandeiroEq). */
  private buffer(instrument: PercussionInstrument, voiceIndex: number): Float32Array {
    const k = this.key(instrument, voiceIndex);
    let raw = this.loadedSamples.get(k);
    // A sampled voice whose WAV is still decoding: play silence, not the synth
    // (adding a track mid-loop used to play the synth as "weird clicks" until stop/play).
    if (!raw && this.pendingSamples.has(k)) return SambaLooperState.SILENCE;
    if (!raw) {
      raw = this.synthCache.get(k);
      if (!raw) { raw = this.synth.synthesize(instrument, voiceIndex); this.synthCache.set(k, raw); }
    }
    if (basePercussionId(instrument.id) === "pandeiro") {
      let eq = this.pandeiroEqCache.get(raw);
      if (!eq) { eq = pandeiroEq(raw, this.deps.audio.sampleRate); this.pandeiroEqCache.set(raw, eq); }
      return eq;
    }
    return raw;
  }

  /** True once a real sample file has been loaded for this voice (else it's the synth). */
  usesSample(instrument: PercussionInstrument, voiceIndex: number): boolean {
    return this.loadedSamples.has(this.key(instrument, voiceIndex));
  }

  /** Kick off a one-time async load of any available WAV samples for the current
   *  kits (loop + opening; synth meanwhile). Per-instrument so newly added
   *  instruments load too. */
  private ensureSamplesLoaded(): void {
    for (const inst of this.pattern.instruments) this.loadSamplesFor(inst);
    if (this.opening) for (const inst of this.opening.instruments) this.loadSamplesFor(inst);
  }

  private loadSamplesFor(inst: PercussionInstrument): void {
    if (this.requestedSampleKits.has(inst.id)) return;
    this.requestedSampleKits.add(inst.id);
    for (let v = 0; v < voiceCount(inst); v++) {
      const k = this.key(inst, v);
      this.pendingSamples.add(k);   // silent (not the clicky synth) until its WAV decodes
      const p = this.deps.loadSample(inst, v).then((buf) => {
        this.pendingSamples.delete(k);
        if (buf) this.loadedSamples.set(k, buf);
        this.notify();
      });
      this.samplePromises.push(p);
      void p;
    }
  }

  /** In-flight sample fetches, so [awaitSamplesLoaded] can wait for them. */
  private samplePromises: Promise<unknown>[] = [];

  /** Load samples and resolve once every requested voice has settled. An EXPORT must
   *  not race the fetches: playback tolerates a still-decoding voice by staying silent
   *  for one pass, but a rendered file would bake that silence in permanently. */
  private async awaitSamplesLoaded(): Promise<void> {
    this.ensureSamplesLoaded();
    while (this.samplePromises.length > 0) {
      const batch = this.samplePromises;
      this.samplePromises = [];
      await Promise.allSettled(batch);   // a load kicked off meanwhile lands in the next round
    }
  }

  // ---- WAV export ----

  /** How many times the loop repeats in an exported file. */
  exportCycles = 4;
  /** true = the file is exactly [exportCycles] cycles and loops seamlessly (a hit's
   *  ring-out wraps onto the start); false = the last ring-out is appended instead. */
  exportLoopExact = true;

  /**
   * Render the current LOOP offline to a 16-bit WAV.
   *
   * `onlyTrack` null exports the full kit exactly as you hear it (mute/solo, track and
   * voice volumes, accents and per-slot dynamics all applied); an instrument id exports
   * that track alone as a stem — deliberately ignoring mute/solo, since you named it.
   *
   * This is a RENDER, not a recording (see renderPercussion), so the file is identical
   * every time and unaffected by audio glitches or the tab losing focus.
   */
  async exportWav(onlyTrack: string | null = null): Promise<{
    fileName: string; bytes: ArrayBuffer; result: PercussionRenderResult;
  }> {
    await this.awaitSamplesLoaded();
    const result = renderPercussion({
      pattern: this.pattern,
      bpm: this.bpm,
      swing: this.swing,
      swingModel: this.swingModel,
      trackSwingModel: (id) => this.effectiveTrackSwingModel(id),
      onlyTrack,
      includeTrack: (id) => {
        const inst = this.pattern.instruments.find((i) => i.id === id);
        return inst ? this.isAudible(inst) : true;
      },
      cycles: this.exportCycles,
      loopExact: this.exportLoopExact,
      sampleRate: this.deps.audio.sampleRate,
      voiceGain: (id, voice) => {
        const inst = this.pattern.instruments.find((i) => i.id === id);
        return inst ? this.voiceVolumeOf(inst, voice) : 1;
      },
    }, (id, voice) => {
      const inst = this.pattern.instruments.find((i) => i.id === id);
      if (!inst) return null;
      const buf = this.buffer(inst, voice);
      return buf.length > 0 ? buf : null;
    });
    return {
      fileName: this.exportFileName(onlyTrack),
      bytes: encodeWavMono16(result.samples, result.sampleRate),
      result,
    };
  }

  /** e.g. "Partido-Alto-Groove_surdo_90bpm_4x.wav" — safe on every filesystem. */
  private exportFileName(onlyTrack: string | null): string {
    const beat = (this.loadedName ?? "beat").replace(/[^A-Za-z0-9]+/g, "-").replace(/^-+|-+$/g, "").slice(0, 40);
    const track = onlyTrack?.replace("#", "-") ?? "full-mix";
    return `${beat || "beat"}_${track}_${this.bpm}bpm_${this.exportCycles}x.wav`;
  }

  toggleMute(inst: PercussionInstrument) {
    if (this.muted.has(inst.id)) this.muted.delete(inst.id); else this.muted.add(inst.id);
    this.notify();
  }
  toggleSolo(inst: PercussionInstrument) {
    if (this.soloed.has(inst.id)) this.soloed.delete(inst.id); else this.soloed.add(inst.id);
    this.notify();
  }
  isAudible(inst: PercussionInstrument): boolean {
    return !this.muted.has(inst.id) && (this.soloed.size === 0 || this.soloed.has(inst.id));
  }

  /** TRACK level (0..1): lives on the pattern (PercussionPattern.trackVolume),
   *  so balance travels WITH the beat — saved, exported, undone. */
  volumeOf(inst: PercussionInstrument): number { return this.editPattern.trackVolumeOf(inst.id) / 100; }
  /** Level of one voice (default full, or 50% for the soft tamborim voices);
   *  per-voice trims stay per-device (persisted). */
  voiceVolumeOf(inst: PercussionInstrument, voiceIndex: number): number {
    return this.volumes.get(this.voiceKey(inst, voiceIndex)) ?? SambaLooperState.defaultVoiceVolume(basePercussionId(inst.id), voiceIndex);
  }
  /** MASTER level (0..1): one output fader for the whole drum machine — hits,
   *  previews and the metronome click alike. Per-device like the voice trims
   *  (it rides in the same persisted map under a reserved key, so it can never
   *  collide with an instrument id), NOT part of the beat: it is a monitoring
   *  level, so saved/exported beats and the WAV render are unaffected by it. */
  get masterVolume(): number { return this.volumes.get(MASTER_VOLUME_KEY) ?? 1; }

  /** PLAYHEAD LEAD (ms): the highlight moves this much BEFORE its hit's audio
   *  onset. The scheduler is exact on the audio clock, but the screen (frame +
   *  compositor + display) and the eye answer later than the ear, so an on-time
   *  playhead LOOKS late — most visibly at slow tempi. Per-device, like master. */
  get playheadLeadMs(): number {
    const v = this.volumes.get(PLAYHEAD_LEAD_KEY);
    return v === undefined ? PLAYHEAD_LEAD_DEFAULT_MS : Math.round(v * 1000);
  }
  setPlayheadLeadMs(ms: number) {
    const v = Math.min(Math.max(Math.round(ms), 0), PLAYHEAD_LEAD_MAX_MS) / 1000;
    this.volumes.set(PLAYHEAD_LEAD_KEY, v);
    this.deps.saveVolume(PLAYHEAD_LEAD_KEY, v);
    this.notify();
  }
  setMasterVolume(value: number) {
    const v = Math.min(Math.max(value, 0), 1);
    this.volumes.set(MASTER_VOLUME_KEY, v);
    this.deps.saveVolume(MASTER_VOLUME_KEY, v);
    this.notify();
  }

  /** Combined gain a hit actually plays at: master × track (from `pat`) × per-voice. */
  effectiveGain(inst: PercussionInstrument, voiceIndex: number, pat: PercussionPattern = this.editPattern): number {
    return this.masterVolume * (pat.trackVolumeOf(inst.id) / 100) * this.voiceVolumeOf(inst, voiceIndex);
  }
  setVolume(inst: PercussionInstrument, value: number) {
    this.commit(this.editPattern.withTrackVolume(inst.id, Math.round(Math.min(Math.max(value, 0), 1) * 100)));
  }
  setVoiceVolume(inst: PercussionInstrument, voiceIndex: number, value: number) {
    const v = Math.min(Math.max(value, 0), 1);
    const key = this.voiceKey(inst, voiceIndex);
    this.volumes.set(key, v);
    this.deps.saveVolume(key, v);
    this.notify();
  }

  toggleSlot(instrument: PercussionInstrument, slot: number) {
    this.ensureSamplesLoaded();
    this.commit(this.editPattern.cycled(instrument, slot));
    const v = this.editPattern.voiceAt(instrument, slot);
    if (v !== null && !this.isPlaying) this.deps.audio.playSamples(this.buffer(instrument, v), this.effectiveGain(instrument, v));
  }

  preview(instrument: PercussionInstrument, voiceIndex: number) {
    this.ensureSamplesLoaded();
    this.deps.audio.playSamples(this.buffer(instrument, voiceIndex), this.effectiveGain(instrument, voiceIndex),
      0, instrument.selfChoke ? instrument.id : undefined);
  }

  toggleAccent(instrument: PercussionInstrument, slot: number) { this.commit(this.editPattern.accentToggled(instrument, slot)); }
  /** Cycle a hit's per-slot volume 100 → 75 → 50 → 25 % (Dyn tool). */
  dynCycle(instrument: PercussionInstrument, slot: number) { this.commit(this.editPattern.dynCycled(instrument, slot)); }

  /** Paste a copied cell region (rows × slots of raw values) anchored at
   *  (trackIndex, slot) of the edited grid — spreading right/down, clipped at
   *  the edges. Cells whose voice doesn't exist on the target row are skipped. */
  pasteCells(trackIndex: number, slot: number, cells: (number | null)[][]) {
    let pat = this.editPattern;
    for (let r = 0; r < cells.length; r++) {
      const inst = pat.instruments[trackIndex + r];
      if (!inst) break;
      for (let c = 0; c < cells[r].length; c++) {
        const s = slot + c;
        if (s >= pat.slots) break;
        const v = cells[r][c];
        if (v !== null && (v % PERCUSSION_ACCENT) >= inst.voices.length) continue;
        pat = pat.withCell(inst, s, v);
      }
    }
    this.commit(pat);
  }
  /** Blank every cell of the rectangle [t0..t1] × [s0..s1] (used by Cut). */
  clearRegion(inOpening: boolean, t0: number, t1: number, s0: number, s1: number) {
    this.editOpening(inOpening);
    let pat = this.editPattern;
    for (let ti = t0; ti <= Math.min(t1, pat.instruments.length - 1); ti++) {
      const inst = pat.instruments[ti];
      for (let s = s0; s <= Math.min(s1, pat.slots - 1); s++) pat = pat.withCell(inst, s, null);
    }
    this.commit(pat);
  }

  /** Pure helper: `base` with the sub-rectangle [t0..t1]×[s0..s1] shifted by
   *  `delta` slots — vacated source cells cleared, results clipped at the edges.
   *  (Patterns are immutable, so `base` itself is untouched.) */
  private movedPattern(base: PercussionPattern, rect: { t0: number; t1: number; s0: number; s1: number }, delta: number): PercussionPattern {
    let pat = base;
    const slots = base.slots;
    for (let ti = rect.t0; ti <= Math.min(rect.t1, base.instruments.length - 1); ti++) {
      const inst = base.instruments[ti];
      const orig = base.grid.get(inst.id)!;
      for (let s = rect.s0; s <= Math.min(rect.s1, slots - 1); s++) pat = pat.withCell(inst, s, null);
      for (let s = rect.s0; s <= Math.min(rect.s1, slots - 1); s++) {
        const ns = s + delta;
        if (ns < 0 || ns >= slots) continue;
        pat = pat.withCell(inst, ns, orig[s] ?? null);
      }
    }
    return pat;
  }

  /** Live (un-committed) preview of the interactive selection drag: replace the
   *  edited grid with `base` shifted by `delta`. No undo entry is pushed — call
   *  [commitSelectionMove] once, on release, to record a single undo step. */
  previewSelectionMove(inOpening: boolean, base: PercussionPattern, rect: { t0: number; t1: number; s0: number; s1: number }, delta: number) {
    this.editOpening(inOpening);
    const next = this.movedPattern(base, rect, delta);
    if (this.editingOpening && this.opening) this.opening = next; else this.pattern = next;
    this.loadedName = null;
    this.notify();
  }

  /** Finalize the drag-move with ONE undo entry restoring the pre-drag grid. */
  commitSelectionMove(inOpening: boolean, base: PercussionPattern, rect: { t0: number; t1: number; s0: number; s1: number }, delta: number) {
    this.editOpening(inOpening);
    // Reset to base so commit() records the pre-move state, then apply the move.
    if (this.editingOpening && this.opening) this.opening = base; else this.pattern = base;
    this.commit(this.movedPattern(base, rect, delta));
  }

  clearCell(instrument: PercussionInstrument, slot: number) { this.commit(this.editPattern.withCell(instrument, slot, null)); }
  clearAll() { this.commit(PercussionPattern.empty(this.editPattern.instruments, this.editPattern.meter)); }

  // ---- kit: add / remove instruments ----

  /** Catalog instruments not yet in the kit, in catalog order (for the picker). */
  instrumentsToAdd(): PercussionInstrument[] {
    return PercussionCatalog.ALL.filter((i) => !this.editPattern.hasInstrument(i));
  }

  /** Add `inst` to the kit (silent row), load its samples, and audition voice 0. */
  addInstrument(inst: PercussionInstrument) {
    this.commit(this.editPattern.addInstrument(inst));
    this.loadSamplesFor(inst);
    if (!this.isPlaying) this.deps.audio.playSamples(this.buffer(inst, 0), this.effectiveGain(inst, 0));
  }

  /** Duplicate `inst`'s track — same sound + a copy of its row, no re-picking the
   *  instrument or re-painting (the new track is a clone, e.g. "Surdo 2"). */
  duplicateTrack(inst: PercussionInstrument) {
    this.commit(this.editPattern.duplicatedTrack(inst));
  }

  /** One-press preset track (marcação surdo / teleco-teco tamborim): adds the
   *  instrument (cloned if present) with its row pre-filled, and auditions it. */
  addPresetTrack(p: PresetTrack) {
    // The phrase's own swing lands on the new TRACK (audible while global is 0).
    this.commit(this.editPattern.withPresetTrack(p.instrument, p.template, p.swing ?? 0));
    this.loadSamplesFor(p.instrument);
    if (!this.isPlaying) this.deps.audio.playSamples(this.buffer(p.instrument, 0), this.effectiveGain(p.instrument, 0));
  }

  /** Replace the whole beat with JUST this phrase as one looping track — the
   *  quickest way to loop a presaved phrase on its own. The other tracks, the
   *  opening and the notes go away (Undo restores them); the beat takes the
   *  phrase's name and swing. */
  loadPresetAsBeat(p: PresetTrack) {
    // The phrase's swing rides on the TRACK (global swing reset to 0), so adding
    // more tracks later doesn't inherit it.
    const solo = PercussionPattern.empty([], this.pattern.meter).withPresetTrack(p.instrument, p.template, p.swing ?? 0);
    this.loadPattern(solo, p.label, null, 0, null, "");
    this.loadSamplesFor(p.instrument);
  }

  /** Remove EVERY track from the edited section (clean slate; the meter and
   *  the opening/loop split stay). Undo restores them. */
  removeAllTracks() {
    this.commit(PercussionPattern.empty([], this.editPattern.meter));
    this.muted.clear();
    this.soloed.clear();
    this.selectedTrackId = null;
    this.drawVoice = null;
    this.notify();
  }

  /** Remove `inst` from the kit, also clearing its mute/solo/selection state. */
  removeInstrument(inst: PercussionInstrument) {
    this.commit(this.editPattern.removeInstrument(inst));
    this.muted.delete(inst.id);
    this.soloed.delete(inst.id);
    if (this.selectedTrackId === inst.id) { this.selectedTrackId = null; this.drawVoice = null; }
    this.notify();
  }

  // ---- meter (bars / time signature / division) ----

  /** Meter of the pattern the grid is editing (opening can differ from the loop). */
  get meter(): PercussionMeter { return this.editPattern.meter; }

  /** Re-fit the edited pattern onto [newMeter] (cells preserved by slot index). */
  setMeter(newMeter: PercussionMeter) { this.commit(this.editPattern.withMeter(newMeter)); }

  setBars(bars: number) {
    this.setMeter(this.meter.copy({ bars: Math.min(Math.max(bars, 1), 8) }));
  }

  /** Set the time signature. If the new beat unit can't host the current division
   *  (division must be a multiple of beatUnit), bump the division up so it stays valid. */
  setTimeSignature(beatsPerBar: number, beatUnit: number) {
    const beats = Math.min(Math.max(beatsPerBar, 1), 12);
    const unit = (BEAT_UNITS as readonly number[]).includes(beatUnit) ? beatUnit : 4;
    const div = this.meter.division % unit === 0
      ? this.meter.division
      : DIVISIONS.find((d) => d % unit === 0 && d >= unit)!;
    this.setMeter(this.meter.copy({ beatsPerBar: beats, beatUnit: unit, division: div }));
  }

  setDivision(division: number) {
    if (!(DIVISIONS as readonly number[]).includes(division)) return;
    if (division % this.meter.beatUnit !== 0) return;
    this.setMeter(this.meter.copy({ division }));
  }

  /** The selected track's instrument in the edited pattern, or null. */
  selectedInstrument(): PercussionInstrument | null {
    const id = this.selectedTrackId;
    return id === null ? null : (this.editPattern.instruments.find((i) => i.id === id) ?? null);
  }

  /** Translate (rotate) by [n] slots with wrap-around: the SELECTED track alone
   *  while one is selected, otherwise the whole edited pattern. */
  translate(n: number) {
    const inst = this.selectedInstrument();
    this.commit(inst ? this.editPattern.translatedRow(inst, n) : this.editPattern.translated(n));
  }

  // ---- save / load ----

  /** Decoded saved beats, name → { main, opening, notes }. */
  savedPatterns(): Map<string, SavedBeatValue> {
    const out = new Map<string, SavedBeatValue>();
    for (const [name, enc] of this.deps.getSaved()) {
      const p = decodeBeatPatterns(enc);
      if (p) out.set(name, p);
    }
    return out;
  }
  saveCurrent(name: string) {
    this.deps.save(name, encodeBeatPatterns(this.pattern, this.opening, this.beatNotes));
    this.loadedName = name;
    this.notify();
  }
  /** Load a beat (loop + optional opening + notes), optionally naming it
   *  (caption) and setting its tempo/swing. Editing returns to the loop grid. */
  loadPattern(
    p: PercussionPattern, name: string | null = null,
    bpm: number | null = null, swing: number | null = null,
    opening: PercussionPattern | null = null, notes = "",
  ) {
    this.pushUndo();
    this.pattern = p;
    this.opening = opening;
    this.editingOpening = false;
    this.loadedName = name;
    this.beatNotes = notes;
    if (bpm !== null) this.bpm = Math.min(Math.max(Math.round(bpm), 10), 300);
    if (swing !== null) this.swing = Math.min(Math.max(Math.round(swing), 0), 100);
    this.ensureSamplesLoaded();
    this.notify();
  }
  deleteSaved(name: string) { this.deps.del(name); }

  /**
   * Playback runs on the shared StepSequencer (review C6), one step per slot: exact
   * frames on the AudioContext clock, a ~150 ms horizon woken by a worker (C2) and a
   * stall guard that skips missed slots instead of bursting them (C1). Each slot's
   * cells are read only as it enters the horizon, so a live edit sounds on the next
   * beat. Crescendo voices (peak later than ~20 ms) start early so their peak lands on
   * the beat. Mirror of SambaLooperState.kt start() / GrooveSource.
   */
  start() {
    if (this.isPlaying) return;
    this.ensureSamplesLoaded();
    this.isPlaying = true;
    this.token++;
    const token = this.token;
    const op = this.opening && !this.opening.isEmpty() ? this.opening : null;
    this.playingOpening = op !== null;
    this.notify();
    runSequencer(this.deps.audio, this.grooveSource(op), {
      playing: () => this.isPlaying && token === this.token,
      onCue: (c) => this.applyCue(c),
    });
  }

  private applyCue(c: SambaCue): void {
    if (c.kind === "master") {
      this.currentSlot = c.slot;
      if (!c.opening && this.playingOpening) this.playingOpening = false;
    } else if (c.kind === "tracks") {
      for (const id of c.ids) this.trackPlayhead.set(id, c.slot);
    } else {
      if (this.trackPlayhead.size === 0) return;
      this.trackPlayhead.clear();
    }
    this.playTick();
  }

  /** The groove as steps: one pass of the (non-empty) opening, then the loop forever.
   *  A loop pass keeps its timing on the pattern read at its first slot, while each
   *  slot's CELLS come from the live pattern whenever its meter still matches — so a
   *  cell toggled mid-pass sounds on its next slot, not after up to 8 bars. */
  private grooveSource(op: PercussionPattern | null): StepSource<SeqHit, SambaCue> {
    const sr = this.deps.audio.sampleRate;
    let inOpening = op !== null;
    let pos = 0;
    let snapshot: PercussionPattern = op ?? this.pattern;
    const baseSlotFrames = (m: PercussionMeter) => slotMsExact(this.bpm, m.division) / 1000 * sr;
    const crescendoCap = (m: PercussionMeter) => Math.min(baseSlotFrames(m), 0.25 * sr);
    const leadFrames = () => this.playheadLeadMs / 1000 * sr;

    const emit = (cells: PercussionPattern, slot: number, onset: number, timing: PercussionMeter,
      opening: boolean, sink: StepSink<SeqHit, SambaCue>) => {
      const lead = leadFrames();
      sink.cue(onset - lead, { kind: "master", slot, opening });
      if (slot >= cells.slots) return;
      // Metronome click track: one click per beat, higher click on each bar's "1".
      if (this.metronomeOn) {
        const m = cells.meter;
        if (slot % m.slotsPerBeat === 0) {
          const barDownbeat = slot % m.slotsPerBar === 0;
          sink.event(onset, { samples: barDownbeat ? this.mAccent : this.mClick, gain: this.masterVolume * (barDownbeat ? 0.9 : 0.6) });
        }
      }
      const cap = crescendoCap(timing);
      for (const inst of cells.instruments) {
        if (!this.isAudible(inst)) continue;
        const v = cells.voiceAt(inst, slot);
        if (v === null) continue;
        // Per-TRACK swing: the master clock walks the GLOBAL swing grid; a track with
        // its own swing (only honored while global is 0) shifts each hit by its
        // clock's onset difference — ≤ 0.4 slot of ANTICIPATION.
        const at = onset + this.trackOnsetDeltaSec(cells, inst.id, slot) * sr;
        const buf = this.buffer(inst, v);
        const peak = this.peakOffsetSec(inst, v, buf) * sr;
        const advance = peak > sr / 50 ? Math.min(peak, cap) : 0;
        // Accented hits play ~1.4× louder (mixer clamps overall); per-slot
        // dynamics scale the hit down (100/75/50/25 %).
        const gain = this.effectiveGain(inst, v, cells)
          * (cells.isAccented(inst, slot) ? 1.4 : 1)
          * PERCUSSION_DYN_FACTORS[cells.dynLevelAt(inst, slot)];
        // Self-choking instruments (pandeiro): each hit damps the track's
        // previous one at its own onset (kit ids are unique per track).
        sink.event(at - advance, { samples: buf, gain, chokeKey: inst.selfChoke ? inst.id : undefined });
      }
      // MULTIPLE PLAYHEADS (only while the global swing is 0).
      if (this.swing > 0) { sink.cue(onset - lead, { kind: "clearTracks" }); return; }
      const groups = new Map<number, string[]>();
      for (const inst of cells.instruments) {
        const sw = cells.trackSwingOf(inst.id);
        if (sw > 0) {
          const ids = groups.get(sw) ?? [];
          ids.push(inst.id);
          groups.set(sw, ids);
        }
      }
      for (const [, ids] of groups) {
        sink.cue(onset + this.trackOnsetDeltaSec(cells, ids[0], slot) * sr - lead, { kind: "tracks", ids, slot });
      }
    };

    return {
      // Track-swing anticipation (≤ 0.4 slot) + crescendo pre-roll + playhead lead.
      maxEarlyFrames: () => 0.4 * baseSlotFrames(snapshot.meter) + crescendoCap(snapshot.meter) + leadFrames(),
      step: (_index: number, onsetFrame: number, sink: StepSink<SeqHit, SambaCue>): number => {
        if (inOpening && op) {
          const slot = pos;
          emit(op, slot, onsetFrame, op.meter, true, sink);
          const len = swungSlotMsExact(slot, this.bpm, this.swing, op.meter, this.swingModel);
          if (++pos >= op.slots) { inOpening = false; pos = 0; }
          return len / 1000 * sr;
        }
        if (pos === 0) snapshot = this.pattern;          // a new pass: meter edits take effect
        const slot = pos;
        const live = this.pattern;
        const cells = slot === 0 || (live.meter.equals(snapshot.meter) && slot < live.slots) ? live : snapshot;
        emit(cells, slot, onsetFrame, snapshot.meter, false, sink);
        const len = swungSlotMsExact(slot, this.bpm, this.swing, snapshot.meter, this.swingModel);
        pos = (slot + 1) % snapshot.slots;
        return len / 1000 * sr;
      },
    };
  }

  stop() {
    this.isPlaying = false;
    this.token++;
    this.currentSlot = -1;
    this.playingOpening = false;
    this.trackPlayhead.clear();
    this.deps.audio.stop();
    this.notify();
  }

  release() { this.stop(); }

  setBpm(v: number) { this.bpm = Math.round(v); this.notify(); }
  setSwing(v: number) { this.swing = Math.round(v); this.notify(); }
  setSwingModel(m: SwingModel) { this.swingModel = m; this.notify(); }

  // ---- Per-track swing (see PercussionPattern.trackSwing) ----

  /** Per-track swing MODEL (a track's own swing uses this; default V2). Runtime
   *  toggle keyed by track id, like the global [swingModel]. */
  trackSwingModel = new Map<string, SwingModel>();
  effectiveTrackSwingModel(id: string): SwingModel { return this.trackSwingModel.get(id) ?? SwingModel.Default; }
  setTrackSwingModel(id: string, m: SwingModel) { this.trackSwingModel.set(id, m); this.notify(); }

  /** The swing a track actually plays with: global overrides when nonzero. */
  effectiveTrackSwing(snapshot: PercussionPattern, id: string): number {
    return drumPlaybackTrackSwing(this.swing, snapshot.trackSwingOf(id));
  }

  /** Set one track's own swing (audible only while the global swing is 0).
   *  Part of the pattern → undo/save/export carry it. */
  setTrackSwing(inst: PercussionInstrument, v: number) {
    this.commit(this.editPattern.withTrackSwing(inst.id, v));
  }

  /** Onset shift (seconds, ≤ 0) of `id`'s slot vs the master clock's. The track
   *  term uses the TRACK's model (default V2); the master term uses the global one
   *  (and is straight whenever the global swing is 0, which is when this applies). */
  private trackOnsetDeltaSec(snapshot: PercussionPattern, id: string, slot: number): number {
    const s = this.effectiveTrackSwing(snapshot, id);
    if (s === this.swing) return 0;
    const tm = this.effectiveTrackSwingModel(id);
    // Exact, so a track's own feel isn't quantised on top of the master clock's
    // rounding (the two errors used to compound). Prefix sums per (meter, tempo,
    // swings, models): O(1) per hit, same summation order.
    const m = snapshot.meter;
    const key = `${m.bars}|${m.beatsPerBar}|${m.beatUnit}|${m.division}|${this.bpm}|${s}|${tm}|${this.swing}|${this.swingModel}`;
    let prefix = this.onsetDeltaCache.get(key);
    if (!prefix) {
      if (this.onsetDeltaCache.size > 64) this.onsetDeltaCache.clear();
      prefix = drumPlaybackOnsetDeltaPrefix(m, this.bpm, snapshot.slots, s, tm, this.swing, this.swingModel);
      this.onsetDeltaCache.set(key, prefix);
    }
    return prefix[Math.min(Math.max(slot, 0), prefix.length - 1)] / 1000;
  }
  private onsetDeltaCache = new Map<string, Float64Array>();

  /** MULTIPLE PLAYHEADS: tracks with their own swing get their own playhead
   *  slot, updated by a timer at THEIR onset (which anticipates the master's).
   *  Straight tracks follow `currentSlot`. */
  private trackPlayhead = new Map<string, number>();

  /** The slot `inst`'s playhead is on right now (grid highlight). */
  playheadSlotFor(inst: PercussionInstrument): number {
    return this.trackPlayhead.get(inst.id) ?? this.currentSlot;
  }

  // ---- Saved session (see session.ts): the beat on screen and its feel ----
  exportSession(): string {
    return encodeSambaSession({
      beat: encodeBeatPatterns(this.pattern, this.opening, this.beatNotes),
      name: this.loadedName, bpm: this.bpm, swing: this.swing, swingModel: this.swingModel,
      metronome: this.metronomeOn, lockLandscape: null, trackModels: this.trackSwingModel,
    });
  }
  /** Restore exportSession() output (validation/clamping: decodeSambaSession). */
  importSession(raw: string): void {
    const p = decodeSambaSession(raw);
    if (this.isPlaying) this.stop();
    const beat = p.beat !== null ? decodeBeatPatterns(p.beat) : null;
    if (beat) {
      this.pattern = beat.main;
      this.opening = beat.opening;
      this.beatNotes = beat.notes;
      this.editingOpening = false;
    }
    if (p.name !== null) this.loadedName = p.name === "" ? null : p.name;
    if (p.bpm !== null) this.bpm = p.bpm;
    if (p.swing !== null) this.swing = p.swing;
    if (p.swingModel !== null) this.swingModel = p.swingModel;
    if (p.metronome !== null) this.metronomeOn = p.metronome;
    if (p.trackModels !== null) {
      this.trackSwingModel.clear();
      for (const [k, v] of p.trackModels) this.trackSwingModel.set(k, v);
    }
    this.ensureSamplesLoaded();
    this.notify();
  }
}
