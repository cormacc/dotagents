// Draws the selected task's rows from the widget's state.
import { div } from "gpui-kit";
import { h_flex, v_flex } from "gpui-base";
import { keys, run } from "herdr";
import { PAD_Y } from "./block-size.js";
import { modeControl } from "./button.js";
import { hint, message, statusColor, where } from "./state.js";

function row(t, r) {
  const muted = s => div().text_color(t.muted).child(s);
  const text = h_flex().gap(6).min_w(0).flex_1()
    .when(r.role === "started" || r.role === "next", el => el.child(muted("...")))
    .child(div().flex_none().text_color(statusColor(t, r.status)).child(r.status))
    .child(div().truncate().text_color(r.current ? t.foreground : t.muted).child(r.label));
  return h_flex().id(`row-${r.role}-${r.id}`).w_full().gap(8)
    .child(text)
    .when(r.token != null, el => el.child(div().flex_none().text_color(t.muted).child(r.token)));
}

function lines(t, state) {
  const muted = s => div().text_color(t.muted).child(s);
  const m = state.model, text = message(state);
  if (text !== null) return [muted(text)];
  if (m.selection === "selected")
    return m.rows.map(r => r.role === "parent" ? muted(`Parent: ${r.summary}`).truncate() : row(t, r));
  if (m.selection === "stale") return [muted(`Stale selection: ${m.selectedId}`)];
  return [h_flex().gap(4).child(muted(`${m.total} tasks${m.counts.length ? ":" : ""}`))
    .children(m.counts.flatMap(({ count, status }, i) => [
      muted(`${i ? "/ " : ""}${count}`),
      div().text_color(statusColor(t, status)).child(status),
    ]))];
}

export function compactView(t, state, size) {
  const { pin, model } = state;
  const keyHint = hint(keys());
  const pinnedLocation = pin ? where(state) : null;
  // The key hint shares the title row, right-justified, so it costs no row of
  // its own and stays visible in every state. The title truncates first.
  const header = h_flex().id("org-tasks-title").w_full().gap(8).text_size(11)
    .child(div().min_w(0).flex_1().truncate().text_color(t.dim).child(model?.title ?? "Tasks"))
    .when(keyHint !== null, el => el.child(div().id("org-tasks-hint").flex_none().text_color(t.muted).child(keyHint)))
    // The rows around it answer a click too.
    .child(modeControl(t, state).on_mouse_down("left", (_e, cx) => cx.stop_propagation()));
  // The rows column keeps its natural height, so its size is what the block needs.
  const rows = v_flex().id("org-tasks-rows").flex_none().w_full().gap(2)
    .on_size_change(({ height }, cx) => size.fit(cx, height))
    .child(h_flex().id("org-tasks-pin").w_full().gap(8).text_color(t.muted)
      .on_click(() => run("org-tasks.pin"))
      .child(div().flex_none().child(pin ? "Pinned" : "Following"))
      .when(pinnedLocation !== null, el => el.child(div().min_w(0).truncate().tooltip(pinnedLocation)
        .child(pinnedLocation))))
    .child(v_flex().id("org-tasks-selection").w_full().gap(2)
      .on_click(() => run("org-tasks.select"))
      .child(header)
      .children(lines(t, state)));
  return v_flex().id("org-tasks").size_full().px(12).py(PAD_Y).text_size(12).overflow_hidden()
    .child(rows);
}
