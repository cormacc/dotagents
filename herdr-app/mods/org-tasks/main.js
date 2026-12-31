// The task widget for the focused agent's project: the compact selected-task
// context from `ot compact --format json`, or when it is expanded the kanban board
// from `ot board` or the task list from `ot tree`. The prop `part` makes this copy
// the tab-row button ("button"), or the list in a dialog ("popover") on the project
// of the props `root` and `machine`. `ot` owns every task decision; this mod only
// chooses the project, watches its task files, and presents and edits the tasks.
import { View } from "gpui-kit";
import { checking, layout, nextCommand, props, settings, terminals, theme, window } from "herdr";
import { Asks } from "./asks.js";
import { BlockSize, openHidden } from "./block-size.js";
import { Board } from "./board.js";
import { boardView } from "./board-view.js";
import { boardButton } from "./button.js";
import { compactView } from "./compact-view.js";
import { live, popover, windowShape } from "./host.js";
import { List } from "./list.js";
import { listView } from "./list-view.js";
import { closed, closePopover, hiddenProject, keepPin, opened, togglePopover } from "./popover.js";
import { Project } from "./project.js";
import { RELEASED, State } from "./store.js";
import { Writes } from "./writes.js";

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
    this.state = new State();
    this.writes = new Writes(this.state);
    if (!this.button) {
      this.project = new Project(this.state);
      this.size = new BlockSize(this.state);
      const asks = new Asks(this.state, this.writes, cx.focus_handle());
      this.board = new Board(this.state, this.writes, asks);
      this.list = new List(this.state, this.writes, asks);
    }
    // `herdr-app check` runs init too, and must run no `ot`.
    if (checking()) return;
    const commands = this.button ? this.buttonCommands() : popover() ? this.popoverCommands() : this.widgetCommands();
    if (popover()) {
      opened();
      this.state.update(cx, { mode: "tree", wantsKeys: true });
      this.project.pinTo(cx, { root: props().root, machine: props().machine ?? null });
    }
    if (!this.button) this.start(cx);
    // The popover hands its changes over with a command, but a copy that runs them can
    // close, and a hidden one misses the command.
    if (!popover()) {
      commands.write = cx => this.writes.run(cx);
      cx.timer.every(FOCUS_MS, commands.write);
    }
    cx.spawn(async cx => {
      // The button draws no tasks, so it would only collect the commands.
      if (!this.button) this.writes.start(cx);
      for (;;) commands[await nextCommand()]?.(cx);
    });
  }

  // The commands without a key are for the other copies and the controls. A hidden
  // widget gets none, and before it first shows it does not exist, so the button stands
  // in for it.
  buttonCommands() {
    return {
      select: cx => live() || cx.spawn(() => togglePopover(hiddenProject())),
      board: () => openHidden("board"),
      tree: () => openHidden("tree"),
      "open-board": () => openHidden("board"),
      "open-tree": () => openHidden("tree"),
    };
  }

  // The widget behind the popover changes, so the popover makes way.
  popoverCommands() {
    return { board: closePopover, tree: closePopover };
  }

  widgetCommands() {
    const { project, size, state } = this;
    return {
      select: cx => {
        // The focus can have moved since the last poll. What the foot row asks keeps the
        // project, for the popover too, so a confirmation ends after this.
        project.follow(cx);
        state.update(cx, RELEASED);
        cx.spawn(() => togglePopover(state));
      },
      board: cx => size.toggle(cx, "board"),
      tree: cx => size.toggle(cx, "tree"),
      pin: cx => project.togglePin(cx),
      expand: cx => size.open(cx),
      collapse: () => size.collapse(),
      "open-board": cx => size.open(cx, "board"),
      "open-tree": cx => size.open(cx, "tree"),
    };
  }

  // The app calls this when the copy goes, whatever closed it.
  close() {
    if (popover()) closed();
    this.writes.close();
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
    if (!popover()) {
      this.size.sync(cx);
      keepPin(this.state.pin);
    }
    this.writes.sync(cx);
    this.list.sync(cx);
    this.board.sync(cx);
    this.project.catchUp(cx);
  }

  render(cx) {
    const t = theme();
    if (this.button) return boardButton(t);
    if (!checking()) {
      // The app draws again only for what the last render read, so read here what
      // `sync` follows. A render may change nothing, so `sync` runs after it.
      layout(); window(); settings(); windowShape();
      if (this.state.editor) terminals();
      cx.timer.after(0, cx => this.sync(cx));
    }
    if (this.state.mode === "tree") return listView(t, this.state, this.list, this.project);
    return this.state.mode === "board" ? boardView(t, this.state, this.board, this.project) : compactView(t, this.state, this.size);
  }
}
