// The state of the widget: all that its parts decide from and draw, in one object.
// The parts keep nothing else, except handles of the app such as a folder watch.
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

  // The board shows, not the compact rows.
  expanded = false;
  // The block's px that fits the rows, and whether the layout has had it.
  px = null;
  settled = false;
  // The window's shape, and the board's share of the height that the layout does
  // not have yet, or null.
  shape = null;
  share = null;

  // The board's size, px at zoom 1; it is known after the first layout.
  size = { width: 0, height: 0 };
  hovered = null;
  // { project, id, summary, from, at, over }: `at` is null until the press is a drag.
  drag = null;
  // Changes that no reload has confirmed yet, by `cardKey`.
  writes = {};
  // The `ot` commands that have not ended.
  queue = [];

  // The only way to change the state: it draws again when a value is new, so give a
  // new object instead of a changed one. The app refuses this in a render.
  update(cx, changes) {
    const changed = Object.keys(changes).some(k => this[k] !== changes[k]);
    Object.assign(this, changes);
    if (changed) cx.notify();
  }
}

// What the pointer does on the board ends when the board changes under it.
export const RELEASED = { drag: null, hovered: null };
