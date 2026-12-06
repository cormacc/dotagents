(ns org-tasks.doctor
  "`/tasks doctor` health-check engine.

  Pure logic over a loaded task graph + optional protocol-file content
  snapshots; no filesystem access. Returns a vector of `Finding` maps:

    {:code     <kw>     ;; canonical code
     :severity :warn | :error
     :message  <str>
     :location {:file, :line, :heading}}

  Codes:
    :duplicate-id
    :broken-import
    :selected-not-found
    :waiting-without-blocker
    :closed-without-timestamp
    :done-with-unchecked-criteria
    :stale-parent-status
    :invalid-task-blocker
    :opaque-task-blocker
    :non-uuid-v4-id
    :patterned-sibling-ids
    :import-child-not-saveable
    :missing-link-template
    :misordered-link-template
    :missing-local-setupfile
    :misordered-setupfile
    :missing-record-section
    :empty-validation-section
    :spec-untouched
    :spec-value-malformed
    :spec-path-dangling
    :inline-path-dangling
    :spec-citation-untested
    :spec-stale
    :session-value-malformed"
  (:require [clojure.string :as str]
            [org-tasks.parser :as parser]
            [org-tasks.parser.lines :as lines]
            [org-tasks.section :as section]
            [org-tasks.session :as session]
            [org-tasks.tree :as tree]))

(def ^:private closed-statuses #{"DONE" "CANCELLED"})
(def ^:private active-child-statuses #{"STARTED" "WAITING"})

(def ^:private uuid-v4-re
  #"^[0-9a-f]{8}-[0-9a-f]{4}-4[0-9a-f]{3}-[89ab][0-9a-f]{3}-[0-9a-f]{12}$")

(def ^:private patterned-prefix-threshold
  ;; Two random UUIDv4 values share at most a handful of leading hex
  ;; chars by chance; sibling tasks whose ids agree on 24+ leading
  ;; characters are almost always hand-authored.
  24)

;; ── Task walk ──────────────────────────────────────────────────────

(defn- child-status-set [task]
  (set (map :status (tree/all-tasks (tree/children task)))))

(defn- location-for [task]
  (cond-> {}
    (:source-path task) (assoc :file (:source-path task))
    (:summary task)     (assoc :heading (:summary task))
    (pos? (or (:line-number task) 0)) (assoc :line (:line-number task))))

(defn- build-id-index
  "Return `{:by-id, :duplicates}` where `:by-id` is `{id -> task}` of
  the first occurrence and `:duplicates` is `{id -> [tasks]}` for
  collisions."
  [tasks]
  (loop [todo (tree/all-tasks tasks)
         by-id {}
         dups {}]
    (if (empty? todo)
      {:by-id by-id :duplicates dups}
      (let [t (first todo)
            id (parser/get-task-id t)]
        (if-not id
          (recur (rest todo) by-id dups)
          (if-let [existing (get by-id id)]
            (recur (rest todo)
                   by-id
                   (update dups id (fnil conj [existing]) t))
            (recur (rest todo) (assoc by-id id t) dups)))))))

(defn- import-child-source-index
  "Return `{source-path first-import-child}` for every source file that
  is reachable through `:import-children`."
  [tasks]
  (letfn [(visit-task [task]
            (concat (map (fn [child]
                           (when-let [src (:source-path child)]
                             [src child]))
                         (:import-children task))
                    (mapcat visit-task (:children task))
                    (mapcat visit-task (:import-children task))))]
    (reduce (fn [m [src child]]
              (if (contains? m src) m (assoc m src child)))
            {}
            (keep identity (mapcat visit-task tasks)))))

(defn- saveable-source-paths
  "Return the set of source files that have at least one parsed file root.
  `loader/save-source-roots` relies on these `:file-root?` tasks as the
  serialization roots for each mutated source file."
  [tasks]
  (->> (tree/all-tasks tasks)
       (filter :file-root?)
       (keep :source-path)
       set))

;; ── Link template checks ───────────────────────────────────────────

(def ^:private required-setup-links
  {"task"    "file:../../TASKS.org::#%s"
   "archive" "file:../../TASKS.archive.org::#%s"})

(def ^:private required-local-links
  {"task"    "file:TASKS.org::#%s"
   "archive" "file:TASKS.archive.org::#%s"})

(defn- line-number-of
  "Return 1-indexed line of first match, or nil."
  [^String content re]
  (->> (str/split content #"\n" -1)
       (keep-indexed (fn [i line] (when (re-find re line) (inc i))))
       first))

(defn- check-link-templates [protocol-files]
  (let [setup-findings
        (when-let [{:keys [path content]} (:setup protocol-files)]
          (let [templates (parser/parse-link-templates content)]
            (for [[prefix expected] required-setup-links
                  :when (not= (get templates prefix) expected)]
              {:code :missing-link-template
               :severity :warn
               :message (str "TASKS.setup.org should declare #+LINK: "
                             prefix " " expected)
               :location {:file path}})))
        protocol-findings
        (mapcat
         (fn [k]
           (when-let [{:keys [path content]} (get protocol-files k)]
             (let [templates (parser/parse-link-templates content)
                   shared-setup-line (line-number-of
                                      content
                                      #"(?i)^[\t ]*#\+SETUPFILE[\t ]*:[\t ]*\.?/?TASKS\.setup\.org\s*$")
                   local-setup-line  (line-number-of
                                      content
                                      #"(?i)^[\t ]*#\+SETUPFILE[\t ]*:[\t ]*\.?/?TASKS\.local\.org\s*$")
                   first-setup-line (some->> [shared-setup-line local-setup-line]
                                             (filter some?) seq sort first)
                   setup-checks (concat
                                 (when (nil? shared-setup-line)
                                   [{:code :missing-link-template
                                     :severity :warn
                                     :message (str path " should declare #+SETUPFILE: ./TASKS.setup.org")
                                     :location {:file path}}])
                                 (cond
                                   (nil? local-setup-line)
                                   [{:code :missing-local-setupfile
                                     :severity :warn
                                     :message (str path " should declare #+SETUPFILE: ./TASKS.local.org "
                                                   "so gitignored overrides flow through")
                                     :location {:file path}}]

                                   (and shared-setup-line (> local-setup-line shared-setup-line))
                                   [{:code :misordered-setupfile
                                     :severity :warn
                                     :message "#+SETUPFILE: ./TASKS.local.org must appear before ./TASKS.setup.org so local keywords win"
                                     :location {:file path :line local-setup-line}}]))
                   link-checks
                   (for [[prefix expected] required-local-links
                         :let [link-re (re-pattern
                                        (str "(?i)^[\\t ]*#\\+LINK[\\t ]*:[\\t ]*"
                                             prefix "[\\t ]+"
                                             (parser/escape-regex expected)
                                             "[\\t ]*$"))
                               link-line (line-number-of content link-re)]
                         finding (cond
                                   (or (not= (get templates prefix) expected) (nil? link-line))
                                   [{:code :missing-link-template
                                     :severity :warn
                                     :message (str path " should declare #+LINK: " prefix " " expected)
                                     :location {:file path}}]

                                   (and first-setup-line (> link-line first-setup-line))
                                   [{:code :misordered-link-template
                                     :severity :warn
                                     :message (str "Local #+LINK: " prefix " override must appear before #+SETUPFILE")
                                     :location {:file path :line link-line}}])]
                     finding)]
               (concat setup-checks link-checks))))
         [:tasks :archive])]
    (vec (concat setup-findings protocol-findings))))

;; ── Change-record spec checks ──────────────────────────────────────

(defn- truthy-keyword-value? [value]
  (contains? #{"1" "t" "true" "yes" "y" "on"} (some-> value str/trim str/lower-case)))

(def ^:private proj-link-re #"^\[\[proj:([^\]\[]+)\]\]$")

(defn- repo-relative-path?
  "True when `path` is a safe repo-relative path: non-blank, free of
  leading/trailing whitespace, not absolute, and free of `..` traversal
  segments. `proj:` links must resolve inside the repo root."
  [path]
  (and (not (str/blank? path))
       (= path (str/trim path))
       (not (str/starts-with? path "/"))
       (not (some #{".."} (str/split path #"/")))))

(defn extract-proj-link-path
  "Extract the repo-relative PATH from a bare `[[proj:PATH]]` value.
  Returns nil when `value` is not exactly that bare-link form, or when
  PATH is not a safe repo-relative path (absolute, `..`-escaping, or
  whitespace-padded). The labelled `[[proj:PATH][label]]` form and
  plain non-link paths are also treated as malformed. Shared by protocol and change-record `#+SPEC:` checks."
  [value]
  (when-let [[_ path] (re-matches proj-link-re (str/trim (or value "")))]
    (when (repo-relative-path? path) path)))

(defn- source-content-index
  "Return one `{path content}` entry for each parsed source file."
  [tasks]
  (reduce (fn [m task]
            (let [src (:source-path task)
                  content (:source-content task)]
              (if (and src content (not (contains? m src)))
                (assoc m src content)
                m)))
          {}
          (tree/all-tasks tasks)))

(defn- record-content-index
  "Return source-content entries excluding protocol task files."
  [tasks record-exclude-paths]
  (let [excluded (set record-exclude-paths)]
    (into {}
          (remove (fn [[src _]] (contains? excluded src)))
          (source-content-index tasks))))

(def ^:private required-record-sections
  ;; `* Validation` is optional per org-plan's section contract (omit unless
  ;; there is non-obvious verification evidence); it is only checked for
  ;; emptiness when present.
  ["Intent" "Summary" "Plan" "Implementation"])

(defn- spec-aware-record? [content]
  (or (seq (parser/get-file-keywords content "SPEC"))
      (some truthy-keyword-value? (parser/get-file-keywords content "NO_SPEC"))))

(defn- check-record-structure [tasks record-exclude-paths]
  (vec
   (mapcat
    (fn [[src content]]
      (when (spec-aware-record? content)
        (let [sections (set (section/list-sections content))
              validation (section/read-section content "Validation")]
          (concat
           (for [required required-record-sections
                 :when (not (contains? sections required))]
             {:code :missing-record-section
              :severity :warn
              :message (str "Change-record is missing required * " required " section")
              :location {:file src}})
           (when (and (:found validation)
                      (str/blank? (:body validation)))
             [{:code :empty-validation-section
               :severity :warn
               :message "Change-record has an empty * Validation section"
               :location {:file src}}])))))
    (record-content-index tasks record-exclude-paths))))

(defn- touched-paths
  "Add per-record history evidence; preserve nil when Git is unavailable."
  [changed record-history-paths src]
  (when changed (into changed (get record-history-paths src))))

(defn- check-spec [tasks changed-paths record-exclude-paths record-history-paths]
  (let [changed (when changed-paths (set changed-paths))]
    (vec
     (mapcat
      (fn [[src content]]
        (let [touched (touched-paths changed record-history-paths src)
              raw-specs (->> (parser/get-file-keywords content "SPEC")
                             (map str/trim)
                             (remove str/blank?)
                             distinct)
              opted-out? (some truthy-keyword-value?
                               (parser/get-file-keywords content "NO_SPEC"))]
            ;; Malformed values are always reported so nothing silently
            ;; un-migrates; `#+NO_SPEC:` only suppresses the git changed-set
            ;; reconciliation nudge.
          (when (seq raw-specs)
            (mapcat
             (fn [raw]
               (let [path (extract-proj-link-path raw)]
                 (cond
                   (nil? path)
                   [{:code :spec-value-malformed
                     :severity :warn
                     :message (str "#+SPEC value " (pr-str raw)
                                   " is not a bare [[proj:PATH]] link")
                     :location {:file src}}]

                   (and (not opted-out?) touched (not (contains? touched path)))
                   [{:code :spec-untouched
                     :severity :warn
                     :message (str "Relevant spec unchanged — intended? " path
                                   " is listed in #+SPEC but is not touched in git status")
                     :location {:file src}}]

                   :else [])))
             raw-specs))))
      (record-content-index tasks record-exclude-paths)))))

;; ── Acceptance-criterion spec/test citation check ───────────────────

(def ^:private acceptance-heading-re #"(?i)^\*\* Acceptance\b")
(def ^:private summary-level-heading-re #"^\*\*?\s")
(def ^:private acceptance-subheading-re #"(?i)^\*\*\*\s+(.+?)\s*$")
(def ^:private acceptance-bullet-re #"^-\s*\[.\]\s*(.*)$")
(def ^:private spec-citation-re #"(?i)(?:^|\s)spec:")
;; A runnable `cmd:` evidence command is evidence in the same way as a `test:` reference.
(def ^:private test-citation-re #"(?i)(?:^|\s)(?:test|cmd):")
(def ^:private anti-criteria-heading-re #"(?i)anti-criteria")

(defn- acceptance-section-lines
  "Return the lines within the `** Acceptance` sub-section of `content`
  (under `* Summary`), or nil when no such sub-section exists. Ends at
  the next `**`/`*` heading."
  [^String content]
  (let [lines (str/split content #"\n" -1)
        start (first (keep-indexed (fn [i l] (when (re-find acceptance-heading-re l) i)) lines))]
    (when start
      (let [rest-lines (subvec (vec lines) (inc start))
            end (or (first (keep-indexed (fn [i l] (when (re-find summary-level-heading-re l) i)) rest-lines))
                    (count rest-lines))]
        (subvec (vec rest-lines) 0 end)))))

(defn- uncited-test-criteria
  "Return acceptance-criterion bullet texts that cite `spec:` but neither
  `test:` nor `cmd:` and are not under an `*** Anti-criteria` sub-heading (an
  anti-criterion is its own evidence)."
  [^String content]
  (when-let [lines (acceptance-section-lines content)]
    (loop [lines lines
           anti-criteria? false
           out []]
      (if (empty? lines)
        out
        (let [line (first lines)]
          (if-let [[_ heading] (re-matches acceptance-subheading-re line)]
            (recur (rest lines) (boolean (re-find anti-criteria-heading-re heading)) out)
            (if-let [[_ text] (re-matches acceptance-bullet-re line)]
              (recur (rest lines)
                     anti-criteria?
                     (if (and (re-find spec-citation-re text)
                              (not (re-find test-citation-re text))
                              (not anti-criteria?))
                       (conj out text)
                       out))
              (recur (rest lines) anti-criteria? out))))))))

(defn- check-spec-stale
  "'Declared-but-stale' advisory: a declared `#+SPEC:` path is
  unchanged in `changed-paths` while at least one path it transitively
  links to (per `spec-linked-paths`, a `{spec-path -> #{linked-paths}}`
  map computed by the CLI layer via `org-tasks.spec/linked-paths-from`)
  did change. Skipped for `#+NO_SPEC:`-opted-out records, or when
  `changed-paths`/`spec-linked-paths` is nil (git or link data
  unavailable)."
  [tasks changed-paths record-exclude-paths spec-linked-paths record-history-paths]
  (let [changed (when changed-paths (set changed-paths))]
    (when (and changed spec-linked-paths)
      (vec
       (mapcat
        (fn [[src content]]
          (let [touched (touched-paths changed record-history-paths src)
                raw-specs (->> (parser/get-file-keywords content "SPEC")
                               (map str/trim)
                               (remove str/blank?)
                               distinct)
                opted-out? (some truthy-keyword-value?
                                 (parser/get-file-keywords content "NO_SPEC"))]
            (when (and (seq raw-specs) (not opted-out?))
              (mapcat
               (fn [raw]
                 (let [path (extract-proj-link-path raw)
                       linked (get spec-linked-paths path)
                       stale-linked (when (seq linked) (filter changed linked))]
                   (when (and path (seq stale-linked) (not (contains? touched path)))
                     [{:code :spec-stale
                       :severity :warn
                       :message (str "Spec " path " declared but unchanged, while linked "
                                     "code changed: " (str/join ", " (sort stale-linked)))
                       :location {:file src}}])))
               raw-specs))))
        (record-content-index tasks record-exclude-paths))))))

(defn- check-spec-citations [tasks record-exclude-paths]
  (vec
   (mapcat
    (fn [[src content]]
      (for [text (uncited-test-criteria content)]
        {:code :spec-citation-untested
         :severity :warn
         :message (str "Acceptance criterion cites spec: but no test: or cmd: evidence — " text)
         :location {:file src}}))
    (record-content-index tasks record-exclude-paths))))

;; ── Inline path citation checks ───────────────────────────────────

(def ^:private markdown-inline-code-re #"(?<!`)`([^`\s]+)`(?!`)")
(def ^:private org-verbatim-re #"(?<![\p{Alnum}_])=([^=\s]+)=(?![\p{Alnum}_])")
(def ^:private inline-path-extension-re #"\.[A-Za-z0-9][A-Za-z0-9_-]*$")
(def ^:private inline-path-excluded-char-re #"[\\*?\[\]{}<>$%]")

(defn- inline-path-candidate?
  "True for the deliberately narrow repo-relative inline-code grammar.
  Existing first path segments are supplied separately by the command layer."
  [path]
  (let [segments (str/split path #"/")]
    (and (not (str/blank? path))
         (= path (str/trim path))
         (not (str/starts-with? path "/"))
         (not (str/starts-with? path "~"))
         (not (str/includes? path ":"))
         (not (re-find inline-path-excluded-char-re path))
         (not (str/includes? path "\\"))
         (every? #(and (not (str/blank? %))
                       (not (#{"." ".."} %)))
                 segments)
         (> (count segments) 1)
         (re-find inline-path-extension-re (last segments)))))

(defn- inline-code-tokens [line]
  (concat (map second (re-seq markdown-inline-code-re line))
          (map second (re-seq org-verbatim-re line))))

(defn extract-inline-code-path-candidates
  "Purely extract distinct safe inline-code repo-path candidates from an Org
  change-record. Returns `{:path path :line one-indexed-line}` maps in source
  order. Markdown single-backtick and Org verbatim tokens are considered;
  source/example blocks are shielded. With `existing-first-segments`, retain
  only candidates whose first segment occurs in that supplied set."
  ([content]
   (extract-inline-code-path-candidates content nil))
  ([content existing-first-segments]
   (loop [content-lines (str/split (or content "") #"\n" -1)
          line-number 1
          block-kind nil
          seen #{}
          out []]
     (if (empty? content-lines)
       out
       (let [line (first content-lines)
             in-block? (some? block-kind)
             next-block-kind (lines/next-block-kind block-kind line)]
         (if (or in-block? (lines/block-boundary? line))
           (recur (rest content-lines) (inc line-number) next-block-kind seen out)
           (let [candidates (->> (inline-code-tokens line)
                                 (filter inline-path-candidate?)
                                 (filter #(or (nil? existing-first-segments)
                                              (contains? existing-first-segments
                                                         (first (str/split % #"/")))))
                                 (remove seen)
                                 vec)]
             (recur (rest content-lines)
                    (inc line-number)
                    next-block-kind
                    (into seen candidates)
                    (into out (map #(hash-map :path % :line line-number) candidates))))))))))

(defn- check-inline-path-citations
  [tasks record-exclude-paths citation-first-segment-exists citation-path-exists]
  (when (and citation-first-segment-exists citation-path-exists)
    (vec
     (mapcat
      (fn [[src content]]
        (for [{:keys [path line]}
              (extract-inline-code-path-candidates content citation-first-segment-exists)
              :when (false? (get citation-path-exists path))]
          {:code :inline-path-dangling
           :severity :warn
           :message (str "Inline path citation `" path "` does not resolve on disk")
           :location {:file src :line line}}))
      (record-content-index tasks record-exclude-paths)))))

(defn- check-spec-declarations
  "`#+SPEC:` checks over TASKS.org content: malformed values always;
  dangling (non-resolving) paths only when `spec-path-exists` (a
  `{path -> bool}` map computed by the CLI layer via disk stat) is
  supplied."
  [protocol-files spec-path-exists]
  (when-let [{:keys [path content]} (:tasks protocol-files)]
    (let [raw-values (->> (parser/get-file-keywords content "SPEC")
                          (map str/trim)
                          (remove str/blank?)
                          distinct)]
      (vec
       (mapcat
        (fn [raw]
          (let [spec-path (extract-proj-link-path raw)]
            (cond
              (nil? spec-path)
              [{:code :spec-value-malformed
                :severity :warn
                :message (str "#+SPEC value " (pr-str raw)
                              " is not a bare [[proj:PATH]] link")
                :location {:file path}}]

              (and spec-path-exists (false? (get spec-path-exists spec-path)))
              [{:code :spec-path-dangling
                :severity :warn
                :message (str "#+SPEC: " spec-path " does not resolve on disk")
                :location {:file path}}]

              :else [])))
        raw-values)))))

(defn- check-session-values
  "Report change-record `#+SESSION:` values that do not match
  `pi:<id> <host> [<start>]`. Syntax only: a session log that is absent from
  this host is not a finding."
  [{:keys [tasks record-exclude-paths]}]
  (vec
   (for [[src content] (record-content-index tasks record-exclude-paths)
         raw (parser/get-file-keywords content "SESSION")
         :when (nil? (session/parse-value raw))]
     {:code :session-value-malformed
      :severity :warn
      :message (str "#+SESSION value " (pr-str (str/trim raw))
                    " does not match pi:<session-id> <host> [<start>]")
      :location {:file src}})))

;; ── Main checks ───────────────────────────────────────────────────

(defn- check-link-templates-input [{:keys [protocol-files]}]
  (check-link-templates protocol-files))

(defn- check-record-structure-input [{:keys [tasks record-exclude-paths]}]
  (check-record-structure tasks record-exclude-paths))

(defn- check-spec-input [{:keys [tasks changed-paths record-exclude-paths
                                 record-history-paths]}]
  (or (check-spec tasks changed-paths record-exclude-paths record-history-paths) []))

(defn- check-spec-declarations-input [{:keys [protocol-files spec-path-exists]}]
  (or (check-spec-declarations protocol-files spec-path-exists) []))

(defn- check-inline-path-citations-input
  [{:keys [tasks record-exclude-paths citation-first-segment-exists citation-path-exists]}]
  (or (check-inline-path-citations tasks record-exclude-paths
                                   citation-first-segment-exists citation-path-exists)
      []))

(defn- check-spec-citations-input [{:keys [tasks record-exclude-paths]}]
  (check-spec-citations tasks record-exclude-paths))

(defn- check-spec-stale-input [{:keys [tasks changed-paths record-exclude-paths
                                       spec-linked-paths record-history-paths]}]
  (or (check-spec-stale tasks changed-paths record-exclude-paths spec-linked-paths
                        record-history-paths)
      []))

(defn- check-duplicate-ids [{:keys [id-index]}]
  (vec
   (mapcat (fn [[id occurrences]]
             (for [occ occurrences]
               {:code :duplicate-id
                :severity :error
                :message (str "Duplicate :CUSTOM_ID: " id
                              " (" (count occurrences) " occurrences)")
                :location (location-for occ)}))
           (:duplicates id-index))))

(defn- check-selected-id [{:keys [selected-id selected-source-path id-index]}]
  (when (and selected-id (not (contains? (:by-id id-index) selected-id)))
    [{:code :selected-not-found
      :severity :error
      :message (str "TASKS.local.org #+SELECTED: " selected-id
                    " does not match any :CUSTOM_ID: in the loaded task graph; "
                    "run `ot select --clear-stale` to repair it")
      :location (cond-> {} selected-source-path (assoc :file selected-source-path))}]))

(defn- unchecked-criteria-count [task]
  (count
   (keep (fn [line]
           (when (re-matches #"^- \[ \] (.+)$" line)
             line))
         (str/split-lines (or (:description task) "")))))

(def ^:private embedded-uuid-re
  #"(?i)(?<![0-9a-f-])[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}(?![0-9a-f-])")

(defn- check-task [by-id task]
  (vec
   (concat
    (when (:import-error task)
      [{:code :broken-import
        :severity :error
        :message (str "#+IMPORT: failed to load: " (:import-error task))
        :location (location-for task)}])
    (when (and (= "WAITING" (:status task))
               (empty? (parser/get-task-blockers task)))
      [{:code :waiting-without-blocker
        :severity :warn
        :message "WAITING task has no :BLOCKED-BY: entry — add one or move it back to TODO"
        :location (location-for task)}])
    (when (and (contains? closed-statuses (:status task))
               (nil? (:closed task)))
      [{:code :closed-without-timestamp
        :severity :warn
        :message (str (:status task)
                      " task has no CLOSED: timestamp cache. The next "
                      "tooling-driven status change will repair it.")
        :location (location-for task)}])
    (when (= "DONE" (:status task))
      (let [unchecked (unchecked-criteria-count task)]
        (when (pos? unchecked)
          [{:code :done-with-unchecked-criteria
            :severity :warn
            :message (str "DONE task " (:summary task) " has " unchecked
                          " unchecked " (if (= unchecked 1) "criterion" "criteria"))
            :location (location-for task)}])))
    (when (= "TODO" (:status task))
      (let [statuses (child-status-set task)
            relevant (filter #(or (contains? active-child-statuses %)
                                  (contains? closed-statuses %))
                             statuses)]
        (when (seq relevant)
          [{:code :stale-parent-status
            :severity :warn
            :message (str "Parent is TODO but has descendants in ["
                          (str/join ", " (sort statuses))
                          "] — promote to STARTED")
            :location (location-for task)}])))
    (for [blocker (parser/get-task-blockers task)
          :when (and (= :task (:kind blocker))
                     (not (contains? by-id (:ref blocker))))]
      {:code :invalid-task-blocker
       :severity :error
       :message (str ":BLOCKED-BY: references " (:raw blocker)
                     " which is not in the loaded task graph")
       :location (location-for task)})
    (for [blocker (parser/get-task-blockers task)
          :when (not (#{:task :url} (:kind blocker)))
          :let [uuids (distinct (re-seq embedded-uuid-re (:raw blocker)))]
          :when (seq uuids)]
      {:code :opaque-task-blocker
       :severity :warn
       :message (str "Task " (:summary task) " has :BLOCKED-BY: value "
                     (:raw blocker) ", which names a task but parses as opaque"
                     " text, so ot ready does not resolve it. Replace it with "
                     (str/join ", " (map #(str "task:" %) uuids))
                     " (ot blocker remove, then ot blocker add per token).")
       :location (location-for task)})
    (when-let [id (parser/get-task-id task)]
      (when-not (re-matches uuid-v4-re (str/lower-case id))
        [{:code :non-uuid-v4-id
          :severity :warn
          :message (str ":CUSTOM_ID: " id
                        " is not a UUIDv4. Generate IDs with `ot uuid`"
                        " or `ot create` rather than authoring them by hand.")
          :location (location-for task)}])))))

(defn- check-all-tasks [{:keys [tasks id-index]}]
  (vec (mapcat #(check-task (:by-id id-index) %) (tree/all-tasks tasks))))

(defn- check-import-children-saveable [{:keys [tasks]}]
  (let [saveable (saveable-source-paths tasks)]
    (vec
     (for [[src task] (import-child-source-index tasks)
           :when (not (contains? saveable src))]
       {:code :import-child-not-saveable
        :severity :warn
        :message (str "Tasks from #+IMPORT:-linked file " src
                      " are reachable, but that file has no parsed"
                      " :file-root? serialization roots. Mutations to"
                      " those imported tasks may not persist.")
        :location (location-for task)}))))

(defn- sibling-groups [siblings]
  (cons siblings
        (mapcat sibling-groups
                (mapcat #(concat (:children %) (:import-children %)) siblings))))

(defn- check-patterned-sibling-group [siblings]
  (let [with-ids (filterv parser/get-task-id siblings)]
    (when (>= (count with-ids) 2)
      (vec
       (mapcat
        (fn [[prefix members]]
          (when (and prefix (>= (count members) 2))
            (for [sib members]
              {:code :patterned-sibling-ids
               :severity :warn
               :message (str "Sibling tasks share a "
                             patterned-prefix-threshold
                             "-character :CUSTOM_ID: prefix '"
                             prefix
                             "…'. Use `ot create` or `ot uuid` to"
                             " generate fresh UUIDv4 values per task.")
               :location (location-for sib)})))
        (group-by #(let [id (parser/get-task-id %)]
                     (when (>= (count id) patterned-prefix-threshold)
                       (subs id 0 patterned-prefix-threshold)))
                  with-ids))))))

(defn- check-patterned-sibling-ids [{:keys [tasks]}]
  (vec (mapcat #(or (check-patterned-sibling-group %) [])
               (sibling-groups tasks))))

(defn- check-spec-link-invalid [{:keys [spec-link-warnings]}]
  (mapv (fn [{:keys [message location]}]
          {:code :spec-link-invalid :severity :warn :message message :location location})
        spec-link-warnings))

(def ^:private doctor-checks
  [check-link-templates-input
   check-record-structure-input
   check-spec-input
   check-spec-declarations-input
   check-inline-path-citations-input
   check-spec-link-invalid
   check-spec-citations-input
   check-spec-stale-input
   check-duplicate-ids
   check-selected-id
   check-all-tasks
   check-import-children-saveable
   check-patterned-sibling-ids
   check-session-values])

(defn run-doctor
  "Top-level doctor entry point. `input` keys:

    :tasks                 - top-level tasks from the loaded graph
    :selected-id           - UUID parsed from TASKS.local.org (or nil)
    :selected-source-path  - path to TASKS.local.org (optional)
    :protocol-files        - {:setup/:tasks/:archive {:path, :content}}
                             for the link-template / setupfile checks
    :changed-paths         - optional set of repo-relative git status paths
                             for change-record #+SPEC closeout nudges
    :record-history-paths  - optional {record-source-path -> #{paths}} map of
                             paths changed by commits touching that record,
                             supplied by the CLI layer for closed records only
                             so a committed record stops warning forever
    :record-exclude-paths  - optional set of protocol task source paths to
                             exclude from change-record checks
    :spec-path-exists      - optional {repo-relative-path -> bool} map,
                             computed by the CLI layer via disk stat, for
                             the #+SPEC: dangling-path check
    :spec-linked-paths     - optional {spec-path -> #{linked-paths}} map,
                             computed by the CLI layer via
                             org-tasks.spec/linked-paths-from, for the
                             spec-stale declared-but-stale advisory
    :citation-first-segment-exists
                           - optional set of candidate first path segments
                             resolved by the CLI layer from the repo root
    :citation-path-exists  - optional {inline-path -> bool} map, resolved by
                             the CLI layer from the repo root for the
                             inline-path-dangling advisory
    :spec-link-warnings    - malformed transitive link diagnostics from the
                             safe spec traversal"
  [{:keys [tasks] :as input}]
  (let [input (assoc input :id-index (build-id-index tasks))]
    (vec (mapcat #(% input) doctor-checks))))

;; ── Formatting ────────────────────────────────────────────────────

(defn format-finding-line [{:keys [code severity message location]}]
  (let [sev (if (= severity :error) "ERROR" "WARN")
        loc (cond
              (and (:file location) (:line location))
              (str " (" (:file location) ":" (:line location) ")")
              (:file location) (str " (" (:file location) ")")
              :else "")]
    (str "[" sev "] " (name code) ": " message loc)))

(def ^:private finding-order
  [:duplicate-id :selected-not-found :broken-import :invalid-task-blocker
   :opaque-task-blocker
   :waiting-without-blocker :closed-without-timestamp :done-with-unchecked-criteria
   :stale-parent-status
   :non-uuid-v4-id :patterned-sibling-ids :import-child-not-saveable
   :missing-link-template :misordered-link-template
   :missing-local-setupfile :misordered-setupfile
   :missing-record-section :empty-validation-section
   :spec-untouched :spec-value-malformed :spec-path-dangling :inline-path-dangling
   :spec-link-invalid
   :spec-citation-untested :spec-stale
   :session-value-malformed])

(defn format-findings-report [findings]
  (if (empty? findings)
    "tasks doctor: no issues found."
    (let [by-code (group-by :code findings)
          n (count findings)
          header (str "tasks doctor: " n " finding"
                      (if (= n 1) "" "s") ".")
          sections
          (for [code finding-order
                :let [list (get by-code code)]
                :when (seq list)]
            (concat [(str (name code) " (" (count list) "):")]
                    (map #(str "  " (format-finding-line %)) list)
                    [""]))]
      (str/replace
       (str/join "\n" (concat [header ""] (apply concat sections)))
       #"\n+$" ""))))

(defn count-by-severity [findings]
  (let [grouped (group-by :severity findings)]
    {:error (count (:error grouped))
     :warn  (count (:warn grouped))}))
