// The model comes from the real `ot compact`, so these tests also pin the ot/mod contract.
import test from "node:test";
import assert from "node:assert/strict";
import { mkdtempSync, mkdirSync, writeFileSync, rmSync } from "node:fs";
import { tmpdir } from "node:os";
import { join } from "node:path";
import { PARENT, ids, app, colourOf, compact, heading, otRun, project, remoteSpaces, words } from "./org-tasks-fixtures.mjs";

test("selected task renders every STARTED child, then the next one", async () => {
  const dir = project(PARENT);
  try {
    const a = await app({ focus: () => ({ space: "s1", pane: "p1", cwd: dir }),
                          panes: () => [{ pane: "p1", status: "idle", cwd: dir }] });
    await a.settle();
    const ops = a.render(), w = words(ops);
    assert.ok(w.some(x => x.startsWith("Tasks :: ")), "the title comes from ot");
    const labels = w.filter(x => / \[[0-9]{8}\]$/.test(x));
    assert.deepEqual(labels, ["Parent [11111111]", "Alpha [22222222]", "Beta [33333333]", "Gamma [44444444]"]);
    assert.ok(w.includes("0/4"), "progress on the first started row");
    assert.ok(w.includes("..."), "hidden pending work");
    assert.equal(colourOf(ops, "Alpha [22222222]"), "#000000", "started rows are current");
    assert.equal(colourOf(ops, "Beta [33333333]"), "#000000", "parallel started rows are current too");
    assert.equal(colourOf(ops, "Parent [11111111]"), "#777777");
    assert.equal(colourOf(ops, "Gamma [44444444]"), "#777777");
    assert.equal(colourOf(ops, "STARTED"), "#0055ff");
    assert.equal(JSON.stringify(a.execCalls.map(c => [c[0], c[1], c[2].cwd])), JSON.stringify([["/home/fixture/.agents/skills/org-tasks/scripts/ot", ["compact", "--format", "json"], dir]]));
  } finally { rmSync(dir, { recursive: true, force: true }); }
});

test("a missing ot shows as not installed, with its path; a present one that fails to start does not", async () => {
  const fail = () => { throw Error("cannot start"); };
  for (const [readText, expected] of [
    [async () => null, "ot not installed at /home/fixture/.agents/skills/org-tasks/scripts/ot. See https://github.com/cormacc/dotagents/blob/main/skills/herdr-orch/references/install-surfaces.md"],
    [async () => "#!/usr/bin/env bash\n", "ot failed: cannot start"]]) {
    const a = await app({ focus: () => ({ space: "s1", pane: "p1", cwd: "/work" }),
                          panes: () => [{ pane: "p1", status: "idle", cwd: "/work" }], run: fail, readText });
    await a.settle(); await a.flush();
    assert.ok(words(a.render()).includes(expected), JSON.stringify(words(a.render())));
  }
});

// The operations of the element that holds `text`, from its preceding `div`
// call: the spy records each element's builder calls in order.
const ownOps = (ops, text) => {
  const i = ops.findIndex(o => o[0] === "child" && o[1] === text);
  const start = ops.slice(0, i).findLastIndex(o => o[0] === "id" || o[0] === "child" && typeof o[1] !== "string");
  return ops.slice(start + 1, i + 1).map(o => o[0]);
};

for (const [name, selected, content] of [["above the selected-task rows", PARENT, "Gamma [44444444]"],
                                         ["above the status counts without a selection", null, "5 tasks:"]]) {
  test(`one muted key hint sits right of the title, ${name}`, async () => {
    const dir = project(selected);
    const hint = "cmd-shift-t: select / cmd-shift-o: show/hide";
    try {
      const a = await app({ focus: () => ({ space: "s1", pane: "p1", cwd: dir }),
                            panes: () => [{ pane: "p1", status: "idle", cwd: dir }],
                            bindings: [{ section: "global", keys: "cmd-shift-t", action: "org-tasks.select" },
                                       { section: "global", keys: "cmd-shift-o", action: "layout.toggle:org-tasks" }] });
      await a.settle();
      const ops = a.render(), w = words(ops);
      assert.ok(w.includes(content), `control: the content shows, got ${JSON.stringify(w)}`);
      assert.equal(w.filter(x => x.includes(": select") || x.includes(": show/hide")).length, 1, "one hint line");
      const title = w.findIndex(x => x.startsWith("Tasks :: "));
      assert.ok(title >= 0, `control: the title shows, got ${JSON.stringify(w)}`);
      assert.equal(w[title + 1], hint, "the hint follows the title");
      assert.ok(w.indexOf(content) > title + 1, "the content follows the title row");
      // The title and the hint are the two element children of one row.
      const row = ops.findIndex(o => o[0] === "id" && o[1] === "org-tasks-title");
      assert.ok(row >= 0, "control: the title row exists");
      const end = ops.findIndex((o, i) => i > row && o[0] === "id");
      assert.equal(ops.slice(row, end).filter(o => o[0] === "child" && typeof o[1] !== "string").length, 3, "title, hint and mode control share the row");
      assert.equal(colourOf(ops, hint), "#777777");
      assert.ok(ownOps(ops, hint).includes("flex_none"), JSON.stringify(ownOps(ops, hint)));
      assert.ok(!ownOps(ops, hint).includes("text_center"), JSON.stringify(ownOps(ops, hint)));
    } finally { rmSync(dir, { recursive: true, force: true }); }
  });
}

test("no key-hint line shows when neither action is bound", async () => {
  const dir = project(PARENT);
  try {
    const a = await app({ focus: () => ({ space: "s1", pane: "p1", cwd: dir }),
                          panes: () => [{ pane: "p1", status: "idle", cwd: dir }] });
    await a.settle();
    const w = words(a.render());
    assert.ok(w.includes("Gamma [44444444]"), "control: the rows show");
    assert.ok(!w.some(x => x.includes(": select") || x.includes(": show/hide")), JSON.stringify(w));
  } finally { rmSync(dir, { recursive: true, force: true }); }
});

test("a shell pane shows its folder's tasks; a mod pane shows none", async () => {
  const dir = project(PARENT);
  try {
    let focus = { space: "s1", pane: "p1", cwd: dir };
    const panes = [{ pane: "p1", status: "idle", cwd: dir }, { pane: "p2", status: null, cwd: dir }];
    const a = await app({ focus: () => focus, panes: () => panes, spaces: [{ id: "s1", machine: null }, { id: "s2", machine: "vps" }] });
    await a.settle();
    assert.ok(words(a.render()).includes("Alpha [22222222]"), "control: the agent shows tasks");
    focus = { space: "s1", pane: "p2", cwd: dir };
    a.tick(); a.tick(); await a.settle();
    let w = words(a.render());
    assert.ok(w.includes("Alpha [22222222]"), "the shell pane shows its folder's tasks");
    focus = { space: "s1", pane: null, terminal: null, cwd: dir };
    a.tick(); a.tick();
    w = words(a.render());
    assert.ok(!w.includes("Alpha [22222222]"));
    assert.ok(w.some(x => /Focus a terminal/.test(x)));
  } finally { rmSync(dir, { recursive: true, force: true }); }
});

test("a remote space runs its own ot on that machine and polls instead of watching", async () => {
  const dir = project(PARENT);
  try {
    let focus = { space: "s1", pane: "p1", cwd: dir };
    const panes = [{ pane: "p1", status: "idle", cwd: dir }, { pane: "vps/p2", status: "idle", cwd: dir }];
    const a = await app({ focus: () => focus, panes: () => panes, spaces: remoteSpaces });
    await a.settle();
    assert.deepEqual(a.watched, [dir], "control: a local project is watched");
    a.poll(); await a.settle();
    assert.equal(a.execCalls.length, 1, "control: the remote poll ignores a local project");
    focus = { space: "vps/s2", pane: "vps/p2", cwd: dir };
    a.tick(); a.tick(); await a.settle();
    assert.ok(words(a.render()).includes("Alpha [22222222]"), "the remote project's tasks show");
    const [cmd, args, opts] = a.execCalls.at(-1);
    assert.equal(cmd, "sh");
    assert.equal(JSON.stringify(args.slice(2)), JSON.stringify(["ot", "compact", "--format", "json"]));
    assert.match(args[1], /\$HOME\/\.agents\/skills\/org-tasks\/scripts\/ot/, "that machine's home-installed ot");
    assert.equal(JSON.stringify(opts), JSON.stringify({ cwd: dir, on: "vps" }));
    assert.deepEqual(a.watched, [dir], "no watch on this computer for a remote root");
    const runs = a.execCalls.length;
    a.refresh(); await a.settle();
    assert.equal(a.execCalls.length, runs, "the 30 s local fallback skips a remote project");
    a.poll(); await a.settle();
    assert.equal(a.execCalls.length, runs + 1, "the 5 s poll reloads a remote project");
  } finally { rmSync(dir, { recursive: true, force: true }); }
});

test("the remote poll skips while a run is in flight", async () => {
  const resolvers = [];
  const a = await app({ focus: () => ({ space: "vps/s2", pane: "vps/p1", cwd: "/fixture" }),
                        panes: () => [{ pane: "vps/p1", status: "idle", cwd: "/fixture" }], spaces: remoteSpaces,
                        run: () => new Promise(r => resolvers.push(r)) });
  assert.equal(resolvers.length, 1, "control: the first run is in flight");
  a.poll(); a.poll();
  assert.equal(resolvers.length, 1, "no second run while the first is in flight");
  resolvers[0]({ code: 0, stdout: JSON.stringify({ ok: true, result: { title: "t", files: [] } }), stderr: "" });
  await a.flush();
  a.poll();
  assert.equal(resolvers.length, 2, "the next poll runs once the first has ended");
});

test("a remote ot reported missing shows as not installed on that machine; another failure does not", async () => {
  for (const [result, expected] of [
    [{ code: 127, stdout: "", stderr: "org-tasks: ot not installed at /home/u/.agents/skills/org-tasks/scripts/ot\n" },
     `ot not installed at vps:/home/u/.agents/skills/org-tasks/scripts/ot. See https://github.com/cormacc/dotagents/blob/main/skills/herdr-orch/references/install-surfaces.md`],
    [{ code: 127, stdout: "", stderr: "/home/u/.agents/skills/org-tasks/scripts/ot: line 3: exec: bb: not found\n" },
     "ot failed: /home/u/.agents/skills/org-tasks/scripts/ot: line 3: exec: bb: not found"]]) {
    const a = await app({ focus: () => ({ space: "vps/s2", pane: "vps/p1", cwd: "/work" }),
                          panes: () => [{ pane: "vps/p1", status: "idle", cwd: "/work" }], spaces: remoteSpaces,
                          run: () => result });
    await a.settle();
    assert.ok(words(a.render()).includes(expected), JSON.stringify(words(a.render())));
  }
});

test("select on a remote space opens that machine's ot tui", async () => {
  const a = await app({ focus: () => ({ space: "vps/s2", pane: "vps/p1", cwd: "/work" }),
                        panes: () => [{ pane: "vps/p1", status: "idle", cwd: "/work" }], spaces: remoteSpaces,
                        run: () => new Promise(() => {}) });
  await a.view.select(a.cx);
  const call = a.hcCalls[0];
  assert.equal(JSON.stringify(call.slice(0, 9)), JSON.stringify(["run", "--json", "--bg", "--no-parent", "--rm", "--on", "vps", "--cwd", "/work"]));
  assert.equal(JSON.stringify([...call.slice(9, 12), ...call.slice(13)]), JSON.stringify(["--", "sh", "-c", "ot", "tui"]));
  assert.match(call[12], /\$HOME\/\.agents\/skills\/org-tasks\/scripts\/ot/);
  assert.equal(a.overlays.length, 1);
});

test("a project without task memory and a failing ot give explicit lines", async () => {
  // Outside the repository, so ot finds no ancestor TASKS.org.
  const empty = mkdtempSync(join(tmpdir(), "org-tasks-empty-"));
  try {
    const a = await app({ focus: () => ({ space: "s1", pane: "p1", cwd: empty }),
                          panes: () => [{ pane: "p1", status: "idle", cwd: empty }] });
    await a.settle();
    const w = words(a.render());
    assert.ok(w.some(x => x.startsWith("No TASKS.org in ")), `explicit state, got ${JSON.stringify(w)}`);
    assert.ok(!w.some(x => /tasks:?$/.test(x)), "no count line");
  } finally { rmSync(empty, { recursive: true, force: true }); }
});

test("select opens ot tui in a dialog around a detached terminal", async () => {
  const dir = project(PARENT);
  try {
    const a = await app({ focus: () => ({ space: "s1", pane: "p1", cwd: dir }),
                          panes: () => [{ pane: "p1", status: "idle", cwd: dir }] });
    await a.settle();
    await a.view.select(a.cx);
    assert.equal(JSON.stringify(a.hcCalls), JSON.stringify([["run", "--json", "--bg", "--no-parent", "--rm", "--cwd", dir, "--", "/home/fixture/.agents/skills/org-tasks/scripts/ot", "tui"]]));
    assert.equal(a.overlays.length, 1);
    assert.equal(a.overlays[0].kind, "dialog");
    assert.equal(JSON.stringify(a.overlays[0].layout), JSON.stringify({ type: "block", content: { terminal: "t42" } }));
  } finally { rmSync(dir, { recursive: true, force: true }); }
});

test("the block fits the rows column and resizes only when it changes", async () => {
  const a = await app({ focus: () => null, panes: () => [], zoom: 2 });
  const ops = a.render();
  const handler = ops.slice(ops.findIndex(o => o[0] === "id" && o[1] === "org-tasks-rows")).find(o => o[0] === "on_size_change")?.[1];
  assert.ok(handler, "the rows column reports its size");
  handler({ width: 500, height: 81 }, a.cx);
  handler({ width: 600, height: 81 }, a.cx);
  handler({ width: 500, height: 41 }, a.cx);
  assert.equal(JSON.stringify(a.runs), JSON.stringify([["layout.resize", { id: "org-tasks", px: 53 }],
                                                       ["layout.resize", { id: "org-tasks", px: 33 }]]),
               "81 logical px at zoom 2 is 41 px at zoom 1, plus 6 px padding above and below");
});

test("select without a project explains instead of opening", async () => {
  const a = await app({ focus: () => ({ space: "s1", pane: "p2" }), panes: () => [{ pane: "p2", status: null }] });
  await a.view.select(a.cx);
  assert.equal(a.overlays.length, 0);
  assert.equal(a.hcCalls.length, 0);
  assert.match(a.notes[0].body, /folder unknown/);
});

test("a pane in a subdirectory watches the project root that ot resolved", async () => {
  const dir = project(PARENT), sub = join(dir, "src", "deep");
  mkdirSync(sub, { recursive: true });
  try {
    const a = await app({ focus: () => ({ space: "s1", pane: "p1", cwd: sub }),
                          panes: () => [{ pane: "p1", status: "idle", cwd: sub }] });
    await a.settle();
    assert.ok(words(a.render()).includes("Alpha [22222222]"), "control: the subdirectory pane shows the project's tasks");
    assert.deepEqual(a.watched, [dir]);
  } finally { rmSync(dir, { recursive: true, force: true }); }
});

test("a slower earlier run never replaces a later result", async () => {
  const resolvers = [];
  const a = await app({ focus: () => ({ space: "s1", pane: "p1", cwd: "/fixture" }),
                        panes: () => [{ pane: "p1", status: "idle", cwd: "/fixture" }],
                        run: () => new Promise(r => resolvers.push(r)) });
  a.view.load(a.cx);
  const result = title => ({ code: 0, stdout: JSON.stringify({ ok: true, result: { title, files: [] } }), stderr: "" });
  assert.equal(resolvers.length, 2, "the initial run and the reload are both in flight");
  resolvers[1](result("new"));
  await a.flush();
  assert.equal(a.view.model.title, "new", "control: the later run installs");
  resolvers[0](result("old"));
  await a.flush();
  assert.equal(a.view.model.title, "new");
});

test("focusing another terminal loads its project on the first poll; a folder change inside one terminal waits for a second", async () => {
  const dirs = [project(PARENT), project(PARENT), project(PARENT)];
  try {
    let focus = { space: "s1", pane: "p1", cwd: dirs[0] };
    const cwds = { p1: dirs[0], p2: dirs[1] };
    const a = await app({ focus: () => focus, panes: () => Object.entries(cwds).map(([pane, cwd]) => ({ pane, status: "idle", cwd })) });
    await a.settle();
    const loaded = () => a.execCalls.filter(c => c[2].cwd !== dirs[0]).map(c => c[2].cwd);
    assert.deepEqual(loaded(), [], "control: only the first project has loaded");
    focus = { space: "s1", pane: "p2", cwd: dirs[1] };
    a.tick(); await a.settle();
    assert.deepEqual(loaded(), [dirs[1]], "another terminal: loaded on the first poll");
    cwds.p2 = dirs[2];
    focus = { space: "s1", pane: "p2", cwd: dirs[2] };
    a.tick(); await a.settle();
    assert.deepEqual(loaded(), [dirs[1]], "the same terminal moved folder: held on the first poll");
    a.tick(); await a.settle();
    assert.deepEqual(loaded(), [dirs[1], dirs[2]], "held for a second poll");
  } finally { for (const d of dirs) rmSync(d, { recursive: true, force: true }); }
});

const fixture = (options = {}) => app({ focus: () => ({ space: "s1", pane: "p1" }),
  panes: () => [{ pane: "p1", cwd: "/project/src" }], run: () => compact("/project"), ...options });

// A pinned project whose later `ot` runs wait in `pending` for their result.
async function pendingPin(machine = null) {
  const pending = [];
  let wait = false;
  const a = await fixture({ focus: () => ({ space: machine ? "vps/s2" : "s1", pane: "p1" }), spaces: remoteSpaces,
    run: () => wait ? new Promise(r => pending.push(r)) : compact("/project") });
  await a.settle(); await a.command("pin"); await a.settle();
  wait = true;
  return { a, pending };
}

test("pin command captures the displayed resolved root and click unpins without selection", async () => {
  const a = await fixture({ bindings: [{ keys: "custom-p", action: "org-tasks.pin" }] });
  await a.settle();
  assert.ok(words(a.render()).includes("Following"));
  await a.command("pin"); await a.settle();
  assert.equal(JSON.stringify(a.view.pin), JSON.stringify({ root: "/project", machine: null }));
  assert.equal(a.execCalls.at(-1)[2].cwd, "/project");
  const w = words(a.render());
  assert.ok(w.includes("Pinned"));
  assert.ok(w.includes("/project"));
  assert.ok(w.includes("custom-p: pin"));
  assert.equal(a.elements.find(e => e.operations.some(o => o[0] === "id" && o[1] === "org-tasks")).operations.some(o => o[0] === "on_click"), false,
    "the common parent must not launch selection");
  await a.click("org-tasks-pin"); await a.settle();
  assert.equal(a.view.pin, null);
  assert.equal(a.hcCalls.length, 0);
  assert.equal(a.overlays.length, 0);
  await a.click("org-tasks-pin"); await a.settle();
  assert.ok(a.view.pin, "click also pins through the mod command");
  await a.click("org-tasks-selection");
  assert.equal(a.hcCalls.length, 1, "the separate selection region still launches");
  const fresh = await fixture(); await fresh.settle();
  assert.equal(fresh.view.pin, null, "another widget starts unpinned");
});

test("superseded requests cannot install after a transition with no replacement request", async () => {
  let focus = { space: "s1", pane: "p1" }, finish;
  const a = await fixture({ focus: () => focus, run: () => new Promise(r => { finish = r; }) });
  focus = { space: "s1" };
  a.tick(); a.tick();
  assert.equal(a.view.dir, null, "control: moved to a mod pane");
  finish(compact("/obsolete")); await a.settle();
  assert.equal(a.view.model, null);
  assert.match(a.view.reason, /Focus a terminal/);
  assert.deepEqual(a.watched, []);
});

test("superseded watches cannot reload a replacement project after pin and unpin", async () => {
  let focus = { space: "s1", pane: "p1" };
  const a = await fixture({ focus: () => focus, panes: () => [{ pane: "p1", cwd: "/project/src" }, { pane: "p2", cwd: "/other" }],
    run: cwd => compact(cwd === "/other" ? "/other" : "/project") });
  await a.settle();
  const obsolete = a.watches[0];
  await a.command("pin"); await a.settle();
  assert.ok(a.view.pin, "control: pinned transition occurred");
  const pinnedCalls = a.execCalls.length;
  obsolete.resolve(["/project/TASKS.org"]); await a.flush();
  assert.equal(a.execCalls.length, pinnedCalls, "an obsolete watch cannot reload even the same root");
  const pinnedWatch = a.watches.at(-1);
  focus = { space: "s1", pane: "p2" };
  await a.command("pin"); await a.settle();
  assert.equal(a.view.model.root, "/other");
  const calls = a.execCalls.length;
  pinnedWatch.resolve(["/project/TASKS.org"]); await a.flush();
  assert.equal(a.execCalls.length, calls);
  const current = a.watches.at(-1);
  current.resolve(["/other/TASKS.org"]); await a.settle();
  assert.equal(a.execCalls.length, calls + 1, "control: the current watch still reloads");
});

for (const machine of [null, "vps"]) {
  test(`pin preserves ${machine ?? "local"} identity across workspace, agent, task-browser and mod focus`, async () => {
    let focus = { space: machine ? "vps/s2" : "s1", pane: "p1" };
    const a = await fixture({ focus: () => focus, spaces: remoteSpaces,
      panes: () => [{ pane: "p1", cwd: "/project/src" }, { pane: "agent", status: "idle", cwd: "/other" }] });
    await a.settle(); await a.command("pin"); await a.settle();
    assert.equal(a.view.pin.machine, machine);
    for (const next of [
      { space: "s1", pane: "agent" },
      { space: "vps/s2", pane: "agent" },
      { space: "s1", terminal: "task-browser", cwd: "/other" },
      { space: "s1" },
    ]) {
      focus = next;
      a.tick(); a.tick(); await a.settle();
      assert.equal(a.view.dir, "/project");
      assert.equal(a.view.machine, machine);
      const ops = a.render(), location = machine ? "vps:/project" : "/project";
      assert.ok(words(ops).includes(location));
      assert.ok(ops.some(o => o[0] === "tooltip" && o[1] === location), "full location remains available when truncated");
    }
    if (machine) a.poll(); else a.refresh();
    await a.settle();
    assert.equal(a.execCalls.at(-1)[2].cwd, "/project");
    assert.equal(a.execCalls.at(-1)[2].on ?? null, machine);
    await a.view.select(a.cx);
    const call = a.hcCalls[0];
    assert.equal(call[call.indexOf("--cwd") + 1], "/project");
    assert.equal(call.includes("--on"), machine !== null);
    assert.equal(call.slice(-3).join(" "), "tui --root /project", "never an ancestor");
    if (machine) assert.equal(call[call.indexOf("--on") + 1], machine);
    await a.command("pin"); await a.settle();
    assert.equal(a.view.pin, null);
    assert.equal(a.view.dir, null, "unpin follows mod focus immediately");
  });
}

test("pin refuses unresolved, failed and memory-free projects", async () => {
  for (const options of [
    { run: () => new Promise(() => {}) },
    { run: () => compact(null) },
    { run: () => compact("/project", { memory: false }) },
    { run: () => ({ code: 1, stdout: "", stderr: "failed" }) },
    { focus: () => null },
  ]) {
    const a = await fixture(options);
    await a.flush();
    await a.command("pin");
    assert.equal(a.view.pin, null);
    assert.match(a.notes[0].body, /Cannot pin/);
    assert.equal(a.hcCalls.length, 0);
  }
});

test("unpin discards old stability candidates and immediately follows the current folder", async () => {
  let cwd = "/project/src";
  const a = await fixture({ panes: () => [{ pane: "p1", cwd }], run: dir => compact(dir === "/project/src" ? "/project" : dir) });
  await a.settle();
  cwd = "/old-candidate";
  a.tick();
  assert.ok(a.view.candidate, "control: a folder transition is pending");
  await a.command("pin"); await a.settle();
  cwd = "/current";
  a.tick();
  await a.command("pin"); await a.settle();
  assert.equal(a.view.dir, "/current");
  assert.equal(a.view.candidate, null);
  cwd = "/old-candidate";
  a.tick(); await a.settle();
  assert.equal(a.view.dir, "/current", "the old candidate does not get a head start");
  a.tick(); await a.settle();
  assert.equal(a.view.dir, "/old-candidate");
});

test("pinned memory disappearing refuses ancestor models in display and selection", async () => {
  const ancestor = project(PARENT), child = join(ancestor, "child");
  mkdirSync(child);
  writeFileSync(join(child, "TASKS.org"), heading(1, "TODO", "Child", ids[0]));
  try {
    const a = await app({ focus: () => ({ space: "s1", pane: "p1" }), panes: () => [{ pane: "p1", cwd: child }] });
    await a.settle(); await a.command("pin"); await a.settle();
    assert.equal(a.view.model.root, child, "control: the child root resolves before deletion");
    rmSync(join(child, "TASKS.org"));
    assert.equal(JSON.parse(otRun(child, ["compact", "--format", "json"]).stdout).result.root, ancestor, "control: ot would substitute ancestor memory");
    await a.view.select(a.cx);
    assert.equal(a.hcCalls.length, 0, "selection rechecks even before display refresh");
    a.refresh(); await a.settle();
    assert.equal(a.view.model, null);
    assert.ok(words(a.render()).some(w => w.startsWith("Pinned tasks unavailable at ")));
    assert.equal(a.view.pin.root, child);
    await a.view.select(a.cx);
    assert.equal(a.hcCalls.length, 0);
    rmSync(child, { recursive: true });
    a.refresh(); await a.settle();
    assert.equal(a.view.model, null, "a missing working directory also stays unavailable");
    assert.equal(a.view.pin.root, child);
  } finally { rmSync(ancestor, { recursive: true, force: true }); }
});

test("an unreachable pinned machine stays pinned and selection refuses it", async () => {
  let unavailable = false;
  const a = await fixture({ focus: () => ({ space: "vps/s2", pane: "p1" }), spaces: remoteSpaces,
    run: () => { if (unavailable) throw Error("unreachable"); return compact("/project"); } });
  await a.settle(); await a.command("pin"); await a.settle();
  unavailable = true;
  a.poll(); await a.settle();
  assert.equal(a.view.model, null);
  assert.match(a.view.reason, /Pinned tasks unavailable at vps:\/project.*unreachable/);
  assert.equal(a.view.pin.machine, "vps");
  await a.view.select(a.cx);
  assert.equal(a.hcCalls.length, 0);
  assert.ok(words(a.render()).includes("Pinned"));
});

test("delayed completions across pin and unpin cannot restore the old project", async () => {
  let cwd = "/project/src", delay = false;
  const finish = [];
  const a = await fixture({ panes: () => [{ pane: "p1", cwd }], run: dir => delay
    ? new Promise(r => finish.push(r)) : compact(dir === "/project/src" ? "/project" : dir) });
  await a.settle();
  delay = true;
  a.refresh();
  await a.command("pin");
  assert.equal(a.view.pin.root, "/project");
  cwd = "/replacement";
  await a.command("pin");
  assert.equal(finish.length, 3, "refresh, pinned load and replacement load are pending");
  finish[2](compact("/replacement")); await a.flush();
  finish[1](compact("/project")); finish[0](compact("/project")); await a.settle();
  assert.equal(a.view.model.root, "/replacement");
  assert.equal(a.view.pin, null);
  assert.equal(a.view.busy, null);
});

test("unpin supersedes a pending pinned selection check", async () => {
  let delay = false, finish;
  const a = await fixture({ run: () => delay ? new Promise(r => { finish = r; }) : compact("/project") });
  await a.settle(); await a.command("pin"); await a.settle();
  delay = true;
  await a.command("select");
  const selection = finish;
  delay = false;
  await a.command("pin");
  assert.equal(a.view.pin, null, "unpin is not blocked by a selection check");
  selection(compact("/project")); await a.settle();
  assert.equal(a.hcCalls.length, 0, "an obsolete selection check cannot launch");
});

for (const [name, result] of [
  ["failed", { code: 1, stdout: "", stderr: "old connection failed" }],
  ["ancestor", compact("/ancestor")],
  ["memory-free", compact("/project", { memory: false })],
  ["successful", compact("/project")],
]) {
  test(`a late ${name} selection preflight preserves newer display and validates selection`, async () => {
    const { a, pending } = await pendingPin();
    await a.command("select");
    assert.equal(pending.length, 1, "selection preflight is pending");
    a.refresh();
    assert.equal(pending.length, 2, "a later display refresh is pending");
    pending[1](compact("/project", { title: "Recovered project" }));
    await a.flush();
    assert.equal(a.view.model.title, "Recovered project", "positive control: newer display installed");
    pending[0](result);
    await a.settle();
    assert.equal(a.view.model?.title, "Recovered project", "obsolete preflight must not erase the newer model");
    assert.equal(a.view.reason, null);
    if (name === "successful") {
      assert.equal(a.notes.length, 0);
      assert.equal(a.hcCalls.length, 1, "a valid selection still launches");
      const call = a.hcCalls[0];
      assert.equal(call[call.indexOf("--cwd") + 1], "/project");
    } else {
      assert.equal(a.hcCalls.length, 0, "failed validation must refuse selection");
      assert.equal(a.notes.length, 1, "selection refusal must not be silent");
      assert.match(a.notes[0].body, /^Cannot select pinned tasks: Pinned tasks unavailable at \/project:/);
    }
  });
}

test("a successful remote selection survives the registered background poll", async () => {
  const { a, pending } = await pendingPin("vps");
  assert.equal(a.view.pin.machine, "vps");
  assert.equal(a.view.busy, null);
  await a.command("select");
  assert.equal(pending.length, 1, "control: user selection started a preflight");
  assert.equal(a.view.busy, null, "preflight does not reserve the remote poll slot");
  a.poll();
  assert.equal(pending.length, 2, "control: registered five-second timer starts a display load");
  pending[0](compact("/project"));
  await a.flush();
  assert.equal(a.notes.length, 0);
  assert.notEqual(a.view.busy, null, "display request is still pending at selection completion");
  assert.equal(a.hcCalls.length, 1, "a healthy pinned project must open despite background polling");
  const call = a.hcCalls[0];
  assert.equal(call[call.indexOf("--cwd") + 1], "/project");
  assert.equal(call[call.indexOf("--on") + 1], "vps");
  pending[1](compact("/project")); await a.settle();
  assert.equal(a.view.model.root, "/project", "control: display still works");
});

for (const machine of [null, "vps"]) {
  for (const [failure, result] of [
    ["transport failure", { code: 1, stdout: "", stderr: "obsolete transport failure" }],
    ["ancestor memory", compact("/ancestor")],
    ["missing memory", compact("/project", { memory: false })],
  ]) {
    test(`an older ${machine ?? "local"} selection with ${failure} cannot erase a newer successful validation`, async () => {
      const { a, pending } = await pendingPin(machine);
      await a.command("select");
      await a.command("select");
      assert.equal(pending.length, 2, "control: both commands start preflights");
      pending[1](compact("/project"));
      await a.flush();
      assert.equal(a.hcCalls.length, 1, "control: newer preflight successfully launches selection");
      assert.equal(a.view.model.root, "/project", "control: current display is healthy");
      pending[0](result);
      await a.settle();
      assert.equal(a.view.model?.root, "/project", "older preflight must not erase the validated model");
      assert.equal(a.view.reason, null);
      assert.equal(a.hcCalls.length, 1, "the invalid older attempt never launches");
      assert.equal(a.notes.length, 1, "the older attempt still reports its refusal");
      assert.match(a.notes[0].body, /^Cannot select pinned tasks:/);
      assert.equal(a.view.pin.machine, machine);
    });
  }
}

test("a report of the root reloads, and only a watch that stopped is asked for again at the next load", async () => {
  const a = await fixture();
  await a.settle();
  const calls = a.execCalls.length;
  a.watches[0].resolve(["/project/src/main.clj"]); await a.settle();
  assert.equal(a.execCalls.length, calls, "control: a file that the view does not read");
  a.watches[1].resolve(["/project"]); await a.settle();
  assert.equal(a.execCalls.length, calls + 1);
  for (const [reason, more] of [["stopped watching", 1], ["/project exceeds 4096 watch directories", 0]]) {
    a.watches.at(-1).reject(new Error(reason)); await a.settle();
    const watched = a.watched.length;
    a.refresh(); await a.settle(); await a.settle();
    assert.equal(a.watched.length, watched + more, reason);
  }
});

test("a terminal that does not start says so", async () => {
  const a = await fixture({ hc: () => Promise.reject(new Error("hc timed out")) });
  await a.settle();
  await a.view.select(a.cx);
  assert.equal(a.overlays.length, 0);
  assert.match(a.notes.at(-1)?.body ?? "no toast", /Could not start ot: hc timed out/);
});

test("a refused selection reads again, and an older read cannot hide the reason", async () => {
  const { a, pending } = await pendingPin();
  a.refresh();
  await a.command("select");
  assert.equal(pending.length, 2, "control: an older read and the check");
  pending[1](compact("/")); await a.flush();
  pending[0](compact("/project", { title: "before deletion" })); await a.flush();
  pending[2](compact("/")); await a.flush();
  assert.match(a.view.reason, /^Pinned tasks unavailable at/);
  assert.equal(a.view.model, null);
});

test("under herdr-app check, init runs no ot and starts no timer", async () => {
  const a = await fixture({ checking: true });
  await a.settle();
  assert.equal(a.execCalls.length, 0);
  assert.equal(a.timers.length, 0);
  const control = await fixture();
  await control.settle();
  assert.ok(control.execCalls.length > 0, "control: a live window runs ot at init");
});

test("a hidden window skips the timers and render catches up when it shows again", async () => {
  const a = await fixture();
  await a.settle();
  const calls = a.execCalls.length;
  a.refresh(); await a.settle();
  assert.equal(a.execCalls.length, calls + 1, "control: the fallback timer reloads while shown");
  a.setVisible(false);
  a.refresh(); a.tick(); await a.settle();
  assert.equal(a.execCalls.length, calls + 1, "no ot run while hidden");
  a.watches.at(-1).resolve(["/project/TASKS.org"]); await a.settle();
  assert.equal(a.execCalls.length, calls + 1, "nor for a file change");
  a.render(); await a.settle();
  assert.equal(a.execCalls.length, calls + 1, "render while hidden does not catch up");
  a.setVisible(true);
  a.render(); await a.settle();
  assert.equal(a.execCalls.length, calls + 2, "render catches up once when shown");
  a.render(); await a.settle();
  assert.equal(a.execCalls.length, calls + 2, "only one catch-up");
});

test("a file change while the window is hidden overtakes a read in flight", async () => {
  const pending = [];
  let wait = false;
  const a = await fixture({ run: () => wait ? new Promise(r => pending.push(r)) : compact("/project") });
  await a.settle();
  wait = true;
  a.refresh();
  a.setVisible(false);
  a.watches.at(-1).resolve(["/project/TASKS.org"]); await a.flush();
  a.setVisible(true);
  a.render(); await a.flush();
  assert.equal(pending.length, 2);
  pending[1](compact("/project", { title: "new" })); await a.flush();
  pending[0](compact("/project", { title: "old" })); await a.flush();
  assert.equal(a.view.model.title, "new");
});

test("a focus change while the window is hidden shows when the window does", async () => {
  let focus = { space: "s1", pane: "p1" };
  const a = await fixture({ focus: () => focus, panes: () => [{ pane: "p1", cwd: "/project" }, { pane: "p2", cwd: "/other" }], run: dir => compact(dir) });
  await a.settle();
  a.setVisible(false);
  a.tick();
  focus = { space: "s1", pane: "p2" };
  a.setVisible(true);
  a.render(); await a.settle();
  assert.equal(a.view.model.root, "/other");
});

test("a superseded project root's folder watch is cancelled", async () => {
  let focus = { space: "s1", pane: "p1" };
  const a = await fixture({ focus: () => focus, panes: () => [{ pane: "p1", cwd: "/project/src" }, { pane: "p2", cwd: "/other" }],
    run: cwd => compact(cwd === "/other" ? "/other" : "/project") });
  await a.settle();
  assert.deepEqual(a.watched, ["/project"], "control: the first root is watched");
  assert.deepEqual(a.cancels, []);
  focus = { space: "s1", pane: "p2" };
  a.tick(); await a.settle();
  assert.deepEqual(a.watched, ["/project", "/other"]);
  assert.deepEqual(a.cancels, ["/project"]);
});
