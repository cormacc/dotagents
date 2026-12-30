// What a user does on the kanban board: drags, card controls and the writes that
// follow, each one `ot` command. `board-view.js` draws it.
import { ScrollHandle } from "gpui-base";
import { notify } from "herdr";
import { ARCHIVE, DRAG_START, boardColumns, cardKey, dropTarget, findCard, projectId } from "./board-state.js";
import { zoom } from "./host.js";
import { runOt } from "./ot.js";
import { parse } from "./state.js";

// Event positions and sizes are window px; this gives them as px at zoom 1.
const scaled = box => Object.fromEntries(["x", "y", "width", "height"].filter(k => k in box).map(k => [k, box[k] / zoom()]));

// `card` is `{ id, summary, project }`, with the project that drew it.
export class Board {
  constructor(state, project) {
    this.state = state;
    this.project = project;
    this.scroll = ScrollHandle.new();
  }

  resize(cx, size) {
    this.state.update(cx, { size: scaled(size) });
  }

  hover(cx, id, over) {
    if (over) this.state.update(cx, { hovered: id });
    else if (this.state.hovered === id) this.state.update(cx, { hovered: null });
  }

  // May an event of `card` still act? A reload can find another project, with the
  // same ids, before the next draw.
  free({ id, project }) {
    return id && project === projectId(this.state) && !this.state.writes[cardKey(project, id)];
  }

  press(cx, card, e) {
    if (this.free(card)) this.state.update(cx, { drag: { ...card, from: e.position, at: null, over: null } });
  }

  // The dragged card as the board draws it, `{ status, card }`, with what is under
  // the pointer as `to`.
  target(e) {
    const columns = boardColumns(this.state), found = findCard(columns, this.state.drag.id);
    return { ...found, to: dropTarget(scaled(e.local_position), scaled(e.bounds), {
      columns, scrolled: this.scroll.offset().x, archive: Boolean(found?.card.archivable) }) };
  }

  move(cx, e) {
    const { drag } = this.state;
    if (!drag) return;
    // The release happened outside the window.
    if (e.pressed_button !== "left") return this.state.update(cx, { drag: null });
    if (!drag.at && Math.hypot(e.position.x - drag.from.x, e.position.y - drag.from.y) < DRAG_START * zoom()) return;
    this.state.update(cx, { drag: { ...drag, at: scaled(e.local_position), over: this.target(e).to } });
  }

  release(cx, e) {
    const { drag } = this.state;
    if (!drag) return;
    // The card as it is now: a reload can land during the drag.
    const { status, card, to } = drag.at ? this.target(e) : {};
    this.state.update(cx, { drag: null });
    if (!card || !to || to === status) return;
    const dropped = { id: card.id, summary: card.summary, project: drag.project };
    if (to === ARCHIVE) this.archive(cx, dropped);
    else this.write(cx, dropped, `move "${card.summary}" to ${to}`, ["status", card.id, to], { status: to });
  }

  select(cx, card) {
    this.write(cx, card, `select "${card.summary}"`, ["select", card.id], {});
  }

  archive(cx, card) {
    this.write(cx, card, `archive "${card.summary}"`, ["archive", card.id], { archive: true });
  }

  // Queue one `ot` write for a card and draw `change` until a reload confirms it.
  write(cx, card, what, args, change) {
    if (!this.free(card)) return;
    const { machine, model: { root }, writes, queue } = this.state, { id, project } = card;
    const key = cardKey(project, id), waits = queue.some(w => w.project === project);
    // Without `--root`, `ot` changes a parent project when this one is gone.
    const request = { key, project, what, args: [...args, "--root", root, "--format", "json"], root, machine };
    this.state.update(cx, { writes: { ...writes, [key]: { ...change, done: false } }, queue: [...queue, request] });
    if (!waits) cx.spawn(cx => this.runWrites(cx, project));
  }

  // One `ot` at a time for a project: two that change one file together can lose
  // a change. Hiding the widget does not stop what the user asked for.
  // known-limit: the end of the View, as at a quit, drops the writes that wait.
  async runWrites(cx, project) {
    let request;
    while ((request = this.state.queue.find(w => w.project === project))) {
      const { key, what, args, root, machine } = request;
      const { reason } = parse(await runOt(args, root, machine));
      const { [key]: write, ...others } = this.state.writes;
      this.state.update(cx, { queue: this.state.queue.filter(w => w !== request),
                              writes: reason ? others : { ...others, [key]: { ...write, done: true } } });
      if (reason) notify({ title: "Org tasks", body: `Cannot ${what}: ${reason}`, level: "error" });
      this.project.reload(cx);
    }
  }
}
