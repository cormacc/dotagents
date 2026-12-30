// The task widget for the focused agent's project: the compact selected-task
// context from `ot compact --format json`, or the kanban board from `ot board`
// when it is expanded. The layout prop `part: "button"` makes this copy the
// tab-row button instead. `ot` owns every task decision; this mod only
// chooses the project, watches its task files and presents the rows.
import { View } from "gpui-kit";
import { checking, layout, nextCommand, props, settings, theme, window } from "herdr";
import { BlockSize, openHidden } from "./block-size.js";
import { Board } from "./board.js";
import { boardView } from "./board-view.js";
import { boardButton } from "./button.js";
import { compactView } from "./compact-view.js";
import { windowShape } from "./host.js";
import { Project } from "./project.js";
import { selectTask } from "./select.js";
import { State } from "./store.js";

// Picks up focus changes without an exec; file changes arrive through a folder watch.
const FOCUS_MS = 1000;
// A fallback for edits a watch misses, such as a replaced folder.
const REFRESH_MS = 30000;
// A watch sees only this computer, so a project on another machine is polled
// instead. A run still in flight skips the poll, so a slow link never stacks runs
// up to exec's 30 s limit.
const REMOTE_MS = 5000;

export default class OrgTasks extends View {
  init(_props, cx) {
    this.button = props()?.part === "button";
    if (!this.button) {
      this.state = new State();
      this.project = new Project(this.state);
      this.size = new BlockSize(this.state);
      this.board = new Board(this.state, this.project);
    }
    // `herdr-app check` runs init too, and must run no `ot`.
    if (checking()) return;
    if (!this.button) this.start(cx);
    const commands = this.button ? { board: openHidden } : {
      select: cx => cx.spawn(cx => selectTask(cx, this.state, this.project)),
      board: cx => this.size.toggle(cx),
      pin: cx => this.project.togglePin(cx),
    };
    cx.spawn(async cx => {
      for (;;) commands[await nextCommand()]?.(cx);
    });
  }

  start(cx) {
    const { project, state } = this;
    this.sync(cx);
    cx.timer.every(FOCUS_MS, cx => project.awake(cx) && project.follow(cx));
    cx.timer.every(REFRESH_MS, cx => project.awake(cx) && !state.machine && project.load(cx));
    cx.timer.every(REMOTE_MS, cx => project.awake(cx) && state.machine && project.loadIdle(cx));
  }

  // Follow what the layout and the window say now.
  sync(cx) {
    this.size.sync(cx);
    this.project.catchUp(cx);
  }

  render(cx) {
    const t = theme();
    if (this.button) return boardButton(t);
    if (!checking()) {
      // The app draws again only for what the last render read, so read here what
      // `sync` follows. A render may change nothing, so `sync` runs after it.
      layout(); window(); settings(); windowShape();
      cx.timer.after(0, cx => this.sync(cx));
    }
    return this.state.expanded ? boardView(t, this.state, this.board, this.project) : compactView(t, this.state, this.size);
  }
}
