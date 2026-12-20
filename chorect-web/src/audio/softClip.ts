// Master-bus soft clipper for the web engine (backend review B11). It replaces the
// DynamicsCompressorNode limiter, whose fixed look-ahead (Chromium: 6 ms,
// `kDefaultPreDelaySeconds` in its DynamicsCompressorKernel) delayed EVERY sound —
// a single fretboard tap included — while the mix it guards almost never reaches
// the ceiling. A WaveShaperNode with oversample "none" adds no latency at all.
//
// Transfer curve: identity up to KNEE, then a tanh knee that approaches CEILING
// (-0.5 dBFS, the Kotlin SoftLimiter ceiling) with a continuous slope, so quiet and
// normal material passes unchanged and only real overs are bent, never hard-clipped.
// (Android keeps its look-ahead limiter: Lockstep n/a — WebAudio node choice.)

export const SOFT_CLIP_KNEE = 0.8;
export const SOFT_CLIP_CEILING = 0.944;
/** Input span the curve covers: the shaper is fed x / RANGE, so |x| up to RANGE is shaped. */
export const SOFT_CLIP_RANGE = 4;

/** The transfer function: identity below the knee, smooth approach to the ceiling above it. */
export function softClip(x: number, knee = SOFT_CLIP_KNEE, ceiling = SOFT_CLIP_CEILING): number {
  const a = Math.abs(x);
  if (a <= knee) return x;
  const span = ceiling - knee;
  const y = knee + span * Math.tanh((a - knee) / span);
  return x < 0 ? -y : y;
}

/** Fill a WaveShaper curve: out[i] = softClip(RANGE * u) for u spanning -1..1. Use an odd
 *  length so u = 0 lands on a sample. The caller allocates the array (WaveShaperNode.curve
 *  wants a plain Float32Array). */
export function fillSoftClipCurve(out: Float32Array, range = SOFT_CLIP_RANGE): void {
  const n = out.length;
  for (let i = 0; i < n; i++) {
    const u = n === 1 ? 0 : (i / (n - 1)) * 2 - 1;
    out[i] = softClip(range * u);
  }
}
