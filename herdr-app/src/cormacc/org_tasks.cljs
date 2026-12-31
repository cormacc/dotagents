(ns cormacc.org-tasks
  "The org-tasks mod: the task widget for the focused agent's project, compact or
  expanded to a kanban board or to the task list. The prop `part` makes a copy the
  `\"button\"` of the tab row, or the `\"popover\"`: the task list of one project in a
  dialog. `ot` owns every task decision."
  (:require ["herdr" :refer [props]]
            [cormacc.org-tasks.actions :as actions]
            [cormacc.org-tasks.board :as board]
            [cormacc.org-tasks.effects :as effects]
            [cormacc.org-tasks.tree :as tree]
            [cormacc.org-tasks.view :as view]
            [cormacc.org-tasks.writes :as writes]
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
   ;; How many writes had ended when the model was read, and at the last `:writes/hear`.
   :as-of 0 :heard nil
   ;; `:dragged` is true after a drag, until the next press.
   :size nil :hovered nil :drag nil :dragged false
   ;; The list, see `org-tasks.browser`, and the project that it is of. While the board
   ;; shows, its cards are the list, and `:columns` has them as they were last drawn.
   :tasks [] :visible-tasks [] :expanded #{} :cursor 0 :selected-id nil :tree-project nil :columns []
   :new-task nil :move-task nil :remove-confirmation nil :previews 0
   ;; `{:project :id}` of the task that the cursor goes to when a read has it; when the
   ;; cursor last got another task, but not from the user; and the card that an unfinished
   ;; archive took from the cursor, until the user moves it.
   :reveal nil :surprised-at 0 :away nil
   ;; The task that the details are of, and where their scroll marker is.
   :details-id nil :details-scroll 0
   ;; `:show-cursor` is true, or the row that the cursor had before a read. `:opens` is true
   ;; from the start or a change of `:mode` until a read, which then scrolls to the cursor.
   :opens true :show-cursor nil :show-details false
   ;; `:text-selected` is true while a text of the details is selected, which then
   ;; needs the keyboard for the copy key.
   :wants-keyboard false :text-selected false :prompting false
   ;; The editor's `:terminal`, and whether it has been `:seen` to run.
   :editor nil})

(def ^:private registry (merge actions/registry writes/registry tree/registry board/registry))

(def ^:private widget
  {:name "org-tasks"
   :state initial-state
   :shared writes/shared
   :system effects/system
   :actions registry
   :effects effects/registry
   :placeholders effects/placeholders
   :host effects/host
   :environment effects/environment
   :drawn-state #(dissoc % :source :candidate :busy :request :watched :missed :queue :given :ended :heard :hides :widget-pin
                         :docked :surprised-at :away :opens :columns :dragged :tasks :tree-project :reveal :previews :details-id :wants-keyboard :text-selected
                         :prompting :editor :show-cursor :show-details)
   :view view/widget
   :sync {:keys [:queue :ended :as-of :hides :pin :mode :px :settled :share :shape :missed :cursor :visible-tasks
                 :new-task :remove-confirmation :wants-keyboard :editor :show-cursor :show-details]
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
              "focus" [[:view/focus]]}})

(defn- popover [{:keys [root machine]}]
  (effects/popover-shown)
  (let [machine (or machine nil)]
    (-> widget
        (update :state merge {:popover true :mode "tree" :wants-keyboard true
                              :dir root :machine machine :pin {:root root :machine machine}})
        ;; It closes when the widget gets the focus.
        (update :commands dissoc "pin" "focus")
        (assoc :passing true :close effects/popover-gone))))

;; This copy acts for a widget that is hidden, or that has not started because it has
;; been hidden since the app started.
(def ^:private button
  {:name "org-tasks"
   ;; The number of the last search for the project of a popover.
   :state {:finding 0}
   :shared writes/shared
   :actions registry
   :effects effects/registry
   :host effects/host
   :environment effects/environment
   :view (fn [env _ _] (view/button env))
   :drawn-state (fn [_] nil)
   :sync {:keys [:queue] :actions [[:project/note-hide] [:writes/run]]}
   :commands {"select" [[:popover/toggle-hidden]]
              "board" [[:view/open-hidden "board"]]
              "tree" [[:view/open-hidden "tree"]]}})

(defclass OrgTasks
  (extends core/Mod)
  Object
  (spec [_]
    (case (:part (props))
      "button" button
      "popover" (popover (props))
      widget)))
