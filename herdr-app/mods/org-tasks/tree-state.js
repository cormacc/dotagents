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

// Put the cursor on the row `key` and expand its parents.
export function reveal(rows, expanded, key) {
  const all = { ...expanded }, above = new Map(rows.map(r => [r.key, r.parentKey]));
  for (let k = above.get(key); k != null; k = above.get(k)) all[k] = true;
  return { cursor: key, expanded: all, place: visibleRows(rows, all).findIndex(r => r.key === key) };
}

// What a removal of the task `key` changes, as a text to compare with another reload:
// all that is under it, and the other tasks that wait for a part of it.
export function removal(rows, key) {
  const under = new Set([key]);
  for (const r of rows) if (under.has(r.parentKey)) under.add(r.key);
  const inside = rows.filter(r => under.has(r.key)), urls = new Set(inside.map(r => `task:${r.id}`));
  return JSON.stringify([inside, rows.filter(r => !under.has(r.key) && r.facts.some(f => urls.has(f.url))).map(r => r.key)]);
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
  // A change of what the preview shows.
  return asking.removal === null || asking.removal === removal(model.rows, task.key);
}

// The list's state for the rows of a reload. The cursor stays on its task, or goes to
// the task `sought`. When its task is gone, it keeps its place in the list.
export function placeCursor({ listed, cursor, place, expanded, sought }, project, rows) {
  const same = listed === project, base = same ? expanded : {};
  const row = same ? rows.find(r => r.id && r.id === sought) ?? rows.find(r => r.key === cursor)
    : rows.find(r => r.selected) ?? rows[0];
  if (row) return { listed: project, sought: null, ...reveal(rows, base, row.key) };
  const visible = visibleRows(rows, base), at = Math.max(0, Math.min(place, visible.length - 1));
  return { listed: project, sought: null, expanded: base, place: at, cursor: visible[at]?.key ?? null };
}

// The keys of the list by name, such as "shift-j" and "ctrl-d"; null with a modifier
// that the list does not use.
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
