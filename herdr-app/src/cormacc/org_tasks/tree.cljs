(ns cormacc.org-tasks.tree
  "The actions of the task list, in addition to those of `org-tasks.browser`, which it
  has in common with `ot tui`. The state has the keys that `org-tasks.browser` names."
  (:require [clojure.string :as str]
            [cormacc.org-tasks.model :as m]
            [org-tasks.browser :as browser]))

(defn- toast [level body] [:host/notify {:title "Org tasks" :body body :level level}])

(defn- card [state id]
  {:id id :summary (:summary (m/row state id)) :project (m/project-id state)})

;; Cursor

;; The app scrolls in the next frame, which can come before the new rows are drawn, so
;; `:tree/sync` asks for it together with them.
(defn- show-cursor [_]
  [[:state/merge {:show-cursor true}]])

(defn- reveal [state id]
  (conj (browser/reveal-task state id) [:tree/scroll-to-cursor]))

(defn- point
  "Put the cursor on the row ID, which a click names, because a reload can have moved
  it since the draw."
  [state id]
  (when-some [index (browser/task-index-by-id (:visible-tasks state) id)]
    [[:state/assoc :cursor index :remove-confirmation nil]]))

(defn- after-load [{:keys [reveal] :as state}]
  (if (and reveal (m/row state reveal))
    [[:state/merge {:reveal nil}] [:tree/reveal-task reveal]]
    [[:tree/scroll-to-cursor]]))

(defn- sync-tree
  "Follow what the last actions changed: the lists scroll, the details of another task
  start at their top, the keyboard goes to an open prompt and then back to the list,
  and the list has it again when an editor's dialog has closed."
  [{:keys [mode details-id new-task prompting wants-keyboard editor host
           show-cursor show-details cursor] :as state}]
  (when (= "tree" mode)
    (let [id (or (browser/cursor-id state) nil)
          open (some? new-task)
          terminal (:terminal (:focus host))
          closed (and (:seen editor) (not= terminal (:terminal editor)))]
      (filterv some?
               [[:state/merge (cond-> {:details-id id :prompting open :wants-keyboard false
                                       :show-cursor false :show-details false}
                                (not= id details-id) (assoc :details-scroll 0)
                                closed (assoc :editor nil)
                                (and editor (= terminal (:terminal editor))) (assoc :editor (assoc editor :seen true)))]
                (when (and show-cursor id) [:rows/show cursor])
                (when (or show-details (not= id details-id)) [:details/show])
                (cond
                  (and open (not prompting)) [:prompt/open (:input new-task)]
                  (or wants-keyboard closed (and prompting (not open))) [:keyboard/take])
                (when closed [:project/load])]))))

;; Commands of `ot`

(defn- run-command
  "`:command/run` of `org-tasks.browser`. Without an id it is for the cursor's task,
  but a new task is no change of a row."
  [state cmd {:keys [id] :as opts} _message]
  (let [create (= "create" cmd)
        id (if create "" (or id (browser/cursor-id state)))
        {:keys [addressable summary]} (m/row state id)]
    (if (or create addressable)
      [[:card/write (assoc (card state id) :summary summary)
        (m/command-text cmd (if create (:summary opts) summary))
        (m/command-args cmd opts)
        ;; A step that waits is a key pressed again, and a new title was typed.
        {:queues (contains? #{"create" "status" "priority"} cmd)}]]
      [(toast "info" "Another task has the same id, or this one has none, so ot cannot change it")])))

(defn- preview-removal [{:keys [model machine] :as state} id]
  (when (and (:removable (m/row state id)) (not (m/write-of state id)))
    [[:ot/preview {:id id :project (m/project-id state) :dir (:root model) :machine machine
                   :args (m/at-root ["remove" id "--dry-run" "--prune-blockers"] (:root model))}]]))

(defn- previewed [{:keys [new-task move-task] :as state} {:keys [id project result]}]
  (let [{:keys [reason model]} (m/parse result nil)]
    (cond
      (or new-task move-task (not= id (browser/cursor-id state)) (not= project (m/project-id state))) nil
      reason [(toast "error" (str "Cannot remove the task: " reason))]
      :else [[:state/assoc :remove-confirmation {:task-id id :summary (:summary (m/row state id))
                                                 :impact (m/impact model)}]])))

(defn- archive [state]
  (let [{:keys [id archivable]} (browser/cursor-task state)]
    (when archivable [[:card/archive (card state id)]])))

(defn- submit-prompt [{:keys [new-task]} text]
  (when new-task
    [[:state/assoc :new-task (assoc new-task :input text)]
     [:new-task/submit]]))

;; Move

(defn- start-move [state]
  (when-let [{:keys [id summary addressable]} (browser/cursor-task state)]
    (when addressable
      [[:state/assoc :move-task {:id id :summary summary} :remove-confirmation nil]])))

(defn- cancel-move [{:keys [move-task]}]
  [[:state/assoc :move-task nil]
   [:tree/reveal-task (:id move-task)]])

(defn- place-task [{:keys [move-task] :as state} relation]
  (when-let [{:keys [id addressable]} (browser/cursor-task state)]
    (when (and addressable (not= id (:id move-task)))
      (into [[:state/assoc :move-task nil]]
            (browser/command :move {:id (:id move-task) relation id} nil)))))

;; Editor, links and views

(defn- edit [{:keys [machine dir model]} args]
  [[:edit/open (into (vec args) ["--root" (:root model)]) dir machine]])

(defn- edit-task [state]
  (let [{:keys [id addressable]} (browser/cursor-task state)]
    (when addressable (edit state ["edit" id]))))

(defn- edit-plan [state]
  (let [{:keys [id addressable plan]} (browser/cursor-task state)]
    (cond
      (not addressable) nil
      plan (edit state ["edit" id "--plan"])
      :else (browser/command :record-create {:id id} nil))))

(defn- open-link [state url]
  (cond
    (str/starts-with? url "task:")
    (let [id (subs url 5)]
      (if (m/row state id)
        [[:tree/reveal-task id]]
        [(toast "info" "That task is not in this list")]))

    (str/starts-with? url "file:") (edit state ["edit" "--file" (subs url 5)])
    :else [[:host/open-url url]]))

(defn- open-issues [state id]
  (if-let [urls (seq (keep #(when (= "Issue" (:label %)) (:url %)) (:facts (m/row state id))))]
    (mapv (fn [url] [:host/open-url url]) urls)
    [(toast "info" "No linked issue to open")]))

(defn- show-board [{:keys [popover]}]
  [[(if popover :popover/dock :view/open) "board"]])

(defn- leave [{:keys [popover]}]
  [(if popover [:popover/close] [:view/collapse])])

;; Keys

;; While the place of a move is chosen, only these keep their meaning.
(def ^:private move-actions #{:tree/move-cursor :tree/toggle-expansion :task-details/scroll})

(defn- key-actions [{:keys [new-task move-task remove-confirmation model]} key]
  (let [actions (when (:memory model) (browser/actions-for-key #(= key %)))]
    (cond
      new-task (when (= "escape" key) [[:new-task/cancel]])
      (= "escape" key) (cond
                         remove-confirmation [[:state/assoc :remove-confirmation nil]]
                         move-task [[:move-task/cancel]]
                         :else [[:tree/leave]])
      (and remove-confirmation (= "enter" key)) [[:task/remove]]
      move-task (case key
                  "b" [[:move-task/place :before]]
                  "a" [[:move-task/place :after]]
                  "i" [[:move-task/place :parent]]
                  (when (contains? move-actions (ffirst actions)) actions))
      :else actions)))

(defn- press-key [state key]
  (when-let [actions (key-actions state key)]
    ;; A selected text in the details can have the keyboard.
    (into [[:event/stop] [:keyboard/take]] actions)))

(def registry
  (merge browser/actions
         {:tree/scroll-to-cursor show-cursor
          :tree/reveal-task reveal
          :tree/point point
          :tree/loaded after-load
          :tree/sync sync-tree
          :tree/key press-key
          :tree/leave leave
          :command/run run-command
          :remove/preview preview-removal
          :remove/previewed previewed
          :prompt/submit submit-prompt
          :move-task/start start-move
          :move-task/cancel cancel-move
          :move-task/place place-task
          ;; A line of `ot tui` is about 24 px here.
          :task-details/scroll (fn [_ lines] [[:details/scroll (* 24 lines)]])
          :task/archive archive
          :task/edit edit-task
          :task/plan edit-plan
          :issues/open-linked open-issues
          :link/open open-link
          :board/toggle show-board}))
