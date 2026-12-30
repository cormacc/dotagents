// What a user does in the task list: the cursor, the keys, the prompts and the
// changes that follow, each one `ot` command. `list-view.js` draws it.
import { InputState, ScrollHandle } from "gpui-base";
import { focused, notify, run } from "herdr";
import { projectId } from "./board-state.js";
import { openEditor } from "./editor.js";
import { popover, scaled } from "./host.js";
import { runOt } from "./ot.js";
import { closePopover } from "./popover.js";
import { parse } from "./state.js";
import { ASKED } from "./store.js";
import { adoptRows, keyName, linkTarget, removalText, reveal, visibleRows } from "./tree-state.js";

// The keys of `ot tui`.
const KEYS = {
  j: (l, cx) => l.step(cx, 1), down: (l, cx) => l.step(cx, 1),
  k: (l, cx) => l.step(cx, -1), up: (l, cx) => l.step(cx, -1),
  enter: (l, cx) => l.toggle(cx), space: (l, cx) => l.toggle(cx),
  "ctrl-d": (l, cx) => l.scrollDetails(cx, 1), "ctrl-u": (l, cx) => l.scrollDetails(cx, -1),
  l: (l, cx) => l.cycle(cx, "status", "forward"), right: (l, cx) => l.cycle(cx, "status", "forward"),
  h: (l, cx) => l.cycle(cx, "status", "back"), left: (l, cx) => l.cycle(cx, "status", "back"),
  "shift-right": (l, cx) => l.cycle(cx, "priority", "forward"), "shift-left": (l, cx) => l.cycle(cx, "priority", "back"),
  s: (l, cx) => l.select(cx), n: (l, cx) => l.askNew(cx, "sibling"), "shift-n": (l, cx) => l.askNew(cx, "child"),
  r: (l, cx) => l.askTitle(cx), m: (l, cx) => l.askPlace(cx), "shift-d": (l, cx) => l.askRemove(cx),
  "shift-a": (l, cx) => l.archive(cx), "shift-p": (l, cx) => l.change(cx, "publish"), "shift-u": (l, cx) => l.change(cx, "unpublish"),
  e: (l, cx) => l.edit(cx), p: (l, cx) => l.plan(cx), "shift-j": (l, cx) => l.openIssues(cx),
  b: l => l.leave("open-board"), escape: l => l.leave("collapse"),
};
// A held key repeats these only. The others would run many commands, or confirm what
// they ask.
const REPEATS = new Set(["j", "k", "down", "up", "ctrl-d", "ctrl-u"]);
const PLACES = { b: ["--before", "before"], a: ["--after", "after"], i: ["--parent", "inside"] };

export class List {
  constructor(state, writes, cx) {
    this.state = state;
    this.writes = writes;
    this.handle = cx.focus_handle();
    this.scroll = ScrollHandle.new();
    this.details = ScrollHandle.new();
    // The text field of the open prompt.
    this.input = null;
    // The body of the task has selected text.
    this.marked = false;
  }

  resize(cx, size) {
    this.state.update(cx, { size: scaled(size) });
  }

  rows() {
    const { model, expanded } = this.state;
    return model?.rows ? visibleRows(model.rows, expanded) : [];
  }

  row() {
    return this.state.model?.rows?.find(r => r.key === this.state.cursor) ?? null;
  }

  // A row as the commands take it.
  card(row = this.row()) {
    return { id: row?.id, summary: row?.summary, project: projectId(this.state) };
  }

  // Follow a reload, an ended editor and a request for the keyboard.
  sync(cx) {
    const { state } = this, { model, editor, wantsKeys } = state;
    if (state.mode !== "tree") return;
    if (model?.rows && model !== state.adopted) {
      const project = projectId(state);
      state.update(cx, { adopted: model, ...(state.listed === project ? {} : ASKED), ...adoptRows(state, project, model.rows) });
    }
    // The cursor's row shows, and the details of another task start at their top.
    const { cursor, place, seen } = state;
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
    if (wantsKeys) {
      state.update(cx, { wantsKeys: false });
      this.focus();
    }
  }

  focus() {
    if (this.state.prompt) this.input.focus();
    else this.handle.focus();
  }

  // A click in the body gives the keyboard to its text. Only selected text needs it,
  // for the copy key. The app can report the selection after the release.
  markText(selection) {
    this.marked = Boolean(selection);
  }

  endRead(cx) {
    cx.timer.after(0, () => { if (!this.marked) this.focus(); });
  }

  key(cx, e) {
    const { prompt, confirm, moving } = this.state, name = keyName(e);
    // The text field has the other keys.
    if (prompt) return name === "escape" ? this.endPrompt(cx) : undefined;
    if (!name || (e.is_held && !REPEATS.has(name))) return;
    if (confirm) {
      this.state.update(cx, { confirm: null });
      if (name === "shift-d" || name === "enter") return this.remove(cx, confirm);
      if (name === "escape") return;
    }
    if (moving) {
      if (PLACES[name]) return this.move(cx, ...PLACES[name]);
      if (name === "escape") return this.state.update(cx, { moving: null });
      if (!REPEATS.has(name)) return;
    }
    KEYS[name]?.(this, cx);
  }

  // Close the view. The popover also hands `command` over when it is not to close only.
  leave(command) {
    if (popover()) closePopover();
    if (!popover() || command !== "collapse") run(`org-tasks.${command}`);
  }

  goTo(cx, key) {
    const { model, expanded } = this.state;
    this.state.update(cx, { confirm: null, ...reveal(model.rows, expanded, key) });
  }

  step(cx, by) {
    const next = this.rows()[this.state.place + by];
    if (next) this.goTo(cx, next.key);
  }

  toggle(cx, row = this.row()) {
    if (!row?.parent) return;
    const { model, cursor } = this.state, expanded = { ...this.state.expanded, [row.key]: !this.state.expanded[row.key] };
    const visible = visibleRows(model.rows, expanded), at = visible.findIndex(r => r.key === cursor);
    // The cursor does not stay in a part that collapses.
    this.state.update(cx, { expanded, ...(at < 0 ? { cursor: row.key, place: visible.indexOf(row) } : { place: at }) });
  }

  // Half a page. The app scrolls only to a child, so an empty one moves to the page.
  scrollDetails(cx, by) {
    const { height } = this.details.viewport_size(), last = this.details.content_size().height - height;
    const y = Math.max(0, Math.min(last, this.details.offset().y + by * height / 2));
    this.state.update(cx, { anchor: { y, height } });
    this.details.scroll_to_item(0);
  }

  cycle(cx, what, way) {
    const card = this.card();
    this.writes.add(cx, card, `change the ${what} of "${card.summary}"`, [what, card.id, "--cycle", way], { step: true });
  }

  select(cx) {
    const card = this.card(), selected = this.row()?.selected;
    this.writes.add(cx, card, `${selected ? "deselect" : "select"} "${card.summary}"`, selected ? ["select", "--clear"] : ["select", card.id]);
  }

  archive(cx) {
    if (this.row()?.archivable) this.change(cx, "archive");
  }

  // `ot` with a command that takes only the task.
  change(cx, command) {
    const card = this.card();
    this.writes.add(cx, card, `${command} "${card.summary}"`, [command, card.id]);
  }

  // Take one line of text for `then`.
  ask(cx, label, value, then) {
    const input = this.input = InputState.new({ value });
    input.on("submit", (_e, cx) => {
      const text = input.value().trim();
      this.endPrompt(cx);
      if (text) then(cx, text);
    });
    this.state.update(cx, { prompt: { label } });
    input.focus();
  }

  endPrompt(cx) {
    this.input = null;
    this.state.update(cx, { prompt: null });
    this.handle.focus();
  }

  askNew(cx, as) {
    const { model } = this.state, row = this.row(), card = row ? this.card(row) : { id: "new", project: projectId(this.state) };
    if (!model?.memory || !this.writes.free(card)) return;
    this.ask(cx, !row ? "New task" : as === "child" ? `New task in "${row.summary}"` : `New task after "${row.summary}"`, "", (cx, text) =>
      this.writes.add(cx, card, `create "${text}"`, ["create", ...(row ? ["--relative-to", row.id, "--as", as] : [])],
                      { words: [text], then: (cx, { id }) => this.state.update(cx, { sought: id }) }));
  }

  askTitle(cx) {
    const card = this.card();
    if (!this.writes.free(card)) return;
    this.ask(cx, "Title", card.summary, (cx, text) => text !== card.summary
      && this.writes.add(cx, card, `retitle "${card.summary}"`, ["retitle"], { words: [card.id, text] }));
  }

  askPlace(cx) {
    const card = this.card();
    if (this.writes.free(card)) this.state.update(cx, { moving: card });
  }

  move(cx, option, where) {
    const { moving } = this.state, to = this.card();
    if (!to.id || to.id === moving.id) return;
    this.state.update(cx, { moving: null });
    this.writes.add(cx, moving, `move "${moving.summary}" ${where} "${to.summary}"`, ["move", moving.id, option, to.id],
                    { then: cx => this.state.update(cx, { sought: moving.id }) });
  }

  askRemove(cx) {
    const card = this.card(), { machine, model, cursor } = this.state;
    if (!this.row()?.removable || !this.writes.free(card)) return;
    cx.spawn(async cx => {
      const args = ["remove", card.id, "--dry-run", "--prune-blockers", "--root", model.root, "--format", "json"];
      const { model: impact, reason } = parse(await runOt(args, model.root, machine));
      if (reason) return notify({ title: "Org tasks", body: `Cannot remove "${card.summary}": ${reason}`, level: "error" });
      const { prompt, moving } = this.state;
      // The user went on to something else.
      if (cursor !== this.state.cursor || !this.writes.free(card) || prompt || moving) return;
      this.state.update(cx, { confirm: { ...card, text: removalText(impact) } });
    });
  }

  remove(cx, card) {
    this.writes.add(cx, card, `remove "${card.summary}"`, ["remove", card.id, "--yes", "--prune-blockers"]);
  }

  edit(cx, args = [this.row()?.id]) {
    const { model, machine } = this.state;
    if (!model?.memory || !args.every(Boolean)) return;
    cx.spawn(async cx => {
      const address = await openEditor(args, model.root, machine);
      if (address) this.state.update(cx, { editor: { address, seen: false } });
    });
  }

  plan(cx) {
    const card = this.card(), open = cx => this.edit(cx, [card.id, "--plan"]);
    if (this.row()?.plan) open(cx);
    else this.writes.add(cx, card, `create a plan for "${card.summary}"`, ["record", "create", card.id], { then: open });
  }

  openIssues(cx) {
    const { machine, model } = this.state, card = this.card();
    if (!this.row()?.issues || !card.id) return;
    cx.spawn(async cx => {
      const { model: issues, reason } = parse(await runOt(["issue", "urls", card.id, "--root", model.root, "--format", "json"], model.root, machine));
      if (reason) return notify({ title: "Org tasks", body: `Cannot open the issues of "${card.summary}": ${reason}`, level: "error" });
      for (const url of issues.urls) this.open(cx, url);
    });
  }

  openLink(cx, url) {
    this.open(cx, url.startsWith("file:") ? linkTarget(url) : url);
  }

  open(cx, url) {
    const [, scheme, rest] = /^(task|file):(.*)$/s.exec(url) ?? [];
    if (scheme === "file") return this.edit(cx, ["--file", rest]);
    if (scheme === "task") {
      const row = this.state.model?.rows.find(r => r.id === rest);
      if (row) return this.goTo(cx, row.key);
      return notify({ title: "Org tasks", body: `No task ${rest} in this project`, level: "info" });
    }
    // The app opens web addresses only.
    try { cx.open_url(url); } catch { notify({ title: "Org tasks", body: `Cannot open ${url}`, level: "info" }); }
  }
}
