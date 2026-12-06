#!/usr/bin/env tsx
/** Unit tests for the /review flow with injected git, Emacs and file-system fakes. */

import assert from "node:assert/strict";
import { mkdtempSync, readFileSync, rmSync, writeFileSync } from "node:fs";
import { tmpdir } from "node:os";
import { join } from "node:path";
import { fileURLToPath } from "node:url";
import {
  defaultScope,
  pollForStatus,
  runReview,
  scopeCompletions,
  startElisp,
  tabStartElisp,
  type HerdrTabHost,
  type ReviewDeps,
} from "./review.ts";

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

interface GitRepo {
  dirty?: boolean;
  /** Scopes whose `git diff --quiet` reports changes. */
  changed?: string[];
  noRepo?: boolean;
}

function fakeDeps(repo: GitRepo, overrides: Partial<ReviewDeps> = {}) {
  const calls: string[] = [];
  const files = new Map<string, string>();
  const removed: string[] = [];
  const exec: ReviewDeps["exec"] = async (_cmd, args) => {
    const a = args.slice(2).join(" ");
    calls.push(`git ${a}`);
    const ok = (stdout = "") => ({ stdout, stderr: "", code: 0 });
    const no = () => ({ stdout: "", stderr: "", code: 1 });
    if (a === "rev-parse --show-toplevel") return repo.noRepo ? no() : ok("/repo");
    if (a === "status --porcelain") return ok(repo.dirty ? " M a.txt" : "");
    if (a.startsWith("symbolic-ref")) return no();
    if (a === "rev-parse --verify --quiet main") return ok("abc");
    if (a === "rev-parse --verify --quiet HEAD~1") return ok("def");
    if (a === "merge-base main HEAD") return ok("base123");
    if (a.startsWith("diff --quiet")) {
      const scope = a === "diff --quiet HEAD" ? "git-diff" : a === "diff --quiet HEAD~1 HEAD" ? "last-commit" : "branch";
      return (repo.changed ?? []).includes(scope) ? no() : ok();
    }
    return no();
  };
  const deps: ReviewDeps = {
    exec,
    ensureServer: async () => { calls.push("ensureServer"); return true; },
    eval: async (elisp) => { calls.push(`eval ${elisp}`); return { success: true, data: null }; },
    openFrame: async (elisp) => { calls.push(`openFrame ${elisp}`); return { success: true, data: ":started" }; },
    elispPath: "/ext/elisp/pi-review.el",
    makeTempDir: async () => "/tmp/pi-review-x",
    writeFile: async (path, content) => { files.set(path, content); },
    readFile: async (path) => files.get(path) ?? "",
    removeDir: async (path) => { removed.push(path); },
    waitForStatus: async () => "done",
    hasDisplay: () => true,
    fileExists: async (path) => path === "/repo/docs/plan.org",
    ...overrides,
  };
  const ui = {
    notices: [] as [string, string | undefined][],
    editor: undefined as string | undefined,
    notify(message: string, type?: "info" | "warning" | "error") { this.notices.push([message, type]); },
    setEditorText(text: string) { this.editor = text; },
  };
  return { deps, ui, calls, files, removed };
}

const notes = "/tmp/pi-review-x/notes.org";
const signal = () => new AbortController().signal;

await test("the default scope: dirty tree, then branch changes, then last commit", async () => {
  assert.equal(await defaultScope(fakeDeps({ dirty: true }).deps, "/repo"), "git-diff");
  assert.equal(await defaultScope(fakeDeps({ changed: ["branch"] }).deps, "/repo"), "branch");
  assert.equal(await defaultScope(fakeDeps({}).deps, "/repo"), "last-commit");
});

await test("done with notes stages the prompt, never sends it, and deletes the notes file", async () => {
  const f = fakeDeps({ dirty: true, changed: ["git-diff"] }, {
    waitForStatus: async (path) => {
      f.files.set(path, `${f.files.get(path)}* FIX a.txt:2 (added)\nRename\n`.replace("pending", "done"));
      return "done";
    },
  });
  assert.equal(await runReview("", "/repo/sub", f.ui, f.deps, signal()), "staged");
  assert.match(f.ui.editor!, /^Address each review note below/);
  assert.ok(f.ui.editor!.includes("- [FIX] a.txt:2 (added): Rename"));
  assert.ok(f.ui.editor!.includes("Scope: git-diff\nRepository: /repo"));
  assert.ok(f.files.get(notes)!.startsWith("#+PI_REVIEW_ROOT: /repo\n#+PI_REVIEW_SCOPE: git-diff\n"));
  assert.deepEqual(f.removed, ["/tmp/pi-review-x"]);
  const open = f.calls.find((c) => c.startsWith("openFrame"))!;
  assert.ok(open.includes('(pi-review-start "/repo" "git-diff" "/tmp/pi-review-x/notes.org")'), open);
  assert.ok(f.calls.indexOf("ensureServer") < f.calls.indexOf(open));
});

await test("explicit scopes and a file argument", async () => {
  for (const [arg, scope] of [["last-commit", "last-commit"], [" branch ", "branch"], ["docs/plan.org", "file:docs/plan.org"]]) {
    const f = fakeDeps({ changed: ["last-commit", "branch"] });
    assert.equal(await runReview(arg, "/repo", f.ui, f.deps, signal()), "empty-notes", arg);
    assert.ok(f.calls.some((c) => c.startsWith("openFrame") && c.includes(`"${scope}"`)), `${arg}: ${f.calls.join("|")}`);
  }
  const missing = fakeDeps({});
  assert.equal(await runReview("nope.txt", "/repo", missing.ui, missing.deps, signal()), "error");
  assert.match(missing.ui.notices[0][0], /no such file or scope: nope\.txt/);
});

await test("outcomes that leave the editor unchanged each notify", async () => {
  const cases: [string, GitRepo, Partial<ReviewDeps>, string, RegExp][] = [
    ["empty scope", { dirty: true }, {}, "empty-scope", /no changes in scope git-diff/],
    ["no repository", { noRepo: true }, {}, "error", /need a git repository/],
    ["no display", { changed: ["git-diff"] }, { hasDisplay: () => false }, "no-display", /no graphical display/],
    ["no server", { changed: ["git-diff"] }, { ensureServer: async () => false }, "no-server", /no reachable Emacs server/],
    ["cancelled", { changed: ["git-diff"] }, { waitForStatus: async () => "cancelled" }, "cancelled", /review cancelled/],
    ["done, no notes", { changed: ["git-diff"] }, {}, "empty-notes", /finished with no notes/],
    ["frame error", { changed: ["git-diff"] }, { openFrame: async () => ({ success: false, error: "boom" }) }, "error", /could not open the review: boom/],
    ["empty in Emacs", { changed: ["git-diff"] }, { openFrame: async () => ({ success: true, data: ":empty" }) }, "empty-scope", /no changes in scope git-diff/],
  ];
  for (const [name, repo, overrides, outcome, message] of cases) {
    const f = fakeDeps(repo, overrides);
    assert.equal(await runReview("git-diff", "/repo", f.ui, f.deps, signal()), outcome, name);
    assert.equal(f.ui.editor, undefined, name);
    assert.equal(f.ui.notices.length, 1, name);
    assert.match(f.ui.notices[0][0], message, name);
  }
  const early = fakeDeps({ dirty: true });
  await runReview("git-diff", "/repo", early.ui, early.deps, signal());
  assert.ok(!early.calls.includes("ensureServer"), "an empty scope does not touch Emacs");
});

await test("an abort stops the wait, cancels the Emacs side and deletes the notes", async () => {
  const controller = new AbortController();
  const f = fakeDeps({ changed: ["git-diff"] }, {
    waitForStatus: (path, sig) => pollForStatus(f.deps.readFile, 5)(path, sig),
  });
  const run = runReview("git-diff", "/repo", f.ui, f.deps, controller.signal);
  setTimeout(() => controller.abort(), 30);
  assert.equal(await run, "aborted");
  assert.ok(f.calls.some((c) => c.includes("(pi-review-cancel)")));
  assert.equal(f.ui.editor, undefined);
  assert.deepEqual(f.removed, ["/tmp/pi-review-x"]);
});

await test("pollForStatus waits with no timeout until a final status appears", async () => {
  const dir = mkdtempSync(join(tmpdir(), "pi-review-poll-"));
  try {
    const file = join(dir, "notes.org");
    writeFileSync(file, "#+PI_REVIEW_STATUS: pending\n");
    const wait = pollForStatus(async (p) => readFileSync(p, "utf8"), 5)(file, signal());
    let settled = false;
    wait.then(() => { settled = true; });
    await new Promise((r) => setTimeout(r, 40));
    assert.equal(settled, false, "pending keeps waiting");
    rmSync(file);
    await new Promise((r) => setTimeout(r, 20));
    writeFileSync(file, "#+PI_REVIEW_STATUS: cancelled\n");
    assert.equal(await wait, "cancelled", "a missing file is retried, then the status is read");
    const aborted = new AbortController();
    aborted.abort();
    assert.equal(await pollForStatus(async () => "", 5)(file, aborted.signal), "aborted");
  } finally {
    rmSync(dir, { recursive: true, force: true });
  }
});

await test("startElisp loads pi-review.el only when the feature is absent, and escapes paths", () => {
  const elisp = startElisp('/ext/pi "review".el', "/repo", "file:a b.org", "/tmp/n.org");
  assert.ok(elisp.includes(`(unless (featurep 'pi-review) (load "/ext/pi \\"review\\".el" nil t))`), elisp);
  assert.ok(elisp.includes('(pi-review-start "/repo" "file:a b.org" "/tmp/n.org")'));
  assert.ok(elisp.includes("(when (eq result :empty) (delete-frame))"));
});

function herdrHost(calls: string[], open?: HerdrTabHost["open"]): HerdrTabHost {
  return {
    open: open ?? (async (elisp) => { calls.push(`tab ${elisp}`); return { success: true, data: null }; }),
    focusPi: async () => { calls.push("focusPi"); },
  };
}

await test("the Herdr host opens a tab without a display, then focuses pi's tab", async () => {
  const f = fakeDeps({ changed: ["git-diff"] }, { hasDisplay: () => false });
  f.deps.herdrTab = herdrHost(f.calls);
  f.deps.waitForStatus = async (path) => {
    f.calls.push("wait");
    f.files.set(path, `${f.files.get(path)}* DISCUSS REVIEW\nWhy?\n`.replace("pending", "done"));
    return "done";
  };
  assert.equal(await runReview("git-diff", "/repo", f.ui, f.deps, signal()), "staged");
  assert.ok(!f.calls.some((c) => c.startsWith("openFrame")), "no GUI frame");
  const tab = f.calls.find((c) => c.startsWith("tab "))!;
  assert.ok(tab.includes('(pi-review-start "/repo" "git-diff" "/tmp/pi-review-x/notes.org")'), tab);
  assert.deepEqual(f.calls.slice(-2), ["wait", "focusPi"]);
  assert.ok(f.ui.editor!.includes("Why?"));
});

await test("the Herdr host: cancel and abort focus pi's tab; an open failure notifies", async () => {
  const cancelled = fakeDeps({ changed: ["git-diff"] }, { waitForStatus: async () => "cancelled" });
  cancelled.deps.herdrTab = herdrHost(cancelled.calls);
  assert.equal(await runReview("git-diff", "/repo", cancelled.ui, cancelled.deps, signal()), "cancelled");
  assert.equal(cancelled.calls.at(-1), "focusPi");

  const aborted = fakeDeps({ changed: ["git-diff"] }, { waitForStatus: async () => "aborted" });
  aborted.deps.herdrTab = herdrHost(aborted.calls);
  assert.equal(await runReview("git-diff", "/repo", aborted.ui, aborted.deps, signal()), "aborted");
  assert.ok(aborted.calls.at(-2)!.includes("(pi-review-cancel)"));
  assert.equal(aborted.calls.at(-1), "focusPi");

  const failed = fakeDeps({ changed: ["git-diff"] });
  failed.deps.herdrTab = herdrHost(failed.calls, async () => ({ success: false, error: "emacs-tab: not inside Herdr" }));
  assert.equal(await runReview("git-diff", "/repo", failed.ui, failed.deps, signal()), "error");
  assert.match(failed.ui.notices[0][0], /could not open the review: emacs-tab: not inside Herdr/);
  assert.ok(!failed.calls.includes("focusPi"));
  assert.deepEqual(failed.removed, ["/tmp/pi-review-x"]);
});

await test("tabStartElisp abandons the notes file on an empty scope or a start error", () => {
  const elisp = tabStartElisp("/ext/pi-review.el", "/repo", "git-diff", '/tmp/n "x".org');
  assert.ok(elisp.includes(`(pi-review-start "/repo" "git-diff" "/tmp/n \\"x\\".org")`), elisp);
  assert.equal(elisp.match(/\(pi-review-abandon "\/tmp\/n \\"x\\"\.org"\)/g)?.length, 2, elisp);
  assert.ok(elisp.includes("(condition-case err"));
});

await test("completions offer the diff scopes, then matching files", () => {
  assert.deepEqual(scopeCompletions("", ["a.ts"]).map((i) => i.value), ["git-diff", "last-commit", "branch", "a.ts"]);
  assert.deepEqual(scopeCompletions("b", ["b.ts", "c.ts"]).map((i) => i.value), ["branch", "b.ts"]);
});

await test("the /review sources never send a user message", () => {
  for (const file of ["review.ts", "index.ts"]) {
    const source = readFileSync(fileURLToPath(new URL(`./${file}`, import.meta.url)), "utf8");
    assert.ok(source.includes("export"), `positive control: ${file} was read`);
    assert.ok(!source.includes("sendUserMessage"), file);
  }
});

console.log(`# ${passed} passed, ${failed} failed`);
if (failed > 0) process.exit(1);
