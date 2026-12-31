(ns cormacc.org-tasks.tree-view
  "The hiccup of the task list and of the details of the task at its cursor, and what the
  board has in common with it: the foot row and the events."
  (:require [clojure.string :as str]
            [cormacc.org-tasks.model :as m]
            [herdr.clj.core :as core]
            [org-tasks.browser :as browser]))

(def ^:private foot-height 28)
(def ^:private side-by-side "The least width with the details beside the list." 900)
(def ^:private list-share 0.45)
(def ^:private clear "#00000000")

;; Rows

(defn- triangle [theme {:keys [id parent]} project expanded]
  [:h-flex {:id (str "triangle-" id) :flex-none true :w 18 :h-full true
            :items-center true :justify-center true
            :on (if parent
                  {:click [[:tree/click {:project project :id id} [:tree/toggle-expansion]]]}
                  {})}
   (when parent
     [:svg {:src (str "mods/org-tasks/chevron-" (if expanded "down" "right") ".svg")
            :size 12 :text-color (:muted theme)}])])

(defn- draw-row
  [{:keys [id status summary priority selected depth progressText blocked] :as row}
   theme project {:keys [cursor expanded busy muted keyboard]}]
  [:h-flex {:view true :id (str "task-" id) :flex-none true :w-full true :h m/row-height :pr 10 :gap 6
            :items-center true :overflow-hidden true
            :border-l 2 :border-color clear
            ;; The keyboard is with the cursor's row, so that the app draws the mark.
            :track-focus (when cursor keyboard) :focus {:border-color (:accent theme)}
            :bg (when cursor (:selected theme)) :hover (if cursor {} {:bg (:hover theme)})
            :opacity (when busy 0.5)
            :on {:click [[:tree/click {:project project :id id}]]}}
   [:h-flex {:flex-none true :h-full true}
    [:div {:flex-none true :w (* 16 depth)}]
    (triangle theme row project expanded)]
   [:div {:flex-none true :text-size 11 :text-color (m/status-colour theme status)} status]
   (when priority [:div {:flex-none true :text-size 11 :text-color (:muted theme)} priority])
   (when selected [:div {:flex-none true :text-color (:accent theme)} "★"])
   [:div {:id (str "summary-" id) :min-w 0 :flex-1 true :truncate true
          :text-color (if muted (:muted theme) (:foreground theme))}
    summary]
   [:h-flex {:flex-none true :gap 8 :text-size 11 :text-color (:muted theme)}
    (when progressText [:div {} progressText])
    (when blocked [:div {} "blocked"])]])

;; A move of the cursor changes two rows, so the others keep their hiccup.
(def ^:private row-hiccup (core/memo draw-row))

(defn- rows [theme project {:keys [visible-tasks expanded selected-id cursor] :as state} keyboard]
  (map-indexed
   (fn [i {:keys [id emphasis] :as row}]
     (row-hiccup row theme project {:cursor (= i cursor) :expanded (contains? expanded id)
                                    :busy (some? (m/write-of state id))
                                    :muted (boolean (and selected-id (not emphasis)))
                                    :keyboard keyboard}))
   visible-tasks))

;; Details

(defn- control [theme id label actions]
  [:div {:id id :flex-none true :px 9 :py 3 :rounded 6 :text-size 12 :bg (:raised theme)
         :border 1 :border-color (:border theme) :text-color (:foreground theme)
         :hover {:bg (:hover theme)} :cursor-pointer true :on {:click actions}}
   label])

(defn- controls [theme {:keys [selected addressable archivable plan]} shown]
  (when addressable
    [:h-flex {:gap 6 :flex-wrap true}
     (control theme "details-select" (if selected "Deselect" "Select") [[:tree/click shown [:task/select]]])
     (control theme "details-edit" "Edit" [[:tree/click shown [:task/edit]]])
     (control theme "details-plan" (if plan "Plan" "Create plan") [[:tree/click shown [:task/plan]]])
     (when archivable (control theme "details-archive" "Archive" [[:tree/click shown [:task/archive]]]))]))

(defn- fact [theme shown i {:keys [label text url]}]
  [:h-flex {:w-full true :gap 10 :items-start true}
   [:div {:flex-none true :w 72 :text-color (:muted theme)} label]
   [:div (merge {:id (str "fact-" i) :min-w 0 :flex-1 true :whitespace-normal true}
                (if url
                  {:text-color (:accent theme) :cursor-pointer true :hover {:text-color (:foreground theme)}
                   :on {:click [[:tree/click shown [:link/open url]]]}}
                  {:text-color (:foreground theme) :on {}}))
    text]])

(defn- draw-details
  [{:keys [id status summary priority tags idPrefix facts markdown] :as task} theme shown]
  [:v-flex {:view true :id "org-tree-task" :w-full true :px 16 :py 12 :gap 10 :text-color (:foreground theme)}
   [:v-flex {:w-full true :gap 10}
    [:div {:id "details-title" :w-full true :whitespace-normal true :text-size 15 :font-semibold true} summary]
    [:h-flex {:gap 8 :flex-wrap true :text-size 11.5 :text-color (:muted theme)}
     [:div {:text-color (m/status-colour theme status)} status]
     (when priority [:div {} (str "Priority " priority)])
     (when (seq tags) [:div {} (str/join " " tags)])
     (when idPrefix [:div {} idPrefix])]
    (controls theme task shown)
    (when (seq facts)
      [:v-flex {:w-full true :gap 3 :text-size 12} (map-indexed #(fact theme shown %1 %2) facts)])]
   (when (seq markdown)
     [:v-flex {:w-full true :pt 10 :border-t 1 :border-color (:border theme)}
      [:markdown {:id (str "body-" id) :text markdown :selectable true
                  :on {:link-click [[:tree/click shown [:link/open [:event/value]]]]
                       :selection-change [[:tree/select-text [:event/value]]]}}]])])

(def ^:private details-hiccup (core/memo draw-details))

(defn- details [theme project {:keys [details-scroll selected-id] :as state} handle]
  [:div {:id "org-tree-details" :relative true :flex-1 true :min-w 0 :min-h 0
         :scroll-y {:mode "hover" :handle handle}}
   ;; What `:details/scroll` shows.
   [:div {:absolute true :left 0 :top details-scroll :w 1 :h 1}]
   (when-let [task (browser/cursor-task state)]
     (details-hiccup task theme {:project project :id (:id task) :selected selected-id}))])

;; Foot

(def ^:private key-hints
  "jk move   Enter fold   hl status   Shift+arrows priority   s select   n N new   r retitle   m place   D remove   A archive   e edit   p plan   P U publish   J issues   b board   Esc close")

(defn foot
  "What the foot row asks, else HINTS."
  [theme {:keys [new-task move-task remove-confirmation]} input hints]
  [:h-flex {:id "org-tree-foot" :flex-none true :w-full true :h foot-height :px 10 :gap 8 :items-center true
            :overflow-hidden true :border-t 1 :border-color (:border theme)
            :text-size 11.5 :text-color (:muted theme)}
   (let [line (fn [colour text] [:div {:id "org-tree-line" :min-w 0 :truncate true :text-color colour} text])]
     (cond
       new-task
       (list [:div {:flex-none true :text-color (:foreground theme)} (:label new-task)]
             [:input {:state input :flex-1 true :h 22 :px 6 :rounded 5 :border 1 :border-color (:accent theme)
                      :bg (:background theme) :text-size 12 :text-color (:foreground theme)}]
             [:div {:flex-none true} "Enter saves, Esc cancels"])

       (:task-id remove-confirmation)
       (line (:blocked theme)
             (str "Remove \"" (:summary remove-confirmation) "\": " (:impact remove-confirmation)
                  "? D or Enter removes, Esc cancels"))

       move-task
       (line (:foreground theme)
             (str "Move \"" (:summary move-task) "\": choose a place with j and k, then b before, a after or i inside. Esc cancels"))

       :else (line (:muted theme) hints)))])

(defn events
  "The events of the view of the list or the board."
  [{:keys [selected-id lost remove-confirmation] :as state}]
  {:size-change [[:board/size [:event/size]]]
   ;; Not `:keyboard/take`: after a press, the app gives the keyboard to its window. A
   ;; selection of text ends in a click too.
   :click [[:state/merge {:wants-keyboard true}]]
   :key-down [[:tree/key {:project (m/project-id state) :lost lost :selected selected-id
                          :asks (when (:task-id remove-confirmation) (:number remove-confirmation))}
               [:event/key] [:event/held]]]})

(defn tree
  "The list with the row TITLE above it."
  [{:keys [theme]} {:keys [size visible-tasks popover] :as state} {:keys [keyboard input rows-scroll details-scroll]} title]
  (let [message (m/message state)
        empty (or message (empty? visible-tasks))
        {:keys [width height]} (or size {:width 0 :height 0})
        wide (>= width side-by-side)
        project (m/project-id state)]
    [:v-flex {:id "org-tree" :size-full true :overflow-hidden true :text-size 12.5
              :bg (when popover (:popover theme)) :text-color (:foreground theme)
              ;; Without a row at the cursor, the keyboard is here.
              :track-focus (when empty keyboard)
              :on (events state)}
     title
     (if empty
       [:div {:id "org-tree-empty" :flex-1 true :px 10 :text-color (:muted theme)}
        (or message "No tasks. Press n to make one.")]
       [(if wide :h-flex :v-flex) {:id "org-tree-body" :flex-1 true :min-h 0 :w-full true :items-stretch true
                                   :border-t 1 :border-color (:border theme)}
        [:v-flex {:id "org-tree-rows" :flex-none true :min-w 0
                  :w (if wide (* list-share width) width)
                  :h (if wide "100%" (* list-share (- height m/title-height foot-height)))
                  :scroll-y {:mode "hover" :handle rows-scroll}}
         (rows theme project state keyboard)]
        [:div {:flex-none true :bg (:border theme) :w (if wide 1 "100%") :h (if wide "100%" 1)}]
        (details theme project state details-scroll)])
     (foot theme state input key-hints)]))
