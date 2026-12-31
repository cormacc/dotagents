// `ot edit` in an editor window, or in a terminal inside a dialog.
import { hc, notify, openOverlay } from "herdr";
import { projectPlace } from "./board-state.js";
import { ot, runIn } from "./ot.js";
import { remoteOt } from "./state.js";

// The address of the editor's terminal, or null when there is none. It ends with the
// editor, and the dialog closes when it ends. A window of this computer does not reach
// the files of another machine.
export async function openEditor(args, project) {
  const { machine, root } = projectPlace(project);
  if (!machine) {
    const { model, reason } = await runIn(project, ["edit", ...args, "--window"]);
    if (reason) notify({ title: "Org tasks", body: `Cannot open the editor: ${reason}`, level: "error" });
    if (reason || model.opened) return null;
  }
  const all = ["edit", ...args, "--root", root];
  const argv = machine ? remoteOt(all).flat() : [ot(), ...all];
  const on = machine ? ["--on", machine] : [];
  const r = await hc(["run", "--json", "--bg", "--no-parent", "--rm", ...on, "--cwd", root, "--", ...argv])
    .catch(e => ({ code: 127, stdout: "", stderr: String(e?.message ?? e) }));
  let address = null;
  try { address = JSON.parse(r.stdout)?.address; } catch { /* reported below */ }
  if (r.code !== 0 || !address) {
    notify({ title: "Org tasks", body: `Could not start ot: ${(r.stderr || r.stdout).trim()}`, level: "error" });
    return null;
  }
  openOverlay({ kind: "dialog", modal: true, width: 0.8, height: 0.8,
                layout: { type: "block", content: { terminal: address } } });
  return address;
}
