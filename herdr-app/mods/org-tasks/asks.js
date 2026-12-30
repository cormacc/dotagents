// What the foot row of the list asks about one task: a line of text, the confirmation
// of a removal, or the place for a move. `list-view.js` draws it.
import { InputState } from "gpui-base";
import { notify } from "herdr";
import { projectId } from "./board-state.js";
import { runIn } from "./ot.js";
import { removalText, subtree } from "./tree-state.js";

const PLACES = { b: ["--before", "before"], a: ["--after", "after"], i: ["--parent", "inside"] };

export class Asks {
  // `handle` has the keyboard while no text is asked.
  constructor(state, writes, handle) {
    this.state = state;
    this.writes = writes;
    this.handle = handle;
    // The one text field, because the app keeps each one until the copy closes.
    this.input = null;
  }

  focus() {
    if (this.state.asking?.kind === "text") this.input.focus();
    else this.handle.focus();
  }

  // Ask about `task`, unless a command of it runs or its project shows no more.
  open(cx, task, what) {
    if (task.project !== projectId(this.state) || !this.writes.free(task)) return null;
    const asking = { ...what, task };
    this.state.update(cx, { asking });
    return asking;
  }

  end(cx) {
    this.state.update(cx, { asking: null });
    this.handle.focus();
  }

  // Does the foot row take the key `name`? `moves` is true for a key that only moves or
  // scrolls. `act` gives a command the task at the cursor.
  key(cx, name, held, moves, act) {
    const { asking } = this.state;
    if (!asking) return false;
    if (asking.kind === "text") {
      // The text field has the other keys.
      if (name === "escape") this.end(cx);
      return true;
    }
    if (!name || (held && !moves)) return true;
    if (asking.kind === "remove") {
      this.end(cx);
      const { task, text } = asking, confirms = text !== null && (name === "shift-d" || name === "enter");
      if (confirms) this.writes.add(cx, task, `remove "${task.summary}"`, ["remove", task.id, "--yes", "--prune-blockers"]);
      return confirms || name === "escape";
    }
    if (PLACES[name]) act((cx, to) => this.move(cx, asking.task, to, ...PLACES[name]));
    else if (name === "escape") this.end(cx);
    return !moves;
  }

  // Take one line of text for `then`.
  text(cx, task, label, value, then) {
    if (!this.open(cx, task, { kind: "text", label, then })) return;
    if (!this.input) {
      this.input = InputState.new();
      this.input.on("submit", (_e, cx) => {
        const { asking } = this.state, text = this.input.value().trim();
        if (asking?.kind !== "text") return;
        this.end(cx);
        if (text) asking.then(cx, text);
      });
    }
    this.input.set_value(value);
    this.input.focus();
  }

  // A new task `as` "sibling" or "child" of `task`, or the first one of a project.
  create(cx, task, as) {
    const { id, summary, project } = task;
    this.text(cx, task, !id ? "New task" : as === "child" ? `New task in "${summary}"` : `New task after "${summary}"`, "", (cx, text) =>
      this.writes.add(cx, task, `create "${text}"`, ["create", ...(id ? ["--relative-to", id, "--as", as] : [])],
                      { words: [text], then: (cx, made) => this.seek(cx, project, made.id) }));
  }

  retitle(cx, task) {
    this.text(cx, task, "Title", task.summary, (cx, text) => text !== task.summary
      && this.writes.add(cx, task, `retitle "${task.summary}"`, ["retitle"], { words: [task.id, text] }));
  }

  place(cx, task) {
    this.open(cx, task, { kind: "place" });
  }

  move(cx, task, to, option, where) {
    if (to.id === task.id) return;
    this.end(cx);
    this.writes.add(cx, task, `move "${task.summary}" ${where} "${to.summary}"`, ["move", task.id, option, to.id],
                    { then: cx => this.seek(cx, task.project, task.id) });
  }

  // The preview belongs to the subtree from before it, so it cannot hide a change.
  remove(cx, task) {
    if (!task.removable) return;
    const asking = this.open(cx, task, { kind: "remove", subtree: subtree(this.state.model.rows, task.key), text: null });
    if (asking) cx.spawn(async cx => {
      const { model: impact, reason } = await runIn(task.project, ["remove", task.id, "--dry-run", "--prune-blockers"]);
      // The user went on to something else.
      if (this.state.asking !== asking) return;
      if (reason) notify({ title: "Org tasks", body: `Cannot remove "${task.summary}": ${reason}`, level: "error" });
      this.state.update(cx, { asking: reason ? null : { ...asking, text: removalText(impact) } });
    });
  }

  // Put the cursor on the task `id` when a reload has it.
  seek(cx, project, id) {
    if (project === this.state.listed) this.state.update(cx, { sought: id });
  }
}
