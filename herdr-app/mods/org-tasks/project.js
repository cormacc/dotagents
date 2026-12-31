// The project that the widget shows: focus following, the pin, reloads and the
// folder watch.
import { focused, notify, panes, spaces, watchFolder } from "herdr";
import { live, shown } from "./host.js";
import { READS, runOt } from "./ot.js";
import { focusSource, parse, project, settle, touches } from "./state.js";
import { projectId } from "./board-state.js";
import { RELEASED, STALE } from "./store.js";
import { placeCursor } from "./tree-state.js";
import { running } from "./writes.js";

export class Project {
  constructor(state) {
    this.state = state;
    // The root that the watch loop reads, and its pending watch.
    this.watched = null;
    this.folderWatch = null;
  }

  // May this copy read the tasks now? If not, `catchUp` does so when it shows
  // again; a run in flight can be older than what this copy misses. The app keeps
  // a hidden copy running but gives it no pointer event, so a drag ends. A copy that is
  // not live also drops its watch, the commands that ended, which no reload removes
  // here, and what follows them, which would surprise the user much later.
  awake(cx) {
    if (shown()) return true;
    if (!live()) {
      this.unwatch();
      const { writes, landed } = this.state;
      if (writes.length + landed.length) this.state.update(cx, { writes: writes.filter(running), landed: [] });
    }
    this.state.update(cx, { ...STALE, ...RELEASED });
    return false;
  }

  catchUp(cx) {
    if (!shown() || !this.state.missed) return;
    this.state.update(cx, { missed: false });
    this.follow(cx);
    this.loadIdle(cx);
  }

  // Re-read focus only when it owns the project's identity. A question of the foot row
  // keeps the project.
  follow(cx) {
    if (this.state.pin || this.state.asking) return;
    const focus = focused(), p = project(focus, panes(), spaces());
    const { switched, memo } = settle(this.state, p, focusSource(focus));
    this.state.update(cx, memo);
    if (switched) this.switchTo(cx, p);
  }

  togglePin(cx) {
    const { pin, reason, model, machine, asking } = this.state, focus = focused();
    if (!pin && (reason || !model?.memory || !model.root)) {
      notify({ title: "Org tasks", body: "Cannot pin without resolved task memory", level: "info" });
      return;
    }
    // Focus can move arbitrarily while pinned; no earlier candidate is relevant.
    if (pin) {
      // Without a source, `follow` takes the project at once when a question ends.
      this.state.update(cx, { pin: null, candidate: null, source: asking ? null : focusSource(focus) });
      if (!asking) this.switchTo(cx, project(focus, panes(), spaces()));
    } else {
      this.state.update(cx, { candidate: null, source: focusSource(focus) });
      this.pinTo(cx, { root: model.root, machine });
    }
  }

  switchTo(cx, { dir = null, machine = null, reason = null }) {
    this.unwatch();
    this.state.update(cx, { dir, machine, reason, model: null, busy: null, ...RELEASED });
    this.load(cx);
  }

  // Show one project, whatever has the focus.
  pinTo(cx, { root, machine }) {
    this.state.update(cx, { pin: { root, machine } });
    this.switchTo(cx, { dir: root, machine });
  }

  loadIdle(cx) {
    if (this.state.busy === null) this.load(cx);
  }

  // A run in flight cannot install after this: it can be older than what asks for
  // the load.
  load(cx) {
    const { dir, machine, pin, mode } = this.state, run = {};
    if (!dir) return;
    this.state.update(cx, { busy: run });
    cx.spawn(async cx => {
      const result = await runOt(READS[mode], dir, machine);
      // A later run, a focus change or a write supersedes this result.
      if (run === this.state.busy) this.install(cx, parse(result, pin));
    });
  }

  install(cx, { model = null, reason = null }) {
    const { machine, pin, drag, writes, missed, mode, model: before } = this.state, project = projectId({ machine, model });
    // Rows without a change stay the same object, by which a question knows them.
    if (model?.rows && JSON.stringify(model.rows) === JSON.stringify(before?.rows)) model.rows = before.rows;
    this.state.update(cx, {
      busy: null, model, reason, missed: missed || !live(),
      // A finished write reloads, which supersedes each earlier run, so this model has it.
      writes: writes.filter(running),
      // The same pane folder can resolve to another root, whose cards can have the same ids.
      drag: drag?.project === project ? drag : null,
      ...(mode === "tree" && model?.rows ? placeCursor(this.state, project, model.rows) : {}),
    });
    // ot resolves the project root upwards from the pane's folder, so watch that
    // root. A watch sees only this computer: a remote root is polled instead.
    const root = pin?.root ?? model?.root;
    if (live() && !machine && root && root !== this.watched) this.watch(cx, root);
  }

  // Release the shown root's watch: the app has at most 64 folder watches for all mods.
  unwatch() {
    this.folderWatch?.cancel();
    this.folderWatch = null;
    this.watched = null;
  }

  // One loop for each project root; `unwatch` or another watch ends it. Without a
  // model (a failed run) any change reloads, so a fix shows at once.
  watch(cx, root) {
    this.unwatch();
    this.watched = root;
    cx.spawn(async cx => {
      while (root === this.watched) {
        const pending = this.folderWatch = watchFolder(root);
        const changed = await pending.catch(e => {
          // The next load of this root asks again, but not for a folder that the
          // app refuses, such as one that is too large.
          if (this.folderWatch === pending && /stopped watching/.test(e?.message ?? e)) this.watched = null;
          return null;
        });
        if (this.folderWatch !== pending) return;
        this.folderWatch = null;
        if (changed === null) return;
        const { model } = this.state;
        if (this.awake(cx) && (!model || touches(changed, root, model.files))) this.load(cx);
      }
    });
  }
}
