(ns cormacc.org-tasks.board
  "The current card of the board. While the board shows, its cards are the `:tasks` and
  the `:visible-tasks` of the state, so the cursor and the actions of
  `org-tasks.browser` and `cormacc.org-tasks.tree` are those of the current card. Its
  place is that of the columns as the board draws them, with the changes that `ot` has not
  confirmed yet."
  (:require [cormacc.org-tasks.model :as m]
            [org-tasks.browser :as browser]))

(defn- cards [columns]
  (m/rows (mapcat :cards columns)))

(defn open-cards
  "STATE with the cards of its board on first sight of the project."
  [{:keys [model] :as state}]
  (let [columns (m/columns state)]
    (assoc (browser/open-tasks state (cards columns) (:selectedId model)) :columns columns)))

(defn with-cards
  "STATE with the cards of its board as they are now. The current one is the first that is
  there of: the card TARGET, the top-level task of the cursor, the cards near it when the
  board was last drawn, and the first card."
  [{:keys [model tasks] drawn :columns :as state} target]
  (let [columns (m/columns state)
        rows (cards columns)
        id (browser/cursor-id state)
        above (conj (browser/ancestor-ids tasks id) id)
        top (:id (first (filter #(and (nil? (:parentId %)) (contains? above (:id %))) tasks)))
        near (map :key (browser/cards-near drawn id))
        current (first (filter #(m/row {:tasks rows} %) (concat [target top] near (map :id rows))))]
    (assoc (browser/reload-tasks state rows (:selectedId model) current)
           :columns columns
           :show-cursor (when (not= current id) true))))

(defn- follow
  "After a command of any copy, before `ot` confirms it: an archived card is gone at once."
  [{:keys [mode model columns lost] :as state}]
  (when (and (= "board" mode) (:memory model) (not= columns (m/columns state)))
    (let [{:keys [show-cursor] :as after} (with-cards state nil)]
      [[:state/merge (with-meta
                       (merge (select-keys after [:columns :tasks :visible-tasks :cursor])
                              (when show-cursor {:show-cursor true :lost (inc lost)}))
                       {:nexus/skip-interpolation true})]])))

(defn- to-card [find-card]
  (fn [{:keys [visible-tasks] :as state} delta]
    (when-let [card (find-card (m/columns state) (browser/cursor-id state) delta)]
      [[:state/merge {:cursor (browser/task-index-by-id visible-tasks (:key card))}]
       [:tree/scroll-to-cursor]])))

(defn- move-card [state delta]
  (let [id (browser/cursor-id state)]
    (when-let [status (browser/status-beside (m/columns state) id delta)]
      (conj (browser/command :status {:id id :new-status status} nil)
            [:tree/scroll-to-cursor]))))

(defn- show-card [state always]
  (when-let [[column card] (browser/card-position (m/columns state) (browser/cursor-id state))]
    [[:card/show column card (true? always)]]))

(def registry
  {:board/follow follow
   :board/card (to-card browser/card-beside)
   :board/column (to-card browser/card-across)
   :board/move-card move-card
   :board/show-card show-card})
