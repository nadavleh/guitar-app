// Area "goldens" of the web parity checks (backend review G2).
// Run alone: npm run verify -- goldens
//
// tools/goldens/*.json are written by the KOTLIN theory engine
// (./gradlew.bat :theory:emitGoldens; GoldensTest keeps them fresh). Each file holds its
// own inputs next to the Kotlin outputs; this area feeds the same inputs to the TS engine
// and asserts it reproduces every value EXACTLY (numbers with ===, doubles included —
// the files store the shortest decimal that round-trips, so JSON.parse yields the very
// same IEEE value). A failure names the first differing path; fix the side that is
// wrong (usually the port) — never loosen the comparison.

import { readFileSync } from "node:fs";
import { check } from "./harness";
import {
  QUALITIES, parseChord, parseChordFull, effectiveQuality, inversionOf, impliesTone,
  ChordShape, ChordShapeGenerator, VoicingStyle, cavaquinhoVoicingPool, bestPath, pathCost,
  Tuning, standard, dropD, cavaqDgbd, cavaqDgbe,
  SwingModel, swingOffset, slotMsExact, swungOnsetMsExact, swungSlotMs, PercussionMeter,
  PercussionCatalog, PercussionInstrument, PercussionPattern, BuiltinPattern, BUILTIN_PATTERNS, STUDY_PATTERNS,
  PRESET_TRACKS, encodePresetTrack, BUILTIN_BLOCKS, DrumBlock, materializedTemplate,
  CagedBox, CagedMode, ScaleSubset, PRACTICE_RUN, boxWindow, explorePositions, triadRun,
  Progression, WorkoutSession,
  WORKOUT_MASTER_GOALS, WORKOUT_PHASES, WORKOUT_PROFILE, WORKOUT_BOTTLENECKS, WORKOUT_GLOBAL_RULES,
  WORKOUT_SESSION_FRAME, WORKOUT_MASTERY_RULE, WORKOUT_HARMONIZATION_LADDER, WORKOUT_TIME_SCALING,
  WORKOUT_EXPECTED_PROGRESS, WORKOUT_BERKLEE, WORKOUT_FUTURE_GOALS, WORKOUT_TRAIN_DRILLS, WORKOUT_MONTHS,
  WORKOUT_WEEKS, WORKOUT_REVISION_NOTES,
} from "../../src/theory";

// eslint-disable-next-line @typescript-eslint/no-explicit-any
export type Golden = any;

export function load(name: string): Golden {
  return JSON.parse(readFileSync(new URL(`../../tools/goldens/${name}`, import.meta.url), "utf8"));
}

export const show = (v: unknown): string => {
  const s = JSON.stringify(v);
  return s === undefined ? String(v) : s.length > 160 ? s.slice(0, 160) + "…" : s;
};

/** First path at which `got` (TS) differs from `want` (Kotlin), or null when equal. */
function firstDiff(got: unknown, want: unknown, path: string): string | null {
  if (Array.isArray(got) && Array.isArray(want)) {
    if (got.length !== want.length) return `${path}: length ${got.length}, Kotlin ${want.length} (TS ${show(got)} / KT ${show(want)})`;
    for (let i = 0; i < got.length; i++) {
      const d = firstDiff(got[i], want[i], `${path}[${i}]`);
      if (d !== null) return d;
    }
    return null;
  }
  if (got !== null && want !== null && typeof got === "object" && typeof want === "object" && !Array.isArray(got) && !Array.isArray(want)) {
    const g = got as Record<string, unknown>;
    const w = want as Record<string, unknown>;
    const gk = Object.keys(g).sort();
    const wk = Object.keys(w).sort();
    if (gk.join() !== wk.join()) return `${path}: keys ${gk.join(",")} vs Kotlin ${wk.join(",")}`;
    for (const k of wk) {
      const d = firstDiff(g[k], w[k], `${path}.${k}`);
      if (d !== null) return d;
    }
    return null;
  }
  return got === want ? null : `${path}: TS ${show(got)} vs Kotlin ${show(want)}`;
}

/** One check per section: counts cases, reports the first few differences. */
export class Section {
  private readonly fails: string[] = [];
  private n = 0;
  constructor(private readonly name: string) {}
  eq(label: string, got: unknown, want: unknown): void {
    this.n++;
    const d = firstDiff(got, want, "");
    if (d !== null) this.fails.push(`${label}${d}`);
  }
  run(body: (sec: Section) => void): void {
    try {
      body(this);
    } catch (e) {
      this.fails.push(`crashed: ${e instanceof Error ? (e.stack ?? e.message) : String(e)}`);
    }
    const f = this.fails;
    for (const extra of f.slice(1, 6)) console.error(`      also: ${extra}`);
    check(`goldens ${this.name} (${this.n} cases)${f.length > 0 ? `: ${f.length} differ; first ${f[0]}` : ""}`, f.length === 0);
  }
}

export const TUNINGS: Record<string, Tuning> = { standard, dropD, cavaqDgbd, cavaqDgbe };

export const shapeRow = (s: ChordShape): unknown[] => [s.chordName, [...s.frets], s.cagedShape, s.templateName];

export const swingModel = (name: string): SwingModel => SwingModel[name as keyof typeof SwingModel];

export function run(): void {

  // ---- Chord symbols: the quality table and the parser ----
  new Section("chord_symbols").run((sec) => {
    const g = load("chord_symbols.json");
    sec.eq("qualities", [...QUALITIES.values()].map((q) => [q.symbol, [...q.intervals]]), g.qualities);
    for (const row of g.parses) {
      const p = parseChordFull(row.sym);
      const got = p === null ? { sym: row.sym, ok: false } : {
        sym: row.sym, ok: true,
        root: p.root,
        quality: p.quality.symbol,
        bass: p.bass,
        effective: effectiveQuality(p).symbol,
        effectiveIntervals: [...effectiveQuality(p).intervals],
        inversion: inversionOf(p),
        impliesTone: impliesTone(p),
      };
      sec.eq(`parse ${show(row.sym)}`, got, row);
    }
  });

  // ---- Chord shapes (generator: canonical tables, brute force, cavaquinho) ----
  const shapeCases = (file: string): void => {
    new Section(file).run((sec) => {
      const g = load(file);
        for (const c of g.cases) {
        const [tuning, style, root, q, range] = c.in as [string, string, number, string, [number, number] | null];
        const gen = new ChordShapeGenerator(4, true, 3, style === "Shell" ? VoicingStyle.Shell : VoicingStyle.Standard);
        const shapes = gen.shapesFor(root, QUALITIES.get(q)!, TUNINGS[tuning], g.frets, range ?? undefined);
        sec.eq(`${show(c.in)}`, shapes.map(shapeRow), c.shapes);
      }
      for (const c of g.pools ?? []) {
        const [tuning, root, q] = c.in as [string, number, string];
        sec.eq(`pool ${show(c.in)}`, cavaquinhoVoicingPool(root, QUALITIES.get(q)!, TUNINGS[tuning], g.frets).map(shapeRow), c.shapes);
      }
    });
  };
  shapeCases("chord_shapes_guitar.json");
  shapeCases("chord_shapes_brute.json");
  shapeCases("chord_shapes_cavaquinho.json");

  // ---- Voice leading: Viterbi bestPath over real candidate pools ----
  new Section("voice_leading").run((sec) => {
    const g = load("voice_leading.json");
    const candidatesFor = (sym: string, tuning: string): ChordShape[] => {
      const p = parseChord(sym);
      if (p === null) return [];
      const t = TUNINGS[tuning];
      return t.openStrings.length === 4
        ? cavaquinhoVoicingPool(p[0], p[1], t, g.frets)
        : new ChordShapeGenerator().shapesFor(p[0], p[1], t, g.frets);
    };
    for (const c of g.cases) {
      const chords = c.chords as string[];
      const cands = chords.map((s) => candidatesFor(s, c.tuning));
      const pick = bestPath(cands, c.loop, c.fixedFirst, c.keys ? chords : null);
      const path = pick.map((k, i) => (k === null ? null : cands[i][k]));
      const got = {
        tuning: c.tuning, chords, loop: c.loop, keys: c.keys, fixedFirst: c.fixedFirst,
        candidateCounts: cands.map((x) => x.length),
        pick,
        frets: path.map((s) => (s === null ? null : [...s.frets])),
        cost: pathCost(path, c.loop),
      };
      sec.eq(`${c.tuning} ${chords.join(" ")} loop=${c.loop} keys=${c.keys} fixed=${c.fixedFirst}`, got, c);
    }
  });

  // ---- Swing timing tables ----
  new Section("swing").run((sec) => {
    const g = load("swing.json");
    for (const o of g.offsets) {
      const m = swingModel(o.model);
      sec.eq(`offsets ${o.model}`, (o.rows as [number, number[]][]).map(([p]) =>
        [p, [0, 1, 2, 3].map((pos) => swingOffset(pos, p / 100, m))]), o.rows);
    }
    for (const c of g.cases) {
      const [bars, beats, unit, div] = c.meter as number[];
      const meter = new PercussionMeter(bars, beats, unit, div);
      const m = swingModel(c.model);
      const n = meter.totalSlots;
      const label = `${c.meter.join("/")} ${c.model} ${c.swing}% ${c.bpm}bpm`;
      sec.eq(`${label} slotMsExact`, slotMsExact(c.bpm, div), c.slotMsExact);
      sec.eq(`${label} onsetsExact`, Array.from({ length: n + 1 }, (_, k) => swungOnsetMsExact(k, c.bpm, c.swing, meter, m)), c.onsetsExact);
      sec.eq(`${label} slotMs`, Array.from({ length: n }, (_, k) => swungSlotMs(k, c.bpm, c.swing, meter, m)), c.slotMs);
    }
  });

  // ---- Drum grooves: catalog, built-in beats, phrase library, built-in blocks ----
  new Section("grooves").run((sec) => {
    const g = load("grooves.json");
    const instrumentJson = (i: PercussionInstrument) => ({
      id: i.id, name: i.displayName, voices: i.voices.map((v) => [v.glyph, v.displayName]), selfChoke: i.selfChoke ?? false,
    });
    const patternJson = (p: PercussionPattern) => ({
      encoded: p.encode(),
      meter: [p.meter.bars, p.meter.beatsPerBar, p.meter.beatUnit, p.meter.division],
      tracks: p.instruments.map((i) => ({ id: i.id, name: i.displayName, row: [...p.grid.get(i.id)!] })),
      trackSwing: p.instruments.filter((i) => p.trackSwing.has(i.id)).map((i) => [i.id, p.trackSwing.get(i.id)!]),
      trackVolume: p.instruments.filter((i) => p.trackVolume.has(i.id)).map((i) => [i.id, p.trackVolume.get(i.id)!]),
    });
    const builtin = (b: BuiltinPattern) => ({
      name: b.name, bpm: b.bpm ?? null, pattern: patternJson(b.pattern), opening: b.opening ? patternJson(b.opening) : null,
    });
    sec.eq("catalog", PercussionCatalog.ALL.map(instrumentJson), g.catalog);
    sec.eq("defaultKit", PercussionCatalog.DEFAULT_KIT.map((i) => i.id), g.defaultKit);
    sec.eq("builtins", BUILTIN_PATTERNS.map(builtin), g.builtins);
    sec.eq("study", STUDY_PATTERNS.map(builtin), g.study);
    sec.eq("presets", PRESET_TRACKS.map((p) => ({
      label: p.label, instrument: p.instrument.id, template: [...p.template], swing: p.swing ?? 0, note: p.note ?? "",
      addsReturnDownbeat: p.addsReturnDownbeat ?? false, encoded: encodePresetTrack(p),
    })), g.presets);
    sec.eq("blocks", BUILTIN_BLOCKS.map((enc) => {
      const b = DrumBlock.decode(enc);
      if (b === null) return { encoded: enc, decoded: null };
      return {
        encoded: enc, name: b.name, phraseCount: b.phraseCount, reencoded: b.encode(),
        tracks: b.tracks.map((t) => ({
          instrument: t.instrument.id,
          opening: t.opening?.label ?? null,
          cells: t.cells.map((c) => c?.label ?? null),
          played: t.cells.map((_, c) => {
            const tpl = materializedTemplate(t.cells[c], t.cells[(c - 1 + b.phraseCount) % b.phraseCount]);
            return tpl === null ? null : [...tpl];
          }),
        })),
      };
    }), g.blocks);
    // Decoding the Kotlin encoding and re-encoding must give it back unchanged.
    for (const b of [...g.builtins, ...g.study]) {
      const p = PercussionPattern.decode(b.pattern.encoded);
      sec.eq(`decode/encode ${b.name}`, p === null ? null : p.encode(), b.pattern.encoded);
    }
  });

  // ---- CAGED: practice run, box windows, Explore positions, triad run ----
  new Section("caged").run((sec) => {
    const g = load("caged.json");
    const t = TUNINGS[g.tuning];
    sec.eq("practiceRun", PRACTICE_RUN.map((d) => [d.box, d.mode, d.subset, d.pattern]), g.practiceRun);
    sec.eq("windows", (g.windows as [number, string][]).map(([tonic, box]) => {
      const [lo, hi] = boxWindow(tonic, CagedBox[box as keyof typeof CagedBox], t);
      return [tonic, box, lo, hi];
    }), g.windows);
    for (const e of g.explore) {
      const ps = explorePositions(e.tonic, CagedMode[e.mode as keyof typeof CagedMode], ScaleSubset[e.subset as keyof typeof ScaleSubset], t);
      sec.eq(`explore ${e.tonic} ${e.mode} ${e.subset}`, ps.map((p) => [p.index, p.box, p.pattern, p.firstFret, p.lastFret,
        p.notes.map((n) => [n.position.stringIndex, n.position.fret, n.interval, n.isRoot])]), e.positions);
    }
    sec.eq("triads", (g.triads as [number, unknown][]).map(([tonic]) => [tonic, triadRun(tonic, t).map(({ quality, shape }) =>
      [quality, [...shape.strings], [...shape.frets], shape.bassInterval, shape.inversion])]), g.triads);
  });

  // ---- Ear workout curriculum (data, field by field) ----
  new Section("ear_workout").run((sec) => {
    const g = load("ear_workout.json");
    const progression = (p: Progression | undefined) => (p === undefined ? null : {
      mode: p.mode, degrees: [...p.degrees], dominantBars: [...(p.dominantBars ?? [])].sort((a, b) => a - b),
    });
    const session = (s: WorkoutSession) => ({
      number: s.number, title: s.title,
      song: s.song === null ? null : { title: s.song.title, artist: s.song.artist, version: s.song.version ?? null },
      songNote: s.songNote ?? null, caveat: s.caveat ?? "", focus: s.focus, quality: s.quality, melody: s.melody,
      harmonization: s.harmonization, passGoal: s.passGoal, spoiler: s.spoiler ?? "", loop: progression(s.loop),
    });
    const got: Record<string, unknown> = {
      masterGoals: WORKOUT_MASTER_GOALS, phases: WORKOUT_PHASES, profile: WORKOUT_PROFILE,
      bottlenecks: WORKOUT_BOTTLENECKS, globalRules: WORKOUT_GLOBAL_RULES, sessionFrame: WORKOUT_SESSION_FRAME,
      masteryRule: WORKOUT_MASTERY_RULE, harmonizationLadder: WORKOUT_HARMONIZATION_LADDER,
      timeScaling: WORKOUT_TIME_SCALING, expectedProgress: WORKOUT_EXPECTED_PROGRESS, berklee: WORKOUT_BERKLEE,
      futureGoals: WORKOUT_FUTURE_GOALS, trainDrills: WORKOUT_TRAIN_DRILLS,
      months: WORKOUT_MONTHS.map((m) => ({
        number: m.number, title: m.title, phase: m.phase, objective: m.objective, vocabulary: m.vocabulary,
        scope: m.scope, harmonizationRule: m.harmonizationRule, melodyStage: m.melodyStage, trainFocus: m.trainFocus,
        project: m.project,
        exam: { timeLimit: m.exam.timeLimit, requirements: [...m.exam.requirements], passStandard: m.exam.passStandard },
      })),
      weeks: WORKOUT_WEEKS.map((w) => ({
        week: w.week, month: w.month, title: w.title, prediction: w.prediction, notGraded: [...w.notGraded],
        sessions: w.sessions.map(session),
      })),
      revisionNotes: WORKOUT_REVISION_NOTES,
    };
    for (const k of Object.keys(g)) sec.eq(k, got[k], g[k]);
    sec.eq("sections", Object.keys(got).sort(), Object.keys(g).sort());
  });
}

