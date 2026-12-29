import assert from "node:assert/strict";
import { existsSync, mkdirSync, mkdtempSync, readFileSync, rmSync, writeFileSync } from "node:fs";
import { tmpdir } from "node:os";
import { join, resolve } from "node:path";
import { startDelivery } from "./delivery.ts";
import { ACCOUNTED_SUFFIX, newUsage, registerUsageReport, reportPath, sessionTotals, USAGE_SUFFIX, writeReport, zero } from "./usage.ts";

const usage = (input: number, output: number, total: number) => ({ ...zero(), input, output, totalTokens: input + output, cost: { ...zero().cost, input: total / 2, output: total / 2, total } });
const assistant = (provider: string, model: string, u: unknown) => ({ type: "message", message: { role: "assistant", provider, model, usage: u } });
const envelope = (task: string, status = "COMPLETE") =>
  `--- HERDR RESULT v1 ---\nCHILD: child-${task}\nTASK: ${task}\nRESULT: /x/${task}.result\nWORK-ROOT: /x\nSTATUS: ${status}\nSUMMARY: s\n--- END HERDR RESULT ---\n`;

async function main() {
  // Totals: assistant messages and usage entries per provider/model; other entries count nothing.
  const totals = sessionTotals([
    assistant("anthropic", "opus", usage(10, 5, 0.2)),
    assistant("anthropic", "opus", usage(1, 1, 0.02)),
    { type: "usage", kind: "subagent", provider: "openai", model: "gpt", usage: usage(3, 0, 0.1) },
    { type: "message", message: { role: "user", content: "hi" } },
    { type: "compaction", summary: "x" },
  ]);
  assert.deepEqual(Object.keys(totals).sort(), ["anthropic/opus", "openai/gpt"]);
  assert.equal(totals["anthropic/opus"].totalTokens, 17);
  assert.equal(totals["anthropic/opus"].cost.total, 0.22);

  // Item paths map to one sidecar per publication path.
  assert.equal(reportPath("/r/a-b.result"), `/r/a-b.result${USAGE_SUFFIX}`);
  assert.equal(reportPath("/r/a-b.result.3"), `/r/a-b.result${USAGE_SUFFIX}`);

  // Differences: only growth is added, per session and model.
  const before = { sessions: { s1: { "p/m": usage(10, 0, 1) } } };
  const after = { sessions: { s1: { "p/m": usage(15, 0, 1.5) }, s2: { "p/m": usage(2, 0, 0.2) } } };
  assert.deepEqual(newUsage(after, before).map((a) => [a.key, a.usage.totalTokens]), [["p/m", 5], ["p/m", 2]]);
  assert.deepEqual(newUsage(before, after), []);

  const root = resolve(mkdtempSync(join(tmpdir(), "oh-usage-")));
  try {
    // Child side: no publication path, no report; with one, each assistant message_end writes totals that include it.
    const handlers = new Map<string, (event: any, ctx: any) => void>();
    const fakeOn = { on: (name: string, fn: any) => { handlers.set(name, fn); } };
    registerUsageReport(fakeOn as any, {});
    assert.equal(handlers.size, 0);
    const result = join(root, "task-child.result");
    registerUsageReport(fakeOn as any, { HERDR_ORCH_RESULT: result });
    const stored = [assistant("p", "m", usage(4, 0, 0.4))];
    let context: any = { tokens: 150, contextWindow: 200, percent: 75 };
    const ctx = { getContextUsage: () => context, sessionManager: { getSessionId: () => "s1", getEntries: () => [...stored] } };
    handlers.get("message_end")!({ message: { role: "assistant", provider: "p", model: "m", usage: usage(6, 0, 0.6) } }, ctx);
    const report = JSON.parse(readFileSync(`${result}${USAGE_SUFFIX}`, "utf8"));
    assert.equal(report.sessions.s1["p/m"].totalTokens, 10);
    assert.equal(report.context.percent, 75);
    context = undefined;
    handlers.get("turn_end")!({}, ctx);
    assert.equal(JSON.parse(readFileSync(`${result}${USAGE_SUFFIX}`, "utf8")).context, null);
    // Another session's report in the same file survives a write.
    writeReport(`${result}${USAGE_SUFFIX}`, "s0", { "p/m": usage(1, 0, 0.1) });
    handlers.get("message_end")!({ message: { role: "user" } }, ctx);
    assert.deepEqual(Object.keys(JSON.parse(readFileSync(`${result}${USAGE_SUFFIX}`, "utf8")).sessions).sort(), ["s0", "s1"]);

    // Parent side: delivery adds the child's new usage once per item, persisted per parent session.
    const dir = join(root, ".tmp", "herdr-orch");
    mkdirSync(join(dir, "ledger"), { recursive: true });
    const sessionFile = join(root, "parent.jsonl");
    writeFileSync(sessionFile, "");
    writeFileSync(join(dir, "ledger", "t1.json"), JSON.stringify({ task: "t1", "parent-session": sessionFile }));
    const appended: any[] = [];
    const pi = { sendMessage: () => {}, appendUsage: (r: any) => { appended.push(r); } };
    const start = () => startDelivery(pi as any, { cwd: root, sessionManager: { getSessionFile: () => sessionFile } } as any,
      { env: { HERDR_ENV: "1", ORCH_ASSIGNMENT_ROOT: root }, pollMs: 60_000, watchDir: () => undefined });
    const base = join(dir, "t1-c.result");
    writeReport(`${base}${USAGE_SUFFIX}`, "s1", { "anthropic/opus": usage(100, 20, 1) });
    writeFileSync(base, envelope("t1", "WAITING"));
    const d = start()!;
    assert.equal(appended.length, 1);
    assert.deepEqual({ ...appended[0], usage: undefined }, { kind: "subagent", provider: "anthropic", model: "opus", usage: undefined, note: "child-t1" });
    assert.equal(appended[0].usage.totalTokens, 120);
    assert.ok(existsSync(`${sessionFile}${ACCOUNTED_SUFFIX}`));
    // A later item adds only the growth.
    writeReport(`${base}${USAGE_SUFFIX}`, "s1", { "anthropic/opus": usage(130, 20, 1.3) });
    writeFileSync(`${base}.2`, envelope("t1"));
    d.scan();
    assert.equal(appended.length, 2);
    assert.equal(appended[1].usage.totalTokens, 30);
    assert.ok(Math.abs(appended[1].usage.cost.total - 0.3) < 1e-9);
    d.stop();
    // A restarted parent session reads what it already added: a new item with no new usage adds nothing.
    writeFileSync(`${base}.3`, envelope("t1"));
    start()!.stop();
    assert.equal(appended.length, 2);
    // A continued round reports beside the first round's result, whose path the child still holds.
    writeFileSync(join(dir, "ledger", "t1.json"), JSON.stringify({ task: "t1", "parent-session": sessionFile, result: base }));
    writeFileSync(join(dir, "ledger", "t1b.json"), JSON.stringify({ task: "t1b", "parent-session": sessionFile, continues: "t1", result: join(dir, "t1b-c.result") }));
    writeReport(`${base}${USAGE_SUFFIX}`, "s1", { "anthropic/opus": usage(140, 20, 1.4) });
    writeFileSync(join(dir, "t1b-c.result"), envelope("t1b"));
    start()!.stop();
    assert.equal(appended.length, 3);
    assert.equal(appended[2].usage.totalTokens, 10);
    // A non-Pi child writes no report; its item adds nothing.
    writeFileSync(join(dir, "ledger", "t2.json"), JSON.stringify({ task: "t2", "parent-session": sessionFile }));
    writeFileSync(join(dir, "t2-c.result"), envelope("t2"));
    start()!.stop();
    assert.equal(appended.length, 3);
  } finally {
    rmSync(root, { recursive: true, force: true });
  }
  console.log("usage.test.ts: ok");
}

main().catch((e) => { console.error(e); process.exit(1); });
