(ns org-tasks.actions
  "Pure Nexus actions: each takes the state and returns more actions. Under
  `:host` the state has what the app says at the moment of the dispatch
  (`org-tasks.effects/snapshot`). `org-tasks.effects` performs the rest."
  (:require [org-tasks.model :as m]))

(def compact-args ["compact" "--format" "json"])
(def board-args ["board" "--format" "json"])
;; A pane's live folder is its foreground process's, so an agent's tool commands
;; move it for a moment. Within one terminal, switch only once a new project
;; holds for this many polls.
(def stable-polls 2)
(def pad-y "Padding above and below the compact rows, px at zoom 1." 6)
(def pull "How far a drag of the compact widget's border goes, px, before it expands." 48)

(defn- actions [& xs] (filterv some? xs))
(defn- toast [level body] [:host/notify {:title "Org tasks" :body body :level level}])

(defn- live?
  "False while this copy must run nothing although the window shows. The compact
  widget follows the project while hidden, for `select`."
  [{:keys [expanded host]}]
  (or (not expanded) (not (false? (m/node-shown? (:layout host) (:block host))))))

(defn- shown? [state]
  (and (live? state) (-> state :host :visible)))

(defn- focused-project [{:keys [host]}]
  (m/project (:focus host) (:panes host) (:spaces host)))

;; Project

(defn when-awake
  "ACTIONS if this copy may run a command, else a note for `catch-up`. The app keeps
  a hidden copy running, so a copy that is not live also drops its watch."
  [state & then]
  (if (shown? state)
    then
    (actions [:state/merge {:missed true}]
             (when-not (live? state) [:watch/stop]))))

(defn catch-up [{:keys [missed] :as state}]
  (when (and missed (shown? state))
    [[:state/merge {:missed false}] [:project/follow] [:project/load-idle]]))

(defn load-project [{:keys [dir machine pin generation request expanded]}]
  (when dir
    (let [request (inc request)]
      [[:state/merge {:request request :busy request}]
       [:ot/load {:args (if expanded board-args compact-args) :dir dir :machine machine :pin pin
                  :generation generation :request request}]])))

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

(defn loaded [{:keys [machine watched writes busy] :as state} {:keys [generation request pin result]}]
  (let [busy (when (not= busy request) busy)]
    ;; A later run, or a focus change, supersedes this result.
    (if (or (not= request (:request state)) (not= generation (:generation state)))
      [[:state/merge {:busy busy}]]
      (let [{:keys [model reason]} (m/parse result pin)
            ;; `ot` resolves the project root upwards from the pane's folder.
            root (or (:root pin) (:root model))
            live (live? state)]
        (actions
         [:state/merge (cond-> {:busy busy
                                :reason reason
                                ;; Nexus looks for placeholders in all other data.
                                :model (some-> model (with-meta {:nexus/skip-interpolation true}))
                                ;; A finished write reloads, which supersedes each
                                ;; earlier run, so this model has it.
                                :writes (into {} (remove (fn [[_ w]] (:done w)) writes))}
                         (not live) (assoc :missed true))]
         (when (and live (not machine) root (not= root watched))
           [:watch/start root generation]))))))

(defn follow
  "Read the focus again, only while it owns the project's identity."
  [{:keys [pin host] :as state}]
  (when-not pin
    (let [p (focused-project state)
          {:keys [switch? memo]} (m/settle state p stable-polls (m/focus-source (:focus host)))]
      (actions [:state/merge memo]
               (when switch? [:project/switch p])))))

(defn switch [{:keys [request generation]} {:keys [dir machine reason]}]
  (actions
   ;; A new request number also invalidates a run when the new state has no
   ;; folder and starts none.
   [:state/merge {:request (inc request) :generation (inc generation) :busy nil
                  :dir (or dir nil) :machine (or machine nil) :reason (or reason nil) :model nil
                  :drag nil :hovered nil}]
   [:watch/stop]
   [:project/load]))

(defn toggle-pin [{:keys [pin reason model machine host] :as state}]
  (if (and (not pin) (or reason (not (:memory model)) (not (:root model))))
    [(toast "info" "Cannot pin without resolved task memory")]
    (let [pin (when-not pin {:root (:root model) :machine machine})]
      ;; Focus can move while pinned, so no earlier candidate is relevant.
      [[:state/merge {:pin pin :candidate nil :seen 0 :source (m/focus-source (:focus host))}]
       [:project/switch (if pin {:dir (:root pin) :machine (:machine pin)} (focused-project state))]])))

(defn start-watch [_ root generation]
  [[:watch/stop] [:state/merge {:watched root}] [:watch/run root generation]])

(defn stop-watch
  "The app has at most 64 folder watches for all mods."
  [_]
  [[:watch/cancel] [:state/merge {:watched nil}]])

(defn watch-changed
  "Without a model, after a failed run, any change reloads, so a fix shows at once."
  [{:keys [model] :as state} changed]
  (cond
    (not (live? state)) [[:project/when-awake]]
    (or (nil? model) (m/touches? changed (:files model))) [[:project/load]]))

;; Task selection in `ot tui`

(defn select [{:keys [pin] :as state}]
  (actions
   ;; A hidden board did not follow the focus.
   (when (and (not (live? state)) (not pin)) [:project/switch (focused-project state)])
   [:select/open]))

(defn open-selection [{:keys [dir machine pin reason generation request selection-request]}]
  (cond
    (nil? dir) [(toast "info" (or reason "No project"))]
    ;; Pinned memory can disappear between refreshes, so check it again. The check
    ;; notes the display's request number but does not supersede a run in flight.
    pin (let [n (inc selection-request)]
          [[:state/merge {:selection-request n}]
           [:ot/check {:args compact-args :dir dir :machine machine :pin pin
                       :generation generation :request request :selection n}]])
    :else [[:tui/open dir machine]]))

(defn selection-checked [state {:keys [dir machine pin generation request selection result]}]
  (when (= generation (:generation state))
    (if-let [reason (:reason (m/parse result pin))]
      (actions
       ;; Newer display runs and checks own the later display state.
       (when (and (= request (:request state)) (= selection (:selection-request state)))
         [:state/merge {:model nil :reason reason}])
       (toast "info" (str "Cannot select pinned tasks: " reason)))
      [[:tui/open dir machine]])))

;; Block size and mode

(defn- resize [{:keys [host]} size]
  [:host/run "layout.resize" (merge {:id (:block host)} size)])

(defn toggle-board
  "Expand to the board or collapse to the rows. A hidden widget always expands."
  [{:keys [px host] :as state}]
  (let [{:keys [layout block]} host
        hidden (false? (m/node-shown? layout block))]
    (actions
     (when hidden [:host/run "layout.show" {:id block}])
     (cond
       (not (m/expanded? layout block)) [:share/apply]
       ;; The compact rows then fit the block to their height.
       (not hidden) (resize state {:px (or px 64)})))))

(defn apply-share [{:keys [shape host] :as state}]
  (let [share (m/saved-share (:shares host) shape)]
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
  [{:keys [expanded px settled host] :as state}]
  (let [{:keys [layout block]} host
        now (m/expanded? layout block)
        layout-px (-> (m/find-node layout block) :size :px)]
    (cond
      (not= now expanded)
      [[:state/merge {:expanded now :settled false :drag nil :hovered nil}]
       [:project/restart]]

      (or now (nil? px) (nil? layout-px)) nil
      ;; Until the layout has the last fit, another size is only an old one.
      (= px layout-px) (when-not settled [[:state/merge {:settled true}]])
      settled [[:state/merge {:settled false}]
               (if (> layout-px (+ px pull)) [:share/apply] (resize state {:px px}))])))

(defn restart
  "The `ot` command changed: drop the model of the old one, and load."
  [{:keys [request]}]
  [[:state/merge {:request (inc request) :busy nil :model nil :missed true}]])

(defn sync-layout [_]
  [[:share/keep] [:size/adopt] [:project/catch-up]])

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

(defn press-card [state {:keys [id summary]} {:keys [position]}]
  (when (and id (not (m/write-of state id)))
    [[:state/merge {:drag {:id id :summary summary :from position :at nil :over nil}}]]))

(defn- target
  "What is under a pointer, whose positions are window px."
  [{:keys [drag host] :as state} {:keys [local bounds scrolled]}]
  (let [zoom (:zoom host)]
    (m/drop-target {:x (/ (:x local) zoom) :y (/ (:y local) zoom)}
                   {:width (/ (:width bounds) zoom) :height (/ (:height bounds) zoom)}
                   {:columns (m/columns state) :scrolled scrolled
                    :archivable (-> (m/find-card state (:id drag)) :card :archivable)})))

(defn move-drag [{:keys [drag host] :as state} {:keys [position local button] :as pointer}]
  (let [zoom (:zoom host) from (:from drag)]
    (cond
      (nil? drag) nil
      ;; The release happened outside the window.
      (not= "left" button) [[:state/merge {:drag nil}]]
      (or (:at drag)
          (>= (js/Math.hypot (- (:x position) (:x from)) (- (:y position) (:y from))) (* m/drag-start zoom)))
      [[:state/merge {:drag (merge drag {:at {:x (/ (:x local) zoom) :y (/ (:y local) zoom)}
                                         :over (target state pointer)})}]])))

(defn drop-card [{:keys [drag] :as state} pointer]
  (when drag
    (let [to (when (:at drag) (target state pointer))
          ;; The card as it is at the release: a reload can land during the drag.
          {:keys [status card]} (m/find-card state (:id drag))]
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

(defn write-card
  "Run one `ot` write for a card, and draw CHANGE until a reload confirms it."
  [{:keys [writes machine model] :as state} {:keys [id]} what args change]
  (let [k (m/write-key state id)]
    (when-not (get writes k)
      [[:state/merge {:writes (assoc writes k (assoc change :done false))}]
       [:ot/write {:key k :what what :args (into args ["--format" "json"]) :dir (:root model) :machine machine}]])))

(defn card-written [{:keys [writes]} {:keys [key what result]}]
  (let [reason (:reason (m/parse result nil))]
    (actions
     [:state/merge {:writes (if reason (dissoc writes key) (assoc-in writes [key :done] true))}]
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
   :project/restart restart
   :project/toggle-pin toggle-pin
   :watch/start start-watch
   :watch/stop stop-watch
   :watch/changed watch-changed
   :select/start select
   :select/open open-selection
   :select/checked selection-checked
   :layout/sync sync-layout
   :share/apply apply-share
   :share/keep keep-share
   :size/adopt adopt-size
   :rows/fit fit-rows
   :board/toggle toggle-board
   :board/size board-size
   :board/move move-drag
   :board/release drop-card
   :card/hover hover-card
   :card/press press-card
   :card/select select-card
   :card/archive archive-card
   :card/write write-card
   :card/written card-written})
