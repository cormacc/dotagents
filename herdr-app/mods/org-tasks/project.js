// The project that a copy of this mod shows: focus following, the pin, `ot` runs
// here or on another machine, and reloads.
import { View } from "gpui-kit";
import { exec, home, focused, panes, spaces, props, notify, readTextFile, watchFolder, checking, window } from "herdr";
import { project, settle, touches, parse, remoteOt, missingRemote } from "./state.js";

// Layout props may name the local `ot` executable. The default is the
// home-installed skill script by absolute path, like the quota mod's `oh`: a
// desktop-started app's PATH can omit the user's shell PATH additions.
// Another machine always runs its own home-installed `ot` (`remoteOt`).
export const ot = () => props()?.ot ?? home() + "/.agents/skills/org-tasks/scripts/ot";
// Picks up focus changes without an exec; file changes arrive through watchFolder.
const FOCUS_MS = 1000;
// A fallback for edits a watch misses, such as a replaced folder.
const REFRESH_MS = 30000;
// watchFolder sees only this computer, so a project on another machine is
// polled instead. A run still in flight skips the poll, so a slow link never
// stacks runs up to exec's 30 s limit.
const REMOTE_MS = 5000;
// A pane's live folder is its foreground process's, so an agent's tool commands
// move it for a moment. Within one terminal, switch only once a new project
// holds for this many polls; focusing another terminal switches at once.
const STABLE_POLLS = 2;

// A start failure is reported as not installed only when the file is absent;
// a failed check is not proof of absence.
async function runLocal(args, dir) {
  const path = ot();
  return exec(path, args, { cwd: dir })
    .catch(async e => await readTextFile(path).then(text => text === null, () => false)
      ? { missing: path }
      : { code: 127, stdout: "", stderr: String(e?.message ?? e) });
}

// A rejection here means the machine or its folder could not be reached.
async function runRemote(args, dir, machine) {
  const [command, argv] = remoteOt(args);
  const result = await exec(command, argv, { cwd: dir, on: machine })
    .catch(e => ({ code: 127, stdout: "", stderr: `${machine}: ${String(e?.message ?? e)}` }));
  const missing = missingRemote(result);
  return missing ? { missing: `${machine}:${missing}` } : result;
}

// The result of `ot` with `args` in a project's folder; it never rejects.
export const runOt = (args, dir, machine) => machine ? runRemote(args, dir, machine) : runLocal(args, dir);

export class ProjectView extends View {
  // `args` gives the `ot` command for the model. `live` is false while this
  // copy must run nothing although the window shows. `moved` runs when the
  // project changes, `loaded` when a run's result is installed.
  start(cx, { args, live = () => true, moved = () => {}, loaded = () => {} }) {
    Object.assign(this, { args, live, moved, loaded });
    // known-limit: pins are view-local; revisit if cross-widget synchronisation is required.
    this.pin = null;
    this.dir = null;
    this.machine = null;
    this.reason = null;
    this.model = null;
    this.generation = 0;
    this.request = 0;
    this.busy = null;
    this.watched = null;
    this.folderWatch = null;
    // `herdr-app check` runs init too; following focus runs `ot`.
    if (checking()) return;
    if (this.live()) this.follow(cx);
    else this.missed = true;
    cx.timer.every(FOCUS_MS, cx => this.awake() && this.follow(cx));
    cx.timer.every(REFRESH_MS, cx => this.awake() && this.dir && !this.machine && this.load(cx));
    cx.timer.every(REMOTE_MS, cx => this.awake() && this.dir && this.machine && this.busy === null && this.load(cx));
  }

  shown() {
    return this.live() && Boolean(window()?.visible);
  }

  // May this copy run a command now? If not, `catchUp` does so when it shows
  // again. The app keeps a hidden copy running, so a copy that is not live also
  // drops its watch.
  awake() {
    if (this.shown()) return true;
    if (!this.live()) this.unwatch();
    this.missed = true;
    return false;
  }

  // Call from render, which runs when the copy shows again.
  catchUp(cx) {
    if (!this.missed || !this.shown()) return;
    this.missed = false;
    cx.spawn(async cx => {
      this.follow(cx);
      if (this.dir && this.busy === null) this.load(cx);
    });
  }

  // The `ot` command changed: drop the model of the old one, and load.
  restart(cx) {
    ++this.request;
    this.busy = null;
    this.model = null;
    this.missed = true;
    this.catchUp(cx);
  }

  // The folder with its machine, or null without a project.
  where() {
    return this.dir && this.machine ? `${this.machine}:${this.dir}` : this.dir;
  }

  // Why there is no task model to draw, or null.
  message() {
    if (this.reason || !this.model) return this.reason ?? (this.dir ? `Loading tasks in ${this.where()}…` : "Loading tasks…");
    return this.model.memory ? null : `No TASKS.org in ${this.model.folder}`;
  }

  togglePin(cx) {
    if (!this.pin && (this.reason || !this.model?.memory || !this.model?.root)) {
      notify({ title: "Org tasks", body: "Cannot pin without resolved task memory", level: "info" });
      return;
    }
    this.pin = this.pin ? null : { root: this.model.root, machine: this.machine };
    // Focus can move arbitrarily while pinned; no earlier candidate is relevant.
    this.source = null;
    this.candidate = null;
    this.seen = 0;
    const focus = focused();
    const p = this.pin ? { dir: this.pin.root, machine: this.pin.machine } : project(focus, panes(), spaces());
    this.source = focus?.pane ?? focus?.terminal ?? null;
    this.transition(cx, p);
  }

  // Re-read focus only when it owns the project's identity.
  follow(cx) {
    if (this.pin) return;
    const focus = focused();
    const p = project(focus, panes(), spaces());
    const next = settle(this, p, STABLE_POLLS, focus?.pane ?? focus?.terminal ?? null);
    if (!next) return;
    this.transition(cx, p);
  }

  transition(cx, p) {
    // Invalidate even when the new state has no folder and starts no request.
    ++this.request;
    this.busy = null;
    this.dir = p.dir ?? null;
    this.machine = p.machine ?? null;
    this.reason = p.reason ?? null;
    this.model = null;
    this.unwatch();
    ++this.generation;
    this.moved();
    if (this.dir) this.load(cx);
    cx.notify();
  }

  load(cx) {
    const dir = this.dir, machine = this.machine, pin = this.pin, generation = this.generation, request = ++this.request;
    this.busy = request;
    cx.spawn(async cx => {
      try {
        const result = await runOt(this.args(), dir, machine);
        // A later run, or a focus change, supersedes this result.
        if (request !== this.request || generation !== this.generation) return;
        const parsed = parse(result, pin);
        this.model = parsed.model ?? null;
        this.reason = parsed.reason ?? null;
        this.loaded();
        // ot resolves the project root upwards from the pane's folder, so watch
        // that root. A remote root is polled instead.
        const root = pin?.root ?? this.model?.root;
        if (!this.live()) this.missed = true;
        else if (!machine && root && root !== this.watched) {
          this.unwatch();
          this.watched = root;
          this.watch(cx, root, generation);
        }
        cx.notify();
      } finally {
        if (this.busy === request) this.busy = null;
      }
    });
  }

  // Release the shown root's watch: the app has at most 64 folder watches for all mods.
  unwatch() {
    this.folderWatch?.cancel();
    this.folderWatch = null;
    this.watched = null;
  }

  // One watch loop per project root; `unwatch` ends it when the root is superseded.
  // Without a model (a failed run) any change reloads, so a fix shows at once.
  watch(cx, root, generation) {
    const current = () => generation === this.generation && root === this.watched;
    cx.spawn(async cx => {
      while (current()) {
        const pending = watchFolder(root);
        this.folderWatch = pending;
        const changed = await pending.catch(() => null);
        if (this.folderWatch === pending) this.folderWatch = null;
        if (changed === null || !current()) return;
        if (!this.live()) { this.awake(); return; }
        if (!this.model || touches(changed, this.model.files)) this.load(cx);
      }
    });
  }
}
