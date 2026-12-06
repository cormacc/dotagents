(ns herdr-orch.call-env
  "The environment and working directory of one herdr-orch call.

  `snapshot!` is the only reader of the process environment, `user.dir` and `user.home`
  in herdr-orch source; a guard test enforces this. Each entry point binds one snapshot
  with `with-snapshot`, so one call reads one immutable environment, and an in-process
  caller (a unit test, or an in-process CLI seam) can supply its own. An unbound reader
  falls back to a fresh process snapshot, which gives the same values, because the
  environment of a running process does not change.

  `env->settings` is pure: it turns a snapshot into the domain values that the CLI reads.
  The I/O adapters read the bound snapshot through `getenv`, `env-map`, `cwd`, `home` and
  `settings`. Subprocesses start through `process`, which gives each one the bound
  snapshot's environment and working directory, and resolves its program on the snapshot's
  PATH, so an in-process caller's fixtures (a fake `herdr` or `git`) reach every child."
  (:require [babashka.fs :as fs]
            [babashka.process :as p]
            [clojure.string :as str]))

(defn snapshot!
  "The edge: read the process environment and working directory once."
  []
  {:env (into {} (System/getenv))
   :cwd (System/getProperty "user.dir")
   :user-home (System/getProperty "user.home")})

(def ^:dynamic *snapshot* nil)

(defn current [] (or *snapshot* (snapshot!)))
(defn with-snapshot
  "Run `f` with `snapshot` bound. With no snapshot, keep an existing binding, so a nested
  entry point reads its caller's snapshot; otherwise bind a fresh process snapshot."
  ([f] (with-snapshot nil f))
  ([snapshot f]
   (if (and *snapshot* (nil? snapshot))
     (f)
     (binding [*snapshot* (or snapshot (snapshot!))] (f)))))

(defn env-map [] (:env (current)))
(defn getenv [k] (get (env-map) k))
(defn cwd [] (:cwd (current)))

;; `$HOME` wins over `user.home`, which Babashka resolves from the passwd entry and never
;; from the environment. Honouring `$HOME` is the POSIX expectation, and it keeps a
;; subprocess test hermetic: without it a real `~/.agents/subagents/config.edn` leaks into
;; every fake-env spawn.
(defn- home-of [{:keys [env user-home]}] (or (not-empty (get env "HOME")) user-home))
(defn home [] (home-of (current)))

;; Zero is truthy in Clojure and `Thread/sleep` rejects negatives, so only a strictly
;; positive parse overrides the default. Every millisecond and count knob shares this
;; non-positive/unparseable/blank -> default discipline, so no knob value can fail a call.
(defn parse-positive [raw default]
  (let [n (some-> raw str/trim not-empty parse-long)]
    (if (and n (pos? n)) n default)))
(def default-poll-interval-ms 1000)
(def default-waiting-interval-min-ms 60000)
(def default-max-stream-items 1000)
(def default-settle-close-ms 45000)

(defn env->settings
  "Turn a snapshot into domain values. Pure; each value has a default or is nil.

  - :host -- the terminal host variables that backend selection reads.
  - :parent -- the identity that the spawning agent injected, raw: its policy (for
    example the pi-only model fallback) depends on the resolved parent kind.
  - :settings -- the parsed timing and capacity knobs.
  - :paths -- home, working directory, PATH and the path overrides."
  [{:keys [env cwd] :as snapshot}]
  (let [v #(get env %) present #(not-empty (v %))]
    {:host {:herdr-env? (= "1" (v "HERDR_ENV"))
            :herdr-pane (present "HERDR_PANE_ID")
            :herdr-workspace (v "HERDR_WORKSPACE_ID")
            :hc-terminal (present "HC_TERMINAL_ID")
            :fake-ancestor-pids (present "FAKE_ANCESTOR_PIDS")}
     :parent {:persona (v "HERDR_ORCH_PERSONA")
              :anonymous? (some? (v "HERDR_ORCH_ANONYMOUS"))
              :task (v "HERDR_ORCH_TASK")
              :child (v "HERDR_ORCH_CHILD")
              :spawns (v "HERDR_ORCH_SPAWNS")
              :model (v "HERDR_ORCH_MODEL")
              :effort (v "HERDR_ORCH_EFFORT")
              :subject-task (v "HERDR_ORCH_SUBJECT")
              :pi-model (v "PI_MODEL")
              :pi-provider (v "PI_PROVIDER")
              :pi-reasoning-level (v "PI_REASONING_LEVEL")
              :pi-session-file (present "PI_SESSION_FILE")}
     :settings {:poll-interval-ms (parse-positive (v "ORCH_POLL_INTERVAL_MS") default-poll-interval-ms)
                :waiting-interval-min-ms (parse-positive (v "ORCH_WAITING_INTERVAL_MIN_MS") default-waiting-interval-min-ms)
                :max-stream-items (parse-positive (v "ORCH_MAX_STREAM_ITEMS") default-max-stream-items)
                :settle-close-ms (parse-positive (v "ORCH_SETTLE_CLOSE_MS") default-settle-close-ms)}
     :paths {:home (home-of snapshot)
             :cwd cwd
             :path (v "PATH")
             :assignment-root (v "ORCH_ASSIGNMENT_ROOT")
             :orch-bin (v "HERDR_ORCH_BIN")
             :pi-bin (present "HERDR_ORCH_PI_BIN")
             :cache-home (present "XDG_CACHE_HOME")}}))

(defn settings [] (env->settings (current)))

(defn- path-dirs [env] (some-> (get env "PATH") (str/split #":") seq vec))

(defn which
  "Resolve `program` on the PATH of `env` (default: the bound snapshot), as a child started
  with that environment would. The JVM resolves an argv program on its own PATH instead."
  ([program] (which program (env-map)))
  ([program env]
   (if-let [dirs (path-dirs env)]
     (fs/which program {:paths dirs})
     (fs/which program))))

(defn process-opts
  "`opts` for a child of this call: an explicit `:env` stays, otherwise the snapshot
  environment merged with `:extra-env`; `:dir` defaults to the snapshot working directory."
  [opts]
  (-> opts
      (dissoc :extra-env)
      (assoc :env (or (:env opts) (merge (env-map) (:extra-env opts))))
      (update :dir #(or % (cwd)))))

(defn process
  "`babashka.process/process` for a child of this call (see `process-opts`). A bare program
  name resolves on the child's PATH; an unresolved name is passed on unchanged, so the
  start failure is the same as before."
  [argv opts]
  (let [opts (process-opts opts)
        [program & args] argv
        program (if (and (string? program) (not (str/includes? program "/")))
                  (or (some-> (which program (:env opts)) str) program)
                  program)]
    (p/process (into [program] args) opts)))
