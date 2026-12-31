// The queue of the `ot` commands that change tasks. All copies of the mod share it,
// because two commands that change one file together can lose a change.
import { notify, run } from "herdr";
import { cardKey } from "./board-state.js";
import { popover } from "./host.js";
import { ot, runIn } from "./ot.js";
import { STALE } from "./store.js";

// The commands that have not ended, the copy that runs each project's commands with
// the one it runs, and the copies that draw or run them.
let unfinished = [];
const runners = new Map();
const copies = new Set();

export const running = request => unfinished.includes(request);

function end(request, result) {
  unfinished = unfinished.filter(r => r !== request);
  for (const copy of [...copies]) copy.land(request, result);
}

async function drain(project, copy) {
  let request;
  while ((request = unfinished.find(r => r.project === project))) {
    runners.set(project, { copy, request });
    const result = await runIn(project, request.args, request.words, request.ot);
    if (result.reason) notify({ title: "Org tasks", body: `Cannot ${request.what}: ${result.reason}`, level: "error" });
    end(request, result);
  }
  runners.delete(project);
}

export class Writes {
  constructor(state) {
    this.state = state;
  }

  // `cx` belongs to this copy, so another copy can redraw it.
  start(cx) {
    this.cx = cx;
    copies.add(this);
    this.state.update(cx, { writes: unfinished });
  }

  // The app ends the tasks of a closed copy, but not an `ot` that runs already, whose
  // result nobody gets.
  // known-limit: the next command of the project does not wait for that `ot`; revisit
  // if a layout switch during a write loses a change.
  close() {
    copies.delete(this);
    for (const [project, { copy, request }] of [...runners]) {
      if (copy !== this) continue;
      runners.delete(project);
      if (request) end(request, {});
    }
  }

  // One `ot` at a time for each project. Hiding the widget does not stop what the
  // user asked for.
  run(cx) {
    for (const { project } of unfinished) {
      if (runners.has(project)) continue;
      runners.set(project, { copy: this });
      cx.spawn(() => drain(project, this));
    }
  }

  // Does `card` take a command? Not after a failed read, nor while it has an unfinished
  // one, except for a `step`.
  free({ project, id }, step = false) {
    const { reason, writes } = this.state;
    return reason === null && (step || !writes.some(r => r.key === cardKey(project, id)));
  }

  // Queue `ot` with `args`, and `words` that can look like options, in the project of
  // `card` (`{ id, project }`), which can differ from the project that shows by now.
  // The board draws `change` until a reload confirms it. A `step` can wait behind
  // another command of its card. `then` gets the result in this copy, before the reload.
  add(cx, card, what, args, { words = [], change = null, step = false, then = null } = {}) {
    if (!this.free(card, step)) return;
    const request = { key: cardKey(card.project, card.id), project: card.project, what, args, words, change, then, by: this,
                      // The copy that runs it can have other props.
                      ot: ot() };
    unfinished = [...unfinished, request];
    for (const copy of copies) copy.state.update(copy.cx, { writes: [...copy.state.writes, request] });
    // A popover can close at any time, which ends its tasks, so another copy runs it.
    if (popover()) run("org-tasks.write");
    else this.run(cx);
  }

  land(request, { model }) {
    const { landed } = this.state, { then } = request;
    this.state.update(this.cx, { ...STALE,
      landed: request.by === this && then && model ? [...landed, cx => then(cx, model)] : landed });
  }

  // Run what waited for a result.
  sync(cx) {
    const { landed } = this.state;
    if (!landed.length) return;
    this.state.update(cx, { landed: [] });
    for (const then of landed) then(cx);
  }
}
