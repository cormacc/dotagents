// What a user does on the kanban board: drags, card controls and the changes that
// follow, each one `ot` command. `board-view.js` draws it.
import { ScrollHandle } from "gpui-base";
import { ARCHIVE, DRAG_START, boardColumns, dropTarget, findCard, projectId } from "./board-state.js";
import { scaled, zoom } from "./host.js";

// `card` is `{ id, summary, project }`, with the project that drew it.
export class Board {
  constructor(state, writes) {
    this.state = state;
    this.writes = writes;
    this.scroll = ScrollHandle.new();
  }

  hover(cx, id, over) {
    if (over) this.state.update(cx, { hovered: id });
    else if (this.state.hovered === id) this.state.update(cx, { hovered: null });
  }

  press(cx, card, e) {
    // A reload can find another project, with the same ids, before the next draw.
    if (card.id && card.project === projectId(this.state) && this.writes.free(card)) this.state.update(cx, { drag: { ...card, from: e.position, at: null, over: null } });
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
    else this.writes.add(cx, dropped, `move "${card.summary}" to ${to}`, ["status", card.id, to], { change: { status: to } });
  }

  select(cx, card) {
    this.writes.add(cx, card, `select "${card.summary}"`, ["select", card.id]);
  }

  archive(cx, card) {
    this.writes.add(cx, card, `archive "${card.summary}"`, ["archive", card.id], { change: { archive: true } });
  }
}
