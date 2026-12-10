// Area "nav": URL-hash routes behind the browser Back button and deep links
// (src/app/route.ts, GUI_DESIGN.md §3.3). Run alone: npm run verify -- nav

import { readFileSync } from "node:fs";
import { check } from "./harness";
import { HOME_SLUG, parseRouteHash, routeHash, earChallengeInFlight } from "../../src/app/route";
import type { EarChallengeProbe } from "../../src/app/route";

/** The string values of `export enum <name> { A = "A", … }` in a source file, read as
 *  TEXT (importing appState/earTrainingState would run browser-facing module scope). */
function enumValues(rel: string, name: string): string[] {
  const src = readFileSync(new URL(rel, import.meta.url), "utf8");
  const body = new RegExp(`export enum ${name} \\{([^}]*)\\}`).exec(src)?.[1] ?? "";
  return [...body.matchAll(/=\s*"([^"]+)"/g)].map((m) => m[1]);
}

export function run(): void {
  const sheets = enumValues("../src/app/appState.ts", "Sheet");
  const subs = enumValues("../src/app/earTrainingState.ts", "EarSubMode");
  check(`found the Sheet enum (${sheets.length} values)`, sheets.length >= 13);
  check(`found the EarSubMode enum (${subs.length} values)`, subs.length >= 8);

  // Home.
  check("home writes #neck", routeHash(null, "Progression") === HOME_SLUG);
  const home = parseRouteHash("#neck");
  check("#neck parses to home", home !== null && home.sheet === null);
  check("empty hash = no route (keep the restored screen)", parseRouteHash("") === null && parseRouteHash("#") === null);
  check("unknown hash = no route", parseRouteHash("#nope") === null);

  // Every sheet round-trips, gets a lowercase slug, and no two sheets share one.
  const seen = new Set<string>();
  for (const s of sheets) {
    const h = routeHash(s, "Progression");
    const head = h.split("/")[0];
    check(`${s} has its own lowercase slug (${head})`, head === head.toLowerCase() && head !== s && !seen.has(head));
    seen.add(head);
    const p = parseRouteHash("#" + h);
    check(`#${h} round-trips to ${s}`, p !== null && p.sheet === s);
    // Old links used the bare enum name.
    const legacy = parseRouteHash("#" + s);
    check(`legacy #${s} still deep-links`, legacy !== null && legacy.sheet === s);
  }

  // Ear sub-modes ride in the second segment.
  check("ear progressions hash", routeHash("EarTraining", "Progression") === "ear/progressions");
  for (const sub of subs) {
    const h = routeHash("EarTraining", sub);
    check(`ear sub ${sub} has a slug (${h})`, h.startsWith("ear/") && h.length > 4);
    const p = parseRouteHash("#" + h);
    check(`#${h} round-trips to Ear/${sub}`, p !== null && p.sheet === "EarTraining" && p.earSub === sub);
  }
  const bareEar = parseRouteHash("#ear");
  check("#ear alone keeps the current sub-mode", bareEar !== null && bareEar.sheet === "EarTraining" && bareEar.earSub === null);
  check("sub-mode segment is ignored off Ear", parseRouteHash("#drums/progressions")?.earSub === null);

  // Back confirm covers every scored ear challenge, not only progressions.
  const idle: EarChallengeProbe = {
    progSubMode: "Progression", earMode: "Challenge", specialProgMode: false,
    challengeActive: false, challengeIndex: 0, challengeTotal: 10,
    advChActive: false, advChIndex: 0, advChallengeTotal: 10,
    n2cChActive: false, n2cChIndex: 0, n2cChallengeTotal: 10,
    flavorChActive: false, flavorChIndex: 0, flavorChallengeTotal: 10,
    invChActive: false, invChIndex: 0, invChallengeTotal: 10,
    adChActive: false, adChIndex: 0, augDimChallengeTotal: 10,
    intervalChActive: false, intervalChIndex: 0, intervalChallengeTotal: 10,
  };
  check("no run = no Back confirm", earChallengeInFlight(idle) === null);
  check("progression run in flight", earChallengeInFlight({ ...idle, challengeActive: true, challengeIndex: 3 }) === "progression");
  check("finished progression run = no confirm", earChallengeInFlight({ ...idle, challengeActive: true, challengeIndex: 10 }) === null);
  check("advanced run in flight", earChallengeInFlight({ ...idle, specialProgMode: true, advChActive: true }) === "advanced");
  check("progression run hidden behind Practice = no confirm",
    earChallengeInFlight({ ...idle, earMode: "Practice", challengeActive: true }) === null);
  check("interval run in flight (challenge-only, either mode)",
    earChallengeInFlight({ ...idle, progSubMode: "Intervals", earMode: "Practice", intervalChActive: true, intervalChIndex: 4 }) === "intervals");
  check("finished interval run = no confirm",
    earChallengeInFlight({ ...idle, progSubMode: "Intervals", intervalChActive: true, intervalChIndex: 10 }) === null);
  check("note-to-chord run in flight", earChallengeInFlight({ ...idle, progSubMode: "Note2Chord", n2cChActive: true }) === "note2chord");
  check("flavor run in flight", earChallengeInFlight({ ...idle, progSubMode: "Flavor", flavorChActive: true }) === "flavor");
  check("inversions run in flight", earChallengeInFlight({ ...idle, progSubMode: "Inversions", invChActive: true }) === "inversions");
  check("aug/dim run in flight", earChallengeInFlight({ ...idle, progSubMode: "AugDim", adChActive: true }) === "augdim");
  check("a run on another sub-mode does not block Back",
    earChallengeInFlight({ ...idle, progSubMode: "Workout", intervalChActive: true }) === null);
}
