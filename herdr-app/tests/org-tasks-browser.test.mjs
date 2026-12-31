// The Squint output of `org-tasks.browser` against the scenarios that
// `org-tasks.browser-test` runs in Babashka.
import test from "node:test";
import assert from "node:assert/strict";
import { readFileSync } from "node:fs";
import { browser } from "./org-tasks-fixtures.mjs";

const { tasks: TASKS, scenarios, columns: COLUMNS, board } = JSON.parse(readFileSync("skills/org-tasks/scripts/test/fixtures/browser/scenarios.json", "utf8"));
const { actions, actions_for_key: actionsForKey, board_actions_for_key: boardActionsForKey, card_across: cardAcross, card_beside: cardBeside, cards_near: cardsNear, status_beside: statusBeside,
        cursor_id: cursorId, open_tasks: openTasks, reload_tasks: reloadTasks, reveal_task: revealTask } = browser;

function run({ tasks = TASKS, selected, keys, text, reveal, without, changed }) {
  const run = [], previews = [];
  let state = openTasks({}, tasks, selected);
  const effects = {
    "state/assoc": (...kvs) => { state = { ...state }; for (let i = 0; i < kvs.length; i += 2) state[kvs[i]] = kvs[i + 1]; },
    "tree/scroll-to-cursor": () => {},
    "command/run": (cmd, opts) => run.push([cmd, opts]),
    "remove/preview": id => { previews.push(id); state = { ...state, "remove-confirmation": { "task-id": id } }; },
  };
  const dispatch = list => { for (const [name, ...args] of list ?? []) effects[name] ? effects[name](...args) : dispatch(actions[name](state, ...args)); };
  for (const key of keys) dispatch(actionsForKey(k => k === key));
  if (without || changed) state = reloadTasks(state, tasks.filter(t => t.id !== without).map(t => t.id === changed?.id ? changed : t), null);
  if (text) { state = { ...state, "new-task": { ...state["new-task"], input: text } }; dispatch([["new-task/submit"]]); }
  if (reveal) dispatch(revealTask(state, reveal));
  return { visible: state["visible-tasks"].map(t => t.id), cursor: cursorId(state) ?? null, previews, run };
}

for (const { name, visible, cursor, previews = [], run: commands, ...scenario } of scenarios)
  test(`list: ${name}`, () => assert.equal(JSON.stringify(run(scenario)), JSON.stringify({ visible, cursor, previews, run: commands })));

// The current card after each key, what the other actions are, and what replaces the last
// card when it goes.
function runBoard({ card, keys }) {
  const cards = [], run = [];
  for (const key of keys) {
    for (const [action, delta] of boardActionsForKey(k => k === key)) {
      if (action === "board/card") card = cardBeside(COLUMNS, card, delta)?.key ?? card;
      else if (action === "board/column") card = cardAcross(COLUMNS, card, delta)?.key ?? card;
      else if (action === "board/move-card") run.push([action, statusBeside(COLUMNS, card, delta) ?? null]);
      else run.push(delta === undefined ? [action] : [action, delta]);
    }
    cards.push(card);
  }
  return { cards, run, near: Array.from(cardsNear(COLUMNS, card) ?? [], c => c.key) };
}

for (const { name, cards, near, run: commands = [], ...scenario } of board)
  test(`board: ${name}`, () => assert.deepEqual(runBoard(scenario), { cards, run: commands, near }));
