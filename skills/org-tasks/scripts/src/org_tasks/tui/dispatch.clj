(ns org-tasks.tui.dispatch
  "Nexus actions and effects for the shared terminal TUI.

  The actions that the Herdr app's task list has too are in `org-tasks.browser`.

  Actions are pure: they receive an immutable state snapshot and return a
  collection of actions/effects. Effects perform the side-effects against the
  store atom, and nexus refreshes the state snapshot after each effect, so a
  later action in the same batch (e.g. [:tree/refresh] after [:state/assoc])
  expands against the updated state. Durable mutations run through the
  :command/run effect, which dispatches the :state/reload effect on success
  to reload tasks from disk and re-anchor the view. This keeps key handling
  declarative and testable without a bespoke dispatcher. `command-fns` (derived
  from the shared command registry) maps action keywords to the durable `ot`
  command handlers so action vectors stay pure data.

  Charm-free by design: the terminal loop lives in `org-tasks.tui`, which
  translates charm messages into the action vectors dispatched here."
  (:require [babashka.process]
            [clojure.string :as str]
            [org-tasks.board :as board]
            [org-tasks.browser :as browser]
            [org-tasks.commands.list-show :as list-show]
            [org-tasks.commands.registry :as registry]
            [org-tasks.editor :as editor]
            [org-tasks.tui.tasks :as tasks]
            [org-tasks.tui.embedding :as embedding]))

(def quit-marker
  "State key set by the `:tui/quit` effect and consumed (and removed) by the
  charm bridge in `org-tasks.tui/update-fn`."
  ::quit)

(defn open-url! [url]
  (let [cmd (if (= "Mac OS X" (System/getProperty "os.name")) "open" "xdg-open")]
    (babashka.process/shell {:continue true :out :inherit :err :inherit} cmd url)))

(defn- prompt-input [state]
  (get-in state [:new-task :input] ""))

(defn- backspace [s]
  (subs s 0 (max 0 (dec (count s)))))

(def command-fns
  "Keyword → durable `ot` command handler, derived from the shared
  command registry (entries carrying a `:tui-key`)."
  registry/tui-command-fns)

(defn- board-cards
  "Placed board columns and the current card's `[column card]`, or nil."
  [state]
  (let [columns (tasks/place-cards state (:columns (board/model state)))]
    [columns (tasks/card-position columns (:cursor state))]))

(defn- cursor-to [row]
  (when row
    [[:state/assoc :cursor row :remove-confirmation nil]
     [:tree/scroll-to-cursor]]))

(defn- archive-neighbour
  "Id of the next card in the current card's column, else the previous one."
  [state]
  (let [[columns [c i]] (board-cards state)]
    (when c
      (let [cards (:cards (nth columns c))]
        (some :id (concat (drop (inc i) cards) (reverse (take i cards))))))))

(def nexus
  {:nexus/system->state (comp deref :!store)

   :nexus/effects
   {:state/assoc     (fn [_ {:keys [!store]} & args] (apply swap! (into [!store assoc] args)))
    :state/assoc-in  (fn [_ {:keys [!store]} path value] (swap! !store assoc-in path value))
    :tui/quit        (fn [_ {:keys [!store]}] (swap! !store assoc quit-marker true))

    :command/run
    (fn [{:keys [dispatch] {:keys [opts]} :dispatch-data} {:keys [!store]} cmd-key cmd-opts ok-message & [then]]
      (if-not (embedding/command-allowed? opts @!store)
        (swap! !store assoc :message "Task mutations disabled: context unavailable")
        (let [{:keys [exit envelope]}
              (tasks/call-command (command-fns cmd-key)
                                  (merge (embedding/action-opts opts @!store) cmd-opts))]
          (dispatch
           (if (zero? exit)
             (cond-> [[:state/assoc :message ok-message]
                      [:tree/reload]]
               (= cmd-key :move) (conj [:tree/reveal-task (:id cmd-opts)])
               then (into then)
               ;; A picker host (such as a Herdr popup) closes with the process.
               (and (= cmd-key :select) (:exit-on-select opts)) (conj [:tui/quit]))
             [[:state/assoc :message (tasks/error-message envelope)]])))))

    :remove/preview
    (fn [{{:keys [opts]} :dispatch-data} {:keys [!store]} id]
      (let [{:keys [ok? result message]}
            (if (embedding/command-allowed? opts @!store)
              (tasks/call-result (command-fns :remove)
                                 (merge (embedding/action-opts opts @!store)
                                        {:id id :dry-run true :prune-blockers true}))
              {:message "Task mutations disabled: context unavailable"})]
        (swap! !store assoc
               :remove-confirmation (when ok? {:task-id id})
               :message (if ok? (tasks/removal-impact-message result) message))))

    :state/reload
    (fn [{{:keys [opts]} :dispatch-data} {:keys [!store]}]
      (reset! !store (tasks/reload-state (embedding/action-opts opts @!store) @!store)))

    :editor/open
    (fn [{{:keys [opts]} :dispatch-data} {:keys [!store]} path line message]
      (swap! !store assoc :message
             (if (embedding/command-allowed? opts @!store)
               (or (editor/open! (embedding/action-opts opts @!store) path line) message)
               "Editor disabled: context unavailable")))

    :issues/open-linked
    (fn [{{:keys [opts]} :dispatch-data} {:keys [!store]} id]
      (let [{:keys [ok? result message]} (tasks/call-result (command-fns :issue-urls)
                                                                  (merge (embedding/action-opts opts @!store) {:id id}))]
        (if ok?
          (let [urls (:urls result)]
            (doseq [u urls] (open-url! u))
            (swap! !store assoc :message (str "Opened " (count urls) " linked issue URL(s).")))
          (swap! !store assoc :message message))))

    :plan/open
    ;; Resolve the task's `:import-path` (which may be a typed link
    ;; such as `plan:foo.org`) to an absolute path the same way `ot
    ;; show` does, rather than handing the raw link token to the
    ;; editor as a literal path.
    (fn [{{:keys [opts]} :dispatch-data} {:keys [!store]} id]
      (let [{:keys [ok? result message]} (tasks/call-result list-show/show-cmd (merge (embedding/action-opts opts @!store) {:id id}))]
        (if ok?
          (if-let [abs (get-in result [:record :path])]
            (swap! !store assoc :message
                   (if (embedding/command-allowed? opts @!store)
                     (or (editor/open! (embedding/action-opts opts @!store) abs 1) "Plan editor launched.")
                     "Editor disabled: context unavailable"))
            (swap! !store assoc :message "No change-record found for this task."))
          (swap! !store assoc :message message))))}

   :nexus/actions
   (merge
    browser/actions
    {:tui/resize
     (fn [_state w h]
       [[:state/assoc :width w :height h]
        [:tree/scroll-to-cursor]])

     :tree/reload
     (fn [_state]
       [[:state/reload]
        [:state/assoc :details-scroll 0]
        [:tree/clamp-cursor]
        [:tree/scroll-to-cursor]])

     :tree/scroll-to-cursor
     (fn [{:keys [cursor tree-scroll] :as state}]
       (let [body-h (max 1 (- (tasks/tree-pane-height state) 2))
             cursor (or cursor 0)
             scroll (or tree-scroll 0)]
         [[:state/assoc :tree-scroll
           (cond
             (< cursor scroll) cursor
             (>= cursor (+ scroll body-h)) (max 0 (- cursor body-h -1))
             :else scroll)]]))

     :board/toggle
     (fn [{:keys [board?]}]
       [[:state/assoc :board? (not board?) :details-scroll 0 :remove-confirmation nil]
        [:board/snap]
        [:tree/scroll-to-cursor]])

     :board/snap
     (fn [state]
       (when (:board? state)
         [[:state/assoc :cursor (tasks/top-level-cursor state)]]))

     :board/card
     (fn [state delta]
       (let [[columns [c i]] (board-cards state)]
         (if c
           (cursor-to (:row (get (:cards (nth columns c)) (+ i delta))))
           (cursor-to (:row (first (mapcat :cards columns)))))))

     :board/column
     (fn [state delta]
       (let [[columns [c i]] (board-cards state)]
         (if c
           (when-let [cards (->> (iterate #(+ % delta) (+ c delta))
                                 (take-while #(< -1 % (count columns)))
                                 (keep #(seq (:cards (nth columns %))))
                                 first)]
             (cursor-to (:row (nth cards (min i (dec (count cards)))))))
           (cursor-to (:row (first (mapcat :cards columns)))))))

     :board/move-card
     (fn [state delta]
       (let [[columns [c]] (board-cards state)]
         (when-let [status (and c (:status (get columns (+ c delta))))]
           (when-let [id (browser/cursor-id state)]
             (browser/command :status {:id id :new-status status} "Status updated.")))))

     :task-details/scroll
     (fn [{:keys [details-scroll]} delta]
       [[:state/assoc :details-scroll (max 0 (+ (or details-scroll 0) delta))]])

     :tree/reveal-task
     (fn [state id]
       (into (browser/reveal-task state id) [[:board/snap] [:tree/scroll-to-cursor]]))

     :move-task/start
     (fn [state]
       (when-let [source (browser/cursor-task state)]
         [[:state/assoc :move-task {:id (:id source) :stage :relation
                                   :options tasks/move-relations :cursor 0 :input ""}
           :remove-confirmation nil :message nil]]))

     :move-task/cancel
     (fn [_] [[:state/assoc :move-task nil :message "Move cancelled."]])

     :move-task/cursor
     (fn [state delta]
       (let [{:keys [cursor options]} (:move-task state)]
         [[:state/assoc-in [:move-task :cursor]
           (max 0 (min (dec (count options)) (+ cursor delta)))]]))

     :move-task/input
     (fn [state s]
       [[:state/assoc-in [:move-task :input] (str (get-in state [:move-task :input]) s)]])

     :move-task/backspace
     (fn [state]
       [[:state/assoc-in [:move-task :input] (backspace (get-in state [:move-task :input]))]])

     :move-task/submit
     (fn [state]
       (let [{:keys [id stage mode options cursor input]} (:move-task state)
             choice (nth options cursor nil)]
         (if (= stage :relation)
           (when choice
             (let [mode (:mode choice)
                   source (browser/cursor-task state)
                   destinations (mapv (fn [t] {:label (str (:summary t) " [" (:id t) "]")
                                                :value (:id t)})
                                      (tasks/move-candidates (:tasks state) source))]
               [[:state/assoc :move-task {:id id :stage :destination :mode mode
                                         :options destinations :cursor 0 :input ""}]]))
           (when-let [destination (if (= :section mode)
                                    (not-empty (str/trim input))
                                    (:value choice))]
             (into [[:state/assoc :move-task nil]]
                   (browser/command :move {:id id mode destination} "Task moved."))))))

     :task/archive
     (fn [state]
       (when-let [id (browser/cursor-id state)]
         (let [neighbour (when (:board? state) (archive-neighbour state))]
           (cond-> (vec (browser/command :archive {:id id :yes true} "Archived."))
             neighbour (update 1 conj [[:tree/reveal-task neighbour]])))))

     :task/edit
     (fn [state]
       (when-let [{:keys [id sourcePath line]} (browser/cursor-task state)]
         (when id
           [[:state/assoc :remove-confirmation nil]
            [:editor/open sourcePath line "Editor launched."]])))

     :task/plan
     (fn [state]
       (when-let [{:keys [id importPath]} (browser/cursor-task state)]
         (when id
           (if importPath
             [[:state/assoc :remove-confirmation nil]
              [:plan/open id]]
             (browser/command :record-create {:id id} "Plan created.")))))

     :new-task/backspace
     (fn [state]
       [[:state/assoc-in [:new-task :input] (backspace (prompt-input state))]])

     :new-task/input
     (fn [state s]
       [[:state/assoc-in [:new-task :input] (str (prompt-input state) s)]])})})
