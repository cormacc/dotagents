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

// Is node `id` shown? False when it or a node around it is hidden, null when
// the layout does not have it.
export function nodeShown(node, id) {
  if (!node) return null;
  if (node.id === id) return !node.hidden;
  for (const child of node.children ?? []) {
    const shown = nodeShown(child, id);
    if (shown !== null) return shown && !node.hidden;
  }
  return null;
}

// The layout node `id`, or null.
export function findNode(node, id) {
  if (!node || node.id === id) return node ?? null;
  for (const child of node.children ?? []) {
    const found = findNode(child, id);
    if (found) return found;
  }
  return null;
}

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
