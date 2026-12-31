(ns cormacc.org-tasks.view
  "The hiccup of the org-tasks mod: pure functions of the state and of the
  environment (`herdr.clj.core/environment` and `cormacc.org-tasks.effects/environment`)."
  (:require [clojure.string :as str]
            [cormacc.org-tasks.actions :as actions]
            [cormacc.org-tasks.model :as m]
            [cormacc.org-tasks.tree-view :as tree-view]
            [herdr.clj.core :as core]
            [org-tasks.browser :as browser]))

(defn- title-control [{:keys [theme]} id label tooltip actions & [active]]
  [:div {:id id :flex-none true :px 6 :rounded 5 :cursor-pointer true
         :bg (when active (:selected theme))
         :text-color (if active (:foreground theme) (:muted theme))
         :hover {:bg (:hover theme) :text-color (:foreground theme)}
         :tooltip tooltip :on {:click actions}}
   label])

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
        (title-control env "org-tasks-mode" "Expand" "Show the board or the list"
                       ;; The rows around it answer a click too.
                       [[:event/stop] [:view/open]])]
       (compact-lines theme state)]]]))

;; Board

(def ^:private title-line 17)
(def ^:private title-lines 3)
;; Every card has this row, so that the hover controls in it never move a card.
(def ^:private facts-height 20)

(def ^:private key-hints
  "jk hl card   HL move it   Shift+arrows priority   Enter show in list   s select   n N new   r retitle   A archive   e edit   p plan   P U publish   b list   Esc close")

(defn- control [theme id label action]
  [:div {:id id :flex-none true :px 6 :py 1 :rounded 5 :text-size 11 :bg (:popover theme)
         :border 1 :border-color (:border theme) :text-color (:muted theme)
         :hover {:bg (:hover theme) :text-color (:foreground theme)} :cursor-pointer true
         ;; Without its press, the board gets no click.
         :on {:mouse-down [[:event/stop]] :click [action [:state/merge {:wants-keyboard true}]]}}
   label])

(defn- draw-card
  "KEYBOARD is the board's keyboard focus if the card is the current one, so that the app
  draws its border."
  [{:keys [id key summary priority tags] :as card} theme project faded controls keyboard]
  ;; No `:replicant/key`: Replicant 2026.07.1 keeps the old content of a keyed
  ;; node that moves and changes in one update, as a card does that gets a
  ;; higher priority, and it does not end on a repeated key.
  [:v-flex {:view true :id (str "card-" key) :flex-none true :w-full true :px 9 :py 7 :gap 4 :rounded 7
            :bg (if keyboard (:selected theme) (:surface theme)) :border 1 :border-color (:border theme)
            :track-focus keyboard :focus {:border-color (:accent theme)}
            :opacity (when faded 0.5)
            :on {:mouse-down [[:card/press {:id id :summary summary :project project} [:event/pointer]]]
                 :click [[:card/click {:project project :id key}]]
                 :hover [[:card/hover id [:event/value]]]}}
   [:h-flex {:w-full true :gap 4 :items-start true :line-height (str title-line "px")}
    (when (:selected card) [:div {:flex-none true :text-color (:accent theme)} "★"])
    [:div {:id (str "title-" key) :flex-1 true :min-w 0
           :max-h (* title-line title-lines) :overflow-hidden true
           :text-color (:foreground theme) :tooltip summary}
     summary]]
   [:h-flex {:h facts-height :w-full true :gap 6 :items-center true :overflow-hidden true
             :text-size 11 :text-color (:muted theme)}
    (when priority [:div {:flex-none true} priority])
    (when (seq tags) [:div {:min-w 0 :truncate true} (str/join " " tags)])
    (when (:progressText card) [:div {:flex-none true} (:progressText card)])
    (when (:blocked card) [:div {:flex-none true :text-color (:blocked theme)} "blocked"])
    (when controls [:div {:flex-1 true}])
    (when (and controls (not (:selected card)))
      (control theme (str "select-" id) "Select" [:card/select {:id id :summary summary :project project}]))
    (when (and controls (:archivable card))
      (control theme (str "archive-" id) "Archive" [:card/archive {:id id :summary summary :project project}]))]])

;; A move of the pointer changes one or two cards, so the others keep their hiccup.
(def ^:private card-hiccup (core/memo draw-card))

(defn- card-view [theme project {:keys [drag hovered] :as state} keyboard {:keys [id key] :as card}]
  (let [busy (some? (m/write-of state id))
        dragging (some? (:at drag))]
    (card-hiccup card theme project
                 (or busy (and dragging (= id (:id drag))))
                 (boolean (and id (= id hovered) (not busy) (not dragging)))
                 (when (= key (browser/cursor-id state)) keyboard))))

(defn- column-view [theme project {:keys [drag] :as state} keyboard width scroll {:keys [status cards]}]
  [:v-flex {:view true :id (str "column-" status) :flex-none true :w width :h-full true
            :bg (when (= status (:over drag)) (:selected theme))}
   [:h-flex {:flex-none true :h 28 :px 10 :gap 6 :items-center true :text-size 11.5 :font-medium true}
    [:div {:text-color (m/status-colour theme status)} status]
    [:div {:text-color (:muted theme)} (str (count cards))]]
   [:v-flex {:id (str "cards-" status) :flex-1 true :min-h 0 :px 6 :pb 8 :gap 6
             :scroll-y {:mode "hover" :handle scroll}}
    (map #(card-view theme project state keyboard %) cards)]])

(defn- title-row
  "The first row of the expanded widget and of the popover."
  [{:keys [theme] :as env} {:keys [mode model pin machine popover] :as state}]
  ;; The project of this draw, for the controls that act on it.
  (let [on-project (fn [action] [[:tree/click {:project (m/project-id state)} action]])]
    [:h-flex {:id "org-tasks-title-row" :flex-none true :h m/title-height :px 10 :gap 8
              :items-center true :text-size 11.5 :text-color (:muted theme)}
     [:div {:min-w 0 :flex-1 true :truncate true}
      (str (or (:title model) "Tasks") (when machine (str " on " machine)))]
     (if popover
       (list (title-control env "org-tasks-dock" "Dock" "Show the list in the widget" [[:popover/dock "tree"]])
             (title-control env "org-tasks-close" "Close" "Close the list" [[:popover/close]]))
       (list (title-control env "org-tasks-tree" "List" "Show the task list" [[:view/open "tree"]] (= "tree" mode))
             (title-control env "org-tasks-board" "Board" "Show the kanban board" [[:view/open "board"]] (= "board" mode))
             (title-control env "org-kanban-pin" (if pin "Pinned" "Following")
                            (if pin
                              (str "Pinned to " (m/where state) ". Click to follow the focused terminal.")
                              "Click to pin this project.")
                            (on-project [:project/toggle-pin]))
             (when (= "tree" mode)
               (title-control env "org-tasks-pop-out" "Pop out" "Show the list in a dialog" (on-project [:popover/toggle])))
             (title-control env "org-tasks-mode" "Collapse" "Show the selected task only" [[:view/collapse]])))]))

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

(defn- board
  [{:keys [theme] :as env} {:keys [drag size visible-tasks] :as state} {:keys [scroll column-scrolls keyboard input]}]
  (let [message (m/message state)
        columns (m/columns state)
        width (m/column-width (or (:width size) 0) (max 1 (count columns)))
        archive (and (:at drag) (-> (m/find-card columns (:id drag)) :card :archivable))
        over (= m/archive (:over drag))]
    [:v-flex {:id "org-kanban" :relative true :size-full true :overflow-hidden true :text-size 12.5
              ;; Without a current card, the keyboard is here.
              :track-focus (when (or message (empty? visible-tasks)) keyboard)
              :on (cond-> (tree-view/events state)
                    ;; Only a drag needs the pointer, which moves all the time.
                    drag (assoc :window-mouse-move [[:board/move [:board/pointer]]]
                                :window-mouse-up [[:board/release [:board/pointer]]]))}
     (title-row env state)
     (if message
       [:div {:flex-1 true :px 10 :text-color (:muted theme)} message]
       ;; The handle can show only a child, so the columns are children of the scroll area.
       [:h-flex {:id "org-kanban-columns" :flex-1 true :min-h 0 :w-full true :items-stretch true
                 :scroll-x {:handle scroll}}
        (map #(column-view theme (m/project-id state) state keyboard width %1 %2) column-scrolls columns)])
     (if archive
       [:h-flex {:id "org-kanban-archive" :flex-none true :h m/archive-height :w-full true
                 :items-center true :justify-center true :border-t 1 :border-color (:border theme)
                 :bg (if over (:selected theme) (:raised theme))
                 :text-color (if over (:foreground theme) (:muted theme))}
        "Archive"]
       (tree-view/foot theme state input key-hints))
     (when (:at drag) (ghost theme state))]))

(defn widget [env {:keys [mode] :as state} system]
  (case mode
    "tree" (tree-view/tree env state system (title-row env state))
    "board" (board env state system)
    (compact env state)))

(defn button
  "The tab-row button that expands the widget to its board."
  [{:keys [theme size shown view]}]
  (core/tab-button theme {:id "org-kanban-button" :label "Board" :tooltip "Org tasks board"
                          :icon "mods/org-tasks/board.svg"
                          :active (and shown (some? (:weight size)) (= "board" view))
                          :actions [[:host/run "org-tasks.board"]]}))
