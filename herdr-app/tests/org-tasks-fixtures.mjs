// The mod host that the org-tasks tests share. Builder-spy contracts are not
// native layout or rendering evidence. The models come from the real `ot`.
import assert from "node:assert/strict";
import vm from "node:vm";
import { mkdtempSync, readFileSync, writeFileSync } from "node:fs";
import { spawnSync } from "node:child_process";
import { userInfo } from "node:os";
import { dirname, join, resolve } from "node:path";

const OT = resolve("skills/org-tasks/scripts/ot");
const BUNDLE = readFileSync("herdr-app/mods/org-tasks/main.js", "utf8");
export const PARENT = "11111111-1111-4111-8111-111111111111";
export const ids = ["22222222-2222-4222-8222-222222222222", "33333333-3333-4333-8333-333333333333",
             "44444444-4444-4444-8444-444444444444", "55555555-5555-4555-8555-555555555555"];

export function heading(level, status, summary, id) {
  return `${"*".repeat(level)} ${status} ${summary}\n:PROPERTIES:\n:CUSTOM_ID: ${id}\n:END:\n`;
}

// A project whose selected task has two STARTED children (parallel work), one
// next TODO and one hidden TODO.
export function project(selected) {
  const dir = mkdtempSync(resolve(".tmp/org-tasks-ui-"));
  writeFileSync(join(dir, "TASKS.org"), "* Improvements\n" + heading(2, "STARTED", "Parent", PARENT)
    + heading(3, "STARTED", "Alpha", ids[0]) + heading(3, "STARTED", "Beta", ids[1])
    + heading(3, "TODO", "Gamma", ids[2]) + heading(3, "TODO", "Delta", ids[3]));
  writeFileSync(join(dir, "TASKS.local.org"), `#+SELECTED: ${selected ?? ""}\n`);
  return dir;
}

// Real deps live under the real home; the runner points HOME at a scratch folder
// and puts a quota-fixture `bb` first on PATH, naming the real one ORCH_TEST_BB.
// With an editor that has no window, `ot edit --window` never reaches the user's own.
export function otRun(cwd, args) {
  const bin = process.env.ORCH_TEST_BB ? `${dirname(process.env.ORCH_TEST_BB)}:` : "";
  const r = spawnSync(OT, args, { cwd, encoding: "utf8",
                       env: { ...process.env, HOME: userInfo().homedir, OT_EDITOR: "vim", PATH: `${bin}${process.env.PATH}` } });
  return { code: r.status, stdout: r.stdout, stderr: r.stderr };
}

// A remote run's `ot` arguments follow `-c`, the script and its `$0`.
const otArgs = (cwd, command, args) => otRun(cwd, command === "sh" ? args.slice(3) : args);

export const layoutWith = (hidden = false, size = { weight: 1 }) => ({ id: "root", children: [{ id: "work-split", children: [
  { id: "work-body" }, { id: "org-tasks", hidden, size }] }] });
export const block = layout => layout.children[0].children[1];
// Do what the app does with the mod's resize and show commands.
const act = (layout, [name, { px, weight } = {}]) => {
  if (name === "layout.resize") block(layout).size = weight === undefined ? { px } : { weight };
  if (name === "layout.show") block(layout).hidden = false;
};
export const apply = (layout, runs) => { for (const run of runs.splice(0)) act(layout, run); };

// `button` adds a button copy, with its props if there are any, to the one with `props`.
export async function app({ props = {}, button = false, layout = null, focus, panes, spaces = [{ id: "s1", machine: null }], bindings = [], zoom = 1, run: runOt = otArgs, readText = async () => "#!/usr/bin/env bash\n", checking = false, hc = async () => ({ code: 0, stdout: JSON.stringify({ address: "t42" }), stderr: "" }) }) {
  const timers = [], overlays = [], notes = [], hcCalls = [], execCalls = [], runs = [], watched = [], watches = [], cancels = [], urls = [], shown = [], asked = [];
  let visible = true, scrolled = 0, viewport = { width: 1600, height: 900 };
  const sharedState = {};
  // The app sends a command only to a copy whose block shows.
  const hidden = node => node?.id === "org-tasks" ? Boolean(node.hidden) : (node?.children ?? []).some(hidden);
  const copies = [];
  // Each copy takes it in a turn of its own.
  const dispatch = c => copies.filter(copy => copy.live()).forEach((copy, i) => i ? setImmediate(() => copy.receive(c)) : copy.receive(c));
  const flush = () => new Promise(r => setImmediate(r));
  // As in the app: a task, a timer and a new View belong to the View whose code
  // runs, and end with it. A View draws again only when it was notified.
  let sink = [], rendering = false, afterRender = [], held = null, stopped = false, current;
  const entities = new Set();
  const within = (view, f) => { const before = current; current = view; try { return f(); } finally { current = before; } };
  const drawing = (view, f) => { rendering = true; try { return within(view, f); } finally { rendering = false; } };
  const end = view => { view.released = true; entities.delete(view); for (const e of view.owned) if (!e.released) end(e); };
  class Entity {
    constructor(Class, props) {
      assert.ok(!rendering, "a new View in a render");
      this.dirty = true; this.owned = []; this.copy = current.copy; current.owned.push(this); entities.add(this);
      this.view = new Class(props); within(this, () => this.view.init?.(props, cx));
    }
    release() { assert.ok(!this.released, "this Entity has been released"); end(this); return true; }
    flat() {
      if (this.released) return [];
      if (this.dirty) { this.dirty = false; sink = this.items = []; drawing(this, () => this.view.render(cx)); }
      return this.items.flatMap(x => x instanceof Entity ? x.flat() : [x]);
    }
  }
  const alive = (view, f) => (...args) => view.released ? undefined : within(view, () => f(...args));
  // What has the keyboard: a FocusHandle, an InputState, or null for the terminal.
  let keyboard = null;
  const typed = [];
  const focusHandle = () => { assert.ok(!rendering); const h = { focus() { assert.ok(!rendering); keyboard = h; }, is_focused: () => keyboard === h }; return h; };
  const makeCx = bound => ({
    notify(entity) { assert.ok(!(entity ?? bound)?.released, "a View that has ended"); (entity ?? bound ?? current).dirty = true; },
    new: (Class, props) => new Entity(Class, props), stop_propagation() { stopped = true; },
    focus_handle: focusHandle,
    open_url: url => { if (!/^https?:/.test(url)) throw new TypeError("cx.open_url(url) expects an absolute HTTP(S) URL with a host"); urls.push(url); },
    spawn: f => { f(makeCx(current)); },
    timer: {
      every: (ms, cb) => { const run = alive(current, cb); timers.push({ ms, view: current, cb: cx => { run(cx); frame(); } }); },
      after: (_ms, cb) => { const run = alive(current, () => cb(cx)); if (held) held.push(run); else if (rendering) afterRender.push(run); else run(); },
    },
  });
  const cx = makeCx(null);
  // What the app says; a change of it draws the mod's own View again. The app draws
  // no hidden copy, and draws it when it shows.
  // A copy starts when it first shows.
  const starting = [props, ...(button ? [{ ...button, part: "button" }] : [])];
  let main = null;
  // A copy starts when its block first shows.
  const begin = () => {
    for (const p of [...starting]) if (p.part || !hidden(layout)) {
      starting.splice(starting.indexOf(p), 1);
      const copy = start(p);
      if (p === props) main = copy;
    }
  };
  const frame = () => {
    begin();
    for (const copy of [...copies]) {
      const { outer } = copy;
      if (!copy.live()) { copy.said = null; continue; }
      const now = JSON.stringify([layout, viewport, terminal, [...running], sharedState]);
      if (now !== copy.said || outer.dirty) {
        copy.said = now;
        outer.dirty = false;
        outer.shown = drawing(outer, () => copy.instance.render(cx));
      }
      // A frame does what a ScrollHandle was asked, with the children that it draws:
      // record the `top` of the first one.
      const drawn = outer.shown.flat();
      for (const handle of asked.splice(0)) {
        const at = drawn.findIndex(e => e.operations.some(o => o[0] === "track_scroll" && o[1] === handle));
        if (at < 0) asked.push(handle);
        else shown.push([handle, handle.index, drawn[at + 1]?.operations.find(o => o[0] === "top")?.[1]]);
      }
      for (const run of afterRender.splice(0)) run();
    }
  };
  function element() {
    const record = { operations: [] }, owner = current;
    const proxy = new Proxy(record, { get(target, name) {
      if (name === "operations") return target.operations;
      if (name === "record") return target;
      return (...args) => {
        // An event runs in the View that drew the element; then comes a frame.
        if (String(name).startsWith("on_")) args = args.map(a => typeof a === "function" ? (...e) => { const run = alive(owner, a); run(...e); frame(); } : a);
        target.operations.push([name, ...args]);
        if (name === "child" && args[0] instanceof Entity) sink.push(args[0]);
        if (name === "when" && args[0]) args[1](proxy);
        return proxy;
      };
    } });
    sink.push(record); return proxy;
  }
  const t = { foreground: "#000000", muted: "#777777", dim: "#999999", ansi3: "#aa8800",
              ansi4: "#0055ff", blocked: "#ff8800", ansi2: "#00aa00", selected: "#dddddd", accent: "#0000ff" };
  let pendingExec = [];
  // The app opens and closes overlays after the call. A terminal in one runs, and has
  // the keyboard; `focused()` names it only while it has.
  let terminal = null;
  const running = new Set(["t1"]);
  const open = (id, spec) => {
    const content = spec.layout?.content ?? {};
    if (content.terminal) { terminal = content.terminal; running.add(terminal); keyboard = null; }
    else if (content.mod) start({ ...content.props, overlay: id });
  };
  const close = id => {
    const at = copies.findIndex(c => c.props.overlay === id);
    if (at < 0) return;
    closeCopy(copies[at]);
  };
  const closeCopy = copy => {
    copies.splice(copies.indexOf(copy), 1);
    within(copy.outer, () => copy.instance.close?.(cx));
    end(copy.outer);
    keyboard = null;
    frame();
  };
  class Input {
    constructor() { this.text = ""; this.handlers = {}; this.owner = current; }
    value() { return this.text; } set_value(v) { this.text = v; } set_selected_range(r) { this.range = r; }
    focus() { assert.ok(!rendering); keyboard = this; }
    on(event, f) { const run = alive(this.owner, f); this.handlers[event] = () => { run({}, cx); frame(); }; }
  }
  // A test can scroll to another `y`.
  const scrollHandle = () => ({ y: 100, offset() { return { x: scrolled, y: this.y }; }, viewport_size: () => ({ width: 500, height: 300 }), content_size: () => ({ width: 500, height: 420 }),
                                scroll_to_item(index) { this.index = index; asked.push(this); } });
  const exports = {
    "gpui-kit": { View: class {}, div: element, svg: element },
    "gpui-base": { h_flex: element, v_flex: element, ScrollHandle: { new: scrollHandle }, InputState: { new: () => { assert.ok(!rendering); return new Input(); } },
                   Input: { new: state => element().state(state) }, TextView: { markdown: (id, text) => element().id(id).markdown(text) } },
    herdr: {
      exec: (cmd, args, opts) => { execCalls.push([cmd, args, opts]); let p; try { p = Promise.resolve(runOt(opts.cwd, cmd, args, opts)); } catch (e) { p = Promise.reject(e); } pendingExec.push(p.catch(() => {})); const owner = current; const settled = f => v => { if (owner.released) return new Promise(() => {}); current = owner; return f(v); }; return p.then(settled(v => v), settled(e => { throw e; })); },
      readTextFile: readText,
      hc: args => { hcCalls.push(args); return hc(args); },
      home: () => "/home/fixture", focused: () => terminal ? { ...focus(), pane: null, terminal, cwd: "/elsewhere" } : focus(), terminals: () => [...running].map(address => ({ address })), panes: () => panes(), spaces: () => spaces,
      theme: () => t, keys: () => bindings, props: () => current.copy.props, layout: () => { if (hidden(layout)) for (const c of copies) c.said = null; return layout; },
      shared: key => sharedState[key], setShared: (key, value) => { sharedState[key] = value; }, settings: () => ({ zoom }),
      run: (name, args) => {
        runs.push([name, args]);
        // The app does these in order, so the command finds a widget that was shown before it.
        if (name.startsWith("org-tasks.")) { if (layout) for (const r of runs) if (r[0] === "layout.show") act(layout, r); begin(); dispatch(name.slice("org-tasks.".length)); }
      },
      openOverlay: o => { overlays.push(o); const id = `o${overlays.length}`; queueMicrotask(() => open(id, o)); return id; },
      closeOverlay: id => { queueMicrotask(() => close(id)); return null; }, notify: n => notes.push(n),
      nextCommand: () => current.copy.next(),
      watchFolder: dir => {
        watched.push(dir);
        let resolve, reject;
        const p = new Promise((r, e) => { resolve = r; reject = e; });
        p.cancel = () => { cancels.push(dir); resolve([]); };
        watches.push({ dir, resolve, reject });
        return p;
      },
      checking: () => checking, window: () => (checking ? null : { visible }),
    },
  };
  const context = vm.createContext({ console, Promise, Set, String, performance, decodeURIComponent, window: { viewport_size: () => viewport } });
  let late = 0;
  const began = Date.now();
  vm.runInContext("Date", context).now = () => began + late;
  const mod = new vm.SourceTextModule(BUNDLE, { context });
  await mod.link(name => new vm.SyntheticModule(Object.keys(exports[name]), function () {
    for (const [key, value] of Object.entries(exports[name])) this.setExport(key, value);
  }, { context }));
  await mod.evaluate();
  function start(props) {
    const queue = [];
    let waiting = null;
    const outer = { dirty: true, owned: [] };
    const copy = {
      props, outer, said: null, live: () => Boolean(props.part) || !hidden(layout),
      receive: c => { if (waiting) { const w = waiting; waiting = null; w(c); } else queue.push(c); },
      next: () => { const owner = current; return new Promise(r => { if (queue.length) r(queue.shift()); else waiting = r; }).then(c => { current = owner; return c; }); },
    };
    outer.copy = copy;
    copies.push(copy);
    within(outer, () => { copy.instance = new mod.namespace.default(); copy.instance.init({}, cx); });
    return copy;
  }
  // The tests read the state by name, and drive the rest through the app.
  const drive = find => {
    const drawn = [];
    const root = () => find().outer;
    const render = () => { if (!find()) frame(); current = root(); frame(); frame(); drawn.length = 0; drawn.push(...root().shown.flat()); return drawn.flatMap(e => e.operations); };
    const element = id => { render(); return drawn.find(e => e.operations.some(o => o[0] === "id" && o[1] === id)); };
    // The elements from the root to the one with ID.
    const pathTo = id => {
      render();
      const search = (x, above) => {
        const record = x instanceof Entity ? x.items[0] : x?.record ?? x;
        if (!record?.operations) return null;
        const path = [...above, record];
        if (record.operations.some(o => o[0] === "id" && o[1] === id)) return path;
        for (const [op, child] of record.operations) {
          const found = op === "child" && typeof child !== "string" && search(child, path);
          if (found) return found;
        }
        return null;
      };
      const path = search(root().shown, []);
      assert.ok(path, `click region ${id} exists`);
      return path;
    };
    const idOf = e => e.operations.find(o => o[0] === "id")?.[1];
    // A press goes up from the element until something stops it, and so does the click
    // at the release, to the elements that got the press. After its own press handlers,
    // the first element on the way that tracks a focus takes the keyboard; without one,
    // the app gives it to its window, and so to the terminal. A release also goes to each
    // element that listens to the window. With TO, an x, the pointer moves before it;
    // OUTSIDE the mod, the release is no click.
    const click = async (id, { to = null, outside = false } = {}) => {
      const at = (x, button) => ({ position: { x, y: 0 }, local_position: { x, y: 200 }, bounds: { width: 1000, height: 600 }, pressed_button: button });
      const inWindow = (name, event) => { render(); for (const e of [...drawn]) e.operations.find(o => o[0] === name)?.at(-1)(event, cx); };
      const up = (name, elements, after = () => {}) => {
        const reached = [];
        stopped = false;
        for (const e of elements) {
          reached.push(e);
          e.operations.find(o => o[0] === name)?.at(-1)(at(0, "left"), cx);
          if (stopped) break;
          after(e);
        }
        return reached;
      };
      let owner = null;
      const pressed = up("on_mouse_down", pathTo(id).reverse(), e => {
        owner ??= e.operations.find(o => o[0] === "track_focus" || (o[0] === "state" && o[1] instanceof Input))?.[1] ?? null;
      }).map(idOf);
      keyboard = owner;
      await flush();
      if (to !== null) inWindow("on_window_mouse_move", at(to, "left"));
      inWindow("on_window_mouse_up", at(to ?? 0, null));
      await flush();
      if (outside) return;
      const clicked = up("on_click", pathTo(id).reverse().filter(e => pressed.includes(idOf(e)) && e.operations.some(o => o[0] === "on_click")));
      assert.ok(clicked.length, `click region ${id} has a handler`);
      await flush();
    };
    const event = async (id, name, value = {}) => {
      const el = element(id);
      assert.ok(el, `click region ${id} exists`);
      const handler = el.operations.find(o => o[0] === name)?.at(-1);
      assert.ok(handler, `click region ${id} has a handler`);
      handler(value, cx); await flush();
    };
    return { render, element, event, elements: drawn, click, state: () => find().instance.state };
  };
  frame();
  const { render, element: find, event, click, elements: drawnElements } = drive(() => main);
  const popover = drive(() => { const copy = copies.find(c => c.props.part === "popover"); assert.ok(copy, "a popover is open"); return copy; });
  const view = new Proxy({}, { get: (_, name) => ({
    switchTo: p => { current = main.outer; main.instance.dispatch(cx, [["project/switch", p]]); },
    load: () => { current = main.outer; main.instance.dispatch(cx, [["project/load"]]); },
  })[name] ?? main?.instance.state[name] ?? null });
  const settle = async () => { await Promise.all(pendingExec); pendingExec = []; await flush(); current = main?.outer; };
  // The timers of every copy, hidden or not.
  const fire = ms => timers.filter(x => x.ms === ms && !x.view.released).forEach(x => x.cb(cx));
  const [tick, poll, refresh] = [1000, 5000, 30000].map(ms => () => fire(ms));
  const command = async c => { dispatch(c); for (let i = 0; i < 4; i++) await flush(); frame(); };
  // A key goes up from the element that has the keyboard. Without one, the terminal
  // has it. So does its release, which can find the keyboard elsewhere; without UP, the
  // user holds the key.
  const key = async (k, { held = false, up = true, ...modifiers } = {}) => {
    frame();
    for (const copy of copies) {
      if (!copy.live()) continue;
      const items = copy.outer.shown.flat();
      if (!keyboard || !items.some(e => e.operations.some(o => (o[0] === "track_focus" || o[0] === "state") && o[1] === keyboard))) continue;
      const prompt = keyboard instanceof Input && k === "enter" ? keyboard : null;
      const text = k === "space" ? " " : modifiers.shift ? k.toUpperCase() : k;
      const plain = !modifiers.control && !modifiers.alt && text.length === 1;
      items.find(e => e.operations.some(o => o[0] === "on_key_down")).operations.find(o => o[0] === "on_key_down")[1](
        { key: k, key_char: plain ? text : undefined, is_held: held, modifiers }, cx);
      // An Input lets Enter through, and its own event comes after the key event.
      prompt?.handlers.submit();
      for (let i = 0; i < 3; i++) await flush();
      if (up) release(k, modifiers);
      return;
    }
    typed.push(k);
  };
  const release = (k, modifiers = {}) => {
    frame();
    for (const items of copies.filter(c => c.live()).map(c => c.outer.shown.flat()))
      if (keyboard && items.some(e => e.operations.some(o => (o[0] === "track_focus" || o[0] === "state") && o[1] === keyboard)))
        items.flatMap(e => e.operations).find(o => o[0] === "on_key_up")?.[1]({ key: k, modifiers }, cx);
  };
  // The clock of the mod goes on by MS.
  const wait = ms => { late += ms; };
  const input = () => (assert.ok(keyboard instanceof Input, "a prompt has the keyboard"), keyboard);
  // Something else takes the keyboard: the terminal of a pane, or a palette.
  const blur = async () => { terminal = null; keyboard = null; frame(); await flush(); };
  const endTerminal = async () => { running.delete("t42"); running.delete("editor"); await blur(); };
  const setVisible = v => { visible = v; if (main) main.outer.dirty = true; };
  // Keep each `timer.after` until the returned function runs, as when the app is busy.
  const hold = () => { held = []; return () => { const runs = held; held = null; for (const run of runs) run(); }; };
  const setScrolled = x => { scrolled = x; };
  const setViewport = v => { viewport = v; };
  return { sharedState, setViewport, setScrolled, view, render, settle, tick, poll, refresh, command, click, event, element: find, popover, key, release, wait, typed, input, blur, endTerminal,
           closeOverlay: close, closeCopy, frame, copies, urls, shown, flush, cx, overlays, notes, hcCalls, execCalls, runs, watched, watches, cancels, timers, entities, hold, setVisible, elements: drawnElements };
}

export const words = ops => ops.filter(o => o[0] === "child" && typeof o[1] === "string").map(o => o[1]);
// The colour set immediately before a text child.
export const colourOf = (ops, text) => {
  const i = ops.findIndex(o => o[0] === "child" && o[1] === text);
  return ops.slice(0, i).reverse().find(o => o[0] === "text_color")?.[1];
};

// The fixture runs the real ot locally on the folder; the call records where it would run.
export const remoteSpaces = [{ id: "s1", machine: null }, { id: "vps/s2", machine: "vps" }];

export const compact = (root, extra = {}) => ({ code: 0, stdout: JSON.stringify({ ok: true,
  result: { root, folder: root, memory: true, title: root, files: [`${root}/TASKS.org`], counts: [], total: 1, ...extra } }), stderr: "" });

// The mod's pure functions, loaded in this realm so that `deepEqual` accepts
// their values. Their imports from the app are never called.
export const { model, core, browser } = await (async () => {
  const stubs = { "gpui-kit": ["View", "div", "svg"], "gpui-base": ["Input", "InputState", "ScrollHandle", "TextView", "h_flex", "v_flex"] };
  const mod = new vm.SourceTextModule(BUNDLE);
  await mod.link(name => {
    const names = stubs[name] ?? ["checking", "closeOverlay", "exec", "focused", "hc", "home", "keys", "layout", "nextCommand", "notify", "openOverlay", "panes", "props", "readTextFile", "run", "settings", "setShared", "shared", "spaces", "terminals", "theme", "watchFolder", "window"];
    return new vm.SyntheticModule(names, function () { for (const n of names) this.setExport(n, class {}); });
  });
  await mod.evaluate();
  return mod.namespace;
})();
