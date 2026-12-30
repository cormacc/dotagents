(ns org-tasks.effects
  "What the org-tasks actions do to the app and to `ot`. The system is a map:
  `:state` (an atom), `:scroll` (the board's ScrollHandle), `:watch` (an atom with
  the pending folder watch), and `:dispatch!`, a function of a `cx` and actions. An
  effect that awaits must dispatch with the `cx` of its own task."
  (:require ["herdr" :refer [exec focused hc home keys layout notify openOverlay panes props
                             readTextFile run settings setShared shared spaces theme watchFolder]
             :rename {keys key-bindings}]
            ["herdr" :as herdr]
            [org-tasks.model :as m]))

;; The board's share of the height for each window shape, kept across restarts.
(def ^:private shares-key "org-tasks.board-shares")

(defn- zoom [] (or (:zoom (settings)) 1))
(defn- block [] (or (:block (props)) "org-tasks"))
(defn- visible [] (boolean (:visible (herdr/window))))

(defn- shape []
  (let [^js size (.viewport_size (.-window js/globalThis))]
    (if (< (.-width size) (.-height size)) "portrait" "landscape")))

(defn snapshot
  "What the app says now, for the actions."
  []
  {:focus (focused) :panes (panes) :spaces (spaces) :layout (layout) :block (block)
   :shares (shared shares-key) :zoom (zoom) :visible (visible) :shape (shape)})

(defn environment
  "What the app says that the view or `:layout/sync` depends on. `render` must call
  this, because the app renders again only for what a render read."
  []
  (let [layout (layout) block (block)
        size (fn [id] (:size (m/find-node layout id)))]
    {:theme (theme) :keys (key-bindings) :zoom (zoom) :visible (visible) :shape (shape)
     :size (size block) :body (size "work-body") :shown (m/node-shown? layout block)}))

;; Layout props may name the local `ot` executable. The default is the
;; home-installed skill script by absolute path, like the quota mod's `oh`: a
;; desktop-started app's PATH can omit the user's shell PATH additions.
;; Another machine always runs its own home-installed `ot`.
(defn- local-ot []
  (or (:ot (props)) (str (home) "/.agents/skills/org-tasks/scripts/ot")))

(defn- failed-start [prefix e]
  {:code 127 :stdout "" :stderr (str prefix (or (some-> e .-message) e))})

(defn- ^:async run-local [args dir]
  (let [path (local-ot)]
    (try
      (js-await (exec path (into-array args) {:cwd dir}))
      (catch :default e
        ;; Only an absent file is not installed; a failed check is no proof.
        (if (js-await (-> (readTextFile path) (.then nil? (fn [_] false))))
          {:missing path}
          (failed-start "" e))))))

(defn- ^:async run-remote [args dir machine]
  (let [[command argv] (m/remote-ot args)
        ;; A rejection means that the machine or its folder could not be reached.
        result (js-await (-> (exec command (into-array argv) {:cwd dir :on machine})
                             (.catch #(failed-start (str machine ": ") %))))]
    (if-let [missing (m/missing-remote result)]
      {:missing (str machine ":" missing)}
      result)))

(defn- run-ot
  "A promise of the result of `ot` with ARGS in a project's folder; it never rejects."
  [args dir machine]
  (if machine (run-remote args dir machine) (run-local args dir)))

(defn- task!
  "Run the async function F of a `cx` in its own task."
  [ctx f]
  ;; A nested view's tasks end with it, so the mod's own view owns them.
  (.spawn ^js (-> ctx :dispatch-data :root-cx) f))

(defn- run-ot-then
  "Run the `ot` command that REQUEST names, then dispatch ACTION with its result."
  [action]
  (fn [ctx {:keys [dispatch!]} {:keys [args dir machine] :as request}]
    (task! ctx (^:async fn [cx]
                 (let [result (js-await (run-ot args dir machine))]
                   (dispatch! cx [[action (assoc request :result result)]]))))))

(defn- open-tui
  "Run `ot tui` in a detached terminal, which ends with `ot`, inside a dialog, which
  closes when the terminal ends."
  [ctx _ dir machine]
  (task! ctx
    (^:async fn [_]
      (let [argv (if machine
                   (let [[command args] (m/remote-ot ["tui"])] (into [command] args))
                   [(local-ot) "tui"])
            {:keys [code stdout stderr]}
            (js-await (hc (into-array (concat ["run" "--json" "--bg" "--no-parent" "--rm"]
                                              (when machine ["--on" machine])
                                              ["--cwd" dir "--"]
                                              argv))))
            address (try (:address (js/JSON.parse stdout)) (catch :default _ nil))]
        (if (and (= 0 code) address)
          (openOverlay {:kind "dialog" :modal true :width 0.8 :height 0.8
                        :layout {:type "block" :content {:terminal address}}})
          (notify {:title "Org tasks" :level "error"
                   :body (str "Could not start ot: " (.trim (if (seq stderr) stderr (str stdout))))}))))))

(defn- cancel-watch [_ {:keys [watch]}]
  (when-let [^js pending @watch]
    (.cancel pending))
  (reset! watch nil))

(defn- run-watch
  "One loop for each project root; `:watch/stop` or another project ends it."
  [ctx {:keys [state watch dispatch!]} root generation]
  (let [current? #(and (= generation (:generation @state)) (= root (:watched @state)))]
    (task! ctx
      (^:async fn [cx]
        (loop []
          (when (current?)
            (let [pending (watchFolder root)
                  _ (reset! watch pending)
                  changed (js-await (.catch pending (fn [_] nil)))]
              (when (identical? pending @watch) (reset! watch nil))
              (when (and changed (current?))
                (dispatch! cx [[:watch/changed changed]])
                (recur)))))))))

(def registry
  {:state/merge (fn [_ {:keys [state]} changes] (swap! state merge changes))
   :host/run (fn [_ _ command args] (run command args))
   :host/notify (fn [_ _ toast] (notify toast))
   :host/share (fn [_ _ shape share]
                 (setShared shares-key (assoc (or (shared shares-key) {}) shape share)))
   :event/stop (fn [ctx _] (.stop_propagation ^js (-> ctx :dispatch-data :cx)))
   :ot/load (run-ot-then :project/loaded)
   :ot/check (run-ot-then :select/checked)
   :ot/write (run-ot-then :card/written)
   :tui/open open-tui
   :watch/run run-watch
   :watch/cancel cancel-watch})

(defn- point [^js p] {:x (.-x p) :y (.-y p)})

(def placeholders
  "Data of the event, for the handlers in `org-tasks.view`."
  {:event/value (fn [{:keys [event]}] event)
   :event/size (fn [{:keys [event]}] {:width (.-width ^js event) :height (.-height ^js event)})
   :event/height (fn [{:keys [event]}] (.-height ^js event))
   :event/pointer (fn [{:keys [event scroll]}]
                    (let [^js e event]
                      {:position (point (.-position e))
                       :local (some-> (.-local_position e) point)
                       :bounds (when-let [^js b (.-bounds e)] {:width (.-width b) :height (.-height b)})
                       :button (.-pressed_button e)
                       :scrolled (:x (.offset ^js scroll))}))})
