// Area "persist": the localStorage load/save helpers behind AppState (review E1, E2, E6).
// Kotlin twin of the keep-undecodable-entries rule: theory/.../PersistedEntriesTest.kt.
// Run alone: npm run verify -- persist

import {
  SCHEMA_VERSION, backupKey, parseBlob, applyFields, decodeEntries, decodeRows, withKept,
  unknownFields, safeSetItem, DebouncedSaver, Timers,
} from "../../src/app/persist";
import { check } from "./harness";

export function run(): void {

  // --- E1: a malformed blob or field never aborts the rest of the load ---
  check("schema version is a positive integer", Number.isInteger(SCHEMA_VERSION) && SCHEMA_VERSION >= 1);
  check("backup key sits beside the live key", backupKey("chorect-web.v1") === "chorect-web.v1.bak");
  check("non-JSON blob parses to null", parseBlob("{not json") === null);
  check("non-object JSON parses to null", parseBlob("[1,2]") === null && parseBlob("42") === null && parseBlob("null") === null);
  {
    const blob = parseBlob(JSON.stringify({ a: 1, customTunings: { x: "not an array" }, b: "two" }))!;
    const got: Record<string, unknown> = {};
    const failed = applyFields(blob, {
      a: (v) => { got.a = v; },
      customTunings: (v) => { decodeEntries(v, () => { throw new Error("boom"); }, () => {}); throw new Error("field broke"); },
      b: (v) => { got.b = v; },
      absent: () => { got.absent = true; },
    });
    check("a throwing field is reported, by name", failed.length === 1 && failed[0] === "customTunings");
    check("fields after the throwing one still load", got.a === 1 && got.b === "two");
    check("appliers of absent fields are not run", !("absent" in got));
  }

  // --- E6: undecodable entries are kept raw and written back unchanged ---
  {
    const stored = { Good: [40, 45, 50, 55, 59, 64], Broken: "garbage", Also: [1, "x"] };
    const decoded = new Map<string, number[]>();
    const kept = decodeEntries<number[]>(stored,
      (x) => (Array.isArray(x) && (x as unknown[]).every((n) => typeof n === "number") ? (x as number[]) : null),
      (k, t) => { decoded.set(k, t); });
    check("decodable entries are decoded", decoded.size === 1 && decoded.has("Good"));
    check("undecodable entries are kept raw", Object.keys(kept).join() === "Broken,Also" && kept.Broken === "garbage");
    const current: Record<string, unknown> = Object.fromEntries(decoded);
    current.New = [38, 45, 50, 55, 59, 64];
    const out = withKept(current, kept);
    check("save writes kept entries back next to the current ones",
      JSON.stringify(out) === JSON.stringify({ Good: stored.Good, New: current.New, Broken: "garbage", Also: [1, "x"] }));
    const resaved = withKept({ Broken: [40, 45, 50, 55, 59, 64] }, kept);
    check("a key saved again by the user wins over its old unreadable entry",
      Array.isArray(resaved.Broken) && Object.keys(resaved).join() === "Broken,Also");
    let threw = false;
    try { decodeEntries("not an object", () => null, () => {}); } catch { threw = true; }
    check("a map field that is not an object fails as a whole field", threw);
  }
  {
    const r = decodeRows<number>([1, "x", 3], (x) => (typeof x === "number" ? x : null));
    check("rows: good rows decoded, bad rows kept raw", r.rows.join() === "1,3" && r.kept.length === 1 && r.kept[0] === "x");
  }
  {
    const extra = unknownFields({ known: 1, fromNewerVersion: { a: 1 } }, new Set(["known"]));
    check("fields of a newer version are kept for the next save",
      Object.keys(extra).join() === "fromNewerVersion");
  }

  // --- E2: guarded and debounced saves ---
  check("safeSetItem swallows a quota error", safeSetItem({ setItem: () => { throw new Error("QuotaExceededError"); } }, "k", "v") === false);
  {
    const store = new Map<string, string>();
    check("safeSetItem writes normally", safeSetItem({ setItem: (k, v) => { store.set(k, v); } }, "k", "v") && store.get("k") === "v");
  }
  {
    let now = 0;
    let nextId = 1;
    const timers = new Map<number, { at: number; fn: () => void }>();
    const fake: Timers = {
      set: (fn, ms) => { const id = nextId++; timers.set(id, { at: now + ms, fn }); return id; },
      clear: (h) => { timers.delete(h as number); },
    };
    const advance = (ms: number): void => {
      now += ms;
      for (const [id, t] of [...timers]) if (t.at <= now) { timers.delete(id); t.fn(); }
    };
    let writes = 0;
    const saver = new DebouncedSaver(() => { writes++; }, 300, fake);
    for (let i = 0; i < 20; i++) { saver.schedule(); advance(16); }   // a slider drag at 60 fps
    check("no write while the drag is still moving", writes === 0 && saver.pending);
    advance(300);
    check("one write once the drag settles", writes === 1 && !saver.pending);
    saver.schedule();
    saver.flush();
    check("flush (pagehide) writes a pending change at once", writes === 2 && timers.size === 0);
    saver.flush();
    check("flush with nothing pending writes nothing", writes === 2);
    saver.schedule();
    saver.cancel();
    advance(1000);
    check("cancel (another tab saved) drops the pending write", writes === 2);
  }
}
