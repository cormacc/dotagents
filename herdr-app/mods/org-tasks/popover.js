// The popover: a dialog that holds another copy of the mod.
import { closeOverlay, focused, notify, openOverlay, panes, props, spaces } from "herdr";
import { COMPACT, runOt } from "./ot.js";
import { message, parse, project } from "./state.js";

// The open popover's overlay id. All copies share it, and a restart forgets it.
let overlay = null;
let opening = false;

// The popover's own copy keeps this right: every way to close it closes the copy.
export const opened = () => { overlay = props().overlay; };
export const closed = () => { overlay = null; };

// The task `{ mode, project, key }` that the popover leaves to that view of the widget, which
// is another copy.
let handed = null;
export const handOver = task => { handed = task; };
export function takeOver(mode) {
  const task = handed?.mode === mode ? handed : null;
  if (task) handed = null;
  return task;
}

export function closePopover() {
  if (overlay) closeOverlay(overlay);
  overlay = null;
}

// Open the popover on the project `{ dir, machine, reason, model, pin }`, or close an
// open one. Only a layout, not `mod`, leaves Esc to the mod.
export async function togglePopover(shown) {
  if (overlay) return closePopover();
  if (opening) return;
  opening = true;
  try {
    const { dir, machine = null, pin } = shown;
    const read = shown.model || shown.reason || !dir ? shown : { dir, machine, ...parse(await runOt(COMPACT, dir, machine), pin) };
    const text = message(read);
    if (text !== null) return void notify({ title: "Org tasks", body: text, level: "info" });
    overlay = openOverlay({ kind: "dialog", modal: true, width: 0.8, height: 0.8, layout: { type: "block",
      content: { mod: "org-tasks", props: { ...props(), part: "popover", root: read.model.root, machine } } } });
  } finally { opening = false; }
}

// What the button opens for a hidden widget: the project of the widget's pin, else that
// of the focused terminal.
let pinned = null;
export const keepPin = pin => { pinned = pin; };
export const hiddenProject = () => pinned ? { dir: pinned.root, machine: pinned.machine, pin: pinned }
  : project(focused(), panes(), spaces());
