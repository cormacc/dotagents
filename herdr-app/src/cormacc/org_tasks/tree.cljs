(ns cormacc.org-tasks.tree
  "The actions of the task list, in addition to those of its foot row and to those of
  `org-tasks.browser`, which it has in common with `ot tui`. The state has the keys that
  `org-tasks.browser` names."
  (:require [clojure.string :as str]
            [cormacc.org-tasks.foot :as foot]
            [cormacc.org-tasks.model :as m]
            [org-tasks.browser :as browser]))

(defn- toast [level body] [:host/notify (m/toast level body)])

;; Cursor

;; The app scrolls in the next frame, which can come before the new rows are drawn, so
;; `:tree/sync` asks for it together with them.
(defn- show-cursor [_]
  [[:state/merge {:show-cursor true}]])

(defn- reveal [state id]
  (conj (browser/reveal-task state id) [:tree/scroll-to-cursor]))

(defn- after-load [{:keys [reveal] :as state}]
  (if (and reveal (m/row state reveal))
    [[:state/merge {:reveal nil}] [:tree/reveal-task reveal]]
    [[:tree/scroll-to-cursor]]))

(defn- sync-tree
  "Follow what the last actions changed: the lists scroll, the details of another task
  start at their top, and the keyboard goes to an open prompt, or to the list when the
  user asked for that or closed an editor's dialog."
  [{:keys [mode details-id new-task prompting wants-keyboard text-selected editor host
           show-cursor show-details cursor] :as state}]
  (when (= "tree" mode)
    (let [id (or (browser/cursor-id state) nil)
          open (some? new-task)
          terminal (:terminal (:focus host))
          closed (and (:seen editor) (not= terminal (:terminal editor)))]
      (filterv some?
               [[:state/merge (cond-> {:details-id id :prompting open :wants-keyboard false
                                       :show-cursor false :show-details false}
                                (not= id details-id) (assoc :details-scroll 0 :text-selected false)
                                closed (assoc :editor nil)
                                (and editor (= terminal (:terminal editor))) (assoc :editor (assoc editor :seen true)))]
                (when (and show-cursor id) [:rows/show cursor])
                (when (or show-details (not= id details-id)) [:details/show])
                (cond
                  (and open (not prompting)) [:prompt/open (:input new-task)]
                  (and open wants-keyboard) [:prompt/focus]
                  (or closed (and wants-keyboard (not text-selected))) [:keyboard/take])
                (when closed [:project/load])]))))

;; Commands of `ot`

(defn- edit [{:keys [machine dir model]} args]
  [:edit/open (into (vec args) ["--root" (:root model)]) dir machine])

(defn- run-command
  "`:command/run` of `org-tasks.browser`. Without an id it is for the cursor's task,
  but a new task is no change of a row."
  [state cmd {:keys [id] :as opts} _message]
  (let [create (= "create" cmd)
        id (or id (browser/cursor-id state))
        why (or (m/refusal state (if create (:relative-to opts) id))
                ;; What waits can put more into the subtree than its confirmation says.
                (when (and (= "remove" cmd) (m/unsettled? state))
                  "Not removed, because an earlier change has not ended"))]
    (if why
      [(toast "info" why)]
      [[:card/write {:id (if create "" id) :project (m/project-id state)}
        (m/command-text cmd (if create (:summary opts) (:summary (m/row state id))))
        (m/command-args cmd opts)
        ;; A step that waits is a key pressed again, and a new title was typed.
        {:queues (contains? #{"create" "status" "priority"} cmd)}
        (when (= "record-create" cmd) [(edit state ["edit" id "--plan"])])]])))

(defn- archive [state]
  (let [{:keys [id summary archivable]} (browser/cursor-task state)]
    (when archivable [[:card/archive {:id id :project (m/project-id state) :summary summary}]])))

;; Editor, links and views

(defn- edit-task [state]
  (when-let [id (browser/cursor-id state)]
    [(edit state ["edit" id])]))

(defn- edit-plan [state]
  (when-let [{:keys [id plan]} (browser/cursor-task state)]
    (if plan
      [(edit state ["edit" id "--plan"])]
      (browser/command :record-create {:id id} nil))))

(defn- open-link [state url]
  (cond
    (str/starts-with? url "task:")
    (let [id (subs url 5)]
      (if (m/row state id)
        [[:tree/reveal-task id]]
        [(toast "info" "That task is not in this list")]))

    ;; `ot` encodes the path.
    (str/starts-with? url "file:") [(edit state ["edit" "--file" (js/decodeURIComponent (subs url 5))])]
    :else [[:host/open-url url]]))

(defn- open-issues [state id]
  (if-let [urls (seq (keep #(when (= "Issue" (:label %)) (:url %)) (:facts (m/row state id))))]
    (mapv (fn [url] [:host/open-url url]) urls)
    [(toast "info" "No linked issue to open")]))

(defn- show-board [{:keys [popover]}]
  [[(if popover :popover/dock :view/open) "board"]])

(defn- leave [{:keys [popover]}]
  [(if popover [:popover/close] [:view/collapse])])

;; Keys and clicks

(def ^:private views "These change nothing, so they need no task that `ot` can name."
  #{:tree/move-cursor :tree/toggle-expansion :task-details/scroll :task/open-issues :link/open :board/toggle})
(def ^:private beside "These do not change the task at the cursor, or wait for its unfinished command."
  #{:new-task/start :move-task/place :task/cycle-status :task/cycle-priority})
(def ^:private repeats #{:tree/move-cursor :task-details/scroll})
;; While the place of a move is chosen, only these keep their meaning.
(def ^:private move-actions #{:tree/move-cursor :tree/toggle-expansion :task-details/scroll})

(defn- on-task
  "Do ACTION on the task at the cursor, if a command can run on it."
  [state action]
  (let [kind (first action) id (browser/cursor-id state) why (m/refusal state id)]
    (cond
      (contains? views kind) [action]
      why [(toast "info" why)]
      (and (some? id) (not (contains? beside kind)) (m/write-of state id)) nil
      :else [action])))

;; The view gives each event the project, and the task if there is one, that it was
;; drawn with, as `{:project :id}`: a reload can bring others before the next draw.

(defn- click-drawn
  "Do ACTIONS for a click, with the cursor on its task."
  [{:keys [visible-tasks] :as state} {:keys [project id]} & actions]
  (when (= project (m/project-id state))
    (if (nil? id)
      actions
      (when-some [index (browser/task-index-by-id visible-tasks id)]
        (into [[:state/merge (cond-> {:cursor index}
                               (not= index (:cursor state)) (assoc :remove-confirmation nil))]]
              (map (fn [action] [:tree/on-task action]) actions))))))

(defn- key-actions [{:keys [new-task move-task remove-confirmation] :as state} key]
  (let [actions (when-not (m/message state) (browser/actions-for-key #(= key %)))]
    (cond
      new-task (when (= "escape" key) [[:new-task/cancel]])
      (= "escape" key) (cond
                         remove-confirmation [[:state/assoc :remove-confirmation nil]]
                         move-task [[:move-task/cancel]]
                         :else [[:tree/leave]])
      (and (:task-id remove-confirmation) (= "enter" key)) [[:task/remove]]
      move-task (case key
                  "b" [[:move-task/place :before]]
                  "a" [[:move-task/place :after]]
                  "i" [[:move-task/place :parent]]
                  (when (contains? move-actions (ffirst actions)) actions))
      :else actions)))

(defn- press-key
  "The cursor can have moved since the draw, by an earlier key. But when the project or
  the task that was drawn is gone, the key does nothing, except Esc."
  [{:keys [new-task] :as state} {:keys [project id]} key held]
  (when-let [actions (key-actions state key)]
    (let [gone (or (not= project (m/project-id state)) (and (some? id) (nil? (m/row state id))))
          own (or new-task (= "escape" key))]
      ;; A selected text in the details can have the keyboard.
      (into [[:event/stop] [:keyboard/take]]
            (cond
              (and held (not (contains? repeats (ffirst actions)))) []
              own actions
              gone []
              :else (map (fn [action] [:tree/on-task action]) actions))))))

(def registry
  (merge browser/actions
         foot/registry
         {:tree/scroll-to-cursor show-cursor
          :tree/reveal-task reveal
          :tree/on-task on-task
          :tree/click click-drawn
          :tree/loaded after-load
          :tree/sync sync-tree
          :tree/key press-key
          :tree/leave leave
          :command/run run-command
          ;; A line of `ot tui` is about 24 px here.
          :task-details/scroll (fn [_ lines] [[:details/scroll (* 24 lines)]])
          :task/archive archive
          :task/edit edit-task
          :task/plan edit-plan
          :issues/open-linked open-issues
          :link/open open-link
          :tree/select-text (fn [_ selection] [[:state/merge {:text-selected (some? selection)}]])
          :board/toggle show-board}))
