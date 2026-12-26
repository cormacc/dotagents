# Org-tasks protocol reference

This is the field-level reference for the `TASKS.org` memory protocol. Agents should normally mutate durable state through `ot`; use this file when reviewing or repairing on-disk org by hand.

## Protocol files

`TASKS.org`, `TASKS.local.org`, `TASKS.archive.org`, `TASKS.setup.org`, and imported change-records are anchored at the project root. `ot` uses an explicit `--root`, else the nearest directory at or above the CWD that holds `TASKS.org`, else the CWD. To start separate task memory inside an existing project, pass `--root .`.

Repositories declare shared options in `TASKS.setup.org` and reference it from task files and change-records:

```org
#+TODO: TODO(t) STARTED(s!) WAITING(w@/!) | DONE(d!) CANCELLED(c!)
#+STARTUP: logdone logdrawer
#+LINK: proj file:../../%s
#+LINK: task file:../../TASKS.org::#%s
#+LINK: archive file:../../TASKS.archive.org::#%s
```

Setup links resolve from a change-record's own location (`design/log/`), since records pull this file in via `#+SETUPFILE: ../../TASKS.setup.org`. `TASKS.org` and `TASKS.archive.org` declare repo-root-relative overrides before setupfiles (first declaration wins). `plan` is referenced only from the task files, so it lives there, not in setup. `proj` is a generic repo-root path link (`./` from the task file, `../../` from a record):

```org
#+LINK: task file:TASKS.org::#%s
#+LINK: archive file:TASKS.archive.org::#%s
#+LINK: plan file:design/log/%s
#+LINK: proj file:%s
#+SETUPFILE: ./TASKS.local.org
#+SETUPFILE: ./TASKS.setup.org
```

Org's first-declared-wins setupfile semantics let gitignored keywords in `TASKS.local.org` override shared defaults while task headings in `TASKS.local.org` remain local drafts.

## Task headings

```org
** TODO [#A] Implement feature :area:
:PROPERTIES:
:CUSTOM_ID: 01234567-89ab-4def-8123-456789abcdef
:CREATED: [2026-04-25 Sat 09:00]
:END:
:LOGBOOK:
- Created [2026-04-25 Sat 09:00]
:END:
#+IMPORT: [[plan:2026-04-25-feature.org]]
Optional description text.
```

- States: `TODO`, `STARTED`, `WAITING`, `DONE`, `CANCELLED`.
- Priorities: `[#A]` critical, `[#B]` high, `[#C]` medium, `[#D]` low. `ot priority` is the canonical writer (explicit set, `--cycle forward|back` through unset→A→B→C→D→unset, `--clear`). Priority changes do not write LOGBOOK entries.
- Tags are semantic categories. There are no reserved operational tags.
- Sibling task subtrees are separated by one blank line for readability.
- `:CUSTOM_ID:` is a UUID v4 and required on every task/subtask. Use `ot create` or `ot uuid`. Never invent sequential/shared-prefix IDs.
- `:CREATED:` is set on creation. `ot backfill` adds it, with a created LOGBOOK entry, only to a task that also has no `:CUSTOM_ID:`; it does not change a task that already has an ID.
- `:STARTED:` caches the first STARTED transition; source of truth is the first matching LOGBOOK state entry.
- `CLOSED:` is the current close timestamp for `DONE`/`CANCELLED`, on its own line between heading and `:PROPERTIES:`. It is cleared on reopen and rewritten on the next close.
- `:LOGBOOK:` is append-only lifecycle history: one created entry plus one state entry per transition.
- `ot archive` writes `:ARCHIVED:`. `:ARCHIVE_OLPATH:` records the source level-1 section so `ot unarchive` can restore without guessing. It is stamped only for roots archived from shared `TASKS.org`, whose level-1 headings are real restore destinations; roots archived from a file-level `#+IMPORT:` record are left without it and need an explicit `--section` on restore. Unarchive removes both archive properties while preserving lifecycle state/history.
- `#+IMPORT:` links a change-record/imported task file. Canonical plan imports use `[[plan:file.org]]`. File links remain valid for non-plan imports.
- `design/specs/` is a conventional home for prose-only living contracts. There is no dedicated `spec` link type. Reference specs (and any repo file) from records with `proj` (`[[proj:design/specs/foo.org]]`), and list task-relevant specs with `#+SPEC:` values in the same bare `[[proj:PATH]]` link form (e.g. `[[proj:design/specs/foo.org]]`). For discovery to reach a `design/specs/` folder automatically, declare it in `TASKS.org` (`#+SPEC: [[proj:design/specs/]]`) or link its files from `design/SPEC.org` -- the discovery default root is the file `./design/SPEC.org`, not the folder.

## Blockers, handoff, and linked issues

`ot blocker`, `ot ready`, `ot handoff`, and `ot issue` are the canonical writers for these fields.

Blockers live in drawer properties:

```org
:BLOCKED-BY: task:01234567-89ab-4def-8123-456789abcdef
:BLOCKED-BY+: url:https://github.com/example/project/pull/123
:BLOCKED-BY+: human: waiting on Alice's review
```

Ready-task checks treat `task:<UUID>` blockers as resolved only when the referenced task is `DONE` or `CANCELLED`; all non-task blockers are opaque until removed. A bare full UUID is accepted as a legacy task-reference spelling and is preserved byte-for-byte when read or written; new blockers should use explicit `task:<UUID>`. Other bare text remains opaque.

`:HANDOFF:` is a short free-form next-session note. It is valid on top-level tasks and plan subtasks and is surfaced during resume.

`:LINKED_ISSUES:` is tracker-agnostic, whitespace-separated org-link tokens, usually typed links such as `[[jira:ABC-1]]` plus `#+LINK:` templates. Bare keys are not protocol syntax; tracker-specific semantics live in companion skills.

## Selection and local tasks

The active task is stored in gitignored `TASKS.local.org`:

```org
#+SELECTED: 01234567-89ab-4def-8123-456789abcdef
```

Absent file or empty value means no selection. `TASKS.local.org` may also contain task headings and imports that remain local until `ot publish` moves them to `TASKS.org`.

## Editing by hand

If a script rewrites line prefixes in a task subtree, exclude the `:PROPERTIES:` and `:LOGBOOK:` drawers. Their entries also begin with `- `, so a pattern such as `(?m)^- ` silently rewrites the logged state transitions. Run `ot doctor` after each repair.

## Line wrapping

Do not hard-wrap prose in generated or edited org task files. Each paragraph is one logical line. Editors should soft-wrap visually. Keep natural line breaks in code/quote/example blocks, tables, drawers, `#+KEYWORD:` lines, and one-list-item-per-line lists. When touching old hard-wrapped prose, unwrap only the paragraph you are already editing. A script that unwraps a whole file is in [../../doc-writing/SKILL.md#Line wrapping](../../doc-writing/SKILL.md#line-wrapping).

## Extension points and non-goals

Unknown `#+` keywords and drawer properties round-trip untouched. Protocol keywords used by change-record/spec coupling are the single `#+SPEC:` keyword (in `TASKS.org` it declares discovery roots; in records it lists task-relevant specs) and the `#+NO_SPEC: true` opt-out. `#+SPEC:` always carries its value as a bare `[[proj:PATH]]` link. A change-record may also carry repeated `#+SESSION: pi:<session-id> <host> [<start>]` keywords, one for each agent session that edited it; `ot record session` writes them and `ot doctor` checks their syntax only. The syntax is in [../../org-plan/references/change-record-format.md#Session keyword](../../org-plan/references/change-record-format.md#session-keyword). A session reference does not retain the transcript: the log stays on the host that ran the session. Third-party metadata should use an `UPPERCASE_NAMESPACE_` prefix.

The core protocol deliberately does not own vendor-specific workflow state, bidirectional external-tracker sync, transcript retention, human-readable aliases replacing UUIDs, or per-task attribution properties. Add those as companion layers when a project needs them.
