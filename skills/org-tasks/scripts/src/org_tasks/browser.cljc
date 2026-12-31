(ns org-tasks.browser
  "What the two task browsers have in common: `ot tui`, and the task list of the
  Herdr app mod `org-tasks`, which compiles this file with Squint. It holds the
  tree, the pure Nexus actions and the keys; drawing and effects belong to each host.

  The state has:
  - `:tasks`, every task in depth-first order, with `:id`, `:parentId` and `:summary`;
  - `:expanded`, a set of ids, and `:visible-tasks`, the tasks that it leaves visible;
  - `:cursor`, an index in `:visible-tasks`, and `:selected-id`;
  - `:new-task`, the open prompt, and `:remove-confirmation`, the armed removal.

  A host gives the effect `:state/assoc`, and `:command/run`, `:remove/preview`,
  `:issues/open-linked` and `:tree/scroll-to-cursor` as actions or effects.

  In Squint a keyword is a string, and a map, a set or a keyword in a variable is
  not a function."
  (:require [clojure.string :as str]))

;; ── Tree ───────────────────────────────────────────────────────────

(defn- tasks-by-id [tasks]
  (into {} (map (juxt :id identity)) tasks))

(defn- parent [by-id {:keys [parentId]}]
  (when (some? parentId)
    (get by-id parentId)))

(defn task-index-by-id [tasks id]
  (first (keep-indexed (fn [i task] (when (= id (:id task)) i)) tasks)))

(defn ancestor-ids [tasks id]
  (let [by-id (tasks-by-id tasks)]
    (loop [acc #{} pid (:parentId (get by-id id))]
      (if pid
        (recur (conj acc pid) (:parentId (get by-id pid)))
        acc))))

(defn visible-tasks
  "The tasks whose ancestors are all expanded. The result is cached in the state,
  so read it there."
  [{:keys [tasks expanded]}]
  (let [by-id (tasks-by-id tasks)]
    (filterv (fn [task]
               (loop [above (parent by-id task)]
                 (cond
                   (nil? above) true
                   (contains? expanded (:id above)) (recur (parent by-id above))
                   :else false)))
             tasks)))

(defn- with-visible-tasks [state]
  (assoc state :visible-tasks (visible-tasks state)))

(defn cursor-task [{:keys [cursor visible-tasks]}]
  (nth visible-tasks (or cursor 0) nil))

(defn cursor-id [state]
  (:id (cursor-task state)))

(defn open-tasks
  "STATE with TASKS on first sight: the cursor on the selected task, and only its
  ancestors expanded."
  [state tasks selected-id]
  (let [state (with-visible-tasks
                (assoc state :tasks tasks :selected-id selected-id
                       :expanded (ancestor-ids tasks selected-id)))]
    (assoc state :cursor (or (task-index-by-id (:visible-tasks state) selected-id) 0))))

(defn reload-tasks
  "STATE with TASKS read again. The cursor goes to the task TARGET if there is one, else
  it stays on its task. The parents of that task expand. When it is gone, the cursor
  keeps its place in the list."
  [state tasks selected-id & [target]]
  (let [id (if (and target (task-index-by-id tasks target)) target (cursor-id state))
        read (with-visible-tasks
               (assoc state :tasks tasks :selected-id selected-id :remove-confirmation nil))
        at (fn [state] (when id (task-index-by-id (:visible-tasks state) id)))]
    (if-some [index (at read)]
      (assoc read :cursor index)
      (let [state (with-visible-tasks (update read :expanded into (ancestor-ids tasks id)))]
        (assoc state :cursor (max 0 (min (dec (count (:visible-tasks state)))
                                         (or (at state) (:cursor state) 0))))))))

;; ── Actions ────────────────────────────────────────────────────────

(defn command
  "Any durable mutation invalidates a pending destructive confirmation."
  [cmd-key cmd-opts ok-message]
  [[:state/assoc :remove-confirmation nil]
   [:command/run cmd-key cmd-opts ok-message]])

(defn- command-at-cursor [cmd-key ok-message]
  (fn [state]
    (when-let [id (cursor-id state)]
      (command cmd-key {:id id} ok-message))))

(defn- cycle-command [cmd-key ok-message]
  (fn [state delta]
    (when-let [id (cursor-id state)]
      (command cmd-key {:id id :cycle (if (neg? delta) :back :forward)} ok-message))))

(defn- move-cursor [{:keys [cursor]} delta]
  [[:state/assoc :cursor (+ (or cursor 0) delta)
    :details-scroll 0
    :remove-confirmation nil]
   [:tree/clamp-cursor]
   [:tree/scroll-to-cursor]])

(defn- clamp-cursor [{:keys [cursor visible-tasks]}]
  [[:state/assoc :cursor (max 0 (min (or cursor 0) (dec (count visible-tasks))))]])

(defn- toggle-expansion [{:keys [expanded] :as state}]
  (when-let [id (cursor-id state)]
    [[:state/assoc :expanded (if (contains? expanded id)
                               (disj expanded id)
                               (conj expanded id))
      :remove-confirmation nil]
     [:tree/refresh]]))

(defn- refresh [state]
  ;; Nexus looks for placeholders in all other data, and a task can hold any text.
  [[:state/assoc :visible-tasks (with-meta (visible-tasks state) {:nexus/skip-interpolation true})]])

(defn reveal-task
  "Expand what hides task ID, and put the cursor on it."
  [state id]
  (let [state (update state :expanded into (ancestor-ids (:tasks state) id))]
    [[:state/assoc :expanded (:expanded state)
      :cursor (or (task-index-by-id (visible-tasks state) id) (:cursor state))
      :remove-confirmation nil]
     [:tree/refresh]]))

(defn- select-task [{:keys [selected-id] :as state}]
  (when-let [id (cursor-id state)]
    (command :select (if (= id selected-id) {:clear true} {:id id}) "Selection updated.")))

(defn- remove-task
  "The first call shows what goes with the task, and the second removes it."
  [state]
  (when-let [id (cursor-id state)]
    (if (= id (get-in state [:remove-confirmation :task-id]))
      (command :remove {:id id :yes true :prune-blockers true}
               "Removed subtree and pruned inbound blockers.")
      [[:state/assoc :remove-confirmation nil]
       [:remove/preview id]])))

(defn- open-issues [state]
  (when-let [id (cursor-id state)]
    [[:state/assoc :remove-confirmation nil]
     [:issues/open-linked id]]))

(defn- start-new-task
  "The new task relates to the task that has the cursor at this moment. Without one,
  it is top-level."
  [state kind]
  [[:state/assoc :new-task {:kind kind
                            :id (cursor-id state)
                            :label (cond
                                     (nil? (cursor-id state)) "New task title"
                                     (= kind :child) "New child task"
                                     :else "New sibling task")
                            :input ""}
    :message nil
    :remove-confirmation nil]])

(defn- start-retitle [state]
  (when-let [{:keys [id summary]} (cursor-task state)]
    (when id
      [[:state/assoc :new-task {:kind :retitle :id id :label "Retitle task"
                                :original summary :input (or summary "")}
        :message nil
        :remove-confirmation nil]])))

(defn- cancel-prompt [state]
  [[:state/assoc :new-task nil
    :message (if (= :retitle (get-in state [:new-task :kind]))
               "Retitle cancelled."
               "Create cancelled.")
    :remove-confirmation nil]])

(defn create-opts
  "Build `ot create` options for a new task. Placement policy lives in `ot`:
   with a cursor task we hand it `--relative-to <id> --as sibling|child` and
   let it derive parent/after/local/source; with no cursor task we create a
   top-level task."
  [kind relative-to summary]
  (merge {:summary summary}
         (when relative-to
           {:relative-to relative-to
            :as (if (= kind :child) :child :sibling)})))

(defn- submit-prompt [state]
  (let [{:keys [kind id original input]} (:new-task state)
        summary (str/trim input)
        unchanged? (or (str/blank? summary) (= summary original))]
    (cond
      (and unchanged? (= kind :retitle)) (cancel-prompt state)
      unchanged? [[:state/assoc :new-task nil]]
      :else (into [[:state/assoc :new-task nil]]
                  (if (= kind :retitle)
                    (command :retitle {:id id :summary summary} "Task retitled.")
                    (command :create (create-opts kind id summary) "Task created."))))))

(def actions
  {:tree/move-cursor move-cursor
   :tree/clamp-cursor clamp-cursor
   :tree/toggle-expansion toggle-expansion
   :tree/refresh refresh
   :task/cycle-status (cycle-command :status "Status updated.")
   :task/cycle-priority (cycle-command :priority "Priority updated.")
   :task/select select-task
   :task/remove remove-task
   :task/publish (command-at-cursor :publish "Published.")
   :task/unpublish (command-at-cursor :unpublish "Unpublished.")
   :task/open-issues open-issues
   :new-task/start start-new-task
   :retitle-task/start start-retitle
   :new-task/cancel cancel-prompt
   :new-task/submit submit-prompt})

;; ── Keys ───────────────────────────────────────────────────────────

(def ^:private key-actions
  "The keys of the list. Each host defines the actions that are not in `actions`."
  [[["j" "down"] [[:tree/move-cursor 1]]]
   [["k" "up"] [[:tree/move-cursor -1]]]
   [["enter" " " "tab"] [[:tree/toggle-expansion]]]
   [["ctrl+d"] [[:task-details/scroll 5]]]
   [["ctrl+u"] [[:task-details/scroll -5]]]
   [["l" "right"] [[:task/cycle-status 1]]]
   [["h" "left"] [[:task/cycle-status -1]]]
   [["shift+right"] [[:task/cycle-priority 1]]]
   [["shift+left"] [[:task/cycle-priority -1]]]
   [["s"] [[:task/select]]]
   [["m"] [[:move-task/start]]]
   [["D"] [[:task/remove]]]
   [["A"] [[:task/archive]]]
   [["P"] [[:task/publish]]]
   [["U"] [[:task/unpublish]]]
   [["n"] [[:new-task/start :sibling]]]
   [["N"] [[:new-task/start :child]]]
   [["r"] [[:retitle-task/start]]]
   [["e"] [[:task/edit]]]
   [["p"] [[:task/plan]]]
   [["J"] [[:task/open-issues]]]
   [["b"] [[:board/toggle]]]])

(defn actions-for-key
  "The actions of the first key that MATCH? accepts, or nil."
  [match?]
  (some (fn [[ks actions]] (when (some match? ks) actions)) key-actions))
