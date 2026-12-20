// YIN pitch detection (de Cheveigné & Kawahara, 2002), ported from
// audio/.../PitchDetector.kt. Returns the fundamental in Hz, or null.

export class PitchDetector {
  constructor(
    public readonly sampleRate = 44100,
    public readonly threshold = 0.15,
    public readonly minFreq = 50,
    public readonly maxFreq = 1500,
  ) {}

  detect(samples: Float32Array): number | null {
    if (samples.length < 32) return null;
    const tauMin = Math.max(Math.floor(this.sampleRate / this.maxFreq), 2);
    const tauMax = Math.min(Math.floor(this.sampleRate / this.minFreq), Math.floor(samples.length / 2) - 1);
    if (tauMin >= tauMax) return null;

    // Step 1: difference function d(tau) = sum_{j<W} (x[j] - x[j+tau])^2, W = N - tauMax,
    // expanded to E0 + E(tau) - 2 r(tau): prefix sums for the energies, FFT for the
    // cross-correlation r. O(N log N) instead of O(W * tauMax); same values up to
    // rounding (review F4). Mirror of Kotlin.
    const diff = new Float32Array(tauMax + 1);
    const n = samples.length;
    const w = n - tauMax;
    const prefix = new Float64Array(n + 1);
    for (let i = 0; i < n; i++) prefix[i + 1] = prefix[i] + samples[i] * samples[i];
    const r = crossCorrelation(samples, w);
    const e0 = prefix[w];
    for (let tau = 1; tau <= tauMax; tau++) {
      const d = e0 + (prefix[tau + w] - prefix[tau]) - 2 * r[tau];
      diff[tau] = d > 0 ? d : 0;
    }

    // Step 2: cumulative mean normalized difference.
    const cmnd = new Float32Array(tauMax + 1);
    cmnd[0] = 1;
    let running = 0;
    for (let tau = 1; tau <= tauMax; tau++) {
      running += diff[tau];
      cmnd[tau] = running === 0 ? 1 : (diff[tau] * tau) / running;
    }

    // Step 3: absolute threshold, then walk down to the local minimum.
    let pitchTau = -1;
    let tau = tauMin;
    while (tau < tauMax) {
      if (cmnd[tau] < this.threshold) {
        while (tau + 1 < tauMax && cmnd[tau + 1] < cmnd[tau]) tau++;
        pitchTau = tau;
        break;
      }
      tau++;
    }
    if (pitchTau === -1) {
      let minIdx = tauMin;
      let minVal = cmnd[tauMin];
      for (let t = tauMin + 1; t <= tauMax; t++) {
        if (cmnd[t] < minVal) {
          minVal = cmnd[t];
          minIdx = t;
        }
      }
      if (minVal > 0.5) return null;
      pitchTau = minIdx;
    }

    // Step 4: parabolic interpolation.
    const refined = this.parabolicInterpolation(cmnd, pitchTau);
    return this.sampleRate / refined;
  }

  private parabolicInterpolation(d: Float32Array, t: number): number {
    if (t < 1 || t >= d.length - 1) return t;
    const s0 = d[t - 1];
    const s1 = d[t];
    const s2 = d[t + 1];
    const denom = 2 * s1 - s0 - s2;
    return denom === 0 ? t : t + (0.5 * (s2 - s0)) / denom;
  }
}

/** r[tau] = sum_{j<w} x[j] * x[j+tau] for tau in [0, n - w], by FFT. The size only needs
 *  to reach n: x[0, w) is zero-padded, so j + tau < n never wraps. Mirror of Kotlin. */
function crossCorrelation(x: Float32Array, w: number): Float64Array {
  const n = x.length;
  let l = 1;
  while (l < n) l <<= 1;
  const ar = new Float64Array(l);
  const ai = new Float64Array(l);
  const br = new Float64Array(l);
  const bi = new Float64Array(l);
  for (let i = 0; i < w; i++) ar[i] = x[i];
  for (let i = 0; i < n; i++) br[i] = x[i];
  fft(ar, ai, false);
  fft(br, bi, false);
  for (let k = 0; k < l; k++) {
    const re = ar[k] * br[k] + ai[k] * bi[k];
    const im = ar[k] * bi[k] - ai[k] * br[k];
    ar[k] = re;
    ai[k] = im;
  }
  fft(ar, ai, true);
  return ar;
}

/** In-place iterative radix-2 complex FFT; `inverse` also scales by 1/L. */
function fft(re: Float64Array, im: Float64Array, inverse: boolean): void {
  const l = re.length;
  let j = 0;
  for (let i = 1; i < l; i++) {
    let bit = l >> 1;
    while ((j & bit) !== 0) { j ^= bit; bit >>= 1; }
    j ^= bit;
    if (i < j) {
      const tr = re[i]; re[i] = re[j]; re[j] = tr;
      const ti = im[i]; im[i] = im[j]; im[j] = ti;
    }
  }
  for (let len = 2; len <= l; len <<= 1) {
    const ang = (2 * Math.PI / len) * (inverse ? 1 : -1);
    const wr = Math.cos(ang);
    const wi = Math.sin(ang);
    const half = len >> 1;
    for (let i = 0; i < l; i += len) {
      let cr = 1;
      let ci = 0;
      for (let k = 0; k < half; k++) {
        const ur = re[i + k];
        const ui = im[i + k];
        const vr = re[i + k + half] * cr - im[i + k + half] * ci;
        const vi = re[i + k + half] * ci + im[i + k + half] * cr;
        re[i + k] = ur + vr; im[i + k] = ui + vi;
        re[i + k + half] = ur - vr; im[i + k + half] = ui - vi;
        const ncr = cr * wr - ci * wi;
        ci = cr * wi + ci * wr;
        cr = ncr;
      }
    }
  }
  if (inverse) for (let i = 0; i < l; i++) { re[i] /= l; im[i] /= l; }
}
