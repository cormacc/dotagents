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
async function list(f, { hidden = false, remote = false, rows = TASKS, open = true, button = true } = {}) {
  const layout = layoutWith(hidden), writes = [];
  const s = { rows, root: "/a", cwd: "/a", pane: "p", error: false, refuse: false, gate: null };
  const run = async (_dir, command, args) => {
    if (command === "sh") args = args.slice(3);
    if (/^(tree|board|compact)$/.test(args[0])) {
      const read = s.error ? { code: 1, stdout: "", stderr: "bad" } : compact(s.root, { rows: s.rows, ...(s.memory === false ? { memory: false } : {}), selectedId: s.selected ?? (s.rows.some(r => r.id === "B") ? "B" : null) });
      if (s.gate?.of.test(args[0])) await s.gate.promise;
      return read;
    }
    if (args[0] === "edit") return compact(s.root, { opened: false });
    writes.push(args.join(" ").replace(" --format json", ""));
    if (s.gate?.of.test(args.join(" "))) await s.gate.promise;
    if (s.refuse) return { code: 1, stdout: "", stderr: "no" };
    return compact(s.root, args[0] === "remove" ? { subtree: ["B"] } : args[0] === "move" ? { task: { id: args.at(-1) } } : { id: "B" });
  };
  const a = await app({ button, layout, spaces: remoteSpaces, run, hc: () => Promise.resolve({ code: 0, stdout: JSON.stringify({ address: "editor" }), stderr: "" }),
                        focus: () => ({ space: remote ? "vps/s2" : "s1", pane: s.pane, cwd: s.cwd, terminal: `t-${s.pane}` }),
                        panes: () => [{ pane: s.pane, status: "idle", cwd: s.cwd }] });
  const b = {
    ...a, s, layout, writes,
    // Without waiting for a held command.
    settle: async () => { for (let i = 0; i < 8; i++) { apply(layout, a.runs); a.view.model === null ? await a.flush() : a.render(); await new Promise(r => setTimeout(r)); } },
    press: async (...keys) => { for (const k of keys) await a.key(...[k].flat()); await b.settle(); },
    read: async (change = {}) => { Object.assign(s, change); a.refresh(); a.poll(); await b.settle(); },
    // The commands that match OF, all changes at first, end when the returned function runs.
    hold: (of = /^(?!tree|board|compact)/) => {
      const gate = s.gate = { of, ...Promise.withResolvers() };
      return async () => { gate.resolve(); s.gate = null; await b.settle(); };
    },
    late: a.hold,
    cursor: (view = a.view) => view["visible-tasks"][view.cursor]?.id,
    foot: () => a.element("org-tree-line")?.operations.find(o => o[0] === "child")[1],
    // What the frame that shows would do with an event, also after a read.
    drawn: (id, op) => { const f = a.element(id).operations.find(o => o[0] === op).at(-1); return e => f(e, a.cx); },
    // Another terminal, or another folder in the same one.
    go: async (cwd, pane = s.pane) => { Object.assign(s, { cwd, pane }); a.tick(); a.tick(); await b.settle(); },
  };
  await b.settle();
  b.handle = id => a.element(id).operations.find(o => o[0] === "track_scroll")[1];
  if (open) { await a.command("tree"); await b.settle(); assert.ok(a.element("org-tree"), "control: the list is open"); }
  await f(b);
}
const D = ["d", { shift: true }], held = k => [k, { held: true }], down = k => [k, { up: false }];
const typed = (key, more = {}) => ({ key, key_char: key.length === 1 ? key : undefined, modifiers: {}, ...more });
const removes = b => b.writes.filter(w => w.startsWith("remove --yes"));

test("a held key moves, but changes nothing", () => list(async b => {
  await b.press(D, ["d", { shift: true, held: true }], held("enter"));
  assert.equal(removes(b).length, 0);
  assert.match(b.foot(), /^Remove "B"/, "control: the question is there");
  await b.press("escape", held("l"), held("s"), held("j"));
  assert.deepEqual([b.cursor(), b.writes.length], ["C", 1]);
}));

test("on X11 a press without a release is a held key, for a second", () => list(async b => {
  await b.press(down("s"), down("s"), down("j"), down("j"));
  assert.deepEqual([b.writes.length, b.cursor()], [1, "C"]);
  await b.press("b", down("b")); assert.equal(b.view.mode, "tree", "control: two presses");
  await b.press(down("b")); assert.equal(b.view.mode, "tree", "a repeat, in the view that came");
  b.wait(1000);
  const editors = () => b.hcCalls.length;
  await b.press("k", "j", down("e")); assert.equal(editors(), 1);
  // The release went to the editor.
  await b.endTerminal(); await b.settle(); b.wait(1000); await b.press("e");
  assert.equal(editors(), 2);
}));

test("a removal is of the subtree that its impact is of", () => list(async b => {
  const grown = [TASKS[0], { ...TASKS[1], parent: true }, child("X", "B", { depth: 2 }), TASKS[2]];
  let go = b.hold();
  await b.press(D); await b.read({ rows: grown }); await go();
  assert.match(b.foot(), /^jk move/, "it changed before the answer");
  go = b.hold();
  await b.press(D, "k", "j"); await go();
  assert.match(b.foot(), /^jk move/, "the cursor left and came back");
  await b.press(D); await b.read({ rows: TASKS });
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
}, { button: false }));

test("a reload that changes any task ends the question of a removal", () => list(async b => {
  // `ot` also prunes blockers that name no whole id, which the facts show as text.
  for (const more of [{ facts: [{ label: "Blocked by", text: "task:B" }] }, { summary: "C 2" }]) {
    await b.press(D); await b.read();
    assert.match(b.foot(), /^Remove "B"/, "control: a read without a change");
    await b.read({ rows: [...TASKS.slice(0, 2), { ...TASKS[2], ...more }] }); await b.press("enter");
    assert.deepEqual([/^jk move/.test(b.foot()), removes(b).length], [true, 0]);
    await b.press("enter"); await b.read({ rows: TASKS });
  }
}));

test("a project that has lost its tasks asks nothing", () => list(async b => {
  await b.press("r"); await b.read({ memory: false, rows: [] });
  assert.equal(b.view["new-task"], null);
  b.s.root = "/b"; await b.go("/b", "next");
  assert.equal(b.view.dir, "/b", "the widget follows again");
}));

test("a removal is previewed after the unfinished commands of the project", () => list(async b => {
  const go = b.hold(/^status/);
  await b.press("j", "l", "k", "l", D);
  assert.deepEqual(b.writes.map(w => w.split(" ")[0]), ["status"]);
  assert.match(b.foot(), /^jk move/);
  await go();
  assert.deepEqual(b.writes.map(w => w.split(" ")[0]), ["status", "status", "remove"]);
  assert.match(b.foot(), /^Remove "B"/);
  await b.press("enter");
  assert.equal(removes(b).length, 1);
}));

test("a new command, the popover and a hide end the question of a removal", () => list(async b => {
  await b.press(D); await b.command("select"); await b.settle();
  assert.match(b.foot(), /^jk move/, "the popover");
  const popover = () => b.popover.element("org-tree-line").operations.find(o => o[0] === "child")[1];
  await b.press(D);
  assert.match(popover(), /^Remove "B"/, "control");
  await b.click("task-C"); await b.click("details-select"); await b.settle();
  assert.match(b.writes.at(-1), /^select/, "control: the widget gave a command");
  assert.match(popover(), /^jk move/, "a command of another copy");
  b.closeOverlay("o1"); await b.settle();
  await b.click("task-B"); await b.press(D);
  assert.match(b.foot(), /^Remove "B"/, "control");
  block(b.layout).hidden = true; b.frame(); block(b.layout).hidden = false; await b.settle();
  assert.match(b.foot(), /^jk move/, "less than a second");
}));

test("a key confirms only the question that shows", () => list(async b => {
  let go = b.hold();
  await b.press(D, D);
  await go();
  assert.deepEqual([/^Remove "B"/.test(b.foot()), removes(b).length], [true, 0], "two quick ones");
  await b.press("escape");
  for (const key of ["enter", "D"]) {
    go = b.hold();
    await b.press(D);
    const press = b.drawn("org-tree", "on_key_down"), draw = b.late();
    await go();
    assert.ok(b.view["remove-confirmation"]["task-id"], "control: the answer has come");
    press(typed(key)); draw(); await b.settle();
    assert.equal(removes(b).length, 0, key);
    if (b.view["remove-confirmation"]) await b.press("escape");
  }
  await b.press(D);
  const press = b.drawn("org-tree", "on_key_down");
  await b.press("escape", D);
  assert.ok(b.view["remove-confirmation"]["task-id"], "control: a second question has its answer");
  press(typed("enter")); await b.settle();
  assert.equal(removes(b).length, 0, "the key was for the first question");
  await b.press("escape");
  await b.press(D, D);
  assert.equal(removes(b).length, 1, "control: the second one confirms what shows");
}));

test("a click and a key act on the project that the view shows", () => list(async b => {
  for (const [root, id, op, event] of [["/", "details-select", "on_click", {}], ["/b", "org-tree", "on_key_down", typed("s")]]) {
    const act = b.drawn(id, op);
    b.s.root = root; b.refresh();
    const draw = b.late(); await new Promise(r => setTimeout(r, 5));
    assert.deepEqual([b.view.model.root, b.cursor()], [root, "B"], "control: another project with the same ids");
    act(event); draw(); await b.settle();
    assert.deepEqual(b.writes, []);
  }
  b.release("s"); b.wait(500); await b.press("s");
  assert.deepEqual(b.writes, ["select --clear --root /b --"], "control: and then on the new one");
}));

test("a key does not act on a task that a read has put under the cursor", () => list(async b => {
  for (const rows of [[row("Z", { archivable: true })], [row("Y", { archivable: true })]]) {
    const press = b.drawn("org-tree", "on_key_down");
    b.s.rows = rows; b.refresh();
    const draw = b.late(); await new Promise(r => setTimeout(r, 5));
    assert.equal(b.cursor(), rows[0].id, "control: the read has ended");
    press(typed("A")); draw(); await b.settle();
    b.wait(490); await b.press("n");
    assert.deepEqual([b.writes, b.view["new-task"]], [[], null], "nor for half a second");
  }
  b.wait(10); await b.press(["a", { shift: true }]);
  assert.deepEqual(b.writes, ["archive Y --root /a"], "control");
}, { rows: [] }));

test("Deselect clears only the selection that shows, and only when no other one waits", () => list(async b => {
  const act = b.drawn("details-select", "on_click");
  b.s.rows = TASKS.map(r => r.id === "C" ? { ...r, id: "B2", key: "B2" } : r); b.s.selected = "B2"; b.refresh();
  const draw = b.late(); await new Promise(r => setTimeout(r, 5));
  act({}); draw(); await b.settle();
  assert.deepEqual(b.writes, [], "Deselect does not select");
  await b.read({ rows: TASKS, selected: "B" });
  const go = b.hold();
  await b.press("j", "s", "k", "s"); await go();
  assert.deepEqual(b.writes, ["select --root /a -- C"]);
  await b.press("s");
  assert.equal(b.writes.at(-1), "select --clear --root /a --", "control");
}));

test("all copies share the queue, and a change outlives the popover that made it", () => list(async b => {
  const go = b.hold();
  await b.press("l");
  await b.command("select"); await b.settle();
  await b.press("l", "h", "e", "s");
  assert.deepEqual([b.writes.length, b.hcCalls.length], [1, 0], "the row is busy in both");
  await b.press("j", "l", "k");
  b.closeOverlay("o1");
  assert.equal(b.copies.length, 2);
  await go();
  assert.deepEqual(b.writes.map(w => w.split(" ")[2]), ["forward", "forward", "back", "forward"]);
  await b.click("task-B"); await b.press("e");
  assert.equal(b.hcCalls.length, 1, "control: the row is free");
}));

test("a popover leaves its commands to a copy that lasts", () => list(async b => {
  await b.command("select"); await b.settle();
  const draw = b.late();
  await b.key("l");
  const started = copy => { copy.instance.dispatch(b.cx, [["writes/run"]]); return Array.from(b.view.queue, q => q.runner ?? null); };
  assert.deepEqual(started(b.copies[2]), [null]);
  assert.deepEqual(started(b.copies[0]), [b.copies[0].instance.copy], "control");
  draw(); await b.settle();
}));

test("only the copy that asked for a plan opens its editor", () => list(async b => {
  await b.command("select"); await b.settle(); await b.press("p");
  assert.deepEqual([b.writes, b.hcCalls.length], [["record create --root /a -- B"], 1]);
}));

test("the end of the copy that runs a command does not stop the queue", () => list(async b => {
  const go = b.hold();
  await b.press("l", "l");
  const { runner } = b.view.queue[0];
  b.closeCopy(b.copies.find(c => c.instance.copy === runner)); await go();
  assert.match(b.notes.at(-1).body, /its widget closed before the end/);
  const left = b.copies.find(c => c.props.part === "button").instance.state;
  assert.deepEqual([b.writes.length, left.queue.length], [2, 0]);
}));

test("each command of a copy that ends is accounted for once", () => list(async b => {
  const go = b.hold();
  await b.press("l", "l"); b.s.root = "/b"; await b.go("/b", "next"); b.wait(500); await b.press("j", "l", "l");
  const { runner } = b.view.queue[0];
  b.closeCopy(b.copies.find(c => c.instance.copy === runner)); await go();
  const left = b.copies.find(c => c.props.part === "button").instance.state;
  assert.deepEqual([left.queue.length, left.ended, Object.values(left.writes).map(w => w.left)], [0, 4, [0, 0]]);
  assert.equal(b.notes.length, 2, "one for each command that was lost");
}));

test("a change that another copy runs uses the ot of the copy that made it", () => list(async b => {
  await b.command("select"); await b.settle();
  block(b.layout).hidden = true;
  await b.press("l");
  assert.equal(b.writes.length, 1, "control: the button runs it");
  assert.equal(b.execCalls.find(c => c[1][0] === "status")[0], "/home/fixture/.agents/skills/org-tasks/scripts/ot");
}, { button: { ot: "/button/ot" } }));

test("a popover whose first read is older than the end of a change reads again", () => list(async b => {
  const go = b.hold(/^status/);
  await b.press("l");
  const read = b.hold(/^tree/);
  await b.command("select");
  b.s.gate = null; await go(); await read();
  assert.ok(b.popover.element("task-B"), "control");
  assert.equal(b.popover.element("task-B").operations.some(o => o[0] === "opacity"), false);
  await b.press("e");
  assert.equal(b.hcCalls.length, 1);
}));

test("the shared state does not grow with each task that changes", () => list(async b => {
  const steps = Array.from({ length: 130 }, () => ["l", "j"]).flat();
  await b.press(...steps); for (let i = 0; i < 200 && b.view.queue.length; i++) await b.settle();
  assert.deepEqual([b.writes.length, b.view.queue.length], [130, 0], "control");
  assert.ok(Object.keys(b.view.writes).length <= 101);
}, { rows: Array.from({ length: 130 }, (_, i) => row(`T${i}`)) }));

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

test("select for a hidden widget opens the project of its pin", () => list(async b => {
  for (const [pinned, root] of [[true, "/a"], [false, "/b"]]) {
    block(b.layout).hidden = false; await b.settle(); await b.command("pin"); await b.settle();
    assert.equal(Boolean(b.view.pin), pinned, "control");
    block(b.layout).hidden = true; b.tick(); await b.settle();
    b.s.cwd = "/b"; b.s.pane = "next"; b.s.root = root;
    const before = b.execCalls.length;
    await b.command("select"); await b.settle();
    assert.equal(b.execCalls[before][2].cwd, root);
    assert.equal(b.copies.at(-1).props.root, root);
    await b.command("select"); await b.settle();
    Object.assign(b.s, { cwd: "/a", pane: "p", root: "/a" });
  }
}));

test("only the last select of a hidden widget opens the popover", () => list(async b => {
  let go = b.hold(/^compact/);
  await b.command("select");
  const first = go; b.s.root = "/b"; go = b.hold(/^compact/);
  await b.command("select"); await go();
  assert.equal(b.copies.at(-1).props.root, "/b", "control");
  await b.command("select"); await b.settle(); await first();
  assert.equal(b.copies.length, 1);
}, { hidden: true, open: false }));

test("a command that opens a widget that never showed keeps it open when its rows are measured", () => list(async b => {
  block(b.layout).size = { px: 64 };
  await b.command("tree");
  apply(b.layout, [b.runs.shift()]);
  const measured = b.element("org-tasks-rows").operations.find(o => o[0] === "on_size_change")[1];
  apply(b.layout, b.runs); measured({ height: 60 }, b.cx); await b.settle();
  assert.ok(b.element("org-tree-rows"));
  await b.press("j");
  assert.deepEqual([b.typed, b.cursor()], [[], "C"], "it has the keyboard");
}, { hidden: true, open: false }));

test("the widget does not follow the focus while the foot row asks something", () => list(async b => {
  for (const [open, asked] of [["r", "new-task"], ["m", "move-task"], [D, "remove-confirmation"]]) {
    await b.press(open);
    await b.go("/a/sub");
    assert.ok(b.view[asked], `${asked}: a folder of the project`);
    b.s.root = "/b"; await b.go("/b", "next");
    assert.deepEqual([Boolean(b.view[asked]), b.view.dir], [true, "/a"], `${asked}: another project`);
    b.s.root = "/a"; await b.command("pin"); await b.settle(); await b.command("pin"); await b.settle();
    assert.deepEqual([Boolean(b.view[asked]), b.view.dir, b.view.pin], [true, "/a", null], `${asked}: a pin`);
    await b.press("escape");
    b.s.root = "/b"; b.tick(); await b.settle();
    assert.equal(b.view.dir, "/b", "and then it follows");
    b.s.root = "/a"; await b.go("/a", "p");
    await b.click("task-B"); await b.settle(); b.wait(500);
  }
}));

test("the board ends a prompt and a move", () => list(async b => {
  for (const open of ["r", "m"]) {
    await b.press(open); await b.command("board"); await b.settle(); await b.command("tree"); await b.settle();
    assert.deepEqual([b.view.mode, b.view["new-task"], b.view["move-task"]], ["tree", null, null]);
  }
}));

test("another project behind the same folder ends a prompt, and takes no keyboard", () => list(async b => {
  await b.press("r"); await b.blur();
  await b.read({ root: "/a/b" });
  assert.equal(b.view["new-task"], null);
  await b.press("j");
  assert.deepEqual(b.typed, ["j"]);
}));

test("Pop out opens the project that the widget shows", () => list(async b => {
  await b.press("r"); b.s.root = "/b"; await b.go("/b", "next");
  b.s.root = "/a"; await b.click("org-tasks-pop-out"); await b.settle();
  assert.equal(b.copies.at(-1).props.root, "/a");
}));

test("a click in the list leaves the keyboard with an open prompt", () => list(async b => {
  await b.press("r");
  // The cursor's row tracks the focus of the list.
  for (const id of ["task-B", "task-C", "task-B", "body-B"]) {
    await b.click(id); await b.settle();
    b.input().set_value("Better");
  }
  await b.press("enter");
  assert.deepEqual(b.writes, ["retitle --root /a -- B Better"]);
}));

test("an open prompt has the keyboard after the editor", () => list(async b => {
  await b.press("r"); await b.click("details-edit"); await b.settle();
  assert.equal(b.hcCalls.length, 1, "control");
  await b.endTerminal(); await b.settle();
  b.input().set_value("Better"); await b.press("enter");
  assert.deepEqual(b.writes, ["retitle --root /a -- B Better"]);
}));

test("a palette over the editor is not its end", () => list(async b => {
  await b.press("e"); await b.blur(); await b.read({ rows: [...TASKS, row("Z")] }); await b.press("j");
  assert.deepEqual([b.typed, b.cursor()], [["j"], "B"]);
  b.drawn("org-tree", "on_key_down")(typed("j")); await b.settle();
  assert.equal(b.cursor(), "B", "a key that reaches the list under the editor");
  const reads = b.execCalls.length;
  await b.endTerminal(); await b.settle(); await b.press("j");
  assert.deepEqual([b.typed, b.cursor()], [["j"], "C"]);
  assert.ok(b.execCalls.length > reads);
}));

test("a read scrolls to the cursor only when it was in view", () => list(async b => {
  const rows = b.handle("org-tree-rows"), asked = () => b.shown.filter(([h]) => h === rows).length;
  b.render(); rows.y = 100; const before = asked();
  await b.read(); await b.read({ rows: [row("Zero"), ...TASKS] });
  assert.deepEqual([asked(), b.cursor()], [before, "B"], "the user has scrolled away");
  rows.y = 0; await b.read({ rows: [row("One"), row("Zero"), ...TASKS] });
  assert.equal(b.shown.filter(([h]) => h === rows).at(-1)[1], 3);
  rows.y = 100; await b.press("escape"); await b.command("tree"); await b.settle();
  assert.ok(asked() > before + 1, "a list that opens");
}));

test("the details of another project with the same ids start at their top", () => list(async b => {
  await b.press(["d", { control: true }]);
  assert.ok(b.view["details-scroll"] > 0, "control");
  await b.read({ root: "/b" });
  assert.deepEqual([b.cursor(), b.view["details-scroll"]], ["B", 0]);
}));

test("a click in the details gives the list the keyboard, unless it selects text", () => list(async b => {
  const select = text => b.element("body-B").operations.find(o => o[0] === "on_selection_change")[1](text, b.cx);
  await b.blur(); await b.click("details-select"); await b.settle();
  await b.press("j", "k"); assert.deepEqual(b.typed, []);
  await b.blur(); select({ text: "body" }); await b.click("org-tree-details"); await b.press("j");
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

test("a new plan opens no editor when the user has left the list", () => list(async b => {
  for (const leave of [async () => { block(b.layout).hidden = true; b.tick(); }, () => b.press("escape")]) {
    const go = b.hold();
    await b.press("p"); await leave(); await go();
    block(b.layout).hidden = false; await b.settle();
    if (b.view.mode !== "tree") { await b.command("tree"); await b.settle(); }
    b.tick(); await b.settle();
  }
  assert.deepEqual([b.writes.length, b.hcCalls.length], [2, 0]);
}));

test("a moved task takes the cursor only in its own project", () => list(async b => {
  await b.press("j", "m", "k");
  const go = b.hold();
  await b.press("a");
  b.s.root = "/b"; await b.go("/b", "next");
  assert.deepEqual([b.view.dir, b.cursor()], ["/b", "B"], "control");
  await go(); await b.read();
  assert.equal(b.cursor(), "B");
}));
