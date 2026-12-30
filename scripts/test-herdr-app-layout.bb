#!/usr/bin/env bb

(require '[babashka.fs :as fs]
         '[babashka.process :as process]
         '[cheshire.core :as json]
         '[clojure.string :as str]
         '[clojure.test :refer [deftest is testing run-tests]])

(def root
  (str/trim (:out @(process/process ["git" "rev-parse" "--show-toplevel"]
                                    {:out :string :err :string}))))
(def script (str (fs/path root "scripts" "herdr-app-layout.bb")))
(load-file script)
(alias 'layout 'herdr-app-layout)

(def main
  {"id" "root" "type" "row"
   "children" [{"id" "sidebar" "type" "column"
                "children" [{"id" "sidebar-lists" "type" "column" "children" []}
                            {"id" "sidebar-footer" "type" "block"}]}
               {"id" "work" "type" "column"
                "children" [{"id" "tabs" "type" "block" "size" {"px" 46} "window_drag" true}
                            {"id" "work-body" "type" "row"
                             "children" [{"id" "sheet" "type" "row"
                                          "children" [{"id" "main" "type" "block"}
                                                      {"id" "panel" "type" "column" "children" []}]}]}
                            {"id" "work-bottom" "type" "row" "children" []}]}]})

(defn ids [node id]
  (->> (tree-seq map? #(get % "children") node)
       (some #(when (= id (get % "id")) %))
       (#(get % "children"))
       (mapv #(get % "id"))))

(deftest inserts-local-blocks-before-anchors
  (let [out (layout/build main "9.9.9")]
    (is (= ["tab-row" "work-split" "work-bottom"] (ids out "work")))
    (is (= ["tabs" "org-kanban-button"] (ids out "tab-row")))
    (is (= ["work-body" "org-tasks"] (ids out "work-split")))
    (is (= ["main" "panel"] (ids out "sheet")))
    (testing "the row takes the tabs' height, and the tabs keep the window drag"
      (let [row (get-in out ["children" 1 "children" 0])]
        (is (= {"px" 46} (get row "size")))
        (is (= {"id" "tabs" "type" "block" "window_drag" true} (get-in row ["children" 0])))))
    (is (= ["sidebar-lists" "system" "herdr-orch" "sidebar-footer"] (ids out "sidebar")))
    (is (= {"name" "main" "version" "9.9.9"} (get out "cloned_from")))))

(deftest fails-when-shipped-main-moves-an-anchor
  (testing "missing anchor"
    (doseq [[anchor path] {"work-bottom" ["children" 1 "children"]
                           "tabs" ["children" 1 "children"]
                           "work-body" ["children" 1 "children"]}]
      (let [bad (update-in main path #(vec (remove (fn [n] (= anchor (get n "id"))) %)))]
        (is (thrown-with-msg? clojure.lang.ExceptionInfo (re-pattern (str "no " anchor " in")) (layout/build bad "1"))))))
  (testing "missing container"
    (let [bad (update main "children" #(vec (take 1 %)))]
      (is (thrown-with-msg? clojure.lang.ExceptionInfo #"no container work" (layout/build bad "1"))))))

(defn run! [& args]
  @(process/process (into ["bb" script] args) {:out :string :err :string}))

(deftest check-mode-reports-drift
  (let [dir (fs/create-temp-dir {:prefix "herdr-app-layout-"})
        main-path (str (fs/path dir "main.json"))
        out (str (fs/path dir "out.json"))]
    (try
      (spit main-path (json/generate-string main))
      (is (zero? (:exit (run! "write" "--main" main-path "--out" out "--version" "1"))))
      (is (zero? (:exit (run! "check" "--main" main-path "--out" out "--version" "1"))))
      (is (= 1 (:exit (run! "check" "--main" main-path "--out" out "--version" "2"))))
      (finally (fs/delete-tree dir)))))

(let [{:keys [fail error]} (run-tests)]
  (System/exit (if (zero? (+ fail error)) 0 1)))
