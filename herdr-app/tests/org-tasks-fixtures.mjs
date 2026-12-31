// The mod host that the org-tasks tests share. Builder-spy contracts are not
// native layout or rendering evidence. The models come from the real `ot`.
import assert from "node:assert/strict";
import vm from "node:vm";
import { AsyncLocalStorage } from "node:async_hooks";
import { readFile } from "node:fs/promises";
import { mkdtempSync, writeFileSync } from "node:fs";
import { spawnSync } from "node:child_process";
import { userInfo } from "node:os";
import { dirname, join, resolve } from "node:path";
import { fileURLToPath } from "node:url";

const OT = resolve("skills/org-tasks/scripts/ot");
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

const find = (node, id) => node?.id === id ? node : (node?.children ?? []).map(n => find(n, id)).find(Boolean);
const COLOURS = ["bg", "text_color", "border_color"];

// The app with one window. `props` are those of the copy of the mod that the returned
// functions drive; `button` adds the copy of the tab row, and the app adds a copy for
// each popover, `popover()`.
export async function app({ props = {}, layout = null, focus, terminals = () => [], panes, spaces = [{ id: "s1", machine: null }], bindings = [], zoom = 1, run: runOt = otArgs, readText = async () => "#!/usr/bin/env bash\n", checking = false, button = false, hc = async () => ({ code: 0, stdout: JSON.stringify({ address: "t42" }), stderr: "" }) }) {
  const overlays = [], closedOverlays = [], notes = [], opened = [], hcCalls = [], execCalls = [], runs = [], watched = [], watches = [], cancels = [];
  let visible = true, scrolled = 0, viewport = { width: 1600, height: 900 }, held = false, pendingExec = [], skipped = 0;
  // The focus handle or text field that has the keyboard, or null for a terminal.
  let keyboard = null;
  const sharedState = {}, copies = [], inputs = [];
  // The copy whose code runs, also after an await.
  const scope = new AsyncLocalStorage(), current = () => scope.getStore() ?? copies[0];
  // Hidden by the layout: such a copy gets no draw and no command.
  const hidden = node => node?.id === "org-tasks" ? Boolean(node.hidden) : (node?.children ?? []).some(hidden);
  const shows = copy => Boolean(copy.instance) && !copy.closed && (Boolean(copy.props.part) || !hidden(layout));
  const dispatch = name => { for (const c of copies.filter(shows)) (c.receive ?? (n => c.inbox.push(n)))(name); };
  // The app drops what a closed copy waits for.
  const bound = promise => {
    const copy = current();
    return new Promise((resolve, reject) => promise.then(v => copy.closed || resolve(v), e => copy.closed || reject(e)));
  };
  const notRendering = what => assert.ok(!copies.some(c => c.rendering), `${what} in a render`);

  function element() {
    const record = { operations: [] };
    const proxy = new Proxy(record, { get(target, name) {
      if (name === "operations") return target.operations;
      return (...args) => {
        if (COLOURS.includes(name)) assert.match(String(args[0]), /^#[0-9a-f]{6}([0-9a-f]{2})?$/i, `${name} takes a colour`);
        target.operations.push([name, ...args]);
        if (name === "when" && args[0]) args[1](proxy);
        return proxy;
      };
    } });
    current().elements.push(record); return proxy;
  }
  const t = { foreground: "#000000", muted: "#777777", dim: "#999999", ansi3: "#aa8800", background: "#ffffff", popover: "#fafafa", surface: "#f4f4f4", raised: "#f8f8f8", border: "#cccccc",
              ansi4: "#0055ff", blocked: "#ff8800", ansi2: "#00aa00", selected: "#dddddd", hover: "#eeeeee", accent: "#0000ff" };
  const focusable = extra => { const handle = { focus: () => { notRendering("focus"); keyboard = handle; }, is_focused: () => keyboard === handle, ...extra }; return handle; };
  const InputState = { new: ({ value = "" } = {}) => {
    notRendering("InputState.new");
    const submits = [], input = focusable({ value: () => value, type: text => { value += text; }, submit: (...args) => submits.forEach(f => f(...args)),
                                            on: (event, f) => { assert.equal(event, "submit"); submits.push(f); }, set_value: text => { value = text; } });
    inputs.push(input);
    return input;
  } };
  // `scroll_to_item` waits for the next draw, which must have that child.
  const ScrollHandle = { new: () => {
    notRendering("ScrollHandle.new");
    const handle = { y: 0, target: null, revealed: null, offset: () => ({ x: scrolled, y: handle.y }), scroll_to_item: i => { handle.target = i; },
                     viewport_size: () => ({ width: 500, height: 200 }), content_size: () => ({ width: 500, height: 450 }) };
    return handle;
  } };
  const exports = {
    "gpui-kit": { View: class {}, div: element, svg: element },
    "gpui-base": { h_flex: element, v_flex: element, ScrollHandle, InputState, Input: { new: input => element().input(input) },
                   TextView: { markdown: (id, text) => element().id(id).markdown(text) } },
    herdr: {
      exec: (cmd, args, opts) => { execCalls.push([cmd, args, opts]); let p; try { p = Promise.resolve(runOt(opts.cwd, cmd, args, opts)); } catch (e) { p = Promise.reject(e); } pendingExec.push(p.catch(() => {})); return bound(p); },
      readTextFile: path => bound(readText(path)),
      hc: args => { hcCalls.push(args); return bound(hc(args)); },
      home: () => "/home/fixture", focused: () => { const c = current(); if (c?.rendering) c.readsFocus = true; return focus(); }, panes: () => panes(), spaces: () => spaces,
      terminals: () => { const c = current(); if (c?.rendering) c.readsFocus = true; return terminals().map(address => ({ address })); },
      theme: () => t, keys: () => bindings, props: () => current().props, layout: () => layout,
      shared: key => sharedState[key], setShared: (key, value) => { sharedState[key] = value; }, settings: () => ({ zoom }),
      run: (name, args) => {
        runs.push([name, args]);
        // The block shows, and its copy starts, after what the caller does now.
        if (name === "layout.show") { find(layout, args.id).hidden = false; setImmediate(() => copies.forEach(c => c.instance || c.begin())); }
        if (name.startsWith("org-tasks.")) dispatch(name.slice("org-tasks.".length));
      },
      openOverlay: o => {
        const id = `o${overlays.push(o)}`, { content } = o.layout;
        if (content.mod) setImmediate(() => open({ ...content.props, overlay: id }));
        return id;
      },
      closeOverlay: id => { setImmediate(() => close(id)); },
      notify: n => notes.push(n),
      nextCommand: () => {
        const copy = current();
        return bound(new Promise(r => {
          if (copy.inbox.length) return r(copy.inbox.shift());
          copy.receive = name => { copy.receive = null; r(name); };
        }));
      },
      watchFolder: dir => {
        watched.push(dir);
        let resolve, reject;
        const p = bound(new Promise((r, e) => { resolve = r; reject = e; }));
        p.cancel = () => { cancels.push(dir); resolve([]); };
        watches.push({ dir, resolve, reject });
        return p;
      },
      checking: () => checking, window: () => (checking ? null : { visible }),
    },
  };
  const context = vm.createContext({ console, JSON, Promise, Set, String, Date: { now: () => Date.now() + skipped }, window: { viewport_size: () => viewport } });
  // Keep the promise, so that two modules that import a third one share it.
  const cache = new Map();
  const load = (specifier, parent) => {
    const key = exports[specifier] ? specifier : new URL(specifier, parent).href;
    if (!cache.has(key)) cache.set(key, make(key));
    return cache.get(key);
  };
  const make = async key => exports[key]
    ? new vm.SyntheticModule(Object.keys(exports[key]), function () {
        for (const [name, value] of Object.entries(exports[key])) this.setExport(name, value);
      }, { context })
    : new vm.SourceTextModule(await readFile(fileURLToPath(key), "utf8"), { context, identifier: key });
  const mod = await load(new URL("../mods/org-tasks/main.js", import.meta.url).href);
  // Node links the whole graph from here; a link of each module on its own races
  // over the modules that two others share.
  await mod.link((name, referring) => load(name, referring.identifier));
  await mod.evaluate();

  // As in the app: all copies share the modules, a spawned task starts at once, a
  // render refuses `notify`, and a draw follows a change.
  function open(copyProps) {
    const copy = { props: copyProps, elements: [], timers: [], inbox: [], receive: null, afterRender: [], dirty: true, closed: false, rendering: false, instance: null };
    const enter = f => scope.run(copy, f);
    const cx = copy.cx = {
      notify() { notRendering("notify"); assert.ok(!copy.closed, "notify of a closed copy"); copy.dirty = true; later(); },
      spawn: f => { enter(() => f(cx)); }, stop_propagation: () => { copy.stopped = true; },
      focus_handle: () => { notRendering("focus_handle"); return focusable(); },
      open_url: url => { if (!/^https?:/.test(url)) throw Error("only web addresses"); opened.push(url); },
      timer: { every: (ms, cb) => copy.timers.push({ ms, cb }),
               after: (_ms, cb) => { if (copy.rendering) copy.afterRender.push(cb); else setImmediate(() => copy.closed || enter(() => cb(cx))); } } };
    copy.sync = () => { for (const cb of copy.afterRender.splice(0)) enter(() => cb(cx)); };
    copy.render = () => {
      if (!copy.instance) copy.begin();
      if (!copy.instance) return [];
      let draws = 0;
      do {
        assert.ok(++draws < 10, "the draws end");
        copy.dirty = copy.readsFocus = false; copy.elements.length = 0; copy.rendering = true;
        try { copy.root = enter(() => copy.instance.render(cx)); } finally { copy.rendering = false; }
        scrollAreas(copy);
        if (!held) copy.sync();
      } while (copy.dirty);
      return copy.elements.flatMap(e => e.operations);
    };
    const later = () => setImmediate(() => { if (copy.dirty && visible && shows(copy)) copy.render(); });
    copy.element = id => {
      copy.render();
      const el = copy.elements.find(e => e.operations.some(o => o[0] === "id" && o[1] === id));
      assert.ok(el, `${id} exists`);
      return el;
    };
    copy.handler = (id, op) => {
      const handler = copy.element(id).operations.find(o => o[0] === op)?.at(-1);
      assert.ok(handler, `${id} has ${op}`);
      return (...args) => enter(() => handler(...args));
    };
    // Send a pointer event to the element `id`, then to those around it until one stops it.
    const point = (id, op) => {
      const path = pathTo(copy.element(id)), idOf = el => el.operations.find(o => o[0] === "id")?.[1];
      copy.stopped = false;
      // Only what got the press gets the click.
      if (op === "on_mouse_down") copy.pressed = new Set();
      // The window gives each release to its observers, also for a click.
      if (op === "on_mouse_up") for (const el of copy.elements) for (const [, , f] of el.operations.filter(o => o[0] === "on_window_mouse_up"))
        enter(() => f({ position: { x: 0, y: 0 }, local_position: { x: 0, y: 0 }, bounds: { x: 0, y: 0, width: 1000, height: 600 } }, cx));
      let takes = op === "on_mouse_down";
      for (const el of path.reverse().filter(el => op !== "on_click" || copy.pressed.has(idOf(el)))) {
        if (op === "on_mouse_down" && !copy.stopped) copy.pressed.add(idOf(el));
        for (const [, ...args] of el.operations.filter(o => o[0] === op && (op === "on_click" || o[1] === "left")))
          if (!copy.stopped) enter(() => args.at(-1)({ position: { x: 0, y: 0 } }, cx));
        // The innermost element that tracks a focus takes the keyboard after its handlers.
        const own = el.operations.find(o => o[0] === "track_focus" || o[0] === "input")?.[1];
        if (takes && own && !copy.stopped) { keyboard = own; takes = false; }
      }
    };
    // The elements from the root to `target`.
    const pathTo = target => {
      const inner = el => el.operations.flatMap(o => o[0] === "child" ? [o[1]] : o[0] === "children" ? o[1] : []).filter(c => c?.operations);
      const seek = el => {
        if (el.operations === target.operations) return [el];
        for (const c of inner(el)) { const path = seek(c); if (path) return [el, ...path]; }
        return null;
      };
      return seek(copy.root);
    };
    // As in the app, each event goes to what the draw after the last one shows.
    copy.click = async id => {
      copy.handler(id, "on_click");
      for (const op of ["on_mouse_down", "on_mouse_up", "on_click"]) { point(id, op); await flush(); }
    };
    // The frame of this copy, which gets the keys, or undefined without the keyboard.
    const frame = () => {
      copy.render();
      const inputs = copy.elements.flatMap(e => e.operations.filter(o => o[0] === "input").map(o => o[1]));
      return copy.elements.find(e => e.operations.some(o => o[0] === "track_focus" && (o[1] === keyboard || inputs.includes(keyboard))));
    };
    // A press of `name`, such as "shift-d", which must reach this copy, and its release, which
    // goes to what has the keyboard then. A held key gives only presses, without `is_held` on X11.
    copy.key = async (name, is_held = false, released = !is_held) => {
      const mods = name.split("-"), key = mods.pop(), has = m => mods.includes(m);
      const focused = frame();
      assert.ok(focused, `the view has the keyboard for ${name}`);
      const event = { key, is_held, modifiers: { control: has("ctrl"), shift: has("shift"), alt: has("alt"), platform: has("cmd") } };
      const input = keyboard;
      enter(() => focused.operations.find(o => o[0] === "on_key_down")[1](event, cx));
      if (key === "enter" && input === keyboard) enter(() => input.submit?.({}, cx));
      await flush();
      // The release goes to what has the keyboard by now, also in another copy.
      if (released) for (const c of copies) if (!c.closed) c.up({ key, modifiers: {} });
    };
    copy.up = event => enter(() => frame()?.operations.find(o => o[0] === "on_key_up")?.[1](event, cx));
    // The app draws again only for what the last render read.
    copy.refocus = () => { if (copy.readsFocus) { copy.dirty = true; later(); } };
    copies.push(copy);
    // A copy starts when its block first shows.
    copy.begin = () => {
      if (!copy.props.part && hidden(layout)) return;
      copy.instance = new mod.namespace.default();
      enter(() => copy.instance.init({}, cx));
      if (!checking) later();
    };
    copy.begin();
    return copy;
  }

  // What the draw does with the scroll handles and the keyboard.
  function scrollAreas(copy) {
    for (const { operations } of copy.elements) {
      const handle = operations.find(o => o[0] === "track_scroll")?.[1];
      if (!handle || handle.target === null || handle.target === undefined) continue;
      const child = operations.flatMap(o => o[0] === "child" ? [o[1]] : o[0] === "children" ? o[1] : [])[handle.target];
      assert.ok(child, "the scroll area has that child");
      const op = name => child.operations.find(o => o[0] === name)?.[1];
      handle.revealed = op("id") ?? null;
      if (op("top") !== undefined) handle.y = op("top");
      handle.target = null;
    }
    const drawn = c => c.elements.flatMap(e => e.operations.filter(o => ["track_focus", "input"].includes(o[0])).map(o => o[1]));
    if (keyboard && copy.held?.includes(keyboard) && !drawn(copy).includes(keyboard)) keyboard = null;
    copy.held = drawn(copy);
  }

  function close(id) {
    closedOverlays.push(id);
    const copy = copies.find(c => !c.closed && c.props.overlay === id);
    if (copy) end(copy);
  }

  function end(copy) {
    scope.run(copy, () => copy.instance.close?.(copy.cx));
    copy.closed = true;
    keyboard = null;
  }

  const main = open(props), tabRow = button ? open({ part: "button" }) : null;
  const flush = async () => { for (let i = 0; i < 4; i++) await new Promise(r => setImmediate(r)); };
  const { cx } = main;
  // The tests read the state by name, and drive the rest through the app.
  const view = new Proxy({}, { get: (_, name) => ({
    select: async () => { dispatch("select"); for (let i = 0; i < 5; i++) await flush(); },
    switchTo: p => main.instance.project.switchTo(cx, p),
    load: () => main.instance.project.load(cx),
  })[name] ?? main.instance?.state[name] ?? null });
  const settle = async () => { await Promise.all(pendingExec); pendingExec = []; await flush(); };
  // Keep what a render asks for until the returned function runs, as when the app is busy.
  const hold = () => { held = true; return () => { held = false; main.sync(); }; };
  const every = ms => () => { for (const c of copies.filter(c => !c.closed)) for (const x of c.timers) if (x.ms === ms) scope.run(c, () => x.cb(c.cx)); };
  const refresh = every(30000);
  // Read again, but do not draw the result.
  const reread = async () => { refresh(); for (let i = 0; i < 20; i++) await null; };
  // Let `ms` pass.
  const pass = ms => { skipped += ms; };
  return { pass, sharedState, inputs, reread, view, settle, hold, flush, cx, overlays, closedOverlays, notes, opened, hcCalls, execCalls, runs, watched, watches, cancels,
           render: main.render, click: main.click, key: main.key, handler: main.handler, element: main.element, elements: main.elements, timers: main.timers, get instance() { return main.instance; }, button: tabRow,
           tick: every(1000), poll: every(5000), refresh, command: async c => { dispatch(c); await flush(); },
           popover: () => copies.find(c => !c.closed && c.props.part === "popover") ?? null, close, typing: () => keyboard, release: () => { keyboard = null; }, refocus: () => copies.forEach(c => c.closed || c.refocus()),
           // What a switch of the layout does with the widget.
           replace: () => { end(main); return open(props); },
           setVisible: v => { visible = v; }, setScrolled: x => { scrolled = x; }, setViewport: v => { viewport = v; } };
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
