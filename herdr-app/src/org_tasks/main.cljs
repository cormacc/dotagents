(ns org-tasks.main
  "The org-tasks mod: the task widget for the focused agent's project, compact or
  expanded to a kanban board. The layout prop `part: \"button\"` makes a copy the
  tab-row button instead. `ot` owns every task decision."
  (:require ["gpui-base" :refer [ScrollHandle]]
            ["gpui-kit" :refer [View div]]
            ["herdr" :refer [checking nextCommand props]]
            [gpui.replicant :as gpui]
            [nexus.core :as nexus]
            [org-tasks.actions :as actions]
            [org-tasks.effects :as effects]
            [org-tasks.view :as view]
            [squint.core :refer [defclass]]))

;; Picks up focus changes without a command; file changes arrive through a watch.
(def ^:private focus-ms 1000)
(def ^:private refresh-ms 30000)
(def ^:private remote-ms 5000)

(def ^:private commands
  {"select" [[:select/start]]
   "pin" [[:project/toggle-pin]]
   "board" [[:board/toggle]]})

(def ^:private button-commands
  {"board" [[:board/open-hidden]]})

(def ^:private nexus-map
  {:nexus/system->state (fn [{:keys [state]}] (assoc @state :host (effects/snapshot)))
   :nexus/expansions actions/registry
   :nexus/effects effects/registry
   :nexus/placeholders effects/placeholders
   :nexus/on-error (fn [_ {:keys [err action]}]
                     (js/console.error (str "org-tasks: " (js/JSON.stringify (first action)) " failed: "
                                            (or (some-> err .-stack) err))))})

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

;; This copy draws the tab-row button and runs no `ot`.
(defn- button? [] (= "button" (:part (props))))

(gpui/set-dispatch!
 (fn [{:keys [view cx event]} actions]
   (.dispatch ^js view cx actions event)))

(defclass OrgTasks
  (extends View)
  (field system)
  (field root)
  (field drawn)
  (field pending)

  Object
  (init [this _ cx]
    (set! root (gpui/root))
    (set! system {:state (atom initial-state)
                  :scroll (.new ScrollHandle)
                  :watch (atom nil)
                  :dispatch! (fn [cx actions] (.dispatch this cx actions))})
    ;; `herdr-app check` runs init too, and these run `ot`.
    (when-not (or (checking) (button?))
      (.every (.-timer cx) focus-ms (fn [cx] (.dispatch this cx [[:project/when-awake [:project/follow]]])))
      (.every (.-timer cx) refresh-ms (fn [cx] (.dispatch this cx [[:project/when-awake [:project/refresh-local]]])))
      (.every (.-timer cx) remote-ms (fn [cx] (.dispatch this cx [[:project/when-awake [:project/poll-remote]]]))))
    (when-not (checking)
      (.spawn cx (^:async fn [cx]
                   (while true
                     (let [command (js-await (nextCommand))]
                       (when-let [actions (get (if (button?) button-commands commands) command)]
                         (.dispatch this cx actions)))))))
    (.refresh this cx))

  ;; For the tests.
  (^:get state [_] @(:state system))

  (dispatch [this cx actions event]
    (.run this cx actions event)
    (.refresh this cx))

  (run [_ cx actions event]
    (nexus/dispatch nexus-map system {:cx cx :event event :scroll (:scroll system)} actions))

  ;; Bring the retained tree up to date. Not from `render`: see `gpui.replicant`.
  (refresh [this cx]
    (let [env (effects/environment)
          button (button?)]
      (when-not button (.run this cx [[:layout/sync]]))
      (let [state (when-not button (dissoc @(:state system) :source :candidate :seen :busy :request :watched :missed))]
        (when (not= [env state] drawn)
          (set! drawn [env state])
          (try
            (gpui/render! root (if button (view/button env) (view/widget env state (:scroll system))))
            (catch :default e
              (js/console.error (str "org-tasks: the view failed: " (or (.-stack e) e)))
              (set! root (gpui/root))
              (gpui/render! root (view/failure env e))))
          (.notify cx)))))

  (render [this cx]
    (let [env (effects/environment)]
      (when (and (not pending) (not= env (first drawn)))
        (set! pending true)
        ;; A timer leaves the time limit of `render`. So does an `await` in a
        ;; spawned task, but the app does not wake to continue it.
        (.after (.-timer cx) 0 (fn [cx]
                                 (set! pending false)
                                 (.refresh this cx))))
      (or (gpui/element root this) (div)))))
