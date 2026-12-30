(ns org-tasks.tree-view
  "View model of the task tree with each task's details, for hosts that draw a
  task browser natively: `ot tree`.

  Rows are every task in the order of `ot list`. The host owns which rows are
  collapsed, its cursor and the presentation.

  Pure and charm-free, like `org-tasks.board`, whose card is the base of a row."
  (:require [babashka.fs :as fs]
            [clojure.string :as str]
            [org-tasks.board :as board]
            [org-tasks.compact :as compact]
            [org-tasks.links :as links]
            [org-tasks.markdown :as markdown]
            [org-tasks.parser.links :as parser.links]))

(defn- link-resolver
  "A function from an Org link target in the node's file to what a host can open:
  a web URL, `task:<id>` or `file:<absolute path>`. Nil for any other target."
  [{:keys [root sources by-id]} templates {:keys [sourcePath]}]
  (let [effective (get-in sources [sourcePath :effectiveSourceContent])]
    (fn [target]
      (let [expanded (:target (parser.links/expand-org-link-target target (get templates sourcePath)))]
        (cond
          (re-find #"^(?:https?|mailto):" expanded) expanded
          (str/starts-with? target "task:") (let [id (first (str/split (subs target 5) #"::"))]
                                              (when (by-id id) (str "task:" id)))
          :else (when-let [path (try (links/resolve-link-target
                                      root sourcePath effective
                                      (-> target (str/split #"::") first (str/replace #"^file:" "")))
                                     (catch Exception _ nil))]
                  (when (fs/regular-file? path)
                    ;; A host decodes the path, as Markdown needs some encoding.
                    (str "file:" (str/replace path "%" "%25")))))))))

(defn- blocker-fact [by-id raw]
  (let [[_ id] (re-find #"^(?:\[\[)?task:([^\]\s]+)" raw)
        [_ url] (re-find #"^(?:\[\[)?(?:url:)?(https?://[^\]\s]+)" raw)]
    {:label "Blocked by"
     :text (or (:summary (by-id id)) raw)
     :url (if (by-id id) (str "task:" id) url)}))

(defn- facts
  "What a reader needs to know of a task besides its row and body, most useful
  first. `:url` is what the host opens, or nil."
  [root by-id resolve-link {:keys [importPath importError linkedIssues blockedBy sourcePath line
                                   createdAt started closed]}]
  (->> (concat
        (map #(blocker-fact by-id %) blockedBy)
        [{:label "Plan" :text (or importError (some-> importPath (str/replace #"^[a-z][a-z0-9-]*:" "")))
          :url (when-not importError (some-> importPath resolve-link))}]
        (for [{:keys [label rawToken]} linkedIssues]
          {:label "Issue" :text (or label rawToken)
           :url (some-> (parser.links/extract-org-link-target rawToken) resolve-link)})
        [{:label "Created" :text createdAt}
         {:label "Started" :text started}
         {:label "Closed" :text closed}
         {:label "Source" :text (when sourcePath
                                  (str (if (and root (fs/starts-with? sourcePath root))
                                         (fs/relativize root sourcePath)
                                         sourcePath)
                                       ":" line))}])
       (filter #(not (str/blank? (:text %))))
       (mapv #(merge {:url nil} %))))

(defn- body
  "The handoff as a quote, since it says where to go on, and the description."
  [{:keys [level description handoff]} resolve-link]
  (->> [(when-not (str/blank? handoff)
          (str "> **Handoff:** " (markdown/inline resolve-link handoff)))
        (markdown/org->markdown {:level level :resolve-link resolve-link} description)]
       (remove str/blank?)
       (str/join "\n\n")))

(defn- rows [state root]
  (let [unique-id? (into #{} (keep (fn [[id n]] (when (and id (= 1 n)) id)))
                         (frequencies (map :id (:tasks state))))
        card (board/card-of state)
        ;; Only what a link or a command can name.
        by-id (into {} (keep (fn [{:keys [id] :as task}] (when (unique-id? id) [id task]))) (:tasks state))
        templates (update-vals (:sources state)
                               #(parser.links/parse-link-templates (or (:effectiveSourceContent %) "")))
        project {:root root :sources (:sources state) :by-id by-id}]
    ;; Positions make the keys, because a task can have no id, or one that
    ;; another task has.
    (letfn [(walk [path parent selected? node]
              (let [{:keys [id importPath] :as node} node
                    children (concat (:children node) (:importChildren node))
                    c (card node)
                    selected? (or selected? (:selected c))
                    top? (nil? parent)
                    key (if (unique-id? id) id (str/join "." path))
                    resolve-link (link-resolver project templates node)]
                (cons (assoc c
                             :key key
                             :parentKey parent
                             :depth (dec (count path))
                             :parent (boolean (seq children))
                             :emphasis (boolean selected?)
                             ;; `ot archive` takes only top-level tasks, and
                             ;; `ot remove` only the others.
                             :archivable (and top? (:archivable c))
                             :removable (boolean (and (unique-id? id) (not top?)))
                             :plan (boolean importPath)
                             :issues (count (:linkedIssues node))
                             :facts (facts root by-id resolve-link node)
                             :markdown (body node resolve-link))
                      (mapcat (fn [i child] (walk (conj path i) key selected? child))
                              (range) children))))]
      (vec (mapcat (fn [i node] (walk [i] nil false node)) (range) (:task-tree state))))))

(defn model
  "Task tree view model. `:files` lists the task files that it reads, for change
  watching."
  [state]
  (let [{:keys [folder root memory]} (compact/project-info state)]
    {:title (str/join " :: " (remove nil? ["Tasks" folder]))
     :root root
     :folder folder
     :memory memory
     :selectedId (:selected-id state)
     :total (count (:tasks state))
     :rows (rows state root)
     :files (vec (:watch-files state))}))

(defn text-lines
  "One line for each row, indented by its depth."
  [{:keys [rows]}]
  (for [{:keys [depth status summary idPrefix priority progressText]} rows]
    (str (str/join (repeat depth "  ")) status " " summary " [" idPrefix "]"
         (when priority (str " [#" priority "]"))
         (when progressText (str " " progressText)))))
