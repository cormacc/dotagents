(ns cormacc.org-tasks.foot
  "What the foot row of the task list asks: the text of a prompt, the place of a move,
  or the confirmation of a removal. Each keeps the task that it was opened for."
  (:require [cormacc.org-tasks.model :as m]
            [org-tasks.browser :as browser]))

(def nothing "The state in which the foot row asks nothing."
  {:new-task nil :move-task nil :remove-confirmation nil})

(defn- toast [level body] [:host/notify (m/toast level body)])

;; Removal

(defn- subject
  "Names what a removal at the cursor takes away. A string, so that Nexus finds no
  placeholder in a task."
  [{:keys [tasks] :as state}]
  (let [id (browser/cursor-id state)
        [task & below] (drop-while #(not= id (:id %)) tasks)]
    (js/JSON.stringify [(m/project-id state) task (vec (take-while #(> (:depth %) (:depth task)) below))])))

(defn kept
  "CONFIRMATION, or nil when STATE has another subject for it."
  [confirmation state]
  (when (and confirmation (= (:subject confirmation) (subject state))) confirmation))

(defn- preview-removal
  "The confirmation has a `:task-id` only when `ot` has given the impact. Until then it
  is already there, so what cancels the one cancels the other."
  [{:keys [previews model machine] :as state} id]
  (when (:removable (m/row state id))
    (let [number (inc previews)]
      [[:state/merge {:previews number :remove-confirmation {:number number :subject (subject state)}}]
       [:ot/preview {:id id :number number :dir (:root model) :machine machine
                     :args (m/at-root ["remove" id "--dry-run" "--prune-blockers"] (:root model))}]])))

(defn- previewed [{:keys [remove-confirmation] :as state} {:keys [id number result]}]
  (when (= number (:number remove-confirmation))
    (let [{:keys [reason model]} (m/parse result nil)]
      (if reason
        [[:state/merge {:remove-confirmation nil}]
         (toast "error" (str "Cannot remove the task: " reason))]
        [[:state/merge {:remove-confirmation (assoc remove-confirmation :task-id id
                                                    :summary (:summary (m/row state id))
                                                    :impact (m/impact model))}]]))))

;; Prompt

(defn- submit-prompt
  "The prompt stays open, with its text, while its command cannot run."
  [{:keys [new-task] :as state} text]
  (when-let [{:keys [id kind]} new-task]
    (if-let [why (or (m/refusal state id)
                     (when (and (= :retitle kind) (m/write-of state id)) "An earlier change of the task has not ended"))]
      [(toast "info" why)]
      [[:state/assoc :new-task (assoc new-task :input text) :wants-keyboard true]
       [:new-task/submit]])))

;; Move

(defn- start-move [state]
  (when-let [{:keys [id summary]} (browser/cursor-task state)]
    [[:state/assoc :move-task {:id id :summary summary} :remove-confirmation nil]]))

(defn- cancel-move [{:keys [move-task]}]
  [[:state/assoc :move-task nil]
   [:tree/reveal-task (:id move-task)]])

(defn- place-task [{:keys [move-task] :as state} relation]
  (let [id (browser/cursor-id state)]
    (when (not= id (:id move-task))
      (into [[:state/assoc :move-task nil]]
            (browser/command :move {:id (:id move-task) relation id} nil)))))

(def registry
  {:remove/preview preview-removal
   :remove/previewed previewed
   :prompt/submit submit-prompt
   :move-task/start start-move
   :move-task/cancel cancel-move
   :move-task/place place-task})
