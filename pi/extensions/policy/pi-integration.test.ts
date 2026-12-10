#!/usr/bin/env tsx
/**
 * Pi RPC and print-mode integration tests: the extension runs in the installed
 * Pi against the fixture tree, driven by a scripted fake model.
 */

import { execFileSync } from "node:child_process";
import { existsSync, readFileSync, rmSync, writeFileSync } from "node:fs";
import { dirname, join } from "node:path";
import { fileURLToPath } from "node:url";
import { createHarness, sanitizedEnv, type Harness } from "../test/support/rpc.ts";
import { fixture, type Fixture } from "./fixture.ts";

const here = dirname(fileURLToPath(import.meta.url));
const EXT = join(here, "index.ts");

let passed = 0;
let failed = 0;
async function test(name: string, fn: () => Promise<void> | void) {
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

type Call = { tool: string; args: Record<string, unknown> };
/** A provider that replies to the user message that contains `script[key]` with that tool-call batch, then "Done.". */
function fakeModel(dir: string, script: Record<string, Call[]>): string {
  const path = join(dir, "fake-model.ts");
  writeFileSync(path, `
import type { ExtensionAPI } from "@earendil-works/pi-coding-agent";
import { createAssistantMessageEventStream, type AssistantMessage, type Context, type Model } from "@earendil-works/pi-ai";
const script: Record<string, any[]> = ${JSON.stringify(script)};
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
  const turn = msgs.slice(lastUser + 1).filter((m) => m.role === "assistant").length;
  const key = Object.keys(script).find((k) => text === k);
  const calls = key && turn === 0 ? script[key] : undefined;
  s.push({ type: "start", partial: out });
  out.content.push({ type: "text", text: calls ? "Working." : "Done." });
  if (calls) {
    out.stopReason = "toolUse";
    for (const c of calls) out.content.push({ type: "toolCall", id: "call_" + (++seq), name: c.tool, arguments: c.args });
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
}
`);
  return path;
}

function script(f: Fixture): Record<string, Call[]> {
  return {
    "read-ssh": [{ tool: "read", args: { path: "~/.ssh/config" } }],
    "bash-ssh": [{ tool: "bash", args: { command: "cat ~/.ssh/config" } }],
    "codemode-ssh": [{ tool: "codemode", args: { code: "try { return await tools.read({ path: '~/.ssh/config' }); } catch (e) { return 'ERR ' + e.message; }" } }],
    "read-env": [{ tool: "read", args: { path: "../.env" } }],
    "read-inside": [{ tool: "read", args: { path: "f.txt" } }],
    "bash-inside": [{ tool: "bash", args: { command: "ls ../.envrc f.txt" } }],
    "write-super": [{ tool: "write", args: { path: "../w-super.txt", content: "super\n" } }],
    "write-outside-1": [{ tool: "write", args: { path: join(f.outside, "w1.txt"), content: "one\n" } }],
    "write-outside-2": [{ tool: "write", args: { path: join(f.outside, "w2.txt"), content: "two\n" } }],
    "write-outside-3": [{ tool: "write", args: { path: join(f.outside, "w3.txt"), content: "three\n" } }],
    "write-outside-4": [{ tool: "write", args: { path: join(f.outside, "w4.txt"), content: "four\n" } }],
    "write-inside": [{ tool: "write", args: { path: "w-inside.txt", content: "inside\n" } }],
  };
}

// --no-extensions also drops the built-in codemode extension; load it back explicitly.
const BASE_ARGS = ["--no-extensions", "--no-skills", "--no-prompt-templates", "--no-context-files", "--no-approve",
  "-e", "builtin:codemode", "--tools", "read,bash,edit,write,codemode", "--provider", "fake", "--model", "fake-model"];
const MODEL_ARGS = (model: string) => [...BASE_ARGS, "-e", model];
const envFor = (f: Fixture, extra: Record<string, string> = {}) => ({
  HOME: f.home, HERDR_ORCH_TASK: "", HERDR_ORCH_CHILD: "", HERDR_ORCH_RESULT: "", ...extra,
});

function start(f: Fixture, model: string, withPolicy: boolean, extra: Record<string, string> = {}): Harness {
  // createHarness appends `-e <ext>`; the control loads only the fake model.
  return withPolicy
    ? createHarness(EXT, f.sub, { args: MODEL_ARGS(model), env: envFor(f, extra) })
    : createHarness(model, f.sub, { args: BASE_ARGS, env: envFor(f, extra) });
}

/**
 * Sends a prompt, answers each select dialog with `answer` (when given), and
 * returns the run's tool_execution_end events and its select requests.
 */
async function run(h: Harness, message: string, answer?: string): Promise<{ ends: any[]; selects: any[] }> {
  const since = h.events.length;
  const id = h.send({ type: "prompt", message });
  const response = await h.waitFor((e) => e.type === "response" && e.id === id, `response to ${message}`, { since });
  assert(response.success, `prompt failed: ${response.error}`);
  let answered = 0;
  const end = h.waitFor((e) => e.type === "agent_settled" || (e.type === "agent_end" && !e.willRetry), `end of ${message}`, { since });
  if (answer !== undefined) {
    const req = await h.waitFor((e) => e.type === "extension_ui_request" && e.method === "select", `select for ${message}`, { since });
    h.send({ type: "extension_ui_response", id: req.id, value: answer });
    answered++;
  }
  await end;
  const slice = h.events.slice(since) as any[];
  const selects = slice.filter((e) => e.type === "extension_ui_request" && e.method === "select");
  assert(selects.length === answered, `unexpected select dialogs in ${message}: ${selects.length}`);
  return { ends: slice.filter((e) => e.type === "tool_execution_end" && !e.parentToolCallId), selects };
}
const text = (end: any) => (end?.result?.content ?? []).filter((c: any) => c.type === "text").map((c: any) => c.text).join("\n");
const blockedBy = (end: any, rule: string) => end?.isError === true && text(end).includes(`policy rule "${rule}"`);

(async function main() {
  const f = fixture("policy-pi-");
  const model = fakeModel(f.base, script(f));
  try {
    // Control: without the extension the same calls succeed, so a block below comes from the policy.
    const c = start(f, model, false);
    try {
      await test("control: without the extension, read and codemode reach ~/.ssh and a write outside the root runs", async () => {
        const read = (await run(c, "read-ssh")).ends[0];
        assert(read?.isError !== true && text(read).includes("Host x"), `control read: ${text(read)}`);
        const cm = (await run(c, "codemode-ssh")).ends[0];
        assert(text(cm).includes("Host x"), `control codemode: ${text(cm)}`);
        await run(c, "write-outside-4");
        assert(existsSync(join(f.outside, "w4.txt")), "control write outside ran");
      });
    } finally {
      await c.dispose();
    }

    const h = start(f, model, true);
    try {
      await test("read of ~/.ssh is blocked with the rule id", async () => {
        const end = (await run(h, "read-ssh")).ends[0];
        assert(blockedBy(end, "ssh-dir"), `read: ${JSON.stringify(end?.result)}`);
      });
      await test("bash that names ~/.ssh is blocked", async () => {
        const end = (await run(h, "bash-ssh")).ends[0];
        assert(blockedBy(end, "ssh-dir"), `bash: ${text(end)}`);
      });
      await test("a codemode-nested read of ~/.ssh is blocked", async () => {
        const end = (await run(h, "codemode-ssh")).ends[0];
        assert(text(end).includes('policy rule "ssh-dir"') && !text(end).includes("Host x"), `codemode: ${text(end)}`);
      });
      await test("read of a .env file is blocked", async () => {
        const end = (await run(h, "read-env")).ends[0];
        assert(blockedBy(end, "dotenv"), `read .env: ${text(end)}`);
      });
      await test("read and bash inside the root that touch no denied path run", async () => {
        const read = (await run(h, "read-inside")).ends[0];
        assert(read?.isError !== true && text(read).includes("f.txt"), `read inside: ${text(read)}`);
        const bash = (await run(h, "bash-inside")).ends[0];
        assert(bash?.isError !== true, `bash inside: ${text(bash)}`);
      });
      await test("a write from a submodule into its superproject runs without a prompt", async () => {
        const end = (await run(h, "write-super")).ends[0];
        assert(end?.isError !== true && existsSync(join(f.superRoot, "w-super.txt")), `write super: ${text(end)}`);
      });
      await test("a write outside the root asks in a root session; Deny blocks it", async () => {
        const { ends, selects } = await run(h, "write-outside-1", "Deny");
        assert(String(selects[0]?.title).includes('"outside-root"'), `select title: ${selects[0]?.title}`);
        assert(blockedBy(ends[0], "outside-root") && !existsSync(join(f.outside, "w1.txt")), `denied write: ${text(ends[0])}`);
      });
      await test("Allow once lets that write run", async () => {
        const { ends } = await run(h, "write-outside-2", "Allow once");
        assert(ends[0]?.isError !== true && readFileSync(join(f.outside, "w2.txt"), "utf8") === "two\n", `allowed write: ${text(ends[0])}`);
      });
    } finally {
      await h.dispose();
    }

    const child = start(f, model, true, { HERDR_ORCH_TASK: "t-1", HERDR_ORCH_CHILD: "worker-1" });
    try {
      await test("a write outside the root is blocked in a delegated child without a dialog", async () => {
        const { ends } = await run(child, "write-outside-3");
        assert(blockedBy(ends[0], "outside-root") && text(ends[0]).includes("delegated child"), `child write: ${text(ends[0])}`);
        assert(!existsSync(join(f.outside, "w3.txt")), "child write did not run");
      });
    } finally {
      await child.dispose();
    }

    const print = (message: string) => {
      try {
        return execFileSync("pi", ["-p", "--no-session", ...MODEL_ARGS(model), "-e", EXT, message], {
          cwd: f.sub, env: { ...sanitizedEnv(f.sub), ...envFor(f) }, encoding: "utf8", stdio: ["ignore", "pipe", "pipe"], timeout: 60000,
        });
      } catch (e: any) {
        return String(e.stdout ?? "") + String(e.stderr ?? "");
      }
    };
    await test("in print mode (no UI) a write outside the root is blocked, and a write inside runs", async () => {
      print("write-outside-3");
      assert(!existsSync(join(f.outside, "w3.txt")), "print-mode write outside ran");
      print("write-inside");
      assert(existsSync(join(f.sub, "w-inside.txt")), "positive control: print-mode write inside did not run");
    });
  } finally {
    rmSync(f.base, { recursive: true, force: true });
  }

  console.log(`\n# ${passed} passed, ${failed} failed`);
  if (failed > 0) process.exit(1);
})();
