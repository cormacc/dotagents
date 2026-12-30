(ns cormacc.org-tasks.actions
  "Pure Nexus actions: each takes the state and returns more actions. Under
  `:host` the state has what the app says at the moment of the dispatch.
  `cormacc.org-tasks.effects` and `herdr.clj.core` perform the rest."
  (:require [cormacc.org-tasks.model :as m]
            [herdr.clj.core :as core]
            [org-tasks.browser :as browser]))

;; The `ot` command of each mode has the mode's name.
(defn- load-args [mode] [mode "--format" "json"])
(def pad-y "Padding above and below the compact rows, px at zoom 1." 6)
(def pull "How far a drag of the compact widget's border goes, px, before it expands." 48)

(defn- actions [& xs] (filterv some? xs))
(defn- toast [level body] [:host/notify {:title "Org tasks" :body body :level level}])

(defn- live?
  "False while the widget's block is hidden, although the window shows. The app sends
  no command to a hidden copy, so it runs nothing. The popover is in no layout."
  [{:keys [popover host]}]
  (or popover (not (false? (core/node-shown? (:layout host) (:block host))))))

(defn- shown? [state]
  (and (live? state) (-> state :host :visible)))

(defn- focused-project [{:keys [host]}]
  (m/project (:focus host) (:panes host) (:spaces host)))

;; Project

(defn when-awake
  "ACTIONS if this copy may read the tasks, else a note for `catch-up`; a run in
  flight can be older than what this copy misses. The app keeps a hidden copy running
  but gives it no pointer event, so a drag ends, and a copy that is not live also
  drops its watch."
  [state & then]
  (if (shown? state)
    then
    (actions [:state/merge {:missed true :busy nil :drag nil :hovered nil}]
             (when-not (live? state) [:watch/stop]))))

(defn catch-up [{:keys [missed] :as state}]
  (when (and missed (shown? state))
    [[:state/merge {:missed false}] [:project/follow] [:project/load-idle]]))

(defn load-project
  "A run in flight cannot install after this: it can be older than what asks for the
  load."
  [{:keys [dir machine pin request mode]}]
  (when dir
    (let [request (inc request)]
      [[:state/merge {:request request :busy request}]
       [:ot/load {:args (load-args mode) :dir dir :machine machine :pin pin
                  :request request}]])))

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
  "The list for the MODEL just read. The first one of a project opens at the
  selected task."
  [{:keys [mode tree-project remove-confirmation] :as state} model]
  (when (and (= "tree" mode) (:memory model))
    (let [project (m/project-id (assoc state :model model))
          same (= project tree-project)
          read (if same browser/reload-tasks browser/open-tasks)]
      (merge (select-keys (read state (m/rows model) (:selectedId model))
                          [:tasks :selected-id :visible-tasks :expanded :cursor])
             {:tree-project project
              :remove-confirmation (when (and same (= model (:model state))) remove-confirmation)}
             (when-not same {:new-task nil :move-task nil :reveal nil})))))

(defn loaded [{:keys [machine watched writes busy drag mode] :as state} {:keys [request pin result]}]
  ;; A later run, a focus change or a write supersedes this result.
  (when (= request busy)
    (let [{:keys [model reason]} (m/parse result pin)
          ;; `ot` resolves the project root upwards from the pane's folder.
          root (or (:root pin) (:root model))
          live (live? state)]
      (actions
       ;; Nexus looks for placeholders in all other data.
       [:state/merge (with-meta
                       (merge {:busy nil
                               :reason reason
                               :model model
                               ;; A finished write reloads, which supersedes each
                               ;; earlier run, so this model has it.
                               :writes (into {} (remove (fn [[_ w]] (zero? (:left w))) writes))
                               ;; The same pane folder can resolve to another root,
                               ;; whose cards can have the same ids.
                               :drag (when (= (:project drag) (m/project-id (assoc state :model model))) drag)}
                              (list-state state model)
                              (when-not live {:missed true}))
                       {:nexus/skip-interpolation true})]
       (when (= "tree" mode) [:tree/loaded])
       (when (and live (not machine) root (not= root watched))
         [:watch/start root])))))

(defn follow
  "Read the focus again, only while it owns the project's identity."
  [{:keys [pin host editor] :as state}]
  ;; The folder of an editor's terminal is that of the file, and its dialog is not a
  ;; place to work.
  (when-not (or pin (and editor (= (:terminal editor) (:terminal (:focus host)))))
    (let [p (focused-project state)
          {:keys [switch? memo]} (m/settle state p (m/focus-source (:focus host)))]
      (actions [:state/merge memo]
               (when switch? [:project/switch p])))))

(defn switch [_ {:keys [dir machine reason]}]
  (actions
   [:state/merge {:busy nil
                  :dir (or dir nil) :machine (or machine nil) :reason (or reason nil) :model nil
                  :drag nil :hovered nil
                  :new-task nil :move-task nil :remove-confirmation nil}]
   [:watch/stop]
   [:project/load]))

(defn toggle-pin [{:keys [pin reason model machine host] :as state}]
  (if (and (not pin) (or reason (not (:memory model)) (not (:root model))))
    [(toast "info" "Cannot pin without resolved task memory")]
    (let [pin (when-not pin {:root (:root model) :machine machine})]
      ;; Focus can move while pinned, so no earlier candidate is relevant.
      [[:state/merge {:pin pin :candidate nil :source (m/focus-source (:focus host))}]
       [:project/switch (if pin {:dir (:root pin) :machine (:machine pin)} (focused-project state))]])))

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

(defn toggle-popover
  "Open the list of this project in a popover, or close the open one. The app sends the
  command to the widget and to the popover, so the popover leaves it to a widget that
  shows."
  [{:keys [popover host pin machine model] :as state}]
  (cond
    popover (when-not (core/node-shown? (:layout host) (:block host)) [[:popover/close]])
    (:popover host) [[:popover/close]]
    (m/message state) [(toast "info" (m/message state))]
    :else [[:popover/open {:root (:root (or pin model)) :machine machine
                           :block (:block host) :ot (:ot host)}]]))

(defn dock
  "Show VIEW in the widget instead of the popover."
  [_ view]
  [[:popover/close] [:view/open view]])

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
     (when (= "tree" view) [:host/run "org-tasks.focus"]))))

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
  (when-not (live? state) [[:view/open view]]))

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
  [{:keys [px settled host] :as state}]
  (let [{:keys [layout block]} host
        now (mode state)
        layout-px (-> (core/find-node layout block) :size :px)]
    (cond
      (not= now (:mode state))
      ;; Each mode has its own `ot` command, so the model of the other one goes.
      [[:state/merge {:mode now :settled false :drag nil :hovered nil
                      :new-task nil :move-task nil :remove-confirmation nil
                      :busy nil :model nil :missed true}]]

      (or (not= "compact" now) (nil? px) (nil? layout-px)) nil
      ;; Until the layout has the last fit, another size is only an old one.
      (= px layout-px) (when-not settled [[:state/merge {:settled true}]])
      settled [[:state/merge {:settled false}]
               (if (> layout-px (+ px pull)) [:share/apply] (resize state {:px px}))])))

(defn sync-layout [{:keys [popover]}]
  (into (if popover [] [[:share/keep] [:size/adopt]])
        [[:project/catch-up] [:tree/sync]]))

(defn fit-rows [{:keys [host] :as state} height]
  (let [px (m/fit-height height pad-y (:zoom host))]
    (when (not= px (:px state))
      [[:state/merge {:px px :settled false}]
       (resize state {:px px})])))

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

(defn- free?
  "May an event of a card that was drawn for PROJECT still act? A reload can find
  another project before the next draw."
  [state {:keys [id project]}]
  (and (some? id) (= project (m/project-id state)) (not (m/write-of state id))))

(defn press-card [state card {:keys [position]}]
  (when (free? state card)
    [[:state/merge {:drag (assoc card :from position :at nil :over nil)}]]))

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
       [:state/merge {:drag nil}]
       (cond
         (or (nil? card) (nil? to)) nil
         (= to m/archive) [:card/archive card]
         (not= to status) [:card/write card (str "move \"" (:summary card) "\" to " to)
                           ["status" (:id card) to] {:status to}])))))

(defn select-card [_ {:keys [id summary] :as card}]
  [[:card/write card (str "select \"" summary "\"") ["select" id] {}]])

(defn archive-card [_ {:keys [id summary] :as card}]
  [[:card/write card (str "archive \"" summary "\"") ["archive" id] {:archive true}]])

(defn- next-write [queue project]
  (first (filter #(= project (:project %)) queue)))

(defn write-card
  "Queue one `ot` write for a card or a row, and draw CHANGE until a reload confirms
  it. One runs at a time for a project: two that change one file together can lose a
  change. A row takes no other write until its own has ended, but changes with
  `:queues` wait for each other. Hiding the widget does not stop what the user asked for.
  known-limit: the end of the mod's View, as at a quit, drops the writes that wait."
  [{:keys [writes queue machine model] :as state} {:keys [id project] :as card} what args change]
  (let [pending (m/write-of state id)]
    (when (or (free? state card)
              (and (= project (m/project-id state)) (:queues pending) (:queues change)))
      (let [k (m/write-key project id)
            root (:root model)
            request {:number (inc (or (:number (peek queue)) 0))
                     :key k :project project :what what :args (m/at-root args root)
                     :dir root :machine machine}]
        (actions
         [:state/merge {:writes (assoc writes k (assoc change :left (inc (or (:left pending) 0))))
                        :queue (conj queue request)}]
         (when-not (next-write queue project) [:ot/write request]))))))

(defn card-written [{:keys [writes queue]} {:keys [number key project what args result]}]
  (let [{:keys [reason model]} (m/parse result nil)
        queue (filterv #(not= number (:number %)) queue)
        request (next-write queue project)
        left (dec (:left (get writes key)))]
    (actions
     [:state/merge (cond-> {:writes (if (and reason (zero? left))
                                      (dissoc writes key)
                                      (assoc-in writes [key :left] left))
                            :queue queue}
                     ;; The cursor goes to a new task, and stays on a moved one.
                     (and (not reason) (contains? #{"create" "move"} (first args)))
                     (assoc :reveal (or (:id model) (:id (:task model)))))]
     (when request [:ot/write request])
     (when reason (toast "error" (str "Cannot " what ": " reason)))
     [:project/when-awake [:project/load]])))

(def registry
  {:project/when-awake when-awake
   :project/catch-up catch-up
   :project/load load-project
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
   :popover/dock dock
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
   :card/select select-card
   :card/archive archive-card
   :card/write write-card
   :card/written card-written})
