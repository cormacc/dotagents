# Closure-time refresh and prune

Before transitioning a top-level task to `DONE`, walk the record end-to-end with two questions: does each section still earn its place, and does it follow the density rules in [../SKILL.md#Voice and density](../SKILL.md#voice-and-density)?

Record closure is not itself a retro trigger, but it is the checkpoint to check for one: per [../../org-tasks/SKILL.md#Session closeout](../../org-tasks/SKILL.md#session-closeout), scan for the signals defined by `retro` -- including unscanned child `PROCESS` candidates from delegation -- persist the task and record first, then offer one separate retro when signals exist. Route approved durable agent-process findings through [`self-improvement`](../../self-improvement/SKILL.md); reference resulting TODOs in `** Follow-ups` only when they are relevant to the project change-record.

## Refresh

1. Refresh `* Summary` (format: [change-record-format.md#Section definitions](change-record-format.md#section-definitions)) so the effort line, `** Scope`, `** Shipped`, and `** Gotchas` reflect what actually landed. Compare `#+SPEC:` with actual `ADDED` / `MODIFIED` / `REMOVED` shipped bullets; include any discovered contract impact that was missed during planning.
2. Verify each item in `** Acceptance` (the consolidated ISC) and every anti-criterion. Run each `cmd:` evidence command against the final tree from the repository root; a non-zero exit fails its criterion. A criterion the work reversed rather than met is recorded as reversed, with its date and reason, not deleted -- a record that silently drops a bar reads as though it met one. Relaxing a criterion you authored after your own work failed it needs independent review before closure.
   If a `* Validation` section exists, refresh it to match what actually ran; drop it if it has decayed to just "the suites pass" (an implicit pre-merge requirement).
3. Ensure every `#+SPEC:` path was reviewed and updated when needed, or explain why the spec was relevant but unchanged -- update the impacted spec files themselves (not just the declaration) to reflect the change scope before marking `DONE`.
4. Ensure newly discovered follow-up work exists as TODO tasks rather than buried prose. Do not hand-delete a plan subtree to tidy closure: use `ot remove --dry-run <id>` then `--yes` only for an eligible non-top-level subtree after reviewing unchecked criteria and inbound blockers; protocol roots still close through lifecycle plus archive.
5. If Summary is missing, generate it from promoted Context, completed plan tasks, and Implementation notes before closing.

## Prune

1. Delete `* Context` unless it still carries durable rationale Summary does not subsume.
2. Delete `* User story` unless the "so that" clause is still load-bearing (rare -- most are subsumed by `** Shipped`).
3. Delete `* Behavior` unless the happy path or edge-case list preserves something Implementation/Summary do not subsume (also rare).
4. Condense `** Risks` -- promote accepted-risks-that-paid-off into `** Decisions` or `** Gotchas`; delete the residue.
5. Collapse the plan layer. `* Plan` is execution scaffolding: once every task is `DONE`, trim completed plan-task bodies to compact acceptance/audit value (`:LOGBOOK:` preserves timing; `* Implementation` captures outcomes). Keep the durable definition of done in `** Acceptance` (see [../SKILL.md#Two layers in one record](../SKILL.md#two-layers-in-one-record)).
6. Remove planning-flavoured Implementation subsections and condense useful content into outcomes, `** Gotchas`, or `** Decisions`.
7. Cut change narration. Closure should shrink a record, not grow it: if `** Shipped` or `* Implementation` gained prose describing the *process* of delivery, reduce it to the end state a future reader needs. Prefer deleting a bullet to condensing it -- for a single-audience project, anything reconstructible from the commit or diff is not worth a line.
8. Check that each Gotcha is a project-side surprise. Move library-level facts to the relevant skill/reference, or create follow-up work to do so. Then apply the durability test to each Gotcha: keep it only when a future implementer working from the current tree would still repeat the mistake. When a check, spec, comment or skill already states it, quote that artifact and delete the Gotcha. Prefer a check, then a contract document or comment, then a Gotcha. Route agent-process lessons to [../../self-improvement/SKILL.md#Cheapest fix](../../self-improvement/SKILL.md#cheapest-fix).

## Keep

Keep every `#+SESSION:` line. Pruning removes detail from the record, and these lines name where that detail remains.

`* Intent` itself is not pruned -- it stays as the durable record of what this work was *for*. If Intent and Summary's effort line both still apply, the record passes the closure bar.

Draft summaries on active records may be terse and are expected to evolve. Write or refresh the final summary at closure.
