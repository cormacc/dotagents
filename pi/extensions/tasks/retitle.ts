import { getTaskId, type Task } from "./parser.ts";

/**
 * Ask for a new title through Pi's editor, prefilled with the current one, then
 * delegate the sole write to `retitle` (`ot retitle`), which validates the title.
 * Returns false when the user cancels or leaves the title unchanged.
 */
export async function runOverlayRetitle(options: {
  task: Task;
  edit: (title: string, prefill: string) => Promise<string | undefined>;
  retitle: (id: string, summary: string) => Promise<unknown>;
}): Promise<boolean> {
  const { task, edit, retitle } = options;
  const id = getTaskId(task);
  if (!id) throw new Error("Cannot retitle a task without a :CUSTOM_ID:.");
  const summary = (await edit("Retitle task", task.summary))?.trim();
  if (!summary || summary === task.summary.trim()) return false;
  await retitle(id, summary);
  return true;
}
