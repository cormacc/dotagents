import assert from "node:assert/strict";
import { execFileSync } from "node:child_process";
import { mkdirSync, mkdtempSync, readFileSync, rmSync, writeFileSync } from "node:fs";
import { dirname, join } from "node:path";
import { fileURLToPath } from "node:url";
import { runOverlayRetitle } from "./retitle.ts";
import { TasksOverlay } from "./overlay.ts";
import { otRetitleTask } from "./ot.ts";
import { loadTasks } from "./index.ts";

const here = dirname(fileURLToPath(import.meta.url));
const repo = execFileSync("git", ["rev-parse", "--show-toplevel"], { cwd: here, encoding: "utf8" }).trim();
mkdirSync(join(repo, ".tmp"), { recursive: true });
const root = mkdtempSync(join(repo, ".tmp", "retitle-overlay-"));
const id = "11111111-1111-4111-8111-111111111111";
const path = join(root, "TASKS.org");
const content = `* Tasks\n\n** TODO [#B] Old title :tag:\n:PROPERTIES:\n:CUSTOM_ID: ${id}\n:END:\nBody text\n`;

async function main() {
  writeFileSync(path, content);
  writeFileSync(join(root, "TASKS.local.org"), "#+SELECTED:\n");
  const tasks = (await loadTasks(root)).tasks;
  const task = tasks[0];

  let closed = 0;
  let requested: unknown;
  const overlayArgs = [
    tasks, root, path, { requestRender() {} },
    { fg: (_token: string, text: string) => text, bg: (_token: string, text: string) => text,
      bold: (text: string) => text },
    () => { closed++; },
  ] as unknown as ConstructorParameters<typeof TasksOverlay>;
  overlayArgs[23] = (t) => { requested = t; };
  const overlay = new TasksOverlay(...overlayArgs);
  overlay.handleInput("r");
  assert.equal(requested, task, "r queues the cursor task for the retitle workflow");
  assert.equal(closed, 1, "the overlay closes before Pi's editor opens");
  assert.ok(overlay.render(400).some((line) => line.includes("r retitle")), "the footer names the key");

  let writes = 0;
  let prefill: string | undefined;
  for (const answer of [undefined, "", "   ", " Old title "]) {
    const retitled = await runOverlayRetitle({
      task,
      edit: async (_title, value) => { prefill = value; return answer; },
      retitle: async () => { writes++; },
    });
    assert.equal(retitled, false, JSON.stringify(answer));
  }
  assert.equal(prefill, "Old title", "the editor opens with the current title");
  assert.equal(writes, 0, "cancelled, blank or unchanged titles never dispatch a write");
  assert.equal(readFileSync(path, "utf8"), content);

  const retitled = await runOverlayRetitle({
    task,
    edit: async () => " New title ",
    retitle: (taskId, summary) => {
      assert.equal(taskId, id);
      assert.equal(summary, "New title");
      return otRetitleTask(taskId, summary, { root });
    },
  });
  assert.equal(retitled, true);
  const after = readFileSync(path, "utf8");
  assert.ok(after.includes("** TODO [#B] New title :tag:\n"), after);
  assert.ok(after.includes("Body text"));

  await assert.rejects(runOverlayRetitle({
    task: (await loadTasks(root)).tasks[0],
    edit: async () => "* bad",
    retitle: (taskId, summary) => otRetitleTask(taskId, summary, { root }),
  }), /must not start with '\*'/);
  console.log("ok - retitle key, cancellation, prefill, ot retitle write and validation error");
}

main()
  .catch((err) => { console.error(err); process.exitCode = 1; })
  .finally(() => rmSync(root, { recursive: true, force: true }));
