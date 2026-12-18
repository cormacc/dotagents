#!/usr/bin/env tsx
import { footer, median, report, sample } from "./index.ts";

function assert(condition: unknown, message: string): asserts condition {
  if (!condition) throw new Error(message);
}
const near = (a: number | undefined, b: number) => a !== undefined && Math.abs(a - b) < 1e-9;

const usage = { input: 1000, output: 201, cacheRead: 9000 };
const t = { requestAt: 0, firstDeltaAt: 2000, endAt: 12000, thinkingStreamed: true };
const s = sample("spark/ds", usage, t);
assert(s.ttftMs === 2000, `ttft ${s.ttftMs}`);
assert(near(s.decode, 20), `decode ${s.decode}`); // 200 tokens after the first, in 10 s
assert(near(s.overall, 201 / 12), `overall ${s.overall}`);
assert(!s.hiddenReasoning, "streamed thinking is not hidden");
console.log("ok - TTFT, decode and overall rates from the timings");

const hidden = sample("openai/x", { ...usage, reasoning: 150 }, { ...t, thinkingStreamed: false });
assert(hidden.hiddenReasoning, "reasoning without thinking deltas is hidden");
assert(near(hidden.decode, 50 / 10), `hidden decode ${hidden.decode}`); // 51 streamed tokens
const shown = sample("x/y", { ...usage, reasoning: 150 }, t);
assert(!shown.hiddenReasoning && near(shown.decode, 20), "streamed reasoning counts in decode");
console.log("ok - hidden reasoning is left out of decode and flagged");

assert(sample("a/b", { ...usage, output: 10 }, t).decode === undefined, "short output");
assert(sample("a/b", usage, { ...t, endAt: 2100 }).decode === undefined, "short decode time");
console.log("ok - responses too short to measure give no decode rate");

assert(median([]) === undefined && median([3, 1, 2]) === 2 && median([4, 1, 3, 2]) === 2.5, "median");
console.log("ok - median");

const fast = sample("spark/ds", usage, { ...t, endAt: 7000 }); // 40 tok/s, TTFT 2 s
const slow = sample("spark/ds", usage, { requestAt: 0, firstDeltaAt: 6000, endAt: 26000, thinkingStreamed: true });
const f = footer([s, fast, slow]);
assert(f === "10.0 tok/s (med 20.0) · TTFT 6.0s (med 2.0s)", `footer: ${f}`);
assert(footer([]) === undefined, "no footer without samples");
console.log("ok - footer shows the last response and the medians");

const r = report([s, hidden, fast]);
assert(r.includes("spark/ds: 2 resp") && r.includes("openai/x: 1 resp"), r);
assert(r.includes("1 with hidden reasoning") && !r.split("\n")[1].includes("hidden"), r);
assert(r.includes("in 20000 (cached 18000)"), r);
assert(report([]).includes("no responses"), "empty report");
console.log("ok - report groups by model and flags hidden reasoning");
