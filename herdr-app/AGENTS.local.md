# Local setup

This folder is managed from the dotagents repository (`~/dotfiles/agents/herdr-app/`). Home Manager links these leaves into it; edit the repository copies, not the links:

- `layouts/herdr-orch.json` :: the working layout. It is generated from the shipped `main` layout by `scripts/herdr-app-layout.bb` in that repository. Do not edit it by hand, and do not clone `main` to change it: change the script and regenerate.
- `mods/org-tasks` :: two blocks: the task widget at the foot of the work column, compact or expanded to the task list or the kanban board, and the board's button at the right of the tab row (layout prop `part` set to `button`). On Linux with client-drawn window buttons, the button is to the right of Close; this is accepted, because the alternative is a fork of `sheet-tabs`. The mod runs `~/.agents/skills/org-tasks/scripts/ot`. Its `main.js` is generated from `herdr-app/src`; see the README section 'Sources of the org-tasks mod'.
- `mods/herdr-orch` :: subscription quota at the foot of the sidebar, with a popup. It runs `~/.agents/skills/herdr-orch/scripts/oh usage`.
- `mods/system` :: CPU, RAM and GPU load at the foot of the sidebar.
- `mods/emacs-magit`, `mods/emacs-plan` :: overlays that open a Magit or plan Emacs tab.
- `keys.json`, `settings.json`, `AGENTS.local.md` :: tracked; app writes to them show as repository diffs.

Rules for this setup:

- Keep `"place": "none"` in each local `mod.json`. Another value makes the app dock a second copy into the layout and rewrite the tracked layout file.
- The `oh.*` terminal labels (`oh.label`, `oh.process`) belong to the `oh` CLI of the herdr-orch skill. Do not write them.
- The app does not reload a linked file when its target changes. After an edit, run `herdr-app do layout.switch '{"name":"herdr-orch"}'` for the layout, or `touch -h` the mod link for a mod.
- Details: `~/dotfiles/agents/herdr-app/README.md`.
