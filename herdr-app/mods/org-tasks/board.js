// The kanban board of a project's top-level tasks, drawn from
// `ot board --format json`. A drag or a card control sends one `ot` command.
import { div } from "gpui-kit";
import { h_flex, v_flex, ScrollHandle } from "gpui-base";
import { notify, settings } from "herdr";
import { parse, statusColor } from "./state.js";
import { runOt } from "./project.js";
import { ARCHIVE, ARCHIVE_HEIGHT, DRAG_START, TITLE_HEIGHT, arrange, columnWidth, dropTarget } from "./board-state.js";

const TITLE_LINE = 17;
const TITLE_LINES = 3;
// Every card has this row, so that the hover controls in it never move a card.
const FACTS_HEIGHT = 20;

const zoom = () => settings()?.zoom || 1;
// Event positions and sizes are window px; this gives them as px at zoom 1.
const scaled = box => Object.fromEntries(["x", "y", "width", "height"].filter(k => k in box).map(k => [k, box[k] / zoom()]));

export class Board {
  // `view` is the ProjectView that owns the project and its model.
  constructor(view) {
    this.view = view;
    this.scroll = ScrollHandle.new();
    // The board's size, px at zoom 1; it is known after the first layout.
    this.size = { width: 0, height: 0 };
    this.hovered = null;
    // { key, id, summary, from, at, over }: `at` is null until the press is a drag.
    this.drag = null;
    // Writes that no reload has confirmed yet, by project and card.
    this.writes = new Map();
    // The `ot` commands that have not ended, by project.
    this.queues = new Map();
  }

  // The project or the view changed.
  reset() {
    this.drag = this.hovered = null;
  }

  // A run ended. A finished write reloads, which supersedes each earlier run, so
  // this model has it. The same pane folder can resolve to another root, whose
  // cards can have the same ids.
  loaded() {
    if (this.drag && this.drag.key !== this.key(this.drag.id)) this.drag = null;
    for (const [key, w] of this.writes) if (w.done) this.writes.delete(key);
  }

  key(id) {
    return JSON.stringify([this.view.machine, this.view.model?.root, id]);
  }

  columns() {
    const model = this.view.model;
    return model?.memory && model.columns ? arrange(model.columns, id => this.writes.get(this.key(id))) : [];
  }

  // The dragged card as the board draws it, `{ status, card }`, or null.
  dragged(columns) {
    for (const { status, cards } of columns) {
      const card = cards.find(c => c.id === this.drag.id);
      if (card) return { status, card };
    }
    return null;
  }

  // May an event of the card `id`, drawn when its key was `key`, still act? A
  // reload can find another project, with the same ids, before the next draw.
  free(id, key) {
    return id && key === this.key(id) && !this.writes.has(key);
  }

  // Queue one `ot` write for a card and draw `change` until a reload confirms it.
  write(cx, id, key, what, args, change = {}) {
    if (!this.free(id, key)) return;
    const { machine, model: { root } } = this.view, project = JSON.stringify([machine, root]);
    this.writes.set(key, { ...change, done: false });
    if (!this.queues.has(project)) this.queues.set(project, []);
    const queue = this.queues.get(project);
    // Without `--root`, `ot` changes a parent project when this one is gone.
    queue.push({ key, what, args: [...args, "--root", root, "--format", "json"] });
    if (queue.length === 1) cx.spawn(cx => this.runWrites(cx, queue, root, machine));
    cx.notify();
  }

  // One `ot` at a time for a project: two that change one file together can lose
  // a change. Hiding the widget does not stop what the user asked for.
  // known-limit: the end of this View, as at a quit, drops the writes that wait.
  async runWrites(cx, queue, root, machine) {
    while (queue.length) {
      const { key, what, args } = queue[0];
      const { reason } = parse(await runOt(args, root, machine));
      queue.shift();
      if (reason) {
        this.writes.delete(key);
        notify({ title: "Org tasks", body: `Cannot ${what}: ${reason}`, level: "error" });
      } else this.writes.get(key).done = true;
      this.view.reload(cx);
      cx.notify();
    }
  }

  archive(cx, { id, summary }, key) {
    this.write(cx, id, key, `archive "${summary}"`, ["archive", id], { archive: true });
  }

  press(e, card, key) {
    if (!this.free(card.id, key)) return;
    this.drag = { key, id: card.id, summary: card.summary, from: e.position, at: null, over: null };
  }

  // The dragged card, with what is under the pointer as `to`.
  target(e) {
    const columns = this.columns(), found = this.dragged(columns);
    return { ...found, to: dropTarget(scaled(e.local_position), scaled(e.bounds), {
      columns, scrolled: this.scroll.offset().x, archive: Boolean(found?.card.archivable) }) };
  }

  move(e, cx) {
    const drag = this.drag;
    if (!drag) return;
    // The release happened outside the window.
    if (e.pressed_button !== "left") {
      this.drag = null;
      cx.notify();
      return;
    }
    if (!drag.at && Math.hypot(e.position.x - drag.from.x, e.position.y - drag.from.y) < DRAG_START * zoom()) return;
    drag.at = scaled(e.local_position);
    drag.over = this.target(e).to;
    cx.notify();
  }

  release(e, cx) {
    const drag = this.drag;
    if (!drag) return;
    if (drag.at) {
      // The card as it is now: a reload can land during the drag.
      const { status, card, to } = this.target(e);
      if (card && to === ARCHIVE) this.archive(cx, card, drag.key);
      else if (card && to && to !== status)
        this.write(cx, card.id, drag.key, `move "${card.summary}" to ${to}`, ["status", card.id, to], { status: to });
    }
    this.drag = null;
    cx.notify();
  }

  control(t, id, label, action) {
    return div().id(id).flex_none().px(6).py(1).rounded(5).text_size(11).bg(t.popover).border(1).border_color(t.border)
      .text_color(t.muted).hover(s => s.bg(t.hover).text_color(t.foreground)).cursor_pointer()
      .on_mouse_down("left", (_e, cx) => cx.stop_propagation())
      .on_click((_e, cx) => action(cx)).child(label);
  }

  card(t, card) {
    const key = this.key(card.id), busy = this.writes.has(key);
    const dragged = Boolean(this.drag?.at) && this.drag.id === card.id;
    const controls = card.id && !busy && !this.drag?.at && this.hovered === card.id;
    const fact = text => div().flex_none().child(text);
    return v_flex().id(`card-${card.id}`).flex_none().w_full().px(9).py(7).gap(4).rounded(7)
      .bg(t.surface).border(1).border_color(card.selected ? t.accent : t.border)
      .when(busy || dragged, el => el.opacity(0.5))
      .on_mouse_down("left", e => this.press(e, card, key))
      .on_hover((hovered, cx) => {
        if (hovered) this.hovered = card.id;
        else if (this.hovered === card.id) this.hovered = null;
        if (!this.drag) cx.notify();
      })
      .child(div().id(`title-${card.id}`).w_full().line_height(`${TITLE_LINE}px`).max_h(TITLE_LINE * TITLE_LINES).overflow_hidden()
        .text_color(t.foreground).tooltip(card.summary).child(card.summary))
      .child(h_flex().h(FACTS_HEIGHT).w_full().gap(6).items_center().overflow_hidden().text_size(11).text_color(t.muted)
        .when(Boolean(card.priority), el => el.child(fact(card.priority)))
        .when(card.tags.length > 0, el => el.child(div().min_w(0).truncate().child(card.tags.join(" "))))
        .when(Boolean(card.progressText), el => el.child(fact(card.progressText)))
        .when(card.blocked, el => el.child(fact("blocked").text_color(t.blocked)))
        .when(controls, el => el.child(div().flex_1())
          .when(!card.selected, el => el.child(this.control(t, `select-${card.id}`, "Select",
            cx => this.write(cx, card.id, key, `select "${card.summary}"`, ["select", card.id]))))
          .when(card.archivable, el => el.child(this.control(t, `archive-${card.id}`, "Archive", cx => this.archive(cx, card, key))))));
  }

  column(t, { status, cards }, width) {
    return v_flex().id(`column-${status}`).flex_none().w(width).h_full()
      .when(this.drag?.over === status, el => el.bg(t.selected))
      .child(h_flex().flex_none().h(28).px(10).gap(6).items_center().text_size(11.5).font_medium()
        .child(div().text_color(statusColor(t, status)).child(status))
        .child(div().text_color(t.muted).child(String(cards.length))))
      .child(v_flex().id(`cards-${status}`).flex_1().min_h(0).px(6).pb(8).gap(6)
        .overflow_y_scrollbar().mode("hover").children(cards.map(c => this.card(t, c))));
  }

  title(t) {
    const { model, pin, machine } = this.view;
    return h_flex().flex_none().h(TITLE_HEIGHT).px(10).gap(8).items_center().text_size(11.5).text_color(t.muted)
      .child(div().min_w(0).flex_1().truncate().child(`${model?.title ?? "Board"}${machine ? ` on ${machine}` : ""}`))
      .child(div().id("org-kanban-pin").flex_none().px(6).rounded(5).cursor_pointer()
        .text_color(pin ? t.foreground : t.muted).hover(s => s.bg(t.hover))
        .tooltip(pin ? `Pinned to ${this.view.where()}. Click to follow the focused terminal.` : "Click to pin this project.")
        .on_click((_e, cx) => { this.view.togglePin(cx); cx.notify(); })
        .child(pin ? "Pinned" : "Following"))
      .child(this.view.modeControl(t));
  }

  // The dragged title, beside the pointer on the side that has more room: the
  // block clips what goes past its edge.
  ghost(t, { at, summary }) {
    const { width, height } = this.size;
    return div().id("org-kanban-ghost").absolute()
      .when(at.x < width / 2, el => el.left(at.x + 10)).when(at.x >= width / 2, el => el.right(width - at.x + 10))
      .when(at.y < height / 2, el => el.top(at.y + 10)).when(at.y >= height / 2, el => el.bottom(height - at.y + 10))
      .max_w(220).px(9).py(5).rounded(7).truncate().bg(t.popover).border(1).border_color(t.accent)
      .text_color(t.foreground).child(summary);
  }

  render(t) {
    const message = this.view.message(), columns = this.columns(), drag = this.drag;
    const archive = Boolean(drag?.at && this.dragged(columns)?.card.archivable);
    return v_flex().id("org-kanban").relative().size_full().overflow_hidden().text_size(12.5)
      .on_size_change((size, cx) => { this.size = scaled(size); cx.notify(); })
      .on_window_mouse_move((e, cx) => this.move(e, cx))
      .on_window_mouse_up("left", (e, cx) => this.release(e, cx))
      .child(this.title(t))
      .when(message !== null, el => el.child(div().px(10).text_color(t.muted).child(message)))
      .when(message === null, el => el.child(div().id("org-kanban-columns").flex_1().min_h(0).w_full()
        .overflow_x_scrollbar().track_scroll(this.scroll)
        .child(h_flex().h_full().items_stretch()
          .children(columns.map(c => this.column(t, c, columnWidth(this.size.width, columns.length)))))))
      .when(archive, el => el.child(h_flex().id("org-kanban-archive").flex_none().h(ARCHIVE_HEIGHT).w_full()
        .items_center().justify_center().border_t(1).border_color(t.border)
        .bg(drag.over === ARCHIVE ? t.selected : t.raised).text_color(drag.over === ARCHIVE ? t.foreground : t.muted).child("Archive")))
      .when(Boolean(drag?.at), el => el.child(this.ghost(t, drag)));
  }
}
