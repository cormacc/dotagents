;; Run test suites in a per-run temporary root, then assert that the run left no git
;; worktree or orch/* branch in this repository. The root bb.edn `test` task loads this
;; file and calls `run-suites`.
(require '[babashka.fs :as fs]
         '[babashka.process :as process]
         '[clojure.set :as set]
         '[clojure.string :as str])

(def keep-env
  "Set to a non-blank value to keep the per-run temporary root for debugging."
  "DOTAGENTS_KEEP_TEST_TMP")

(defn- git-lines [root & argv]
  (let [{:keys [exit out err]} @(process/process (into ["git"] argv) {:dir root :out :string :err :string})]
    (when-not (zero? exit)
      (throw (ex-info (str "git " (str/join " " argv) " failed: " (str/trim err)) {:argv argv :exit exit})))
    (remove str/blank? (str/split-lines out))))

(defn git-state
  "Registered worktree paths and orch/* branch refs of the repository at `root`."
  [root]
  {:worktrees (->> (git-lines root "worktree" "list" "--porcelain")
                   (keep #(second (re-matches #"worktree (.*)" %)))
                   set)
   :branches (set (git-lines root "for-each-ref" "--format=%(refname)" "refs/heads/orch/"))})

(defn state-changes
  "Entries added to or removed from each git-state key between `before` and `after`, or nil."
  [before after]
  (not-empty
   (into {}
         (for [k [:worktrees :branches]
               :let [added (set/difference (k after) (k before))
                     removed (set/difference (k before) (k after))]
               :when (or (seq added) (seq removed))]
           [k (cond-> {} (seq added) (assoc :added (sort added)) (seq removed) (assoc :removed (sort removed)))]))))

(defn- report-changes! [changes]
  (binding [*out* *err*]
    (println "\nFAIL: the test run changed this repository's git worktrees or orch/* branches.")
    (println "A test probably ran `oh` with this checkout as its working directory. Run each fixture subprocess from a disposable git repository.")
    (println "(A real orchestration that started during the run can also cause this failure.)")
    (doseq [[k {:keys [added removed]}] changes]
      (doseq [x added] (println (str "  + " (name k) " " x)))
      (doseq [x removed] (println (str "  - " (name k) " " x))))
    (when-let [branches (seq (get-in changes [:branches :added]))]
      (println "Clean up with: git worktree prune &&"
               (str/join " " (into ["git" "branch" "-D"] (map #(str/replace % "refs/heads/" "") branches)))))))

(def caller-session-env
  "Variables that identify the terminal or agent session that started the run. `oh` selects
  its runtime and parent identity from them, so a run inside Herdr, herdr-app or Pi must not
  pass them to in-process tests. Fixtures that need them set them explicitly."
  {:prefixes ["HC_" "HERDR_"]
   :names #{"PI_SESSION_FILE" "PI_SESSION_ID" "PI_MODEL" "PI_PROVIDER" "PI_REASONING_LEVEL"}})

(defn caller-session-var?
  "True when the variable name `k` is in `caller-session-env`."
  [k]
  (let [{:keys [prefixes names]} caller-session-env]
    (boolean (or (contains? names k) (some #(str/starts-with? k %) prefixes)))))

(defn without-caller-session-env
  "`env` without `caller-session-env`."
  [env]
  (into {} (remove (comp caller-session-var? key)) env))

(defn suite-env
  "`env` without `caller-session-env`, with TMPDIR set to `root`."
  [env root]
  (assoc (without-caller-session-env env) "TMPDIR" root))

(defn rerun-without-caller-session-env!
  "When this process has a `caller-session-env` variable, run `bb` with `argv` in a child
  process without them, and exit with the child's exit code. Otherwise return nil.

  The `test-clojure` task runs tests in its own process, which cannot unset a variable. A
  delegated child inherits HERDR_ORCH_* round metadata, which can hide a test's dependence
  on it, so a direct focused run must drop the variables just as `run-suites` does."
  [argv]
  (let [env (into {} (System/getenv))
        cleared (sort (filter caller-session-var? (keys env)))]
    (when (seq cleared)
      (binding [*out* *err*]
        (println (str "test-runner: cleared caller-session variables: " (str/join " " cleared))))
      (System/exit (:exit @(process/process (into ["bb"] argv)
                                            {:inherit true :env (without-caller-session-env env)}))))))

(defn- suite-parallelism
  "Commands that run at once: OT_SUITE_PARALLELISM when it is a positive integer, else the processor count."
  []
  (let [n (some-> (System/getenv "OT_SUITE_PARALLELISM") str/trim not-empty parse-long)]
    (if (and n (pos? n)) n (.availableProcessors (Runtime/getRuntime)))))

(defn- run-command
  "Run one `bb` argument vector with its own temporary directory below `root`, and return
  its exit code, wall time and combined output."
  [root i argv]
  (let [tmp (str (fs/create-dirs (fs/path root (str "suite-" i))))
        start (System/nanoTime)
        {:keys [exit out]} @(process/process (into ["bb" (str "-Djava.io.tmpdir=" tmp)] argv)
                                             {:in "" :out :string :err :out
                                              :env (suite-env (into {} (System/getenv)) tmp)})]
    {:argv argv :exit exit :out out :ms (quot (- (System/nanoTime) start) 1000000)}))

(defn run-suites
  "Run each `bb` argument vector in `commands` in parallel, each with java.io.tmpdir and TMPDIR set to its own fresh directory outside the repository, and without `caller-session-env`. Each command's combined output is printed as one block when it ends, so output never interleaves.

  The directories are below one per-run root under the system temporary directory, not under `.tmp/`: several tests need a directory outside any git checkout. The root is deleted afterwards unless DOTAGENTS_KEEP_TEST_TMP is set. Every command runs even when another one fails, so one failing suite cannot hide the results of the others. The run fails, listing each failed command and its exit code in command order, if any command fails. It exits 1 if git-state changes. OT_SUITE_PARALLELISM limits how many commands run at once. With OT_TEST_TIMING set, it prints the wall time of each command."
  [commands]
  (let [root (str (fs/canonicalize (fs/create-temp-dir {:prefix "dotagents-test-"})))
        repo (str/trim (:out (process/shell {:out :string} "git rev-parse --show-toplevel")))
        before (git-state repo)
        print-lock (Object.)
        pool (java.util.concurrent.Executors/newFixedThreadPool (suite-parallelism))
        results (try
                  (->> commands
                       (map-indexed (fn [i argv]
                                      (.submit pool ^Callable
                                               (fn []
                                                 (let [r (run-command root i argv)]
                                                   (locking print-lock
                                                     (println (str "\n==> bb " (str/join " " argv)
                                                                   " (exit " (:exit r) ", " (:ms r) " ms)"))
                                                     (print (:out r))
                                                     (flush))
                                                   r)))))
                       doall
                       (mapv #(.get ^java.util.concurrent.Future %)))
                  (finally (.shutdown pool)))
        failures (vec (keep (fn [{:keys [argv exit]}] (when-not (zero? exit) {:argv argv :exit exit})) results))
        changes (state-changes before (git-state repo))]
    (if (str/blank? (System/getenv keep-env))
      (fs/delete-tree root)
      (println (str "Kept test temporary root: " root)))
    (when changes (report-changes! changes))
    (when-not (str/blank? (System/getenv "OT_TEST_TIMING"))
      (println "\nTest command wall time (ms):")
      (doseq [{:keys [ms argv]} (sort-by :ms > results)]
        (println (format "%8d  bb %s" ms (str/join " " argv)))))
    (when (seq failures)
      (println (str "\n" (count failures) " of " (count commands) " test commands failed:"))
      (doseq [{:keys [argv exit]} failures]
        (println (str "  exit " exit ": bb " (str/join " " argv)))))
    (cond
      (seq failures) (throw (ex-info (str (count failures) " test commands failed") {:failures failures}))
      changes (System/exit 1))))
