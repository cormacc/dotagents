// The task list while its data changes: the reads and the writes of a fake `ot` end when
// a test says so, and the app draws and closes between them.
import test from "node:test";
import assert from "node:assert/strict";
import { app, apply, block, compact, layoutWith, remoteSpaces } from "./org-tasks-fixtures.mjs";

const row = (id, more = {}) => ({ id, key: id, summary: id, depth: 0, status: "TODO", facts: [], tags: [], ...more });
const child = (id, parentKey, more = {}) => row(id, { parentKey, depth: 1, removable: true, markdown: "body", ...more });
const TASKS = [row("A", { parent: true }), child("B", "A"), row("C")];

// `f` gets the inline list with the cursor on B, and `s`, what the app and `ot` say: a
// test changes `rows`, `root`, `error` and `refuse`, where the terminal is, and with
// `hold` when the commands end.
async function list(f, { hidden = false, remote = false, rows = TASKS, open = true } = {}) {
  const layout = layoutWith(hidden), writes = [];
  const s = { rows, root: "/a", cwd: "/a", pane: "p", error: false, refuse: false, gate: null };
  const run = async (_dir, command, args) => {
    if (command === "sh") args = args.slice(3);
    if (/^(tree|board|compact)$/.test(args[0]))
      return s.error ? { code: 1, stdout: "", stderr: "bad" } : compact(s.root, { rows: s.rows, selectedId: s.rows.some(r => r.id === "B") ? "B" : null });
    writes.push(args.join(" ").replace(" --format json", ""));
    if (s.gate?.of.test(args.join(" "))) await s.gate.promise;
    if (s.refuse) return { code: 1, stdout: "", stderr: "no" };
    return compact(s.root, args[0] === "remove" ? { subtree: ["B"] } : { id: "B" });
  };
  const a = await app({ button: true, layout, spaces: remoteSpaces, run, hc: () => Promise.resolve({ code: 0, stdout: JSON.stringify({ address: "editor" }), stderr: "" }),
                        focus: () => ({ space: remote ? "vps/s2" : "s1", pane: s.pane, cwd: s.cwd, terminal: `t-${s.pane}` }),
                        panes: () => [{ pane: s.pane, status: "idle", cwd: s.cwd }] });
  const b = {
    ...a, s, layout, writes,
    // Without waiting for a held command.
    settle: async () => { for (let i = 0; i < 8; i++) { apply(layout, a.runs); a.view.model === null ? await a.flush() : a.render(); await new Promise(r => setTimeout(r)); } },
    press: async (...keys) => { for (const k of keys) await a.key(...[k].flat()); await b.settle(); },
    read: async (change = {}) => { Object.assign(s, change); a.refresh(); a.poll(); await b.settle(); },
    // The commands that match OF end when the returned function runs.
    hold: (of = /./) => {
      const gate = s.gate = { of, ...Promise.withResolvers() };
      return async () => { gate.resolve(); s.gate = null; await b.settle(); };
    },
    late: a.hold,
    cursor: (view = a.view) => view["visible-tasks"][view.cursor]?.id,
    foot: () => a.element("org-tree-line")?.operations.find(o => o[0] === "child")[1],
  };
  await b.settle();
  if (open) { await a.command("tree"); await b.settle(); assert.ok(a.element("org-tree-rows"), "control: the list is open"); }
  await f(b);
}
const D = ["d", { shift: true }], held = k => [k, { held: true }];
const removes = b => b.writes.filter(w => w.startsWith("remove --yes"));

test("a held key moves, but changes nothing", () => list(async b => {
  await b.press(D, ["d", { shift: true, held: true }], held("enter"));
  assert.equal(removes(b).length, 0);
  assert.match(b.foot(), /^Remove "B"/, "control: the question is there");
  await b.press("escape", held("l"), held("s"), held("j"));
  assert.deepEqual([b.cursor(), b.writes.length], ["C", 1]);
}));

test("a removal is of the subtree that its impact is of", () => list(async b => {
  const grown = [TASKS[0], { ...TASKS[1], parent: true }, child("X", "B", { depth: 2 }), TASKS[2]];
  let go = b.hold();
  await b.press(D); await b.read({ rows: grown }); await go();
  assert.match(b.foot(), /^jk move/, "it changed before the answer");
  go = b.hold();
  await b.press(D, "k", "j"); await go();
  assert.match(b.foot(), /^jk move/, "the cursor left and came back");
  await b.press(D); await b.read({ rows: [...grown, row("Other")] });
  assert.match(b.foot(), /^Remove "B"/, "another task changes nothing");
  await b.read({ rows: [...TASKS, row("Other")] });
  await b.press("enter");
  assert.equal(removes(b).length, 0, "it changed after the answer");
}));

test("the question of a removal ends when the user cannot see it", () => list(async b => {
  await b.press(D);
  assert.match(b.foot(), /^Remove/, "control");
  block(b.layout).hidden = true; b.tick(); block(b.layout).hidden = false; await b.settle();
  assert.match(b.foot(), /^jk move/, "hidden");
  await b.press(D); await b.read({ error: true }); await b.read({ error: false });
  assert.match(b.foot(), /^jk move/, "a read failed");
}));

test("nothing is removed while an earlier change of the project has not ended", () => list(async b => {
  const go = b.hold(/^status/);
  await b.press("j", "l", "k", D);
  assert.match(b.foot(), /^Remove "B"/, "control");
  await b.press("enter");
  assert.match(b.notes.at(-1).body, /earlier change/);
  await go();
  assert.equal(removes(b).length, 0);
}));

test("a click and a key act on the project that the view shows", () => list(async b => {
  const on = (id, op) => b.element(id).operations.find(o => o[0] === op).at(-1);
  const select = on("details-select", "on_click"), key = on("org-tree", "on_key_down");
  Object.assign(b.s, { root: "/", rows: [row("Z")] });
  b.refresh();
  const draw = b.late(); await new Promise(r => setTimeout(r, 5));
  assert.equal(b.cursor(), "Z", "control: the read has ended");
  select({}, b.cx); key({ key: "s", key_char: "s", modifiers: {} }, b.cx);
  draw(); await b.settle();
  assert.deepEqual(b.writes, []);
  await b.press("s");
  assert.deepEqual(b.writes, ["select --root / -- Z"], "control: and then on the new one");
}));

test("all copies share the queue, and a change outlives the popover that made it", () => list(async b => {
  const go = b.hold();
  await b.press("l");
  await b.command("select"); await b.settle();
  await b.press("l", "h", "e", "s");
  assert.deepEqual([b.writes.length, b.hcCalls.length], [1, 0], "the row is busy in both");
  b.closeOverlay("o1");
  assert.equal(b.copies.length, 2);
  await go();
  assert.deepEqual(b.writes.map(w => w.split(" ")[2]), ["forward", "forward", "back"]);
  await b.click("task-B"); await b.press("e");
  assert.equal(b.hcCalls.length, 1, "control: the row is free");
}));

test("a refused change of a closed popover gives its notification", () => list(async b => {
  await b.command("select"); await b.settle();
  const go = b.hold();
  await b.press("l"); b.closeOverlay("o1"); b.s.refuse = true;
  await go();
  assert.match(b.notes.at(-1).body, /^Cannot change the status of "B"/);
  assert.equal(b.element("task-B").operations.some(o => o[0] === "opacity"), false);
}));

test("a new task keeps its relation, and waits for a read that succeeds", () => list(async b => {
  await b.press("n"); b.input().set_value("new");
  await b.read({ error: true }); await b.press("enter");
  assert.deepEqual(b.writes, []);
  assert.match(b.notes.at(-1).body, /bad/);
  await b.read({ error: false, rows: [TASKS[0], TASKS[2]] }); await b.press("enter");
  assert.deepEqual(b.writes, []);
  assert.match(b.notes.at(-1).body, /no longer in the list/);
  await b.read({ rows: TASKS }); await b.press("k", "enter");
  assert.deepEqual(b.writes, ["create --relative-to B --as sibling --root /a -- new"]);
}));

test("a removal does nothing after a failed read", () => list(async b => {
  await b.press(D); await b.read({ error: true }); await b.press("enter");
  assert.equal(removes(b).length, 0);
}));

test("select opens the popover for a hidden widget, whose changes then run", () => list(async b => {
  await b.command("select"); await b.settle();
  assert.equal(block(b.layout).hidden, true);
  assert.equal(b.cursor(b.popover.state()), "B");
  const go = b.hold();
  await b.press("l", "l"); b.closeOverlay("o1"); await go();
  assert.deepEqual([b.writes.length, b.copies.length], [2, 1]);
  await b.command("select"); await b.settle(); await b.command("select"); await b.settle();
  assert.equal(b.copies.length, 1, "and it closes");
  b.s.error = true; await b.command("select"); await b.settle();
  assert.match(b.notes.at(-1).body, /bad/);
}, { hidden: true, open: false }));

test("a command that opens a widget that never showed keeps it open when its rows are measured", () => list(async b => {
  block(b.layout).size = { px: 64 };
  await b.command("tree");
  apply(b.layout, [b.runs.shift()]);
  const measured = b.element("org-tasks-rows").operations.find(o => o[0] === "on_size_change")[1];
  apply(b.layout, b.runs); measured({ height: 60 }, b.cx); await b.settle();
  assert.ok(b.element("org-tree-rows"));
}, { hidden: true, open: false }));

test("a prompt that following ends leaves the keyboard with the terminal", () => list(async b => {
  await b.press("r"); await b.endTerminal(); await b.press("j");
  Object.assign(b.s, { root: "/b", cwd: "/b", pane: "next" }); b.tick(); await b.settle();
  assert.equal(b.view["new-task"], null, "control: the prompt ended");
  await b.press("j");
  assert.deepEqual(b.typed, ["j", "j"]);
}));

test("a click in the list leaves the keyboard with an open prompt", () => list(async b => {
  await b.press("r"); await b.click("task-C"); await b.settle();
  b.input().set_value("Better"); await b.press("enter");
  assert.deepEqual(b.writes, ["retitle --root /a -- B Better"]);
}));

test("a click in the details gives the list the keyboard, unless it selects text", () => list(async b => {
  const select = text => b.element("body-B").operations.find(o => o[0] === "on_selection_change")[1](text, b.cx);
  await b.endTerminal(); await b.click("details-select"); await b.settle();
  await b.press("j", "k"); assert.deepEqual(b.typed, []);
  await b.endTerminal(); select({ text: "body" }); await b.click("org-tree-details"); await b.press("j");
  assert.deepEqual(b.typed, ["j"], "the text has the keyboard");
  select(null); await b.click("org-tree-details"); await b.press("j");
  assert.deepEqual(b.typed, ["j"]);
}));

test("each command on a task without an id says why it does nothing", () => list(async b => {
  const keys = ["l", "s", "e", "p", "m", "r", "n", "p", D, ["a", { shift: true }]];
  for (const k of keys) await b.press(k);
  assert.deepEqual([b.writes.length, b.hcCalls.length, b.view["new-task"], b.view["move-task"]], [0, 0, null, null]);
  assert.equal(b.notes.filter(n => /this one has none/.test(n.body)).length, keys.length);
}, { rows: [row(null, { key: "0" })] }));

test("a new plan opens in the editor on the project of its task", () => list(async b => {
  const go = b.hold();
  await b.press("p");
  Object.assign(b.s, { root: "/b", cwd: "/b", pane: "next", rows: [row("Z")] }); b.tick(); await b.settle();
  assert.equal(b.view.dir, "/b", "control");
  await go();
  const call = b.hcCalls[0];
  assert.deepEqual(Array.from(call).slice(-5), ["edit", "B", "--plan", "--root", "/a"]);
  assert.equal(call[call.indexOf("--on") + 1], "vps");
}, { remote: true }));
