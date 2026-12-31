// What the widget shows, and the height of its block, which the layout keeps: a weight
// while the board or the list shows, the px of the rows while it is compact.
import { layout, run, setShared, settings, shared } from "herdr";
import { heightShare, sameShare, savedShare, shareWeight } from "./board-state.js";
import { block, blockPx, isExpanded, live, setView, view, windowShape } from "./host.js";
import { takeOver } from "./popover.js";
import { fitHeight } from "./state.js";
import { RELEASED, STALE } from "./store.js";

// Vertical padding around the rows, px at zoom 1.
export const PAD_Y = 6;
// How far a drag of the compact widget's border goes, px, before it expands.
const PULL = 48;
// The expanded widget's share of the height for each window shape, kept across restarts.
const SHARES = "org-tasks.board-shares";

const resize = size => run("layout.resize", { id: block(), ...size });

// Give the block the share saved for the window's shape, and return it.
function applyShare() {
  const share = savedShare(shared(SHARES), windowShape());
  resize({ weight: shareWeight(layout(), share) });
  return share;
}

// The button copy opened the widget, and the widget has not taken the keyboard yet.
let opened = false;

// Show a hidden widget with the view `name`. The button copy does this for the widget,
// which gets no command while it is hidden, and does not exist before it first shows.
export function openHidden(name) {
  if (live()) return;
  setView(name);
  opened = true;
  run("layout.show", { id: block() });
  if (!isExpanded()) applyShare();
}

export class BlockSize {
  constructor(state) {
    this.state = state;
  }

  // Show the view `name`, or collapse the widget when it shows that one.
  toggle(cx, name) {
    if (isExpanded() && view() === name) this.collapse();
    else this.open(cx, name);
  }

  open(cx, name = view()) {
    if (name !== view()) setView(name);
    this.state.update(cx, { wantsKeys: true });
    if (!isExpanded()) this.state.update(cx, { share: applyShare() });
  }

  // The compact rows then fit the block to their height.
  collapse() {
    if (isExpanded()) resize({ px: this.state.px ?? 64 });
  }

  // Size the block to the rows shown. The layout's px are at zoom 1.
  fit(cx, height) {
    const px = fitHeight(height, PAD_Y, settings()?.zoom);
    if (px === this.state.px) return;
    this.state.update(cx, { px, settled: false });
    resize({ px });
  }

  // Follow the size that the layout has, which a click, a key, a drag of the border,
  // a turn of the window or a restart sets.
  sync(cx) {
    this.adoptMode(cx);
    if (opened && this.state.mode !== "compact") {
      opened = false;
      this.state.update(cx, { wantsKeys: true });
    }
    if (this.state.mode !== "compact") this.keepShare(cx);
    else this.keepFit(cx);
  }

  // Each mode has its own `ot` command, so the model of the other one goes.
  adoptMode(cx) {
    const mode = isExpanded() ? view() : "compact", handed = takeOver(mode);
    // The old rows go until a read has placed the cursor.
    if (handed) this.state.update(cx, { model: null, listed: null, cursor: null, opens: handed, ...STALE });
    const { listed, top, opens } = this.state;
    // The list and the board have one cursor, which starts again after the compact rows.
    if (mode !== this.state.mode)
      this.state.update(cx, { mode, settled: false, model: null, listed: null, revealed: null, ...STALE, ...RELEASED,
                              opens: mode === "compact" ? null : listed ? { project: listed, key: top } : opens });
  }

  // Keep a dragged height for this window shape, and give the widget the height of
  // the new shape when the window turns.
  keepShare(cx) {
    const shape = windowShape(), share = heightShare(layout(), block());
    if (shape !== this.state.shape) this.state.update(cx, { shape, share: applyShare() });
    // Until the layout has the applied share, another one is only an old one.
    if (this.state.share !== null) {
      if (sameShare(share, this.state.share)) this.state.update(cx, { share: null });
    } else if (!sameShare(share, savedShare(shared(SHARES), shape)))
      setShared(SHARES, { ...shared(SHARES), [shape]: share });
  }

  // The compact block fits its rows; a long pull of its border expands it.
  keepFit(cx) {
    const { px, settled } = this.state, now = blockPx();
    if (px === null || now === undefined) return;
    // Until the layout has the last fit, another size is only an old one.
    if (now === px) this.state.update(cx, { settled: true });
    else if (settled) {
      this.state.update(cx, { settled: false });
      if (now > px + PULL) this.state.update(cx, { share: applyShare() });
      else resize({ px });
    }
  }
}
