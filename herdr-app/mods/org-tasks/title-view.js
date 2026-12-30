// Draws the title row of the board and of the task list.
import { div } from "gpui-kit";
import { h_flex } from "gpui-base";
import { run } from "herdr";
import { TITLE_HEIGHT } from "./board-state.js";
import { modeControl, titleControl } from "./button.js";
import { popover } from "./host.js";
import { where } from "./state.js";

function viewControl(t, name, label, mode) {
  return titleControl(t, `org-tasks-view-${name}`, label, `Show the ${label.toLowerCase()}`, () => run(`org-tasks.open-${name}`), mode === name);
}

// `leave` closes the popover with a command for the widget.
export function titleView(t, state, project, leave) {
  const { model, pin, machine, mode } = state;
  const widget = () => [
    viewControl(t, "tree", "List", mode), viewControl(t, "board", "Board", mode),
    titleControl(t, "org-kanban-pin", pin ? "Pinned" : "Following",
      pin ? `Pinned to ${where(state)}. Click to follow the focused terminal.` : "Click to pin this project.", cx => project.togglePin(cx))
      .when(Boolean(pin), el => el.text_color(t.foreground)),
    ...(mode === "tree" ? [titleControl(t, "org-tasks-pop-out", "Pop out", "Show the list in a dialog", () => run("org-tasks.select"))] : []),
    modeControl(t, state),
  ];
  const dialog = () => [
    titleControl(t, "org-tasks-dock", "Dock", "Show the list in the widget", () => leave("open-tree")),
    titleControl(t, "org-tasks-close", "Close", "Close the list (Esc)", () => leave("collapse")),
  ];
  return h_flex().flex_none().h(TITLE_HEIGHT).w_full().px(10).gap(8).items_center().text_size(11.5).text_color(t.muted)
    .child(div().min_w(0).flex_1().truncate().child(`${model?.title ?? "Tasks"}${machine ? ` on ${machine}` : ""}`))
    .children(popover() ? dialog() : widget());
}
