// Runs of `ot`, here or on another machine.
import { exec, home, props, readTextFile } from "herdr";
import { projectPlace } from "./board-state.js";
import { missingRemote, parse, remoteOt } from "./state.js";

// Layout props may name the local `ot` executable. The default is the
// home-installed skill script by absolute path, like the quota mod's `oh`: a
// desktop-started app's PATH can omit the user's shell PATH additions.
// Another machine always runs its own home-installed `ot` (`remoteOt`).
export const ot = () => props()?.ot ?? home() + "/.agents/skills/org-tasks/scripts/ot";
export const COMPACT = ["compact", "--format", "json"];
// The command that reads what each mode of the widget shows.
export const READS = { compact: COMPACT, board: ["board", "--format", "json"], tree: ["tree", "--format", "json"] };

// A start failure is reported as not installed only when the file is absent;
// a failed check is not proof of absence.
async function runLocal(args, dir, path) {
  return exec(path, args, { cwd: dir })
    .catch(async e => await readTextFile(path).then(text => text === null, () => false)
      ? { missing: path }
      : { code: 127, stdout: "", stderr: String(e?.message ?? e) });
}

// A rejection here means the machine or its folder could not be reached.
async function runRemote(args, dir, machine) {
  const [command, argv] = remoteOt(args);
  const result = await exec(command, argv, { cwd: dir, on: machine })
    .catch(e => ({ code: 127, stdout: "", stderr: `${machine}: ${String(e?.message ?? e)}` }));
  const missing = missingRemote(result);
  return missing ? { missing: `${machine}:${missing}` } : result;
}

// The result of `ot` with `args` in a project's folder; it never rejects.
export const runOt = (args, dir, machine, path = ot()) => machine ? runRemote(args, dir, machine) : runLocal(args, dir, path);

// The model or the reason of `ot` with `args`, and `words` that can look like options,
// in `project` (a `projectId`). Without `--root`, `ot` uses a parent project when this
// one is gone.
export async function runIn(project, args, words = [], path = ot()) {
  const { machine, root } = projectPlace(project);
  return parse(await runOt([...args, "--root", root, "--format", "json", ...(words.length ? ["--", ...words] : [])], root, machine, path));
}
