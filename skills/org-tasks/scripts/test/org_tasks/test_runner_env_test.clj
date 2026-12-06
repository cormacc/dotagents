(ns org-tasks.test-runner-env-test
  "Fails when a test process can see herdr-orch round metadata. A delegated
  child inherits HERDR_ORCH_* variables, and a test that reads them passes
  only inside a round; `bb test` and `bb test-clojure` clear them."
  (:require [clojure.string :as str]
            [clojure.test :refer [deftest is]]))

(deftest no-herdr-orch-round-variables-are-visible
  (is (empty? (filter #(str/starts-with? % "HERDR_ORCH_") (keys (System/getenv))))
      "the test runner passed HERDR_ORCH_* variables to the tests"))
