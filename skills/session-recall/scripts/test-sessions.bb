#!/usr/bin/env bb
;; Fixture tests for sessions.bb: a temporary git repository with a linked
;; worktree and a temporary pi sessions directory. Never reads ~/.pi.

(require '[babashka.fs :as fs]
         '[babashka.process :as process]
         '[cheshire.core :as json]
         '[clojure.string :as str]
         '[clojure.test :refer [deftest is testing run-tests]])

(def script (str (fs/path (fs/parent (fs/absolutize *file*)) "sessions.bb")))

(defn sh! [dir & args]
  (let [p @(process/process (vec args) {:dir (str dir) :out :string :err :string})]
    (assert (zero? (:exit p)) (:err p))
    (:out p)))

(defn session-file! [sdir dirname id ts cwd & {:keys [version body] :or {version 3}}]
  (let [f (fs/path sdir dirname (str ts "_" id ".jsonl"))]
    (fs/create-dirs (fs/parent f))
    (spit (str f) (str (json/generate-string {:type "session" :version version :id id :timestamp ts :cwd cwd}) "\n"
                       (or body "")))
    (str f)))

(defn fixture!
  "A repo at <tmp>/agents with a managed worktree and a linked one outside it, and an empty sessions dir."
  []
  (let [tmp (str (fs/real-path (fs/create-temp-dir {:prefix "sessions-test-"})))
        repo (str (fs/path tmp "agents"))
        wt (str (fs/path repo ".tmp" "herdr-orch" "worktrees" "abc"))
        ext (str (fs/path tmp "linked-elsewhere"))]
    (fs/create-dirs repo)
    (sh! repo "git" "init" "-q")
    (sh! repo "git" "-c" "user.name=t" "-c" "user.email=t@t" "commit" "-q" "--allow-empty" "-m" "init")
    (fs/create-dirs (fs/parent wt))
    (sh! repo "git" "worktree" "add" "-q" "-b" "wt" wt)
    (sh! repo "git" "worktree" "add" "-q" "-b" "wt2" ext)
    {:tmp tmp :repo repo :wt wt :ext ext :sdir (str (fs/path tmp "sessions"))}))

(defn run [{:keys [repo sdir]} cmd & args]
  (let [p @(process/process (into ["bb" script cmd "--root" repo "--sessions-dir" sdir] args)
                            {:out :string :err :string})]
    (assoc p :json (when (and (zero? (:exit p)) (str/starts-with? (:out p) "{")) (json/parse-string (:out p) true)))))

(defn ids [r] (set (map :id (get-in r [:json :sessions]))))

(deftest prefix-sibling-excluded
  (let [{:keys [tmp repo sdir] :as fx} (fixture!)]
    (session-file! sdir "--a--" "in" "2026-11-20T10:00:00.000Z" repo)
    (session-file! sdir "--b--" "sibling" "2026-11-20T10:00:00.000Z" (str tmp "/agents-other"))
    (session-file! sdir "--c--" "subdir" "2026-11-20T10:00:00.000Z" (str repo "/skills"))
    (let [r (run fx "list")]
      (is (zero? (:exit r)) (:err r))
      (is (= #{"in" "subdir"} (ids r)))
      (is (= 3 (get-in r [:json :scanned]))))))

(deftest managed-worktree-included
  (let [{:keys [wt ext sdir] :as fx} (fixture!)]
    (session-file! sdir "--a--" "managed" "2026-11-20T10:00:00.000Z" wt)
    (session-file! sdir "--c--" "linked" "2026-11-20T10:00:00.000Z" (str ext "/src"))
    (session-file! sdir "--b--" "elsewhere" "2026-11-20T10:00:00.000Z" "/nowhere/else")
    (let [r (run fx "list")]
      (is (zero? (:exit r)) (:err r))
      (is (= #{"managed" "linked"} (ids r))))))

(deftest empty-window-control
  (let [{:keys [repo sdir] :as fx} (fixture!)]
    (session-file! sdir "--a--" "old" "2026-11-01T10:00:00.000Z" repo)
    (session-file! sdir "--a--" "old2" "2026-11-02T10:00:00.000Z" repo)
    (testing "control: the unwindowed list finds the sessions"
      (is (= #{"old" "old2"} (ids (run fx "list")))))
    (let [r (run fx "list" "--since" "2026-12-01")]
      (is (zero? (:exit r)) (:err r))
      (is (empty? (get-in r [:json :sessions])))
      (is (= 2 (get-in r [:json :scanned]))))))

(deftest unknown-version-fails
  (let [{:keys [repo sdir] :as fx} (fixture!)]
    (session-file! sdir "--a--" "ok" "2026-11-20T10:00:00.000Z" repo)
    (is (zero? (:exit (run fx "list"))) "control: version 3 is accepted")
    (session-file! sdir "--a--" "future" "2026-11-21T10:00:00.000Z" repo :version 4)
    (let [r (run fx "list")]
      (is (= 1 (:exit r)))
      (is (str/includes? (:err r) "unsupported-session-version")))))

(defn write-run! [fx date]
  (spit (str (fs/path (:repo fx) "RETROLOG.org"))
        (str "#+TITLE: Retro evidence log\n\n* " date " -- wide retro\n\n** Wide retro\n:PROPERTIES:\n:KIND: wide-run\n:WINDOW: 2026-11-01..2026-11-10\n:END:\n")))

(deftest not-due-recent-run
  (let [{:keys [repo sdir] :as fx} (fixture!)]
    (session-file! sdir "--a--" "s" "2026-11-26T10:00:00.000Z" repo)
    (testing "control: with no run entry the same sessions make it due"
      (is (true? (get-in (run fx "due" "--today" "2026-11-27") [:json :due]))))
    (write-run! fx "2026-11-24 Tue")
    (let [r (run fx "due" "--today" "2026-11-27")]
      (is (zero? (:exit r)) (:err r))
      (is (false? (get-in r [:json :due])))
      (is (= "2026-11-24" (get-in r [:json :last_wide_run])))
      (is (= 1 (get-in r [:json :sessions_since]))))))

(deftest marker-in-other-checkout-counts
  (let [{:keys [repo wt sdir] :as fx} (fixture!)]
    (session-file! sdir "--a--" "s" "2026-11-26T10:00:00.000Z" repo)
    (write-run! (assoc fx :repo repo) "2026-11-24 Tue")
    (let [r (run (assoc fx :repo wt) "due" "--today" "2026-11-27")]
      (is (zero? (:exit r)) (:err r))
      (is (false? (get-in r [:json :due])))
      (is (= "2026-11-24" (get-in r [:json :last_wide_run]))))))

(deftest exclude-id-skips-calling-session
  (let [{:keys [repo sdir] :as fx} (fixture!)]
    (session-file! sdir "--a--" "me" "2026-11-26T10:00:00.000Z" repo)
    (is (true? (get-in (run fx "due" "--today" "2026-11-27") [:json :due])) "control")
    (let [r (run fx "due" "--today" "2026-11-27" "--exclude-id" "me")]
      (is (false? (get-in r [:json :due])))
      (is (= 0 (get-in r [:json :sessions_since]))))))

(deftest indented-kind-line-counts
  (let [{:keys [repo sdir] :as fx} (fixture!)]
    (session-file! sdir "--a--" "s" "2026-11-26T10:00:00.000Z" repo)
    (spit (str (fs/path repo "RETROLOG.org"))
          "* 2026-11-24 Tue -- wide retro\n** Wide retro\n  :PROPERTIES:\n  :KIND: wide-run\n  :END:\n")
    (is (= "2026-11-24" (get-in (run fx "due" "--today" "2026-11-27") [:json :last_wide_run])))))

(deftest not-due-no-sessions
  (let [{:keys [repo sdir] :as fx} (fixture!)]
    (session-file! sdir "--a--" "outside" "2026-11-26T10:00:00.000Z" "/nowhere/else")
    (session-file! sdir "--a--" "stale" "2026-10-01T10:00:00.000Z" repo)
    (let [r (run fx "due" "--today" "2026-11-27")]
      (is (zero? (:exit r)) (:err r))
      (is (false? (get-in r [:json :due])))
      (is (= 0 (get-in r [:json :sessions_since])))
      (is (= 2 (get-in r [:json :scanned]))))))

(deftest due-after-seven-days
  (let [{:keys [repo sdir] :as fx} (fixture!)]
    (session-file! sdir "--a--" "s" "2026-11-26T10:00:00.000Z" repo)
    (write-run! fx "2026-11-20 Fri")
    (testing "six days after the run: not due"
      (is (false? (get-in (run fx "due" "--today" "2026-11-26") [:json :due]))))
    (testing "seven days after the run: due"
      (let [r (run fx "due" "--today" "2026-11-27")]
        (is (true? (get-in r [:json :due])))
        (is (= "2026-11-20" (get-in r [:json :last_wide_run])))))))

(deftest run-day-session-does-not-count
  (let [{:keys [repo sdir] :as fx} (fixture!)]
    (session-file! sdir "--a--" "wide" "2026-11-20T10:00:00.000Z" repo)
    (write-run! fx "2026-11-20 Fri")
    (let [r (run fx "due" "--today" "2026-11-27")]
      (is (false? (get-in r [:json :due])) "the wide-retro session itself is not new")
      (is (= 0 (get-in r [:json :sessions_since]))))
    (testing "control: a session on a later date makes it due"
      (session-file! sdir "--a--" "next" "2026-11-21T10:00:00.000Z" repo)
      (is (true? (get-in (run fx "due" "--today" "2026-11-27") [:json :due]))))))

(deftest extract-writes-only-under-repo-tmp
  (let [{:keys [repo sdir] :as fx} (fixture!)
        body (str (json/generate-string {:type "message" :timestamp "2026-11-20T10:00:01.000Z" :message {:role "user" :content [{:type "text" :text "hello"}]}}) "\n"
                  (json/generate-string {:type "message" :timestamp "2026-11-20T10:00:02.000Z" :message {:role "toolResult" :toolName "bash" :isError true :content [{:type "text" :text "boom"}]}}) "\n")]
    (session-file! sdir "--a--" "s1" "2026-11-20T10:00:00.000Z" repo :body body)
    (let [r (run fx "extract" "--run" "t1")
          f (get-in r [:json :files 0 :file])]
      (is (zero? (:exit r)) (:err r))
      (is (str/starts-with? f (str repo "/.tmp/retro/t1/")))
      (is (str/includes? (slurp f) "USER hello"))
      (is (str/includes? (slurp f) "FAIL bash boom")))
    (is (= 1 (:exit (run fx "extract" "--run" "../escape"))))))

(defn msg [ts role text]
  (str (json/generate-string {:type "message" :timestamp ts :message {:role role :content [{:type "text" :text text}]}}) "\n"))

(defn run-bare
  "Run without the default --root, for commands that do not need it."
  [{:keys [sdir]} cmd & args]
  (let [p @(process/process (into ["bb" script cmd "--sessions-dir" sdir] args)
                            {:out :string :err :string})]
    (assoc p :json (when (zero? (:exit p)) (json/parse-string (:out p) true)))))

(deftest find-returns-path
  (let [{:keys [repo sdir] :as fx} (fixture!)
        f (session-file! sdir "--a--" "s-1" "2026-11-20T10:00:00.000Z" repo)]
    (let [r (run-bare fx "find" "s-1")]
      (is (zero? (:exit r)) (:err r))
      (is (= "found" (get-in r [:json :status])))
      (is (= f (get-in r [:json :path]))))
    (testing "a whole #+SESSION: value is accepted"
      (is (= f (get-in (run-bare fx "find" "pi:s-1 somehost [2026-11-20 Fri 10:00]") [:json :path]))))))

(deftest find-absent-on-host-is-not-malformed
  (let [{:keys [repo sdir] :as fx} (fixture!)]
    (session-file! sdir "--a--" "here" "2026-11-20T10:00:00.000Z" repo)
    (is (= "found" (get-in (run-bare fx "find" "here") [:json :status])) "control")
    (let [r (run-bare fx "find" "pi:elsewhere strix [2026-11-20 Fri 10:00]")]
      (is (zero? (:exit r)) (:err r))
      (is (= "absent-on-host" (get-in r [:json :status])))
      (is (= "strix" (get-in r [:json :host]))))
    (let [r (run-bare fx "find" "not an id!")]
      (is (= 1 (:exit r)))
      (is (str/includes? (:err r) "malformed-session-id")))))

(deftest read-returns-verbatim-window-with-tool-results
  (let [{:keys [repo sdir] :as fx} (fixture!)
        tool {:type "message" :timestamp "2026-11-20T10:00:02.000Z"
              :message {:role "toolResult" :toolName "bash" :isError false
                        :content [{:type "text" :text "full tool output"}]}}
        body (str (msg "2026-11-20T10:00:01.000Z" "user" "first")
                  (json/generate-string tool) "\n"
                  (msg "2026-11-20T10:00:03.000Z" "user" "third"))]
    (session-file! sdir "--a--" "s" "2026-11-20T10:00:00.000Z" repo :body body)
    (let [r (run-bare fx "read" "s" "--from" "2" "--to" "3")]
      (is (zero? (:exit r)) (:err r))
      (is (= [2 3] (map :n (get-in r [:json :entries]))))
      (is (= tool (get-in r [:json :entries 0 :entry])))
      (is (= 4 (get-in r [:json :total]))))))

(deftest search-root-scopes-by-cwd
  (let [{:keys [repo wt sdir] :as fx} (fixture!)]
    (session-file! sdir "--a--" "in" "2026-11-20T10:00:00.000Z" repo :body (msg "t" "user" "find the Needle here"))
    (session-file! sdir "--w--" "wt" "2026-11-21T10:00:00.000Z" wt :body (msg "t" "user" "needle in worktree"))
    (session-file! sdir "--b--" "out" "2026-11-20T10:00:00.000Z" "/nowhere/else" :body (msg "t" "user" "needle outside"))
    (let [r (run fx "search" "needle")]
      (is (zero? (:exit r)) (:err r))
      (is (= #{"in" "wt"} (set (map :id (get-in r [:json :hits])))))
      (is (= "wt" (get-in r [:json :hits 0 :id])) "newest session first")
      (is (= 1 (get-in r [:json :hits 0 :n]))))
    (testing "--all includes any cwd"
      (let [r (run-bare fx "search" "needle" "--all")]
        (is (zero? (:exit r)) (:err r))
        (is (= #{"in" "wt" "out"} (set (map :id (get-in r [:json :hits])))))))
    (testing "search without a scope is a usage error"
      (is (= 1 (:exit (run-bare fx "search" "needle")))))))

(deftest bad-header-does-not-stop-find-or-search
  (let [{:keys [repo sdir] :as fx} (fixture!)]
    (session-file! sdir "--a--" "good" "2026-11-20T10:00:00.000Z" repo :body (msg "t" "user" "needle"))
    (session-file! sdir "--a--" "future" "2026-11-21T10:00:00.000Z" repo :version 4 :body (msg "t" "user" "needle"))
    (let [bad (fs/path sdir "--a--" "2026-11-22T10:00:00.000Z_broken.jsonl")]
      (spit (str bad) "not json\nneedle\n"))
    (testing "control: list still stops at the unsupported header"
      (is (= 1 (:exit (run fx "list")))))
    (let [r (run fx "search" "needle")]
      (is (zero? (:exit r)) (:err r))
      (is (= ["good"] (map :id (get-in r [:json :hits]))))
      (is (= #{"bad-session-header" "unsupported-session-version"}
             (set (map :reason (get-in r [:json :skipped]))))))
    (is (= "found" (get-in (run-bare fx "find" "good") [:json :status])))))

(deftest search-matches-text-that-json-escapes
  (let [{:keys [repo sdir] :as fx} (fixture!)
        text "Error: file \"foo.txt\" not found at C:\\tmp"]
    (session-file! sdir "--a--" "s" "2026-11-20T10:00:00.000Z" repo :body (msg "t" "toolResult" text))
    (testing "control: a plain token matches"
      (is (= 1 (get-in (run fx "search" "foo.txt") [:json :hit_count]))))
    (testing "a quoted phrase matches"
      (is (= 1 (get-in (run fx "search" "file \"foo.txt\" not found") [:json :hit_count]))))
    (testing "a backslash path matches"
      (is (= 1 (get-in (run fx "search" "C:\\tmp") [:json :hit_count]))))))

;; ---- ledger -----------------------------------------------------------

(defn ledger! [root task child parent-path child-session & {:keys [history raw]}]
  (let [d (fs/path root ".tmp" "herdr-orch" "ledger")]
    (fs/create-dirs d)
    (spit (str (fs/path d (str task ".json")))
          (or raw
              (json/generate-string {:task task :child child :status "COMPLETE"
                                     :parent-session parent-path
                                     :child-session child-session
                                     :child-session-history history})))))

(defn path-session [p] {:agent "pi" :kind "path" :source "herdr:pi" :value p})

(defn ledger-fixture!
  "Parent with two children, one of which has a child; plus a bad entry and a null child-session."
  []
  (let [{:keys [repo wt sdir] :as fx} (fixture!)
        parent (session-file! sdir "--a--" "parent" "2026-11-20T10:00:00.000Z" repo :body (msg "t" "user" "needle parent"))
        c1 (session-file! sdir "--w--" "child1" "2026-11-20T10:01:00.000Z" wt :body (msg "t" "user" "needle child one"))
        c2 (session-file! sdir "--a--" "child2" "2026-11-20T10:02:00.000Z" repo :body (msg "t" "user" "needle child two"))
        g (session-file! sdir "--w--" "grand" "2026-11-20T10:03:00.000Z" wt :body (msg "t" "user" "needle grandchild"))]
    (ledger! repo "t1" "worker-t1" parent (path-session c1))
    (ledger! repo "t2" "scout-t2" parent (path-session c2))
    (ledger! wt "t3" "reviewer-t3" c1 nil :history [(path-session g)])
    (ledger! repo "t4" "worker-t4" parent nil)
    (ledger! repo "bad" nil nil nil :raw "{not json")
    (assoc fx :parent parent :c1 c1 :c2 c2 :g g)))

(deftest no-ledger-gives-unavailable-filter
  (let [{:keys [repo sdir] :as fx} (fixture!)]
    (session-file! sdir "--a--" "p" "2026-11-20T10:00:00.000Z" repo :body (msg "t" "user" "needle"))
    (let [r (run fx "search" "needle")
          f (run-bare fx "find" "p")]
      (is (zero? (:exit r)) (:err r))
      (is (= "unavailable" (get-in r [:json :child_filter])))
      (is (= 0 (get-in r [:json :excluded_child_hits])))
      (is (= ["p"] (map :id (get-in r [:json :hits]))))
      (is (= "" (:err r)))
      (is (= [] (get-in f [:json :children])))
      (is (= "unavailable" (get-in f [:json :child_source]))))))

(deftest find-lists-children-recursively-from-ledger
  (let [{:keys [repo c1 c2 g] :as fx} (ledger-fixture!)
        r (run-bare fx "find" "parent" "--root" repo)
        kids (get-in r [:json :children])]
    (is (zero? (:exit r)) (:err r))
    (is (= "ledger" (get-in r [:json :child_source])))
    (is (= #{c1 c2} (set (map :path kids))))
    (is (= {:task "t1" :child "worker-t1" :status "COMPLETE"}
           (select-keys (first (filter #(= c1 (:path %)) kids)) [:task :child :status])))
    (is (= [g] (map :path (:children (first (filter #(= c1 (:path %)) kids))))) "grandchild")
    (testing "without --root the header cwd selects the ledger"
      (is (= #{c1 c2} (set (map :path (get-in (run-bare fx "find" "parent") [:json :children]))))))))

(deftest search-excludes-children-unless-recursive
  (let [fx (ledger-fixture!)
        plain (run fx "search" "needle")
        rec (run fx "search" "needle" "--recursive")
        short (run fx "search" "needle" "-r")]
    (is (zero? (:exit plain)) (:err plain))
    (is (= ["parent"] (map :id (get-in plain [:json :hits]))))
    (is (= 3 (get-in plain [:json :excluded_child_hits])))
    (is (= "ledger" (get-in plain [:json :child_filter])))
    (is (= #{"parent" "child1" "child2" "grand"} (set (map :id (get-in rec [:json :hits])))))
    (is (= 0 (get-in rec [:json :excluded_child_hits])))
    (is (= {:task "t3" :child "reviewer-t3"}
           (select-keys (:child_of (first (filter #(= "grand" (:id %)) (get-in rec [:json :hits]))))
                        [:task :child])))
    (is (nil? (:child_of (first (filter #(= "parent" (:id %)) (get-in rec [:json :hits]))))))
    (is (= (:json rec) (:json short)) "-r and --recursive are the same")))

(deftest reader-never-writes-ledger
  (let [{:keys [repo] :as fx} (ledger-fixture!)
        d (fs/path repo ".tmp" "herdr-orch" "ledger")
        snap #(into {} (for [f (fs/glob d "**")] [(str f) (when (fs/regular-file? f) (slurp (str f)))]))
        before (snap)]
    (run fx "search" "needle" "-r")
    (run-bare fx "find" "parent")
    (is (= before (snap)))))

(deftest unknown-options-fail-and-help-does-nothing
  (let [{:keys [repo] :as fx} (fixture!)]
    (is (= 1 (:exit (run fx "list" "--sinse" "2026-11-20"))) "a mistyped filter must not widen the result")
    (let [r (run fx "extract" "--help")]
      (is (zero? (:exit r)) (:err r))
      (is (str/includes? (:out r) "sessions.bb extract"))
      (is (not (fs/exists? (fs/path repo ".tmp" "retro")))))))

(let [{:keys [fail error]} (run-tests)]
  (System/exit (if (zero? (+ fail error)) 0 1)))
