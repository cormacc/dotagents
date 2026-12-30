// The task list, in the popover and in the expanded widget. The rows come from the
// real `ot tree`, and most writes go through the real `ot` too, so these tests pin
// the ot/mod contract.
import test from "node:test";
import assert from "node:assert/strict";
import { mkdtempSync, readFileSync, rmSync, writeFileSync } from "node:fs";
import { join, resolve } from "node:path";
import { app, colourOf, heading, ids, otRun, remoteSpaces, words } from "./org-tasks-fixtures.mjs";

const [PARENT, CHILD, DEEP, OTHER] = ids;
const CLOSED = "66666666-6666-4666-8666-666666666666", SECOND = "77777777-7777-4777-8777-777777777777";
const TASKS = "#+LINK: jira https://jira.test/browse/%s\n* Improvements\n"
  + heading(2, "STARTED", "Parent", PARENT) + heading(3, "TODO", "Child", CHILD) + heading(4, "TODO", "Deep", DEEP) + heading(3, "TODO", "Second", SECOND)
  + heading(2, "TODO", "Other", OTHER).replace(":END:", ":LINKED_ISSUES: [[jira:AB-1]]\n:END:") + `See [[task:${DEEP}][deep]].\n`
  + heading(2, "DONE", "Closed", CLOSED);
const read = command => ["compact", "board", "tree"].includes(command);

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
  const { kind, width, height, layout: { content } } = b.overlays[0];
  assert.deepEqual([kind, width, height, content.mod, content.props.root, content.props.machine], ["dialog", 0.8, 0.8, "org-tasks", b.dir, null]);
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
    assert.ok(!b.typing());
  }
  assert.equal(b.view.mode, "board", "a view of the widget replaces the popover");
}));

test("two quick presses while the tasks are read open one popover", () => start(async b => {
  await Promise.all([b.command("select"), b.command("select")]); await b.settle();
  assert.equal(b.overlays.length, 1);
  assert.ok(b.popover());
}, { hidden: true }));

test("a hidden widget: select opens the popover, and its write still runs", () => start(async b => {
  const p = await b.popped();
  await b.press("j", p); await b.press("l", p);
  assert.deepEqual(b.calls(), [], "control: the hidden widget gets no command");
  b.tick(); await b.settle();
  assert.deepEqual(b.calls(), [`status ${OTHER} --cycle forward`]);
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
  assert.ok(!b.typing());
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
  await (await b.popped()).click("org-tasks-dock"); await b.settle();
  assert.deepEqual([Boolean(b.popover()), b.view.mode], [false, "tree"]);
  assert.ok(b.typing(), "the docked list takes the keyboard");
  await b.press("b", await b.popped());
  assert.deepEqual([Boolean(b.popover()), b.view.mode], [false, "board"]);
}));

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
    await b.click(`task-${at}`); await b.key(key, true);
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
    const flush = async () => { for (let i = 0; i < 9; i++) await b.flush(); };
    await b.key("l"); await b.key("l"); await b.key("shift-p");
    const faded = () => b.element(`task-${PARENT}`).operations.some(o => o[0] === "opacity");
    assert.ok(faded());
    waiting.shift()(); await flush();
    assert.ok(faded(), "one step is left");
    assert.equal(waiting.length, 1);
    waiting.shift()(); await flush();
    assert.ok(!faded());
    assert.deepEqual(b.calls(), Array(2).fill(`status ${PARENT} --cycle forward`));
  }, { run: (cwd, _c, args) => args[0] === "status" ? new Promise(r => waiting.push(() => r(otRun(cwd, args)))) : otRun(cwd, args) });
});

test("the new-task prompt takes any text, and the cursor goes to the new task", () => start(async b => {
  await b.inline(); await b.press("j");
  await b.press("n");
  b.typing().type("--as j"); await b.press("k");
  assert.equal(b.view.prompt.label, 'New task after "Other"');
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
    const flush = async () => { for (let i = 0; i < 9; i++) await b.flush(); };
    await p.key("l"); await p.key("j"); await p.key("l"); await p.key("shift-p");
    await p.key("escape"); await flush();
    assert.ok(!b.popover());
    assert.equal(waiting.length, 1);
    waiting.shift()(); await flush();
    assert.equal(waiting.length, 1, "the next one runs without the popover");
    waiting.shift()(); await b.settle();
    assert.match(b.file(), /WAITING Parent[^]*STARTED Other/);
    assert.equal(b.calls(() => false).at(-1), "compact", "the widget reads again");
  }, { run: (cwd, _c, args) => args[0] === "status" ? new Promise(r => waiting.push(() => r(otRun(cwd, args)))) : otRun(cwd, args) });
});

test("a new copy of the widget continues the queue of a closed one", async () => {
  const waiting = [];
  await start(async b => {
    const flush = async () => { for (let i = 0; i < 9; i++) await b.flush(); };
    await b.inline(); await b.key("l"); await b.key("l");
    assert.equal(waiting.length, 1, "control: one step waits");
    b.replace(); b.tick(); await flush();
    assert.equal(waiting.length, 2);
  }, { run: (cwd, _c, args) => args[0] === "status" ? new Promise(r => waiting.push(r)) : otRun(cwd, args) });
});

test("p edits a new plan from the popover, and the list gets the keyboard back", async () => {
  let focus = null;
  await start(async b => {
    const p = await b.popped();
    await b.press("p", p);
    assert.deepEqual(b.calls(), [`record create ${PARENT}`]);
    assert.equal(b.hcCalls[0].slice(-5).join(" "), `edit ${PARENT} --plan --root ${b.dir}`);
    assert.equal(b.overlays.at(-1).layout.content.terminal, "t42");
    assert.ok(p.instance.state.model.rows[0].plan, "control: ot made it");
    focus = { terminal: "t42", space: "s1" }; b.refocus(); await b.settle();
    // The app gives the keyboard to the dialog's frame when the editor ends.
    b.release(); focus = { space: "s1" };
    b.refocus(); await b.settle();
    assert.ok(b.typing());
    assert.equal(p.instance.state.editor, null);
  }, { focus: () => focus });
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
  link("file:/p/a%20b.txt", b.cx); await b.settle();
  assert.equal(b.hcCalls[0].slice(-5).join("|"), `edit|--file|/p/a b.txt|--root|${b.dir}`);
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

test("a project change ends what the list asks", () => start(async b => {
  await b.inline(); await b.press("r");
  assert.ok(b.view.prompt, "control");
  b.view.switchTo({ dir: b.dir }); await b.settle();
  assert.equal(b.view.prompt, null);
  assert.deepEqual(rows(b), ["[Parent]", "Other", "Closed"]);
}));
