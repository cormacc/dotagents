// `ot edit` in a terminal inside a dialog.
import { hc, notify, openOverlay } from "herdr";
import { projectPlace } from "./board-state.js";
import { ot } from "./ot.js";
import { remoteOt } from "./state.js";

// The address of the terminal, or null when it did not start. It ends with the
// editor, and the dialog closes when it ends.
export async function openEditor(args, project) {
  const { machine, root } = projectPlace(project);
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
