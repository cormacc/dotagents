// Draws the task list and the details of the task under its cursor.
import { div, svg } from "gpui-kit";
import { Input, TextView, h_flex, v_flex } from "gpui-base";
import { control } from "./button.js";
import { recordSize } from "./host.js";
import { message, statusColor } from "./state.js";
import { titleView } from "./title-view.js";

// From this width the details are beside the list, not under it.
const WIDE = 900;
// The list's part of the width or the height.
const LIST_PART = "45%";
const ROW_HEIGHT = 26;
const FOOT_HEIGHT = 28;
const INDENT = 16;
const LABEL_WIDTH = 78;

const HINTS = "j/k move   Enter open   l/h status   s select   n/N new   r retitle   m move   D remove   A archive   e edit   p plan   b board   Esc close";

function rowView(t, state, list, row, project, focused) {
  const { key, status, summary, priority, depth, parent, progressText, blocked, selected } = row;
  const here = key === state.cursor, open = Boolean(state.expanded[key]);
  const faint = state.model.selectedId !== null && !row.emphasis;
  const fact = (text, color) => div().flex_none().text_size(11).text_color(color).child(text);
  return h_flex().id(`task-${key}`).flex_none().h(ROW_HEIGHT).w_full().pl(depth * INDENT).pr(10).items_center()
    .border_l(2).border_color(here && focused ? t.accent : "#00000000")
    .when(here, el => el.bg(t.selected)).when(!here, el => el.hover(s => s.bg(t.hover)))
    .when(!list.writes.free({ id: row.id, project }), el => el.opacity(0.5))
    .on_click((_e, cx) => list.goTo(cx, key))
    .child(h_flex().id(`toggle-${key}`).flex_none().w(24).h_full().items_center().justify_center()
      .when(parent, el => el.cursor_pointer().on_click((_e, cx) => { cx.stop_propagation(); list.toggle(cx, key); })
        .child(svg(`mods/org-tasks/chevron-${open ? "down" : "right"}.svg`).size(12).text_color(t.dim))))
    .child(h_flex().min_w(0).flex_1().gap(7).items_center()
      .child(div().flex_none().text_size(11).text_color(statusColor(t, status)).child(status))
      .when(Boolean(priority), el => el.child(fact(priority, t.muted)))
      .when(selected, el => el.child(div().flex_none().text_color(t.accent).child("★")))
      .child(div().min_w(0).flex_1().truncate().text_color(faint ? t.muted : t.foreground).child(summary))
      .when(Boolean(progressText), el => el.child(fact(progressText, t.muted)))
      .when(blocked, el => el.child(fact("blocked", t.muted))));
}

function factView(t, list, { label, text, url }, project, i) {
  return h_flex().w_full().gap(8).items_start().text_size(12)
    .child(div().flex_none().w(LABEL_WIDTH).text_color(t.muted).child(label))
    .child(div().id(`fact-${i}`).min_w(0).flex_1().text_color(url ? t.accent : t.foreground)
      .when(Boolean(url), el => el.cursor_pointer().hover(s => s.underline()).on_click((_e, cx) => list.open(cx, url, project)))
      .child(text));
}

function detailsView(t, { anchor }, list, drawn) {
  const { row, project } = drawn;
  const area = v_flex().id("org-tasks-details").relative().size_full().px(14).py(10).gap(8)
    .overflow_y_scrollbar().mode("hover").track_scroll(list.details)
    // A scroll by key moves to this child, so it stays the first one.
    .child(div().absolute().left(0).top(anchor.y).w(1).h(anchor.height));
  if (!row) return area;
  const facts = [[row.status, statusColor(t, row.status)], [row.priority, t.muted], [row.tags.join(" "), t.muted], [row.idPrefix, t.dim]].filter(([text]) => text);
  const controls = [["select", row.selected ? "Deselect" : "Select", row.id, (cx, task) => list.select(cx, task)], ["edit", "Edit", row.id, (cx, task) => list.edit(cx, project, task.id)],
                    ["plan", "Plan", row.plan, (cx, task) => list.plan(cx, task)], ["archive", "Archive", row.archivable, (cx, task) => list.archive(cx, task)]];
  return area
    .child(div().flex_none().w_full().text_size(15).font_semibold().text_color(t.foreground).child(row.summary))
    .child(h_flex().flex_none().flex_wrap().gap(8).items_center().text_size(11)
      .children(facts.map(([text, color]) => div().text_color(color).child(text)))
      .children(controls.filter(c => c[2]).map(([id, label, , action]) => control(t, `org-tasks-${id}`, label, cx => list.act(cx, drawn, action)))))
    .child(v_flex().flex_none().w_full().gap(3).children(row.facts.map((f, i) => factView(t, list, f, project, i))))
    .when(row.markdown !== "", el => el.child(div().flex_none().w_full().pt(8).border_t(1).border_color(t.border).text_size(12.5).text_color(t.foreground)
      .on_mouse_up("left", (_e, cx) => list.endRead(cx))
      .child(TextView.markdown(`body-${row.key}`, row.markdown).selectable(true).raw_html(false)
        .on_selection_change(s => list.markText(s)).on_link_click((url, cx) => list.open(cx, url, project)))));
}

function footView(t, { asking }, list) {
  const foot = h_flex().id("org-tasks-foot").flex_none().h(FOOT_HEIGHT).w_full().px(10).gap(8).items_center()
    .border_t(1).border_color(t.border).text_size(11.5);
  const text = (s, color) => div().min_w(0).truncate().text_color(color).child(s);
  if (asking?.kind === "text") return foot.child(div().flex_none().max_w("40%").truncate().text_color(t.muted).child(asking.label))
    .child(Input.new(list.asks.input).flex_1().h(22).px(6).rounded(5).border(1).border_color(t.accent).bg(t.background).text_size(12).text_color(t.foreground));
  if (asking?.text) return foot.child(text(`Remove "${asking.task.summary}": ${asking.text}? D or Enter removes, Esc cancels.`, t.blocked));
  if (asking?.kind === "place") return foot.child(text(`Move "${asking.task.summary}": j/k choose a place, then b before, a after, i inside. Esc cancels.`, t.foreground));
  return foot.child(text(HINTS, t.muted));
}

export function listView(t, state, list, project) {
  const text = message(state), wide = state.size.width >= WIDE, focused = list.handle.is_focused();
  const { asking } = state, rows = list.rows(), drawn = list.drawn = list.shown();
  const listPart = v_flex().id("org-tasks-rows-list").size_full().py(4).overflow_y_scrollbar().mode("hover").track_scroll(list.scroll)
    .children(rows.map(r => rowView(t, state, list, r, drawn.project, focused)))
    .when(rows.length === 0, el => el.child(div().px(10).text_color(t.muted).child("No tasks. Press n for a new one.")));
  const body = (wide ? h_flex().items_stretch() : v_flex()).flex_1().min_h(0).w_full()
    .child((wide ? div().w(LIST_PART).h_full() : div().h(LIST_PART).w_full()).flex_none().child(listPart))
    .child(div().flex_1().min_w(0).min_h(0).border_color(t.border).when(wide, el => el.border_l(1)).when(!wide, el => el.border_t(1))
      .child(detailsView(t, state, list, drawn)));
  return v_flex().id("org-tasks-list").size_full().overflow_hidden().text_size(12.5).track_focus(list.handle)
    .on_size_change((size, cx) => recordSize(state, cx, size))
    // The app gives this element the keyboard after the handlers of a press.
    .when(asking?.kind === "text", el => el.on_mouse_down("left", (_e, cx) => cx.timer.after(0, () => list.asks.focus())))
    .on_key_down((e, cx) => list.key(cx, e, asking))
    .child(titleView(t, state, project, command => list.leave(command)))
    .when(text !== null, el => el.child(div().flex_1().px(10).text_color(t.muted).child(text)))
    .when(text === null, el => el.child(body))
    .child(footView(t, state, list));
}
