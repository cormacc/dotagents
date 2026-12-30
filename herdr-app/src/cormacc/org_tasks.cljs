(ns cormacc.org-tasks
  "The org-tasks mod: the task widget for the focused agent's project, compact or
  expanded to a kanban board or to the task list. The prop `part` makes a copy the
  `\"button\"` of the tab row, or the `\"popover\"`: the task list of one project in a
  dialog. `ot` owns every task decision."
  (:require ["herdr" :refer [props]]
            [cormacc.org-tasks.actions :as actions]
            [cormacc.org-tasks.effects :as effects]
            [cormacc.org-tasks.tree :as tree]
            [cormacc.org-tasks.view :as view]
            [herdr.clj.core :as core]
            [squint.core :refer [defclass]]))

(def ^:private initial-state
  {:dir nil :machine nil :reason nil :model nil :pin nil
   :source nil :candidate nil
   ;; `:busy` is the number of the run in flight, whose result is the only one that
   ;; installs, and `:request` the last number given.
   :request 0 :busy nil
   :watched nil
   ;; A hidden copy has skipped a run.
   :missed true
   ;; What shows: `compact`, `board` or `tree`.
   :mode "compact" :px nil :settled false :shape nil :share nil
   ;; `:writes` holds the changes that no reload has confirmed, by `write-key`, each
   ;; with how many commands are `:left`; `:queue` the `ot` commands that have not ended.
   :size nil :hovered nil :drag nil :writes {} :queue []
   ;; The list, see `org-tasks.browser`, and the project that it is of.
   :tasks [] :visible-tasks [] :expanded #{} :cursor 0 :selected-id nil :tree-project nil
   :new-task nil :move-task nil :remove-confirmation nil
   ;; The task that the cursor goes to when a read has it.
   :reveal nil
   ;; The task that the details are of, and where their scroll marker is.
   :details-id nil :details-scroll 0
   :show-cursor false :show-details false
   :wants-keyboard false :prompting false
   ;; The editor's `:terminal`, and whether its dialog has been `:seen`.
   :editor nil})

(def ^:private registry (merge actions/registry tree/registry))

(def ^:private widget
  {:name "org-tasks"
   :state initial-state
   :system effects/system
   :actions registry
   :effects effects/registry
   :placeholders effects/placeholders
   :host effects/host
   :environment effects/environment
   :drawn-state #(dissoc % :source :candidate :busy :request :watched :missed :queue
                         :tasks :tree-project :reveal :details-id :wants-keyboard :prompting :editor
                         :show-cursor :show-details)
   :view view/widget
   :sync {:keys [:mode :px :settled :share :shape :missed
                 :cursor :visible-tasks :new-task :wants-keyboard :editor :show-cursor :show-details]
          :actions [[:layout/sync]]}
   ;; The first picks up focus changes without a command; file changes arrive
   ;; through a watch.
   :timers [[1000 [[:project/when-awake [:project/follow]]]]
            [30000 [[:project/when-awake [:project/refresh-local]]]]
            [5000 [[:project/when-awake [:project/poll-remote]]]]]
   :commands {"select" [[:popover/toggle]]
              "pin" [[:project/toggle-pin]]
              "tree" [[:view/toggle "tree"]]
              "board" [[:view/toggle "board"]]
              "focus" [[:state/merge {:wants-keyboard true}]]}})

(defn- popover [{:keys [root machine]}]
  (effects/popover-shown)
  (let [machine (or machine nil)]
    (-> widget
        (update :state merge {:popover true :mode "tree" :wants-keyboard true
                              :dir root :machine machine :pin {:root root :machine machine}})
        (update :commands dissoc "pin")
        (assoc :close effects/popover-gone))))

;; This copy runs no `ot`.
(def ^:private button
  {:name "org-tasks"
   :actions registry
   :effects effects/registry
   :host effects/host
   :environment effects/environment
   :view (fn [env _ _] (view/button env))
   :commands {"board" [[:view/open-hidden "board"]]
              "tree" [[:view/open-hidden "tree"]]}})

(defclass OrgTasks
  (extends core/Mod)
  Object
  (spec [_]
    (case (:part (props))
      "button" button
      "popover" (popover (props))
      widget)))
