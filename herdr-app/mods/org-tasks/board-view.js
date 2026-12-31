// Draws the kanban board of a project's top-level tasks from the widget's state.
import { div } from "gpui-kit";
import { h_flex, v_flex } from "gpui-base";
import { ARCHIVE, ARCHIVE_HEIGHT, columnWidth, findCard } from "./board-state.js";
import { control } from "./button.js";
import { frameView, star } from "./frame-view.js";
import { statusColor } from "./state.js";

const TITLE_LINE = 17;
const TITLE_LINES = 3;
// Every card has this row, so that the hover controls in it never move a card.
const FACTS_HEIGHT = 20;

const HINTS = "j/k card   h/l column   H/L move   Enter list   s select   n/N new   r retitle   A archive   e edit   p plan   Esc close";

function cardView(t, state, board, focused, project, card) {
  const { key, id, summary } = card, drawn = { ...card, project }, here = key === state.cursor;
  // A press on a control starts no drag of its card, and the keyboard needs the press too.
  const stay = (_e, cx) => { cx.stop_propagation(); board.asks.focus(); };
  const busy = !board.writes.free(drawn), dragging = Boolean(state.drag?.at);
  const controls = id && !busy && !dragging && state.hovered === id;
  const fact = text => div().flex_none().child(text);
  return v_flex().id(`card-${key}`).flex_none().w_full().px(9).py(7).gap(4).rounded(7)
    .bg(here ? t.selected : t.surface).border(1).border_color(here && focused ? t.accent : t.border)
    .when(busy || (dragging && state.drag.key === key), el => el.opacity(0.5))
    .on_mouse_down("left", (e, cx) => board.press(cx, drawn, e))
    .on_click((_e, cx) => board.click(cx, drawn))
    .on_hover((over, cx) => board.hover(cx, id, over))
    .child(h_flex().w_full().gap(5).items_start().line_height(`${TITLE_LINE}px`).when(card.selected, el => el.child(star(t)))
      .child(div().id(`title-${key}`).min_w(0).flex_1().max_h(TITLE_LINE * TITLE_LINES).overflow_hidden()
        .text_color(t.foreground).tooltip(summary).child(summary)))
    .child(h_flex().h(FACTS_HEIGHT).w_full().gap(6).items_center().overflow_hidden().text_size(11).text_color(t.muted)
      .when(Boolean(card.priority), el => el.child(fact(card.priority)))
      .when(card.tags.length > 0, el => el.child(div().min_w(0).truncate().child(card.tags.join(" "))))
      .when(Boolean(card.progressText), el => el.child(fact(card.progressText)))
      .when(card.blocked, el => el.child(fact("blocked").text_color(t.blocked)))
      .when(controls, el => el.child(div().flex_1())
        .when(!card.selected, el => el.child(control(t, `select-${id}`, "Select", cx => board.select(cx, drawn)).on_mouse_down("left", stay)))
        .when(card.archivable, el => el.child(control(t, `archive-${id}`, "Archive", cx => board.archive(cx, drawn)).on_mouse_down("left", stay)))));
}

function columnView(t, state, board, focused, project, { status, cards }, width) {
  return v_flex().id(`column-${status}`).flex_none().w(width).h_full()
    .when(state.drag?.over === status, el => el.bg(t.selected))
    .child(h_flex().flex_none().h(28).px(10).gap(6).items_center().text_size(11.5).font_medium()
      .child(div().text_color(statusColor(t, status)).child(status))
      .child(div().text_color(t.muted).child(String(cards.length))))
    .child(v_flex().id(`cards-${status}`).flex_1().min_h(0).px(6).pb(8).gap(6)
      .overflow_y_scrollbar().mode("hover").track_scroll(board.scrolls[status]).children(cards.map(c => cardView(t, state, board, focused, project, c))));
}

// The dragged title, beside the pointer on the side that has more room: the
// block clips what goes past its edge.
function ghost(t, { size: { width, height }, drag: { at, summary } }) {
  return div().id("org-kanban-ghost").absolute()
    .when(at.x < width / 2, el => el.left(at.x + 10)).when(at.x >= width / 2, el => el.right(width - at.x + 10))
    .when(at.y < height / 2, el => el.top(at.y + 10)).when(at.y >= height / 2, el => el.bottom(height - at.y + 10))
    .max_w(220).px(9).py(5).rounded(7).truncate().bg(t.popover).border(1).border_color(t.accent)
    .text_color(t.foreground).child(summary);
}

// It covers the foot row, which can hold a text field with the keyboard. The colour of an
// element can let what is under it show, but that of a terminal does not.
function archiveZone(t, over) {
  return div().absolute().left(0).bottom(0).h(ARCHIVE_HEIGHT).w_full().bg(t.background)
    .child(h_flex().id("org-kanban-archive").size_full().items_center().justify_center().border_t(1).border_color(t.border)
      .bg(over ? t.selected : t.raised).text_color(over ? t.foreground : t.muted).child("Archive"));
}

export function boardView(t, state, board, project) {
  const { drag, size } = state, { columns, project: drawn } = board.shown(), focused = board.asks.handle.is_focused();
  const width = columnWidth(size.width, columns.length);
  // The columns are its children, because a scroll handle reveals only those.
  const body = h_flex().id("org-kanban-columns").flex_1().min_h(0).w_full().items_stretch()
    .overflow_x_scrollbar().track_scroll(board.scroll).children(columns.map(c => columnView(t, state, board, focused, drawn, c, width)));
  return frameView(t, state, board, project, { id: "org-kanban", hints: HINTS, body }).relative()
    .on_scroll_wheel((_e, cx) => board.wheel(cx))
    .on_window_mouse_move((e, cx) => board.move(cx, e))
    .on_window_mouse_up("left", (e, cx) => board.release(cx, e))
    .when(Boolean(drag?.at && findCard(columns, drag.key)?.card.archivable), el => el.child(archiveZone(t, drag.over === ARCHIVE)))
    .when(Boolean(drag?.at), el => el.child(ghost(t, state)));
}
