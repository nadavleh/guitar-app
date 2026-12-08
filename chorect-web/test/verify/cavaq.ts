// Area "cavaq" of the web parity checks (split out of the old monolithic verify.ts).
// Run alone: npm run verify -- cavaq

import { QUALITIES, cavaqFormsFor, cavaqDropOpenStringCopies, cavaqDgbd, ChordShape as CShape } from "../../src/theory";
import { check } from "./harness";
import { cavaqSequenceById } from "../../src/theory/cavaqSequences";
import { resolveNamed, parseChord, cavaquinhoVoicingPool } from "../../src/theory";

export function run(): void {

  // --- Sou Mais o Samba with sixths (mirror of CavaqSequencesTest) ---
  {
    const syms = (id: string) => resolveNamed(cavaqSequenceById(id)!.prog, 0).map((c) => c.symbol);
    const a = syms("sou_mais_o_samba_a_6");
    const b = syms("sou_mais_o_samba_b_6");
    check("cavaq: SoMiSo A with sixths resolves in C", a.join() === "Dm,G7,C6,A7,Dm,G7,C6,G7");
    check("cavaq: SoMiSo B with sixths resolves in C", b.join() === "C6,Dm,G7,C6");
    check("cavaq: SoMiSo extended pair removed", cavaqSequenceById("sou_mais_o_samba_a_ext") === undefined);
    const pool = (sym: string) => {
      const [r, q] = parseChord(sym)!;
      return cavaquinhoVoicingPool(r, q, cavaqDgbd, 14);
    };
    check("cavaq: every SoMiSo chord has a grip", [...a, ...b].every((s) => pool(s).length > 0));
  }

  // --- Cavaquinho forms (mirror of CavaqFormsTest) ---
  {
    const dm = cavaqFormsFor(2, QUALITIES.get("m")!, cavaqDgbd);
    check("cavaq Dm forms: b3, 5, R in the bass",
      dm.map((f) => f.bass).join() === "3,7,0" &&
      dm.map((f) => f.shape.frets.join(" ")).join("|") === "3 2 3 3|7 7 6 7|12 10 10 12");
    const c = cavaqFormsFor(0, QUALITIES.get("")!, cavaqDgbd).find((f) => f.shape.frets.join() === "5,5,5,5");
    check("cavaq C 5555 never branches to the awkward 2555", !!c && !c.branches.some((b) => b.frets.join() === "2,5,5,5"));
    const cPool = cavaquinhoVoicingPool(0, QUALITIES.get("")!, cavaqDgbd, 14).map((s) => s.frets.join());
    check("cavaq C pool avoids 2555, keeps 5555 (= Kotlin)", !cPool.includes("2,5,5,5") && cPool.includes("5,5,5,5"));
    let counts = true;
    for (let r = 0; r < 12; r++) {
      for (const sym of ["", "m", "dim", "aug", "sus4"]) if (cavaqFormsFor(r, QUALITIES.get(sym)!, cavaqDgbd).length !== 3) counts = false;
      for (const sym of ["7", "maj7", "m7", "m7b5", "dim7", "6", "m6", "9", "mMaj7"]) if (cavaqFormsFor(r, QUALITIES.get(sym)!, cavaqDgbd).length !== 4) counts = false;
    }
    check("cavaq: 3 forms per triad, 4 per four-note chord, every key", counts);
    const mk = (fr: number[]) => new CShape({ chordName: "Dm", root: 2, quality: QUALITIES.get("m")!, frets: fr, tuning: cavaqDgbd });
    const a0 = mk([0, 2, 3, 3]), b0 = mk([3, 2, 3, 3]), c0 = mk([7, 7, 6, 7]);
    check("cavaq: open-string copy dropped", cavaqDropOpenStringCopies([a0, b0, c0]).length === 2 &&
      cavaqDropOpenStringCopies([a0, c0]).length === 2);
  }
}
