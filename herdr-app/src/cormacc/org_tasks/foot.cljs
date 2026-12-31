(ns cormacc.org-tasks.foot
  "What the foot row of the task list asks: the text of a prompt, the place of a move,
  or the confirmation of a removal. Each keeps the task that it was opened for. `kept`
  has the rules for what ends a question, apart from its own keys and commands."
  (:require [cormacc.org-tasks.model :as m]
            [org-tasks.browser :as browser]))

(defn- toast [level body] [:host/notify (m/toast level body)])

;; What ends a question

(defn asks? "While it does, the widget does not follow the focus."
  [{:keys [new-task move-task remove-confirmation]}]
  (boolean (or new-task move-task remove-confirmation)))

(defn- ground
  "What a removal at the cursor is asked on, or nil when none can be asked. This and
  `subject` are strings, so that Nexus finds no placeholder in a task."
  [{:keys [popover host hides] :as state}]
  (let [id (browser/cursor-id state)]
    (when (and (m/shown? state)
               (or popover (not (:popover host)))
               (:removable (m/row state id)))
      ;; After a read that failed there is no project.
      (js/JSON.stringify [(m/project-id state) id (m/last-command state) (when-not popover hides)]))))

(defn- subject
  "What a removal at the cursor takes away: the task, its subtree, and the tasks that
  wait for a part of it, which lose that blocker."
  [{:keys [tasks] :as state}]
  (let [id (browser/cursor-id state)
        [task & below] (drop-while #(not= id (:id %)) tasks)
        subtree (into [task] (take-while #(> (:depth %) (:depth task))) below)
        urls (set (map #(str "task:" (:id %)) subtree))
        waits (filter (fn [{:keys [facts]}] (some #(and (= "Blocked by" (:label %)) (contains? urls (:url %))) facts))
                      tasks)]
    (js/JSON.stringify [subtree (mapv :id waits)])))

(defn- stands?
  "Is the question of the removal still the one that was asked? It has a `:subject` from
  the moment that its preview starts."
  [{:keys [remove-confirmation] :as state}]
  (and (= (:ground remove-confirmation) (ground state))
       (or (nil? (:subject remove-confirmation)) (= (:subject remove-confirmation) (subject state)))))

(defn kept
  "The part of the state AFTER that asks nothing more, when it follows BEFORE:
  - another view or project ends each question;
  - another ground or subject ends that of a removal: a cursor that moved, a new command
    of the project, a hidden widget, an open popover, a read that failed, or a changed
    subtree or blocker."
  [before after]
  (cond
    (or (not= (:mode before) (:mode after)) (not= (:tree-project before) (:tree-project after)))
    {:new-task nil :move-task nil :remove-confirmation nil}
    (and (:remove-confirmation after) (not (stands? after))) {:remove-confirmation nil}))

;; Removal

(defn- preview-removal
  "`sync-foot` starts the preview, when the project has no unfinished command. The
  confirmation has a `:task-id`, and shows, only when `ot` has given the impact."
  [{:keys [previews] :as state} _id]
  (when-some [ground (ground state)]
    (let [number (inc previews)]
      [[:state/merge {:previews number :remove-confirmation {:number number :ground ground}}]])))

(defn- sync-foot [{:keys [remove-confirmation model machine] :as state}]
  (let [{:keys [number] started :subject} remove-confirmation
        ends (kept state state)
        id (browser/cursor-id state)]
    (cond
      ends [[:state/merge ends]]
      (and number (nil? started) (empty? (m/unsettled state)))
      [[:state/merge {:remove-confirmation (assoc remove-confirmation :subject (subject state))}]
       [:ot/preview {:id id :number number :dir (:root model) :machine machine
                     :args (m/at-root ["remove" id "--dry-run" "--prune-blockers"] (:root model))}]])))

(defn confirm
  "A key confirms the question number ASKS, which the view shows, and no other."
  [{:keys [remove-confirmation] :as state} asks]
  (when (and (= asks (:number remove-confirmation)) (stands? state))
    [[:task/remove]]))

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
  {:foot/sync sync-foot
   :remove/preview preview-removal
   :remove/previewed previewed
   :prompt/submit submit-prompt
   :move-task/start start-move
   :move-task/cancel cancel-move
   :move-task/place place-task})
