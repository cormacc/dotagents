import { getMarkdownTheme, type ExtensionAPI } from "@earendil-works/pi-coding-agent";
import { Box, Markdown, Text } from "@earendil-works/pi-tui";
import { existsSync } from "node:fs";
import { homedir } from "node:os";
import { dirname, join } from "node:path";
import { fileURLToPath } from "node:url";
import { Type } from "typebox";
import { accountBase, registerAccounts } from "./accounts.ts";
import { registerDelivery } from "./delivery.ts";
import { registerUsageReport } from "./usage.ts";
import { registerRecovery } from "./recovery.ts";
import { completeArguments, composeHelp, parseAction, parseSection, rosterArgs, usageArgs, ACTIONS, SECTIONS, type Section } from "./help.ts";

// `/oh` listing output is a session entry, not a message: it is shown to the user and never enters
// model context, because the skill already gives the model this information.
const HELP_ENTRY = "herdr-orch-help";
// `compact` and `detail` are the CLI's Markdown renderings; the tool-output expand state
// chooses one. The help overview keeps usage separate so its renderer can insert it after
// the roster sections without putting either rendering in model context.
type HelpEntry = { section: Section; herdr: boolean; compact: string; detail: string; usage?: { compact: string; detail: string } };

const USAGE_TIMEOUT_MS = 30_000;

type OhEnvelope = {
  ok: boolean;
  schema: "herdr-orch/v1";
  result?: unknown;
  error?: { message?: unknown };
};

const StatusEnum = Type.Enum(["idle", "working", "blocked", "done", "unknown"] as const, {
  type: "string", description: "Agent lifecycle state",
});

const ReadSourceEnum = Type.Enum(["visible", "recent", "recent-unwrapped", "detection"] as const, {
  type: "string", description: "Terminal snapshot source",
});

const OutputFormatEnum = Type.Enum(["text", "ansi"] as const, {
  type: "string", description: "Output format; ansi preserves terminal styling",
});

const DirectionEnum = Type.Enum(["right", "down"] as const, {
  type: "string", description: "Split direction. When omitted, the tool chooses from the source pane geometry.",
});

// Installed Herdr owns the kind set (`herdr agent start --help` prints the live enum), so
// this is a nonblank string rather than a local allow-list that would refuse a kind the
// runtime accepts. A blank kind is rejected here, before oh is invoked.
const AgentKind = Type.String({
  minLength: 1,
  description: "Coding agent kind and canonical executable, as accepted by the installed Herdr (for example pi, claude, codex, qwen, letta, muse)",
});

const LayoutParams = Type.Object({
  action: Type.Enum(
    [
      "current",
      "workspace_list",
      "workspace_create",
      "workspace_focus",
      "tab_list",
      "tab_create",
      "tab_focus",
      "pane_list",
      "pane_layout",
      "pane_split",
    ] as const,
    { type: "string", description: "Layout action" },
  ),
  workspace: Type.Optional(Type.String({ description: "Opaque workspace ID" })),
  tab: Type.Optional(Type.String({ description: "Opaque tab ID" })),
  pane: Type.Optional(Type.String({ description: "Opaque source pane ID. Omit for current, pane_layout, or pane_split to use the caller's pane." })),
  label: Type.Optional(Type.String({ description: "Label for a new workspace or tab" })),
  direction: Type.Optional(DirectionEnum),
  cwd: Type.Optional(Type.String({ description: "Working directory. Defaults to the caller pane's foreground cwd." })),
  focus: Type.Optional(Type.Boolean({ description: "Change UI focus after creation. Defaults to false." })),
});

const PaneParams = Type.Object({
  action: Type.Enum(["get", "run", "read", "wait_output", "send_text", "send_keys", "close"] as const, {
    type: "string", description: "Raw pane action",
  }),
  pane: Type.String({ description: "Opaque pane ID returned by herdr_layout" }),
  command: Type.Optional(Type.String({ description: "Shell command to submit atomically with Enter for run" })),
  text: Type.Optional(Type.String({ description: "Literal text to send without Enter for send_text" })),
  keys: Type.Optional(Type.Array(Type.String(), { description: "Logical terminal keys for send_keys, such as esc, enter, up, or ctrl+c" })),
  match: Type.Optional(Type.String({ description: "Literal substring or Rust regular expression for wait_output" })),
  regex: Type.Optional(Type.Boolean({ description: "Treat match as a Rust regular expression" })),
  source: Type.Optional(ReadSourceEnum),
  lines: Type.Optional(Type.Integer({ minimum: 1, description: "Rendered terminal rows to read or search" })),
  format: Type.Optional(OutputFormatEnum),
  raw: Type.Optional(Type.Boolean({ description: "Keep ANSI escapes while matching wait_output" })),
  timeout: Type.Optional(Type.Integer({ minimum: 1, description: "Wait timeout in milliseconds; omitted means indefinite" })),
});

const AgentParams = Type.Object({
  action: Type.Enum(["list", "get", "start", "prompt", "wait", "read", "send_keys", "focus", "rename"] as const, {
    type: "string", description: "Agent lifecycle action",
  }),
  target: Type.Optional(Type.String({ description: "Unique live agent name or pane ID currently hosting the agent" })),
  pane: Type.Optional(Type.String({ description: "Existing available shell pane ID for start" })),
  name: Type.Optional(
    Type.String({
      pattern: "^[a-z][a-z0-9_-]{0,31}$",
      description: "Unique agent name for start or replacement name for rename",
    }),
  ),
  kind: Type.Optional(AgentKind),
  agentArgs: Type.Optional(Type.Array(Type.String(), { description: "Native agent arguments passed unchanged after -- for start" })),
  prompt: Type.Optional(Type.String({ description: "Prompt text submitted atomically with Enter" })),
  wait: Type.Optional(Type.Boolean({ description: "Wait for lifecycle settlement after prompt. Defaults to true." })),
  until: Type.Optional(Type.Array(StatusEnum, { description: "Accepted lifecycle states for prompt with wait or wait; defaults to idle, done, or blocked" })),
  timeout: Type.Optional(Type.Integer({ minimum: 1, description: "Timeout in milliseconds; omitted means indefinite" })),
  source: Type.Optional(ReadSourceEnum),
  lines: Type.Optional(Type.Integer({ minimum: 1, description: "Rendered terminal rows to read" })),
  format: Type.Optional(OutputFormatEnum),
  keys: Type.Optional(Type.Array(Type.String(), { description: "Logical UI keys such as esc, enter, up, or ctrl+c" })),
  clearName: Type.Optional(Type.Boolean({ description: "Clear the current agent name for rename" })),
});

/** Locate `oh` from an override, the global skills symlink, or the skill packaged with this extension. */
export function launcherPath(
  home = homedir(),
  environment: NodeJS.ProcessEnv = process.env,
  extensionDirectory = dirname(fileURLToPath(import.meta.url)),
): string {
  if (environment.HERDR_ORCH_BIN) return environment.HERDR_ORCH_BIN;
  const homeLauncher = join(home, ".agents", "skills", "herdr-orch", "scripts", "oh");
  const packagedLauncher = join(extensionDirectory, "../../../skills", "herdr-orch", "scripts", "oh");
  // The home path stays the default so a missing launcher reports the documented location.
  return existsSync(homeLauncher) || !existsSync(packagedLauncher) ? homeLauncher : packagedLauncher;
}

function isEnvelope(value: unknown): value is OhEnvelope {
  return typeof value === "object" && value !== null &&
    "ok" in value && typeof value.ok === "boolean" &&
    "schema" in value && value.schema === "herdr-orch/v1";
}

function parseJson(text: string): unknown | null {
  const trimmed = text.trim();
  if (!trimmed) return null;
  try {
    return JSON.parse(trimmed) as unknown;
  } catch {
    return null;
  }
}

function errorMessage(...outputs: string[]): string | null {
  for (const output of outputs) {
    const value = parseJson(output);
    if (isEnvelope(value) && typeof value.error?.message === "string") return value.error.message;
    if (output.trim()) return output.trim();
  }
  return null;
}

function option(args: string[], flag: string, value: string | number | undefined): void {
  if (value !== undefined) args.push(flag, String(value));
}

function outputText(result: unknown): string {
  return typeof result === "string" ? result : JSON.stringify(result, null, 2);
}

// Deferred: no session in the 30 days measured used these tools, so their
// schemas stay out of every request until tool_search loads them
// (design/log/2026-12-10-harness-improvements-from-jev-note.org).
const HERDR_TOOL_EXPOSURE = {
  exposure: "deferred" as const,
  namespace: {
    name: "herdr",
    description: "Herdr terminal multiplexer: workspaces, tabs, panes, run commands in panes, control coding agents in panes.",
  },
};

export default function (pi: ExtensionAPI) {
  const account = registerAccounts(pi);

  async function execute(args: string[], signal?: AbortSignal, options: { cwd?: string; timeout?: number } = {}) {
    const result = await pi.exec(launcherPath(), args, { signal, ...options });
    if (signal?.aborted) throw new Error("Aborted");
    // Pi also sets `killed` for a timeout or `maxBuffer` truncation; report those as such, not as a user abort.
    if (result.truncated) throw new Error(`oh ${args.join(" ")} output exceeded the exec buffer`);
    if (result.killed) throw new Error(`oh ${args.join(" ")} was stopped by pi${options.timeout === undefined ? "" : ` (timeout ${options.timeout} ms)`}`);
    if (result.code !== 0) {
      throw new Error(errorMessage(result.stdout, result.stderr) ?? `oh ${args.join(" ")} failed with exit code ${result.code}`);
    }

    const value = parseJson(result.stdout);
    if (isEnvelope(value)) {
      if (!value.ok) throw new Error(errorMessage(result.stdout, result.stderr) ?? `oh ${args.join(" ")} failed`);
      return {
        content: [{ type: "text" as const, text: outputText(value.result ?? null) }],
        details: value.result ?? null,
      };
    }

    return {
      content: [{ type: "text" as const, text: result.stdout }],
      details: { output: result.stdout },
    };
  }

  const model = registerRecovery(pi, execute);
  // Completion has no command context, so pools resolve from the process cwd and are
  // cached briefly: each keystroke after `model ` would otherwise start an `oh` process.
  let poolCache: { at: number; pools: Promise<string[]> } | undefined;
  const pools = () => {
    if (!poolCache || Date.now() - poolCache.at > 30_000) {
      const names = execute(["roster", "--format", "json"], undefined, { cwd: process.cwd(), timeout: 5_000 })
        .then(({ details }) => ((details as { pools?: { pool: string }[] })?.pools ?? []).map((entry) => entry.pool))
        .catch(() => { poolCache = undefined; return []; });
      poolCache = { at: Date.now(), pools: names };
    }
    return poolCache.pools;
  };
  // Canonical model IDs, one per model whatever its accounts, captured when the session starts.
  let canonicalModels: string[] = [];
  pi.on("session_start", (_event, ctx) => {
    canonicalModels = [...new Set(ctx.modelRegistry.getAvailable().map((m) => `${accountBase(m.provider) ?? m.provider}/${m.id}`))].sort();
  });
  registerDelivery(pi);
  registerUsageReport(pi);

  pi.registerEntryRenderer<HelpEntry>(HELP_ENTRY, (entry, { expanded }, theme) => {
    const box = new Box(1, 1, (text) => theme.bg("customMessageBg", text));
    const data = entry.data;
    if (typeof data?.compact !== "string" || typeof data.detail !== "string") {
      box.addChild(new Text(theme.fg("error", "/oh: entry has no listing; run /oh again"), 0, 0));
      return box;
    }
    box.addChild(new Text(theme.fg("toolTitle", theme.bold(`herdr-orch ${data.section}`)), 0, 0));
    const listing = expanded ? data.detail : data.compact;
    const usage = expanded ? data.usage?.detail : data.usage?.compact;
    box.addChild(new Markdown(composeHelp(data.section, listing, data.herdr, usage), 0, 1, getMarkdownTheme()));
    return box;
  });

  pi.registerCommand("oh", {
    description: `Show herdr-orch subagents, traits, models, subscription usage, and workflow skills without adding them to model context (${SECTIONS.join(" | ")}), or manage this session's accounts and model (${ACTIONS.join(" | ")})`,
    getArgumentCompletions: (prefix) => completeArguments(prefix, async () => [...await pools(), ...canonicalModels]),
    handler: async (args, ctx) => {
      // Actions run before the UI guard: `/oh model` also serves non-UI hosts.
      const action = parseAction(args);
      if (action) return (action.action === "account" ? account : model)(action.rest, ctx);
      if (!ctx.hasUI) return;
      const section = parseSection(args);
      if (!section) {
        ctx.ui.notify(`Unknown /oh section "${args.trim()}". Use one of: ${[...SECTIONS, ...ACTIONS].join(", ")}`, "warning");
        return;
      }
      // cwd selects the project layer: `oh` resolves it from the git root of its cwd.
      const render = async (detail: boolean) => {
        const cliArgs = section === "usage" ? usageArgs(detail) : rosterArgs(section, detail);
        const listingPromise = execute(cliArgs, ctx.signal, { cwd: ctx.cwd, timeout: section === "usage" ? USAGE_TIMEOUT_MS : 30_000 })
          .then(({ content }) => content[0]?.text ?? "");
        if (section !== "help") return { listing: await listingPromise };
        const usagePromise = execute(usageArgs(detail), ctx.signal, { cwd: ctx.cwd, timeout: USAGE_TIMEOUT_MS })
          .then(({ content }) => content[0]?.text ?? "");
        const [listing, usage] = await Promise.all([listingPromise, usagePromise]);
        return { listing, usage };
      };
      const herdr = process.env.HERDR_ENV === "1";
      try {
        if (ctx.mode === "tui") {
          const [compact, detail] = await Promise.all([render(false), render(true)]);
          pi.appendEntry<HelpEntry>(HELP_ENTRY, {
            section,
            herdr,
            compact: compact.listing,
            detail: detail.listing,
            ...(section === "help" ? { usage: { compact: compact.usage ?? "", detail: detail.usage ?? "" } } : {}),
          });
        } else {
          const rendering = await render(true);
          ctx.ui.notify(composeHelp(section, rendering.listing, herdr, rendering.usage), "info");
        }
      } catch (error) {
        ctx.ui.notify(`/oh: ${error instanceof Error ? error.message : String(error)}`, "error");
      }
    },
  });

  pi.registerTool({
    ...HERDR_TOOL_EXPOSURE,
    name: "herdr_layout",
    label: "Herdr Layout",
    description:
      "Create and inspect Herdr terminal topology. Workspaces contain tabs; tabs contain panes. Creating a workspace or tab also creates a root pane, while splitting creates another pane. Layout actions never start an agent or ordinary command. Read pane IDs from results and pass them to herdr_pane or herdr_agent. Creation defaults to the caller's cwd and preserves UI focus. pane_split splits the named pane (default: the caller's), chooses right or down from that pane's geometry when direction is omitted, and requests focus only when focus is true.",
    promptSnippet: "Inspect or create Herdr workspaces, tabs, and pane topology",
    promptGuidelines: [
      "Use herdr_layout, herdr_pane, and herdr_agent only when the user explicitly mentions Herdr or asks to inspect or control Herdr.",
      "Before direct Herdr control, read the herdr skill; for persona delegation, read herdr-orch.",
    ],
    parameters: LayoutParams,
    async execute(_toolCallId, params, signal) {
      switch (params.action) {
        case "current":
          return execute(["pane", "current"], signal);
        case "workspace_list":
          return execute(["ws", "list"], signal);
        case "workspace_create": {
          const args = ["ws", "create"];
          option(args, "--cwd", params.cwd);
          option(args, "--label", params.label);
          if (params.focus) args.push("--focus");
          return execute(args, signal);
        }
        case "workspace_focus":
          return execute(["ws", "focus", ...(params.workspace ? [params.workspace] : [])], signal);
        case "tab_list": {
          const args = ["tab", "list"];
          option(args, "--workspace", params.workspace);
          return execute(args, signal);
        }
        case "tab_create": {
          const args = ["tab", "create"];
          option(args, "--workspace", params.workspace);
          option(args, "--cwd", params.cwd);
          option(args, "--label", params.label);
          if (params.focus) args.push("--focus");
          return execute(args, signal);
        }
        case "tab_focus":
          return execute(["tab", "focus", ...(params.tab ? [params.tab] : [])], signal);
        case "pane_list": {
          const args = ["pane", "list"];
          option(args, "--workspace", params.workspace);
          return execute(args, signal);
        }
        case "pane_layout": {
          const pane = params.pane ?? process.env.HERDR_PANE_ID;
          return execute(["pane", "layout", ...(pane ? [pane] : [])], signal);
        }
        case "pane_split": {
          const args = ["pane", "split"];
          option(args, "--pane", params.pane);
          option(args, "--direction", params.direction);
          option(args, "--cwd", params.cwd);
          if (params.focus) args.push("--focus");
          return execute(args, signal);
        }
      }
    },
  });

  pi.registerTool({
    ...HERDR_TOOL_EXPOSURE,
    name: "herdr_pane",
    label: "Herdr Pane",
    description:
      "Control a raw Herdr terminal pane. Use for shells, tests, servers, builds, logs, and other ordinary processes: run a command, read output, wait for matching output, send literal text or terminal keys, inspect, or close. Pane actions target opaque pane IDs and do not validate agent identity or interpret agent lifecycle. Use herdr_agent instead when controlling a recognized coding agent. Read output is truncated to 2000 lines or 50KB.",
    promptSnippet: "Run and inspect ordinary commands in Herdr terminal panes",
    promptGuidelines: [
      "Do not close a Herdr pane you did not create unless the user explicitly asks.",
    ],
    parameters: PaneParams,
    async execute(_toolCallId, params, signal) {
      switch (params.action) {
        case "get":
          return execute(["pane", "get", params.pane], signal);
        case "run":
          return execute(["pane", "run", params.pane, ...(params.command ? [params.command] : [])], signal);
        case "read": {
          const args = ["pane", "read", params.pane];
          option(args, "--source", params.source);
          option(args, "--lines", params.lines);
          option(args, "--format", params.format);
          return execute(args, signal);
        }
        case "wait_output": {
          const args = ["pane", "wait-output", params.pane];
          option(args, params.regex ? "--regex" : "--match", params.match);
          option(args, "--source", params.source);
          option(args, "--lines", params.lines);
          option(args, "--timeout", params.timeout);
          if (params.raw) args.push("--raw");
          return execute(args, signal);
        }
        case "send_text":
          return execute(["pane", "send-text", params.pane, ...(params.text ? [params.text] : [])], signal);
        case "send_keys":
          return execute(["pane", "send-keys", params.pane, ...(params.keys ?? [])], signal);
        case "close":
          return execute(["pane", "close", params.pane], signal);
      }
    },
  });

  pi.registerTool({
    ...HERDR_TOOL_EXPOSURE,
    name: "herdr_agent",
    label: "Herdr Agent",
    description:
      "Control a recognized coding agent occupying an existing Herdr pane. Starting requires an available interactive shell pane created through herdr_layout and never creates or changes layout. Agent targets are unique live names or the pane ID currently hosting the agent, never terminal IDs or bare kind labels. Use prompt, wait, read, and send_keys instead of raw pane input. Lifecycle states are working, blocked, done, idle, and unknown; prompt waits by default (wait=true) on the same operation and, like wait, settles on the first idle, done, or blocked state; until and timeout require wait, and an omitted timeout waits indefinitely. The kind for start is any kind the installed Herdr accepts. Read output is truncated to 2000 lines or 50KB.",
    promptSnippet: "Start, prompt, wait for, read, and interact with coding agents in Herdr",
    parameters: AgentParams,
    async execute(_toolCallId, params, signal) {
      switch (params.action) {
        case "list":
          return execute(["agent", "list"], signal);
        case "get":
          return execute(["agent", "get", ...(params.target ? [params.target] : [])], signal);
        case "start": {
          if (params.kind !== undefined && !params.kind.trim()) throw new Error("herdr_agent start requires a nonblank kind");
          const args = ["agent", "start", ...(params.name ? [params.name] : [])];
          option(args, "--kind", params.kind);
          option(args, "--pane", params.pane);
          if (params.agentArgs?.length) args.push("--", ...params.agentArgs);
          return execute(args, signal);
        }
        case "prompt": {
          // Waiting is the default and rides the same `agent prompt` call; a later standalone
          // `agent wait` would miss the settlement Herdr observes at submission. Wait-only
          // options with wait=false are refused rather than dropped or silently promoted.
          const wait = params.wait ?? true;
          if (!wait && (params.until?.length || params.timeout !== undefined)) {
            throw new Error("herdr_agent prompt: until and timeout require wait (omit wait or set it to true)");
          }
          const args = ["agent", "prompt", ...(params.target ? [params.target] : []), ...(params.prompt ? [params.prompt] : [])];
          if (wait) {
            args.push("--wait");
            for (const status of params.until ?? []) option(args, "--until", status);
            option(args, "--timeout", params.timeout);
          }
          return execute(args, signal);
        }
        case "wait": {
          const args = ["agent", "wait", ...(params.target ? [params.target] : [])];
          for (const status of params.until ?? []) option(args, "--until", status);
          option(args, "--timeout", params.timeout);
          return execute(args, signal);
        }
        case "read": {
          const args = ["agent", "read", ...(params.target ? [params.target] : [])];
          option(args, "--source", params.source);
          option(args, "--lines", params.lines);
          option(args, "--format", params.format);
          return execute(args, signal);
        }
        case "send_keys":
          return execute(["agent", "send-keys", ...(params.target ? [params.target] : []), ...(params.keys ?? [])], signal);
        case "focus":
          return execute(["agent", "focus", ...(params.target ? [params.target] : [])], signal);
        case "rename": {
          const args = ["agent", "rename", ...(params.target ? [params.target] : [])];
          if (params.clearName) args.push("--clear");
          else if (params.name) args.push(params.name);
          return execute(args, signal);
        }
      }
    },
  });
}
