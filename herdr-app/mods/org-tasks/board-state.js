// Pure helpers for the kanban board, loadable by `node --test`. The columns,
// the cards, their order and what can be archived belong to `ot board`; this
// file holds only the layout lookup, the pointer geometry and the writes that
// `ot` has not confirmed yet. Lengths are px at zoom 1.

// The narrowest column; a narrower board scrolls sideways.
export const COLUMN_MIN = 160;
// The title row at the top of the board, and the Archive drop zone at its foot.
export const TITLE_HEIGHT = 32;
export const ARCHIVE_HEIGHT = 48;
// How far a press moves before it is a drag, so a click never moves a card.
export const DRAG_START = 5;
export const ARCHIVE = "archive";

// The path from `node` down to the layout node `id`, or null.
function pathTo(node, id) {
  if (!node || node.id === id) return node ? [node] : null;
  for (const child of node.children ?? []) {
    const path = pathTo(child, id);
    if (path) return [node, ...path];
  }
  return null;
}

// The layout node `id`, or null.
export const findNode = (layout, id) => pathTo(layout, id)?.at(-1) ?? null;

// Is node `id` shown? False when it or a node around it is hidden, null when
// the layout does not have it.
export const nodeShown = (layout, id) => pathTo(layout, id)?.every(n => !n.hidden) ?? null;

// The widget's block has a weight while it shows the board, and the px of its
// rows while it is compact. The layout keeps the mode, so a restart restores it.
export const expanded = (layout, id) => findNode(layout, id)?.size?.weight != null;

const bodyWeight = layout => findNode(layout, "work-body")?.size?.weight ?? 1;

// The part of the height that the expanded block `id` takes from the panes
// above it, 0 to 1, and the weight that gives it `share`.
export function heightShare(layout, id) {
  const weight = findNode(layout, id).size.weight;
  return weight / (weight + bodyWeight(layout));
}
export const shareWeight = (layout, share) => bodyWeight(layout) * share / (1 - share);

// The saved share for a window shape. A board dragged almost shut opens usable.
export const savedShare = (saved, shape) => Math.min(Math.max(saved?.[shape] ?? 0.5, 0.15), 0.95);
export const sameShare = (a, b) => Math.abs(a - b) < 0.001;

// Each column's width: an equal share of the board, down to COLUMN_MIN.
export const columnWidth = (width, columns) => Math.max(width / columns, COLUMN_MIN);

// What a release at `point` lands on: a column's status, ARCHIVE, or null.
export function dropTarget(point, size, { columns, scrolled, archive }) {
  if (point.x < 0 || point.x >= size.width || point.y < TITLE_HEIGHT || point.y >= size.height) return null;
  if (archive && point.y >= size.height - ARCHIVE_HEIGHT) return ARCHIVE;
  return columns[Math.floor((point.x + scrolled) / columnWidth(size.width, columns.length))]?.status ?? null;
}

// The columns with unconfirmed writes applied: `change(id)` gives a card's
// `{ status }`, `{ archive: true }` or nothing. A moved card is first in its
// new column until `ot` gives its place.
export function arrange(columns, change) {
  const cards = columns.flatMap(c => c.cards);
  return columns.map(({ status, cards: own }) => {
    const arriving = cards.filter(c => c.status !== status && change(c.id)?.status === status);
    const staying = own.filter(c => {
      const next = change(c.id);
      return !next?.archive && (next?.status ?? status) === status;
    });
    return { status, cards: [...arriving, ...staying] };
  });
}

// The project of the widget's state, what it says, and a card in it.
export const projectId = ({ machine, model }) => JSON.stringify([machine, model?.root]);
export const projectPlace = project => { const [machine, root] = JSON.parse(project); return { machine, root }; };
export const cardKey = (project, id) => `${project} ${id}`;

// The columns that the board draws from the widget's state.
export function boardColumns(state) {
  const { model, writes } = state, project = projectId(state);
  // A step of the priority after a move has no change of its own.
  return model?.memory && model.columns ? arrange(model.columns, id => writes.filter(r => r.change && r.key === cardKey(project, id)).at(-1)?.change) : [];
}

// The card `key` as the board draws it: `{ status, card }` with the indices of its column
// and of its place there, or null.
export function findCard(columns, key) {
  for (const [column, { status, cards }] of columns.entries()) {
    const index = cards.findIndex(c => c.key === key);
    if (index >= 0) return { status, column, index, card: cards[index] };
  }
  return null;
}

// The key of the card `by` places below the card `key`, or undefined.
export function cardBeside(columns, key, by) {
  const at = findCard(columns, key);
  return at ? columns[at.column].cards[at.index + by]?.key : undefined;
}

// The key of the card at the same height, or else the last one, of the nearest column with
// a card in the direction `by`, 1 or -1, or undefined.
export function columnBeside(columns, key, by) {
  const at = findCard(columns, key);
  for (let c = at ? at.column + by : -1; columns[c]; c += by) {
    const { cards } = columns[c];
    if (cards.length) return cards[Math.min(at.index, cards.length - 1)].key;
  }
  return undefined;
}

// Which cards follow the card `key` when it goes: those of its column after it, then those
// before it, the nearest first.
export function neighbours(columns, key) {
  const at = findCard(columns, key);
  if (!at) return null;
  const keys = columns[at.column].cards.map(c => c.key);
  return { status: at.status, keys: [...keys.slice(at.index + 1), ...keys.slice(0, at.index).reverse()] };
}

// The key of the card that follows a card with these `neighbours` that is gone.
export function successor(columns, near) {
  const left = columns.find(c => c.status === near?.status)?.cards ?? [];
  return near?.keys.find(key => left.some(c => c.key === key)) ?? columns.flatMap(c => c.cards)[0]?.key;
}

// The part of the state that a change of the cards decides: the current card is the same
// one, a new one (`sought`), or the successor. A board that opens starts at the card that
// the list had, else at that of the selected task.
export function placeCard(state) {
  const { listed, opens, cursor, sought, near, model } = state, columns = boardColumns(state), project = projectId(state);
  // A failed read says nothing about the cards.
  if (!columns.length) return {};
  const cards = columns.flatMap(c => c.cards), has = key => cards.some(c => c.key === key);
  const start = () => opens?.project === project && has(opens.key) ? opens.key : has(model.selectedCard) ? model.selectedCard : cards[0]?.key;
  const same = listed === project, found = same && has(sought);
  const key = (found ? sought : !same ? start() : has(cursor) ? cursor : successor(columns, near)) ?? null;
  return { listed: project, opens: null, sought: same && !found ? sought : null, cursor: key, top: key, near: neighbours(columns, key) };
}
