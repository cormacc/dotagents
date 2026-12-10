/**
 * Tool-call policy for Pi: an accident guard, not a security boundary (Pi
 * docs/security.md). Rules: ./policy.default.json, then the optional user file
 * policy.json in Pi's agent directory. See README.md.
 *
 * An `ask` verdict prompts only in a root session that has a UI. A delegated
 * herdr-orch child has a TUI that nobody watches, so an ask there, or in a
 * session without UI, is a deny: it fails at once with the rule as the reason.
 */

import type { ExtensionAPI, ExtensionContext } from "@earendil-works/pi-coding-agent";
import { getAgentDir } from "@earendil-works/pi-coding-agent";
import { dirname, isAbsolute, join, relative, sep } from "node:path";
import { fileURLToPath } from "node:url";
import { evaluate, isDelegatedChild, loadRules, policyRoot, type Rule, type Verdict } from "./policy.ts";

const here = dirname(fileURLToPath(import.meta.url));
export const DEFAULT_FILE = join(here, "policy.default.json");
export const userFile = () => join(getAgentDir(), "policy.json");

const ALLOW_ONCE = "Allow once";
const ALLOW_DIR = "Allow this directory for the session";
const DENY = "Deny";

function reason(v: Verdict, why: string): string {
  const text = v.rule.reason ? ` ${v.rule.reason}` : "";
  return `Blocked by policy rule "${v.rule.id}" (${why}): ${v.target}.${text}`;
}

function within(dir: string, target: string): boolean {
  const rel = relative(dir, target);
  return rel !== "" && rel !== ".." && !rel.startsWith(".." + sep) && !isAbsolute(rel);
}

export default function (pi: ExtensionAPI) {
  let rules: Rule[] = [];
  let root = "";
  const allowedDirs = new Set<string>();

  function load(ctx: ExtensionContext) {
    const loaded = loadRules(DEFAULT_FILE, userFile());
    rules = loaded.rules;
    root = policyRoot(ctx.cwd);
    allowedDirs.clear();
    for (const w of loaded.warnings) {
      if (ctx.hasUI) ctx.ui.notify(w, "warning");
      else console.error(w);
    }
  }

  pi.on("session_start", async (_event, ctx) => load(ctx));

  pi.on("tool_call", async (event, ctx) => {
    if (!root) load(ctx);
    const v = evaluate(rules, event.toolName, event.input as Record<string, unknown>, ctx.cwd, root);
    if (!v) return undefined;
    if (v.action === "deny") return { block: true, reason: reason(v, "deny") };
    if ([...allowedDirs].some((d) => within(d, v.target))) return undefined;
    if (isDelegatedChild(process.env)) return { block: true, reason: reason(v, "ask, denied in a delegated child") };
    if (!ctx.hasUI) return { block: true, reason: reason(v, "ask, denied without UI") };
    const choice = await ctx.ui.select(
      `Policy rule "${v.rule.id}": ${event.toolName} ${v.target}\n(policy root ${root}). Allow?`,
      [ALLOW_ONCE, ALLOW_DIR, DENY],
    );
    if (choice === ALLOW_ONCE) return undefined;
    if (choice === ALLOW_DIR) {
      allowedDirs.add(dirname(v.target));
      return undefined;
    }
    return { block: true, reason: reason(v, "ask, denied by the user") };
  });
}
