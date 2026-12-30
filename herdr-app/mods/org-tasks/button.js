// The tab-row button that shows and hides the board. It has the look of the
// Files and Changes buttons beside it (`panelButton` in the shipped sheet-tabs).
import { svg } from "gpui-kit";
import { h_flex } from "gpui-base";
import { layout, props, run } from "herdr";
import { nodeShown } from "./board-state.js";

// The tabs' height, so that the button lines up with them at the row's foot.
const TAB_HEIGHT = 35;

export function boardButton(t) {
  const id = props()?.block ?? "org-kanban";
  const on = nodeShown(layout(), id) === true;
  return h_flex().size_full().items_end()
    .child(h_flex().h(TAB_HEIGHT).items_center()
      .child(h_flex().id("org-kanban-button").h(28).px(9).gap(6).flex_none().items_center().rounded(7)
        .accessibility_label("Board").tooltip("Org tasks board")
        .text_size(12.5).when(on, el => el.bg(t.selected)).text_color(on ? t.foreground : t.muted)
        .hover(s => s.bg(t.hover)).on_mouse_down("left", (_e, cx) => cx.stop_propagation())
        .on_click(() => run("layout.toggle", { id }))
        .child(svg("mods/org-tasks/board.svg").size(14)).child("Board")));
}
