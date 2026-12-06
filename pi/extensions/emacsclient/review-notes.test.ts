#!/usr/bin/env tsx
/** Unit tests for the review-notes contract and the prompt builder. */

import assert from "node:assert/strict";
import { composeReviewPrompt, parseNotes, type ReviewNote } from "./review-notes.ts";

let passed = 0;
let failed = 0;
function test(name: string, fn: () => void) {
  try {
    fn();
    passed++;
    console.log(`ok - ${name}`);
  } catch (err) {
    failed++;
    console.log(`not ok - ${name}\n  ${(err as Error).message.split("\n").join("\n  ")}`);
  }
}

const header = "#+PI_REVIEW_ROOT: /repo\n#+PI_REVIEW_SCOPE: git-diff\n#+PI_REVIEW_STATUS: done\n\n";

test("keywords and every location form parse to typed notes", () => {
  const parsed = parseNotes(
    header +
      "* FIX src/a b.ts:12 (added)\nRename this.\n\n" +
      "* DISCUSS src/a.ts:3-7 (deleted)\nWhy was this removed?\n" +
      "* FIX docs/plan.org:40\nTypo.\n" +
      "* DISCUSS src/a.ts\nSplit this file?\n" +
      "* FIX REVIEW\nAdd tests.\n",
  );
  assert.equal(parsed.root, "/repo");
  assert.equal(parsed.scope, "git-diff");
  assert.equal(parsed.status, "done");
  assert.deepEqual(parsed.notes, [
    { kind: "line", intent: "FIX", path: "src/a b.ts", start: 12, end: 12, side: "added", body: "Rename this." },
    { kind: "line", intent: "DISCUSS", path: "src/a.ts", start: 3, end: 7, side: "deleted", body: "Why was this removed?" },
    { kind: "line", intent: "FIX", path: "docs/plan.org", start: 40, end: 40, body: "Typo." },
    { kind: "file", intent: "DISCUSS", path: "src/a.ts", body: "Split this file?" },
    { kind: "review", intent: "FIX", body: "Add tests." },
  ] satisfies ReviewNote[]);
});

test("an empty or heading-free file parses to no notes", () => {
  assert.deepEqual(parseNotes(""), { notes: [] });
  const keywordsOnly = parseNotes(header + "Some stray text\n");
  assert.deepEqual(keywordsOnly.notes, []);
  assert.equal(keywordsOnly.status, "done", "positive control: the keywords still parse");
  assert.equal(composeReviewPrompt(keywordsOnly), null);
});

test("status values: pending, cancelled, unknown and absent", () => {
  assert.equal(parseNotes("#+PI_REVIEW_STATUS: pending\n").status, "pending");
  assert.equal(parseNotes("#+pi_review_status: Cancelled\n").status, "cancelled");
  assert.equal(parseNotes("#+PI_REVIEW_STATUS: later\n").status, undefined);
  assert.equal(parseNotes("#+PI_REVIEW_ROOT: /r\n").status, undefined);
});

test("keywords after the first heading are body text, not metadata", () => {
  const parsed = parseNotes("#+PI_REVIEW_STATUS: pending\n* FIX REVIEW\n#+PI_REVIEW_STATUS: done\n* Other heading\n#+PI_REVIEW_STATUS: done\n");
  assert.equal(parsed.status, "pending");
  assert.equal(parsed.notes[0].body, "#+PI_REVIEW_STATUS: done");
  assert.equal(parsed.notes.length, 1, "a heading of another form starts no note");
});

test("bodies keep line breaks, trim outer blank lines and unescape org commas", () => {
  const parsed = parseNotes("* FIX REVIEW\n\nfirst\n\n,* not a heading\n,,* two commas\nlast\n\n\n");
  assert.equal(parsed.notes[0].body, "first\n\n* not a heading\n,* two commas\nlast");
});

test("malformed locations are skipped", () => {
  const parsed = parseNotes("* FIX src/a.ts (added)\nx\n* FIX src/a.ts:9-3\ny\n* FIX src/a.ts:4\nz\n");
  assert.deepEqual(parsed.notes.map((n) => n.body), ["z"]);
});

test("FIX-only prompt: fix preamble and ordered groups", () => {
  const prompt = composeReviewPrompt(
    parseNotes(header + "* FIX b.ts:9 (added)\nB9\n* FIX a.ts:20 (added)\nA20\n* FIX a.ts:3 (deleted)\nA3\n* FIX z.ts\nZ\n* FIX REVIEW\nAll\n"),
  );
  assert.equal(
    prompt,
    [
      "Address each review note below by changing the code. Each note names the location it refers to.",
      "Scope: git-diff\nRepository: /repo",
      "Review-wide:\n- [FIX]: All",
      "Files:\n- [FIX] z.ts: Z",
      "Lines:\n- [FIX] a.ts:3 (deleted): A3\n- [FIX] a.ts:20 (added): A20\n- [FIX] b.ts:9 (added): B9",
    ].join("\n\n"),
  );
});

test("DISCUSS-only prompt: no-edit preamble, no per-item marker", () => {
  const prompt = composeReviewPrompt(parseNotes("* DISCUSS plan.org:4-6\nIs this right?\n"))!;
  assert.match(prompt, /^Discuss each review note below\. Do not edit any file/);
  assert.match(prompt, /\n\nLines:\n- \[DISCUSS\] plan\.org:4-6: Is this right\?$/);
  assert.doesNotMatch(prompt, /Scope:|Repository:/, "context lines appear only when the keywords exist");
});

test("mixed prompt: mixed preamble, DISCUSS items marked no-edit, multi-line bodies indented", () => {
  const prompt = composeReviewPrompt(
    parseNotes("* DISCUSS REVIEW\nOverall?\n* FIX a.ts:1 (added)\nline one\n\nline three\n"),
  )!;
  assert.match(prompt, /^Address each FIX note below by changing the code\. Answer each DISCUSS note in prose only/);
  assert.ok(prompt.includes("Review-wide:\n- [DISCUSS: no edits]: Overall?"), prompt);
  assert.ok(prompt.includes("Lines:\n- [FIX] a.ts:1 (added): line one\n\n  line three"), prompt);
});

test("an empty body still names the note", () => {
  assert.ok(composeReviewPrompt(parseNotes("* FIX a.ts\n"))!.includes("- [FIX] a.ts: (no comment)"));
});

console.log(`# ${passed} passed, ${failed} failed`);
if (failed > 0) process.exit(1);
