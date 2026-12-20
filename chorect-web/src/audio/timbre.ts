// Tone-shaping parameters for PluckedSynth, ported from audio/.../Timbre.kt.

export interface Timbre {
  /** Sustain, as the Karplus-Strong loop gain per period at E2; the synth turns it into a T60
   *  and derives every pitch's loop gain from it (loopGainFor). Closer to 1.0 = longer. */
  readonly damping: number;
  /** Peak amplitude in [0, 1]. */
  readonly amplitude: number;
  /** Stereo position: -1 = hard left, 0 = center, 1 = hard right. */
  readonly pan: number;
  /** Fraction of this voice's signal sent to the reverb bus, in [0, 1]. */
  readonly reverbSend: number;
  /** Envelope release time in milliseconds when a voice is stopped. */
  readonly releaseMs: number;
  /** Short and dry: released after its duration even when it is a sample, no reverb
   *  send, and a darker synth tone. Mirrors Kotlin Timbre.gated. */
  readonly gated?: boolean;
  /** Time constant (s) of the synth's brightness envelope (PluckedSynth A3); omitted =
   *  DEFAULT_BRIGHTNESS_TAU_SEC (0.5). Soft uses a short one so its ~0.6 s notes still end
   *  dark. Mirrors Kotlin Timbre.brightnessTauSec. */
  readonly brightnessTauSec?: number;
}

/** τ for Soft: by the end of a 600 ms interval note exp(−3) ≈ 5 % of the bright part is
 *  left, close to the old fraction-of-note envelope's fully dark ending. Mirrors Kotlin
 *  Timbre.SOFT_BRIGHTNESS_TAU_SEC. */
export const SOFT_BRIGHTNESS_TAU_SEC = 0.2;

export const Timbres = {
  Guitar: { damping: 0.997, amplitude: 0.6, pan: 0, reverbSend: 0.03, releaseMs: 20 } as Timbre,
  Cavaquinho: { damping: 0.989, amplitude: 0.55, pan: 0, reverbSend: 0.03, releaseMs: 20 } as Timbre,
  Clarity: { damping: 0.997, amplitude: 0.62, pan: 0, reverbSend: 0.03, releaseMs: 20 } as Timbre,
  /** Interval trainer + song snippets: soft, short, no reverb. */
  Soft: { damping: 0.994, amplitude: 0.42, pan: 0, reverbSend: 0, releaseMs: 70, gated: true, brightnessTauSec: SOFT_BRIGHTNESS_TAU_SEC } as Timbre,
};
