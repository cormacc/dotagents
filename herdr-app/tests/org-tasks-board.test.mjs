// The board and its button. The columns come from the real `ot board`, and most
// writes go through the real `ot` too, so these tests pin the ot/mod contract.
import test from "node:test";
import assert from "node:assert/strict";
import { mkdirSync, mkdtempSync, readFileSync, rmSync, writeFileSync } from "node:fs";
import { join, resolve } from "node:path";
import { app, colourOf, heading, ids, otRun, remoteSpaces, words } from "./org-tasks-fixtures.mjs";
import { ARCHIVE, arrange, boardColumns, cardBeside, columnBeside, columnWidth, dropTarget, neighbours, nodeShown, savedShare, successor } from "../mods/org-tasks/board-state.js";

const [ONE, TWO, WORK, CLOSED] = ids;
const STATUSES = ["TODO", "STARTED", "WAITING", "DONE", "CANCELLED"];
const [SIZE, COLUMN] = [{ width: 1000, height: 600 }, 200];
const TASKS = "* Improvements\n" + heading(2, "TODO", "[#A] One", ONE).replace("One", "One :herdr:")
  + heading(3, "DONE", "Child", "66666666-6666-4666-8666-666666666666") + heading(3, "TODO", "Next", "77777777-7777-4777-8777-777777777777")
  + heading(2, "TODO", "Two", TWO).replace(":END:", `:BLOCKED-BY: task:${ONE}\n:END:`)
  + heading(2, "STARTED", "Work", WORK) + heading(2, "DONE", "Closed", CLOSED);

const layoutWith = (hidden, size = { weight: 1 }) => ({ id: "root", children: [{ id: "work-split", children: [
  { id: "work-body" }, { id: "org-tasks", hidden, size }] }] });
const block = layout => layout.children[0].children[1];
// Do what the app does with the mod's resize commands, some time after them.
const apply = (layout, runs) => {
  for (const [name, size] of runs.splice(0))
    if (name === "layout.resize") block(layout).size = size.weight === undefined ? { px: size.px } : { weight: size.weight };
};

// Run `f` with a board on a scratch project, on `machine` or this computer.
async function board(f, { machine = null, size = SIZE, dir = null, tasks = TASKS, selected = "", ...opts } = {}) {
  const given = dir;
  dir ??= mkdtempSync(resolve(".tmp/org-tasks-board-"));
  if (!given) writeFileSync(join(dir, "TASKS.org"), tasks);
  writeFileSync(join(dir, "TASKS.local.org"), `#+SELECTED: ${selected}\n`);
  try {
    const layout = layoutWith(false);
    const a = await app({ layout, spaces: remoteSpaces,
                          focus: () => ({ space: machine ? `${machine}/s2` : "s1", pane: "p1", cwd: dir }),
                          panes: () => [{ pane: "p1", status: "idle", cwd: dir }], ...opts });
    const zoom = opts.zoom ?? 1;
    const handler = (id, op) => {
      a.render();
      const el = a.elements.find(e => e.operations.some(o => o[0] === "id" && o[1] === id));
      assert.ok(el, `${id} exists`);
      return el.operations.find(o => o[0] === op).at(-1);
    };
    // A point in the board, px at zoom 1; the board starts at (100, 50) in the window.
    const event = (x, y, button = "left") => ({ pressed_button: button, position: { x: 100 + x * zoom, y: 50 + y * zoom },
      local_position: { x: x * zoom, y: y * zoom }, bounds: { x: 100, y: 50, width: size.width * zoom, height: size.height * zoom } });
    const b = {
      ...a, dir, layout,
      settle: async () => { for (let i = 0; i < 6; i++) await a.settle(); },
      press: (id, x = 20, y = 60) => handler(`card-${id}`, "on_mouse_down")(event(x, y), a.cx),
      move: (x, y, button) => handler("org-kanban", "on_window_mouse_move")(event(x, y, button), a.cx),
      release: (x, y) => handler("org-kanban", "on_window_mouse_up")(event(x, y), a.cx),
      drag: (id, x, y) => { b.press(id); b.move(x, y); b.release(x, y); },
      // Give the keyboard to a terminal.
      unfocus: a.release,
      hover: (id, on = true) => handler(`card-${id}`, "on_hover")(on, a.cx),
      ids: () => a.render().filter(o => o[0] === "id").map(o => o[1]),
      // The card titles in each column that render draws.
      drawn: () => Object.fromEntries(Array.from(boardColumns(a.view)).map(c => [c.status, Array.from(c.cards, x => x.summary)])),
      highlighted: () => (a.render(), a.elements.filter(e => e.operations.some(o => o[0] === "bg" && o[1] === "#dddddd"))
        .map(e => e.operations.find(o => o[0] === "id")?.[1]).filter(id => !/^(org-tasks-view|card)-/.test(id))),
      // Press keys, each one after what the last one started.
      keys: async (...names) => { for (const name of names) { await a.key(name); await b.settle(); } },
      current: () => a.view.cursor,
      calls: () => a.execCalls.map(c => (c[0] === "sh" ? c[1].slice(3) : c[1]).join(" ").replace(` --root ${dir}`, "").replace(" --format json", "")),
      file: () => readFileSync(join(dir, "TASKS.org"), "utf8"),
    };
    await b.settle();
    handler("org-kanban", "on_size_change")({ width: size.width * zoom, height: size.height * zoom }, a.cx);
    await f(b);
  } finally { rmSync(dir, { recursive: true, force: true }); }
}

// Pointer x at the middle of a column.
const over = status => (STATUSES.indexOf(status) + 0.5) * COLUMN;

test("the board draws the columns, counts and cards that ot gives", () => board(async b => {
  assert.deepEqual(b.calls(), ["board"]);
  const ops = b.render(), w = words(ops);
  assert.deepEqual(b.ids().filter(x => /^column-/.test(x)), STATUSES.map(s => `column-${s}`), "empty columns show too");
  for (const [status, count] of [["TODO", "2"], ["STARTED", "1"], ["WAITING", "0"], ["DONE", "1"], ["CANCELLED", "0"]])
    assert.equal(w[w.indexOf(status) + 1], count, status);
  assert.equal(colourOf(ops, "STARTED"), "#0055ff");
  for (const text of ["One", "A", "herdr", "1/2", "blocked"]) assert.ok(w.includes(text), `${text} in ${JSON.stringify(w)}`);
  assert.ok(!w.includes("Child"), "a subtask is no card");
}));

test("a drop on another column shows the card there at once, runs ot status, then reloads", () => board(async b => {
  b.press(ONE);
  b.move(over("WAITING"), 200);
  assert.deepEqual(b.highlighted(), ["column-WAITING"]);
  assert.ok(b.ids().includes("org-kanban-ghost"));
  b.release(over("WAITING"), 200);
  assert.deepEqual(b.drawn().WAITING, ["One"], "before ot answers");
  assert.deepEqual(b.drawn().TODO, ["Two"]);
  assert.equal(b.view.model.columns[0].cards.length, 2, "control: ot has not confirmed it");
  await b.settle();
  assert.deepEqual(b.calls(), ["board", `status ${ONE} WAITING`, "board"]);
  assert.equal(b.execCalls[1][2].cwd, b.dir, "the board's root");
  assert.equal(b.execCalls[1][1][b.execCalls[1][1].indexOf("--root") + 1], b.dir);
  assert.match(b.file(), /\*\* WAITING \[#A\] One/);
  assert.deepEqual(Array.from(b.view.model.columns[2].cards, c => c.summary), ["One"]);
  assert.deepEqual(b.highlighted(), []);
}));

test("zoom and sideways scroll do not move the drop column", () => board(async b => {
  // Five columns of 160 px in 480 px; the offset is px at zoom 1 and the pointer is
  // window px, so mixed units give WAITING here.
  b.setScrolled(320);
  b.press(ONE);
  b.move(155, 200);
  assert.deepEqual(b.highlighted(), ["column-WAITING"]);
  b.move(165, 200);
  assert.deepEqual(b.highlighted(), ["column-DONE"]);
  b.release(165, 200);
  assert.deepEqual(b.calls().slice(1), [`status ${ONE} DONE`]);
}, { zoom: 1.3, size: { width: 480, height: 600 } }));

test("a click, a drop on the own column, a release outside and a lost button run nothing", () => board(async b => {
  const before = b.file();
  b.press(ONE); b.move(22, 61); assert.ok(!b.ids().includes("org-kanban-ghost"), "under the threshold"); b.release(22, 61);
  b.press(ONE); b.move(60, 300); assert.ok(b.ids().includes("org-kanban-ghost"), "control: a drag"); b.release(60, 300);
  for (const [x, y] of [[-20, 200], [SIZE.width + 5, 200], [over("DONE"), 10], [over("DONE"), SIZE.height + 5]]) {
    b.press(ONE); b.move(over("DONE"), 200); b.release(x, y);
  }
  b.press(ONE); b.move(over("DONE"), 200); b.move(over("DONE"), 210, null);
  assert.ok(!b.ids().includes("org-kanban-ghost"), "a move without the button cancels");
  b.release(over("DONE"), 210);
  await b.settle();
  assert.deepEqual(b.calls(), ["board"]);
  assert.equal(b.file(), before);
}));

test("a project change cancels the drag", () => board(async b => {
  b.press(ONE); b.move(over("DONE"), 200);
  assert.ok(b.ids().includes("org-kanban-ghost"), "control: a drag");
  b.view.switchTo({ dir: b.dir });
  await b.settle();
  assert.ok(!b.ids().includes("org-kanban-ghost"));
  b.release(over("DONE"), 200);
  await b.settle();
  assert.deepEqual(b.calls(), ["board", "board"]);
}));

test("a refused move gives ot's message and the board returns to the disk's state", () => board(async b => {
  b.press(TWO); b.move(over("DONE"), 200); b.release(over("DONE"), 200);
  assert.deepEqual(b.drawn().DONE, ["Two", "Closed"]);
  await b.settle();
  assert.equal(b.notes.length, 1);
  assert.equal(b.notes[0].level, "error");
  assert.match(b.notes[0].body, /^Cannot move "Two" to DONE: ot failed: No task with :CUSTOM_ID: 99999999$/);
  assert.deepEqual(b.drawn().DONE, ["Closed"]);
  assert.deepEqual(b.drawn().TODO, ["One", "Two"]);
  assert.equal(b.calls().at(-1), "board", "a reload follows");
}, { run: (cwd, _command, args) => otRun(cwd, args[0] === "status" ? ["status", "99999999", ...args.slice(2)] : args) }));

test("a reload during a drag keeps it, with the card's new state", () => board(async b => {
  b.press(ONE); b.move(over("STARTED"), 200);
  otRun(b.dir, ["status", ONE, "STARTED"]);
  b.refresh(); await b.settle();
  assert.deepEqual(b.drawn().STARTED.toSorted(), ["One", "Work"], "control: the reload landed");
  assert.ok(b.ids().includes("org-kanban-ghost"));
  b.release(over("STARTED"), 200);
  await b.settle();
  assert.ok(!b.calls().some(c => c.startsWith("status")), "it is in that column already");
  b.press(ONE); b.move(over("DONE"), 200);
  b.refresh(); await b.settle();
  b.release(over("DONE"), 200); await b.settle();
  assert.ok(b.calls().includes(`status ${ONE} DONE`));
}));

test("a card with a write in flight starts no second one, and a reload meanwhile keeps its place", async () => {
  let finish;
  const run = (cwd, command, args) => args[0] === "status"
    ? new Promise(r => { finish = () => r(otRun(cwd, args)); }) : otRun(cwd, args);
  await board(async b => {
    const settle = () => new Promise(r => setTimeout(r, 20));
    b.press(ONE); b.move(over("DONE"), 200); b.release(over("DONE"), 200);
    b.refresh(); await settle();
    assert.deepEqual(Array.from(b.view.model.columns[0].cards, c => c.summary), ["One", "Two"], "control: the old state reloaded");
    assert.deepEqual(b.drawn().DONE, ["One", "Closed"]);
    b.press(ONE); b.move(over("WAITING"), 200); b.release(over("WAITING"), 200);
    b.hover(ONE);
    assert.ok(!b.ids().includes(`select-${ONE}`));
    assert.equal(b.calls().filter(c => c.startsWith("status")).length, 1);
    finish(); await settle();
    assert.equal(Object.keys(b.view.writes).length, 0);
    assert.match(b.file(), /\*\* DONE \[#A\] One/);
  }, { run });
});

test("writes run one at a time, and a refused one does not stop the next", async () => {
  const waiting = [];
  const run = (cwd, _command, args) => args[0] === "status"
    ? new Promise(r => waiting.push(() => r(args[1] === ONE ? { code: 1, stdout: "", stderr: "no" } : otRun(cwd, args)))) : otRun(cwd, args);
  await board(async b => {
    const settle = () => new Promise(r => setTimeout(r, 20));
    const drop = (id, to) => { b.press(id); b.move(over(to), 200); b.release(over(to), 200); };
    drop(ONE, "DONE"); drop(WORK, "WAITING"); drop(TWO, "WAITING");
    assert.equal(waiting.length, 1);
    assert.deepEqual([b.drawn().DONE, b.drawn().WAITING.toSorted()], [["One", "Closed"], ["Two", "Work"]], "each card moves at once");
    for (const n of [2, 3, 3]) { waiting.at(-1)(); await settle(); assert.equal(waiting.length, n); }
    assert.equal(b.notes.length, 1);
    assert.match(b.file(), /TODO \[#A\] One[^]*WAITING Two[^]*WAITING Work/);
    assert.equal(Object.keys(b.view.writes).length, 0);
  }, { run });
});

test("a write never reaches a parent project when the task file is gone", async () => {
  const parent = mkdtempSync(resolve(".tmp/org-tasks-board-")), dir = join(parent, "child");
  const text = "* Improvements\n" + heading(2, "TODO", "One", ONE);
  mkdirSync(dir);
  for (const d of [parent, dir]) writeFileSync(join(d, "TASKS.org"), text);
  try {
    await board(async b => {
      await b.command("pin"); await b.settle();
      b.press(ONE); b.move(over("DONE"), 200);
      rmSync(join(dir, "TASKS.org"));
      assert.equal(JSON.parse(otRun(dir, ["board", "--format", "json"]).stdout).result.root, parent, "control: ot finds the parent");
      b.release(over("DONE"), 200); await b.settle();
      assert.ok(b.calls().some(c => c.startsWith("status")), "control: the write ran");
      assert.match(b.notes[0].body, /^Cannot move/);
      assert.equal(readFileSync(join(parent, "TASKS.org"), "utf8"), text);
    }, { dir });
  } finally { rmSync(parent, { recursive: true, force: true }); }
});

test("a drag ends when a reload of the same folder finds another project", async () => {
  let root = "/w/sub";
  const run = (_cwd, _command, args) => ({ code: 0, stderr: "", stdout: JSON.stringify({ ok: true, result: args[0] !== "board" ? {} : { root, memory: true, title: "Board", files: [],
    columns: STATUSES.map(status => ({ status, cards: status === "TODO" ? [{ key: ONE, id: ONE, summary: "One", tags: [] }] : [] })) } }) });
  await board(async b => {
    for (const [next, count] of [["/w/sub", 1], ["/w", 0]]) {
      b.press(ONE); b.move(over("DONE"), 200);
      root = next;
      b.refresh(); await b.settle();
      const before = b.calls().length;
      b.release(over("DONE"), 200); await b.settle();
      assert.equal(b.calls().slice(before).filter(c => c.startsWith("status")).length, count, next);
    }
  }, { run });
});

for (const late of [false, true]) {
  test(`a read that a write overtakes while the board is hidden does not bring the old state back, ${late ? "after" : "before"} it shows`, async () => {
    let wait = false;
    const waiting = [];
    const run = (cwd, _command, args) => {
      const result = args[0] === "status" ? null : otRun(cwd, args);
      return wait ? new Promise(r => waiting.push(() => r(result ?? otRun(cwd, args)))) : result ?? otRun(cwd, args);
    };
    await board(async b => {
      const settle = () => new Promise(r => setTimeout(r, 20));
      wait = true;
      b.press(ONE); b.move(over("DONE"), 200); b.release(over("DONE"), 200);
      b.refresh();
      block(b.layout).hidden = true;
      waiting[0](); await settle();
      assert.equal(waiting.length, 2, "control: a hidden board reads nothing");
      if (!late) { waiting[1](); await settle(); }
      block(b.layout).hidden = false;
      b.render(); await settle();
      if (late) { waiting[1](); await settle(); }
      assert.deepEqual(b.drawn().DONE, ["One", "Closed"]);
      assert.equal(waiting.length, 3, "a new read");
      waiting[2](); await settle();
      assert.deepEqual(Array.from(b.view.model.columns[3].cards, c => c.summary).toSorted(), ["Closed", "One"]);
    }, { run });
  });
}

test("the writes of another project do not wait, and each keeps its own project", async () => {
  const waiting = [];
  let space = "vps/s2";
  const run = (cwd, command, argv) => {
    const args = command === "sh" ? argv.slice(3) : argv;
    return args[0] === "status" ? new Promise(r => waiting.push(() => r(otRun(cwd, args)))) : otRun(cwd, args);
  };
  await board(async b => {
    const settle = () => new Promise(r => setTimeout(r, 20));
    const drop = (id, to) => { b.press(id); b.move(over(to), 200); b.release(over(to), 200); };
    drop(ONE, "DONE"); drop(TWO, "WAITING");
    assert.equal(waiting.length, 1, "control: one project");
    // The same folder on this computer.
    space = "s1";
    b.tick(); b.tick(); await settle();
    drop(WORK, "WAITING");
    assert.equal(waiting.length, 2);
    waiting[0](); await settle();
    assert.equal(waiting.length, 3);
    const writes = b.execCalls.filter(c => (c[0] === "sh" ? c[1][3] : c[1][0]) === "status");
    assert.deepEqual(writes.map(c => [c[2].on ?? null, c[2].cwd]), [["vps", b.dir], [null, b.dir], ["vps", b.dir]]);
  }, { run, focus: () => ({ space, pane: "p1" }) });
});

test("a card acts in the project that drew it", async () => {
  let root = "/w/sub";
  const run = (_cwd, _command, args) => ({ code: 0, stderr: "", stdout: JSON.stringify({ ok: true, result: args[0] !== "board" ? {} : { root, memory: true, title: "Board", files: [],
    columns: STATUSES.map(status => ({ status, cards: status === "DONE" ? [{ key: ONE, id: ONE, summary: "One", tags: [], archivable: true }] : [] })) } }) });
  await board(async b => {
    b.hover(ONE);
    const on = (id, op) => { b.render(); return b.elements.find(e => e.operations.some(o => o[0] === "id" && o[1] === id)).operations.find(o => o[0] === op).at(-1); };
    const archive = on(`archive-${ONE}`, "on_click"), press = on(`card-${ONE}`, "on_mouse_down");
    root = "/w";
    await b.reread();
    assert.equal(b.view.model.root, "/w", "control: another project, with the same id");
    press({ position: { x: 0, y: 0 } }, b.cx);
    assert.ok(!b.view.drag, "a drag needs the columns of its project");
    archive({}, b.cx); await b.settle();
    await b.click(`archive-${ONE}`); await b.settle();
    assert.deepEqual(b.calls().filter(c => c !== "board"), ["/w/sub", "/w"].map(r => `archive ${ONE} --root ${r}`));
  }, { run });
});

test("hiding the board ends a drag", () => board(async b => {
  b.press(ONE); b.move(over("DONE"), 200);
  block(b.layout).hidden = true;
  b.tick();
  block(b.layout).hidden = false;
  b.render(); await b.settle();
  b.release(over("DONE"), 200); await b.settle();
  assert.deepEqual(b.calls().filter(c => c !== "board"), []);
}));

test("the board of another machine writes there", () => board(async b => {
  b.press(ONE); b.move(over("DONE"), 200); b.release(over("DONE"), 200);
  await b.settle();
  const [cmd, args, opts] = b.execCalls[1];
  assert.equal(cmd, "sh");
  assert.equal(JSON.stringify(args.slice(3)), JSON.stringify(["status", ONE, "DONE", "--root", b.dir, "--format", "json"]));
  assert.equal(JSON.stringify(opts), JSON.stringify({ cwd: b.dir, on: "vps" }));
  assert.deepEqual(b.watched, []);
  assert.deepEqual(b.drawn().DONE.toSorted(), ["Closed", "One"]);
}, { machine: "vps" }));

test("Archive shows for a closed card only, as a control and as a drop zone", () => board(async b => {
  const foot = SIZE.height - 10;
  b.press(ONE); b.move(over("TODO"), foot);
  assert.ok(!b.ids().includes("org-kanban-archive"));
  assert.deepEqual(b.highlighted(), ["column-TODO"]);
  b.release(over("TODO"), foot);
  b.hover(ONE);
  assert.ok(b.ids().includes(`select-${ONE}`) && !b.ids().includes(`archive-${ONE}`));
  b.hover(ONE, false);
  assert.ok(!b.ids().includes(`select-${ONE}`));
  b.press(CLOSED); b.move(over("TODO"), foot);
  assert.deepEqual(b.highlighted(), ["org-kanban-archive"]);
  b.release(over("TODO"), foot);
  assert.deepEqual(b.drawn().DONE, []);
  await b.settle();
  assert.ok(b.calls().includes(`archive ${CLOSED}`));
  assert.ok(!b.file().includes("Closed"));
}));

test("the hover controls select and archive", () => board(async b => {
  b.hover(CLOSED);
  await b.click(`select-${CLOSED}`); await b.settle();
  assert.ok(b.calls().includes(`select ${CLOSED}`));
  assert.ok(!b.ids().includes(`select-${CLOSED}`), "it is selected");
  await b.click(`archive-${CLOSED}`); await b.settle();
  assert.ok(b.calls().includes(`archive ${CLOSED}`));
}));

test("a hidden board runs nothing, drops its watch, and refreshes when it shows", () => board(async b => {
  assert.deepEqual(b.watched, [b.dir]);
  block(b.layout).hidden = true;
  b.tick(); b.refresh(); b.poll(); await b.settle();
  assert.deepEqual(b.calls(), ["board"]);
  assert.deepEqual(b.cancels, [b.dir]);
  block(b.layout).hidden = false;
  b.render(); await b.settle();
  assert.deepEqual(b.calls(), ["board", "board"]);
  assert.deepEqual(b.watched, [b.dir, b.dir]);
}));

test("a board that hides and shows between two updates reads again", () => board(async b => {
  const hide = hidden => { block(b.layout).hidden = hidden; };
  // The second time, the read of the first is still in flight.
  for (let i = 1; i <= 2; i++) {
    hide(true); b.tick(); hide(false);
    b.render();
    assert.equal(b.calls().length, 1 + i);
  }
  await b.settle();
  // An update that a draw of the shown board asked for runs while it is hidden.
  hide(true); b.tick(); await b.settle();
  const go = b.hold();
  hide(false); b.render(); hide(true);
  go();
  assert.equal(b.calls().length, 3, "control: hidden");
  hide(false); b.render(); b.tick(); await b.settle();
  assert.equal(b.calls().length, 4);
}));

test("a board that starts hidden loads only when it shows", async () => {
  const layout = layoutWith(true);
  const a = await app({ layout, focus: () => ({ space: "s1", pane: "p1", cwd: "/work" }),
                        panes: () => [{ pane: "p1", status: "idle", cwd: "/work" }], run: () => ({ code: 1, stdout: "", stderr: "x" }) });
  a.tick(); a.refresh(); await a.settle();
  assert.equal(a.execCalls.length, 0);
  block(layout).hidden = false;
  a.render(); await a.settle();
  assert.equal(a.execCalls.length, 1);
});

test("the board and the rows share one pin", async () => {
  await board(async b => {
    await b.click("org-kanban-pin"); await b.settle();
    assert.ok(words(b.render()).includes("Pinned"));
    block(b.layout).size = { px: 64 };
    b.render(); await b.settle();
    const w = words(b.render());
    assert.ok(w.includes("Pinned") && w.includes(b.dir) && !w.includes("WAITING"), JSON.stringify(w));
    assert.deepEqual(b.calls().filter((c, i, all) => c !== all[i - 1]), ["board", "compact"]);
  });
});

test("the button expands the widget and is highlighted while the board shows", async () => {
  const layout = layoutWith(false, { px: 64 });
  const a = await app({ props: { part: "button" }, layout, focus: () => null, panes: () => [] });
  const lit = () => a.render().some(o => o[0] === "bg" && o[1] === "#dddddd");
  assert.equal(lit(), false);
  await a.click("org-kanban-button");
  assert.deepEqual(a.runs.map(r => r[0]), ["org-tasks.board"]);
  block(layout).size = { weight: 1 };
  assert.equal(lit(), true);
  block(layout).hidden = true;
  assert.equal(lit(), false);
  assert.equal(a.execCalls.length, 0);
});

test("org-tasks.board expands and collapses", () => board(async b => {
  const size = () => JSON.stringify(block(b.layout).size);
  const press = async () => { await b.command("board"); apply(b.layout, b.runs); b.render(); await b.settle(); b.render(); };
  await press();
  assert.equal(size(), '{"px":64}');
  assert.ok(words(b.render()).includes("Expand"));
  await press();
  assert.equal(size(), '{"weight":1}');
  assert.ok(words(b.render()).includes("Collapse") && b.ids().includes(`card-${ONE}`));
}));

test("the button copy opens a hidden widget, which gets no command, and else leaves the command to it", async () => {
  for (const size of [{ px: 64 }, { weight: 1 }]) {
    const layout = layoutWith(true, size);
    const a = await app({ button: true, layout, focus: () => null, panes: () => [] });
    const press = async () => { await a.command("board"); apply(layout, a.runs); a.render(); await a.flush(); return [JSON.stringify(block(layout).size), block(layout).hidden, a.view.mode]; };
    assert.deepEqual(await press(), ['{"weight":1}', false, "board"]);
    assert.deepEqual(await press(), ['{"px":64}', false, "compact"]);
  }
});

test("a dragged height is kept for each window shape and through a collapse", () => board(async b => {
  const step = async () => { b.render(); await b.flush(); apply(b.layout, b.runs); b.render(); await b.flush(); };
  // The app keeps the sum of the two weights during a drag.
  const drag = async weight => { b.layout.children[0].children[0].size = { weight: 2 - weight }; block(b.layout).size = { weight }; await step(); };
  const share = () => { const [a, c] = b.layout.children[0].children.map(n => n.size.weight); return Math.round(100 * c / (a + c)); };
  await step();
  await drag(1.4);
  assert.equal(share(), 70);
  b.setViewport({ width: 900, height: 1600 });
  // The old height can show for more than one draw after the turn.
  for (let i = 0; i < 2; i++) { b.render(); await b.flush(); }
  assert.deepEqual(Object.values(b.sharedState).map(s => s.portrait), [undefined]);
  await step();
  assert.equal(share(), 50, "portrait has its own height");
  await drag(0.8);
  b.setViewport({ width: 1600, height: 900 });
  await step();
  assert.equal(share(), 70);
  for (let i = 0; i < 2; i++) { await b.command("board"); await step(); }
  assert.equal(share(), 70, "after a collapse");
  assert.deepEqual(Object.values(b.sharedState).map(s => [Math.round(100 * s.portrait), Math.round(100 * s.landscape)]), [[40, 70]]);
}));

test("a drag of the compact border opens the board past a threshold and else springs back", async () => {
  const layout = layoutWith(false, { px: 64 });
  const a = await app({ layout, focus: () => null, panes: () => [] });
  const step = async () => { a.render(); await a.flush(); apply(layout, a.runs); a.render(); await a.flush(); };
  const fit = height => { const ops = a.render(); ops.slice(ops.findIndex(o => o[1] === "org-tasks-rows")).find(o => o[0] === "on_size_change")[1]({ height }, a.cx); };
  fit(120);
  a.render();
  assert.deepEqual(a.runs.map(r => r[1].px), [132], "the old size before the fit lands is no drag");
  await step();
  block(layout).size = { px: 160 };
  await step();
  assert.equal(JSON.stringify(block(layout).size), '{"px":132}');
  block(layout).size = { px: 300 };
  await step();
  assert.equal(JSON.stringify(block(layout).size), '{"weight":1}');
});

test("board geometry: least column width, the Archive zone, and nested hidden nodes", () => {
  assert.equal(columnWidth(1000, 5), 200);
  assert.equal(columnWidth(400, 5), 160);
  const columns = STATUSES.map(status => ({ status }));
  const at = (x, y, opts) => dropTarget({ x, y }, { width: 400, height: 600 }, { columns, scrolled: 0, archive: false, ...opts });
  assert.equal(at(170, 100), "STARTED");
  assert.equal(at(170, 100, { scrolled: 400 }), "DONE");
  assert.equal(at(170, 590), "STARTED");
  assert.equal(at(170, 590, { archive: true }), ARCHIVE);
  assert.equal(nodeShown(layoutWith(false), "org-tasks"), true);
  assert.deepEqual([undefined, { portrait: 0.7 }, { portrait: 0.01 }].map(s => savedShare(s, "portrait")), [0.5, 0.7, 0.15]);
  assert.equal(nodeShown({ id: "r", hidden: true, children: [{ id: "x" }] }, "x"), false);
  assert.equal(nodeShown(layoutWith(false), "gone"), null);
  const own = [{ status: "TODO", cards: [{ id: "a", status: "TODO" }] }, { status: "DONE", cards: [] }];
  assert.deepEqual(arrange(own, () => ({ archive: true })).map(c => c.cards.length), [0, 0]);
});

test("the card beside, the column beside, and the card after a removal", () => {
  const columns = [["a", "b", "c"], [], ["d", "e"], []].map((keys, i) => ({ status: STATUSES[i], cards: keys.map(key => ({ key })) }));
  assert.deepEqual([["a", 1], ["c", 1], ["a", -1], ["gone", 1]].map(([key, by]) => cardBeside(columns, key, by)), ["b", undefined, undefined, undefined]);
  assert.deepEqual([["b", 1], ["c", 1], ["d", -1], ["d", 1], ["a", -1]].map(([key, by]) => columnBeside(columns, key, by)), ["e", "e", "a", undefined, undefined]);
  // The cards of the first column that a removal leaves, and the current card before and after it.
  for (const [left, before, after] of [["ac", "b", "c"], ["ab", "c", "b"], ["a", "b", "a"], ["xc", "b", "c"], ["", "b", "d"]])
    assert.equal(successor([{ status: "TODO", cards: [...left].map(key => ({ key })) }, ...columns.slice(1)], neighbours(columns, before)), after, `${before} of ${left}`);
});

test("the board takes the keyboard, and the keys and a click choose the current card", () => board(async b => {
  await b.command("open-board"); await b.settle();
  assert.equal(b.current(), ONE, "the first card");
  for (const [key, to] of [["j", TWO], ["down", TWO], ["l", WORK], ["right", CLOSED], ["h", WORK], ["left", ONE], ["j", TWO], ["k", ONE], ["up", ONE]]) {
    // A held key repeats a move.
    await b.key(key, true);
    assert.equal(b.current(), to, key);
  }
  b.unfocus(); await b.click(`card-${WORK}`);
  assert.equal(b.current(), WORK);
  assert.ok(b.typing());
  // The release of a drag is a click for the app too.
  const click = b.handler(`card-${ONE}`, "on_click");
  b.drag(ONE, over("TODO"), 300); click({}, b.cx);
  assert.equal(b.current(), WORK, "a drag does not choose");
  b.hover(CLOSED); b.unfocus(); await b.click(`select-${CLOSED}`);
  assert.ok(b.typing(), "a press on a control");
  assert.equal(b.current(), WORK);
}));

test("the current card, the keyboard and the selected task have their own marks", () => board(async b => {
  const card = id => { const all = b.element(`card-${id}`).operations; return ["bg", "border_color"].map(n => all.find(o => o[0] === n)[1]); };
  assert.equal(b.current(), WORK, "the board starts at the selected task");
  assert.deepEqual([card(WORK), card(ONE)], [["#dddddd", "#cccccc"], ["#f4f4f4", "#cccccc"]]);
  await b.click(`card-${ONE}`);
  assert.deepEqual([card(WORK), card(ONE)], [["#f4f4f4", "#cccccc"], ["#dddddd", "#0000ff"]]);
  const w = words(b.render());
  assert.deepEqual([w.filter(x => x === "★").length, w[w.indexOf("★") + 1]], [1, "Work"]);
}, { selected: WORK }));

test("the board starts at the top-level task of a selected subtask", () => board(async b => {
  assert.equal(b.current(), WORK);
}, { selected: TWO, tasks: "* Improvements\n" + heading(2, "TODO", "One", ONE) + heading(2, "STARTED", "Work", WORK) + heading(3, "TODO", "Two", TWO) }));

test("L and H move the card at once, queue, also after a drag, and stop at the ends", async () => {
  const waiting = [];
  const run = (cwd, _command, args) => args[0] === "status" ? new Promise(r => waiting.push(() => r(otRun(cwd, args)))) : otRun(cwd, args);
  await board(async b => {
    const settle = () => new Promise(r => setTimeout(r, 20));
    await b.click(`card-${ONE}`);
    await b.key("shift-h"); await b.key("shift-l", true, true);
    assert.equal(waiting.length, 0, "no column before it, and a held key");
    b.drag(ONE, over("STARTED"), 200); await b.key("shift-l"); await b.key("shift-l");
    await b.key("shift-right");
    assert.deepEqual([b.drawn().DONE, b.current()], [["One", "Closed"], ONE], "also with a later step of the priority");
    await b.key("r"); assert.equal(b.view.asking, null, "another change waits for none");
    await b.key("h"); assert.equal(b.current(), WORK, "the keys follow the columns as drawn");
    for (let i = 0; i < 3; i++) { waiting.shift()(); await settle(); }
    await b.settle();
    assert.deepEqual(b.calls().filter(c => c !== "board"), [`status ${ONE} STARTED`, `status ${ONE} WAITING`, `status ${ONE} DONE`, `priority ${ONE} --cycle forward`]);
    assert.match(b.file(), /DONE .*One/);
  }, { run });
});

test("the keys of the list change the current card, and its other keys do nothing", () => board(async b => {
  await b.click(`card-${TWO}`);
  const changes = () => b.calls().filter(c => c !== "board").map(c => c.replace(TWO, "<id>"));
  for (const key of ["m", "shift-d", "shift-j", "space", "ctrl-d"]) await b.keys(key);
  assert.deepEqual([changes(), b.view.asking, b.opened, b.current()], [[], null, [], TWO]);
  await b.keys("shift-right", "shift-left", "s", "s", "shift-u", "shift-p", "shift-a", "e", "p");
  assert.deepEqual(changes(), ["priority <id> --cycle forward", "priority <id> --cycle back", "select <id>", "select --clear", "unpublish <id>", "publish <id>",
                               "edit <id> --window", "record create <id>", "edit <id> --plan --window"]);
  await b.keys("r"); b.typing().type(" 2"); await b.keys("enter");
  assert.match(b.file(), /TODO Two 2/);
  await b.keys("shift-n"); b.typing().type("Child of two"); await b.keys("enter");
  assert.equal(b.current(), TWO, "a subtask has no card");
  await b.keys("n"); b.typing().type("Three"); await b.keys("j", "enter");
  const { cards } = b.view.model.columns[0];
  assert.equal(cards.find(c => c.key === b.current()).summary, "Three", "a new task is the current card");
  assert.ok(b.typing(), "the board has the keyboard again");
}));

test("n makes the first card of an empty board", () => board(async b => {
  await b.command("open-board"); await b.settle();
  await b.keys("n"); b.typing().type("New"); await b.keys("enter");
  assert.deepEqual([b.drawn().TODO, b.current()], [["New"], b.view.model.columns[0].cards[0].key]);
}, { tasks: "* Improvements\n" }));

test("a new task is the current card also after another change before the reload", async () => {
  let hold = false;
  const held = [];
  const run = (cwd, _command, args) => args[0] === "board" && hold ? new Promise(r => held.push(() => r(otRun(cwd, args)))) : otRun(cwd, args);
  await board(async b => {
    const until = async f => { for (let i = 0; i < 400 && !f(); i++) await new Promise(r => setTimeout(r, 20)); assert.ok(f()); };
    await b.click(`card-${TWO}`);
    await b.key("n"); b.typing().type("Three"); hold = true; await b.key("enter");
    await until(() => b.view.sought && held.length);
    await b.key("shift-right");
    hold = false; held.forEach(f => f()); await b.settle();
    assert.equal(b.view.model.columns[0].cards.find(c => c.key === b.current()).summary, "Three");
  }, { run });
});

const changes = b => b.calls().filter(c => c !== "board");
const DONES = "* Improvements\n" + heading(2, "TODO", "Work", WORK) + heading(2, "DONE", "One", ONE) + heading(2, "DONE", "Two", TWO) + heading(2, "DONE", "Closed", CLOSED);

test("for half a second after a reload that chose another card, only a move and Esc act", () => board(async b => {
  await b.click(`card-${ONE}`);
  writeFileSync(join(b.dir, "TASKS.org"), DONES.replace(heading(2, "DONE", "One", ONE), ""));
  b.refresh(); await b.settle();
  assert.equal(b.current(), TWO, "control: the reload moved the cursor");
  await b.keys("shift-a", "n", "b");
  assert.deepEqual([changes(b), b.view.asking, b.view.mode], [[], null, "board"]);
  await b.keys("j"); assert.equal(b.current(), CLOSED);
  b.pass(500); await b.keys("shift-a");
  assert.deepEqual(changes(b), [`archive ${CLOSED}`]);
}, { tasks: DONES }));

test("a press without a release before it is a repeat, for a second", () => board(async b => {
  await b.click(`card-${ONE}`);
  // X11 gives the presses of a held key without a mark.
  for (let i = 0; i < 3; i++) { await b.key("shift-a", false, false); await b.settle(); }
  assert.deepEqual(changes(b), [`archive ${ONE}`]);
  // The release can go to another window.
  b.pass(1000); await b.click(`card-${TWO}`);
  await b.keys("shift-a");
  assert.deepEqual(changes(b).slice(1), [`archive ${TWO}`]);
}, { tasks: DONES }));

test("a refused archive makes the card the current one again, unless the user moved", async () => {
  let refuse;
  const run = (cwd, _command, args) => args[0] === "archive" ? new Promise(r => { refuse = () => r({ code: 1, stdout: "", stderr: "no" }); }) : otRun(cwd, args);
  await board(async b => {
    for (const [moves, at] of [[[], ONE], [["j", "k"], TWO]]) {
      b.pass(500); await b.click(`card-${ONE}`); await b.key("shift-a");
      assert.equal(b.current(), TWO, "control: the next card");
      for (const key of moves) await b.key(key);
      refuse(); await b.settle();
      assert.deepEqual([b.current(), b.drawn().DONE.length], [at, 3]);
    }
    // The current card is another one.
    b.hover(ONE); await b.click(`archive-${ONE}`); refuse(); await b.settle();
    assert.equal(b.current(), TWO);
  }, { run, tasks: DONES });
});

test("the editor does not open on a card with an unfinished command", async () => {
  let finish;
  await board(async b => {
    await b.click(`card-${ONE}`); await b.keys("p");
    const opened = () => b.calls().filter(c => c.startsWith("edit")).length;
    assert.equal(opened(), 1, "control: that of a new plan opens");
    await b.key("shift-l"); await b.key("e"); await b.key("p"); await b.flush();
    assert.equal(opened(), 1);
    finish(); await b.settle(); await b.keys("e", "p");
    assert.equal(opened(), 3);
  }, { run: (cwd, _command, args) => args[0] === "edit" ? { code: 0, stderr: "", stdout: JSON.stringify({ ok: true, result: { opened: true } }) }
    : args[0] === "status" ? new Promise(r => { finish = () => r(otRun(cwd, args)); }) : otRun(cwd, args) });
});

test("after an archive the next card of the column is the current one, at once", async () => {
  let finish;
  const more = ["66666666-6666-4666-8666-666666666666", "77777777-7777-4777-8777-777777777777"];
  const tasks = "* Improvements\n" + heading(2, "TODO", "One", ONE) + [CLOSED, ...more].map((id, i) => heading(2, "DONE", `Done ${i}`, id)).join("");
  await board(async b => {
    const archive = async () => { b.pass(500); await b.key("shift-a"); await b.key("shift-a"); const at = b.current(); finish(); await b.settle(); assert.equal(b.current(), at); return at; };
    await b.click(`card-${more[0]}`);
    assert.deepEqual([await archive(), await archive(), await archive()], [more[1], CLOSED, ONE], "the next one, the one before, the first of the board");
    assert.equal(b.calls().filter(c => c.startsWith("archive")).length, 3, "a second quick press archives no unseen card");
    assert.ok(!b.file().includes("DONE"));
    // An archive that has ended takes no cursor back.
    writeFileSync(join(b.dir, "TASKS.org"), tasks); b.refresh(); await b.settle();
    assert.equal(b.current(), ONE);
  }, { tasks, run: (cwd, _command, args) => args[0] === "archive" ? new Promise(r => { finish = () => r(otRun(cwd, args)); }) : otRun(cwd, args) });
});

test("a reload keeps the current card in another column, also after a failed one", async () => {
  let broken = false;
  await board(async b => {
    const edit = async text => { writeFileSync(join(b.dir, "TASKS.org"), text); b.refresh(); await b.settle(); };
    await b.click(`card-${TWO}`);
    await edit(TASKS.replace("TODO Two", "DONE Two"));
    assert.deepEqual([b.current(), b.drawn().DONE.includes("Two")], [TWO, true]);
    await edit(TASKS);
    broken = true; b.refresh(); await b.settle();
    assert.equal(b.view.model, null, "control");
    await b.keys("shift-l", "n");
    assert.deepEqual([b.calls().filter(c => c !== "board"), b.view.asking], [[], null]);
    broken = false; await edit(TASKS.replace(/\*\* TODO Two[^]*?(?=\*\* STARTED)/, ""));
    assert.equal(b.current(), ONE, "the one before it");
  }, { run: (cwd, _command, args) => broken ? { code: 1, stdout: "", stderr: "no" } : otRun(cwd, args) });
});

test("the board and the column scroll to a new current card, but not back after the user", () => board(async b => {
  const { scroll, scrolls } = b.instance.board, all = [scroll, ...Object.values(scrolls)];
  const seen = () => { b.render(); const now = all.map(s => s.revealed).filter(Boolean); all.forEach(s => { s.revealed = null; }); return now; };
  const edit = async status => { writeFileSync(join(b.dir, "TASKS.org"), TASKS.replace("TODO Two", `${status} Two`)); b.refresh(); await b.settle(); };
  await b.click(`card-${ONE}`); seen();
  await b.key("l"); assert.deepEqual(seen(), ["column-STARTED", `card-${WORK}`]);
  await b.key("h"); await b.key("j"); seen();
  await edit("WAITING"); assert.deepEqual(seen(), ["column-WAITING", `card-${TWO}`], "control: a reload that moves the card");
  b.handler("org-kanban", "on_scroll_wheel")({}, b.cx); await edit("DONE");
  assert.deepEqual(seen(), [], "after the wheel");
  await b.keys("shift-h"); assert.deepEqual(seen(), ["column-WAITING", `card-${TWO}`], "a key shows the card again");
  // A drag of a scroll bar shows only as a release.
  b.release(300, 300); await edit("DONE");
  assert.deepEqual(seen(), []);
}));
