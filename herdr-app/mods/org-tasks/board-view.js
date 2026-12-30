// Draws the kanban board of a project's top-level tasks from the widget's state.
import { div } from "gpui-kit";
import { h_flex, v_flex } from "gpui-base";
import { ARCHIVE, ARCHIVE_HEIGHT, TITLE_HEIGHT, boardColumns, cardKey, columnWidth, findCard, projectId } from "./board-state.js";
import { modeControl } from "./button.js";
import { message, statusColor, where } from "./state.js";

const TITLE_LINE = 17;
const TITLE_LINES = 3;
// Every card has this row, so that the hover controls in it never move a card.
const FACTS_HEIGHT = 20;

function control(t, id, label, action) {
  return div().id(id).flex_none().px(6).py(1).rounded(5).text_size(11).bg(t.popover).border(1).border_color(t.border)
    .text_color(t.muted).hover(s => s.bg(t.hover).text_color(t.foreground)).cursor_pointer()
    .on_mouse_down("left", (_e, cx) => cx.stop_propagation())
    .on_click((_e, cx) => action(cx)).child(label);
}

function cardView(t, state, board, project, card) {
  const { id, summary } = card, drawn = { id, summary, project };
  const busy = Boolean(state.writes[cardKey(project, id)]), dragging = Boolean(state.drag?.at);
  const controls = id && !busy && !dragging && state.hovered === id;
  const fact = text => div().flex_none().child(text);
  return v_flex().id(`card-${id}`).flex_none().w_full().px(9).py(7).gap(4).rounded(7)
    .bg(t.surface).border(1).border_color(card.selected ? t.accent : t.border)
    .when(busy || (dragging && state.drag.id === id), el => el.opacity(0.5))
    .on_mouse_down("left", (e, cx) => board.press(cx, drawn, e))
    .on_hover((over, cx) => board.hover(cx, id, over))
    .child(div().id(`title-${id}`).w_full().line_height(`${TITLE_LINE}px`).max_h(TITLE_LINE * TITLE_LINES).overflow_hidden()
      .text_color(t.foreground).tooltip(summary).child(summary))
    .child(h_flex().h(FACTS_HEIGHT).w_full().gap(6).items_center().overflow_hidden().text_size(11).text_color(t.muted)
      .when(Boolean(card.priority), el => el.child(fact(card.priority)))
      .when(card.tags.length > 0, el => el.child(div().min_w(0).truncate().child(card.tags.join(" "))))
      .when(Boolean(card.progressText), el => el.child(fact(card.progressText)))
      .when(card.blocked, el => el.child(fact("blocked").text_color(t.blocked)))
      .when(controls, el => el.child(div().flex_1())
        .when(!card.selected, el => el.child(control(t, `select-${id}`, "Select", cx => board.select(cx, drawn))))
        .when(card.archivable, el => el.child(control(t, `archive-${id}`, "Archive", cx => board.archive(cx, drawn))))));
}

function columnView(t, state, board, project, { status, cards }, width) {
  return v_flex().id(`column-${status}`).flex_none().w(width).h_full()
    .when(state.drag?.over === status, el => el.bg(t.selected))
    .child(h_flex().flex_none().h(28).px(10).gap(6).items_center().text_size(11.5).font_medium()
      .child(div().text_color(statusColor(t, status)).child(status))
      .child(div().text_color(t.muted).child(String(cards.length))))
    .child(v_flex().id(`cards-${status}`).flex_1().min_h(0).px(6).pb(8).gap(6)
      .overflow_y_scrollbar().mode("hover").children(cards.map(c => cardView(t, state, board, project, c))));
}

function titleView(t, state, project) {
  const { model, pin, machine } = state;
  return h_flex().flex_none().h(TITLE_HEIGHT).px(10).gap(8).items_center().text_size(11.5).text_color(t.muted)
    .child(div().min_w(0).flex_1().truncate().child(`${model?.title ?? "Board"}${machine ? ` on ${machine}` : ""}`))
    .child(div().id("org-kanban-pin").flex_none().px(6).rounded(5).cursor_pointer()
      .text_color(pin ? t.foreground : t.muted).hover(s => s.bg(t.hover))
      .tooltip(pin ? `Pinned to ${where(state)}. Click to follow the focused terminal.` : "Click to pin this project.")
      .on_click((_e, cx) => project.togglePin(cx))
      .child(pin ? "Pinned" : "Following"))
    .child(modeControl(t, state));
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

function archiveZone(t, over) {
  return h_flex().id("org-kanban-archive").flex_none().h(ARCHIVE_HEIGHT).w_full()
    .items_center().justify_center().border_t(1).border_color(t.border)
    .bg(over ? t.selected : t.raised).text_color(over ? t.foreground : t.muted).child("Archive");
}

export function boardView(t, state, board, project) {
  const { drag, size } = state, text = message(state), columns = boardColumns(state), id = projectId(state);
  const width = columnWidth(size.width, columns.length);
  return v_flex().id("org-kanban").relative().size_full().overflow_hidden().text_size(12.5)
    .on_size_change((size, cx) => board.resize(cx, size))
    .on_window_mouse_move((e, cx) => board.move(cx, e))
    .on_window_mouse_up("left", (e, cx) => board.release(cx, e))
    .child(titleView(t, state, project))
    .when(text !== null, el => el.child(div().px(10).text_color(t.muted).child(text)))
    .when(text === null, el => el.child(div().id("org-kanban-columns").flex_1().min_h(0).w_full()
      .overflow_x_scrollbar().track_scroll(board.scroll)
      .child(h_flex().h_full().items_stretch().children(columns.map(c => columnView(t, state, board, id, c, width))))))
    .when(Boolean(drag?.at && findCard(columns, drag.id)?.card.archivable), el => el.child(archiveZone(t, drag.over === ARCHIVE)))
    .when(Boolean(drag?.at), el => el.child(ghost(t, state)));
}
