// Area "goldensquiz" of the web parity checks (backend review G1).
// Run alone: npm run verify -- goldensquiz
//
// The logic lifted out of the state classes (ear-training quiz grading / drawing / misses,
// the ear settings codec, the saved-session codecs, the drum looper / block player rules,
// the cavaquinho Shapes forms and progression voicing) has Kotlin-written goldens in
// tools/goldens/ (GoldensQuiz.kt). This area feeds the same inputs to the TS port and
// asserts every value matches exactly — including WHICH random draws are made, in which
// order: each draw case carries the Kotlin draw log, replayed here by a strict Rng.

import { Golden, Section, load, show, TUNINGS, shapeRow, swingModel } from "./goldens";
import {
  Rng, PitchClass, QUALITIES, TrainingMode, ChordTypeLevel, Progression, ResolvedChord, MissedTake,
  encodeMissedTake, decodeMissedTake, IntervalDirection, IntervalSource, IntervalMiss, intervalMissStats,
  QuizBarGrader, QuizIntervalQuestion, quizBarIsDominant, quizDominantInPlay, quizCorrectExtLabel, quizExtOptions,
  quizExtOptionsForDegree, quizKeyboardKeys, quizKeyboardAnswer, quizScore, quizShouldRecordMiss, quizCanMarkWrong,
  quizMissedTake, quizDrillTake, quizDrillTonic, quizDrillResolve, quizDrillBarMidis, quizInversionCountOf,
  quizNextDrillInversion, quizClampDrillInversion, quizIntervalTonicMidi, quizIntervalActiveSteps, quizIntervalScore,
  quizIntervalMissToRecord, quizDrawInterval, quizDrawFlavor, quizDrawInversion, quizDrawAugDim, quizFreshQuestionMode,
  quizQuestionKey, quizPickDrillProgression, quizFlavorCandidates, quizFlavorQualityOptions, quizInvCount,
  quizInversionGuessCorrect, quizAugDimFamily, quizQualityMidis, quizN2cAnswerOptions, quizNearestMidiAboveChord,
  quizPushHistory, quizFlavorGuessCorrect, progressionKey,
  EAR_SETTING_BOOL_KEYS, encodeEarSettings, decodeEarSettings, EarSettingsPatch,
  Kv, encodeSambaSession, decodeSambaSession, decodeBlocksSession, encodeCavaqProgSession, decodeCavaqProgSession,
  cavaqProgClampPosition, SwingModel,
  PercussionMeter, blockHitOffsetMs, drumPlaybackOnsetDeltaPrefix, DrumBlock, blockPhraseAt, blockLaneTemplate,
  cavaqFormsFor, cavaqSequenceById, resolveNamed, cavaqProgPositionCount, cavaqProgShapes, resolveProgression,
} from "../../src/theory";

/** A strict Rng that replays a Kotlin draw log: ["i", bound, v] = nextInt(bound), ["b", v] =
 *  nextBoolean (the port draws it as int(2), 0 = true), ["d", k] = nextDouble = k / 1e6
 *  (the port draws int(1e6)). Throws on any mismatch; `done()` says the log was used up. */
function replay(log: Golden[]): Rng & { done(): boolean } {
  let i = 0;
  const next = (what: string) => {
    if (i >= log.length) throw new Error(`extra draw ${what} after ${log.length} logged`);
    return log[i++];
  };
  return {
    int(bound: number): number {
      const e = next(`int(${bound})`);
      if (e[0] === "i" && e[1] === bound) return e[2];
      if (e[0] === "b" && bound === 2) return e[1] ? 0 : 1;
      if (e[0] === "d" && bound === 1_000_000) return e[1];
      throw new Error(`draw ${i - 1}: port int(${bound}), Kotlin ${show(e)}`);
    },
    bool(): boolean {
      const e = next("bool()");
      if (e[0] !== "b") throw new Error(`draw ${i - 1}: port bool(), Kotlin ${show(e)}`);
      return e[1];
    },
    done: () => i === log.length,
  };
}

const prog = (p: Golden): Progression => ({ mode: p[0] as TrainingMode, degrees: p[1], dominantBars: p[2] });
const progJson = (p: Progression): unknown[] => [p.mode, [...p.degrees], [...(p.dominantBars ?? [])].sort((a, b) => a - b)];
const rc = (r: Golden): ResolvedChord => ({ symbol: r[0], romanLabel: r[1], root: r[2] as PitchClass });
const rcJson = (r: ResolvedChord): unknown[] => [r.symbol, r.romanLabel, r.root];
const encTake = (t: MissedTake | null): string | null => (t ? encodeMissedTake(t) : null);
const sorted = <T extends string | number>(xs: Iterable<T>): T[] => [...xs].sort((a, b) => (a < b ? -1 : a > b ? 1 : 0));

/** Kotlin SwingModel NAMES in a saved line → the port's enum values ("Brazilian" → "brazilian"). */
const tsModels = (text: string): string => text.replace(/(swingModel=|:)(Default|Hemiola|Brazilian|Static)\b/g,
  (_m, pre: string, name: string) => pre + swingModel(name));
const ktModel = (v: SwingModel | null): string | null =>
  v === null ? null : (Object.keys(SwingModel) as (keyof typeof SwingModel)[]).find((k) => SwingModel[k] === v) ?? null;

function patchJson(p: EarSettingsPatch): unknown {
  return {
    bools: EAR_SETTING_BOOL_KEYS.filter((k) => p.bools.has(k)).map((k) => [k, p.bools.get(k)]),
    bpm: p.bpm, carVolume: p.carVolume, level: p.level, tab: p.tab, source: p.source,
    intervalDirection: p.intervalDirection, intervalSource: p.intervalSource, intervalMode: p.intervalMode,
    advCategory: p.advCategory, fixedKeyPresent: p.fixedKeyPresent, fixedKey: p.fixedKey,
    flavorAllowed: p.flavorAllowed && sorted(p.flavorAllowed), invAllowed: p.invAllowed && sorted(p.invAllowed),
    augDimAllowed: p.augDimAllowed && sorted(p.augDimAllowed), intervalSteps: p.intervalSteps && sorted(p.intervalSteps),
  };
}

export function run(): void {
  const q = load("ear_quiz.json");

  // ---- progression challenge grading ----
  new Section("ear_quiz grading").run((sec) => {
    for (const c of q.grading) {
      const p = prog(c.prog);
      const resolved: ResolvedChord[] = c.resolved.map(rc);
      const n = p.degrees.length;
      const label = `${show(c.prog)} ${c.level}${c.mixAll ? " mix" : ""} `;
      sec.eq(label + "correctExt", p.degrees.map((_, i) => quizCorrectExtLabel(p, p.mode, resolved, i)), c.correctExt);
      sec.eq(label + "dominant", p.degrees.map((_, i) => quizBarIsDominant(p, p.mode, i)), c.dominant);
      sec.eq(label + "dominantInPlay", [false, true].map((h) => quizDominantInPlay(p.mode, h, p)), c.dominantInPlay);
      for (const g of c.guesses) {
        const gr = new QuizBarGrader(p, p.mode, resolved, c.needsExt, g.deg, g.ext, g.dom);
        sec.eq(label + show(g.deg) + show(g.ext) + show(g.dom), {
          deg: g.deg, ext: g.ext, dom: g.dom,
          barCorrect: Array.from({ length: n + 1 }, (_, i) => gr.barCorrect(i)),
          all: gr.allAnswered(), skip: gr.skipCreditCount(), auto: gr.autoMarkCount(),
        }, g);
      }
    }
  });

  new Section("ear_quiz options").run((sec) => {
    const o = q.options;
    for (const c of o.ext) {
      const [mode, level, mix, dom] = c.in as [TrainingMode, ChordTypeLevel, boolean, boolean];
      sec.eq(`ext ${show(c.in)}`, quizExtOptions(mode, level, mix, dom), c.out);
    }
    for (const c of o.perDegree) {
      const [mode, level, mix, dom] = c.in as [TrainingMode, ChordTypeLevel, boolean, boolean];
      sec.eq(`perDegree ${show(c.in)}`, [1, 2, 3, 4, 5, 6, 7].map((r) => quizExtOptionsForDegree(r, mode, level, mix, dom)), c.out);
    }
    for (const c of o.keyboardKeys) sec.eq(`keys ${show(c.in)}`, quizKeyboardKeys(c.in[0], c.in[1]), c.out);
    for (const c of o.keyboardAnswers) {
      const [rel, roman, ext, dominant, mode, comb, needs] = c.in;
      const a = quizKeyboardAnswer(rel, roman, ext, dominant, mode as TrainingMode, comb, needs);
      sec.eq(`answer ${show(c.in)}`, [a.degree, a.ext, a.label], c.out);
    }
  });

  new Section("ear_quiz scoring").run((sec) => {
    for (const c of q.scoring.score) sec.eq(`score ${show(c.in)}`, quizScore(c.in[0], new Set<number>(c.in[1])), c.out);
    for (const c of q.scoring.record) {
      const [special, index, total, rec, answers, active] = c.in;
      sec.eq(`record ${show(c.in)}`, [
        quizShouldRecordMiss(special, index, total, new Set<number>(rec), answers),
        quizCanMarkWrong(special, active, index, total, new Set<number>(rec)),
      ], c.out);
    }
  });

  // ---- misses: the exact rendition, and the drill that replays it ----
  new Section("ear_quiz misses").run((sec) => {
    const m = q.misses;
    for (const c of m.takes) {
      const [key, syms, voiced] = c.in;
      sec.eq(`take ${show(c.in)}`, encTake(quizMissedTake(key, syms, voiced)), c.encoded);
      if (c.encoded !== null) sec.eq(`take roundtrip ${show(c.in)}`, encTake(decodeMissedTake(c.encoded)), c.encoded);
    }
    for (const c of m.drills) {
      const p = prog(c.prog);
      const t = quizDrillTake(c.raw, p);
      const fresh: ResolvedChord[] = c.fresh.map(rc);
      const resolved = quizDrillResolve(fresh, p, t);
      const label = `drill ${show(c.prog)} ${show(c.raw)} `;
      sec.eq(label + "take", encTake(t), c.take);
      sec.eq(label + "tonic", quizDrillTonic(p, t), c.tonic);
      sec.eq(label + "fresh (port resolve)", resolveProgression(p, quizDrillTonic(p, t), ChordTypeLevel.Sevenths).map(rcJson), c.fresh);
      sec.eq(label + "resolved", resolved.map(rcJson), c.resolved);
      sec.eq(label + "invCounts", resolved.map((r) => quizInversionCountOf(r.symbol)), c.invCounts);
      for (const v of c.voicings) {
        sec.eq(label + show(v.inv), {
          inv: v.inv,
          midis: quizDrillBarMidis<number[]>(resolved, v.inv, c.shapes, t, (s) => s),
        }, v);
      }
    }
    for (const [cur, n, next, clamp] of m.inversionCycle) {
      sec.eq(`cycle ${cur}/${n}`, [quizNextDrillInversion(cur, n), quizClampDrillInversion(cur, n)], [next, clamp]);
    }
  });

  new Section("ear_quiz intervals").run((sec) => {
    const iv = q.intervals;
    sec.eq("tonicMidi", Array.from({ length: 12 }, (_, k) => quizIntervalTonicMidi(k)), iv.tonicMidi);
    for (const c of iv.active) sec.eq(`active ${show(c.in)}`, sorted(quizIntervalActiveSteps(new Set<number>(c.in[0]), new Set<number>(c.in[1]))), c.out);
    const qs: QuizIntervalQuestion[] = iv.log.map(([semitones, guess, answered, missRecorded]: Golden) => ({
      key: 0 as PitchClass, questionMode: TrainingMode.Major, semitones, ascending: true, step: null, guess, answered, missRecorded,
    }));
    sec.eq("score", Array.from({ length: qs.length + 1 }, (_, k) => quizIntervalScore(qs.slice(0, k))), iv.score);
    sec.eq("missToRecord", qs.map((x) => quizIntervalMissToRecord(x)), iv.missToRecord);
  });

  // ---- draws: same values, same draws, same order ----
  new Section("ear_quiz draws").run((sec) => {
    const d = q.draws;
    const missLists: IntervalMiss[][] = d.misses.map((l: Golden[]) =>
      l.map(([asked, ascending, guess, tonicMidi, dateMillis]) => ({ asked, ascending, guess, tonicMidi, dateMillis })));
    const drawn = <T>(label: string, log: Golden[], body: (r: Rng) => T): T | string => {
      const r = replay(log);
      try {
        const out = body(r);
        return r.done() ? out : `${label}: port made fewer draws than Kotlin`;
      } catch (e) { return `${label}: ${e instanceof Error ? e.message : String(e)}`; }
    };
    for (const c of d.interval) {
      const [source, dir, steps, unison, mi, prev] = c.in;
      sec.eq(`interval ${show(c.in)}`, drawn("interval", c.rng, (r) => {
        const x = quizDrawInterval(source as IntervalSource, dir as IntervalDirection, new Set<number>(steps), unison,
          intervalMissStats(missLists[mi]), prev, r);
        return [x.ascending, x.semitones, x.step];
      }), c.out);
    }
    for (const c of d.flavor) {
      const [fixed, maj, min, allowed] = c.in;
      sec.eq(`flavor ${show(c.in)}`, drawn("flavor", c.rng, (r) => {
        const x = quizDrawFlavor(fixed, maj, min, new Set<string>(allowed), r);
        return [x.key, x.mode, x.degree, x.quality];
      }), c.out);
    }
    for (const c of d.inversion) {
      sec.eq(`inversion ${show(c.in)}`, drawn("inversion", c.rng, (r) => {
        const x = quizDrawInversion(new Set<string>(c.in), r);
        return [x.root, x.quality, x.inversion];
      }), c.out);
    }
    for (const c of d.augDim) sec.eq(`augDim ${show(c.in)}`, drawn("augDim", c.rng, (r) => quizDrawAugDim(new Set<string>(c.in), r)), c.out);
    for (const c of d.modes) {
      const [maj, min, iii, fixed] = c.in;
      sec.eq(`modes ${show(c.in)}`, drawn("modes", c.rng, (r) => {
        const mode = quizFreshQuestionMode(maj, min, iii, r);
        return [mode, quizQuestionKey(fixed, r)];
      }), c.out);
    }
    for (const c of d.drill) {
      const [pool, last] = c.in;
      sec.eq(`drill ${show(c.in)}`, drawn("drill", c.rng, (r) => {
        const x = quizPickDrillProgression(pool, last, r);
        return x === null ? null : [x[0], progJson(x[1])];
      }), c.out);
      if (c.out !== null) sec.eq(`drill key ${show(c.out[0])}`, progressionKey(prog(c.out[1])), c.out[0]);
    }
  });

  new Section("ear_quiz misc").run((sec) => {
    const m = q.misc;
    for (const c of m.flavor) {
      const [mode, allowed] = c.in;
      const set = new Set<string>(allowed);
      sec.eq(`flavor candidates ${show(c.in)}`, quizFlavorCandidates(mode, set), c.candidates);
      sec.eq(`flavor options ${show(c.in)}`, [null, 1, 2, 3, 4, 5, 6, 7].map((dg) => quizFlavorQualityOptions(m.palette, mode, set, dg)), c.options);
    }
    sec.eq("invCount", m.invCount.map(([s]: Golden) => [s, quizInvCount(s)]), m.invCount);
    sec.eq("invCount covers QUALITIES", m.invCount.length, QUALITIES.size + 1);
    sec.eq("inversionGuess", m.inversionGuess.map(([qq, g, a]: Golden) => [qq, g, a, quizInversionGuessCorrect(g, qq, a)]), m.inversionGuess);
    sec.eq("augDimFamily", m.augDimFamily.map(([s]: Golden) => [s, quizAugDimFamily(s)]), m.augDimFamily);
    sec.eq("qualityMidis", m.qualityMidis.map(([r, s]: Golden) => [r, s, quizQualityMidis(r, s)]), m.qualityMidis);
    sec.eq("n2cOptions", quizN2cAnswerOptions(), m.n2cOptions);
    sec.eq("nearest", m.nearest.map(([pc, chord]: Golden) => [pc, chord, quizNearestMidiAboveChord(pc, chord)]), m.nearest);
    sec.eq("history", m.history.map((c: Golden) => {
      const [size, index] = c.in;
      const h = Array.from({ length: size }, (_, k) => k);
      const cursor = quizPushHistory(h, index, 99);
      return { in: c.in, out: [cursor, h.length, h[0], h[h.length - 1]] };
    }), m.history);
    sec.eq("flavorGuess", m.flavorGuess.map(([gd, gq, d, qq]: Golden) => [gd, gq, d, qq, quizFlavorGuessCorrect(gd, gq, d, qq)]), m.flavorGuess);
  });

  // ---- settings codec ----
  new Section("ear_settings").run((sec) => {
    const g = load("ear_settings.json");
    sec.eq("boolKeys", [...EAR_SETTING_BOOL_KEYS], g.boolKeys);
    for (const c of g.encode) {
      const s = c.in;
      sec.eq(`encode ${s.tab}`, encodeEarSettings({
        bools: new Map<string, boolean>(s.bools), bpm: s.bpm, carVolume: s.carVolume, level: s.level, tab: s.tab, source: s.source,
        intervalDirection: s.intervalDirection, intervalSource: s.intervalSource, intervalMode: s.intervalMode,
        advCategory: s.advCategory, fixedKey: s.fixedKey, flavorAllowed: new Set<string>(s.flavorAllowed),
        invAllowed: new Set<string>(s.invAllowed), augDimAllowed: new Set<string>(s.augDimAllowed),
        intervalSteps: new Set<number>(s.intervalSteps),
      }), c.out);
    }
    for (const c of g.decode) sec.eq(`decode ${show(c.in)}`, patchJson(decodeEarSettings(c.in)), c.out);
  });

  // ---- session codecs ----
  new Section("sessions").run((sec) => {
    const g = load("sessions.json");
    for (const [v, want] of g.kvInt) sec.eq(`Kv.int ${show(v)}`, Kv.int(v), want);
    for (const c of g.sambaEncode) {
      const [beat, name, bpm, swing, model, metro, tm] = c.in;
      sec.eq(`samba encode ${show(c.in)}`, encodeSambaSession({
        beat, name, bpm, swing, swingModel: swingModel(model), metronome: metro, lockLandscape: null,
        trackModels: new Map<string, SwingModel>(tm.map(([k, v]: [string, string]) => [k, swingModel(v)])),
      }), tsModels(c.out));
    }
    for (const c of g.sambaDecode) {
      const p = decodeSambaSession(tsModels(c.in));
      sec.eq(`samba decode ${show(c.in)}`, [p.beat, p.name, p.bpm, p.swing, ktModel(p.swingModel), p.metronome,
        p.trackModels === null ? null : [...p.trackModels.entries()].map(([k, v]) => [k, ktModel(v)])], c.out);
    }
    for (const c of g.blocksDecode) {
      const p = decodeBlocksSession(c.in);
      sec.eq(`blocks decode ${show(c.in)}`, [p.bpm, p.metronome, p.countIn], c.out);
    }
    for (const c of g.cavaqEncode) {
      const [sequenceId, key, transpose, bpm, position, formRoot, formQuality] = c.in;
      sec.eq(`cavaq encode ${show(c.in)}`, encodeCavaqProgSession({ sequenceId, key, transpose, bpm, position, formRoot, formQuality }), c.out);
    }
    for (const c of g.cavaqDecode) {
      const p = decodeCavaqProgSession(c.in);
      sec.eq(`cavaq decode ${show(c.in)}`, [p.sequenceId, p.key, p.transpose, p.bpm, p.position, p.formRoot, p.formQuality], c.out);
    }
    for (const [pos, n, want] of g.cavaqClamp) sec.eq(`clamp ${pos}/${n}`, cavaqProgClampPosition(pos, n), want);
  });

  // ---- drum looper / block player rules ----
  new Section("drum_playback").run((sec) => {
    const g = load("drum_playback.json");
    const m = new PercussionMeter();
    for (const [bpm, swing, offs] of g.offsets) {
      sec.eq(`offsets ${bpm}/${swing}`, Array.from({ length: 16 }, (_, sl) => blockHitOffsetMs(sl, bpm, swing, m)), offs);
    }
    for (const [bpm, ts, tm, gs, gm, prefix] of g.prefixes) {
      sec.eq(`prefix ${show([bpm, ts, tm, gs, gm])}`,
        [...drumPlaybackOnsetDeltaPrefix(m, bpm, m.totalSlots, ts, swingModel(tm), gs, swingModel(gm))], prefix);
    }
    for (const c of g.blocks) {
      const b = DrumBlock.decode(c.encoded);
      if (b === null) { sec.eq(`block ${show(c.encoded)}`, null, c.lanes); continue; }
      sec.eq(`block ${show(b.name)}`, b.tracks.map((t) => Array.from({ length: 2 * b.phraseCount + 1 }, (_, ci) => {
        const tpl = blockLaneTemplate(t, ci, b.phraseCount);
        return [blockPhraseAt(t, ci, b.phraseCount)?.label ?? null, tpl === null ? null : [...tpl]];
      })), c.lanes);
    }
  });

  // ---- cavaquinho Shapes forms (Kotlin sorts its bass keys; the port must agree) + loop voicing ----
  new Section("cavaq_forms").run((sec) => {
    const g = load("cavaq_forms.json");
    for (const c of g.forms) {
      const [tuning, root, qual] = c.in;
      const forms = cavaqFormsFor(root, QUALITIES.get(qual)!, TUNINGS[tuning], g.frets);
      sec.eq(`forms ${show(c.in)}`, forms.map((f) => [f.bass, shapeRow(f.shape), f.branches.map(shapeRow)]), c.forms);
    }
    for (const c of g.progVoicing) {
      const [tuning, id, key] = c.in;
      const seq = cavaqSequenceById(id);
      if (!seq) { sec.eq(`voicing ${show(c.in)}`, "missing sequence", id); continue; }
      const resolved = resolveNamed(seq.prog, key as PitchClass);
      const t = TUNINGS[tuning];
      sec.eq(`voicing ${show(c.in)}`, {
        positionCount: cavaqProgPositionCount(resolved, t, g.frets),
        positions: [0, 1, 2, 50].map((pos) => cavaqProgShapes(resolved, t, pos, g.frets).map((s) => (s ? [...s.frets] : null))),
      }, { positionCount: c.positionCount, positions: c.positions });
    }
  });
}
