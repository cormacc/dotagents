// What a user does in the task list: the cursor, the keys and the changes that follow,
// each one `ot` command. `asks.js` has what needs an answer, and `list-view.js` draws.
import { ScrollHandle } from "gpui-base";
import { focused, notify, run } from "herdr";
import { Asks } from "./asks.js";
import { projectId } from "./board-state.js";
import { openEditor } from "./editor.js";
import { popover } from "./host.js";
import { runIn } from "./ot.js";
import { closePopover } from "./popover.js";
import { keyName, reveal, visibleRows } from "./tree-state.js";

// The keys of `ot tui`: those of the view, then the commands on the task at the cursor.
const KEYS = {
  j: (l, cx) => l.step(cx, 1), down: (l, cx) => l.step(cx, 1),
  k: (l, cx) => l.step(cx, -1), up: (l, cx) => l.step(cx, -1),
  enter: (l, cx) => l.toggle(cx), space: (l, cx) => l.toggle(cx),
  "ctrl-d": (l, cx) => l.scrollDetails(cx, 1), "ctrl-u": (l, cx) => l.scrollDetails(cx, -1),
  b: l => l.leave("open-board"), escape: l => l.leave("collapse"),
};
const COMMANDS = {
  l: (l, cx, task) => l.cycle(cx, task, "status", "forward"), right: (l, cx, task) => l.cycle(cx, task, "status", "forward"),
  h: (l, cx, task) => l.cycle(cx, task, "status", "back"), left: (l, cx, task) => l.cycle(cx, task, "status", "back"),
  "shift-right": (l, cx, task) => l.cycle(cx, task, "priority", "forward"), "shift-left": (l, cx, task) => l.cycle(cx, task, "priority", "back"),
  s: (l, cx, task) => l.select(cx, task), "shift-a": (l, cx, task) => l.archive(cx, task),
  "shift-p": (l, cx, task) => l.change(cx, task, "publish"), "shift-u": (l, cx, task) => l.change(cx, task, "unpublish"),
  n: (l, cx, task) => l.asks.create(cx, task, "sibling"), "shift-n": (l, cx, task) => l.asks.create(cx, task, "child"),
  r: (l, cx, task) => l.asks.retitle(cx, task), m: (l, cx, task) => l.asks.place(cx, task), "shift-d": (l, cx, task) => l.asks.remove(cx, task),
  e: (l, cx, task) => l.edit(cx, task.project, task.id), p: (l, cx, task) => l.plan(cx, task), "shift-j": (l, cx, task) => l.openIssues(cx, task),
};
// A held key repeats these only. The others would run many commands, or confirm what
// they ask.
const REPEATS = new Set(["j", "k", "down", "up", "ctrl-d", "ctrl-u"]);

export class List {
  constructor(state, writes, cx) {
    this.state = state;
    this.writes = writes;
    this.handle = cx.focus_handle();
    this.asks = new Asks(state, writes, this.handle);
    this.scroll = ScrollHandle.new();
    this.details = ScrollHandle.new();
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

  // Give `command` the task of `row`, if `ot` can address it.
  act(cx, { row, project }, command) {
    if (!row) return;
    // Else `ot tree` gives the row another key.
    if (row.key === row.id) return command(cx, { ...row, project });
    notify({ title: "Org tasks", body: row.id ? `Another task has the id of "${row.summary}"` : `"${row.summary}" has no id`, level: "info" });
  }

  // Follow the cursor, an ended editor and a request for the keyboard.
  sync(cx) {
    const { state } = this, { cursor, place, seen, editor } = state;
    if (state.mode !== "tree") return;
    // The cursor's row shows, and the details of another task start at their top.
    if (cursor !== seen.cursor || place !== seen.place) {
      if (place >= 0) this.scroll.scroll_to_item(place);
      if (cursor !== seen.cursor) this.details.scroll_to_item(0);
      state.update(cx, { seen: { cursor, place }, ...(cursor === seen.cursor ? {} : { anchor: { y: 0, height: 1 } }) });
    }
    if (editor) {
      const typing = focused()?.terminal === editor.address;
      if (typing && !editor.seen) state.update(cx, { editor: { ...editor, seen: true } });
      // The app gives the keyboard to the dialog's frame or to a terminal, not back here.
      if (!typing && editor.seen) state.update(cx, { editor: null, wantsKeys: true });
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

  // `drawn` is on the screen. A reload can have changed the cursor since then; without
  // one, only an earlier key has.
  key(cx, e, drawn) {
    const name = keyName(e), moves = REPEATS.has(name), at = drawn.model === this.state.model ? this.shown() : drawn;
    const act = command => this.act(cx, at, command);
    if (this.asks.key(cx, name, e.is_held, moves, act) || (e.is_held && !moves)) return;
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

  // Every change of the cursor or of what is collapsed. It ends a confirmation.
  look(cx, changes) {
    const { asking } = this.state;
    this.state.update(cx, { ...changes, asking: asking?.kind === "remove" ? null : asking });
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
    this.writes.add(cx, task, `${task.selected ? "deselect" : "select"} "${task.summary}"`, task.selected ? ["select", "--clear"] : ["select", task.id]);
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
