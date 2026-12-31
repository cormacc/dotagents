(ns org-tasks.markdown-test
  (:require [clojure.string :as str]
            [clojure.test :refer [are deftest is]]
            [org-tasks.markdown :as markdown]))

(defn- md [& lines]
  (markdown/org->markdown {:level 2 :resolve-link #(when-not (str/starts-with? % "no:") %)}
                          (str/join "\n" lines)))

(deftest inline-markup
  (are [org markdown] (= markdown (md org))
    "*b* /i/ +s+ _u_"             "**b** *i* ~~s~~ u"
    "=a*b= ~x`y~"                 "`a*b` ``x`y``"
    "(=--flag=), *a /b/ c*."      "(`--flag`), **a *b* c**."
    "2*3*4 a/b/c snake_case_x"    "2\\*3\\*4 a/b/c snake\\_case\\_x"
    "**** Sub *head*"             "#### Sub **head**"
    "<tag> [2026-12-30 Wed] a|b"  "\\<tag\\> \\[2026-12-30 Wed\\] a\\|b"
    "[[https://a.b/c d][*x* y]]"  "[**x** y](<https://a.b/c%20d>)"
    "[[no:where]] [[no:x][label]]" "no:where label"
    "No![[https://a.b/?x&amp;y][z]]" "No\\![z](<https://a.b/?x&amp;amp;y>)"
    "Go to https://a.b/c_d."      "Go to [https://a.b/c\\_d](<https://a.b/c_d>)."))

(deftest lists
  (is (= (str "Criteria:\n\n- [x] done\n- [ ] half\n  continued\n  - nested\n- **Term**: text\n\nAfter\n\n1. one\n2. two")
         (md "Criteria:" "- [X] done" "- [-] half" "  continued" "  - nested" "- Term :: text"
             "After" "1. one" "2. two"))))

(deftest an-item-goes-on-after-its-block
  (is (= "- a\n  - b\n\n    ```\n    x\n    ```\n\n    after\n  - c\n\nend"
         (md "- a" "  - b" "    #+begin_example" "    x" "    #+end_example" "    after" "  - c" "end"))))

(deftest a-long-line-takes-linear-time
  (let [seconds (fn [n] (let [line (str/join (repeat n "a "))
                              start (System/nanoTime)]
                          (md line)
                          (/ (- (System/nanoTime) start) 1e9)))]
    (is (> 20 (seconds 800000)))))

(deftest blocks-and-tables
  (is (= "```sh\necho *hi*\n* x\n```" (md "#+begin_src sh" "  echo *hi*" "  ,* x" "#+end_src")))
  (is (= "1. one\n\n   ```\n   code\n   ```" (md "1. one" "   #+begin_example" "   code" "   #+end_example")))
  (is (= "> Said *x*" (md "#+BEGIN_QUOTE" "Said /x/" "#+END_QUOTE")))
  (is (= "```\nfixed\n  more\n```" (md ": fixed" ":   more")))
  (is (= "| a | b |\n| --- | --- |\n| `1` |  |" (md "| a | b |" "|---+---|" "| =1= |")))
  (is (= "|  |  |\n| --- | --- |\n| a | b |" (md "| a | b |"))))

(deftest structure-is-never-content-and-content-never-structure
  (is (= "a\n\nb" (md "a" "#+IMPORT: x" "# comment" "" ":PROPERTIES:" ":X: 1" ":END:" "b")))
  (is (= "\\#+begin\\_src open\ntext" (str/replace (md "#+begin_src open" "text") #"^#" "\\\\#"))
      "a block without an end stays visible")
  (is (= "" (md "") (markdown/org->markdown {} nil))))
