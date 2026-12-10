// Web Audio output engine. The analogue of audio/.../AudioTrackEngine.kt: it
// renders Karplus-Strong buffers (PluckedSynth) and plays them through the Web
// Audio API. Where the Kotlin engine runs a continuous MODE_STREAM mixer thread,
// the browser already mixes any number of concurrent AudioBufferSourceNodes for
// us, so each note/chord is just a fire-and-forget buffer source.
//
// The output chain mirrors the Kotlin AudioTrackEngine + VoiceMixer: one voice
// per note with attack declick, constant-power pan, a shared reverb send/return
// bus, and a zero-latency soft clip on the master bus. `stop()` fades (releases) note voices
// instead of hard-cutting them. (The pre-overhaul LEGACY A/B chain is gone on
// both platforms.)

import { PluckedSynth, DEFAULT_BRIGHTNESS_TAU_SEC } from "./pluckedSynth";
import { Timbre, Timbres } from "./timbre";
import { panForMidi } from "./panner";
import { buildReverbIR } from "./reverbIR";
import { SampleBank, nearestRoot, pitchRate, frequencyRate, nearestMidiForFreq } from "./sampleInstrument";
import { fillSoftClipCurve, SOFT_CLIP_RANGE } from "./softClip";

/** Reverb-return duck time for cutReverb() (seconds). */
const REVERB_DUCK_S = 0.015;
/** Time constant for EQ gain glides (setTargetAtTime): ~95 % of the way in 20 ms. */
const EQ_GLIDE_TAU_S = 0.007;

/** A voice tracked for `stop()`. `env` is present only for MODERN note/chord
 *  voices (which get a release ramp on stop); drum voices (dry, no envelope)
 *  are hard-stopped. */
interface ActiveVoice {
  src: AudioBufferSourceNode;
  env?: GainNode;
  /** Release time (ms) for the stop() ramp — set for MODERN voices only,
   *  mirrors the owning Timbre's releaseMs. */
  releaseMs?: number;
  /** True for note/chord voices — the bus `chokeChords()` damps. Drums, cue beeps
   *  and every other one-shot sample leave it unset. Mirrors the Kotlin
   *  AudioEngine.PITCHED_GROUP tag on MixVoice. */
  pitched?: boolean;
}

/** A fresh 31-bit synth noise seed per strike (Kotlin seeds with System.nanoTime()). */
function randomSeed(): number {
  return Math.floor(Math.random() * 0x7fffffff);
}

export class WebAudioEngine {
  private ctx: AudioContext | null = null;
  private synth: PluckedSynth | null = null;

  // MODERN chain: reverbBus -> (in[k] -> reverb[k] -> ret[k]) -> modernMaster -> EQ
  // -> clipIn -> softClip -> destination. Dry voices (and the dry side of wet voices)
  // connect directly to modernMaster.
  //
  // Two convolvers, used in turn: cutReverb() moves the send to the idle (clean) one
  // and ramps the busy one's input and return to 0 over ~15 ms, so the old tail is
  // ducked out instead of being cut by re-assigning the buffer (which clicked and made
  // the browser rebuild the convolver's FFT state every bar). The idle convolver has
  // been fed nothing since its own cut, so by the next swap its residue has decayed.
  private modernMaster: GainNode | null = null;
  private clipIn: GainNode | null = null;
  private softClip: WaveShaperNode | null = null;
  private reverbs: ConvolverNode[] = [];
  private reverbIns: GainNode[] = [];
  private reverbRets: GainNode[] = [];
  private activeReverb = 0;
  private reverbBus: GainNode | null = null;

  // Per-instrument runtime EQ, inserted modernMaster -> eqLow -> eqMid -> eqHigh
  // -> clipIn -> softClip (reverb still feeds modernMaster, so it passes through the
  // EQ too — mirrors the Kotlin AudioTrackEngine chain).
  private eqLow: BiquadFilterNode | null = null;
  private eqMid: BiquadFilterNode | null = null;
  private eqHigh: BiquadFilterNode | null = null;

  private active = new Set<ActiveVoice>();
  /** Last scheduled sample per choke key (see playSamples) — the one a new
   *  same-key hit fades out at its own onset. */
  private chokeTails = new Map<string, { src: AudioBufferSourceNode; gain: GainNode }>();
  /** playSamples' AudioBuffer per (immutable, cached) one-shot array. */
  private sampleBuffers = new WeakMap<Float32Array, AudioBuffer>();

  // Currently selected sampled-guitar bank (MODERN chain only); null = synth voices.
  private currentBank: SampleBank | null = null;

  // Per-sound reverb send (0..1) for MODERN guitar voices; set per selected Sound.
  private voiceReverbSend = 0.03;
  /**
   * Output level (0..1) for the MELODIC voices — notes and chords, i.e. the guitar/cavaquinho
   * sound, set per instrument by the app.
   *
   * Deliberately NOT applied to playSamples(): that's the drum machine, which has its own
   * per-instrument volumes. This is instrument level (balance against the drums), distinct
   * from a Timbre's amplitude, which shapes articulation within the voice.
   */
  private voiceLevel = 1;

  /** Set the per-voice reverb send amount (0..1) for subsequently-played modern voices. */
  setReverbSend(amount: number): void {
    this.voiceReverbSend = Math.max(0, Math.min(1, amount));
  }

  /** Flush the reverb tail so a previous chord's ambience doesn't ring on top of the
   *  next one — without a click: the busy convolver's input and return ramp to 0 over
   *  ~15 ms while the send moves to the other (clean) convolver, whose return ramps up.
   *  Mirrors VoiceMixer.clearReverb (duck the return, flush, ramp back). */
  cutReverb(when?: number): void {
    if (!this.ctx || this.reverbs.length < 2) return;
    // `when` (C5): duck so the old tail is gone by a scheduled chord onset.
    const now = this.ctx.currentTime;
    const t = when !== undefined && when - REVERB_DUCK_S > now ? when - REVERB_DUCK_S : now;
    const old = this.activeReverb;
    const next = 1 - old;
    this.activeReverb = next;
    rampParam(this.reverbIns[old].gain, 0, t, REVERB_DUCK_S);
    rampParam(this.reverbRets[old].gain, 0, t, REVERB_DUCK_S);
    rampParam(this.reverbIns[next].gain, 1, t, REVERB_DUCK_S);
    rampParam(this.reverbRets[next].gain, 1, t, REVERB_DUCK_S);
  }

  /** Select (or clear, with null) the sampled bank used by MODERN note/chord voices. */
  setInstrument(b: SampleBank | null): void {
    this.currentBank = b;
  }

  /** Fetch + decode a sampled-guitar bank: `guitar/<inst>.json` lists recorded
   *  root MIDI notes; `guitar/<inst>_<midi>.wav` is each root's recording.
   *  Paths are prefixed with Vite's BASE_URL (mirrors `loadDrumSample`) so this
   *  resolves under the GitHub Pages subpath deploy, not just at `/`. Rejects
   *  if the manifest or any sample is missing — the caller (AppState.setSound)
   *  catches this and falls back to synth voices, which is expected until the
   *  sample assets (Task 1) ship. */
  async loadBank(inst: string): Promise<SampleBank> {
    const base = import.meta.env.BASE_URL;
    const manifestRes = await fetch(`${base}guitar/${inst}.json`);
    if (!manifestRes.ok) throw new Error(`sample bank manifest missing: ${inst}`);
    const roots: number[] = await manifestRes.json();
    if (!Array.isArray(roots) || roots.length === 0) throw new Error(`sample bank manifest empty/invalid: ${inst}`);
    const buffers = new Map<number, AudioBuffer>();
    const ctx = this.ensure();
    await Promise.all(
      roots.map(async (m) => {
        const res = await fetch(`${base}guitar/${inst}_${m}.wav`);
        if (!res.ok) throw new Error(`sample missing: ${inst}_${m}`);
        const bytes = await res.arrayBuffer();
        buffers.set(m, await ctx.decodeAudioData(bytes));
      }),
    );
    return { id: inst, roots, buffers };
  }

  /** Lazily create + resume the AudioContext. Must be called from a user gesture
   *  the first time (browser autoplay policy), which our click/tap handlers satisfy. */
  private ensure(): AudioContext {
    if (!this.ctx) {
      const Ctor = window.AudioContext || (window as unknown as { webkitAudioContext: typeof AudioContext }).webkitAudioContext;
      // "interactive" asks the browser for the SMALLEST output buffer it will give us, which
      // is what play-on-touch-down needs. It is nominally the spec default, but stating it
      // explicitly is the documented way to request low latency and costs nothing where it
      // already applies. (The remaining delay is the browser's own output latency — see
      // latencyReport() — plus whatever the output device adds; Bluetooth adds 150-400 ms.)
      this.ctx = new Ctor({ latencyHint: "interactive" });
      this.synth = new PluckedSynth(this.ctx.sampleRate);

      // Zero-latency soft clip guarding the master bus (see softClip.ts for why it
      // replaced the DynamicsCompressorNode). The shaper's curve spans ±SOFT_CLIP_RANGE,
      // so the bus is scaled by 1/RANGE into it; the curve itself restores the level.
      this.clipIn = this.ctx.createGain();
      this.clipIn.gain.value = 1 / SOFT_CLIP_RANGE;
      this.softClip = this.ctx.createWaveShaper();
      const curve = new Float32Array(8193);
      fillSoftClipCurve(curve);
      this.softClip.curve = curve;
      this.softClip.oversample = "none";
      this.clipIn.connect(this.softClip);
      this.softClip.connect(this.ctx.destination);

      this.modernMaster = this.ctx.createGain();
      this.modernMaster.gain.value = 1.0;

      this.eqLow = this.ctx.createBiquadFilter();
      this.eqLow.type = "lowshelf";
      this.eqLow.frequency.value = 120;
      this.eqMid = this.ctx.createBiquadFilter();
      this.eqMid.type = "peaking";
      this.eqMid.frequency.value = 700;
      this.eqMid.Q.value = 0.9;
      this.eqHigh = this.ctx.createBiquadFilter();
      this.eqHigh.type = "highshelf";
      this.eqHigh.frequency.value = 3500;
      this.modernMaster.connect(this.eqLow);
      this.eqLow.connect(this.eqMid);
      this.eqMid.connect(this.eqHigh);
      this.eqHigh.connect(this.clipIn);

      this.reverbBus = this.ctx.createGain();
      this.reverbBus.gain.value = 1.0;
      const ir = buildReverbIR(this.ctx);
      for (let k = 0; k < 2; k++) {
        const input = this.ctx.createGain();
        input.gain.value = k === 0 ? 1 : 0;
        const conv = this.ctx.createConvolver();
        conv.buffer = ir;
        const ret = this.ctx.createGain();
        ret.gain.value = k === 0 ? 1 : 0;
        this.reverbBus.connect(input);
        input.connect(conv);
        conv.connect(ret);
        ret.connect(this.modernMaster);
        this.reverbIns.push(input);
        this.reverbs.push(conv);
        this.reverbRets.push(ret);
      }
      this.activeReverb = 0;

      // D3: tell the app when the output stops running (suspended, iOS "interrupted"
      // after a call / screen lock, closed) so it can stop its transports instead of
      // "playing" silently.
      const ctx = this.ctx;
      ctx.addEventListener("statechange", () => {
        const st: string = ctx.state;
        for (const fn of this.stateListeners) fn(st);
      });
    }
    // Resume from "suspended" AND Safari's "interrupted" (not in lib.dom's union).
    const state: string = this.ctx.state;
    if (state === "suspended" || state === "interrupted") void this.ctx.resume();
    return this.ctx;
  }

  private readonly stateListeners = new Set<(state: string) => void>();

  /** Subscribe to AudioContext state changes ("running" / "suspended" / "interrupted" /
   *  "closed"). Works before the context exists: it is created lazily on first use. */
  onStateChange(fn: (state: string) => void): () => void {
    this.stateListeners.add(fn);
    return () => { this.stateListeners.delete(fn); };
  }

  /** The live AudioContext (creating it if needed) — used by the tuner's mic input. */
  context(): AudioContext {
    return this.ensure();
  }

  /** Set the modern-chain EQ (dB gain, ±12 typical): bass = low-shelf @120Hz,
   *  mid = peaking @700Hz Q0.9, treble = high-shelf @3500Hz. Applies to
   *  everything on modernMaster, including reverb. Mirrors AppState.EqSettings
   *  on Android. */
  setEq(bass: number, mid: number, treble: number): void {
    const ctx = this.ensure();
    // Glide (~20 ms) instead of jumping: a dragged slider would otherwise zipper.
    // Mirrors the Kotlin ThreeBandEq smoothing.
    const t = ctx.currentTime;
    for (const [node, db] of [[this.eqLow!, bass], [this.eqMid!, mid], [this.eqHigh!, treble]] as const) {
      node.gain.cancelScheduledValues(t);
      node.gain.setValueAtTime(node.gain.value, t);
      node.gain.setTargetAtTime(db, t, EQ_GLIDE_TAU_S);
    }
  }

  /** Decode an encoded audio file (WAV/MP3/…) to a mono Float32Array at the engine's
   *  sample rate — decodeAudioData resamples for us. Used to load drum-voice samples. */
  async decodeSample(bytes: ArrayBuffer): Promise<Float32Array> {
    const ctx = this.ensure();
    const audioBuf = await ctx.decodeAudioData(bytes);
    const channels = audioBuf.numberOfChannels;
    const n = audioBuf.length;
    const out = new Float32Array(n);
    for (let c = 0; c < channels; c++) {
      const data = audioBuf.getChannelData(c);
      for (let i = 0; i < n; i++) out[i] += data[i];
    }
    if (channels > 1) for (let i = 0; i < n; i++) out[i] /= channels;
    return out;
  }

  /** MODERN: one voice = bufferSource -> envGain (attack declick) -> panner ->
   *  modernMaster (dry) AND panner -> reverbSend -> reverbBus (wet).
   *  `startAt` (AudioContext seconds) defaults to "now" — used by playChord to
   *  stagger strum voices. */
  private playModernVoice(samples: Float32Array, pan: number, reverbSend: number, level: number, releaseMs: number, startAt?: number, gateSec?: number): void {
    if (samples.length === 0) return;
    const ctx = this.ensure();
    const buffer = ctx.createBuffer(1, samples.length, ctx.sampleRate);
    buffer.getChannelData(0).set(samples);
    this.playModernSampleVoice(buffer, 1, pan, reverbSend, level, releaseMs, startAt, gateSec);
  }

  /** MODERN voice graph shared by synth and sampled voices; a sampled voice is
   *  re-pitched via `playbackRate` (1 = a synth-rendered buffer, as recorded). */
  private playModernSampleVoice(
    buffer: AudioBuffer,
    rate: number,
    pan: number,
    reverbSend: number,
    level: number,
    releaseMs: number,
    startAt?: number,
    gateSec?: number,
  ): void {
    const ctx = this.ensure();
    const startT = startAt ?? ctx.currentTime;

    const src = ctx.createBufferSource();
    src.buffer = buffer;
    src.playbackRate.value = rate;

    const peak = level * this.voiceLevel;
    const env = ctx.createGain();
    env.gain.setValueAtTime(0, startT);
    env.gain.linearRampToValueAtTime(peak, startT + 0.003);
    let stopAt: number | undefined;
    if (gateSec !== undefined) {
      // Gated (Timbre.gated): hold, then fade over releaseMs and stop — no ring-over.
      const endT = startT + Math.max(0.01, gateSec);
      env.gain.setValueAtTime(peak, endT);
      env.gain.linearRampToValueAtTime(0, endT + releaseMs / 1000);
      stopAt = endT + releaseMs / 1000 + 0.01;
    }

    const panner = ctx.createStereoPanner();
    panner.pan.value = pan;

    const send = ctx.createGain();
    send.gain.value = reverbSend;

    src.connect(env);
    env.connect(panner);
    panner.connect(this.modernMaster!);
    panner.connect(send);
    send.connect(this.reverbBus!);

    const entry: ActiveVoice = { src, env, releaseMs, pitched: true };
    src.onended = () => {
      this.active.delete(entry);
      src.disconnect();
      env.disconnect();
      panner.disconnect();
      send.disconnect();
    };
    this.active.add(entry);
    src.start(startT);
    if (stopAt !== undefined) src.stop(stopAt);
  }

  /** A gated timbre is dry; every other voice takes the Sound's reverb send. */
  private sendFor(timbre: Timbre): number { return timbre.gated ? 0 : this.voiceReverbSend; }

  /** The bank recording nearest [midi] and the playback rate that retunes it there. */
  private bankVoice(bank: SampleBank, midi: number): [AudioBuffer, number] {
    const root = nearestRoot(bank.roots, midi);
    return [bank.buffers.get(root)!, pitchRate(midi, root)];
  }

  playNote(midiNote: number, durationMillis = 1500, timbre: Timbre = Timbres.Guitar): void {
    if (midiNote < 0 || midiNote > 127) return;
    const synth = this.ensureSynth();
    if (this.currentBank) {
      const [buffer, rate] = this.bankVoice(this.currentBank, midiNote);
      this.playModernSampleVoice(
        buffer,
        rate,
        panForMidi(midiNote),
        this.sendFor(timbre),
        // Samples ignore the synth's amplitude param, so map it to voice level
        // (0.6 = the Timbre default = unity) — keeps per-timbre level differences
        // (e.g. the ear-training root boost) audible on samples.
        timbre.amplitude / 0.6,
        timbre.releaseMs,
        undefined,
        gateFor(timbre, durationMillis),
      );
      return;
    }
    const samples = synth.synthesize(midiNote, durationMillis / 1000, randomSeed(), timbre.damping, timbre.amplitude, brightnessFor(timbre), brightnessTauFor(timbre));
    this.playModernVoice(samples, panForMidi(midiNote), this.sendFor(timbre), 1.0, timbre.releaseMs, undefined, gateFor(timbre, durationMillis));
  }

  playFrequency(freqHz: number, durationMillis = 1500, timbre: Timbre = Timbres.Guitar): void {
    if (freqHz <= 0) return;
    const synth = this.ensureSynth();
    if (this.currentBank) {
      // Exact pitch, not the nearest MIDI note: the tuner's reference tone must honour
      // the A4 setting (432 / 445 Hz ...) on a sampled sound too. Mirrors Kotlin
      // SampleSource.forFrequency.
      const root = nearestRoot(this.currentBank.roots, nearestMidiForFreq(freqHz));
      const buffer = this.currentBank.buffers.get(root)!;
      const rate = frequencyRate(freqHz, root);
      // amplitude → level (0.6 = unity); see playNote
      this.playModernSampleVoice(buffer, rate, 0, this.voiceReverbSend, timbre.amplitude / 0.6, timbre.releaseMs);
      return;
    }
    const samples = synth.synthesizeFrequency(freqHz, durationMillis / 1000, randomSeed(), timbre.damping, timbre.amplitude, 0.6, brightnessTauFor(timbre));
    this.playModernVoice(samples, 0, this.voiceReverbSend, 1.0, timbre.releaseMs);
  }

  // bassBoost (0 = off): the lowest-pitched note is scaled by (1 + bassBoost),
  // tapering linearly to no boost at the top note, so a voicing's low strings sit
  // fuller.
  // `when` (AudioContext seconds, review C5): onset of string 0 on the audio clock — a
  // chord loop places every bar sample-accurately; omitted/past = now. `noteGains`
  // (index-aligned with midiNotes, D5): per-note level multipliers, e.g. the ear
  // trainer's tonic lift inside the one strummed chord. Mirrors Kotlin playChordAt.
  playChord(
    midiNotes: ReadonlyArray<number>, strumDelayMillis = 40, sustainMillis = 2000, timbre: Timbre = Timbres.Guitar,
    bassBoost = 0, when?: number, noteGains?: ReadonlyArray<number>,
  ): void {
    const synth = this.ensureSynth();
    const keep: number[] = [];
    midiNotes.forEach((m, i) => { if (m >= 0 && m <= 127) keep.push(i); });
    const notes = keep.map((i) => midiNotes[i]);
    const mult = keep.map((i) => noteGains?.[i] ?? 1);
    if (notes.length === 0) return;
    const ctx = this.ensure();
    const strumDelaySeconds = strumDelayMillis / 1000;
    const level = 1 / Math.sqrt(notes.length);
    const minMidi = Math.min(...notes), maxMidi = Math.max(...notes);
    const span = Math.max(1, maxMidi - minMidi);
    // Fresh noise per strike (Kotlin seeds with nanoTime): a constant seed made every
    // repeat of a note sound bit-identical.
    const seedBase = randomSeed();
    const bank = this.currentBank;
    const gate = gateFor(timbre, sustainMillis);
    // A4: synthesize EVERY string first, then read the clock and schedule. Reading
    // currentTime before the (synchronous) synthesis loop made string 0 start late by the
    // synthesis time while later strings kept their absolute times, shortening the first gap.
    const synthBuffers: (Float32Array | undefined)[] = notes.map((midi, i) => bank ? undefined
      : synth.synthesize(midi, sustainMillis / 1000, seedBase + i, timbre.damping, timbre.amplitude, brightnessFor(timbre), brightnessTauFor(timbre)));
    const t0 = when !== undefined && when > ctx.currentTime ? when : ctx.currentTime;
    const starts = strumStartTimes(t0, notes.length, strumDelaySeconds);
    notes.forEach((midi, i) => {
      const startAt = starts[i];
      const boost = (1 + bassBoost * ((maxMidi - midi) / span)) * mult[i];
      const samples = synthBuffers[i];
      if (samples === undefined) {
        const [buffer, rate] = this.bankVoice(bank!, midi);
        // amplitude → level (0.6 = unity); see playNote
        this.playModernSampleVoice(buffer, rate, panForMidi(midi), this.sendFor(timbre), level * boost * (timbre.amplitude / 0.6), timbre.releaseMs, startAt, gate);
        return;
      }
      this.playModernVoice(samples, panForMidi(midi), this.sendFor(timbre), level * boost, timbre.releaseMs, startAt, gate);
    });
  }

  /** The AudioContext clock (seconds) — the timebase for [playSamples]' `when`. */
  now(): number {
    return this.ensure().currentTime;
  }

  /** The AudioContext sample rate (Hz) — for offline DSP like the pandeiro EQ. */
  get sampleRate(): number {
    return this.ensure().sampleRate;
  }

  /** Set the melodic-instrument output level (0..1). See [voiceLevel]. */
  setVoiceLevel(level: number): void {
    this.voiceLevel = Math.min(1, Math.max(0, level));
  }

  /**
   * What actually governs touch-to-sound delay in the browser, for the in-app readout.
   *
   * `baseLatency` is the buffering the browser's own audio graph adds; `outputLatency` also
   * includes the OS and the output device, so it is the number that matches what you hear.
   * Both are seconds; both may be 0/undefined on browsers that don't implement them.
   * A Bluetooth output adds 150-400 ms that no code change can remove.
   */
  latencyReport(): { sampleRate: number; baseMs: number; outputMs: number; state: string } {
    const ctx = this.ensure();
    const out = (ctx as AudioContext & { outputLatency?: number }).outputLatency;
    return {
      sampleRate: ctx.sampleRate,
      baseMs: (ctx.baseLatency ?? 0) * 1000,
      outputMs: (out ?? 0) * 1000,
      state: ctx.state,
    };
  }

  /** Play a pre-rendered one-shot buffer (e.g. a percussion voice), scaled by [gain].
   *  [when] (AudioContext seconds, from [now]) schedules the start sample-accurately;
   *  omitted/past values start immediately. Always dry (no panner/reverb send) — keeps
   *  drums punchy — but still passes through the soft clip via modernMaster. */
  playSamples(samples: Float32Array, gain = 1, when = 0, chokeKey?: string): void {
    if (samples.length === 0) return;
    const ctx = this.ensure();
    // Drum one-shots are cached, immutable arrays: wrap each in an AudioBuffer once
    // instead of allocating + copying a new one on every hit.
    let buffer = this.sampleBuffers.get(samples);
    if (!buffer || buffer.sampleRate !== ctx.sampleRate) {
      buffer = ctx.createBuffer(1, samples.length, ctx.sampleRate);
      buffer.getChannelData(0).set(samples);
      this.sampleBuffers.set(samples, buffer);
    }
    const src = ctx.createBufferSource();
    src.buffer = buffer;
    const g = ctx.createGain();
    g.gain.value = gain;
    src.connect(g);
    g.connect(this.modernMaster!);
    const entry: ActiveVoice = { src };
    src.onended = () => {
      this.active.delete(entry);
      src.disconnect();
      g.disconnect();
    };
    this.active.add(entry);
    const start = when > ctx.currentTime ? when : ctx.currentTime;
    // Self-choke: fade the PREVIOUS same-key sample out at this hit's onset
    // (a pandeiro hand damps the old stroke when the new one lands). Hits on a
    // key are scheduled in time order, so the last stored entry is the one ringing.
    if (chokeKey !== undefined) {
      const prev = this.chokeTails.get(chokeKey);
      if (prev) {
        try {
          prev.gain.gain.setValueAtTime(prev.gain.gain.value, Math.max(start - 0.002, ctx.currentTime));
          prev.gain.gain.linearRampToValueAtTime(0, start + 0.012);
          prev.src.stop(start + 0.02);
        } catch { /* already ended */ }
      }
      this.chokeTails.set(chokeKey, { src, gain: g });
    }
    src.start(when > ctx.currentTime ? when : 0);
  }

  /** Drum voices are hard-stopped. Note/chord
   *  voices (which carry an envelope) instead get a short release ramp so the
   *  cutoff doesn't click — mirrors AudioTrackEngine.stop() -> VoiceMixer.releaseAll(). */
  stop(): void {
    const now = this.ctx ? this.ctx.currentTime : 0;
    for (const v of this.active) this.silenceVoice(v, now);
    this.active.clear();
    this.chokeTails.clear();
  }

  /** Damp whatever is still ringing on the PITCHED bus — every note/chord voice —
   *  leaving drums, the metronome and any other sample voice untouched.
   *
   *  Needed because `sustainMillis` is only honoured by the synthesized voices: a
   *  sampled instrument plays its buffer to the end, so the previous chord of a
   *  progression rings straight through the next one and smears the harmony you are
   *  trying to identify. Sequencers call this at each new chord onset; a caller that
   *  WANTS layering (a test note over a held triad) simply doesn't.
   *
   *  Fades out, never hard-cuts. Mirrors AudioTrackEngine.chokeChords() ->
   *  VoiceMixer.releaseGroup(PITCHED_GROUP). */
  chokeChords(when?: number): void {
    const now = this.ctx ? this.ctx.currentTime : 0;
    // `when` (C5): a scheduled chord loop damps the previous chord exactly at the next
    // one's onset; only voices already started or queued now are affected.
    const t = when !== undefined && when > now ? when : now;
    for (const v of this.active) {
      if (!v.pitched) continue;
      if (t > now) this.silenceVoiceAt(v, t);
      else this.silenceVoice(v, now);
      this.active.delete(v);
    }
  }

  /** Release a MODERN voice at a FUTURE time `t` (its gain at `t` is not known yet, so
   *  glide from whatever it is then toward 0 with a ~releaseMs/3 time constant). */
  private silenceVoiceAt(v: ActiveVoice, t: number): void {
    if (!v.env) { try { v.src.stop(t); } catch { /* already stopped */ } return; }
    const rel = (v.releaseMs ?? 20) / 1000;
    try {
      v.env.gain.cancelScheduledValues(t);
      v.env.gain.setTargetAtTime(0, t, rel / 3);
    } catch { /* already stopped */ }
    try { v.src.stop(t + 2 * rel + 0.005); } catch { /* already stopped */ }   // e^-6: inaudible
  }

  /** Ramp one voice to silence: MODERN voices (which carry an envelope) get a short
   *  release so the cutoff doesn't click; dry drum voices are hard-stopped.
   *  Mirrors AudioTrackEngine.stop() -> VoiceMixer.releaseAll(). */
  private silenceVoice(v: ActiveVoice, now: number): void {
    if (v.env) {
      const rel = (v.releaseMs ?? 20) / 1000;
      try {
        const g = v.env.gain;
        const current = g.value;
        g.cancelScheduledValues(now);
        g.setValueAtTime(current, now);
        g.linearRampToValueAtTime(0, now + rel);
      } catch {
        /* already stopped */
      }
      try {
        v.src.stop(now + rel + 0.005);
      } catch {
        /* already stopped */
      }
    } else {
      try {
        v.src.stop();
      } catch {
        /* already stopped */
      }
      v.src.disconnect();
    }
  }

  private ensureSynth(): PluckedSynth {
    this.ensure();
    return this.synth!;
  }
}

/** Ramp an AudioParam linearly from wherever it is now to [to] over [dur] seconds. */
function rampParam(p: AudioParam, to: number, t: number, dur: number): void {
  p.cancelScheduledValues(t);
  p.setValueAtTime(p.value, t);
  p.linearRampToValueAtTime(to, t + dur);
}

/** Seconds after which a gated voice is released (undefined = let it ring). */
function gateFor(timbre: Timbre, durationMillis: number): number | undefined {
  return timbre.gated ? durationMillis / 1000 : undefined;
}

/** Gated voices lose their high harmonics faster — a rounder, softer tone. Mirrors
 *  PitchedVoices.brightnessFor (0.6 guitar, 0.25 soft). */
export function brightnessFor(timbre: Timbre): number {
  return timbre.gated ? 0.25 : 0.6;
}

/** The timbre's brightness time constant (s), defaulting like Kotlin Timbre.brightnessTauSec. */
export function brightnessTauFor(timbre: Timbre): number {
  return timbre.brightnessTauSec ?? DEFAULT_BRIGHTNESS_TAU_SEC;
}

/** Absolute start times of a strum: string i at `startNow + i * strumDelaySec`. playChord
 *  reads `startNow` only AFTER every string's buffer is synthesized (A4), so string 0 no
 *  longer starts late by the synthesis time while the rest keep their absolute times. */
export function strumStartTimes(startNow: number, count: number, strumDelaySec: number): number[] {
  const out: number[] = [];
  for (let i = 0; i < count; i++) out.push(startNow + i * strumDelaySec);
  return out;
}
