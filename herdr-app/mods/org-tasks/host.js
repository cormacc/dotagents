// What the app says about the widget's block and window at this moment.
import { layout, props, settings, window } from "herdr";
import { expanded, findNode, nodeShown } from "./board-state.js";

// The block that holds the widget, which it sizes to its rows.
export const block = () => props()?.block ?? "org-tasks";
export const zoom = () => settings()?.zoom || 1;
export const isExpanded = () => expanded(layout(), block());
export const blockPx = () => findNode(layout(), block())?.size?.px;

// False while the block is hidden, although the window shows. The app sends no
// command to a hidden copy, so it runs nothing.
export const live = () => nodeShown(layout(), block()) !== false;
export const shown = () => live() && Boolean(window()?.visible);

export const windowShape = () => {
  const { width, height } = globalThis.window.viewport_size();
  return width < height ? "portrait" : "landscape";
};
