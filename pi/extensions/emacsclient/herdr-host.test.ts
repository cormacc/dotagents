/**
 * Tests for the /review Herdr tab host, with a fake exec.
 */
import assert from "node:assert/strict";
import { createHerdrTabHost, herdrRuntime } from "./herdr-host.ts";

let passed = 0;
let failed = 0;
async function test(name: string, fn: () => Promise<void> | void) {
  try {
    await fn();
    passed++;
    console.log(`ok - ${name}`);
  } catch (err) {
    failed++;
    console.log(`not ok - ${name}\n  ${(err as Error).stack?.split("\n").join("\n  ")}`);
  }
}

type Reply = { stdout?: string; stderr?: string; code?: number };
function fakeExec(replies: Record<string, Reply> = {}) {
  const calls: string[][] = [];
  const exec = async (cmd: string, args: string[]) => {
    calls.push([cmd, ...args]);
    const key = Object.keys(replies).find((k) => [cmd, ...args].join(" ").startsWith(k));
    const r = key ? replies[key] : {};
    return { stdout: r.stdout ?? "", stderr: r.stderr ?? "", code: r.code ?? 0 };
  };
  return { exec, calls };
}

await test("the runtime: hc wins, then HERDR_ENV=1, else none", () => {
  assert.equal(herdrRuntime({ HC_TERMINAL_ID: "t2", HERDR_ENV: "1" }), "hc");
  assert.equal(herdrRuntime({ HERDR_ENV: "1" }), "tui");
  assert.equal(herdrRuntime({ HERDR_ENV: "0" }), null);
  assert.equal(herdrRuntime({}), null);
});

await test("no host outside Herdr or without emacs-tab", () => {
  const { exec } = fakeExec();
  assert.equal(createHerdrTabHost({ env: {}, exec, emacsTab: "/e", tabSuffix: "a" }), undefined);
  assert.equal(createHerdrTabHost({ env: { HERDR_ENV: "1" }, exec, emacsTab: null, tabSuffix: "a" }), undefined);
  assert.ok(createHerdrTabHost({ env: { HERDR_ENV: "1" }, exec, emacsTab: "/e", tabSuffix: "a" }), "positive control");
});

await test("open runs emacs-tab with a unique name, the runtime and the elisp", async () => {
  const f = fakeExec({ "/e": { stdout: '{"ok":true,"result":{"created":true}}\n' } });
  const host = createHerdrTabHost({ env: { HC_TERMINAL_ID: "t2" }, exec: f.exec, emacsTab: "/e", tabSuffix: "ab12" })!;
  assert.deepEqual(await host.open("(pi-review-start)"), { success: true, data: null });
  assert.deepEqual(f.calls[0], ["/e", "pi-review-ab12", "--runtime", "hc", "--format", "json", "--", "(pi-review-start)"]);
});

await test("open reports the emacs-tab error message, else stderr", async () => {
  const fail = fakeExec({ "/e": { stdout: '{"ok":false,"error":{"code":2,"message":"no Herdr workspace"}}', code: 2 } });
  const host = createHerdrTabHost({ env: { HERDR_ENV: "1" }, exec: fail.exec, emacsTab: "/e", tabSuffix: "a" })!;
  assert.deepEqual(await host.open("x"), { success: false, error: "no Herdr workspace" });
  const crash = fakeExec({ "/e": { stderr: "bb: not found\n", code: 127 } });
  const host2 = createHerdrTabHost({ env: { HERDR_ENV: "1" }, exec: crash.exec, emacsTab: "/e", tabSuffix: "a" })!;
  assert.deepEqual(await host2.open("x"), { success: false, error: "bb: not found" });
});

await test("focusPi: herdr-app focuses pi's terminal; the TUI focuses pi's tab", async () => {
  const hc = fakeExec();
  await createHerdrTabHost({ env: { HC_TERMINAL_ID: "t2" }, exec: hc.exec, emacsTab: "/e", tabSuffix: "a" })!.focusPi();
  assert.deepEqual(hc.calls, [["herdr-app", "do", "pane.focus", '{"terminal":"t2"}']]);

  const tui = fakeExec({ "/hb pane get p1": { stdout: '{"result":{"pane":{"pane_id":"p1","tab_id":"w1:t3"}}}' } });
  const env = { HERDR_ENV: "1", HERDR_PANE_ID: "p1", HERDR_BIN_PATH: "/hb" };
  await createHerdrTabHost({ env, exec: tui.exec, emacsTab: "/e", tabSuffix: "a" })!.focusPi();
  assert.deepEqual(tui.calls, [["/hb", "pane", "get", "p1"], ["/hb", "tab", "focus", "w1:t3"]]);
});

console.log(`# ${passed} passed, ${failed} failed`);
if (failed > 0) process.exit(1);
