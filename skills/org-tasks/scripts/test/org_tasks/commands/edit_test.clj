(ns org-tasks.commands.edit-test
  (:require [babashka.fs :as fs]
            [babashka.process :as process]
            [clojure.string :as str]
            [clojure.test :refer [deftest is]]
            [org-tasks.commands.test-util :refer :all]
            [org-tasks.editor :as editor]))

(deftest edit-opens-the-task-its-plan-or-a-project-file
  (with-temp-dir
    (fn [root]
      (bootstrap-linked-plan-graph! root)
      (let [editor (str (fs/path root "fake-editor"))
            seen (str (fs/path root "seen"))
            edit (fn [& args]
                   (fs/delete-if-exists seen)
                   (let [{:keys [exit]} (apply process/shell
                                               {:continue true :out :string :err :string
                                                :extra-env {"OT_EDITOR" editor}}
                                               "skills/org-tasks/scripts/ot" "--root" root "edit" args)]
                     [exit (when (fs/exists? seen) (str/trim (slurp seen)))]))
            at (fn [line & path] (str "+" line " " (fs/real-path (apply fs/path root path))))]
        (spit editor (str "#!/usr/bin/env bash\necho \"$@\" > " seen "\n"))
        (fs/set-posix-file-permissions editor "rwxr-xr-x")
        (let [[exit args] (edit linked-plan-parent-id)]
          (is (zero? exit))
          (is (re-matches #"\+\d+ .*TASKS\.org" args)))
        (is (= [0 (at 1 "design" "log" "linked-plan.org")] (edit linked-plan-parent-id "--plan")))
        (is (= [0 (at 1 "TASKS.org")] (edit "--file" "TASKS.org")))
        (let [{:keys [out err]} (process/shell {:continue true :out :string :err :string
                                                :extra-env {"OT_EDITOR" "no-such-editor-xyz"}}
                                               "skills/org-tasks/scripts/ot" "--root" root "--format" "json" "edit" "--file" "TASKS.org")]
          (is (str/includes? (str out err) "editor-failed")))
        (is (= nil (second (edit "--file" "../outside.org"))
               (second (edit linked-plan-child-id "--plan"))))))))

(deftest emacs-edits-in-the-terminal
  (is (= ["emacsclient" "-t" "-a" "" "+3" "/f"]
         (editor/terminal-argv {:binary "emacsclient" :kind :emacs} "/f" 3)))
  (is (= ["/bin/emacs" "-nw" "+1" "/f"]
         (editor/terminal-argv {:binary "/bin/emacs" :kind :emacs} "/f" nil))))
