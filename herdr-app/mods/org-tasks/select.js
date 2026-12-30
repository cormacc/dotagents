// Selection of a task in `ot tui`, in a terminal inside a dialog.
import { hc, notify, openOverlay } from "herdr";
import { COMPACT, ot, runOt } from "./ot.js";
import { parse, remoteOt } from "./state.js";

export async function selectTask(cx, state, project) {
  const { dir, machine, pin } = state;
  if (!dir) {
    notify({ title: "Org tasks", body: state.reason ?? "No project", level: "info" });
    return;
  }
  if (pin) {
    // Check again at selection time: memory may disappear between refreshes.
    const { reason } = parse(await runOt(COMPACT, dir, machine), pin);
    if (pin !== state.pin) return;
    if (reason) {
      notify({ title: "Org tasks", body: `Cannot select pinned tasks: ${reason}`, level: "info" });
      project.reload(cx);
      return;
    }
  }
  // A detached terminal ends with `ot`, and the overlay closes when it ends.
  const args = pin ? ["tui", "--root", pin.root] : ["tui"];
  const argv = machine ? remoteOt(args).flat() : [ot(), ...args];
  const on = machine ? ["--on", machine] : [];
  const r = await hc(["run", "--json", "--bg", "--no-parent", "--rm", ...on, "--cwd", dir, "--", ...argv])
    .catch(e => ({ code: 127, stdout: "", stderr: String(e?.message ?? e) }));
  let address = null;
  try { address = JSON.parse(r.stdout)?.address; } catch { /* reported below */ }
  if (r.code !== 0 || !address) {
    notify({ title: "Org tasks", body: `Could not start ot: ${(r.stderr || r.stdout).trim()}`, level: "error" });
    return;
  }
  openOverlay({ kind: "dialog", modal: true, width: 0.8, height: 0.8,
                layout: { type: "block", content: { terminal: address } } });
}
