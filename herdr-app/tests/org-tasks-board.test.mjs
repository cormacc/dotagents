// The board and its button. The columns come from the real `ot board`, and most
// writes go through the real `ot` too, so these tests pin the ot/mod contract.
import test from "node:test";
import assert from "node:assert/strict";
import { mkdirSync, mkdtempSync, readFileSync, rmSync, writeFileSync } from "node:fs";
import { join, resolve } from "node:path";
import { app, apply, block, colourOf, core, model, heading, ids, layoutWith, otRun, remoteSpaces, words } from "./org-tasks-fixtures.mjs";

const [ONE, TWO, WORK, CLOSED] = ids;
const STATUSES = ["TODO", "STARTED", "WAITING", "DONE", "CANCELLED"];
const [SIZE, COLUMN] = [{ width: 1000, height: 600 }, 200];
const TASKS = "* Improvements\n" + heading(2, "TODO", "[#A] One", ONE).replace("One", "One :herdr:")
  + heading(3, "DONE", "Child", "66666666-6666-4666-8666-666666666666") + heading(3, "TODO", "Next", "77777777-7777-4777-8777-777777777777")
  + heading(2, "TODO", "Two", TWO).replace(":END:", `:BLOCKED-BY: task:${ONE}\n:END:`)
  + heading(2, "STARTED", "Work", WORK) + heading(2, "DONE", "Closed", CLOSED);

// Run `f` with a board on a scratch project, on `machine` or this computer.
async function board(f, { machine = null, size = SIZE, dir = null, ...opts } = {}) {
  const given = dir;
  dir ??= mkdtempSync(resolve(".tmp/org-tasks-board-"));
  if (!given) writeFileSync(join(dir, "TASKS.org"), TASKS);
  writeFileSync(join(dir, "TASKS.local.org"), "#+SELECTED: \n");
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
      // The board listens to the pointer only during a drag.
      return el.operations.find(o => o[0] === op)?.at(-1) ?? (() => assert.match(op, /^on_window_mouse/));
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
      hover: (id, on = true) => handler(`card-${id}`, "on_hover")(on, a.cx),
      ids: () => a.render().filter(o => o[0] === "id").map(o => o[1]),
      // The card titles in each column that render draws.
      drawn: () => {
        const out = {}, ops = a.render();
        let column = null, title = false;
        for (const [op, x] of ops) {
          if (op === "id") { column = /^column-(.*)/.exec(x)?.[1] ?? column; title = x.startsWith("title-"); if (/^column-/.test(x)) out[column] = []; }
          else if (title && op === "child") { out[column].push(x); title = false; }
        }
        return out;
      },
      highlighted: () => (a.render(), a.elements.filter(e => e.operations.some(o => o[0] === "bg" && o[1] === "#dddddd"))
        .map(e => e.operations.find(o => o[0] === "id")?.[1]).filter(id => id !== "org-tasks-board" && !id.startsWith("card-"))),
      // The changes that no reload has confirmed.
      unfinished: () => Object.values(a.view.writes).filter(w => w.left > 0 || w.ended > a.view["as-of"]).length,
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
    assert.equal(b.unfinished(), 0);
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
    assert.equal(b.unfinished(), 0);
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
    columns: STATUSES.map(status => ({ status, cards: status === "TODO" ? [{ id: ONE, key: ONE, summary: "One", tags: [] }] : [] })) } }) });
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

test("a card drawn for an earlier project starts nothing", async () => {
  let root = "/w/sub";
  const run = (_cwd, _command, args) => ({ code: 0, stderr: "", stdout: JSON.stringify({ ok: true, result: args[0] !== "board" ? {} : { root, memory: true, title: "Board", files: [],
    columns: STATUSES.map(status => ({ status, cards: status === "DONE" ? [{ id: ONE, key: ONE, summary: "One", tags: [], archivable: true }] : [] })) } }) });
  await board(async b => {
    b.hover(ONE);
    const on = (id, op) => { b.render(); return b.elements.find(e => e.operations.some(o => o[0] === "id" && o[1] === id)).operations.find(o => o[0] === op).at(-1); };
    const archive = on(`archive-${ONE}`, "on_click"), press = on(`card-${ONE}`, "on_mouse_down");
    root = "/w";
    b.refresh(); await b.settle();
    archive({}, b.cx); await b.settle();
    press({ position: { x: 0, y: 0 } }, b.cx);
    assert.ok(!b.view.drag);
    assert.deepEqual(b.calls().filter(c => c !== "board"), []);
    await b.click(`archive-${ONE}`);
    assert.equal(b.calls().filter(c => c.startsWith("archive")).length, 1, "control: the card as drawn now");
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
    const go = b.hold();
    hide(true); b.tick(); hide(false);
    go(); b.render();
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
  a.sharedState["org-tasks.view"] = "tree";
  assert.equal(lit(), false, "the widget shows the list");
  a.sharedState["org-tasks.view"] = "board";
  assert.equal(lit(), true);
  block(layout).hidden = true;
  assert.equal(lit(), false);
  assert.equal(a.timers.length + a.execCalls.length, 0);
});

test("org-tasks.board expands, collapses, and shows a hidden widget expanded", () => board(async b => {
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
  for (const size of [{ px: 64 }, { weight: 1 }]) for (const command of ["board", "tree"]) {
    const layout = layoutWith(true, size);
    const a = await app({ props: { part: "button" }, layout, focus: () => null, panes: () => [] });
    await a.command(command);
    assert.deepEqual(a.runs.map(r => r[0]).filter(n => n.startsWith("org")), ["org-tasks.focus"]);
    apply(layout, a.runs);
    assert.deepEqual([JSON.stringify(block(layout).size), block(layout).hidden], ['{"weight":1}', false]);
    assert.equal(a.sharedState["org-tasks.view"], command);
    await a.command(command);
    assert.deepEqual(a.runs, []);
  }
});

// The texts of the TODO column, in order.
const todo = b => {
  const ops = b.render(), from = ops.findIndex(o => o[1] === "column-TODO"), to = ops.findIndex(o => o[1] === "column-STARTED");
  return ops.slice(from, to).filter(o => o[0] === "child" && typeof o[1] === "string").map(o => o[1]).slice(2);
};

test("a card that moves and changes in one update keeps its own content", () => board(async b => {
  const write = async text => { writeFileSync(join(b.dir, "TASKS.org"), text); b.refresh(); await b.settle(); };
  const cards = "* Improvements\n" + heading(2, "TODO", "One", ONE) + heading(2, "TODO", "Two", TWO) + heading(2, "TODO", "Three", WORK);
  await write(cards);
  assert.deepEqual(todo(b), ["One", "Two", "Three"], "control");
  await write(cards.replace("Two", "[#A] Two"));
  b.hover(TWO);
  assert.deepEqual(todo(b), ["Two", "A", "Select", "One", "Three"]);
  b.hover(TWO, false);
  assert.deepEqual(todo(b), ["Two", "A", "One", "Three"]);
  await write(cards);
  assert.deepEqual(todo(b), ["One", "Two", "Three"]);
}));

test("two cards with one id both show", () => board(async b => {
  writeFileSync(join(b.dir, "TASKS.org"), "* Improvements\n" + heading(2, "TODO", "One", ONE) + heading(2, "TODO", "Copy", ONE) + heading(2, "TODO", "Two", TWO));
  b.refresh(); await b.settle();
  assert.deepEqual(todo(b), ["One", "Copy", "Two"]);
}));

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
  assert.deepEqual([b.sharedState["org-tasks.board-shares"]].map(s => s.portrait), [undefined]);
  await step();
  assert.equal(share(), 50, "portrait has its own height");
  await drag(0.8);
  b.setViewport({ width: 1600, height: 900 });
  await step();
  assert.equal(share(), 70);
  for (let i = 0; i < 2; i++) { await b.command("board"); await step(); }
  assert.equal(share(), 70, "after a collapse");
  assert.deepEqual([b.sharedState["org-tasks.board-shares"]].map(s => [Math.round(100 * s.portrait), Math.round(100 * s.landscape)]), [[40, 70]]);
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

test("each key of the board runs its ot command on the current card", () => board(async b => {
  await b.command("tree"); await b.settle(); await b.command("board"); await b.settle();
  const from = b.calls().length, changes = () => b.calls().slice(from).filter(c => !/^(board|tree)/.test(c));
  const shift = k => [k, { shift: true }];
  const press = async (...keys) => { for (const k of keys) await b.key(...[k].flat()); };
  await press(shift("h"), shift("l"), shift("l"));
  assert.deepEqual(b.drawn().WAITING, ["One"], "at once, and not from the first status to the last");
  await press(["right", { shift: true }]);
  assert.deepEqual(b.drawn().WAITING, ["One"], "a step of the priority leaves it there");
  await b.settle(); await b.settle();
  await press("s"); await b.settle();
  assert.ok(words(b.render()).includes("★"));
  await press("s", shift("a"), shift("j"), shift("d"), "m"); await b.settle();
  assert.deepEqual(changes(), [`status --new-status STARTED -- ${ONE}`, `status --new-status WAITING -- ${ONE}`,
    `priority --cycle forward -- ${ONE}`, `select -- ${ONE}`, "select --clear --"], "it is open, and three keys are those of the list only");
  assert.match(b.file(), /\*\* WAITING \[#B\] One/);
  await press("l", shift("a")); await b.settle();
  assert.equal(changes().at(-1), `archive -- ${CLOSED}`.replace("-- ", ""));
  assert.deepEqual([b.notes, b.typed], [[], []]);
}, { layout: layoutWith(false) }));

const { archive: ARCHIVE, arrange, column_width: columnWidth, drop_target: dropTarget, saved_share: savedShare } = model;
const { node_shown_QMARK_: nodeShown } = core;

test("board geometry: least column width, the Archive zone, and nested hidden nodes", () => {
  assert.equal(columnWidth(1000, 5), 200);
  assert.equal(columnWidth(400, 5), 160);
  const columns = STATUSES.map(status => ({ status }));
  const at = (x, y, opts) => dropTarget({ x, y }, { width: 400, height: 600 }, { columns, scrolled: 0, archivable: false, ...opts });
  assert.equal(at(170, 100), "STARTED");
  assert.equal(at(170, 100, { scrolled: 400 }), "DONE");
  assert.equal(at(170, 590), "STARTED");
  assert.equal(at(170, 590, { archivable: true }), ARCHIVE);
  assert.equal(nodeShown(layoutWith(false), "org-tasks"), true);
  assert.deepEqual([undefined, { portrait: 0.7 }, { portrait: 0.01 }].map(s => savedShare(s, "portrait")), [0.5, 0.7, 0.15]);
  assert.equal(nodeShown({ id: "r", hidden: true, children: [{ id: "x" }] }, "x"), false);
  assert.equal(nodeShown(layoutWith(false), "gone"), null);
  const own = [{ status: "TODO", cards: [{ id: "a", status: "TODO" }] }, { status: "DONE", cards: [] }];
  assert.deepEqual(arrange(own, () => ({ archive: true })).map(c => c.cards.length), [0, 0]);
});

// A board of a fake `ot`, whose cards are [id, status, tags].
async function fakeBoard(cards, writes = () => ({ ok: true, result: {} })) {
  const b = { cards };
  const out = envelope => ({ code: envelope.ok ? 0 : 1, stderr: "", stdout: JSON.stringify(envelope) });
  const run = (_dir, _command, args) => out(args[0] !== "board" ? writes(args) : { ok: true, result: { root: "/w", memory: true, title: "Board", files: [], total: b.cards.length,
    columns: STATUSES.map(status => ({ status, cards: b.cards.filter(c => c[1] === status).map(([id, , tags = []]) => ({ id, key: id, summary: `Card ${id}`, tags, archivable: status === "DONE" })) })) } });
  const a = await app({ layout: layoutWith(false), focus: () => ({ space: "s1", pane: "p1" }), panes: () => [{ pane: "p1", cwd: "/w" }], run });
  const settle = async () => { for (let i = 0; i < 4; i++) await a.settle(); };
  await settle();
  const press = async (card, control) => {
    a.render();
    const on = (id, op) => a.elements.find(e => e.operations.some(o => o[0] === "id" && o[1] === id)).operations.find(o => o[0] === op)[1];
    on(`card-${card}`, "on_hover")(true, a.cx); a.render();
    on(`${control}-${card}`, "on_click")({}, a.cx); await settle();
  };
  return Object.assign(b, { a, settle, press, shown: () => words(a.render()).filter(w => w.startsWith("Card ")), reload: async () => { a.refresh(); await settle(); } });
}

test("a write that a card starts reports its failure after the card is gone", async () => {
  const b = await fakeBoard([["a", "DONE"]], () => ({ ok: false, error: { message: "boom" } }));
  await b.press("a", "archive");
  assert.match(b.a.notes.at(-1)?.body ?? "no toast", /^Cannot archive "Card a": .*boom/);
  assert.deepEqual(b.shown(), ["Card a"]);
});

test("a tag that is the name of a method of every object is only a tag", async () => {
  const b = await fakeBoard([["a", "DONE", ["hasOwnProperty"]]]);
  const calls = b.a.execCalls.length;
  await b.press("a", "archive");
  assert.equal(b.a.execCalls[calls][1][0], "archive");
});

test("the end of a card leaves the cards that came after its event", async () => {
  const b = await fakeBoard([["a", "TODO"], ["s", "STARTED"]]);
  b.cards = [["a", "TODO"], ["s", "STARTED"], ["d", "STARTED"]];
  await b.press("a", "select");
  b.cards = [["s", "STARTED"], ["d", "STARTED"]];
  await b.reload();
  assert.deepEqual(b.shown(), ["Card s", "Card d"]);
  const views = b.a.entities.size;
  b.cards = [["s", "STARTED"]];
  await b.reload();
  assert.deepEqual(b.shown(), ["Card s"]);
  assert.equal(b.a.entities.size, views - 1, "the app keeps a View until its release");
});

test("a view that fails says so, and the next good state draws again", async () => {
  const b = await fakeBoard([["a", "TODO"]]);
  assert.deepEqual(b.shown(), ["Card a"], "control");
  b.cards = [["a", "TODO", 5]];
  await b.reload();
  assert.ok(words(b.a.render()).some(w => w.startsWith("The org-tasks view failed")));
  b.cards = [["a", "TODO"]];
  await b.reload();
  assert.deepEqual(b.shown(), ["Card a"]);
});

test("a draw that fails after a card's event says so, and good data draws again", async () => {
  const b = await fakeBoard([["a", "TODO"]]);
  b.cards = [["a", "TODO", 5]];
  await b.press("a", "select");
  assert.ok(words(b.a.render()).some(w => w.startsWith("The org-tasks view failed")));
  b.cards = [["a", "TODO"]];
  await b.reload();
  assert.deepEqual(b.shown(), ["Card a"]);
});
