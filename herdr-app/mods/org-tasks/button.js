// The buttons that expand and collapse the widget.
import { div, svg } from "gpui-kit";
import { h_flex } from "gpui-base";
import { run } from "herdr";
import { isExpanded, live, view } from "./host.js";

// The tabs' height, so that the button lines up with them at the row's foot.
const TAB_HEIGHT = 35;

// The tab row's button. It has the look of the Files and Changes buttons beside it
// (`panelButton` in the shipped sheet-tabs).
export function boardButton(t) {
  const on = live() && isExpanded() && view() === "board";
  return h_flex().size_full().items_end()
    .child(h_flex().h(TAB_HEIGHT).items_center()
      .child(h_flex().id("org-kanban-button").h(28).px(9).gap(6).flex_none().items_center().rounded(7)
        .accessibility_label("Board").tooltip("Org tasks board")
        .text_size(12.5).when(on, el => el.bg(t.selected)).text_color(on ? t.foreground : t.muted)
        .hover(s => s.bg(t.hover)).on_mouse_down("left", (_e, cx) => cx.stop_propagation())
        .on_click(() => run("org-tasks.board"))
        .child(svg("mods/org-tasks/board.svg").size(14)).child("Board")));
}

// A control in a title row; `on` highlights it.
export function titleControl(t, id, label, tooltip, action, on = false) {
  return div().id(id).flex_none().px(6).rounded(5).cursor_pointer()
    .text_color(on ? t.foreground : t.muted).when(on, el => el.bg(t.selected)).hover(s => s.bg(t.hover).text_color(t.foreground))
    // The rows around it answer a click too.
    .tooltip(tooltip).on_mouse_down("left", (_e, cx) => cx.stop_propagation())
    .on_click((_e, cx) => action(cx)).child(label);
}

// A control on a card or in the details of a task.
export function control(t, id, label, action) {
  return div().id(id).flex_none().px(6).py(1).rounded(5).text_size(11).bg(t.popover).border(1).border_color(t.border)
    .text_color(t.muted).hover(s => s.bg(t.hover).text_color(t.foreground)).cursor_pointer()
    .on_mouse_down("left", (_e, cx) => cx.stop_propagation())
    .on_click((_e, cx) => action(cx)).child(label);
}

export function modeControl(t, { mode }) {
  const compact = mode === "compact";
  return titleControl(t, "org-tasks-mode", compact ? "Expand" : "Collapse", compact ? "Show the task list or the board" : "Show the selected task only",
                      () => run(compact ? "org-tasks.expand" : "org-tasks.collapse"));
}
