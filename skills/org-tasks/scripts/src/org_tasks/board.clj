(ns org-tasks.board
  "View model for the kanban board of top-level tasks.

  One source for every board renderer: `ot board`, whose JSON feeds native
  hosts, and the terminal board. Renderers own only presentation; cards,
  columns, order, progress and the blocked and archivable marks live here.

  Pure and charm-free, like `org-tasks.compact`. Input is the TUI state shape
  built by `org-tasks.tui.tasks/initial-state` from `ot list --full`."
  (:require [clojure.string :as str]
            [org-tasks.compact :as compact]
            [org-tasks.lifecycle :as lifecycle]
            [org-tasks.readiness :as readiness]
            [org-tasks.task :as task]))

(defn descendants-of
  "Every descendant in an `ot list --full` tree node, plan tasks included."
  [node]
  (rest (tree-seq (constantly true)
                  #(concat (:children %) (:importChildren %))
                  node)))

(defn- blocked? [node find-task]
  (and (not (lifecycle/closed-statuses (:status node)))
       (not (:ready (readiness/is-task-ready
                     {:property-lines (:propertyLines node)}
                     find-task)))))

(defn- card
  "What every view shows of a task: the card of `ot board`, the row of `ot tree`.
  PATH has the positions of the node and its parents, which make the key of a task
  that has no id, or one that another task has. The space is in no id."
  [{:keys [selected-id]} find-task unique-id? path {:keys [id status] :as node}]
  (let [{:keys [done total] :as counts} (compact/progress (descendants-of node))
        counted? (pos? total)]
    {:key (if (unique-id? id) id (str "at " (str/join "." path)))
     :id id
     :idPrefix (task/id-prefix id)
     :status status
     :summary (:summary node)
     :priority (:priority node)
     :tags (:tags node)
     :progress (when counted? counts)
     :progressText (when counted? (str done "/" total))
     :selected (boolean (and id (= id selected-id)))
     :local (:local node)
     :blocked (blocked? node find-task)
     :plan (boolean (:importPath node))
     ;; `ot archive` addresses a task by id.
     :archivable (and (unique-id? id)
                      (nil? (lifecycle/archive-refusal status (:local node))))}))

(defn card-of
  "`card` for the graph of `state`: a function of the path and the `:task-tree` node."
  [state]
  (let [by-id (into {} (map (juxt :id identity)) (:tasks state))
        id-counts (frequencies (map :id (:tasks state)))]
    (partial card state by-id #(and (some? %) (= 1 (id-counts %))))))

(defn- ordered
  "Column order. Open columns: priority, A first and unset last, then file
  order. Closed columns: most recently closed first; org timestamps start with
  the date, so they compare as text."
  [status nodes]
  (if (lifecycle/closed-statuses status)
    (sort-by :closed #(compare %2 %1) nodes)
    (sort-by #(or (:priority %) "Z") nodes)))

(defn model
  "Board view model. `:total` counts the cards. `:files` lists the task files
  the board reads, for change watching. Each card's metadata holds its tree
  `:node`, so that a renderer can address a task that has no id."
  [state]
  (let [{:keys [folder root memory]} (compact/project-info state)
        roots (:task-tree state)
        card (card-of state)
        paths (zipmap roots (map vector (range)))
        ;; The selected task can be a subtask, which has no card.
        selected (when-some [id (:selected-id state)]
                   (first (filter (fn [root] (some #(= id (:id %)) (cons root (descendants-of root)))) roots)))
        by-status (group-by :status roots)]
    {:title (str/join " :: " (remove nil? ["Board" folder]))
     :root root
     :folder folder
     :memory memory
     :selectedId (:selected-id state)
     :selectedCard (when selected (:key (card (paths selected) selected)))
     :total (count roots)
     :columns (vec (for [status lifecycle/status-cycle
                         :let [nodes (ordered status (get by-status status))]]
                     {:status status
                      :count (count nodes)
                      :cards (mapv #(with-meta (card (paths %) %) {:node %}) nodes)}))
     :files (vec (:watch-files state))}))

(defn- card-line [{:keys [summary idPrefix priority tags progressText blocked]}]
  (str "  " summary " [" idPrefix "]"
       (when priority (str " [#" priority "]"))
       (when (seq tags) (str " :" (str/join ":" tags) ":"))
       (when progressText (str " " progressText))
       (when blocked " blocked")))

(defn text-lines
  "Plain text board: each column heading with its count, then one line per
  card."
  [{:keys [columns]}]
  (mapcat (fn [{:keys [status count cards]}]
            (cons (str status " (" count ")") (map card-line cards)))
          columns))
