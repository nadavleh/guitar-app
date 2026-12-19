// Pure scheduling rules of the drum looper and the block player, and the cavaquinho
// progression looper's voicing — lifted out of their state classes (review G1) so the
// timing, the block's opening / return rules and the voice-led loop are checkable without
// an audio engine.
//
// Mirror of Kotlin theory/.../DrumPlayback.kt (objects DrumPlayback, CavaqProgVoicing).

import { PitchClass, Tuning, stringCount, tuningsEqual } from "./core";
import { CavaqSequence, cavaqSequenceGripsIn } from "./cavaqSequences";
import { cavaqDgbd } from "./tunings";
import { ChordQuality, ChordShape, ChordShapeGenerator, cavaquinhoVoicingPool, parseChord } from "./chords";
import { ResolvedChord, resolveNamed } from "./eartraining";
import { cavaqDropOpenStringCopies } from "./cavaqForms";
import { bestPath } from "./voiceLeading";
import { BlockTrack, materializedTemplate } from "./drumBlocks";
import {
  PercussionMeter, PresetTrack, SwingModel, PERCUSSION_ACCENT, PERCUSSION_DYN, PERCUSSION_DYN_FACTORS,
  slotMsExact, swungOnsetMsExact, swungSlotMsExact,
} from "./percussion";

/** The swing a looper track plays with: the global swing overrides when nonzero. */
export function drumPlaybackTrackSwing(globalSwing: number, trackSwing: number): number {
  return globalSwing > 0 ? globalSwing : trackSwing;
}

/** Prefix sums (ms) of how far a track's swung slots run from the master clock's: entry k
 *  is the onset shift of slot k (≤ 0 = the track anticipates). The track term uses the
 *  TRACK's swing + model, the master term the global ones. Length slots + 1. */
export function drumPlaybackOnsetDeltaPrefix(
  meter: PercussionMeter, bpm: number, slots: number,
  trackSwing: number, trackModel: SwingModel, swing: number, model: SwingModel,
): Float64Array {
  const prefix = new Float64Array(slots + 1);
  for (let k = 0; k < slots; k++) {
    prefix[k + 1] = prefix[k] + (swungSlotMsExact(k, bpm, trackSwing, meter, trackModel) - swungSlotMsExact(k, bpm, swing, meter, model));
  }
  return prefix;
}

/** What block `track` plays at ABSOLUTE column `colIndex` of a `cols`-column loop: its
 *  OPENING at column 0 (if set), its cells afterwards; nothing before the start. */
export function blockPhraseAt(track: BlockTrack, colIndex: number, cols: number): PresetTrack | null {
  if (colIndex < 0) return null;
  if (colIndex === 0 && track.opening) return track.opening;
  return track.cells[colIndex % cols] ?? null;
}

/** The 16-slot template `track` plays at absolute column `colIndex`: the return rule reads
 *  what actually sounded in the column before. */
export function blockLaneTemplate(track: BlockTrack, colIndex: number, cols: number): (number | null)[] | null {
  const phrase = blockPhraseAt(track, colIndex, cols);
  return phrase ? materializedTemplate(phrase, blockPhraseAt(track, colIndex - 1, cols)) : null;
}

/** A block hit's offset (ms) from its straight 16th: the phrase's own swung onset from the
 *  column start minus the straight slot's. */
export function blockHitOffsetMs(slot: number, bpm: number, swing: number, meter: PercussionMeter): number {
  return swungOnsetMsExact(slot, bpm, swing, meter) - swungOnsetMsExact(0, bpm, swing, meter) -
    slot * slotMsExact(bpm, meter.division);
}

/** The voice index of a stored cell value. */
export function drumCellVoice(raw: number): number { return raw % PERCUSSION_ACCENT; }

/** Gain of a stored cell value at `master`: accents ~1.4×, dynamics 100/75/50/25 %. */
export function drumCellGain(raw: number, master: number): number {
  const accented = Math.floor(raw / PERCUSSION_ACCENT) % 10 === 1;
  const dyn = Math.floor(raw / PERCUSSION_DYN);
  return master * (accented ? 1.4 : 1) * PERCUSSION_DYN_FACTORS[dyn];
}

// ---- cavaquinho progression looper voicing ----

const cavaqGen = new ChordShapeGenerator();

function minFret(sh: ChordShape): number {
  const fs = sh.frets.filter((f): f is number => f !== null);
  return fs.length ? Math.min(...fs) : 0;
}

/** All candidate grips of a chord: on a 4-string tuning the comprehensive pool (complete +
 *  rootless + no-5th shell), otherwise the CAGED generator. */
export function cavaqProgVoicings(root: PitchClass, q: ChordQuality, tuning: Tuning, maxFret: number): ChordShape[] {
  return stringCount(tuning) === 4
    ? cavaquinhoVoicingPool(root, q, tuning, maxFret)
    : cavaqGen.shapesFor(root, q, tuning, maxFret);
}

/** The first chord's grips, low → high on the neck, without open-string copies. */
export function cavaqProgFirstShapes(resolved: readonly ResolvedChord[], tuning: Tuning, maxFret: number): ChordShape[] {
  const first = resolved[0];
  if (!first) return [];
  const parsed = parseChord(first.symbol);
  if (!parsed) return [];
  return cavaqDropOpenStringCopies(cavaqProgVoicings(parsed[0], parsed[1], tuning, maxFret)
    .slice()
    .sort((a, b) => minFret(a) - minFret(b)));
}

/** Positions the sequence offers (>= 1). */
export function cavaqProgPositionCount(resolved: readonly ResolvedChord[], tuning: Tuning, maxFret: number): number {
  return Math.max(cavaqProgFirstShapes(resolved, tuning, maxFret).length, 1);
}

/** A sequence's fixed grips in `key` as shapes (null per bar = voice-led), or null when it
 *  has none or `tuning` is not the DGBD cavaquinho they are written for. */
export function cavaqProgPinned(seq: CavaqSequence, key: PitchClass, tuning: Tuning, maxFret: number): (ChordShape | null)[] | null {
  if (!tuningsEqual(tuning, cavaqDgbd)) return null;
  const grips = cavaqSequenceGripsIn(seq, key, maxFret);
  if (!grips) return null;
  return resolveNamed(seq.prog, key).map((rc, i) => {
    const g = grips[i];
    const parsed = parseChord(rc.symbol);
    if (!g || !parsed) return null;
    return new ChordShape({ chordName: rc.symbol, root: parsed[0], quality: parsed[1], frets: g, tuning, templateName: "song" });
  });
}

/** The loop solved at once (Viterbi): bar 0 at `positionIndex`, the wrap-around charged, a
 *  returning chord keeping its grip. Null for an unplayable chord. A bar with a `pinned`
 *  grip plays exactly that grip. */
export function cavaqProgShapes(
  resolved: readonly ResolvedChord[], tuning: Tuning, positionIndex: number, maxFret: number,
  pinned: readonly (ChordShape | null)[] | null = null,
): (ChordShape | null)[] {
  const pin0 = pinned?.[0] ?? null;
  const starts = pin0 ? [pin0] : cavaqProgFirstShapes(resolved, tuning, maxFret);
  const cands: ChordShape[][] = resolved.map((rc, i) => {
    const pin = pinned?.[i] ?? null;
    if (pin) return [pin];
    const parsed = parseChord(rc.symbol);
    if (!parsed) return [];
    return i === 0 ? starts : cavaqProgVoicings(parsed[0], parsed[1], tuning, maxFret);
  });
  const fixed = starts.length > 0 && cands.length > 0 && cands[0].length > 0
    ? Math.min(Math.max(positionIndex, 0), starts.length - 1)
    : null;
  const pick = bestPath(cands, true, fixed, resolved.map((rc) => rc.symbol));
  return pick.map((k, i) => (k === null ? null : cands[i][k]));
}
