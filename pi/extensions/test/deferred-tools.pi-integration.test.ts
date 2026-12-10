#!/usr/bin/env tsx
/**
 * The browser, Herdr, Emacs buffer and Dataspex tools are deferred: they are
 * registered but not declared to the model until tool_search loads them.
 * Loads the four owning extensions in the installed Pi, driven by a scripted
 * fake model that calls tool_search.
 */

import { mkdtempSync, rmSync, writeFileSync } from "node:fs";
import { tmpdir } from "node:os";
import { dirname, join } from "node:path";
import { fileURLToPath } from "node:url";
import { createHarness, type Harness } from "./support/rpc.ts";

const here = dirname(fileURLToPath(import.meta.url));
const ext = (p: string) => join(here, "..", p);

const DEFERRED = [
  "browser_nav", "browser_eval", "browser_tabs", "browser_screenshot", "browser_viewport", "browser_inspect", "browser_cookies", "browser_pick",
  "herdr_layout", "herdr_pane", "herdr_agent",
  "emacs_read", "emacs_write", "emacs_ts_query",
  "dataspex",
];
const SEARCHES: Record<string, string> = {
  "search-browser": "browser screenshot",
  "search-herdr": "herdr pane",
  "search-emacs": "emacs buffer read",
  "search-dataspex": "dataspex",
};
const EXPECT: Record<string, string> = {
  "search-browser": "browser_screenshot",
  "search-herdr": "herdr_pane",
  "search-emacs": "emacs_read",
  "search-dataspex": "dataspex",
};

let passed = 0;
let failed = 0;
async function test(name: string, fn: () => Promise<void>) {
  try {
    await fn();
    console.log(`ok - ${name}`);
    passed++;
  } catch (err) {
    console.log(`not ok - ${name}`);
    console.log(`  # ${err instanceof Error ? err.message : String(err)}`);
    failed++;
  }
}
function assert(condition: unknown, message: string): asserts condition {
  if (!condition) throw new Error(message);
}

/** A fake provider that calls tool_search once for a scripted prompt, and a /tools probe command. */
function probe(dir: string): string {
  const path = join(dir, "probe.ts");
  writeFileSync(path, `
import type { ExtensionAPI } from "@earendil-works/pi-coding-agent";
import { createAssistantMessageEventStream, type AssistantMessage, type Context, type Model } from "@earendil-works/pi-ai";
const searches: Record<string, string> = ${JSON.stringify(SEARCHES)};
let seq = 0;
function stream(model: Model<any>, context: Context) {
  const s = createAssistantMessageEventStream();
  const out: AssistantMessage = { role: "assistant", content: [], api: model.api, provider: model.provider, model: model.id,
    usage: { input: 1, output: 1, cacheRead: 0, cacheWrite: 0, totalTokens: 2, cost: { input: 0, output: 0, cacheRead: 0, cacheWrite: 0, total: 0 } },
    stopReason: "stop", timestamp: Date.now() };
  const msgs: any[] = context.messages as any[];
  let lastUser = -1;
  for (let i = msgs.length - 1; i >= 0; i--) if (msgs[i].role === "user") { lastUser = i; break; }
  const user = msgs[lastUser];
  const text = typeof user?.content === "string" ? user.content : (user?.content ?? []).filter((c: any) => c.type === "text").map((c: any) => c.text).join(" ");
  const first = msgs.slice(lastUser + 1).every((m) => m.role !== "assistant");
  const query = first ? searches[text] : undefined;
  s.push({ type: "start", partial: out });
  out.content.push({ type: "text", text: query ? "Searching." : "Done." });
  if (query) {
    out.stopReason = "toolUse";
    out.content.push({ type: "toolCall", id: "call_" + (++seq), name: "tool_search", arguments: { query } });
  }
  s.push({ type: "done", reason: out.stopReason as any, message: out });
  s.end();
  return s;
}
export default function (pi: ExtensionAPI) {
  pi.registerProvider("fake", { baseUrl: "http://localhost:1", apiKey: "fake", api: "openai-completions",
    models: [{ id: "fake-model", name: "Fake", reasoning: false, input: ["text"],
      cost: { input: 0, output: 0, cacheRead: 0, cacheWrite: 0 }, contextWindow: 128000, maxTokens: 4096 }],
    streamSimple: stream });
  pi.registerCommand("tools", { description: "report tools", handler: async (_a, ctx) => {
    ctx.ui.notify(JSON.stringify({ active: pi.getActiveTools(),
      all: pi.getAllTools().map((t: any) => ({ name: t.name, exposure: t.exposure ?? "direct" })) }), "info");
  } });
}
`);
  return path;
}

async function tools(h: Harness): Promise<{ active: string[]; all: Array<{ name: string; exposure: string }> }> {
  const since = h.events.length;
  h.send({ type: "prompt", message: "/tools" });
  const note = await h.waitFor((e) => e.type === "extension_ui_request" && e.method === "notify" && String(e.message).startsWith("{\"active\""), "tools report", { since });
  return JSON.parse(note.message);
}

async function run(h: Harness, message: string): Promise<any[]> {
  const since = h.events.length;
  const id = h.send({ type: "prompt", message });
  const response = await h.waitFor((e) => e.type === "response" && e.id === id, `response to ${message}`, { since });
  assert(response.success, `prompt failed: ${response.error}`);
  await h.waitFor((e) => e.type === "agent_settled" || (e.type === "agent_end" && !e.willRetry), `end of ${message}`, { since });
  return h.events.slice(since).filter((e: any) => e.type === "tool_execution_end");
}
const text = (end: any) => (end?.result?.content ?? []).filter((c: any) => c.type === "text").map((c: any) => c.text).join("\n");

(async function main() {
  const dir = mkdtempSync(join(tmpdir(), "pi-deferred-tools-"));
  const h = createHarness(probe(dir), dir, {
    args: ["--no-extensions", "--no-skills", "--no-prompt-templates", "--no-context-files", "--no-approve",
      "-e", "builtin:tool-search", "--tools", "+tool_search",
      "-e", ext("chromium/index.ts"), "-e", ext("herdr-orch/index.ts"), "-e", ext("emacsclient/index.ts"), "-e", ext("dataspex/index.ts"),
      "--provider", "fake", "--model", "fake-model"],
    // herdr-orch registers its tools only inside Herdr.
    env: { HERDR_ENV: "1" },
  });
  try {
    await test("each deferred tool is registered with deferred exposure and is not active at session start", async () => {
      const t = await tools(h);
      const byName = new Map(t.all.map((x) => [x.name, x.exposure]));
      for (const name of DEFERRED) {
        assert(byName.get(name) === "deferred", `${name} exposure: ${byName.get(name)}`);
        assert(!t.active.includes(name), `${name} is active`);
      }
      // Positive control: a declared tool from the same extensions is active.
      assert(t.active.includes("emacs_eval") && byName.get("emacs_eval") === "direct", `emacs_eval: ${JSON.stringify(t.active)}`);
    });
    for (const [prompt, name] of Object.entries(EXPECT)) {
      await test(`tool_search for "${SEARCHES[prompt]}" finds ${name} and activates it`, async () => {
        const [end] = await run(h, prompt);
        assert(end?.toolName === "tool_search" && end.isError !== true, `tool_search: ${JSON.stringify(end?.result)}`);
        assert(text(end).includes(name), `result does not name ${name}: ${text(end).slice(0, 400)}`);
        const t = await tools(h);
        assert(t.active.includes(name), `${name} not active after tool_search: ${JSON.stringify(t.active)}`);
      });
    }
  } finally {
    await h.dispose();
    rmSync(dir, { recursive: true, force: true });
  }
  console.log(`\n# ${passed} passed, ${failed} failed`);
  if (failed > 0) process.exit(1);
})();
