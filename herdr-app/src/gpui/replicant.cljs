(ns gpui.replicant
  "Replicant for Herdr app mods, which describe GPUI elements with chained
  builder calls and have no DOM.

  `render!` reconciles hiccup into a retained tree of plain nodes, and `element`
  turns that tree into builder calls. They are separate because the app stops a
  View's `render` after 50 ms but an event or a task after 500 ms: a first
  reconcile of a large view needs more than a `render` may take, so call
  `render!` from events and tasks, and only `element` from `render`.

  In the hiccup:
  - tags are `:div`, `:h-flex`, `:v-flex` and `:svg` (with `:src`);
  - an attribute is a builder call: `:px 9` is `.px(9)`, and `:truncate true`
    is `.truncate()`. nil and false make no call;
  - `:hover` takes a map of attributes for the hover style;
  - `:scroll-x` and `:scroll-y` take `{:handle ScrollHandle :mode \"hover\"}`;
  - `:on` takes the events in `listeners`."
  (:require ["gpui-base" :refer [h_flex v_flex]]
            ["gpui-kit" :refer [div svg]]
            [clojure.string :as str]
            [replicant.core :as r]
            [replicant.protocols :as p]))

(defn- node [tag text]
  #js {:tag tag :text text :attrs (js/Map.) :events (js/Map.) :children #js [] :parent nil :memory nil})

(defn- detach [^js child]
  (when-let [parent (.-parent child)]
    (let [siblings (.-children parent)]
      (.splice siblings (.indexOf siblings child) 1))
    (set! (.-parent child) nil)))

(defn- place
  "Put CHILD in PARENT before the node REFERENCE, or last without one."
  [^js parent ^js child reference]
  (detach child)
  (let [siblings (.-children parent)]
    (.splice siblings (if reference (.indexOf siblings reference) (.-length siblings)) 0 child))
  (set! (.-parent child) parent))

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
    (set-attribute [this el a v _] (.set (.-attrs el) a v) this)
    (remove-attribute [this el a] (.delete (.-attrs el) a) this)
    (set-event-handler [this el event handler _] (.set (.-events el) (name event) handler) this)
    (remove-event-handler [this el event _] (.delete (.-events el) (name event)) this)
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

(defn root []
  #js {:el (node "root" nil) :vdom nil :unmounts (volatile! #{}) :hooks (volatile! (r/node-map))})

(defn render!
  "Make the retained tree of ROOT match HICCUP. After a throw the tree can be partly
  changed, so take a new root."
  [^js root hiccup]
  (set! (.-vdom root)
        (:vdom (r/reconcile renderer (.-el root) hiccup (.-vdom root)
                            {:unmounts (.-unmounts root) :unmount-hooks (.-hooks root)}))))

(defn- call [^js el k v]
  (let [method (str/replace k "-" "_")]
    (when-not (fn? (aget el method))
      (throw (js/Error. (str "GPUI elements have no ." method "()"))))
    (if (true? v)
      (.call (aget el method) el)
      (.call (aget el method) el v))))

(defn- style [el attrs]
  (reduce (fn [el [k v]] (if (and (some? v) (not (false? v))) (call el k v) el)) el attrs))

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
               (unsupported (str "tag " (.-tag n))))
          el (reduce (fn [el [k v]]
                       (case k
                         "src" el
                         ;; A scrollbar changes the element's type, so it comes last.
                         "scroll-x" el
                         "scroll-y" el
                         "hover" (.hover el #(style % v))
                         (call el k v)))
                     el (js/Array.from attrs))
          el (reduce (fn [el [event handler]]
                       ((or (get listeners event) (unsupported (str "event " event)))
                        el (fn [e cx] (handler {:event e :cx cx :view view}))))
                     el (js/Array.from (.-events n)))
          el (if-let [x (.get attrs "scroll-x")] (scrollbar (.overflow_x_scrollbar el) x) el)
          el (if-let [y (.get attrs "scroll-y")] (scrollbar (.overflow_y_scrollbar el) y) el)]
      (reduce (fn [el child] (.child el (build child view))) el (.-children n)))))

(defn element
  "The GPUI element for the retained tree of ROOT, or nil before the first
  `render!`. VIEW goes to the event handlers."
  [^js root view]
  (when-let [n (aget (.-children (.-el root)) 0)]
    (build n view)))
