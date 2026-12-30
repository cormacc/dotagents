// The queue of the `ot` commands that change tasks. All copies of the mod share it,
// because two commands that change one file together can lose a change.
import { notify, run } from "herdr";
import { cardKey, projectId } from "./board-state.js";
import { popover } from "./host.js";
import { runOt } from "./ot.js";
import { parse } from "./state.js";
import { STALE } from "./store.js";

// The commands that no copy has started, the copy that runs each project's
// commands, and the copies to tell about a result.
const waiting = [];
const runners = new Map();
const copies = new Set();

async function drain(project) {
  let next;
  while ((next = waiting.findIndex(w => w.project === project)) >= 0) {
    const [request] = waiting.splice(next, 1);
    const result = parse(await runOt(request.args, request.root, request.machine));
    if (result.reason) notify({ title: "Org tasks", body: `Cannot ${request.what}: ${result.reason}`, level: "error" });
    for (const copy of [...copies]) copy.land(request, result);
  }
  runners.delete(project);
}

export class Writes {
  constructor(state) {
    this.state = state;
  }

  // `cx` belongs to this copy, so a result can redraw it from another copy's run.
  start(cx) {
    this.cx = cx;
    copies.add(this);
  }

  // The app ends the tasks of a closed copy, but not an `ot` that runs already.
  // known-limit: the next command of the project does not wait for that `ot`; revisit
  // if a layout switch during a write loses a change.
  close() {
    copies.delete(this);
    for (const [project, copy] of runners) if (copy === this) runners.delete(project);
  }

  // One `ot` at a time for each project. Hiding the widget does not stop what the
  // user asked for.
  run(cx) {
    for (const project of new Set(waiting.map(w => w.project))) {
      if (runners.has(project)) continue;
      runners.set(project, this);
      cx.spawn(() => drain(project));
    }
  }

  // May an event of `card` (`{ id, summary, project }`) still act? A reload can find
  // another project, with the same ids, before the next draw.
  known({ id, project }) {
    return Boolean(id) && project === projectId(this.state);
  }

  free(card) {
    return this.known(card) && !this.state.writes[cardKey(card.project, card.id)];
  }

  // Queue `ot` with `args`, and `words` that can look like options. The board draws
  // `change` until a reload confirms it. A `step` can wait behind another command of
  // its card. `then` gets the result in this copy, before the reload.
  add(cx, card, what, args, { words = [], change = {}, step = false, then = null } = {}) {
    if (!(step ? this.known(card) : this.free(card))) return;
    const { machine, model: { root }, writes } = this.state, key = cardKey(card.project, card.id);
    this.state.update(cx, { writes: { ...writes, [key]: { ...change, left: (writes[key]?.left ?? 0) + 1 } } });
    waiting.push({ key, what, then, by: this, project: card.project, root, machine,
                   // Without `--root`, `ot` changes a parent project when this one is gone.
                   args: [...args, "--root", root, "--format", "json", ...(words.length ? ["--", ...words] : [])] });
    // A popover can close at any time, which ends its tasks, so another copy runs it.
    if (popover()) run("org-tasks.write");
    else this.run(cx);
  }

  land({ key, by, then }, { model, reason }) {
    const { writes, landed } = this.state, own = by === this, { [key]: write, ...others } = writes;
    const left = own ? { ...(reason ? {} : write), left: write.left - 1 } : null;
    this.state.update(this.cx, { ...STALE,
      writes: !own ? writes : reason && !left.left ? others : { ...others, [key]: left },
      landed: own && then && !reason ? [...landed, cx => then(cx, model)] : landed });
  }

  // Run what waited for a result.
  sync(cx) {
    const { landed } = this.state;
    if (!landed.length) return;
    this.state.update(cx, { landed: [] });
    for (const then of landed) then(cx);
  }
}
