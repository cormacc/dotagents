/**
 * Pure helpers for the jira extension. No external runtime imports so
 * the test runner can exercise them without pulling in `pi-tui` or other
 * packages that aren't installed in the test environment.
 */

/** Validation regex for Jira keys, e.g. `MBFW-123`. */
export const JIRA_KEY_RE = /^[A-Z][A-Z0-9_]+-\d+$/;
/** A bare integer (no project prefix) — resolves against `#+JIRA_PROJECT`. */
export const BARE_NUMBER_RE = /^\d+$/;

export interface JiraConfig {
  cloudId: string | null;
  project: string | null;
  /** Derived from `#+LINK: jira https://host/browse/%s`. */
  baseUrl: string | null;
}

/**
 * Match a `#+KEYWORD:` line in raw org content.
 * Horizontal-whitespace only around the value so an empty line doesn't
 * bleed into the next line.
 */
export function getFileKeyword(
  content: string,
  name: string,
): string | null {
  const escaped = name.replace(/[.*+?^${}()|[\]\\]/g, "\\$&");
  const re = new RegExp(
    `^[\\t ]*#\\+${escaped}[\\t ]*:[\\t ]*(.*?)[\\t ]*$`,
    "im",
  );
  const m = re.exec(content);
  return m?.[1] ?? null;
}

function getFirstNonEmptyFileKeyword(content: string, name: string): string | null {
  const escaped = name.replace(/[.*+?^${}()|[\]\\]/g, "\\$&");
  const re = new RegExp(
    `^[\\t ]*#\\+${escaped}[\\t ]*:[\\t ]*(.*?)[\\t ]*$`,
    "gim",
  );
  for (const match of content.matchAll(re)) {
    const value = match[1] ?? "";
    if (value !== "") return value;
  }
  return null;
}

export function parseLinkTemplates(content: string): Map<string, string> {
  const templates = new Map<string, string>();
  const re = /^[\t ]*#\+LINK[\t ]*:[\t ]*(\S+)[\t ]+(.+?)[\t ]*$/gim;
  let match: RegExpExecArray | null;
  while ((match = re.exec(content)) !== null) {
    const prefix = match[1]?.trim();
    const template = match[2]?.trim();
    if (prefix && template && !templates.has(prefix)) templates.set(prefix, template);
  }
  return templates;
}

export function deriveJiraBaseUrl(template: string | null | undefined): string | null {
  if (!template) return null;
  const trimmed = template.trim();
  const match = /^https?:\/\/[^\s]+\/browse\/%s$/i.exec(trimmed);
  if (!match) return null;
  return trimmed.slice(0, -"/browse/%s".length);
}

export function resolveJiraConfig(content: string): JiraConfig {
  const pickKeyword = (name: string): string | null =>
    getFirstNonEmptyFileKeyword(content, name);
  const pickLinkTemplate = (prefix: string): string | null =>
    parseLinkTemplates(content).get(prefix) ?? null;
  return {
    cloudId: pickKeyword("JIRA_CLOUDID"),
    project: pickKeyword("JIRA_PROJECT"),
    baseUrl: deriveJiraBaseUrl(pickLinkTemplate("jira")),
  };
}

/**
 * Resolve a user-supplied key argument into a fully-qualified `PROJ-NNN`
 * key. Returns either `{ key }` on success or `{ error }` with a
 * human-readable message.
 */
export function resolveKey(
  arg: string,
  project: string | null,
): { key: string } | { error: string } {
  if (JIRA_KEY_RE.test(arg)) return { key: arg };
  if (BARE_NUMBER_RE.test(arg)) {
    if (!project) {
      return {
        error: `Bare number "${arg}" needs a project. Set #+JIRA_PROJECT in TASKS.setup.org (or TASKS.local.org) or pass the full key (e.g. SAND-${arg}).`,
      };
    }
    return { key: `${project}-${arg}` };
  }
  return {
    error: `"${arg}" is not a valid Jira key. Expected PROJ-NNN (e.g. SAND-42) or a bare number with #+JIRA_PROJECT set.`,
  };
}

/** Prefix of every tool name the native MCP client registers for the `atlassian` server. */
export const ATLASSIAN_TOOL_PREFIX = "mcp__atlassian__";

/** Fields `jira_clone` requests from `getJiraIssue`. */
export const ISSUE_FIELDS = ["summary", "priority", "labels", "description"] as const;

/**
 * Atlassian MCP v2 tools that change Atlassian data: the Primary write tools
 * and the runners for deferred write and destructive operations. Source:
 * support.atlassian.com/atlassian-ai-gateway/docs/supported-tools/ (read
 * 2026-12-06), names checked against the live tool list on 2026-12-06.
 * `executeRead` and the read tools are absent on purpose.
 */
export const ATLASSIAN_WRITE_TOOLS = [
  "createJiraIssue",
  "editJiraIssue",
  "transitionJiraIssue",
  "addOrEditJiraIssueComment",
  "createConfluenceContent",
  "updateConfluenceContent",
  "addGraphContext",
  "executeWrite",
  "executeDestructive",
] as const;

/** The bare Atlassian tool name when `toolName` is an Atlassian write tool, else null. */
export function atlassianWriteName(toolName: string): string | null {
  if (!toolName.startsWith(ATLASSIAN_TOOL_PREFIX)) return null;
  const name = toolName.slice(ATLASSIAN_TOOL_PREFIX.length);
  return (ATLASSIAN_WRITE_TOOLS as readonly string[]).includes(name) ? name : null;
}

const CONFIRM_CHARS = 600;

/**
 * Confirmation text for one Atlassian write: the deferred operation name for
 * the `execute*` runners, then the arguments without `cloudId`, capped so a
 * long body cannot fill the dialog.
 */
export function describeAtlassianWrite(name: string, input: unknown): string {
  const args = input && typeof input === "object" ? { ...(input as Record<string, unknown>) } : {};
  delete args.cloudId;
  const op = name.startsWith("execute") && typeof args.name === "string" ? ` ${args.name}` : "";
  const json = JSON.stringify(args, null, 1) ?? "{}";
  const body = json.length > CONFIRM_CHARS ? `${json.slice(0, CONFIRM_CHARS)}... (${json.length} chars)` : json;
  return `${name}${op}\n${body}`;
}

/** Local status -> Jira transition names, tried in order (case-insensitive). */
export const TRANSITION_TARGETS = {
  STARTED: ["Start Progress", "In Progress"],
  DONE: ["Done", "Closed", "Resolved"],
} as const;

export type TransitionStatus = keyof typeof TRANSITION_TARGETS;

/** Throw unless every key is `PROJ-NNN`. Runs before any MCP call. */
export function assertKeys(keys: string[]): void {
  if (keys.length === 0) throw new Error("No Jira keys given.");
  for (const key of keys) {
    if (!JIRA_KEY_RE.test(key)) {
      throw new Error(`Invalid Jira key \`${key}\`; expected PROJ-NNN (e.g. SAND-42).`);
    }
  }
}

/**
 * Jira keys among `:LINKED_ISSUES:` tokens (see `references/protocol.md`):
 * a typed `[[jira:KEY]]`, or a raw org link `[[url]]` / `[[url][label]]`
 * whose host equals the host of `baseUrl` and whose last path segment is a
 * key. Other tokens are ignored. Order is kept; duplicates are dropped.
 */
export function jiraKeysFromTokens(tokens: string[], baseUrl: string | null): string[] {
  let baseHost: string | null = null;
  try {
    baseHost = baseUrl ? new URL(baseUrl).host : null;
  } catch {
    baseHost = null;
  }
  const keys: string[] = [];
  for (const token of tokens) {
    const link = /^\[\[([^\]]+)\](?:\[[^\]]*\])?\]$/.exec(token.trim());
    if (!link) continue;
    const target = link[1]!;
    let key: string | null = null;
    const typed = /^jira:(.+)$/.exec(target);
    if (typed) {
      key = typed[1]!;
    } else if (baseHost) {
      try {
        const url = new URL(target);
        if (url.host === baseHost) key = url.pathname.split("/").filter(Boolean).pop() ?? null;
      } catch {
        key = null;
      }
    }
    if (key && JIRA_KEY_RE.test(key) && !keys.includes(key)) keys.push(key);
  }
  return keys;
}

/**
 * Jira labels as org tags: `ot` accepts `[A-Za-z0-9_]+` only, so other
 * characters become `_` (`tech-debt` -> `tech_debt`). Empty results and
 * duplicates are dropped; order is kept.
 */
export function orgTags(labels: string[]): string[] {
  return [...new Set(labels.map((l) => l.replace(/[^A-Za-z0-9_]/g, "_")).filter(Boolean))];
}

/** First transition matching `status`, trying the target names in order. */
export function pickTransition<T extends { name: string }>(
  status: TransitionStatus,
  transitions: T[],
): T | null {
  for (const target of TRANSITION_TARGETS[status]) {
    const hit = transitions.find((t) => t.name.toLowerCase() === target.toLowerCase());
    if (hit) return hit;
  }
  return null;
}

/** The fields of an issue that `jira_clone` keeps. */
export interface IssueSummary {
  key: string;
  summary: string;
  priority: string | null;
  labels: string[];
  description: string | null;
}

/** Text of an ADF node: text leaves joined, block children separated by a blank line. */
function adfText(node: any): string {
  if (typeof node?.text === "string") return node.text;
  if (!Array.isArray(node?.content)) return "";
  const inline = node.content.every((c: any) => typeof c?.text === "string" || c?.type === "hardBreak");
  return node.content
    .map((c: any) => (c?.type === "hardBreak" ? "\n" : adfText(c)))
    .filter((s: string) => inline || s.trim() !== "")
    .join(inline ? "" : "\n\n");
}

/**
 * The issue description as text, or null. `getJiraIssue` returns markdown for
 * `responseContentFormat: "markdown"`, but can still return an ADF document
 * (observed live: an empty description on SAND-75 came back as
 * `{type: "doc", version: 1, content: []}`).
 */
function descriptionText(d: unknown): string | null {
  const text = typeof d === "string" ? d : adfText(d);
  return text.trim() === "" ? null : text;
}

/** Filter a parsed `getJiraIssue` result down to {@link IssueSummary}. */
export function normalizeIssue(key: string, issue: any): IssueSummary {
  const f = issue?.fields ?? {};
  return {
    key,
    summary: f.summary ?? "",
    priority: f.priority?.name ?? null,
    labels: f.labels ?? [],
    description: descriptionText(f.description),
  };
}

// ── Hidden one-line triggers ────────────────────────────────────────────
//
// Each `/jira` flow sends the model one line: a single `codemode` call of a
// `jira_*` tool with literal args. Scripts, protocol steps and rendering
// rules live in the tools. Codemode scripts address a tool as
// `tools.<name>`; the `jira` namespace only groups the tool listing.

function trigger(tool: string, args: unknown, then: string): string {
  return `Call \`codemode\` once with exactly this code, then ${then}: return await tools.${tool}(${JSON.stringify(args)});`;
}

export function buildCloneTrigger(keys: string[]): string {
  return trigger("jira_clone", { keys }, "state each key's status in one line");
}

export function buildCreateTrigger(taskId: string, project: string, type: string): string {
  return trigger("jira_create", { taskId, project, type }, "state the new key and URL");
}

export function buildTransitionTrigger(keys: string[], status: TransitionStatus): string {
  return trigger(
    "jira_transition",
    { keys, status },
    "state each key's outcome in one line; for a key with `choices`, list them and do nothing else",
  );
}

export interface CreateOptions {
  /** Project key arg passed on the command line. Falls back to cfg.project. */
  project: string | null;
  /** Issue type override (e.g. `Story`, `Bug`). Defaults to `Task`. */
  type: string;
}

/**
 * Parse the `/jira create` argument string into project + type.
 * Accepts either positional or `--type` form:
 *   /jira create               → { project: null, type: "Task" }
 *   /jira create SAND          → { project: "SAND", type: "Task" }
 *   /jira create --type Story  → { project: null, type: "Story" }
 *   /jira create SAND --type Bug → { project: "SAND", type: "Bug" }
 */
export function parseCreateArgs(parts: string[]): CreateOptions {
  let project: string | null = null;
  let type = "Task";
  for (let i = 0; i < parts.length; i++) {
    const arg = parts[i]!;
    if (arg === "--type") {
      const next = parts[i + 1];
      if (next) {
        type = next;
        i++;
      }
      continue;
    }
    if (arg.startsWith("--type=")) {
      type = arg.slice("--type=".length);
      continue;
    }
    if (arg.startsWith("-")) continue; // ignore unknown flags for now
    if (project === null) project = arg;
  }
  return { project, type };
}
