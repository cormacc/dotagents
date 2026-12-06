/**
 * Herdr host for /review: open the review in an Emacs terminal tab through the
 * dotagents `emacs-tab` command, so it runs on the machine where pi runs and
 * needs no display. Without Herdr, or without `emacs-tab`, /review uses a GUI
 * frame instead.
 */

import type { EmacsclientOptions } from "./emacsclient.ts";
import type { HerdrTabHost } from "./review.ts";

type Exec = EmacsclientOptions["exec"];
type Env = Record<string, string | undefined>;

/** `hc` (herdr-app) wins over the herdr TUI, as `emacs-tab` would refuse both without --runtime. */
export function herdrRuntime(env: Env): "hc" | "tui" | null {
  if (env.HC_TERMINAL_ID) return "hc";
  if (env.HERDR_ENV === "1") return "tui";
  return null;
}

export interface HerdrHostOptions {
  env: Env;
  exec: Exec;
  /** Path of `emacs-tab`; null when it is not installed. */
  emacsTab: string | null;
  /** Unique part of the tab name, so a stale review tab is never reused. */
  tabSuffix: string;
}

function parseResult(stdout: string): { ok?: boolean; error?: { message?: string } } {
  for (const text of [stdout, stdout.trim().split("\n").at(-1) ?? ""]) {
    try {
      return JSON.parse(text);
    } catch {
      // Try the last line: a warning can precede the JSON document.
    }
  }
  return {};
}

export function createHerdrTabHost(opts: HerdrHostOptions): HerdrTabHost | undefined {
  const runtime = herdrRuntime(opts.env);
  if (!runtime || !opts.emacsTab) return undefined;
  const emacsTab = opts.emacsTab;
  const herdr = opts.env.HERDR_BIN_PATH || "herdr";
  return {
    open: async (elisp) => {
      const result = await opts.exec(
        emacsTab,
        [`pi-review-${opts.tabSuffix}`, "--runtime", runtime, "--format", "json", "--", elisp],
        { timeout: 30000 },
      );
      const parsed = parseResult(result.stdout);
      if (result.code === 0 && parsed.ok) return { success: true, data: null };
      return {
        success: false,
        error: parsed.error?.message || result.stderr.trim() || `emacs-tab exited ${result.code}`,
      };
    },
    focusPi: async () => {
      if (runtime === "hc") {
        await opts.exec("herdr-app", ["do", "pane.focus", JSON.stringify({ terminal: opts.env.HC_TERMINAL_ID })], {
          timeout: 10000,
        });
        return;
      }
      const pane = opts.env.HERDR_PANE_ID;
      const got = await opts.exec(herdr, pane ? ["pane", "get", pane] : ["pane", "current"], { timeout: 10000 });
      const tabId = (parseResult(got.stdout) as { result?: { pane?: { tab_id?: string } } }).result?.pane?.tab_id;
      if (tabId) await opts.exec(herdr, ["tab", "focus", tabId], { timeout: 10000 });
    },
  };
}
