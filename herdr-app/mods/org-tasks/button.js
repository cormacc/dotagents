// The buttons that expand and collapse the widget.
import { div, svg } from "gpui-kit";
import { h_flex } from "gpui-base";
import { run } from "herdr";
import { isExpanded, live } from "./host.js";

// The tabs' height, so that the button lines up with them at the row's foot.
const TAB_HEIGHT = 35;

// The tab row's button. It has the look of the Files and Changes buttons beside it
// (`panelButton` in the shipped sheet-tabs).
export function boardButton(t) {
  const on = live() && isExpanded();
  return h_flex().size_full().items_end()
    .child(h_flex().h(TAB_HEIGHT).items_center()
      .child(h_flex().id("org-kanban-button").h(28).px(9).gap(6).flex_none().items_center().rounded(7)
        .accessibility_label("Board").tooltip("Org tasks board")
        .text_size(12.5).when(on, el => el.bg(t.selected)).text_color(on ? t.foreground : t.muted)
        .hover(s => s.bg(t.hover)).on_mouse_down("left", (_e, cx) => cx.stop_propagation())
        .on_click(() => run("org-tasks.board"))
        .child(svg("mods/org-tasks/board.svg").size(14)).child("Board")));
}

// The control in the widget's own title row.
export function modeControl(t, { expanded }) {
  return div().id("org-tasks-mode").flex_none().px(6).rounded(5).cursor_pointer()
    .text_color(t.muted).hover(s => s.bg(t.hover).text_color(t.foreground))
    .tooltip(expanded ? "Show the selected task only" : "Show the kanban board")
    // The rows around it answer a click too.
    .on_mouse_down("left", (_e, cx) => cx.stop_propagation())
    .on_click(() => run("org-tasks.board")).child(expanded ? "Collapse" : "Expand");
}
