#!/usr/bin/env tsx
/**
 * Emacs integration tests.
 *
 * Spins up an Emacs daemon with a known socket, sends our generated elisp
 * through emacsclient, and verifies the results.
 *
 * Requires: emacs, emacsclient on PATH (provided by Nix build environment).
 */

import { execFileSync } from "node:child_process";
import { mkdirSync, writeFileSync, rmSync } from "node:fs";
import { tmpdir } from "node:os";
import { join } from "node:path";

import {
  escapeElispString,
  buildTsQueryElisp,
  buildEvalElisp,
  parseEmacsclientOutput,
} from "./elisp.ts";

// ---------------------------------------------------------------------------
// Test harness
// ---------------------------------------------------------------------------

let passed = 0;
let failed = 0;

function assert(condition, message) {
  if (!condition) throw new Error(message || "Assertion failed");
}

function assertEqual(actual, expected, message) {
  if (actual !== expected) {
    throw new Error(
      `${message || "assertEqual"}: expected ${JSON.stringify(expected)}, got ${JSON.stringify(actual)}`
    );
  }
}

function assertDeepEqual(actual, expected, message) {
  const a = JSON.stringify(actual);
  const e = JSON.stringify(expected);
  if (a !== e) {
    throw new Error(
      `${message || "assertDeepEqual"}: expected ${e}, got ${a}`
    );
  }
}

async function test(name, fn) {
  try {
    await fn();
    console.log(`ok - ${name}`);
    passed++;
  } catch (err) {
    console.log(`not ok - ${name}`);
    console.log(`  # ${err.message}`);
    failed++;
  }
}

// ---------------------------------------------------------------------------
// Emacs daemon lifecycle
// ---------------------------------------------------------------------------

const tempDir = mkdirSync(join(tmpdir(), `emacs-test-${Date.now()}`), {
  recursive: true,
  mode: 0o700,
});
// Emacs daemon names have a small platform-dependent length limit; use a
// short logical name rather than the canonical macOS /private/var temp path.
const socketName = `da-${process.pid}`;

function emacsclient(elisp) {
  const result = execFileSync("emacsclient", [
    "--socket-name", socketName,
    "--eval", elisp,
  ], {
    encoding: "utf-8",
    timeout: 10000,
    env: { ...process.env, HOME: tempDir },
  });
  return result;
}

function emacsclientParsed(elisp) {
  return parseEmacsclientOutput(emacsclient(elisp));
}

function startEmacs() {
  // Start Emacs daemon with minimal config
  // Use --daemon instead of --fg-daemon for better sandbox compatibility
  execFileSync("emacs", [
    "--daemon=" + socketName,
    "--no-window-system", // Ensure headless mode
    "--eval", "(require 'json)", // Load json library for json-encode
  ], {
    timeout: 30000,
    env: {
      ...process.env,
      HOME: tempDir,
      // Emacs reads $XDG_CONFIG_HOME/emacs before $HOME; without this the user's init loads.
      XDG_CONFIG_HOME: join(tempDir, ".config"),
      DISPLAY: "", // Prevent X11 issues
    },
    stdio: "pipe",
  });

  // `emacs --daemon` returns after the named server is ready.
  emacsclient("(emacs-pid)");
}

function stopEmacs() {
  try {
    execFileSync("emacsclient", [
      "--socket-name", socketName,
      "--eval", "(kill-emacs)",
    ], {
      timeout: 5000,
      env: { ...process.env, HOME: tempDir },
      stdio: "pipe",
    });
  } catch {
    // Emacs may already be dead
  }
}

// ---------------------------------------------------------------------------
// Main
// ---------------------------------------------------------------------------

(async function () {
  // Start the Emacs daemon
  console.log("# Starting Emacs daemon...");
  try {
    startEmacs();
  } catch (err) {
    console.log(`Bail out! Could not start Emacs daemon: ${err.message}`);
    rmSync(tempDir, { recursive: true, force: true });
    process.exit(1);
  }

  // Verify it's running
  try {
    const ver = emacsclient("(emacs-version)");
    console.log(`# Emacs running: ${ver.trim().slice(0, 60)}`);
  } catch (err) {
    console.log(`Bail out! Cannot connect to Emacs: ${err.message}`);
    rmSync(tempDir, { recursive: true, force: true });
    process.exit(1);
  }

  await test("json-encode - parse roundtrip simple string", () => {
    const raw = emacsclient('(json-encode "test")');
    const parsed = parseEmacsclientOutput(raw);
    assertEqual(parsed, "test");
  });

  await test("json-encode - parse roundtrip string with newline", () => {
    const raw = emacsclient('(json-encode "a\nb")');
    const parsed = parseEmacsclientOutput(raw);
    assertEqual(parsed, "a\nb", "Should parse to string with actual newline");
  });

  await test("json-encode - parse roundtrip string with quote", () => {
    const raw = emacsclient('(json-encode "say \\"hi\\"")');
    const parsed = parseEmacsclientOutput(raw);
    assertEqual(parsed, 'say "hi"');
  });

  await test("json-encode - parse roundtrip string with backslash", () => {
    const raw = emacsclient('(json-encode "path\\\\to")');
    const parsed = parseEmacsclientOutput(raw);
    assertEqual(parsed, 'path\\to');
  });

  await test("json-encode - parse roundtrip number", () => {
    const raw = emacsclient('(json-encode 42)');
    const parsed = parseEmacsclientOutput(raw);
    assertEqual(parsed, 42);
  });

  await test("json-encode - parse roundtrip boolean true", () => {
    const raw = emacsclient('(json-encode t)');
    const parsed = parseEmacsclientOutput(raw);
    assertEqual(parsed, true);
  });

  await test("json-encode - parse roundtrip boolean false", () => {
    const raw = emacsclient('(json-encode :json-false)');
    const parsed = parseEmacsclientOutput(raw);
    assertEqual(parsed, false);
  });

  await test("json-encode - parse roundtrip null", () => {
    const raw = emacsclient('(json-encode nil)');
    const parsed = parseEmacsclientOutput(raw);
    assertEqual(parsed, null);
  });

  await test("json-encode - parse roundtrip array", () => {
    const raw = emacsclient("(json-encode '(1 2 3))");
    const parsed = parseEmacsclientOutput(raw);
    assertDeepEqual(parsed, [1, 2, 3]);
  });

  await test("json-encode - parse roundtrip object", () => {
    const raw = emacsclient('(json-encode \'(("name" . "test") ("count" . 42)))');
    const parsed = parseEmacsclientOutput(raw);
    assertDeepEqual(parsed, { name: "test", count: 42 });
  });

  await test("json-encode - parse roundtrip object with newline", () => {
    const raw = emacsclient('(json-encode \'(("content" . "a\nb")))');
    const parsed = parseEmacsclientOutput(raw);
    assertDeepEqual(parsed, { content: "a\nb" });
    assert(parsed.content.includes('\n'), "Content should have actual newline character");
  });

  await test("json-encode - parse roundtrip object with all special chars", () => {
    // Newline, quotes, literal backslash-n, consecutive backslashes and backslash-quote.
    const text = 'line1\n"quoted"\\npath\\\\to\\"end\tx';
    const raw = emacsclient(`(json-encode '(("text" . "${escapeElispString(text)}")))`);
    const parsed = parseEmacsclientOutput(raw);
    assertEqual(parsed.text, text);
  });

  // -- Original Tests --

  await test("emacs_eval - simple arithmetic", () => {
    const elisp = buildEvalElisp("(+ 21 21)");
    const result = emacsclientParsed(elisp);
    assertEqual(result, 42);
  });

  await test("emacs_eval - string result", () => {
    const elisp = buildEvalElisp('(concat "hello" " " "world")');
    const result = emacsclientParsed(elisp);
    assertEqual(result, "hello world");
  });

  await test("emacs_eval - nil result", () => {
    const elisp = buildEvalElisp("nil");
    const result = emacsclientParsed(elisp);
    assertEqual(result, false);
  });

  await test("emacs_eval - t result", () => {
    const elisp = buildEvalElisp("t");
    const result = emacsclientParsed(elisp);
    assertEqual(result, true);
  });

  await test("emacs_eval - list result", () => {
    const elisp = buildEvalElisp("'(1 2 3)");
    const result = emacsclientParsed(elisp);
    assertDeepEqual(result, [1, 2, 3]);
  });

  // Create a test file and open it in Emacs for buffer content tests
  const testFilePath = join(tempDir, "test-file.txt");
  writeFileSync(testFilePath, "line one\nline two\nline three\n", "utf-8");

  await test("setup - open test file in emacs", () => {
    emacsclient(`(find-file-noselect "${escapeElispString(testFilePath)}")`);
    // Verify it's open by checking the buffer exists
    const found = emacsclient(`(find-buffer-visiting "${escapeElispString(testFilePath)}")`);
    assert(found, "Should be able to open file");
    assert(found, "test-file.txt should be in buffer list");
  });

  // Test eval with buffer context
  await test("emacs_eval - buffer-local query", () => {
    const elisp = buildEvalElisp(
      '(with-current-buffer "test-file.txt" (symbol-name major-mode))'
    );
    const result = emacsclientParsed(elisp);
    assert(typeof result === "string", "Should return mode name string");
    assert(result.length > 0, "Mode name should be non-empty");
  });

  // -----------------------------------------------------------------------
  // Tree-sitter multi-capture tests (issue bee03c0a135aa875)
  //
  // These tests expose the bug where treesit-query-capture returns a flat
  // list of (capture-name . node) pairs, and the code iterates over each
  // capture individually rather than grouping by match. This means:
  //   - A query with 2 captures per match produces 2N results, not N
  //   - An action referencing multiple capture names simultaneously fails
  // -----------------------------------------------------------------------

  // Check if tree-sitter is available with Python support
  const treesitAvailable = (() => {
    try {
      const r = emacsclient("(treesit-available-p)");
      return r.trim() === "t";
    } catch { return false; }
  })();

  const pythonAvailable = (() => {
    if (!treesitAvailable) return false;
    try {
      const r = emacsclient("(treesit-language-available-p 'python)");
      return r.trim() === "t";
    } catch { return false; }
  })();

  if (pythonAvailable) {
    await test("ts_query multi-capture - tree-sitter available", () => {
      assert(treesitAvailable, "Emacs must have tree-sitter support (treesit-available-p)");
    });
    console.log("# Tree-sitter tests using language: python");

    // Create a test file with multiple functions for tree-sitter queries
    const tsTestFilePath = join(tempDir, "ts-test.py");
    const tsTestContent = "def foo():\n    return 1\n\ndef bar():\n    return 2\n\ndef baz():\n    return 3\n";
    writeFileSync(tsTestFilePath, tsTestContent, "utf-8");

    // Open the file with tree-sitter mode
    const tsModeSetup = `(let ((buf (find-file-noselect "${escapeElispString(tsTestFilePath)}")))
           (with-current-buffer buf (python-ts-mode)) buf)`;

    await test("ts_query multi-capture - tree-sitter mode activates", () => {
      emacsclient(tsModeSetup);
    });

    // The query that captures both function name and body
    const multiCaptureQuery = "(function_definition name: (identifier) @name body: (block) @body)";
    const tsTestFile = "ts-test.py";

    // --- Test 1: multi-capture query produces one result per match, not per capture ---
    await test("ts_query multi-capture - should produce one result per match (3 functions)", async () => {
      // With 3 functions & 2 captures each (@name, @body), it should produce 3.
      const elisp = buildTsQueryElisp(
        tsTestFile,
        multiCaptureQuery,
        "python",
        "(treesit-node-text node t)"
      );
      const result = emacsclientParsed(elisp);
      assert(Array.isArray(result), "Should return an array");
      assertEqual(result.length, 3,
        `Should get 3 results (one per function match), got ${result.length}`);
    });

    // --- Test 2: action can reference multiple capture names simultaneously ---
    await test("ts_query multi-capture - action should access both @name and @body", async () => {
      // An action that uses both capture names.
      const action = '(format "%s" (treesit-node-text name t))';
      const elisp = buildTsQueryElisp(
        tsTestFile,
        multiCaptureQuery,
        "python",
        action
      );
      const result = emacsclientParsed(elisp);
      assert(Array.isArray(result), "Should return an array");
      console.log(`#   Results: ${JSON.stringify(result)}`);
      // None of the results should be errors from unbound variables
      for (const r of result) {
        assert(!r.startsWith("ERROR:"),
          `Action should not error; got: ${r}`);
      }
      // Should get the three function names
      assertEqual(result.length, 3, "Should get 3 results");
      assert(result.includes("foo"), "Should find function foo");
      assert(result.includes("bar"), "Should find function bar");
      assert(result.includes("baz"), "Should find function baz");
    });

    // --- Test 3: action that correlates two captures from the same match ---
    await test("ts_query multi-capture - action correlating name with body", async () => {
      // An action that combines data from both captures in a single match.
      const action = '(format "%s:%d" (treesit-node-text name t) (treesit-node-end body))';
      const elisp = buildTsQueryElisp(
        tsTestFile,
        multiCaptureQuery,
        "python",
        action
      );
      const result = emacsclientParsed(elisp);
      assert(Array.isArray(result), "Should return an array");
      console.log(`#   Results: ${JSON.stringify(result)}`);
      assertEqual(result.length, 3, "Should get 3 results (one per function)");
      for (const r of result) {
        assert(!r.startsWith("ERROR:"),
          `Correlating action should not error; got: ${r}`);
        assert(r.includes(":"),
          `Each result should be "name:pos" format; got: ${r}`);
      }
      // Verify each function name appears exactly once
      const names = result.map(r => r.split(":")[0]);
      assert(names.includes("foo"), "Should have foo");
      assert(names.includes("bar"), "Should have bar");
      assert(names.includes("baz"), "Should have baz");
    });

  } else {
    console.log("ok - ts_query multi-capture # SKIP Python tree-sitter grammar unavailable");
    passed++;
  }

  // Cleanup
  stopEmacs();
  rmSync(tempDir, { recursive: true, force: true });

  console.log(`\n# ${passed} passed, ${failed} failed`);
  if (failed > 0) process.exit(1);
})();
