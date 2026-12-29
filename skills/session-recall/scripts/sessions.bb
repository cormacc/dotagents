#!/usr/bin/env bb
;; Read the local pi session logs: the session-recall skill's reader, also used
;; by the retro skill's wide scope.
;;
;;   sessions.bb --help
;;
;; Selection is by the `cwd` in each session's header line, never by the encoded
;; directory name. Only the header line is read for selection; `extract` reads the
;; bodies of selected sessions only. The sessions directory defaults to
;; $RETRO_SESSIONS_DIR, then ~/.pi/agent/sessions. Dates are YYYY-MM-DD (UTC).
;; Output is JSON on stdout; errors are `error: <name>: <detail>` on stderr, exit 1.
;;
;; `list`, `extract` and `due` stop at a session file with a bad or unsupported
;; header. `find` and `search` skip such a file and report it under `skipped`.
;; Entry numbers are 0-based JSONL line numbers; entry 0 is the header.
;;
;; When `<root>/.tmp/herdr-orch/ledger/*.json` exists under a checkout of the
;; repository, `find` lists the delegated child sessions of a session, and
;; `search` leaves out hits from child sessions unless `--recursive` is given.
;; The reader only reads the ledger; it works the same without one.
(require '[babashka.classpath :as cp]
         '[babashka.cli :as cli]
         '[babashka.fs :as fs]
         '[babashka.process :as process]
         '[cheshire.core :as json]
         '[clojure.string :as str])
(import '(java.time LocalDate ZoneOffset Instant))

;; The #+SESSION: syntax and host name come from the org-tasks skill's
;; `org-tasks.session`, so that `ot`, `ot doctor` and this reader agree on
;; what a valid reference is. The two skills are installed side by side.
(cp/add-classpath (str (fs/path (fs/parent (fs/absolutize *file*))
                                ".." ".." "org-tasks" "scripts" "src")))
(require '[org-tasks.session :as session])

(def supported-version 3)
(def max-skeleton-lines 400)
(def user-limit 400)
(def arg-limit 120)
(def result-limit 200)

(defn fail! [name detail]
  (throw (ex-info (str name ": " detail) {:fail name})))

(defn- sh [dir & args]
  (let [{:keys [exit out]} @(process/process (into ["git" "-C" (str dir)] args)
                                             {:out :string :err :string})]
    (when (zero? exit) (str/trim out))))

(defn- norm [p] (str (fs/normalize (fs/absolutize p))))

(defn repo-roots
  "Main checkout and every registered worktree of the repository at `root`
  (this covers Herdr managed checkouts). A submodule's shared git directory is
  listed as a worktree but is not a checkout; its `core.worktree` names the
  main checkout, so list entries that are git directories are replaced by it."
  [root]
  (let [out (or (sh root "worktree" "list" "--porcelain")
                (fail! "not-a-git-repository" (str root)))
        listed (keep #(when (str/starts-with? % "worktree ") (subs % 9))
                     (str/split-lines out))
        git-dir? #(fs/directory? (fs/path % "objects"))
        common (some-> (sh root "rev-parse" "--path-format=absolute" "--git-common-dir"))
        main (when common
               (if-let [wt (sh common "config" "core.worktree")]
                 (str (fs/path common wt))
                 (when (= ".git" (str (fs/file-name common))) (str (fs/parent common)))))]
    (->> (concat [root main] (remove git-dir? listed))
         (remove nil?)
         (map norm)
         distinct
         vec)))

(defn inside?
  "Component-wise containment: /x/agents-other is not inside /x/agents."
  [root cwd]
  (let [parts #(vec (map str (fs/components (norm %))))
        r (parts root) c (parts cwd)]
    (and (<= (count r) (count c)) (= r (subvec c 0 (count r))))))

(defn check-header
  "Return {:header h}, {:skip [name detail]} for a bad or unsupported header,
  or nil for an empty file."
  [file]
  (try
    (with-open [rdr (clojure.java.io/reader (str file))]
      (when-let [line (first (line-seq rdr))]
        (let [h (try (json/parse-string line true) (catch Exception _ nil))]
          (cond
            (not (and (map? h) (= "session" (:type h))))
            {:skip ["bad-session-header" (str file)]}
            (not= supported-version (:version h))
            {:skip ["unsupported-session-version"
                    (str file " has version " (pr-str (:version h)) "; supported: " supported-version)]}
            :else {:header h}))))
    (catch java.io.IOException e
      {:skip ["unreadable-session" (str file ": " (ex-message e))]})))

(defn read-header [file]
  (let [{:keys [header skip]} (check-header file)]
    (when skip (apply fail! skip))
    header))

(defn sessions-dir [opts]
  (or (:sessions-dir opts) (System/getenv "RETRO_SESSIONS_DIR")
      (str (fs/path (System/getProperty "user.home") ".pi" "agent" "sessions"))))

(defn- day [s] (LocalDate/parse (subs s 0 10)))

(defn scan
  "All headers under the sessions directory, with the in-repo ones selected by
  `cwd`. Returns {:scanned n :sessions [...]}, oldest first."
  [opts]
  (let [dir (sessions-dir opts)
        roots (repo-roots (:root opts))
        since (some-> (:since opts) LocalDate/parse)
        until (some-> (:until opts) LocalDate/parse)
        files (when (fs/directory? dir) (sort (map str (fs/glob dir "*/*.jsonl"))))
        headed (keep (fn [f] (when-let [h (read-header f)] (assoc h :path f))) files)
        in-repo (filter (fn [h] (and (string? (:cwd h))
                                     (some #(inside? % (:cwd h)) roots)
                                     (or (nil? since) (not (.isBefore (day (:timestamp h)) since)))
                                     (or (nil? until) (not (.isAfter (day (:timestamp h)) until)))))
                        headed)]
    {:scanned (count files)
     :roots roots
     :sessions (->> in-repo
                    (map #(select-keys % [:id :timestamp :cwd :path]))
                    (sort-by :timestamp)
                    vec)}))

;; ---- extract ------------------------------------------------------------

(defn- clip [s n]
  (let [s (str/replace (str s) #"\s+" " ")]
    (if (> (count s) n) (str (subs s 0 n) "...") s)))

(defn- text-of [content]
  (if (string? content)
    content
    (str/join " " (keep #(when (= "text" (:type %)) (:text %)) content))))

(defn skeleton-lines [file]
  (with-open [rdr (clojure.java.io/reader file)]
    (doall
     (mapcat
      (fn [line]
        (let [r (try (json/parse-string line true) (catch Exception _ nil))
              m (:message r) ts (:timestamp r)]
          (when (= "message" (:type r))
            (case (:role m)
              "user" [(str ts " USER " (clip (text-of (:content m)) user-limit))]
              "assistant" (for [c (:content m) :when (= "toolCall" (:type c))]
                            (str ts " CALL " (:name c) " " (clip (json/generate-string (:arguments c)) arg-limit)))
              "toolResult" (when (:isError m)
                             [(str ts " FAIL " (:toolName m) " " (clip (text-of (:content m)) result-limit))])
              nil))))
      (line-seq rdr)))))

(defn extract [opts]
  (let [run (or (:run opts) (str "wide-" (.format (java.time.format.DateTimeFormatter/ofPattern "yyyyMMdd-HHmmss")
                                                 (java.time.LocalDateTime/now))))
        _ (when-not (re-matches #"[A-Za-z0-9][A-Za-z0-9._-]*" run) (fail! "bad-run-name" run))
        out (fs/path (norm (:root opts)) ".tmp" "retro" run)
        {:keys [scanned sessions]} (scan opts)]
    (fs/create-dirs out)
    {:run run
     :dir (str out)
     :scanned scanned
     :files (vec (for [s sessions
                       :let [lines (skeleton-lines (:path s))
                             cut (> (count lines) max-skeleton-lines)
                             f (str (fs/path out (str (:id s) ".txt")))]]
                   (do (spit f (str "# session " (:id s) " " (:timestamp s) " cwd " (:cwd s) "\n"
                                    (str/join "\n" (take max-skeleton-lines lines)) "\n"
                                    (when cut (str "# truncated: " (count lines) " lines\n"))))
                       {:id (:id s) :file f :lines (count lines) :truncated cut})))}))

;; ---- due ----------------------------------------------------------------

(defn wide-run-dates
  "Dates of `:KIND: wide-run` entries: the date of the nearest preceding
  top-level `* YYYY-MM-DD` heading."
  [log-text]
  (loop [[l & more] (str/split-lines log-text) date nil acc []]
    (cond
      (nil? l) acc
      (re-find #"^\* \d{4}-\d{2}-\d{2}" l) (recur more (LocalDate/parse (subs l 2 12)) acc)
      (and date (re-find #"^\s*:KIND:\s+wide-run\s*$" l)) (recur more date (conj acc date))
      :else (recur more date acc))))

(defn due [opts]
  (let [days (or (:days opts) 7)
        today (if (:today opts) (LocalDate/parse (:today opts)) (LocalDate/now ZoneOffset/UTC))
        ;; The marker may sit in any checkout's RETROLOG.org: an unmerged worktree
        ;; does not see the main checkout's newer entry otherwise.
        logs (map #(fs/path % "RETROLOG.org") (repo-roots (:root opts)))
        last-run (->> logs (filter fs/exists?) (mapcat #(wide-run-dates (slurp (str %)))) sort last)
        recent? (and last-run (.isAfter last-run (.minusDays today days)))
        ;; known-limit: counts whole days after the run, so a session started
        ;; later on the run's own day is missed; compare timestamps if that matters.
        since (if last-run (.plusDays last-run 1) (.minusDays today days))
        {:keys [scanned sessions]} (scan (assoc opts :since (str since)))
        sessions (remove #(= (:exclude-id opts) (:id %)) sessions)
        n (count sessions)]
    {:due (boolean (and (not recent?) (pos? n)))
     :last_wide_run (some-> last-run str)
     :since (str since)
     :days days
     :sessions_since n
     :scanned scanned}))

;; ---- ledger (optional, read-only) -----------------------------------------

(defn- try-repo-roots
  "repo-roots, or nil when `root` is not in a git repository."
  [root]
  (try (repo-roots root) (catch clojure.lang.ExceptionInfo _ nil)))

(defn- session-paths
  "Session file paths of a ledger `child-session` value or history list. Only
  `kind: path` values count; anything else is ignored."
  [v]
  (cond
    (nil? v) []
    (sequential? v) (mapcat session-paths v)
    (and (map? v) (= "path" (:kind v)) (string? (:value v))) [(norm (:value v))]
    :else []))

(defn read-ledger
  "Entries of every `.tmp/herdr-orch/ledger/*.json` under `roots`, each
  reduced to the documented fields. Returns {:dirs n :entries [...]}. A file
  that is not a JSON object is skipped. Never writes."
  [roots]
  (let [dirs (->> roots
                  (map #(fs/path % ".tmp" "herdr-orch" "ledger"))
                  (filter fs/directory?)
                  (map norm)
                  distinct)
        entries (for [d dirs
                      f (sort (map str (fs/glob d "*.json")))
                      :let [e (try (json/parse-string (slurp f) true) (catch Exception _ nil))]
                      :when (map? e)]
                  {:task (:task e)
                   :child (:child e)
                   :status (:status e)
                   :parent-session (when (string? (:parent-session e)) (norm (:parent-session e)))
                   :child-sessions (vec (distinct (concat (session-paths (:child-session e))
                                                          (session-paths (:child-session-history e)))))})]
    {:dirs (count dirs) :entries (vec entries)}))

(defn- children-of
  "Child sessions of the session file `path`, recursively, from ledger
  `entries`. A visited set stops cycles."
  [entries path]
  (letfn [(walk [p visited]
            (vec (for [e entries
                       :when (= p (:parent-session e))
                       c (:child-sessions e)
                       :when (not (contains? visited c))]
                   {:task (:task e) :child (:child e) :status (:status e) :path c
                    :children (walk c (conj visited c))})))]
    (walk path #{path})))

(defn- child-index
  "{child session path -> {:task :child :parent_session}} from ledger entries."
  [entries]
  (into {} (for [e entries c (:child-sessions e)]
             [c {:task (:task e) :child (:child e) :parent_session (:parent-session e)}])))

;; ---- find / read / search ------------------------------------------------

(defn- session-files [opts]
  (let [dir (sessions-dir opts)]
    (when (fs/directory? dir) (sort (map str (fs/glob dir "*/*.jsonl"))))))

(defn- locate
  "Session file for `id`: by file name first, then by header id."
  [opts id]
  (let [files (session-files opts)
        by-name (filter #(str/ends-with? (str (fs/file-name %)) (str "_" id ".jsonl")) files)]
    (or (first by-name)
        (first (filter #(= id (:id (:header (check-header %)))) files)))))

(defn- require-reference [s]
  (or (session/parse-reference s)
      (fail! "malformed-session-id" (pr-str s))))

(defn find-session [opts ref]
  (let [{:keys [id host]} (require-reference ref)
        host (or (:host opts) host)
        path (locate opts id)
        here (session/*hostname*)]
    (if-not path
      {:status "absent-on-host" :id id :host host :this_host here
       :detail (if (and host (not= host here))
                 (str "the session ran on " host "; its log is on that host")
                 "no session log with this ID on this host")}
      (let [{:keys [header skip]} (check-header path)
            roots (try-repo-roots (if (:root-given opts) (:root opts) (or (:cwd header) ".")))
            ledger (read-ledger (or roots []))]
        (cond-> {:status (if skip "unreadable" "found") :id id :host host :this_host here
                 :path (norm path) :timestamp (:timestamp header) :cwd (:cwd header)
                 :children (children-of (:entries ledger) (norm path))
                 :child_source (if (pos? (:dirs ledger)) "ledger" "unavailable")}
          skip (assoc :reason (first skip)))))))

(defn read-session [opts ref]
  (let [{:keys [id]} (require-reference ref)
        path (or (locate opts id) (fail! "absent-on-host" (str id " has no session log on this host")))
        from (max 0 (or (:from opts) 0))
        to (or (:to opts) (+ from 49))
        _ (when (< to from) (fail! "bad-window" (str "--to " to " is before --from " from)))]
    (with-open [rdr (clojure.java.io/reader path)]
      (let [lines (vec (line-seq rdr))]
        {:id id :path (norm path) :from from :to (min to (dec (count lines))) :total (count lines)
         :entries (vec (for [n (range from (min (inc to) (count lines)))
                             :let [line (nth lines n)
                                   v (try (json/parse-string line true) (catch Exception _ ::bad))]]
                         (if (= ::bad v) {:n n :raw line} {:n n :entry v})))}))))

(defn- json-forms
  "The forms in which `term` can appear in a JSONL line: as typed, and as
  JSON string content, where `\"`, `\\` and control characters are escaped."
  [term]
  (let [encoded (json/generate-string term)]
    (vec (distinct [term (subs encoded 1 (dec (count encoded)))]))))

(defn- candidate-files
  "Session files that contain any of `terms`, case-insensitively. Uses rg
  to prefilter when it is on PATH; the line scan below is authoritative."
  [opts terms]
  (let [files (session-files opts)]
    (if-let [rg (and (seq files) (fs/which "rg"))]
      (let [{:keys [exit out]} (apply process/shell {:out :string :err :string :continue true}
                                              (concat [(str rg) "-l" "-i" "-F" "--glob" "*.jsonl"]
                                                      (mapcat (fn [t] ["-e" t]) terms)
                                                      [(sessions-dir opts)]))]
        (case (int exit)
          0 (set (map norm (str/split-lines out)))
          1 #{}
          (set (map norm files))))
      (set (map norm files)))))

(defn- snippet [line lower-term]
  (let [i (str/index-of (str/lower-case line) lower-term)
        start (max 0 (- i 120))
        end (min (count line) (+ i (count lower-term) 120))]
    (str (when (pos? start) "...") (str/replace (subs line start end) #"\s+" " ")
         (when (< end (count line)) "..."))))

(defn- line-hits
  "Hits for the first of `lower-terms` that each line contains."
  [path lower-terms]
  (with-open [rdr (clojure.java.io/reader path)]
    (doall
     (keep-indexed
      (fn [n line]
        (when (pos? n)
          (let [lower-line (str/lower-case line)]
            (when-let [t (first (filter #(str/includes? lower-line %) lower-terms))]
              (let [r (try (json/parse-string line true) (catch Exception _ nil))]
                {:n n :type (:type r) :role (get-in r [:message :role])
                 :timestamp (:timestamp r) :snippet (snippet line t)})))))
      (line-seq rdr)))))

(defn search [opts term]
  (when (str/blank? term) (fail! "usage" "search needs a non-empty <term>"))
  (when-not (or (:all opts) (:root-given opts))
    (fail! "usage" "search needs --root <repo> or --all"))
  (let [all? (boolean (:all opts))
        roots (if all? (try-repo-roots (:root opts)) (repo-roots (:root opts)))
        since (some-> (:since opts) LocalDate/parse)
        until (some-> (:until opts) LocalDate/parse)
        recursive? (boolean (:recursive opts))
        limit (or (:limit opts) 40)
        ledger (read-ledger (or roots []))
        children (child-index (:entries ledger))
        files (session-files opts)
        terms (json-forms term)
        candidates (candidate-files opts terms)
        lower (mapv str/lower-case terms)
        checked (for [f files :when (contains? candidates (norm f))]
                  (assoc (check-header f) :path (norm f)))
        skipped (vec (for [c checked :when (:skip c)]
                       {:path (:path c) :reason (first (:skip c))}))
        selected (for [{:keys [header path]} checked
                       :when header
                       :when (or all? (and (string? (:cwd header))
                                           (some #(inside? % (:cwd header)) roots)))
                       :when (or (nil? since) (not (.isBefore (day (:timestamp header)) since)))
                       :when (or (nil? until) (not (.isAfter (day (:timestamp header)) until)))]
                   (assoc header :path path))
        selected (remove #(= (:exclude-id opts) (:id %)) selected)
        per-session (for [s (sort-by :timestamp #(compare %2 %1) selected)
                          :let [hits (line-hits (:path s) lower)]
                          :when (seq hits)]
                      {:session s :hits hits :child (get children (:path s))})
        excluded (if recursive? [] (filter :child per-session))
        included (if recursive? per-session (remove :child per-session))
        all-hits (for [{:keys [session hits child]} included
                       h hits]
                   (cond-> (merge {:id (:id session) :path (:path session) :cwd (:cwd session)
                                   :session_start (:timestamp session)}
                                  h)
                     child (assoc :child_of child)))]
    {:term term
     :scope (if all? "all" "repo")
     :roots roots
     :recursive recursive?
     :scanned (count files)
     :sessions_matched (count included)
     :hit_count (count all-hits)
     :truncated (> (count all-hits) limit)
     :hits (vec (take limit all-hits))
     :excluded_child_hits (reduce + 0 (map (comp count :hits) excluded))
     :child_filter (if (pos? (:dirs ledger)) "ledger" "unavailable")
     :skipped skipped}))

;; ---- main ---------------------------------------------------------------

(def usage
  "sessions.bb list    --root <repo> [--since D] [--until D] [--sessions-dir P]
sessions.bb extract --root <repo> [--since D] [--until D] [--run NAME] [--sessions-dir P]
sessions.bb due     --root <repo> [--days 7] [--today D] [--exclude-id SESSION_ID] [--sessions-dir P]
sessions.bb find    <session-id | #+SESSION: value> [--host H] [--root <repo>] [--sessions-dir P]
sessions.bb read    <session-id> [--from N] [--to M] [--sessions-dir P]
sessions.bb search  <term> (--root <repo> | --all) [-r|--recursive] [--since D] [--until D]
                    [--limit N] [--exclude-id SESSION_ID] [--sessions-dir P]")

(def spec {:root {:coerce :string} :since {:coerce :string} :until {:coerce :string}
           :run {:coerce :string} :days {:coerce :long} :today {:coerce :string}
           :sessions-dir {:coerce :string} :exclude-id {:coerce :string}
           :host {:coerce :string} :from {:coerce :long} :to {:coerce :long}
           :limit {:coerce :long} :all {:coerce :boolean}
           :recursive {:coerce :boolean :alias :r}
           :help {:coerce :boolean :alias :h}
           :positional {}})

(defn -main [[cmd & args]]
  (try
    (let [opts (cli/parse-opts args {:spec spec
                                     :restrict true
                                     :args->opts (when (#{"find" "read" "search"} cmd) [:positional])})
          opts (assoc opts :root-given (some? (:root opts)))
          opts (update opts :root #(or % "."))
          positional (some-> (:positional opts) str)
          need-arg #(or positional (fail! "usage" (str "sessions.bb " cmd " needs " %)))
          result (case (if (or (:help opts) (#{"--help" "-h"} cmd)) "help" cmd)
                   "help" usage
                   "list" (scan opts)
                   "extract" (extract opts)
                   "due" (due opts)
                   "find" (find-session opts (need-arg "<session-id>"))
                   "read" (read-session opts (need-arg "<session-id>"))
                   "search" (search opts (need-arg "<term>"))
                   (fail! "usage" "sessions.bb list|extract|due|find|read|search ..."))]
      (println (if (string? result) result (json/generate-string result {:pretty true}))))
    (catch clojure.lang.ExceptionInfo e
      (binding [*out* *err*] (println (str "error: " (ex-message e))))
      (System/exit 1))))

(when (= *file* (System/getProperty "babashka.file"))
  (-main *command-line-args*))
