// The task list, in the popover and in the widget. The rows come from the real
// `ot tree`, and most changes go through the real `ot`, so these tests pin the ot/mod
// contract.
import test from "node:test";
import assert from "node:assert/strict";
import { mkdtempSync, readFileSync, rmSync, writeFileSync } from "node:fs";
import { join, resolve } from "node:path";
import { app, apply, block, heading, ids, layoutWith, otRun, remoteSpaces } from "./org-tasks-fixtures.mjs";

const [ONE, KID, LEAF, TWO] = ids;
const CLOSED = "66666666-6666-4666-8666-666666666666";
// One has a body, because `ot status` damages a file in which the child that starts
// comes directly after the drawer of its parent.
const TASKS = "* Improvements\n" + heading(2, "TODO", "One", ONE) + "Text\n"
  + heading(3, "STARTED", "Kid", KID) + `See [[task:${LEAF}][the leaf]], [[https://example.com/a%20b][the web]] and [[file:my 5% notes.md][notes]].\n`
  + heading(4, "TODO", "Leaf", LEAF) + "- [ ] open\n"
  + heading(2, "TODO", "Two", TWO).replace(":END:", ":LINKED_ISSUES: [[https://example.com/issue]]\n:END:") + heading(2, "DONE", "Closed", CLOSED);

// Run `f` with a widget on a scratch project, on `machine` or this computer. The app
// applies the mod's layout commands.
async function tasks(f, { machine = null, selected = "", text = TASKS, layout = layoutWith(false, { px: 64 }), ...opts } = {}) {
  const dir = mkdtempSync(resolve(".tmp/org-tasks-tree-"));
  writeFileSync(join(dir, "TASKS.org"), text);
  writeFileSync(join(dir, "TASKS.local.org"), `#+SELECTED: ${selected}\n`);
  writeFileSync(join(dir, "my 5% notes.md"), "notes\n");
  try {
    const a = await app({ layout, spaces: remoteSpaces,
                          focus: () => ({ space: machine ? `${machine}/s2` : "s1", pane: "p1", cwd: dir, terminal: "t1" }),
                          panes: () => [{ pane: "p1", status: "idle", cwd: dir }], ...opts });
    const b = {
      ...a, dir, layout,
      settle: async () => {
        for (let i = 0; i < 6; i++) {
          apply(layout, a.runs);
          a.render(); await a.settle();
        }
      },
      open: async () => { await b.settle(); await a.command("select"); await b.settle(); return a.popover; },
      press: async (...keys) => { for (const k of keys) await a.key(...[k].flat()); },
      calls: () => a.execCalls.map(c => (c[0] === "sh" ? c[1].slice(3) : c[1]).join(" ").replace(` --root ${dir} --format json`, "")).filter(c => !/^(compact|tree|board|edit) /.test(c)),
      file: () => readFileSync(join(dir, "TASKS.org"), "utf8"),
    };
    await b.settle();
    await f(b);
  } finally { rmSync(dir, { recursive: true, force: true }); }
}

const shift = k => [k, { shift: true }];
const drawn = view => (view.render(), view.elements.map(e => e.operations.find(o => o[0] === "id")?.[1])
  .filter(id => id?.startsWith("task-")).map(id => id.slice(5)));
const ops = (view, id) => view.element(id)?.operations ?? [];
const foot = view => ops(view, "org-tree-line").find(o => o[0] === "child")?.[1];
const cursor = view => view.state()["visible-tasks"][view.state().cursor]?.id;

test("select opens the project's list in a dialog, and closes it however it was opened or closed", () => tasks(async b => {
  await b.open();
  const spec = b.overlays[0];
  assert.deepEqual([spec.kind, spec.width, spec.height, spec.modal], ["dialog", 0.8, 0.8, true]);
  assert.ok(!spec.mod, "Esc of a dialog of one mod goes to the app, not to the mod");
  assert.deepEqual(drawn(b.popover), [ONE, TWO, CLOSED], "all is collapsed");
  await b.command("select"); await b.flush();
  assert.equal(b.copies.length, 1);
  await b.open(); assert.equal(b.copies.length, 2);
  await b.press("escape"); await b.flush();
  assert.equal(b.copies.length, 1);
  await b.open();
  b.closeOverlay("o3");  // a click beside it
  await b.open();
  assert.equal(b.copies.length, 2, "the next command opens again");
  await b.popover.click("org-tasks-close"); await b.flush();
  assert.equal(b.copies.length, 1);
  // The terminal gets the release of Esc.
  for (let i = 0; i < 2; i++) { await b.open(); await b.press("escape"); await b.flush(); assert.equal(b.copies.length, 1); }
}));

test("select closes the popover when the widget is hidden, which gets no command", () => tasks(async b => {
  await b.open();
  block(b.layout).hidden = true;
  await b.command("select"); await b.flush();
  assert.equal(b.copies.length, 1);
}));

test("the list opens at the selected task, and mutes what is not part of it", () => tasks(async b => {
  const list = await b.open();
  assert.deepEqual(drawn(list), [ONE, KID, LEAF, TWO, CLOSED]);
  assert.equal(cursor(list), LEAF);
  const colours = id => ops(list, `summary-${id}`).find(o => o[0] === "text_color")[1];
  assert.deepEqual([colours(LEAF), colours(TWO)], ["#000000", "#777777"]);
  assert.ok(ops(list, `task-${LEAF}`).some(o => o[0] === "track_focus") && !ops(list, `task-${TWO}`).some(o => o[0] === "track_focus"));
}, { selected: LEAF }));

// An `ot` whose changes wait for `release`.
function slowOt(answer = otRun) {
  let release, gate = new Promise(r => { release = r; });
  const run = async (cwd, command, args) => {
    if (command === "sh") args = args.slice(3);
    if (!/^(compact|tree|board)$/.test(args[0])) await gate;
    return answer(cwd, args);
  };
  return { run, release: () => release() };
}

const slow = slowOt();
test("each key runs its ot command on exactly this project, one at a time", () => tasks(async b => {
  await b.open();
  await b.press("space", "j", "l", "h", ["right", { shift: true }], ["left", { shift: true }]);
  assert.equal(b.calls().length, 1, "the steps wait for each other");
  await b.press("s", "e", "p", shift("p"));
  assert.ok(!b.execCalls.some(c => c[1][0] === "edit"));
  slow.release(); await b.settle();
  assert.deepEqual(b.calls(), ["status --cycle forward -- " + KID, "status --cycle back -- " + KID,
    "priority --cycle forward -- " + KID, "priority --cycle back -- " + KID], "another change of a busy row does nothing");
  for (const c of b.execCalls.filter(c => c[1][0] === "status")) assert.equal(c[1][c[1].indexOf("--root") + 1], b.dir);
  await b.press("s"); await b.settle(); await b.press("s"); await b.settle();
  assert.deepEqual(b.calls().slice(4), ["select -- " + KID, "select --clear --"]);
  await b.press("p"); await b.settle();
  assert.deepEqual(b.calls().slice(6), ["record create -- " + KID]);
  assert.match(b.file(), /#\+IMPORT:/);
}, { run: slow.run }));

const refusing = slowOt((cwd, args) => args[0] === "status" ? { code: 1, stdout: "", stderr: '{"error":{"message":"no"}}' } : otRun(cwd, args));
test("a refused command gives ot's message, and the row is free again", () => tasks(async b => {
  await b.open();
  await b.press("l");
  assert.ok(ops(b.popover, `task-${ONE}`).some(o => o[0] === "opacity" && o[1] === 0.5), "a row with an unfinished command is faint");
  refusing.release();
  await b.settle();
  assert.match(b.notes[0].body, /^Cannot change the status of "One": ot failed: no$/);
  assert.ok(!ops(b.popover, `task-${ONE}`).some(o => o[0] === "opacity"));
  await b.press("l");
  assert.equal(b.calls().length, 2);
}, { run: refusing.run }));

test("a prompt takes all keys, and a new task gets the cursor", () => tasks(async b => {
  const list = await b.open();
  await b.press(shift("n"));
  b.input().set_value("");
  await b.press("enter", "k", "j", shift("n"));
  assert.equal(cursor(list), LEAF, "an empty prompt is no command, and the list has the keyboard again");
  b.input().set_value("--force jkD");
  await b.press("j", "s", shift("d"));
  assert.equal(b.calls().length, 0, "typing in the prompt is no command");
  await b.press("enter"); await b.settle();
  assert.match(b.file(), /^\*{5} TODO --force jkD$/m);
  assert.equal(list.state()["visible-tasks"][list.state().cursor].summary, "--force jkD");
  assert.ok(drawn(list).includes(KID), "its parent opened");
  assert.ok(b.shown.some(([, index]) => index === 3 && index === list.state().cursor), "and the list scrolled to it");
  await b.press("k", "r");
  assert.deepEqual([b.input().value(), b.input().range.end], ["Leaf", 4]);
  await b.press("escape", "j");
  assert.equal(list.state()["visible-tasks"][list.state().cursor].summary, "--force jkD", "the list has the keyboard again");
}, { selected: LEAF }));

test("without tasks, n makes the first one", () => tasks(async b => {
  await b.open();
  await b.press("j", "l", "n"); b.input().set_value("First"); await b.press("enter"); await b.settle();
  assert.match(b.file(), /TODO First/);
}, { text: "* Improvements\n" }));

test("D shows what goes with the task, and only a second one or Enter removes it", () => tasks(async b => {
  const list = await b.open();
  await b.press(shift("d")); await b.settle();
  assert.equal(b.calls().length, 0, "ot removes no top-level task");
  await b.press("enter", "j", shift("d")); await b.settle();
  assert.match(foot(list), /^Remove "Kid": 2 tasks, 1 unchecked item\?/);
  await b.press("escape");
  assert.match(foot(list), /^jk move/);
  await b.press("enter"); await b.settle();
  assert.match(b.file(), /Kid/);
  await b.press("enter", shift("d")); await b.settle();
  b.refresh(); await b.settle();
  assert.match(foot(list), /^Remove/, "a read that finds no change keeps the question");
  await b.press("enter"); await b.settle();
  assert.doesNotMatch(b.file(), /Kid|Leaf/);
  assert.equal(b.calls().at(-1), `remove --yes --prune-blockers -- ${KID}`);
  assert.equal(cursor(list), TWO, "the cursor keeps its place");
}));

const late = slowOt();
test("the answer of a removal that comes after the cursor has moved asks nothing", () => tasks(async b => {
  const list = await b.open();
  await b.press("enter", "j", shift("d"), "k");
  late.release(); await b.settle();
  assert.equal(b.execCalls.filter(c => c[1].includes("--dry-run")).length, 1, "control: the answer came");
  assert.match(foot(list), /^jk move/);
}, { run: late.run }));

test("A archives only what ot can archive", () => tasks(async b => {
  await b.open();
  await b.press(shift("a"), "j", "j", shift("a")); await b.settle();
  assert.deepEqual(b.calls(), [`archive ${CLOSED}`]);
  assert.doesNotMatch(b.file(), /Closed/);
}));

test("a move takes a place at the cursor, and Esc puts the cursor back", () => tasks(async b => {
  const list = await b.open();
  await b.press("j", "m", "s", "k", "escape");
  assert.deepEqual([cursor(list), b.calls().length, b.copies.length], [TWO, 0, 2]);
  await b.press("m", "i");
  assert.equal(b.calls().length, 0, "not beside itself");
  await b.press("k", "b"); await b.settle();
  assert.deepEqual(b.calls(), [`move --before ${ONE} -- ${TWO}`]);
  assert.deepEqual([drawn(list), cursor(list)], [[TWO, ONE, CLOSED], TWO]);
}));

test("a read keeps the cursor on its task, and the details stay where they are", () => tasks(async b => {
  const list = await b.open();
  await b.press("j");
  const tops = () => (list.render(), b.shown.filter(([handle]) => handle === detailsHandle).map(s => s[2]));
  const detailsHandle = ops(list, "org-tree-details").find(o => o[0] === "track_scroll")[1];
  await b.press(["d", { control: true }]);
  const before = tops();
  assert.equal(before.at(-1), 419, "scrolled down, and at most to the end");
  await b.press(["u", { control: true }]);
  assert.equal(tops().at(-1), 0, "and up");
  const now = tops().length;
  writeFileSync(join(b.dir, "TASKS.org"), TASKS.replace("* Improvements\n", "* Improvements\n" + heading(2, "TODO", "Zero", "77777777-7777-4777-8777-777777777777")));
  b.watches.forEach(w => w.resolve([join(b.dir, "TASKS.org")])); await b.settle();
  assert.equal(drawn(list).length, 4, "control: the change shows");
  assert.deepEqual([cursor(list), tops().length], [TWO, now]);
  await b.press("k");
  assert.deepEqual(tops().slice(now), [0], "another task's details start at the top");
}));

for (const machine of [null, "vps"]) test(`links open by their scheme, and files in an editor on ${machine ?? "this computer"}`, () => tasks(async b => {
  const list = await b.open();
  await b.press("enter", "j");
  const body = ops(list, `body-${KID}`);
  const text = body.find(o => o[0] === "markdown")[1], follow = body.find(o => o[0] === "on_link_click")[1];
  assert.deepEqual([body.find(o => o[0] === "raw_html")[1], body.some(o => o[0] === "selectable")], [false, true]);
  const [task, web, file] = [...text.matchAll(/<([^>]+)>/g)].map(m => m[1]);
  follow(web, b.cx);
  assert.deepEqual(b.urls, ["https://example.com/a%20b"]);
  follow(file, b.cx); await b.flush();
  const call = b.hcCalls[0];
  assert.deepEqual(Array.from(call).slice(-5), ["edit", "--file", join(b.dir, "my 5% notes.md"), "--root", b.dir]);
  assert.equal(call[call.indexOf("--on") + 1], machine ?? "run");
  await b.endTerminal();
  follow(task, b.cx); await b.flush();
  assert.equal(cursor(list), LEAF);
  assert.ok(drawn(list).includes(LEAF));
  await b.press(shift("j"));
  assert.match(b.notes.at(-1).body, /No linked issue/);
  await b.press("j", shift("j"));
  assert.equal(b.urls.at(-1), "https://example.com/issue");
}, { machine }));

test("the list has the keyboard after the editor, reads again, and stays on its project", () => tasks(async b => {
  await b.command("tree"); await b.settle();
  await b.press("j", "e"); await b.settle();
  assert.deepEqual(Array.from(b.hcCalls[0]).slice(-4), ["edit", TWO, "--root", b.dir]);
  b.tick(); b.tick(); await b.settle();
  assert.equal(b.view.dir, b.dir, "the editor's folder is no project");
  const reads = b.execCalls.length;
  await b.endTerminal(); await b.settle();
  assert.ok(b.execCalls.length > reads);
  await b.press("j");
  assert.equal(b.view["visible-tasks"][b.view.cursor].id, CLOSED);
  assert.deepEqual(b.typed, []);
}));

test("a local file opens in an editor window, without a terminal, and an error says so", () => {
  let answer = { code: 0, stderr: "", stdout: JSON.stringify({ ok: true, result: { opened: true } }) };
  return tasks(async b => {
    await b.command("tree"); await b.settle(); await b.press("e"); await b.settle();
    assert.equal(b.execCalls.at(-1)[1].join(" "), `edit ${ONE} --root ${b.dir} --window --format json`);
    answer = { code: 1, stdout: "", stderr: "broken" }; await b.press("e"); await b.settle();
    assert.equal(b.notes.length, 1);
    assert.deepEqual([b.hcCalls.length, b.overlays.length], [0, 0]);
    await b.press("j"); assert.equal(cursor(b.view === b.popover ? b.popover : { state: () => b.view }), TWO, "the list goes on");
  }, { run: (cwd, _c, args) => args[0] === "edit" ? answer : otRun(cwd, args) });
});

test("an editor that does not start says so", () => tasks(async b => {
  await b.open(); await b.press("e"); await b.flush();
  assert.match(b.notes.at(-1).body, /Could not start ot: hc timed out/);
}, { hc: () => Promise.reject(new Error("hc timed out")) }));

test("the widget shows the list or the board, remembers which, and gives the keyboard back", () => tasks(async b => {
  const has = id => Boolean((b.render(), b.elements.find(e => e.operations.some(o => o[0] === "id" && o[1] === id))));
  const press = async c => { await b.command(c); await b.settle(); };
  await press("tree");
  assert.ok(has("org-tree"));
  await b.press("j");
  assert.equal(b.view.cursor, 1);
  await press("board");
  assert.ok(has("org-kanban") && !has("org-tree"));
  await b.click("org-tasks-tree"); await b.settle();
  await b.press("j");
  assert.equal(b.view.cursor, 2, "the list is as it was, with the keyboard");
  await b.press("escape"); await b.settle();
  assert.deepEqual([has("org-tree"), JSON.stringify(block(b.layout).size)], [false, '{"px":64}']);
  await b.press("j");
  assert.deepEqual(b.typed, ["j"]);
  await b.click("org-tasks-mode"); await b.settle();
  assert.ok(has("org-tree"), "Expand opens the last view");
  await press("tree");
  assert.ok(!has("org-tree") && !has("org-kanban"));
}));

test("a press in the list gives it the keyboard, and a click names its row", () => tasks(async b => {
  await b.command("tree"); await b.settle(); await b.blur();
  await b.press("j");
  assert.deepEqual(b.typed, ["j"], "control: the terminal has the keyboard");
  await b.click(`task-${TWO}`);
  assert.equal(b.view["visible-tasks"][b.view.cursor].id, TWO);
  await b.click(`triangle-${ONE}`);
  assert.equal(b.view["visible-tasks"].length, 4);
  await b.press("j");
  assert.equal(b.view["visible-tasks"][b.view.cursor].id, KID);
}));

test("Dock and b move the popover's project view into the widget", () => tasks(async b => {
  await b.open();
  await b.popover.click("org-tasks-dock"); await b.settle();
  assert.equal(b.copies.length, 1);
  assert.equal(b.view.mode, "tree");
  await b.press("j");
  assert.equal(b.view.cursor, 1, "the widget has the keyboard");
  await b.open(); await b.press("b"); await b.settle();
  assert.deepEqual([b.copies.length, b.view.mode], [1, "board"]);
}));

test("tasks with one id show with their own children, and take no command", () => tasks(async b => {
  const list = await b.open();
  assert.equal(drawn(list).length, 2);
  await b.press("enter", "l"); await b.settle();
  assert.equal(drawn(list).length, 3);
  assert.equal(b.calls().length, 0);
  assert.match(b.notes[0].body, /same id/);
}, { text: "* Improvements\n" + heading(2, "TODO", "First", ONE) + heading(3, "TODO", "Child", KID) + heading(2, "TODO", "Second", ONE) }));
