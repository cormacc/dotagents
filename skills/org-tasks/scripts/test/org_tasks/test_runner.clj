(ns org-tasks.test-runner
  "Discover and run every clojure.test suite under scripts/test/.

  Invoked from bb.edn's `test` task and from CI. Exit code is 0 when
  all tests pass, 1 otherwise.

  A namespace opts in to parallel deftest execution with
  `^{:parallel-tests true}` ns metadata; every other namespace still runs
  exactly as before via `clojure.test/test-ns`. Within an opted-in
  namespace, vars marked `^:serial` run first, sequentially, in the calling
  thread (the same thread/bindings a normal run would use); every other var
  in that namespace runs on a bounded thread pool, each with its own bound
  `*report-counters*` ref and a private `*test-out*` buffer that is printed
  whole once that var finishes, so concurrent output never interleaves.
  Pool size defaults to `(.availableProcessors (Runtime/getRuntime))` and is
  overridable via `OT_TEST_PARALLELISM` (unset/blank/unparseable/non-positive
  all fall back to the default, same discipline as herdr-orch' env-seam
  parsers, e.g. `ORCH_POLL_INTERVAL_MS`).

  Any test mutating in-process state (with-redefs, shared atoms/refs outside
  its own isolated counters, global env/fs fixtures not itself
  concurrency-safe) must be marked `^:serial` in an opted-in namespace.

  A var marked `^:linux-only` tests behaviour that the code under test
  supports only on Linux. On any other `os.name` the runner does not run it,
  and prints one `skipped N Linux-only tests` line that names each var, so a
  partial run cannot pass for a complete one.

  With `OT_TEST_TIMING` set to a positive integer N, the runner prints the
  wall time of each namespace and of the N slowest test vars after the
  summary, so a slow suite shows where its time goes.

  The selected tests run in several worker processes, `OT_TEST_WORKERS` of them (default
  `default-workers`; 1 runs everything in this process). One process that starts many
  subprocesses contends on process creation, so several smaller processes finish sooner.
  The vars of a parallel namespace are spread across the workers; a `^:serial` var is
  serial only within its process, so it can run in any worker. Every other namespace stays
  together in one worker. Each worker is `bb test-clojure` with var selectors; it writes
  its counts and timings to the file named by its leading `--worker-result <path>`
  arguments (arguments, not an environment variable, so a test that starts its own
  `bb test-clojure` is not taken for a worker), and this process
  prints each worker's output whole, one combined summary and timing report, and fails
  when any worker fails or ends without a result. After a run with no failed worker it
  writes the var times to `history-file`, which `shard-plan` uses to balance the next run."
  (:require [babashka.classpath :as cp]
            [babashka.fs :as fs]
            [babashka.process :as process]
            [clojure.edn :as edn]
            [clojure.java.io :as io]
            [clojure.string :as str]
            [clojure.test :as t]
            [edamame.core :as edamame])
  (:import [java.io StringWriter]
           [java.util.concurrent Callable Executors ExecutorService]))

(defn- discover-test-namespaces
  "Walk every directory on the classpath, find Clojure files whose
  namespace symbol ends in `-test`, and return them in a stable order."
  []
  (let [roots (->> (cp/split-classpath (cp/get-classpath))
                   (map fs/path)
                   (filter fs/directory?))
        nses  (->> roots
                   (mapcat (fn [root]
                             (->> (fs/glob root "**/*_test.clj")
                                  (map (fn [p]
                                         (let [rel (str (fs/relativize root p))
                                               base (str/replace rel #"\.clj$" "")]
                                           (-> base
                                               (str/replace "/" ".")
                                               (str/replace "_" "-")
                                               symbol)))))))
                   distinct
                   sort)]
    nses))

(defn- parse-selector
  "Split an explicit argument into `{:ns sym :var sym-or-nil}`. A
  `namespace/var` argument selects one deftest var."
  [arg]
  (let [sym (symbol arg)]
    (if (namespace sym)
      {:ns (symbol (namespace sym)) :var (symbol (name sym))}
      {:ns sym :var nil})))

(defn- invalid-explicit-namespace
  "Return an error message when `arg` does not name a discovered test
  namespace, or a var in one."
  [discovered arg]
  (cond
    (str/starts-with? arg "-")
    (str "option-like test namespace argument: " arg)

    (not (contains? discovered (:ns (parse-selector arg))))
    (str "unknown test namespace: " arg)))

(defn- validate-explicit-namespaces!
  "Return explicit selectors after validation of their namespaces against
  discovery. Var names are checked after the namespaces load."
  [args]
  (let [discovered (set (discover-test-namespaces))]
    (doseq [arg args]
      (when-let [message (invalid-explicit-namespace discovered arg)]
        (throw (ex-info message {:argument arg}))))
    (mapv parse-selector args)))

(defn- usage-error! [error]
  (binding [*out* *err*]
    (println "test-runner:" (.getMessage error))
    (println "Usage: bb test [namespace | namespace/test-var ...]"))
  (System/exit 1))

(defn- pool-size
  "Bounded pool size for the parallel batch: strictly positive env override
  via OT_TEST_PARALLELISM, else `Runtime/availableProcessors`. Same
  unset/blank/unparseable/non-positive -> default discipline used by the
  herdr-orch env-seam parsers (e.g. `parse-poll-interval`)."
  []
  (let [n (some-> (System/getenv "OT_TEST_PARALLELISM") str/trim not-empty parse-long)]
    (if (and n (pos? n)) n (.availableProcessors (Runtime/getRuntime)))))

(def default-workers
  "Measured on a 20-core workstation, with shards balanced from the last run's var times:
  10 worker processes beat 6 (design/log/2026-12-06-test-suite-runtime.org)."
  10)

(defn- worker-count
  "Worker processes from OT_TEST_WORKERS when it is a positive integer, else `default-workers`."
  []
  (let [n (some-> (System/getenv "OT_TEST_WORKERS") str/trim not-empty parse-long)]
    (if (and n (pos? n)) n default-workers)))

(def ^:private ^:dynamic *worker-result*
  "The result file of a worker process; nil in the coordinating process."
  nil)

(defn- worker-result-path [] *worker-result*)

(defn- split-worker-args
  "Split leading `--worker-result <path>` from the selector arguments."
  [args]
  (if (= "--worker-result" (first args))
    [(second args) (drop 2 args)]
    [nil args]))

(defn- test-var? [v] (boolean (:test (meta v))))
(defn- serial-var? [v] (boolean (:serial (meta v))))

(defn- platform-skipped-vars
  "Test vars in `nses` that must not run on `os-name`."
  [nses os-name]
  (when (not= "Linux" os-name)
    (->> nses
         (mapcat #(vals (ns-interns (the-ns %))))
         (filter #(and (test-var? %) (:linux-only (meta %))))
         (sort-by #(str (symbol %))))))

(defn- var-selection
  "Map each namespace that has only var selectors to its selected var
  objects. A bare namespace selector selects the whole namespace, so it
  overrides var selectors for that namespace. Throws on a name that is not a
  deftest var."
  [selectors]
  (let [whole (set (keep #(when-not (:var %) (:ns %)) selectors))]
    (reduce (fn [acc {:keys [ns var]}]
              (if (or (nil? var) (contains? whole ns))
                acc
                (let [v (ns-resolve (the-ns ns) var)]
                  (when-not (and (var? v) (= (the-ns ns) (:ns (meta v))) (test-var? v))
                    (throw (ex-info (str "unknown test var: " ns "/" var)
                                    {:argument (str ns "/" var)})))
                  (update acc ns (fnil conj #{}) v))))
            {}
            selectors)))

(defn- deselect-vars!
  "Remove `:test` from every test var in each namespace of `selection`
  that is not selected, so that both run paths run only the selection."
  [selection]
  (doseq [[ns selected] selection
          v (vals (ns-interns (the-ns ns)))
          :when (and (test-var? v) (not (contains? selected v)))]
    (alter-meta! v dissoc :test)))

(defn- skip-vars!
  "Remove `:test` from each var, so that neither `clojure.test/test-ns` nor
  `run-parallel-ns` runs it, and report the skip on stdout."
  [vars os-name]
  (when (seq vars)
    (doseq [v vars] (alter-meta! v dissoc :test))
    (println (str "test-runner: skipped " (count vars) " Linux-only tests on " os-name ": "
                  (str/join ", " (map #(str (symbol %)) vars))))))

(def ^:private unsafe-global-var-mutators
  "The deliberately narrow set of definite global-var mutation forms."
  '#{with-redefs with-redefs-fn alter-var-root})

(def ^:private edamame-reader-options
  ;; `:var`, `:deref`, `:fn`, and `:regex` accept ordinary test syntax; :bb
  ;; selects the Babashka branch of reader conditionals and preserves metadata.
  {:read-cond :allow :features #{:bb}
   :var true :deref true :fn true :regex true})

(defn- namespace-source
  "Return an opted-in namespace's source text and stable display path."
  [ns-obj]
  (let [source-file (:file (meta ns-obj))
        resource-name (str (-> (str (ns-name ns-obj))
                               (str/replace "-" "_")
                               (str/replace "." "/"))
                           ".clj")
        resource (or (some-> source-file io/resource)
                     (io/resource resource-name))]
    (cond
      (and source-file (fs/exists? source-file))
      {:path (str (fs/canonicalize (fs/path source-file)))
       :text (slurp source-file)}

      resource
      {:path (str resource)
       :text (slurp resource)}

      :else
      (throw (ex-info "cannot locate source for parallel-tests namespace"
                      {:ns (ns-name ns-obj) :file source-file
                       :resource resource-name})))))

(defn- unqualified-symbol [x]
  (when (symbol? x) (symbol (name x))))

(defn- deftest-form? [form]
  (and (seq? form) (= 'deftest (unqualified-symbol (first form)))))

(defn- unsafe-call [test-form]
  (some (fn [form]
          (when (and (seq? form)
                     (contains? unsafe-global-var-mutators
                                (unqualified-symbol (first form))))
            form))
        (tree-seq coll? seq (drop 2 test-form))))

(defn- assert-serial-global-var-mutations!
  "Reject untagged tests that definitely mutate global vars before pooling."
  [ns-obj]
  (let [{:keys [path text]} (namespace-source ns-obj)
        forms (edamame/parse-string-all text edamame-reader-options)]
    (doseq [form forms
            :when (deftest-form? form)
            :let [test-name (second form)
                  call (unsafe-call form)]
            :when (and call (not (:serial (meta test-name))))]
      (let [mutator (first call)
            {:keys [row col]} (meta mutator)
            location (str path ":" row ":" col)]
        (throw (ex-info (str "parallel test " (ns-name ns-obj) "/" test-name
                             " at " location " uses " mutator
                             " and must be tagged ^:serial")
                        {:ns (ns-name ns-obj)
                         :test test-name
                         :source path
                         :line row
                         :column col
                         :mutator mutator}))))))

(def ^:private timings
  "Collected `{:ns :var :ms}` rows when timing is on, else nil."
  (atom nil))

(defn- timing-limit
  "Number of slowest vars to report, from OT_TEST_TIMING; nil when timing is off."
  []
  (let [n (some-> (System/getenv "OT_TEST_TIMING") str/trim not-empty parse-long)]
    (when (and n (pos? n)) n)))

(defn- record-time! [row]
  (when @timings (swap! timings conj row)))

(defn- timed
  "Call `f`, and record its wall time under `row` when timing is on."
  [row f]
  (let [start (System/nanoTime)]
    (try (f)
         (finally (record-time! (assoc row :ms (quot (- (System/nanoTime) start) 1000000)))))))

(defn- timing-report
  "Var start times from clojure.test's begin/end-test-var events. Used for
  namespaces that run through `clojure.test/test-ns`."
  [report]
  (let [starts (atom {})]
    (fn [m]
      (case (:type m)
        :begin-test-var (swap! starts assoc (:var m) (System/nanoTime))
        :end-test-var (when-let [start (get @starts (:var m))]
                        (record-time! {:ns (:ns (meta (:var m))) :var (:var m)
                                       :ms (quot (- (System/nanoTime) start) 1000000)}))
        nil)
      (report m))))

(defn- print-timings! [limit]
  (let [rows @timings
        by-ns (->> rows (filter #(nil? (:var %))) (sort-by :ms >))
        by-var (->> rows (filter :var) (sort-by :ms >) (take limit))]
    (println "test-runner: namespace wall time (ms)")
    (doseq [{:keys [ns ms]} by-ns] (println (format "%8d  %s" ms ns)))
    (println (str "test-runner: " (count by-var) " slowest test vars (ms; parallel vars overlap)"))
    (doseq [{:keys [var ms]} by-var] (println (format "%8d  %s" ms (symbol var))))))

(defn- run-var-isolated
  "Runs one deftest var with its own bound *report-counters* ref and a
  private *test-out* buffer, returning {:output :counts}. Used for the
  parallel batch: each task's report output and counters are entirely its
  own, so no thread ever interleaves with another or races a shared ref."
  [v]
  (let [buf (StringWriter.)
        counters (ref t/*initial-report-counters*)]
    (binding [t/*test-out* buf t/*report-counters* counters]
      (timed {:ns (:ns (meta v)) :var v} #(t/test-var v)))
    {:output (str buf) :counts @counters}))

(defn- assert-supported!
  "`run-parallel-ns` calls `t/test-var` directly and does not replicate
  `clojure.test/test-ns`'s fixture/test-ns-hook handling. Neither is used
  anywhere in this repo today (verified: no `use-fixtures`/`test-ns-hook`
  hits), but a future addition to an opted-in namespace would otherwise be
  silently skipped rather than failing loudly, so fail fast instead."
  [ns-obj]
  (when (or (::t/once-fixtures (meta ns-obj))
            (::t/each-fixtures (meta ns-obj))
            (find-var (symbol (str (ns-name ns-obj)) "test-ns-hook")))
    (throw (ex-info "parallel-tests namespace uses fixtures or test-ns-hook, which run-parallel-ns does not support"
                    {:ns (ns-name ns-obj)}))))

(defn- portable-row
  "A timing row with symbols instead of namespace and var objects, for a worker result."
  [{:keys [ns var ms]}]
  {:ns (if (symbol? ns) ns (ns-name ns)) :var (some-> var symbol) :ms ms})

(defn- ns-description
  "The selected test vars of namespace `n`, as qualified symbols in source order:
  `:spread` vars may run in any worker, each `:units` vector must stay in one worker."
  [n]
  (let [vars (->> (ns-interns (the-ns n)) vals (filter test-var?) (sort-by (comp :line meta)))
        parallel? (boolean (:parallel-tests (meta (the-ns n))))
        syms #(mapv symbol %)]
    (if parallel?
      ;; ^:serial guards in-process state, so each serial var is a unit of its own.
      {:spread (syms (remove serial-var? vars))
       :units (mapv vector (syms (filter serial-var? vars)))}
      {:spread [] :units (filterv seq [(syms vars)])})))

(defn shard-plan
  "Split namespace descriptions (see `ns-description`) into at most `n` worker selector
  vectors. An item is a `:spread` var or a unit; its weight is the sum of its vars'
  `weights` (milliseconds from earlier runs), where a var without a weight counts as the
  median known weight, and each weight is at least 1. Units and spread vars are balanced
  separately, because a worker runs its namespaces one after another: a unit adds its
  whole time, while spread vars overlap on the worker's pool. In each phase the items go,
  heaviest first, to the worker with the least weight of that kind. Each worker's
  selectors are ordered heaviest first, so its slowest vars start first. Returns nil when
  fewer than two workers get vars, so a small selection runs in this process."
  ([descriptions n] (shard-plan descriptions n {}))
  ([descriptions n weights]
   (let [n (max 1 n)
         known (sort (vals weights))
         default (if (seq known) (nth known (quot (count known) 2)) 1)
         w #(max 1 (get weights % default))
         weight #(reduce + (map w %))
         ;; sort-by is stable: equal items keep source order.
         place (fn [groups items]
                 (first (reduce (fn [[groups loads] item]
                                  ;; The first lightest worker.
                                  (let [i (first (sort-by loads (range n)))]
                                    [(update groups i into item) (update loads i + (weight item))]))
                                [groups (vec (repeat n 0))]
                                (sort-by #(- (weight %)) items))))
         groups (-> (vec (repeat n []))
                    (place (mapcat :units descriptions))
                    (place (map vector (mapcat :spread descriptions))))
         groups (filterv seq groups)]
     (when (> (count groups) 1)
       (mapv (fn [group] (mapv str (sort-by #(- (w %)) group))) groups)))))

(defn update-history
  "Var weights `history` with the var rows of `timings` (`{:var sym :ms n}`) replacing
  older values."
  [history timings]
  (into (or history {}) (keep (fn [{:keys [var ms]}] (when var [var ms]))) timings))

(def ^:private history-file
  "Var timings of the last sharded run, for `shard-plan`. Under `.tmp/`, which git ignores."
  ".tmp/test-var-timings.edn")

(defn- read-history []
  (try (let [h (edn/read-string (slurp history-file))] (if (map? h) h {}))
       (catch Exception _ {})))

(defn- write-history! [timings]
  (try (fs/create-dirs (fs/parent history-file))
       (let [tmp (str history-file ".tmp")]
         (spit tmp (pr-str (update-history (read-history) timings)))
         (fs/move tmp history-file {:replace-existing true :atomic-move true}))
       (catch Exception e
         (binding [*out* *err*] (println "test-runner: cannot write" history-file (ex-message e))))))

(defn merge-worker-results
  "Combine worker outcomes `{:index :exit :result}`, where `:result` is the worker's result
  file content or nil. Returns `{:counts :timings :failures}`; `:failures` names each worker
  that exited non-zero or wrote no result."
  [outcomes]
  (let [counts (apply merge-with + (keep (comp :counts :result) outcomes))
        rows (mapcat (comp :timings :result) outcomes)
        ns-rows (->> rows (remove :var) (group-by :ns)
                     (map (fn [[ns rs]] {:ns ns :ms (apply max (map :ms rs))})))]
    {:counts (merge {:test 0 :pass 0 :fail 0 :error 0} counts)
     :timings (vec (concat ns-rows (filter :var rows)))
     :failures (vec (for [{:keys [index exit result]} outcomes
                          :when (or (not (zero? exit)) (nil? result))]
                      (str "worker " index " exited " exit
                           (when (nil? result) " without a result"))))}))

(defn- run-workers!
  "Run each selector vector in `groups` as a worker process, print each worker's output
  whole, then the combined summary, and return the exit code."
  [groups limit]
  (let [dir (fs/create-temp-dir {:prefix "test-workers-"})
        env (into {} (System/getenv))
        tmpdir (System/getProperty "java.io.tmpdir")
        started (vec (map-indexed
                      (fn [i selectors]
                        (let [path (str (fs/path dir (str "worker-" i ".edn")))]
                          {:index i :path path :count (count selectors)
                           :proc (process/process (into ["bb" (str "-Djava.io.tmpdir=" tmpdir) "test-clojure" "--worker-result" path] selectors)
                                                  {:in "" :out :string :err :out
                                                   :env env})}))
                      groups))
        start (System/nanoTime)
        ;; One future per worker records its own end time, whatever order they end in.
        ended (mapv (fn [{:keys [proc]}] (future (let [r @proc] (assoc r :ns (System/nanoTime))))) started)
        outcomes (mapv (fn [{:keys [index path] n :count} done]
                         (let [{:keys [exit out] end :ns} @done
                               ms (quot (- end start) 1000000)]
                           (println (str "\ntest-runner: worker " index " of " (count groups) ", "
                                         n " tests (exit " exit ", " ms " ms)"))
                           (print out)
                           (flush)
                           {:index index :exit exit
                            :result (when (fs/exists? path) (edn/read-string (slurp path)))}))
                       started ended)
        {:keys [counts failures] merged :timings} (merge-worker-results outcomes)]
    (fs/delete-tree dir)
    (when (empty? failures) (write-history! merged))
    (t/do-report (assoc counts :type :summary))
    (doseq [f failures] (println (str "test-runner: " f)))
    (when limit (reset! timings merged) (print-timings! limit))
    (if (or (seq failures) (pos? (+ (:fail counts) (:error counts)))) 1 0)))

;; Var symbol -> position among the var selectors of this run.
(def ^:private selection-order (atom {}))

(defn- run-parallel-ns
  "Runs every deftest var in ns-sym, which carries `^{:parallel-tests
  true}` ns metadata. `^:serial` vars run first, sequentially, in the
  calling thread/bindings (identical to a normal, unparallelised run); the
  remaining vars run on `pool`, each isolated per `run-var-isolated`, then
  have their buffered output printed and their counts merged in, one at a
  time, in submission order. Mirrors `clojure.test/test-ns`'s reporting
  envelope (begin/end-test-ns) and return shape so its result folds into
  the same summary/exit-code logic as every other namespace."
  [ns-sym ^ExecutorService pool]
  (let [ns-obj (the-ns ns-sym)
        _ (assert-supported! ns-obj)
        _ (assert-serial-global-var-mutations! ns-obj)
        vars (->> (ns-interns ns-obj) vals (filter test-var?))
        serial-vars (filter serial-var? vars)
        ;; A worker runs its vars in the order of its selectors, heaviest first.
        order @selection-order
        parallel-vars (sort-by #(get order (symbol %) Long/MAX_VALUE) (remove serial-var? vars))]
    (binding [t/*report-counters* (ref t/*initial-report-counters*)]
      (t/do-report {:type :begin-test-ns :ns ns-obj})
      (doseq [v serial-vars] (timed {:ns ns-obj :var v} #(t/test-var v)))
      (when (seq parallel-vars)
        (let [tasks (mapv (fn [v] (reify Callable (call [_] (run-var-isolated v)))) parallel-vars)
              futures (.invokeAll pool tasks)]
          (doseq [fut futures]
            (let [{:keys [output counts]} (.get fut)]
              (print output)
              (flush)
              (dosync (commute t/*report-counters* (partial merge-with +) counts))))))
      (t/do-report {:type :end-test-ns :ns ns-obj})
      @t/*report-counters*)))

(defn- run-selected
  "Run the selector arguments `args`, as `run` describes, and exit."
  [args]
  (let [selectors (when (seq args)
                    (try
                      (validate-explicit-namespaces! args)
                      (catch clojure.lang.ExceptionInfo error
                        (usage-error! error))))
        nses (if selectors
               (vec (distinct (map :ns selectors)))
               (discover-test-namespaces))]
    (if (empty? nses)
      (do (binding [*out* *err*]
            (println "test-runner: no test namespaces found"))
          (System/exit 1))
      (do (doseq [n nses] (require n))
          (reset! selection-order (into {} (keep-indexed (fn [i {:keys [ns var]}] (when var [(symbol (str ns) (str var)) i]))) selectors))
          (deselect-vars! (try
                            (var-selection selectors)
                            (catch clojure.lang.ExceptionInfo error
                              (usage-error! error))))
          (let [os-name (System/getProperty "os.name")]
            (skip-vars! (platform-skipped-vars nses os-name) os-name))
          (when-let [groups (and (nil? (worker-result-path))
                                 (shard-plan (mapv ns-description nses) (worker-count) (read-history)))]
            (System/exit (run-workers! groups (timing-limit))))
          (let [parallel? (fn [n] (boolean (:parallel-tests (meta (find-ns n)))))
                pool (when (some parallel? nses) (Executors/newFixedThreadPool (pool-size)))
                limit (timing-limit)]
            (when (or limit (worker-result-path)) (reset! timings []))
            (try
              ;; Dispatched in the same order `nses` was discovered/given (unchanged from
              ;; before), rather than grouping opted-in namespaces first.
              (let [summaries (mapv (fn [n]
                                      (timed {:ns n}
                                             #(if (parallel? n)
                                                (run-parallel-ns n pool)
                                                (binding [t/report (if limit (timing-report t/report) t/report)]
                                                  (t/test-ns n)))))
                                    nses)
                    combined (apply merge-with + summaries)
                    summary (assoc combined :type :summary)]
                (if-let [path (worker-result-path)]
                  (spit path (pr-str {:counts (select-keys combined [:test :pass :fail :error])
                                      :timings (mapv portable-row @timings)}))
                  (do (t/do-report summary)
                      (when limit (print-timings! limit))))
                (let [exit (+ (:fail combined 0) (:error combined 0))]
                  (System/exit (if (pos? exit) 1 0))))
              (finally (when pool (.shutdown pool)))))))))

(defn run
  "Run every discovered test namespace. A namespace bearing
  `^{:parallel-tests true}` ns metadata runs via `run-parallel-ns`; every
  other namespace runs exactly as before via `clojure.test/test-ns`. Results
  are merged and reported once via a single final :summary, identical in
  shape to the previous `(apply clojure.test/run-tests nses)` behaviour;
  the aggregate :fail/:error counts feed the same exit-code logic.

  Args (parsed positionally):
    [selector ...] - explicit whitelist (optional). A selector is a test
                     namespace, or `namespace/test-var` for one deftest var
                     in it. A namespace selector overrides var selectors for
                     the same namespace.
    --worker-result <path> - leading; run as a worker of a sharded run and
                     write counts and timings to <path> instead of the
                     summary (see the namespace docstring)."
  [& argv]
  (let [[worker-result args] (split-worker-args argv)]
    (binding [*worker-result* worker-result]
      (run-selected args))))
