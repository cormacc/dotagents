/**
 * Rule loading and matching for the policy extension. No Pi imports, so the
 * unit tests can drive it directly.
 */

import { execFileSync } from "node:child_process";
import { existsSync, readFileSync, realpathSync } from "node:fs";
import { homedir } from "node:os";
import { basename, dirname, isAbsolute, join, resolve, sep } from "node:path";
import { fileURLToPath } from "node:url";

export type Action = "deny" | "ask" | "off";

export interface Rule {
  id: string;
  action: Action;
  /** Tool names the rule applies to; absent means every tool. */
  tools?: string[];
  /** Directories or files: the rule matches the path itself and anything below it. */
  paths?: string[];
  /** Basename globs (`*` only), for example `.env.*`. */
  names?: string[];
  /** Match a target outside the policy root. Applies only to tools with a path argument. */
  outsideRoot?: boolean;
  reason?: string;
}

export interface Loaded {
  rules: Rule[];
  warnings: string[];
}

const ACTIONS = new Set(["deny", "ask", "off"]);

function validRule(r: any): r is Rule {
  const strings = (v: unknown) => v === undefined || (Array.isArray(v) && v.every((s) => typeof s === "string"));
  return (
    r && typeof r === "object" && typeof r.id === "string" && r.id.length > 0 && ACTIONS.has(r.action) &&
    strings(r.tools) && strings(r.paths) && strings(r.names) &&
    (r.outsideRoot === undefined || typeof r.outsideRoot === "boolean") &&
    (r.reason === undefined || typeof r.reason === "string") &&
    (r.action === "off" || (r.paths?.length ?? 0) > 0 || (r.names?.length ?? 0) > 0 || r.outsideRoot === true)
  );
}

/**
 * Reads the default file, then the optional user file. A user rule replaces
 * the default rule with the same `id`; `action: "off"` removes it. A user file
 * that does not parse, or a user rule that is not valid, is ignored with a
 * warning, so a broken file can never weaken the defaults.
 */
export function loadRules(defaultFile: string, userFile: string): Loaded {
  const warnings: string[] = [];
  const byId = new Map<string, Rule>();
  const read = (file: string, required: boolean): Rule[] => {
    if (!existsSync(file)) {
      if (required) warnings.push(`policy: default rules missing at ${file}`);
      return [];
    }
    try {
      const data = JSON.parse(readFileSync(file, "utf8"));
      if (!Array.isArray(data?.rules)) throw new Error("no \"rules\" array");
      return data.rules.filter((r: unknown, i: number) => {
        if (validRule(r)) return true;
        warnings.push(`policy: ignored invalid rule ${i} in ${file}`);
        return false;
      });
    } catch (e) {
      warnings.push(`policy: ignored ${file}: ${e instanceof Error ? e.message : String(e)}`);
      return [];
    }
  };
  for (const r of read(defaultFile, true)) byId.set(r.id, r);
  for (const r of read(userFile, false)) byId.set(r.id, r);
  return { rules: [...byId.values()].filter((r) => r.action !== "off"), warnings };
}

/**
 * Resolves as Pi's file tools do (`~`, `file://` URLs, a leading `@` kept), and
 * also expands `$HOME` and `${HOME}` for rules and shell words.
 */
export function expand(raw: string, cwd: string): string {
  let p = raw;
  const home = homedir();
  if (p === "~" || p === "$HOME" || p === "${HOME}") p = home;
  else if (p.startsWith("~/")) p = home + p.slice(1);
  else if (p.startsWith("$HOME/")) p = home + p.slice(5);
  else if (p.startsWith("${HOME}/")) p = home + p.slice(7);
  else if (p.startsWith("file://")) {
    try {
      p = fileURLToPath(p);
    } catch {
      // Pi rejects a malformed URL too, so no file is reached.
    }
  }
  return isAbsolute(p) ? resolve(p) : resolve(cwd, p);
}

/** The real path of the nearest existing ancestor, with the rest appended. */
export function realish(p: string): string {
  let head = p;
  const tail: string[] = [];
  while (!existsSync(head)) {
    const up = dirname(head);
    if (up === head) return p;
    tail.unshift(basename(head));
    head = up;
  }
  try {
    return join(realpathSync(head), ...tail);
  } catch {
    return p;
  }
}

const under = (p: string, dir: string) => p === dir || p.startsWith(dir.endsWith(sep) ? dir : dir + sep);

function globRegex(glob: string): RegExp {
  const body = glob.replace(/[.+?^${}()|[\]\\]/g, "\\$&").replace(/\*/g, ".*");
  return new RegExp(`^${body}$`);
}

/** Lexical and real forms of a path; a rule matches when it matches either. */
function forms(p: string): string[] {
  const r = realish(p);
  return r === p ? [p] : [p, r];
}

function matchesPath(rule: Rule, target: string, cwd: string): boolean {
  const ts = forms(target);
  for (const raw of rule.paths ?? []) {
    const dirs = forms(expand(raw, cwd));
    if (ts.some((t) => dirs.some((d) => under(t, d)))) return true;
  }
  if (rule.names?.length) {
    const res = rule.names.map(globRegex);
    if (ts.some((t) => res.some((re) => re.test(basename(t))))) return true;
  }
  return false;
}

/**
 * Words of a shell command that could be paths. Quotes, redirections and
 * `--opt=value` are split off; `$VAR` other than `$HOME` is not expanded. A
 * leading `@` is dropped, because `curl -d @file` reads `file`.
 */
export function commandWords(command: string): string[] {
  return command.split(/[\s;|&<>()'"`=,]+/).map((w) => w.replace(/^@/, "")).filter((w) => w.length > 0);
}

/** Paths named by a tool input: `path` and `file` arguments. */
export function inputPaths(input: Record<string, unknown>): string[] {
  return ["path", "file"].map((k) => input[k]).filter((v): v is string => typeof v === "string" && v.length > 0);
}

export interface Verdict {
  action: "deny" | "ask";
  rule: Rule;
  target: string;
}

/**
 * The first deny that matches, else the first ask, else undefined. `root` is
 * the policy root for `outsideRoot` rules.
 */
export function evaluate(rules: Rule[], tool: string, input: Record<string, unknown>, cwd: string, root: string): Verdict | undefined {
  const isBash = tool === "bash" && typeof input.command === "string";
  const targets = isBash ? commandWords(input.command as string).map((w) => expand(w, cwd)) : inputPaths(input).map((p) => expand(p, cwd));
  let ask: Verdict | undefined;
  for (const rule of rules) {
    if (rule.tools && !rule.tools.includes(tool)) continue;
    for (const target of targets) {
      const hit =
        matchesPath(rule, target, cwd) ||
        (rule.outsideRoot === true && !isBash && !forms(target).some((t) => forms(root).some((r) => under(t, r))));
      if (!hit) continue;
      if (rule.action === "deny") return { action: "deny", rule, target };
      ask ??= { action: "ask", rule, target };
    }
  }
  return ask;
}

const gitLine = (cwd: string, ...args: string[]) => {
  try {
    return execFileSync("git", ["-C", cwd, ...args], { stdio: ["ignore", "pipe", "ignore"], encoding: "utf8" }).trim();
  } catch {
    return "";
  }
};

/** The outermost superproject root of `cwd`'s Git repository, else its Git root, else `cwd`. */
export function policyRoot(cwd: string): string {
  let root = gitLine(cwd, "rev-parse", "--show-toplevel");
  if (!root) return resolve(cwd);
  for (;;) {
    const up = gitLine(root, "rev-parse", "--show-superproject-working-tree");
    if (!up || up === root) return root;
    root = up;
  }
}

/** A delegated herdr-orch child: the launcher injects these variables (skills/herdr-orch/scripts/docs/contract.md). */
export function isDelegatedChild(env: NodeJS.ProcessEnv): boolean {
  return Boolean(env.HERDR_ORCH_TASK || env.HERDR_ORCH_CHILD || env.HERDR_ORCH_RESULT);
}
