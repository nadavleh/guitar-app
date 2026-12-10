#!/usr/bin/env node
// Kotlin/JS <-> goldens parity (backend review G3).
//
// Loads the theory engine compiled to JavaScript by Kotlin Multiplatform
// (`./gradlew :theory:jsNodeProductionLibraryDistribution`), asks it to render every
// golden fixture, and diffs each one against tools/goldens/*.json — the files the JVM
// writes (GoldensTest keeps them fresh) and the TypeScript port is verified against
// (chorect-web verify area `goldens`). So JVM, Kotlin/JS and TS all agree on one truth.
//
// Usage: node tools/kmp-goldens-parity.cjs [libraryDir] [goldensDir]
//   defaults: theory/build/dist/js/productionLibrary   tools/goldens
// Exit 0 = every file byte-identical (after CRLF normalisation), 1 = any difference.
"use strict";
const fs = require("fs");
const path = require("path");

const root = path.resolve(__dirname, "..");
const libDir = path.resolve(process.argv[2] || path.join(root, "theory/build/dist/js/productionLibrary"));
const goldDir = path.resolve(process.argv[3] || path.join(root, "tools/goldens"));

const lib = require(path.join(libDir, "chorect-theory.js"));
const api = lib.app.guitar.theory.tools;

/** First differing line, for a readable failure. */
function firstDiff(a, b) {
  const la = a.split("\n"), lb = b.split("\n");
  for (let i = 0; i < Math.max(la.length, lb.length); i++) {
    if (la[i] !== lb[i]) return `line ${i + 1}:\n    kotlin/js: ${la[i]}\n    golden:    ${lb[i]}`;
  }
  return "(no line differs)";
}

const names = Array.from(api.goldenNames());
const onDisk = fs.readdirSync(goldDir).filter((f) => f.endsWith(".json")).sort();
let failures = 0;

const missing = onDisk.filter((f) => !names.includes(f));
const extra = names.filter((f) => !onDisk.includes(f));
if (missing.length || extra.length) {
  failures++;
  console.error(`FAIL file set: on disk only ${JSON.stringify(missing)}, Kotlin/JS only ${JSON.stringify(extra)}`);
}

for (const name of names) {
  const file = path.join(goldDir, name);
  if (!fs.existsSync(file)) continue;
  const golden = fs.readFileSync(file, "utf8").replace(/\r\n/g, "\n");
  const got = api.goldenJson(name);
  if (got === golden) {
    console.log(`ok   ${name}`);
    continue;
  }
  failures++;
  // Same values, different text (number formatting) is still a failure, but say so.
  let sameValues = false;
  try { sameValues = JSON.stringify(JSON.parse(got)) === JSON.stringify(JSON.parse(golden)); } catch (_) { /* unparsable */ }
  console.error(`FAIL ${name}${sameValues ? " (same values, different text)" : ""}\n  ${firstDiff(got, golden)}`);
}

console.log(failures ? `\n${failures} golden file(s) differ between Kotlin/JS and tools/goldens` :
  `\nKotlin/JS reproduces all ${names.length} golden files exactly`);
process.exit(failures ? 1 : 0);
