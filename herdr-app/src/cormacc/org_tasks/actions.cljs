(ns cormacc.org-tasks.actions
  "Pure Nexus actions: each takes the state and returns more actions. Under
  `:host` the state has what the app says at the moment of the dispatch.
  `cormacc.org-tasks.effects` and `herdr.clj.core` perform the rest."
  (:require [cormacc.org-tasks.board :as board]
            [cormacc.org-tasks.foot :as foot]
            [cormacc.org-tasks.model :as m]
            [cormacc.org-tasks.writes :as writes]
            [herdr.clj.core :as core]
            [org-tasks.browser :as browser]))

;; The `ot` command of each mode has the mode's name.
(defn- load-args [mode] [mode "--format" "json"])
(def pad-y "Padding above and below the compact rows, px at zoom 1." 6)
(def pull "How far a drag of the compact widget's border goes, px, before it expands." 48)

(defn- actions [& xs] (filterv some? xs))
(defn- toast [level body] [:host/notify (m/toast level body)])

(defn- focused-project [{:keys [host]}]
  (m/project (:focus host) (:panes host) (:spaces host)))

;; Project

(defn when-awake
  "ACTIONS if this copy may read the tasks, else a note for `catch-up`; a run in
  flight can be older than what this copy misses. The app keeps a hidden copy running
  but gives it no pointer event, so a drag ends. A copy that is not live also drops its
  watch."
  [state & then]
  (if (m/shown? state)
    then
    (actions [:state/merge {:missed true :busy nil :drag nil :hovered nil}]
             (when-not (m/live? state) [:watch/stop]))))

(defn note-hide
  "By the button, because the app draws no hidden widget: one that shows again within a
  second has seen nothing of it."
  [{:keys [hides] :as state}]
  (when-not (m/live? state) [[:shared/merge {:hides (inc hides)}]]))

(defn catch-up [{:keys [missed] :as state}]
  (when (and missed (m/shown? state))
    [[:state/merge {:missed false}] [:project/follow] [:project/load-idle]]))

(defn load-project
  "A run in flight cannot install after this: it can be older than what asks for the
  load."
  [{:keys [dir machine pin request mode ended]}]
  (when dir
    (let [request (inc request)]
      [[:state/merge {:request request :busy request}]
       [:ot/load {:args (load-args mode) :dir dir :machine machine :pin pin
                  :request request :as-of ended}]])))

(defn load-idle [{:keys [busy]}]
  (when (nil? busy) [[:project/load]]))

(defn refresh-local
  "A fallback for edits that a watch misses, such as a replaced folder."
  [{:keys [machine]}]
  (when-not machine [[:project/load]]))

(defn poll-remote
  "A watch sees only this computer. A run still in flight skips the poll, so a slow
  link never stacks runs up to the 30 s limit of `exec`."
  [{:keys [machine]}]
  (when machine [[:project/load-idle]]))

(defn- list-state
  "The list, or the cards of the board, for what was just read. The first one of a project
  opens at the selected task."
  [{:keys [mode tree-project reveal cursor surprised-at opens show-cursor host] :as state} {:keys [model] :as read}]
  (let [after (merge state read)]
    (cond
      (= "compact" mode) nil
      ;; A read that failed keeps the list and its question for the next one.
      (nil? model) (foot/kept state after)
      (not (:memory model))
      (let [none {:tree-project nil :tasks [] :visible-tasks [] :cursor 0}]
        (merge none (foot/kept state (merge after none))))
      :else
      (let [project (m/project-id after)
            id (browser/cursor-id state)
            ;; Without a cursor, there is nothing to stay on.
            same (and (= project tree-project) (some? id))
            revealed (when (= project (:project reveal)) (:id reveal))
            before (merge after (when-not same {:visible-tasks [] :expanded #{} :cursor 0 :away nil}))
            board (= "board" mode)
            rows (if board (board/rows after) (m/rows (:rows model)))
            target (first (filter #(m/row {:tasks rows} %)
                                  [revealed
                                   (when-not same (get model (if board :selectedCard :selectedId)))]))
            opened (if board
                     (board/with-cards before target)
                     (browser/reload-tasks before rows (:selectedId model) target))
            now-id (browser/cursor-id opened)
            other (or (not= project tree-project) (not= id now-id))
            list (merge (select-keys opened [:tasks :selected-id :visible-tasks :expanded :cursor :columns :away])
                        {:tree-project project :reveal nil :opens false
                         :surprised-at (if (and other (not opens) (not= now-id revealed)) (:now host) surprised-at)
                         :show-cursor (cond
                                        (or opens target (not same) (and board other)) true
                                        (some? show-cursor) show-cursor
                                        :else cursor)})]
        (merge list (foot/kept state (merge after list)))))))

(defn loaded [{:keys [machine watched busy drag] :as state} {:keys [request pin result as-of]}]
  ;; A later run, a focus change or a write supersedes this result.
  (when (= request busy)
    (let [{:keys [model reason]} (m/parse result pin)
          read {:model model :reason reason :as-of as-of}
          ;; `ot` resolves the project root upwards from the pane's folder.
          root (or (:root pin) (:root model))
          live (m/live? state)]
      (actions
       ;; Nexus looks for placeholders in all other data.
       [:state/merge (with-meta
                       (merge read
                              {:busy nil
                               ;; The same pane folder can resolve to another root,
                               ;; whose cards can have the same ids.
                               :drag (when (= (:project drag) (m/project-id (assoc state :model model))) drag)}
                              (list-state state read)
                              (when-not live {:missed true}))
                       {:nexus/skip-interpolation true})]
       (when (and live (not machine) root (not= root watched))
         [:watch/start root])))))

(defn follow
  "Read the focus again, only while it owns the project's identity."
  [{:keys [pin host editor] :as state}]
  (when-not (or pin (foot/asks? state)
                ;; The folder of an editor's terminal is that of the file, and its dialog
                ;; is not a place to work.
                (and editor (= (:terminal editor) (:terminal (:focus host)))))
    (let [p (focused-project state)
          {:keys [switch? memo]} (m/settle state p (m/focus-source (:focus host)))]
      (actions [:state/merge memo]
               (when switch? [:project/switch p])))))

(defn switch [_ {:keys [dir machine reason]}]
  (actions
   [:state/merge {:busy nil
                  :dir (or dir nil) :machine (or machine nil) :reason (or reason nil) :model nil
                  :drag nil :hovered nil}]
   [:project/reload]))

(defn toggle-pin
  "A pin keeps the project, and so the model and what the foot row asks. The next
  `follow` after an unpin sees another terminal, and does not wait for it to hold."
  [{:keys [pin reason model machine host] :as state}]
  (if (and (not pin) (or reason (not (:memory model)) (not (:root model))))
    [(toast "info" "Cannot pin without resolved task memory")]
    (let [root (:root (or pin model))
          stays (or (not pin) (foot/asks? state))]
      ;; Focus can move while pinned, so no earlier candidate is relevant.
      [[:state/merge {:pin (when-not pin {:root root :machine machine}) :dir root :candidate nil
                      :source (when-not stays (m/focus-source (:focus host)))}]
       (if stays [:project/reload] [:project/switch (focused-project state)])])))

(defn reload-project "Without what an earlier watch or run of it brings." [_]
  [[:watch/stop] [:project/load]])

(defn start-watch [_ root]
  [[:watch/stop] [:state/merge {:watched root}] [:watch/run root]])

(defn stop-watch
  "The app has at most 64 folder watches for all mods."
  [_]
  [[:watch/cancel] [:state/merge {:watched nil}]])

(defn watch-changed
  "Without a model, after a failed run, any change reloads, so a fix shows at once."
  [{:keys [model watched]} changed]
  (when (or (nil? model) (m/touches? changed watched (:files model)))
    [[:project/load]]))

;; Popover

(defn- open-popover [{:keys [host]} root machine]
  [[:popover/open {:root root :machine machine :block (:block host) :ot (:ot host)}]])

(defn toggle-popover
  "Open the list of this project in a popover, or close the open one. The app sends the
  command to the widget and to the popover, so the popover leaves it to a widget that
  shows."
  [{:keys [popover host pin machine model] :as state}]
  (cond
    popover (when-not (core/node-shown? (:layout host) (:block host)) [[:popover/close]])
    (:popover host) [[:popover/close]]
    (m/message state) [(toast "info" (m/message state))]
    :else (open-popover state (:root (or pin model)) machine)))

(defn toggle-hidden-popover
  "The same for a hidden widget, by the button, on the project of the widget's pin, else
  on that of the focused terminal. Each command supersedes the search of the one before."
  [{:keys [host finding widget-pin] :as state}]
  (let [finding (inc finding)
        {:keys [dir machine reason]} (if widget-pin
                                       {:dir (:root widget-pin) :machine (:machine widget-pin)}
                                       (focused-project state))]
    (actions
     [:state/merge {:finding finding}]
     (cond
       (m/live? state) nil
       (:popover host) [:popover/close]
       reason (toast "info" reason)
       :else [:ot/find {:finding finding :args (load-args "compact") :dir dir :machine machine :pin widget-pin}]))))

(defn found [{:keys [host] :as state} {:keys [finding dir machine pin result]}]
  (let [{:keys [model] :as read} (m/parse result pin)
        message (m/message (merge read {:dir dir :machine machine}))]
    ;; The widget can show by now, or another command have opened the popover.
    (when-not (or (not= finding (:finding state)) (m/live? state) (:popover host))
      (if message
        [(toast "info" message)]
        (open-popover state (:root model) machine)))))

(defn dock
  "Show VIEW in the widget instead of the popover, with the cursor of the popover."
  [state view]
  (let [id (browser/cursor-id state)]
    [[:shared/merge {:docked {:project (m/project-id state)
                              :id (if (= "board" view) (m/top-id state id) id)}}]
     [:popover/close]
     [:view/open view]]))

(defn focus-widget
  "The widget takes the keyboard, and the cursor of a popover that `dock` closed."
  [{:keys [docked tree-project] :as state}]
  (let [{:keys [project id]} docked]
    (into [[:shared/merge {:docked nil}] [:state/merge {:wants-keyboard true :away nil}]]
          (cond
            (nil? id) nil
            (and (= project tree-project) (m/row state id)) [[:tree/reveal-task id]]
            :else [[:state/merge {:reveal docked}] [:project/load-idle]]))))

;; Block size and mode

(defn- resize [{:keys [host]} size]
  [:host/run "layout.resize" (merge {:id (:block host)} size)])

(defn- expanded? [{:keys [host]}]
  (m/expanded? (:layout host) (:block host)))

(defn- mode [{:keys [popover host] :as state}]
  (cond popover "tree" (expanded? state) (:view host) :else "compact"))

(defn open-view
  "Show VIEW in the widget, or its last view, from any copy of the mod. The widget
  itself must take the keyboard, so it gets a command."
  [{:keys [host] :as state} view]
  (let [view (or view (:view host))]
    (actions
     [:host/keep-view view]
     (when (false? (core/node-shown? (:layout host) (:block host)))
       [:host/run "layout.show" {:id (:block host)}])
     (when-not (expanded? state) [:share/apply])
     [:host/run "org-tasks.focus"])))

(defn collapse
  "The compact rows then fit the block to their height."
  [{:keys [px] :as state}]
  [(resize state {:px (or px 64)})])

(defn toggle-view [{:keys [popover] :as state} view]
  (cond
    ;; The widget gets the command too, and shows the view.
    popover [[:popover/close]]
    (= view (mode state)) [[:view/collapse]]
    :else [[:view/open view]]))

(defn open-hidden
  "Show a hidden widget with VIEW. The button does this, because the app sends no
  command to a hidden copy; a shown widget gets the same command itself."
  [state view]
  (when-not (m/live? state) [[:view/open view]]))

(defn apply-share [{:keys [host] :as state}]
  (let [share (m/saved-share (:shares host) (:shape host))]
    [[:state/merge {:share share}]
     (resize state {:weight (m/share-weight (:layout host) share)})]))

(defn keep-share
  "Keep a dragged height for this window shape, and give the board the height of the
  new shape when the window turns. `:share` is an applied share that the layout does
  not have yet: until it lands, another one is only an old one."
  [{:keys [host] :as state}]
  (let [{:keys [layout block shares shape]} host]
    (if-not (m/expanded? layout block)
      [[:state/merge {:shape shape :share nil}]]
      (let [share (m/height-share layout block)
            saved (m/saved-share shares shape)
            turned (not= shape (:shape state))
            waiting (if turned saved (:share state))
            landed (and waiting (m/same-share? share waiting))]
        (actions
         [:state/merge {:shape shape :share (when-not landed waiting)}]
         (cond
           (and turned (not landed)) [:share/apply]
           (and (not waiting) (not (m/same-share? share saved))) [:host/share shape share]))))))

(defn adopt-size
  "Follow the size that the layout has for the block, which a click, a key, a drag of
  the border or a restart sets."
  [{:keys [px settled host visible-tasks] :as state}]
  (let [{:keys [layout block]} host
        now (mode state)
        layout-px (-> (core/find-node layout block) :size :px)]
    (cond
      (not= now (:mode state))
      ;; Each mode has its own `ot` command, so the model of the other one goes.
      [[:state/merge (merge (foot/kept state (assoc state :mode now))
                            {:mode now :settled false :drag nil :hovered nil
                             :busy nil :model nil :missed true :text-selected false
                             :opens true :away nil}
                            ;; The board has only top-level tasks.
                            (when (= "board" now)
                              {:cursor (or (browser/task-index-by-id
                                            visible-tasks (m/top-id state (browser/cursor-id state)))
                                           0)}))]]

      (or (not= "compact" now) (nil? px) (nil? layout-px)) nil
      ;; Until the layout has the last fit, another size is only an old one.
      (= px layout-px) (when-not settled [[:state/merge {:settled true}]])
      settled [[:state/merge {:settled false}]
               (if (> layout-px (+ px pull)) [:share/apply] (resize state {:px px}))])))

(defn sync-layout [{:keys [popover pin widget-pin]}]
  (into (cond
          popover []
          ;; The button needs it while the widget is hidden.
          (not= pin widget-pin) [[:shared/merge {:widget-pin pin}] [:share/keep] [:size/adopt]]
          :else [[:share/keep] [:size/adopt]])
        [[:writes/hear] [:project/catch-up] [:editor/sync] [:foot/sync] [:board/follow]
         [:tree/sync] [:writes/run]]))

(defn fit-rows [{:keys [host] :as state} height]
  (let [px (m/fit-height height pad-y (:zoom host))]
    (when (not= px (:px state))
      (actions
       [:state/merge {:px px :settled false}]
       ;; The first draw of a widget has the rows, also when a command opens it expanded.
       (when-not (expanded? state) (resize state {:px px}))))))

;; Board

(defn board-size [{:keys [host]} {:keys [width height]}]
  (let [zoom (:zoom host)]
    [[:state/merge {:size {:width (/ width zoom) :height (/ height zoom)}}]]))

(defn hover-card [{:keys [hovered]} id over]
  (cond
    over [[:state/merge {:hovered id}]]
    (= id hovered) [[:state/merge {:hovered nil}]]))

;; An event names its card as `{:id :summary :project}`, with no other data of the
;; card, in which Nexus would look for placeholders.

(defn press-card [state card {:keys [position]}]
  [[:state/merge (merge {:dragged false}
                        (when (writes/free? state card) {:drag (assoc card :from position :at nil :over nil)}))]])

(defn click-card
  "Make the card of a click the current one. The app sends a click also at the end of a
  drag that ends on the card, before or after the release."
  [{:keys [drag dragged]} drawn]
  (when-not (or dragged (:at drag))
    [[:tree/click drawn] [:tree/scroll-to-cursor]]))

(defn- target
  "The dragged card as the board draws it, `{:status :card}`, with what is under the
  pointer as `:to`. The pointer's positions are window px."
  [{:keys [drag host] :as state} {:keys [local bounds scrolled]}]
  (let [zoom (:zoom host)
        columns (m/columns state)
        found (m/find-card columns (:id drag))]
    (assoc found :to
           (m/drop-target {:x (/ (:x local) zoom) :y (/ (:y local) zoom)}
                          {:width (/ (:width bounds) zoom) :height (/ (:height bounds) zoom)}
                          {:columns columns :scrolled scrolled :archivable (-> found :card :archivable)}))))

(defn move-drag [{:keys [drag host] :as state} {:keys [position local button] :as pointer}]
  (let [zoom (:zoom host) from (:from drag)]
    (cond
      (nil? drag) nil
      ;; The release happened outside the window.
      (not= "left" button) [[:state/merge {:drag nil}]]
      (or (:at drag)
          (>= (js/Math.hypot (- (:x position) (:x from)) (- (:y position) (:y from))) (* m/drag-start zoom)))
      [[:state/merge {:drag (merge drag {:at {:x (/ (:x local) zoom) :y (/ (:y local) zoom)}
                                         :over (:to (target state pointer))})}]])))

(defn drop-card [{:keys [drag] :as state} pointer]
  (when drag
    ;; The card as it is at the release: a reload can land during the drag.
    (let [{:keys [status card to]} (when (:at drag) (target state pointer))
          card (when card {:id (:id card) :summary (:summary card) :project (:project drag)})]
      (actions
       ;; The press took the keyboard, and a release outside the board has no click.
       [:state/merge {:drag nil :dragged (some? (:at drag)) :wants-keyboard true}]
       (cond
         (or (nil? card) (nil? to)) nil
         (= to m/archive) [:card/archive card]
         (not= to status) [:card/write card (str "move \"" (:summary card) "\" to " to)
                           ["status" (:id card) to] {:status to :queues true}])))))

(defn select-card [_ {:keys [id summary] :as card}]
  [[:card/write card (str "select \"" summary "\"") ["select" id] {}]])

(defn archive-card [_ {:keys [id summary] :as card}]
  [[:card/write card (str "archive \"" summary "\"") ["archive" id] {:archive true}]])

(def registry
  {:project/when-awake when-awake
   :project/catch-up catch-up
   :project/note-hide note-hide
   :project/load load-project
   :project/reload reload-project
   :project/load-idle load-idle
   :project/refresh-local refresh-local
   :project/poll-remote poll-remote
   :project/loaded loaded
   :project/follow follow
   :project/switch switch
   :project/toggle-pin toggle-pin
   :watch/start start-watch
   :watch/stop stop-watch
   :watch/changed watch-changed
   :popover/toggle toggle-popover
   :popover/toggle-hidden toggle-hidden-popover
   :popover/found found
   :popover/dock dock
   :view/focus focus-widget
   :view/open open-view
   :view/collapse collapse
   :view/toggle toggle-view
   :view/open-hidden open-hidden
   :layout/sync sync-layout
   :share/apply apply-share
   :share/keep keep-share
   :size/adopt adopt-size
   :rows/fit fit-rows
   :board/size board-size
   :board/move move-drag
   :board/release drop-card
   :card/hover hover-card
   :card/press press-card
   :card/click click-card
   :card/select select-card
   :card/archive archive-card})
