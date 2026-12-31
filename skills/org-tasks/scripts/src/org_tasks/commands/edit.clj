(ns org-tasks.commands.edit
  "`ot edit`: open what a task browser shows in an editor of the current terminal, or
  in an editor window."
  (:require [babashka.fs :as fs]
            [babashka.process :as process]
            [org-tasks.commands.util :refer [load-context positional-arg resolve-required-id]]
            [org-tasks.editor :as editor]
            [org-tasks.links :as links]
            [org-tasks.output :as out]
            [org-tasks.paths :as paths]))

(defn- target!
  "`[path line]` to open, or an emitted error."
  [{:keys [opts] :as result}]
  (let [{:keys [project-root tasks]} (load-context opts)
        fail #(out/emit-error opts {:code %1 :message %2})]
    (if-let [file (:file opts)]
      (let [path (try (paths/resolve-project-path project-root project-root file)
                      (catch Exception _ nil))]
        (if (and path (fs/regular-file? path))
          [(str path) 1]
          (fail "argument-error" (str "Not a file of the project: " file))))
      (let [task (resolve-required-id tasks (positional-arg result :id) opts)
            record (when (:plan opts)
                     (links/resolve-task-link-target project-root task (:import-path task)))]
        (cond
          (not (:plan opts)) [(:source-path task) (:line-number task)]
          (and record (fs/regular-file? record)) [(str record) 1]
          :else (fail "argument-error" "The task has no change-record."))))))

(defn- edit-in-terminal! [{:keys [opts] :as result}]
  (let [[path line] (target! result)
        spec (editor/resolve-editor opts)
        fail #(out/emit-error opts {:code "editor-failed" :message (str (:binary spec) %)})
        exit (try
               ;; One string can hold options, as in EDITOR="emacsclient -t".
               (:exit (apply process/shell {:continue true :dir (str (fs/parent path))}
                             (editor/terminal-argv spec path line)))
               (catch java.io.IOException e (fail (str " did not start: " (ex-message e)))))]
    (when-not (zero? exit)
      (fail (str " exited with " exit)))))

(defn edit-cmd
  "Runs the editor in this terminal, and exits with its status. With `:window` it
  opens the target in an editor window, and says if there was one."
  [{:keys [opts] :as result}]
  (if (:window opts)
    (let [[path line] (target! result)
          opened (editor/open-window! opts path line)]
      (out/emit-result opts {:opened opened :path path :line line
                             :text/lines [(if opened (str "Opened " path) "No editor window is open.")]}))
    (edit-in-terminal! result)))
