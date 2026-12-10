// Per-note level multipliers for WebAudioEngine.playChord's `noteGains` (review D5).
// Mirror of audio/src/main/kotlin/app/guitar/audio/ChordGains.kt.

export const ChordGains = {
  /** The chord bus's bass emphasis for `midi` in a voicing spanning lo..hi (same formula
   *  as playChord). */
  bassBoost(midi: number, lo: number, hi: number, bassBoost: number): number {
    return 1 + bassBoost * ((hi - midi) / Math.max(1, hi - lo));
  },

  /** Gains that make ONE strummed chord sound like the old two-call "tonic boost": the
   *  tonic as loud as a lone note at `tonicAmp`, every other note as loud as it was in a
   *  chord of the remaining notes at `chordAmp`. One chord keeps the strum spacing. */
  tonicEmphasis(midis: ReadonlyArray<number>, tonicIdx: number, bassBoost: number, tonicAmp: number, chordAmp: number): number[] {
    const n = midis.length;
    if (n === 0 || tonicIdx < 0 || tonicIdx >= n) return midis.map(() => 1);
    const lo = Math.min(...midis);
    const hi = Math.max(...midis);
    const rest = midis.filter((_, i) => i !== tonicIdx);
    const rLo = rest.length > 0 ? Math.min(...rest) : lo;
    const rHi = rest.length > 0 ? Math.max(...rest) : hi;
    return midis.map((m, i) => {
      const all = ChordGains.bassBoost(m, lo, hi, bassBoost);
      if (i === tonicIdx) return tonicAmp / chordAmp * Math.sqrt(n) / all;
      return Math.sqrt(n / (n - 1)) * ChordGains.bassBoost(m, rLo, rHi, bassBoost) / all;
    });
  },
};
