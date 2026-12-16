# dotagents

Agent skills, Pi extensions and Herdr plugins for agent-assisted development, usable from several coding harnesses. The two main parts are:

- **herdr-orch** :: harness-agnostic subagent orchestration in [Herdr](https://github.com/ogulcancelik/herdr). You define personas (scout, reviewer, worker, ...) and reusable prompt traits once, and the `oh` CLI spawns, collects, validates and closes subagents, with parallel workers in separate git worktrees. See [skills/herdr-orch/README.org](skills/herdr-orch/README.org).
- **org-tasks and org-plan** :: task memory and planning in plain Org files. `org-tasks` keeps tasks in `TASKS.org` and gives the `ot` CLI and task-browser TUI; `org-plan` links each task to a change-record in `design/log/`. See [skills/org-tasks/SKILL.md](skills/org-tasks/SKILL.md) and [skills/org-plan/SKILL.md](skills/org-plan/SKILL.md).

Companions to these two parts:

| Part | What it adds |
|---|---|
| [org-jira](skills/org-jira/SKILL.md) skill, [jira](pi/extensions/jira/README.md) extension | Jira issues linked to org tasks, through the Atlassian MCP server |
| [org-execute](skills/org-execute/SKILL.md) skill | Delivery of an accepted plan by herdr-orch workers, with review gates |
| [session-recall](skills/session-recall/SKILL.md), [retro](skills/retro/SKILL.md), [self-improvement](skills/self-improvement/SKILL.md) skills | Search of past Pi sessions, retrospectives, and routing of agent friction to task memory |
| [tasks](pi/extensions/tasks/README.md), [herdr-orch](pi/extensions/herdr-orch/README.md), [emacsclient](pi/extensions/emacsclient/README.md) Pi extensions | Task overlay, `oh` tools in Pi, and Emacs buffer access |
| [org-tasks](herdr/plugins/org-tasks/README.md) and [herdr-orch](herdr/plugins/herdr-orch/README.md) Herdr plugins | Task TUI in a tab split; quota display and agent tree |
| [herdr-app/](herdr-app/README.md) | Personal Herdr desktop app layout and mods |
| [emacs/](emacs/README.org) | Emacs commands for `TASKS.org` and Herdr tabs |

The repository also holds general skills (listed in [skills/README.org](skills/README.org)), other Pi extensions, prompts, and the owner's Pi settings.

## Installation

### Skills only

Each directory under `skills/` is an [Agent Skill](https://agentskills.io). Install with any compatible loader:

```bash
npx skills add cormacc/dotagents --list
npx skills add cormacc/dotagents --skill org-tasks --agent claude-code
```

`ot` needs [Babashka](https://babashka.org). To put it on `PATH`:

```bash
bbin install io.github.cormacc/dotagents --as ot --latest-sha
```

### Pi package

The root `package.json` is the `@cormacc/agent-org-memory` Pi package. Its `pi` manifest ships the main skills and companion skills listed above, and the `tasks`, `jira`, `emacsclient` and `herdr-orch` extensions.

```bash
pi install git:github.com/cormacc/dotagents
pi install /absolute/path/to/dotagents
```

The package does not install `ot` on `PATH`, prompts, `pi/skills/`, Pi settings or other extensions. The npm name is reserved, not published. An unpinned git install advances on `pi update --extensions`; a pinned ref stays until you change it.

The `herdr-orch` extension runs `$HERDR_ORCH_BIN` if set, else `~/.agents/skills/herdr-orch/scripts/oh` if it exists, else the `oh` in the package.

### Editable submodule (owner setup)

The owner's dotfiles keep this repository at `~/dotfiles/agents`. Its `agents.nix` Home Manager module links the tree into place with out-of-store symlinks, so edits take effect after Pi `/reload`:

- `skills/` to `~/.agents/skills` and `~/.claude/skills`; `subagents/` and `traits/` to `~/.agents/`.
- `home/AGENTS.md`, `prompts/`, `pi/extensions/`, `pi/skills/`, `pi/settings.json`, `pi/mcp.json` and `pi/models.json` to `~/.pi/agent/`. `home/CLAUDE.md` to `~/.claude/CLAUDE.md`.
- `skills/org-tasks/scripts/ot` to `~/.local/bin/ot`.
- `herdr/config.toml`, the Herdr plugins and the `herdr-app/` personal files to their Herdr locations.

The root `AGENTS.md` is this repository's project file and is not linked. Activation also registers the Herdr plugins, installs the npm dependencies of the `chromium`, `pi-clojure` and `dataspex` extensions, and runs `./install-git-filter.sh`.

Herdr personas resolve project (`<git-root>/.agents/subagents/`), then home (`~/.agents/subagents/`), then packaged (`skills/herdr-orch/subagents/`). [skills/herdr-orch/scripts/docs/contract.md#Model resolution](skills/herdr-orch/scripts/docs/contract.md#model-resolution) gives the model weights and `config.edn` merge rules.

#### The pi-settings clean filter

Pi writes runtime keys into the tracked `pi/settings.json`. A clone-local git clean filter removes `lastChangelogVersion`, `extensionChangelogVersions`, `deviceId` and `radiusIntroShown` when you stage the file. `defaultProvider` and `defaultModel` stay tracked; Pi saves them only on Ctrl+S in `/model`.

Run `./install-git-filter.sh` once in each clone (Home Manager activation does this). It needs `jq`. `git stash`, `git reset --hard` and `git checkout -- pi/settings.json` restore the committed copy, without the removed keys.

## Additional skill roots

Keep skills from another source, such as an organisation's process repository, in that source, and link the whole skills directory:

- **Global** :: `pi/settings.json` adds `~/.agents/skill-roots` as a Pi skill root. Make each child a symlink to an external skills directory, created by the host configuration that owns the source. Do not put the link in `~/.agents/skills`, which is this repository's working tree. A host without `~/.agents/skill-roots` shows a Pi startup warning.
- **Project submodule** :: Pi does not find a submodule's `.agents/skills`. Commit a relative symlink in the parent: `ln -s ../../<submodule-path>/.agents/skills .agents/skills/<submodule-name>`.

Pi discovery recurses until it finds `SKILL.md`, follows directory symlinks, and silently skips dot-entries, ignored entries and broken links. Claude Code reads only one level below `~/.claude/skills/` and `<project>/.claude/skills/`, so neither method reaches it.

## Requirements

- Node.js >= 22.19.0 and Pi, for the Pi extensions.
- Babashka (`bb`), for `ot`, `oh` and the repository scripts.
- Herdr, for herdr-orch.
- Emacs with a server, for the Emacs tools and task edit actions.
- The Atlassian MCP server in `pi/mcp.json` (`pi mcp login atlassian`), for Jira.

## Development

```bash
npm run check
```

[scripts/check.sh](scripts/check.sh) installs the locked npm dependencies, runs `bb test` (Clojure suites, Pi adapter suites and script tests, in an isolated temporary root), runs each `pi/extensions/*/test.sh`, checks section links, and validates skill frontmatter. It needs Node, `bb`, Python 3 with venv, Emacs, Pi and network access. [scripts/README.md](scripts/README.md) describes each script.

Check task memory after a change with `ot doctor --format json`.

For a release, keep the `package.json` version and an annotated git tag aligned. Do not push tags or submodule updates implicitly.
