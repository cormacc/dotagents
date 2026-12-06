# Jira Extension

Jira workflows backed by the [Atlassian
MCP](https://developer.atlassian.com/) server. Owns slash commands, deferred
`jira_*` tools (callable from `codemode`), and Jira-specific authoring conventions; stays composable on top
of the generic `tasks` extension's tracker-agnostic linkage features
(`:LINKED_ISSUES:` drawer property + org-native `#+LINK:` declarations).

This extension is an optional accelerator. The harness-independent protocol
(Atlassian MCP server plus `ot`, no pi) lives in `skills/org-jira/SKILL.md`; the
skill describes what the `/jira` commands do when this extension is not loaded.

## Status

Workflows implemented: status, clone and create, plus auto-transition and a confirmation hook for every Atlassian write. Summaries, claims, comments and other reads and writes are direct Atlassian MCP calls that the `org-jira` skill describes; this extension has no tool or command for them. Optional `autoTransition` on live local status-change events is
implemented as an event listener on `tasks:status-changed`; off by default,
opt in via `<configured agent directory>/jira-ext.json` (default:
`~/.pi/agent/jira-ext.json`). Durable task LOGBOOK
history is audit evidence and is not replayed as a queue of Jira
transitions. The shared-event listener is released on `session_shutdown`, so
reloads and session replacement cannot multiply a single status transition.

Task selection, cloning and task reads use `ot` and remain available without Pi's visual task UI. Select a task with `ot select <id>`. Auto-transition consumes only the optional legacy overlay's status cycles; CLI, external-file and Herdr changes do not emit that event. Loading the non-visual `tasks/agent.ts` integration does not add another listener or status-event source. See [../tasks/README.md#Loading and coexistence](../tasks/README.md#loading-and-coexistence).

## Commands

| Command                                | Status      | Description                                            |
| -------------------------------------- | ----------- | ------------------------------------------------------ |
| `/jira`                                | Implemented | Print Atlassian MCP connection status.                 |
| `/jira status`                         | Implemented | Alias for `/jira`.                                     |
| `/jira clone KEY [KEY...]`             | Implemented | Pull issue(s) from Jira → create local task(s) through the `jira_clone` tool. |
| `/jira create [PROJECT] [--type Type]` | Implemented | Promote the selected task to a new Jira issue.         |
| auto-transition (no command)           | Implemented | Reflect live local status changes on linked Jira issues. Off by default. |
| write confirmation (no command)        | Implemented | Ask the user to confirm each Atlassian write. Always on. |

## Tools

Three tools are registered with `exposure: "deferred"` in the `jira` namespace.
They are callable from a `codemode` script, are never declared to the model on
their own (none is in `pi.getActiveTools()`), and are not listed in the
`codemode` description, so they cost nothing per request. `codemode` exposure
would list them there on every request. A script addresses a
tool by its name: `tools.jira_clone({...})`, and can find them with
`searchTools("jira")` or `ALL_TOOLS`. The namespace does not nest the `tools`
object (verified in `pi-codemode`'s `toCodemodeIdentifier` and sandbox prelude).

Each tool calls `mcp__atlassian__*` through `ctx.executeTool()` and returns only
the fields or text its flow needs, so no raw `CallToolResult` reaches the model.
A nested call that resolves with `isError: true` throws with the Jira message and
a `/mcp login atlassian` hint (`jira_transition` reports it on its key).

| Tool              | Input                              | Returns |
| ----------------- | ---------------------------------- | ------- |
| `jira_clone`      | `keys`, `file?`, `section?`, `allowCreateSection?` | `[{key, status, ...}]` with `status` of `inserted`, `duplicate`, `section_not_found` or `error`. The write goes through `insertTaskIntoFile()` (`ot create`); the issue body, summary and labels never enter model context. |
| `jira_create`     | `taskId`, `project`, `type?`       | `{key, url}`; reads the task heading and body through `ot show`, checks the type with `listJiraProjectIssueTypesMetadata` through `executeRead`, creates, then runs `ot issue add`. |
| `jira_transition` | `keys`, `status` (`STARTED`/`DONE`) | `[{key, ok, transition}]`, or `{key, choices: [{id, name}]}` when no transition name matches (nothing is done for that key). Lists transitions with `listJiraIssueTransitions` through `executeRead`. |

`listJiraIssueTransitions` and `listJiraProjectIssueTypesMetadata` are deferred operations in Atlassian MCP v2, so the tools call `executeRead` with `{name, cloudId, inputs}`. That shape is from Atlassian's skill tool reference and a third-party report, and is not yet checked against our site.

`jira_transition`
`jira_transition` matches names case-insensitively in order: `Start Progress`, `In Progress` for
`STARTED`; `Done`, `Closed`, `Resolved` for `DONE`.

### Write confirmation

A `tool_call` hook asks the user to confirm every Atlassian write before it runs: `createJiraIssue`, `editJiraIssue`, `transitionJiraIssue`, `addOrEditJiraIssueComment`, `createConfluenceContent`, `updateConfluenceContent`, `addTeamworkGraphContext`, `executeWrite` and `executeDestructive` (`ATLASSIAN_WRITE_TOOLS` in `utils.ts`). Pi sends nested calls through `tool_call` too, so the hook covers a direct model call, a `codemode` script and the writes inside `jira_create` and `jira_transition`. The dialog shows the tool, the deferred operation name for the `execute*` runners, and the arguments without `cloudId`, capped at 600 characters. A declined write is blocked with a reason. Without a UI (`ctx.hasUI` false: print or JSON mode) nobody can consent, so the hook blocks the write. A Herdr child agent runs pi with a UI in its own pane, so its write waits there until someone confirms it in that pane. The guard sits on the MCP tools, not in the `jira_*` tools, because most writes are direct MCP calls from `codemode`.

### Hidden one-line triggers

A slash-command handler cannot call tools (`executeTool` exists only on the
tool `execute()` context), so each flow sends the model one hidden line with
`pi.sendMessage({customType: "jira", display: false, ...}, {triggerTurn: true})`.
The line names a single `codemode` call with literal arguments, for example:

```
Call `codemode` once with exactly this code, then state each key's status in one line: return await tools.jira_clone({"keys":["SAND-77"]});
```

`display: false` hides the message from the terminal only; pi still sends it to
the model, so a trigger carries no script, protocol steps or rendering rules.
The handlers resolve their inputs in TypeScript: `/jira clone` from the
arguments and `#+JIRA_PROJECT`; `/jira create` from the selected task through
`ot selected`; auto-transition from `ot show <id>` (Jira keys come from the
task's `:LINKED_ISSUES:`). The model reads no
task file. Auto-transition sends nothing for a task with no Jira key, and queues
its trigger as a follow-up when the event arrives mid-turn.

## Connection model

All Jira access goes through the `atlassian` server of pi's native MCP support.
To connect:

```
/mcp login atlassian
```

(or `pi mcp login atlassian` from a shell). The server entry lives in
`pi/mcp.json`, linked to `~/.pi/agent/mcp.json`, and points at Atlassian MCP v2 (`https://mcp.atlassian.com/v2/mcp`). v2 is a separate OAuth resource from v1, so log in again after the URL change. With the default
`codemode` exposure, the server's tools are not declared to the model; they
are registered as `mcp__atlassian__<tool>` and are callable only through
`ctx.executeTool()` or from a `codemode` script. `pi.getAllTools()` lists them,
and the extension uses the presence of any `mcp__atlassian__` tool as a
connection-status check without invoking it.

## Requirements exploration

Use the `jira_*` tools for the flows that touch local tasks. Requirements planning needs source bodies, not a compact summary's description preview. The [org-jira exploration reference](../../../skills/org-jira/references/atlassian-exploration.md) supplies a portable read-only procedure and optional native pi code-mode recipes for selected source reads, one-hop Teamwork Graph discovery, Rovo search and selected-object hydration. No new command or runtime tool is registered.

The recipes batch independent reads, filter results before they reach the model, preserve partial failures and expose omissions/warnings. The reference owns the call budget. Graph/search access is optional; missing permissions or Rovo credits must not block targeted source reads or existing Jira flows. Code mode is orchestration, not a transaction: earlier calls are not undone if a later step fails. Every write still passes the confirmation hook.

## Linkage to tasks

Jira keys live in the generic `:LINKED_ISSUES:` drawer property defined by the `tasks` extension (see `pi/extensions/tasks/README.md#linked-external-issues`). Jira keys are stored as typed org links, resolved by the org-native `#+LINK: jira` abbreviation.

```org
#+LINK: jira https://your-org.atlassian.net/browse/%s

* TODO Refactor stim driver
:PROPERTIES:
:CUSTOM_ID: 01234567-…
:LINKED_ISSUES: [[jira:MBFW-123]] [[jira:MBE-45]]
:END:
```

`tasks` renders these as cyan badges and opens them with `J`. Link templates and `#+JIRA_*` keywords are project-local trusted configuration; see the `org-jira` skill's trust-boundary section for details. This extension's auto-transition enumerates `:LINKED_ISSUES:`, filter to typed Jira links (`[[jira:KEY]]`) or raw org links whose target host matches the base URL derived from `#+LINK: jira`, and operate only on those. Tokens belonging to other trackers (GitHub, Linear, Confluence pages) are ignored, so a single task can carry multi-tracker references without confusing the Jira workflow.

## Configuration

One `tasks`-owned link abbreviation plus two optional Jira keywords live in the effective `TASKS.org` configuration stream (usually `TASKS.setup.org`):

```org
#+LINK: jira https://your-org.atlassian.net/browse/%s
#+JIRA_CLOUDID: 00000000-0000-4000-8000-000000000000
#+JIRA_PROJECT: MBFW
```

| Keyword            | Purpose                                                       |
| ------------------ | ------------------------------------------------------------- |
| `#+LINK: jira`     | Org-native URL template for `[[jira:KEY]]` badges, `J` browser-open, raw-URL filtering, and base URL derivation. |
| `#+JIRA_CLOUDID`   | Skip the `mcp__atlassian__getAccessibleAtlassianResources` round-trip on every call. |
| `#+JIRA_PROJECT`   | Default project for `/jira create`; disambiguates short keys for `/jira clone`. |

When `#+JIRA_CLOUDID` is absent, each tool calls
`mcp__atlassian__getAccessibleAtlassianResources` once and picks the resource whose
URL matches the base URL derived from `#+LINK: jira .../browse/%s` (or the only
site, when there is no base URL; the same site is listed once per scope set, so
ids are de-duplicated). Jira uses the same recursively expanded, declaration-ordered `#+SETUPFILE:` stream as tasks: for each setting, the first non-empty effective declaration wins. Put a checkout-local declaration before its `#+SETUPFILE:` line when it must override shared configuration.

## Skill

`skills/org-jira/SKILL.md` (extending `org-tasks`) documents the
authoring conventions and the harness-independent protocol. Load it when the user wants to
work with Jira-shaped tasks.

## Tests

```sh
./test.sh
```

Runs `jira.test.ts`: the pure helpers, the trigger shape of every flow, each
`jira_*` tool against a fake `ctx.executeTool` (arguments sent, filtered return,
`isError` throw, transition match and no-match), the write-confirmation hook,
plus the command handlers and the auto-transition listener against throwaway `ot` projects. No
test calls Jira. The `tasks:status-changed` listener's session-scoped cleanup is
covered by `pi/extensions/test/event-subscriptions.test.ts` (run from
`pi/extensions/test/test.sh`). Live smoke tests use `SAND` as their
sandbox project.

The runner also executes `exploration.test.ts`, which extracts the JavaScript blocks from the exploration reference and runs them against `exploration.fixtures.json`. Fixtures preserve the observed MCP response shapes with synthetic identifiers and content. The tests cover fulfilled error envelopes, partial failures, unsupported shapes, scope/size boundaries, visible truncation/cursors/warnings and a deliberately blocked write. They make no live Atlassian calls; native code-mode and live read-only trials are separate checks.

Test tooling: [../test/README.md](../test/README.md).

## Compatibility review

Last review: 2026-10-29, against pi 1.4.0.

- Babashka 1.13.228 runs `ot`. The review did not exercise the Atlassian MCP server.
- Checks: `test.sh`, type-check against the pi 1.4.0 declarations, and `pi --mode rpc` load with empty stderr and `/jira` registered.
