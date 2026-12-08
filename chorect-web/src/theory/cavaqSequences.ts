// Cavaquinho functional chord sequences (Betto Correa). Mirror of the Kotlin
// CavaqSequences — one functional template per distinct sequence, in C, transposed
// via resolveNamed(). AdvChord = semitone-above-tonic + quality + roman.
import { AdvChord, NamedProgression, TrainingMode } from "./eartraining";
import { PitchClass } from "./core";

export interface CavaqSequence {
  id: string;
  namePt: string;
  nameEn: string;
  prog: NamedProgression;
  /** Key the screen switches to when this sequence is picked (undefined = keep the current key). */
  defaultKey?: PitchClass;
}

const ac = (semitone: number, quality: string, roman: string): AdvChord => ({ semitone, quality, roman });
const seq = (id: string, pt: string, en: string, mode: TrainingMode, chords: AdvChord[]): CavaqSequence =>
  ({ id, namePt: pt, nameEn: en, prog: { name: pt, explanation: en, tonicMode: mode, chords } });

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
];

export function cavaqSequenceById(id: string): CavaqSequence | undefined {
  return CAVAQ_SEQUENCES.find((s) => s.id === id);
}
