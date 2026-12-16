// Area "earstate": the web EarTrainingState driven directly (backend review G1), with a
// fake audio engine, fake timers (setTimeout / Date.now) and a seeded Math.random — the
// state takes its deps by injection, so no browser is needed. Pins the flows the pure
// earQuiz functions are wired into: settings round trip, a missed question saving the
// EXACT rendition heard (key + per-bar pitches), the drill replaying that take verbatim,
// the Drill-list challenge source, and the interval miss record.
// Run alone: npm run verify -- earstate

import { check } from "./harness";
import { EarTrainingState, EarDeps } from "../../src/app/earTrainingState";
import { WebAudioEngine } from "../../src/audio";
import {
  Tuning, standard, IntervalMiss, decodeMissedTake, encodeMissedTake, decodeEarRuns, encodeEarRuns, INTERVAL_DEFAULT_STEPS, progressionKey, MissedTake, EAR_SETTING_BOOL_KEYS, TrainingMode,
} from "../../src/theory";

// ---- fakes -----------------------------------------------------------------------

type Timer = { at: number; id: number; fn: () => void };

/** setTimeout / clearTimeout / Date.now on a manual clock. `advance` fires due timers in
 *  time order, letting promise continuations run between them (a real macrotask hop). */
class FakeTime {
  now = 1_000_000;
  private timers: Timer[] = [];
  private seq = 0;
  private readonly real = { setTimeout: globalThis.setTimeout, clearTimeout: globalThis.clearTimeout, dateNow: Date.now };

  install(): void {
    const g = globalThis as unknown as Record<string, unknown>;
    g.setTimeout = (fn: () => void, ms?: number): number => {
      const id = ++this.seq;
      this.timers.push({ at: this.now + Math.max(ms ?? 0, 0), id, fn });
      return id;
    };
    g.clearTimeout = (id: number): void => { this.timers = this.timers.filter((t) => t.id !== id); };
    Date.now = () => this.now;
  }

  restore(): void {
    const g = globalThis as unknown as Record<string, unknown>;
    g.setTimeout = this.real.setTimeout;
    g.clearTimeout = this.real.clearTimeout;
    Date.now = this.real.dateNow;
  }

  /** Let pending promise continuations run (they may register new timers). */
  async settle(): Promise<void> {
    for (let k = 0; k < 3; k++) await new Promise<void>((r) => this.real.setTimeout(r, 0));
  }

  async advance(ms: number): Promise<void> {
    const end = this.now + ms;
    await this.settle();
    for (;;) {
      let next: Timer | null = null;
      for (const t of this.timers) if (t.at <= end && (next === null || t.at < next.at || (t.at === next.at && t.id < next.id))) next = t;
      if (next === null) break;
      const fire = next;
      this.timers = this.timers.filter((t) => t !== fire);
      this.now = Math.max(this.now, fire.at);
      fire.fn();
      await this.settle();
    }
    this.now = end;
    await this.settle();
  }
}

interface ChordCall { midis: number[]; when: number | undefined }

/** The slice of WebAudioEngine the ear state calls, recording chords and notes. */
class FakeAudio {
  readonly sampleRate = 48000;
  readonly chords: ChordCall[] = [];
  readonly notes: number[] = [];
  stops = 0;
  constructor(private readonly time: FakeTime) {}
  now(): number { return this.time.now / 1000; }
  playChord(midis: ReadonlyArray<number>, _strum?: number, _sustain?: number, _timbre?: unknown, _bass?: number, when?: number): void {
    this.chords.push({ midis: [...midis], when });
  }
  playNote(midi: number): void { this.notes.push(midi); }
  chokeChords(): void { /* nothing sounding */ }
  cutReverb(): void { /* no reverb */ }
  playSamples(): void { /* no drums here */ }
  stop(): void { this.stops++; }
}

/** mulberry32: a seeded uniform in [0, 1) standing in for Math.random. */
function seeded(seed: number): () => number {
  let a = seed >>> 0;
  return () => {
    a = (a + 0x6D2B79F5) >>> 0;
    let t = a;
    t = Math.imul(t ^ (t >>> 15), t | 1);
    t ^= t + Math.imul(t ^ (t >>> 7), t | 61);
    return ((t ^ (t >>> 14)) >>> 0) / 4294967296;
  };
}

interface Recorded {
  mistakes: string[];
  takes: [string, string][];
  intervalMisses: IntervalMiss[];
  completed: number;
}

function makeState(time: FakeTime, store: { mistakes: Record<string, number>; takes: Map<string, string> }): {
  st: EarTrainingState; audio: FakeAudio; rec: Recorded;
} {
  const audio = new FakeAudio(time);
  const rec: Recorded = { mistakes: [], takes: [], intervalMisses: [], completed: 0 };
  const deps: EarDeps = {
    audio: audio as unknown as WebAudioEngine,
    tuningProvider: (): Tuning => standard,
    sustainProvider: () => 1200,
    strumProvider: () => 0,
    onChange: () => { /* no UI */ },
    onProgressionChallengeComplete: () => { rec.completed++; },
    onProgressionMistake: (k) => { rec.mistakes.push(k); store.mistakes[k] = (store.mistakes[k] ?? 0) + 1; },
    progressionMistakesProvider: () => store.mistakes,
    onProgressionMistakeTake: (k, enc) => { rec.takes.push([k, enc]); store.takes.set(k, enc); },
    progressionMistakeTakeProvider: (k) => store.takes.get(k) ?? null,
    onIntervalMiss: (m) => { rec.intervalMisses.push(m); },
    intervalMissesProvider: () => rec.intervalMisses,
    speak: () => { /* silent */ },
  } as EarDeps;
  return { st: new EarTrainingState(deps), audio, rec };
}

const same = (a: unknown, b: unknown): boolean => JSON.stringify(a) === JSON.stringify(b);

export async function run(): Promise<void> {
  const time = new FakeTime();
  const realRandom = Math.random;
  time.install();
  Math.random = seeded(20261210);
  try {
    await settingsRoundTrip(time);
    await missSavesTheRenditionAndTheDrillReplaysIt(time);
    await drillListSource(time);
    await intervalMiss(time);
    await challengesSurviveARestart(time);
    halfStepAndScaleChoice(time);
  } finally {
    Math.random = realRandom;
    time.restore();
  }
}

async function settingsRoundTrip(time: FakeTime): Promise<void> {
  const store = { mistakes: {}, takes: new Map<string, string>() };
  const a = makeState(time, store).st;
  const defaults = a.exportSettings();
  check("earstate: settings export lists every toggle", EAR_SETTING_BOOL_KEYS.every((k) => defaults.includes(`\n${k}=`) || defaults.startsWith(`${k}=`)));
  a.importSettings("mix=1\nbpm=96\nlevel=Triads\nivDir=Mixed\nfixedKey=4\nflAllowed=~|~m7\nivSteps=3,7");
  const saved = a.exportSettings();
  const b = makeState(time, store).st;
  b.importSettings(saved);
  check("earstate: settings survive export -> import -> export", b.exportSettings() === saved);
  check("earstate: imported values took effect", b.earMixAll && b.progBpm === 96 && b.fixedKey === 4);
  const c = makeState(time, store).st;
  c.importSettings("bpm=999\nlevel=Ninths\nfixedKey=zz\nnonsense");
  check("earstate: bad values keep the defaults (fixedKey line clears to random)",
    c.progBpm === makeState(time, store).st.progBpm && c.fixedKey === null);
}

async function missSavesTheRenditionAndTheDrillReplaysIt(time: FakeTime): Promise<void> {
  const store = { mistakes: {} as Record<string, number>, takes: new Map<string, string>() };
  const { st, audio, rec } = makeState(time, store);
  st.startChallenge();
  const prog = st.progProgression;
  check("earstate: a challenge question is loaded", prog !== null && st.progResolved.length === 4);
  if (!prog) return;
  const keyPc = st.progKey;
  const symbols = st.progResolved.map((r) => r.symbol);
  // What the loop sounds for each bar, as the engine receives it.
  const heard: number[][] = [];
  for (let i = 0; i < 4; i++) {
    const before = audio.chords.length;
    st.playBarOnce(i);
    heard.push(audio.chords[before]?.midis ?? []);
  }
  // Answer every bar with a wrong degree, then Next.
  const keys = st.keyboardKeys();
  prog.degrees.forEach((_, bar) => {
    const wrong = keys.find(([rel]) => rel !== prog.degrees[bar] && rel !== (prog.degrees[bar] + 2) % 7 + 1) ?? keys[0];
    st.guessChallengeKeyboard(bar, wrong[0], wrong[1], null);
  });
  check("earstate: a fully wrong question auto-marks wrong", st.challengeAnswers[0] === false);
  st.advanceChallenge();
  const k = progressionKey(prog);
  check("earstate: the miss is recorded once, under its progression key", same(rec.mistakes, [k]));
  const enc = rec.takes[0]?.[1] ?? null;
  const take: MissedTake | null = enc ? decodeMissedTake(enc) : null;
  check("earstate: the take was saved with the miss", rec.takes.length === 1 && rec.takes[0][0] === k && take !== null);
  if (!take) return;
  check("earstate: the take keeps the KEY heard", take.keyPc === keyPc);
  check("earstate: the take keeps the chord symbols heard", same(take.bars.map((b) => b.symbol), symbols));
  check("earstate: the take keeps the exact per-bar pitches heard", same(take.bars.map((b) => b.midis), heard));
  // Stepping back and forward must not count it again.
  st.previousChallengeQuestion();
  st.advanceChallenge();
  check("earstate: revisiting a question never re-counts its miss", rec.mistakes.length === 1);

  // The drill replays the stored take: same symbols, same pitches, bar after bar. Store a
  // rendition the voicing engine would never produce (every bar an octave up, a stray low
  // note on bar 2) so a drill that re-voiced instead of replaying could not pass.
  const odd: MissedTake = {
    keyPc: take.keyPc,
    bars: take.bars.map((b, i) => ({ symbol: b.symbol, midis: [...(i === 2 ? [b.midis[0] - 12] : []), ...b.midis.map((m) => m + 12)] })),
  };
  const oddEnc = encodeMissedTake(odd);
  check("earstate: the odd take encodes", oddEnc !== null);
  if (oddEnc) store.takes.set(k, oddEnc);
  const replayed = oddEnc ? decodeMissedTake(oddEnc) : null;
  st.exitChallenge();
  const start = audio.chords.length;
  st.startDrill(k);
  check("earstate: the drill loads the stored take", st.drillKey === k && st.drillTake !== null);
  await time.advance(4 * 60000 / 140 * 4 + 500);   // four 4/4 bars at the default 140 BPM, and change
  const played = audio.chords.slice(start).map((c) => c.midis);
  check(`earstate: the drill sounded at least 4 bars (got ${played.length})`, played.length >= 4);
  check("earstate: the drill replays the stored take's pitches verbatim, in order",
    replayed !== null && same(played.slice(0, 4), replayed.bars.map((b) => b.midis)));
  check("earstate: the drill keeps the take's key", st.drillTake?.keyPc === take.keyPc);
  const whens = audio.chords.slice(start, start + 4).map((c) => c.when ?? NaN);
  check("earstate: drill bars are scheduled on the audio clock, one bar apart",
    whens.every((w, i) => i === 0 || Math.abs((w - whens[i - 1]) - 4 * 60 / 140) < 1e-3));
  st.stopDrill();
  const after = audio.chords.length;
  await time.advance(5000);
  check("earstate: stopDrill silences the loop", audio.chords.length === after && st.drillKey === null);
}

async function drillListSource(time: FakeTime): Promise<void> {
  const store = { mistakes: {} as Record<string, number>, takes: new Map<string, string>() };
  const { st } = makeState(time, store);
  // Only one tracked progression: every re-test draws it (in a fresh random key).
  const target = progressionKey({ mode: TrainingMode.Minor, degrees: [1, 6, 3, 7] });
  store.mistakes[target] = 2;
  store.mistakes["not-a-progression"] = 5;   // unparseable entries are skipped
  st.setChallengeSource("drill");
  const keys = new Set<number>();
  for (let round = 0; round < 6; round++) {
    st.startChallenge();
    const got = st.progProgression ? progressionKey(st.progProgression) : null;
    check(`earstate: the Drill-list source re-tests the tracked progression (round ${round}: ${got})`, got === target);
    keys.add(st.progKey);
  }
  // Re-tests randomize the key (only the drill replays the take verbatim).
  check(`earstate: Drill-list re-tests draw fresh keys (${[...keys].join(",")})`, keys.size > 1);
}

async function intervalMiss(time: FakeTime): Promise<void> {
  const store = { mistakes: {}, takes: new Map<string, string>() };
  const { st, rec } = makeState(time, store);
  st.startIntervalChallenge();
  await time.advance(3000);
  const asked = st.intervalSemitones;
  const wrong = asked === 12 ? 11 : asked + 1;
  st.chooseIntervalGuess(wrong);
  await time.advance(2000);
  st.advanceIntervalChallenge();
  await time.advance(3000);
  check("earstate: a wrong interval saves one miss", rec.intervalMisses.length === 1);
  const m = rec.intervalMisses[0];
  check("earstate: the interval miss keeps asked, guess and tonic", !!m && m.asked === asked && m.guess === wrong &&
    m.tonicMidi >= 54 && m.tonicMidi <= 65);
  st.exitIntervalChallenge();
  check("earstate: quitting never re-records a saved miss", rec.intervalMisses.length === 1);
}

/** Same text as Kotlin EarRunsTest. */
const RUNS_TEXT = [
  "prog=0\t61000\t1---------\t3000000000\t0",
  "prog0=9\tmin:1,4,5,1@2\tAm7^i7^9|Dm7^iv7^2|E7^V7^4|Am7^i7^9\t1|-|5|-\t+7|-|+|-\t+i7|-|+V7|-\t0010",
  "interval=1\t5000",
  "interval0=3\tMinor\t1\t1\t1\t2\t1\t1",
  "interval1=0\tMajor\t12\t0\t-\t-\t0\t0",
  "note2chord=4\t3\t1\t900",
  "augdim=0\t0\t0\t0",
].join("\n");

/** Close the app mid-challenge, reopen it: same question, same answers, same score. */
async function challengesSurviveARestart(time: FakeTime): Promise<void> {
  check("earstate: runs text matches the Kotlin one", encodeEarRuns(decodeEarRuns(RUNS_TEXT)) === RUNS_TEXT);
  for (const [from, to] of [["\t1---------\t", "\t1--\t"], ["E7^V7^4", "E7^V7^12"], ["prog=0", "prog=1"]]) {
    const r = decodeEarRuns(RUNS_TEXT.replace(from, to));
    check(`earstate: a damaged run is dropped whole (${to.trim()})`, r.progression === null && r.interval !== null);
  }
  const store = { mistakes: {} as Record<string, number>, takes: new Map<string, string>() };
  const a = makeState(time, store).st;
  check("earstate: no challenge running saves nothing", a.exportRuns() === "");
  // Progressions: question 1 all right, question 2 one bar answered.
  a.startChallenge();
  const answer = (st: EarTrainingState, bar: number): void => {
    const deg = st.progProgression?.degrees[bar] ?? 1;
    st.challengeGuessDegree = st.challengeGuessDegree.map((g, i) => (i === bar ? deg : g));
    st.challengeGuessExt = st.challengeGuessExt.map((g, i) => (i === bar ? st.correctExtLabel(bar) : g));
    st.challengeGuessDominant = st.challengeGuessDominant.map((g, i) => (i === bar ? st.challengeBarIsDominant(bar) : g));
  };
  for (let i = 0; i < 4; i++) answer(a, i);
  time.now += 20000;
  a.advanceChallenge();
  answer(a, 0);
  // Intervals: one right, one open. Note2Chord: answered, not advanced. Aug/dim: fresh.
  a.startIntervalChallenge();
  await time.advance(3000);
  a.chooseIntervalGuess(a.intervalSemitones);
  a.advanceIntervalChallenge();
  a.startN2cChallenge();
  a.guessN2c("?");
  a.startAugDimChallenge();
  await time.advance(3000);
  const saved = a.exportRuns();

  time.now += 3600_000;   // an hour closed
  const { st: b, audio, rec } = makeState(time, store);
  b.importRuns(saved);
  await time.advance(3000);
  check("earstate: restoring makes no sound and records nothing", audio.chords.length === 0 && audio.notes.length === 0 && rec.completed === 0);
  check("earstate: the progression challenge is back with its score", b.challengeActive && b.challengeIndex === 1 && b.challengeScore() === 1);
  check("earstate: ... on the same question, key and chords", b.progKey === a.progKey && same(b.progProgression, a.progProgression) && same(b.progResolved, a.progResolved));
  check("earstate: ... with the bar already answered", b.challengeBarCorrect(0) === true && b.challengeBarCorrect(1) === null);
  check("earstate: the interval challenge is back with its score", b.intervalChActive && b.intervalChIndex === 1 && b.intervalChScore === 1 &&
    b.intervalSemitones === a.intervalSemitones && b.intervalKey === a.intervalKey);
  check("earstate: an answered Note2Chord question resumes on the next", b.n2cChActive && b.n2cChIndex === 1 && b.n2cChScore === 0 && b.n2cChGuess === null);
  check("earstate: aug/dim is back; flavor never ran", b.adChActive && b.adChIndex === 0 && !b.flavorChActive);
  check("earstate: ‹ Prev still works after a restart", b.canGoPrevChallenge && b.intervalCanGoBack);
  b.advanceChallenge();
  while (b.challengeIndex < b.challengeTotal) b.advanceChallenge();
  check(`earstate: the hour closed is not counted (${b.challengeDurationMs} ms)`, b.challengeDurationMs >= 20000 && b.challengeDurationMs < 60000);
  check("earstate: a finished challenge is recorded once and not saved again", rec.completed === 1 && decodeEarRuns(b.exportRuns()).progression === null);
  b.importRuns("");   // Settings -> Data -> Reset saved state
  check("earstate: reset closes every challenge", b.exportRuns() === "" && !b.challengeActive && !b.intervalChActive && !b.n2cChActive && !b.adChActive);
}

function halfStepAndScaleChoice(time: FakeTime): void {
  const st = makeState(time, { mistakes: {}, takes: new Map<string, string>() }).st;
  check("earstate: half step off by default", !st.intervalSteps.has(1) && same([...st.intervalSteps], INTERVAL_DEFAULT_STEPS));
  st.chooseIntervalScale(TrainingMode.Major);
  check("earstate: Major switches on only its own degrees", [...st.intervalSteps].join() === "2,4,5,7,9,11,12");
  st.toggleIntervalStep(1);
  st.chooseIntervalScale(TrainingMode.Major);
  check("earstate: an added half step stays on and reaches the answers", st.intervalSteps.has(1) && st.intervalAnswerChoices().some((c) => c.semitones === 11));
  const old = makeState(time, { mistakes: {}, takes: new Map<string, string>() }).st;
  old.importSettings("ivBoth=0\nivMode=Major\nivSteps=2,3,4,5,6,7,8,9,10,11,12");
  check("earstate: an old Major save does not start drawing minor steps", [...old.intervalSteps].join() === "2,4,5,6,7,9,11,12");
}
