// The layout prop `part` selects what this copy draws: the kanban `board`, the
// tab-row `button` that shows it, or by default the compact selected-task
// context for the focused agent's project, drawn natively from
// `ot compact --format json`. `ot` owns every task decision; this mod only
// chooses the project, watches its task files and presents the rows.
import { div } from "gpui-kit";
import { h_flex, v_flex } from "gpui-base";
import { hc, theme, keys, props, settings, run, openOverlay, nextCommand, notify, checking } from "herdr";
import { statusColor, countParts, hint, parse, fitHeight, remoteOt } from "./state.js";
import { ProjectView, ot, runOt } from "./project.js";
import { Board } from "./board.js";
import { boardButton } from "./button.js";

// The block that holds the widget, which it sizes to its rows.
const block = () => props()?.block ?? "org-tasks";
// Vertical padding around the rows, px at zoom 1.
const PAD_Y = 6;
const COMPACT = ["compact", "--format", "json"];

export default class OrgTasks extends ProjectView {
  init(_props, cx) {
    this.part = props()?.part;
    if (this.part === "button") return;
    if (this.part === "board") {
      this.board = new Board(this);
      this.start(cx, this.board.source());
      return;
    }
    this.selectionRequest = 0;
    this.start(cx, { args: COMPACT });
    if (checking()) return;
    cx.spawn(async cx => {
      for (;;) {
        const c = await nextCommand();
        if (c === "select") cx.spawn(async cx => { await this.select(); cx.notify(); });
        if (c === "pin") this.togglePin(cx);
        cx.notify();
      }
    });
  }

  async select() {
    if (!this.dir) {
      notify({ title: "Org tasks", body: this.reason ?? "No project", level: "info" });
      return;
    }
    const dir = this.dir, machine = this.machine, pin = this.pin, generation = this.generation;
    if (pin) {
      // Observe the display request epoch without superseding an in-flight load.
      const request = this.request, selectionRequest = ++this.selectionRequest;
      // Check again at selection time: memory may disappear between refreshes.
      const result = await runOt(COMPACT, dir, machine);
      if (generation !== this.generation) return;
      const parsed = parse(result, pin);
      if (parsed.reason) {
        // Newer display loads and selection checks own subsequent display state.
        if (request === this.request && selectionRequest === this.selectionRequest) {
          this.model = null;
          this.reason = parsed.reason;
        }
        notify({ title: "Org tasks", body: `Cannot select pinned tasks: ${parsed.reason}`, level: "info" });
        return;
      }
    }
    // A detached terminal ends with `ot`, and the overlay closes when it ends.
    const argv = machine ? remoteOt(["tui"]).flat() : [ot(), "tui"];
    const on = machine ? ["--on", machine] : [];
    const r = await hc(["run", "--json", "--bg", "--no-parent", "--rm", ...on, "--cwd", dir, "--", ...argv]);
    let address = null;
    try { address = JSON.parse(r.stdout)?.address; } catch { /* reported below */ }
    if (r.code !== 0 || !address) {
      notify({ title: "Org tasks", body: `Could not start ot: ${(r.stderr || r.stdout).trim()}`, level: "error" });
      return;
    }
    openOverlay({ kind: "dialog", modal: true, width: 0.8, height: 0.8,
                  layout: { type: "block", content: { terminal: address } } });
  }

  row(t, r) {
    const muted = s => div().text_color(t.muted).child(s);
    const text = h_flex().gap(6).min_w(0).flex_1()
      .when(r.role === "started" || r.role === "next", el => el.child(muted("...")))
      .child(div().flex_none().text_color(statusColor(t, r.status)).child(r.status))
      .child(div().truncate().text_color(r.current ? t.foreground : t.muted).child(r.label));
    return h_flex().id(`row-${r.role}-${r.id}`).w_full().gap(8)
      .child(text)
      .when(r.token != null, el => el.child(div().flex_none().text_color(t.muted).child(r.token)));
  }

  lines(t) {
    const m = this.model;
    const message = this.message();
    if (message !== null) return [div().text_color(t.muted).child(message)];
    if (m.selection === "selected")
      return m.rows.map(r => r.role === "parent"
        ? div().truncate().text_color(t.muted).child(`Parent: ${r.summary}`)
        : this.row(t, r));
    if (m.selection === "stale")
      return [div().text_color(t.muted).child(`Stale selection: ${m.selectedId}`)];
    const summary = h_flex().gap(4).child(div().text_color(t.muted).child(`${m.total} tasks${m.counts.length ? ":" : ""}`))
      .children(countParts(m).flatMap(({ count, status }, i) => [
        div().text_color(t.muted).child(`${i ? "/ " : ""}${count}`),
        div().text_color(statusColor(t, status)).child(status),
      ]));
    return [summary];
  }

  // Size the block to the rows shown. The layout's px are at zoom 1.
  fit(height) {
    const px = fitHeight(height, PAD_Y, settings()?.zoom);
    if (px === this.px) return;
    this.px = px;
    run("layout.resize", { id: block(), px });
  }

  render(cx) {
    const t = theme();
    if (this.part === "button") return boardButton(t);
    this.catchUp(cx);
    if (this.board) return this.board.render(t);
    const title = this.model?.title ?? "Tasks";
    const keyHint = hint(keys());
    const pinnedLocation = this.pin ? this.where() : null;
    // The rows column keeps its natural height, so its size is what the block needs.
    // The key hint shares the title row, right-justified, so it costs no row of
    // its own and stays visible in every state. The title truncates first.
    const header = h_flex().id("org-tasks-title").w_full().gap(8).text_size(11)
      .child(div().min_w(0).flex_1().truncate().text_color(t.dim).child(title))
      .when(keyHint !== null, el => el.child(div().id("org-tasks-hint").flex_none().text_color(t.muted).child(keyHint)));
    const rows = v_flex().id("org-tasks-rows").flex_none().w_full().gap(2)
      .on_size_change(size => this.fit(size.height))
      .child(h_flex().id("org-tasks-pin").w_full().gap(8).text_color(t.muted)
        .on_click(() => run("org-tasks.pin"))
        .child(div().flex_none().child(this.pin ? "Pinned" : "Following"))
        .when(pinnedLocation !== null, el => el.child(div().min_w(0).truncate().tooltip(pinnedLocation)
          .child(pinnedLocation))))
      .child(v_flex().id("org-tasks-selection").w_full().gap(2)
        .on_click(() => run("org-tasks.select"))
        .child(header)
        .children(this.lines(t)));
    return v_flex().id("org-tasks").size_full().px(12).py(PAD_Y).text_size(12).overflow_hidden()
      .child(rows);
  }
}
