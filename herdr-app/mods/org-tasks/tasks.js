// What the task list and the board have in common: the keys, and the commands on the task
// at the cursor, each one `ot` command. `list.js` and `board.js` add a cursor and keys.
import { notify, run, terminals } from "herdr";
import { release, repeats } from "./asks.js";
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
  r: (v, cx, task) => v.asks.retitle(cx, task), e: (v, cx, task) => v.editTask(cx, task), p: (v, cx, task) => v.plan(cx, task),
};
const ALIASES = { down: "j", up: "k", right: "l", left: "h" };

// How long the user can press a key for the task that a reload has just replaced, ms.
const SURPRISE_MS = 500;

export class Tasks {
  // `mode` is the one in which this view shows. `keys` are for the view, `commands` for
  // the task at the cursor. `moves` has the keys that only move or scroll.
  constructor(state, writes, asks, { mode, keys, commands, moves }) {
    this.state = state;
    this.writes = writes;
    this.asks = asks;
    this.mode = mode;
    this.keys = keys;
    this.commands = { ...COMMANDS, ...commands };
    this.moves = new Set(moves);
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
    const held = repeats(e);
    // A palette that closes over an open editor gives the keyboard to the view below.
    if (this.editorRuns()) return;
    const pressed = keyName(e), name = ALIASES[pressed] ?? pressed, moves = this.moves.has(name);
    // A held key would run many commands, or confirm what the first one asks.
    if (!moves && (held || (name !== "escape" && Date.now() - this.state.jumped < SURPRISE_MS))) return;
    const at = this.shown(), act = command => this.act(cx, at, command);
    if (this.asks.key(cx, name, moves, act, asked)) return;
    const command = this.commands[name], { project, row } = at;
    if (this.keys[name]) this.keys[name](this, cx);
    else if (!row && this.state.model?.memory && (name === "n" || name === "shift-n")) this.asks.create(cx, { project });
    else if (command) act((cx, task) => command(this, cx, task));
  }

  // Close the view. The popover also hands `command` over when it is not to close only.
  leave(command) {
    const { listed, cursor, top } = this.state;
    if (popover()) {
      if (command === "open-board") handOver({ mode: "board", project: listed, key: top });
      if (command === "open-tree") handOver({ mode: "tree", project: listed, key: cursor });
      closePopover();
    }
    if (command === "collapse") release({});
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

  archive(cx, task, then) {
    if (task.archivable) this.change(cx, task, "archive", { change: { archive: true }, then });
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

  // An unfinished command can still change the file.
  editTask(cx, task, ...options) {
    if (this.writes.free(task)) this.edit(cx, task.project, task.id, ...options);
  }

  plan(cx, task) {
    if (task.plan) this.editTask(cx, task, "--plan");
    else this.writes.add(cx, task, `create a plan for "${task.summary}"`, ["record", "create", task.id],
                         { then: cx => this.edit(cx, task.project, task.id, "--plan") });
  }
}
