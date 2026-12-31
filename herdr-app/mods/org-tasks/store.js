// The state of the widget: all that its parts decide from and draw, in one object.
// The parts keep nothing else, except handles of the app such as a folder watch.
import { holds } from "./tree-state.js";

export class State {
  // The project: its folder and machine, or the reason why there is none.
  dir = null;
  machine = null;
  reason = null;
  // The last `ot` result, or null.
  model = null;
  // `{ root, machine }` while the widget does not follow the focus.
  // known-limit: pins are view-local; revisit if cross-widget synchronisation is required.
  pin = null;
  // The terminal last seen, and a project that must hold for one more poll.
  source = null;
  candidate = null;
  // The run in flight, whose result is the only one that installs.
  busy = null;
  // This copy did not show when it had to read the tasks.
  missed = true;

  // What shows: "compact", "board" or "tree".
  mode = "compact";
  // The block's px that fits the rows, and whether the layout has had it.
  px = null;
  settled = false;
  // The window's shape, and the board's share of the height that the layout does
  // not have yet, or null.
  shape = null;
  share = null;

  // The size of the board or the list, px at zoom 1; it is known after the first layout.
  size = { width: 0, height: 0 };
  hovered = null;
  // { project, id, summary, from, at, over }: `at` is null until the press is a drag.
  drag = null;

  // The project whose rows the cursor is in.
  listed = null;
  // The keys of the expanded rows, the cursor's row and its place in the visible rows.
  expanded = {};
  cursor = null;
  place = -1;
  // The id of the task that gets the cursor when a reload has it.
  sought = null;
  // The cursor that the scroll areas follow already.
  seen = { listed: null, cursor: null, place: -1 };
  // The part of the details that a scroll shows.
  anchor = { y: 0, height: 1 };
  // What the foot row asks about `task`, a row with its `project`: { task, kind } with
  // the kind "text" (also `label` and `then`), "place", or "remove" (also what `holds`
  // compares: `expanded` and `writes` from the key D, `subtree` from the start of the
  // preview; and `text`, its result). `holds` has the rules that end it.
  asking = null;
  // The user went to another view after the foot row began to ask.
  left = false;
  // The terminal of `ot edit`, and whether the app has listed it.
  editor = null;
  // The list takes the keyboard when it shows.
  wantsKeys = false;

  // The commands of all copies that this copy's model does not have yet, in order.
  writes = [];
  // What runs after a command of this copy.
  landed = [];

  // The only way to change the state: it draws again when a value is new, so give a
  // new object instead of a changed one. The app refuses this in a render. A question
  // goes with the change that ends it.
  update(cx, changes) {
    const changed = Object.keys(changes).some(k => this[k] !== changes[k]);
    Object.assign(this, changes);
    if (this.asking && !holds(this)) this.asking = null;
    if (changed) cx.notify();
  }
}

// What the pointer does on the board, and the confirmation of a removal, end when the
// user leaves the view and when another project comes.
export const RELEASED = { drag: null, hovered: null, left: true };
// The tasks must be read again. No run in flight can install.
export const STALE = { missed: true, busy: null };
