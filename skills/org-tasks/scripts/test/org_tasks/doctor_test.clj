(ns org-tasks.doctor-test
  "Tests for `org-tasks.doctor/run-doctor`.

  Mirrors `pi/extensions/tasks/doctor.test.ts`. Each scenario builds
  a small graph (parsed or synthesized) and asserts on which finding
  codes appear (or don't)."
  (:require [clojure.string :as str]
            [clojure.test :refer [deftest is testing]]
            [org-tasks.doctor :as doctor]
            [org-tasks.parser :as parser]))

(defn- count-of [findings code]
  (count (filter #(= code (:code %)) findings)))

(deftest clean-graph-no-findings
  (let [{:keys [tasks]}
        (parser/parse-tasks
         (str "* TODO Healthy\n"
              ":PROPERTIES:\n"
              ":CUSTOM_ID: 11111111-2222-4333-8444-555555555555\n"
              ":END:\n"
              "\n"
              "* DONE Closed\n"
              "CLOSED: [2026-04-25 Sat 12:00]\n"
              ":PROPERTIES:\n"
              ":CUSTOM_ID: 22222222-2222-4333-8444-555555555555\n"
              ":END:\n"))]
    (let [findings (doctor/run-doctor {:tasks tasks :selected-id nil})]
      (is (= [] findings))
      (is (str/includes? (doctor/format-findings-report findings)
                         "no issues found")))))

(deftest duplicate-id
  (let [{:keys [tasks]}
        (parser/parse-tasks
         (str "* TODO First\n"
              ":PROPERTIES:\n"
              ":CUSTOM_ID: dupe-aaaa-bbbb-cccc-dddddddddddd\n"
              ":END:\n"
              "\n"
              "* TODO Second\n"
              ":PROPERTIES:\n"
              ":CUSTOM_ID: dupe-aaaa-bbbb-cccc-dddddddddddd\n"
              ":END:\n"))
        findings (doctor/run-doctor {:tasks tasks :selected-id nil})]
    (is (= 2 (count-of findings :duplicate-id)))
    (is (every? #(= :error (:severity %))
                (filter #(= :duplicate-id (:code %)) findings)))))

(deftest broken-import
  (let [task {:level 1 :status "TODO" :priority nil
              :summary "Has bad import" :tags []
              :description "" :children []
              :property-lines [":CUSTOM_ID: import-aaaa-bbbb-cccc-dddddddddddd"]
              :logbook-lines [] :import-path "design/log/missing.org"
              :import-raw "[[file:design/log/missing.org]]"
              :import-error "ENOENT: no such file"
              :import-children []
              :closed nil
              :source-path "/tmp/TASKS.org"
              :line-number 1 :end-line 5}
        findings (doctor/run-doctor {:tasks [task] :selected-id nil})
        f (first (filter #(= :broken-import (:code %)) findings))]
    (is (= 1 (count-of findings :broken-import)))
    (is (= :error (:severity f)))
    (is (= "/tmp/TASKS.org" (get-in f [:location :file])))
    (is (= 1 (get-in f [:location :line])))))

(deftest import-child-with-file-root-no-saveability-finding
  (let [tasks [{:level 1 :status "STARTED" :priority nil
                :summary "Parent" :tags []
                :description "" :children []
                :property-lines [":CUSTOM_ID: 6593c6fc-d284-4f9e-b6b5-4c159345cd20"]
                :logbook-lines [] :import-path "plan.org"
                :import-raw "[[plan:plan.org]]" :import-error nil
                :import-children [{:level 2 :status "TODO" :priority nil
                                   :summary "Plan child" :tags []
                                   :description "" :children []
                                   :property-lines [":CUSTOM_ID: 9e2b9765-dd9d-4748-aed3-c3e3af0ea5e4"]
                                   :logbook-lines [] :import-path nil
                                   :import-raw nil :import-error nil
                                   :import-children nil :closed nil
                                   :source-path "/tmp/plan.org"
                                   :line-number 10 :end-line 15
                                   :file-root? true}]
                :closed nil
                :source-path "/tmp/TASKS.org"
                :line-number 1 :end-line 5
                :file-root? true}]
        findings (doctor/run-doctor {:tasks tasks :selected-id nil})]
    (is (zero? (count-of findings :import-child-not-saveable)))))

(deftest import-child-without-file-root-is-reported
  (let [tasks [{:level 1 :status "STARTED" :priority nil
                :summary "Parent" :tags []
                :description "" :children []
                :property-lines [":CUSTOM_ID: 6593c6fc-d284-4f9e-b6b5-4c159345cd20"]
                :logbook-lines [] :import-path "plan.org"
                :import-raw "[[plan:plan.org]]" :import-error nil
                :import-children [{:level 2 :status "TODO" :priority nil
                                   :summary "Plan child" :tags []
                                   :description "" :children []
                                   :property-lines [":CUSTOM_ID: 9e2b9765-dd9d-4748-aed3-c3e3af0ea5e4"]
                                   :logbook-lines [] :import-path nil
                                   :import-raw nil :import-error nil
                                   :import-children nil :closed nil
                                   :source-path "/tmp/plan.org"
                                   :line-number 10 :end-line 15
                                   :file-root? false}]
                :closed nil
                :source-path "/tmp/TASKS.org"
                :line-number 1 :end-line 5
                :file-root? true}]
        findings (doctor/run-doctor {:tasks tasks :selected-id nil})
        f (first (filter #(= :import-child-not-saveable (:code %)) findings))]
    (is (= 1 (count-of findings :import-child-not-saveable)))
    (is (= :warn (:severity f)))
    (is (= "/tmp/plan.org" (get-in f [:location :file])))
    (is (str/includes? (:message f) ":file-root?"))))

(deftest selected-not-found-reported
  (let [{:keys [tasks]}
        (parser/parse-tasks
         (str "* TODO Solo\n"
              ":PROPERTIES:\n"
              ":CUSTOM_ID: aaaa1111-2222-4333-8444-555555555555\n"
              ":END:\n"))
        findings (doctor/run-doctor
                  {:tasks tasks
                   :selected-id "ghost-aaaa-bbbb-cccc-dddddddddddd"
                   :selected-source-path "/tmp/TASKS.local.org"})
        f (first (filter #(= :selected-not-found (:code %)) findings))]
    (is (= 1 (count-of findings :selected-not-found)))
    (is (= "/tmp/TASKS.local.org" (get-in f [:location :file])))
    (is (str/includes? (:message f) "ot select --clear-stale"))))

(deftest selected-found-no-finding
  (let [{:keys [tasks]}
        (parser/parse-tasks
         (str "* TODO Solo\n"
              ":PROPERTIES:\n"
              ":CUSTOM_ID: bbbb1111-2222-4333-8444-555555555555\n"
              ":END:\n"))
        findings (doctor/run-doctor
                  {:tasks tasks
                   :selected-id "bbbb1111-2222-4333-8444-555555555555"})]
    (is (zero? (count-of findings :selected-not-found)))))

(deftest waiting-without-blocker
  (let [{:keys [tasks]}
        (parser/parse-tasks
         (str "* WAITING Bare wait\n"
              ":PROPERTIES:\n"
              ":CUSTOM_ID: cccc1111-2222-4333-8444-555555555555\n"
              ":END:\n"
              "\n"
              "* WAITING With blocker\n"
              ":PROPERTIES:\n"
              ":CUSTOM_ID: dddd1111-2222-4333-8444-555555555555\n"
              ":BLOCKED-BY: url:https://example.com\n"
              ":END:\n"))
        findings (doctor/run-doctor {:tasks tasks :selected-id nil})
        f (first (filter #(= :waiting-without-blocker (:code %)) findings))]
    (is (= 1 (count-of findings :waiting-without-blocker)))
    (is (= :warn (:severity f)))))

(deftest closed-without-timestamp-reported
  ;; The serializer normally restores CLOSED: when present; synthesize
  ;; the task directly to exercise the check.
  (let [task {:level 1 :status "DONE" :priority nil
              :summary "No CLOSED line" :tags []
              :description "" :children []
              :property-lines [":CUSTOM_ID: closed-aaaa-bbbb-cccc-dddddddddddd"]
              :logbook-lines [] :import-path nil :import-raw nil
              :import-error nil :closed nil
              :source-path "/tmp/TASKS.org"
              :line-number 1 :end-line 5}
        findings (doctor/run-doctor {:tasks [task] :selected-id nil})]
    (is (= 1 (count-of findings :closed-without-timestamp)))))

(deftest cancelled-with-closed-no-finding
  (let [{:keys [tasks]}
        (parser/parse-tasks
         (str "* CANCELLED Done\n"
              "CLOSED: [2026-04-25 Sat 12:00]\n"
              ":PROPERTIES:\n"
              ":CUSTOM_ID: aaa11111-2222-4333-8444-555555555555\n"
              ":END:\n"))]
    (is (zero? (count-of (doctor/run-doctor {:tasks tasks :selected-id nil})
                         :closed-without-timestamp)))))

(deftest stale-parent-status
  (let [{:keys [tasks]}
        (parser/parse-tasks
         (str "* TODO Parent\n"
              ":PROPERTIES:\n"
              ":CUSTOM_ID: parent11-2222-4333-8444-555555555555\n"
              ":END:\n"
              "** STARTED Child\n"
              ":PROPERTIES:\n"
              ":CUSTOM_ID: childaa1-2222-4333-8444-555555555555\n"
              ":END:\n"))
        findings (doctor/run-doctor {:tasks tasks :selected-id nil})]
    (is (= 1 (count-of findings :stale-parent-status)))))

(deftest parent-todo-children-todo-no-finding
  (let [{:keys [tasks]}
        (parser/parse-tasks
         (str "* TODO Parent\n"
              ":PROPERTIES:\n"
              ":CUSTOM_ID: parent22-2222-4333-8444-555555555555\n"
              ":END:\n"
              "** TODO Child\n"
              ":PROPERTIES:\n"
              ":CUSTOM_ID: childbb1-2222-4333-8444-555555555555\n"
              ":END:\n"))]
    (is (zero? (count-of (doctor/run-doctor {:tasks tasks :selected-id nil})
                         :stale-parent-status)))))

(deftest invalid-task-blocker
  (let [{:keys [tasks]}
        (parser/parse-tasks
         (str "* TODO Refers to ghost\n"
              ":PROPERTIES:\n"
              ":CUSTOM_ID: ghost001-2222-4333-8444-555555555555\n"
              ":BLOCKED-BY: task:does-not-exist-anywhere\n"
              ":BLOCKED-BY+: url:https://example.com\n"
              ":END:\n"))
        findings (doctor/run-doctor {:tasks tasks :selected-id nil})
        f (first (filter #(= :invalid-task-blocker (:code %)) findings))]
    (is (= 1 (count-of findings :invalid-task-blocker)))
    (is (= :error (:severity f)))))

(deftest invalid-bare-uuid-blocker-names-raw-token
  (let [missing "aaaaaaaa-2222-4333-8444-555555555555"
        {:keys [tasks]} (parser/parse-tasks
                          (str "* TODO Gated\n:PROPERTIES:\n:CUSTOM_ID: gated001-2222-4333-8444-555555555555\n:BLOCKED-BY: " missing "\n:END:\n"))
        f (first (filter #(= :invalid-task-blocker (:code %))
                         (doctor/run-doctor {:tasks tasks :selected-id nil})))]
    (is (= :error (:severity f)))
    (is (str/includes? (:message f) missing))))

(deftest opaque-task-blocker-names-task-tokens
  (let [dep-a "aaaaaaaa-2222-4333-8444-555555555555"
        dep-b "bbbbbbbb-2222-4333-8444-555555555555"
        {:keys [tasks]}
        (parser/parse-tasks
         (str "* TODO Gated by links\n"
              ":PROPERTIES:\n"
              ":CUSTOM_ID: gated001-2222-4333-8444-555555555555\n"
              ":BLOCKED-BY: [[task:" dep-a "]] [[task:" dep-b "][B]]\n"
              ":BLOCKED-BY+: human: [[task:" dep-a "]]\n"
              ":BLOCKED-BY+: human: review needed\n"
              ":BLOCKED-BY+: url:https://example.com/" dep-b "\n"
              ":BLOCKED-BY+: task:" dep-a "\n"
              ":END:\n"))
        findings (filter #(= :opaque-task-blocker (:code %))
                         (doctor/run-doctor {:tasks tasks :selected-id nil}))]
    (is (= 2 (count findings)) "only the two opaque values that name tasks")
    (is (every? #(= :warn (:severity %)) findings))
    (is (str/includes? (:message (first findings)) "Gated by links"))
    (is (str/includes? (:message (first findings))
                       (str "task:" dep-a ", task:" dep-b)))
    (is (str/includes? (doctor/format-findings-report findings)
                       "opaque-task-blocker (2):"))))

(deftest valid-task-blocker-no-finding
  (let [{:keys [tasks]}
        (parser/parse-tasks
         (str "* DONE Real dep\n"
              "CLOSED: [2026-05-01 Fri 09:00]\n"
              ":PROPERTIES:\n"
              ":CUSTOM_ID: realdep1-2222-4333-8444-555555555555\n"
              ":END:\n"
              "* TODO Gated\n"
              ":PROPERTIES:\n"
              ":CUSTOM_ID: gated001-2222-4333-8444-555555555555\n"
              ":BLOCKED-BY: task:realdep1-2222-4333-8444-555555555555\n"
              ":END:\n"))]
    (is (zero? (count-of (doctor/run-doctor {:tasks tasks :selected-id nil})
                         :invalid-task-blocker)))))

(deftest valid-protocol-files-no-findings
  (let [findings (doctor/run-doctor
                  {:tasks []
                   :selected-id nil
                   :protocol-files
                   {:setup {:path "/tmp/TASKS.setup.org"
                            :content (str "#+LINK: plan file:design/log/%s\n"
                                          "#+LINK: task file:../../TASKS.org::#%s\n"
                                          "#+LINK: archive file:../../TASKS.archive.org::#%s\n")}
                    :tasks {:path "/tmp/TASKS.org"
                            :content (str "#+TITLE: Project Tasks\n"
                                          "#+LINK: task file:TASKS.org::#%s\n"
                                          "#+LINK: archive file:TASKS.archive.org::#%s\n"
                                          "#+SETUPFILE: ./TASKS.local.org\n"
                                          "#+SETUPFILE: ./TASKS.setup.org\n")}}})]
    (is (zero? (count-of findings :missing-link-template)))
    (is (zero? (count-of findings :missing-local-setupfile)))
    (is (zero? (count-of findings :misordered-setupfile)))
    (is (zero? (count-of findings :misordered-link-template)))))

(deftest misordered-setupfile-reported
  (let [findings (doctor/run-doctor
                  {:tasks []
                   :selected-id nil
                   :protocol-files
                   {:setup {:path "/tmp/TASKS.setup.org"
                            :content (str "#+LINK: task file:../../TASKS.org::#%s\n"
                                          "#+LINK: archive file:../../TASKS.archive.org::#%s\n")}
                    :tasks {:path "/tmp/TASKS.org"
                            :content (str "#+TITLE: Project Tasks\n"
                                          "#+LINK: task file:TASKS.org::#%s\n"
                                          "#+LINK: archive file:TASKS.archive.org::#%s\n"
                                          "#+SETUPFILE: ./TASKS.setup.org\n"
                                          "#+SETUPFILE: ./TASKS.local.org\n")}}})]
    (is (= 1 (count-of findings :misordered-setupfile)))))

(deftest missing-local-setupfile
  (let [findings (doctor/run-doctor
                  {:tasks []
                   :selected-id nil
                   :protocol-files
                   {:setup {:path "/tmp/TASKS.setup.org"
                            :content (str "#+LINK: task file:../../TASKS.org::#%s\n"
                                          "#+LINK: archive file:../../TASKS.archive.org::#%s\n")}
                    :tasks {:path "/tmp/TASKS.org"
                            :content (str "#+TITLE: Project Tasks\n"
                                          "#+LINK: task file:TASKS.org::#%s\n"
                                          "#+LINK: archive file:TASKS.archive.org::#%s\n"
                                          "#+SETUPFILE: ./TASKS.setup.org\n")}}})]
    (is (= 1 (count-of findings :missing-local-setupfile)))))

(deftest spec-aware-record-requires-core-sections
  (let [content (str "#+NO_SPEC: true\n\n"
                     "* Summary\n"
                     "body\n"
                     "* Plan\n"
                     "** TODO Work\n"
                     ":PROPERTIES:\n"
                     ":CUSTOM_ID: 33333333-2222-4333-8444-555555555555\n"
                     ":END:\n"
                     "* Implementation\n"
                     "* Validation\n")
        {:keys [tasks]} (parser/parse-tasks content {:source-path "/repo/design/log/work.org"
                                                     :source-content content})
        findings (doctor/run-doctor {:tasks tasks :selected-id nil})]
    (is (= 1 (count-of findings :missing-record-section)))
    (is (= 1 (count-of findings :empty-validation-section)))))

(deftest spec-warns-when-declared-path-not-touched
  (let [content (str "#+SPEC: [[proj:docs/api.org]]\n\n"
                     "* Plan\n"
                     "** TODO Update API\n"
                     ":PROPERTIES:\n"
                     ":CUSTOM_ID: 33333333-2222-4333-8444-555555555555\n"
                     ":END:\n")
        {:keys [tasks]} (parser/parse-tasks content {:source-path "/repo/design/log/api.org"
                                                     :source-content content})
        findings (doctor/run-doctor {:tasks tasks
                                     :selected-id nil
                                     :changed-paths #{"src/api.clj"}})
        f (first (filter #(= :spec-untouched (:code %)) findings))]
    (is (= 1 (count-of findings :spec-untouched)))
    (is (= :warn (:severity f)))
    (is (str/includes? (:message f) "docs/api.org"))))

(deftest spec-passes-when-declared-path-touched
  (let [content (str "#+SPEC: [[proj:docs/api.org]]\n\n"
                     "* Plan\n"
                     "** TODO Update API\n"
                     ":PROPERTIES:\n"
                     ":CUSTOM_ID: 33333333-2222-4333-8444-555555555555\n"
                     ":END:\n")
        {:keys [tasks]} (parser/parse-tasks content {:source-path "/repo/design/log/api.org"
                                                     :source-content content})]
    (is (zero? (count-of (doctor/run-doctor {:tasks tasks
                                             :selected-id nil
                                             :changed-paths #{"docs/api.org"}})
                         :spec-untouched)))))

(deftest no-spec-opt-out-suppresses-untouched-warnings
  (let [content (str "#+SPEC: [[proj:docs/api.org]]\n"
                     "#+NO_SPEC: true\n\n"
                     "* Plan\n"
                     "** TODO Spike\n"
                     ":PROPERTIES:\n"
                     ":CUSTOM_ID: 33333333-2222-4333-8444-555555555555\n"
                     ":END:\n")
        {:keys [tasks]} (parser/parse-tasks content {:source-path "/repo/design/log/spike.org"
                                                     :source-content content})]
    (is (zero? (count-of (doctor/run-doctor {:tasks tasks
                                             :selected-id nil
                                             :changed-paths #{}})
                         :spec-untouched)))))

(deftest spec-bare-path-is-malformed
  (let [content (str "#+SPEC: docs/api.org\n\n"
                     "* Plan\n"
                     "** TODO Update API\n"
                     ":PROPERTIES:\n"
                     ":CUSTOM_ID: 33333333-2222-4333-8444-555555555555\n"
                     ":END:\n")
        {:keys [tasks]} (parser/parse-tasks content {:source-path "/repo/design/log/api.org"
                                                     :source-content content})
        findings (doctor/run-doctor {:tasks tasks
                                     :selected-id nil
                                     :changed-paths #{"src/api.clj"}})
        f (first (filter #(= :spec-value-malformed (:code %)) findings))]
    (is (= 1 (count-of findings :spec-value-malformed)))
    (is (zero? (count-of findings :spec-untouched)))
    (is (str/includes? (:message f) "docs/api.org"))))

(deftest spec-labelled-link-is-malformed
  (let [content (str "#+SPEC: [[proj:docs/api.org][API docs]]\n\n"
                     "* Plan\n"
                     "** TODO Update API\n"
                     ":PROPERTIES:\n"
                     ":CUSTOM_ID: 33333333-2222-4333-8444-555555555555\n"
                     ":END:\n")
        {:keys [tasks]} (parser/parse-tasks content {:source-path "/repo/design/log/api.org"
                                                     :source-content content})
        findings (doctor/run-doctor {:tasks tasks :selected-id nil})]
    (is (= 1 (count-of findings :spec-value-malformed)))))

(deftest protocol-spec-is-excluded-from-record-oriented-checks
  (let [tasks-content (str "#+SPEC: [[proj:design/SPEC.org]]\n\n"
                           "* Tasks\n"
                           "** TODO Work\n"
                           ":PROPERTIES:\n"
                           ":CUSTOM_ID: 33333333-2222-4333-8444-555555555555\n"
                           ":END:\n")
        record-content (str "#+SPEC: [[proj:design/SPEC.org]]\n\n"
                            "* Intent\n"
                            "* Summary\n"
                            "* Plan\n"
                            "** TODO Work\n"
                            ":PROPERTIES:\n"
                            ":CUSTOM_ID: 44444444-2222-4333-8444-555555555555\n"
                            ":END:\n"
                            "* Implementation\n")
        parsed-tasks (parser/parse-tasks tasks-content {:source-path "/repo/TASKS.org"
                                                        :source-content tasks-content})
        parsed-record (parser/parse-tasks record-content {:source-path "/repo/design/log/work.org"
                                                          :source-content record-content})
        findings (doctor/run-doctor {:tasks (concat (:tasks parsed-tasks) (:tasks parsed-record))
                                     :selected-id nil
                                     :changed-paths #{"src/code.clj"}
                                     :record-exclude-paths #{"/repo/TASKS.org"}})]
    (is (= 1 (count-of findings :spec-untouched)))
    (is (= "/repo/design/log/work.org" (get-in (first (filter #(= :spec-untouched (:code %)) findings))
                                               [:location :file])))
    (is (zero? (count-of (filter #(= "/repo/TASKS.org" (get-in % [:location :file])) findings)
                         :missing-record-section)))
    (is (zero? (count-of (filter #(= "/repo/TASKS.org" (get-in % [:location :file])) findings)
                         :spec-untouched)))))

(deftest spec-declaration-warns-on-dangling-path
  (let [tasks-content "#+SPEC: [[proj:design/SPEC.org]]\n"
        findings (doctor/run-doctor
                  {:tasks []
                   :selected-id nil
                   :protocol-files {:tasks {:path "/repo/TASKS.org" :content tasks-content}}
                   :spec-path-exists {"design/SPEC.org" false}})
        f (first (filter #(= :spec-path-dangling (:code %)) findings))]
    (is (= 1 (count-of findings :spec-path-dangling)))
    (is (= :warn (:severity f)))
    (is (str/includes? (:message f) "design/SPEC.org"))))

(deftest spec-declaration-no-finding-when-path-resolves
  (let [tasks-content "#+SPEC: [[proj:design/SPEC.org]]\n"
        findings (doctor/run-doctor
                  {:tasks []
                   :selected-id nil
                   :protocol-files {:tasks {:path "/repo/TASKS.org" :content tasks-content}}
                   :spec-path-exists {"design/SPEC.org" true}})]
    (is (zero? (count-of findings :spec-path-dangling)))))

(deftest spec-declaration-no-finding-when-absent
  (let [findings (doctor/run-doctor
                  {:tasks []
                   :selected-id nil
                   :protocol-files {:tasks {:path "/repo/TASKS.org" :content "#+TITLE: x\n"}}})]
    (is (zero? (count-of findings :spec-path-dangling)))
    (is (zero? (count-of findings :spec-value-malformed)))))

(deftest spec-declaration-malformed-bare-path
  (let [tasks-content "#+SPEC: design/SPEC.org\n"
        findings (doctor/run-doctor
                  {:tasks []
                   :selected-id nil
                   :protocol-files {:tasks {:path "/repo/TASKS.org" :content tasks-content}}})
        f (first (filter #(= :spec-value-malformed (:code %)) findings))]
    (is (= 1 (count-of findings :spec-value-malformed)))
    (is (str/includes? (:message f) "design/SPEC.org"))))

(deftest spec-citation-untested-fires-when-spec-cited-without-test
  (let [content (str "* Summary\n"
                     "** Acceptance\n"
                     "*** Core functionality\n"
                     "- [ ] Widget renders → spec:[[proj:design/specs/theming.org]]\n"
                     "* Plan\n"
                     "** TODO Work\n"
                     ":PROPERTIES:\n"
                     ":CUSTOM_ID: 33333333-2222-4333-8444-555555555555\n"
                     ":END:\n")
        {:keys [tasks]} (parser/parse-tasks content {:source-path "/repo/design/log/work.org"
                                                     :source-content content})
        findings (doctor/run-doctor {:tasks tasks :selected-id nil})
        f (first (filter #(= :spec-citation-untested (:code %)) findings))]
    (is (= 1 (count-of findings :spec-citation-untested)))
    (is (= :warn (:severity f)))
    (is (str/includes? (:message f) "Widget renders"))))

(deftest spec-citation-untested-does-not-fire-when-test-cited
  (let [content (str "* Summary\n"
                     "** Acceptance\n"
                     "*** Core functionality\n"
                     "- [ ] Widget renders → spec:[[proj:design/specs/theming.org]] test:`test/widget_test.clj` `dark-mode-render`\n"
                     "* Plan\n"
                     "** TODO Work\n"
                     ":PROPERTIES:\n"
                     ":CUSTOM_ID: 33333333-2222-4333-8444-555555555555\n"
                     ":END:\n")
        {:keys [tasks]} (parser/parse-tasks content {:source-path "/repo/design/log/work.org"
                                                     :source-content content})]
    (is (zero? (count-of (doctor/run-doctor {:tasks tasks :selected-id nil})
                         :spec-citation-untested)))))

(deftest spec-citation-untested-does-not-fire-when-cmd-cited
  (let [content (str "* Summary\n"
                     "** Acceptance\n"
                     "*** Core functionality\n"
                     "- [ ] Widget renders → spec:[[proj:design/specs/theming.org]] cmd:`bb test-clojure widget-test`\n"
                     "- [ ] Widget themes → spec:[[proj:design/specs/theming.org]] command:`not-a-cmd-token`\n"
                     "* Plan\n"
                     "** TODO Work\n"
                     ":PROPERTIES:\n"
                     ":CUSTOM_ID: 33333333-2222-4333-8444-555555555555\n"
                     ":END:\n")
        {:keys [tasks]} (parser/parse-tasks content {:source-path "/repo/design/log/work.org"
                                                     :source-content content})
        findings (doctor/run-doctor {:tasks tasks :selected-id nil})]
    ;; Positive control: the second criterion has no `cmd:` or `test:` token, so it still fires.
    (is (= 1 (count-of findings :spec-citation-untested)))
    (is (str/includes? (:message (first (filter #(= :spec-citation-untested (:code %)) findings)))
                       "Widget themes"))))

(deftest spec-citation-untested-does-not-fire-for-anti-criteria
  (let [content (str "* Summary\n"
                     "** Acceptance\n"
                     "*** Anti-criteria\n"
                     "- [ ] Must not: regress → spec:[[proj:design/specs/theming.org]]\n"
                     "* Plan\n"
                     "** TODO Work\n"
                     ":PROPERTIES:\n"
                     ":CUSTOM_ID: 33333333-2222-4333-8444-555555555555\n"
                     ":END:\n")
        {:keys [tasks]} (parser/parse-tasks content {:source-path "/repo/design/log/work.org"
                                                     :source-content content})]
    (is (zero? (count-of (doctor/run-doctor {:tasks tasks :selected-id nil})
                         :spec-citation-untested)))))

(deftest spec-citation-untested-no-finding-when-uncited
  (let [content (str "* Summary\n"
                     "** Acceptance\n"
                     "*** Core functionality\n"
                     "- [ ] Widget renders\n"
                     "* Plan\n"
                     "** TODO Work\n"
                     ":PROPERTIES:\n"
                     ":CUSTOM_ID: 33333333-2222-4333-8444-555555555555\n"
                     ":END:\n")
        {:keys [tasks]} (parser/parse-tasks content {:source-path "/repo/design/log/work.org"
                                                     :source-content content})]
    (is (zero? (count-of (doctor/run-doctor {:tasks tasks :selected-id nil})
                         :spec-citation-untested)))))

(deftest spec-stale-fires-when-linked-code-changed-but-spec-did-not
  (let [content (str "#+SPEC: [[proj:design/SPEC.org]]\n\n"
                     "* Plan\n"
                     "** TODO Update\n"
                     ":PROPERTIES:\n"
                     ":CUSTOM_ID: 33333333-2222-4333-8444-555555555555\n"
                     ":END:\n")
        {:keys [tasks]} (parser/parse-tasks content {:source-path "/repo/design/log/work.org"
                                                     :source-content content})
        findings (doctor/run-doctor {:tasks tasks
                                     :selected-id nil
                                     :changed-paths #{"src/api.clj"}
                                     :spec-linked-paths {"design/SPEC.org" #{"src/api.clj"}}})
        f (first (filter #(= :spec-stale (:code %)) findings))]
    (is (= 1 (count-of findings :spec-stale)))
    (is (= :warn (:severity f)))
    (is (str/includes? (:message f) "src/api.clj"))))

(deftest spec-stale-does-not-fire-when-spec-itself-changed
  (let [content (str "#+SPEC: [[proj:design/SPEC.org]]\n\n"
                     "* Plan\n"
                     "** TODO Update\n"
                     ":PROPERTIES:\n"
                     ":CUSTOM_ID: 33333333-2222-4333-8444-555555555555\n"
                     ":END:\n")
        {:keys [tasks]} (parser/parse-tasks content {:source-path "/repo/design/log/work.org"
                                                     :source-content content})]
    (is (zero? (count-of (doctor/run-doctor
                          {:tasks tasks
                           :selected-id nil
                           :changed-paths #{"src/api.clj" "design/SPEC.org"}
                           :spec-linked-paths {"design/SPEC.org" #{"src/api.clj"}}})
                         :spec-stale)))))

(deftest spec-stale-does-not-fire-when-nothing-linked-changed
  (let [content (str "#+SPEC: [[proj:design/SPEC.org]]\n\n"
                     "* Plan\n"
                     "** TODO Update\n"
                     ":PROPERTIES:\n"
                     ":CUSTOM_ID: 33333333-2222-4333-8444-555555555555\n"
                     ":END:\n")
        {:keys [tasks]} (parser/parse-tasks content {:source-path "/repo/design/log/work.org"
                                                     :source-content content})]
    (is (zero? (count-of (doctor/run-doctor
                          {:tasks tasks
                           :selected-id nil
                           :changed-paths #{"unrelated.clj"}
                           :spec-linked-paths {"design/SPEC.org" #{"src/api.clj"}}})
                         :spec-stale)))))

(deftest spec-malformed-reported-even-when-opted-out
  ;; `#+NO_SPEC:` suppresses the untouched reconciliation, but a
  ;; malformed value must still be flagged so nothing silently un-migrates.
  (let [content (str "#+SPEC: docs/api.org\n"
                     "#+NO_SPEC: true\n\n"
                     "* Plan\n"
                     "** TODO Update API\n"
                     ":PROPERTIES:\n"
                     ":CUSTOM_ID: 33333333-2222-4333-8444-555555555555\n"
                     ":END:\n")
        {:keys [tasks]} (parser/parse-tasks content {:source-path "/repo/design/log/api.org"
                                                     :source-content content})
        findings (doctor/run-doctor {:tasks tasks
                                     :selected-id nil
                                     :changed-paths #{"src/api.clj"}})]
    (is (= 1 (count-of findings :spec-value-malformed)))
    (is (zero? (count-of findings :spec-untouched)))))

(deftest spec-declaration-rejects-absolute-and-traversal-paths
  ;; proj: links must stay inside the repo root.
  (doseq [bad ["[[proj:/etc/passwd]]" "[[proj:../outside/x.org]]" "[[proj: design/SPEC.org]]"]]
    (let [tasks-content (str "#+SPEC: " bad "\n")
          findings (doctor/run-doctor
                    {:tasks []
                     :selected-id nil
                     :protocol-files {:tasks {:path "/repo/TASKS.org" :content tasks-content}}
                      ;; even if some caller claimed the path exists, a malformed
                      ;; value must never reach the dangling check.
                     :spec-path-exists {"/etc/passwd" true "../outside/x.org" true}})]
      (is (= 1 (count-of findings :spec-value-malformed)) (str bad " should be malformed"))
      (is (zero? (count-of findings :spec-path-dangling)) (str bad " must not reach dangling check")))))

(deftest extract-proj-link-path-accepts-only-safe-bare-links
  (is (= "skills/org-plan/SKILL.md" (doctor/extract-proj-link-path "[[proj:skills/org-plan/SKILL.md]]")))
  (is (= "design/specs/" (doctor/extract-proj-link-path "[[proj:design/specs/]]")))
  (doseq [bad ["design/SPEC.org"                    ; bare path
               "[[proj:design/SPEC.org][label]]"    ; labelled
               "[[file:design/SPEC.org]]"           ; wrong link type
               "[[proj:/abs/path]]"                 ; absolute
               "[[proj:../escape]]"                 ; traversal
               "[[proj: leading-space]]"            ; inner whitespace
               "[[proj:]]"                           ; empty
               nil ""]]
    (is (nil? (doctor/extract-proj-link-path bad)) (str (pr-str bad) " should not extract"))))

(deftest format-finding-line
  (let [f {:code :duplicate-id
           :severity :error
           :message "Duplicate :CUSTOM_ID: foo (2 occurrences)"
           :location {:file "/tmp/TASKS.org" :line 7 :heading "Some task"}}
        line (doctor/format-finding-line f)]
    (is (str/includes? line "[ERROR]"))
    (is (str/includes? line "duplicate-id"))
    (is (str/includes? line "/tmp/TASKS.org:7"))))

;; ── non-uuid-v4 / patterned-sibling-ids ──────────────────

(deftest non-uuid-v4-id-flags-hand-authored-ids
  (let [{:keys [tasks]}
        (parser/parse-tasks
         (str "* TODO Bad ID\n"
              ":PROPERTIES:\n"
              ":CUSTOM_ID: parent-id\n"
              ":END:\n"))
        findings (doctor/run-doctor {:tasks tasks :selected-id nil})
        f (first (filter #(= :non-uuid-v4-id (:code %)) findings))]
    (is (= 1 (count-of findings :non-uuid-v4-id)))
    (is (= :warn (:severity f)))
    (is (str/includes? (:message f) "ot uuid"))))

(deftest non-uuid-v4-id-passes-valid-v4
  (let [{:keys [tasks]}
        (parser/parse-tasks
         (str "* TODO Good\n"
              ":PROPERTIES:\n"
              ":CUSTOM_ID: 6593c6fc-d284-4f9e-b6b5-4c159345cd20\n"
              ":END:\n"))]
    (is (zero? (count-of (doctor/run-doctor {:tasks tasks :selected-id nil})
                         :non-uuid-v4-id)))))

(deftest patterned-sibling-ids-detected
  (let [{:keys [tasks]}
        (parser/parse-tasks
         (str "* TODO Plan A\n"
              ":PROPERTIES:\n"
              ":CUSTOM_ID: 1c5f0b32-9b62-4f8e-9b8c-3a6b2c4d0001\n"
              ":END:\n"
              "\n"
              "* TODO Plan B\n"
              ":PROPERTIES:\n"
              ":CUSTOM_ID: 1c5f0b32-9b62-4f8e-9b8c-3a6b2c4d0002\n"
              ":END:\n"))
        findings (doctor/run-doctor {:tasks tasks :selected-id nil})
        f (first (filter #(= :patterned-sibling-ids (:code %)) findings))]
    (is (= 2 (count-of findings :patterned-sibling-ids)))
    (is (= :warn (:severity f)))
    (is (str/includes? (:message f) "ot uuid"))))

(deftest patterned-sibling-ids-allows-random-v4
  (let [{:keys [tasks]}
        (parser/parse-tasks
         (str "* TODO Random A\n"
              ":PROPERTIES:\n"
              ":CUSTOM_ID: 6593c6fc-d284-4f9e-b6b5-4c159345cd20\n"
              ":END:\n"
              "\n"
              "* TODO Random B\n"
              ":PROPERTIES:\n"
              ":CUSTOM_ID: 9e2b9765-dd9d-4748-aed3-c3e3af0ea5e4\n"
              ":END:\n"))]
    (is (zero? (count-of (doctor/run-doctor {:tasks tasks :selected-id nil})
                         :patterned-sibling-ids)))))

(deftest format-findings-report-ordering
  (let [findings [{:code :duplicate-id :severity :error
                   :message "x" :location {:file "/a" :line 1}}
                  {:code :waiting-without-blocker :severity :warn
                   :message "y" :location {:file "/b" :line 2}}
                  {:code :inline-path-dangling :severity :warn
                   :message "z" :location {:file "/c" :line 3}}]
        report (doctor/format-findings-report findings)]
    (is (str/includes? report "3 findings"))
    (let [dup-idx (str/index-of report "duplicate-id")
          warn-idx (str/index-of report "waiting-without-blocker")
          citation-idx (str/index-of report "inline-path-dangling")]
      (is (< dup-idx warn-idx citation-idx)))))

(deftest inline-path-citation-dangling-is-reported
  (let [wrong "skills/org-tasks/scripts/src/org_tasks/test_runner.clj"
        valid "skills/org-tasks/scripts/test/org_tasks/test_runner.clj"
        content (str "* Summary\n"
                     "- Wrong citation: `" wrong "`\n"
                     "- Valid citation: =" valid "=\n"
                     "- Duplicate wrong citation: =" wrong "=\n"
                     "- URL: `https://example.test/src/file.clj`\n"
                     "- Absolute: `/tmp/file.clj`\n"
                     "- Glob: `skills/**/*.clj`\n"
                     "- Placeholder: `skills/<name>.clj`\n"
                     "- Basename: `file.clj`\n"
                     "- Illustrative root: `example/path.clj`\n"
                     "- Bare prose: " wrong "\n"
                     "- Double backticks: ``" wrong "``\n"
                     "#+BEGIN_SRC clojure\n"
                     "`" wrong "`\n"
                     "#+END_SRC\n"
                     "#+BEGIN_EXAMPLE\n"
                     "=" wrong "=\n"
                     "#+END_EXAMPLE\n"
                     "* Plan\n"
                     "** TODO Work\n"
                     ":PROPERTIES:\n"
                     ":CUSTOM_ID: 33333333-2222-4333-8444-555555555555\n"
                     ":END:\n")
        candidates (doctor/extract-inline-code-path-candidates content #{"skills"})
        {:keys [tasks]} (parser/parse-tasks content {:source-path "/repo/design/log/work.org"
                                                     :source-content content})
        findings (doctor/run-doctor
                  {:tasks tasks
                   :selected-id nil
                   :citation-first-segment-exists #{"skills"}
                   :citation-path-exists {wrong false valid true}})
        f (first (filter #(= :inline-path-dangling (:code %)) findings))]
    (is (= [{:path wrong :line 2} {:path valid :line 3}] candidates))
    (is (= 1 (count-of findings :inline-path-dangling)))
    (is (= :warn (:severity f)))
    (is (= {:file "/repo/design/log/work.org" :line 2} (:location f)))))

(deftest inline-path-scan-shields-matched-blocks
  (let [path "skills/org-tasks/scripts/test/org_tasks/doctor_test.clj"
        content (str "* Summary\n"
                     "#+BEGIN_QUOTE\n"
                     "`" path "`\n"
                     "#+END_SRC\n"
                     "`" path "`\n"
                     "#+END_QUOTE\n"
                     "`" path "`\n")]
    (is (= [{:path path :line 7}]
           (doctor/extract-inline-code-path-candidates content #{"skills"})))))

(deftest inline-path-scan-excludes-recognised-block-boundaries
  (let [path "skills/org-tasks/scripts/src/org_tasks/parser.clj"
        content (str "#+BEGIN_SRC clojure `" path "`\n"
                     "ignored `" path "`\n"
                     "#+END_SRC\n"
                     "Real citation: `" path "`\n")]
    (is (= [{:path path :line 4}]
           (doctor/extract-inline-code-path-candidates content #{"skills"})))))

(deftest done-with-unchecked-criteria-is-reported-with-exact-syntax-only
  (let [content (str "* DONE Needs attention\n"
                     "CLOSED: [2026-08-17 Mon 18:00]\n"
                     ":PROPERTIES:\n"
                     ":CUSTOM_ID: 6593c6fc-d284-4f9e-b6b5-4c159345cd20\n"
                     ":END:\n"
                     "- [ ] First unchecked criterion\n"
                     "- [ ] Second unchecked criterion\n"
                     " - [ ] Indented criterion does not count\n"
                     "- [ ] \n"
                     "\n"
                     "* DONE Complete\n"
                     "CLOSED: [2026-08-17 Mon 18:00]\n"
                     ":PROPERTIES:\n"
                     ":CUSTOM_ID: 9e2b9765-dd9d-4748-aed3-c3e3af0ea5e4\n"
                     ":END:\n"
                     "- [X] Completed criterion\n"
                     "\n"
                     "* CANCELLED Cancelled work\n"
                     "CLOSED: [2026-08-17 Mon 18:00]\n"
                     ":PROPERTIES:\n"
                     ":CUSTOM_ID: 1c5f0b32-9b62-4f8e-9b8c-3a6b2c4d0001\n"
                     ":END:\n"
                     "- [ ] Unchecked cancelled criterion\n"
                     "\n"
                     "* TODO Open work\n"
                     ":PROPERTIES:\n"
                     ":CUSTOM_ID: bbbbbbbb-2222-4222-8222-bbbbbbbbbbbb\n"
                     ":END:\n"
                     "- [X] Completed open criterion\n")
        {:keys [tasks]} (parser/parse-tasks content {:source-path "/repo/TASKS.org"})
        findings (doctor/run-doctor {:tasks tasks :selected-id nil})
        matches (filter #(= :done-with-unchecked-criteria (:code %)) findings)
        finding (first matches)
        report (doctor/format-findings-report findings)]
    (is (= 1 (count matches)))
    (when finding
      (is (= :warn (:severity finding)))
      (is (= {:file "/repo/TASKS.org" :line 1 :heading "Needs attention"}
             (:location finding)))
      (is (str/includes? (:message finding) "Needs attention"))
      (is (str/includes? (:message finding) "2 unchecked criteria")))
    (is (str/includes? report "done-with-unchecked-criteria"))))

(defn- record-tasks [header]
  (let [content (str header "\n"
                     "* Plan\n"
                     "** TODO Work\n"
                     ":PROPERTIES:\n"
                     ":CUSTOM_ID: 33333333-2222-4333-8444-555555555555\n"
                     ":END:\n")]
    (:tasks (parser/parse-tasks content {:source-path "/repo/design/log/s.org"
                                         :source-content content}))))

(deftest session-value-malformed-is-reported
  (let [findings (doctor/run-doctor
                  {:tasks (record-tasks "#+SESSION: 01a248b6 xps15 2026-12-06")
                   :selected-id nil})
        f (first (filter #(= :session-value-malformed (:code %)) findings))]
    (is (= 1 (count-of findings :session-value-malformed)))
    (is (= :warn (:severity f)))
    (is (str/includes? (:message f) "01a248b6 xps15 2026-12-06"))))

(deftest session-value-well-formed-no-finding-even-without-log
  ;; The session log is not on this host (or any test host); syntax is the
  ;; only check.
  (let [findings (doctor/run-doctor
                  {:tasks (record-tasks (str "#+SESSION: pi:01a248b6-852f-7188-9662-71c5220aa688 xps15 [2026-12-06 Sun 00:17]\n"
                                             "#+SESSION: pi:other-id strix [2026-12-07 Mon 09:05]"))
                   :selected-id nil})]
    (is (zero? (count-of findings :session-value-malformed)))
    (is (= 1 (count-of (doctor/run-doctor {:tasks (record-tasks "#+SESSION: pi:x h [bad]")
                                          :selected-id nil})
                       :session-value-malformed)))))
