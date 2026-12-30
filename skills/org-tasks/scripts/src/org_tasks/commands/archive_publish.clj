(ns org-tasks.commands.archive-publish
  "`ot` publish / unpublish / archive command handlers."
  (:require [babashka.fs :as fs]
            [clojure.string :as str]
            [org-tasks.effective :as effective]
            [org-tasks.lifecycle :as lifecycle]
            [org-tasks.insert :as insert]
            [org-tasks.links :as links]
            [org-tasks.loader :as loader]
            [org-tasks.output :as out]
            [org-tasks.parser :as parser]
            [org-tasks.task :as task]
            [org-tasks.tree :as tree]
            [org-tasks.commands.util :as util :refer [positional-arg load-context
                                                        resolve-required-top-level-id]]))

;; ── ot publish / unpublish / archive ────────────────────────────

(defn- mark-not-local-rec [task]
  (-> task (assoc :is-local false)
      (update :children #(mapv mark-not-local-rec %))))

(defn- mark-local-rec [task]
  (-> task (assoc :is-local true)
      (update :children #(mapv mark-local-rec %))))

(defn- top-level-with-id [tasks id opts]
  (resolve-required-top-level-id tasks id opts))

(defn- subtree-task-ids [root-task]
  (letfn [(walk [t]
            (cons (parser/get-task-id t)
                  (mapcat walk (tree/children t))))]
    (set (keep identity (walk root-task)))))

(defn- load-time-content
  "Content of `path` as the graph load read it. A file that contributed no
  task has no load-time snapshot, so it is read now."
  [tasks path]
  (or (some #(when (= path (:source-path %)) (:source-content %)) tasks)
      (loader/safe-slurp path)))

(defn- rebase-imports-to
  "Rebase the `task` subtree's imports for a move into `to-path`, whose
  content is `to-content`."
  [project-root task to-path to-content]
  (links/rebase-imports project-root task to-path
                        (effective/read-effective-org-content project-root to-path (or to-content ""))))

(defn- move-locality-cmd [{:keys [opts] :as result}
                           {:keys [want-local? moved-fn to-key already-msg missing-msg verb]}]
  (let [{:keys [project-root tasks files selected-id]} (load-context opts)
        id (positional-arg result :id)]
    (cond
      (or (nil? id) (str/blank? id))
      (out/emit-error opts {:code "argument-error" :message missing-msg})

      :else
      (let [target (top-level-with-id tasks id opts)
            full-id (parser/get-task-id target)]
        (if (not= want-local? (boolean (:is-local target)))
          (out/emit-error opts {:code "validation" :message already-msg})
          ;; Move by re-stamping `:source-path`/`:line-number` on the
          ;; task in place and handing the whole graph to
          ;; `save-source-roots`: it regroups by each task's *current*
          ;; `:source-path`, so the old file drops the task (no longer
          ;; among its roots) and the new file gains it as a fresh
          ;; append — correct even when the target came from a
          ;; file-level `#+IMPORT:` file rather than TASKS.org/.local.
          (let [from-path (:source-path target)
                to-path (to-key files)
                to-content (load-time-content tasks to-path)
                moved (-> (rebase-imports-to project-root target to-path to-content)
                          moved-fn
                          (assoc :line-number 0 :end-line 0
                                 :source-path to-path))
                tree-new (tree/update-by-id tasks full-id (constantly moved))
                ;; Both endpoints must be visited even if one ends up
                ;; with zero roots (e.g. moving a file's only task),
                ;; and the moved task's stale `:source-content` must
                ;; not stand in for the destination file's baseline.
                known-baselines {from-path (:source-content target)
                                 to-path to-content}]
            (when-not (:dry-run opts)
              (util/guard-write! opts
                #(loader/save-source-roots project-root tree-new known-baselines)))
            (out/emit-result
              opts
              {:task (task/task->wire moved nil
                                      {:include-content? (boolean (:include-content opts))
                                       :selected-id selected-id})
               :from from-path
               :to to-path
               :text/lines [(str verb " " (:summary target) " → " to-path)]})))))))

(defn publish-cmd [result]
  (move-locality-cmd result {:want-local? true
                             :moved-fn mark-not-local-rec
                             :to-key :tasks
                             :missing-msg "ot publish requires a task id."
                             :already-msg "Task is already in TASKS.org (not local)."
                             :verb "Published"}))

(defn unpublish-cmd [result]
  (move-locality-cmd result {:want-local? false
                             :moved-fn mark-local-rec
                             :to-key :local
                             :missing-msg "ot unpublish requires a task id."
                             :already-msg "Task is already local; nothing to unpublish."
                             :verb "Unpublished"}))

(defn- archive-sort-timestamp [task]
  (or (:closed task)
      (some (fn [^String line]
              (when-let [m (re-matches
                             #"(?i)\s*-\s+State\s+\"(?:DONE|CANCELLED)\"\s+from\s+\"[^\"]+\"\s+\[([^\]]+)\]\s*"
                             line)]
                (m 1)))
            (reverse (:logbook-lines task)))
      (some (fn [^String line]
              (when-let [m (re-matches #"(?i)\s*:ARCHIVED:\s*\[([^\]]+)\]\s*" line)]
                (m 1)))
            (:property-lines task))
      "9999-12-31 Zzz 23:59"))

(defn- archive-with
  "Return `existing` archive content with `archived` added in chronological
  order: before the first root that closed later, otherwise at the end. The
  renderer places a new root only at the end, so an earlier closure is spliced
  in by line."
  [existing existing-tasks archived archive-path]
  (let [base (parser/serialize-tasks-preserving-file existing existing-tasks)
        stamp (archive-sort-timestamp archived)
        later (->> (:tasks (parser/parse-tasks base {:source-path archive-path}))
                   (filter #(pos? (compare (archive-sort-timestamp %) stamp)))
                   first)]
    (if-not later
      (parser/serialize-tasks-preserving-file existing (conj existing-tasks archived))
      (let [lines (str/split-lines base)
            at (dec (:line-number later))]
        (str (str/join "\n" (concat (subvec lines 0 at)
                                     (str/split-lines (parser/serialize-tasks [archived]))
                                     [""]
                                     (subvec lines at)))
             "\n")))))

(def ^:private default-archive-preamble
  (str/join "\n"
            ["#+TITLE: Archived Tasks"
             "#+LINK: task file:TASKS.org::#%s"
             "#+LINK: archive file:TASKS.archive.org::#%s"
             "#+LINK: plan file:design/log/%s"
             "#+LINK: proj file:%s"
             "#+SETUPFILE: ./TASKS.local.org"
             "#+SETUPFILE: ./TASKS.setup.org"
             ""
             ""]))

(defn- source-section
  "Return the nearest preceding level-1 heading for a parsed task.

  Only meaningful for roots living in shared `TASKS.org`; see
  `archive-cmd`'s `:ARCHIVE_OLPATH:` guard."
  [content task]
  (let [before (take (dec (:line-number task)) (str/split-lines content))]
    (some->> before
             (keep #(second (re-matches #"^\*\s+(.+?)\s*$" %)))
             last
             str/trim)))

(defn- rewrite-plan-parent-link!
  "Best-effort: rewrite the linked plan's #+PARENT: kind from `task:`
  to `archive:`. Silently skips when the file is out-of-root or
  unreadable."
  [project-root task]
  (when-let [id (parser/get-task-id task)]
    (when-let [import-path (:import-path task)]
      (when-let [abs (links/resolve-task-link-target project-root task import-path)]
        (when (fs/exists? abs)
          (let [original (slurp abs)
                updated  (parser/rewrite-parent-link-kind original id :archive)]
            (when (not= original updated)
              (loader/atomic-write abs updated))))))))

(defn archive-cmd [{:keys [opts] :as result}]
  (let [{:keys [project-root tasks files selected-id selected-content]} (load-context opts)
        id (positional-arg result :id)]
    (cond
      (or (nil? id) (str/blank? id))
      (out/emit-error opts
                      {:code "argument-error"
                       :message "ot archive requires a task id."})

      :else
      (let [target (top-level-with-id tasks id opts)
            full-id (parser/get-task-id target)
            refusal (lifecycle/archive-refusal (:status target) (:is-local target))]
        (cond
          (= :local refusal)
          (out/emit-error opts
                          {:code "validation"
                           :message "Cannot archive local tasks; publish first."})

          (= :open refusal)
          (out/emit-error opts
                          {:code "validation"
                           :message (str "Cannot archive: status is " (:status target)
                                         ", not DONE/CANCELLED.")})

          :else
          (util/guard! opts
            (fn []
              (let [archive-path (:archive files)
                    stamp (or (:closed target) (parser/format-org-timestamp))
                    ;; The load-time bytes, so an edit made after the graph
                    ;; load fails the baseline check instead of being lost.
                    source-content (:source-content target)
                    ;; `:ARCHIVE_OLPATH:` records a restore destination, and
                    ;; `ot unarchive` only ever restores into a shared
                    ;; `TASKS.org` section. A root living in a file-level
                    ;; `#+IMPORT:` record sits under a record-internal level-1
                    ;; heading (`* Plan`, `* Implementation`, …) that is never a
                    ;; valid destination, so leave the property absent and let
                    ;; restoration take the explicit `--section` path.
                    archive-section (when (= (:source-path target) (:tasks files))
                                      (source-section source-content target))
                    ;; `safe-slurp` throws `unreadable` on a read failure
                    ;; (as opposed to a missing file) so a broken
                    ;; TASKS.archive.org aborts here instead of silently
                    ;; regenerating the preamble as if it were empty.
                    archive-baseline (loader/safe-slurp archive-path)
                    existing-archive (or archive-baseline "")
                    archive-copy (cond-> (-> (rebase-imports-to
                                               project-root target archive-path
                                               (if (str/blank? existing-archive)
                                                 default-archive-preamble
                                                 existing-archive))
                                              (parser/set-drawer-property "ARCHIVED" (str "[" stamp "]"))
                                              (assoc :import-children nil
                                                     :line-number 0
                                                     :end-line 0
                                                     :source-path archive-path))
                                   archive-section (parser/set-drawer-property "ARCHIVE_OLPATH" archive-section))
                    existing-tasks (if (str/blank? existing-archive)
                                     []
                                     (:tasks (parser/parse-tasks existing-archive
                                                                 {:source-path archive-path})))
                    archive-content (if (str/blank? existing-archive)
                                      (str default-archive-preamble
                                           (parser/serialize-tasks [archive-copy]))
                                      (archive-with existing-archive existing-tasks
                                                    archive-copy archive-path))
                    ;; Keep unrelated source bytes intact while removing the
                    ;; target from its own file, including file-level imports.
                    remaining-tasks (->> tasks
                                        (remove #(= full-id (parser/get-task-id %)))
                                        vec)
                    ;; The archived task's own source file must be
                    ;; visited even when it ends up with zero remaining
                    ;; roots (e.g. it was the file's only task).
                    source-path (:source-path target)
                    known-baselines {source-path source-content}
                    selection-cleared? (boolean (and selected-id
                                                     (contains? (subtree-task-ids target)
                                                                selected-id)))]
                (when-not (:dry-run opts)
                  ;; The archive and selection baselines stay out of
                  ;; `known-baselines`, which names the files to re-serialise.
                  (loader/preflight-baselines!
                    (cond-> (assoc known-baselines archive-path archive-baseline)
                      selection-cleared? (assoc (:local files) selected-content)))
                  (do
                    (fs/create-dirs (fs/parent archive-path))
                    (loader/atomic-write archive-path archive-content))
                  (loader/save-source-roots-locality project-root remaining-tasks known-baselines)
                  (rewrite-plan-parent-link! project-root target)
                  (when selection-cleared?
                    (loader/write-selected-id (:local files) nil selected-content)))
                (out/emit-result
                  opts
                  {:task (task/task->wire archive-copy nil
                                          {:include-content? (boolean (:include-content opts))
                                           :selected-id (when-not (and selection-cleared?
                                                                       (not (:dry-run opts)))
                                                          selected-id)})
                   :archivePath archive-path
                   :archivedAt stamp
                   :selectionCleared (and (not (:dry-run opts)) selection-cleared?)
                   :planRewrite (when (:import-path target)
                                  {:file (:import-path target)
                                   :from (str "task:" full-id)
                                   :to (str "archive:" full-id)})
                   :text/lines [(str "Archived " (:summary target)
                                     " → " archive-path)]})))))))))

(defn- archive-roots [archive-path content]
  (if (str/blank? content)
    []
    (:tasks (parser/parse-tasks content {:source-path archive-path
                                         :source-content content}))))

(defn- restore-copy [archived tasks-path]
  (-> archived
      (parser/set-drawer-property "ARCHIVED" nil)
      (parser/set-drawer-property "ARCHIVE_OLPATH" nil)
      (assoc :line-number 0 :end-line 0 :source-path tasks-path)))

(defn unarchive-cmd [{:keys [opts] :as result}]
  (let [{:keys [project-root tasks files selected-id]} (load-context opts)
        id (positional-arg result :id)]
    (cond
      (or (nil? id) (str/blank? id))
      (out/emit-error opts {:code "argument-error" :message "ot unarchive requires a task id."})

      :else
      (util/guard! opts
        (fn []
          (let [archive-path (:archive files)
                archive-content (loader/safe-slurp archive-path)
                archived-tasks (archive-roots archive-path archive-content)
                target (util/resolve-required-id archived-tasks id opts task/find-top-level-by-id-or-prefix)
                full-id (parser/get-task-id target)
                active-match (task/find-by-id tasks full-id)
                explicit-section (:section opts)
                recorded-section (parser/get-drawer-property target "ARCHIVE_OLPATH")
                section (or explicit-section recorded-section)
                section-source (if explicit-section "--section" ":ARCHIVE_OLPATH:")
                tasks-path (:tasks files)
                tasks-content (or (loader/safe-slurp tasks-path) "")
                restored (restore-copy (rebase-imports-to project-root target tasks-path tasks-content)
                                       tasks-path)
                subtree (parser/serialize-tasks [restored])
                destination (when section (insert/insert-subtree-into-section tasks-content section subtree))
                import-path (:import-path target)
                record-path (when import-path
                              (links/resolve-task-link-target project-root target import-path))
                record-content (when record-path (loader/safe-slurp record-path))
                record-updated (when record-content
                                 (parser/rewrite-parent-link-kind record-content full-id :task))]
            (cond
              active-match
              (out/emit-error opts {:code "validation"
                                   :message (str "Cannot unarchive: :CUSTOM_ID: " full-id " already exists in active tasks.")})

              (nil? section)
              (out/emit-error opts {:code "validation"
                                   :message "Archived task has no :ARCHIVE_OLPATH:; pass --section <name>."})

              (nil? destination)
              (out/emit-error opts {:code "validation"
                                   :message (str "Destination section not found in TASKS.org: " section)})

              (and import-path (nil? record-path))
              (out/emit-error opts {:code "path-outside-project"
                                   :message "Linked change-record resolves outside project root."})

              :else
              (let [remaining (vec (remove #(= full-id (parser/get-task-id %)) archived-tasks))
                    archive-updated (parser/serialize-tasks-preserving-file archive-content remaining)
                    rewrote-plan? (and record-content (not= record-content record-updated))]
                (when-not (:dry-run opts)
                  ;; Validate every baseline before the first write so a failed
                  ;; preflight never leaves a partially-restored subtree.
                  (loader/assert-unchanged! archive-path archive-content)
                  (loader/assert-unchanged! tasks-path tasks-content)
                  (when record-path (loader/assert-unchanged! record-path record-content))
                  ;; Restore the active copy first. Subsequent write failures
                  ;; then retain either the archive copy or a recoverable
                  ;; duplicate; removing the archive copy is always last.
                  (loader/atomic-write tasks-path (:content destination))
                  (when rewrote-plan?
                    (loader/atomic-write record-path record-updated))
                  (loader/atomic-write archive-path archive-updated))
                (out/emit-result
                 opts
                 {:task (task/task->wire restored nil
                                         {:include-content? (boolean (:include-content opts))
                                          :selected-id selected-id})
                  :from archive-path
                  :to tasks-path
                  :section section
                  :sectionSource section-source
                  :planRewrite (when import-path
                                 {:file import-path
                                  :from (str "archive:" full-id)
                                  :to (str "task:" full-id)})
                  :text/lines [(str "Unarchived " (:summary target) " → " tasks-path " :: " section)]})))))))))
