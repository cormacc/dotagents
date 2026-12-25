---
name: ext-dev
description: Develop/debug pi extensions. Use for creating or modifying extensions, or troubleshooting extension APIs, TUI, keybindings, themes, and custom editors.
---

# Pi Extension Development

## Workflow

1. **Read the documentation** before writing any code — do not guess APIs.
   Load the docs listed below with the `read` tool.
2. **Read the extension's source and README.** The user can also inject the source with the `/ext <name>` slash command, which an agent cannot run.
3. **Read relevant examples** from the examples directory. Read `README.md`
   there first, then inspect specific examples as needed.

## Documentation

Read as needed (most to least commonly needed):

| Doc              | When to read                                                                   |
| ---------------- | ------------------------------------------------------------------------------ |
| `extensions.md`  | **Always** — core extension API, lifecycle, tools, commands, events, shortcuts |
| `tui.md`         | Custom renderers, widgets, overlays, Box/Text layout, themes                   |
| `keybindings.md` | KeybindingsManager, registerShortcut, key matching                             |
| `themes.md`      | Theme tokens, fg/bg/bold, EditorTheme vs MessageTheme                          |

If the system prompt does not give the docs path, resolve it from the binary. On Nix, `"$(dirname "$(readlink -f "$(command -v pi)")")/../lib/pi/node_modules/@earendil-works/pi-coding-agent"` holds `docs/`, `examples/` and `CHANGELOG.md`.

## Guidelines

- **Shared utilities** :: check `extensions/lib/*.ts` for reusable helpers
  (e.g. `getExtensionName`) before writing new code.
- **Test placement** :: never put test or support `.ts` files directly under an auto-discovery root such as `~/.pi/agent/extensions/` or `.pi/extensions/`. Pi loads every root `*.ts` file as an extension factory, so a root `foo.test.ts` breaks startup. Put tests for single-file/cross-extension code under `extensions/test/`; keep multi-file extension tests inside their extension subdirectory, where only `index.ts` is auto-discovered.
- **Runtime validation** :: after adding, moving, or changing discovery of files under an extension auto-discovery root, start the installed `pi` binary in RPC mode and verify stderr contains no extension-load errors. Direct test imports and static metadata checks do not exercise Pi's factory discovery.
- **Documentation** :: Create a short README.md per extension.
  - Multi-file extensions :: `extensions/foo/README.md`
  - Single-file extensions :: `extensions/foo.md`
  - Include :: purpose, slash commands, dependencies, suggested keybindings.
  - Always update the readme after modifying an extension.

## Current API contracts

- **Imports** :: use `@earendil-works/pi-coding-agent`, `@earendil-works/pi-tui`, and `@earendil-works/pi-ai`; import `Type` from `typebox` (TypeBox 1.x), not `@sinclair/typebox` or the retired `@mariozechner/*` scopes.
- **UI mode** :: use `ctx.mode === "tui"` before opening a custom component with `ctx.ui.custom()` or using terminal-only TUI APIs. `ctx.hasUI` is also true in RPC mode and is appropriate only for UI methods RPC supports, such as `notify`, `input`, and `select`.
- **True idle** :: integrations that report completion must wait for `agent_settled`, not `agent_end`: retries, compaction recovery, and queued follow-ups may continue after `agent_end`.
- **Cleanup** :: Pi removes `pi.events` listeners on `/reload` and session replacement. Use an idempotent `session_shutdown` handler for what Pi does not own: processes, sockets, timers and watchers.
- **Transcript visibility** :: use `pi.appendEntry()` plus `pi.registerEntryRenderer()` for durable human-facing TUI transcript data that must not enter model context. Use `pi.sendMessage()` only when the model must receive the content; custom messages are model-visible even when `display: true`.

## Events, Commands & Keybindings

- Put each action in one function that the slash command, the shortcut and the tool all call.
- Use `pi.events` with a common prefix (for example `term:run`) only when another extension must call the action. A handler receives `unknown`, so narrow it; `emit` always takes a payload.
- Register commands, shortcuts and tools in the extension factory, not in a `session_start` handler.
- Prefer slash commands and documented suggested keybindings; keep `pi.registerShortcut` for high-value global shortcuts. Read `keybindings.md` before you choose a default, and avoid collisions with built-in bindings.

Copy patterns from the installed `examples/extensions/` (for example `commands.ts` and `event-bus.ts`), which match the installed API.
