(ns herdr-orch.call-env-test
  (:require [babashka.fs :as fs]
            [clojure.string :as str]
            [clojure.test :refer [deftest is testing]]
            [edamame.core :as edamame]
            [herdr-orch.backend :as backend]
            [herdr-orch.call-env :as call-env]
            [herdr-orch.cli :as cli]))

(def ^:private src-dir
  (str (fs/path (fs/parent (fs/parent (fs/parent (fs/absolutize *file*)))) "src" "herdr_orch")))

;; A direct read of the process environment or working directory outside the edge.
(def ^:private direct-read #"System/getenv|\"user\.dir\"|\"user\.home\"|fs/cwd")

(defn- direct-read-lines [text]
  (keep-indexed (fn [i line] (when (re-find direct-read line) (inc i))) (str/split-lines text)))

(defn- edge-rows
  "The rows that `call-env/snapshot!` spans in `text`."
  [text]
  (let [form (some #(when (and (seq? %) (= 'snapshot! (second %))) %)
                   (edamame/parse-string-all text {:all true :row-key :row :end-row-key :end-row}))]
    (set (range (:row (meta form)) (inc (:end-row (meta form)))))))

(deftest only-the-edge-reads-the-process-environment
  (let [files (fs/glob src-dir "*.clj")
        edge-file (str (fs/path src-dir "call_env.clj"))
        edge-text (slurp edge-file)
        edge-reads (direct-read-lines edge-text)]
    (is (< 10 (count files)) "positive control: the source directory resolves")
    (is (= 3 (count edge-reads)) "positive control: the scanner finds the edge's own reads")
    (is (seq (direct-read-lines "(System/getenv \"HOME\")")) "positive control: a planted read matches")
    (is (every? (edge-rows edge-text) edge-reads) "the edge's reads are inside snapshot!")
    (doseq [file files :when (not= edge-file (str file))]
      (is (empty? (direct-read-lines (slurp (str file))))
          (str (fs/file-name file) " reads the environment or working directory directly; use herdr-orch.call-env")))))

(deftest env->settings-applies-defaults-and-rejects-invalid-knobs
  (let [settings (fn [env] (:settings (call-env/env->settings {:env env :cwd "/w" :user-home "/u"})))
        defaults {:poll-interval-ms 1000 :waiting-interval-min-ms 60000 :max-stream-items 1000 :settle-close-ms 45000}]
    (is (= defaults (settings {})))
    (testing "zero, negative, unparseable and blank values keep the default"
      (doseq [raw ["0" "-5" "abc" "" "  " "1.5"]]
        (is (= defaults (settings {"ORCH_POLL_INTERVAL_MS" raw "ORCH_WAITING_INTERVAL_MIN_MS" raw
                                   "ORCH_MAX_STREAM_ITEMS" raw "ORCH_SETTLE_CLOSE_MS" raw}))
            (pr-str raw))))
    (is (= {:poll-interval-ms 5 :waiting-interval-min-ms 6 :max-stream-items 7 :settle-close-ms 8}
           (settings {"ORCH_POLL_INTERVAL_MS" " 5 " "ORCH_WAITING_INTERVAL_MIN_MS" "6"
                      "ORCH_MAX_STREAM_ITEMS" "7" "ORCH_SETTLE_CLOSE_MS" "8"})))))

(deftest env->settings-maps-host-parent-and-paths
  (let [s (call-env/env->settings
           {:env {"HERDR_ENV" "1" "HERDR_PANE_ID" "w:p" "HC_TERMINAL_ID" "" "HERDR_ORCH_PERSONA" "worker"
                  "HERDR_ORCH_ANONYMOUS" "" "HERDR_ORCH_SPAWNS" "scout" "PI_SESSION_FILE" ""
                  "HOME" "" "PATH" "/bin" "ORCH_ASSIGNMENT_ROOT" "/root" "HERDR_ORCH_PI_BIN" ""}
            :cwd "/work" :user-home "/passwd-home"})]
    (is (= {:herdr-env? true :herdr-pane "w:p" :herdr-workspace nil :hc-terminal nil :fake-ancestor-pids nil} (:host s)))
    (is (= "worker" (get-in s [:parent :persona])))
    (is (true? (get-in s [:parent :anonymous?])) "presence, not value, marks an anonymous caller")
    (is (= "scout" (get-in s [:parent :spawns])))
    (is (nil? (get-in s [:parent :pi-session-file])) "a blank session file is absent")
    (is (= {:home "/passwd-home" :cwd "/work" :path "/bin" :assignment-root "/root" :orch-bin nil :pi-bin nil :cache-home nil}
           (:paths s)) "a blank HOME falls back to user.home")
    (is (= "/h" (get-in (call-env/env->settings {:env {"HOME" "/h"} :user-home "/passwd-home"}) [:paths :home])))
    (is (false? (get-in (call-env/env->settings {:env {"HERDR_ENV" "true"}}) [:host :herdr-env?])) "only the literal 1 enables Herdr")))

(deftest parent-model-and-effort-fall-back-to-pi-only-at-the-root
  (let [pi {:pi-model "claude" :pi-provider "anthropic" :pi-reasoning-level "high"}]
    (is (= "anthropic/claude" (cli/parent-model-of pi "pi")))
    (is (= "claude" (cli/parent-model-of (dissoc pi :pi-provider) "pi")))
    (is (nil? (cli/parent-model-of pi "claude")) "a stray PI_MODEL under another kind is not inherited")
    (is (= "sonnet" (cli/parent-model-of (assoc pi :model "sonnet") "claude")) "an injected model wins for any kind")
    (is (= "high" (cli/parent-effort-of pi "pi")))
    (is (nil? (cli/parent-effort-of pi "codex")))
    (is (= "low" (cli/parent-effort-of (assoc pi :effort "low") "codex")))))

(deftest a-bound-snapshot-is-the-whole-environment-of-a-call
  (let [outer {:env {"ORCH_POLL_INTERVAL_MS" "7" "HOME" "/outer"} :cwd "/outer-cwd" :user-home "/u"}
        inner {:env {"HOME" "/inner"} :cwd "/inner-cwd" :user-home "/u"}]
    (call-env/with-snapshot outer
      (fn []
        (is (= 7 (cli/poll-interval-ms)))
        (is (= "/outer" (cli/home-directory)))
        (is (= "/outer-cwd" (cli/source-cwd)))
        (call-env/with-snapshot (fn [] (is (= "/outer" (call-env/home)) "a nested entry point keeps its caller's snapshot")))
        (call-env/with-snapshot inner (fn [] (is (= "/inner-cwd" (call-env/cwd)) "an explicit snapshot replaces it")))))
    (is (nil? call-env/*snapshot*) "the binding ends with the call")))

(deftest host-detection-reads-the-call-snapshot-without-process-probes
  (let [detect (fn [env] (call-env/with-snapshot {:env env :cwd "/" :user-home "/"}
                           #(backend/call-context backend/detect!)))]
    (is (= {:backend :herdr} (detect {"HERDR_ENV" "1"})))
    (is (nil? (detect {})))
    (is (nil? (detect {"HERDR_ENV" "0"})))))
