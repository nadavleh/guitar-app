// Area "trouble": the trouble drill (pinned to the same values as Kotlin TroubleDrillTest).
// Run alone: npm run verify -- trouble

import { TrainingMode, progressionKey, encodeBarConfusions, decodeBarConfusions, appendBarConfusion, barConfusionsOf,
  troubleMoveWeights, troubleCandidates, buildTroubleList, pickTroubleItem, troubleMoveLabel, BarConfusion, TROUBLE_MAX_KEPT,
  TROUBLE_LIST_SIZE } from "../../src/theory";
import { check } from "./harness";

export function run(): void {
  const confusions: BarConfusion[] = [
    { major: true, from: 1, to: 6, guess: 4, dateMillis: 1000 },
    { major: true, from: 1, to: 6, guess: 4, dateMillis: 2000 },
    { major: false, from: 1, to: 3, guess: 6, dateMillis: 3000 },
  ];
  const enc = encodeBarConfusions(confusions);
  check("trouble: storage text", enc === "1,1,6,4,1000;1,1,6,4,2000;0,1,3,6,3000");
  check("trouble: round trip drops bad rows", JSON.stringify(decodeBarConfusions(enc + ";1,0,6,4,5;x;1,1,6,4,-3")) === JSON.stringify(confusions));
  let l: BarConfusion[] = [];
  for (let i = 1; i <= 600; i++) l = appendBarConfusion(l, { ...confusions[0], dateMillis: i });
  check("trouble: keeps the newest only", l.length === TROUBLE_MAX_KEPT && l[0].dateMillis === 101);
  check("trouble: confusions of a question", JSON.stringify(barConfusionsOf({ mode: TrainingMode.Major, degrees: [1, 6, 4, 5] }, [4, 3, 4, null], 7)) ===
    JSON.stringify([{ major: true, from: 5, to: 1, guess: 4, dateMillis: 7 }, { major: true, from: 1, to: 6, guess: 3, dateMillis: 7 }]));
  const w = troubleMoveWeights(confusions, [["maj:1,6,4,5", 2], ["bad", 9]], [{ asked: 5, ascending: true, guess: 7, tonicMidi: 60, dateMillis: 1 }]);
  const shown = [...w.entries()].map(([k, v]) => `${k}=${v}`).join(" ");
  check(`trouble: move weights match Kotlin (${shown})`, shown === "maj:1>6=10 min:1>3=4 maj:6>4=2 maj:4>5=2 maj:5>1=3 maj:1>4=1 maj:2>5=1 maj:3>6=1 maj:6>2=1 maj:7>3=1 min:1>4=1 min:2>5=1 min:3>6=1 min:4>7=1 min:5>1=1 min:7>3=1");
  const list = buildTroubleList(w, troubleCandidates(true, true));
  const ls = list.map((it) => `${progressionKey(it.prog)}/${it.score}/${it.topMove}`).join(" ");
  check(`trouble: list matches Kotlin (${ls})`, ls === "maj:1,6,4,5/17/maj:1>6 maj:4,5,1,6/17/maj:1>6 maj:1,6,2,5/15/maj:1>6 maj:6,2,5,1/15/maj:1>6 maj:1,6,3,5/13/maj:1>6 maj:1,6,4,1/12/maj:1>6 maj:1,6,3,4/10/maj:1>6 maj:1,6,5,4/10/maj:1>6 maj:1,4,5,1/6/maj:5>1 min:1,3,6,5@3/6/min:1>3" && list.length <= TROUBLE_LIST_SIZE);
  check("trouble: labels", troubleMoveLabel("maj:1>6") === "I → vi" && troubleMoveLabel("min:1>3") === "i → bIII");
  check("trouble: nothing known = empty list", buildTroubleList(new Map(), troubleCandidates(true, true)).length === 0);
  check("trouble: mode flags honoured", troubleCandidates(true, false).every((p) => p.mode === TrainingMode.Major));
  let seed = 3;
  const rng = { int: (b: number) => { seed = (seed * 1103515245 + 12345) % 2147483648; return seed % b; }, bool: () => false };
  let ok = true;
  for (let i = 0; i < 50; i++) if (progressionKey(pickTroubleItem(list, "maj:1,6,4,5", rng)!.prog) === "maj:1,6,4,5") ok = false;
  check("trouble: pick never repeats the last one", ok);
}
