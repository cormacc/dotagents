(ns cormacc.org-tasks.writes
  "The changes of tasks: one queue of `ot` commands for all copies of the mod, so that a
  change outlives the popover that asked for it. `herdr.clj.core` describes the shared
  state."
  (:require [cormacc.org-tasks.model :as m]))

(defn free?
  "May an event of a card that was drawn for PROJECT still act? A reload can find
  another project before the next draw."
  [state {:keys [id project]}]
  (and (some? id) (= project (m/project-id state)) (not (m/write-of state id))))

(def shared
  "`:queue` holds the `ot` commands that have not ended, each with its `:number` and the
  copy that runs it as `:runner`; `:given` is the last number. `:writes` holds the last
  change of each task, by `write-key`, with the `:number` and the `:cmd` of its last
  command and how many are `:left`. `:ended` counts the commands that have ended, and a
  write has the count at its last end. `:hides` counts how often the widget was hidden, and `:widget-pin` is its pin.
  `:docked` has the `{:project :id}` of the cursor of a popover that gives way to the
  widget."
  {:queue [] :given 0 :writes {} :ended 0 :hides 0 :widget-pin nil :docked nil})

(def ^:private remembered
  "How many ends back a write is kept. Each copy hears of an end within a second, and
  reads again before it shows." 100)

(defn write-card
  "Queue one `ot` write for a card or a row, and draw CHANGE until a reload confirms
  it. A row takes no other write until its own has ended, but changes with `:queues`
  wait for each other. When the write has succeeded, the copy that asked does THEN.
  known-limit: a quit of the app drops the writes that wait."
  [{:keys [writes queue given machine model host] :as state} {:keys [id project] :as card} what args change & [then]]
  (let [pending (m/write-of state id)
        root (:root model)]
    (when (and root
               (or (free? state card)
                   (and (= project (m/project-id state)) (:queues pending) (:queues change))))
      (let [k (m/write-key project id) number (inc given)]
        [[:shared/merge
          {:given number
           ;; A step of the priority leaves a card where an earlier command puts it.
           :writes (assoc writes k (merge (select-keys pending [:status]) change
                                          {:project project :number number :cmd (first args)
                                                  :left (inc (or (:left pending) 0))
                                                  :ended (or (:ended pending) 0)}))
           :queue (conj queue {:number number :key k :project project :what what :args (m/at-root args root)
                               :dir root :machine machine :ot (:ot host) :from (:copy host) :then then})}]]))))

(defn run-writes
  "Start the first write of each project: two that change one file together can lose a
  change. The app drops the result of a run with its copy, as when the layout changes."
  [{:keys [queue host]}]
  (when (:lasting host)
    (let [firsts (map (fn [project] (first (filter #(= project (:project %)) queue)))
                      (distinct (map :project queue)))
          lost (first (filter (fn [{:keys [runner]}] (and runner (not (contains? (:copies host) runner)))) firsts))]
      (if lost
        ;; It changes the queue, so look at the others after it.
        [[:card/written (assoc lost :result {:code 1 :stderr "its widget closed before the end"})]
         [:writes/run]]
        (mapv (fn [request] [:writes/start request]) (remove :runner firsts))))))

(defn start-write [{:keys [queue host]} {:keys [number] :as request}]
  [[:shared/merge {:queue (mapv #(if (= number (:number %)) (assoc % :runner (:copy host)) %) queue)}]
   [:ot/write request]])

(defn card-written [{:keys [writes queue ended]} {:keys [number key project what args from then result]}]
  (let [{:keys [reason model]} (m/parse result nil)
        write (get writes key)
        left (dec (:left write))
        ended (inc ended)]
    (filterv some?
             [[:shared/merge {:queue (filterv #(not= number (:number %)) queue)
                              :ended ended
                              :writes (assoc (into {} (filter (fn [[_ {:keys [left] at :ended}]]
                                                                (or (pos? left) (> at (- ended remembered)))))
                                                   writes)
                                             key
                                             ;; A refused change shows no longer.
                                             (merge (when-not (and reason (zero? left)) write)
                                                    {:project project :number (:number write)
                                                     :left left :ended ended :from from
                                                     :then (cond
                                                             reason nil
                                                             ;; The cursor goes to a new task, and stays on a moved one.
                                                             (contains? #{"create" "move"} (first args))
                                                             [[:state/merge {:reveal {:project project
                                                                                      :id (or (:id model) (:id (:task model)))}}]]
                                                             :else then)}))}]
              (when reason [:host/notify (m/toast "error" (str "Cannot " what ": " reason))])])))

(defn hear-writes
  "React to the writes that have ended since the last time, whichever copy ran them."
  [{:keys [writes ended heard host model] :as state}]
  (when (not= ended heard)
    (let [news (filter #(> (:ended %) (or heard ended)) (vals writes))]
      (concat [[:state/merge {:heard ended}]]
              (mapcat :then (filter #(= (:copy host) (:from %)) news))
              ;; A first read that has not ended can be of the time before.
              (when (or (nil? model) (some #(= (m/project-id state) (:project %)) news))
                [[:project/when-awake [:project/load]]])))))

(def registry
  {:card/write write-card
   :card/written card-written
   :writes/run run-writes
   :writes/start start-write
   :writes/hear hear-writes})
