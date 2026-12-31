// What a user does on the kanban board: the current card, drags, card controls and the
// changes that follow, each one `ot` command. `board-view.js` draws it.
import { ScrollHandle } from "gpui-base";
import { ARCHIVE, DRAG_START, boardColumns, cardBeside, columnBeside, dropTarget, findCard, projectId } from "./board-state.js";
import { scaled, zoom } from "./host.js";
import { Tasks } from "./tasks.js";

const go = (beside, by) => (b, cx) => b.goTo(cx, beside(boardColumns(b.state), b.state.cursor, by));
const KEYS = {
  j: go(cardBeside, 1), k: go(cardBeside, -1), l: go(columnBeside, 1), h: go(columnBeside, -1),
  enter: b => b.leave("open-tree"), b: b => b.leave("open-tree"), escape: b => b.leave("collapse"),
};
const COMMANDS = { "shift-l": (b, cx, card) => b.shift(cx, card, 1), "shift-h": (b, cx, card) => b.shift(cx, card, -1) };
// The columns that `ot board` always gives. The app makes no scroll handle in a render.
const STATUSES = ["TODO", "STARTED", "WAITING", "DONE", "CANCELLED"];

// `card` is a card with the `project` that drew it.
export class Board extends Tasks {
  constructor(state, writes, asks) {
    super(state, writes, asks, { mode: "board", keys: KEYS, commands: COMMANDS, moves: ["j", "k", "h", "l"] });
    this.scroll = ScrollHandle.new();
    this.scrolls = Object.fromEntries(STATUSES.map(status => [status, ScrollHandle.new()]));
    // The last press became a drag, so its release is no click.
    this.dragged = false;
  }

  // The project, its columns, and the current card.
  shown() {
    const columns = boardColumns(this.state);
    return { project: projectId(this.state), columns, row: findCard(columns, this.state.cursor)?.card ?? null };
  }

  // The scroll areas show the current card when it changes. A reload that moves it does
  // not take back what the user scrolled.
  reveal(cx) {
    const { cursor, listed, revealed, scrolled } = this.state, at = findCard(boardColumns(this.state), cursor);
    if (!at) return;
    const { status, column, index } = at, other = listed !== revealed?.listed || cursor !== revealed.cursor;
    if (!other && status === revealed.status && index === revealed.index) return;
    const follow = other || !scrolled;
    if (follow) {
      this.scroll.scroll_to_item(column);
      this.scrolls[status].scroll_to_item(index);
    }
    this.state.update(cx, { revealed: { listed, cursor, status, index }, scrolled: !follow });
  }

  // The user moved a scroll area.
  wheel(cx) {
    this.state.update(cx, { scrolled: true });
  }

  goTo(cx, key) {
    if (key != null && findCard(boardColumns(this.state), key)) this.state.update(cx, { cursor: key, sought: null });
  }

  hover(cx, id, over) {
    if (over) this.state.update(cx, { hovered: id });
    else if (this.state.hovered === id) this.state.update(cx, { hovered: null });
  }

  press(cx, card, e) {
    this.dragged = false;
    // A reload can find another project, with the same ids, before the next draw.
    if (card.id && card.project === projectId(this.state) && this.writes.free(card)) this.state.update(cx, { drag: { ...card, from: e.position, at: null, over: null } });
  }

  click(cx, card) {
    if (!this.dragged) this.goTo(cx, card.key);
  }

  // What is under the pointer: a column's status, ARCHIVE or null.
  under(e, archive = false) {
    return dropTarget(scaled(e.local_position), scaled(e.bounds), { columns: boardColumns(this.state), scrolled: this.scroll.offset().x, archive });
  }

  // The dragged card as the board draws it, `{ status, card }`, with what is under
  // the pointer as `to`.
  target(e) {
    const found = findCard(boardColumns(this.state), this.state.drag.key);
    return { ...found, to: this.under(e, Boolean(found?.card.archivable)) };
  }

  move(cx, e) {
    const { drag } = this.state;
    if (!drag) return;
    // The release happened outside the window.
    if (e.pressed_button !== "left") return this.state.update(cx, { drag: null });
    if (!drag.at && Math.hypot(e.position.x - drag.from.x, e.position.y - drag.from.y) < DRAG_START * zoom()) return;
    this.dragged = true;
    this.state.update(cx, { drag: { ...drag, at: scaled(e.local_position), over: this.target(e).to } });
  }

  release(cx, e) {
    const { drag } = this.state;
    if (!drag) {
      // A scroll bar takes the press, so only its release shows here.
      if (this.under(e)) this.wheel(cx);
      return;
    }
    // The card as it is now: a reload can land during the drag.
    const { status, card, to } = drag.at ? this.target(e) : {};
    this.state.update(cx, { drag: null });
    if (!card || !to || to === status) return;
    const dropped = { ...card, project: drag.project };
    if (to === ARCHIVE) this.archive(cx, dropped);
    else this.put(cx, dropped, to);
  }

  // When `ot` refuses, the card is the current one again, unless the user moves first.
  archive(cx, card) {
    if (card.key === this.state.cursor) this.state.update(cx, { sought: card.key });
    super.archive(cx, card, cx => this.state.sought === card.key && this.state.update(cx, { sought: null }));
  }

  // Move the card `by` columns from the one that the board draws it in.
  shift(cx, card, by) {
    const columns = boardColumns(this.state), to = columns[findCard(columns, card.key).column + by]?.status;
    if (!to) return;
    this.put(cx, card, to, true);
    this.state.update(cx, { scrolled: false });
  }

  put(cx, card, to, step = false) {
    this.writes.add(cx, card, `move "${card.summary}" to ${to}`, ["status", card.id, to], { change: { status: to }, step });
  }
}
