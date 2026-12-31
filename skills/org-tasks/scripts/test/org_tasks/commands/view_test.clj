(ns org-tasks.commands.view-test
  (:require [babashka.fs :as fs]
            [clojure.string :as str]
            [clojure.test :refer [deftest is testing]]
            [babashka.process]
            [org-tasks.board :as board]
            [org-tasks.commands.test-util :refer :all]))

(defn- compact-json [root]
  (let [{:keys [out exit]} (run-cli! "--root" root "--format" "json" "compact")]
    (is (zero? exit))
    (parse-json-result out)))

(deftest compact-model-follows-the-selected-plan
  (with-temp-dir
    (fn [root]
      (bootstrap-linked-plan-graph! root)
      (testing "without a selection"
        (let [r (compact-json root)]
          (is (= "none" (:selection r)))
          (is (= [] (:rows r)))
          (is (= 4 (:total r)))
          (is (= [{:status "TODO" :count 4}] (:counts r)))
          (is (str/starts-with? (:title r) "Tasks :: "))
          (is (nil? (:plan r)))
          (is (= (set (map str [(fs/path root "TASKS.org") (fs/path root "TASKS.local.org")
                                (fs/path root "TASKS.setup.org")
                                (fs/path root "design" "log" "linked-plan.org")]))
                 (set (:files r)))
              "the protocol files, setup and the imported plan are watched; the archive is not")))
      (run-cli! "--root" root "status" linked-plan-child-id "STARTED" "--no-promote")
      (run-cli! "--root" root "select" linked-plan-parent-id)
      (testing "with the plan owner selected"
        (let [r (compact-json root)]
          (is (= "selected" (:selection r)))
          (is (= "linked-plan.org" (:plan r)))
          (is (str/ends-with? (:title r) " :: linked-plan.org"))
          (is (= [["task" "Parent with linked plan" false nil]
                  ["started" "Plan child" true "0/3"]
                  ["next" "Second plan child" false "..."]]
                 (map (juxt :role :summary :current :token) (:rows r)))
              "the started row is current and carries progress; hidden pending work adds the ellipsis")
          (is (= (str "Plan child [" (subs linked-plan-child-id 0 8) "]")
                 (:label (second (:rows r))))))))))

(deftest compact-text-prints-the-tui-compact-lines
  (with-temp-dir
    (fn [root]
      (bootstrap-linked-plan-graph! root)
      (run-cli! "--root" root "select" linked-plan-parent-id)
      (let [{:keys [out exit]} (run-cli! "--root" root "--no-color" "compact" "--width" "60")
            lines (str/split-lines out)]
        (is (zero? exit))
        (is (= 60 (count (first lines))) "the progress token is right-justified at --width")
        (is (str/starts-with? (first lines) "TODO Parent with linked plan ["))
        (is (str/ends-with? (first lines) " 0/3"))
        (is (= (str "... TODO Plan child [" (subs linked-plan-child-id 0 8) "]")
               (str/trimr (str/replace (second lines) #"\s+\.\.\.$" "")))))))
  (testing "without a selection, status counts replace the rows"
   (with-temp-dir
    (fn [root]
      (bootstrap-linked-plan-graph! root)
      (let [{:keys [out]} (run-cli! "--root" root "--no-color" "compact")]
        (is (= "4 tasks: 4 TODO" (str/trim out))))))))

(deftest machine-output-stays-clean-without-terminal-hints
  ;; A GUI app's subprocess has no TERM or COLORTERM. bling's colour
  ;; detection then prints to stdout while loading (fireworks 0.20.0), which
  ;; would precede the JSON envelope.
  (with-temp-dir
    (fn [root]
      (bootstrap-linked-plan-graph! root)
      (let [env {"PATH" (System/getenv "PATH") "HOME" (System/getProperty "user.home")}
            bb (str (fs/which "bb"))
            control (babashka.process/shell {:out :string :err :string :env env :continue true}
                                            bb "-e" "(require 'bling.core)")
            r (babashka.process/shell {:out :string :err :string :env env :continue true :dir root}
                                      (str (fs/absolutize "skills/org-tasks/scripts/ot")) "compact" "--format" "json")]
        (is (str/includes? (:out control) "color level could not be detected")
            "control: this environment still triggers the upstream stdout print")
        (is (zero? (:exit r)) (:err r))
        (is (str/starts-with? (:out r) "{") "stdout is only the JSON envelope")))))

(deftest compact-reports-a-load-failure-as-an-error-envelope
  (with-temp-dir
    (fn [root]
      (spit (str (fs/path root "TASKS.org"))
            "* Improvements\n** TODO Broken\n:PROPERTIES:\n:CUSTOM_ID: 11111111-1111-4111-8111-111111111111\n")
      (let [{:keys [err exit]} (run-cli! "--root" root "--format" "json" "compact")]
        (is (= 1 exit))
        (is (= "unterminated-drawer" (:code (parse-json-error err))))))))

(defn- board-id [n]
  (str (apply str (repeat 8 n)) "-2222-4333-8444-555555555555"))

(defn- board-task
  "Org text of a task. `n` names both the task and its id."
  [n heading & {:keys [level closed blocked-by] :or {level 2}}]
  (str (apply str (repeat level "*")) " " heading "\n"
       (when closed (str "CLOSED: [" closed "]\n"))
       ":PROPERTIES:\n:CUSTOM_ID: " (board-id n) "\n"
       (when blocked-by (str ":BLOCKED-BY: " blocked-by "\n"))
       ":END:\n"))

(defn- bootstrap-board-graph! [root]
  (fs/create-dirs (str (fs/path root "design" "log")))
  (spit (str (fs/path root "TASKS.setup.org")) setup-org-preamble)
  (spit (str (fs/path root "TASKS.org"))
        (str tasks-org-preamble
             "* Improvements\n"
             (board-task "1" "TODO Unset first")
             (board-task "2" "TODO [#C] Low" :blocked-by (str "task:" (board-id "6")))
             (board-task "3" "TODO [#A] High :one:two:")
             "#+IMPORT: [[plan:plan.org]]\n"
             (board-task "4" "TODO Unset second" :blocked-by (str "task:" (board-id "7")))
             (board-task "5" "TODO [#A] High second" :blocked-by "waiting on the vendor")
             (board-task "6" "STARTED Running")
             (board-task "a" "TODO Child of running" :level 3)
             (board-task "7" "DONE Older" :closed "2026-01-01 Thu 09:00"
                         :blocked-by (str "task:" (board-id "6")))
             (board-task "8" "DONE Newer" :closed "2026-02-01 Sun 09:00")
             (board-task "9" "DONE Undated")))
  (spit (str (fs/path root "TASKS.local.org"))
        (str "#+SELECTED: " (board-id "3") "\n"
             "* Local\n"
             (board-task "c" "CANCELLED [#A] Local cancelled" :closed "2026-03-01 Sun 09:00")))
  (spit (str (fs/path root "design" "log" "plan.org"))
        (str "* Plan\n"
             (board-task "d" "DONE Plan done" :closed "2026-01-01 Thu 09:00")
             (board-task "e" "CANCELLED Plan dropped" :level 3 :closed "2026-01-01 Thu 09:00")
             (board-task "f" "TODO Plan open"))))

(defn- board-json [root]
  (let [{:keys [out exit]} (run-cli! "--root" root "--format" "json" "board")]
    (is (zero? exit))
    (parse-json-result out)))

(deftest board-model-columns-cards-and-marks
  (with-temp-dir
    (fn [root]
      (bootstrap-board-graph! root)
      (let [r (board-json root)
            columns (into {} (map (juxt :status :cards)) (:columns r))
            cards (into {} (map (juxt :summary identity)) (mapcat :cards (:columns r)))
            summaries #(mapv :summary (get columns %))]
        (is (= [["TODO" 5] ["STARTED" 1] ["WAITING" 0] ["DONE" 3] ["CANCELLED" 1]]
               (map (juxt :status :count) (:columns r))))
        (is (= 10 (:total r)) "only top-level tasks are cards")
        (is (= ["High" "High second" "Low" "Unset first" "Unset second"] (summaries "TODO"))
            "priority, then file order")
        (is (= ["Newer" "Older" "Undated"] (summaries "DONE")) "most recently closed first")
        (is (= {:key (board-id "3") :id (board-id "3") :idPrefix "33333333" :status "TODO" :summary "High"
                :priority "A" :tags ["one" "two"] :progress {:done 2 :total 3}
                :progressText "2/3" :selected true :local false :blocked false
                :plan true :archivable false}
               (get cards "High")))
        (is (= {:priority nil :progress nil :progressText nil}
               (select-keys (get cards "Unset first") [:priority :progress :progressText])))
        (is (= "0/1" (:progressText (get cards "Running"))))
        (is (= #{"Low" "High second"} (set (map :summary (filter :blocked (vals cards)))))
            "open blockers and free text block; a DONE blocker or a closed task does not")
        (is (= #{"Newer" "Older" "Undated"}
               (set (map :summary (filter :archivable (vals cards))))))
        (is (true? (:local (get cards "Local cancelled"))))
        (is (= [(board-id "3") (board-id "3")] ((juxt :selectedId :selectedCard) r)))
        (is (= root (:root r)))
        (is (true? (:memory r)))
        (is (str/starts-with? (:title r) "Board :: "))
        (is (some #{(str (fs/path root "design" "log" "plan.org"))} (:files r))))
      (testing "a selected subtask has the card of its top-level task"
        (run-cli! "--root" root "select" (board-id "a"))
        (is (= [(board-id "a") (board-id "6")] ((juxt :selectedId :selectedCard) (board-json root)))))
      (testing "archivable matches what ot archive accepts"
        (let [refused (run-cli! "--root" root "archive" (board-id "c"))
              accepted (run-cli! "--root" root "archive" (board-id "7"))]
          (is (= 1 (:exit refused)))
          (is (zero? (:exit accepted))))))))

(deftest board-text-lists-each-column-and-card
  (with-temp-dir
    (fn [root]
      (bootstrap-board-graph! root)
      (let [{:keys [out exit]} (run-cli! "--root" root "board")
            lines (str/split-lines out)]
        (is (zero? exit))
        (is (= ["TODO (5)"
                "  High [33333333] [#A] :one:two: 2/3"
                "  High second [55555555] [#A] blocked"]
               (take 3 lines)))
        (is (= ["WAITING (0)" "DONE (3)"]
               (->> lines (drop-while #(not= "WAITING (0)" %)) (take 2))))))))

(deftest board-archivable-needs-an-unambiguous-id
  (let [node (fn [id] {:id id :status "DONE" :local false})
        archivable (fn [nodes]
                     (->> (board/model {:tasks nodes :task-tree nodes})
                          :columns (mapcat :cards) (map :archivable)))]
    (is (= [true] (archivable [(node "a")])))
    (is (= [false] (archivable [(node nil)])))
    (is (= [false false] (archivable [(node "a") (node "a")])))))

(defn- tree-rows [root]
  (let [{:keys [out exit]} (run-cli! "--root" root "--format" "json" "tree")]
    (is (zero? exit))
    (:rows (parse-json-result out))))

(deftest tree-rows-and-details
  (with-temp-dir
    (fn [root]
      (spit (str (fs/path root "TASKS.org"))
            (str "#+LINK: jira https://jira.example/%s\n* Improvements\n"
                 (board-task "1" "STARTED [#A] Parent :one:" :blocked-by (str "task:" (board-id "3")))
                 "See [[jira:AB-1]], [[file:a%20b c.org::*Part][the notes]] and [[file:gone.org]], [[task:gone]].\n"
                 (board-task "2" "DONE Child" :level 3 :closed "2026-01-01 Thu 09:00")
                 (str/replace (board-task "3" "TODO Other") ":END:" ":HANDOFF: Run =bb test= next\n:END:")
                 "Body\n** TODO No id\n"
                 (board-task "5" "TODO Waits" :blocked-by "url:https://x.y")
                 (board-task "4" "DONE Twin" :closed "2026-01-01 Thu 09:00")
                 (board-task "4" "DONE Twin" :closed "2026-01-01 Thu 09:00")))
      (spit (str (fs/path root "a%20b c.org")) "* Part\n")
      (spit (str (fs/path root "TASKS.local.org")) (str "#+SELECTED: " (board-id "1") "\n"))
      (let [[parent child other _ waits & twins] (tree-rows root)]
        (is (= {:label "Blocked by" :text "url:https://x.y" :url "https://x.y"} (first (:facts waits))))
        (is (= [[0 nil true true] [1 (board-id "1") false true] [0 nil false false]]
               (map (juxt :depth :parentKey :parent :emphasis) [parent child other]))
            "the selected task's subtree has the emphasis")
        (is (= [[false false] [false true] [false false]]
               (map (juxt :archivable :removable) [parent child other]))
            "a closed subtask can be removed, not archived")
        (is (= {:label "Blocked by" :text "Other" :url (str "task:" (board-id "3"))}
               (first (:facts parent))))
        (is (= (str "See [jira:AB-1](<https://jira.example/AB-1>), [the notes](<file:"
                    (fs/real-path root) "/a%2520b%20c.org>) and gone.org, task:gone.")
               (:markdown parent)))
        (is (= "> **Handoff:** Run `bb test` next\n\nBody" (:markdown other)))
        (is (= [["at 4"] ["at 5"]] (map (juxt :key) twins)) "an ambiguous id is no key")
        (is (= [false false] (map :archivable twins)))))))

(deftest a-subtask-with-the-id-of-its-ancestor-does-not-hang-a-view
  (with-temp-dir
    (fn [root]
      (spit (str (fs/path root "TASKS.org"))
            (str "* Improvements\n" (board-task "1" "TODO Parent") (board-task "2" "TODO Child" :level 3)
                 (board-task "1" "TODO Twin of the parent" :level 4)))
      (spit (str (fs/path root "TASKS.local.org")) (str "#+SELECTED: " (board-id "1") "\n"))
      (doseq [command ["list" "compact" "board" "tree"]]
        (let [result (deref (future (run-cli! "--root" root command)) 10000 nil)]
          (is (= 0 (:exit result)) command))))))
