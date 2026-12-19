// Cavaquinho functional chord sequences (Betto Correa). Mirror of the Kotlin
// CavaqSequences — one functional template per distinct sequence, in C, transposed
// via resolveNamed(). AdvChord = semitone-above-tonic + quality + roman.
import { AdvChord, NamedProgression, TrainingMode, resolveNamed } from "./eartraining";
import { PitchClass, pcOf, spellPc } from "./core";

export interface CavaqSequence {
  id: string;
  namePt: string;
  nameEn: string;
  prog: NamedProgression;
  /** Key the screen switches to when this sequence is picked (undefined = keep the current key). */
  defaultKey?: PitchClass;
  /** Fixed grips per bar (frets, low → high string, DGBD cavaquinho) as written for
   *  defaultKey — a song taught with its source's exact shapes. Undefined = voice-led. */
  grips?: ReadonlyArray<ReadonlyArray<number> | null>;
  /** Slash bass per bar, semitones above the tonic (null = no slash). */
  bass?: ReadonlyArray<number | null>;
  /** The song sheet the sequence comes from (chords over lyric lines), if any. */
  sheet?: CavaqSheet;
}

/** A song sheet as its source lays it out: rows of chords at text columns, each over a
 *  lyric line. Holds NO lyric text (the repo is public): a row's `lyric` is the index of
 *  the lyric line in text the owner pastes on the device (cavaqSheetLyricLines). */
export interface CavaqSheet {
  title: string;
  artist: string;
  url: string;
  rows: ReadonlyArray<SheetRow>;
}

/** One sheet row: [text column, bar index into the sequence] per chord, over lyric line
 *  `lyric` (null = a chords-only row). */
export interface SheetRow {
  chords: ReadonlyArray<readonly [number, number]>;
  lyric: number | null;
}

/** Chord names per bar in `key`, slash basses included ("Am/E"). Mirror of Kotlin labels. */
export function cavaqSequenceLabels(seq: CavaqSequence, key: PitchClass): string[] {
  return resolveNamed(seq.prog, key).map((rc, i) => {
    const b = seq.bass?.[i];
    return b === null || b === undefined ? rc.symbol : `${rc.symbol}/${spellPc(pcOf(key + b))}`;
  });
}

/** The grips moved to `key` by the smaller of the two shifts (up by the key change, or an
 *  octave less) that stays on the neck (0..maxFret); null per bar when neither fits.
 *  Mirror of Kotlin gripsIn. */
export function cavaqSequenceGripsIn(seq: CavaqSequence, key: PitchClass, maxFret: number): (number[] | null)[] | null {
  const g = seq.grips;
  if (!g) return null;
  if (seq.defaultKey === undefined) return g.map((x) => (x ? [...x] : null));
  const delta = (((key - seq.defaultKey) % 12) + 12) % 12;
  const shifts = [delta, delta - 12].sort((a, b) => Math.abs(a) - Math.abs(b));
  return g.map((fr) => {
    if (!fr) return null;
    const lo = Math.min(...fr), hi = Math.max(...fr);
    const d = shifts.find((s) => lo + s >= 0 && hi + s <= maxFret);
    return d === undefined ? null : fr.map((f) => f + d);
  });
}

const CHORD_TOKEN = /^[A-G][#b]?(m|maj|min|dim|aug|sus|add|M)*[0-9°ø()#b+\-]*(\/[A-G][#b]?)?$/;

/** The lyric lines of pasted song-sheet text, in order: blank lines, [section] labels, tab
 *  lines and chord-only lines are dropped. Mirror of Kotlin CavaqSheets.lyricLines. */
export function cavaqSheetLyricLines(text: string): string[] {
  return text.replace(/\r/g, "").split("\n").map((l) => l.replace(/\s+$/, "")).filter((line) => {
    // A cifra puts section labels in front of chords: "[Intro] Dm  Bm7(5-)".
    const t = line.trim().replace(/^\[[^\]]*\]\s*/, "");
    const tokens = t.split(/\s+/).filter((x) => x.length > 0 && x !== "|");
    return t.length > 0 && !(t.includes("--") && t.includes("|")) && !tokens.every((x) => CHORD_TOKEN.test(x));
  });
}

/** Bar index → the sheet row holding it (the first one), for following the loop. */
export function cavaqSheetRowOfBar(sheet: CavaqSheet, bar: number): number | null {
  const i = sheet.rows.findIndex((r) => r.chords.some((c) => c[1] === bar));
  return i >= 0 ? i : null;
}

const ac = (semitone: number, quality: string, roman: string): AdvChord => ({ semitone, quality, roman });
const seq = (id: string, pt: string, en: string, mode: TrainingMode, chords: AdvChord[]): CavaqSequence =>
  ({ id, namePt: pt, nameEn: en, prog: { name: pt, explanation: en, tonicMode: mode, chords } });

/** One bar of a song taught with fixed grips: the chord, its grip ("3233", or space-separated
 *  past fret 9) and an optional slash bass (semitones above the tonic). */
interface Pin { chord: AdvChord; grip: number[]; bass: number | null }
const pin = (semitone: number, quality: string, roman: string, grip: string, bass: number | null = null): Pin =>
  ({ chord: ac(semitone, quality, roman), grip: grip.includes(" ") ? grip.split(" ").map(Number) : [...grip].map(Number), bass });
const song = (id: string, pt: string, en: string, mode: TrainingMode, key: PitchClass, sheet: CavaqSheet, bars: Pin[]): CavaqSequence =>
  ({ ...seq(id, pt, en, mode, bars.map((b) => b.chord)), defaultKey: key, grips: bars.map((b) => b.grip), bass: bars.map((b) => b.bass), sheet });

// ---- Trem das Onze (Adoniran Barbosa), in A minor, with Cifra Club's cavaquinho grips —
// mirror of the Kotlin comment (its "°" chords are diminished sevenths; slash labels kept
// as the source gives them).
const tDm = pin(5, "m", "iv", "3233");
const tBm7b5 = pin(2, "m7b5", "iiø", "3200");
const tAmE = pin(0, "m", "i", "2212", 7);
const tAm = pin(0, "m", "i", "2212");
const tAmG = pin(0, "m", "i", "5557", 10);
const tAmC = pin(0, "m", "i", "10 9 10 10", 3);
const tFsDim = pin(9, "dim7", "#vi°7", "4214");
const tF7 = pin(8, "7", "bVI7", "3211");
const tE7 = pin(7, "7", "V7", "2100");
const tE7B = pin(7, "7", "V7", "2436", 2);
const tE7D = pin(7, "7", "V7", "9756", 5);
const tE7Gs = pin(7, "7", "V7", "6759", 11);
const tE = pin(7, "", "V", "2102");
const tA7 = pin(0, "7", "I7", "2022");
const tACs = pin(0, "", "I", "7657", 4);
const tDsDim = pin(6, "dim7", "#iv°7", "1214");
const tADim = pin(0, "dim7", "i°7", "4214");

const TREM_URL = "https://www.cifraclub.com.br/adoniran-barbosa/trem-das-onze/?instrument=cavaco";
const row = (lyric: number | null, ...chords: [number, number][]): SheetRow => ({ chords, lyric });

const TREM_INTRO_SHEET: CavaqSheet = { title: "Trem das Onze", artist: "Adoniran Barbosa", url: TREM_URL, rows: [
  row(null, [9, 0], [13, 1], [22, 2], [28, 3], [32, 4], [38, 5]),
  row(null, [9, 6], [13, 7], [17, 8], [23, 9], [27, 10]),
] };

const TREM_VERSE_SHEET: CavaqSheet = { title: "Trem das Onze", artist: "Adoniran Barbosa", url: TREM_URL, rows: [
  row(0), row(1), row(2), row(3),
  row(4, [14, 0]),
  row(5, [27, 1], [33, 2]),
  row(6),
  row(7, [15, 3], [19, 4]),
  row(8, [2, 5], [6, 6], [15, 7]),
  row(9, [21, 8]),
  row(10, [11, 9], [24, 10]),
  row(11, [2, 11], [18, 12]),
  row(12, [6, 13]),
  row(13),
  row(14, [8, 14]),
  row(15, [15, 15], [19, 16]),
  row(16, [2, 17], [6, 18], [15, 19]),
  row(17, [21, 20]),
  row(18, [11, 21]),
  row(19, [2, 22], [9, 23], [18, 24]),
  row(20),
  row(21, [7, 25], [19, 26]),
  row(22, [13, 27]),
  row(23, [8, 28]),
  row(24, [5, 29], [21, 30]),
  row(25, [2, 31], [6, 32], [15, 33], [21, 34], [25, 35]),
  row(26, [2, 36], [8, 37], [14, 38], [20, 39], [28, 40]),
  row(27, [14, 41]),
] };

export const CAVAQ_SEQUENCES: CavaqSequence[] = [
  seq("quadradinho_maj", "Quadradinho", "Quadradinho", TrainingMode.Major,
    [ac(0, "", "I"), ac(9, "7", "VI7"), ac(2, "m", "ii"), ac(7, "7", "V7")]),
  // Sou Mais o Samba (Candeia), key of C — mirror of the Kotlin comment: Tríades (only
  // V7 and VI7 carry the 7th) and Com Sexta (6th on the tonic only).
  { ...seq("sou_mais_o_samba_a", "Sou Mais o Samba A (Tríades)", "Sou Mais o Samba A (Triads)", TrainingMode.Major,
    [ac(2, "m", "ii"), ac(7, "7", "V7"), ac(0, "", "I"), ac(9, "7", "VI7"),
     ac(2, "m", "ii"), ac(7, "7", "V7"), ac(0, "", "I"), ac(7, "7", "V7")]), defaultKey: 0 },
  { ...seq("sou_mais_o_samba_b", "Sou Mais o Samba B (Tríades)", "Sou Mais o Samba B (Triads)", TrainingMode.Major,
    [ac(0, "", "I"), ac(2, "m", "ii"), ac(7, "7", "V7"), ac(0, "", "I")]), defaultKey: 0 },
  { ...seq("sou_mais_o_samba_a_6", "Sou Mais o Samba A (Com Sexta)", "Sou Mais o Samba A (Added 6th)", TrainingMode.Major,
    [ac(2, "m", "ii"), ac(7, "7", "V7"), ac(0, "6", "I6"), ac(9, "7", "VI7"),
     ac(2, "m", "ii"), ac(7, "7", "V7"), ac(0, "6", "I6"), ac(7, "7", "V7")]), defaultKey: 0 },
  { ...seq("sou_mais_o_samba_b_6", "Sou Mais o Samba B (Com Sexta)", "Sou Mais o Samba B (Added 6th)", TrainingMode.Major,
    [ac(0, "6", "I6"), ac(2, "m", "ii"), ac(7, "7", "V7"), ac(0, "6", "I6")]), defaultKey: 0 },
  seq("basic_min", "Sequência Menor (Básico)", "Basic Minor", TrainingMode.Minor,
    [ac(0, "m", "i"), ac(0, "7", "I7"), ac(5, "m", "iv"), ac(7, "7", "V7")]),
  seq("medio_maj", "Sequência Médio (Maior)", "Extended Major (Médio)", TrainingMode.Major,
    [ac(0, "", "I"), ac(9, "7", "VI7"), ac(2, "m", "ii"), ac(7, "7", "V7"),
     ac(7, "m", "v"), ac(0, "7", "I7"), ac(5, "", "IV"), ac(5, "m", "iv"),
     ac(4, "m", "iii"), ac(9, "7", "VI7"), ac(2, "m", "ii"), ac(7, "7", "V7"), ac(0, "", "I")]),
  seq("medio_min", "Sequência Médio (Menor)", "Extended Minor (Médio)", TrainingMode.Minor,
    [ac(0, "m", "i"), ac(0, "7", "I7"), ac(5, "m", "iv"), ac(10, "7", "bVII7"),
     ac(3, "", "bIII"), ac(8, "", "bVI"), ac(2, "m7b5", "iiø"), ac(7, "7", "V7"), ac(0, "m", "i")]),
  seq("campo_maj", "Campo Harmônico Maior", "Harmonic Field (Major)", TrainingMode.Major,
    [ac(0, "", "I"), ac(2, "m", "ii"), ac(4, "m", "iii"), ac(5, "", "IV"),
     ac(7, "", "V"), ac(9, "m", "vi"), ac(11, "dim", "vii°")]),
  // Trem das Onze — intro (the song's signature turnaround), then the first verse.
  song("trem_das_onze_intro", "Trem das Onze — Introdução", "Trem das Onze — Intro", TrainingMode.Minor, 9, TREM_INTRO_SHEET,
    [tDm, tBm7b5, tAmE, tAm, tAmG, tFsDim, tF7, tE7, tE7B, tAm, tA7]),
  song("trem_das_onze_verse", "Trem das Onze — Primeira Parte", "Trem das Onze — Verse", TrainingMode.Minor, 9, TREM_VERSE_SHEET,
    [tAm, tAmC, tAm, tE7, tA7, tDm, tBm7b5, tAm, tF7, tE7, tE7D, tE7Gs, tAm,
     tE, tAmC, tE7, tA7, tDm, tBm7b5, tAm, tF7, tE7, tE7D, tE7Gs, tAm,
     tACs, tA7, tDm, tDsDim, tADim, tE7,
     tDm, tBm7b5, tAmE, tAm, tAmG, tFsDim, tF7, tE7, tE7B, tAm, tE7]),
];

export function cavaqSequenceById(id: string): CavaqSequence | undefined {
  return CAVAQ_SEQUENCES.find((s) => s.id === id);
}
