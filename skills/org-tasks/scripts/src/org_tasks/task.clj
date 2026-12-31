(ns org-tasks.task
  "Internal task map ↔ JSON contract translation.

  The CLI's parser produces idiomatic Clojure maps with kebab-case
  keys; the machine-output contract in
  `skills/org-tasks/scripts/docs/contract.md` specifies camelCase
  keys. This namespace owns the translation so command modules stay
  free of envelope shape concerns.

  Public surface:

    task->wire             :: task -> wire-task         (recursive)
    collect-sources        :: tasks -> {path source-map}
    flatten-tree           :: tasks -> rows
    find-by-id             :: tasks id -> task | nil
    find-by-id-or-prefix   :: tasks id-prefix -> {:match t} | {:ambiguous [t]} | {:none true}
    find-top-level-by-id-or-prefix :: tasks id-prefix -> resolver result
    find-top-level-root    :: tasks task -> task | nil"

  (:require [clojure.string :as str]
            [org-tasks.parser :as parser]
            [org-tasks.tree :as tree]))

(def ^:private max-link-template-cache-entries 128)
(def ^:private link-template-cache (atom {}))

(defn- remember-link-templates! [k templates]
  (swap! link-template-cache
         (fn [cache]
           (let [cache (if (>= (count cache) max-link-template-cache-entries)
                         (empty cache)
                         cache)]
             (assoc cache k templates))))
  templates)

(defn- link-templates-for-task [task]
  (when-let [src (:effective-source-content task)]
    (let [k [(:source-path task) src]]
      (if (contains? @link-template-cache k)
        (get @link-template-cache k)
        (remember-link-templates! k (parser/parse-link-templates src))))))

(defn find-by-id
  "Depth-first lookup by `:CUSTOM_ID:`. Walks `:children` and
  `:import-children` alike. Returns nil when absent."
  [tasks id]
  (tree/find-by-id tasks id))

(def ^:private min-id-prefix-length 4)

(defn id-prefix
  "First 8 characters of `id`, or `--------` when no id is present.
  Pasteable into id-accepting commands because it satisfies the
  ≥ 4-char prefix minimum. Shared by the `ot list`/`ot scan` text
  renderers and the standalone TUI."
  [id]
  (if (and id (>= (count id) 8))
    (subs id 0 8)
    "--------"))


(defn- id-prefix-match? [raw-id task]
  (when-let [id (parser/get-task-id task)]
    (str/starts-with? id raw-id)))

(defn- resolve-id-candidate
  "Resolve `raw-id` against `candidates`.

  A unique exact `:CUSTOM_ID:` match wins first; duplicate exact
  matches are ambiguous. Otherwise, prefixes of at least four characters
  are matched against `:CUSTOM_ID:` values; shorter
  inputs return `{:none true}` so accidental one-character selections
  never bind to a graph-dependent task.

  Return shape is one of:

    {:match task}
    {:ambiguous [task ...]}
    {:none true}"
  [candidates raw-id]
  (let [raw-id (some-> raw-id str str/trim)]
    (cond
      (str/blank? raw-id)
      {:none true}

      :else
      (let [exact (vec (filter #(= raw-id (parser/get-task-id %)) candidates))]
        (case (count exact)
          0 (if (< (count raw-id) min-id-prefix-length)
              {:none true}
              (let [matches (vec (filter #(id-prefix-match? raw-id %) candidates))]
                (case (count matches)
                  0 {:none true}
                  1 {:match (first matches)}
                  {:ambiguous matches})))
          1 {:match (first exact)}
          {:ambiguous exact})))))

(defn find-by-id-or-prefix
  "Resolve `raw-id` anywhere in the task graph.

  Walks both `:children` and `:import-children`. A unique exact
  `:CUSTOM_ID:` match wins before prefix matching; duplicate exact matches
  are ambiguous. Prefix matches require at least
  four characters. Returns `{:match task}`, `{:ambiguous [task ...]}`,
  or `{:none true}`."
  [tasks raw-id]
  (resolve-id-candidate (tree/all-tasks tasks) raw-id))

(defn find-top-level-by-id-or-prefix
  "Resolve `raw-id` only against the top-level task roots.

  Used by operations that intentionally cannot target imported or nested
  tasks (archive, publish, unpublish). Return shape matches
  [[find-by-id-or-prefix]]."
  [tasks raw-id]
  (resolve-id-candidate tasks raw-id))

(defn find-top-level-root
  "Return the top-level root whose subtree contains `target`."
  [tasks target]
  (letfn [(contains-target? [t]
            (or (identical? t target)
                (some contains-target? (tree/children t))))]
    (some #(when (contains-target? %) %) tasks)))

(defn task->wire
  "Convert an internal task map to the JSON contract shape (camelCase).

  Optional `parent-id` is set on the wire output's `:parentId` field
  for flat-row consumers; nested children are unaffected.
  The default includes raw source content for in-process callers. Commands
  emitting machine envelopes must explicitly choose their contract:
  `{:include-content? false}` for compact task projections (including all
  mutators), or true for the `--include-content` opt-in. `ot list` also uses
  false because it emits shared source-file content separately.
  `:selected-id` is the persisted selection that `:selected` compares against;
  callers pass the selection that holds after the command."
  ([task] (task->wire task nil {}))
  ([task parent-id] (task->wire task parent-id {}))
  ([task parent-id {:keys [include-content? selected-id] :or {include-content? true} :as opts}]
   (let [id        (parser/get-task-id task)
         link-tpls (link-templates-for-task task)
         issues    (when link-tpls
                     (parser/get-linked-issues task link-tpls))
         children  (mapv #(task->wire % id opts) (:children task []))
         imports   (mapv #(task->wire % id opts) (:import-children task []))]
     (cond-> {:id              id
              :status          (:status task)
              :priority        (:priority task)
              :summary         (:summary task)
              :description     (:description task)
              :tags            (or (:tags task) [])
              :level           (:level task)
              :propertyLines   (or (:property-lines task) [])
              :logbookLines    (or (:logbook-lines task) [])
              :sourcePath      (:source-path task)
              :line            (:line-number task)
              :endLine         (:end-line task)
              :local           (boolean (:is-local task))
              :importPath      (:import-path task)
              :importRaw       (:import-raw task)
              :importError     (:import-error task)
              :closed          (:closed task)
              :started         (parser/get-task-started task)
              :createdAt       (parser/get-task-created task)
              :selected        (boolean (and id (= id selected-id)))
              :blockedBy       (mapv :raw (parser/get-task-blockers task))
              :handoff         (parser/get-task-handoff task)
              :linkedIssues    (mapv (fn [i]
                                       (cond-> {:rawToken (:raw-token i)
                                                :label    (:label i)
                                                :url      (:url i)}
                                         (:error i) (assoc :error (:error i))))
                                     (or issues []))
              :children        children
              :importChildren  imports}
       include-content? (assoc :sourceContent (:source-content task)
                               :effectiveSourceContent (:effective-source-content task))
       parent-id (assoc :parentId parent-id)))))

(defn collect-sources
  "Return a path-keyed map of source file contents for a task graph.
  `ot list` uses this to avoid repeating large file content on every
  wire task while still giving UI clients enough context to resolve
  link templates and rewrite imported plan files."
  [tasks]
  (reduce
    (fn [sources task]
      (if-let [path (:source-path task)]
        (update sources path
                (fn [existing]
                  (cond-> (or existing {})
                    (:source-content task)
                    (assoc :sourceContent (:source-content task))
                    (:effective-source-content task)
                    (assoc :effectiveSourceContent (:effective-source-content task)))))
        sources))
    {}
    (tree/all-tasks tasks)))

(defn flatten-tree
  "Flatten a wire-task tree (output of `task->wire`) to a vector of
  `{:parentId ...}`-bearing rows in depth-first walker order. Skips
  `children` / `importChildren` in the emitted rows but preserves all
  scalar fields.

  A task with the id of one of its ancestors gets no `:parentId`: consumers
  walk up the parents by id, and would not end."
  [wire-tasks]
  (letfn [(walk [tasks parent-id above]
            (mapcat (fn [{:keys [id] :as t}]
                      (let [repeats? (contains? above id)
                            above (cond-> above id (conj id))]
                        (cons (-> t
                                  (dissoc :children :importChildren)
                                  (assoc :parentId (when-not repeats? parent-id)))
                              (concat (walk (:children t) id above)
                                      (walk (:importChildren t) id above)))))
                    tasks))]
    (vec (walk wire-tasks nil #{}))))
