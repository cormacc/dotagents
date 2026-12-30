(ns cormacc.org-tasks
  "The org-tasks mod: the task widget for the focused agent's project, compact or
  expanded to a kanban board. The layout prop `part: \"button\"` makes a copy the
  tab-row button instead. `ot` owns every task decision."
  (:require ["gpui-base" :refer [ScrollHandle]]
            ["herdr" :refer [props]]
            [cormacc.org-tasks.actions :as actions]
            [cormacc.org-tasks.effects :as effects]
            [cormacc.org-tasks.view :as view]
            [herdr.clj.core :as core]
            [squint.core :refer [defclass]]))

(def ^:private initial-state
  {:dir nil :machine nil :reason nil :model nil :pin nil
   :source nil :candidate nil :seen 0
   ;; A result installs only if the generation, which counts projects, and the
   ;; request are still the current ones. `:busy` is the request in flight.
   :generation 0 :request 0 :busy nil :selection-request 0
   :watched nil
   ;; A hidden copy has skipped a run.
   :missed true
   :expanded false :px nil :settled false :shape nil :share nil
   ;; `:writes` holds the changes that no reload has confirmed, by `write-key`.
   :size nil :hovered nil :drag nil :writes {}})

(def ^:private widget
  {:name "org-tasks"
   :state initial-state
   :system (fn [] {:scroll (.new ScrollHandle) :watch (atom nil)})
   :actions actions/registry
   :effects effects/registry
   :placeholders effects/placeholders
   :host effects/host
   :environment effects/environment
   :drawn-state #(dissoc % :source :candidate :seen :busy :request :watched :missed)
   :view (fn [env state {:keys [scroll]}] (view/widget env state scroll))
   :sync [[:layout/sync]]
   ;; The first picks up focus changes without a command; file changes arrive
   ;; through a watch.
   :timers [[1000 [[:project/when-awake [:project/follow]]]]
            [30000 [[:project/when-awake [:project/refresh-local]]]]
            [5000 [[:project/when-awake [:project/poll-remote]]]]]
   :commands {"select" [[:select/start]]
              "pin" [[:project/toggle-pin]]
              "board" [[:board/toggle]]}})

;; This copy runs no `ot`.
(def ^:private button
  {:name "org-tasks"
   :actions actions/registry
   :host effects/host
   :environment effects/environment
   :view (fn [env _ _] (view/button env))
   :commands {"board" [[:board/open-hidden]]}})

(defclass OrgTasks
  (extends core/Mod)
  Object
  (spec [_] (if (= "button" (:part (props))) button widget)))
