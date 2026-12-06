#!/usr/bin/env bb
;; Checks that `run-suites` runs every command after a failure and reports each failure.
(require '[babashka.fs :as fs]
         '[clojure.string :as str]
         '[clojure.test :refer [deftest is run-tests]])

(load-file (str (fs/path (fs/parent *file*) "isolated-test-run.bb")))

(deftest a-failing-command-does-not-stop-later-commands
  (let [marker (str (fs/path (fs/create-temp-dir {:prefix "run-suites-test-"}) "ran"))
        commands [["-e" "(System/exit 3)"]
                  ["-e" (str "(spit " (pr-str marker) " \"ran\")")]
                  ["-e" "(System/exit 5)"]]
        out (java.io.StringWriter.)
        error (binding [*out* out]
                (try (run-suites commands) nil
                     (catch clojure.lang.ExceptionInfo e e)))]
    (is (fs/exists? marker) "the command after a failure still runs")
    (is (some? error) "a failure makes the run fail")
    (is (= [{:argv (first commands) :exit 3} {:argv (last commands) :exit 5}]
           (:failures (ex-data error))))
    (is (str/includes? (str out) "2 of 3 test commands failed"))))

(deftest commands-run-at-the-same-time-each-with-its-own-temporary-directory
  ;; The first command waits for a file that only the second command writes, so a
  ;; sequential run fails it. Each command records its TMPDIR.
  (let [dir (str (fs/create-temp-dir {:prefix "run-suites-test-"}))
        marker (str (fs/path dir "second-started"))
        tmp-of #(str (fs/path dir (str "tmp-" %)))
        commands [["-e" (str "(spit " (pr-str (tmp-of 1)) " (System/getenv \"TMPDIR\"))"
                             "(loop [n 0] (cond (babashka.fs/exists? " (pr-str marker) ") nil"
                             " (< n 100) (do (Thread/sleep 50) (recur (inc n)))"
                             " :else (System/exit 7)))")]
                  ["-e" (str "(spit " (pr-str (tmp-of 2)) " (System/getenv \"TMPDIR\"))"
                             "(spit " (pr-str marker) " \"x\")")]]]
    (is (nil? (binding [*out* (java.io.StringWriter.)] (run-suites commands)))
        "the waiting command saw the other command start")
    (is (not= (slurp (tmp-of 1)) (slurp (tmp-of 2))) "each command has its own TMPDIR")))

(deftest caller-session-variables-are-removed
  (is (= {"PATH" "/bin" "HOME" "/h" "PI_CODING_AGENT_DIR" "/p"}
         (without-caller-session-env
          {"PATH" "/bin" "HOME" "/h" "PI_CODING_AGENT_DIR" "/p"
           "HERDR_ORCH_TASK" "t" "HERDR_ENV" "1" "HC_TERMINAL_ID" "x" "PI_SESSION_ID" "s"}))))

(deftest all-commands-passing-returns-normally
  (is (nil? (binding [*out* (java.io.StringWriter.)]
              (run-suites [["-e" "nil"] ["-e" "nil"]])))))

(let [{:keys [fail error]} (run-tests)]
  (System/exit (if (zero? (+ fail error)) 0 1)))
