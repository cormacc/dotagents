# pi-clojure

`pi-clojure` is the maintained native Clojure extension in this repository. It
connects directly to an existing nREPL over TCP and also provides string-level
paren repair. It is loaded from the dotagents/pi extension configuration; this
repository, not an npm package, is the maintained source.

## Tools

| Tool | Description |
| --- | --- |
| `clojure_find_nrepl_port` | Finds an nREPL port from project port files or common defaults. Each probe has a five-second budget. |
| `clojure_eval` | Evaluates Clojure code in a persistent session on an existing nREPL server. |
| `clojure_paren_repair` | Checks or repairs delimiters in a Clojure-family source string from its indentation. |

There are no slash commands or default keybindings.

### `clojure_eval`

Requires a running nREPL. Use `clojure_find_nrepl_port` first, or start one
manually (for example, `bb nrepl`, `lein repl :headless`, or `clj -M:repl`).

| Parameter | Description |
| --- | --- |
| `code` | Clojure expression to evaluate. |
| `port` | TCP port from 1 through 65535. |
| `host` | nREPL host (default: `localhost`). |
| `ns` | Optional namespace for this evaluation only, forwarded on the nREPL `eval` request. The session's current namespace does not change. |
| `reset` | Close the persistent session for this host and port, and evaluate in a new one. |
| `timeout` | Optional 1–2147483647 ms budget (default: 30000), covering connection and response processing. |

The extension clones one nREPL session for each host and port and keeps it
for the pi session. Session state therefore persists between calls: the
current namespace, `*1`, `*e`, `set!` bindings, and a shadow-cljs CLJS REPL
selection (shadow-cljs keeps its REPL state in the nREPL session). Each call
opens its own connection, because a session outlives its connection. Calls
for one server run one at a time, in call order. `session_shutdown` closes
the stored sessions on their servers.

- If the server no longer knows the session, for example after a restart,
  the call clones a new session and evaluates again. The result then starts
  with a note that earlier session state is lost. Result details carry the
  session ID and `sessionStatus` (`new`, `reused`, or `replaced`).
- Timeout or pi cancellation interrupts a sent evaluation with the nREPL
  `interrupt` op. The call keeps its connection open until the server answers
  the interrupt, for at most 1 s, and fails after that. JVM nREPL 1.3.1 ignored
  an interrupt when the connection closed directly after it, and lost an eval
  that was queued behind the interrupted one; Babashka 1.13.226 did neither.
- Code that lacks only its last closing delimiters is completed before
  evaluation, and the result says what was added. Other code with unbalanced
  delimiters is refused with the position of the fault, and nothing is evaluated.
- Each value is cut at 16,000 characters, so an infinite sequence returns. The
  limit is the nREPL print `quota` of the request. It does not change
  `*print-length*`, because that would also cut what the evaluated code prints or
  writes to a file. A server without support for the quota ignores it.
- Other callers of `evalExpr` (`clojure_find_nrepl_port` and the `dataspex`
  extension) send one eval without a session. The server evaluates it in a
  throwaway session, so no session remains afterwards.

Results are limited to pi's standard 2000 lines or 50KB before they enter
model context or result details.

### `clojure_find_nrepl_port`

Port-file parsing is shared with Dataspex: unreadable files, non-integers, and values outside 1–65535 are ignored. Each caller retains its own search precedence and probing policy.

Searches `.nrepl-port`, `nrepl-port`, `.shadow-cljs/nrepl.port`, and
`.cider-nrepl.port`, then probes 7888, 1666, 50505, 58885, 63333, and 7889.
Discovery stops on cancellation. An unresponsive candidate cannot consume more
than the five-second validation budget.

### `clojure_paren_repair`

Accepts `code` and an optional `check` flag. It repairs strings only; it does
not edit files. Repaired output uses the same
2000-line/50KB bounds as evaluation output.

Only the top-level forms that do not read are changed. A form extends from one
line with an unindented opener to the next. The tool refuses a missing quote, and
a repair that would both add and remove closers on different lines: parinfer
derives every closer from the indentation, so it also moves correct ones in
layouts that it reads differently. A repair can still be wrong when the
indentation is wrong.

`delimiters.ts` holds the delimiter scan and the repair for both tools.

## Development

```bash
cd pi/extensions/pi-clojure
./test.sh
```

Runtime dependencies are `bencode` and `parinfer`. Pi's coding-agent API and
TypeBox are host-bundled optional peer dependencies, so neither `npm ci` nor the
Home Manager install (`npm install --omit=dev`) puts a second pi runtime in this
directory.

`test.sh` takes TypeScript, `tsx`, Node types, and pi's declarations from the
repository root development dependencies, which track the installed pi release.
Run `npm ci` at the repository root and in this directory first.

## History and license

The extension was originally imported from
[`markokocic/pi-clojure`](https://github.com/markokocic/pi-clojure). Original
authorship and the EPL-2.0 license are preserved in [LICENSE](LICENSE).
[HISTORY.md](HISTORY.md) records that import and locally shipped changes.

Test tooling: [../test/README.md](../test/README.md).

## Compatibility review

Last review: 2026-10-29, against pi 1.4.0.

- `bencode` 4.0.1 and `parinfer` 3.13.1.
- Babashka 1.13.228 nREPL server: `clojure_eval` worked live in a pi 1.4.0 session.
- Checks: `test.sh` (type-check with TypeScript 7.0.2 against the pi 1.4.0 declarations), and `pi --mode rpc` load with empty stderr.
