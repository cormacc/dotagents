(ns org-tasks.tui
  "Shared standalone and embedded terminal UI for `ot`.

  The interactive program is run through charm.clj so JLine owns raw-mode
  input, key decoding, window-size messages, rendering, and terminal cleanup.
  Standalone stdout holds one final org-tasks/v1 selected-task envelope;
  embedded mode emits no stdout payload. While Charm owns its system terminal,
  System/out is temporarily pointed at System/err so renderer control sequences
  go to the user's terminal stream rather than captured stdout."
  (:refer-clojure :exclude [run!])
  (:require [babashka.fs :as fs]
            [charm.message :as msg]
            [charm.program :as program]
            [charm.render.core :as render]
            [charm.style.core :as style]
            [charm.terminal :as term]
            [clojure.string :as str]
            [org-tasks.board :as board]
            [org-tasks.compact :as compact]
            [org-tasks.styling :as styling]
            [org-tasks.task :as task]
            [org-tasks.output :as out]
            [org-tasks.tui.dispatch :as dispatch]
            [org-tasks.tui.tasks :as tasks]
            [org-tasks.tui.embedding :as embedding]
            ;; Charm owns the terminal program loop; nexus owns event
            ;; dispatch. Each charm event is turned into nexus actions
            ;; (see `org-tasks.tui.dispatch`) that expand to effects against
            ;; a per-event store (see `update-fn`).
            [nexus.core :as nexus]))

(def ^:dynamic *interactive-terminal?*
  (fn [] (boolean (System/console))))

(defn interactive-terminal? [] (*interactive-terminal?*))

(defn- strip-ansi [s]
  (style/strip-ansi (str s)))

(defn- text-width [s]
  (style/string-width (strip-ansi s)))

(defn- crop [n s]
  (if (pos? n)
    (style/truncate (str s) n :tail (if (< n 4) "" "..."))
    ""))

(defn- pad-right [n s]
  (let [s (crop n s)
        w (text-width s)]
    (str s (apply str (repeat (max 0 (- n w)) " ")))))

(defn- blank-lines [n]
  (repeat (max 0 n) ""))

(defn- fit-lines [lines n]
  (take n (concat lines (blank-lines n))))

(defn- split-at-width [width s]
  (let [s (str s)
        width (max 1 width)]
    (loop [idx 0 last-good 0]
      (cond
        (>= idx (count s)) [s ""]
        (> (text-width (subs s 0 (inc idx))) width)
        (let [n (max 1 last-good)]
          [(subs s 0 n) (subs s n)])
        :else
        (recur (inc idx) (inc idx))))))

(defn- wrap-plain-line [width line]
  (let [line (strip-ansi line)
        width (max 1 width)]
    (loop [remaining line acc []]
      (if (<= (text-width remaining) width)
        (conj acc remaining)
        (let [[chunk rest-line] (split-at-width width remaining)]
          (recur rest-line (conj acc chunk)))))))

(defn- wrap-lines [width lines]
  (mapcat (fn [line]
            (let [parts (str/split-lines (str line))]
              (if (seq parts)
                (mapcat #(wrap-plain-line width %) parts)
                [""])))
          lines))

(defn- styled
  "Charm-backed styling for the TUI render path. The bling-backed
  `org-tasks.styling` namespace serves `--format text` CLI output; the two
  stacks are intentionally separate (different terminal backends) but share
  the colour definitions in `styling/palette-256`."
  [state text & opts]
  (if (:color? state true)
    (apply style/styled text opts)
    text))

(defn- palette-fg
  "Charm ANSI-256 colour for a `styling/palette-256` key."
  [k]
  (style/ansi256 (get styling/palette-256 k)))

(def ^:private accent-color (palette-fg :cyan))
(def ^:private message-color (palette-fg :yellow))
(def dim-color (palette-fg :gray))
(def ^:private muted-color (palette-fg :muted))

(def ^:private status-colors
  "Per-status charm colours derived from the shared CLI palette."
  (update-vals styling/status-palette palette-fg))

(def ^:private priority-colors
  "Per-priority charm colours derived from the shared CLI palette."
  (update-vals styling/priority-palette palette-fg))

(defn- selected-tree-ids
  "IDs of the selected task and its descendants; nil without a selection."
  [{:keys [tasks selected-id]}]
  (when (and selected-id (some #(= selected-id (:id %)) tasks))
    (let [children (group-by :parentId tasks)]
      (loop [acc #{} pending [selected-id]]
        (if-let [[id & more] (seq pending)]
          (recur (conj acc id) (into (vec more) (map :id (children id))))
          acc)))))

(defn task-line [state task idx]
  (let [children? (some #(= (:id task) (:parentId %)) (:tasks state))
        cursor? (= idx (:cursor state))
        selected? (= (:id task) (:selected-id state))
        ;; As in the compact view, the selected tree keeps the default
        ;; foreground and other rows use the theme's muted colour. Without a
        ;; selection every row keeps the default foreground.
        tree (if (contains? state :selected-tree) (:selected-tree state) (selected-tree-ids state))
        mark (if cursor? ">" " ")
        sel (if selected? "★" " ")
        local (if (:local task) "⊠" " ")
        coll (if children? (if (contains? (:expanded state) (:id task)) "▼" "▶") "•")
        ;; Indent by tree depth (parentId chain), not org :level: imported plan
        ;; children keep their plan-file level, which is shallower than their
        ;; TASKS.org parent, so :level would render them left of the parent.
        depth (or (get-in state [:depths (:id task)])
                  (max 0 (dec (:level task 1))))
        indent (apply str (repeat (* 2 depth) " "))
        issues (when (seq (:linkedIssues task)) (str " J" (count (:linkedIssues task))))
        prio (:priority task)
        prio-token (when prio (str "[#" prio "]"))
        prefix (format "%s%s%s %s%s " mark sel local indent coll)
        status-cell (format "%-9s" (:status task))
        id-cell (format " %-8s " (task/id-prefix (:id task)))
        tail (str (or (:summary task) "") (or issues ""))
        emphasis? (or cursor? selected?)
        row-style (cond
                    cursor? [:fg accent-color :bold true]
                    selected? [:bold true]
                    (and tree (not (contains? tree (:id task)))) [:fg muted-color])
        paint #(if row-style (apply styled state % row-style) %)
        ;; Every row colours the status and priority tokens exactly like
        ;; `ot list` does (shared palettes; see `styling/palette-256`); the
        ;; row style marks cursor, selection, locality and completion.
        token (fn [text color]
                (if color (styled state text :fg color :bold emphasis?) (paint text)))]
    (str (paint prefix)
         (token status-cell (status-colors (:status task)))
         (paint id-cell)
         (when prio-token
           (str (token prio-token (priority-colors prio)) (paint " ")))
         (paint tail))))

(defn detail-lines [task]
  (if task
    (remove nil?
            [(str (:status task) " " (or (:priority task) "") " " (:summary task))
             (str "id: " (:id task))
             (str "source: " (:sourcePath task) ":" (:line task))
             (when (:importPath task) (str "plan: " (or (:importRaw task) (:importPath task))))
             (when (seq (:linkedIssues task)) (str "issues: " (str/join ", " (:linkedIssues task))))
             (when (seq (:blockedBy task)) (str "blocked by: " (str/join ", " (:blockedBy task))))
             (when (:handoff task) (str "handoff: " (:handoff task)))
             ""
             (:description task)])
    ["No tasks found." "Press n to create a task or Esc to exit."]))

(def ^:private detail-meta-prefixes
  ["id:" "source:" "plan:" "issues:" "blocked by:" "handoff:"])

(defn- detail-meta-line? [line]
  (some #(str/starts-with? line %) detail-meta-prefixes))

(defn- detail-lines-styled [state lines]
  (let [[title & rest-lines] lines]
    (cons (styled state title :fg accent-color :bold true)
          (map (fn [line]
                 (if (detail-meta-line? line)
                   (styled state line :fg dim-color)
                   line))
               rest-lines))))

(defn- prompt-line [state]
  (when-let [{:keys [label input]} (:new-task state)]
    (styled state (str label ": " input "█") :fg message-color :bold true)))

(defn- view-dimensions [state]
  (let [content-w (tasks/content-width state)
        pane-h (tasks/viewport-height state)
        ;; Stack the detail pane below the tree when the terminal is too
        ;; narrow for two useful columns, or in portrait orientation
        ;; (width < height), where vertical space is the abundant axis.
        ;; `tasks/stacked-layout?` owns the rule so scroll math agrees.
        stacked? (tasks/stacked-layout? state)
        tree-h (tasks/tree-pane-height state)
        gap-w 3
        tree-w (if stacked? content-w (max 40 (quot (- content-w gap-w) 2)))
        detail-w (if stacked? content-w (max 20 (- content-w tree-w gap-w)))]
    {:content-w content-w
     :pane-h pane-h
     :tree-h tree-h
     :stacked? stacked?
     :tree-w tree-w
     :detail-w detail-w}))

(defn scrollbar
  "A column of `height` cells showing a viewport of `visible` lines at
  `offset` into `total` lines: a thumb on a track, or blanks when everything
  fits. Returns `[kind char]` pairs, `kind` being `:thumb`, `:track` or `nil`."
  [total visible offset height]
  (if (or (<= total visible) (< height 1))
    (repeat height [nil " "])
    (let [thumb (max 1 (min height (Math/round (double (/ (* visible height) total)))))
          span (- total visible)
          start (Math/round (double (/ (* (min (max 0 offset) span) (- height thumb)) span)))]
      (for [i (range height)]
        (if (< (dec start) i (+ start thumb)) [:thumb "┃"] [:track "│"])))))

(defn- with-scrollbar
  "Pad each of `lines` to `width - 1` columns and end it with its scrollbar
  cell. The thumb uses the default foreground; the track is dim."
  [state width lines bar]
  (map (fn [line [kind ch]]
         (str (pad-right (max 0 (dec width)) line)
              (if (= kind :track) (styled state ch :fg dim-color) ch)))
       lines bar))

(defn- scrolled-body
  "`height` lines of `lines` from `offset`, clamped so the last page stays
  full, with a scrollbar in the last of `width` columns."
  [state width height lines offset]
  (let [total (count lines)
        offset (max 0 (min (or offset 0) (- total height)))]
    (with-scrollbar state width
      (fit-lines (drop offset lines) height)
      (scrollbar total height offset height))))

(defn- detail-view-lines
  "Every wrapped, styled details line for the cursor task; one column is
  left for the scrollbar."
  [state detail-w]
  (->> (detail-lines (tasks/cursor-task state))
       (wrap-lines (max 1 (dec detail-w)))
       (detail-lines-styled state)))

(defn- tree-pane-lines [state tasks tree-w tree-h]
  (let [title (styled state "org-tasks" :fg accent-color :bold true)
        subtitle (styled state (str (count tasks) " visible tasks") :fg dim-color)
        ;; Compute the selected tree once per frame, not once per row.
        state (assoc state :selected-tree (selected-tree-ids state))
        rows (map-indexed #(task-line state %2 %1) tasks)]
    (fit-lines (concat [title subtitle]
                       (scrolled-body state tree-w (max 0 (- tree-h 2)) rows (:tree-scroll state)))
               tree-h)))

(defn- detail-heading [state]
  [(styled state "Details" :fg accent-color :bold true)
   (styled state "-------" :fg dim-color)])

(defn- detail-pane-lines
  "Details heading and body in `height` rows of `width` columns."
  [state width height]
  (let [body-h (max 0 (- height 2))]
    (fit-lines (concat (detail-heading state)
                       (scrolled-body state width body-h
                                      (detail-view-lines state width)
                                      (:details-scroll state)))
               height)))

(defn- render-wide [tree-w detail-w tree-lines detail-pane]
  (map (fn [l r]
         (str (pad-right tree-w l) " │ " (crop detail-w r)))
       tree-lines
       detail-pane))

(defn- render-stacked [tree-w detail-w pane-h tree-lines detail-pane]
  (fit-lines (concat (map #(crop tree-w %) tree-lines)
                     [""]
                     (map #(crop detail-w %) detail-pane))
             pane-h))

(defn- context-notice [state]
  (or (:context-message state)
      (when (:pending-context state) "Project switch pending")))

(defn- status-line [state content-w]
  (let [msg-line (when-let [m (:message state)] (styled state m :fg message-color))]
    (crop content-w (str (when-let [notice (context-notice state)] (str notice " | "))
                         (or (prompt-line state) msg-line "")))))

(defn- move-picker-view [state]
  (let [{:keys [stage mode options cursor input]} (:move-task state)
        {:keys [content-w pane-h]} (view-dimensions state)
        section? (and (= stage :destination) (= mode :section))
        body-h (max 1 (dec pane-h))
        start (max 0 (- cursor (dec body-h)))
        lines (if section?
                [(str "Existing section name: " input "█")]
                (if (seq options)
                  (->> options
                       (map-indexed (fn [idx option]
                                      (str (if (= idx cursor) "> " "  ") (:label option))))
                       (drop start))
                  ["No same-file destinations. Esc cancels."]))]
    (str/join "\n"
              (map #(crop content-w %)
                   (concat [(styled state (str (when-let [notice (context-notice state)]
                                                   (str notice " | "))
                                             (if (= stage :relation) "Move: choose relation"
                                             (str "Move: choose " (name mode) " destination")))
                                    :fg accent-color :bold true)]
                           (fit-lines lines body-h)
                           ["" (if section?
                                 "Type section name  Enter confirm  Esc cancel"
                                 "↑↓/jk choose  Enter confirm  Esc cancel")])))))

(defn- right-justified
  "Pad `text` so `token` ends at `width`; drop the token when both do not fit."
  [width text token]
  (if (and token (<= (+ (text-width text) 1 (text-width token)) width))
    (str (pad-right (- width (text-width token)) text) token)
    (crop width text)))

(defn- compact-row-text
  "Status-led row text. The status keeps its palette colour; the remainder
  uses the terminal's default foreground for a current row and the
  theme-defined muted colour otherwise, so emphasis follows light and dark
  themes."
  [state {:keys [status label current]}]
  (str (if-let [color (status-colors status)]
         (styled state status :fg color)
         status)
       " "
       (if current label (styled state label :fg muted-color))))

(defn window-title
  "Terminal title naming the project folder and the selected task's plan
  (see `org-tasks.compact/model`). A host can mirror it into its pane label."
  [state]
  (:title (compact/model state)))

(defn compact-lines
  "Height-bounded rendering of `org-tasks.compact/model`: rows in model order
  with right-justified tokens, or without a selection the status counts. Any
  host-supplied key hints take the last rows, centred and muted, whatever the
  selection; content that does not fit above them is dropped."
  [state]
  (let [m (compact/model state)
        width (max 1 (:width state 100))
        muted #(styled state % :fg muted-color)
        line (fn [{:keys [role summary token] :as r}]
               (if (= "parent" role)
                 (muted (str "Parent: " summary))
                 (right-justified width
                                  (str (when (#{"started" "next"} role) (muted "... "))
                                       (compact-row-text state r))
                                  (some-> token muted))))
        lines (case (:selection m)
                "selected" (map line (:rows m))
                "stale" [(str "Stale selection: " (:selectedId m))]
                [(compact/status-summary m #(styled state % :fg (status-colors %)))])
        lines (if-let [notice (context-notice state)]
                (cons notice lines) lines)
        height (max 1 (:height state 30))
        ;; Host key hints keep the foot of the pane so that the controls stay
        ;; visible when a selection fills it.
        footer (map #(str (apply str (repeat (quot (max 0 (- width (text-width %))) 2) " "))
                          (muted %))
                    (:hints state))]
    (if (seq footer)
      (let [footer (take-last height footer)
            body (take (- height (count footer)) lines)]
        (concat body (blank-lines (- height (count footer) (count body))) footer))
      (take height lines))))

(defn- details-geometry
  "Details pane `[width body-height]` for the expanded view."
  [state]
  (let [{:keys [pane-h tree-h stacked? detail-w]} (view-dimensions state)
        detail-h (if stacked? (max 0 (- pane-h tree-h 1)) pane-h)]
    [detail-w (max 0 (- detail-h 2))]))

(defn clamp-details-scroll
  "Keep `:details-scroll` within the last full page of the cursor task's
  details, so scrolling back starts moving at once."
  [state]
  (if (and (:details-scroll state) (not= "compact" (:mode state)))
    (let [[w body-h] (details-geometry state)
          most (max 0 (- (count (detail-view-lines state w)) body-h))]
      (update state :details-scroll #(max 0 (min % most))))
    state))

(defn- title-lines
  "`text` wrapped at a space onto at most two lines of `width` columns."
  [width text]
  (let [[head tail] (split-at-width width text)]
    (if (str/blank? tail)
      [head]
      (let [space (str/last-index-of head " ")
            cut (if (or (str/starts-with? tail " ") (nil? space)) (count head) space)]
        [(str/trimr (subs text 0 cut)) (crop width (str/triml (subs text cut)))]))))

(defn- card-lines
  [state {:keys [summary priority tags progressText blocked selected]} current? width]
  (let [text-w (max 1 (- width 3))
        title-style (cond
                      current? [:fg accent-color :bold true]
                      selected [:bold true])
        paint #(if title-style (apply styled state % title-style) %)
        mark (str (if current? ">" " ") (if selected "★" " ") " ")
        details (str/join " " (remove nil? [(when priority (str "[#" priority "]"))
                                            (when (seq tags) (str ":" (str/join ":" tags) ":"))
                                            progressText
                                            (when blocked "blocked")]))
        [title & more] (title-lines text-w (str summary))]
    (concat [(paint (str mark title))]
            (map #(paint (str "   " %)) more)
            (when (seq details)
              [(str "   " (styled state (crop text-w details) :fg dim-color))]))))

(defn- column-lines
  "Card area of a board column: `height` lines, scrolled to keep the card at
  index `current` visible."
  [state cards current width height]
  (let [blocks (map-indexed #(concat (card-lines state %2 (= %1 current) (dec width)) [""])
                            cards)
        start (reduce + (map count (take (or current 0) blocks)))
        end (+ start (if current (dec (count (nth blocks current))) 0))]
    ;; The last block's separator is not content.
    (scrolled-body state width height (butlast (apply concat blocks))
                   (min start (max 0 (- end height))))))

(defn- heading [state {:keys [status count]} current?]
  (str (styled state status :fg (status-colors status) :bold true :underline current?)
       " (" count ")"))

(defn- board-lines [state]
  (let [{:keys [pane-h]} (view-dimensions state)
        columns (tasks/place-cards state (:columns (board/model state)))
        [current-column current-card] (tasks/card-position columns (tasks/top-level-cursor state))
        total (count columns)
        [from n width] (tasks/board-window state total (or current-column 0))
        shown (subvec columns from (+ from n))
        gap (apply str (repeat tasks/board-gap " "))
        row (fn [cells] (str/join gap (map #(pad-right width %) cells)))
        headings (map-indexed
                  (fn [i column]
                    (let [text (str (when (and (zero? i) (pos? from)) "‹ ")
                                    (heading state column (= (+ from i) current-column)))]
                      (if (and (= i (dec n)) (< (+ from n) total))
                        (str (pad-right (- width 2) text) " ›")
                        text)))
                  shown)
        bodies (map-indexed
                (fn [i {:keys [cards]}]
                  (column-lines state cards (when (= (+ from i) current-column) current-card)
                                width (max 0 (- pane-h 2))))
                shown)]
    (fit-lines (concat [(str (styled state "org-tasks" :fg accent-color :bold true) " "
                             (styled state (str "board, " (reduce + (map :count columns)) " tasks")
                                     :fg dim-color))
                        (row headings)]
                       (apply map (fn [& cells] (row cells)) bodies))
               pane-h)))

(defn- list-lines [state]
  (let [{:keys [visible-tasks]} state
        {:keys [pane-h tree-h stacked? tree-w detail-w]} (view-dimensions state)
        tree-lines (tree-pane-lines state visible-tasks tree-w tree-h)
        ;; Stacked: a blank separator row sits between the tree and details.
        [_ detail-body-h] (details-geometry state)
        detail-pane (detail-pane-lines state detail-w (+ 2 detail-body-h))]
    (if stacked?
      (render-stacked tree-w detail-w pane-h tree-lines detail-pane)
      (render-wide tree-w detail-w tree-lines detail-pane))))

(defn- expanded-view [state]
  (let [{:keys [content-w]} (view-dimensions state)]
    (if (:move-task state)
      (move-picker-view state)
      (str (str/join "\n" (if (:board? state) (board-lines state) (list-lines state)))
           "\n"
           (status-line state content-w)
           "\n"
           (str/join "\n" (map #(styled state (crop content-w %) :fg dim-color)
                                 (tasks/view-footer-lines state)))))))

(defn- small-view [state]
  (let [cursor (tasks/cursor-task state)
        picker (:move-task state)
        option (when picker (nth (:options picker) (:cursor picker) nil))]
    (str/join "\n"
              (remove nil?
                      [(context-notice state)
                       (or (prompt-line state)
                           (when picker
                             (if (= :section (:mode picker))
                               (str "Section: " (:input picker) "█")
                               (str "Move: " (:label option))))
                           (when cursor (str (:summary cursor) " [" (task/id-prefix (:id cursor)) "]"))
                           "No tasks")
                       (:message state)
                       "j/k move  Enter choose  Esc cancel/quit"]))))

(defn view [state]
  (let [width (max 1 (:width state 100))
        height (max 1 (:height state 30))
        rendered (cond
                   (and (:context-status state) (not= :ready (:context-status state))
                        (not (embedding/modal? state)))
                   (str (context-notice state) "\nTask mutations disabled")
                   (= "compact" (:mode state)) (str/join "\n" (compact-lines state))
                   (or (< height 7) (< width 40)) (small-view state)
                   :else (expanded-view state))]
    (->> (str/split-lines rendered)
         (take height)
         (map #(crop width %))
         (str/join "\n"))))

(defn- key-text [m]
  (let [k (:key m)]
    (cond
      (string? k) k
      (keyword? k) (name k)
      :else (str k))))

(defn- prompt-msg->actions [m]
  (cond
    (or (msg/key-match? m :escape) (msg/key-match? m "ctrl+c")) [[:new-task/cancel]]
    (msg/key-match? m :enter) [[:new-task/submit]]
    (or (msg/key-match? m :backspace) (msg/key-match? m :delete)) [[:new-task/backspace]]
    :else (let [s (key-text m)]
            (if (= 1 (count s)) [[:new-task/input s]] []))))

(defn- move-msg->actions [state m]
  (let [section? (= :section (get-in state [:move-task :mode]))]
    (cond
      (or (msg/key-match? m :escape) (msg/key-match? m "ctrl+c")
          (msg/key-match? m "alt+t")) [[:move-task/cancel]]
      (msg/key-match? m :enter) [[:move-task/submit]]
      (and section? (or (msg/key-match? m :backspace) (msg/key-match? m :delete)))
      [[:move-task/backspace]]
      section? (let [s (key-text m)]
                 (if (= 1 (count s)) [[:move-task/input s]] []))
      (or (msg/key-match? m :down) (msg/key-match? m "j")) [[:move-task/cursor 1]]
      (or (msg/key-match? m :up) (msg/key-match? m "k")) [[:move-task/cursor -1]]
      :else [])))

(defn- list-key->actions [m]
  (cond
    (or (msg/key-match? m :escape) (msg/key-match? m "alt+t") (msg/key-match? m "ctrl+c")) [[:tui/quit]]
    (or (msg/key-match? m "j") (msg/key-match? m :down)) [[:tree/move-cursor 1]]
    (or (msg/key-match? m "k") (msg/key-match? m :up)) [[:tree/move-cursor -1]]
    (or (msg/key-match? m :tab) (msg/key-match? m :enter) (msg/key-match? m " ")) [[:tree/toggle-expansion]]
    (msg/key-match? m "ctrl+d") [[:task-details/scroll 5]]
    (msg/key-match? m "ctrl+u") [[:task-details/scroll -5]]
    (msg/key-match? m "shift+right") [[:task/cycle-priority 1]]
    (msg/key-match? m "shift+left") [[:task/cycle-priority -1]]
    (or (msg/key-match? m "l") (msg/key-match? m :right)) [[:task/cycle-status 1]]
    (or (msg/key-match? m "h") (msg/key-match? m :left)) [[:task/cycle-status -1]]
    (msg/key-match? m "s") [[:task/select]]
    (msg/key-match? m "m") [[:move-task/start]]
    (msg/key-match? m "D") [[:task/remove]]
    (msg/key-match? m "A") [[:task/archive]]
    (msg/key-match? m "P") [[:task/publish]]
    (msg/key-match? m "U") [[:task/unpublish]]
    (msg/key-match? m "n") [[:new-task/start :sibling]]
    (msg/key-match? m "N") [[:new-task/start :child]]
    (msg/key-match? m "r") [[:retitle-task/start]]
    (msg/key-match? m "e") [[:task/edit]]
    (msg/key-match? m "p") [[:task/plan]]
    (msg/key-match? m "J") [[:task/open-issues]]
    (msg/key-match? m "b") [[:board/toggle]]
    :else []))

(defn- board-key->actions
  "Keys that differ on the board; the rest keep their list meaning."
  [m]
  (cond
    (or (msg/key-match? m "j") (msg/key-match? m :down)) [[:board/card 1]]
    (or (msg/key-match? m "k") (msg/key-match? m :up)) [[:board/card -1]]
    (or (msg/key-match? m "l") (msg/key-match? m :right)) [[:board/column 1]]
    (or (msg/key-match? m "h") (msg/key-match? m :left)) [[:board/column -1]]
    (msg/key-match? m "L") [[:board/move-card 1]]
    (msg/key-match? m "H") [[:board/move-card -1]]
    (msg/key-match? m :enter) [[:board/toggle]]
    ;; Collapse and details scroll have no pane to act on.
    (some #(msg/key-match? m %) [:tab " " "ctrl+d" "ctrl+u"]) []
    :else (list-key->actions m)))

(defn msg->actions
  "Translate a charm message into a (possibly empty) vector of nexus actions."
  [state m]
  (cond
    (msg/window-size? m) [[:tui/resize (:width m) (:height m)]]
    (= "compact" (:mode state))
    (if (and (msg/key-press? m)
             (or (msg/key-match? m :escape) (msg/key-match? m "alt+t")
                 (msg/key-match? m "ctrl+c")))
      [[:tui/quit]] [])
    (and (:move-task state) (msg/key-press? m)) (move-msg->actions state m)
    (:new-task state)    (prompt-msg->actions m)
    (msg/key-press? m)   (if (:board? state) (board-key->actions m) (list-key->actions m))
    :else                []))

(defn- poll-cmd []
  (program/cmd (fn []
                 (Thread/sleep embedding/poll-ms)
                 {:type ::poll})))

(defn update-fn
  "charm `update` bridge: turn the message into nexus actions, dispatch them
  against a per-event store atom, and hand the resulting state (plus an
  optional quit command) back to charm."
  [opts state m]
  (let [poll? (= ::poll (:type m))
        state (embedding/sync-context opts state poll?)
        actions* (if (and (:context-file opts)
                          (not= :ready (:context-status state))
                          (msg/key-press? m)
                          (not (or (msg/key-match? m :escape)
                                   (msg/key-match? m "ctrl+c"))))
                   []
                   (if (and (:context-file opts) (:remove-confirmation state)
                            (msg/key-match? m :escape))
                     [[:state/assoc :remove-confirmation nil]]
                     (msg->actions state m)))]
    (if (seq actions*)
      (let [store (atom state)]
        (nexus/dispatch dispatch/nexus {:!store store} {:opts opts} actions*)
        (let [next-state @store]
          (if (get next-state dispatch/quit-marker)
            [(dissoc next-state dispatch/quit-marker) program/quit-cmd]
            [(clamp-details-scroll (embedding/sync-context opts next-state false)) nil])))
      [state (when poll? (poll-cmd))])))

(defn- title-writer
  "Wrap `update` so each title change reaches the terminal as OSC 2. Charm
  renders on the same thread after `update` returns, so the sequence never
  splits a frame."
  [update out]
  (let [last-title (atom nil)
        emit! (fn [state]
                (let [title (window-title state)]
                  (when (not= title @last-title)
                    (reset! last-title title)
                    (doto ^java.io.PrintStream out
                      (.print (str "\u001b]2;" (str/replace title #"\p{Cntrl}" "") "\u0007"))
                      (.flush)))))]
    {:emit! emit!
     :update (fn [state m]
               (let [[next-state _ :as result] (update state m)]
                 (emit! next-state)
                 result))}))

(defn- full-screen-renderer
  "Wrap charm's renderer constructor so its JLine Display runs in full-screen
  mode and record the renderer in `!renderer`. A host terminal can reflow the
  alternate screen on resize (Herdr does), which leaves the default diffing
  Display with a stale model and duplicated rows. In full-screen mode
  `render/repaint!` clears the screen and redraws every row."
  [create !renderer]
  (fn [terminal & opts]
    (let [renderer (apply create terminal opts)
          {:keys [width height]} @renderer]
      (swap! renderer assoc :display (doto (org.jline.utils.Display. terminal true)
                                       (.resize height width)))
      (reset! !renderer renderer))))

(defn- repaint-on-resize
  "Wrap `update` to force a full repaint after each window-size message. Charm
  resizes the Display before `update` and renders after it."
  [update !renderer]
  (fn [state m]
    (when-let [renderer (and (msg/window-size? m) @!renderer)]
      (render/repaint! renderer))
    (update state m)))

(defn- without-interrupt-char
  "Wrap charm's raw-mode entry to unset the interrupt character. JLine raises
  INT when it reads that character and also delivers it, so one Ctrl+C press
  reaches `update` twice: the first cancels a prompt and the second quits. An
  external SIGINT still reaches charm's handler."
  [enter-raw-mode]
  (fn [^org.jline.terminal.Terminal terminal]
    (let [original (enter-raw-mode terminal)
          raw (.getAttributes terminal)
          ;; bb does not expose the ControlChar class, only its values.
          intr (first (filter #(= "VINTR" (str %))
                              (keys (.getControlChars raw))))]
      ;; A dumb terminal has no control characters.
      (when intr
        (.setControlChar raw intr -1)
        (.setAttributes terminal raw))
      original)))

(defn- run-program! [opts state0]
  (let [original-out System/out
        !renderer (atom nil)
        {:keys [emit!] :as titled} (title-writer (partial update-fn opts) System/err)]
    (try
      ;; charm.terminal/create-terminal uses JLine's system terminal. Route its
      ;; writer to stderr while the TUI owns the screen so stdout remains clean
      ;; for the final selected-task JSON emitted after program/run returns.
      (System/setOut System/err)
      ;; Without this, JLine writes the scrollbar track through the alternate
      ;; character set without designating it, so screen and tmux show `x`.
      (System/setProperty "org.jline.utils.disableAlternateCharset" "true")
      (emit! state0)
      (with-redefs [render/create-renderer (full-screen-renderer render/create-renderer !renderer)
                    term/enter-raw-mode (without-interrupt-char term/enter-raw-mode)]
        (program/run {:init (fn [] [state0 (poll-cmd)])
                      :update (repaint-on-resize (:update titled) !renderer)
                      :view view
                      :alt-screen true
                      :hide-cursor true
                      ;; Prompts and the move picker cancel on Ctrl+C, so it
                      ;; must reach `update` instead of ending the program.
                      :ctrl-c :message
                      ;; No adaptive colours: skip the background query and
                      ;; its wait on terminals that do not answer.
                      :dark-background? true
                      :fps 60}))
      (finally
        (System/setOut original-out)))))

(defn run! [opts]
  (let [state0 (-> (tasks/initial-state (if (:context-file opts) {:rows []}
                                         (tasks/load-tasks! opts)))
                   (assoc :color? (not (:no-color opts)) :mode (:mode opts "expanded")
                          :layout (some-> (:layout opts) name)))
        state0 (embedding/sync-context opts state0 true)]
    (run-program! opts state0)
    (when-not (:context-file opts)
      (tasks/selected-json! opts))))

(defn command! [{:keys [opts]}]
  (if (or (and (:context-file opts) (not (:instance opts)))
          (and (:instance opts) (not (:context-file opts)))
          (and (:context-file opts)
               (or (not (fs/absolute? (:context-file opts)))
                   (some #(contains? opts %) [:root :tasks :archive]))))
    (out/emit-error
     opts {:code "argument-error"
           :message "Embedding requires absolute --context-file and --instance, without root/file selectors"} 2)
    (run! (cond-> opts (:mode opts) (update :mode name)))))
