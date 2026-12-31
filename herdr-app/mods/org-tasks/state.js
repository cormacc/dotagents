// Pure helpers for the org-tasks widget, loadable by `node --test`.
// Task logic (which rows, order, emphasis, progress, counts) belongs to
// `ot compact`; this file only picks the project and maps data to presentation.

// The project follows the focused terminal's folder, an agent's or a shell's,
// so a tab without an agent still shows its tasks. A space on another machine
// adds that `machine`: its folder is a path there, and `ot` runs there. A mod
// pane gives a reason instead of a folder, so the widget never shows a
// different project's tasks.
export function project(focus, panes, spaces) {
  const none = { reason: "Focus a terminal to show its tasks" };
  if (!focus) return none;
  // A focused layout terminal block or a terminal in a window has no pane: its
  // `cwd` and address describe it, and its machine can differ from the space's.
  const pane = focus.pane ? panes.find(p => p.pane === focus.pane) : null;
  if (focus.pane ? !pane : !focus.terminal) return none;
  const machine = pane ? spaces.find(s => s.id === focus.space)?.machine : /^(.*?)\//.exec(focus.terminal)?.[1];
  const dir = pane?.cwd ?? focus.cwd;
  if (!dir) return { reason: "Terminal folder unknown" };
  return machine ? { dir, machine } : { dir };
}

// The same folder on two machines is two projects.
const projectKey = (dir, machine, reason) => dir ? JSON.stringify([machine ?? null, dir]) : `!${reason}`;

// The terminal that has the focus, or null.
export const focusSource = focus => focus?.pane ?? focus?.terminal ?? null;

// Should the widget switch from `shown` to project `p`? `shown` has the project
// (`dir`, `machine`, `reason`), the terminal last seen (`source`) and a pending
// `candidate`; merge `memo` into it. The first project switches at once. So does a
// project in another terminal than the last one seen: that is the user moving
// focus. Any other change must hold for two polls, because a terminal's live
// folder is its foreground process's and a tool command moves it for a moment;
// a reason, such as a mod pane, is held the same way.
export function settle(shown, p, source = null) {
  const key = projectKey(p.dir, p.machine, p.reason);
  const current = shown.dir || shown.reason != null ? projectKey(shown.dir, shown.machine, shown.reason) : null;
  const moved = source !== (shown.source ?? null);
  const switched = key !== current && (current === null || Boolean(moved && p.dir) || shown.candidate === key);
  return { switched, memo: { source, candidate: key === current || switched ? null : key } };
}

// The folder with its machine, or null without a project.
export const where = ({ dir, machine }) => dir && machine ? `${machine}:${dir}` : dir;

// Why there is no task model to draw, or null.
export function message(state) {
  const { reason, model, dir } = state;
  if (reason || !model) return reason ?? (dir ? `Loading tasks in ${where(state)}…` : "Loading tasks…");
  return model.memory ? null : `No TASKS.org in ${model.folder}`;
}

// Block px for a rows column `height` logical px tall: whole px at zoom 1,
// including padding above and below.
export function fitHeight(height, padY, zoom) {
  return Math.ceil(height / (zoom || 1)) + 2 * padY;
}

// Status words in the theme's ANSI colours, matching the terminal palette
// (TODO yellow, STARTED blue, DONE green), so they follow light and dark
// themes. ANSI has no orange, so WAITING takes the theme's blocked colour.
export function statusColor(t, status) {
  return ({ TODO: t.ansi3, STARTED: t.ansi4, WAITING: t.blocked, DONE: t.ansi2, CANCELLED: t.dim })[status] ?? t.foreground;
}

const ACTIONS = [
  ["org-tasks.select", "select"],
  ["org-tasks.pin", "pin"],
  ["org-tasks.tree", "list"],
  ["org-tasks.board", "board"],
  ["layout.toggle:org-tasks", "show/hide"],
];

// One key-hint line for the bound actions, read from the live key table, as
// the Herdr TUI compact pane shows it; null when no action is bound.
export function hint(bindings) {
  const parts = ACTIONS.flatMap(([action, text]) => {
    const b = bindings.find(k => k.action === action);
    return b ? [`${b.keys}: ${text}`] : [];
  });
  return parts.length ? parts.join(" / ") : null;
}

// Did a watch report touch a file the view reads? A report of the root itself, or
// an empty one, means that anything can have changed.
export function touches(changed, root, files) {
  const watched = new Set([root, ...files]);
  return changed.length === 0 || changed.some(p => watched.has(p));
}

// The model, or a reason, from an `ot ... --format json` run.
export const INSTALL_URL = "https://github.com/cormacc/dotagents/blob/main/skills/herdr-orch/references/install-surfaces.md";
export const notInstalled = path => `ot not installed at ${path}. See ${INSTALL_URL}`;

// On another machine the home-installed `ot` is under that machine's $HOME,
// which this side does not know, so a shell there resolves it. A missing file
// is reported with a marker line, so it is told apart from a failure inside
// `ot`, such as a missing `bb`.
const MISSING = "org-tasks: ot not installed at ";
const REMOTE_SCRIPT = `p="$HOME/.agents/skills/org-tasks/scripts/ot"; `
  + `[ -e "$p" ] || { printf '${MISSING}%s\\n' "$p" >&2; exit 127; }; exec "$p" "$@"`;

// [command, args] that run the home-installed `ot` with `args` on another machine.
export function remoteOt(args) {
  return ["sh", ["-c", REMOTE_SCRIPT, "ot", ...args]];
}

// The missing path that a `remoteOt` run reported, or null.
export function missingRemote(result) {
  if (result.code !== 127) return null;
  const line = String(result.stderr ?? "").split("\n").find(l => l.startsWith(MISSING));
  return line ? line.slice(MISSING.length) : null;
}

// A pinned request must resolve exactly the captured root, never an ancestor.
export function parse(result, pin = null) {
  const parsed = parseResult(result);
  if (pin && (parsed.reason || !parsed.model?.memory || parsed.model.root !== pin.root)) {
    const where = pin.machine ? `${pin.machine}:${pin.root}` : pin.root;
    return { reason: `Pinned tasks unavailable at ${where}: ${parsed.reason ?? "task memory missing or root changed"}` };
  }
  return parsed;
}

const TOO_OLD = "ot is too old for this view: update the dotagents checkout on the project's machine";

function parseResult(result) {
  if (result.missing) return { reason: notInstalled(result.missing) };
  if (result.code !== 0) {
    let message = null;
    // Without TERM, as in a desktop-started app, a colour warning precedes the
    // envelope on stderr.
    const text = String(result.stderr || result.stdout);
    try { message = JSON.parse(text.slice(text.search(/^\{/m)))?.error?.message; } catch { /* plain text */ }
    return { reason: `ot failed: ${message ?? (result.stderr || `exit ${result.code}`).trim().split("\n")[0]}` };
  }
  try {
    const envelope = JSON.parse(result.stdout);
    return envelope.ok ? { model: envelope.result } : { reason: `ot failed: ${envelope.error?.message ?? "unknown error"}` };
  } catch {
    // An older `ot`, as on another machine, answers a command that it lacks with its help.
    if (/^ot \S+ org-tasks command-line/.test(result.stdout)) return { reason: TOO_OLD };
    const head = String(result.stdout ?? "").trim().slice(0, 80) || String(result.stderr ?? "").trim().slice(0, 80);
    return { reason: `ot returned unreadable output: ${head || "(empty)"}` };
  }
}
