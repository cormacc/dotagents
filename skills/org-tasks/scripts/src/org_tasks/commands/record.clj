(ns org-tasks.commands.record
  "`ot` record path / record create / record session command handlers."
  (:require [babashka.fs :as fs]
            [babashka.process :as process]
            [clojure.string :as str]
            [org-tasks.effective :as effective]
            [org-tasks.loader :as loader]
            [org-tasks.links :as links]
            [org-tasks.output :as out]
            [org-tasks.parser :as parser]
            [org-tasks.paths :as paths]
            [org-tasks.session :as session]
            [org-tasks.tree :as tree]
            [org-tasks.commands.util :refer [positional-arg load-context
                                             resolve-required-id guard!]]))

;; ── ot record path / create ──────────────────────────────────────

(def ^:private default-plans-dir "./design/log")

(defn- slugify [^String s]
  (let [norm (-> (or s "")
                 str/lower-case
                 (str/replace #"[^a-z0-9]+" "-")
                 (str/replace #"^-+|-+$" ""))
        capped (if (> (count norm) 40) (subs norm 0 40) norm)
        trimmed (str/replace capped #"-+$" "")]
    (if (seq trimmed) trimmed "plan")))

(defn- plan-dir-from-template [template]
  (cond
    (nil? template) default-plans-dir
    (not (str/starts-with? template "file:")) default-plans-dir
    :else (let [stripped (subs template (count "file:"))
                before (if (str/includes? stripped "%s")
                         (subs stripped 0 (str/index-of stripped "%s"))
                         stripped)
                trimmed (str/replace before #"/+$" "")]
            (if (seq trimmed) trimmed default-plans-dir))))

(defn- read-plans-dir [project-root tasks-path]
  (try
    (let [content (slurp tasks-path)
          effective (try (effective/read-effective-org-content
                          project-root tasks-path content)
                         (catch Throwable _ content))]
      (plan-dir-from-template (get (parser/parse-link-templates effective) "plan")))
    (catch Throwable _ default-plans-dir)))

(defn- join-plan-dir [dir filename]
  (let [trimmed (str/replace (or dir ".") #"/+$" "")
        trimmed (if (str/blank? trimmed) "." trimmed)]
    (cond
      (or (= trimmed ".") (= trimmed "./")) (str "./" filename)
      (str/starts-with? trimmed "./") (str "./" (fs/path (subs trimmed 2) filename))
      :else (str (fs/path trimmed filename)))))

(defn- suggest-plan-path [task project-root tasks-path]
  (let [today (str (java.time.LocalDate/now))
        slug  (slugify (or (:summary task) "plan"))
        filename (str today "-" slug ".org")
        plans-dir (read-plans-dir project-root tasks-path)]
    (join-plan-dir plans-dir filename)))

(defn record-path-cmd [{:keys [opts] :as result}]
  (let [{:keys [project-root tasks files]} (load-context opts)
        id (positional-arg result :id)
        t (resolve-required-id tasks id opts)
        suggested (suggest-plan-path t project-root (:tasks files))]
    (out/emit-result opts {:taskId (parser/get-task-id t) :suggested suggested
                           :text/lines [suggested]})))

(defn- safe-org-link-description? [^String summary]
  (and summary (seq summary) (not (re-find #"[\[\]\r\n]" summary))))

(defn- parent-link-target [task kind]
  (when-let [id (parser/get-task-id task)]
    (let [summary (:summary task)]
      (if (safe-org-link-description? summary)
        (str "[[" (name kind) ":" id "][" summary "]]")
        (str "[[" (name kind) ":" id "]]")))))

(defn- rebase-migrated-import [project-root plan-path task]
  (if-not (:import-path task)
    {:task task}
    (let [target (links/resolve-task-link-target project-root task (:import-path task))]
      (if (and target (fs/exists? target))
        (let [path (str (fs/relativize (fs/parent plan-path) target))]
          {:task (assoc task :import-path path :import-raw (str "[[file:" path "]]"))})
        {:error {:code "validation"
                 :message (str "Migrated import does not resolve to an existing project file: "
                               (:import-path task))}}))))

(defn- relevel-for-plan
  "Return a re-levelled, import-rebased `task` or its migration error."
  [project-root plan-path parent-level task]
  (let [{rebased :task error :error} (rebase-migrated-import project-root plan-path task)]
    (if error
      {:error error}
      (loop [remaining (:children rebased) children []]
        (if-let [child (first remaining)]
          (let [result (relevel-for-plan project-root plan-path parent-level child)]
            (if-let [error (:error result)]
              {:error error}
              (recur (rest remaining) (conj children (:task result)))))
          {:task (-> rebased
                     (assoc :level (max 2 (inc (- (:level rebased) parent-level)))
                            :children children)
                     ;; Import-expanded children are loader state, not on-disk children to
                     ;; copy into a newly scaffolded record.
                     (dissoc :import-children))})))))

(defn- migrated-plan-block [project-root plan-path parent-task]
  (loop [remaining (:children parent-task) children []]
    (if-let [child (first remaining)]
      (let [result (relevel-for-plan project-root plan-path (:level parent-task) child)]
        (if-let [error (:error result)]
          {:error error}
          (recur (rest remaining) (conj children (:task result)))))
      {:plan-block (when (seq children)
                     (str/trim-newline (parser/serialize-tasks children)))})))

(defn- scaffold-plan-content [task setup-file-rel-path plan-block]
  (let [parent-link (parent-link-target task :task)]
    (str/join "\n"
              (filter some?
                      [(str "#+TITLE: " (:summary task))
                       (str "#+DATE: " (parser/format-org-date))
                       (when parent-link (str "#+PARENT: " parent-link))
                       (str "#+SETUPFILE: " setup-file-rel-path)
                       ""
                       "* Intent"
                       ""
                       "* Summary"
                       ""
                       "* Plan"
                       plan-block
                       ""
                       "* Implementation"
                       ""]))))

(defn- git-log-commits
  "Shell out to `git log --oneline --since/--until` and return commit
  SHAs. Returns nil when git is unavailable or the call fails."
  [project-root since until]
  (try
    (let [args (cond-> ["git" "log" "--oneline"]
                 since (concat ["--since" since])
                 until (concat ["--until" until])
                 true  vec)
          {:keys [exit out]} (process/shell {:out :string :err :string
                                              :continue true :dir project-root}
                                             (first args) (rest args))]
      (when (zero? exit)
        (->> (str/split-lines out)
             (mapv (fn [line] (first (str/split line #"\s" 2))))
             (filterv seq))))
    (catch Throwable _ nil)))

(defn- record-import [project-root tasks-path task abs]
  (let [source (:source-path task)
        plan-root (paths/resolve-project-path project-root project-root
                                             (read-plans-dir project-root tasks-path))
        suffix (when plan-root (str (fs/relativize plan-root abs)))
        plan-link (when suffix (str "plan:" suffix))
        path (if (and plan-link
                      (not= ".." (first (str/split suffix #"/")))
                      (= abs (links/resolve-task-link-target project-root task plan-link)))
               plan-link
               (str (fs/relativize (fs/parent source) abs)))]
    {:path path :raw (str "[[" (when-not (= path plan-link) "file:") path "]]")}))

(defn- write-session-line!
  "Add `current-session` to the record at `abs`. Return true when the record
  did not already name the session. Write nothing when `dry-run?`."
  [abs current-session dry-run?]
  (let [content (or (loader/safe-slurp abs) "")
        updated (session/add-session-line content current-session)
        added? (not= content updated)]
    (when (and added? (not dry-run?))
      (when-not (= content (or (loader/safe-slurp abs) ""))
        (throw (ex-info (str "File changed on disk since it was loaded: " abs)
                        {:code :conflict :file (str abs)})))
      (loader/atomic-write abs updated))
    added?))

(defn- invalid-session-error
  "A `validation` error when `current-session` would write a value that
  does not fit the `#+SESSION:` syntax, else nil."
  [current-session]
  (when-let [bad (and current-session (seq (session/invalid-components current-session)))]
    {:code "validation"
     :message (str "Invalid #+SESSION: "
                   (str/join ", " (map (fn [k] (str (name k) " " (pr-str (get current-session k))))
                                       bad))
                   "; expected pi:<session-id> <host> [YYYY-MM-DD Day HH:MM]")}))

(defn- missing-id-error [command]
  {:code "argument-error" :message (str "ot record " command " requires a task id.")})

(declare ^:private record-session*)

(defn record-session-cmd
  "Append the current agent session to the change-record that a task imports."
  [{:keys [opts] :as result}]
  (let [id (positional-arg result :id)]
    (if (str/blank? id)
      (out/emit-error opts (missing-id-error "session"))
      (record-session* opts id))))

(defn- record-session* [opts id]
  (let [{:keys [project-root tasks]} (load-context opts)
        target (resolve-required-id tasks id opts)
        full-id (parser/get-task-id target)
        abs (when (:import-path target)
              (links/resolve-task-link-target project-root target (:import-path target)))
        current-session (session/current-session opts)]
    (cond
      (nil? (:import-path target))
      (out/emit-error opts {:code "no-record"
                            :message (str "Task " full-id " has no #+IMPORT: change-record.")})

      (or (nil? abs) (not (fs/exists? abs)))
      (out/emit-error opts {:code "validation"
                            :message (str "Change-record does not resolve to an existing project file: "
                                          (:import-path target))})

      (nil? current-session)
      (out/emit-error opts {:code "no-session"
                            :message "No session known: set PI_SESSION_ID or pass --session <id>."})

      (invalid-session-error current-session)
      (out/emit-error opts (invalid-session-error current-session))

      :else
      (let [value (session/format-value current-session)
            added? (guard! opts #(write-session-line! abs current-session (:dry-run opts)))]
        (out/emit-result opts {:taskId full-id
                               :recordPath (str abs)
                               :session value
                               :added added?
                               :text/lines [(str (if added? "Added #+SESSION: " "Already present: ")
                                                 value " → " abs)]})))))

(defn record-create-cmd [{:keys [opts] :as result}]
  (let [{:keys [project-root tasks files]} (load-context opts)
        id   (positional-arg result :id)
        mode (or (:mode opts) :proactive)]
    (cond
      (or (nil? id) (str/blank? id))
      (out/emit-error opts (missing-id-error "create"))

      (invalid-session-error (session/current-session opts))
      (out/emit-error opts (invalid-session-error (session/current-session opts)))
      :else
      (let [target (resolve-required-id tasks id opts)
            full-id (parser/get-task-id target)
            rel-path (or (:path opts) (suggest-plan-path target project-root (:tasks files)))
            abs (if (and (not (:path opts)) (:import-path target))
                  (links/resolve-task-link-target project-root target (:import-path target))
                  (paths/resolve-project-path project-root project-root rel-path))]
        (cond
          (nil? abs)
          (out/emit-error opts
                          {:code "path-outside-project"
                           :message (str "Plan path resolves outside project root: " rel-path)})

          :else
          (let [existed? (fs/exists? abs)
                migration (when-not existed?
                            (migrated-plan-block project-root abs target))]
            (if-let [error (:error migration)]
              (out/emit-error opts error)
              (let [target-dir  (str (fs/parent abs))
                    ;; Canonicalise the setup path the same way `abs` was
                    ;; (resolve-project-path realpaths its result), so the
                    ;; relativize operands share a base even when the project
                    ;; root is under a symlink (e.g. macOS /var -> /private/var).
                    ;; Mixing a realpath'd dir with a raw one produced a broken
                    ;; climbing `#+SETUPFILE:` link.
                    setup-path  (or (paths/resolve-project-path project-root project-root "TASKS.setup.org")
                                    (str (fs/path project-root "TASKS.setup.org")))
                    setup-file-rel (str (fs/relativize target-dir setup-path))
                    current-session (session/current-session opts)
                    content     (cond-> (scaffold-plan-content target setup-file-rel (:plan-block migration))
                                  current-session (session/add-session-line current-session))
                    record-link (record-import project-root (:tasks files) target abs)
                    import-raw (:raw record-link)
                    import-path (:path record-link)
                    absorbed? (and (not existed?) (seq (:children target)))
                    updated-target (cond-> (assoc target
                                                 :import-path import-path
                                                 :import-raw import-raw)
                                     absorbed? (assoc :children []))
                    tree-new (tree/update-by-id tasks full-id (constantly updated-target))
                    scope (when (= mode :retrospective)
                            (let [started (parser/get-task-started target)
                                  closed  (:closed target)]
                              {:since started
                               :until closed
                               :commits (git-log-commits project-root started closed)}))]
                (when-not (:dry-run opts)
                  (fs/create-dirs (fs/parent abs))
                  (when-not existed?
                    (loader/atomic-write abs content))
                  (loader/save-source-roots project-root tree-new))
                (let [session-added (and current-session
                                         (if existed?
                                           (guard! opts #(write-session-line! abs current-session (:dry-run opts)))
                                           true))]
                (out/emit-result
                  opts
                  {:taskId full-id
                   :recordPath abs
                   :importRaw import-raw
                   :created (not existed?)
                   :absorbedSubtasks (boolean absorbed?)
                   :scope scope
                   :session (some-> current-session session/format-value)
                   :sessionAdded (boolean session-added)
                   :text/lines
                   [(str (if existed? "Updated #+IMPORT → " "Scaffolded ") abs)]}))))))))))
