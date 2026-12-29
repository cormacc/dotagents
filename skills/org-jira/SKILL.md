---
name: org-jira
description: "Read and update Jira from org-tasks: summarise, clone, create, claim, comment on or transition an issue or ticket, and use Jira or Confluence content as planning input. Use for Jira keys (PROJ-123), /jira commands, 'raise a ticket', epics, :LINKED_ISSUES:, #+LINK: jira, #+JIRA_* keywords, linked Confluence specifications, or Atlassian MCP connection problems."
---

# Jira integration for org-tasks

Extends [`org-tasks`](../org-tasks/SKILL.md) with Jira-specific authoring conventions and workflows. Use when a task references a Jira issue, or the user asks to summarise / clone / claim / comment on / transition / create a Jira issue, or wants to know the Atlassian MCP connection state.

This skill owns Jira *semantics*. It works in any harness that has the Atlassian MCP server and the `ot` CLI; pi, `codemode`, and the pi `jira` extension are optional (see [Pi: the `jira` extension](#pi-the-jira-extension-optional-accelerator)). The underlying file format (`:LINKED_ISSUES:` drawer, `#+LINK:` declarations, badge rendering, browser open) is owned by `org-tasks` and, in pi, the [`tasks` extension](../../pi/extensions/tasks/README.md#linked-external-issues); it is tracker-agnostic. Issue-key format, cloudId resolution rules, and the exact Jira-token filter live in [`references/protocol.md`](references/protocol.md).

## Atlassian MCP connection

All Jira read/write goes through the `atlassian` MCP server. This skill names its tools by the server's tool name, for example `getJiraIssue`. Each harness adds its own prefix or namespace: pi registers `mcp__atlassian__getJiraIssue`. Look up the exact name in your harness's tool list.

The server must be authenticated before any workflow. If a call fails with an authentication error, tell the user to reconnect rather than retrying. In pi the reconnect command is `/mcp login atlassian` (or `pi mcp login atlassian` from a shell); in other harnesses use that harness's MCP login.

Dispatch a tool call however your harness does it. Request only the fields a flow needs and keep the raw tool result out of your answer. Registered tools do not prove authorised access; distinguish authentication failures from permission or credit failures. In pi, MCP tools are not declared to the model; they are called from a `codemode` script (`tools.mcp__atlassian__getJiraIssue({...})`), so only what the script returns enters the context.

The server is Atlassian MCP v2 (`https://mcp.atlassian.com/v2/mcp`). Atlassian lists the tools on its supported-tools page (support.atlassian.com/atlassian-ai-gateway/docs/supported-tools/). Read argument schemas from the live tool declarations (in pi, `describeTool("mcp__atlassian__<tool>")`), not from memory: several v2 argument names differ from v1.

### Deferred operations

The server declares only its Primary tools, for example `getJiraIssue`, `searchJiraIssuesUsingJql`, `createJiraIssue`, `editJiraIssue`, `transitionJiraIssue`, `addOrEditJiraIssueComment`, `getConfluenceContent` and `searchConfluence`. Every other operation is deferred: find it with `discover` (a natural-language query returns the operation name, its runner and its inputs), then call that runner -- `executeRead`, `executeWrite` or `executeDestructive` -- with `{name, cloudId, inputs}`. Put `cloudId` at the top level, never inside `inputs`. Never guess an operation name. The workflows below use two deferred reads: `listJiraIssueTransitions` and `listJiraProjectIssueTypesMetadata`. Results are JSON text. The Jira and Confluence tools, `executeRead` and `getAccessibleAtlassianResources` wrap the payload in `{data}` (site list: `data.resources[].cloudId`); `search` returns `{results}` with no wrapper; the graph tools return `data.data`. Checked against this site on 2026-12-06.

## Workflows

In pi, use `jira_clone`, `jira_create` or `jira_transition` when it exists; see [#Pi: the `jira` extension (optional accelerator)](#pi-the-jira-extension-optional-accelerator).

Every workflow below needs only the Atlassian MCP server and `ot`. Two shared steps are defined once in [`references/protocol.md`](references/protocol.md):

- **cloudId**: `#+JIRA_CLOUDID`, else the `url` match from `getAccessibleAtlassianResources`.
- **Jira keys of a task**: run `ot issue list <id> --format json` (or take `linkedIssues` from `ot show <id> --format json`) and apply the Jira-token filter to each `rawToken`. The selected task is `ot selected --format json`; a `null` `selected` means refuse and ask the user to select a task.

### Reference (read-only)

No MCP call needed. The user adds `[[jira:KEY]]` to `:LINKED_ISSUES:` and sets `#+LINK: jira <base>/browse/%s` once. `ot issue urls <id>` resolves the URLs; the `tasks` extension in pi renders badges and `J` opens them. Fully offline-safe.

### Planning / resume context

When [`org-plan`](../org-plan/SKILL.md) is drafting/refining a change-record -- or when an agent resumes a task with Jira-shaped `:LINKED_ISSUES:` -- fetch current Jira scope before relying on stale local prose. Keep fetched data ephemeral: distil only plan-relevant facts into the change-record per `org-plan`'s section contract (`* Summary` first, promote `* Context` only when the Jira rationale/scope exceeds the summary, use `* Open questions` for gaps).

For each Jira-shaped token:

1. Ensure the server is connected; if not, ask the user to reconnect and proceed without blocking the plan.
2. Resolve the cloudId.
3. Fetch the parent with `getJiraIssue` (summary, status, issue type, priority, assignee, full description, parent key, relevant issue links and update time). A compact summary is not a substitute for this planning read. Request markdown; preserve ADF when the server returns it.
4. Walk children only while they materially shape scope. Epics use `"parent" = KEY` (or legacy `"Epic Link" = KEY`). Tasks/Stories/Bugs use `parent = KEY`. Stop at done/out-of-scope branches or beyond two levels below the linked issue.
5. If connected context could resolve a scope question, use the [read-only exploration procedure](references/atlassian-exploration.md#portable-procedure) to discover related Jira requirements or Confluence specifications/decisions. Use natural-language Rovo `search` when the starting source is unknown; use JQL/CQL for precise filters. Graph discovery is optional, one hop and subject to the reference's call budget, not automatic on each resume. Read selected source bodies before relying on search previews or graph metadata. The same procedure applies when starting from a Jira-related Confluence page without a linked local task.
6. Distil the walk with source IDs/URLs. Name each linked parent and why it frames the work. Include in-scope children only when they affect the plan. Record blockers, partial failures, omitted candidates, unconsumed cursors, truncation and server warnings. Surface gaps in `* Open questions`. Do **not** mint Jira issues or graph relationships during this read-only walk. Jira keys are never org `:CUSTOM_ID:` values -- link Jira-derived local tasks via `:LINKED_ISSUES:`.

Re-fetch on later sessions rather than caching raw Jira JSON or ADF. Keep raw bodies out of pi's persistent `store()`; the exploration reference includes tested optional code-mode recipes that batch independent reads and reduce their results before returning them to the model.

### Status

1. Call `atlassianUserInfo`. A result means connected.
2. An authentication error or a missing `atlassian` tool means disconnected: say so and give the reconnect instruction above.

### Summarise an issue

Read-only: a compact per-key display. No file writes. There is no `/jira` command for it; the user asks in prose.

1. Validate each `KEY` against `^[A-Z][A-Z0-9_]+-\d+$`. A bare number gets `#+JIRA_PROJECT-` prepended; refuse it when the keyword is unset.
2. Resolve the cloudId.
3. Call `getJiraIssue` with `cloudId`, `issueIdOrKey`, `fields` set to `["summary","status","priority","issuetype","labels","description","parent","subtasks","assignee","reporter","updated","versions","fixVersions","components","issuelinks","comment"]`, `responseContentFormat: "markdown"` and `view: "full"`: the default `compact` view drops some requested fields. Do not request `*all` or expand custom fields. An empty description is omitted from `fields`. `versions` is the Affects versions field. The description can still come back as an ADF document (for example an empty one, `{"type":"doc","version":1,"content":[]}`); treat an empty one as no description.
4. Show one short block per key, never raw JSON: key, summary and status; priority, type and labels; components and versions; assignee, reporter and update date; parent; up to 5 subtasks and issue links with their totals; the comment count, never the comment bodies; the first description paragraph capped at 300 characters; and `<base>/browse/KEY` when the `#+LINK: jira` template is standard. Write `none` for an empty field so the reader can see the block is complete.

In pi, run the [Summarise issues recipe](references/atlassian-exploration.md#summarise-issues) in one `codemode` call: it does step 3 and the filtering in step 4, and returns one small object per key.

### Clone (`/jira clone <KEY>`)

Create a local task from a Jira issue. Never assemble the org heading or drawer by hand.

1. Validate each `KEY` as for Summarise.
2. Fetch the issue as in Summarise step 3, but with `fields` set to `["summary","priority","labels","description"]`; the clone needs no other field. Stop on any error.
3. Create the task with `ot`:
   ```
   ot create --section Improvements --linked-issue "[[jira:KEY]]" \
     --priority <Highest|High|Medium|Low|Lowest> --tag <label> ... --body="<description>" -- "<summary>"
   ```
   Keep this shape: Jira text can start with `-`, so pass the body as `--body=<text>` and put the summary last, after `--`. `ot create` indents description lines that would parse as Org headings (`* item`). Omit `--priority` when the issue has no priority or an unknown name. `--tag` takes `[A-Za-z0-9_]+` only: replace other characters in a label with `_` or skip the label. Use `--local` for local drafts or another `--section` when the user works elsewhere. `ot create` writes the drawer, `:CUSTOM_ID:`, `:CREATED:` and `:LINKED_ISSUES:`.
4. React to the `ot` result: success returns the new `id`, `file` and `line`; a `duplicate-linked-issue` error means the issue is already cloned (cite the existing task); `section-not-found` means ask whether to retry with `--allow-create-section` or correct the section; any other error, surface its message.
5. Summarise one bullet per key with the new heading and Jira URL.

### Claim

1. Find the Jira keys of the selected task (shared steps above). Refuse when none.
2. Resolve the cloudId and call `atlassianUserInfo` once for `account_id`.
3. For each key call `editJiraIssue` with `fields: {"assignee": {"accountId": "<account_id>"}}`.
4. Report one line per key: success or the returned error. A failing key must not stop the others.

### Comment

1. Find the Jira keys of the selected task. Refuse when none.
2. Resolve the cloudId.
3. For each key call `addOrEditJiraIssueComment` with `cloudId`, `issueIdOrKey` and `commentBody` (markdown by default). Omit `commentId`: with it, the call replaces an existing comment.
4. Report one line per key.

### Create (`/jira create [PROJECT] [--type Task|Story|Bug|Epic]`)

1. Project defaults to `#+JIRA_PROJECT`; refuse when neither the argument nor the keyword provides one. Type defaults to `Task`.
2. Read the selected task with `ot show <id> --format json`: `summary` becomes the issue summary and `description` the issue description.
3. Resolve the cloudId. Call `executeRead` with `{name: "listJiraProjectIssueTypesMetadata", cloudId, inputs: {projectIdOrKey}}` and stop, listing the available types, if the type is not among the returned `issueTypes[].name`.
4. Call `createJiraIssue` with `cloudId`, `projectKey`, `issueType`, `summary`, `description` and `contentFormat: "markdown"`. Stop if the result has no `key`.
5. Link the new issue back: `ot issue add <id> "[[jira:<key>]]"`. If this fails, report the new key and the manual fix; do not create the issue again.
6. Confirm with the new key and URL.

### Transition (auto, optional)

Reflect a local status change (`ot status <id> STARTED` or `DONE`) on every Jira-shaped token of that task:

1. Find the task's Jira keys. Do nothing when there are none.
2. Resolve the cloudId. For each key call `executeRead` with `{name: "listJiraIssueTransitions", cloudId, inputs: {issueIdOrKey}}`.
3. Match a transition by name, case-insensitive, in order (see `references/protocol.md` for the mapping): `STARTED` to `Start Progress`, `In Progress`; `DONE` to `Done`, `Closed`, `Resolved`.
4. Call `transitionJiraIssue` with `cloudId`, `issueIdOrKey` and `transitionId` for the match. If no name matches, show the available transitions as a chooser instead of guessing; do nothing for that key.
5. Report one line per key.

Run this only when the user asks for it or has enabled auto-transition. Never replay historical `:LOGBOOK:` entries as queued transitions.

## Pi: the `jira` extension (optional accelerator)

In pi with the [`jira` extension](../../pi/extensions/jira/README.md) loaded, the `/jira` commands do not run the manual protocol above. They call deferred `jira_*` tools (callable from `codemode`) that perform the same flows deterministically in TypeScript and return only the fields each flow needs. The manual protocol above is the fallback: use it in any other harness, or in pi when the extension is not loaded.

- The command handler resolves the keys in TypeScript (arguments and `#+JIRA_PROJECT`, or the selected task through `ot`) and sends the model one hidden line that names one `codemode` call, for example `return await tools.jira_clone({"keys":["SAND-77"]});`. Run that call exactly once and show the result; do nothing else and do not re-derive the steps.
- Tools: `jira_clone`, `jira_create`, `jira_transition`, for the flows that also read or write local tasks. They have `deferred` exposure: they are not in your tool list and not listed in the `codemode` description, but a `codemode` script calls them as `tools.<name>(args)`.
- For everything else -- summarise, claim, comment, search, Confluence -- call the Atlassian MCP tools directly from `codemode`, following the workflows above. For a compact summary, use the [Summarise issues recipe](references/atlassian-exploration.md#summarise-issues). Requirements planning uses the direct read path above and the [optional pi recipes](references/atlassian-exploration.md#pi-recipes). Code mode does not roll back earlier calls when a later call fails.
- Without a `/jira` trigger, when the user asks in prose to clone, create or transition: in pi, check for the tool in a `codemode` script with `ALL_TOOLS.some((t) => t.name === "jira_clone")`. If it exists, call it with the keys from the request instead of the manual protocol, then show the result. Use `describeTool("jira_<name>")` if you need the argument schema. If it does not exist, use the manual protocol.
- `jira_clone` returns `[{key, status, ...}]` with `status` `inserted`, `duplicate` (cite `existingId`), `section_not_found` (ask whether to retry with `allowCreateSection: true`) or `error` (surface `message`).
- `jira_transition` returns `{key, choices}` for a key whose transition names do not match, and performs nothing for it; list the choices to the user.
- The extension's `tool_call` hook asks the user to confirm each Atlassian write (see [Write confirmation](#write-confirmation)), including the writes that `jira_create` and `jira_transition` make. A declined or blocked write comes back as an error result: report it and do not retry.
- With `{"autoTransition": true}` in `<agent dir>/jira-ext.json`, a `tasks:status-changed` event to STARTED or DONE sends the `jira_transition` trigger for the task's Jira keys.

## Question-handling

Follow [../org-plan/SKILL.md#Executing from a change-record](../org-plan/SKILL.md#executing-from-a-change-record). Batch minor ambiguities into `* Open questions`. Raise design-affecting questions (extension API, data shape, cross-extension contract) immediately.

## Write confirmation

Every Atlassian write needs the user's consent: `createJiraIssue`, `editJiraIssue`, `transitionJiraIssue`, `addOrEditJiraIssueComment`, `createConfluenceContent`, `updateConfluenceContent`, `addGraphContext`, and any operation run through `executeWrite` or `executeDestructive`. In pi the `jira` extension enforces this with a `tool_call` hook, which also covers writes from `codemode` scripts. Without a UI (print or JSON mode) the hook blocks the write. A delegated Herdr child has a UI in its own pane, so its write waits there until someone confirms it in that pane. In another harness, ask the user before each write. Smoke-test a new write workflow against project `SAND` first.

## Offline / disconnected behaviour

Reference display (badges, `J`, `ot issue urls`) needs no server. A disconnected server must surface a clear notification ("Atlassian MCP not connected -- reconnect it; in pi run /mcp login atlassian") rather than failing silently. Graph/search failure must not block available targeted Jira/page reads or existing `jira_*` flows; report the capability, permission or credit limit using the [exploration failure guidance](references/atlassian-exploration.md#failures-and-trust) rather than treating every error as a lost login.
