/**
 * Subscription quota from herdr-orch's `oh usage` (skills/herdr-orch/scripts/docs/contract.md#Usage).
 * The collector caches each provider and holds a lock while it fetches, so every pi
 * instance can ask it often and the providers still see one request per TTL.
 */

import { execFile } from "node:child_process";
import { accessSync, constants } from "node:fs";
import { homedir } from "node:os";
import { join } from "node:path";

export interface RateWindow {
  label: string;
  usedPercent: number;
  resetsAt?: number; // epoch ms; formatted at render time so the countdown stays live
}

export interface UsageSnapshot {
  provider: string;
  windows: RateWindow[];
  /** The collector served windows from a failed or expired fetch: they are shown, but dimmed. */
  stale: boolean;
}

const DISPLAY: Record<string, string> = { claude: "Claude", codex: "Codex" };

function windowLabel(kind: string, seconds: number | undefined): string {
  if (kind === "weekly") return "Week";
  if (!seconds) return kind;
  const hours = Math.round(seconds / 3600);
  return hours < 48 ? `${hours}h` : `${Math.round(hours / 24)}d`;
}

/**
 * Account-wide windows (scope all_models) per local pi provider ID, from the JSON envelope.
 * Model-scoped windows are left out: the footer has one line for the account.
 */
export function parseUsage(json: string): Map<string, UsageSnapshot> {
  const env = JSON.parse(json);
  if (!env?.ok) throw new Error(env?.error?.message ?? "oh usage failed");
  const out = new Map<string, UsageSnapshot>();
  for (const row of env.result?.providers ?? []) {
    if (row.local || typeof row.localProvider !== "string") continue;
    const windows: RateWindow[] = (row.windows ?? [])
      .filter((w: any) => w.scope === "all_models" && Number.isFinite(w.percentUsed))
      .map((w: any) => {
        const resetsAt = Date.parse(w.resetsAt);
        return {
          label: windowLabel(w.kind, w.windowSeconds),
          usedPercent: w.percentUsed,
          resetsAt: Number.isFinite(resetsAt) ? resetsAt : undefined,
        };
      });
    if (windows.length === 0) continue;
    out.set(row.localProvider, {
      provider: DISPLAY[row.provider] ?? row.provider ?? row.localProvider,
      windows,
      stale: row.state?.status !== "fresh" || row.state?.stale === true,
    });
  }
  return out;
}

/** The `oh` that the herdr-app quota mod also uses; undefined when herdr-orch is not installed. */
export function ohPath(): string | undefined {
  const candidates = [process.env.PI_MINIMAL_FOOTER_OH, join(homedir(), ".agents", "skills", "herdr-orch", "scripts", "oh")];
  for (const p of candidates) {
    if (!p) continue;
    try {
      accessSync(p, constants.X_OK);
      return p;
    } catch {}
  }
  return undefined;
}

/** The environment without Herdr's terminal variables (HC_*, HERDR_*). */
export function withoutTerminalVars(env: NodeJS.ProcessEnv): NodeJS.ProcessEnv {
  return Object.fromEntries(Object.entries(env).filter(([k]) => !/^(HC|HERDR)_/.test(k)));
}

/**
 * Runs `oh usage --format json` from HOME, so that the caller's project is not read as an
 * oh config root. oh's caller gate refuses terminal variables that no process ancestor
 * hosts, as in a pi started from tmux inside a Herdr pane; quota needs no terminal, so the
 * variables are left out. A failure envelope exits 1 with JSON on stdout, which parseUsage
 * reports.
 */
export function readUsage(oh: string): Promise<Map<string, UsageSnapshot>> {
  return new Promise((resolve, reject) => {
    const opts = { cwd: homedir(), env: withoutTerminalVars(process.env), timeout: 20_000, maxBuffer: 1 << 20 };
    execFile(oh, ["usage", "--format", "json"], opts, (err, stdout) => {
      try {
        resolve(parseUsage(stdout));
      } catch (e) {
        reject(err ?? e);
      }
    });
  });
}
