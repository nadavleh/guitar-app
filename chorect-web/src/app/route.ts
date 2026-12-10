// URL-hash routes for the web port (GUI_DESIGN.md §3.3): `#neck`, `#ear/progressions`,
// `#drums`, … are written on every screen change so the browser Back button and deep
// links work. Pure string mapping, no DOM and no app-state imports, so test/verify can
// run it under Node. Keys are the `Sheet` / `EarSubMode` enum VALUES (string enums).
//
// Lockstep: n/a on Android — the app has no URL; its Back chain is a BackHandler.

/** Sheet enum value → hash slug. Home (no sheet) is "neck". */
const SHEET_SLUG: Readonly<Record<string, string>> = {
  Fretboard: "fretboard",
  Options: "settings",
  Tuner: "tuner",
  Loop: "loop",
  EarTraining: "ear",
  SambaLooper: "drums",
  Decompose: "decompose",
  CavaqProgressions: "sequences",
  RhythmUnits: "rhythm",
  Metronome: "metronome",
  ScalesTriads: "practice",
  Theory: "theory",
  Songs: "songs",
};

/** EarSubMode enum value → second hash segment under `#ear/`. */
const EAR_SLUG: Readonly<Record<string, string>> = {
  Progression: "progressions",
  Note2Chord: "note-to-chord",
  Flavor: "flavor",
  Inversions: "inversions",
  AugDim: "aug-dim",
  Intervals: "intervals",
  Drill: "drill",
  Workout: "workout",
};

export const HOME_SLUG = "neck";

/** The hash (without '#') for a screen. `earSub` is used only when the sheet is Ear. */
export function routeHash(sheet: string | null, earSub: string): string {
  if (sheet === null) return HOME_SLUG;
  const slug = SHEET_SLUG[sheet] ?? sheet;
  if (sheet === "EarTraining") {
    const sub = EAR_SLUG[earSub];
    return sub ? `${slug}/${sub}` : slug;
  }
  return slug;
}

export interface ParsedRoute {
  /** Sheet enum value, or null for home (the Neck). */
  sheet: string | null;
  /** EarSubMode enum value when the hash names one (only under `#ear/`). */
  earSub: string | null;
}

/** Parse a location hash (with or without '#'). Accepts the slugs above and, for old
 *  links, the bare Sheet enum names (`#EarTraining`, `#Tuner`, …). Returns null for an
 *  empty or unknown hash, so the caller keeps whatever screen it restored. */
export function parseRouteHash(hash: string): ParsedRoute | null {
  const raw = hash.replace(/^#/, "");
  if (raw === "") return null;
  const [head, sub] = raw.split("/", 2);
  if (head === HOME_SLUG) return { sheet: null, earSub: null };
  let sheet: string | null = null;
  for (const [value, slug] of Object.entries(SHEET_SLUG)) {
    if (slug === head || value === head) { sheet = value; break; }
  }
  if (sheet === null) return null;
  let earSub: string | null = null;
  if (sheet === "EarTraining" && sub !== undefined) {
    for (const [value, slug] of Object.entries(EAR_SLUG)) {
      if (slug === sub || value === sub) { earSub = value; break; }
    }
  }
  return { sheet, earSub };
}
