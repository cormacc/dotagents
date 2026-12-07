#!/usr/bin/env tsx
/**
 * Tests for pi/extensions/meter/meter.ts.
 *
 * Unit: totals and line format. RPC: a dummy model makes one bash call, then
 * echoes the tool result it receives as its final text, so the test reads what
 * the model saw. The control run loads a no-op extension and must not show a
 * meter line; the earlier tool-result text must reach the model unchanged.
 */

import assert from "node:assert/strict";
import { mkdirSync, rmSync, writeFileSync } from "node:fs";
import { tmpdir } from "node:os";
import { dirname, join } from "node:path";
import { fileURLToPath } from "node:url";
import { createHarness } from "../test/support/rpc.ts";
import { duration, meterLine, tokens, totals } from "./meter.ts";

const here = dirname(fileURLToPath(import.meta.url));
let passed = 0, failed = 0;

async function test(name: string, fn: () => Promise<void> | void) {
  try {
    await Promise.race([fn(), new Promise((_, reject) => setTimeout(() => reject(new Error("timeout (30s)")), 30000))]);
    console.log(`ok - ${name}`); passed++;
  } catch (err: any) {
    console.log(`not ok - ${name}\n  # ${err.message}`); failed++;
  }
}

await test("totals sums assistant usage and counts assistant turns", () => {
  const usage = (input: number, cacheRead: number, output: number) => ({ input, cacheRead, cacheWrite: 1, output });
  const t = totals([
    { type: "session" },
    { type: "message", message: { role: "user" } },
    { type: "message", message: { role: "assistant", usage: usage(10, 100, 5) } },
    { type: "message", message: { role: "toolResult" } },
    { type: "message", message: { role: "assistant", usage: usage(20, 200, 7) } },
  ]);
  assert.deepEqual(t, { turns: 2, input: 30, cacheRead: 300, cacheWrite: 2, output: 12 });
});

await test("line format", () => {
  assert.equal(tokens(999), "999");
  assert.equal(tokens(48_250), "48.3k");
  assert.equal(tokens(1_210_000), "1.21M");
  assert.equal(duration(372_000), "6m12s");
  assert.equal(duration(3_900_000), "1h05m");
  assert.equal(
    meterLine({ turns: 3, input: 1000, cacheRead: 9000, cacheWrite: 0, output: 500 }, { tokens: 48_250, contextWindow: 1_000_000 }, 61_000),
    "[meter] turn 3 · context 48.3k of 1.00M tokens · session input 10.0k (cached 9.0k), output 500 · elapsed 1m01s",
  );
  assert.match(meterLine({ turns: 0, input: 0, cacheRead: 0, cacheWrite: 0, output: 0 }, undefined, 0), /context unknown tokens/);
});

function dummyLLM(dir: string): string {
  const path = join(dir, "dummy-llm.ts");
  writeFileSync(path, `
import type { ExtensionAPI } from "@earendil-works/pi-coding-agent";
import { createAssistantMessageEventStream, type AssistantMessage, type Context, type Model } from "@earendil-works/pi-ai";

function stream(model: Model<any>, context: Context) {
  const s = createAssistantMessageEventStream();
  (async () => {
    const output: AssistantMessage = {
      role: "assistant", content: [], api: model.api, provider: model.provider, model: model.id,
      usage: { input: 7, output: 3, cacheRead: 11, cacheWrite: 0, totalTokens: 21,
               cost: { input: 0, output: 0, cacheRead: 0, cacheWrite: 0, total: 0 } },
      stopReason: "stop", timestamp: Date.now(),
    };
    s.push({ type: "start", partial: output });
    const last = context.messages[context.messages.length - 1];
    if (last && last.role === "toolResult") {
      const seen = (last.content as any[]).filter((c) => c.type === "text").map((c) => c.text).join("\\n");
      output.content.push({ type: "text", text: "SEEN:" + seen });
      s.push({ type: "done", reason: "stop", message: output });
      s.end();
      return;
    }
    output.stopReason = "toolUse";
    const tc = { type: "toolCall" as const, id: "call_0", name: "bash", arguments: { command: "echo tool-output" } };
    output.content.push(tc);
    s.push({ type: "toolcall_start", contentIndex: 0, partial: output });
    s.push({ type: "toolcall_end", contentIndex: 0, toolCall: tc, partial: output });
    s.push({ type: "done", reason: "toolUse", message: output });
    s.end();
  })();
  return s;
}

export default function (pi: ExtensionAPI) {
  pi.registerProvider("dummy", {
    baseUrl: "http://localhost:1234", apiKey: "dummy", api: "openai-completions",
    models: [{ id: "dummy-model", name: "Dummy", reasoning: false, input: ["text"],
               cost: { input: 0, output: 0, cacheRead: 0, cacheWrite: 0 }, contextWindow: 128000, maxTokens: 4096 }],
    streamSimple: stream,
  });
}
`);
  return path;
}

async function seenByModel(ext: string): Promise<string> {
  const dir = join(tmpdir(), `pi-meter-${Date.now()}-${Math.random().toString(36).slice(2)}`);
  mkdirSync(join(dir, ".pi-agent"), { recursive: true });
  const harness = createHarness(ext, dir, { args: ["--provider", "dummy", "--model", "dummy-model", "--tools", "bash", "-e", dummyLLM(dir)] });
  try {
    await new Promise((r) => setTimeout(r, 500));
    harness.send({ type: "prompt", message: "run it" });
    const end = await harness.waitFor((e) => e.type === "agent_end", "agent end");
    const final = [...end.messages].reverse().find((m: any) => m.role === "assistant");
    return (final.content as any[]).filter((c) => c.type === "text").map((c) => c.text).join("\n");
  } finally {
    await harness.dispose();
    rmSync(dir, { recursive: true, force: true });
  }
}

const noop = join(tmpdir(), `pi-meter-noop-${process.pid}.ts`);
writeFileSync(noop, "export default function () {}\n");

await test("control: without the extension the model sees the tool output and no meter line", async () => {
  const seen = await seenByModel(noop);
  assert.match(seen, /^SEEN:tool-output/);
  assert.doesNotMatch(seen, /\[meter\]/);
});

await test("with the extension the model sees the tool output, then one meter line", async () => {
  const seen = await seenByModel(join(here, "meter.ts"));
  const lines = seen.replace(/^SEEN:/, "").split("\n").filter(Boolean);
  assert.equal(lines[0], "tool-output");
  assert.equal(lines.filter((l) => l.startsWith("[meter]")).length, 1, seen);
  assert.match(lines.at(-1)!, /^\[meter\] turn 1 · context [^ ]+ of 128\.0k tokens · session input 18 \(cached 11\), output 3 · elapsed \d+m\d\ds$/);
});

rmSync(noop, { force: true });
console.log(`\n# ${passed} passed, ${failed} failed`);
if (failed > 0) process.exit(1);
