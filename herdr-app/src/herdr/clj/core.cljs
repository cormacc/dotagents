(ns herdr.clj.core
  "What a Herdr app mod in ClojureScript needs, whatever the mod does: a base class
  that runs a mod from data, with Nexus for the actions and Replicant for the view.
  Nothing here may know a mod.

  A mod is a subclass of `Mod` whose `spec` returns a map:
  - `:name`, for messages;
  - `:state`, the first state, `:shared`, the first state that all copies of the mod
    have in common, and `:system`, a function of a `cx` and `dispatch!`
    that gives more keys for the system, such as a ScrollHandle or an InputState;
  - `:actions`, `:effects` and `:placeholders`, the Nexus registries of the mod, in
    addition to `effects` and `placeholders` below. An action is pure: it takes the
    state, with what the app says under `:host`, and returns more actions;
  - `:host` and `:environment`, functions that give more keys for `snapshot` and
    `environment`;
  - `:view`, a function of the environment, the state and the system to hiccup;
  - `:drawn-state`, a function that drops the state that the view does not use, so
    that a change of it draws nothing;
  - `:sync`, `{:keys :actions}`: the actions run before an update when the environment,
    one of these keys of the state or the copies of the mod have changed since their
    last run;
  - `:timers`, pairs of ms and actions, and `:commands`, a map of command to actions;
  - `:close`, a function that runs when the app drops this copy;
  - `:passing`, true for a copy that the app soon drops, such as a dialog.

  Shared state: the state that the actions and the view get is that of the copy with
  the shared one over it. `[:shared/merge changes]` changes it and wakes every copy,
  whose `:sync` can react. Work that must outlive the copy that asked for it belongs
  there as data: a `:sync` action of a copy with `:lasting` under `:host` does it. The
  app draws no hidden copy, so one wakes at its next timer.

  In the hiccup:
  - tags are `:div`, `:h-flex`, `:v-flex`, `:svg` (with `:src`), `:input` (with
    `:state`, an InputState) and `:markdown` (with `:id` and `:text`), which shows
    HTML as text;
  - an attribute is a builder call: `:px 9` is `.px(9)`, and `:truncate true`
    is `.truncate()`. nil and false make no call;
  - `:hover` and `:focus` take a map of attributes for that style;
  - `:scroll-x` and `:scroll-y` take `{:handle ScrollHandle :mode \"hover\"}`;
  - `:on` maps the events in `listeners` to actions;
  - `:view true` makes the node a nested View of the app. The app draws a View again
    only when it is notified, and an update notifies only the Views in which a node
    changed. Use it for the parts that change on their own, such as a card."
  (:require ["gpui-base" :refer [h_flex v_flex Input TextView]]
            ["gpui-kit" :refer [View div svg]]
            ["herdr" :refer [checking focused hc keys layout nextCommand notify openOverlay panes run
                             settings spaces theme]
             :rename {keys key-bindings}]
            ["herdr" :as app]
            [clojure.string :as str]
            [nexus.core :as nexus]
            [replicant.core :as r]
            [replicant.protocols :as p]
            [squint.core :refer [defclass]]))

;; What the app says

(defn- zoom [] (or (:zoom (settings)) 1))
(defn- visible [] (boolean (:visible (app/window))))

(defn- shape []
  (let [^js size (.viewport_size (.-window js/globalThis))]
    (if (< (.-width size) (.-height size)) "portrait" "landscape")))

(defn snapshot
  "What the app says now, for the actions."
  []
  {:focus (focused) :panes (panes) :spaces (spaces) :layout (layout)
   :zoom (zoom) :visible (visible) :shape (shape) :now (js/Date.now)})

(defn environment
  "What the app says that a view depends on."
  []
  {:theme (theme) :keys (key-bindings) :zoom (zoom) :visible (visible) :shape (shape)})

(defn find-node
  "The node ID of a layout, or nil."
  [node id]
  (cond
    (nil? node) nil
    (= id (:id node)) node
    :else (some #(find-node % id) (:children node))))

(defn node-shown?
  "False when node ID or a node around it is hidden, nil when the layout does not
  have it."
  [node id]
  (cond
    (nil? node) nil
    (= id (:id node)) (not (:hidden node))
    :else (when-some [shown (first (filter some? (map #(node-shown? % id) (:children node))))]
            (and shown (not (:hidden node))))))

;; The retained tree of the view

(defn- node [tag text]
  #js {:tag tag :text text :attrs (js/Map.) :events (js/Map.) :children #js [] :parent nil :memory nil :entity nil})

;; The nodes that the current `render!` changed, attached or detached.
(def ^:private touched (js/Set.))
(defn- touch! [el] (.add touched el))

(defn- detach [^js child]
  (when-let [parent (.-parent child)]
    (let [siblings (.-children parent)]
      (.splice siblings (.indexOf siblings child) 1))
    (touch! parent)
    (touch! child)
    (set! (.-parent child) nil)))

(defn- place
  "Put CHILD in PARENT before the node REFERENCE, or last without one."
  [^js parent ^js child reference]
  (detach child)
  (let [siblings (.-children parent)]
    (.splice siblings (if reference (.indexOf siblings reference) (.-length siblings)) 0 child))
  (set! (.-parent child) parent)
  (touch! parent)
  (touch! child))

(defn- unsupported [what]
  (throw (js/Error. (str "herdr.clj.core has no " what))))

(def ^:private renderer
  (reify
    p/IRender
    (attached? [_ el] (some? (.-parent el)))
    (create-text-node [_ text] (node nil (str text)))
    (create-element [_ tag _] (node (name tag) nil))
    (set-style [_ _ _ _] (unsupported ":style; use attributes"))
    (remove-style [_ _ _] (unsupported ":style; use attributes"))
    (add-class [_ _ _] (unsupported "classes; use attributes"))
    (remove-class [_ _ _] (unsupported "classes; use attributes"))
    (set-attribute [this el a v _] (.set (.-attrs el) a v) (touch! el) this)
    (remove-attribute [this el a] (.delete (.-attrs el) a) (touch! el) this)
    (set-event-handler [this el event handler _] (.set (.-events el) (name event) handler) (touch! el) this)
    (remove-event-handler [this el event _] (.delete (.-events el) (name event)) (touch! el) this)
    (insert-before [this el child reference] (place el child reference) this)
    (append-child [this el child] (place el child nil) this)
    (remove-child [this _ child] (detach child) this)
    (replace-child [this el insert old] (place el insert old) (detach old) this)
    (remove-all-children [this el] (run! detach (.slice (.-children el))) this)
    (get-child [_ el idx] (aget (.-children el) idx))
    (on-transition-end [this _ f] (f) this)
    (next-frame [_ f] (f))

    p/IMemory
    (remember [_ el memory] (set! (.-memory el) memory))
    (recall [_ el] (.-memory el))))

(set! r/*dispatch*
      (fn [event-map actions]
        (let [{:keys [event cx view]} (:replicant/dom-event event-map)]
          (.handle ^js view cx actions event))))

;; A large view makes some thousand calls in each draw, so each name is converted once.
(def ^:private methods (js/Map.))

(defn- method [k]
  (or (.get methods k)
      (let [m (str/replace k "-" "_")]
        (.set methods k m)
        m)))

(defn- call [^js el k v]
  (if (or (nil? v) (false? v))
    el
    (let [f (aget el (method k))]
      (when-not (fn? f) (unsupported (str "attribute " k)))
      (if (true? v) (.call f el) (.call f el v)))))

(defn- style [el attrs]
  (doseq [[k v] (js/Object.entries attrs)] (call el k v))
  el)

;; The `:key` that is down in any copy of the mod, when it was last pressed, `:at` ms, and
;; whether that press was a repeat, `:held`.
;; On X11 the app gives a held key as presses without a release and without `is_held`.
(def ^:private pressed (atom nil))
(def ^:private repeat-ms
  "The longest time between the presses of a held key. Past it, the release went
  elsewhere." 1000)

(defn- held? [^js e]
  (let [{:keys [key at]} @pressed]
    (or (boolean (.-is_held e))
        (and (= key (.-key e)) (< (- (js/Date.now) at) repeat-ms)))))

(def ^:private listeners
  {"click" (fn [^js el f] (.on_click el f))
   "hover" (fn [^js el f] (.on_hover el f))
   "key-down" (fn [^js el f]
                (-> el
                    (.on_key_down (fn [^js e cx]
                                    (reset! pressed {:key (.-key e) :at (js/Date.now) :held (held? e)})
                                    (f e cx)))
                    (.on_key_up (fn [^js e _] (when (= (.-key e) (:key @pressed)) (reset! pressed nil))))))
   "link-click" (fn [^js el f] (.on_link_click el f))
   "selection-change" (fn [^js el f] (.on_selection_change el f))
   "mouse-down" (fn [^js el f] (.on_mouse_down el "left" f))
   "size-change" (fn [^js el f] (.on_size_change el f))
   "window-mouse-move" (fn [^js el f] (.on_window_mouse_move el f))
   "window-mouse-up" (fn [^js el f] (.on_window_mouse_up el "left" f))})

(defn- scrollbar [el {:keys [mode handle]}]
  (cond-> el
    mode (.mode mode)
    handle (.track_scroll handle)))

(defn- build [^js n view]
  (if (nil? (.-tag n))
    (.-text n)
    (let [attrs (.-attrs n)
          el (case (.-tag n)
               "div" (div)
               "h-flex" (h_flex)
               "v-flex" (v_flex)
               "svg" (svg (.get attrs "src"))
               "input" (.new Input (.get attrs "state"))
               "markdown" (.raw_html (.markdown TextView (.get attrs "id") (.get attrs "text")) false)
               "root" (.size_full (div))
               (unsupported (str "tag " (.-tag n))))]
      (doseq [[k v] attrs]
        (case k
          ("src" "state" "text" "view" "scroll-x" "scroll-y") nil
          "id" (when-not (= "markdown" (.-tag n)) (call el k v))
          "hover" (.hover el #(style % v))
          "focus" (.focus el #(style % v))
          (call el k v)))
      (doseq [[event handler] (.-events n)]
        ((or (get listeners event) (unsupported (str "event " event)))
         el (fn [e cx] (handler {:event e :cx cx :view view}))))
      ;; A scrollbar changes the element's type, so it comes last.
      (let [el (if-let [x (.get attrs "scroll-x")] (scrollbar (.overflow_x_scrollbar el) x) el)
            el (if-let [y (.get attrs "scroll-y")] (scrollbar (.overflow_y_scrollbar el) y) el)]
        (doseq [^js child (.-children n)] (.child el (or (.-entity child) (build child view))))
        el))))

(defn memo
  "A function that gives F of the object K and ARGS, or the last value for K while
  ARGS stay equal. Replicant compares the same hiccup value at once, without a walk."
  [f]
  (let [cache (js/WeakMap.)]
    (fn [k & args]
      (let [hit (.get cache k)]
        (if (and hit (= args (:args hit)))
          (:value hit)
          (let [value (apply f k args)]
            (.set cache k {:args args :value value})
            value))))))

;; The app copies the props of a nested View, so its node waits here for `init`.
(def ^:private mounting (js/Map.))
(def ^:private mounts (atom 0))

(defclass NodeView
  (extends View)
  (field node)
  (field owner)
  Object
  (init [this props _cx]
    (let [[n o] (.get mounting (:key props))]
      (set! node n)
      (set! owner o)
      (.delete mounting (:key props))))
  (render [this _cx] (build node owner)))

(defn- boundary? [^js n] (or (some? (.-entity n)) (.get (.-attrs n) "view")))

(defn- boundary [^js n]
  (cond (nil? n) nil (boundary? n) n :else (recur (.-parent n))))

(defn- attached? [^js n ^js top]
  (cond (nil? n) false (identical? n top) true :else (recur (.-parent n) top)))

(defn- mount! [^js n cx view]
  (run! #(mount! % cx view) (.-children n))
  (when (and (nil? (.-entity n)) (.get (.-attrs n) "view"))
    (let [k (str (swap! mounts inc))]
      (.set mounting k [n view])
      (set! (.-entity n) (.new cx NodeView {:key k})))))

(defn- unmount! [^js n]
  (run! unmount! (.-children n))
  (when-let [entity (.-entity n)]
    (set! (.-entity n) nil)
    (.release entity)))

(defn- root
  "An empty tree, for the mod's VIEW, which also goes to the event handlers."
  [cx view]
  (let [top (node "root" nil)]
    (.set (.-attrs top) "view" true)
    (mount! top cx view)
    #js {:el top :view view :vdom nil :unmounts (volatile! #{}) :hooks (volatile! (r/node-map))}))

(defn- element
  "What the mod's `render` returns."
  [^js root]
  (.-entity (.-el root)))

(defn- release!
  "End the nested Views of ROOT, which the app otherwise keeps, also those that a
  failed `render!` had detached."
  [^js root]
  (unmount! (.-el root))
  (run! unmount! (js/Array.from touched)))

(defn- render!
  "Make the tree of ROOT match HICCUP, and draw the Views that changed. After a
  throw the tree can be partly changed, so release it and take a new root."
  [^js root cx hiccup]
  (.clear touched)
  (set! (.-vdom root)
        (:vdom (r/reconcile renderer (.-el root) hiccup (.-vdom root)
                            {:unmounts (.-unmounts root) :unmount-hooks (.-hooks root)})))
  (let [top (.-el root) dirty (js/Set.) nodes (js/Array.from touched)]
    (doseq [n nodes]
      (if (attached? n top)
        ;; The parent of a node that becomes a View drew it inline until now.
        (let [b (boundary (if (or (.-entity n) (not (boundary? n))) n (.-parent n)))]
          (when (.-entity b) (.add dirty b))
          (mount! n cx (.-view root)))
        (unmount! n)))
    (doseq [b (js/Array.from dirty)] (.notify cx (.-entity b)))))

;; Effects

(defn task!
  "Run the async function F of a `cx` in its own task, for an effect with CTX. An
  effect that awaits must start here, and dispatch with that `cx`."
  [ctx f]
  (.push (-> ctx :dispatch-data :tasks) f))

(defn ^:async open-terminal!
  "Run ARGV in folder DIR, on MACHINE if there is one, in a detached terminal inside
  a dialog, which closes when the program ends. The promise gives `{:terminal}`, its
  address, or `{:error}`, why the program did not start."
  [argv dir machine]
  (let [{:keys [code stdout stderr]}
        (js-await (-> (hc (into-array (concat ["run" "--json" "--bg" "--no-parent" "--rm"]
                                              (when machine ["--on" machine])
                                              ["--cwd" dir "--"]
                                              argv)))
                      (.catch (fn [e] {:code 127 :stdout "" :stderr (str (or (some-> e .-message) e))}))))
        address (try (:address (js/JSON.parse stdout)) (catch :default _ nil))]
    (if (and (= 0 code) address)
      (do (openOverlay {:kind "dialog" :modal true :width 0.8 :height 0.8
                        :layout {:type "block" :content {:terminal address}}})
          {:terminal address})
      {:error (.trim (if (seq stderr) stderr (str stdout)))})))

;; The module is the same for all copies of the mod, by number.
(def ^:private copies (js/Map.))
(def ^:private copy-count (atom 0))
(def ^:private shared (atom {}))

(defn- wake-copies! []
  (doseq [^js copy (js/Array.from (.values copies))] (.wake copy)))

(defn- only-passing? []
  (every? #(.-passing ^js %) (js/Array.from (.values copies))))

(def ^:private effects
  {:state/merge (fn [_ {:keys [state]} changes] (swap! state merge changes))
   :state/assoc (fn [_ {:keys [state]} & kvs] (swap! state merge (apply hash-map kvs)))
   :shared/merge (fn [_ _ changes] (swap! shared merge changes) (wake-copies!))
   :host/run (fn [_ _ command args] (run command args))
   :host/notify (fn [_ _ toast] (notify toast))
   ;; The app opens http and https only.
   :host/open-url (fn [ctx _ url] (.open_url ^js (-> ctx :dispatch-data :cx) url))
   ;; For a key that gives the keyboard to a terminal, which then gets its release.
   :key/forget (fn [_ _] (reset! pressed nil))
   :event/stop (fn [ctx _] (.stop_propagation ^js (-> ctx :dispatch-data :cx)))})

(defn- point [^js p] {:x (.-x p) :y (.-y p)})

(defn pointer
  "The data of a mouse event. Its lengths are window px, not px at zoom 1."
  [^js e]
  {:position (point (.-position e))
   :local (some-> (.-local_position e) point)
   :bounds (when-let [^js b (.-bounds e)] {:width (.-width b) :height (.-height b)})
   :button (.-pressed_button e)})

(defn key-pattern
  "The key of a keyboard event. A key that types a character is that character, so
  Shift and n is `N`, and Space is a space. Another has its modifiers in front, as in
  `ctrl+d` and `shift+right`."
  [^js e]
  (let [{:keys [control alt shift platform]} (.-modifiers e)
        k (.-key e)]
    (cond
      (or control alt platform (and (not= 1 (count k)) (not= "space" k)))
      (str/join "+" (filter some? [(when control "ctrl") (when alt "alt") (when platform "cmd")
                                   (when shift "shift") k]))
      :else (or (.-key_char e) (if shift (str/upper-case k) k)))))

(def ^:private placeholders
  {:event/key (fn [{:keys [event]}] (key-pattern event))
   ;; The key repeats because the user holds it.
   :event/held (fn [_] (:held @pressed))
   :event/value (fn [{:keys [event]}] event)
   :event/size (fn [{:keys [event]}] {:width (.-width ^js event) :height (.-height ^js event)})
   :event/height (fn [{:keys [event]}] (.-height ^js event))
   :event/pointer (fn [{:keys [event]}] (pointer event))})

;; Views that mods share

(defn tab-button
  "A button for the tab row, with the look of the shipped Files and Changes buttons
  (`panelButton` in `sheet-tabs`)."
  [theme {:keys [id label icon tooltip active actions]}]
  ;; The tabs' height, so that the button lines up with them at the row's foot.
  [:h-flex {:size-full true :items-end true}
   [:h-flex {:h 35 :items-center true}
    [:h-flex {:id id :h 28 :px 9 :gap 6 :flex-none true :items-center true :rounded 7
              :accessibility-label label :tooltip tooltip :text-size 12.5
              :bg (when active (:selected theme)) :text-color (if active (:foreground theme) (:muted theme))
              :hover {:bg (:hover theme)}
              :on {:mouse-down [[:event/stop]] :click actions}}
     [:svg {:src icon :size 14}]
     label]]])

(defn- failure [{:keys [theme]} mod-name error]
  [:div {:px 12 :py 6 :text-size 12 :text-color (:muted theme)}
   (str "The " mod-name " view failed: " (or (.-message error) error))])

;; The mod

(defn- nexus-map [spec]
  {:nexus/system->state (fn [{:keys [state host]}] (assoc (merge @state @shared) :host host))
   :nexus/expansions (or (:actions spec) {})
   :nexus/effects (merge effects (:effects spec))
   :nexus/placeholders (merge placeholders (:placeholders spec))
   :nexus/on-error (fn [_ {:keys [err action]}]
                     (js/console.error (str (:name spec) ": " (js/JSON.stringify (first action)) " failed: "
                                            (or (some-> err .-message) err) "\n" (some-> err .-stack))))})

;; The app gives a task, a timer or a new View to the View whose code runs, whatever
;; `cx` makes it, and ends it with that View. So the event of a card must start
;; none: `handle` asks for a `render` of the mod's own View, and the timer that
;; this `render` sets does the work.
(defclass Mod
  (extends View)
  (field mod-spec)
  (field nexus)
  (field system)
  (field tree)
  (field drawn)
  (field synced)
  (field seen)
  (field own-cx)
  (field wanted)
  (field scheduled)
  (field copy)

  Object
  (init [this _ cx]
    (set! mod-spec (.spec this))
    (set! nexus (nexus-map mod-spec))
    (set! tree (root cx this))
    ;; Unlike the `cx` of `init`, this one always notifies the mod's own View.
    (.spawn cx (fn [cx] (set! own-cx cx)))
    (swap! shared #(merge (:shared mod-spec) %))
    (set! copy (swap! copy-count inc))
    (.set copies copy this)
    (set! system (merge {:tasks #js [] :state (atom (or (:state mod-spec) {}))
                         :dispatch! (fn [cx actions] (.dispatch this cx actions))}
                        (when-let [more (:system mod-spec)]
                          (more cx (fn [cx actions] (.dispatch this cx actions))))))
    ;; `herdr-app check` runs init too, and must run no command.
    (when-not (checking)
      (doseq [[ms actions] (:timers mod-spec)]
        (.every (.-timer cx) ms (fn [cx] (.dispatch this cx actions))))
      (.spawn cx (^:async fn [cx]
                   (while true
                     (let [command (js-await (nextCommand))]
                       (when-let [actions (get (:commands mod-spec) command)]
                         (.dispatch this cx actions)))))))
    (.update this cx))

  (close [_ _cx]
    (.delete copies copy)
    (when-let [f (:close mod-spec)] (f))
    (wake-copies!))

  (^:get state [_] (merge @(:state system) @shared))
  (^:get passing [_] (boolean (:passing mod-spec)))

  ;; From another copy. Its code must do nothing for this one but ask for a `render`,
  ;; for the reason above.
  (wake [_]
    (set! wanted true)
    (.notify own-cx))

  ;; From the mod's own timers, tasks and commands. A hidden mod gets no `render`,
  ;; so this does not wait for one.
  (dispatch [this cx actions]
    (.run this cx actions nil)
    (.schedule this cx))

  ;; From an event of a nested View.
  (handle [this cx actions event]
    (.run this cx actions event)
    (.wake this))

  ;; Nexus reads the state again after each effect. What the app says is slow to
  ;; read, so read it once: an effect that changes it shows in the next dispatch.
  (run [this cx actions event]
    (let [host (merge (snapshot)
                      {:copy copy :copies (js/Set. (.keys copies))
                       :lasting (or (not (.-passing this)) (only-passing?))}
                      (when-let [more (:host mod-spec)] (more)))]
      (nexus/dispatch nexus (assoc system :host host) (assoc system :cx cx :event event) actions)))

  ;; Several events in one turn, such as a leave and an enter, need one update. A
  ;; timer also leaves the time limit of `render`. So does an `await` in a spawned
  ;; task, but the app does not wake to continue it.
  (schedule [this cx]
    (when-not scheduled
      (set! scheduled true)
      (.after (.-timer cx) 0 (fn [cx]
                               (set! scheduled false)
                               (.update this cx)))))

  (update [this cx]
    (set! wanted false)
    (.refresh this cx)
    (doseq [f (.splice (:tasks system) 0)]
      (.spawn cx f)))

  (environment [_]
    (merge (environment) (when-let [more (:environment mod-spec)] (more))))

  ;; The app gives new objects at each call; the same one as before compares at once,
  ;; also in each `memo` of the view.
  (observe [this]
    (let [env (.environment this)]
      (if (= env (first drawn)) (first drawn) env)))

  ;; Never from `render`: the app refuses a new View there, and stops a `render`
  ;; after 50 ms, but other calls after 500 ms.
  (refresh [this cx]
    (let [{:keys [keys actions]} (:sync mod-spec)
          inputs (fn [env] [env (select-keys (.-state this) keys) (vec (.keys copies))])
          before (or seen (.observe this))
          sync? (and actions (not= (inputs before) synced))
          ;; The actions read the app as it is at this moment, which can differ from
          ;; what `render` saw.
          env (if sync? (.observe this) before)]
      (set! seen nil)
      (when sync?
        (.run this cx actions)
        ;; What the actions left, so that a key that returns to its old value is a
        ;; change.
        (set! synced (inputs env)))
      (let [state ((or (:drawn-state mod-spec) identity) (.-state this))]
        (when (not= [env state] drawn)
          (set! drawn [env state])
          (try
            (render! tree cx ((:view mod-spec) env state system))
            (catch :default e
              (js/console.error (str (:name mod-spec) ": the view failed: " (or (.-stack e) e)))
              (release! tree)
              (set! tree (root cx this))
              (render! tree cx (failure env (:name mod-spec) e))
              ;; `render` must return the new root.
              (.notify own-cx)))))))

  (render [this cx]
    ;; The app renders again only for what a render read, so read it all here.
    (let [env (.observe this)]
      (when (or wanted (not (identical? env (first drawn))))
        (set! seen env)
        (.schedule this cx)))
    (element tree)))
