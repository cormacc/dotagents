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
export function otRun(cwd, args) {
  const bin = process.env.ORCH_TEST_BB ? `${dirname(process.env.ORCH_TEST_BB)}:` : "";
  const r = spawnSync(OT, args, { cwd, encoding: "utf8",
                       env: { ...process.env, HOME: userInfo().homedir, PATH: `${bin}${process.env.PATH}` } });
  return { code: r.status, stdout: r.stdout, stderr: r.stderr };
}

// A remote run's `ot` arguments follow `-c`, the script and its `$0`.
const otArgs = (cwd, command, args) => otRun(cwd, command === "sh" ? args.slice(3) : args);

export async function app({ props = {}, layout = null, focus, panes, spaces = [{ id: "s1", machine: null }], bindings = [], zoom = 1, run: runOt = otArgs, readText = async () => "#!/usr/bin/env bash\n", checking = false, hc = async () => ({ code: 0, stdout: JSON.stringify({ address: "t42" }), stderr: "" }) }) {
  const elements = [], timers = [], overlays = [], notes = [], hcCalls = [], execCalls = [], runs = [], watched = [], watches = [], cancels = [];
  let visible = true, scrolled = 0, viewport = { width: 1600, height: 900 };
  const sharedState = {};
  let receiveCommand, instance;
  // The app sends a command only to a copy whose block shows.
  const hidden = node => node?.id === "org-tasks" ? Boolean(node.hidden) : (node?.children ?? []).some(hidden);
  const dispatch = c => { if (props.part || !hidden(layout)) receiveCommand?.(c); };
  const flush = () => new Promise(r => setImmediate(r));
  // As in the app: a task, a timer and a new View belong to the View whose code
  // runs, and end with it. A View draws again only when it was notified.
  let sink = [], rendering = false, afterRender = [], held = null;
  const outer = { dirty: true, owned: [] };
  const entities = new Set();
  let current = outer;
  const within = (view, f) => { const before = current; current = view; try { return f(); } finally { current = before; } };
  const drawing = (view, f) => { rendering = true; try { return within(view, f); } finally { rendering = false; } };
  class Entity {
    constructor(Class, props) {
      assert.ok(!rendering, "a new View in a render");
      this.dirty = true; this.owned = []; current.owned.push(this); entities.add(this);
      this.view = new Class(props); within(this, () => this.view.init?.(props, cx));
    }
    end() { this.released = true; entities.delete(this); for (const e of this.owned) if (!e.released) e.end(); }
    release() { assert.ok(!this.released, "this Entity has been released"); this.end(); return true; }
    flat() {
      if (this.released) return [];
      if (this.dirty) { this.dirty = false; sink = this.items = []; drawing(this, () => this.view.render(cx)); }
      return this.items.flatMap(x => x instanceof Entity ? x.flat() : [x]);
    }
  }
  const alive = (view, f) => (...args) => view.released ? undefined : within(view, () => f(...args));
  const makeCx = bound => ({
    notify(entity) { assert.ok(!entity?.released); (entity ?? bound ?? current).dirty = true; },
    new: (Class, props) => new Entity(Class, props), stop_propagation() {},
    spawn: f => { f(makeCx(current)); },
    timer: {
      every: (ms, cb) => { const run = alive(current, cb); timers.push({ ms, cb: cx => { run(cx); frame(); } }); },
      after: (_ms, cb) => { const run = alive(current, () => cb(cx)); if (held) held.push(run); else if (rendering) afterRender.push(run); else run(); },
    },
  });
  const cx = makeCx(null);
  // What the app says; a change of it draws the mod's own View again. The app draws
  // no hidden copy, and draws it when it shows.
  let said = null;
  const frame = () => {
    if (!props.part && hidden(layout)) { said = null; return; }
    const now = JSON.stringify([layout, viewport]);
    if (now === said && !outer.dirty) return;
    said = now;
    outer.dirty = false;
    outer.shown = drawing(outer, () => instance.render(cx));
    for (const run of afterRender.splice(0)) run();
  };
  function element() {
    const record = { operations: [] }, owner = current;
    const proxy = new Proxy(record, { get(target, name) {
      if (name === "operations") return target.operations;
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
  const exports = {
    "gpui-kit": { View: class {}, div: element, svg: element },
    "gpui-base": { h_flex: element, v_flex: element, ScrollHandle: { new: () => ({ offset: () => ({ x: scrolled, y: 0 }) }) } },
    herdr: {
      exec: (cmd, args, opts) => { execCalls.push([cmd, args, opts]); let p; try { p = Promise.resolve(runOt(opts.cwd, cmd, args, opts)); } catch (e) { p = Promise.reject(e); } pendingExec.push(p.catch(() => {})); const owner = current; const settled = f => v => { if (owner.released) return new Promise(() => {}); current = owner; return f(v); }; return p.then(settled(v => v), settled(e => { throw e; })); },
      readTextFile: readText,
      hc: args => { hcCalls.push(args); return hc(args); },
      home: () => "/home/fixture", focused: () => focus(), panes: () => panes(), spaces: () => spaces,
      theme: () => t, keys: () => bindings, props: () => props, layout: () => { if (hidden(layout)) said = null; return layout; },
      shared: key => sharedState[key], setShared: (key, value) => { sharedState[key] = value; }, settings: () => ({ zoom }),
      run: (name, args) => { runs.push([name, args]); if (name.startsWith("org-tasks.")) dispatch(name.slice("org-tasks.".length)); },
      openOverlay: o => { overlays.push(o); return "o1"; }, notify: n => notes.push(n),
      nextCommand: () => new Promise(r => { receiveCommand = r; }),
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
  const context = vm.createContext({ console, Promise, Set, String, performance, window: { viewport_size: () => viewport } });
  const mod = new vm.SourceTextModule(BUNDLE, { context });
  await mod.link(name => new vm.SyntheticModule(Object.keys(exports[name]), function () {
    for (const [key, value] of Object.entries(exports[name])) this.setExport(key, value);
  }, { context }));
  await mod.evaluate();
  instance = new mod.namespace.default();
  instance.init({}, cx);
  // The tests read the state by name, and drive the rest through the app.
  const view = new Proxy({}, { get: (_, name) => ({
    select: async () => { dispatch("select"); for (let i = 0; i < 5; i++) await flush(); },
    switchTo: p => instance.dispatch(cx, [["project/switch", p]]),
    load: () => instance.dispatch(cx, [["project/load"]]),
  })[name] ?? instance.state[name] ?? null });
  const settle = async () => { await Promise.all(pendingExec); pendingExec = []; await flush(); current = outer; };
  // The app gives a render's deferred refresh its turn before the next frame.
  const render = () => { current = outer; frame(); frame(); elements.length = 0; elements.push(...outer.shown.flat()); return elements.flatMap(e => e.operations); };
  const tick = () => timers.find(x => x.ms === 1000).cb(cx);
  const poll = () => timers.find(x => x.ms === 5000).cb(cx);
  const refresh = () => timers.find(x => x.ms === 30000).cb(cx);
  const command = async c => { dispatch(c); await flush(); };
  const click = async id => {
    render();
    const el = elements.find(e => e.operations.some(o => o[0] === "id" && o[1] === id));
    assert.ok(el, `click region ${id} exists`);
    const handler = el.operations.find(o => o[0] === "on_click")?.[1];
    assert.ok(handler, `click region ${id} has a handler`);
    handler({}, cx); await flush();
  };
  const setVisible = v => { visible = v; outer.dirty = true; };
  // Keep each `timer.after` until the returned function runs, as when the app is busy.
  const hold = () => { held = []; return () => { const runs = held; held = null; for (const run of runs) run(); }; };
  const setScrolled = x => { scrolled = x; };
  const setViewport = v => { viewport = v; };
  return { sharedState, setViewport, setScrolled, view, render, settle, tick, poll, refresh, command, click, flush, cx, overlays, notes, hcCalls, execCalls, runs, watched, watches, cancels, timers, entities, hold, setVisible, elements };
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
export const { model, core } = await (async () => {
  const stubs = { "gpui-kit": ["View", "div", "svg"], "gpui-base": ["ScrollHandle", "h_flex", "v_flex"] };
  const mod = new vm.SourceTextModule(BUNDLE);
  await mod.link(name => {
    const names = stubs[name] ?? ["checking", "exec", "focused", "hc", "home", "keys", "layout", "nextCommand", "notify", "openOverlay", "panes", "props", "readTextFile", "run", "settings", "setShared", "shared", "spaces", "theme", "watchFolder", "window"];
    return new vm.SyntheticModule(names, function () { for (const n of names) this.setExport(n, class {}); });
  });
  await mod.evaluate();
  return mod.namespace;
})();
