(ns org-tasks.commands.view
  "View-model commands: data for hosts that render task views natively."
  (:require [org-tasks.board :as board]
            [org-tasks.compact :as compact]
            [org-tasks.output :as out]
            [org-tasks.tree-view :as tree-view]
            [org-tasks.tui.tasks :as tasks]))

(defn- load-state!
  "TUI state for a view model, with the files to watch."
  [opts]
  (let [list-result (tasks/load-tasks! opts)]
    (assoc (tasks/initial-state list-result)
           :sources (:sources list-result)
           :watch-files (compact/watch-files list-result))))

(defn board-cmd
  "Emit the kanban board view model; text output lists the columns."
  [{:keys [opts]}]
  (let [model (board/model (load-state! opts))]
    (out/emit-result opts (assoc model :text/lines (board/text-lines model)))))

(defn tree-cmd
  "Emit the task tree view model; text output lists the rows."
  [{:keys [opts]}]
  (let [model (tree-view/model (load-state! opts))]
    (out/emit-result opts (assoc model :text/lines (tree-view/text-lines model)))))

(defn compact-cmd
  "Emit the compact selected-task view model. Text output prints the lines of
  the TUI compact view at `--width` (default 80)."
  [{:keys [opts]}]
  (let [state (assoc (load-state! opts)
                     :width (or (:width opts) 80)
                     :height Integer/MAX_VALUE
                     :color? (out/color-enabled? opts))
        text? (= :text (keyword (or (:format opts) :text)))]
    (out/emit-result opts
                     (cond-> (compact/model state)
                       ;; The terminal renderer loads charm; machine callers
                       ;; such as a polling widget skip that cost.
                       text? (assoc :text/lines
                                    (vec ((requiring-resolve 'org-tasks.tui/compact-lines) state)))))))
