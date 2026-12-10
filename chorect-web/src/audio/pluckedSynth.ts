// Karplus-Strong plucked-string synthesis, ported from audio/.../PluckedSynth.kt.
//
// Pure math, no Web Audio dependency — it just renders a Float32Array of samples.
// The Kotlin version seeds kotlin.random.Random for reproducible per-voice noise;
// we use a small seeded mulberry32 RNG to keep chord voices decorrelated the same way.

/** Small seeded PRNG in [0, 1) — shared with percussionSynth.ts. */
export function mulberry32(seed: number): () => number {
  let a = seed >>> 0;
  return () => {
    a |= 0;
    a = (a + 0x6d2b79f5) | 0;
    let t = Math.imul(a ^ (a >>> 15), 1 | a);
    t = (t + Math.imul(t ^ (t >>> 7), 61 | t)) ^ t;
    return ((t ^ (t >>> 14)) >>> 0) / 4294967296;
  };
}

export function midiToFreq(midiNote: number): number {
  return 440.0 * Math.pow(2.0, (midiNote - 69) / 12.0);
}

/** Time constant (s) of the brightness envelope when the caller gives none. */
export const DEFAULT_BRIGHTNESS_TAU_SEC = 0.5;
/** Pitch at which `damping` keeps its old meaning (per-period loop gain): E2. */
export const DECAY_REF_HZ = 82.40689;
/** T60 ∝ f^−TILT: higher strings ring somewhat shorter, as on a real guitar. */
export const DECAY_PITCH_TILT = 0.3;
/** Upper bound on the per-period loop gain (stability / no endless ring). */
export const MAX_LOOP_GAIN = 0.9995;
/** Lower end of the allpass fractional delay δ (keeps C well inside (−1, 1)). */
const DELTA_MIN = 0.1;

/** Integer part `n` of the delay line and the loop allpass coefficient. */
export interface LoopTuning {
  readonly n: number;
  readonly delta: number;
  readonly allpassCoef: number;
}

/**
 * Splits the loop delay D = sampleRate/freq into the delay line length n and the allpass
 * delay δ, with D = n − 0.5 + δ (the averager averages taps n and n−1) and δ in [0.1, 1.1).
 * C is the exact phase-delay solution at the fundamental ω: sin((1−δ)ω/2) / sin((1+δ)ω/2).
 * Mirrors PluckedSynth.loopTuning (Kotlin).
 */
export function loopTuning(sampleRate: number, freqHz: number): LoopTuning {
  const d = sampleRate / freqHz;
  const n = Math.max(Math.floor(d + 0.5 - DELTA_MIN), 2);
  const delta = d + 0.5 - n;
  const w = (2.0 * Math.PI * freqHz) / sampleRate;
  const allpassCoef = Math.sin(((1.0 - delta) * w) / 2.0) / Math.sin(((1.0 + delta) * w) / 2.0);
  return { n, delta, allpassCoef };
}

/** T60 (s) at the reference pitch implied by a per-period loop gain `damping`. */
export function t60AtReference(damping: number): number {
  if (damping >= 1.0) return Number.POSITIVE_INFINITY;
  if (damping <= 0.0) return 0.0;
  return -3.0 / (DECAY_REF_HZ * Math.log10(damping));
}

/** Per-period loop gain at freqHz: 10^(−3 / (f · T60(f))), T60(f) = T60ref·(f/fref)^−0.3, clamped. */
export function loopGainFor(freqHz: number, damping: number): number {
  const t60Ref = t60AtReference(damping);
  if (t60Ref === 0.0) return 0.0;
  if (!Number.isFinite(t60Ref)) return MAX_LOOP_GAIN;
  const t60 = t60Ref * Math.pow(freqHz / DECAY_REF_HZ, -DECAY_PITCH_TILT);
  return Math.min(Math.pow(10.0, -3.0 / (freqHz * t60)), MAX_LOOP_GAIN);
}

export class PluckedSynth {
  constructor(public readonly sampleRate = 48000) {}

  synthesize(
    midiNote: number,
    durationSec: number,
    seed = 1,
    damping = 0.997,
    amplitude = 0.6,
    brightnessDecay = 1.0,
    brightnessTauSec = DEFAULT_BRIGHTNESS_TAU_SEC,
  ): Float32Array {
    return this.synthesizeFrequency(midiToFreq(midiNote), durationSec, seed, damping, amplitude, brightnessDecay, brightnessTauSec);
  }

  synthesizeFrequency(
    freqHz: number,
    durationSec: number,
    seed = 1,
    damping = 0.997,
    amplitude = 0.6,
    brightnessDecay = 1.0,
    brightnessTauSec = DEFAULT_BRIGHTNESS_TAU_SEC,
  ): Float32Array {
    if (freqHz <= 0) throw new Error(`freq must be > 0, got ${freqHz}`);
    if (durationSec <= 0) throw new Error(`duration must be positive, got ${durationSec}`);

    // Fractional-delay tuning (A1): the averager delays n − 0.5 samples, a first-order allpass
    // in the loop supplies the rest, so the loop delay is exactly sampleRate / freq.
    const { n, allpassCoef: apC } = loopTuning(this.sampleRate, freqHz);
    // Decay as a T60 (A2): `damping` is the per-period loop gain at E2; other pitches get the
    // gain that gives the same T60 with a mild f^−0.3 tilt. (Mirrors PluckedSynth.kt.)
    const loopGain = loopGainFor(freqHz, damping);

    // Excitation: shaped noise + pluck-position comb + one-pole lowpass.
    const rng = mulberry32(seed);
    const raw = new Float64Array(n);
    for (let i = 0; i < n; i++) raw[i] = rng() * 2.0 - 1.0;
    const pluck = Math.max(Math.floor(n / 4), 1);
    const buf = new Float64Array(n);
    let warm = 0.0;
    const warmCoef = 0.55;
    let maxAbs = 1e-9;
    for (let i = 0; i < n; i++) {
      const combed = raw[i] - 0.9 * raw[(i - pluck + n) % n];
      warm = warmCoef * combed + (1.0 - warmCoef) * warm;
      buf[i] = warm;
      const a = Math.abs(warm);
      if (a > maxAbs) maxAbs = a;
    }
    const norm = 1.0 / maxAbs;
    for (let i = 0; i < n; i++) buf[i] *= norm;

    // Karplus-Strong delay loop.
    // Extra one-pole lowpass on top of the classic KS output: its smoothing coefficient
    // (`extra`) falls from 1 toward brightnessDecay with time constant brightnessTauSec
    // when brightnessDecay < 1.0, so high harmonics die faster than the fundamental
    // (bright attack, warmer tail). At brightnessDecay = 1.0, `extra` is always 1.0,
    // so `lp = cur` (no extra smoothing).
    // Body (fused into the same pass): blend in a low-passed copy for more bottom end.
    const numSamples = Math.max(Math.floor(this.sampleRate * durationSec), 1);
    const output = new Float32Array(numSamples);
    let idx = 0;
    let lp = 0.0;
    let body = 0.0;
    const bodyCoef = 0.12;
    const bodyMix = 0.32;
    const bright = Math.min(1, Math.max(0, brightnessDecay));
    // Brightness envelope driven by elapsed time (A3), not by fraction of the note.
    const brightDecayPerSample = Math.exp(-1.0 / (this.sampleRate * Math.max(brightnessTauSec, 1e-3)));
    let brightEnv = 1.0; // exp(−t/τ), advanced by one multiply per sample
    let apIn = 0.0;
    let apOut = 0.0;
    for (let i = 0; i < numSamples; i++) {
      const nextIdx = idx + 1 === n ? 0 : idx + 1;
      const cur = buf[idx];
      const nxt = buf[nextIdx];
      // extra = bright + (1 − bright)·exp(−t/τ): starts at 1 (no smoothing), settles at `bright`.
      const extra = bright + (1.0 - bright) * brightEnv;
      brightEnv *= brightDecayPerSample;
      lp = extra * cur + (1.0 - extra) * lp;
      const avg = 0.5 * (cur + nxt);
      const ap = apC * avg + apIn - apC * apOut; // first-order allpass: fractional delay δ
      apIn = avg;
      apOut = ap;
      buf[idx] = loopGain * ap;
      idx = nextIdx;
      body = bodyCoef * lp + (1.0 - bodyCoef) * body;
      output[i] = amplitude * ((1.0 - bodyMix) * lp + bodyMix * body);
    }

    // Release fade-out so the note ends silently. A long (up to 350 ms, or 30% of the
    // note if shorter) SMOOTHSTEP ramp — the old 50 ms linear fade cut the still-ringing
    // string audibly short; this tapers it like a natural decay. (Mirrors PluckedSynth.kt.)
    const fadeSamples = Math.max(1, Math.min(Math.floor(this.sampleRate * 0.35), Math.floor(numSamples * 0.3)));
    for (let i = 0; i < fadeSamples; i++) {
      const t = i / fadeSamples;
      output[numSamples - 1 - i] *= t * t * (3 - 2 * t); // smoothstep: no corner at either end
    }
    return output;
  }
}
