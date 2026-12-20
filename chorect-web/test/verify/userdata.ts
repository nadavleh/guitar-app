// Area "userdata": the one export/import file of all user data (review E7). Reads the SAME
// fixture as the Kotlin twin's test (theory/.../UserDataBundleTest.kt), so a file written
// by one platform imports on the other, and both must reproduce it byte for byte.
// Run alone: npm run verify -- userdata

import { readFileSync } from "node:fs";
import {
  decodeUserData, encodeUserData, userDataSummary, mergeScores, mergeIntervalMisses,
  userDataFileName, skippedCount, emptyUserData, UserData, ScoreRow,
} from "../../src/theory/userData";
import { check } from "./harness";

export function run(): void {
  // dist-test/verify.js -> ../../tools/fixtures (same trick as the "version" area).
  const fixture = readFileSync(new URL("../../tools/fixtures/user-data-v1.json", import.meta.url), "utf8")
    .replace(/\r\n/g, "\n").trimEnd();
  const res = decodeUserData(fixture);
  check("fixture decodes", res.ok);
  if (!res.ok) return;
  const d: UserData = res.data;

  // --- every section ---
  check("exportedAt", d.exportedAt === "2026-12-10T09:00:00.000Z");
  check("tuning as MIDI numbers", (d.customTunings["Open D"] ?? []).join() === "38,45,50,54,57,62");
  check("saved beats", Object.keys(d.savedBeats).join("|") === "Samba groove|Partido");
  check("block line verbatim (UTF-8)", d.drumBlocks["Intro"] === "Intro=surdo:Marcação,Marcação");
  check("user phrase", d.userPhrases["My surdo"] === "My surdo=surdo:0:1,-,-,-");
  check("mixer levels", JSON.stringify(d.drumVolumes) === JSON.stringify({ surdo: 0.85, "tamborim:1": 0.5, "~master": 1 }));
  check("scores", d.challengeScores.length === 2 && d.challengeScores[0].dateMillis === 1765000000000 &&
    d.challengeScores[1].kind === "intervals");
  check("drill list", JSON.stringify(d.progressionMistakes) === JSON.stringify({ "I-vi-ii-V": 3, "ii-V-I": 1 }));
  check("drill take", d.progressionMistakeTakes["I-vi-ii-V"] === "0:48.52.55,45.48.52");
  check("settings carried", d.settings.accent === "teal");

  // --- byte-identical round trip (the Kotlin twin asserts the same) ---
  const once = encodeUserData(d);
  check("round trip reproduces the fixture byte for byte", once === fixture);
  const again = decodeUserData(once);
  check("re-decode equals", again.ok && encodeUserData(again.data) === once);

  // --- malformed entries are kept, not dropped ---
  check("bad tuning kept raw", d.kept.customTunings?.["Bad tuning"] === "E,A,D");
  check("beat with a reserved char in its name kept", d.kept.savedBeats !== undefined && "Bad, name" in d.kept.savedBeats);
  check("block whose line names another block kept", d.kept.drumBlocks !== undefined && "Mismatch" in d.kept.drumBlocks);
  check("out-of-range volume kept", d.kept.drumVolumes?.["loud"] === 1.5);
  check("bad score row kept", d.keptScores.length === 1);
  check("skipped count", skippedCount(d) === 5);
  check("kept entries are written back", once.includes("\"Bad tuning\": \"E,A,D\"") && once.includes("\"loud\": 1.5"));

  // --- unknown keys carried ---
  check("unknown setting carried", d.settings.futureSetting === true);
  check("unknown section carried", JSON.stringify(d.extraData.futureSection) === "{\"x\":1}");
  check("unknown top-level field carried", "note" in d.extra);

  // --- summary (same string as Kotlin) ---
  check("summary", userDataSummary(d) ===
    "2 beats, 1 block, 1 phrase, 1 tuning, 2 scores, 2 drill items, 1 drill take, " +
    "2 interval misses, 3 mixer levels, settings imported (5 unreadable entries skipped)");
  check("empty summary", userDataSummary(emptyUserData()) === "Nothing imported");

  // --- rejection ---
  const newer = decodeUserData(fixture.replace("\"version\": 1", "\"version\": 2"));
  check("newer version rejected with a message", !newer.ok && newer.message.includes("newer version"));
  check("non-JSON rejected", !decodeUserData("{not json").ok);
  check("other chorect file rejected", !decodeUserData("{\"format\":\"chorect-block\",\"version\":1}").ok);
  check("malformed section rejected", !decodeUserData("{\"format\":\"chorect-user-data\",\"version\":1,\"data\":{\"savedBeats\":[]}}").ok);
  const minimal = decodeUserData("{\"format\":\"chorect-user-data\",\"version\":1,\"data\":{}}");
  check("minimal file accepted", minimal.ok && userDataSummary(minimal.data) === "Nothing imported");

  // --- merges (same expectations as Kotlin) ---
  const row = (score: number, durationMs: number, dateMillis: number, kind: string): ScoreRow =>
    ({ score, total: 10, durationMs, dateMillis, kind });
  const a = row(5, 1000, 1, "progression"), b = row(9, 2000, 2, "progression"), c = row(7, 500, 3, "intervals");
  const merged = mergeScores([a], [b, { ...a }, c]);
  check("scores merged once each, best first", merged.length === 3 && merged[0] === b && merged[1] === a && merged[2] === c);
  const many: ScoreRow[] = [];
  for (let i = 1; i <= 12; i++) many.push({ score: i, total: 20, durationMs: 100, dateMillis: i, kind: "flavor" });
  check("best ten per kind", mergeScores([], many).map((r) => r.score).join() === "12,11,10,9,8,7,6,5,4,3");
  check("interval misses merged in date order",
    mergeIntervalMisses("7,1,5,60,300;4,0,3,62,100", "4,0,3,62,100;2,1,1,64,200") === "4,0,3,62,100;2,1,1,64,200;7,1,5,60,300");
  check("file name", userDataFileName("2026-12-10T09:00:00Z") === "chorect-data-2026-12-10.json");
}
