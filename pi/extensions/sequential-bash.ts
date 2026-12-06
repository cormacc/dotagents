/**
 * Sequential bash: re-registers the built-in `bash` tool with
 * `executionMode: "sequential"`.
 *
 * Pi runs the tool calls of one assistant message in parallel unless one of
 * them is sequential; then it runs the whole batch in source order. An agent
 * that batches "edit a file" with "grep it", or "write a script" with "run
 * it", expects that order, and a parallel run can read the old file or lose a
 * `sed -i` change. Built-in `edit` and `write` already queue per file, so bash
 * is the remaining overlap. See design/log/2026-11-04-parallel-file-guard.org.
 */

import {
  createBashToolDefinition,
  type ExtensionAPI,
  SettingsManager,
} from "@earendil-works/pi-coding-agent";

/** The built-in definition, made sequential; shell settings are read per call, as Pi does. */
export function sequentialBash(pi: Pick<ExtensionAPI, "getSettings">, cwd: string) {
  const base = createBashToolDefinition(cwd);
  return {
    ...base,
    executionMode: "sequential" as const,
    execute: (...args: Parameters<typeof base.execute>) => {
      // inMemory reuses Pi's own normalisation of shellPath (for example a leading ~).
      const settings = SettingsManager.inMemory(pi.getSettings());
      const tool = createBashToolDefinition(cwd, {
        shellPath: settings.getShellPath(),
        commandPrefix: settings.getShellCommandPrefix(),
      });
      return tool.execute(...args);
    },
  };
}

export default function (pi: ExtensionAPI) {
  pi.registerTool(sequentialBash(pi, process.cwd()));
}
