#!/usr/bin/env tsx
/**
 * RPC integration test for pi/extensions/sequential-bash.ts.
 *
 * A dummy model issues two bash calls in one assistant message: the first
 * sleeps, then appends "first"; the second appends "second" at once. In
 * Pi's default parallel mode the file reads "second, first"; with the
 * extension the batch runs in source order. The control run loads a no-op
 * extension, so the test fails if the dummy model stops producing a race.
 */

import { createHarness } from "./support/rpc.ts";
import { fileURLToPath } from "node:url";
import { dirname, join } from "node:path";
import { mkdirSync, readFileSync, rmSync, writeFileSync } from "node:fs";
import { tmpdir } from "node:os";

const __dirname = dirname(fileURLToPath(import.meta.url));
let passed = 0;
let failed = 0;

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
      usage: { input: 1, output: 1, cacheRead: 0, cacheWrite: 0, totalTokens: 2,
               cost: { input: 0, output: 0, cacheRead: 0, cacheWrite: 0, total: 0 } },
      stopReason: "stop", timestamp: Date.now(),
    };
    s.push({ type: "start", partial: output });
    const last = context.messages[context.messages.length - 1];
    if (last && last.role === "toolResult") {
      output.content.push({ type: "text", text: "Done." });
      s.push({ type: "done", reason: "stop", message: output });
      s.end();
      return;
    }
    output.stopReason = "toolUse";
    const commands = ["sleep 0.6; echo first\${SEQ_PREFIX:+-\$SEQ_PREFIX} >> order.txt", "echo second\${SEQ_PREFIX:+-\$SEQ_PREFIX} >> order.txt"];
    commands.forEach((command, i) => {
      const tc = { type: "toolCall" as const, id: "call_" + i, name: "bash", arguments: { command } };
      output.content.push(tc);
      s.push({ type: "toolcall_start", contentIndex: i, partial: output });
      s.push({ type: "toolcall_end", contentIndex: i, toolCall: tc, partial: output });
    });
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

async function runOrder(ext: string, settings?: Record<string, unknown>): Promise<string[]> {
  const dir = join(tmpdir(), `pi-seq-bash-${Date.now()}-${Math.random().toString(36).slice(2)}`);
  mkdirSync(join(dir, ".pi-agent"), { recursive: true });
  if (settings) writeFileSync(join(dir, ".pi-agent", "settings.json"), JSON.stringify(settings));
  const harness = createHarness(ext, dir, { args: ["--provider", "dummy", "--model", "dummy-model", "-e", dummyLLM(dir)] });
  try {
    await new Promise((r) => setTimeout(r, 500));
    const id = harness.send({ type: "prompt", message: "run both" });
    await harness.waitFor((e) => e.type === "agent_end", "agent end");
    await harness.waitFor((e) => e.type === "response" && e.id === id, "prompt response");
    return readFileSync(join(dir, "order.txt"), "utf8").trim().split("\n");
  } finally {
    await harness.dispose();
    rmSync(dir, { recursive: true, force: true });
  }
}

async function test(name: string, fn: () => Promise<void>) {
  try {
    await Promise.race([fn(), new Promise((_, reject) => setTimeout(() => reject(new Error("timeout (30s)")), 30000))]);
    console.log(`ok - ${name}`);
    passed++;
  } catch (err: any) {
    console.log(`not ok - ${name}\n  # ${err.message}`);
    failed++;
  }
}

const noop = join(tmpdir(), `pi-seq-bash-noop-${process.pid}.ts`);
writeFileSync(noop, "export default function () {}\n");

await test("control: without the extension the two bash calls run in parallel", async () => {
  const order = await runOrder(noop);
  if (order.join(",") !== "second,first") throw new Error(`expected second,first; got ${order.join(",")}`);
});

await test("with the extension a batch with bash runs in source order", async () => {
  const order = await runOrder(join(__dirname, "..", "sequential-bash.ts"));
  if (order.join(",") !== "first,second") throw new Error(`expected first,second; got ${order.join(",")}`);
});

await test("the override keeps the shellCommandPrefix setting", async () => {
  const order = await runOrder(join(__dirname, "..", "sequential-bash.ts"), { shellCommandPrefix: "export SEQ_PREFIX=applied" });
  if (order.join(",") !== "first-applied,second-applied") throw new Error(`got ${order.join(",")}`);
});

rmSync(noop, { force: true });
console.log(`\n# ${passed} passed, ${failed} failed`);
if (failed > 0) process.exit(1);
