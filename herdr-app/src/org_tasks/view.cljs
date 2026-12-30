(ns org-tasks.view
  "The hiccup of the org-tasks mod, for `gpui.replicant`: pure functions of the
  state and of `org-tasks.effects/environment`."
  (:require [clojure.string :as str]
            [gpui.replicant :as gpui]
            [org-tasks.actions :as actions]
            [org-tasks.model :as m]))

(defn- mode-control [{:keys [theme]} {:keys [expanded]}]
  [:div {:id "org-tasks-mode" :flex-none true :px 6 :rounded 5 :cursor-pointer true
         :text-color (:muted theme) :hover {:bg (:hover theme) :text-color (:foreground theme)}
         :tooltip (if expanded "Show the selected task only" "Show the kanban board")
         ;; The rows around it answer a click too.
         :on {:mouse-down [[:event/stop]]
              :click [[:host/run "org-tasks.board"]]}}
   (if expanded "Collapse" "Expand")])

;; Compact rows

(defn- muted [theme text]
  [:div {:flex-none true :text-color (:muted theme)} text])

(defn- task-row [theme {:keys [role id status label current token]}]
  [:h-flex {:id (str "row-" role "-" id) :w-full true :gap 8}
   [:h-flex {:gap 6 :min-w 0 :flex-1 true}
    (when (contains? #{"started" "next"} role) (muted theme "..."))
    [:div {:flex-none true :text-color (m/status-colour theme status)} status]
    [:div {:truncate true :text-color (if current (:foreground theme) (:muted theme))} label]]
   (when (some? token) (muted theme token))])

(defn- counts-row [theme {:keys [total counts]}]
  [:h-flex {:gap 4}
   (muted theme (str total " tasks" (when (seq counts) ":")))
   (map-indexed (fn [i {:keys [count status]}]
                  (list (muted theme (str (when (pos? i) "/ ") count))
                        [:div {:text-color (m/status-colour theme status)} status]))
                counts)])

(defn- compact-lines [theme {:keys [model] :as state}]
  (let [{:keys [selection rows]} model
        line (fn [text] [:div {:truncate true :text-color (:muted theme)} text])]
    (if-let [message (m/message state)]
      [:div {:text-color (:muted theme)} message]
      (case selection
        "selected" (for [{:keys [role summary] :as row} rows]
                     (if (= "parent" role) (line (str "Parent: " summary)) (task-row theme row)))
        "stale" (line (str "Stale selection: " (:selectedId model)))
        (counts-row theme model)))))

(defn- compact [{:keys [theme] :as env} {:keys [pin model] :as state}]
  (let [location (when pin (m/where state))
        key-hint (m/hint (:keys env))]
    [:v-flex {:id "org-tasks" :size-full true :px 12 :py actions/pad-y :text-size 12 :overflow-hidden true}
     ;; This column keeps its natural height, so its size is what the block needs.
     [:v-flex {:id "org-tasks-rows" :flex-none true :w-full true :gap 2
               :on {:size-change [[:rows/fit [:event/height]]]}}
      [:h-flex {:id "org-tasks-pin" :w-full true :gap 8 :text-color (:muted theme)
                :on {:click [[:host/run "org-tasks.pin"]]}}
       [:div {:flex-none true} (if pin "Pinned" "Following")]
       (when location [:div {:min-w 0 :truncate true :tooltip location} location])]
      [:v-flex {:id "org-tasks-selection" :w-full true :gap 2
                :on {:click [[:host/run "org-tasks.select"]]}}
       ;; The key hint shares the title row, so it costs no row of its own. The
       ;; title truncates first.
       [:h-flex {:id "org-tasks-title" :w-full true :gap 8 :text-size 11}
        [:div {:min-w 0 :flex-1 true :truncate true :text-color (:dim theme)} (or (:title model) "Tasks")]
        (when key-hint [:div {:id "org-tasks-hint" :flex-none true :text-color (:muted theme)} key-hint])
        (mode-control env state)]
       (compact-lines theme state)]]]))

;; Board

(def ^:private title-line 17)
(def ^:private title-lines 3)
;; Every card has this row, so that the hover controls in it never move a card.
(def ^:private facts-height 20)

(defn- control [theme id label action]
  [:div {:id id :flex-none true :px 6 :py 1 :rounded 5 :text-size 11 :bg (:popover theme)
         :border 1 :border-color (:border theme) :text-color (:muted theme)
         :hover {:bg (:hover theme) :text-color (:foreground theme)} :cursor-pointer true
         :on {:mouse-down [[:event/stop]] :click [action]}}
   label])

(defn- draw-card [{:keys [id summary priority tags] :as card} theme faded controls]
  ;; No `:replicant/key`: Replicant 2026.07.1 keeps the old content of a keyed
  ;; node that moves and changes in one update, as a card does that gets a
  ;; higher priority, and it does not end on a repeated key.
  [:v-flex {:view true :id (str "card-" id) :flex-none true :w-full true :px 9 :py 7 :gap 4 :rounded 7
            :bg (:surface theme) :border 1
            :border-color (if (:selected card) (:accent theme) (:border theme))
            :opacity (when faded 0.5)
            :on {:mouse-down [[:card/press card [:event/pointer]]]
                 :hover [[:card/hover id [:event/value]]]}}
   [:div {:id (str "title-" id) :w-full true :line-height (str title-line "px")
          :max-h (* title-line title-lines) :overflow-hidden true
          :text-color (:foreground theme) :tooltip summary}
    summary]
   [:h-flex {:h facts-height :w-full true :gap 6 :items-center true :overflow-hidden true
             :text-size 11 :text-color (:muted theme)}
    (when priority [:div {:flex-none true} priority])
    (when (seq tags) [:div {:min-w 0 :truncate true} (str/join " " tags)])
    (when (:progressText card) [:div {:flex-none true} (:progressText card)])
    (when (:blocked card) [:div {:flex-none true :text-color (:blocked theme)} "blocked"])
    (when controls [:div {:flex-1 true}])
    (when (and controls (not (:selected card)))
      (control theme (str "select-" id) "Select" [:card/select card]))
    (when (and controls (:archivable card))
      (control theme (str "archive-" id) "Archive" [:card/archive card]))]])

;; A move of the pointer changes one or two cards, so the others keep their hiccup.
(def ^:private card-hiccup (gpui/memo draw-card))

(defn- card-view [theme {:keys [drag hovered] :as state} {:keys [id] :as card}]
  (let [busy (some? (m/write-of state id))
        dragging (some? (:at drag))]
    (card-hiccup card theme
                 (or busy (and dragging (= id (:id drag))))
                 (boolean (and id (= id hovered) (not busy) (not dragging))))))

(defn- column-view [theme {:keys [drag] :as state} width {:keys [status cards]}]
  [:v-flex {:view true :id (str "column-" status) :flex-none true :w width :h-full true
            :bg (when (= status (:over drag)) (:selected theme))}
   [:h-flex {:flex-none true :h 28 :px 10 :gap 6 :items-center true :text-size 11.5 :font-medium true}
    [:div {:text-color (m/status-colour theme status)} status]
    [:div {:text-color (:muted theme)} (str (count cards))]]
   [:v-flex {:id (str "cards-" status) :flex-1 true :min-h 0 :px 6 :pb 8 :gap 6 :scroll-y {:mode "hover"}}
    (map #(card-view theme state %) cards)]])

(defn- board-title [{:keys [theme] :as env} {:keys [model pin machine] :as state}]
  [:h-flex {:flex-none true :h m/title-height :px 10 :gap 8 :items-center true :text-size 11.5
            :text-color (:muted theme)}
   [:div {:min-w 0 :flex-1 true :truncate true}
    (str (or (:title model) "Board") (when machine (str " on " machine)))]
   [:div {:id "org-kanban-pin" :flex-none true :px 6 :rounded 5 :cursor-pointer true
          :text-color (if pin (:foreground theme) (:muted theme)) :hover {:bg (:hover theme)}
          :tooltip (if pin
                     (str "Pinned to " (m/where state) ". Click to follow the focused terminal.")
                     "Click to pin this project.")
          :on {:click [[:project/toggle-pin]]}}
    (if pin "Pinned" "Following")]
   (mode-control env state)])

(defn- ghost
  "The dragged title, beside the pointer on the side that has more room: the block
  clips what goes past its edge."
  [theme {:keys [size drag]}]
  (let [{:keys [width height]} size
        {:keys [x y]} (:at drag)
        left (< x (/ width 2))
        top (< y (/ height 2))]
    [:div {:id "org-kanban-ghost" :absolute true
           :left (when left (+ x 10)) :right (when-not left (+ (- width x) 10))
           :top (when top (+ y 10)) :bottom (when-not top (+ (- height y) 10))
           :max-w 220 :px 9 :py 5 :rounded 7 :truncate true :bg (:popover theme)
           :border 1 :border-color (:accent theme) :text-color (:foreground theme)}
     (:summary drag)]))

(defn- board [{:keys [theme] :as env} {:keys [drag size] :as state} scroll]
  (let [message (m/message state)
        columns (m/columns state)
        width (m/column-width (or (:width size) 0) (max 1 (count columns)))
        archive (and (:at drag) (-> (m/find-card state (:id drag)) :card :archivable))
        over (= m/archive (:over drag))]
    [:v-flex {:id "org-kanban" :relative true :size-full true :overflow-hidden true :text-size 12.5
              :on (cond-> {:size-change [[:board/size [:event/size]]]}
                    ;; Only a drag needs the pointer, which moves all the time.
                    drag (assoc :window-mouse-move [[:board/move [:event/pointer]]]
                                :window-mouse-up [[:board/release [:event/pointer]]]))}
     (board-title env state)
     (if message
       [:div {:px 10 :text-color (:muted theme)} message]
       [:div {:id "org-kanban-columns" :flex-1 true :min-h 0 :w-full true :scroll-x {:handle scroll}}
        [:h-flex {:h-full true :items-stretch true}
         (map #(column-view theme state width %) columns)]])
     (when archive
       [:h-flex {:id "org-kanban-archive" :flex-none true :h m/archive-height :w-full true
                 :items-center true :justify-center true :border-t 1 :border-color (:border theme)
                 :bg (if over (:selected theme) (:raised theme))
                 :text-color (if over (:foreground theme) (:muted theme))}
        "Archive"])
     (when (:at drag) (ghost theme state))]))

(defn widget [env state scroll]
  (if (:expanded state)
    (board env state scroll)
    (compact env state)))

(defn failure [{:keys [theme]} error]
  [:div {:px 12 :py actions/pad-y :text-size 12 :text-color (:muted theme)}
   (str "The tasks view failed: " (or (.-message error) error))])

;; Button

;; The tabs' height, so that the button lines up with them at the row's foot.
(def ^:private tab-height 35)

(defn button
  "The tab-row button that expands the widget to its board. It has the look of the
  Files and Changes buttons beside it (`panelButton` in the shipped sheet-tabs)."
  [{:keys [theme size shown]}]
  (let [on (and shown (some? (:weight size)))]
    [:h-flex {:size-full true :items-end true}
     [:h-flex {:h tab-height :items-center true}
      [:h-flex {:id "org-kanban-button" :h 28 :px 9 :gap 6 :flex-none true :items-center true :rounded 7
                :accessibility-label "Board" :tooltip "Org tasks board" :text-size 12.5
                :bg (when on (:selected theme)) :text-color (if on (:foreground theme) (:muted theme))
                :hover {:bg (:hover theme)}
                :on {:mouse-down [[:event/stop]]
                     :click [[:host/run "org-tasks.board"]]}}
       [:svg {:src "mods/org-tasks/board.svg" :size 14}]
       "Board"]]]))
