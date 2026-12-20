// Area "audiograph": the web engine's voice graph on a fake AudioContext (backend review
// G4 / B3, web side). Android's B3 bug was a send bus carrying a dry copy that the mixer
// added back (output = dry·(1 + send) + wet); VoiceMixerTest pins the fix there. This
// pins the web graph's equivalent: a voice's dry path goes straight to the master at a
// level that does not depend on the Reverb send, the send only feeds the reverb bus, and
// every route from the reverb bus back to the master passes through a convolver (wet only).
// Run alone: npm run verify -- audiograph

import { check } from "./harness";
import { WebAudioEngine, Timbres } from "../../src/audio";

class FakeParam {
  value = 0;
  /** linearRampToValueAtTime targets, in call order. */
  readonly ramps: number[] = [];
  setValueAtTime(v: number): this { this.value = v; return this; }
  linearRampToValueAtTime(v: number): this { this.ramps.push(v); return this; }
  exponentialRampToValueAtTime(v: number): this { this.ramps.push(v); return this; }
  setTargetAtTime(): this { return this; }
  cancelScheduledValues(): this { return this; }
  cancelAndHoldAtTime(): this { return this; }
}

class FakeNode {
  readonly edges: FakeNode[] = [];
  readonly gain = new FakeParam();
  readonly pan = new FakeParam();
  readonly playbackRate = new FakeParam();
  readonly frequency = new FakeParam();
  readonly Q = new FakeParam();
  buffer: unknown = null;
  curve: unknown = null;
  oversample = "none";
  type = "";
  onended: (() => void) | null = null;
  constructor(readonly kind: string) {}
  connect(n: FakeNode): FakeNode { this.edges.push(n); return n; }
  disconnect(): void { /* graph kept for inspection */ }
  start(): void { /* silent */ }
  stop(): void { /* silent */ }
}

class FakeContext {
  readonly sampleRate = 48000;
  readonly currentTime = 0;
  readonly state = "running";
  readonly destination = new FakeNode("destination");
  readonly nodes: FakeNode[] = [];
  private make(kind: string): FakeNode { const n = new FakeNode(kind); this.nodes.push(n); return n; }
  createGain(): FakeNode { return this.make("gain"); }
  createConvolver(): FakeNode { return this.make("convolver"); }
  createBiquadFilter(): FakeNode { return this.make("biquad"); }
  createWaveShaper(): FakeNode { return this.make("shaper"); }
  createBufferSource(): FakeNode { return this.make("source"); }
  createStereoPanner(): FakeNode { return this.make("panner"); }
  createBuffer(channels: number, length: number, sampleRate: number): unknown {
    const data = Array.from({ length: channels }, () => new Float32Array(length));
    return { numberOfChannels: channels, length, sampleRate, getChannelData: (c: number) => data[c], copyToChannel: () => { /* unused */ } };
  }
  addEventListener(): void { /* no state changes */ }
  resume(): Promise<void> { return Promise.resolve(); }
}

/** Every node reachable from `from` without passing through `blocked` kinds reaches `to`? */
function reaches(from: FakeNode, to: FakeNode, blocked: string | null): boolean {
  const seen = new Set<FakeNode>();
  const stack = [from];
  while (stack.length) {
    const n = stack.pop()!;
    if (n === to) return true;
    if (seen.has(n) || (blocked !== null && n.kind === blocked && n !== from)) continue;
    seen.add(n);
    stack.push(...n.edges);
  }
  return false;
}

/** One played note's voice nodes: [source, env, panner, send], and the context. */
function playOne(send: number): { ctx: FakeContext; src: FakeNode; env: FakeNode; panner: FakeNode; sendNode: FakeNode } | null {
  const g = globalThis as unknown as Record<string, unknown>;
  const hadWindow = "window" in g;
  const oldWindow = g.window;
  let ctx: FakeContext | null = null;
  // `new Ctor(...)` returns the object a plain function returns: our fake context.
  const Ctor = function (): FakeContext { ctx = new FakeContext(); return ctx; };
  g.window = { AudioContext: Ctor };
  try {
    const engine = new WebAudioEngine();
    engine.setReverbSend(send);
    engine.playNote(60, 400, Timbres.Guitar);
  } finally {
    if (hadWindow) g.window = oldWindow; else delete g.window;
  }
  const c = ctx as FakeContext | null;
  if (c === null) return null;
  const src = c.nodes.filter((n) => n.kind === "source").pop();
  const env = src?.edges[0];
  const panner = env?.edges[0];
  const sendNode = panner?.edges.find((n) => n.kind === "gain" && n.edges.length === 1 && n.edges[0].edges.some((e) => e.kind === "gain"));
  if (!src || !env || !panner || !sendNode) return null;
  return { ctx: c, src, env, panner, sendNode };
}

export function run(): void {
  const dry = playOne(0);
  const wet = playOne(0.8);
  check("audiograph: a note builds source -> env -> panner (+ send)", dry !== null && wet !== null);
  if (!dry || !wet) return;
  // The master is what the panner feeds besides the send; the reverb bus is what the send feeds.
  const master = wet.panner.edges.find((n) => n !== wet.sendNode);
  const bus = wet.sendNode.edges[0];
  check("audiograph: the panner feeds the master directly (dry path)", master !== undefined && master.kind === "gain");
  if (!master) return;
  check("audiograph: the send gain is the Reverb setting", Math.abs(wet.sendNode.gain.value - 0.8) < 1e-9 && dry.sendNode.gain.value === 0);
  check("audiograph: the send feeds only the reverb bus", wet.sendNode.edges.length === 1 && bus !== master);
  check("audiograph: the dry level does not depend on the send (same envelope peak)",
    JSON.stringify(wet.env.gain.ramps) === JSON.stringify(dry.env.gain.ramps) && wet.env.gain.ramps.length > 0);
  check("audiograph: the reverb bus reaches the master", reaches(bus, master, null));
  check("audiograph: ...but only through a convolver (wet only, no dry copy)", !reaches(bus, master, "convolver"));
  check("audiograph: the panner has exactly the dry and send outputs", wet.panner.edges.length === 2);
}
