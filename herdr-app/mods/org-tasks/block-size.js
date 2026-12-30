// The height of the widget's block, which the layout keeps: a weight while the board
// shows, the px of the rows while it is compact.
import { layout, run, setShared, settings, shared } from "herdr";
import { heightShare, sameShare, savedShare, shareWeight } from "./board-state.js";
import { block, blockPx, isExpanded, live, windowShape } from "./host.js";
import { fitHeight } from "./state.js";
import { RELEASED } from "./store.js";

// Vertical padding around the rows, px at zoom 1.
export const PAD_Y = 6;
// How far a drag of the compact widget's border goes, px, before it expands.
const PULL = 48;
// The board's share of the height for each window shape, kept across restarts.
const SHARES = "org-tasks.board-shares";

const resize = size => run("layout.resize", { id: block(), ...size });

// Give the block the share saved for the window's shape, and return it.
function applyShare() {
  const share = savedShare(shared(SHARES), windowShape());
  resize({ weight: shareWeight(layout(), share) });
  return share;
}

// Show a hidden widget as the board. The button copy does this for the widget,
// which gets no command while it is hidden; a shown one gets the same command.
export function openHidden() {
  if (live()) return;
  run("layout.show", { id: block() });
  if (!isExpanded()) applyShare();
}

export class BlockSize {
  constructor(state) {
    this.state = state;
  }

  // Expand to the board or collapse to the rows.
  toggle(cx) {
    if (!isExpanded()) this.state.update(cx, { share: applyShare() });
    // The compact rows then fit the block to their height.
    else resize({ px: this.state.px ?? 64 });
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
    if (this.state.expanded) this.keepShare(cx);
    else this.keepFit(cx);
  }

  // Each mode has its own `ot` command, so the model of the other one goes.
  adoptMode(cx) {
    const expanded = isExpanded();
    if (expanded !== this.state.expanded)
      this.state.update(cx, { expanded, settled: false, model: null, busy: null, missed: true, ...RELEASED });
  }

  // Keep a dragged height for this window shape, and give the board the height of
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

  // The compact block fits its rows; a long pull of its border opens the board.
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
