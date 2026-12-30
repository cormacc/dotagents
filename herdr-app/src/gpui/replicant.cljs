(ns gpui.replicant
  "Replicant for Herdr app mods, which describe GPUI elements with chained
  builder calls and have no DOM.

  `render!` reconciles hiccup into a retained tree of plain nodes. The app draws
  a View again only when it is notified, so a node with `:view true` becomes a
  nested View, and `render!` notifies only the Views in which a node changed.
  Give `:view true` to the parts that change on their own, such as a card.

  Call `render!` from an event or a task, never from `render`: the app refuses a
  new View in a `render`, and stops it after 50 ms instead of 500 ms. A mod's
  `render` only returns `element`.

  In the hiccup:
  - tags are `:div`, `:h-flex`, `:v-flex` and `:svg` (with `:src`);
  - an attribute is a builder call: `:px 9` is `.px(9)`, and `:truncate true`
    is `.truncate()`. nil and false make no call;
  - `:hover` takes a map of attributes for the hover style;
  - `:scroll-x` and `:scroll-y` take `{:handle ScrollHandle :mode \"hover\"}`;
  - `:on` takes the events in `listeners`."
  (:require ["gpui-base" :refer [h_flex v_flex]]
            ["gpui-kit" :refer [View div svg]]
            [clojure.string :as str]
            [replicant.core :as r]
            [replicant.protocols :as p]
            [squint.core :refer [defclass]]))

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
  (throw (js/Error. (str "gpui.replicant has no " what))))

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

(defn set-dispatch!
  "F gets `{:event :cx :view}` and the data of an `:on` handler that is not a function."
  [f]
  (set! r/*dispatch* (fn [event-map data] (f (:replicant/dom-event event-map) data))))

;; A board makes some thousand calls in each draw, so each name is converted once.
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

(def ^:private listeners
  {"click" (fn [^js el f] (.on_click el f))
   "hover" (fn [^js el f] (.on_hover el f))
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
               "root" (.size_full (div))
               (unsupported (str "tag " (.-tag n))))]
      (doseq [[k v] attrs]
        (case k
          ("src" "view" "scroll-x" "scroll-y") nil
          "hover" (.hover el #(style % v))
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

(defn root
  "An empty tree, for the mod's VIEW, which also goes to the event handlers."
  [cx view]
  (let [top (node "root" nil)]
    (.set (.-attrs top) "view" true)
    (mount! top cx view)
    #js {:el top :view view :vdom nil :unmounts (volatile! #{}) :hooks (volatile! (r/node-map))}))

(defn element
  "What the mod's `render` returns."
  [^js root]
  (.-entity (.-el root)))

(defn release!
  "End the nested Views of ROOT, which the app otherwise keeps."
  [^js root]
  (unmount! (.-el root)))

(defn render!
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
        (let [b (boundary n)] (when (.-entity b) (.add dirty b)) (mount! n cx (.-view root)))
        (unmount! n)))
    (doseq [b (js/Array.from dirty)] (.notify cx (.-entity b)))))
