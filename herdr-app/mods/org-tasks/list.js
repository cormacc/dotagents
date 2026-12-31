// What a user does in the task list: the cursor, what is collapsed, the details and the
// links. `asks.js` has what needs an answer, and `list-view.js` draws.
import { ScrollHandle } from "gpui-base";
import { notify } from "herdr";
import { projectId } from "./board-state.js";
import { runIn } from "./ot.js";
import { Tasks } from "./tasks.js";
import { reveal, visibleRows } from "./tree-state.js";

const KEYS = {
  j: (l, cx) => l.step(cx, 1), k: (l, cx) => l.step(cx, -1),
  enter: (l, cx) => l.toggle(cx), space: (l, cx) => l.toggle(cx),
  "ctrl-d": (l, cx) => l.scrollDetails(cx, 1), "ctrl-u": (l, cx) => l.scrollDetails(cx, -1),
  b: l => l.leave("open-board"), escape: l => l.leave("collapse"),
};
const COMMANDS = {
  l: (l, cx, task) => l.cycle(cx, task, "status", "forward"),
  h: (l, cx, task) => l.cycle(cx, task, "status", "back"),
  m: (l, cx, task) => l.asks.place(cx, task), "shift-d": (l, cx, task) => l.asks.remove(cx, task), "shift-j": (l, cx, task) => l.openIssues(cx, task),
};

export class List extends Tasks {
  constructor(state, writes, asks) {
    super(state, writes, asks, { mode: "tree", keys: KEYS, commands: COMMANDS, repeats: ["j", "k", "ctrl-d", "ctrl-u"] });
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

  // The cursor's row shows, and the details of another task start at their top.
  reveal(cx) {
    const { listed, cursor, place, seen } = this.state, other = listed !== seen.listed || cursor !== seen.cursor;
    if (!other && place === seen.place) return;
    // A list that opens has no rows before its first read.
    if (listed !== null && place >= 0) this.scroll.scroll_to_item(place);
    if (other) this.details.scroll_to_item(0);
    this.state.update(cx, { seen: { listed, cursor, place }, ...(other ? { anchor: { y: 0, height: 1 } } : {}) });
  }

  // A click in the body gives the keyboard to its text. Only selected text needs it,
  // for the copy key. The app can report the selection after the release.
  markText(selection) {
    this.marked = Boolean(selection);
  }

  endRead(cx) {
    cx.timer.after(0, () => { if (!this.marked) this.asks.focus(); });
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
