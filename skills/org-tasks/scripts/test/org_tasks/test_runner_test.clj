(ns org-tasks.test-runner-test
  (:require [babashka.process :as process]
            [clojure.string :as str]
            [clojure.test :refer [deftest is testing]]
            [org-tasks.test-runner :as runner]
            [org-tasks.test-runner-platform-fixture]
            [org-tasks.test-runner-serial-fixture]
            [org-tasks.test-runner-unsafe-fixture])
  (:import [java.util.concurrent Executors]))

(defn- assert-serial-global-var-mutations! [ns-sym]
  (#'runner/assert-serial-global-var-mutations! (find-ns ns-sym)))

(defn- run-test-runner [& args]
  @(process/process (into ["bb" "test-clojure"] args)
                    {:out :string :err :string}))

(deftest explicit-namespace-arguments-are-validated-before-loading
  (testing "a discovered namespace is an explicit whitelist"
    (let [proc (run-test-runner "org-tasks.doctor-test")]
      (is (zero? (:exit proc)) (:err proc))
      (is (str/includes? (:out proc) "Testing org-tasks.doctor-test"))
      (is (not (str/includes? (:out proc) "Testing org-tasks.root-test")))))
  (doseq [arg ["--not-a-test-namespace" "org-tasks.unknown-test"]]
    (let [proc (run-test-runner arg)]
      (is (= 1 (:exit proc)) (:err proc))
      (is (str/includes? (:err proc) "Usage: bb test [namespace | namespace/test-var ...]"))
      (is (not (str/includes? (:err proc) "Could not locate"))))))

(deftest test-clojure-clears-herdr-orch-round-variables
  (let [env (assoc (into {} (System/getenv)) "HERDR_ORCH_TASK" "probe-task")
        in-process (str "(require 'babashka.classpath)"
                        "(babashka.classpath/add-classpath \"skills/org-tasks/scripts/test\")"
                        "((requiring-resolve 'org-tasks.test-runner/run) \"org-tasks.test-runner-env-test\")")
        direct @(process/process ["bb" "-e" in-process] {:out :string :err :string :env env})
        task @(process/process ["bb" "test-clojure" "org-tasks.test-runner-env-test"]
                               {:out :string :err :string :env env})]
    (is (= 1 (:exit direct)) "positive control: the env test sees a variable that the runner keeps")
    (is (zero? (:exit task)) (str (:out task) (:err task)))
    (is (str/includes? (:err task) "cleared caller-session variables:"))
    (is (str/includes? (:err task) "HERDR_ORCH_TASK"))
    (is (str/includes? (:out task) "Ran 1 tests"))))

(deftest namespace-var-selectors-run-only-the-selected-vars
  (testing "one var runs alone"
    (let [proc (run-test-runner "org-tasks.doctor-test/invalid-task-blocker")]
      (is (zero? (:exit proc)) (:err proc))
      (is (str/includes? (:out proc) "Ran 1 tests") (:out proc))))
  (testing "two vars in one namespace run together"
    (let [proc (run-test-runner "org-tasks.doctor-test/invalid-task-blocker"
                                "org-tasks.doctor-test/valid-task-blocker-no-finding")]
      (is (zero? (:exit proc)) (:err proc))
      (is (str/includes? (:out proc) "Ran 2 tests") (:out proc))))
  (testing "a namespace selector overrides a var selector for that namespace"
    (let [whole (run-test-runner "org-tasks.doctor-test")
          mixed (run-test-runner "org-tasks.doctor-test/invalid-task-blocker" "org-tasks.doctor-test")
          ran #(second (re-find #"Ran (\d+) tests" (:out %)))]
      (is (zero? (:exit mixed)) (:err mixed))
      (is (some? (ran whole)) "positive control: the whole namespace reports a count")
      (is (= (ran whole) (ran mixed)))
      (is (not= "1" (ran whole)))))
  (testing "an unknown var fails with usage and runs nothing"
    (let [proc (run-test-runner "org-tasks.doctor-test/no-such-test")]
      (is (= 1 (:exit proc)))
      (is (str/includes? (:err proc) "unknown test var: org-tasks.doctor-test/no-such-test"))
      (is (str/includes? (:err proc) "namespace/test-var"))
      (is (not (str/includes? (:out proc) "Ran "))))))

(deftest timing-report-names-namespaces-and-slowest-vars
  (let [env (assoc (into {} (System/getenv)) "OT_TEST_TIMING" "1")
        timed @(process/process ["bb" "test-clojure" "org-tasks.doctor-test"]
                                {:out :string :err :string :env env})
        plain @(process/process ["bb" "test-clojure" "org-tasks.doctor-test"]
                                {:out :string :err :string :env (dissoc env "OT_TEST_TIMING")})]
    (is (zero? (:exit timed)) (:err timed))
    (is (re-find #"namespace wall time \(ms\)\n\s+\d+  org-tasks\.doctor-test\n" (:out timed)) (:out timed))
    (is (re-find #"1 slowest test vars .*\n\s+\d+  org-tasks\.doctor-test/[a-z-]+" (:out timed)) (:out timed))
    (is (str/includes? (:out plain) "Ran ") "positive control: the plain run reports")
    (is (not (str/includes? (:out plain) "wall time")))))

(deftest parallel-namespaces-record-var-timings
  ;; An outer timed run collects into the same atom; keep its rows.
  (let [timings @#'runner/timings
        outer @timings
        pool (Executors/newFixedThreadPool 2)]
    (try
      (reset! timings [])
      (binding [clojure.test/*test-out* (java.io.StringWriter.)]
        (#'runner/run-parallel-ns 'org-tasks.test-runner-serial-fixture pool))
      (let [vars (set (keep :var @timings))]
        (is (seq vars) "the fixture's vars are timed")
        (is (every? #(= 'org-tasks.test-runner-serial-fixture (ns-name (:ns (meta %)))) vars))
        (is (every? (comp nat-int? :ms) @timings)))
      (finally (reset! timings outer) (.shutdown pool)))))

(deftest linux-only-vars-are-skipped-and-reported-off-linux
  (let [nses ['org-tasks.test-runner-platform-fixture]
        tagged #'org-tasks.test-runner-platform-fixture/linux-only-fixture
        skipped #(#'runner/platform-skipped-vars nses %)]
    (testing "Linux runs every var"
      (is (empty? (skipped "Linux"))))
    (testing "another platform skips only the tagged var"
      (is (= [tagged] (vec (skipped "Mac OS X")))))
    (testing "a skipped var loses :test and is named in the report line"
      (let [test-fn (:test (meta tagged))]
        (try
          (let [out (with-out-str (#'runner/skip-vars! [tagged] "Mac OS X"))]
            (is (nil? (:test (meta tagged))))
            (is (str/includes? out "skipped 1 Linux-only tests on Mac OS X: org-tasks.test-runner-platform-fixture/linux-only-fixture") out))
          (finally (alter-meta! tagged assoc :test test-fn)))))
    (is (some? (:test (meta #'org-tasks.test-runner-platform-fixture/portable-fixture))))))

(deftest serial-and-local-mutation-fixture-is-accepted
  (is (nil? (assert-serial-global-var-mutations!
             'org-tasks.test-runner-serial-fixture))))

(deftest untagged-global-mutation-fails-before-parallel-execution
  (let [pool (Executors/newSingleThreadExecutor)]
    (try
      (let [error (try
                    (#'runner/run-parallel-ns
                     'org-tasks.test-runner-unsafe-fixture pool)
                    nil
                    (catch clojure.lang.ExceptionInfo e e))]
        (testing "the fixture's missing ^:serial metadata is the failure reason"
          (is (some? error))
          (is (= 'org-tasks.test-runner-unsafe-fixture (:ns (ex-data error))))
          (is (= 'untagged-global-mutation (:test (ex-data error))))
          (is (= 'with-redefs (:mutator (ex-data error))))
          (is (string? (:source (ex-data error))))
          (is (pos-int? (:line (ex-data error))))
          (is (pos-int? (:column (ex-data error))))
          (is (re-find #"org-tasks.test-runner-unsafe-fixture/untagged-global-mutation"
                       (.getMessage error)))
          (is (re-find #"must be tagged \^:serial" (.getMessage error)))))
      (finally (.shutdown pool)))))

(deftest unsafe-symbol-set-is-narrow-and-covers-each-global-var-mutator
  (testing "qualified and unqualified deftest forms are recognized"
    (is (#'runner/deftest-form? '(deftest fixture (is true))))
    (is (#'runner/deftest-form? '(clojure.test/deftest fixture (is true)))))
  (testing "only the three definite global-var mutation forms match"
    (doseq [body '((with-redefs [fixture-var :redefined] nil)
                   (clojure.core/with-redefs [fixture-var :redefined] nil)
                   (with-redefs-fn {} (fn [] nil))
                   (alter-var-root #'fixture-var identity))]
      (is (some? (#'runner/unsafe-call `(deftest fixture ~body))) (str body)))
    (doseq [body '((reset! (atom 0) 1)
                   (swap! (atom 0) inc))]
      (is (nil? (#'runner/unsafe-call `(deftest fixture ~body))) (str body)))))

(deftest shard-plan-balances-weights-and-keeps-units-whole
  (testing "without weights, the larger unit goes first and the spread vars are dealt in turn"
    (is (= [["q/x" "q/y" "q/z" "p/a" "p/c" "p/e"]
            ["p/s1" "p/s2" "p/b" "p/d"]]
           (runner/shard-plan [{:spread '[p/a p/b p/c p/d p/e] :units '[[p/s1 p/s2]]}
                               {:spread [] :units '[[q/x q/y q/z]]}]
                              2))))
  (testing "heaviest items first, each to the lightest worker, each worker's selectors heaviest first"
    (is (= [["p/slow"] ["p/mid" "p/b" "p/a"]]
           (runner/shard-plan [{:spread '[p/a p/b p/mid p/slow] :units []}] 2
                              '{p/slow 100 p/mid 60 p/a 10 p/b 20}))))
  (testing "units and spread vars are balanced separately"
    (is (= [["p/x" "u/a"] ["u/b" "p/y"]]
           (runner/shard-plan [{:spread '[p/x p/y] :units '[[u/a] [u/b]]}] 2
                              '{u/a 50 u/b 40 p/x 100 p/y 10}))))
  (testing "a zero weight counts as 1, so light units still spread"
    (is (= 2 (count (runner/shard-plan [{:spread [] :units '[[u/a u/b] [u/c]]}] 2 '{u/a 0 u/b 0 u/c 0})))))
  (testing "a var without a weight counts as the median known weight"
    (is (= [["p/slow" "p/b"] ["p/new" "p/mid"]]
           (runner/shard-plan [{:spread '[p/new p/b p/mid p/slow] :units []}] 2
                              '{p/slow 100 p/mid 60 p/b 20}))))
  (testing "a selection that fills only one worker runs in this process"
    (is (nil? (runner/shard-plan [{:spread [] :units '[[q/x q/y]]}] 6)))
    (is (nil? (runner/shard-plan [{:spread '[p/a p/b] :units []}] 1))))
  (testing "no more workers than items"
    (is (= 2 (count (runner/shard-plan [{:spread '[p/a p/b] :units []}] 6))))))

(deftest history-keeps-the-latest-time-of-each-var
  (is (= '{p/a 5 p/b 9 q/c 1}
         (runner/update-history '{p/a 3 p/b 9} [{:ns 'p :var nil :ms 40} {:ns 'p :var 'p/a :ms 5} {:ns 'q :var 'q/c :ms 1}])))
  (is (= '{p/a 5} (runner/update-history nil [{:var 'p/a :ms 5}]))))

(deftest worker-results-merge-and-a-failed-or-silent-worker-fails-the-run
  (let [ok {:counts {:test 2 :pass 5 :fail 0 :error 0}
            :timings [{:ns 'p :var nil :ms 10} {:ns 'p :var 'p/a :ms 7}]}
        other {:counts {:test 1 :pass 1 :fail 1 :error 0}
               :timings [{:ns 'p :var nil :ms 30} {:ns 'q :var nil :ms 4}]}
        merged (runner/merge-worker-results [{:index 0 :exit 0 :result ok}
                                             {:index 1 :exit 1 :result other}
                                             {:index 2 :exit 0 :result nil}])]
    (is (= {:test 3 :pass 6 :fail 1 :error 0} (:counts merged)))
    (testing "a namespace split across workers reports its slowest worker"
      (is (= #{{:ns 'p :ms 30} {:ns 'q :ms 4}} (set (remove :var (:timings merged))))))
    (is (= ["worker 1 exited 1" "worker 2 exited 0 without a result"] (:failures merged)))
    (is (empty? (:failures (runner/merge-worker-results [{:index 0 :exit 0 :result ok}])))
        "positive control: a passing worker with a result is no failure")))

(deftest a-sharded-run-reports-one-combined-summary
  (let [run #(deref (process/process ["bb" "test-clojure" "org-tasks.doctor-test" "org-tasks.root-test"]
                                     {:out :string :err :string
                                      :env (assoc (into {} (System/getenv)) "OT_TEST_WORKERS" %)}))
        sharded (run "2")
        single (run "1")
        ran #(re-seq #"Ran (\d+) tests" (:out %))]
    (is (zero? (:exit sharded)) (:out sharded))
    (is (str/includes? (:out sharded) "test-runner: worker 1 of 2"))
    (is (not (str/includes? (:out single) "test-runner: worker")) "positive control: one worker runs in-process")
    (is (= 1 (count (ran sharded))) "workers print no summary of their own")
    (is (some? (ran single)))
    (is (= (ran single) (ran sharded)))))
