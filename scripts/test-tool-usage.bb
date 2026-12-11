#!/usr/bin/env bb

(require '[babashka.fs :as fs]
         '[babashka.process :as process]
         '[cheshire.core :as json]
         '[clojure.string :as str]
         '[clojure.test :refer [deftest is run-tests]])

(def root
  (str/trim (:out @(process/process ["git" "rev-parse" "--show-toplevel"]
                                    {:out :string :err :string}))))
(def runner (str (fs/path root "scripts" "tool-usage.bb")))

(defn msg [m] {:type "message" :message m})
(defn assistant [ctx & calls]
  (msg {:role "assistant" :usage {:input 1 :cacheRead (dec ctx) :cacheWrite 0}
        :content (vec (for [[id tool args] calls] {:type "toolCall" :id id :name tool :arguments args}))}))
(defn result [id tool text & {:keys [nested error]}]
  (msg (cond-> {:role "toolResult" :toolCallId id :toolName tool :isError (boolean error)
                :content [{:type "text" :text text}]}
         nested (assoc :nestedCalls {:calls (vec (for [n nested] {:id "n" :name n :status "ok"})) :complete true}))))

(defn write-session! [directory name entries]
  (let [path (str (fs/path directory (str name ".jsonl")))]
    (spit path (str (str/join "\n" (map json/generate-string entries)) "\n"))
    path))

(defn run! [& args]
  (let [proc @(process/process (into ["bb" runner] args) {:dir root :out :string :err :string})]
    {:proc proc :report (when (zero? (:exit proc)) (json/parse-string (:out proc) true))}))

(def secret "SECRET_RESULT_TEXT")
(def result-text (str secret (apply str (repeat 392 "x")))) ; 410 characters

(defn fixture []
  (let [temp (fs/create-temp-dir {:dir (str (fs/path root ".tmp")) :prefix "tool-usage-test-"})]
    ;; Session a: bash then read; two requests follow the bash result, then a compaction.
    (write-session! temp "2026-11-20T10-00-00-000Z_a"
                    [{:type "session"}
                     (msg {:role "system" :content "# Reviewer Agent"})
                     (assistant 1000 ["c1" "bash" {:command "cd x && rg SECRET_COMMAND_TEXT src"}])
                     (result "c1" "bash" result-text)
                     (assistant 2000 ["c2" "read" {:path "f"}])
                     (result "c2" "read" "12345678" :error true)
                     (assistant 3000)
                     {:type "compaction"}
                     (assistant 4000)])
    ;; Session b: codemode with nested reads; older than --since below.
    (write-session! temp "2026-11-01T10-00-00-000Z_b"
                    [(assistant 500 ["d1" "codemode" {:code "x"}])
                     (result "d1" "codemode" "abcd" :nested ["read" "read" "bash"])
                     (assistant 600)])
    temp))

(deftest reports-per-tool-sizes-without-content
  (let [temp (fixture)
        {:keys [proc report]} (run! "--root" (str temp))
        tools (into {} (map (juxt :tool identity) (:tools report)))
        bash (tools "bash")
        read (tools "read")]
    (is (zero? (:exit proc)) (:err proc))
    (is (= "tool-usage/v1" (:schema report)))
    (is (= 2 (:sessions report)) "positive control: both sessions counted")
    (is (= 6 (:requests report)))
    (is (= (+ 1000 2000 3000 4000 500 600) (:processed-input-tokens report)))
    (is (= 1 (:calls bash)))
    (is (= 1 (:nested-calls bash)))
    (is (= 410 (:result-chars bash)))
    (is (= (quot (* 410 2) 4) (:replay-tokens-est bash)) "two requests before the compaction")
    (is (= 2 (:sessions-used bash)))
    (is (= 1000 (get-in bash [:first-use-context-tokens :median])))
    (is (= 1 (:errors read)))
    (is (= 2 (:nested-calls read)))
    (is (= 2000 (get-in read [:first-use-context-tokens :sum])))
    (is (= [{:word "rg" :calls 1}] (mapv #(select-keys % [:word :calls]) (:bash-command-words report))))
    (is (not (str/includes? (:out proc) secret)) "tool-result text is not emitted")
    (is (not (str/includes? (:out proc) "SECRET_COMMAND_TEXT")) "command arguments are not emitted")))

(deftest filters-by-date-system-message-and-file-list
  (let [temp (fixture)
        since (:report (run! "--root" (str temp) "--since" "2026-11-10"))
        sys (:report (run! "--root" (str temp) "--system-contains" "# Reviewer Agent"))
        none (:report (run! "--root" (str temp) "--system-contains" "# Worker Agent"))
        list-file (str (fs/path temp "list.txt"))
        _ (spit list-file (str (fs/path temp "2026-11-01T10-00-00-000Z_b.jsonl") "\n"))
        files (:report (run! "--files" list-file))]
    (is (= 1 (:sessions since)))
    (is (= 1 (:sessions sys)))
    (is (= 2 (:files-scanned none)) "positive control: files were scanned")
    (is (= 0 (:sessions none)))
    (is (= 1 (:sessions files)))
    (is (= ["codemode" "bash" "read"] (sort-by {"codemode" 0 "bash" 1 "read" 2} (map :tool (:tools files)))))))

(deftest replay-follows-the-session-tree
  ;; e4 is on the path that the branch summary e5 abandons, so only e3 and e4
  ;; replay the result e2; e6 descends from e1, before the result.
  (let [temp (fs/create-temp-dir {:dir (str (fs/path root ".tmp")) :prefix "tool-usage-test-"})
        node (fn [id parent e] (assoc e :id id :parentId parent))
        _ (write-session! temp "2026-11-21T10-00-00-000Z_c"
                          [(node "e1" nil (assistant 1000 ["c1" "bash" {:command "cat f"}]))
                           (node "e2" "e1" (result "c1" "bash" (apply str (repeat 400 "y"))))
                           (node "e3" "e2" (assistant 2000))
                           (node "e4" "e3" (assistant 3000))
                           (node "e5" "e1" {:type "branch_summary" :fromId "e4" :summary "s"})
                           (node "e6" "e5" (assistant 4000))
                           (node "e7" "e6" (assistant 5000))])
        {:keys [proc report]} (run! "--root" (str temp))
        bash (first (filter #(= "bash" (:tool %)) (:tools report)))]
    (is (zero? (:exit proc)) (:err proc))
    (is (= 5 (:requests report)) "positive control: every request on every branch is processed")
    (is (= 400 (:result-chars bash)))
    (is (= (quot (* 400 2) 4) (:replay-tokens-est bash)) "abandoned branch only")))

(deftest help-is-side-effect-free
  (let [proc @(process/process ["bb" runner "--help"] {:dir root :out :string :err :string})]
    (is (zero? (:exit proc)) (:err proc))
    (is (str/includes? (:out proc) "Usage: bb tool-usage"))))

(let [{:keys [fail error]} (run-tests)]
  (System/exit (if (zero? (+ fail error)) 0 1)))
