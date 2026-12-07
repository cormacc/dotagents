/**
 * Meter: appends one status line to each tool result, so the model sees its
 * context size, cumulative token use and elapsed time and can decide for
 * itself when to prune or compact. It states where the session stands and
 * prescribes nothing. See design/log/2026-12-06-lean-frontier-profile.org.
 *
 * Opt-in only: this directory has no index.ts, so Pi does not auto-discover
 * it. Load it with `pi -e <path>/meter.ts`.
 *
 * The line goes on the newest tool result, which no earlier request
 * contains, so the provider's prompt cache for earlier turns is unchanged.
 */

import type { ExtensionAPI, ExtensionContext } from "@earendil-works/pi-coding-agent";

export interface MeterTotals {
  turns: number;
  input: number;
  cacheRead: number;
  cacheWrite: number;
  output: number;
}

/** Sums usage over the assistant messages in the session entries. */
export function totals(entries: readonly unknown[]): MeterTotals {
  const t: MeterTotals = { turns: 0, input: 0, cacheRead: 0, cacheWrite: 0, output: 0 };
  for (const e of entries as any[]) {
    const m = e?.type === "message" ? e.message : undefined;
    if (m?.role !== "assistant") continue;
    t.turns++;
    const u = m.usage ?? {};
    t.input += u.input ?? 0;
    t.cacheRead += u.cacheRead ?? 0;
    t.cacheWrite += u.cacheWrite ?? 0;
    t.output += u.output ?? 0;
  }
  return t;
}

export function tokens(n: number): string {
  if (n >= 1_000_000) return `${(n / 1_000_000).toFixed(2)}M`;
  if (n >= 1_000) return `${(n / 1_000).toFixed(1)}k`;
  return String(n);
}

export function duration(ms: number): string {
  const s = Math.max(0, Math.round(ms / 1000));
  const h = Math.floor(s / 3600), m = Math.floor((s % 3600) / 60), r = s % 60;
  return h > 0 ? `${h}h${String(m).padStart(2, "0")}m` : `${m}m${String(r).padStart(2, "0")}s`;
}

export function meterLine(t: MeterTotals, context: { tokens: number | null; contextWindow: number } | undefined, elapsedMs: number): string {
  const ctx = context?.tokens == null ? "unknown" : `${tokens(context.tokens)} of ${tokens(context.contextWindow)}`;
  const input = t.input + t.cacheRead + t.cacheWrite;
  return `[meter] turn ${t.turns} · context ${ctx} tokens · session input ${tokens(input)} (cached ${tokens(t.cacheRead)}), output ${tokens(t.output)} · elapsed ${duration(elapsedMs)}`;
}

function sessionStart(ctx: ExtensionContext): number {
  const ts = Date.parse((ctx.sessionManager.getHeader() as any)?.timestamp ?? "");
  return Number.isFinite(ts) ? ts : Date.now();
}

export default function (pi: ExtensionAPI) {
  pi.on("tool_result", async (event, ctx) => {
    const line = meterLine(totals(ctx.sessionManager.getBranch()), ctx.getContextUsage(), Date.now() - sessionStart(ctx));
    return {
      content: [...event.content, { type: "text" as const, text: line }],
      structuredContent: event.structuredContent,
    };
  });
}
