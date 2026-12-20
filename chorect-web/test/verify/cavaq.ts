// Area "cavaq" of the web parity checks (split out of the old monolithic verify.ts).
// Run alone: npm run verify -- cavaq

import { QUALITIES, cavaqFormsFor, cavaqDropOpenStringCopies, cavaqDgbd, ChordShape as CShape } from "../../src/theory";
import { check } from "./harness";
import { cavaqSequenceById } from "../../src/theory/cavaqSequences";
import { resolveNamed, parseChord, cavaquinhoVoicingPool, cavaqSequenceLabels, cavaqProgPinned, cavaqProgShapes, cavaqSheetLyricLines, cavaqSheetRowOfBar, cavaqDgbe, cavaqSheetSlotLyrics, cavaqPastedLyrics } from "../../src/theory";

export function run(): void {

  // --- Trem das Onze: Cifra Club grips, labels and sheet (mirror of CavaqSongSheetTest) ---
  {
    const intro = cavaqSequenceById("trem_das_onze_intro")!;
    const verse = cavaqSequenceById("trem_das_onze_verse")!;
    check("cavaq Trem intro labels", cavaqSequenceLabels(intro, 9).join() === "Dm,Bm7b5,Am/E,Am,Am/G,F#dim7,F7,E7,E7/B,Am,A7");
    const pinned = cavaqProgPinned(intro, 9, cavaqDgbd, 14);
    const shapes = cavaqProgShapes(resolveNamed(intro.prog, 9), cavaqDgbd, 0, 14, pinned);
    check("cavaq Trem intro plays Cifra's exact grips",
      shapes.map((s) => s!.frets.join(" ")).join("|") === "3 2 3 3|3 2 0 0|2 2 1 2|2 2 1 2|5 5 5 7|4 2 1 4|3 2 1 1|2 1 0 0|2 4 3 6|2 2 1 2|2 0 2 2");
    const inC = cavaqProgPinned(intro, 0, cavaqDgbd, 14)!, inG = cavaqProgPinned(intro, 7, cavaqDgbd, 14)!;
    check("cavaq Trem grips follow a key change by the smaller shift",
      inC[0]!.frets.join(" ") === "6 5 6 6" && inC[0]!.chordName === "Fm" && inG[0]!.frets.join(" ") === "1 0 1 1");
    check("cavaq Trem grips only on DGBD, only for songs",
      cavaqProgPinned(intro, 9, cavaqDgbe, 14) === null && cavaqProgPinned(cavaqSequenceById("quadradinho_maj")!, 9, cavaqDgbd, 14) === null);
    const sheet = verse.sheet!;
    const bars = sheet.rows.flatMap((r) => r.chords.map((c) => c[1]));
    const slotsOf = sheet.rows.filter((r) => r.lyric !== null).map((r) => r.lyric);
    check("cavaq Trem verse sheet maps every bar once, in order, over 23 lyric lines",
      bars.length === 42 && bars.every((b, i) => b === i) && verse.prog.chords.length === 42 &&
      slotsOf.length === 23 && slotsOf.every((l, i) => l === i) && cavaqSheetRowOfBar(sheet, 0) === 0);
    // A synthetic Cifra Club copy (lyrics "verso N"): zero-width spaces, title, labels, a tab
    // block, tabs and no-break spaces in chord lines, then a second verse. Mirror of Kotlin.
    const labels = cavaqSequenceLabels(verse, 9);
    const synth = (skip: number | null): string => {
      const z = "\u200B";
      const cif = (l: string) => l.replace("m7b5", "m7(5-)").replace("dim7", "°");
      const chordLine = (r: typeof sheet.rows[number]) => {
        let s = "";
        for (const [c, bar] of r.chords) { while (s.length < c) s += " "; if (s.length > c) s += " "; s += cif(labels[bar]); }
        return s;
      };
      const out = ["Trem das Onze", "Adoniran Barbosa", "Tom: Am", "", `${z}[Intro] Dm  Bm7(5-)  Am/E  Am  Am/G  F#°`,
        `${z}         F7  E7  E7/B  Am  A7`, "", `${z}[Tab - Intro]`, "", "D|-------3-2-|", "G|---2-------|", "", `${z}[Primeira Parte]`, ""];
      sheet.rows.forEach((r, k) => {
        if (r.lyric === skip) return;
        if (r.chords.length > 0) {
          let line = z + chordLine(r);
          if (k === 3) line = line.split("  ").join("\t");
          if (k === 4) line = line.split(" ").join("\u00a0");
          out.push(line);
        }
        out.push(`${z}verso ${r.lyric}`);
        if (k % 4 === 3) out.push("");
      });
      out.push(`${z}[Primeira Parte]`);
      for (const r of sheet.rows) { if (r.chords.length > 0) out.push(z + chordLine(r)); out.push(`${z}outra ${r.lyric}`); }
      return out.join("\r\n");
    };
    const all = cavaqSheetSlotLyrics(sheet, labels, synth(null));
    check("cavaq a pasted Cifra page lines up under the right chords", all.every((l, i) => l === `verso ${i}`) && all.length === 23);
    const gap = cavaqSheetSlotLyrics(sheet, labels, synth(5));
    check("cavaq a missing pasted line leaves only its slot empty", gap.every((l, i) => l === (i === 5 ? null : `verso ${i}`)));
    const plain = cavaqSheetSlotLyrics(sheet, labels, "um\n\ndois");
    check("cavaq lyrics alone are taken in order", plain[0] === "um" && plain[1] === "dois" && plain[2] === null);
    const text = "\u200B[Intro] Dm  Bm7(5-)  Am/E\n\n   F#°  E7/G#   Am\nEu sou\r\n\u200B  Am\tE7\nBem cedo de manhã\n" +
      "E|--3--|\nE\n\u200B[Primeira Parte]\n\u200BDo outro lado";
    check("cavaq pasted roots come from the chord line above", cavaqPastedLyrics(text).map((p) => p.roots.join(",")).join("|") === "6,4,9|9,4|");
    check("cavaq pasted text keeps only lyric lines", cavaqSheetLyricLines(text).join("|") === "Eu sou|Bem cedo de manhã|Do outro lado");
  }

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
