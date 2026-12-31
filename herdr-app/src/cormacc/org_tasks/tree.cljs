(ns cormacc.org-tasks.tree
  "The actions of the task list, in addition to those of its foot row and to those of
  `org-tasks.browser`, which it has in common with `ot tui`. The state has the keys that
  `org-tasks.browser` names. They work on the board too, whose cards are the list while it
  shows; `cormacc.org-tasks.board` has what differs there."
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

(defn- sync-editor
  "The end of an editor's terminal gives the keyboard back to the list, if it shows.
  `focused()` names the terminal only while it has the keyboard, which a palette takes."
  [{:keys [editor host]}]
  (when editor
    (let [runs (contains? (:terminals host) (:terminal editor))]
      (cond
        runs (when-not (:seen editor) [[:state/merge {:editor (assoc editor :seen true)}]])
        (:seen editor) [[:state/merge {:editor nil :text-selected false}]
                        [:tree/when-shown [:state/merge {:wants-keyboard true}]]
                        [:project/when-awake [:project/load]]]))))

(defn- sync-tree
  "Follow what the last actions changed: the list or the board scrolls, the details of
  another task start at their top, and the keyboard goes to an open prompt, or to the list
  or the board when the user asked for that."
  [{:keys [mode details-id new-task prompting wants-keyboard text-selected
           show-cursor show-details cursor tree-project] :as state}]
  (when (not= "compact" mode)
    (let [id (browser/cursor-id state)
          details (cond
                    ;; The details stay as they are until the list shows again.
                    (= "board" mode) details-id
                    ;; Two projects can have tasks with the same ids.
                    (some? id) (m/write-key tree-project id))
          another (not= details details-id)
          open (some? new-task)]
      (filterv some?
               [[:state/merge (merge {:details-id details :prompting open :wants-keyboard false
                                      :show-cursor nil :show-details false}
                                     (when another {:details-scroll 0 :text-selected false}))]
                (when (and (some? show-cursor) (some? id))
                  (if (= "board" mode) [:board/show-card show-cursor] [:rows/show cursor show-cursor]))
                (when (or show-details another) [:details/show])
                ;; A prompt that has just closed had the keyboard.
                (when (and wants-keyboard (not prompting)) [:key/forget])
                (cond
                  (and open (not prompting)) [:prompt/open (:input new-task)]
                  (and open wants-keyboard) [:prompt/focus]
                  (and wants-keyboard (not text-selected)) [:keyboard/take])]))))

;; Commands of `ot`

(defn- edit [{:keys [machine dir model]} args]
  [:edit/open (into (vec args) ["--root" (:root model)]) dir machine])

(defn- run-command
  "`:command/run` of `org-tasks.browser`. Without an id it is for the cursor's task,
  but a new task is no change of a row."
  [state cmd {:keys [id] :as opts} _message]
  (let [create (= "create" cmd)
        id (or id (browser/cursor-id state))
        why (m/refusal state (if create (:relative-to opts) id))]
    (cond
      why [(toast "info" why)]
      ;; It would clear what the other one selects.
      ;; known-limit: `ot` clears any selection, also one that another program makes at
      ;; this moment; use a conditional clear if `ot` gets one.
      (and (:clear opts) (some #(= "select" (:cmd %)) (m/unsettled state))) nil
      :else
      [[:card/write {:id (if create "" id) :project (m/project-id state)}
        (m/command-text cmd (if create (:summary opts) (:summary (m/row state id))))
        (m/command-args cmd opts)
        ;; A step that waits is a key pressed again, and a new title was typed.
        (merge {:queues (contains? #{"create" "status" "priority"} cmd)}
               ;; The board draws the card there at once.
               (when-let [status (:new-status opts)] {:status status}))
        (when (= "record-create" cmd) [[:tree/when-shown (edit state ["edit" id "--plan"])]])]])))

(defn- when-shown
  "ACTIONS that follow a command or an editor, unless the user has closed the list and the
  board by now."
  [{:keys [mode] :as state} & actions]
  (when (and (not= "compact" mode) (m/shown? state)) actions))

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

(defn- other-view [{:keys [popover mode]}]
  [[(if popover :popover/dock :view/open) (if (= "board" mode) "tree" "board")]])

(defn- leave [{:keys [popover]}]
  [(if popover [:popover/close] [:view/collapse])])

;; Keys and clicks

(def ^:private kinds
  "`:view` changes nothing, so it needs no task that `ot` can name. `:beside` does not
  change the task at the cursor, or waits for its unfinished command. `:repeats` works
  with a held key, and `:moving` while the place of a move is chosen."
  {:tree/move-cursor #{:view :repeats :moving}
   :task-details/scroll #{:view :repeats :moving}
   :tree/toggle-expansion #{:view :moving}
   :board/card #{:view :repeats} :board/column #{:view :repeats}
   :task/open-issues #{:view} :link/open #{:view} :board/toggle #{:view}
   :new-task/start #{:beside} :move-task/place #{:beside} :task/remove #{:beside}
   :task/cycle-status #{:beside} :task/cycle-priority #{:beside} :board/move-card #{:beside}})

(def ^:private list-only
  "Their question or answer needs what only the list shows."
  #{:move-task/start :task/remove :task/open-issues})

(defn- kind? [kind [action-name]]
  (contains? (get kinds action-name #{}) kind))

(defn- on-task
  "Do ACTION on the task at the cursor, if a command can run on it."
  [state action]
  (let [id (browser/cursor-id state) why (m/refusal state id)]
    (cond
      (kind? :view action) [action]
      why [(toast "info" why)]
      (and (some? id) (not (kind? :beside action)) (m/write-of state id)) nil
      :else [action])))

;; A read can bring other data before the next draw, so the view gives each event what
;; it was drawn with: the `:project`; for a click the `:id` of its task, if it has one; and
;; the `:selected` task, which decides what `:task/select` does.

(defn- on-tasks [{:keys [selected-id]} {:keys [selected]} actions]
  (for [action actions
        :when (or (not= :task/select (first action)) (= selected selected-id))]
    [:tree/on-task action]))

(defn- click-drawn
  "Do ACTIONS for a click, with the cursor on its task."
  [{:keys [visible-tasks] :as state} {:keys [project id] :as drawn} & actions]
  (when (= project (m/project-id state))
    (if (nil? id)
      actions
      (when-some [index (browser/task-index-by-id visible-tasks id)]
        (into [[:state/merge {:cursor index :away nil}]] (on-tasks state drawn actions))))))

(defn- key-actions [{:keys [mode new-task move-task remove-confirmation] :as state} key asks]
  (let [actions (when-not (m/message state)
                  (if (= "board" mode)
                    (filterv #(not (contains? list-only (first %))) (browser/board-actions-for-key #(= key %)))
                    (browser/actions-for-key #(= key %))))]
    (cond
      new-task (when (= "escape" key) [[:new-task/cancel]])
      (= "escape" key) (cond
                         remove-confirmation [[:state/assoc :remove-confirmation nil]]
                         move-task [[:move-task/cancel]]
                         :else [[:tree/leave]])
      (or (and asks (= "enter" key))
          (and remove-confirmation (= :task/remove (ffirst actions)))) (or (foot/confirm state asks) [])
      move-task (case key
                  "b" [[:move-task/place :before]]
                  "a" [[:move-task/place :after]]
                  "i" [[:move-task/place :parent]]
                  (when (some #(kind? :moving %) actions) actions))
      :else actions)))

(def ^:private surprise
  "How long, in ms, the keys do nothing after something other than the user has given the
  cursor another task: the user pressed them for the task before." 500)

(defn- press-key
  "The project can have changed since the draw. A move, a scroll and Esc need no certain
  task. No key acts under an open editor: a palette that closes over it gives the keyboard
  to the list."
  [{:keys [new-task surprised-at editor host] :as state} {:keys [project asks] :as drawn} key held]
  (when-let [actions (when-not (and editor (contains? (:terminals host) (:terminal editor)))
                       (key-actions state key asks))]
    ;; A selected text in the details can have the keyboard.
    (into [[:event/stop] [:keyboard/take]]
          (let [moves (some #(kind? :repeats %) actions)
                ;; The clock can go back.
                surprised (< -1 (- (:now host) surprised-at) surprise)]
            (cond
              (and held (not moves)) []
              (or new-task (= "escape" key)) actions
              (or (not= project (m/project-id state)) (and surprised (not moves))) []
              :else (on-tasks state drawn actions))))))

(def registry
  (merge browser/actions
         foot/registry
         {:tree/scroll-to-cursor show-cursor
          :tree/reveal-task reveal
          :tree/on-task on-task
          :tree/click click-drawn
          :editor/sync sync-editor
          :tree/sync sync-tree
          :tree/key press-key
          :tree/leave leave
          :tree/when-shown when-shown
          :command/run run-command
          ;; A line of `ot tui` is about 24 px here.
          :task-details/scroll (fn [_ lines] [[:details/scroll (* 24 lines)]])
          :task/archive archive
          :task/edit edit-task
          :task/plan edit-plan
          :issues/open-linked open-issues
          :link/open open-link
          :tree/select-text (fn [_ selection] [[:state/merge {:text-selected (some? selection)}]])
          :board/toggle other-view}))
