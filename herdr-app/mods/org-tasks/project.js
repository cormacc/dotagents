// The project that the widget shows: focus following, the pin, reloads and the
// folder watch.
import { focused, notify, panes, spaces, watchFolder } from "herdr";
import { live, shown } from "./host.js";
import { READS, runOt } from "./ot.js";
import { focusSource, parse, project, settle, touches } from "./state.js";
import { projectId } from "./board-state.js";
import { ASKED, RELEASED, STALE } from "./store.js";
import { adoptRows } from "./tree-state.js";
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
  // a hidden copy running but gives it no pointer event, so a drag ends, and a
  // copy that is not live also drops its watch.
  awake(cx) {
    if (shown()) return true;
    if (!live()) this.unwatch();
    this.state.update(cx, { ...STALE, ...RELEASED });
    return false;
  }

  catchUp(cx) {
    if (!shown() || !this.state.missed) return;
    this.state.update(cx, { missed: false });
    this.follow(cx);
    this.loadIdle(cx);
  }

  // Re-read focus only when it owns the project's identity.
  follow(cx) {
    if (this.state.pin) return;
    const focus = focused(), p = project(focus, panes(), spaces());
    const { switched, memo } = settle(this.state, p, focusSource(focus));
    this.state.update(cx, memo);
    if (switched) this.switchTo(cx, p);
  }

  togglePin(cx) {
    const { pin, reason, model, machine } = this.state, focus = focused();
    if (!pin && (reason || !model?.memory || !model.root)) {
      notify({ title: "Org tasks", body: "Cannot pin without resolved task memory", level: "info" });
      return;
    }
    // Focus can move arbitrarily while pinned; no earlier candidate is relevant.
    const memo = { candidate: null, source: focusSource(focus) };
    if (pin) {
      this.state.update(cx, { pin: null, ...memo });
      this.switchTo(cx, project(focus, panes(), spaces()));
    } else {
      this.state.update(cx, memo);
      this.pinTo(cx, { root: model.root, machine });
    }
  }

  switchTo(cx, { dir = null, machine = null, reason = null }) {
    this.unwatch();
    this.state.update(cx, { dir, machine, reason, model: null, busy: null, ...RELEASED, ...ASKED });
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
    const { machine, pin, drag, writes, missed, mode } = this.state, project = projectId({ machine, model });
    this.state.update(cx, {
      busy: null, model, reason, missed: missed || !live(),
      // A finished write reloads, which supersedes each earlier run, so this model has it.
      writes: writes.filter(running),
      // The same pane folder can resolve to another root, whose cards can have the same ids.
      drag: drag?.project === project ? drag : null,
      ...(mode === "tree" ? adoptRows(this.state, project, model?.rows) : {}),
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
