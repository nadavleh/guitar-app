// Area "audio" of the web parity checks (split out of the old monolithic verify.ts).
// Run alone: npm run verify -- audio

import { CarMode, PercussionCatalog, voiceCount } from "../../src/theory";
import { synthClick, clickAt } from "../../src/app/woodClick";
import { PluckedSynth, midiToFreq, loopTuning, loopGainFor, DECAY_REF_HZ, MAX_LOOP_GAIN, PitchDetector, analyzePitch, PercussionSynth, panGains, nearestRoot, pitchRate, renderCueBeep,
  frequencyRate, nearestMidiForFreq, softClip, fillSoftClipCurve,
  SOFT_CLIP_KNEE, SOFT_CLIP_CEILING, SOFT_CLIP_RANGE,
  Timbres, SOFT_BRIGHTNESS_TAU_SEC, DEFAULT_BRIGHTNESS_TAU_SEC, brightnessFor, brightnessTauFor, strumStartTimes, ChordGains } from "../../src/audio";
import { check } from "./harness";

export function run(): void {

  // --- Pitch math: A4 @ 440 → MIDI 69, 0 cents ---
  const est = analyzePitch(440, 440);
  check("analyze(440) → midi 69", est.midi === 69);
  check("analyze(440) → ~0 cents", Math.abs(est.cents) < 0.01);

  // --- Karplus-Strong: bounded, finite output ---
  const synth = new PluckedSynth(44100);
  const buf = synth.synthesize(69, 0.5, 1, 0.997, 0.6);
  let bounded = true;
  for (const v of buf) if (!Number.isFinite(v) || Math.abs(v) > 0.61) bounded = false;
  check("synth output is finite & within amplitude", bounded && buf.length === 22050);

  // --- brightnessDecay default (1.0) is a provable no-op vs. the pre-existing 5-arg call ---
  const bufDefault = synth.synthesize(69, 0.5, 1, 0.997, 0.6, 1.0);
  check("brightnessDecay=1.0 is identical to omitting it", buf.length === bufDefault.length && buf.every((v, i) => v === bufDefault[i]));

  // --- A4: per-timbre brightness τ (mirrors KarplusStrongSourceTest.kt) ---
  check("Guitar timbre uses the default brightness τ", brightnessTauFor(Timbres.Guitar) === DEFAULT_BRIGHTNESS_TAU_SEC);
  check("Soft timbre carries its short brightness τ (0.2 s, = Kotlin)",
    SOFT_BRIGHTNESS_TAU_SEC === 0.2 && brightnessTauFor(Timbres.Soft) === SOFT_BRIGHTNESS_TAU_SEC && brightnessFor(Timbres.Soft) === 0.25);
  const softShort = synth.synthesize(64, 0.6, 5, Timbres.Soft.damping, Timbres.Soft.amplitude, 0.25, brightnessTauFor(Timbres.Soft));
  const softDefault = synth.synthesize(64, 0.6, 5, Timbres.Soft.damping, Timbres.Soft.amplitude, 0.25);
  check("Soft's short τ changes (darkens) the synth voice", softShort.some((v, i) => v !== softDefault[i]));
  // --- A4: strum onsets are exact multiples of the strum delay from one clock read ---
  const starts = strumStartTimes(10, 6, 0.04);
  check("strumStartTimes: string i at now + i·delay", starts.length === 6 && starts.every((t, i) => t === 10 + i * 0.04));

  // --- A1: fractional-delay tuning (mirrors PluckedSynthTest.kt). The old integer delay plus
  // the averager's uncompensated half-sample ran notes sharp by up to ~20 cents. Pitch is
  // estimated from the phase advance of the fundamental's Hann-windowed DFT bin between two
  // windows 50 ms apart (unambiguous to ±10 Hz, precise to hundredths of a cent). ---
  {
    const rate = 48000;
    const ks = new PluckedSynth(rate);
    let worstMidi = -1;
    let worstCents = 0;
    let allFinite = true;
    for (let m = 40; m <= 96; m++) {
      const f = midiToFreq(m);
      const out = ks.synthesize(m, 1.0);
      const hz = phaseFreqEstimate(out, rate, f, 9600, 4096, 2400);
      const cents = (1200 * Math.log(hz / f)) / Math.LN2;
      if (!Number.isFinite(cents)) allFinite = false;
      else if (worstMidi < 0 || Math.abs(cents) > Math.abs(worstCents)) { worstMidi = m; worstCents = cents; }
    }
    check(`synth MIDI 40..96 in tune within 2 cents (worst MIDI ${worstMidi}: ${worstCents.toFixed(3)} c)`,
      allFinite && Math.abs(worstCents) <= 2.0);

    let tuningOk = true;
    for (let m = 0; m <= 127; m++) {
      const f = midiToFreq(m);
      const t = loopTuning(rate, f);
      if (Math.abs(t.n - 0.5 + t.delta - rate / f) > 1e-9) tuningOk = false;
      if (t.delta < 0.1 - 1e-12 || t.delta >= 1.1 + 1e-12) tuningOk = false;
      if (!(Math.abs(t.allpassCoef) < 1.0)) tuningOk = false;
    }
    check("loopTuning: D = n − 0.5 + δ, δ in [0.1, 1.1), stable allpass", tuningOk);

    // --- A2: decay is a T60 with a mild pitch tilt; E2 keeps its old per-period gain ---
    check("loopGainFor keeps damping's meaning at E2", Math.abs(loopGainFor(DECAY_REF_HZ, 0.997) - 0.997) < 1e-12);
    let gainOk = true;
    for (let m = 0; m <= 127; m++) {
      const g = loopGainFor(midiToFreq(m), 0.997);
      if (!(g >= 0 && g <= MAX_LOOP_GAIN)) gainOk = false;
    }
    check("loopGainFor stays within [0, MAX_LOOP_GAIN]", gainOk);
    for (const damping of [0.997, 0.989]) {
      const t60s = [40, 52, 64, 76, 86].map((m) => measuredT60(ks, m, damping));
      const ratio = Math.max(...t60s) / Math.min(...t60s);
      check(`synth decay-time spread bounded (damping ${damping}: ratio ${ratio.toFixed(2)} < 20)`,
        Number.isFinite(ratio) && ratio < 20.0);
    }
    check("D6 rings past 1.4 s T60 (old per-period damping gave ~1 s)", measuredT60(ks, 86, 0.997) > 1.4);

    // --- A3: brightness envelope follows elapsed time, not the fraction of the note ---
    const shortNote = ks.synthesize(52, 0.5, 3, 0.997, 0.6, 0.6);
    const longNote = ks.synthesize(52, 2.0, 3, 0.997, 0.6, 0.6);
    let sameAttack = true;
    for (let i = 0; i < 4800; i++) if (shortNote[i] !== longNote[i]) sameAttack = false;
    check("first 100 ms of a 500 ms and a 2 s note are identical", sameAttack);
  }

  // --- Panner: constant-power stereo gains ---
  const [centerL, centerR] = panGains(0);
  check("panGains(0) center ≈ (0.7071, 0.7071)", Math.abs(centerL - 0.70710678) < 1e-6 && Math.abs(centerR - 0.70710678) < 1e-6);
  for (const p of [-1, -0.5, 0, 0.3, 1]) {
    const [l, r] = panGains(p);
    if (Math.abs(l * l + r * r - 1) >= 1e-9) { check(`panGains(${p}) constant power`, false); }
    else { check(`panGains(${p}) constant power`, true); }
  }
  const [hardLeftL, hardLeftR] = panGains(-1);
  check("panGains(-1) hard-left = (1, 0)", Math.abs(hardLeftL - 1) < 1e-9 && Math.abs(hardLeftR - 0) < 1e-9);

  // --- Sampled guitar voices: nearest-root selection + playback-rate math ---
  check("nearestRoot ties lower", nearestRoot([40, 44, 48], 42) === 40);
  check("pitchRate octave", pitchRate(72, 60) === 2);

  // --- A5: the tuner reference on a sampled sound honours A4 (mirrors SampleInstrumentTest) ---
  check("midiToFreq(69) = 440", midiToFreq(69) === 440);
  check("frequencyRate(432, 69) = 432/440", Math.abs(frequencyRate(432, 69) - 432 / 440) < 1e-12);
  check("frequencyRate(440, 69) = 1", Math.abs(frequencyRate(440, 69) - 1) < 1e-12);
  check("nearestMidiForFreq(432) = 69 (picks the A recording)", nearestMidiForFreq(432) === 69);
  check("nearestMidiForFreq clamps", nearestMidiForFreq(1) === 0 && nearestMidiForFreq(1e6) === 127);

  // --- B11: master soft clip — identity below the knee, smooth, bounded, odd ---
  let clipOk = true;
  for (let k = -80; k <= 80; k++) { const x = (k / 80) * SOFT_CLIP_KNEE; if (softClip(x) !== x) clipOk = false; }
  check("softClip is the identity below the knee", clipOk);
  let monotone = true, clipBounded = true, odd = true;
  let prevY = -Infinity;
  for (let x = -8; x <= 8; x += 0.001) {
    const y = softClip(x);
    if (y < prevY) monotone = false;
    if (Math.abs(y) > SOFT_CLIP_CEILING + 1e-12) clipBounded = false;
    if (softClip(-x) !== -y) odd = false;
    prevY = y;
  }
  check("softClip is monotone, odd and never exceeds the ceiling", monotone && clipBounded && odd);
  const eps = 1e-6;
  const slopeAtKnee = (softClip(SOFT_CLIP_KNEE + eps) - softClip(SOFT_CLIP_KNEE)) / eps;
  check("softClip slope is continuous at the knee (no hard corner)", Math.abs(slopeAtKnee - 1) < 1e-3);
  const curve = new Float32Array(8193);
  fillSoftClipCurve(curve);
  check("soft-clip curve: centre sample is 0", curve[4096] === 0);
  check("soft-clip curve spans ±RANGE", Math.abs(curve[8192] - softClip(SOFT_CLIP_RANGE)) < 1e-6 && Math.abs(curve[0] + softClip(SOFT_CLIP_RANGE)) < 1e-6);
  // A unit at 0.5 in → curve index for u = 0.5 / RANGE is the identity region.
  const idx = Math.round(((0.5 / SOFT_CLIP_RANGE + 1) / 2) * 8192);
  check("soft-clip curve is the identity at 0.5", Math.abs(curve[idx] - 0.5) < 1e-6);

  // --- YIN: detect a synthetic 220 Hz sine ---
  const sr = 44100;
  const sine = new Float32Array(2048);
  for (let i = 0; i < sine.length; i++) sine[i] = 0.8 * Math.sin((2 * Math.PI * 220 * i) / sr);
  const detected = new PitchDetector(sr).detect(sine);
  check("YIN detects 220 Hz sine within 2 Hz", detected !== null && Math.abs(detected - 220) < 2);

  // --- F4: FFT difference function keeps the accuracy: E2..E6 within ±1 cent (mirror of
  // Kotlin PitchDetectorAccuracyTest) ---
  let yinOk = true;
  for (const rate of [44100, 48000]) {
    const pd = new PitchDetector(rate);
    for (let midi = 40; midi <= 88; midi++) {
      const f = 440 * Math.pow(2, (midi - 69) / 12);
      const buf = new Float32Array(4096);
      for (let i = 0; i < buf.length; i++) buf[i] = 0.5 * Math.sin((2 * Math.PI * f * i) / rate + 0.3);
      const got = pd.detect(buf);
      if (got === null || Math.abs(1200 * Math.log2(got / f)) > 1) {
        yinOk = false;
        console.error(`    midi ${midi} @ ${rate}: ${got}`);
      }
    }
  }
  check("YIN finds E2..E6 within 1 cent at 44.1/48 kHz", yinOk);

  // --- Percussion synth: every catalog voice renders bounded, finite audio ---
  const psynth = new PercussionSynth(44100);
  let psOk = true;
  for (const inst of PercussionCatalog.ALL) {
    for (let v = 0; v < voiceCount(inst); v++) {
      const buf = psynth.synthesize(inst, v);
      if (buf.length === 0) psOk = false;
      for (const x of buf) if (!Number.isFinite(x) || Math.abs(x) > 1.001) psOk = false;
    }
  }
  check("every percussion voice renders finite, bounded audio", psOk);

  // --- Car-mode cue beep: same envelope as Kotlin CueBeep ---
  {
    const beep = renderCueBeep(CarMode.BEEP_HZ, CarMode.BEEP_MS, 44100, CarMode.BEEP_PEAK, CarMode.BEEP_ATTACK_MS);
    check("cue beep length is the requested duration", beep.length === Math.trunc(44100 * 140 / 1000));
    check("cue beep stays finite and within peak",
      beep.every((s) => Number.isFinite(s) && Math.abs(s) <= CarMode.BEEP_PEAK + 1e-6));
    check("cue beep attacks from silence (no onset click)", Math.abs(beep[0]) < 0.02);
    check("cue beep decays away", Math.abs(beep[beep.length - 1]) < 0.05 * CarMode.BEEP_PEAK);
    let loudest = 0;
    for (let i = 1; i < beep.length; i++) if (Math.abs(beep[i]) > Math.abs(beep[loudest])) loudest = i;
    check("cue beep peaks early (attack then decay)", loudest < beep.length * 0.15);
    let crossings = 0;
    for (let i = 1; i < beep.length; i++) if ((beep[i - 1] < 0) !== (beep[i] < 0)) crossings++;
    const expected = Math.trunc(2 * CarMode.BEEP_HZ * CarMode.BEEP_MS / 1000);
    check(`cue beep really is ${CarMode.BEEP_HZ}Hz (${crossings} crossings, expected ~${expected})`,
      Math.abs(crossings - expected) <= 4);
    check("cue beep of zero length is empty, not a throw",
      renderCueBeep(CarMode.BEEP_HZ, 0, 44100, CarMode.BEEP_PEAK, CarMode.BEEP_ATTACK_MS).length === 0);
  }

  // --- Clicks must be synthesised at the ENGINE's rate, not a hard-coded 44100 ---
  // Web built every click at 44100 and then declared the buffer at ctx.sampleRate, so on a
  // 48 kHz device each click played ~147 cents sharp and 8.8 % short. Kotlin always threaded
  // audio.sampleRate through. `sr` is now a required parameter; these pin that.
  check("synthClick length follows the sample rate",
    synthClick(2000, 45, 48000).length === Math.floor(48000 * 45 / 1000) &&
    synthClick(2000, 45, 44100).length === Math.floor(44100 * 45 / 1000));
  check("clickAt memoises per (freq, ms, rate)",
    clickAt(2000, 45, 48000) === clickAt(2000, 45, 48000) &&
    clickAt(2000, 45, 48000) !== clickAt(2000, 45, 44100));
  check("PercussionSynth defaults to Kotlin's FALLBACK_RATE, not 44100",
    new PercussionSynth().sampleRate === 48000);

  // --- D5: tonic emphasis inside ONE strummed chord reproduces the old note+chord levels ---
  // Mirror of Kotlin ChordAtFrameTest.
  {
    const midis = [48, 52, 55, 60];
    const g = ChordGains.tonicEmphasis(midis, 0, 0.4, 0.95, 0.62);
    const lvl = (i: number) => 0.62 / Math.sqrt(4) * ChordGains.bassBoost(midis[i], 48, 60, 0.4) * g[i];
    check("tonicEmphasis: tonic as loud as a lone 0.95 note", Math.abs(lvl(0) - 0.95) < 1e-9);
    check("tonicEmphasis: the rest as in the old 3-note chord",
      [1, 2, 3].every((i) => Math.abs(lvl(i) - 0.62 / Math.sqrt(3) * ChordGains.bassBoost(midis[i], 52, 60, 0.4)) < 1e-9));
    check("tonicEmphasis: no tonic = all 1", ChordGains.tonicEmphasis(midis, -1, 0.4, 0.95, 0.62).every((x) => x === 1));
  }
}

/** Complex Hann-windowed DFT of x at `freq` over `win` samples from `start` (absolute phase). */
function dftAt(x: Float32Array, sr: number, freq: number, start: number, win: number): [number, number] {
  let re = 0;
  let im = 0;
  for (let i = 0; i < win; i++) {
    const w = 0.5 - 0.5 * Math.cos((2 * Math.PI * i) / win);
    const ph = (2 * Math.PI * freq * (start + i)) / sr;
    const v = x[start + i] * w;
    re += v * Math.cos(ph);
    im -= v * Math.sin(ph);
  }
  return [re, im];
}

/** Frequency near f0 from the phase advance of the f0 DFT bin between two windows `hop` apart. */
function phaseFreqEstimate(x: Float32Array, sr: number, f0: number, start: number, win: number, hop: number): number {
  const [aRe, aIm] = dftAt(x, sr, f0, start, win);
  const [bRe, bIm] = dftAt(x, sr, f0, start + hop, win);
  const dphi = Math.atan2(bIm * aRe - bRe * aIm, bRe * aRe + bIm * aIm);
  return f0 + (dphi * sr) / (2 * Math.PI * hop);
}

/** Measured T60 (s) of the fundamental of a 2 s note: dB drop between 0.3 s and 1.3 s. */
function measuredT60(synth: PluckedSynth, midi: number, damping: number): number {
  const sr = synth.sampleRate;
  const out = synth.synthesize(midi, 2.0, 1, damping);
  const f = midiToFreq(midi);
  const [aRe, aIm] = dftAt(out, sr, f, Math.floor(0.3 * sr), 4096);
  const [bRe, bIm] = dftAt(out, sr, f, Math.floor(1.3 * sr), 4096);
  const dropDb = 20 * Math.log10(Math.hypot(aRe, aIm) / Math.hypot(bRe, bIm));
  return 60.0 / dropDb;
}
