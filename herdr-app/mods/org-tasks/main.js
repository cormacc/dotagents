// The task widget for the focused agent's project: the compact selected-task
// context from `ot compact --format json`, or the kanban board from `ot board`
// when it is expanded. The layout prop `part: "button"` makes this copy the
// tab-row button instead. `ot` owns every task decision; this mod only
// chooses the project, watches its task files and presents the rows.
import { div } from "gpui-kit";
import { h_flex, v_flex } from "gpui-base";
import { hc, theme, keys, layout, shared, setShared, focused, panes, spaces, props, settings, run, openOverlay, nextCommand, notify, checking } from "herdr";
import { statusColor, countParts, hint, parse, fitHeight, project, remoteOt } from "./state.js";
import { ProjectView, ot, runOt } from "./project.js";
import { Board } from "./board.js";
import { boardButton } from "./button.js";
import { expanded, findNode, heightShare, nodeShown, sameShare, savedShare, shareWeight } from "./board-state.js";

// The block that holds the widget, which it sizes to its rows.
const block = () => props()?.block ?? "org-tasks";
// Vertical padding around the rows, px at zoom 1.
const PAD_Y = 6;
const COMPACT = ["compact", "--format", "json"];
const BOARD = ["board", "--format", "json"];
// How far a drag of the compact widget's border goes, px, before it expands.
const PULL = 48;
// The board's share of the height for each window shape, kept across restarts.
const SHARES = "org-tasks.board-shares";

export default class OrgTasks extends ProjectView {
  init(_props, cx) {
    this.part = props()?.part;
    if (this.part === "button") return;
    this.selectionRequest = 0;
    this.board = new Board(this);
    this.expanded = expanded(layout(), block());
    // The share that the layout does not have yet, or null.
    this.share = null;
    this.start(cx, {
      args: () => this.expanded ? BOARD : COMPACT,
      // The compact widget follows the project while hidden, for `select`.
      live: () => !this.expanded || nodeShown(layout(), block()) !== false,
      moved: () => this.board.reset(),
      loaded: () => this.board.loaded(),
    });
    if (checking()) return;
    cx.spawn(async cx => {
      for (;;) {
        const c = await nextCommand();
        if (c === "select") {
          // A hidden board did not follow the focus.
          if (!this.live() && !this.pin) this.transition(cx, project(focused(), panes(), spaces()));
          cx.spawn(async cx => { await this.select(); cx.notify(); });
        }
        if (c === "board") this.toggleBoard();
        if (c === "pin") this.togglePin(cx);
        cx.notify();
      }
    });
  }

  // Expand to the board or collapse to the rows. A hidden widget always expands.
  toggleBoard() {
    const id = block(), hidden = nodeShown(layout(), id) === false;
    if (hidden) run("layout.show", { id });
    if (!expanded(layout(), id)) this.applyShare();
    // The compact rows then fit the block to their height.
    else if (!hidden) run("layout.resize", { id, px: this.px ?? 64 });
  }

  applyShare() {
    this.share = savedShare(shared(SHARES), this.shape);
    run("layout.resize", { id: block(), weight: shareWeight(layout(), this.share) });
  }

  // Keep a dragged height for this window shape, and give the board the height
  // of the new shape when the window turns.
  keepShare(cx) {
    const { width, height } = globalThis.window.viewport_size();
    const shape = width < height ? "portrait" : "landscape", turned = shape !== this.shape;
    this.shape = shape;
    if (!expanded(layout(), block())) return;
    const share = heightShare(layout(), block());
    if (turned) {
      cx.spawn(async () => this.applyShare());
      this.share = savedShare(shared(SHARES), shape);
    }
    // Until the layout has the applied share, another one is only an old one.
    if (this.share !== null) {
      if (sameShare(share, this.share)) this.share = null;
    } else if (!sameShare(share, savedShare(shared(SHARES), shape)))
      cx.spawn(async () => setShared(SHARES, { ...shared(SHARES), [shape]: share }));
  }

  // Adopt the layout's size for the block, which a click, a key, a drag of the
  // border or a restart sets.
  adoptSize(cx) {
    const now = expanded(layout(), block());
    if (now !== this.expanded) {
      this.expanded = now;
      this.settled = false;
      this.board.reset();
      this.restart(cx);
    }
    if (now || this.px === undefined) return;
    const px = findNode(layout(), block())?.size?.px;
    // Until the layout has the last fit, another size is only an old one.
    if (px === this.px) this.settled = true;
    else if (px !== undefined && this.settled) {
      this.settled = false;
      const pulled = px > this.px + PULL;
      cx.spawn(async () => pulled ? this.applyShare() : run("layout.resize", { id: block(), px: this.px }));
    }
  }

  modeControl(t) {
    return div().id("org-tasks-mode").flex_none().px(6).rounded(5).cursor_pointer()
      .text_color(t.muted).hover(s => s.bg(t.hover).text_color(t.foreground))
      .tooltip(this.expanded ? "Show the selected task only" : "Show the kanban board")
      // The rows around it answer a click too.
      .on_mouse_down("left", (_e, cx) => cx.stop_propagation())
      .on_click(() => run("org-tasks.board")).child(this.expanded ? "Collapse" : "Expand");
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
    this.settled = false;
    run("layout.resize", { id: block(), px });
  }

  render(cx) {
    const t = theme();
    if (this.part === "button") return boardButton(t);
    this.keepShare(cx);
    this.adoptSize(cx);
    this.catchUp(cx);
    if (this.expanded) return this.board.render(t);
    const title = this.model?.title ?? "Tasks";
    const keyHint = hint(keys());
    const pinnedLocation = this.pin ? this.where() : null;
    // The rows column keeps its natural height, so its size is what the block needs.
    // The key hint shares the title row, right-justified, so it costs no row of
    // its own and stays visible in every state. The title truncates first.
    const header = h_flex().id("org-tasks-title").w_full().gap(8).text_size(11)
      .child(div().min_w(0).flex_1().truncate().text_color(t.dim).child(title))
      .when(keyHint !== null, el => el.child(div().id("org-tasks-hint").flex_none().text_color(t.muted).child(keyHint)))
      .child(this.modeControl(t));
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
