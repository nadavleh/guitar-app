// Every user-chosen ear-training setting and its saved "key=value" line format, lifted
// out of EarTrainingState.exportSettings/importSettings so the codec is checkable (review
// G1). Questions, scores and other per-run state are deliberately NOT here.
//
// `tab` and `source` are the app's own values (EarSubMode / ChallengeSource); the app
// validates them, the codec only carries them.
//
// Mirror of Kotlin theory/.../EarSettings.kt (EarSettings, EarSettingsPatch, EarSettingsCodec).

import { ChordTypeLevel, IntervalDirection, IntervalSource, TrainingMode, intervalScaleSteps, INTERVAL_TRITONE_STEP } from "./eartraining";
import { Kv } from "./sessionCodecs";

export interface EarSettings {
  /** The on/off settings, keyed by EAR_SETTING_BOOL_KEYS. */
  bools: ReadonlyMap<string, boolean>;
  bpm: number;
  carVolume: number;
  level: ChordTypeLevel;
  tab: string;
  source: string;
  intervalDirection: IntervalDirection;
  intervalSource: IntervalSource;
  intervalMode: TrainingMode;
  advCategory: string;
  fixedKey: number | null;
  flavorAllowed: ReadonlySet<string>;
  invAllowed: ReadonlySet<string>;
  augDimAllowed: ReadonlySet<string>;
  intervalSteps: ReadonlySet<number>;
}

/** What a saved settings string restores: null when the line is missing or invalid (that
 *  setting keeps its value). `fixedKeyPresent` tells a missing "fixedKey" line (keep)
 *  from one holding no valid key (clear it to random). */
export interface EarSettingsPatch {
  bools: Map<string, boolean>;
  bpm: number | null;
  carVolume: number | null;
  level: ChordTypeLevel | null;
  tab: string | null;
  source: string | null;
  intervalDirection: IntervalDirection | null;
  intervalSource: IntervalSource | null;
  intervalMode: TrainingMode | null;
  advCategory: string | null;
  fixedKeyPresent: boolean;
  fixedKey: number | null;
  flavorAllowed: Set<string> | null;
  invAllowed: Set<string> | null;
  augDimAllowed: Set<string> | null;
  intervalSteps: Set<number> | null;
}

/** The on/off settings, in their saved (and restore) order. */
export const EAR_SETTING_BOOL_KEYS: readonly string[] = [
  "shell", "mix", "harmMinor", "incMajor", "incMinor", "fret",
  "boostTonic", "follow", "showAnsMiss", "kbMinor",
  "flMajor", "flMinor", "flFret", "refChords", "carAuto", "carSpeak",
  "tapAudition", "lpCoach", "invFret", "adFret",
  "ivCadence", "ivUnison", "ivBoth", "ivFret", "ivMisses", "ivHarm",
  "ivRandKey", "adv", "circle", "iii", "t6",
];

export const EAR_SETTING_ADV_CATEGORIES: readonly string[] = ["advanced", "sus", "advanced2"];
export const EAR_SETTING_BPM_MIN = 40;
export const EAR_SETTING_BPM_MAX = 220;

/** A plain decimal number (optionally with an exponent), as both platforms write one. */
const DECIMAL = /^-?\d+(\.\d+)?([eE][-+]?\d+)?$/;

const strSetText = (v: ReadonlySet<string>): string => [...v].map((x) => "~" + x).join("|");

/** "key=value" lines; a missing bool reads as off. */
export function encodeEarSettings(s: EarSettings): string {
  const lines: string[] = [];
  for (const k of EAR_SETTING_BOOL_KEYS) lines.push(`${k}=${s.bools.get(k) === true ? "1" : "0"}`);
  lines.push(`bpm=${s.bpm}`);
  lines.push(`carVol=${s.carVolume}`);
  lines.push(`level=${s.level}`);
  lines.push(`tab=${s.tab}`);
  lines.push(`source=${s.source}`);
  lines.push(`ivDir=${s.intervalDirection}`);
  lines.push(`ivSource=${s.intervalSource}`);
  lines.push(`ivMode=${s.intervalMode}`);
  lines.push(`advCat=${s.advCategory}`);
  lines.push(`fixedKey=${s.fixedKey === null ? "" : String(s.fixedKey)}`);
  lines.push(`flAllowed=${strSetText(s.flavorAllowed)}`);
  lines.push(`invAllowed=${strSetText(s.invAllowed)}`);
  lines.push(`adAllowed=${strSetText(s.augDimAllowed)}`);
  lines.push(`ivSteps=${[...s.intervalSteps].sort((a, b) => a - b).join(",")}`);
  lines.push("ivAll=1");
  return lines.join("\n");
}

function oneOf<T extends string>(v: string | undefined, values: readonly T[]): T | null {
  return v !== undefined && (values as readonly string[]).includes(v) ? v as T : null;
}

/** Parse encodeEarSettings output. Unknown keys and bad values are dropped, so an older or
 *  newer saved string never breaks launch. Integers are strict ("-?digits"). */
export function decodeEarSettings(raw: string): EarSettingsPatch {
  const m = new Map<string, string>();
  for (const l of raw.split("\n")) { const i = l.indexOf("="); if (i > 0) m.set(l.slice(0, i), l.slice(i + 1)); }
  const strSet = (k: string): Set<string> | null => {
    const v = m.get(k);
    return v ? new Set(v.split("|").map((x) => (x.startsWith("~") ? x.slice(1) : x))) : null;
  };
  const bools = new Map<string, boolean>();
  for (const k of EAR_SETTING_BOOL_KEYS) { const v = m.get(k); if (v === "1") bools.set(k, true); else if (v === "0") bools.set(k, false); }
  const bpm = Kv.int(m.get("bpm"));
  const volText = m.get("carVol");
  const vol = volText !== undefined && DECIMAL.test(volText) ? Number(volText) : NaN;
  const fixedKey = Kv.int(m.get("fixedKey"));
  const mode = oneOf(m.get("ivMode"), Object.values(TrainingMode));
  let steps = m.get("ivSteps")?.split(",")
    .map((x) => Kv.int(x)).filter((v): v is number => v !== null && v >= 0 && v <= 12);
  // Saved before every half step had a box (no "ivAll"): a single scale hid the other
  // scale's steps but kept them selected. They would now be drawn, so drop them.
  if (steps && steps.length > 0 && !m.has("ivAll") && mode !== null && bools.get("ivBoth") === false) {
    const scale = intervalScaleSteps(mode, false);
    const kept = steps.filter((s) => scale.has(s) || s === 0 || s === INTERVAL_TRITONE_STEP);
    steps = kept.length > 0 ? kept : [...scale];
  }
  return {
    bools,
    bpm: bpm !== null && bpm >= EAR_SETTING_BPM_MIN && bpm <= EAR_SETTING_BPM_MAX ? bpm : null,
    carVolume: vol >= 0 && vol <= 1 ? vol : null,
    level: oneOf(m.get("level"), Object.values(ChordTypeLevel)),
    tab: m.get("tab") ?? null,
    source: m.get("source") ?? null,
    intervalDirection: oneOf(m.get("ivDir"), Object.values(IntervalDirection)),
    intervalSource: oneOf(m.get("ivSource"), Object.values(IntervalSource)),
    intervalMode: mode,
    advCategory: oneOf(m.get("advCat"), EAR_SETTING_ADV_CATEGORIES),
    fixedKeyPresent: m.has("fixedKey"),
    fixedKey: fixedKey !== null && fixedKey >= 0 && fixedKey <= 11 ? fixedKey : null,
    flavorAllowed: strSet("flAllowed"),
    invAllowed: strSet("invAllowed"),
    augDimAllowed: strSet("adAllowed"),
    intervalSteps: steps && steps.length > 0 ? new Set(steps) : null,
  };
}
