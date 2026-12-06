#!/usr/bin/env tsx
/**
 * Unit tests for the jira extension's pure helpers.
 *
 * Covers the pure helpers, the hidden-trigger shape, and the deferred
 * (codemode-callable) `jira_*` tools run against a fake `ctx.executeTool`. No test calls Jira;
 * live smoke tests use the SAND sandbox project (manual validation).
 *
 * Run: `tsx jira.test.ts` (or via `./test.sh`).
 */

import { mkdtempSync, readFileSync, rmSync, writeFileSync } from "node:fs";
import { tmpdir } from "node:os";
import { join } from "node:path";
import { spawnSync } from "node:child_process";
import registerJira from "./index.ts";
import {
  assertKeys,
  atlassianWriteName,
  buildCloneTrigger,
  buildCreateTrigger,
  buildTransitionTrigger,
  describeAtlassianWrite,
  deriveJiraBaseUrl,
  getFileKeyword,
  jiraKeysFromTokens,
  normalizeIssue,
  parseCreateArgs,
  pickTransition,
  resolveJiraConfig,
  resolveKey,
} from "./utils.ts";

let passed = 0;
let failed = 0;

function assertEqual<T>(actual: T, expected: T, message: string): void {
  const a = JSON.stringify(actual);
  const e = JSON.stringify(expected);
  if (a === e) {
    passed++;
    console.log(`ok - ${message}`);
  } else {
    failed++;
    console.log(`not ok - ${message}`);
    console.log(`  expected: ${e}`);
    console.log(`  actual:   ${a}`);
  }
}

// ── resolveKey: well-formed PROJ-NNN passes through ──────────────────

assertEqual(
  resolveKey("MBFW-123", "SAND"),
  { key: "MBFW-123" },
  "resolveKey: PROJ-NNN passes through unchanged",
);

assertEqual(
  resolveKey("SAND-42", null),
  { key: "SAND-42" },
  "resolveKey: PROJ-NNN works without project keyword",
);

// ── resolveKey: bare number with project ──────────────────────────────

assertEqual(
  resolveKey("42", "SAND"),
  { key: "SAND-42" },
  "resolveKey: bare number prepends #+JIRA_PROJECT",
);

// ── resolveKey: bare number without project ───────────────────────────

{
  const r = resolveKey("42", null);
  if ("error" in r) {
    passed++;
    console.log("ok - resolveKey: bare number without project returns error");
  } else {
    failed++;
    console.log("not ok - resolveKey: bare number without project should error");
  }
}

// ── resolveKey: malformed input ───────────────────────────────────────

{
  const r = resolveKey("not-a-key", "SAND");
  if ("error" in r) {
    passed++;
    console.log("ok - resolveKey: malformed input returns error");
  } else {
    failed++;
    console.log("not ok - resolveKey: malformed input should error");
  }
}

// ── getFileKeyword ──────────────────────────────────────────────────

{
  const content = [
    "#+JIRA_CLOUDID: abc-123",
    "#+JIRA_PROJECT:",
    "#+JIRA_FOO: after-empty",
    "",
  ].join("\n");

  assertEqual(
    getFileKeyword(content, "JIRA_CLOUDID"),
    "abc-123",
    "getFileKeyword: returns value",
  );
  assertEqual(
    getFileKeyword(content, "JIRA_PROJECT"),
    "",
    "getFileKeyword: empty value yields empty string (not next-line)",
  );
  assertEqual(
    getFileKeyword(content, "JIRA_FOO"),
    "after-empty",
    "getFileKeyword: line after empty keyword still resolvable",
  );
  assertEqual(
    getFileKeyword(content, "ABSENT"),
    null,
    "getFileKeyword: returns null for absent keyword",
  );
  assertEqual(
    getFileKeyword(content, "jira_cloudid"),
    "abc-123",
    "getFileKeyword: case-insensitive on name",
  );
}

// ── Jira config resolution ────────────────────────────────────────────

assertEqual(
  deriveJiraBaseUrl("https://example.atlassian.net/browse/%s"),
  "https://example.atlassian.net",
  "deriveJiraBaseUrl: strips /browse/%s suffix",
);

assertEqual(
  deriveJiraBaseUrl("https://example.atlassian.net/jira/software/c/projects/SAND/issues/%s"),
  null,
  "deriveJiraBaseUrl: rejects non-browse templates",
);

assertEqual(
  resolveJiraConfig([
    "#+LINK: jira https://setup.atlassian.net/browse/%s",
    "#+JIRA_CLOUDID: setup-cloud",
    "#+JIRA_PROJECT: SETUP",
  ].join("\n")),
  { cloudId: "setup-cloud", project: "SETUP", baseUrl: "https://setup.atlassian.net" },
  "resolveJiraConfig: reads defaults from TASKS.setup.org content",
);

assertEqual(
  resolveJiraConfig([
    "#+JIRA_PROJECT:",
    "#+LINK: jira https://first.atlassian.net/browse/%s",
    "#+JIRA_CLOUDID: first-cloud",
    "#+JIRA_PROJECT: FIRST",
    "#+LINK: jira https://later.atlassian.net/browse/%s",
    "#+JIRA_CLOUDID: later-cloud",
    "#+JIRA_PROJECT: LATER",
  ].join("\n")),
  { cloudId: "first-cloud", project: "FIRST", baseUrl: "https://first.atlassian.net" },
  "resolveJiraConfig: selects the first non-empty declaration in effective Org order",
);


// ── parseCreateArgs ────────────────────────────────────────────────────

assertEqual(
  parseCreateArgs([]),
  { project: null, type: "Task" },
  "parseCreateArgs: empty args defaults to null project + Task type",
);
assertEqual(
  parseCreateArgs(["SAND"]),
  { project: "SAND", type: "Task" },
  "parseCreateArgs: positional project",
);
assertEqual(
  parseCreateArgs(["--type", "Story"]),
  { project: null, type: "Story" },
  "parseCreateArgs: --type with separate value",
);
assertEqual(
  parseCreateArgs(["SAND", "--type=Bug"]),
  { project: "SAND", type: "Bug" },
  "parseCreateArgs: --type=value form",
);
assertEqual(
  parseCreateArgs(["SAND", "--type", "Epic"]),
  { project: "SAND", type: "Epic" },
  "parseCreateArgs: project + --type combo",
);

// ── Fixtures ──────────────────────────────────────────────────────────────

function check(cond: boolean, message: string): void {
  if (cond) {
    passed++;
    console.log(`ok - ${message}`);
  } else {
    failed++;
    console.log(`not ok - ${message}`);
  }
}

const OT = new URL("../../../skills/org-tasks/scripts/ot", import.meta.url).pathname;
const BASE = "https://x.atlassian.net";

function ot(root: string, ...args: string[]): any {
  const r = spawnSync(OT, ["--format", "json", "--root", root, ...args], { encoding: "utf-8" });
  if (r.status !== 0) throw new Error(`ot ${args.join(" ")} failed: ${r.stdout}${r.stderr}`);
  return JSON.parse(r.stdout).result;
}

/** A throwaway org-tasks project; `ot` builds it so the fixture matches the protocol. */
function makeProject(opts: { cloudId?: string; link?: boolean; project?: boolean } = {}): string {
  const dir = mkdtempSync(join(tmpdir(), "jira-test-"));
  ot(dir, "init");
  const lines = opts.project === false ? [] : [`#+JIRA_PROJECT: SAND`];
  if (opts.link !== false) lines.push(`#+LINK: jira ${BASE}/browse/%s`);
  if (opts.cloudId) lines.push(`#+JIRA_CLOUDID: ${opts.cloudId}`);
  writeFileSync(join(dir, "TASKS.setup.org"), `${lines.join("\n")}\n`);
  return dir;
}

function addTask(dir: string, summary: string, ...linked: string[]): string {
  const args = ["create", summary, "--section", "Improvements", "--body", `Body of ${summary}`];
  for (const l of linked) args.push("--linked-issue", l);
  return ot(dir, ...args).id;
}

// Atlassian MCP v2 wraps each payload in {data: ...}.
function okOutcome(data: unknown) {
  const t = typeof data === "string" ? data : JSON.stringify({ data });
  const blocks = [{ type: "text", text: t }];
  return {
    toolCall: { id: "t/1" },
    isError: false,
    result: { content: blocks, structuredContent: { content: blocks } },
  };
}

function errOutcome(message: string, statusCode = 404) {
  const blocks = [{ type: "text", text: message }];
  return {
    toolCall: { id: "t/1" },
    isError: true,
    result: {
      content: blocks,
      isError: true,
      structuredContent: { content: blocks, isError: true, statusCode },
    },
  };
}

type Handlers = Record<string, (args: any) => unknown>;

function makeCtx(cwd: string, handlers: Handlers) {
  const calls: Array<{ name: string; args: any }> = [];
  const ctx = {
    cwd,
    async executeTool(name: string, args: any) {
      calls.push({ name, args });
      const h = handlers[name];
      if (!h) return errOutcome(`unexpected tool ${name}`, 500);
      const v = h(args) as any;
      return v && typeof v === "object" && "toolCall" in v ? v : okOutcome(v);
    },
  };
  return { ctx, calls };
}

const P = "mcp__atlassian__";
const issueJson = (key: string, extra: Record<string, unknown> = {}) => ({
  expand: "renderedFields",
  id: "10001",
  self: "https://api.atlassian.com/secret-self-link",
  key,
  fields: {
    summary: `Summary of ${key}`,
    status: { name: "In Progress", id: "3" },
    priority: { name: "High", id: "2" },
    issuetype: { name: "Task" },
    labels: ["alpha", "beta"],
    description: `Description of ${key}.\n\nSecond paragraph.`,
    reporter: { displayName: "Rita Reporter", accountId: "secret-account-id" },
    assignee: { displayName: "Alex Assignee", accountId: "secret-account-id" },
    updated: "2026-02-17T11:54:56.770+0000",
    versions: [{ name: "1.0", id: "1" }],
    fixVersions: [{ name: "1.1", id: "2" }, { name: "2.0", id: "3" }],
    components: [{ name: "Firmware", id: "4" }],
    issuelinks: [
      { type: { name: "Relates", inward: "relates to", outward: "relates to" }, outwardIssue: { key: "SAND-9", fields: { summary: "Linked out" } } },
      { type: { name: "Blocks", inward: "is blocked by", outward: "blocks" }, inwardIssue: { key: "SAND-8", fields: { summary: "Linked in" } } },
    ],
    comment: { comments: [{ body: "secret comment body" }], total: 3 },
    customfield_10000: "leaky custom field",
    ...extra,
  },
});

interface Loaded {
  tools: Map<string, any>;
  command: any;
  events: Map<string, (payload: any) => Promise<void>>;
  hooks: Map<string, (event: any, ctx: any) => Promise<any>>;
  sent: Array<{ m: any; o: any }>;
  userSent: unknown[];
  notes: Array<{ msg: string; level: string }>;
  run(args: string, cwd: string): Promise<void>;
}

function load(connected = true): Loaded {
  const tools = new Map<string, any>();
  const events = new Map<string, (payload: any) => Promise<void>>();
  const hooks = new Map<string, (event: any, ctx: any) => Promise<any>>();
  const sent: Loaded["sent"] = [];
  const userSent: unknown[] = [];
  const notes: Loaded["notes"] = [];
  const holder: { command?: any } = {};
  registerJira({
    registerTool(t: any) { tools.set(t.name, t); },
    registerCommand(_n: string, c: any) { holder.command = c; },
    on(name: string, fn: (event: any, ctx: any) => Promise<any>) { hooks.set(name, fn); },
    getAllTools() { return connected ? [{ name: `${P}getJiraIssue` }] : []; },
    sendMessage(m: any, o: any) { sent.push({ m, o }); },
    sendUserMessage(c: unknown) { userSent.push(c); },
    events: {
      on(topic: string, fn: (payload: any) => Promise<void>) {
        events.set(topic, fn);
        return () => {};
      },
    },
  } as any);
  return {
    tools,
    command: holder.command,
    events,
    hooks,
    sent,
    userSent,
    notes,
    async run(args: string, cwd: string) {
      await holder.command.handler(args, {
        cwd,
        ui: { notify: (msg: string, level: string) => notes.push({ msg, level }) },
      });
    },
  };
}

async function runTool(
  loaded: Loaded,
  name: string,
  params: unknown,
  cwd: string,
  handlers: Handlers,
) {
  const { ctx, calls } = makeCtx(cwd, handlers);
  const tool = loaded.tools.get(name);
  try {
    const result = await tool.execute("id", params, undefined, undefined, ctx);
    return { result, calls, error: null as string | null };
  } catch (e) {
    return { result: null as any, calls, error: e instanceof Error ? e.message : String(e) };
  }
}

// ── assertKeys ─────────────────────────────────────────────────────

function throws(fn: () => void): string | null {
  try {
    fn();
    return null;
  } catch (e) {
    return (e as Error).message;
  }
}

check(throws(() => assertKeys(["SAND-1", "MBFW-2"])) === null, "assertKeys: accepts any well-formed project");
check((throws(() => assertKeys(["SAND-1", "nope"])) ?? "").includes("nope"), "assertKeys: refuses a malformed key and names it");
check((throws(() => assertKeys([])) ?? "").length > 0, "assertKeys: refuses an empty list");

// ── Atlassian write classification ─────────────────────────────────────

{
  const writes = ["createJiraIssue", "editJiraIssue", "transitionJiraIssue", "addOrEditJiraIssueComment", "createConfluenceContent", "updateConfluenceContent", "addGraphContext", "executeWrite", "executeDestructive"];
  assertEqual(writes.map((w) => atlassianWriteName(`${P}${w}`)), writes, "atlassianWriteName: every v2 Primary write tool and the write/destructive runners are writes");
  const reads = ["getJiraIssue", "searchJiraIssuesUsingJql", "getConfluenceContent", "executeRead", "discover", "atlassianUserInfo", "getAccessibleAtlassianResources", "getGraphContext", "search"];
  assertEqual(reads.map((r) => atlassianWriteName(`${P}${r}`)), reads.map(() => null), "atlassianWriteName: reads, discover and executeRead are not writes");
  assertEqual([atlassianWriteName("editJiraIssue"), atlassianWriteName("mcp__other__editJiraIssue"), atlassianWriteName("jira_create")], [null, null, null], "atlassianWriteName: only the atlassian server prefix counts");
  const text = describeAtlassianWrite("executeWrite", { cloudId: "secret-cloud", name: "createJiraIssueLink", inputs: { a: 1 } });
  check(text.startsWith("executeWrite createJiraIssueLink\n") && text.includes("\"a\": 1") && !text.includes("secret-cloud"), "describeAtlassianWrite: names the deferred operation, shows the inputs and drops cloudId");
  const long = describeAtlassianWrite("addOrEditJiraIssueComment", { issueIdOrKey: "SAND-1", commentBody: "x".repeat(5000) });
  check(long.startsWith("addOrEditJiraIssueComment\n") && long.includes("SAND-1") && long.length < 700 && long.includes("chars)"), "describeAtlassianWrite: caps a long body and says how long it was");
}

// ── jiraKeysFromTokens ─────────────────────────────────────────────────

assertEqual(
  jiraKeysFromTokens(
    [
      "[[jira:SAND-5]]",
      "[[https://x.atlassian.net/browse/SAND-6][six]]",
      "[[https://x.atlassian.net/browse/SAND-7]]",
      "[[https://github.com/a/b/issues/4][gh]]",
      "[[https://other.atlassian.net/browse/SAND-8]]",
      "[[jira:not-a-key]]",
      "SAND-9",
      "[[jira:SAND-5]]",
    ],
    BASE,
  ),
  ["SAND-5", "SAND-6", "SAND-7"],
  "jiraKeysFromTokens: typed and same-host links only, deduplicated, in order",
);
assertEqual(
  jiraKeysFromTokens(["[[jira:SAND-5]]", "[[https://x.atlassian.net/browse/SAND-6]]"], null),
  ["SAND-5"],
  "jiraKeysFromTokens: raw links are skipped without a #+LINK: jira base URL",
);

// ── pickTransition ─────────────────────────────────────────────────────

{
  const ts = [{ id: "1", name: "In Progress" }, { id: "2", name: "Start Progress" }, { id: "3", name: "Done" }];
  assertEqual(pickTransition("STARTED", ts)?.id, "2", "pickTransition: STARTED prefers Start Progress over In Progress");
  assertEqual(pickTransition("STARTED", [ts[0]!])?.id, "1", "pickTransition: STARTED falls back to In Progress");
  assertEqual(pickTransition("DONE", [{ id: "9", name: "RESOLVED" }])?.id, "9", "pickTransition: DONE matches case-insensitively");
  assertEqual(pickTransition("DONE", [ts[0]!]), null, "pickTransition: no matching name returns null");
  assertEqual(pickTransition("STARTED", [{ id: "4", name: "Done" }]), null, "pickTransition: STARTED does not match the DONE names");
}

// ── normalizeIssue ───────────────────────────────────────────────────

{
  const n = normalizeIssue("SAND-1", issueJson("SAND-1"));
  assertEqual(n, { key: "SAND-1", summary: "Summary of SAND-1", priority: "High", labels: ["alpha", "beta"], description: "Description of SAND-1.\n\nSecond paragraph." }, "normalizeIssue: keeps only the clone fields");
  // getJiraIssue can return an ADF document instead of markdown even with
  // responseContentFormat "markdown": observed live for an empty SAND-75 description.
  const emptyAdf = { type: "doc", version: 1, content: [] };
  assertEqual(normalizeIssue("SAND-3", issueJson("SAND-3", { description: emptyAdf })).description, null, "normalizeIssue: an empty ADF description becomes null");
  const adf = { type: "doc", version: 1, content: [
    { type: "paragraph", content: [{ type: "text", text: "First " }, { type: "text", text: "para." }] },
    { type: "paragraph", content: [{ type: "text", text: "Second." }] },
  ] };
  assertEqual(normalizeIssue("SAND-4", issueJson("SAND-4", { description: adf })).description, "First para.\n\nSecond.", "normalizeIssue: an ADF description becomes its text, paragraphs separated by a blank line");
  assertEqual(normalizeIssue("SAND-5", issueJson("SAND-5", { description: 42 })).description, null, "normalizeIssue: a description of another type becomes null");
  assertEqual(normalizeIssue("SAND-6", {}).priority, null, "normalizeIssue: a missing priority becomes null");
}

// ── Triggers ───────────────────────────────────────────────────────────

{
  const cases: Array<[string, string, string]> = [
    ["clone", buildCloneTrigger(["SAND-1"]), 'tools.jira_clone({"keys":["SAND-1"]})'],
    ["create", buildCreateTrigger("abc-123", "SAND", "Story"), 'tools.jira_create({"taskId":"abc-123","project":"SAND","type":"Story"})'],
    ["transition", buildTransitionTrigger(["SAND-1"], "DONE"), 'tools.jira_transition({"keys":["SAND-1"],"status":"DONE"})'],
  ];
  for (const [name, trig, call] of cases) {
    check(!trig.includes("\n"), `trigger ${name}: one line`);
    check(trig.startsWith("Call `codemode` once with exactly this code") && trig.includes(`return await ${call};`), `trigger ${name}: names one codemode call with literal args`);
    check(!trig.includes("mcp__atlassian__") && !trig.includes("```") && !trig.includes("const ") && !trig.includes("org-jira"), `trigger ${name}: no MCP names, script body or protocol steps`);
  }
  check(cases.every(([, trig]) => trig.length < 300), "trigger sizes stay small");
  check(buildTransitionTrigger(["SAND-1"], "DONE").includes("`choices`"), "trigger transition: tells the agent what to do with choices");
}

// ── Tool and command tests (async) ─────────────────────────────────────

const cleanup: string[] = [];

async function main(): Promise<void> {
  // ── Registration ────────────────────────────────────────────────────
  {
    const loaded = load();
    const names = [...loaded.tools.keys()].sort();
    assertEqual(names, ["jira_clone", "jira_create", "jira_transition"], "registration: the three jira tools; get, claim and comment are direct MCP calls");
    check([...loaded.tools.values()].every((t) => t.exposure === "deferred"), "registration: every jira tool is deferred (callable from codemode, not listed or declared)");
    check([...loaded.tools.values()].every((t) => t.namespace?.name === "jira"), "registration: every jira tool is in the jira namespace");
    check([...loaded.tools.values()].every((t) => !t.promptSnippet && !t.promptGuidelines), "registration: no jira tool adds a prompt snippet or guideline");
    check([...loaded.tools.values()].every((t) => t.outputSchema), "registration: every jira tool declares an outputSchema");
    check(typeof loaded.hooks.get("tool_call") === "function", "registration: a tool_call hook is registered");
  }

  // ── Write confirmation hook ─────────────────────────────────────────
  {
    const loaded = load();
    const hook = loaded.hooks.get("tool_call")!;
    const asked: Array<{ title: string; message: string }> = [];
    const uiCtx = (answer: boolean) => ({
      hasUI: true,
      ui: { confirm: async (title: string, message: string) => { asked.push({ title, message }); return answer; } },
    });
    const write = { toolName: `${P}editJiraIssue`, input: { cloudId: "c", issueIdOrKey: "MBFW-1", fields: { summary: "x" } } };
    assertEqual(await hook(write, uiCtx(true)), undefined, "hook: a confirmed write runs");
    check(asked.length === 1 && asked[0]!.message.includes("editJiraIssue") && asked[0]!.message.includes("MBFW-1"), "hook: the dialog names the tool and the target");
    const declined = await hook(write, uiCtx(false));
    check(declined?.block === true && String(declined.reason).includes("declined"), "hook: a declined write is blocked");
    const nested = await hook({ ...write, toolCallId: "p/1", parentToolCallId: "p" }, uiCtx(false));
    check(nested?.block === true, "hook: a nested write from codemode or a jira_* tool is confirmed the same way");
    asked.length = 0;
    const headless = await hook(write, { hasUI: false, ui: { confirm: async () => { asked.push({ title: "", message: "" }); return true; } } });
    check(headless?.block === true && String(headless.reason).includes("no UI") && asked.length === 0, "hook: without a UI a write is blocked and nobody is asked");
    const read = await hook({ toolName: `${P}executeRead`, input: { name: "listJiraIssueTransitions" } }, uiCtx(false));
    const other = await hook({ toolName: "bash", input: { command: "ls" } }, uiCtx(false));
    check(read === undefined && other === undefined && asked.length === 0, "hook: reads and other tools pass without a dialog");
  }

  // ── jira_clone ──────────────────────────────────────────────────────
  {
    const dir = makeProject({ cloudId: "cloud-1" });
    cleanup.push(dir);
    const loaded = load();
    const handlers: Handlers = { [`${P}getJiraIssue`]: (a) => issueJson(a.issueIdOrKey) };
    const r = await runTool(loaded, "jira_clone", { keys: ["SAND-1", "SAND-2"] }, dir, handlers);
    check(r.error === null, "jira_clone: succeeds");
    const data = r.result.structuredContent;
    assertEqual(data.map((d: any) => [d.key, d.status]), [["SAND-1", "inserted"], ["SAND-2", "inserted"]], "jira_clone: returns the inserted status per key");
    const org = readFileSync(join(dir, "TASKS.org"), "utf-8");
    check(org.includes("** TODO [#B] Summary of SAND-1") && org.includes(":alpha:beta:") && org.includes(":LINKED_ISSUES: [[jira:SAND-1]]") && org.includes("Description of SAND-1.\n\nSecond paragraph."), "jira_clone: inserts heading, priority cookie, tags, linked issue and markdown body through ot");
    const model: string = r.result.content[0].text;
    check(!model.includes("Summary of") && !model.includes("Description of") && !model.includes("alpha"), "jira_clone: issue summary, body and labels never appear in the model-facing result");
    assertEqual(r.calls.map((c) => c.name), [`${P}getJiraIssue`, `${P}getJiraIssue`], "jira_clone: fetches before inserting and calls only getJiraIssue");

    const dup = await runTool(loaded, "jira_clone", { keys: ["SAND-1"] }, dir, handlers);
    assertEqual([dup.result.structuredContent[0].status, dup.result.structuredContent[0].existingId], ["duplicate", data[0].id], "jira_clone: a second clone reports duplicate with the existing task id");

    const missing = await runTool(loaded, "jira_clone", { keys: ["SAND-3"], section: "Nowhere" }, dir, handlers);
    assertEqual([missing.result.structuredContent[0].status, missing.result.structuredContent[0].section], ["section_not_found", "Nowhere"], "jira_clone: a missing section reports section_not_found");
    const created = await runTool(loaded, "jira_clone", { keys: ["SAND-3"], section: "Nowhere", allowCreateSection: true }, dir, handlers);
    assertEqual(created.result.structuredContent[0].status, "inserted", "jira_clone: allowCreateSection inserts into a new section");

    const empty = await runTool(loaded, "jira_clone", { keys: ["SAND-4"] }, dir, { [`${P}getJiraIssue`]: () => issueJson("SAND-4", { summary: "" }) });
    check(empty.error === null && empty.result.structuredContent[0].status === "error" && String(empty.result.structuredContent[0].message).includes("summary"), "jira_clone: an insert error reports status error with the message");

    const before = readFileSync(join(dir, "TASKS.org"), "utf-8");
    const partial = await runTool(loaded, "jira_clone", { keys: ["SAND-5", "SAND-6"] }, dir, {
      [`${P}getJiraIssue`]: (a) => (a.issueIdOrKey === "SAND-5" ? issueJson("SAND-5") : errOutcome("No such issue")),
    });
    check(partial.error !== null && partial.error.includes("No such issue") && partial.error.includes("/mcp login atlassian"), "jira_clone: a failed fetch throws with the Jira message and the login hint");
    check(readFileSync(join(dir, "TASKS.org"), "utf-8") === before, "jira_clone: a failed fetch inserts nothing, not even the earlier keys");

    const bad = await runTool(loaded, "jira_clone", { keys: ["bad"] }, dir, handlers);
    check(bad.error !== null && bad.calls.length === 0, "jira_clone: an invalid key throws before any MCP call");

    // Raw Jira text must not break `ot create`: hyphenated labels (invalid org
    // tags), a summary or body that starts with `-` (read as options), and
    // `* ` bullets (org headings at column 0). Found in the closeout reviews.
    const raw = await runTool(loaded, "jira_clone", { keys: ["SAND-7"] }, dir, {
      [`${P}getJiraIssue`]: () => issueJson("SAND-7", {
        summary: "- dash summary",
        labels: ["tech-debt", "tech_debt", "a.b", "--x", ""],
        description: "- one\n- two\n\n* three\n** four",
      }),
    });
    assertEqual(raw.result?.structuredContent?.[0]?.status, "inserted", "jira_clone: labels, summary and body from Jira that ot would reject still insert");
    const rawOrg = readFileSync(join(dir, "TASKS.org"), "utf-8");
    const rawLines = rawOrg.split("\n");
    check(rawLines.includes("** TODO [#B] - dash summary :tech_debt:a_b:__x:"), "jira_clone: labels become org tags with other characters as _, empties and duplicates dropped; a leading dash in the summary is kept");
    check(rawOrg.includes("- one\n- two"), "jira_clone: a body that starts with a dash is inserted verbatim");
    check(rawLines.includes(" * three") && rawLines.includes(" ** four") && !rawLines.includes("* three") && !rawLines.includes("** four"), "jira_clone: body bullets are indented so they are not org headings");
  }

  // ── cloudId resolution and MCP envelopes (through jira_clone) ───────
  {
    const dir = makeProject();
    cleanup.push(dir);
    const loaded = load();
    const sites = { resources: [
      { cloudId: "wrong", url: "https://other.atlassian.net" },
      { cloudId: "right", url: BASE },
    ] };
    const r = await runTool(loaded, "jira_clone", { keys: ["SAND-1", "SAND-2"] }, dir, {
      [`${P}getAccessibleAtlassianResources`]: () => sites,
      [`${P}getJiraIssue`]: (a) => issueJson(a.issueIdOrKey),
    });
    check(r.error === null && r.calls.filter((c) => c.name === `${P}getAccessibleAtlassianResources`).length === 1, "cloudId: resolved once per call through getAccessibleAtlassianResources");
    assertEqual(r.calls[1]!.args.cloudId, "right", "cloudId: the fallback matches the site url to the #+LINK: jira base URL");
    const none = await runTool(loaded, "jira_clone", { keys: ["SAND-1"] }, dir, {
      [`${P}getAccessibleAtlassianResources`]: () => ({ resources: [{ cloudId: "wrong", url: "https://other.atlassian.net" }] }),
    });
    check(none.error !== null && none.error.includes(BASE), "cloudId: no site with the base URL throws");

    const noLink = makeProject({ link: false });
    cleanup.push(noLink);
    const dedupe = await runTool(loaded, "jira_clone", { keys: ["SAND-1"] }, noLink, {
      [`${P}getAccessibleAtlassianResources`]: () => ({ resources: [{ cloudId: "only", url: "a" }, { cloudId: "only", url: "a" }] }),
      [`${P}getJiraIssue`]: (a) => issueJson(a.issueIdOrKey),
    });
    check(dedupe.error === null && dedupe.calls[1]!.args.cloudId === "only", "cloudId: without a base URL a site listed twice resolves to its single id");
    const ambiguous = await runTool(loaded, "jira_clone", { keys: ["SAND-1"] }, noLink, {
      [`${P}getAccessibleAtlassianResources`]: () => ({ resources: [{ cloudId: "a", url: "a" }, { cloudId: "b", url: "b" }] }),
    });
    check(ambiguous.error !== null && ambiguous.error.includes("#+JIRA_CLOUDID"), "cloudId: without a base URL several sites throw and ask for #+JIRA_CLOUDID");
    const v1Shape = await runTool(loaded, "jira_clone", { keys: ["SAND-1"] }, noLink, {
      [`${P}getAccessibleAtlassianResources`]: () => [{ id: "only", url: "a" }],
    });
    check(v1Shape.error !== null && v1Shape.error.includes("no resources"), "cloudId: a site list without resources throws instead of resolving an undefined id");

    const withId = makeProject({ cloudId: "cloud-1" });
    cleanup.push(withId);
    const text = JSON.stringify({ data: issueJson("SAND-3") });
    const plain = await runTool(loaded, "jira_clone", { keys: ["SAND-3"] }, withId, {
      [`${P}getJiraIssue`]: () => ({ toolCall: { id: "t" }, isError: false, result: { content: [{ type: "text", text }] } }),
    });
    check(plain.error === null && plain.result.structuredContent[0].status === "inserted" && plain.calls.length === 1, "envelope: parses the content text when structuredContent is absent, with no site lookup when #+JIRA_CLOUDID is set");
    const bare = await runTool(loaded, "jira_clone", { keys: ["SAND-4"] }, withId, {
      [`${P}getJiraIssue`]: () => ({ toolCall: { id: "t" }, isError: false, result: { content: [{ type: "text", text: JSON.stringify(issueJson("SAND-4")) }] } }),
    });
    check(bare.error === null && bare.result.structuredContent[0].status === "inserted", "envelope: a payload without the v2 data wrapper is used as it is");
  }

  // ── Write tools: no project restriction of their own ────────────────
  {
    const dir = makeProject({ cloudId: "cloud-1" });
    cleanup.push(dir);
    const loaded = load();
    const r = await runTool(loaded, "jira_transition", { keys: ["MBFW-1"], status: "DONE" }, dir, {
      [`${P}executeRead`]: () => ({ transitions: [{ id: "5", name: "Done" }] }),
      [`${P}transitionJiraIssue`]: () => ({}),
    });
    assertEqual(r.result.structuredContent, [{ key: "MBFW-1", ok: true, transition: "Done" }], "jira_transition: a key outside SAND reaches the server; the confirmation hook guards the write");
    const bad = await runTool(loaded, "jira_transition", { keys: ["bogus"], status: "DONE" }, dir, {});
    check(bad.error !== null && bad.calls.length === 0, "jira_transition: an invalid key throws before any MCP call");
  }

  // ── jira_transition ─────────────────────────────────────────────────
  {
    const dir = makeProject({ cloudId: "cloud-1" });
    cleanup.push(dir);
    const loaded = load();
    const transitionsByKey: Record<string, unknown[]> = {
      "SAND-1": [{ id: "11", name: "To Do", leak: 1 }, { id: "21", name: "In Progress", leak: 1 }],
      "SAND-2": [{ id: "31", name: "Backlog" }],
    };
    const r = await runTool(loaded, "jira_transition", { keys: ["SAND-1", "SAND-2"], status: "STARTED" }, dir, {
      [`${P}executeRead`]: (a) => ({ transitions: transitionsByKey[a.inputs.issueIdOrKey] }),
      [`${P}transitionJiraIssue`]: () => ({}),
    });
    assertEqual(r.result.structuredContent, [
      { key: "SAND-1", ok: true, transition: "In Progress" },
      { key: "SAND-2", choices: [{ id: "31", name: "Backlog" }] },
    ], "jira_transition: matches in TypeScript; a key with no match returns its choices only");
    assertEqual(r.calls[0], { name: `${P}executeRead`, args: { name: "listJiraIssueTransitions", cloudId: "cloud-1", inputs: { issueIdOrKey: "SAND-1" } } }, "jira_transition: lists transitions through executeRead with cloudId outside inputs");
    const performed = r.calls.filter((c) => c.name === `${P}transitionJiraIssue`);
    assertEqual(performed.map((c) => c.args), [{ cloudId: "cloud-1", issueIdOrKey: "SAND-1", transitionId: "21" }], "jira_transition: performs the matched transition and nothing for the unmatched key");
    const done = await runTool(loaded, "jira_transition", { keys: ["SAND-1"], status: "DONE" }, dir, {
      [`${P}executeRead`]: () => ({ transitions: [{ id: "41", name: "Closed" }, { id: "42", name: "Done" }] }),
      [`${P}transitionJiraIssue`]: () => ({}),
    });
    assertEqual(done.result.structuredContent, [{ key: "SAND-1", ok: true, transition: "Done" }], "jira_transition: DONE tries Done before Closed");
    const failing = await runTool(loaded, "jira_transition", { keys: ["SAND-1"], status: "DONE" }, dir, {
      [`${P}executeRead`]: () => errOutcome("Issue does not exist"),
    });
    check(failing.result.structuredContent[0].ok === false && failing.result.structuredContent[0].error.includes("Issue does not exist"), "jira_transition: a failing lookup is reported on its key");
  }

  // ── jira_create ─────────────────────────────────────────────────────
  {
    const dir = makeProject({ cloudId: "cloud-1" });
    cleanup.push(dir);
    const loaded = load();
    const task = addTask(dir, "Promote me");
    const metaHandlers: Handlers = {
      [`${P}executeRead`]: () => ({ issueTypes: [{ name: "Task" }, { name: "Story" }] }),
      [`${P}createJiraIssue`]: () => ({ key: "SAND-99", id: "1", self: "https://leak" }),
    };
    const r = await runTool(loaded, "jira_create", { taskId: task, project: "SAND", type: "Story" }, dir, metaHandlers);
    check(r.error === null, "jira_create: succeeds");
    assertEqual(r.calls.map((c) => c.name), [`${P}executeRead`, `${P}createJiraIssue`], "jira_create: checks the issue type, then creates");
    assertEqual(r.calls[0]!.args, { name: "listJiraProjectIssueTypesMetadata", cloudId: "cloud-1", inputs: { projectIdOrKey: "SAND" } }, "jira_create: type check through executeRead with cloudId outside inputs");
    assertEqual(r.calls[1]!.args, { cloudId: "cloud-1", projectKey: "SAND", issueType: "Story", summary: "Promote me", description: "Body of Promote me", contentFormat: "markdown" }, "jira_create: summary and description come from the task heading and body read through ot");
    assertEqual(r.result.structuredContent, { key: "SAND-99", url: `${BASE}/browse/SAND-99` }, "jira_create: returns {key, url} only");
    check(readFileSync(join(dir, "TASKS.org"), "utf-8").includes(":LINKED_ISSUES: [[jira:SAND-99]]"), "jira_create: writes [[jira:KEY]] to :LINKED_ISSUES: with ot issue add");

    const badType = await runTool(loaded, "jira_create", { taskId: task, project: "SAND", type: "Epic" }, dir, metaHandlers);
    check(badType.error !== null && badType.error.includes("Task, Story") && !badType.calls.some((c) => c.name === `${P}createJiraIssue`), "jira_create: a missing issue type throws with the available types and creates nothing");
    const noKey = await runTool(loaded, "jira_create", { taskId: task, project: "SAND" }, dir, { ...metaHandlers, [`${P}createJiraIssue`]: () => ({ id: "1" }) });
    check(noKey.error !== null && noKey.error.includes("no key"), "jira_create: a create result without a key throws");
    const noTask = await runTool(loaded, "jira_create", { taskId: "00000000-0000-4000-8000-000000000000", project: "SAND" }, dir, metaHandlers);
    check(noTask.error !== null && noTask.calls.length === 0, "jira_create: an unknown task throws before any MCP call");

    const orphan = addTask(dir, "Orphan on link failure");
    const linkFail = await runTool(loaded, "jira_create", { taskId: orphan, project: "SAND" }, dir, {
      ...metaHandlers,
      [`${P}createJiraIssue`]: () => {
        // Remove the task between create and link so `ot issue add` fails.
        writeFileSync(join(dir, "TASKS.org"), readFileSync(join(dir, "TASKS.org"), "utf-8").replace(/\*\* TODO Orphan on link failure[\s\S]*?Body of Orphan on link failure\n/, ""));
        return { key: "SAND-100" };
      },
    });
    check(linkFail.error !== null && linkFail.error.includes("Created SAND-100") && linkFail.error.includes("[[jira:SAND-100]]"), "jira_create: a link failure after create names the new key and the manual fix");
  }

  // ── Command handlers ────────────────────────────────────────────────
  {
    const dir = makeProject({ cloudId: "cloud-1" });
    cleanup.push(dir);
    const id = addTask(dir, "Selected task", "[[jira:SAND-5]]", `[[${BASE}/browse/SAND-6][six]]`, "[[https://github.com/a/b/issues/4][gh]]");
    ot(dir, "select", id);

    const loaded = load();
    const expect = async (args: string, trigger: string, label: string) => {
      loaded.sent.length = 0;
      await loaded.run(args, dir);
      const s = loaded.sent[0];
      check(
        loaded.sent.length === 1 &&
          s!.m.customType === "jira" &&
          s!.m.display === false &&
          s!.m.content === trigger &&
          s!.o.triggerTurn === true,
        `/jira ${label}: one hidden trigger message with triggerTurn`,
      );
    };
    await expect("clone 77", buildCloneTrigger(["SAND-77"]), "clone resolves a bare number against #+JIRA_PROJECT");
    await expect("clone SAND-1 SAND-2", buildCloneTrigger(["SAND-1", "SAND-2"]), "clone");
    await expect("create --type Story", buildCreateTrigger(id, "SAND", "Story"), "create uses #+JIRA_PROJECT and the selected task id");
    check(loaded.userSent.length === 0, "/jira commands never send a user message");
    check(loaded.sent.every((s) => !s.m.content.includes("TASKS.org")), "/jira triggers name no task file");

    loaded.sent.length = 0;
    await loaded.run("clone bogus", dir);
    check(loaded.sent.length === 0 && loaded.notes.some((n) => n.level === "error"), "/jira clone: an invalid key notifies and sends nothing");
    for (const removed of ["get SAND-1", "claim", "comment hi"]) {
      loaded.notes.length = 0;
      await loaded.run(removed, dir);
      check(loaded.sent.length === 0 && loaded.notes.some((n) => n.msg.startsWith("Unknown subcommand") && n.msg.includes("org-jira")), `/jira ${removed.split(" ")[0]}: removed; notifies and points at the org-jira skill`);
    }

    const disconnected = load(false);
    await disconnected.run("clone SAND-1", dir);
    await disconnected.run("create", dir);
    check(disconnected.sent.length === 0 && disconnected.notes.every((n) => n.msg.includes("/mcp login atlassian")), "/jira: a disconnected MCP sends nothing and says /mcp login atlassian");

    const bare = makeProject({ cloudId: "cloud-1" });
    cleanup.push(bare);
    const none = load();
    await none.run("create", bare);
    check(none.sent.length === 0 && none.notes.some((n) => n.msg.includes("No selected task")), "/jira create: no selection sends nothing");
    const noKeys = addTask(bare, "No jira links", "[[https://github.com/a/b/issues/4][gh]]");
    ot(bare, "select", noKeys);
    const noProject = makeProject({ project: false });
    cleanup.push(noProject);
    const selectedNoProject = addTask(noProject, "No project");
    ot(noProject, "select", selectedNoProject);
    const refusing = load();
    await refusing.run("create", noProject);
    check(refusing.sent.length === 0 && refusing.notes.some((n) => n.msg.includes("#+JIRA_PROJECT")), "/jira create: no project argument and no #+JIRA_PROJECT sends nothing and says how to set one");
    await refusing.run("create MBFW", noProject);
    check(refusing.sent.length === 1 && refusing.sent[0]!.m.content === buildCreateTrigger(selectedNoProject, "MBFW", "Task"), "/jira create: a PROJECT argument is passed through");
    await none.run("create", bare);
    check(none.sent.length === 1 && none.sent[0]!.m.content === buildCreateTrigger(noKeys, "SAND", "Task"), "/jira create: needs no Jira link on the selected task");

    // ── Auto-transition ───────────────────────────────────────────────
    const originalCwd = process.cwd();
    const originalAgentDir = process.env.PI_CODING_AGENT_DIR;
    const agentDir = mkdtempSync(join(tmpdir(), "jira-agent-"));
    cleanup.push(agentDir);
    try {
      writeFileSync(join(agentDir, "jira-ext.json"), JSON.stringify({ autoTransition: true }));
      process.env.PI_CODING_AGENT_DIR = agentDir;
      process.chdir(dir);
      const auto = load();
      const fire = (taskId: string | null, status: string) =>
        auto.events.get("tasks:status-changed")!({ id: taskId, status, prevStatus: "TODO", summary: "S", closed: status === "DONE" });
      await fire(id, "STARTED");
      check(
        auto.sent.length === 1 &&
          auto.sent[0]!.m.content === buildTransitionTrigger(["SAND-5", "SAND-6"], "STARTED") &&
          auto.sent[0]!.m.display === false &&
          auto.sent[0]!.o.triggerTurn === true &&
          auto.sent[0]!.o.deliverAs === "followUp",
        "auto-transition: STARTED sends one hidden follow-up trigger with the resolved keys",
      );
      await fire(id, "DONE");
      check(auto.sent.length === 2 && auto.sent[1]!.m.content === buildTransitionTrigger(["SAND-5", "SAND-6"], "DONE"), "auto-transition: DONE sends the DONE trigger");
      await fire(noKeys, "STARTED");
      await fire(id, "TODO");
      await fire("00000000-0000-4000-8000-000000000000", "STARTED");
      check(auto.sent.length === 2, "auto-transition: no Jira key, an unmirrored status or an unknown task sends nothing");
      check(auto.userSent.length === 0, "auto-transition: never sends a user message");
    } finally {
      process.chdir(originalCwd);
      if (originalAgentDir === undefined) delete process.env.PI_CODING_AGENT_DIR;
      else process.env.PI_CODING_AGENT_DIR = originalAgentDir;
    }
  }
}

main()
  .catch((e) => {
    failed++;
    console.log(`not ok - unexpected error: ${e instanceof Error ? e.stack : e}`);
  })
  .finally(() => {
    for (const d of cleanup) rmSync(d, { recursive: true, force: true });
    console.log(`\n# ${passed} passed, ${failed} failed`);
    process.exit(failed === 0 ? 0 : 1);
  });
