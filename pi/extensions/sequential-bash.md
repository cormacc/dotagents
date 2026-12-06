# Sequential bash extension

Re-registers the built-in `bash` tool with `executionMode: "sequential"`. Pi runs the tool calls of one assistant message in parallel by default; when one call in the batch is sequential, it runs the whole batch in source order. A batch that contains `bash` therefore runs in the order the agent wrote it.

## Why

An agent often batches a file change with a command that uses the file: edit a file and `grep` it, write a script and run it, or edit a file and `sed -i` it. In parallel these can read the old file or lose a change. Built-in `edit` and `write` already share a per-file queue, so `bash` is the remaining overlap. A scan of 454 sessions (2026-11-01 to 2026-12-06) found 212 of 2,130 parallel batches with a write and another call that named the same path; `bash` was the other call in 206. The evidence and the rejected path-tracking guard are in [design/log/2026-11-04-parallel-file-guard.org](../../design/log/2026-11-04-parallel-file-guard.org).

## Behaviour

- The tool definition, prompt snippet, guidelines and renderer are Pi's own (`createBashToolDefinition`). Each call reads `shellPath` and `shellCommandPrefix` from the effective settings (`pi.getSettings()`), as the built-in does.
- Cost: several independent `bash` calls in one message no longer run at the same time.
- Calls nested in codemode: in the Pi 1.8.0 source, the nested-call runner queues each sequential tool call behind earlier sequential calls, so codemode `bash` calls also take turns. Not tested here.
- `read` next to an `edit` of the same file still runs in parallel; Pi gives no per-file read queue.

## Test

`pi/extensions/test/sequential-bash.pi-integration.test.ts` drives the installed Pi in RPC mode with a dummy model that sends two `bash` calls in one message, the first slower than the second. A control run without the extension shows the parallel order; with it, the order is the source order, and a `shellCommandPrefix` setting still applies.
