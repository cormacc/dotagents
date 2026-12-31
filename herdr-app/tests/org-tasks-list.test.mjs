// The task list, in the popover and in the expanded widget. The rows come from the
// real `ot tree`, and most writes go through the real `ot` too, so these tests pin
// the ot/mod contract.
import test from "node:test";
import assert from "node:assert/strict";
import { mkdirSync, mkdtempSync, readFileSync, rmSync, writeFileSync } from "node:fs";
import { join, resolve } from "node:path";
import { app, colourOf, heading, ids, otRun, remoteSpaces, words } from "./org-tasks-fixtures.mjs";

const [PARENT, CHILD, DEEP, OTHER] = ids;
const CLOSED = "66666666-6666-4666-8666-666666666666", SECOND = "77777777-7777-4777-8777-777777777777";
const TASKS = "#+LINK: jira https://jira.test/browse/%s\n* Improvements\n"
  + heading(2, "STARTED", "Parent", PARENT) + heading(3, "TODO", "Child", CHILD) + heading(4, "TODO", "Deep", DEEP) + heading(3, "TODO", "Second", SECOND)
  + heading(2, "TODO", "Other", OTHER).replace(":END:", ":LINKED_ISSUES: [[jira:AB-1]]\n:END:") + `See [[task:${DEEP}][deep]].\n`
  + heading(2, "DONE", "Closed", CLOSED);
const read = command => ["compact", "board", "tree", "edit"].includes(command);

// Run `f` with a widget on a scratch project, on `machine` or this computer.
async function start(f, { selected = "", machine = null, hidden = false, tasks = TASKS, focus = null, ...opts } = {}) {
  const dir = mkdtempSync(resolve(".tmp/org-tasks-list-"));
  if (tasks) writeFileSync(join(dir, "TASKS.org"), tasks);
  writeFileSync(join(dir, "TASKS.local.org"), `#+SELECTED: ${selected}\n`);
  try {
    const block = { id: "org-tasks", hidden, size: { px: 64 } };
    const layout = { id: "root", children: [{ id: "work-split", children: [{ id: "work-body" }, block] }] };
    const terminal = { space: machine ? `${machine}/s2` : "s1", pane: "p1", terminal: "t1", cwd: dir };
    const a = await app({ layout, button: true, spaces: remoteSpaces, focus: () => focus?.() ?? terminal,
                          panes: () => [{ pane: "p1", status: "idle", cwd: dir }], ...opts });
    const b = {
      ...a, dir, block,
      settle: async () => {
        for (let i = 0; i < 6; i++) {
          await a.settle();
          for (const [name, size] of a.runs.splice(0)) if (name === "layout.resize") block.size = size.weight === undefined ? { px: size.px } : { weight: size.weight };
          a.render();
        }
      },
      flushQueue: async () => { for (let i = 0; i < 9; i++) await a.flush(); },
      edit: async text => { writeFileSync(join(dir, "TASKS.org"), text); a.refresh(); await b.settle(); },
      press: async (name, copy = a) => { await copy.key(name); await b.settle(); },
      // Show the popover and return its copy.
      popped: async () => { await a.command("select"); await b.settle(); assert.ok(a.popover(), "the popover is open"); return a.popover(); },
      inline: async () => { await a.command("tree"); await b.settle(); return a; },
      calls: (skip = read) => a.execCalls.map(c => c[0] === "sh" ? c[1].slice(3) : c[1]).filter(c => !skip(c[0])).map(c => c.join(" ").replace(` --root ${dir}`, "").replace(" --format json", "")),
      file: () => readFileSync(join(dir, "TASKS.org"), "utf8"),
    };
    await b.settle();
    await f(b);
  } finally { rmSync(dir, { recursive: true, force: true }); }
}

const tasks = ["Parent", "Child", "Deep", "Second", "Other", "Closed", "New", "Other 2"];
// The titles of the rows drawn, with the cursor's one in brackets.
const rows = copy => {
  copy.render();
  return copy.elements.filter(e => e.operations.some(o => o[0] === "id" && String(o[1]).startsWith("task-"))).map(row => {
    const at = copy.elements.indexOf(row), next = copy.elements.findIndex((e, i) => i > at && e.operations.some(o => o[0] === "id" && String(o[1]).startsWith("task-")));
    const title = words(copy.elements.slice(at, next < 0 ? undefined : next).flatMap(e => e.operations)).find(w => tasks.includes(w));
    return row.operations.some(o => o[0] === "bg" && o[1] === "#dddddd") ? `[${title}]` : title;
  });
};
const foot = copy => words(copy.element("org-tasks-foot") && copy.elements.slice(copy.elements.findIndex(e => e.operations.some(o => o[1] === "org-tasks-foot"))).flatMap(e => e.operations)).join(" ");
const shows = (copy, id) => copy.render().some(o => o[0] === "id" && o[1] === id);

test("select opens one popover on the widget's project, with the keyboard, and closes it", () => start(async b => {
  const p = await b.popped();
  assert.equal(b.overlays.length, 1);
  const { kind, modal, width, height, layout: { content } } = b.overlays[0];
  assert.deepEqual([kind, modal, width, height, content.mod, content.props.root, content.props.machine], ["dialog", true, 0.8, 0.8, "org-tasks", b.dir, null]);
  assert.deepEqual(b.calls(() => false), ["compact", "tree"]);
  assert.deepEqual(rows(p), ["[Parent]", "Other", "Closed"]);
  await b.press("j", p);
  assert.deepEqual(rows(p), ["Parent", "[Other]", "Closed"], "it has the keyboard");
  assert.equal(b.block.size.weight, undefined, "the widget stays compact");
  await b.command("select"); await b.settle();
  assert.ok(!b.popover());
  assert.equal(b.overlays.length, 1);
}));

test("each way to close the popover leaves the next select to open one", () => start(async b => {
  for (const shut of [p => p.key("escape"), p => p.key("escape"), p => p.click("org-tasks-close"), p => b.close(p.props.overlay), () => b.command("board")]) {
    await shut(await b.popped());
    await b.settle();
    assert.ok(!b.popover(), String(shut));
    assert.equal(Boolean(b.typing()), b.view.mode === "board", "only the board takes the keyboard");
  }
  assert.equal(b.view.mode, "board", "a view of the widget replaces the popover");
}));

test("two quick presses while the tasks are read open one popover", () => start(async b => {
  await Promise.all([b.command("select"), b.command("select")]); await b.settle();
  assert.equal(b.overlays.length, 1);
  assert.ok(b.popover());
}, { hidden: true }));

test("a widget that never showed: select opens the popover, and its write outlives it", () => start(async b => {
  const p = await b.popped();
  await p.key("j"); await p.key("l"); await p.key("escape"); await b.settle();
  assert.ok(!b.popover());
  assert.equal(b.instance, null, "control: the widget does not exist");
  assert.deepEqual(b.calls(), [`status ${OTHER} --cycle forward`]);
  assert.match(b.file(), /STARTED Other/);
}, { hidden: true }));

for (const mode of ["tree", "board"])
  test(`${mode} shows a widget that never showed, with the keyboard`, () => start(async b => {
    await b.command(mode); await b.settle();
    assert.deepEqual([b.block.hidden, b.view.mode, Boolean(b.typing())], [false, mode, true]);
  }, { hidden: true }));

test("select without task memory gives the reason", () => start(async b => {
  await b.command("select"); await b.settle();
  assert.equal(b.overlays.length, 0);
  assert.match(b.notes[0].body, /TASKS\.org/);
}, { tasks: null, run: cwd => ({ code: 0, stderr: "", stdout: JSON.stringify({ ok: true, result: { root: cwd, folder: cwd, memory: false, files: [] } }) }) }));

test("a popover of another machine reads, writes and edits there", () => start(async b => {
  const p = await b.popped();
  await b.press("s", p); await b.press("e", p);
  assert.ok(b.execCalls.every(c => c[0] === "sh" && c[2].on === "vps"));
  assert.deepEqual(b.calls(), [`select ${PARENT}`]);
  const call = b.hcCalls[0];
  assert.deepEqual([...call.slice(0, 13)].join(" ").startsWith(`run --json --bg --no-parent --rm --on vps --cwd ${b.dir} -- sh -c`), true);
  assert.equal(call.slice(-4).join(" "), `edit ${PARENT} --root ${b.dir}`);
}, { machine: "vps" }));

test("tree shows the list in the widget, board changes it, and each collapses its own view", () => start(async b => {
  const mode = async command => { await b.command(command); await b.settle(); return b.view.mode; };
  assert.equal(await mode("tree"), "tree");
  assert.ok(b.typing(), "it takes the keyboard");
  assert.equal(await mode("board"), "board");
  assert.ok(b.typing(), "so does the board");
  assert.equal(await mode("tree"), "tree");
  assert.equal(await mode("tree"), "compact");
  assert.equal(await mode("expand"), "tree", "the last view");
  await b.press("escape");
  assert.equal(b.view.mode, "compact");
  b.block.hidden = true;
  assert.equal(await mode("tree"), "tree");
  assert.equal(b.block.hidden, false);
}));

test("Dock and b close the popover and show their view in the widget", () => start(async b => {
  // The list of the widget has a cursor of its own by now.
  await b.inline();
  const p = await b.popped(); await p.click(`toggle-${PARENT}`); await p.click(`task-${CHILD}`); await p.click("org-tasks-dock"); await b.settle();
  assert.deepEqual([Boolean(b.popover()), b.view.mode, rows(b)], [false, "tree", ["Parent", "[Child]", "Second", "Other", "Closed"]]);
  assert.ok(b.typing(), "the docked list takes the keyboard");
  await b.press("b", await b.popped());
  assert.deepEqual([Boolean(b.popover()), b.view.mode], [false, "board"]);
  // The board has the key of the popover's list when it repeats.
  await b.key("b"); await b.settle();
  assert.equal(b.view.mode, "tree", "control: a new press");
  const q = await b.popped(); await q.key("b", false, false); await b.settle();
  await b.key("b", false, false); await b.settle();
  assert.equal(b.view.mode, "board", "a repeat");
}));

test("Dock shows no old rows, and b finds a task that the open board has not read", async () => {
  let wait = null;
  await start(async b => {
    await b.inline(); const p = await b.popped(); await p.click(`task-${OTHER}`);
    wait = "tree"; await p.click("org-tasks-dock"); await b.flushQueue();
    assert.deepEqual(rows(b), [], "no click can choose a task that the read then leaves");
    wait(); await b.settle();
    assert.equal(rows(b)[1], "[Other]");
    await b.command("board"); await b.settle();
    const q = await b.popped();
    writeFileSync(join(b.dir, "TASKS.org"), TASKS + heading(2, "TODO", "New", "88888888-8888-4888-8888-888888888888"));
    b.refresh(); b.refresh(); await q.instance.project.load(b.cx); await b.settle();
    await q.click("task-88888888-8888-4888-8888-888888888888"); await b.press("b", q);
    assert.equal(b.view.cursor, "88888888-8888-4888-8888-888888888888");
  }, { run: (cwd, _c, args) => wait === args[0] ? new Promise(r => { wait = () => { wait = null; r(otRun(cwd, args)); }; }) : otRun(cwd, args) });
});

test("the list and the board have one cursor", () => start(async b => {
  await b.inline(); await b.press("b");
  assert.deepEqual([b.view.mode, b.view.cursor], ["board", PARENT], "the card of the list's subtask");
  await b.press("h");
  assert.equal(b.view.cursor, OTHER);
  await b.press("enter");
  assert.deepEqual([b.view.mode, rows(b)], ["tree", ["Parent", "[Other]", "Closed"]]);
  // The popover is another copy.
  for (const [under, key, card] of [["tree", "k", PARENT], ["board", "j", OTHER]]) {
    assert.equal(b.view.mode, under);
    const p = await b.popped(); await p.click(`task-${SECOND}`); await b.press(key, p); await b.press("b", p);
    assert.deepEqual([b.view.mode, b.view.cursor], ["board", card], under);
  }
  await b.press("r"); await b.press("escape"); assert.equal(b.view.mode, "board", "Esc ends the prompt only");
  await b.press("escape");
  assert.deepEqual([b.view.mode, b.typing()], ["compact", null]);
}, { selected: DEEP }));

test("the list starts at the selected task, with only its parents expanded", () => start(async b => {
  await b.inline();
  assert.deepEqual(rows(b), ["Parent", "Child", "[Deep]", "Second", "Other", "Closed"]);
  const ops = b.render();
  assert.deepEqual(["Deep", "Other"].map(x => colourOf(ops, x)), ["#000000", "#777777"], "rows without emphasis are muted");
  // The cursor leaves a part that collapses.
  await b.click(`toggle-${PARENT}`);
  assert.deepEqual(rows(b), ["[Parent]", "Other", "Closed"]);
  await b.press("enter"); await b.press("j"); await b.press("space");
  assert.deepEqual(rows(b), ["Parent", "[Child]", "Second", "Other", "Closed"]);
  await b.click(`task-${CLOSED}`);
  assert.deepEqual(rows(b).at(-1), "[Closed]");
  assert.equal(b.instance.list.scroll.revealed, `task-${CLOSED}`);
  await b.click(`toggle-${PARENT}`);
  assert.deepEqual(rows(b), ["Parent", "Other", "[Closed]"], "a click on a triangle moves no cursor");
}, { selected: DEEP }));

test("each key of a change runs its ot command", () => start(async b => {
  await b.inline();
  const done = [];
  for (const [key, at, call] of [
    ["l", OTHER, `status ${OTHER} --cycle forward`], ["left", OTHER, `status ${OTHER} --cycle back`],
    ["shift-right", OTHER, `priority ${OTHER} --cycle forward`], ["shift-left", OTHER, `priority ${OTHER} --cycle back`],
    ["s", OTHER, `select ${OTHER}`], ["s", OTHER, "select --clear"], ["shift-u", OTHER, `unpublish ${OTHER}`], ["shift-p", OTHER, `publish ${OTHER}`],
    ["shift-a", OTHER, null], ["shift-a", CLOSED, `archive ${CLOSED}`],
  ]) {
    await b.click(`task-${at}`); await b.key(key, true, true);
    assert.deepEqual(b.calls(), done, `a held ${key} runs nothing`);
    await b.press(key);
    if (call) done.push(call);
    assert.deepEqual(b.calls(), done, key);
  }
  assert.deepEqual(b.notes, [], "ot accepts each one");
}));

test("status steps queue, and another change of that task waits for none", async () => {
  const waiting = [];
  await start(async b => {
    await b.inline();
    await b.key("l"); await b.key("l"); await b.key("shift-p");
    const faded = () => b.element(`task-${PARENT}`).operations.some(o => o[0] === "opacity");
    assert.ok(faded());
    waiting.shift()(); await b.flushQueue();
    assert.ok(faded(), "one step is left");
    assert.equal(waiting.length, 1);
    waiting.shift()(); await b.flushQueue();
    assert.ok(!faded());
    assert.deepEqual(b.calls(), Array(2).fill(`status ${PARENT} --cycle forward`));
  }, { run: (cwd, _c, args) => args[0] === "status" ? new Promise(r => waiting.push(() => r(otRun(cwd, args)))) : otRun(cwd, args) });
});

test("the new-task prompt takes any text, and the cursor goes to the new task", () => start(async b => {
  await b.inline(); await b.press("j");
  await b.press("n");
  b.typing().type("--as j"); await b.press("k");
  assert.equal(b.view.asking.label, 'New task after "Other"');
  assert.equal(b.view.cursor, OTHER, "the text field has the keys");
  await b.press("enter");
  const { cursor, model } = b.view, made = model.rows.find(r => r.key === cursor);
  assert.deepEqual([made.summary, made.depth], ["--as j", 0]);
  assert.match(b.file(), /Other[^]*--as j[^]*Closed/);
  await b.press("shift-n"); b.typing().type("Under"); await b.press("enter");
  assert.equal(b.view.model.rows.find(r => r.key === b.view.cursor).parentKey, cursor);
  assert.ok(b.typing(), "the list has the keyboard again");
  const calls = b.calls().length;
  await b.press("n"); b.typing().type("Dropped"); await b.press("escape");
  await b.press("n"); await b.press("enter");
  await b.press("r"); assert.equal(b.typing().value(), "Under"); await b.press("enter");
  assert.equal(b.calls().length, calls, "a cancelled, an empty and an unchanged text run nothing");
  await b.press("r"); b.typing().type(" 2"); await b.press("enter");
  assert.match(b.file(), /TODO Under 2/);
  assert.equal(b.inputs.length, 1, "the app keeps each text field, so there is one");
}));

test("n makes the first task of an empty project", () => start(async b => {
  await b.inline(); await b.press("n"); b.typing().type("New"); await b.press("enter");
  assert.deepEqual(rows(b), ["[New]"]);
}, { tasks: "#+TITLE: Empty\n* Improvements\n" }));

test("remove shows what goes, and needs a confirmation", () => start(async b => {
  const text = 'Remove "Child": 2 tasks';
  await b.inline(); await b.press("shift-d");
  assert.ok(foot(b).startsWith(text), foot(b));
  for (const other of ["escape", "j"]) {
    await b.press(other); assert.ok(!foot(b).startsWith("Remove"), other);
    await b.click(`task-${CHILD}`); await b.press("shift-d"); assert.ok(foot(b).startsWith(text));
  }
  await b.key("shift-d", true);
  assert.ok(b.calls().every(c => c.includes("--dry-run")), "a held D confirms nothing");
  await b.press("enter");
  assert.equal(b.calls().at(-1), `remove ${CHILD} --yes --prune-blockers`);
  assert.deepEqual(rows(b), ["Parent", "[Second]", "Other", "Closed"], "the cursor keeps its place");
  const calls = b.calls().length;
  await b.press("k"); await b.press("shift-d");
  assert.equal(b.calls().length, calls, "ot does not remove a task without a parent");
}, { selected: CHILD }));

test("a confirmation is for one task and its present subtree", async () => {
  const waiting = [];
  let wait = false, slow = false, broken = false;
  await start(async b => {
    const asks = () => foot(b).startsWith("Remove"), ask = async () => { await b.click(`task-${CHILD}`); await b.press("shift-d"); assert.ok(asks(), foot(b)); };
    await b.inline(); await ask();
    b.refresh(); await b.settle();
    assert.ok(asks(), "a reload without a change keeps it");
    await b.press("escape");
    const cancels = async (what, f, call = null) => {
      await ask(); await f(); await b.settle();
      assert.ok(!asks(), what);
      await b.press("enter");
      assert.ok(b.calls().every(c => c.includes("--dry-run") || c === call), what);
      broken = false; await b.edit(TASKS);
    };
    await cancels("a collapse", () => b.click(`toggle-${CHILD}`));
    await cancels("a new subtask", () => b.edit(TASKS.replace("**** TODO Deep", heading(4, "TODO", "New", "88888888-8888-4888-8888-888888888888") + "**** TODO Deep")));
    await cancels("a new blocker of another task", () => b.edit(TASKS.replace(`:CUSTOM_ID: ${OTHER}\n`, `:CUSTOM_ID: ${OTHER}\n:BLOCKED-BY: task:${CHILD}\n`)));
    await cancels("a change of a task that the preview does not name", () => b.edit(TASKS.replace("** DONE Closed", "** DONE Closed 2")));
    await cancels("a failed reload", () => { broken = true; b.refresh(); });
    await cancels("the popover", async () => { await (await b.popped()).key("escape"); await b.settle(); b.instance.list.asks.focus(); });
    await cancels("a hidden widget", async () => { b.block.hidden = true; b.tick(); await b.flush(); await b.inline(); });
    // A command of any copy, here on another task.
    await cancels("a new command of the project", async () => {
      const p = await b.popped();
      await b.click(`task-${CHILD}`); await b.press("shift-d");
      assert.ok(asks(), "control");
      p.instance.list.asks.focus(); await b.press("j", p); await b.press("shift-u", p); await b.press("escape", p);
      b.instance.list.asks.focus();
    }, `unpublish ${SECOND}`);
    // The preview comes after the user went on.
    wait = true;
    await b.click(`task-${CHILD}`); await b.key("shift-d"); await b.key("j"); await b.click(`task-${CHILD}`);
    waiting.pop()(); await b.flushQueue();
    assert.ok(!asks(), "a late preview");
    // No key confirms before the question shows, also when the preview is there.
    await b.key("shift-d"); await b.key("shift-d");
    const enter = b.handler("org-tasks-list", "on_key_down");
    waiting.pop()(); for (let i = 0; i < 20; i++) await null;
    assert.ok(b.view.asking.text, "control: the preview is there, not drawn");
    enter({ key: "enter", modifiers: {} }, b.cx); await b.settle();
    assert.ok(asks());
    assert.ok(b.calls().every(c => !c.includes("--yes")));
    await b.press("escape");
    // The preview waits for the commands before it, and a new task takes the cursor.
    wait = false; slow = true;
    await b.click(`task-${OTHER}`); await b.key("n"); b.typing().type("New"); await b.key("enter");
    await b.click(`task-${CHILD}`);
    const before = b.calls().length;
    await b.key("shift-d"); await b.flushQueue();
    assert.ok(b.view.asking && b.calls().length === before);
    slow = false; waiting.pop()(); await b.settle();
    assert.ok(rows(b).includes("[New]") && !b.view.asking);
  }, { selected: CHILD, run: (cwd, _c, args) => broken ? { code: 1, stdout: "", stderr: "no" }
    : (wait && args.includes("--dry-run")) || (slow && args[0] === "create") ? new Promise(r => waiting.push(() => r(otRun(cwd, args)))) : otRun(cwd, args) });
});

test("the preview of a removal is of the tasks after the unfinished commands", async () => {
  let finish;
  await start(async b => {
    await b.inline(); await b.click(`task-${OTHER}`); await b.key("l");
    await b.click(`task-${CHILD}`); await b.key("shift-d"); await b.flushQueue();
    assert.equal(b.calls().length, 1, "the command runs, without a preview");
    finish(); await b.settle();
    assert.ok(foot(b).startsWith('Remove "Child": 2 tasks'));
    await b.press("enter");
    assert.deepEqual(b.calls().slice(1), ["--dry-run", "--yes"].map(o => `remove ${CHILD} ${o} --prune-blockers`));
  }, { selected: CHILD, run: (cwd, _c, args) => args[0] === "status" ? new Promise(r => { finish = () => r(otRun(cwd, args)); }) : otRun(cwd, args) });
});

test("a move chooses a place, and the cursor follows the task", () => start(async b => {
  await b.inline(); await b.press("j"); await b.press("m");
  assert.match(foot(b), /^Move "Other"/);
  await b.press("shift-p"); await b.press("b");
  assert.deepEqual(b.calls(), [], "no other key acts, nor a move to itself");
  await b.press("k"); await b.press("i");
  assert.deepEqual(b.calls(), [`move ${OTHER} --parent ${PARENT}`]);
  assert.deepEqual(rows(b), ["Parent", "Child", "Second", "[Other]", "Closed"]);
  await b.press("m"); await b.press("escape");
  assert.equal(b.view.mode, "tree", "Esc ends the move only");
  assert.ok(!foot(b).startsWith("Move"));
}));

// The result of `ot` as another project gives it, such as a clone with the same ids.
const elsewhere = (r, cwd, root) => ({ ...r, stdout: r.stdout.replaceAll(JSON.stringify(cwd), JSON.stringify(root)) });

test("after a reload that changed the cursor's task, a key waits and a click acts on what was drawn", async () => {
  let root = null;
  await start(async b => {
    await b.inline(); await b.press("j");
    writeFileSync(join(b.dir, "TASKS.org"), TASKS.replace(/\*\* TODO Other[^]*(?=\*\* DONE)/, ""));
    await b.reread();
    assert.equal(b.view.cursor, CLOSED, "control: the reload moved the cursor");
    await b.press("s"); await b.click(`task-${PARENT}`); b.pass(500);
    const click = b.handler("org-tasks-select", "on_click");
    root = "/elsewhere"; await b.reread();
    assert.equal(b.view.model.root, root, "control: the same ids in another project");
    await b.key("shift-u"); click({}, b.cx); await b.settle();
    assert.deepEqual(b.calls(), [`select ${PARENT}`], "with the root of the drawing");
  }, { run: (cwd, _c, args) => root && args[0] === "tree" ? elsewhere(otRun(cwd, args), cwd, root) : otRun(cwd, args) });
});

test("Deselect clears only the selection of its own task", () => start(async b => {
  await b.inline();
  const click = b.handler("org-tasks-select", "on_click");
  writeFileSync(join(b.dir, "TASKS.local.org"), `#+SELECTED: ${OTHER}\n`);
  await b.reread(); click({}, b.cx); await b.settle();
  assert.deepEqual(b.calls(), []);
  await b.click(`task-${OTHER}`); await b.click("org-tasks-select"); await b.settle();
  assert.deepEqual(b.calls(), ["select --clear"], "control");
}, { selected: PARENT }));

test("Deselect does not wait behind a selection that it would clear", async () => {
  let go = null;
  await start(async b => {
    await b.inline(); await b.press("j");
    for (const name of ["s", "k", "s"]) { await b.key(name); await b.flushQueue(); b.render(); }
    assert.ok(go, "control: the first command still runs");
    go(); await b.flushQueue();
    assert.deepEqual(b.calls(), [`select ${OTHER}`]);
  }, { selected: PARENT, run: (cwd, _c, args) => args[0] === "select" ? new Promise(r => { go = () => r(otRun(cwd, args)); }) : otRun(cwd, args) });
});

test("Pop out opens the project that a question keeps", async () => {
  let focus = null;
  await start(async b => {
    const other = join(b.dir, "other");
    mkdirSync(other); writeFileSync(join(other, "TASKS.org"), TASKS);
    await b.inline(); await b.press("m");
    focus = { terminal: "t2", space: "s1", cwd: other };
    for (let i = 0; i < 3; i++) { b.tick(); await b.settle(); }
    assert.equal((await b.popped()).props.root, b.dir);
  }, { focus: () => focus });
});

test("a change of the popover runs with its ot, whatever copy runs it", () => start(async b => {
  const p = await b.popped();
  b.block.hidden = true; b.tick(); await b.settle();
  await b.press("l", p); await b.settle();
  const paths = b.execCalls.filter(c => c[1][0] === "status").map(c => c[0]);
  assert.deepEqual(paths, ["/custom/ot"]);
}, { props: { ot: "/custom/ot" } }));

test("a command on a task that ot cannot address says so", () => start(async b => {
  await b.inline();
  for (const key of ["l", "n", "shift-d", "e"]) await b.press(key);
  await b.press("j"); await b.press("s");
  assert.deepEqual(b.notes.map(n => n.body), [...Array(4).fill('Another task has the id of "Parent"'), '"Other" has no id']);
  assert.deepEqual([b.calls().length, b.hcCalls.length, b.view.asking], [0, 0, null]);
}, { tasks: "* Improvements\n" + heading(2, "TODO", "Parent", PARENT) + "** TODO Other\n" + heading(2, "TODO", "Closed", PARENT) }));

test("a click gives the list the keyboard, or the open prompt, or the text that it selects", () => start(async b => {
  await b.inline();
  await b.press("r"); const field = b.typing();
  for (const id of [`task-${OTHER}`, "org-tasks-select"]) { await b.click(id); await b.settle(); assert.equal(b.typing(), field, id); }
  await b.press("escape");
  // The text of the body takes the keyboard at the press.
  const body = b.elements.find(e => e.operations.some(o => o[0] === "on_mouse_up")).operations.find(o => o[0] === "on_mouse_up")[2];
  for (const text of [null, "deep"]) {
    b.release(); body({}, b.cx); b.handler(`body-${OTHER}`, "on_selection_change")(text, b.cx); await b.flush();
    assert.equal(Boolean(b.typing()), text === null, `selected: ${text}`);
  }
  for (const id of ["org-tasks-select", "org-kanban-pin", `toggle-${PARENT}`]) {
    b.release(); await b.click(id); await b.settle();
    assert.ok(b.typing(), id);
  }
}));

test("an external edit keeps the cursor on its task, and a gone task keeps the place", () => start(async b => {
  await b.inline(); await b.press("j");
  const { list } = b.instance, edit = async text => { writeFileSync(join(b.dir, "TASKS.org"), text); b.watches.at(-1).resolve([join(b.dir, "TASKS.org")]); await b.settle(); };
  await b.press("ctrl-d");
  assert.equal(list.details.y, 100, "control: the details scroll by half a page");
  await edit(TASKS.replace("* Improvements\n", "* Improvements\n" + heading(2, "TODO", "New", "88888888-8888-4888-8888-888888888888")));
  assert.deepEqual(rows(b), ["New", "Parent", "[Other]", "Closed"]);
  assert.equal(list.details.y, 100, "the same task keeps its scroll");
  await edit(TASKS.replace(/\*\* TODO Other[^]*(?=\*\* DONE)/, ""));
  assert.deepEqual(rows(b), ["Parent", "[Closed]"]);
  assert.equal(list.details.y, 0, "another task starts at the top");
}));

test("the list and the details scroll to the task of a project or a view that opens", async () => {
  let root = null;
  await start(async b => {
    await b.inline(); await b.press("ctrl-d");
    const { list } = b.instance;
    root = "/elsewhere"; b.refresh(); await b.settle();
    assert.equal(list.details.y, 0, "the same task id in another project");
    await b.press("escape"); list.scroll.revealed = null; await b.inline();
    assert.equal(list.scroll.revealed, `task-${PARENT}`);
  }, { run: (cwd, _c, args) => root && args[0] === "tree" ? elsewhere(otRun(cwd, args), cwd, root) : otRun(cwd, args) });
});

test("the details are beside the list from 900 px at zoom 1", () => start(async b => {
  await b.inline();
  const part = width => { b.handler("org-tasks-list", "on_size_change")({ width: 2 * width, height: 800 }, b.cx); return b.render().filter(o => o[1] === "45%").map(o => o[0]); };
  assert.deepEqual([part(900), part(899)], [["w"], ["h"]]);
}, { zoom: 2 }));

test("ctrl-d and ctrl-u stay in the details", () => start(async b => {
  await b.inline();
  const at = [];
  for (const key of ["ctrl-d", "ctrl-d", "ctrl-d", "ctrl-u", "ctrl-u", "ctrl-u"]) { await b.key(key); at.push(b.instance.list.details.y); }
  assert.deepEqual(at, [100, 200, 250, 150, 50, 0]);
}));

test("the queue of a closed popover ends in the widget, one ot at a time", async () => {
  const waiting = [];
  await start(async b => {
    const p = await b.popped();
    await p.key("l"); await p.key("j"); await p.key("l"); await p.key("shift-p");
    await p.key("escape"); await b.flushQueue();
    assert.ok(!b.popover());
    assert.equal(waiting.length, 1);
    waiting.shift()(); await b.flushQueue();
    assert.equal(waiting.length, 1, "the next one runs without the popover");
    waiting.shift()(); await b.settle();
    assert.match(b.file(), /WAITING Parent[^]*STARTED Other/);
    assert.equal(b.calls(() => false).at(-1), "compact", "the widget reads again");
  }, { run: (cwd, _c, args) => args[0] === "status" ? new Promise(r => waiting.push(() => r(otRun(cwd, args)))) : otRun(cwd, args) });
});

test("a new copy of the widget continues the queue of a closed one", async () => {
  const waiting = [];
  await start(async b => {
    await b.inline(); await b.key("l"); await b.key("h");
    assert.equal(waiting.length, 1, "control: one step waits");
    b.replace(); b.tick(); await b.flushQueue();
    assert.deepEqual(b.calls(), ["forward", "back"].map(way => `status ${PARENT} --cycle ${way}`), "the step that ran does not run again");
  }, { run: (cwd, _c, args) => args[0] === "status" ? new Promise(r => waiting.push(r)) : otRun(cwd, args) });
});

test("p edits a new plan from the popover, and the list gets the keyboard back", async () => {
  let focus = null, running = [];
  await start(async b => {
    const p = await b.popped();
    await b.press("p", p);
    assert.deepEqual(b.calls(), [`record create ${PARENT}`]);
    assert.equal(b.hcCalls[0].slice(-5).join(" "), `edit ${PARENT} --plan --root ${b.dir}`);
    assert.equal(b.overlays.at(-1).layout.content.terminal, "t42");
    assert.ok(p.instance.state.model.rows[0].plan, "control: ot made it");
    focus = { terminal: "t42", space: "s1" }; running = ["t42"]; b.release(); b.refocus(); await b.settle();
    focus = { space: "s1" }; b.refocus(); await b.settle();
    assert.ok(!b.typing(), "the palette over the editor does not end it");
    p.instance.list.asks.focus(); await b.press("s", p);
    assert.equal(b.calls().length, 1, "a key under the editor does nothing");
    b.release();
    // The app gives the keyboard to the dialog's frame when the editor ends.
    running = []; b.refocus(); await b.settle();
    assert.ok(b.typing());
    assert.equal(p.instance.state.editor, null);
  }, { focus: () => focus, terminals: () => running });
});

test("a local file opens in an editor window, without a terminal, and an error says so", async () => {
  let answer = { code: 0, stderr: "", stdout: JSON.stringify({ ok: true, result: { opened: true } }) };
  await start(async b => {
    await b.inline(); await b.press("e");
    assert.deepEqual(b.calls(c => c !== "edit"), [`edit ${PARENT} --window`]);
    answer = { code: 1, stdout: "", stderr: "broken" }; await b.press("e");
    assert.equal(b.notes.length, 1);
    assert.deepEqual([b.hcCalls.length, b.overlays.length, b.view.editor], [0, 0, null]);
    await b.press("j"); assert.equal(rows(b)[1], "[Other]", "the list goes on");
  }, { run: (cwd, _c, args) => args[0] === "edit" ? answer : otRun(cwd, args) });
});

test("select for a hidden widget opens the project of its pin", async () => {
  let focus = null;
  await start(async b => {
    const other = join(b.dir, "other");
    mkdirSync(other); writeFileSync(join(other, "TASKS.org"), TASKS);
    for (const pinned of [true, false]) {
      b.block.hidden = false; b.render(); await b.settle(); await b.command("pin"); await b.settle();
      assert.equal(Boolean(b.view.pin), pinned, "control");
      b.block.hidden = true; b.tick(); await b.settle();
      focus = { terminal: "t2", space: "s1", cwd: other };
      const p = await b.popped();
      assert.equal(p.props.root, pinned ? b.dir : other);
      await b.command("select"); await b.settle(); focus = null;
    }
  }, { focus: () => focus });
});

test("a hidden widget keeps neither the ended commands nor the editor of a new plan", async () => {
  let finish;
  await start(async b => {
    await b.inline(); await b.key("p");
    b.block.hidden = true; finish(); await b.flushQueue(); b.tick(); await b.flushQueue();
    assert.deepEqual([b.view.writes, b.button.instance.state.writes].map(w => w.length), [0, 0]);
    b.block.hidden = false; b.render(); await b.settle();
    assert.ok(b.view.model.rows[0].plan, "control: ot made it");
    assert.equal(b.hcCalls.length, 0);
  }, { run: (cwd, _c, args) => args[0] === "record" ? new Promise(r => { finish = () => r(otRun(cwd, args)); }) : otRun(cwd, args) });
});

test("the editor of a new plan stays on the project of the plan", async () => {
  let finish;
  await start(async b => {
    await b.inline(); await b.key("p");
    const other = join(b.dir, "other");
    mkdirSync(other); writeFileSync(join(other, "TASKS.org"), TASKS);
    b.view.switchTo({ dir: other }); await b.flushQueue();
    assert.equal(b.view.model.root, other, "control: another project shows");
    finish(); await b.flushQueue();
    assert.equal(b.hcCalls[0].slice(-5).join(" "), `edit ${PARENT} --plan --root ${b.dir}`);
  }, { run: (cwd, _c, args) => args[0] === "record" ? new Promise(r => { finish = () => r(otRun(cwd, args)); }) : otRun(cwd, args) });
});

test("the copies share the unfinished commands", async () => {
  let finish;
  await start(async b => {
    const faded = copy => copy.element(`task-${PARENT}`).operations.some(o => o[0] === "opacity");
    await b.inline(); await b.key("l");
    await b.command("select"); await b.flushQueue();
    const p = b.popover();
    assert.ok(faded(p));
    await p.key("s"); await p.key("r"); await p.key("l");
    assert.equal(p.instance.state.asking, null);
    finish(); await b.flushQueue(); finish(); await b.flushQueue();
    assert.deepEqual([faded(p), faded(b)], [false, false]);
    assert.deepEqual(b.calls(), Array(2).fill(`status ${PARENT} --cycle forward`));
    // A command of the popover shows in the widget too.
    await p.key("l");
    assert.ok(faded(b));
    finish(); await b.flushQueue();
  }, { run: (cwd, _c, args) => args[0] === "status" ? new Promise(r => { finish = () => r(otRun(cwd, args)); }) : otRun(cwd, args) });
});

test("an editor that does not start says so", () => start(async b => {
  await b.inline(); await b.press("e");
  assert.equal(b.overlays.length, 0);
  assert.match(b.notes.at(-1).body, /^Could not start ot: hc timed out/);
}, { hc: () => Promise.reject(new Error("hc timed out")) }));

test("a link opens by its scheme", () => start(async b => {
  await b.inline(); await b.press("j");
  const link = b.handler(`body-${OTHER}`, "on_link_click"), body = b.element(`body-${OTHER}`).operations;
  assert.match(body.find(o => o[0] === "markdown")[1], new RegExp(`\\(<?task:${DEEP}>?\\)`), "control: ot's link");
  assert.deepEqual(["raw_html", "selectable"].map(n => body.find(o => o[0] === n)[1]), [false, true]);
  link("https://example.com/", b.cx);
  await b.press("shift-j");
  assert.deepEqual(b.opened, ["https://example.com/", "https://jira.test/browse/AB-1"]);
  writeFileSync(join(b.dir, "a b.txt"), "");
  link(`file:${b.dir}/a%20b.txt`, b.cx); await b.settle();
  assert.equal(b.hcCalls[0].slice(-5).join("|"), `edit|--file|${b.dir}/a b.txt|--root|${b.dir}`);
  link("mailto:a@b.c", b.cx); link("task:gone", b.cx);
  assert.equal(b.notes.length, 2);
  link(`task:${DEEP}`, b.cx); await b.settle();
  assert.deepEqual(rows(b), ["Parent", "Child", "[Deep]", "Second", "Other", "Closed"]);
}));

test("the controls of the details show only where they apply", () => start(async b => {
  await b.inline();
  const controls = () => ["select", "edit", "plan", "archive"].filter(c => shows(b, `org-tasks-${c}`));
  assert.deepEqual(controls(), ["select", "edit"]);
  await b.click(`task-${CLOSED}`);
  assert.deepEqual(controls(), ["select", "edit", "archive"]);
  await b.click("org-tasks-select"); await b.settle();
  assert.ok(words(b.render()).includes("Deselect"));
  await b.click("org-tasks-archive"); await b.settle();
  assert.deepEqual(b.calls(), [`select ${CLOSED}`, `archive ${CLOSED}`]);
  assert.ok(!b.file().includes("Closed"));
}));

test("a move that ends after a project change does not take the cursor", async () => {
  let finish;
  await start(async b => {
    await b.inline(); await b.press("j"); await b.key("m"); await b.key("k"); await b.key("i");
    const other = join(b.dir, "other");
    mkdirSync(other); writeFileSync(join(other, "TASKS.org"), TASKS);
    b.view.switchTo({ dir: other }); await b.flushQueue();
    finish(); await b.settle();
    assert.match(b.file(), /\*\*\* TODO Other/, "control: it moved");
    assert.deepEqual(rows(b), ["[Parent]", "Other", "Closed"]);
  }, { run: (cwd, _c, args) => args[0] === "move" ? new Promise(r => { finish = () => r(otRun(cwd, args)); }) : otRun(cwd, args) });
});

test("Expand on the compact rows opens no popover", () => start(async b => {
  await b.click("org-tasks-mode"); await b.settle();
  assert.deepEqual([b.view.mode, b.overlays.length], ["board", 0]);
}));

test("a project change ends what the list asks", async () => {
  let root = null;
  await start(async b => {
    await b.inline(); await b.press("r");
    root = "/elsewhere"; b.refresh(); await b.settle();
    assert.equal(b.view.asking, null, "the same folder finds another project");
    root = null; b.refresh(); await b.settle(); b.pass(500); await b.click(`task-${PARENT}`); await b.press("r");
    assert.ok(b.view.asking, "control");
    b.release(); root = "/elsewhere"; b.refresh(); await b.settle();
    assert.deepEqual([b.view.asking, b.typing()], [null, null], "and the keyboard stays where the user is");
    assert.deepEqual(rows(b), ["[Parent]", "Other", "Closed"]);
  }, { run: (cwd, _c, args) => root && args[0] === "tree" ? elsewhere(otRun(cwd, args), cwd, root) : otRun(cwd, args) });
});

test("the widget keeps its project while the foot row asks something", async () => {
  let focus = null;
  await start(async b => {
    const other = join(b.dir, "other"), poll = async () => { for (let i = 0; i < 3; i++) { b.tick(); await b.settle(); } };
    mkdirSync(other); writeFileSync(join(other, "TASKS.org"), TASKS);
    for (const [key, end] of [["r", "enter"], ["m", "escape"]]) {
      focus = null; await poll(); await b.inline(); if (b.view.mode !== "tree") await b.inline(); b.pass(500);
      await b.press(key); if (key === "r") b.typing().type(" 2");
      focus = { terminal: "t2", space: "s1", cwd: other }; await poll();
      // The pin does not end it either.
      for (const pinned of [true, false]) { await b.click("org-kanban-pin"); await poll(); assert.equal(Boolean(b.view.pin), pinned); }
      assert.deepEqual([b.view.model.root, b.view.asking?.task.id], [b.dir, PARENT], key);
      await b.press(end); b.tick(); await b.settle();
      assert.equal(b.view.model.root, other, "then it follows at once");
    }
    assert.match(b.file(), /STARTED Parent 2/);
    assert.deepEqual(b.calls(), [`retitle -- ${PARENT} Parent 2`]);
  }, { focus: () => focus });
});

test("a prompt that cannot run its command stays open with its text", async () => {
  let broken = false, finish;
  await start(async b => {
    const stays = async (...keys) => { const n = b.calls().length; for (const key of keys) await b.key(key); await b.flushQueue(); assert.ok(b.view.asking); assert.equal(b.calls().length, n); };
    await b.inline(); await b.press("r"); b.typing().type(" 2");
    broken = true; b.refresh(); await b.settle(); await stays("enter");
    broken = false; b.refresh(); await b.settle();
    await b.click("org-tasks-select"); await stays("enter");
    finish(); await b.settle(); await b.press("enter");
    assert.match(b.file(), /Parent 2/);
    await b.press("m"); await b.press("j"); await b.click(`task-${PARENT}`); await b.click("org-tasks-select"); await b.click(`task-${OTHER}`); await stays("b");
    finish(); await b.settle(); await b.press("b");
    assert.equal(b.calls().at(-1), `move ${PARENT} --before ${OTHER}`);
    // The drawing from before a failed read.
    const press = b.handler("org-tasks-list", "on_key_down"), n = b.calls().length;
    broken = true; await b.reread(); press({ key: "l", modifiers: {} }, b.cx); press({ key: "e", modifiers: {} }, b.cx); await b.settle();
    assert.deepEqual([b.view.model, b.calls().length, b.hcCalls.length], [null, n, 0]);
  }, { run: (cwd, _c, args) => broken ? { code: 1, stdout: "", stderr: "no" } : args[0] === "select" ? new Promise(r => { finish = () => r(otRun(cwd, args)); }) : otRun(cwd, args) });
});
