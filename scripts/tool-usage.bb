#!/usr/bin/env bb
;; Tool-call frequency and tool-result size by tool name, from pi session JSONL.
;; Reads sizes and usage metadata only; no tool-result or prompt text is printed.
(require '[cheshire.core :as json]
         '[clojure.java.io :as io]
         '[clojure.string :as str])

(def usage
  (str "Usage: bb tool-usage [--root DIR] [--since YYYY-MM-DD] [--sessions N] [--match TEXT] [--system-contains TEXT] [--files LIST]\n"
       "\n"
       "Report, for each tool name: calls, nested calls (inside codemode and other\n"
       "callers), result characters, argument characters, sessions that used it, and\n"
       "the context tokens at its first use in each session. Output is JSON.\n"
       "\n"
       "--root      session directory (default: $PI_CODING_AGENT_DIR/sessions or ~/.pi/agent/sessions)\n"
       "--since     only session files whose name starts at or after this date\n"
       "--sessions  newest N session files after the other filters (default: 200)\n"
       "--match     only session files whose path contains TEXT\n"
       "--system-contains  only sessions with a system message that contains TEXT,\n"
       "            for example '# Reviewer Agent' for herdr-orch reviewer children\n"
       "--files     only the session files named in LIST, one path per line\n"))

(defn require-value [flag value]
  (when (or (nil? value) (str/starts-with? value "--"))
    (throw (ex-info (str flag " requires a value") {:flag flag})))
  value)

(defn parse-args [args]
  (loop [opts {:root (str (or (System/getenv "PI_CODING_AGENT_DIR")
                              (str (System/getProperty "user.home") "/.pi/agent"))
                          "/sessions")
               :sessions 200}
         xs args]
    (if (empty? xs)
      opts
      (let [[flag value & more] xs]
        (case flag
          ("--help" "-h") (recur (assoc opts :help? true) (rest xs))
          "--root" (recur (assoc opts :root (require-value flag value)) more)
          "--since" (recur (assoc opts :since (require-value flag value)) more)
          "--match" (recur (assoc opts :match (require-value flag value)) more)
          "--files" (recur (assoc opts :files (require-value flag value)) more)
          "--system-contains" (recur (assoc opts :system-contains (require-value flag value)) more)
          "--sessions" (recur (assoc opts :sessions (Long/parseLong (require-value flag value))) more)
          (throw (ex-info (str "Unknown argument: " flag) {:flag flag})))))))

(defn json-lines [file]
  (with-open [reader (io/reader file)]
    (doall (keep #(try (json/parse-string % true) (catch Exception _ nil)) (line-seq reader)))))

(defn text-chars [content]
  (if (string? content)
    (count content)
    (reduce + 0 (keep #(when (= "text" (:type %)) (count (or (:text %) ""))) content))))

(defn context-tokens [usage]
  (+ (long (or (:input usage) 0)) (long (or (:cacheRead usage) 0)) (long (or (:cacheWrite usage) 0))))

(def wrapper-words #{"cd" "source" "export" "set" "timeout" "env" "time" "(cd" "mkdir"})

(defn command-word
  "The first word of the first shell segment that is not a wrapper such as `cd`.
  Only this word is reported, never the command text."
  [command]
  (or (->> (str/split (or command "") #"&&|\|\||;|\n")
           (map #(first (str/split (str/trim %) #"\s+")))
           (remove #(or (str/blank? %) (wrapper-words %) (re-matches #"[A-Z_]+=.*" %) (re-matches #"[0-9]+" %)))
           first)
      "?"))

(defn later-request-counts
  "For each entry index, the assistant requests that descend from the entry in
  the session tree, not through a compaction. A branch (such as a pi-context
  `branch_summary`) leaves the abandoned path out of the new path's count.
  Pi appends entries, so a parent always precedes its children. Entries
  without an `id` chain to the entry before them."
  [entries]
  (let [entries (vec entries)
        ids (vec (map-indexed (fn [i e] (or (:id e) [::index i])) entries))
        index-of (zipmap ids (range))
        parent (vec (map-indexed (fn [i e]
                                   (if (contains? e :id)
                                     (index-of (:parentId e))
                                     (when (pos? i) (dec i))))
                                 entries))
        assistant? #(and (= "message" (:type %)) (= "assistant" (get-in % [:message :role])))]
    (reduce (fn [counts i]
              (let [e (entries i)
                    p (parent i)]
                (if (or (nil? p) (= "compaction" (:type e)))
                  counts
                  (update counts p + (if (assistant? e) 1 0) (counts i)))))
            (vec (repeat (count entries) 0))
            (range (dec (count entries)) -1 -1))))

(defn analyse-session
  "Per-tool rows for one session. Replay estimates the tokens that each tool
  result adds to later requests: chars/4 times the assistant requests that
  descend from it, until the next compaction."
  [entries]
  (let [entries (vec entries)
        counts (later-request-counts entries)
        messages (keep-indexed (fn [i e] (when (= "message" (:type e)) [i (:message e)])) entries)
        later-requests counts
        state (reduce
               (fn [acc [i m]]
                 (case (:role m)
                   "assistant"
                   (let [ctx (context-tokens (:usage m))
                         calls (filter #(= "toolCall" (:type %)) (:content m))]
                     (-> (reduce (fn [a c]
                                   (let [n (:name c)]
                                     (-> a
                                         (update-in [:tools n :calls] (fnil inc 0))
                                         (update-in [:tools n :arg-chars] (fnil + 0) (count (json/generate-string (:arguments c))))
                                         (update-in [:tools n :first-ctx] #(or % ctx))
                                         (cond-> (= "bash" n)
                                           (assoc-in [:bash-word (:id c)] (command-word (get-in c [:arguments :command])))))))
                                 acc calls)
                         (update :requests inc)
                         (update :first-request-ctx #(or % ctx))
                         (update :processed + ctx)))
                   "toolResult"
                   (let [n (:toolName m)
                         chars (text-chars (:content m))]
                     (-> (reduce (fn [a nc] (update-in a [:tools (:name nc) :nested] (fnil inc 0)))
                                 acc (get-in m [:nestedCalls :calls]))
                         (update-in [:tools n :result-chars] (fnil + 0) chars)
                         (update-in [:tools n :errors] (fnil + 0) (if (:isError m) 1 0))
                         (update-in [:tools n :replay-tokens] (fnil + 0) (quot (* chars (later-requests i)) 4))
                         (update-in [:tools n :results] (fnil conj []) [chars (quot (* chars (later-requests i)) 4)])
                         (cond-> (= "bash" n)
                           (-> (update-in [:bash-words (get-in acc [:bash-word (:toolCallId m)] "?") :calls] (fnil inc 0))
                               (update-in [:bash-words (get-in acc [:bash-word (:toolCallId m)] "?") :replay-tokens]
                                          (fnil + 0) (quot (* chars (later-requests i)) 4))))))
                   acc))
               {:tools {} :requests 0 :processed 0}
               messages)]
    state))

(defn percentile [xs p]
  (when (seq xs)
    (let [v (vec (sort xs))]
      (nth v (min (dec (count v)) (long (Math/floor (* p (count v)))))))))

(defn session-files [{:keys [root since match sessions files]}]
  (->> (if files
         (map io/file (remove str/blank? (str/split-lines (slurp files))))
         (file-seq (io/file root)))
       (filter #(and (.isFile %) (str/ends-with? (.getName %) ".jsonl")))
       (filter #(or (nil? since) (>= (compare (subs (.getName %) 0 (min 10 (count (.getName %)))) since) 0)))
       (filter #(or (nil? match) (str/includes? (.getPath %) match)))
       (sort-by #(.getName %) #(compare %2 %1))
       (take sessions)))

(defn report [opts]
  (let [files (session-files opts)
        sessions (cond->> (map json-lines files)
                   (:system-contains opts)
                   (filter (fn [entries]
                             (some #(and (= "system" (get-in % [:message :role]))
                                         (str/includes? (str (get-in % [:message :content])) (:system-contains opts)))
                                   entries))))
        per (map analyse-session sessions)
        tool-names (sort (distinct (mapcat (comp keys :tools) per)))
        processed (reduce + 0 (map :processed per))
        rows (for [n tool-names
                   :let [using (filter #(get-in % [:tools n]) per)
                         rs (keep #(get-in % [:tools n]) per)
                         sum #(reduce + 0 (keep % rs))
                         firsts (keep :first-ctx rs)
                         replay (sum :replay-tokens)]]
               {:tool (if (keyword? n) (name n) n)
                :calls (sum :calls)
                :nested-calls (sum :nested)
                :errors (sum :errors)
                :result-chars (sum :result-chars)
                :arg-chars (sum :arg-chars)
                :replay-tokens-est replay
                :replay-share (if (pos? processed) (double (/ replay processed)) 0.0)
                :sessions-used (count (filter #(pos? (+ (or (:calls %) 0) (or (:nested %) 0))) rs))
                :first-use-context-tokens {:median (percentile firsts 0.5) :p90 (percentile firsts 0.9) :sum (reduce + 0 firsts)}
                :requests-in-using-sessions (reduce + 0 (map :requests using))
                :result-chars-per-call (let [cs (map first (mapcat :results rs))]
                                         {:p50 (percentile cs 0.5) :p90 (percentile cs 0.9) :max (when (seq cs) (apply max cs))})
                :replay-share-from-results-over-8k-chars
                (if (pos? replay)
                  (double (/ (reduce + 0 (keep (fn [[c r]] (when (> c 8000) r)) (mapcat :results rs))) replay))
                  0.0)})
        bash-words (->> (mapcat (comp seq :bash-words) per)
                        (reduce (fn [a [w v]] (-> a (update-in [w :calls] (fnil + 0) (:calls v 0))
                                                  (update-in [w :replay-tokens] (fnil + 0) (:replay-tokens v 0))))
                                {})
                        (map (fn [[w v]] (assoc v :word w :replay-share (if (pos? processed) (double (/ (:replay-tokens v) processed)) 0.0))))
                        (sort-by (comp - :replay-tokens))
                        (take 15))]
    {:schema "tool-usage/v1"
     :root (:root opts)
     :since (:since opts)
     :match (:match opts)
     :system-contains (:system-contains opts)
     :sessions (count per)
     :files-scanned (count files)
     :sessions-with-requests (count (filter #(pos? (:requests %)) per))
     :requests (reduce + 0 (map :requests per))
     :processed-input-tokens processed
     :median-session-context-at-first-request (percentile (keep #(when (pos? (:requests %)) (:first-request-ctx %)) per) 0.5)
     :tools (vec (sort-by (comp - :replay-tokens-est) rows))
     :bash-command-words (vec bash-words)}))

(let [opts (parse-args *command-line-args*)]
  (cond
    (:help? opts) (do (print usage) (flush))
    (not (pos? (:sessions opts))) (throw (ex-info "--sessions must be positive" {}))
    (not (.isDirectory (io/file (:root opts)))) (throw (ex-info (str "Session root is not a directory: " (:root opts)) {}))
    :else (println (json/generate-string (report opts) {:pretty true}))))
