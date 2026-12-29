import type { ExtensionAPI, ExtensionContext } from "@earendil-works/pi-coding-agent";
import { existsSync, readFileSync, renameSync, writeFileSync } from "node:fs";

// A delegated Pi child runs in its own session, so its spend is invisible to the parent's
// footer and /session stats. The child reports cumulative totals beside its publication
// path; the parent adds what is new since its last delivery with `pi.appendUsage`. Herdr
// cannot name another terminal's session file, so the parent cannot read the child's
// transcript itself (contract.md, `:child-session`).
export const USAGE_SUFFIX = ".usage.json";
export const ACCOUNTED_SUFFIX = ".herdr-orch-usage.json";

export type Cost = { input: number; output: number; cacheRead: number; cacheWrite: number; total: number };
export type Usage = { input: number; output: number; cacheRead: number; cacheWrite: number; totalTokens: number; cost: Cost };
/** "provider/model" -> cumulative usage. */
export type Totals = Record<string, Usage>;
/** Child session id -> its totals. A continued round can run in a new session beside the old one. */
export type Report = { sessions: Record<string, Totals>; context?: ContextUse };
/** Context use of the session that wrote last; `null` where Pi does not know it, as after a compaction. */
export type ContextUse = { tokens: number | null; contextWindow: number; percent: number | null } | null;
/** Sidecar path -> report already added to this parent session. */
export type Accounted = Record<string, Report>;

const TOKENS = ["input", "output", "cacheRead", "cacheWrite", "totalTokens"] as const;
const COSTS = ["input", "output", "cacheRead", "cacheWrite", "total"] as const;
const num = (v: unknown) => (typeof v === "number" && Number.isFinite(v) ? v : 0);

export function zero(): Usage {
  return { input: 0, output: 0, cacheRead: 0, cacheWrite: 0, totalTokens: 0, cost: { input: 0, output: 0, cacheRead: 0, cacheWrite: 0, total: 0 } };
}

function combine(a: Usage, b: any, sign: 1 | -1): Usage {
  const out = zero();
  for (const k of TOKENS) out[k] = a[k] + sign * num(b?.[k]);
  for (const k of COSTS) out.cost[k] = a.cost[k] + sign * num(b?.cost?.[k]);
  return out;
}

/** Assistant messages and usage entries (a grandchild's report, cache warming) in every branch: all of it was spent. */
export function sessionTotals(entries: readonly any[]): Totals {
  const totals: Totals = {};
  const add = (provider: unknown, model: unknown, usage: unknown) => {
    if (typeof provider !== "string" || typeof model !== "string" || !usage) return;
    const key = `${provider}/${model}`;
    totals[key] = combine(totals[key] ?? zero(), usage, 1);
  };
  for (const e of entries) {
    if (e?.type === "message" && e.message?.role === "assistant") add(e.message.provider, e.message.model, e.message.usage);
    else if (e?.type === "usage") add(e.provider, e.model, e.usage);
  }
  return totals;
}

function readJson<T>(path: string): T | undefined {
  try {
    return existsSync(path) ? (JSON.parse(readFileSync(path, "utf8")) as T) : undefined;
  } catch {
    return undefined;
  }
}

/** Replaces only this session's totals, so another session's report in the same file survives. */
export function writeReport(path: string, sessionId: string, totals: Totals, context: ContextUse = null): void {
  const report = readJson<Report>(path);
  const sessions = { ...(report && typeof report.sessions === "object" ? report.sessions : {}), [sessionId]: totals };
  const tmp = `${path}.${process.pid}.tmp`;
  writeFileSync(tmp, JSON.stringify({ sessions, context }));
  renameSync(tmp, path); // the parent never reads a half-written report
}

/** Positive per-model differences only: a shrinking total (a rewritten file) adds nothing. */
export function newUsage(report: Report, accounted: Report | undefined): { key: string; usage: Usage }[] {
  const out: { key: string; usage: Usage }[] = [];
  for (const [session, totals] of Object.entries(report.sessions ?? {})) {
    for (const [key, usage] of Object.entries(totals ?? {})) {
      const delta = combine(combine(zero(), usage, 1), accounted?.sessions?.[session]?.[key], -1);
      if (delta.totalTokens > 0 || delta.cost.total > 0) out.push({ key, usage: delta });
    }
  }
  return out;
}

/** The sidecar of a publication item: `<result>.usage.json` for `<result>` and `<result>.N`. */
export function reportPath(itemPath: string): string {
  return `${itemPath.replace(/(\.result)\.\d+$/, "$1")}${USAGE_SUFFIX}`;
}

export type UsageLedger = { account: (itemPath: string, note: string) => number };

/**
 * Parent side. The accounted state is persisted before `appendUsage`, as delivery persists
 * before sending: a crash loses at most one addition and never adds the same usage twice.
 * Usage a child spends after its last publication is not added.
 */
export function usageLedger(pi: Pick<ExtensionAPI, "appendUsage">, sessionFile: string | undefined): UsageLedger {
  const stateFile = sessionFile ? `${sessionFile}${ACCOUNTED_SUFFIX}` : undefined;
  const accounted: Accounted = (stateFile && readJson<Accounted>(stateFile)) || {};
  return {
    account(itemPath, note) {
      const path = reportPath(itemPath);
      const report = readJson<Report>(path);
      if (!report || typeof report.sessions !== "object") return 0; // not a Pi child, or nothing spent yet
      const additions = newUsage(report, accounted[path]);
      if (!additions.length) return 0;
      accounted[path] = report;
      if (stateFile) writeFileSync(stateFile, JSON.stringify(accounted));
      for (const { key, usage } of additions) {
        const slash = key.indexOf("/");
        pi.appendUsage({ kind: "subagent", provider: key.slice(0, slash), model: key.slice(slash + 1), usage: { ...usage, cost: { ...usage.cost } }, note });
      }
      return additions.length;
    },
  };
}

/**
 * Child side. Writing at each assistant `message_end` means the report already counts the
 * message whose tool call runs `oh task publish`. Pi persists that message only after the
 * extension handlers return, so the handler adds it to the stored entries itself. Context use
 * comes from the stored entries, so `turn_end` writes again once the message is in them.
 */
export function registerUsageReport(pi: Pick<ExtensionAPI, "on">, env: Record<string, string | undefined> = process.env): void {
  const result = env.HERDR_ORCH_RESULT?.trim();
  if (!result) return;
  const write = (ctx: Pick<ExtensionContext, "sessionManager" | "getContextUsage">, pending?: unknown) => {
    try {
      const entries: unknown[] = ctx.sessionManager.getEntries();
      if (pending) entries.push({ type: "message", message: pending });
      writeReport(`${result}${USAGE_SUFFIX}`, ctx.sessionManager.getSessionId(), sessionTotals(entries), ctx.getContextUsage() ?? null);
    } catch {
      // Reporting is best effort; delegation never depends on it.
    }
  };
  pi.on("message_end", (event, ctx) => { if ((event.message as { role?: string }).role === "assistant") write(ctx, event.message); });
  pi.on("session_start", (_event, ctx) => write(ctx));
  pi.on("turn_end", (_event, ctx) => write(ctx));
  pi.on("session_compact", (_event, ctx) => write(ctx));
}
