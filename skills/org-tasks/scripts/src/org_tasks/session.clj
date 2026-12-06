(ns org-tasks.session
  "`#+SESSION:` change-record references: value syntax, resolution of the
  current session, and the idempotent header writer.

  A reference names a session log on the host that ran it. `ot` writes and
  validates references; it never reads session logs, so a log that is absent
  from this host is never an error.

  The `session-recall` skill's reader loads this namespace from the sibling
  `org-tasks` skill directory, so that both share one definition of the
  syntax. Keep it free of dependencies outside Babashka's built-ins and
  `org-tasks.parser.timestamps`, and keep `parse-value`, `parse-reference`,
  `format-value` and `*hostname*` stable."
  (:require [babashka.fs :as fs]
            [babashka.process :as process]
            [clojure.string :as str]
            [org-tasks.parser.timestamps :as timestamps]))

(def ^:private session-id-pattern "[A-Za-z0-9][A-Za-z0-9._-]*")
(def ^:private host-pattern "[^\\s\\[\\]]+")
(def ^:private start-pattern "\\d{4}-\\d{2}-\\d{2} [^\\s\\]]+ \\d{2}:\\d{2}")

(def ^:private value-re
  (re-pattern (str "^pi:(" session-id-pattern ") (" host-pattern ") "
                   "\\[(" start-pattern ")\\]$")))

(defn parse-value
  "Parse a `#+SESSION:` value. Return `{:id :host :start}`, or nil when the
  value does not match `pi:<id> <host> [<org timestamp>]`."
  [value]
  (when-let [[_ id host start] (and value (re-matches value-re (str/trim value)))]
    {:id id :host host :start start}))

(defn format-value [{:keys [id host start]}]
  (str "pi:" id " " host " [" start "]"))

(defn parse-reference
  "Parse a session reference as a reader accepts it: a bare session ID,
  `pi:<id>`, or a whole `#+SESSION:` value (optionally with the keyword).
  Return `{:id :host}` (`:host` nil when absent), or nil when the reference
  is malformed."
  [s]
  (let [text (-> (str s) str/trim (str/replace #"^#\+SESSION:\s*" ""))
        tokens (str/split text #"\s+")
        id (str/replace (first tokens) #"^pi:" "")]
    (cond
      (= 1 (count tokens))
      (when (re-matches (re-pattern session-id-pattern) id) {:id id :host nil})

      ;; More than one token is a `#+SESSION:` value.
      :else
      (some-> (parse-value text) (select-keys [:id :host])))))

(defn invalid-components
  "Return the keys of `session` (`:id`, `:host`, `:start`) whose values do
  not fit the `#+SESSION:` syntax; empty when the session is valid."
  [{:keys [id host start]}]
  (cond-> []
    (not (re-matches (re-pattern session-id-pattern) (str id))) (conj :id)
    (not (re-matches (re-pattern host-pattern) (str host))) (conj :host)
    (not (re-matches (re-pattern start-pattern) (str start))) (conj :start)))

(def ^:dynamic *getenv*
  "Indirection for environment lookup so tests can supply a session
  without mutating the process environment."
  (fn [k] (System/getenv k)))

(def ^:dynamic *hostname*
  "Return the short host name, or nil when it cannot be found."
  (fn []
    (let [raw (or (some-> (System/getenv "HOSTNAME") str/trim not-empty)
                  (try
                    (let [{:keys [exit out]} (process/shell {:out :string :err :string
                                                             :continue true}
                                                            "hostname")]
                      (when (zero? exit) (str/trim out)))
                    (catch Throwable _ nil))
                  (try (.getHostName (java.net.InetAddress/getLocalHost))
                       (catch Throwable _ nil)))]
      (some-> raw (str/split #"\.") first not-empty))))

(def ^:private session-file-start-re
  ;; pi names a session file `<UTC start>_<session id>.jsonl`, with `-` in
  ;; place of `:` and `.` in the time, e.g.
  ;; `2026-12-06T00-17-30-927Z_01a248b6-....jsonl`.
  #"^(\d{4}-\d{2}-\d{2})T(\d{2})-(\d{2})-(\d{2})(?:-(\d{3}))?Z_(.+)\.jsonl$")

(defn start-from-session-file
  "Return the local-time org timestamp body for `session-file`'s start, or
  nil when its name does not carry a start time for `session-id`."
  [session-file session-id]
  (when session-file
    (when-let [[_ date h m s ms id] (re-matches session-file-start-re
                                                (str (fs/file-name session-file)))]
      (when (= id session-id)
        (try
          (let [instant (java.time.Instant/parse
                         (str date "T" h ":" m ":" s "." (or ms "000") "Z"))]
            (timestamps/format-org-timestamp
             (java.time.LocalDateTime/ofInstant instant (java.time.ZoneId/systemDefault))))
          (catch Throwable _ nil))))))

(defn- normalise-at [at]
  (some-> at str/trim (str/replace #"^\[|\]$" "") not-empty))

(defn current-session
  "Resolve the session to reference from `opts` (`:session`, `:host`, `:at`)
  and the environment (`PI_SESSION_ID`, `PI_SESSION_FILE`). Return
  `{:id :host :start}`, or nil when no session ID is known."
  [opts]
  (let [id (or (some-> (:session opts) str/trim not-empty)
               (some-> (*getenv* "PI_SESSION_ID") str/trim not-empty))]
    (when id
      {:id id
       :host (or (some-> (:host opts) str/trim not-empty)
                 (*hostname*)
                 "unknown-host")
       :start (or (normalise-at (:at opts))
                  (start-from-session-file (*getenv* "PI_SESSION_FILE") id)
                  (timestamps/format-org-timestamp))})))

(def ^:private keyword-line-re #"^#\+[A-Za-z_]+:.*$")

(defn- header-line-count
  "Count the leading lines before the first heading."
  [lines]
  (count (take-while #(not (re-find #"^\*+\s" %)) lines)))

(defn references-session?
  "True when `content` already has a `#+SESSION:` line for `session-id`."
  [content session-id]
  (boolean
   (some (fn [line]
           (when-let [[_ value] (re-matches #"^#\+SESSION:\s*(.*)$" line)]
             (= (first (str/split (str/trim value) #"\s+"))
                (str "pi:" session-id))))
         (str/split-lines (or content "")))))

(defn add-session-line
  "Return `content` with a `#+SESSION:` line for `session` after the last
  existing `#+SESSION:` header line, so the references stay together in start
  order, or else after the last header keyword line. Return `content`
  unchanged when it already references the session ID."
  [content session]
  (if (references-session? content (:id session))
    content
    (let [lines (str/split (or content "") #"\n" -1)
          header (header-line-count lines)
          last-match (fn [re]
                       (last (keep-indexed (fn [i line]
                                             (when (and (< i header) (re-matches re line))
                                               i))
                                           lines)))
          anchor (or (last-match #"^#\+SESSION:.*$") (last-match keyword-line-re))
          at (if anchor (inc anchor) 0)
          line (str "#+SESSION: " (format-value session))]
      (str/join "\n" (concat (take at lines) [line] (drop at lines))))))
