// Draws what the task list and the board have in common: the frame with the keyboard, the
// title row and the foot row, and the star of the selected task.
import { div } from "gpui-kit";
import { Input, h_flex, v_flex } from "gpui-base";
import { release } from "./asks.js";
import { recordSize } from "./host.js";
import { message } from "./state.js";
import { titleView } from "./title-view.js";

const FOOT_HEIGHT = 28;

export const star = t => div().flex_none().text_color(t.accent).child("★");

function footView(t, { asking }, asks, hints) {
  const foot = h_flex().id("org-tasks-foot").flex_none().h(FOOT_HEIGHT).w_full().px(10).gap(8).items_center()
    .border_t(1).border_color(t.border).text_size(11.5);
  const text = (s, color) => div().min_w(0).truncate().text_color(color).child(s);
  if (asking?.kind === "text") return foot.child(div().flex_none().max_w("40%").truncate().text_color(t.muted).child(asking.label))
    .child(Input.new(asks.input).flex_1().h(22).px(6).rounded(5).border(1).border_color(t.accent).bg(t.background).text_size(12).text_color(t.foreground));
  if (asking?.text) return foot.child(text(`Remove "${asking.task.summary}": ${asking.text}? D or Enter removes, Esc cancels.`, t.blocked));
  if (asking?.kind === "place") return foot.child(text(`Move "${asking.task.summary}": j/k choose a place, then b before, a after, i inside. Esc cancels.`, t.foreground));
  return foot.child(text(hints, t.muted));
}

// `view` is the `Tasks` that gets the keys; `body` shows when there is a task model.
export function frameView(t, state, view, project, { id, hints, body }) {
  const { asking } = state, text = message(state);
  return v_flex().id(id).size_full().overflow_hidden().text_size(12.5).track_focus(view.asks.handle)
    .on_size_change((size, cx) => recordSize(state, cx, size))
    // The app gives this element the keyboard after the handlers of a press.
    .when(asking?.kind === "text", el => el.on_mouse_down("left", (_e, cx) => cx.timer.after(0, () => view.asks.focus())))
    .on_key_down((e, cx) => view.key(cx, e, asking))
    .on_key_up(e => release(e))
    .child(titleView(t, state, project, command => view.leave(command)))
    .child(text === null ? body : div().flex_1().px(10).text_color(t.muted).child(text))
    .child(footView(t, state, view.asks, hints));
}
