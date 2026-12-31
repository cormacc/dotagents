// Pure helpers for the task list, loadable by `node --test`. The rows, their order
// and what a command accepts belong to `ot tree`; this file holds only what is
// collapsed, the cursor and the texts of the foot row.

// The rows whose parents are all expanded.
export function visibleRows(rows, expanded) {
  const shown = new Set();
  return rows.filter(({ key, parentKey }) => {
    const visible = parentKey === null || (shown.has(parentKey) && Boolean(expanded[parentKey]));
    if (visible) shown.add(key);
    return visible;
  });
}

// Put the cursor on the row `key` and expand its parents. `top` is the last of these.
export function reveal(rows, expanded, key) {
  const all = { ...expanded }, above = new Map(rows.map(r => [r.key, r.parentKey]));
  let top = key;
  for (let k = above.get(key); k != null; k = above.get(k)) { all[k] = true; top = k; }
  return { cursor: key, top, expanded: all, place: visibleRows(rows, all).findIndex(r => r.key === key) };
}

// May the foot row go on asking what it asks? These are all the rules of the design that
// end a question, except for its own keys.
export function holds({ asking, listed, left, model, cursor, expanded, writes }) {
  const { task, kind } = asking;
  // A view that opens lists its project again, so this ends with the view too.
  if (listed !== task.project) return false;
  if (kind !== "remove") return true;
  // The widget hid, or the popover opened.
  if (left) return false;
  // The last read failed, or the widget reads another folder.
  if (!model?.rows) return false;
  // The cursor moved, or a task collapsed or expanded.
  if (cursor !== task.key || JSON.stringify(expanded) !== asking.expanded) return false;
  // A new command of the project.
  if (writes.some(r => r.project === task.project && !asking.writes.includes(r))) return false;
  // A change of any task: only `ot` knows what a removal then takes away.
  return asking.rows === null || asking.rows === model.rows;
}

// The list's state for the rows of a reload. The cursor stays on its task, or goes to
// the task `sought`. When its task is gone, it keeps its place in the list. A list that
// opens starts at the card that the board had, else at the selected task.
export function placeCursor({ listed, cursor, place, expanded, sought, opens }, project, rows) {
  const same = listed === project, base = same ? expanded : {}, now = { listed: project, sought: null, opens: null };
  const row = same ? rows.find(r => r.id && r.id === sought) ?? rows.find(r => r.key === cursor)
    : (opens?.project === project && rows.find(r => r.key === opens.key)) || (rows.find(r => r.selected) ?? rows[0]);
  if (row) return { ...now, ...reveal(rows, base, row.key) };
  const visible = visibleRows(rows, base), at = Math.max(0, Math.min(place, visible.length - 1));
  return visible.length ? { ...now, ...reveal(rows, base, visible[at].key) } : { ...now, expanded: base, place: at, cursor: null, top: null };
}

// The keys of the list and the board by name, such as "shift-j" and "ctrl-d"; null with a
// modifier that they do not use.
export function keyName({ key, modifiers: { control, shift, alt, platform } }) {
  return alt || platform ? null : `${control ? "ctrl-" : ""}${shift ? "shift-" : ""}${key}`;
}

const count = (n, one, many) => `${n} ${n === 1 ? one : many}`;

// What the preview of `ot remove` says will go.
export function removalText({ subtree, uncheckedCriteria, inboundBlockers }) {
  return [count(subtree.length, "task", "tasks"),
          uncheckedCriteria.length && count(uncheckedCriteria.length, "unchecked criterion", "unchecked criteria"),
          inboundBlockers.length && count(inboundBlockers.length, "blocker of another task", "blockers of other tasks")]
    .filter(Boolean).join(", ");
}
