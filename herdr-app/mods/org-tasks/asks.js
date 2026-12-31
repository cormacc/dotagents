// What the foot row of the list and the board asks about one task: a line of text, the confirmation
// of a removal, or the place for a move. `frame-view.js` draws it.
import { InputState } from "gpui-base";
import { notify } from "herdr";
import { runIn } from "./ot.js";
import { removalText } from "./tree-state.js";

const PLACES = { b: ["--before", "before"], a: ["--after", "after"], i: ["--parent", "inside"] };

// The key that is down in any copy of the mod, and when it was last pressed, ms. A key
// can change the view, and the next one then gets its repeats.
let down = { key: null, at: 0 };
// The longest time between the presses of a held key. Past it, the release went elsewhere.
const REPEAT_MS = 1000;

// Is this a repeat? On X11 the app does not mark one, but it gives no release before it.
export function repeats({ key, is_held }) {
  const now = Date.now(), held = is_held || (key === down.key && now - down.at < REPEAT_MS);
  down = { key, at: now };
  return held;
}

// Without a `key`, for one whose release goes to a terminal.
export function release({ key = down.key }) {
  if (key === down.key) down = { key: null, at: 0 };
}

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

  // Ask about `task`, if it takes a command and still shows. `State.update` ends the
  // question by the rules of `holds`.
  open(cx, task, what) {
    if (!this.writes.free(task)) return false;
    const asking = { ...what, task };
    this.state.update(cx, { asking, left: false });
    return this.state.asking === asking;
  }

  end(cx) {
    this.state.update(cx, { asking: null });
    this.handle.focus();
  }

  // Does the foot row take the key `name`? `moves` is true for a key that only moves or
  // scrolls. `act` gives a command the task at the cursor. `asked` is the question that
  // shows.
  key(cx, name, moves, act, asked) {
    const { asking } = this.state;
    if (!asking) return false;
    if (asking.kind === "text") {
      // The text field has the other keys.
      if (name === "escape") this.end(cx);
      return true;
    }
    if (!name) return true;
    if (asking.kind === "remove") {
      const { task, text } = asking, confirms = name === "shift-d" || name === "enter";
      if (confirms && (asked !== asking || text === null)) return true;
      this.end(cx);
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
        if (asking?.kind !== "text" || !this.writes.free(asking.task)) return;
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
    if (to.id === task.id || !this.writes.free(task)) return;
    this.end(cx);
    this.writes.add(cx, task, `move "${task.summary}" ${where} "${to.summary}"`, ["move", task.id, option, to.id],
                    { then: cx => this.seek(cx, task.project, task.id) });
  }

  remove(cx, task) {
    const { expanded, writes } = this.state;
    if (task.removable && this.open(cx, task, { kind: "remove", expanded: JSON.stringify(expanded), writes, rows: null, text: null })) this.sync(cx);
  }

  // Get the preview of a removal when the model has all commands of the project. It
  // belongs to the tasks from before it, so it cannot hide a change.
  sync(cx) {
    const { asking: asked, model, writes } = this.state, task = asked?.task;
    if (asked?.kind !== "remove" || asked.rows !== null || writes.some(r => r.project === task.project)) return;
    const asking = { ...asked, rows: model.rows };
    this.state.update(cx, { asking });
    cx.spawn(async cx => {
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
