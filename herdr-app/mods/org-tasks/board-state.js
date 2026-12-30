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
  return model?.memory && model.columns ? arrange(model.columns, id => writes.filter(r => r.key === cardKey(project, id)).at(-1)?.change) : [];
}

// The card `id` as the board draws it, `{ status, card }`, or null.
export function findCard(columns, id) {
  for (const { status, cards } of columns) {
    const card = cards.find(c => c.id === id);
    if (card) return { status, card };
  }
  return null;
}
