// What a user does in the task list: the cursor, the keys and the changes that follow,
// each one `ot` command. `asks.js` has what needs an answer, and `list-view.js` draws.
import { ScrollHandle } from "gpui-base";
import { notify, run, terminals } from "herdr";
import { Asks } from "./asks.js";
import { projectId } from "./board-state.js";
import { openEditor } from "./editor.js";
import { popover } from "./host.js";
import { runIn } from "./ot.js";
import { closePopover } from "./popover.js";
import { keyName, reveal, visibleRows } from "./tree-state.js";

// The keys of `ot tui`: those of the view, then the commands on the task at the cursor.
const KEYS = {
  j: (l, cx) => l.step(cx, 1), k: (l, cx) => l.step(cx, -1),
  enter: (l, cx) => l.toggle(cx), space: (l, cx) => l.toggle(cx),
  "ctrl-d": (l, cx) => l.scrollDetails(cx, 1), "ctrl-u": (l, cx) => l.scrollDetails(cx, -1),
  b: l => l.leave("open-board"), escape: l => l.leave("collapse"),
};
const COMMANDS = {
  l: (l, cx, task) => l.cycle(cx, task, "status", "forward"),
  h: (l, cx, task) => l.cycle(cx, task, "status", "back"),
  "shift-right": (l, cx, task) => l.cycle(cx, task, "priority", "forward"), "shift-left": (l, cx, task) => l.cycle(cx, task, "priority", "back"),
  s: (l, cx, task) => l.select(cx, task), "shift-a": (l, cx, task) => l.archive(cx, task),
  "shift-p": (l, cx, task) => l.change(cx, task, "publish"), "shift-u": (l, cx, task) => l.change(cx, task, "unpublish"),
  n: (l, cx, task) => l.asks.create(cx, task, "sibling"), "shift-n": (l, cx, task) => l.asks.create(cx, task, "child"),
  r: (l, cx, task) => l.asks.retitle(cx, task), m: (l, cx, task) => l.asks.place(cx, task), "shift-d": (l, cx, task) => l.asks.remove(cx, task),
  e: (l, cx, task) => l.edit(cx, task.project, task.id), p: (l, cx, task) => l.plan(cx, task), "shift-j": (l, cx, task) => l.openIssues(cx, task),
};
const ALIASES = { down: "j", up: "k", right: "l", left: "h" };
// A held key repeats these only. The others would run many commands, or confirm what
// they ask.
const REPEATS = new Set(["j", "k", "ctrl-d", "ctrl-u"]);

export class List {
  constructor(state, writes, cx) {
    this.state = state;
    this.writes = writes;
    this.handle = cx.focus_handle();
    this.asks = new Asks(state, writes, this.handle);
    this.scroll = ScrollHandle.new();
    this.details = ScrollHandle.new();
    // What the keys and the controls act on: what `shown` gave for the last drawing, or
    // for a later key that moved the cursor. A reload does not change it.
    this.drawn = null;
    // The body of the task has selected text.
    this.marked = false;
  }

  rows() {
    const { model, expanded } = this.state;
    return model?.rows ? visibleRows(model.rows, expanded) : [];
  }

  // What a drawing shows: the model, its project and the cursor's row.
  shown() {
    const { model, cursor } = this.state;
    return { model, project: projectId(this.state), row: model?.rows?.find(r => r.key === cursor) ?? null };
  }

  // Give `command` the task of `row`, if `ot` can address it. After a failed read, the
  // drawing can still be an earlier one.
  act(cx, { row, project }, command) {
    if (!row || this.state.reason !== null) return;
    // Else `ot tree` gives the row another key.
    if (row.key === row.id) return command(cx, { ...row, project });
    notify({ title: "Org tasks", body: row.id ? `Another task has the id of "${row.summary}"` : `"${row.summary}" has no id`, level: "info" });
  }

  editorRuns() {
    const { editor } = this.state;
    return editor !== null && terminals().some(t => t.address === editor.address);
  }

  // Follow the cursor, an ended editor and a request for the keyboard.
  sync(cx) {
    const { state } = this, { listed, cursor, place, seen, editor } = state;
    if (state.mode !== "tree") return;
    // The cursor's row shows, and the details of another task start at their top.
    const other = listed !== seen.listed || cursor !== seen.cursor;
    if (other || place !== seen.place) {
      // A list that opens has no rows before its first read.
      if (listed !== null && place >= 0) this.scroll.scroll_to_item(place);
      if (other) this.details.scroll_to_item(0);
      state.update(cx, { seen: { listed, cursor, place }, ...(other ? { anchor: { y: 0, height: 1 } } : {}) });
    }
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

  // A click in the body gives the keyboard to its text. Only selected text needs it,
  // for the copy key. The app can report the selection after the release.
  markText(selection) {
    this.marked = Boolean(selection);
  }

  endRead(cx) {
    cx.timer.after(0, () => { if (!this.marked) this.asks.focus(); });
  }

  // `asked` is the question on the screen.
  key(cx, e, asked) {
    // A palette that closes over an open editor gives the keyboard to the list below.
    if (this.editorRuns()) return;
    const pressed = keyName(e), name = ALIASES[pressed] ?? pressed, moves = REPEATS.has(name), at = this.drawn;
    const act = command => this.act(cx, at, command);
    if (this.asks.key(cx, name, e.is_held, moves, act, asked) || (e.is_held && !moves)) return;
    const command = COMMANDS[name], { model, project, row } = at;
    if (KEYS[name]) KEYS[name](this, cx);
    else if (!row && model?.memory && (name === "n" || name === "shift-n")) this.asks.create(cx, { project });
    else if (command) act((cx, task) => command(this, cx, task));
  }

  // Close the view. The popover also hands `command` over when it is not to close only.
  leave(command) {
    if (popover()) closePopover();
    if (!popover() || command !== "collapse") run(`org-tasks.${command}`);
  }

  // Every change by the user of the cursor or of what is collapsed.
  look(cx, changes) {
    this.state.update(cx, changes);
    this.drawn = this.shown();
  }

  goTo(cx, key) {
    const { model, expanded } = this.state;
    if (model?.rows?.some(r => r.key === key)) this.look(cx, reveal(model.rows, expanded, key));
  }

  step(cx, by) {
    const next = this.rows()[this.state.place + by];
    if (next) this.goTo(cx, next.key);
  }

  toggle(cx, key = this.state.cursor) {
    const { model, cursor, expanded: old } = this.state;
    if (!model?.rows?.find(r => r.key === key)?.parent) return;
    const expanded = { ...old, [key]: !old[key] }, place = visibleRows(model.rows, expanded).findIndex(r => r.key === cursor);
    // The cursor does not stay in a part that collapses.
    this.look(cx, place < 0 ? reveal(model.rows, expanded, key) : { expanded, place });
  }

  // Half a page. The app scrolls only to a child, so an empty one moves to the page.
  scrollDetails(cx, by) {
    const { height } = this.details.viewport_size(), last = this.details.content_size().height - height;
    const y = Math.max(0, Math.min(last, this.details.offset().y + by * height / 2));
    this.state.update(cx, { anchor: { y, height } });
    this.details.scroll_to_item(0);
  }

  cycle(cx, task, what, way) {
    this.writes.add(cx, task, `change the ${what} of "${task.summary}"`, [what, task.id, "--cycle", way], { step: true });
  }

  select(cx, task) {
    if (!task.selected) return this.change(cx, task, "select");
    // `ot` takes no task here, so another one can have the selection by now, or get it
    // from a command before this one.
    const { model, writes } = this.state;
    if (task.project === projectId(this.state) && model.rows?.some(r => r.id === task.id && r.selected)
        && !writes.some(r => r.project === task.project && r.args[0] === "select"))
      this.writes.add(cx, task, `deselect "${task.summary}"`, ["select", "--clear"]);
  }

  archive(cx, task) {
    if (task.archivable) this.change(cx, task, "archive");
  }

  // `ot` with a command that takes only the task.
  change(cx, task, command) {
    this.writes.add(cx, task, `${command} "${task.summary}"`, [command, task.id]);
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

  openIssues(cx, task) {
    if (task.issues) cx.spawn(async cx => {
      const { model: issues, reason } = await runIn(task.project, ["issue", "urls", task.id]);
      if (reason) return notify({ title: "Org tasks", body: `Cannot open the issues of "${task.summary}": ${reason}`, level: "error" });
      for (const url of issues.urls) this.open(cx, url, task.project);
    });
  }

  // Follow a link of a task in `project`.
  open(cx, url, project) {
    const [, scheme, rest] = /^(task|file):(.*)$/s.exec(url) ?? [];
    if (scheme === "file") return this.edit(cx, project, "--file", decodeURIComponent(rest));
    if (scheme === "task") {
      const row = this.state.model?.rows?.find(r => r.id === rest);
      if (row) return this.goTo(cx, row.key);
      return notify({ title: "Org tasks", body: `No task ${rest} in this project`, level: "info" });
    }
    // The app opens web addresses only.
    try { cx.open_url(url); } catch { notify({ title: "Org tasks", body: `Cannot open ${url}`, level: "info" }); }
  }
}
