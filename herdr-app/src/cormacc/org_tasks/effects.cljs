(ns cormacc.org-tasks.effects
  "What the org-tasks actions do to the app and to `ot`. In addition to the keys of
  `herdr.clj.core`, the system has `:scroll` (the board's ScrollHandle) and `:watch`
  (an atom with the pending folder watch)."
  (:require ["herdr" :refer [exec home layout notify props readTextFile setShared shared watchFolder]]
            [clojure.string :as str]
            [cormacc.org-tasks.model :as m]
            [herdr.clj.core :as core]))

;; The board's share of the height for each window shape, kept across restarts.
(def ^:private shares-key "org-tasks.board-shares")

(defn- block [] (or (:block (props)) "org-tasks"))

(defn host
  "What the actions need of the app, in addition to `herdr.clj.core/snapshot`."
  []
  {:block (block) :shares (shared shares-key)})

(defn environment
  "What the view or `:layout/sync` depends on, in addition to `herdr.clj.core/environment`."
  []
  (let [layout (layout) block (block)
        size (fn [id] (:size (core/find-node layout id)))]
    {:size (size block) :body (size "work-body") :shown (core/node-shown? layout block)}))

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

(defn- run-ot-then
  "Run the `ot` command that REQUEST names, then dispatch ACTION with its result."
  [action]
  (fn [ctx {:keys [dispatch!]} {:keys [args dir machine] :as request}]
    (core/task! ctx (^:async fn [cx]
                 (let [result (js-await (run-ot args dir machine))]
                   (dispatch! cx [[action (assoc request :result result)]]))))))

(defn- open-tui [ctx _ args dir machine]
  (core/task! ctx
    (^:async fn [_]
      (let [argv (if machine (flatten (m/remote-ot args)) (into [(local-ot)] args))]
        (when-some [error (js-await (core/open-terminal! argv dir machine))]
          (notify {:title "Org tasks" :level "error" :body (str "Could not start ot: " error)}))))))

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
   :ot/load (run-ot-then :project/loaded)
   :ot/check (run-ot-then :select/checked)
   :ot/write (run-ot-then :card/written)
   :tui/open open-tui
   :watch/run run-watch
   :watch/cancel cancel-watch})

(def placeholders
  {:board/pointer (fn [{:keys [event scroll]}]
                    (assoc (core/pointer event) :scrolled (:x (.offset ^js scroll))))})
