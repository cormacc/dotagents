# Clojure evaluation tools

## Native evaluation

`clojure_eval` keeps one nREPL session for each host and port, for the life of the pi session. Session state persists between calls: the current namespace, `*1`, `*e`, `set!` bindings, and a CLJS REPL selection.

- The `ns` parameter applies to one evaluation only. Use `(in-ns 'my.ns)` to change the session's current namespace.
- Pass `reset: true` to close the session and evaluate in a new one.
- If the server lost the session, for example after a restart, the tool starts a new session and says so in the result. Earlier session state is then gone.
- Each value is cut at 16,000 characters, and the result says so. To see more, select a part of the value or print it.
- Code that lacks only its last closing delimiters is completed, and the result says what was added. Other unbalanced code is refused, and nothing is evaluated.
- A timeout or cancellation interrupts the evaluation, and the session stays usable.
- The session belongs to the agent, not to the user's editor REPL. Namespaces and vars are global to the server, so loading or redefining code still changes the user's runtime.

## Starting a JVM server

Use the project's startup instructions first. If a `deps.edn` project has none, and `clojure -X:deps aliases` lists the user-level `:serve` alias, run `clojure -M:serve` in the project directory as a background process, with the project's own aliases before it, for example `clojure -M:dev:serve`. It is the server half of [clojure-cli.repl](https://github.com/clojure/clojure-cli.repl).

- It selects a free port and writes `.nrepl-port`, which `clojure_find_nrepl_port` reads. It overwrites an existing `.nrepl-port`, so check for a live server first.
- The user can open a terminal REPL on the same server with `clojure -M:attach`. Do not start `:repl` or `:attach` yourself: they need an interactive terminal.
- `clojure_eval` evaluations do not show in the user's terminal, because the server echoes only requests that carry a `file` field, as editors send.

## CLI evaluation

In a harness without `clojure_eval`, use an installed `clj-nrepl-eval`:

```sh
clj-nrepl-eval --discover-ports
clj-nrepl-eval -p PORT '(+ 1 2 3)'
```

Discovery probes servers and groups them by project directory; select the target project's server. Native discovery checks reachability but does not verify project ownership.

The CLI also retains a session per host and port. `--connected-ports` lists active stored connections; `--reset-session` resets the stored session.

## Source inspection in Babashka

`clojure.repl/source` and `clojure.repl/source-fn` can fail to retrieve source for namespaces Babashka implements internally. A missing result is not evidence that the var is absent: first confirm it resolves and inspect its metadata, then consult the matching [Babashka implementation](https://github.com/babashka/babashka) rather than repeating source lookup. On Babashka 1.13.223, `source-fn` returned source for `clojure.core/map` but `nil` for the present `clojure.test/is` var.

See [runtime and testing cautions](runtime-testing.md) for interop, assertions and subprocess-isolation pitfalls.

## Shadow-cljs

Use the project's running watch build and attached JS runtime. Replace `:app` below with the project's build ID. Select CLJS in the session before you send CLJS forms. With `clojure_eval`, send these as two calls on the same port:

```clojure
(require 'shadow.cljs.devtools.api) (shadow.cljs.devtools.api/nrepl-select :app)
(+ 1 2 3)
```

With the CLI, send the same forms with `clj-nrepl-eval -p PORT`. Evaluate `:cljs/quit` in that session to return to CLJ.
