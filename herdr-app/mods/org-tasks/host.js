// What the app says about the widget's block and window at this moment.
import { layout, props, setShared, settings, shared, window } from "herdr";
import { expanded, findNode, nodeShown } from "./board-state.js";

// The block that holds the widget, which it sizes to its rows.
export const block = () => props()?.block ?? "org-tasks";
export const zoom = () => settings()?.zoom || 1;
export const isExpanded = () => expanded(layout(), block());
export const blockPx = () => findNode(layout(), block())?.size?.px;

// The copy in the popover's dialog, which is not a block of the layout.
export const popover = () => props()?.part === "popover";

// Event positions and sizes are window px; this gives them as px at zoom 1.
export const scaled = box => Object.fromEntries(["x", "y", "width", "height"].filter(k => k in box).map(k => [k, box[k] / zoom()]));

// Keep the size of the board or the list.
export const recordSize = (state, cx, size) => state.update(cx, { size: scaled(size) });

// Which view the expanded widget shows, "board" or "tree", kept across restarts.
const VIEW = "org-tasks.view";
export const view = () => shared(VIEW) === "tree" ? "tree" : "board";
export const setView = name => setShared(VIEW, name);

// False while the block is hidden, although the window shows. The app sends no
// command to a hidden copy, so it runs nothing.
export const live = () => popover() || nodeShown(layout(), block()) !== false;
export const shown = () => live() && Boolean(window()?.visible);

export const windowShape = () => {
  const { width, height } = globalThis.window.viewport_size();
  return width < height ? "portrait" : "landscape";
};
