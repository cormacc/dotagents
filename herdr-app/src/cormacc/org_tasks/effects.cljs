(ns cormacc.org-tasks.effects
  "What the org-tasks actions do to the app and to `ot`, with the `system` below in
  addition to the keys of `herdr.clj.core`."
  (:require ["gpui-base" :refer [InputState ScrollHandle]]
            ["herdr" :refer [closeOverlay exec home layout notify openOverlay props
                             readTextFile setShared shared terminals watchFolder]]
            [clojure.string :as str]
            [cormacc.org-tasks.model :as m]
            [herdr.clj.core :as core]))

;; What is kept across restarts: the widget's share of the height for each window
;; shape, and the view that it last had.
(def ^:private shares-key "org-tasks.board-shares")
(def ^:private view-key "org-tasks.view")

;; The overlay ID of the open popover. All copies of the mod share this module, and
;; an app restart starts it again, as it closes the popover.
(def ^:private popover (atom nil))

(defn system
  "The ScrollHandles of the board and of its columns, which `ot board` always gives in the
  same number, with where `show-card` left them; the pending folder watch; the keyboard
  focus and the prompt's text of the list and the board; and the ScrollHandles of the
  list's rows and details."
  [cx dispatch!]
  (let [input (.new InputState {})]
    (.on input "submit" (fn [_ cx] (dispatch! cx [[:prompt/submit [:prompt/text]]])))
    {:scroll (.new ScrollHandle) :column-scrolls (mapv (fn [_] (.new ScrollHandle)) (range 5))
     :left-at (atom nil) :watch (atom nil)
     :keyboard (.focus_handle cx) :input input
     :rows-scroll (.new ScrollHandle) :details-scroll (.new ScrollHandle)}))

(defn- block [] (or (:block (props)) "org-tasks"))
(defn- last-view [] (if (= "tree" (shared view-key)) "tree" "board"))

(defn- running "The addresses of all terminals." [] (set (map :address (terminals))))

;; Layout props may name the local `ot` executable. The default is the
;; home-installed skill script by absolute path, like the quota mod's `oh`: a
;; desktop-started app's PATH can omit the user's shell PATH additions.
;; Another machine always runs its own home-installed `ot`.
(defn- local-ot []
  (or (:ot (props)) (str (home) "/.agents/skills/org-tasks/scripts/ot")))

(defn host
  "What the actions need of the app, in addition to `herdr.clj.core/snapshot`."
  []
  {:block (block) :shares (shared shares-key) :view (last-view) :popover (some? @popover)
   :ot (local-ot) :terminals (running)})

(defn environment
  "What the view or `:layout/sync` depends on, in addition to `herdr.clj.core/environment`."
  []
  (let [layout (layout) block (block)
        size (fn [id] (:size (core/find-node layout id)))]
    {:size (size block) :body (size "work-body") :shown (core/node-shown? layout block)
     :view (last-view) :popover (some? @popover)
     ;; They show when an editor ends.
     :terminals (running)}))

(defn- failed-start [prefix e]
  {:code 127 :stdout "" :stderr (str prefix (or (some-> e .-message) e))})

(defn- ^:async run-local [args dir ot]
  (let [path (or ot (local-ot))]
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
  [{:keys [args dir machine ot]}]
  (if machine (run-remote args dir machine) (run-local args dir ot)))

(defn- run-ot-then
  "Run the `ot` command that REQUEST names, then dispatch ACTION with its result."
  [action]
  (fn [ctx {:keys [dispatch!]} request]
    (core/task! ctx (^:async fn [cx]
                 (let [result (js-await (run-ot request))]
                   (dispatch! cx [[action (assoc request :result result)]]))))))

(defn- ^:async edit-in-window
  "`{:opened}`, or `{:reason}`. A window of this computer does not reach the files of
  another machine."
  [args dir machine]
  (if machine
    {:opened false}
    (let [args (into args ["--window" "--format" "json"])
          {:keys [reason model]} (m/parse (js-await (run-ot {:args args :dir dir})) nil)]
      {:reason reason :opened (:opened model)})))

(defn- edit [ctx {:keys [dispatch!]} args dir machine]
  (core/task! ctx
    (^:async fn [cx]
      (let [{:keys [reason opened]} (js-await (edit-in-window args dir machine))]
        (cond
          reason (notify (m/toast "error" (str "Cannot open the editor: " reason)))
          opened nil
          :else
          (let [argv (if machine (flatten (m/remote-ot args)) (into [(local-ot)] args))
                {:keys [terminal error]} (js-await (core/open-terminal! argv dir machine))]
            (if terminal
              (dispatch! cx [[:state/merge {:editor {:terminal terminal :seen false}}]])
              (notify (m/toast "error" (str "Could not start ot: " error))))))))))

(defn- open-popover
  "`openOverlay` returns before the popover starts, so a second command cannot open
  another. The popover is a layout, because the app takes Esc from a dialog of one mod,
  and Esc must end a prompt first."
  [_ _ data]
  (reset! popover
          (openOverlay {:kind "dialog" :modal true :width 0.8 :height 0.8
                        :layout {:type "block"
                                 :content {:mod "org-tasks" :props (assoc data :part "popover")}}})))

(defn- close-popover [_ _]
  (closeOverlay (or @popover (:overlay (props))))
  (reset! popover nil))

(defn popover-shown
  "A new version of the mod's source starts this module again under an open popover."
  []
  (reset! popover (:overlay (props))))

(defn popover-gone
  "The app can close the popover without an action."
  []
  (reset! popover nil))

(defn- open-prompt [_ {:keys [input]} text]
  (.set_value input text)
  (.set_selected_range input {:start 0 :end (count text)})
  (.focus input))

(defn- show-row
  "Scroll to the row INDEX. After a read, WAS is the row that the cursor had, else true: a
  user who has scrolled away from it stays there."
  [_ {:keys [rows-scroll]} index was]
  (let [top (:y (.offset rows-scroll))
        end (+ top (:height (.viewport_size rows-scroll)))]
    (when (or (true? was) (<= top (* m/row-height was) (- end m/row-height)))
      (.scroll_to_item rows-scroll index))))

(defn- show-card
  "Scroll the board to the column at COLUMN, and that to the card at INDEX. If not ALWAYS,
  only while all is where this left it: a user who has scrolled since then stays there."
  [ctx {:keys [scroll column-scrolls left-at]} column index always]
  (let [places #(mapv (fn [^js handle] (let [at (.offset handle)] [(:x at) (:y at)])) (cons scroll column-scrolls))]
    (when (or always (= (places) @left-at))
      (.scroll_to_item scroll column)
      (.scroll_to_item (nth column-scrolls column) index)
      ;; The handles say where they are only after the app has drawn.
      ;; known-limit: a scroll by the user in these 100 ms does not count as one; use an
      ;; event after the draw if the app gets one.
      (.after (.-timer (-> ctx :dispatch-data :cx)) 100 (fn [_] (reset! left-at (places)))))))

(defn- scroll-details
  "A ScrollHandle can only show a child, so the details have a marker as their first
  child: put it where the view must reach, for `:details/show`."
  [_ {:keys [state details-scroll]} delta]
  (let [top (:y (.offset details-scroll))
        height (:height (.viewport_size details-scroll))
        end (:height (.content_size details-scroll))
        at (if (neg? delta) (+ top delta) (min (+ top height delta) end))]
    (swap! state merge {:details-scroll (max 0 (dec at)) :show-details true})))

(defn- cancel-watch [_ {:keys [watch]}]
  (when-let [^js pending @watch]
    (.cancel pending))
  (reset! watch nil))

(defn- run-watch
  "One loop for each project root; `:watch/stop` or another watch ends it."
  [ctx {:keys [state watch dispatch!]} root]
  (core/task! ctx
    (^:async fn [cx]
      (loop []
        (when (= root (:watched @state))
          (let [pending (watchFolder root)
                _ (reset! watch pending)
                {:keys [changed error]} (js-await (.then pending
                                                         (fn [changed] {:changed changed})
                                                         (fn [e] {:error (str (or (some-> e .-message) e))})))]
            (when (identical? pending @watch)
              (reset! watch nil)
              (cond
                changed (do (dispatch! cx [[:project/when-awake [:watch/changed changed]]])
                            (recur))
                ;; The next load of this root asks again, but not for a folder that
                ;; the app refuses, such as one that is too large.
                (str/includes? error "stopped watching") (dispatch! cx [[:watch/stop]])))))))))

(def registry
  {:host/share (fn [_ _ shape share]
                 (setShared shares-key (assoc (or (shared shares-key) {}) shape share)))
   :host/keep-view (fn [_ _ view] (setShared view-key view))
   :ot/load (run-ot-then :project/loaded)
   :ot/write (run-ot-then :card/written)
   :ot/preview (run-ot-then :remove/previewed)
   :ot/find (run-ot-then :popover/found)
   :edit/open edit
   :popover/open open-popover
   :popover/close close-popover
   :keyboard/take (fn [_ {:keys [keyboard]}] (.focus keyboard))
   :prompt/open open-prompt
   :prompt/focus (fn [_ {:keys [input]}] (.focus input))
   :rows/show show-row
   :card/show show-card
   :details/scroll scroll-details
   :details/show (fn [_ {:keys [details-scroll]}] (.scroll_to_item details-scroll 0))
   :watch/run run-watch
   :watch/cancel cancel-watch})

(def placeholders
  {:prompt/text (fn [{:keys [input]}] (.value input))
   :board/pointer (fn [{:keys [event scroll]}]
                    (assoc (core/pointer event) :scrolled (:x (.offset ^js scroll))))})
