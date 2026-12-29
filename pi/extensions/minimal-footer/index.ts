/**
 * Minimal footer: a fork of @ogulcancelik/pi-minimal-footer 0.1.15 (MIT; see LICENSE).
 *
 * One line: location, model, thinking level, context gauge, and the text that other
 * extensions set with ctx.ui.setStatus(). A second line shows subscription quota for
 * the current provider, read from herdr-orch's `oh usage` (see usage.ts).
 */

import type { ExtensionAPI } from "@earendil-works/pi-coding-agent";
import { buildSessionContext } from "@earendil-works/pi-coding-agent";
import { visibleWidth, truncateToWidth } from "@earendil-works/pi-tui";
import { execSync } from "node:child_process";
import { ohPath, readUsage, type RateWindow, type UsageSnapshot } from "./usage.ts";

// ============ Types ============

interface GitCache {
  branch: string | null;
  dirty: boolean;
  ahead: number;
  behind: number;
}

interface ContextInfo {
  percentage: number | null;
  used: number | null;
  total: number;
}

// ============ Usage ============

// oh caches each provider (300 s Anthropic, 60 s Codex), so a minute's poll adds no
// provider requests; it also keeps the reset countdowns current.
const USAGE_CHECK_INTERVAL = 60_000;

// ============ Env Flags ============

function parseBooleanEnv(value: string | undefined, fallback: boolean): boolean {
  if (value === undefined) return fallback;

  const normalized = value.trim().toLowerCase();
  if (!normalized) return fallback;

  if (["1", "true", "yes", "on"].includes(normalized)) return true;
  if (["0", "false", "no", "off"].includes(normalized)) return false;
  return fallback;
}

// ============ Git Cache ============

let gitCache: GitCache | null = null;

function parseGitStatus(output: string): GitCache {
  let branch: string | null = null;
  let dirty = false;
  let ahead = 0;
  let behind = 0;

  for (const line of output.split("\n")) {
    if (!line) continue;

    if (line.startsWith("# branch.head ")) {
      const head = line.slice("# branch.head ".length).trim();
      branch = head && head !== "(detached)" ? head : null;
      continue;
    }

    if (line.startsWith("# branch.ab ")) {
      const match = line.match(/^# branch\.ab \+(\d+) -(\d+)$/);
      if (match) {
        ahead = parseInt(match[1], 10) || 0;
        behind = parseInt(match[2], 10) || 0;
      }
      continue;
    }

    if (!line.startsWith("# ")) dirty = true;
  }

  return { branch, dirty, ahead, behind };
}

function sameGitCache(a: GitCache | null, b: GitCache | null): boolean {
  if (a === b) return true;
  if (!a || !b) return false;
  return a.branch === b.branch && a.dirty === b.dirty && a.ahead === b.ahead && a.behind === b.behind;
}

function refreshGitCache(): boolean {
  let next: GitCache | null = null;

  try {
    const status = execSync(
      "git status --porcelain=v2 --branch",
      {
        encoding: "utf8",
        timeout: 1000,
        stdio: ["ignore", "pipe", "ignore"],
      },
    );
    next = parseGitStatus(status.trimEnd());
  } catch {
    next = null;
  }

  const changed = !sameGitCache(gitCache, next);
  gitCache = next;
  return changed;
}

// ============ Time Formatting ============

function formatResetTime(date: Date): string {
  const diffMs = date.getTime() - Date.now();
  if (diffMs < 0) return "now";

  const diffMins = Math.floor(diffMs / 60000);
  if (diffMins < 60) return `${diffMins}m`;

  const hours = Math.floor(diffMins / 60);
  const mins = diffMins % 60;
  if (hours < 24) return mins > 0 ? `${hours}h${mins}m` : `${hours}h`;

  const days = Math.floor(hours / 24);
  const remainingHours = hours % 24;
  return remainingHours > 0 ? `${days}d${remainingHours}h` : `${days}d`;
}

// ============ Extension ============

export default function (pi: ExtensionAPI) {
  const CTX_GAUGE_WIDTH = 12;

  // Thin bar characters (same style for both context and usage)
  const BAR_FILLED = "━";
  const BAR_EMPTY = "─";

  // Optional visibility toggles (default: enabled)
  const showCwd = parseBooleanEnv(process.env.PI_MINIMAL_FOOTER_SHOW_CWD, true);
  const showBranch = parseBooleanEnv(process.env.PI_MINIMAL_FOOTER_SHOW_BRANCH, true);
  const showProvider = parseBooleanEnv(process.env.PI_MINIMAL_FOOTER_SHOW_PROVIDER, false);

  function formatTokenCount(tokens: number): string {
    if (tokens >= 1_000_000) {
      const m = tokens / 1_000_000;
      return m % 1 === 0 ? `${m}M` : `${m.toFixed(1).replace(/\.0$/, "")}M`;
    }
    if (tokens >= 1_000) {
      return `${Math.round(tokens / 1_000)}k`;
    }
    return `${tokens}`;
  }

  function fitFooterSegment(width: number, variants: string[]): string {
    const safeWidth = Math.max(1, width);

    for (const variant of variants) {
      if (visibleWidth(variant) <= safeWidth) return variant;
    }

    return truncateToWidth(variants[variants.length - 1] || "", safeWidth);
  }

  function wrapFooterSegments(segments: string[], width: number, sep: string): string[] {
    const safeWidth = Math.max(1, width);
    const lines: string[] = [];
    let current = "";

    for (const segment of segments.filter(Boolean)) {
      const fitted = truncateToWidth(segment, safeWidth);

      if (!current) {
        current = fitted;
        continue;
      }

      const candidate = current + sep + fitted;
      if (visibleWidth(candidate) <= safeWidth) {
        current = candidate;
        continue;
      }

      lines.push(truncateToWidth(current, safeWidth));
      current = fitted;
    }

    if (current) lines.push(truncateToWidth(current, safeWidth));
    return lines;
  }

  function renderContextGauge(
    percentage: number | null,
    theme: any,
    used?: number | null,
    total?: number,
    options?: { barWidth?: number; includeCounts?: boolean }
  ): string {
    const barWidth = Math.max(4, options?.barWidth ?? CTX_GAUGE_WIDTH);
    const known = percentage !== null;
    const clamped = known ? Math.max(0, Math.min(100, percentage)) : 0;
    const filled = Math.round((clamped / 100) * barWidth);
    const empty = barWidth - filled;

    let color: string;
    if (clamped >= 90) color = "error";
    else if (clamped >= 70) color = "warning";
    else if (clamped >= 50) color = "accent";
    else color = "success";

    const bar = theme.fg(color, BAR_FILLED.repeat(filled)) + theme.fg("dim", BAR_EMPTY.repeat(empty));
    const pct = known ? `${Math.round(clamped)}%` : "?";
    let counts = "";
    if (options?.includeCounts !== false && total) {
      if (!known) counts = `/${formatTokenCount(total)}`;
      else if (used != null) counts = ` ${formatTokenCount(used)}/${formatTokenCount(total)}`;
    }

    return theme.fg("dim", "ctx ") + bar + " " + theme.fg("dim", pct + counts);
  }

  function renderUsageBar(usedPercent: number, barWidth: number, theme: any): string {
    const clamped = Math.max(0, Math.min(100, usedPercent));
    const filled = Math.round((clamped / 100) * barWidth);
    const empty = barWidth - filled;

    let color: string;
    if (clamped >= 92) color = "error";
    else if (clamped >= 85) color = "warning";
    else color = "success";

    return theme.fg(color, BAR_FILLED.repeat(filled)) + theme.fg("dim", BAR_EMPTY.repeat(empty));
  }

  function renderUsageWindow(
    window: RateWindow,
    theme: any,
    options?: { barWidth?: number; includeReset?: boolean }
  ): string {
    const dim = (s: string) => theme.fg("dim", s);
    const bar = renderUsageBar(window.usedPercent, Math.max(4, options?.barWidth ?? 10), theme);
    const pct = dim(`${Math.round(window.usedPercent)}%`);
    const timeStr =
      options?.includeReset === false || window.resetsAt === undefined
        ? ""
        : " " + dim(formatResetTime(new Date(window.resetsAt)));
    return `${dim(window.label)} ${bar} ${pct}${timeStr}`;
  }

  function renderUsageLine(usage: UsageSnapshot, width: number, theme: any): string[] {
    if (!usage.windows.length) return [];

    const dim = (s: string) => theme.fg("dim", s);
    const sep = " " + dim(">") + " ";
    const segments: string[] = [usage.stale ? dim(`${usage.provider} (stale)`) : theme.fg("accent", usage.provider)];

    for (const w of usage.windows) {
      segments.push(
        fitFooterSegment(width, [
          renderUsageWindow(w, theme, { barWidth: 10, includeReset: true }),
          renderUsageWindow(w, theme, { barWidth: 8, includeReset: true }),
          renderUsageWindow(w, theme, { barWidth: 8, includeReset: false }),
          renderUsageWindow(w, theme, { barWidth: 6, includeReset: false }),
          renderUsageWindow(w, theme, { barWidth: 4, includeReset: false }),
        ])
      );
    }

    return wrapFooterSegments(segments, width, sep);
  }

  /** One footer segment per extension status, ordered by status key. */
  function extensionStatusSegments(statuses: ReadonlyMap<string, string>): string[] {
    return Array.from(statuses.entries())
      .sort(([a], [b]) => a.localeCompare(b))
      .map(([, text]) => text.replace(/[\r\n\t]/g, " ").replace(/ +/g, " ").trim())
      .filter(Boolean);
  }

  function getThinkingLevel(ctx: any): string {
    const entries = ctx.sessionManager.getEntries();
    const leafId = ctx.sessionManager.getLeafId();
    const context = buildSessionContext(entries, leafId);
    return context.thinkingLevel || "off";
  }

  function getContextInfo(ctx: any): ContextInfo {
    if (typeof ctx.getContextUsage !== "function") return getLastResponseContextInfo(ctx);
    const usage = ctx.getContextUsage();
    if (!usage) return { percentage: 0, used: 0, total: 0 };
    return { percentage: usage.percent, used: usage.tokens, total: usage.contextWindow };
  }

  function getLastResponseContextInfo(ctx: any): ContextInfo {
    const model = ctx.model;
    const contextWindow = model?.contextWindow ?? 0;
    if (contextWindow === 0) return { percentage: 0, used: 0, total: 0 };

    const entries = ctx.sessionManager.getEntries();
    const leafId = ctx.sessionManager.getLeafId();
    const context = buildSessionContext(entries, leafId);
    const messages = context.messages;

    const lastAssistant = messages
      .slice()
      .reverse()
      .find((m: any) => m.role === "assistant" && m.stopReason !== "aborted") as any;

    const usage = lastAssistant?.usage;
    if (!usage) return { percentage: 0, used: 0, total: contextWindow };
    const contextTokens = (usage.input ?? 0) + (usage.output ?? 0) + (usage.cacheRead ?? 0) + (usage.cacheWrite ?? 0);

    return { percentage: (contextTokens / contextWindow) * 100, used: contextTokens, total: contextWindow };
  }

  // Track usage state for rendering
  let latestUsage: UsageSnapshot | null = null;
  let activeProvider: string | null = null; // pi provider ID of the current model
  let refreshTimer: ReturnType<typeof setInterval> | null = null;

  // Store tui reference for triggering re-renders from event handlers
  let tuiRef: { requestRender: () => void } | null = null;

  function refreshGitFooter(): void {
    if (refreshGitCache()) tuiRef?.requestRender();
  }

  const oh = ohPath();
  let usageByProvider = new Map<string, UsageSnapshot>();
  let usageInFlight = false;

  function showActiveUsage(): void {
    latestUsage = (activeProvider && usageByProvider.get(activeProvider)) || null;
    tuiRef?.requestRender();
  }

  /** One `oh usage` at a time; a failure keeps the last answer on screen. */
  function syncUsage(): void {
    if (!oh || usageInFlight) return;
    usageInFlight = true;
    readUsage(oh)
      .then((m) => {
        usageByProvider = m;
      })
      .catch(() => {})
      .finally(() => {
        usageInFlight = false;
        showActiveUsage();
      });
  }

  /** The usage line follows pi's provider ID (anthropic, openai-codex, ...), as oh's localProvider. */
  function selectProvider(modelProvider: string): void {
    activeProvider = modelProvider;
    showActiveUsage();
    syncUsage();
  }

  function startRefreshTimer(): void {
    if (refreshTimer) clearInterval(refreshTimer);
    refreshTimer = setInterval(syncUsage, USAGE_CHECK_INTERVAL);
  }

  function stopRefreshTimer(): void {
    if (refreshTimer) {
      clearInterval(refreshTimer);
      refreshTimer = null;
    }
  }

  pi.on("session_start", async (_event, ctx) => {
    refreshGitCache();

    if (!ctx.hasUI) return;

    ctx.ui.setFooter((tui: any, theme: any, footerData: any) => {
      tuiRef = tui;

      const unsub = footerData.onBranchChange(() => {
        refreshGitFooter();
      });

      // Initial fetch inside factory — tui is guaranteed available here,
      // so requestRender() will work when the async fetch completes.
      if (ctx.model?.provider) selectProvider(ctx.model.provider);
      startRefreshTimer();

      return {
        dispose: () => {
          unsub();
          tuiRef = null;
          stopRefreshTimer();
        },
        invalidate() {},
        render(width: number): string[] {
          const { percentage, used: ctxUsed, total: ctxTotal } = getContextInfo(ctx);

          // Build parts for status line
          let pwd = ctx.cwd;
          const home = process.env.HOME || process.env.USERPROFILE;
          if (home && pwd.startsWith(home)) {
            pwd = `~${pwd.slice(home.length)}`;
          }

          let branchStr = "";
          if (showBranch && gitCache?.branch) {
            const branchColor = gitCache.dirty ? "warning" : "success";
            branchStr = theme.fg(branchColor, gitCache.branch);
            if (gitCache.dirty) branchStr += theme.fg("warning", " *");
            if (gitCache.ahead) branchStr += theme.fg("success", ` ↑${gitCache.ahead}`);
            if (gitCache.behind) branchStr += theme.fg("error", ` ↓${gitCache.behind}`);
          }

          // Model + thinking
          const modelName = ctx.model
            ? showProvider
              ? `${ctx.model.provider}/${ctx.model.id}`
              : ctx.model.id.split("/").pop() || "no-model"
            : "no-model";
          const plainModelStr = theme.fg("muted", modelName);
          let modelStr = plainModelStr;
          if (ctx.model?.reasoning) {
            const thinkingLevel = getThinkingLevel(ctx);
            if (thinkingLevel !== "off") {
              modelStr += " " + theme.fg("dim", ">") + " " + theme.fg("accent", thinkingLevel);
            }
          }

          const sep = " " + theme.fg("dim", ">") + " ";
          const lines: string[] = [];

          const pwdStr = showCwd ? theme.fg("accent", pwd) : "";
          const locationVariants: string[] = [];
          if (pwdStr && branchStr) locationVariants.push(pwdStr + sep + branchStr);
          if (pwdStr) locationVariants.push(pwdStr);
          if (branchStr) locationVariants.push(branchStr);
          const locationBlock = locationVariants.length > 0 ? fitFooterSegment(width, locationVariants) : "";

          const statusBlocks = [
            locationBlock,
            fitFooterSegment(width, modelStr === plainModelStr ? [plainModelStr] : [modelStr, plainModelStr]),
            fitFooterSegment(width, [
              renderContextGauge(percentage, theme, ctxUsed, ctxTotal, {
                barWidth: CTX_GAUGE_WIDTH,
                includeCounts: true,
              }),
              renderContextGauge(percentage, theme, ctxUsed, ctxTotal, {
                barWidth: 10,
                includeCounts: false,
              }),
              renderContextGauge(percentage, theme, ctxUsed, ctxTotal, {
                barWidth: 8,
                includeCounts: false,
              }),
              renderContextGauge(percentage, theme, ctxUsed, ctxTotal, {
                barWidth: 6,
                includeCounts: false,
              }),
              renderContextGauge(percentage, theme, ctxUsed, ctxTotal, {
                barWidth: 4,
                includeCounts: false,
              }),
            ]),
            ...extensionStatusSegments(footerData.getExtensionStatuses?.() ?? new Map()),
          ];

          lines.push(...wrapFooterSegments(statusBlocks, width, sep));

          if (latestUsage && latestUsage.windows.length > 0) {
            lines.push(...renderUsageLine(latestUsage, width, theme));
          }

          return lines.map((line) => truncateToWidth(line, width));
        },
      };
    });

  });

  pi.on("turn_end", async () => {
    refreshGitFooter();
  });

  pi.on("model_select", (event, _ctx) => {
    if (!event.model?.provider) return;
    selectProvider(event.model.provider);
  });
}
