// What the task list and the board have in common: the keys, and the commands on the task
// at the cursor, each one `ot` command. `list.js` and `board.js` add a cursor and keys.
import { notify, run, terminals } from "herdr";
import { projectId } from "./board-state.js";
import { openEditor } from "./editor.js";
import { popover } from "./host.js";
import { closePopover, handOver } from "./popover.js";
import { keyName } from "./tree-state.js";

const COMMANDS = {
  "shift-right": (v, cx, task) => v.cycle(cx, task, "priority", "forward"), "shift-left": (v, cx, task) => v.cycle(cx, task, "priority", "back"),
  s: (v, cx, task) => v.select(cx, task), "shift-a": (v, cx, task) => v.archive(cx, task),
  "shift-p": (v, cx, task) => v.change(cx, task, "publish"), "shift-u": (v, cx, task) => v.change(cx, task, "unpublish"),
  n: (v, cx, task) => v.asks.create(cx, task, "sibling"), "shift-n": (v, cx, task) => v.asks.create(cx, task, "child"),
  r: (v, cx, task) => v.asks.retitle(cx, task), e: (v, cx, task) => v.edit(cx, task.project, task.id), p: (v, cx, task) => v.plan(cx, task),
};
const ALIASES = { down: "j", up: "k", right: "l", left: "h" };

export class Tasks {
  // `mode` is the one in which this view shows. `keys` are for the view, `commands` for
  // the task at the cursor. A held key repeats those of `repeats` only: the others would
  // run many commands, or confirm what they ask.
  constructor(state, writes, asks, { mode, keys, commands, repeats }) {
    this.state = state;
    this.writes = writes;
    this.asks = asks;
    this.mode = mode;
    this.keys = keys;
    this.commands = { ...COMMANDS, ...commands };
    this.repeats = new Set(repeats);
    // What the keys and the controls act on: what `shown` of the view gave for the last
    // drawing, or for a later key that changed the view. A reload does not change it.
    this.drawn = null;
  }

  // Every change by the user of what the view shows.
  look(cx, changes) {
    this.state.update(cx, changes);
    this.drawn = this.shown();
  }

  // Give `command` the task of `row`, if `ot` can address it. After a failed read, the
  // drawing can still be an earlier one.
  act(cx, { row, project }, command) {
    if (!row || this.state.reason !== null) return;
    // Else `ot` gives the task another key.
    if (row.key === row.id) return command(cx, { ...row, project });
    notify({ title: "Org tasks", body: row.id ? `Another task has the id of "${row.summary}"` : `"${row.summary}" has no id`, level: "info" });
  }

  editorRuns() {
    const { editor } = this.state;
    return editor !== null && terminals().some(t => t.address === editor.address);
  }

  // Follow the cursor, the question of the foot row, an ended editor and a request for
  // the keyboard.
  sync(cx) {
    const { state } = this, { editor } = state;
    if (state.mode !== this.mode) return;
    this.reveal(cx);
    this.asks.sync(cx);
    if (editor) {
      // The editor can lose the keyboard before it ends, such as to the palette.
      const runs = this.editorRuns();
      if (runs && !editor.seen) state.update(cx, { editor: { ...editor, seen: true } });
      // The app gives the keyboard to the dialog's frame or to a terminal, not back here.
      if (!runs && editor.seen) state.update(cx, { editor: null, wantsKeys: true });
    }
    if (state.wantsKeys) {
      state.update(cx, { wantsKeys: false });
      this.asks.focus();
    }
  }

  // `asked` is the question on the screen.
  key(cx, e, asked) {
    // A palette that closes over an open editor gives the keyboard to the view below.
    if (this.editorRuns()) return;
    const pressed = keyName(e), name = ALIASES[pressed] ?? pressed, moves = this.repeats.has(name), at = this.drawn;
    const act = command => this.act(cx, at, command);
    if (this.asks.key(cx, name, e.is_held, moves, act, asked) || (e.is_held && !moves)) return;
    const command = this.commands[name], { model, project, row } = at;
    if (this.keys[name]) this.keys[name](this, cx);
    else if (!row && model?.memory && (name === "n" || name === "shift-n")) this.asks.create(cx, { project });
    else if (command) act((cx, task) => command(this, cx, task));
  }

  // Close the view. The popover also hands `command` over when it is not to close only.
  leave(command) {
    const { listed, top } = this.state;
    if (popover()) {
      if (command === "open-board") handOver({ project: listed, key: top });
      closePopover();
    }
    if (!popover() || command !== "collapse") run(`org-tasks.${command}`);
  }

  cycle(cx, task, what, way) {
    this.writes.add(cx, task, `change the ${what} of "${task.summary}"`, [what, task.id, "--cycle", way], { step: true });
  }

  select(cx, task) {
    if (!task.selected) return this.change(cx, task, "select");
    // `ot` takes no task here, so another one can have the selection by now, or get it
    // from a command before this one.
    const { model, writes } = this.state;
    if (task.project === projectId(this.state) && model.selectedId === task.id
        && !writes.some(r => r.project === task.project && r.args[0] === "select"))
      this.writes.add(cx, task, `deselect "${task.summary}"`, ["select", "--clear"]);
  }

  archive(cx, task) {
    if (task.archivable) this.change(cx, task, "archive", { change: { archive: true } });
  }

  // `ot` with a command that takes only the task.
  change(cx, task, command, options) {
    this.writes.add(cx, task, `${command} "${task.summary}"`, [command, task.id], options);
  }

  edit(cx, project, ...args) {
    cx.spawn(async cx => {
      const address = await openEditor(args, project);
      if (address) this.state.update(cx, { editor: { address, seen: false } });
    });
  }

  plan(cx, task) {
    const open = cx => this.edit(cx, task.project, task.id, "--plan");
    if (task.plan) open(cx);
    else this.writes.add(cx, task, `create a plan for "${task.summary}"`, ["record", "create", task.id], { then: open });
  }
}
