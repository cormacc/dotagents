// The board by keyboard, with a fake `ot` that keeps the cards: a test changes them, and
// says when a command ends.
import test from "node:test";
import assert from "node:assert/strict";
import { app, apply, block, compact, layoutWith, words } from "./org-tasks-fixtures.mjs";

const STATUSES = ["TODO", "STARTED", "WAITING", "DONE", "CANCELLED"];
const card = (id, status, more = {}) => ({ id, key: id, status, summary: `Card ${id}`, tags: [], plan: false, archivable: status === "DONE", ...more });
const CARDS = [card("a", "TODO"), card("b", "TODO"), card("c", "TODO"), card("w", "WAITING"), card("x", "DONE"), card("y", "DONE"), card("z", "DONE")];

// `f` gets the widget with the view OPEN, and `s`, what `ot` says.
async function board(f, { cards = CARDS, kids = [], open = "board", selected = null, size = { px: 64 } } = {}) {
  const s = { cards, kids, selected, error: false, refuse: false, gate: null }, writes = [], layout = layoutWith(false, size);
  const change = (id, more) => { s.cards = s.cards.map(c => c.id === id ? { ...c, ...more, archivable: (more.status ?? c.status) === "DONE" } : c); };
  const run = async (_dir, _command, args) => {
    if (s.still) await new Promise(() => {});
    if (args[0] === "edit") return compact("/a", { opened: false });
    if (/^(tree|board|compact)$/.test(args[0])) return s.error ? { code: 1, stdout: "", stderr: "bad" } : compact("/a", {
      selectedId: s.selected, selectedCard: s.kids.find(k => k.id === s.selected)?.parentKey ?? s.selected,
      columns: STATUSES.map(status => ({ status, cards: s.cards.filter(c => c.status === status).map(c => ({ ...c, selected: c.id === s.selected })) })),
      rows: s.cards.flatMap(c => [{ ...c, depth: 0, facts: [], parent: s.kids.some(k => k.parentKey === c.key) }, ...s.kids.filter(k => k.parentKey === c.key)]) });
    const words = args.slice(args.lastIndexOf("--") + 1);
    writes.push(args.join(" ").replace(" --root /a --format json", ""));
    if (s.gate) await s.gate.promise;
    if (s.refuse) return { code: 1, stdout: "", stderr: "no" };
    if (args[0] === "status") change(words[0], { status: args[args.indexOf("--new-status") + 1] });
    if (args[0] === "archive") s.cards = s.cards.filter(c => c.id !== args[1]);
    if (args[0] === "create") s.cards = [...s.cards, card("new", "TODO", { summary: words[0] })];
    return compact("/a", { id: "new" });
  };
  const a = await app({ layout, run, focus: () => ({ space: "s1", pane: "p", cwd: "/a", terminal: "t1" }), panes: () => [{ pane: "p", cwd: "/a" }] });
  const b = {
    ...a, s, writes, layout, late: a.hold,
    settle: async () => { for (let i = 0; i < 8; i++) { apply(layout, a.runs); a.render(); await new Promise(r => setTimeout(r)); } },
    press: async (...keys) => { for (const k of keys) await a.key(...[k].flat()); await b.settle(); },
    read: async (change = {}) => { Object.assign(s, change); a.refresh(); await b.settle(); },
    hold: () => { const gate = s.gate = Promise.withResolvers(); return async () => { s.gate = null; gate.resolve(); await b.settle(); }; },
    open: async view => { await a.command(view); await b.settle(); },
    current: () => a.view["visible-tasks"][a.view.cursor]?.id,
    // The card that has the look of the current one, and the keyboard.
    marked: () => (a.render(), a.elements.filter(e => e.operations.some(o => o[0] === "track_focus")).map(e => e.operations.find(o => o[0] === "id")[1])),
    column: status => { const ops = a.render(), at = ops.findIndex(o => o[1] === `cards-${status}`), end = ops.findIndex((o, i) => i > at && o[0] === "id" && o[1].startsWith("column-")); return words(ops.slice(at, end < 0 ? undefined : end)).filter(w => w.startsWith("Card ")).map(w => w.slice(5)); },
    handle: id => a.element(id).operations.find(o => o[0] === "track_scroll")[1],
  };
  await b.settle();
  if (open) await b.open(open);
  await f(b);
}
const shift = k => [k, { shift: true }], held = (k, more) => [k, { held: true, ...more }];

test("the board takes the keyboard for its current card, and gives it back", () => board(async b => {
  assert.deepEqual(b.marked(), ["card-a"]);
  await b.press("j", "l", "right", "h");
  assert.deepEqual([b.marked(), b.typed], [["card-w"], []]);
  await b.press("escape"); await b.press("j");
  assert.deepEqual([JSON.stringify(block(b.layout).size), b.typed], ['{"px":64}', ["j"]]);
}));

test("a held key only moves, and a read that fails leaves only Esc", () => board(async b => {
  await b.press(held("j"), held("L", { shift: true }), held("s"), held("n"));
  assert.deepEqual([b.current(), b.writes, b.view["new-task"]], ["b", [], null]);
  await b.read({ error: true }); await b.press("s", shift("l"));
  assert.deepEqual(b.writes, []);
  await b.read({ error: false });
  assert.equal(b.current(), "b");
}));

const KID = { ...card("kid", "TODO"), key: "kid", parentKey: "b", depth: 1, facts: [] };
test("the list and the board have one cursor", async () => {
  await board(async b => {
    assert.equal(b.current(), "w", "control: the list starts at the selection");
    await b.press("k", "k", "enter", "j");
    assert.equal(b.current(), "kid", "control: a subtask");
    await b.press("b");
    assert.deepEqual([b.view.mode, b.marked()], ["board", ["card-b"]]);
    await b.press("j", "enter");
    assert.deepEqual([b.view.mode, b.current(), b.typed], ["tree", "c", []]);
    assert.equal(b.view["visible-tasks"].length, 8, "what was expanded still is");
  }, { kids: [KID], open: "tree", selected: "w" });
  await board(async b => assert.equal(b.current(), "b", "the board starts at the card of the selection"), { kids: [KID], selected: "kid" });
  await board(async b => {
    await b.open("select"); await b.press("j", "enter", "j", "b");
    assert.deepEqual(b.marked(), ["card-b"], "that of the popover, in a widget that has none");
    await b.press("j", "j"); await b.open("select"); await b.press("j"); b.s.still = true; await b.press("b");
    assert.deepEqual(b.marked(), ["card-b"], "and in an open board, before a read");
  }, { kids: [KID], open: null });
  await board(async b => {
    b.element("body-a").operations.find(o => o[0] === "on_selection_change")[1]({ text: "body" }, b.cx);
    await b.open("board"); await b.blur(); await b.click("card-b"); await b.settle(); await b.press("k");
    assert.deepEqual([b.current(), b.typed], ["a", []], "a text that was selected in the list keeps no keyboard");
  }, { cards: [card("a", "TODO", { markdown: "body" }), card("b", "TODO")], open: "tree" });
});

test("a read keeps the current card, and goes to the next one, the one before or the first", () => board(async b => {
  await b.press("j");
  const without = (...ids) => b.s.cards.filter(c => !ids.includes(c.id));
  await b.read({ cards: CARDS.map(c => c.id === "b" ? card("b", "DONE") : c).reverse() });
  assert.deepEqual([b.current(), b.column("DONE")], ["b", ["z", "y", "x", "b"]], "in another column");
  await b.press("k"); await b.read({ cards: without("x") });
  assert.equal(b.current(), "b", "the next");
  await b.read({ cards: without("b") });
  assert.equal(b.current(), "y", "the one before");
  await b.read({ cards: without("y", "z") });
  assert.equal(b.current(), "c", "the first of the board");
}));

test("two quick steps count from where the first one puts the card", () => board(async b => {
  const go = b.hold(), draw = b.late();
  await b.key("l", { shift: true }); await b.key("l", { shift: true }); draw(); await b.settle();
  assert.deepEqual([b.writes, b.column("WAITING")], [["status --new-status STARTED -- a"], ["a", "w"]]);
  await b.press(["right", { shift: true }]);
  assert.deepEqual(b.column("WAITING"), ["a", "w"], "a step of the priority after them leaves it there");
  await go();
  assert.deepEqual([b.writes[1], b.current()], ["status --new-status WAITING -- a", "a"]);
}));

test("an archived card gives its place at once, by key and by mouse, and the next one waits", () => board(async b => {
  await b.press("l", "l", "j");
  let go = b.hold();
  await b.press(shift("a"), shift("a"));
  assert.deepEqual([b.current(), b.column("DONE"), b.writes], ["z", ["x", "z"], ["archive y"]]);
  await go(); b.wait(500);
  await b.press(shift("a"));
  assert.equal(b.current(), "x", "at the end of the column");
  go = b.hold();
  await b.event("card-x", "on_hover", true); await b.click("archive-x"); await b.settle();
  assert.equal(b.current(), "a", "the column is empty");
  await go();
  assert.deepEqual(b.writes, ["archive y", "archive z", "archive x"]);
}));

test("a refused archive gives the card back the cursor, unless the user has moved", () => board(async b => {
  const refused = async (...moves) => {
    const go = b.hold();
    await b.press(shift("a")); await b.read(); await b.press(...moves); await go(); b.wait(500);
    return b.current();
  };
  b.s.refuse = true; await b.press("l", "l", "j");
  assert.deepEqual([await refused(), b.column("DONE"), b.notes.length], ["y", ["x", "y", "z"], 1]);
  assert.equal(await refused("k", "j"), "z");
  // The user can also move with the popover.
  await b.press("k"); const go = b.hold();
  await b.press(shift("a")); b.wait(500);
  await b.open("select"); await b.press("k", "k", "k", "k", "k", "k", "b"); const at = b.current(); await go();
  assert.deepEqual([b.view.mode, b.current()], ["board", at]);
  assert.notEqual(at, "y", "control");
}));

test("the board scrolls to the current card when it changes or moves, but not back after the user", () => board(async b => {
  const [across, todo, waiting, done] = ["org-kanban-columns", "cards-TODO", "cards-WAITING", "cards-DONE"].map(b.handle);
  const asked = handle => b.shown.filter(([h]) => h === handle).map(s => s[1]);
  assert.deepEqual([asked(across).at(-1), asked(todo).at(-1)], [0, 0], "it opens there");
  await b.press("j", "l");
  assert.deepEqual([asked(across).at(-1), asked(todo).at(-1), asked(waiting).at(-1)], [2, 1, 0]);
  const go = b.hold(); await b.press(shift("l"));
  assert.deepEqual([asked(across).at(-1), asked(done).at(-1)], [3, 0], "the board draws it first");
  b.s.cards = [...CARDS.filter(c => c.id !== "w"), card("w", "TODO")]; await go();
  assert.equal(asked(done).at(-1), 3, "and `ot` puts it last");
  const before = b.shown.length;
  todo.y += 50; await b.read(); await b.read({ cards: b.s.cards.toReversed() });
  await b.read({ error: true }); await b.read({ error: false });
  assert.equal(b.shown.length, before);
  await b.press("j");
  assert.equal(asked(done).at(-1), 1);
}));

test("a click makes a card the current one, a drag does not, and both give the board the keyboard", () => board(async b => {
  await b.blur(); await b.click("card-x"); await b.settle();
  assert.deepEqual(b.marked(), ["card-x"]);
  await b.press("j"); assert.equal(b.current(), "y");
  await b.blur(); await b.event("org-kanban", "on_size_change", { width: 1000, height: 600 });
  await b.click("card-a", { to: 50 }); await b.settle();
  assert.deepEqual([b.current(), b.writes], ["y", []], "a drag that ends on its own card");
  await b.press("j"); assert.equal(b.current(), "z");
  await b.blur(); await b.click("card-a", { to: 50, outside: true }); await b.settle();
  await b.press("k", "j"); assert.deepEqual([b.current(), b.typed], ["z", []], "a drag that ends outside the board");
  await b.blur(); await b.event("card-a", "on_hover", true); await b.click("select-a"); await b.settle();
  await b.press("k"); assert.deepEqual([b.current(), b.typed], ["y", []]);
}));

test("a step by key waits for a drag of the same card", () => board(async b => {
  const go = b.hold();
  await b.event("org-kanban", "on_size_change", { width: 1000, height: 600 });
  await b.click("card-a", { to: 250, outside: true }); await b.settle(); await b.press(shift("l"));
  assert.deepEqual(b.column("WAITING"), ["a", "w"]);
  await go();
  assert.deepEqual(b.writes, ["status a STARTED", "status --new-status WAITING -- a"]);
}));

test("a prompt on the board keeps its card, and a new task is the current card", () => board(async b => {
  await b.press("j", "r");
  assert.equal(b.input().value(), "Card b");
  await b.click("card-x"); await b.settle();
  b.input().set_value("Better");
  await b.press("j", "enter");
  assert.deepEqual(b.writes, ["retitle -- b Better"]);
  await b.press("n"); b.input().set_value("Next"); await b.press("enter");
  assert.deepEqual([b.writes.at(-1), b.current()], ["create --relative-to x --as sibling -- Next", "new"]);
  await b.press("n", "escape", "j");
  assert.deepEqual([b.view.mode, b.view["new-task"], b.typed], ["board", null, []]);
}));

test("the board has the keyboard after the editor of a new plan, and no key acts under it", () => board(async b => {
  await b.press("p"); await b.settle();
  assert.deepEqual([b.writes, Array.from(b.hcCalls[0]).slice(-5)], [["record create -- a"], ["edit", "a", "--plan", "--root", "/a"]]);
  b.element("org-kanban").operations.find(o => o[0] === "on_key_down")[1]({ key: "j", key_char: "j", modifiers: {} }, b.cx); await b.settle();
  assert.equal(b.current(), "a");
  await b.endTerminal(); await b.settle(); await b.press("j");
  assert.deepEqual([b.current(), b.typed], ["b", []]);
}));

test("a card that ot cannot name says so, and the keys still leave it", () => board(async b => {
  await b.press(shift("l"), "s", "e", "j");
  assert.deepEqual([b.writes, b.notes.filter(n => /this one has none/.test(n.body)).length, b.marked()], [[], 3, ["card-0"]]);
}, { cards: [card(null, "TODO", { key: "at 0", summary: "Card at 0" }), card("0", "TODO")] }));

test("a board without cards takes the first task", () => board(async b => {
  await b.press("j", "l", shift("l"), "s", "n"); b.input().set_value("First"); await b.press("enter");
  assert.deepEqual([b.writes, b.marked()], [["create -- First"], ["card-new"]]);
  await b.read({ cards: [] }); await b.read({ cards: CARDS, selected: "w" });
  assert.equal(b.current(), "w", "it starts at the selection when it gets its cards");
}, { cards: [] }));
