(ns cormacc.org-tasks.model
  "Pure rules of the org-tasks mod: which project it follows, what an `ot` result
  means, the block's size, and the board's geometry. Which rows, columns and
  cards exist, their order, and what can be archived belong to `ot`. Lengths are
  px at zoom 1."
  (:require [clojure.string :as str]
            [herdr.clj.core :as core]))

;; What shows

(defn live?
  "False while the widget's block is hidden, although the window shows. The app sends
  no command to a hidden copy, so it runs nothing. The popover is in no layout."
  [{:keys [popover host]}]
  (or popover (not (false? (core/node-shown? (:layout host) (:block host))))))

(defn shown? [state]
  (and (live? state) (-> state :host :visible)))

;; Project

(defn toast "The data of a notification." [level body]
  {:title "Org tasks" :body body :level level})

(defn project
  "The project of the focused terminal's folder, an agent's or a shell's, so a tab
  without an agent still shows its tasks: `{:dir}`, with `:machine` for a space on
  another machine, where `ot` then runs. Else `{:reason}`: a mod pane never shows
  a different project's tasks."
  [focus panes spaces]
  (let [pane (when (:pane focus) (first (filter #(= (:pane %) (:pane focus)) panes)))
        ;; A focused layout terminal block or a terminal in a window has no pane:
        ;; its `cwd` and address describe it, and its machine can differ from the
        ;; space's.
        machine (if pane
                  (:machine (first (filter #(= (:id %) (:space focus)) spaces)))
                  (second (re-find #"^(.*?)/" (str (:terminal focus)))))]
    (if (or (nil? focus) (if (:pane focus) (nil? pane) (not (:terminal focus))))
      {:reason "Focus a terminal to show its tasks"}
      (if-let [dir (or (:cwd pane) (:cwd focus))]
        (cond-> {:dir dir} machine (assoc :machine machine))
        {:reason "Terminal folder unknown"}))))

(defn focus-source [focus]
  (or (:pane focus) (:terminal focus)))

;; The same folder on two machines is two projects.
(defn- project-key [{:keys [dir machine reason]}]
  (if dir (str "dir " (js/JSON.stringify [machine dir])) (str "reason " reason)))

(defn settle
  "Should the widget switch from SHOWN to project P? SHOWN has `:dir`, `:machine`
  and `:reason`, the terminal last seen (`:source`) and a pending `:candidate`.
  Returns `{:switch? :memo}`; merge the memo.

  The first project switches at once. So does a project in another terminal than
  the last one seen: that is the user moving focus. Any other change must hold for
  two polls, because a terminal's live folder is its foreground process's and a
  tool command moves it for a moment; a reason, such as a mod pane, is held too."
  [shown p source]
  (let [k (project-key p)
        current (when (or (:dir shown) (some? (:reason shown))) (project-key shown))
        moved? (not= (or source nil) (or (:source shown) nil))
        same? (= k current)
        switch? (and (not same?)
                     (or (nil? current) (boolean (and moved? (:dir p))) (= k (:candidate shown))))]
    {:switch? switch?
     :memo {:source (or source nil) :candidate (when-not (or same? switch?) k)}}))

(defn where
  "The folder of a project, with its machine, or nil."
  [{:keys [dir machine]}]
  (if (and dir machine) (str machine ":" dir) dir))

;; `ot` runs

(def ^:private install-url
  "https://github.com/cormacc/dotagents/blob/main/skills/herdr-orch/references/install-surfaces.md")

;; On another machine the home-installed `ot` is under that machine's $HOME,
;; which this side does not know, so a shell there resolves it. A missing file is
;; reported with a marker line, so it is told apart from a failure inside `ot`,
;; such as a missing `bb`.
(def ^:private missing-marker "org-tasks: ot not installed at ")
(def ^:private remote-script
  (str "p=\"$HOME/.agents/skills/org-tasks/scripts/ot\"; "
       "[ -e \"$p\" ] || { printf '" missing-marker "%s\\n' \"$p\" >&2; exit 127; }; exec \"$p\" \"$@\""))

(defn remote-ot
  "[command args] that run the home-installed `ot` with ARGS on another machine."
  [args]
  ["sh" (into ["-c" remote-script "ot"] args)])

(defn missing-remote
  "The missing path that a `remote-ot` run reported, or nil."
  [{:keys [code stderr]}]
  (when (= 127 code)
    (when-let [line (first (filter #(str/starts-with? % missing-marker) (str/split (str stderr) "\n")))]
      (subs line (count missing-marker)))))

(defn- parse-json [text]
  (try (js/JSON.parse text) (catch :default _ nil)))

(defn- error-message [{:keys [code stdout stderr]}]
  ;; Without TERM, as in a desktop-started app, a colour warning precedes the
  ;; envelope on stderr.
  (let [text (str (if (seq stderr) stderr stdout))
        start (.search text (js/RegExp. "^\\{" "m"))
        envelope (when-not (neg? start) (parse-json (subs text start)))]
    (or (-> envelope :error :message)
        (first (str/split (str/trim (if (seq stderr) stderr (str "exit " code))) "\n")))))

(defn- parse-result [{:keys [missing code stdout stderr] :as result}]
  (if missing
    {:reason (str "ot not installed at " missing ". See " install-url)}
    (let [envelope (when (= 0 code) (parse-json stdout))]
      (cond
        (not= 0 code) {:reason (str "ot failed: " (error-message result))}
        ;; An older `ot`, as on another machine, answers a command that it lacks with
        ;; its help.
        (re-find #"^ot \S+ org-tasks command-line" (str stdout))
        {:reason "ot is too old for this view: update the dotagents checkout on the project's machine"}
        (nil? envelope) (let [head (fn [s] (subs (str/trim (str s)) 0 80))
                              text (if (seq (head stdout)) (head stdout) (head stderr))]
                          {:reason (str "ot returned unreadable output: " (if (seq text) text "(empty)"))})
        (:ok envelope) {:model (:result envelope)}
        :else {:reason (str "ot failed: " (or (-> envelope :error :message) "unknown error"))}))))

(defn parse
  "`{:model}` or `{:reason}` from an `ot ... --format json` run. With PIN, the
  model must be of exactly the pinned root, never of an ancestor."
  [result pin]
  (let [{:keys [model reason] :as parsed} (parse-result result)]
    (if (and pin (or reason (not (:memory model)) (not= (:root model) (:root pin))))
      {:reason (str "Pinned tasks unavailable at " (where {:dir (:root pin) :machine (:machine pin)}) ": "
                    (or reason "task memory missing or root changed"))}
      parsed)))

(defn touches?
  "Did a watch report touch a file that the view reads? A report of the ROOT itself,
  or an empty one, means that anything can have changed."
  [changed root files]
  (or (empty? changed) (boolean (some (set (cons root files)) changed))))

(defn message
  "Why there is no task model to draw, or nil."
  [{:keys [reason model dir] :as state}]
  (cond
    reason reason
    (nil? model) (if dir (str "Loading tasks in " (where state) "…") "Loading tasks…")
    (not (:memory model)) (str "No TASKS.org in " (:folder model))))

;; Presentation data

(defn status-colour
  "Status words in the theme's ANSI colours, matching the terminal palette, so they
  follow light and dark themes. ANSI has no orange, so WAITING takes the theme's
  blocked colour."
  [theme status]
  (case status
    "TODO" (:ansi3 theme)
    "STARTED" (:ansi4 theme)
    "WAITING" (:blocked theme)
    "DONE" (:ansi2 theme)
    "CANCELLED" (:dim theme)
    (:foreground theme)))

(def ^:private hinted-actions
  [["org-tasks.select" "select"]
   ["org-tasks.pin" "pin"]
   ["org-tasks.tree" "list"]
   ["org-tasks.board" "board"]
   ["layout.toggle:org-tasks" "show/hide"]])

(defn hint
  "One key-hint line for the bound actions, or nil when no action is bound."
  [bindings]
  (let [parts (keep (fn [[action text]]
                      (when-let [b (first (filter #(= action (:action %)) bindings))]
                        (str (:keys b) ": " text)))
                    hinted-actions)]
    (when (seq parts) (str/join " / " parts))))

;; Block size

(defn fit-height
  "Whole px for rows HEIGHT logical px tall, with PAD above and below."
  [height pad zoom]
  (+ (js/Math.ceil (/ height (or zoom 1))) (* 2 pad)))

(defn expanded?
  "The widget's block has a weight while it shows the board or the list, and the px of
  its rows while it is compact. The layout keeps the mode, so a restart restores it."
  [layout id]
  (some? (-> (core/find-node layout id) :size :weight)))

(defn- body-weight [layout]
  (or (-> (core/find-node layout "work-body") :size :weight) 1))

(defn height-share
  "The part of the height, 0 to 1, that the expanded block ID takes from the panes."
  [layout id]
  (let [weight (-> (core/find-node layout id) :size :weight)]
    (/ weight (+ weight (body-weight layout)))))

(defn share-weight [layout share]
  (/ (* (body-weight layout) share) (- 1 share)))

(defn saved-share
  "The saved share for a window SHAPE. A board dragged almost shut opens usable."
  [shares shape]
  (min (max (or (get shares shape) 0.5) 0.15) 0.95))

(defn same-share? [a b]
  (< (js/Math.abs (- a b)) 0.001))

;; Board

(def column-min "The narrowest column; a narrower board scrolls sideways." 160)
(def title-height 32)
(def archive-height 48)
(def drag-start "How far a press moves before it is a drag, so a click never moves a card." 5)
(def archive "archive")

(defn column-width [width columns]
  (max (/ width columns) column-min))

(defn drop-target
  "What a release at POINT lands on: a column's status, `archive`, or nil."
  [{:keys [x y]} {:keys [width height]} {:keys [columns scrolled archivable]}]
  (cond
    (or (neg? x) (>= x width) (< y title-height) (>= y height)) nil
    (and archivable (>= y (- height archive-height))) archive
    :else (:status (get columns (js/Math.floor (/ (+ x scrolled) (column-width width (count columns))))))))

(defn arrange
  "COLUMNS with the unconfirmed writes applied: CHANGE gives, for a card's id,
  `{:status}`, `{:archive true}` or nil. A moved card is first in its new column
  until `ot` gives its place."
  [columns change]
  (let [cards (mapcat :cards columns)]
    (mapv (fn [{:keys [status] :as column}]
            {:status status
             :cards (into (filterv #(and (not= status (:status %)) (= status (:status (change (:id %))))) cards)
                          (filter #(let [next (change (:id %))]
                                     (and (not (:archive next)) (= status (or (:status next) status))))
                                  (:cards column)))})
          columns)))

(defn project-id
  "Names the project of the model. Two projects can have cards with the same ids."
  [{:keys [machine model]}]
  (js/JSON.stringify [machine (:root model)]))

(defn write-key [project id]
  (str project " " id))

(defn- pending?
  "A write counts until this copy has a model that was read after its end, since the
  copies read at different times. `:as-of` is the number of writes that had ended
  before the read."
  [{:keys [as-of]} {:keys [left ended]}]
  (or (pos? left) (> ended as-of)))

(defn write-of [{:keys [writes] :as state} id]
  (when-let [write (get writes (write-key (project-id state) id))]
    (when (pending? state write) write)))

(defn- project-writes [{:keys [writes] :as state}]
  (let [project (project-id state)]
    (filter #(= project (:project %)) (vals writes))))

(defn unsettled "The writes of the project that the model does not show." [state]
  (filter #(pending? state %) (project-writes state)))

(defn last-command "The number of the last command of the project." [state]
  (reduce max 0 (map :number (project-writes state))))

(defn columns [{:keys [model writes] :as state}]
  (cond
    (not (and (:memory model) (:columns model))) []
    (empty? writes) (:columns model)
    :else (arrange (:columns model) #(write-of state %))))

;; List

(def row-height 26)

(defn rows
  "XS, the rows of `ot tree` or the cards of `ot board`, as `org-tasks.browser` reads
  tasks. Two tasks can have one id, so the key of a row is its `:id`; `ot` can find only
  a task whose id is its key."
  [xs]
  (mapv (fn [{:keys [id key parentKey] :as row}]
          (assoc row :id key :parentId parentKey :addressable (= id key)))
        xs))

(defn row [{:keys [tasks]} id]
  (first (filter #(= id (:id %)) tasks)))

(defn top-id
  "The id of the top-level task that has the task ID, or is it."
  [state id]
  (if-some [up (:parentId (row state id))]
    (recur state up)
    id))

(defn refusal
  "Why no command can run, on the task ID if there is one, or nil."
  [state id]
  (or (message state)
      (when (some? id)
        (let [task (row state id)]
          (cond
            (nil? task) "The task is no longer in the list"
            (not (:addressable task)) "Another task has the same id, or this one has none, so ot cannot change it")))))

(defn command-args
  "The arguments of the `ot` command CMD with OPTS, the options of its handler. A
  title can start with a dash, so the words come after a `--`."
  [cmd {:keys [id summary] :as opts}]
  (-> (if (= "record-create" cmd) ["record" "create"] [cmd])
      (into (mapcat (fn [[k v]] (if (true? v) [(str "--" k)] [(str "--" k) v])))
            (dissoc opts :id :summary))
      (conj "--")
      (into (filter some? [id summary]))))

(defn at-root
  "ARGS of `ot` for exactly the project ROOT. Without `--root`, `ot` changes a parent
  project when this one is gone."
  [args root]
  (let [[options words] (split-with #(not= "--" %) args)]
    (vec (concat options ["--root" root "--format" "json"] words))))

(defn command-text
  "What a command does, for `Cannot ...`."
  [cmd summary]
  (str (case cmd
         "status" "change the status of"
         "priority" "change the priority of"
         "record-create" "create a plan for"
         cmd)
       " \"" summary "\""))

(defn- amount [n noun]
  (str n " " noun (when (not= 1 n) "s")))

(defn impact
  "What an `ot remove --dry-run` result says that goes with the task."
  [{:keys [subtree uncheckedCriteria inboundBlockers]}]
  (->> [(amount (count subtree) "task")
        (when (seq uncheckedCriteria) (amount (count uncheckedCriteria) "unchecked item"))
        (when (seq inboundBlockers) (amount (count inboundBlockers) "blocker link"))]
       (filter some?)
       (str/join ", ")))

(defn find-card
  "`{:status :card}` of the first card ID in COLUMNS, or nil."
  [columns id]
  (some (fn [{:keys [status cards]}]
          (when-let [card (first (filter #(= id (:id %)) cards))]
            {:status status :card card}))
        columns))
