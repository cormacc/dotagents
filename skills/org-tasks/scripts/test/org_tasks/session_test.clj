(ns org-tasks.session-test
  "Unit tests for `org-tasks.session`: value syntax, reader references and
  component validation."
  (:require [clojure.test :refer [deftest is testing]]
            [org-tasks.session :as session]))

(def ^:private value "pi:01a248b6-852f-7188-9662-71c5220aa688 xps15 [2026-12-06 Sun 00:17]")

(deftest parse-value-accepts-only-the-whole-value
  (is (= {:id "01a248b6-852f-7188-9662-71c5220aa688" :host "xps15" :start "2026-12-06 Sun 00:17"}
         (session/parse-value value)))
  (is (= value (session/format-value (session/parse-value value))) "round trip")
  (doseq [bad ["01a248b6 xps15 [2026-12-06 Sun 00:17]"
               "pi:x xps15 2026-12-06"
               "pi:x my host [2026-12-06 Sun 00:17]"
               "pi:x h [2026-12-06 00:17]"]]
    (is (nil? (session/parse-value bad)) bad)))

(deftest parse-reference-accepts-the-reader-forms
  (testing "bare ID, pi: ID, whole value and keyword line"
    (is (= {:id "abc-1" :host nil} (session/parse-reference "abc-1")))
    (is (= {:id "abc-1" :host nil} (session/parse-reference "pi:abc-1")))
    (is (= {:id "01a248b6-852f-7188-9662-71c5220aa688" :host "xps15"}
           (session/parse-reference value)))
    (is (= {:id "01a248b6-852f-7188-9662-71c5220aa688" :host "xps15"}
           (session/parse-reference (str "#+SESSION: " value)))))
  (testing "malformed references"
    (doseq [bad ["not an id!" "bad/id" "abc-1 xps15" ""]]
      (is (nil? (session/parse-reference bad)) bad))))

(deftest invalid-components-names-each-bad-part
  (is (= [] (session/invalid-components (session/parse-value value))))
  (is (= [:id] (session/invalid-components {:id "x y" :host "h" :start "2026-12-06 Sun 00:17"})))
  (is (= [:host :start] (session/invalid-components {:id "x" :host "my host" :start "2026-12-06 00:17"}))))
