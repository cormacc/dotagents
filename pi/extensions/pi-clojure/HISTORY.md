# History

## Import history

This extension was originally copied from
[`markokocic/pi-clojure`](https://github.com/markokocic/pi-clojure) when npm
package installation failed on NixOS. The last upstream import was 2026-04-18.
It is now maintained locally in this repository; this file is history, not an
upstream-sync ledger. Original authorship and EPL-2.0 licensing remain in
[LICENSE](LICENSE).

## Locally shipped changes

### nREPL correctness and transport

- Forwarded the optional namespace as a field on the standard nREPL `eval`
  operation rather than issuing an invalid `ns` operation.
- Fixed bencode framing for nested structures and chunked/multiple responses.
- Starts the evaluation timeout before TCP connection establishment, accepts
  pi's `AbortSignal`, and settles success, error, timeout, abort, and socket
  close through one cleanup path.
- Bounds nREPL discovery probes and stops discovery when cancelled.
- `clojure_eval` keeps one persistent nREPL session for each host and port,
  instead of cloning a session for each call. It replaces a session that the
  server no longer knows, adds a `reset` parameter, runs calls for one server
  in order, interrupts a timed-out or cancelled evaluation, and closes its
  sessions on `session_shutdown`.
- One-shot `evalExpr` sends its eval without a session, so it no longer
  leaves a cloned session on the server for each call.

### Tool results and repair

- Bounds eval and paren-repair output with pi's standard 2000-line/50KB limits;
  unbounded nREPL values are never retained in tool details.
- Fixed quoted-form delimiter detection: Clojure's `'` reader macro is not a
  paired delimiter.
- Repairs only the top-level forms that do not read, and refuses a repair that
  moves closers. Parinfer over the whole text also changed correct forms.
- Limits each `clojure_eval` value with the nREPL print quota, completes cut-off
  code, and refuses other unbalanced code before evaluation.
- Validates socket ports and timer values with bounded integer schemas.

### Current pi integration

- Uses pi's published `@earendil-works/pi-coding-agent` declarations and
  TypeBox 1.x instead of a locally redeclared coding-agent API.
- Retains local declarations only for runtime dependencies that do not publish
  TypeScript declarations (`bencode` and `parinfer`).
- Type-checks against the repository root development dependencies, which pin
  the installed pi release and its TypeScript and Node type versions, instead of
  local development copies. The pi peers are optional, so no install route
  places a second pi runtime here.
