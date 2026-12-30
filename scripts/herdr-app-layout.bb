#!/usr/bin/env bb
;; Build herdr-app/layouts/herdr-orch.json from the shipped `main` layout.
;;
;; herdr-app takes no local block in a shipped layout, so the personal layout is
;; shipped `main` plus the local blocks below. Generating it, rather than editing a
;; copy, lets each app release be taken in by one rerun: the shipped mods keep
;; updating with the app, and only these insertions are local.
;;
;; Usage: bb scripts/herdr-app-layout.bb [write|check] [--main PATH] [--version V] [--out PATH]
;;   write  regenerate the layout (default)
;;   check  exit 1 when the tracked layout differs from a regeneration
;; Defaults: --main ~/.config/herdr-app/layouts/main.json (rewritten by the app
;; on every start), --version from `herdr-app --version`, --out the tracked file.
(ns herdr-app-layout
  (:require [babashka.fs :as fs]
            [babashka.process :as process]
            [cheshire.core :as json]
            [clojure.string :as str]
            [clojure.walk :as walk]))

(def root (str (fs/parent (fs/parent (fs/absolutize *file*)))))

(def org-tasks
  {"id" "org-tasks" "type" "block" "size" {"px" 64} "min" 32 "background" "chrome"
   "content" {"mod" "org-tasks"}})
(def system {"id" "system" "type" "block" "size" {"px" 28} "content" {"mod" "system"}})
(def quota {"id" "herdr-orch" "type" "block" "size" {"px" 28} "content" {"mod" "herdr-orch"}})

;; It drags the window itself, like the tabs beside it: an app row that also did
;; would answer one press twice.
(def org-kanban-button
  {"id" "org-kanban-button" "type" "block" "size" {"px" 92} "window_drag" true
   "content" {"mod" "org-tasks" "props" {"part" "button"}}})

;; Container id -> child id -> the nodes that take the place of that child.
(def edits
  {"work" {"tabs" (fn [tabs]
                    [{"id" "tab-row" "type" "row" "size" (get tabs "size") "resizable" false
                      "children" [(dissoc tabs "size") org-kanban-button]}])
           ;; `work` is not resizable, so only the border between these two drags.
           "work-body" (fn [body]
                         [{"id" "work-split" "type" "column"
                           "divider" {"width" 1 "color" "#00000000" "hover" "accent"}
                           "children" [body org-tasks]}])}
   "sidebar" {"sidebar-footer" (fn [footer] [system quota footer])}})

(defn- edit-children [children container]
  (reduce-kv (fn [children child nodes]
               (let [[before [node & after]] (split-with #(not= child (get % "id")) children)]
                 (when-not node
                   (throw (ex-info (str "shipped main has no " child " in " container) {:container container})))
                 (vec (concat before (nodes node) after))))
             children
             (edits container)))

(defn build
  "The personal layout: MAIN (parsed shipped layout) with the local blocks."
  [main version]
  (let [seen (atom #{})
        out (walk/prewalk
             (fn [n]
               (if (and (map? n) (edits (get n "id")))
                 (do (swap! seen conj (get n "id"))
                     (update n "children" edit-children (get n "id")))
                 n))
             main)]
    (when-let [missing (seq (remove @seen (keys edits)))]
      (throw (ex-info (str "shipped main has no container " (str/join ", " missing)) {})))
    (assoc out "title" "Herdr orch" "cloned_from" {"name" "main" "version" version})))

(defn- sorted [x]
  (walk/postwalk #(if (map? %) (into (sorted-map) %) %) x))

(defn render [layout]
  (str (json/generate-string (sorted layout) {:pretty true}) "\n"))

(defn- app-version []
  (let [{:keys [exit out]} (process/shell {:out :string :continue true} "herdr-app" "--version")]
    (when-not (zero? exit) (throw (ex-info "herdr-app --version failed" {})))
    (last (str/split (str/trim out) #"\s+"))))

(defn -main [& args]
  (let [[mode & opts] (if (#{"write" "check"} (first args)) args (cons "write" args))
        opts (apply hash-map opts)
        main-path (get opts "--main" (str (fs/home) "/.config/herdr-app/layouts/main.json"))
        out-path (get opts "--out" (str root "/herdr-app/layouts/herdr-orch.json"))
        text (render (build (json/parse-string (slurp main-path)) (or (get opts "--version") (app-version))))]
    (case mode
      "write" (do (spit out-path text) (println "wrote" out-path))
      "check" (if (= text (when (fs/exists? out-path) (slurp out-path)))
                (println "up to date:" out-path)
                (do (binding [*out* *err*] (println "differs from a regeneration:" out-path))
                    (System/exit 1))))))

(when (= *file* (System/getProperty "babashka.file"))
  (try (apply -main *command-line-args*)
       (catch clojure.lang.ExceptionInfo e
         (binding [*out* *err*] (println (ex-message e)))
         (System/exit 2))))
