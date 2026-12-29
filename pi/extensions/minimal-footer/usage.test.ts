#!/usr/bin/env tsx
import { parseUsage, withoutTerminalVars } from "./usage.ts";

function assert(condition: unknown, message: string): asserts condition {
  if (!condition) throw new Error(message);
}

// The envelope shape of `oh usage --format json` (herdr-orch/v1), trimmed from a live answer.
const envelope = {
  ok: true,
  schema: "herdr-orch/v1",
  result: {
    providers: [
      {
        state: { status: "fresh", stale: false },
        windows: [
          { id: "limit:0", kind: "session", scope: "all_models", percentUsed: 14, percentRemaining: 86, windowSeconds: 18000, resetsAt: "2026-12-29T15:10:00Z" },
          { id: "limit:1", kind: "weekly", scope: "all_models", percentUsed: 4, percentRemaining: 96, windowSeconds: 604800, resetsAt: "2026-12-29T14:00:00Z" },
          { id: "limit:2", kind: "model", scope: "model:fable", percentUsed: 0, percentRemaining: 100, windowSeconds: 604800, resetsAt: "2026-12-29T14:00:00Z" },
        ],
        localProvider: "anthropic",
        provider: "claude",
      },
      {
        state: { status: "unavailable", stale: true },
        reason: "http-429",
        windows: [{ id: "limit:0", kind: "session", scope: "all_models", percentUsed: 3, windowSeconds: 18000, resetsAt: "2026-12-29T15:30:00Z" }],
        localProvider: "openai-codex",
        provider: "codex",
      },
      { state: { status: "fresh" }, windows: [], localProvider: "anthropic-1", provider: "claude" },
      { local: true, localProvider: "spark", windows: [] },
    ],
  },
};

const m = parseUsage(JSON.stringify(envelope));
const claude = m.get("anthropic");
assert(claude, "anthropic row is kept");
assert(claude.provider === "Claude" && !claude.stale, `claude: ${JSON.stringify(claude)}`);
assert(claude.windows.map((w) => w.label).join(",") === "5h,Week", `account windows only, labelled: ${JSON.stringify(claude.windows)}`);
assert(claude.windows[0].usedPercent === 14 && claude.windows[0].resetsAt === Date.parse("2026-12-29T15:10:00Z"), "percent and reset time");
console.log("ok - account-wide windows per local provider, model windows left out");

const codex = m.get("openai-codex");
assert(codex?.stale === true && codex.provider === "Codex", `stale row: ${JSON.stringify(codex)}`);
console.log("ok - a row that is not fresh is kept and marked stale");

assert(!m.has("anthropic-1") && !m.has("spark") && m.size === 2, `rows without windows and local rows are dropped: ${[...m.keys()]}`);
console.log("ok - rows without account windows and local rows are dropped");

let threw = false;
try {
  parseUsage(JSON.stringify({ ok: false, schema: "herdr-orch/v1", error: { message: "boom", data: {} } }));
} catch (e) {
  threw = (e as Error).message === "boom";
}
assert(threw, "a failure envelope throws its message");
console.log("ok - a failure envelope throws its message");

const env = withoutTerminalVars({ HOME: "/h", PATH: "/p", HC_TERMINAL_ID: "t1", HC_SCOPE: "s", HERDR_ENV: "1", HCX: "keep" });
assert(Object.keys(env).sort().join(",") === "HCX,HOME,PATH", `terminal vars dropped: ${Object.keys(env)}`);
console.log("ok - oh runs without Herdr's terminal variables");
