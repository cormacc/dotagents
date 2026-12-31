// The Squint output of `org-tasks.browser` against the scenarios that
// `org-tasks.browser-test` runs in Babashka.
import test from "node:test";
import assert from "node:assert/strict";
import { readFileSync } from "node:fs";
import { browser } from "./org-tasks-fixtures.mjs";

const { tasks: TASKS, scenarios } = JSON.parse(readFileSync("skills/org-tasks/scripts/test/fixtures/browser/scenarios.json", "utf8"));
const { actions, actions_for_key: actionsForKey, cursor_id: cursorId, open_tasks: openTasks, reload_tasks: reloadTasks, reveal_task: revealTask } = browser;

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
