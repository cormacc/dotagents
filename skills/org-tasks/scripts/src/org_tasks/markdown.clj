(ns org-tasks.markdown
  "Org task bodies as GitHub-Flavored Markdown, for hosts that render Markdown
  natively.

  It covers the Org that task bodies use, not all of Org: paragraphs, headings,
  lists with checkboxes, tables, blocks, links and emphasis. Text that it does
  not know stays visible as text."
  (:require [clojure.string :as str]))

;; ── Inline markup ──────────────────────────────────────────────────

(defn- escape-text [s]
  (str/replace s #"[\\`*_\[\]<>~|&!]" "\\\\$0"))

(defn- longest-run [s ch]
  (reduce max 0 (map count (re-seq (re-pattern (str ch "+")) s))))

(defn- code-span [s]
  (let [ticks (apply str (repeat (inc (longest-run s "`")) "`"))
        pad (if (or (str/starts-with? s "`") (str/ends-with? s "`")) " " "")]
    (str ticks pad s pad ticks)))

(defn- link [url text]
  (str "[" text "](<" (-> url
                          (str/replace #"[<>\s\\]" #(format "%%%02X" (int (first %))))
                          ;; Markdown decodes character references here.
                          (str/replace "&" "&amp;"))
       ">)"))

(def ^:private link-re #"\[\[([^\]]+)\](?:\[([^\]]+)\])?\]")
(def ^:private url-re #"https?://[^\s<>\[\]]*[^\s<>\[\].,;:!?'\")]")
;; Org's rule: a marker opens after a space or an opening mark, and closes before
;; a space, a closing mark or the end.
(def ^:private emphasis-re #"([*/_+=~])(\S|\S.*?\S)\1(?=$|[\s\-.,;:!?'\")}\]\[|])")

(defn- opens-emphasis? [before]
  (or (nil? before) (boolean (re-find #"[\s\-({'\"|]" (str before)))))

(defn inline
  "One run of Org text as Markdown. `resolve-link` maps a link target to a URL, or
  to nil for a target that a reader cannot open."
  [resolve-link s]
  (let [end (count s)
        match-at (fn [re]
                   (let [matcher (re-matcher re s)]
                     #(when (.lookingAt (.region matcher % end)) (re-groups matcher))))
        ;; Only these characters can start markup, and `h` a URL.
        [link-at url-at emphasis-at run-at]
        (map match-at [link-re url-re emphasis-re #"(?s)[a-zA-Z0-9]+|[^a-zA-Z0-9\[*/_+=~]+|."])]
    (loop [i 0 out []]
      (if (= i end)
        (apply str out)
        (let [before (when (pos? i) (str (.charAt ^String s (dec i))))
              [link-text target description] (link-at i)
              url (when-not (or link-text (some->> before (re-find #"\w"))) (url-at i))
              [marked marker body] (when (and (not link-text) (not url) (opens-emphasis? before))
                                     (emphasis-at i))
              taken (or link-text url marked (run-at i))
              text (cond
                     link-text (let [label (if description
                                             (inline (constantly nil) description)
                                             (escape-text (str/replace target #"^file:" "")))]
                                 (if-let [url (resolve-link target)] (link url label) label))
                     url (link url (escape-text url))
                     marked (case marker
                              ("=" "~") (code-span body)
                              "*" (str "**" (inline resolve-link body) "**")
                              "/" (str "*" (inline resolve-link body) "*")
                              "+" (str "~~" (inline resolve-link body) "~~")
                              ;; Markdown has no underline.
                              "_" (inline resolve-link body))
                     :else (escape-text taken))]
          (recur (+ i (count taken)) (conj out text)))))))

;; ── Blocks ─────────────────────────────────────────────────────────

(defn- fenced [language lines]
  (let [ticks (apply str (repeat (max 3 (inc (longest-run (str/join "\n" lines) "`"))) "`"))]
    (concat [(str ticks language)] lines [ticks])))

(defn- dedent [lines]
  (let [indent (->> lines (remove str/blank?) (map #(count (re-find #"^ *" %))) (reduce min 1000))]
    (map #(subs % (min indent (count %))) lines)))

(defn- indented [n lines]
  (let [pad (apply str (repeat n " "))]
    (map #(if (str/blank? %) "" (str pad %)) lines)))

(defn- table-cells [line]
  (-> line str/trim (str/replace #"^\||\|$" "") (str/split #"\|" -1) (->> (map str/trim))))

(defn- table [text lines]
  (let [rule? #(re-find #"^\s*\|-" %)
        lines (drop-while rule? lines)
        headed? (some-> (second lines) rule?)
        rows (map table-cells (remove rule? lines))
        width (reduce max 1 (map count rows))
        row (fn [cells] (str "| " (str/join " | " (take width (concat (map text cells) (repeat "")))) " |"))
        [header body] (if headed? [(first rows) (rest rows)] [nil rows])]
    ;; A Markdown table needs a header row.
    (concat [(row header) (str "|" (apply str (repeat width " --- |")))]
            (map row body))))

(def ^:private item-re #"^(\s*)([-+]|\d+[.)]|(?<=\s)\*)(?:\s+(.*))?$")

(defn- item [text indent bullet body]
  (let [[_ box body] (or (re-find #"^(?:(\[[ xX-]\])\s+)?(.*)$" (or body "")) [nil nil ""])
        [_ term description] (re-find #"^(.*?\S)\s+::(?:\s+(.*))?$" body)]
    (str indent (if (re-find #"\d" bullet) bullet "-") " "
         ;; Markdown has no partly done box.
         (when box (if (re-find #"[xX]" box) "[x] " "[ ] "))
         (if term
           (str "**" (text term) "**" (when (seq description) (str ": " (text description))))
           (text body)))))

(defn- line-start
  "Text at the start of a line must not read as Markdown structure."
  [s]
  (-> s
      (str/replace #"^(\s*)(#{1,6}(?:\s|$))" "$1\\\\$2")
      (str/replace #"^(\s*)([-+]|=+|-+)(\s*)$" "$1\\\\$2$3")))

(defn- split-block
  "`[kind argument body rest]` of the block that starts at the first of `lines`,
  or nil when it has no end."
  [lines]
  (when-let [[_ kind argument] (re-find #"(?i)^\s*#\+begin_(\S+)(?:\s+(\S+))?" (first lines))]
    (let [end (re-pattern (str "(?i)^\\s*#\\+end_" (java.util.regex.Pattern/quote kind) "\\s*$"))
          [body [ending & more]] (split-with #(not (re-find end %)) (rest lines))]
      (when ending [(str/lower-case kind) argument body more]))))

(declare blocks)

(defn- block-lines [{:keys [text] :as opts} [kind argument body]]
  (let [indent (count (re-find #"^ *" (or (first (remove str/blank? body)) "")))
        ;; Org puts a comma before a line that would read as structure.
        code (map #(str/replace % #"^(\s*),(?=[*,]|#\+)" "$1") (dedent body))]
    (indented
     (min indent (:indent opts 0))
     (case kind
       "src" (fenced (or argument "") code)
       ("example" "export") (fenced "" code)
       "comment" []
       "verse" (map #(str "> " (text %) "\\") (dedent body))
       "quote" (map #(str/trimr (str "> " %)) (blocks (dissoc opts :indent) (dedent body)))
       (blocks (dissoc opts :indent) (dedent body))))))

(defn- blocks
  "Markdown lines of Org `lines`. Each block is `[kind lines]` until the end,
  which decides the blank lines between them."
  [{:keys [text level] :as opts} lines]
  (loop [lines lines, out [], last-kind nil, item-indent nil]
    (if-let [[line & more] (seq lines)]
      (let [add (fn [kind new-lines more indent]
                  (let [new-lines (vec new-lines)
                        separate? (and (seq new-lines) (seq out) (not= "" (peek out))
                                       (or (not= kind last-kind) (= kind :block)))]
                    [more (into (cond-> out separate? (conj "")) new-lines)
                     (if (seq new-lines) kind last-kind) indent]))
            block (split-block lines)
            [_ stars title] (re-find #"^(\*+)\s+(.*)$" line)
            [_ indent bullet body] (re-find item-re line)
            own-indent (count (re-find #"^ *" line))
            ;; What has more indentation than an item's bullet is a part of the item.
            item-indent (when (and item-indent (or (str/blank? line) (> own-indent item-indent))) item-indent)
            [more out kind indent]
            (cond
              block (add :block (block-lines (assoc opts :indent own-indent) block)
                         (nth block 3) item-indent)
              (str/blank? line) [more (cond-> out (and (seq out) (not= "" (peek out))) (conj "")) last-kind item-indent]
              stars (add :block [(str (apply str (repeat (-> (- (count stars) level) (+ 2) (max 1) (min 6)) "#"))
                                      " " (text title))] more nil)
              ;; A drawer or an unknown keyword is not content.
              (re-find #"(?i)^\s*:(?:properties|logbook):\s*$" line)
              [(rest (drop-while #(not (re-find #"(?i)^\s*:end:\s*$" %)) more)) out last-kind item-indent]
              (re-find #"^\s*#(?:\+\S+:|\s|$)" line) [more out last-kind item-indent]
              (re-find #"^\s*-{5,}\s*$" line) (add :block ["---"] more nil)
              (re-find #"^\s*\|" line)
              (let [[rows more] (split-with #(re-find #"^\s*\|" %) lines)]
                (add :block (indented own-indent (table text rows)) more item-indent))
              (re-find #"^\s*:(?:\s|$)" line)
              (let [[fixed more] (split-with #(re-find #"^\s*:(?:\s|$)" %) lines)]
                (add :block (indented own-indent (fenced "" (map #(str/replace % #"^\s*: ?" "") fixed))) more item-indent))
              bullet (add :item [(item text indent bullet body)] more (count indent))
              item-indent
              (add :item [(str (re-find #"^ *" line) (line-start (text (str/triml line))))] more item-indent)
              :else
              (add :paragraph [(let [s (str/trim line)]
                                 (if (str/ends-with? s "\\\\")
                                   (str (line-start (text (str/trimr (subs s 0 (- (count s) 2))))) "\\")
                                   (line-start (text s))))]
                   more nil))]
        (recur more out kind indent))
      out)))

(defn org->markdown
  "Markdown of an Org task body. `:level` is the task's own heading level, so that
  its sub-headings start at `###`. `:resolve-link` maps a link target to a URL or
  nil."
  [{:keys [level resolve-link] :or {level 1 resolve-link identity}} body]
  (str/trim (str/join "\n" (blocks {:text (partial inline resolve-link) :level level}
                                   (str/split-lines (or body ""))))))
