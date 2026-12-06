(ns herdr-orch.cli
  (:require [babashka.classpath :as classpath]
            [babashka.fs :as fs]
            [babashka.process :as process]
            [cheshire.core :as json]
            [clojure.edn :as edn]
            [clojure.java.io :as io]
            [clojure.string :as str]
            [herdr-orch.call-env :as call-env]
            [herdr-orch.core :as core]
            [herdr-orch.routing :as routing]
            [herdr-orch.runtime :as herdr]
            [herdr-orch.ledger :as ledger]
            [herdr-orch.measurement :as measurement]
            [herdr-orch.pi-adapter :as pi-adapter]
            [herdr-orch.quota-credentials :as quota-credentials]
            [herdr-orch.traits :as traits]
            [herdr-orch.usage :as usage-mod]
            [herdr-orch.workflows :as workflows])
  (:import [java.io ByteArrayOutputStream]
           [java.nio.channels FileChannel]
           [java.nio.charset StandardCharsets]
           [java.nio.file Files FileAlreadyExistsException Paths StandardOpenOption]
           [java.util UUID]))

(def usage "oh pane split|run|read|wait-output|send-text|send-keys|close|list|current|get|layout|rename\noh tab create|list|focus\noh ws create|list|focus\n\nRAW AGENT CONTROL\n  oh agent start|prompt|wait|read|send-keys|focus|rename|list|get\n\nDELEGATION TASK PROTOCOL\n  oh task run|start [<persona>] --task TEXT [--context fresh|fork] [--tab] [--spawns NAMES|none] [options]\n  oh task run|start --context measurement --measurement-config PATH --task TEXT [--tab|--split] [options]\n  oh task collect <full-task-uuid> [--wait --timeout MS] [--close] [--format text] [--raw]\n  oh task collect --any [--wait --timeout MS] [--close] [--format text] [--raw]\n  oh task status [--include-failed] | status <full-task-uuid> | list [--include-failed] [--format text] [--raw]\n  oh task publish --status STATUS --summary TEXT [--artifact RELATIVE-PATH]* [--finding TEXT]* [--next TEXT] [--process TEXT]* [--task UUID] [--notify-timeout MS]\n  oh task prune <full-task-uuid>\n  oh task poke <full-task-uuid>\n  oh task continue <full-task-uuid> --task TEXT [--wait]\n  oh task close <full-task-uuid> | oh task close --settled\n  oh task orphans [--close | --prune]\n  oh task compact <full-task-uuid> | oh task compact --closed\n  oh task harvest [--format text]\n\nDISCOVERY\n  oh roster [--format json|markdown|org] [--section all|personas|traits|models|workflows] [--detail]\n  oh usage [--provider NAME]* [--harness pi|claude|codex] [--fresh] [--format json|markdown|text|status] [--detail]\n  oh route --request PATH [--cached-only]\n\nWORKTREE TEARDOWN\n  oh worktree list [--all] [--format json]\n  oh worktree remove <full-task-uuid> [--branch]\n\noh spawn \"<shell command>\"\n\nspawn creates an unfocused tab, runs an ordinary shell command in its root pane, and reports that pane id. It never delegates; use `oh task run <persona>` for a persona.\nroster lists the resolved personas, traits, model aliases, and workflow skills for this checkout. It never contacts Herdr. JSON is the default; markdown and org are human renderings, and --section/--detail apply only to them.\nusage reports owned subscription evidence using Pi credentials by default; --harness selects an explicit native credential context. It never contacts Herdr, refreshes credentials or installs software. --provider is repeatable; anthropic includes its named Pi accounts, or select anthropic-<N> alone. Other unconfigured names are usage errors; --fresh bypasses cache TTL but not in-flight collection or failure backoff; --detail (markdown only) adds scope bounds and reset times. --format status prints one plain line for a status bar such as Herdr's tab_bar_right.\n--notify-timeout bounds the settle wait before the advisory parent push under the non-blocking policy (default 30000 ms).\nDelegated children use a new tab in the caller's workspace; --tab is optional.\n--spawns overrides the persona's `spawns:` allow-list (whitespace/comma separated); the literal `none` forces a leaf.\n--trait NAME is repeatable and adds one explicit metadata trait selection, appended after a persona's own `extends`/`traits:` composition.\n--context fresh (the default) starts a fresh child, with or without a persona; --context fork starts a pi child that inherits the completed earlier turns of the caller's own pi session, not the current turn that delegates; put same-turn findings in the assignment. \"Spawn a subagent\" means fresh and \"fork a subagent\" means fork.\n--context measurement runs a pi subject headless under a detached supervisor, with only the treatment and tools that --measurement-config names and the literal assignment; it takes no persona, --trait, --prompt-extra, --retro, --no-retro or --spawns. No pane opens unless --tab or --split requests a read-only monitor. The supervisor publishes the result; collect it as usual. Execution success is not an answer-quality score.\n--worktree <path> (on task run/start) uses an existing linked checkout in the same repository; --worktree new creates a managed checkout with recursive recorded submodules as linked worktrees of shared repositories, Git-locked for guarded deepest-first teardown by `oh worktree remove`. Missing objects use a non-interactive fetch; unavailable content refuses launch. Publication retains module-tip refs before containing gitlinks and never pushes them. Without the flag, an initial or read-only child uses the caller's checkout and an additional concurrent write-enabled child receives a managed checkout.\nworktree list --all lists every worktree round under the assignment root with its reconciliation and display string. It needs no caller session and writes neither the ledger nor Git.\nEach reconciliation reports :integration -- empty, ancestor, content, absent, branch-missing or unknown -- for the branch's work against the caller's HEAD; content covers a squash or cherry-pick.\nworktree remove keeps the branch. --branch also deletes it, but only when :integration is empty, ancestor or content, and refuses before any removal otherwise. Owned module branches are deleted when a retained module ref or their base protects the tip and nothing else references them.\n--scope PATH is repeatable on task run/start and requires a worktree. A trailing / declares a directory prefix; other paths match exactly. Reconciliation reports excess paths without refusing them.\n\n\nVerb semantics -- guards, refusal cases, precedence, and ledger fields -- are in scripts/docs/contract.md.\nOpaque assignment input is --task, --task-file, or stdin.")
(defn fail [message data] (throw (ex-info message data)))
(defn usage-error [message data]
  (throw (ex-info message (assoc data :error-kind :usage))))
(defn now [] (str (java.time.Instant/now)))
;; The knobs below parse in `call-env/env->settings`; these names keep the parsers
;; and defaults callable from the CLI namespace.
(def ^:private parse-positive call-env/parse-positive)
(defn parse-poll-interval [raw] (parse-positive raw call-env/default-poll-interval-ms))
(defn- knob [k] (get-in (call-env/settings) [:settings k]))
(defn poll-interval-ms [] (knob :poll-interval-ms))
;; Bounds the settle wait before the advisory parent push only.
(def default-notify-timeout-ms 30000)
(defn parse-notify-timeout [raw] (parse-positive raw default-notify-timeout-ms))
;; Throttle floor for WAITING result items.
(def default-waiting-interval-min-ms call-env/default-waiting-interval-min-ms)
(defn parse-waiting-interval-min [raw] (parse-positive raw default-waiting-interval-min-ms))
(defn waiting-interval-min-ms [] (knob :waiting-interval-min-ms))
;; Each stream snapshot reads at most this many immutable item files and this many bytes per
;; file. Over-limit streams refuse rather than treating an unseen terminal as unsealed.
(def default-max-stream-items call-env/default-max-stream-items)
(defn parse-max-stream-items [raw] (parse-positive raw default-max-stream-items))
(defn max-stream-items [] (knob :max-stream-items))
;; Fixed, not an env knob: an over-limit envelope refuses, and no operator has ever
;; needed a different ceiling. Make it configurable when one does.
(def max-envelope-bytes 65536)
;; Bounds the settle wait `close` and `continue` make before reading liveness (see
;; `settle-and-list!`). Capture makes no such
;; wait at all any more, so this budget is spent only by a verb an operator invoked.
;; The default is deliberately larger than `default-notify-timeout-ms`: a non-blocking
;; child publishing while its parent sits inside a collect reads `working` for that entire
;; notify wait (the parent, mid-collect, never settles idle/done), so a parent acting the
;; instant its collect returns still meets a `working` child, and a budget at or below
;; 30 000 ms would miss it.
(def default-settle-close-ms call-env/default-settle-close-ms)
(defn parse-settle-close [raw] (parse-positive raw default-settle-close-ms))
(defn settle-close-ms [] (knob :settle-close-ms))
;; Single source of truth for delegation value-less flags. The raw tab/workspace create and
;; pane split `--focus` operator flag is scoped to those commands by `boolean-flags-for`; both
;; argv consumers use the same resolved set so no value-less flag swallows the next element.
(def boolean-flags #{"--wait" "--print-prompt" "--retro" "--no-retro" "--tab" "--split" "--any" "--settled" "--clear" "--raw" "--close" "--closed" "--abandon" "--prune" "--detail" "--include-failed" "--fresh" "--cached-only" "--full"})
(defn boolean-flags-for [group op]
  (cond-> boolean-flags
    (or (and (#{"tab" "ws"} group) (= "create" op))
        (and (= "pane" group) (= "split" op))) (conj "--focus")
    (and (= "worktree" group) (= "list" op)) (conj "--all")
    (and (= "worktree" group) (= "remove" op)) (conj "--branch")))
(defn option-map [args flags known]
  (loop [xs args out {}]
    (if-let [x (first xs)]
      (cond (= "--" x) (assoc out :native (vec (next xs)))
            (str/starts-with? x "--")
            (let [key (keyword (subs x 2))]
              (when-not (and (known key) (or (not= key :all) (flags x)))
                (usage-error "unknown option" {:option x}))
              (if (flags x)
                (recur (next xs) (assoc out key true))
                (let [value (second xs)]
                  (when-not value (usage-error "option requires a value" {:option x}))
                  (recur (nnext xs) (update out key (fnil conj []) value)))))
            :else (recur (next xs) (update out :_ (fnil conj []) x)))
      out)))
(defn one [opts k]
  (let [value (get opts k)]
    (when (and (sequential? value) (< 1 (count value)))
      (usage-error "option may be specified only once" {:option (str "--" (name k)) :values (vec value)}))
    (if (sequential? value) (first value) value)))
(defn all [opts k] (get opts k []))
(defn task-text [opts]
  (let [choices (remove nil? [(one opts :task) (one opts :task-file) (when (and (nil? (one opts :task)) (nil? (one opts :task-file)) (nil? (System/console))) "-")])]
    (when-not (= 1 (count choices)) (usage-error "provide exactly one of --task, --task-file, or stdin" {}))
    (let [v (first choices)] (cond (= v "-") (slurp *in*) (and (one opts :task-file) (= v (one opts :task-file))) (slurp v) :else v))))
(defn persona-names [dir]
  (if (fs/directory? dir)
    (mapv #(str (fs/strip-ext (fs/file-name %))) (fs/glob dir "*.md" {:follow-links true}))
    []))
;; `$HOME` wins over `user.home` (see `call-env/home`): it is what keeps a subprocess test
;; hermetic, which is how the harness `:extra-args` override was first observed
;; contaminating the suite.
(defn home-directory [] (call-env/home))
(declare launcher-bin)
(defn skill-directory []
  (fs/parent (fs/parent (fs/path (launcher-bin)))))
;; Shipped personas and config are siblings of `scripts/`, so both derive from
;; the resolved launcher path rather than the assignment root or current working directory.
(defn fork-adapter-file [] (str (fs/path (skill-directory) "scripts" "pi" "fork-adapter.ts")))
(defn packaged-personas-directory []
  (str (fs/path (skill-directory) "subagents")))
(defn persona-directories []
  (core/persona-directories (ledger/assignment-root) (home-directory) (packaged-personas-directory)))
(defn available-personas []
  (let [directories (persona-directories)]
    (->> directories
         (mapcat persona-names)
         distinct
         ;; Resolve each name through the same ordered lookup used by direct lookup and
         ;; spawn-policy validation; the predicate also ignores a vanished file safely.
         (filter #(core/resolve-persona (fn [path] (fs/exists? path)) directories %))
         sort vec)))
(defn roster [persona]
  (let [path (core/resolve-persona (fn [path] (fs/exists? path)) (persona-directories) persona)]
    (or (some-> path fs/path)
        (fail "persona not found in project, home, or packaged roster" {:persona persona :available (available-personas)}))))
(defn trait-directories []
  (traits/trait-directories (ledger/assignment-root) (home-directory) (skill-directory)))
;; `hint`, when supplied, is the inline-only remedy ("write it as code or fix the trait
;; name") -- meaningless for a `traits:`/`--trait` explicit selection, which names a real
;; configured trait rather than incidental body prose, so those callers omit it.
(defn- trait-resolution-failure! [message trait directories & [hint]]
  (fail (str "trait `" trait "` " message "; searched layers: "
             (str/join ", " (map #(str (:source %) "=" (:directory %)) directories))
             (when hint (str "; " hint)))
        {:trait trait
         :searched-layers (mapv :source directories)
         :searched-paths (vec (mapcat #(traits/trait-candidate-paths % trait) directories))}))
(defn- interpolation-failure! [message trait directories]
  (trait-resolution-failure! message trait directories "write it as code or fix the trait name"))
;; A `traits:` frontmatter value is parsed the same way for a base and a derived persona;
;; `persona`/`frontmatter` may be nil (no base), in which case there is nothing to declare.
(defn- traits-frontmatter-names [persona frontmatter]
  (some->> (:traits frontmatter) (core/parse-trait-list persona)))
;; One-level `extends`: resolve the named base through the same roster lookup as the
;; top-level persona, then reject a base that itself declares `extends` -- which also
;; rejects self-reference (a persona extending itself always fails this same check)
;; without a graph traversal or cycle detector (see contract.md Persona composition).
(defn- resolve-base [directories persona frontmatter]
  (when-some [base-name (:extends frontmatter)]
    (let [base-path (core/resolve-persona (fn [p] (fs/exists? p)) directories base-name)]
      (when-not base-path
        (fail (str "persona `" persona "` extends unresolvable persona `" base-name "`")
              {:persona persona :extends base-name}))
      (let [base-text (slurp (str base-path))
            base-frontmatter (core/parse-frontmatter base-text)]
        (when (:extends base-frontmatter)
          (fail (str "persona `" persona "` base `" base-name "` itself declares `extends`; only one level of inheritance is resolved")
                {:persona persona :base base-name :base-extends (:extends base-frontmatter)}))
        {:name base-name :path (str base-path) :frontmatter base-frontmatter
         :body (:body (traits/split-frontmatter base-text))}))))
;; Resolves one-level `extends` plus `traits:`/`--trait` metadata composition, then
;; substitutes through the existing interpolator in one pass. Scalar runtime settings
;; inherit with the derived declaration winning (`name`/`description` stay local, never
;; inherited); every caller below reads this effective `:frontmatter`, not the raw one.
;; Metadata trait names -- base first, derived second, explicit `--trait` selections last --
;; are deduplicated and validated regardless of length (unlike an incidental short inline
;; candidate); a name the body already carries inline is left alone rather than appended a
;; second time, using `traits/inline-trait-names` (the same tokenizer, read-only) to decide.
;; The single `traits/interpolate` call below then substitutes the whole composed text --
;; base body, derived body, and any appended metadata fragments -- exactly once.
(defn- trait-interpolation [persona path persona-text explicit-traits]
  (let [;; A nil `persona-text` is a persona-less launch: no role text, an empty effective
        ;; frontmatter, and only explicit traits to compose.
        frontmatter (if persona-text (core/parse-frontmatter persona-text) {})
        base (resolve-base (persona-directories) persona frontmatter)
        {derived-frontmatter-block :frontmatter derived-body :body} (traits/split-frontmatter persona-text)
        composed-body (str (:body base) derived-body)
        effective-frontmatter (if base (merge (dissoc (:frontmatter base) :name :description) frontmatter) frontmatter)
        directories (trait-directories)
        metadata-names (distinct (concat (traits-frontmatter-names (:name base) (:frontmatter base))
                                          (traits-frontmatter-names persona frontmatter)
                                          explicit-traits))]
    (doseq [trait metadata-names]
      (when-not (traits/tokenizable-name? trait)
        (trait-resolution-failure! "is not a substitutable trait name (a lowercase letter followed by lowercase letters, digits or `-`)" trait directories))
      (when-not (traits/resolve-trait #(fs/exists? %) directories trait)
        (trait-resolution-failure! "was not found in the searched layers" trait directories)))
    (let [inline (traits/inline-trait-names composed-body)
          missing (remove inline metadata-names)
          appended (apply str (map #(str "\n\n%" %) missing))
          result (traits/interpolate {:text (str derived-frontmatter-block composed-body appended)
                                      :directories directories
                                      :exists? #(fs/exists? %)
                                      :read-text slurp})]
      (when-let [trait (first (filter #(< 2 (count %)) (:unknowns result)))]
        (interpolation-failure! "was not found in the searched layers" trait directories))
      (when-let [trait (first (:repeats result))]
        (interpolation-failure! "appears more than once in the persona body" trait directories))
      (let [sources (mapv #(select-keys % [:trait :source :path]) (:resolved result))]
        (cond-> {:persona-path (some-> path str) :frontmatter effective-frontmatter
                 :persona-text (:text result)
                 :traits (mapv :trait sources) :trait-sources sources}
          base (assoc :base-persona (:name base))
          (or base (seq sources)) (assoc :composed-content (:text result)))))))
(defn composed-persona-path [task persona]
  (str (fs/path (ledger/assignment-root) ".tmp" "herdr-orch" "composed" (str task "-" persona ".md"))))
(defn materialize-persona! [composition task persona]
  (if-let [content (:composed-content composition)]
    (let [path (composed-persona-path task persona)]
      (fs/create-dirs (fs/parent path))
      (spit path content)
      (-> composition (assoc :persona-path path) (dissoc :composed-content)))
    composition))
(defn child-name [persona task] (str persona "-" (subs task 0 8)))
(defn launcher-bin []
  (or (get-in (call-env/settings) [:paths :orch-bin])
      (let [candidate (fs/path (ledger/assignment-root) "skills" "herdr-orch" "scripts" "oh")]
        (when (fs/exists? candidate) (str (fs/absolutize candidate))))
      (fail "could not resolve oh launcher" {})))
(defn default-config-path []
  (str (packaged-personas-directory) "/config.edn"))
(defn config-file [path]
  (when (fs/exists? path) (core/parse-config (str path) (slurp (str path)))))
;; Loader precedence: shipped default ← home override ← project override (project
;; wins), merged with `core/merge-config`. A missing override file is silently ignored;
;; a missing shipped default is fatal. `home` is an explicit argument (defaulting to
;; `home-directory`) so in-process callers/tests can inject it directly rather than going
;; through the environment.
(defn config
  ([] (config (home-directory)))
  ([home]
   (let [default-path (default-config-path)
         home-path (fs/path home ".agents" "subagents" "config.edn")
         project-path (fs/path (ledger/assignment-root) ".agents" "subagents" "config.edn")]
     ;; Each loaded layer keeps its path so a merged-config error names the file that defines the
     ;; offending key; a layer is absent only when its file is.
     (let [layers (into [{:path (str default-path)
                          :config (or (config-file default-path) (fail "missing shipped default config" {:path default-path}))}]
                        (keep (fn [path] (when-let [config (config-file path)] {:path (str path) :config config})))
                        [home-path project-path])]
       (core/validate-merged-config! (apply core/merge-config (map :config layers)) layers)))))
;; The spawning agent's own model, feeding `resolve-model`'s same-kind inheritance tier.
;; `oh` injects HERDR_ORCH_MODEL into every child it spawns, so a child spawning a
;; grandchild reads back the model it was itself started with; at the root, where nothing
;; injected it, fall back to the harness's own environment. Inheritance is one level at
;; every depth because each spawn only ever reads its immediate parent's value.
;; Only pi's variables are read, and only when the parent actually is pi: claude and codex
;; expose no verified equivalent, and an unrelated PI_MODEL left in the shell of a
;; claude/codex root would otherwise be inherited as if it were that root's model.
(defn parent-model-of
  "The inherited model of a parent of `parent-kind`, from the :parent values of
  `call-env/env->settings`."
  [{:keys [model pi-model pi-provider]} parent-kind]
  (or model
      (when (= "pi" parent-kind)
        (when-let [model pi-model]
          (if-let [provider pi-provider] (str provider "/" model) model)))))
(defn- parent-values [] (:parent (call-env/settings)))
(defn parent-model [parent-kind] (parent-model-of (parent-values) parent-kind))
;; Mirrors `parent-model`'s mechanism and pi-only root fallback exactly: `oh` injects
;; HERDR_ORCH_EFFORT into every child it spawns (always, since effort always resolves to
;; a level), so a child spawning a grandchild reads back the level it was itself started
;; with. At the root, only pi exposes a verified equivalent (`PI_REASONING_LEVEL`, set by
;; pi 0.87.1's bash tool); claude and codex expose none, so a stray value left in a
;; claude/codex root's shell must not be read as that root's level.
(defn parent-effort-of
  "The inherited effort of a parent of `parent-kind`, from the :parent values of
  `call-env/env->settings`."
  [{:keys [effort pi-reasoning-level]} parent-kind]
  (or effort (when (= "pi" parent-kind) pi-reasoning-level)))
(defn parent-effort [parent-kind] (parent-effort-of (parent-values) parent-kind))
(defn parent-identity []
  (let [identity (herdr/identity! (herdr/selected!))]
    (assoc identity
           :parent-model (parent-model (:parent-kind identity))
           :parent-effort (parent-effort (:parent-kind identity)))))
;; Composed from the resolved spawn policy, not the persona name: any persona whose
;; policy is non-empty gets the delegation sentence, everyone else the leaf sentence.
;; The closing sentence is the one lifecycle rule a child must be *told*, because it is the
;; one the CLI cannot enforce: only an entry's owner may close it, and for a grandchild that
;; owner is this child. It lives here, composed once for every spawner, rather than repeated
;; in each persona that happens to delegate.
;; Closeout fix (P2): the close-before-publish sentence this used to carry is deleted, not
;; reworded -- `assert-children-discharged!` now refuses `publish` mechanically while a
;; child still owns an open round, and that refusal already names the exact remedy
;; (`collect`, then `close` or `prune`) at the one moment it is actionable, which is a
;; guard added while its prose survived doing the identical job worse: standing advice a
;; child can ignore, versus a refusal it cannot. Restating it here would be exactly the
;; failure phase 2 existed to prevent.
(defn delegation-guidance [spawns]
  (if (seq spawns)
    (str "You may spawn at most one blocking " (str/join " or " spawns)
         " only when a factual gap or material judgment blocks progress; that child must remain a leaf.")
    "You are a leaf: do not spawn subagents."))
(defn retro-instruction [retro-skill]
  (when retro-skill
    (str "\nBefore publishing, apply steps 1-2 of " retro-skill " to your own session, using that skill's own threshold and signal categories."
         "\nEmit each surviving candidate as one `--process` item shaped `signal → category → proposed rule` (at most five)."
         "\nEmit nothing when the session does not meet that threshold; an absent PROCESS section is a valid outcome, not a failure."
         "\nDo not choose a destination, load `self-improvement`, run `ot`, or edit any instruction file: the parent owns approval and persistence.")))
;; Advisory only, and only worth asking for when there is nobody blocking on this child
;; already: a `blocking` run's parent is already waiting and gets nothing extra to poll.
;; Every round's task is written into the command, including a spawn: a child cannot publish
;; against a task it does not know, and a continued child still has its original task in env.
(defn waiting-instruction [waiting-policy task]
  (when (= waiting-policy "non-blocking")
    (str "\nReport concise phase-boundary status with `$HERDR_ORCH_BIN task publish --task " task
         " --status WAITING --summary \"...\"` at most once per ORCH_WAITING_INTERVAL_MIN_MS "
         "(default 60000 ms); never include draft findings or terminal result content.")))
;; Universal result-inbox routing belongs to the wrapper, which knows every child has one;
;; persona-local output sections keep only the role-specific definition of a key finding.
(def ^:private publication-guidance
  (str "Published `SUMMARY` must be a single line. Write multi-line detail to a distinct `.tmp/*-report.md` file, pass the report with `--artifact`, and emit each key finding with `--finding` (aim for at most " core/max-findings "; put the rest in the report, because publication keeps extra findings but flags them as overflow), starting it with its evidence location (`path:line`, or a URL) when it has one; do not hide findings only in `SUMMARY`, and never treat pane text as the result. Never use `HERDR_ORCH_RESULT` as a report file. Use `HERDR_ORCH_RESULT` only through `task publish`. Each `--artifact` value must be a path relative to your working directory (`$HERDR_ORCH_WORK_ROOT`); an absolute path, or one that escapes that root, is refused."))
(defn- checkpoint-guidance [worktree]
  (str "\nFor Git baseline comparisons, resolve the baseline to an immutable commit before the first publication. Retain that commit for baseline exports, diffs and regression controls; do not resolve mutable HEAD after publication. "
       (if worktree
         "Write-enabled worktree WAITING and terminal publications can stage nonignored changes, create a checkpoint commit and move HEAD. Owned modules checkpoint deepest-first before containing gitlinks; CHECKPOINT stays the top-level tip. Published module refs are retained locally. Do not initialise private module stores or change module topology. Use oh worktree remove for recursive teardown, never deinit or force. Branch integration remains parent-owned."
         "Shared-root publication does not automatically stage changes or create checkpoint commits.")))
;; pi-context's `context_compact` can fold history back to `root`, and in a child the first
;; user message is the round's assignment: folding it leaves the scope and the publication
;; contract only in the child's own summary. The kind gate is mechanical because only a `pi`
;; child can load pi-context. Whether this child has it depends on personal and project
;; settings, project trust and package filters that Pi resolves at startup, so the child
;; checks its own tool list. The name carries the round's task UUID because names must be
;; unique across the session tree, which a fork or a continued child shares.
(defn- history-compaction-guidance [kind task]
  (when (= "pi" kind)
    (str "\nIf your tools include `context_compact` (pi-context), first call `context_checkpoint` with the name `round-" task "-start`. "
         "Never compact to `root` or to a target before that checkpoint: this assignment must stay in raw context, not only in a summary.")))
;; A persona-less launch has no role to adopt: it receives the assignment, and any explicit
;; traits as a composed instruction file when one exists.
(defn- assignment-lead [{:keys [persona-path role-absent assignment]}]
  (cond (nil? persona-path) (str "Task: " assignment)
        role-absent (str "Read " persona-path " and follow its instructions. Task: " assignment)
        :else (str "Read " persona-path ", adopt that role. Task: " assignment)))
;; A fork retains useful context without making the caller's unfinished workflow the task.
;; Put this boundary before the assignment so inherited requests cannot define its scope.
(def ^:private fork-guidance
  (str "Fork task boundary\nThis conversation was forked from its caller. "
       "The assignment below is your current task, not a request to resume the caller's workflow. "
       "Earlier requests and tool actions are inherited context, not work to continue unless this assignment explicitly asks for it. "
       "Keep relevant inherited context and constraints that do not conflict with this assignment. "
       "The selected role and delegation policy below still apply; inherited permissions do not grant authority. "
       "Use only the TASK and RESULT below for this launch, not earlier task, result or identity values."
       "\n\nCurrent delegated assignment:\n"))
(defn prompt-text [{:keys [spawns task result waiting-policy prompt-extra retro-skill fork? worktree kind] :as launch}]
  (str (when fork? fork-guidance)
       (assignment-lead launch) "\n\n"
       (delegation-guidance spawns) " Herdr assigned TASK=" task " and RESULT=" result ". "
       "When finished, publish exactly once with `$HERDR_ORCH_BIN task publish --status COMPLETE --summary \"...\"`; do not send result text to the parent PTY. "
       "If you cannot finish — an unrecoverable failure after reasonable retries, or a genuine blocking dependency — publish once with `--status BLOCKED` (dependency) or `--status FAILED` (unrecoverable), summarising work completed vs remaining; never stop silently or publish a second envelope after recovering. "
       publication-guidance
       (checkpoint-guidance worktree)
       (history-compaction-guidance kind task)
       (retro-instruction retro-skill)
       (waiting-instruction waiting-policy task)
       (when prompt-extra (str "\nAdditional constraints: " prompt-extra))))
;; Kind is a deployment property: a persona declares `kind:` once, or the child inherits the
;; harness Herdr measured for the parent. `--kind` is refused rather than ignored, because
;; `option-map` accepts any `--x value` pair and a dropped flag would spawn the wrong harness
;; silently. Raw `oh agent start --kind` is untouched.
(defn kind-policy [opts frontmatter parent-kind]
  (when (one opts :kind)
    (usage-error "--kind is not a spawn-time flag: declare `kind:` in the persona definition"
          {:requested (one opts :kind)}))
  (core/resolve-kind {:frontmatter frontmatter :parent-kind parent-kind}))
(defn retro-flag [opts]
  (let [on (boolean (one opts :retro)) off (boolean (one opts :no-retro))]
    (when (and on off) (usage-error "--retro and --no-retro are mutually exclusive" {}))
    (cond on true off false :else nil)))
(defn retro-skill-path []
  (core/skill-path #(fs/exists? %) (ledger/assignment-root) (home-directory) "retro"))
;; The org-tasks launcher's directory, so a child can run a bare `ot`. Same skill probe order
;; as `retro-skill-path`; nil when no launcher resolves, which leaves PATH unchanged.
(defn ot-launcher-directory []
  (when-let [skill (core/skill-path #(fs/exists? %) (ledger/assignment-root) (home-directory) "org-tasks")]
    (let [launcher (fs/path (fs/parent skill) "scripts" "ot")]
      (when (fs/exists? launcher) (str (fs/parent launcher))))))
(defn child-path []
  (let [path (get-in (call-env/settings) [:paths :path])]
    (when-let [dir (ot-launcher-directory)]
      (if (str/blank? path) dir (str dir ":" path)))))
(defn retro-policy [persona opts frontmatter]
  (let [skill (retro-skill-path)
        resolved (core/resolve-retro {:persona persona :flag (retro-flag opts) :frontmatter frontmatter :retro-skill skill})]
    (assoc resolved :retro-skill (when (:retro resolved) skill))))
;; Wait budget for this round: an explicit `--timeout` on *this* command first, then the
;; budget the spawn resolved and recorded (`--timeout` at spawn, else the persona's
;; `timeout:`), then the shipped default. Recording it is what lets a later `collect --wait`
;; and a `continue --wait` inherit the persona's own budget instead of asking every caller to
;; restate it. `collect --any` has no single entry to read and keeps flag-or-default.
(defn timeout-policy [persona opts frontmatter]
  (core/resolve-timeout {:persona persona :flag (one opts :timeout) :frontmatter frontmatter}))
;; Mirrors `resolve-model`'s tier and same-kind guard, not `timeout-policy`'s shape:
;; `--effort` > effective frontmatter `effort:` > same-kind parent inheritance > default.
;; Runs after `kind-policy` (the resolved kind gates parent inheritance) and before
;; `config`/ledger allocation in both `spawn!` and `preview!`, so a malformed `--effort`
;; or `effort:` fails fast exactly like an invalid `timeout:` or unresolvable `spawns:`.
(defn effort-policy [persona opts frontmatter kind ident]
  (core/resolve-effort {:persona persona :flag (one opts :effort) :frontmatter frontmatter
                        :resolved-kind kind :parent-kind (:parent-kind ident) :parent-effort (:parent-effort ident)}))
(defn- round-timeout [entry opts]
  (or (some->> (one opts :timeout) (core/timeout-value! "--timeout" nil))
      (:timeout entry)
      core/default-timeout-ms))
;; --- model routing ----------------------------------------------------------------------
;; Resolve pools and Pi direct model requests before allocation.
;; Pi uses authenticated registered pairs; native harnesses keep one account context.
(defn- percent [fraction] (format "%.0f%%" (* 100.0 fraction)))
(defn- candidate-summary [{:keys [canonical rank status remaining reserve reason]}]
  (str canonical " (rank " rank "): "
       (if remaining (str (percent remaining) " remaining") "allowance unknown")
       (when (and remaining (not (pos? (- remaining (or reserve 0))))) (str ", at or below reserve " (percent (or reserve 0))))
       (when (and status (not= :ok status)) (str " [" (name status) (when reason (str ": " reason)) "]"))))
(defn- route-record [alias {:keys [chosen account concrete reason candidates]}]
  (cond-> {:alias alias :chosen chosen :reason reason
   :candidates (mapv (fn [c] (cond-> {:model (:model c) :canonical (:canonical c) :provider (:provider c) :rank (:rank c)
                                      :status (name (:status c)) :remaining (:remaining c) :spare-rate (:spare-rate c) :reserve (:reserve c)}
                               (:reason c) (assoc :reason (:reason c))
                               (:account c) (assoc :account (:account c))))
                     candidates)}
    account (assoc :account account :concrete concrete)))
(defn account-loader-file [] (str (fs/path (skill-directory) "scripts/pi/account-loader.ts")))
(defn- authenticated-inventory [config inventory]
  (let [context (quota-credentials/environment)]
    (filterv (fn [{:keys [canonical account]}]
               (let [base (core/provider-prefix canonical)
                     adapter (get-in config [:providers base :quota-provider])]
                 (or (nil? adapter)
                     (= "ready" (:status (quota-credentials/credentials :pi adapter context
                                         (when (quota-credentials/pi-account? account) account))))))) inventory)))
;; Returns a route for pools or requested Pi base models, otherwise nil.
;; Inherited concrete selections, named-account pins and unknown names stay unrouted.
(defn- route-model [config kind model reasoning direct?]
  (when (or (core/pool? config model)
            (and direct? (= kind "pi")
                 (let [provider (core/provider-prefix (core/canonical-model config model))]
                   (and provider (not (core/account-base provider))))))
    (when (= kind "pi")
      (routing/validate! {:schema routing/schema :model model :reasoning reasoning :inventory [] :attempted []}))
    (let [candidates (routing/candidates config kind model)
          ;; The Pi inventory loader refreshes expired OAuth accounts, so it runs before usage
          ;; collection: a refreshed account then has a usable token for fresh evidence.
          inventory (when (= kind "pi")
                      (authenticated-inventory config
                        (:inventory (pi-adapter/run-op! (account-loader-file) "model-inventory" {}))))
          usage (if (seq candidates)
                  (usage-mod/usage-for config {:providers (vec (distinct (map :provider candidates))) :harness (keyword kind)})
                  {:providers []})
          route (if (= kind "pi")
                  (routing/select-route config kind
                    {:schema routing/schema :model model :attempted [] :reasoning reasoning
                     :inventory inventory} usage)
                  (core/route candidates usage))]
      (when (:refused route)
        (fail (str "spawn refused: no candidate of model or pool '" model "' has allowance for kind " kind ": "
                   (if (seq (:candidates route)) (str/join "; " (map candidate-summary (:candidates route))) "no candidate runs on this kind"))
              {:alias model :kind kind :candidates (:candidates (route-record model route))}))
      (route-record model route))))
;; The model a launch runs: the concrete routed account/model, else the requested model.
(defn- model-resolution [config kind model reasoning direct?]
  (let [route (route-model config kind model reasoning direct?)
        effective (or (:concrete route) (:chosen route) model)]
    {:model-route route
     :model-effective effective
     :model-canonical (core/canonical-model config effective)
     :model-args (core/model-args config kind effective)}))
;; The one delegated-child predicate. `oh` injects HERDR_ORCH_PERSONA into every child it
;; launches, with the display token `anonymous` when the launch has no role, so an absent
;; role never makes a delegated process look root-owned. HERDR_ORCH_ANONYMOUS marks that
;; absence; a roster persona that is literally named `anonymous` does not carry it.
(defn own-persona [] (:persona (parent-values)))
(defn own-role-absent? [] (:anonymous? (parent-values)))
(defn own-task [] (:task (parent-values)))
(defn worktree-target-option [opts] (one opts :worktree))
(defn scope-option [opts]
  (when (contains? opts :scope)
    (mapv (fn [value]
            (when (or (empty? value) (fs/absolute? value)
                      (some #{".."} (str/split value #"/")))
              (usage-error "--scope must be a non-empty repository-relative path without .. segments" {:scope value}))
            (let [directory? (str/ends-with? value "/")
                  normalized (str (.normalize (Paths/get value (make-array String 0))))]
              (if directory? (if (empty? normalized) "./" (str normalized "/")) normalized)))
          (all opts :scope))))
(defn- assert-scoped-target! [scope target]
  (when (and scope (not (:worktree target)))
    (usage-error "--scope requires a worktree: a shared tree has no reconciliation and its dirt includes other work" {})))
(defn placement-flag [opts]
  (let [tab? (boolean (one opts :tab)) split? (boolean (one opts :split))]
    (when (and tab? split?) (usage-error "--tab and --split are mutually exclusive" {}))
    (cond tab? "tab" split? "split" :else nil)))
(defn placement-policy [opts]
  (when (one opts :split)
    (usage-error "--split is accepted only for a measurement monitor" {}))
  "tab")
;; Depth and capability gate: below root (own HERDR_ORCH_PERSONA set) a run/start is
;; refused before herdr/preflight!, ledger allocation, and any pane mutation, so a denied
;; spawn creates nothing billable. Blank and unset HERDR_ORCH_SPAWNS both parse to
;; the empty allow-list — the empty-string/unset distinction is never load-bearing.
;; An absent target role is refused before the name-based allow-list is consulted: the
;; allow-list names roster personas, and the display token must not satisfy it.
(defn enforce-spawns! [persona opts]
  (when-let [own (own-persona)]
    (when (nil? persona)
      (fail "spawn refused: a delegated agent may launch only a named roster persona, never a persona-less child"
            {:own-persona own :target nil}))
    (let [flag (one opts :spawns)]
      (when (and flag (not= "none" flag))
        (fail "below-root spawns cannot grant capability: only `--spawns none` is permitted"
              {:own-persona own :target persona :spawns flag})))
    (let [allowed (core/parse-spawns (:spawns (parent-values)))]
      (when-not (some #{persona} allowed)
        (fail "spawn refused: target persona is not in this agent's HERDR_ORCH_SPAWNS allow-list"
              {:own-persona own :target persona :allowed allowed})))))
;; Mirrors retro-policy: resolved once at spawn (flag > frontmatter > default deny),
;; recorded on the entry, and injected into the child. Resolution always runs so an
;; unresolvable frontmatter `spawns:` name fails fast at any depth (roster typos stay
;; loud); below root the validated result is then discarded and the policy forced empty
;; with source "depth" regardless of the child persona's frontmatter: one nesting level
;; absolutely, no depth counter needed.
(defn spawns-policy [persona opts frontmatter]
  (let [directories (persona-directories)
        resolved (core/resolve-spawns {:persona persona :flag (one opts :spawns) :frontmatter frontmatter
                                       :resolve-persona #(core/resolve-persona (fn [path] (fs/exists? path)) directories %)})]
    (if (own-persona)
      {:spawns [] :spawns-source "depth"}
      resolved)))
(def context-modes ["fresh" "fork" "measurement"])
;; A measurement subject receives only its configured treatment and the literal assignment, so
;; every option that would add launcher, role, retro or spawn context is refused rather than
;; silently ignored.
(def measurement-refused-options [[:trait "--trait"] [:prompt-extra "--prompt-extra"] [:retro "--retro"]
                                  [:no-retro "--no-retro"] [:spawns "--spawns"]])
(defn context-policy
  "Validates `--context` against the positional persona and the measurement option matrix.
  Runs before every allocation."
  [persona opts]
  (let [mode (or (one opts :context) "fresh")]
    (when-not (some #{mode} context-modes)
      (usage-error "--context must be fresh, fork or measurement" {:context mode}))
    (if (= "measurement" mode)
      (do (when persona
            (usage-error "--context measurement does not take a persona" {:context mode :persona persona}))
          (doseq [[k flag] measurement-refused-options :when (contains? opts k)]
            (usage-error (str "--context measurement refuses " flag) {:context mode :option flag}))
          (when-not (one opts :measurement-config)
            (usage-error "--context measurement requires --measurement-config PATH" {:context mode})))
      (when (contains? opts :measurement-config)
        (usage-error "--measurement-config is accepted only with --context measurement" {:context mode})))
    {:context mode}))
;; A fork without an overlay reapplies the caller's launch-time role snapshot. An unnamed root
;; or a persona-less caller has none to apply, and a named delegated caller without a recorded
;; snapshot is refused with the remedy rather than silently given a different role. Authority is
;; unchanged: the inherited persona is the effective target and meets the same allow-list.
(defn- inherited-role [context persona]
  (when (and (= "fork" context) (nil? persona) (own-persona) (not (own-role-absent?)))
    (let [task (own-task)
          snapshot (when task (try (:role-snapshot (ledger/read! task)) (catch Exception _ nil)))]
      (or (when (and (:persona snapshot) (string? (:text snapshot))) snapshot)
          (fail "fork refused: the caller has no recorded role snapshot to inherit; name a persona to fork with an explicit role"
                {:own-persona (own-persona) :task task})))))
(defn- inherited-composition [snapshot]
  {:persona-path nil :frontmatter (core/parse-frontmatter (:text snapshot)) :persona-text (:text snapshot)
   :composed-content (:text snapshot) :traits [] :trait-sources []})
;; The caller's own persistent Pi session is the fork source. Anything else (another harness,
;; a session Herdr reports by id rather than path, a path that is not a readable file) fails
;; before allocation instead of becoming a fresh session.
(defn- fork-source! [ident kind]
  (when-not (= "pi" kind)
    (fail "--context fork needs a pi child: the resolved kind is not pi" {:kind kind}))
  (let [source (:parent-session ident)]
    (when-not (and (= "pi" (:parent-kind ident)) (= "path" (:parent-session-kind ident)) (string? source) (fs/regular-file? source))
      (fail "--context fork needs the caller's own persistent pi session: it is unreadable, ephemeral or not a pi session"
            {:parent-kind (:parent-kind ident) :session-kind (:parent-session-kind ident) :session source}))
    source))
;; The single launch resolver shared by `preview!` and `spawn!`: every stable configuration
;; input (role composition, kind, model, effort, config, placement, retro, spawns, timeout)
;; resolves here, once per invocation, before parent-session allocation or any pane/ledger
;; mutation. A nil `persona` with no inherited role is a persona-less launch: an empty effective
;; frontmatter and only the explicit traits.
(defn- resolve-launch [persona opts]
  (let [{:keys [context]} (context-policy persona opts)
        inherited (inherited-role context persona)
        effective (or persona (:persona inherited))
        path (when persona (roster persona))
        composition (if inherited
                      (inherited-composition inherited)
                      (trait-interpolation persona path (some-> path str slurp) (all opts :trait)))
        frontmatter (:frontmatter composition)
        ident (parent-identity)
        kind (kind-policy opts frontmatter (:parent-kind ident))
        fork-source (when (= "fork" context) (fork-source! ident kind))
        model (core/resolve-model {:requested (one opts :model) :resolved-kind kind :frontmatter frontmatter :parent-kind (:parent-kind ident) :parent-model (:parent-model ident)})
        effort (effort-policy effective opts frontmatter kind ident)
        config (config)
        resolution (model-resolution config kind model (:effort effort)
                     (or (one opts :model) (:model frontmatter)))]
    {:context context :path path :composition composition :frontmatter frontmatter
     :inherited inherited :fork-source fork-source :overlay-persona persona
     :role-absent (nil? effective) :label-persona (or effective core/anonymous-persona)
     :ident ident :kind kind :model model :effort effort :config config
     :model-route (:model-route resolution) :model-effective (:model-effective resolution)
     :model-canonical (:model-canonical resolution) :model-args (:model-args resolution)
     :placement (placement-policy opts)
     :retro (retro-policy effective opts frontmatter)
     :spawns (spawns-policy effective opts frontmatter)
     :timeout (timeout-policy effective opts frontmatter)
     :requested-target (worktree-target-option opts)}))
;; The measurement counterpart of `resolve-launch`, shared by preview and launch: the closed
;; configuration (frozen file texts), kind, model, effort and wait budget resolve here, before
;; any allocation. A measurement has no role, so the frontmatter is empty and kind comes from
;; the caller's harness; only a pi subject has a measurement adapter. Visibility is explicit only:
;; `--tab`/`--split` request a monitor; without either, a measurement opens no pane.
(defn- resolve-measurement [opts]
  (let [resolved (measurement/read-config (one opts :measurement-config))
        ident (parent-identity)
        kind (kind-policy opts {} (:parent-kind ident))
        _ (when-not (= "pi" kind)
            (fail "--context measurement needs a pi subject: the resolved kind is not pi" {:kind kind}))
        model (core/resolve-model {:requested (one opts :model) :resolved-kind kind :frontmatter {} :parent-kind (:parent-kind ident) :parent-model (:parent-model ident)})
        effort (effort-policy nil opts {} kind ident)
        config (config)
        resolution (model-resolution config kind model (:effort effort) (one opts :model))]
    {:resolved resolved :treatment (measurement/compile-treatment resolved)
     :ident ident :kind kind :model model :effort effort :config config
     :model-route (:model-route resolution) :model-effective (:model-effective resolution)
     :model-canonical (:model-canonical resolution)
     :model-args (:model-args resolution) :effort-args (core/effort-args config kind (:effort effort))
     :monitor (placement-flag opts)
     :timeout (timeout-policy nil opts {})
     :requested-target (worktree-target-option opts)}))
(defn- measurement-inputs [resolved treatment]
  {:config-path (:config-path resolved) :treatment-sha256 (core/sha256 treatment)
   :system-prompt (when-let [s (:system-prompt resolved)] {:path (:path s) :sha256 (core/sha256 (:text s))})
   :skills (mapv (fn [s] {:path (:path s) :sha256 (core/sha256 (:text s))}) (:skills resolved))
   :tools (:tools resolved) :extensions (:extensions resolved)
   :hard-timeout-ms (:hard-timeout-ms resolved) :expected-outputs (:expected-outputs resolved)})
;; `:preview` is the exact treatment the subject's system prompt carries; the assignment is the
;; only user message and travels as literal text, so it is reported beside it.
(defn- measurement-preview! [opts]
  (herdr/require-tui!)
  (herdr/preflight!)
  (let [{:keys [resolved treatment kind model effort model-canonical model-route model-args effort-args monitor timeout]} (resolve-measurement opts)]
    (cond-> {:preview treatment :assignment (task-text opts)
     :context "measurement" :execution "headless" :persona nil :role-absent true
     :measurement (measurement-inputs resolved treatment)
     :kind kind :model model :model-canonical model-canonical :model-args model-args
     :effort (:effort effort) :effort-source (:effort-source effort) :effort-args effort-args
     :monitor (or monitor "none")
     :timeout (:timeout timeout) :timeout-source (:timeout-source timeout)}
      model-route (assoc :model-route model-route))))
(defn- interactive-preview! [persona opts waiting-policy]
  (herdr/preflight!)
  (let [{:keys [context path composition role-absent label-persona inherited fork-source kind model effort config placement retro spawns timeout requested-target model-canonical model-route model-args]} (resolve-launch persona opts)
        prompt-persona-path (if (:composed-content composition) "<composed-persona-path>" (some-> path str))]
    (cond->
     {:preview (prompt-text {:spawns (:spawns spawns) :persona-path prompt-persona-path :role-absent role-absent :fork? (= "fork" context) :kind kind :task "<assigned-task>" :result "<assigned-result>" :waiting-policy waiting-policy :assignment (task-text opts) :prompt-extra (one opts :prompt-extra) :retro-skill (:retro-skill retro) :worktree requested-target})
      ;; :model is the resolved (pre-alias) ID; :model-canonical is that ID after the
      ;; single-hop `:aliases` translation; :model-args is the effective translated
      ;; native spelling (e.g. `["--model" "opus"]`) from the merged roster config.
      ;; :persona-text is the exact effective persona text -- base-plus-derived body and
      ;; any appended metadata fragments, substituted -- the same text a spawn would
      ;; materialize, so a preview can be inspected without a pane or a ledger entry.
      ;; A persona-less launch reports :persona nil and :role-absent true; its
      ;; :persona-text holds only the composed explicit traits.
      :context context :execution "interactive"
      :persona persona :persona-text (:persona-text composition)
      :traits (:traits composition) :trait-sources (:trait-sources composition)
      :kind kind :model model :model-canonical model-canonical :model-args model-args :placement placement :retro (:retro retro) :retro-source (:retro-source retro)
      :spawns (:spawns spawns) :spawns-source (:spawns-source spawns)
      :timeout (:timeout timeout) :timeout-source (:timeout-source timeout)
      :effort (:effort effort) :effort-source (:effort-source effort) :effort-args (core/effort-args config kind (:effort effort))}
      path (assoc :persona-path (str path))
      role-absent (assoc :role-absent true)
      ;; The boundary entry is invocation-sensitive, so preview reports the source and the
      ;; rule; the selected entry exists only on the launch's start envelope and ledger entry.
      fork-source (assoc :fork {:source-session fork-source :boundary-rule core/fork-boundary-rule
                                :role-source (cond inherited "snapshot" persona "overlay" :else "none")}
                         :effective-persona (when-not role-absent label-persona))
      (:base-persona composition) (assoc :base-persona (:base-persona composition))
      model-route (assoc :model-route model-route))))
(defn preview! [persona opts waiting-policy]
  (if (= "measurement" (:context (context-policy persona opts)))
    (measurement-preview! opts)
    (interactive-preview! persona opts waiting-policy)))
;; A stream's item records are append-only by item identity. Pre-stream ledger entries retain
;; their historical stable head only, so expose that head as item 1 while readers migrate; no
;; ledger rewrite is needed just to read an old round.
(defn captured-items [entry]
  (if (contains? entry :items)
    (vec (:items entry))
    (cond-> []
      (:captured-at entry)
      (conj (select-keys (assoc entry :item 1) [:item :result :captured-at :status :envelope :artifacts :artifact-links :findings-overflow :process-overflow :invalid-reason :invalid-data])))))

;; This is the single stream predicate used by later capture and lifecycle operations: published
;; items come from immutable files, captured items from the ledger, and only a validated terminal
;; item seals the round. An invalid record carries no envelope and therefore can never seal it.
;;
;; Sealing is a property of the *published* stream, never of capture (closeout finding: a seal
;; computed from captured items alone let a child publish WAITING past its own terminal item
;; before the parent collected, so the ledger head read WAITING on a completed round). The seal
;; depends only on the immutable envelope and its ledger identity; artifact existence is mutable
;; and belongs solely to capture-time validation. An unreadable item is indeterminate rather than
;; unsealed, so publication refuses instead of reopening a round on an IO failure.
(defn- read-envelope! [{:keys [item result]}]
  (let [limit max-envelope-bytes
        bytes (try
                (with-open [input (io/input-stream result)]
                  (let [output (ByteArrayOutputStream.)
                        buffer (byte-array 8192)]
                    (loop [read-total 0]
                      (let [remaining (inc (- limit read-total))
                            read (.read input buffer 0 (int (min (alength buffer) remaining)))]
                        (cond
                          (= -1 read) (.toByteArray output)
                          (< limit (+ read-total read))
                          (fail "result envelope exceeds byte limit" {:item item :result result :limit limit})
                          :else (do (.write output buffer 0 read)
                                    (recur (+ read-total read))))))))
                (catch Exception e
                  (fail "result item cannot be read" {:item item :result result}))) ]
    (String. ^bytes bytes StandardCharsets/UTF_8)))
(defn- validated-item [entry item]
  ;; An unreadable item is distinct from an immutable malformed envelope: capture records the
  ;; former as invalid, while publish refuses it rather than treating it as an unsealed stream.
  (try
    (let [text (read-envelope! item)]
      (try {:parsed (core/validate-envelope entry text)}
           (catch Exception e {:error e})))
    (catch Exception e {:read-error e})))
(defn- bounded-result-items [result]
  (let [items (ledger/result-items result)
        limit (max-stream-items)]
    (when (< limit (count items))
      (fail "result stream exceeds item limit" {:result result :limit limit :count (count items)}))
    items))
(defn- stream-state* [entry]
  (let [published (bounded-result-items (:result entry))
        captured (captured-items entry)
        consumed (into #{} (map :item) captured)
        validations (into {} (for [item published :when (not (contains? consumed (:item item)))]
                               [(:item item) (validated-item entry item)]))]
    {:published published
     :captured captured
     :validations validations
     :read-errors (->> validations
                       (keep (fn [[item validation]]
                               (when-let [error (:read-error validation)]
                                 {:item item :error error})))
                       vec)
     :sealed? (boolean (or (some #(and (map? (:envelope %))
                                       (core/terminal-status? (get-in % [:envelope :status])))
                                 captured)
                           (some #(some-> (get-in validations [(:item %) :parsed :status])
                                          core/terminal-status?)
                                 published)))}))
(defn stream-state [entry]
  (select-keys (stream-state* entry) [:published :captured :sealed?]))

;; Capture means the parent has consumed at least one immutable item and every item currently
;; on disk has a capture record. The non-empty capture requirement preserves the old refusal
;; for a round that has published nothing, while legacy captured entries remain readable even
;; if their scratch RESULT has since disappeared.
(defn stream-captured? [{:keys [published captured]}]
  (let [consumed (into #{} (map :item) captured)]
    (and (seq captured)
         (every? #(contains? consumed (:item %)) published))))

(defn- unconsumed-stream-items [{:keys [published captured]}]
  (let [consumed (into #{} (map :item) captured)]
    (filterv #(not (contains? consumed (:item %))) published)))
(defn unconsumed-items [entry]
  (unconsumed-stream-items (stream-state entry)))

;; Keep status/envelope as the stable latest-capture head while preserving an item-level audit
;; record beside it. Re-capturing an existing item replaces only that item's record; a newer
;; capture remains the head, mirroring `record-session!`'s stable-key/history approach without
;; making existing readers discover a new key.
(defn record-item-capture [entry item capture]
  (let [record (cond-> (merge capture item)
                 (:compacted-at entry) (update :envelope #(some-> % (dissoc :text))))
        records (conj (vec (remove #(= (:item item) (:item %)) (captured-items entry))) record)
        head (last records)
        stable-keys [:status :captured-at :envelope :artifacts :artifact-links :findings-overflow :process-overflow :invalid-reason :invalid-data]]
    (-> (apply dissoc entry stable-keys)
        (assoc :items records)
        (merge (select-keys head stable-keys)))))

(defn record-item-capture! [task item capture]
  (ledger/update! task record-item-capture item capture))

;; A published item is immutable, so a result that fails validation cannot become valid.
;; Recording it as non-final `invalid` consumes that item without sealing the stream: the
;; child can publish a corrected successor and the next collect will capture that item.
;; The push outcome lives beside the immutable item, written by whichever process decided
;; it, so `collect` can report it and an audit can read it after the child has gone.
(defn push-outcome-path [item-path] (str item-path ".push.json"))
(defn- write-push-outcome! [item-path outcome]
  (try (let [target (push-outcome-path item-path) temp (str target "." (UUID/randomUUID) ".tmp")]
         (spit temp (json/generate-string outcome))
         (fs/move temp target {:replace-existing true :atomic-move true}))
       (catch Exception _ nil)))
(defn read-push-outcome [item-path]
  (let [path (push-outcome-path item-path)]
    (when (fs/exists? path) (try (json/parse-string (slurp path) true) (catch Exception _ {:push "unreadable"})))))
(defn capture!
  ([entry] (capture! entry (stream-state* entry)))
  ([entry state]
   (when-let [item (first (unconsumed-stream-items state))]
     (let [result (:result item)
           captured (fn [parsed] (assoc parsed :item (:item item) :item-result result
                                        :push (read-push-outcome result)
                                        :terminal? (core/terminal-status? (:status parsed))))]
       (try
         (let [validation (get-in state [:validations (:item item)])
               parsed (if-let [validation-error (or (:error validation) (:read-error validation))]
                        (throw validation-error)
                        (:parsed validation))
               artifacts (:artifacts parsed)
               ;; The ledger's own `:work-root`, never the envelope's: `validate-envelope`
               ;; has already proved the two agree, and the ledger copy is the one the
               ;; parent wrote. A round with no `:work-root` cannot resolve an artifact and
               ;; records `invalid` -- stale pre-WORK-ROOT state is not a supported input.
               work-root (:work-root entry)]
          (doseq [artifact artifacts]
            (let [path (core/artifact-absolute-path work-root artifact)]
              (when-not (fs/exists? path)
                (fail "result artifact does not exist" {:artifact artifact :path path}))
              ;; Publication containment is lexical, so a symlink inside the work root can
              ;; still point outside it. The file exists here, so containment is re-checked
              ;; against the resolved path before the link is rendered as evidence.
              (core/artifact-real-path! work-root path)))
          ;; Rendered only after every artifact passed the existence check above, so a
          ;; collected link is evidence in a way a publish-time advisory link is not. The
          ;; parent surfaces these to the user once the child pane is gone. `cond->`, not
          ;; an empty vector: absent is not the same claim as validated-empty.
          (let [links (when (seq artifacts) (mapv #(core/artifact-link work-root %) artifacts))]
            ;; An over-length PROCESS section is degraded, not fatal: record the fact on the
            ;; entry and keep the envelope's own status. A compacted entry keeps its raw text
            ;; retired, while this capture still returns the freshly parsed item text.
            (record-item-capture! (:task entry) item
                                  (cond-> {:status (:status parsed) :captured-at (now)
                                           :envelope parsed :artifacts artifacts}
                                    links (assoc :artifact-links links)
                                    (:findings-overflow parsed) (assoc :findings-overflow true)
                                    (:process-overflow parsed) (assoc :process-overflow true)))
            (captured (cond-> parsed links (assoc :artifact-links links)))))
        (catch Exception e
          ;; The stable head follows this invalid item, so stale artifact links or an
          ;; envelope from an earlier item never masquerade as this item's validation.
          (record-item-capture! (:task entry) item
                                {:status "invalid" :captured-at (now)
                                 :invalid-reason (.getMessage e) :invalid-data (ex-data e)})
           {:status "invalid" :task (:task entry) :pane-id (:pane-id entry) :item (:item item)
            :item-result result :terminal? false :reason (.getMessage e) :detail (ex-data e)
            :pane-retained true}))))))
;; The child's transcript reference is only reachable while Herdr still knows the agent,
;; so it is recorded opportunistically at every point the CLI already holds an
;; `AgentInfo`. The whole `agent_session` map is stored because its `value` is
;; discriminated by `kind` (a path or an opaque id). Every hook is best-effort: it never
;; fails a spawn or demotes a captured result.
;;
;; First-write-wins used to mean every later hook merely deferred to whichever observation
;; got here first, so a session recorded before a crash-and-resume stayed on the entry
;; forever even once every subsequent hook -- each wait tick, then a
;; capture-time backfill -- was observing the *new* session the resumed process actually
;; ran under (measured on this record's own phase-2 round: entry `21f8fbb1` still named the
;; session that crashed). Last-write-wins would trade one wrong reference for another in
;; the other direction, discarding whichever session held real work. So this compares
;; instead of merely backfilling: an unset `:child-session` is still simply set (unchanged
;; from before), an observation matching the current one is a no-op, and a genuinely
;; different observation replaces `:child-session` while the superseded value moves onto
;; `:child-session-history` -- appended only if not already present, so a session that is
;; observed again after another has intervened is not duplicated. Nothing is ever discarded,
;; and every existing reader (`compact`, the live smoke, contract.md) keeps resolving the
;; *newest* observation through the same stable `:child-session` key it always has; only a
;; reader that has actually seen a mismatch need consult the history.
;;
;; The no-op case is checked *before* `ledger/update!`, not merely inside the function it
;; runs: `ledger/update!` (`ledger.clj:43`) writes its `f`'s return value unconditionally,
;; even when that value is the entry unchanged, so an equal-observation branch living only
;; inside `f` still performed an atomic rewrite on every call -- on every wait tick, for a
;; settled child polled repeatedly. The pre-check here is what makes "no ledger write at
;; all" (contract.md section 'Ledger and completion') true, and it also removes the no-op case from
;; the documented read-modify-write lost-update race entirely rather than merely returning
;; the same value from inside it; the genuinely different-observation branch still runs the
;; race, unchanged. The `cond` retained inside `f` is the safety net for the race window
;; between this read and `update!`'s own: a session that arrived there in between changes
;; nothing about correctness, only which write count wins.
(defn record-session! [task session]
  (when (and task (map? session) (seq session))
    (try
      (when-not (= session (:child-session (ledger/read! task)))
        (ledger/update! task
                       (fn [entry]
                         (let [current (:child-session entry)]
                           (cond
                             (nil? current) (assoc entry :child-session session)
                             (= current session) entry
                             :else (-> entry
                                      (update :child-session-history
                                              (fn [history] (vec (distinct (conj (vec history) current)))))
                                      (assoc :child-session session)))))))
      (catch Exception _ nil))))
;; --- headless execution state --------------------------------------------------------
;; A measurement has no agent pane, so Herdr agent presence says nothing about it, and a
;; missing or replaced monitor pane is never evidence either way. Its liveness is the
;; supervisor identity the launcher recorded (PID plus start time) and the live members of the
;; supervisor's session, which own the subject tree (see `measurement/session-members`).
(defn headless? [entry] (= "headless" (core/entry-execution entry)))
;; The supervisor launches no subject until it observes its own identity on the ledger entry,
;; and gives up after this window, counted from its own start (herdr-orch.supervisor). Only the
;; launcher writes that identity, so before it is recorded the launcher's own recorded process
;; identity decides: while the launcher lives it still owns the launch, however long checkout
;; creation or preparation takes. Once it stops, refresh the entry before ruling out an
;; acknowledgement it wrote after the caller's snapshot. Only an entry
;; that recorded no launcher (written before `:launcher` existed) still infers that from this
;; window and `:created-at`.
(def acknowledgement-window-ms 30000)
(defn measurement-evidence-dir [task] (str (fs/path (ledger/assignment-root) ".tmp" "herdr-orch" "measurements" task)))
(defn- evidence-json [entry file]
  (when-let [dir (get-in entry [:measurement :evidence-dir])]
    (let [path (fs/path dir file)]
      (when (fs/exists? path) (try (json/parse-string (slurp (str path)) true) (catch Exception _ ::malformed))))))
(defn- older-than? [timestamp ms]
  (try (< ms (- (System/currentTimeMillis) (.toEpochMilli (java.time.Instant/parse timestamp)))) (catch Exception _ false)))
(defn execution-state
  "Headless liveness from recorded process identity, never from a pane: `running` while the
  supervisor or any member of its session lives, `finished` once stopped with terminal
  execution evidence, `supervisor-lost` once stopped without it. Refreshes a pre-acknowledgement
  snapshot after its launcher stops; a refresh error propagates, never proves stopped."
  [entry]
  (let [;; Use one observation: a launcher seen live can acknowledge before the next probe.
        launcher-live? (when (and (:launcher entry) (nil? (:supervisor entry)))
                         (measurement/identity-alive? (:launcher entry)))
        ;; The launcher can acknowledge and exit after the caller reads its entry, before the
        ;; supervisor writes supervisor.json. Launcher death alone cannot disprove that ack.
        entry (if (and (:launcher entry) (nil? (:supervisor entry)) (not launcher-live?))
                (ledger/read! (:task entry))
                entry)
        supervisor (:supervisor entry)
        terminal? (map? (evidence-json entry "execution.json"))]
    (if-not supervisor
      (let [self-recorded (evidence-json entry "supervisor.json")
            supervisor-live? (boolean (and (map? self-recorded) (measurement/identity-alive? self-recorded)))
            live? (cond supervisor-live? true
                        (= "failed" (:status entry)) false
                        (:launcher entry) launcher-live?
                        (map? self-recorded) false
                        :else (not (older-than? (:created-at entry) acknowledgement-window-ms)))]
        {:state (if live? "launching" "not-started") :live? live? :supervisor-live? supervisor-live?
         :session-members 0 :terminal-evidence terminal?})
      (let [members (measurement/session-members (:sid supervisor))
            live? (boolean (seq members))]
        {:state (cond live? "running" terminal? "finished" :else "supervisor-lost")
         :live? live? :supervisor-live? (measurement/identity-alive? supervisor)
         :session-members (count members) :terminal-evidence terminal?}))))
(defn caller-owns? [entry]
  (boolean (when-let [recorded (:parent-session entry)]
             (= recorded (try (:parent-session (parent-identity)) (catch Exception _ nil))))))
;; Capture closes nothing. A pane persists until the parent explicitly closes or continues
;; it (`close-task!`, `continue!`), because the retain-or-close decision is only makeable
;; *after* reading the published result -- and because an auto-close was unreliable by
;; construction: its wait, probe, and close errors were all swallowed and could never alter
;; a result field, so a parent had to enforce closure anyway. The settle wait moved with it,
;; so no capture pays for one; the budget knob (`ORCH_SETTLE_CLOSE_MS`) is now spent only by
;; the verbs an operator invokes on purpose.
;;
;; What remains is bookkeeping: the ledger is repo-wide, so a capture from a session that
;; does not own the entry still reports that fact (an unresolvable caller identity is
;; non-owning), and an owned capture backfills the child's transcript reference while Herdr
;; still knows the agent. The probe is made unconditionally, one `agent get` per owned
;; capture -- a bare `collect` of an already-published result is otherwise the one path that
;; never re-observes the child at all, so a crash-and-resume between spawn and this capture
;; left `:child-session` naming the dead session forever (task ecb85350's actual defect: the
;; `collect --wait` coverage that shipped for it only ever exercised the wait-loop hook,
;; whose `agent wait` outcome happens to carry the newer session first). `record-session!`
;; is itself the no-op guard for the common case -- an observation matching what is already
;; recorded costs a call but no ledger write.
(defn finish-capture! [entry parsed owned?]
  (cond
    (not owned?) (assoc parsed :pane-retained true :ownership "foreign-parent-session")
    ;; A headless round has no agent whose transcript Herdr could report.
    (headless? entry) parsed
    :else
    (do (record-session! (:task entry) (:agent_session (try (herdr/status! (herdr/selected!) {:scope :agent :target (:child entry)}) (catch Exception _ nil))))
        parsed)))
;; A headless waiter polls the result stream and the execution's own liveness, never Herdr: it
;; keeps waiting while the execution lives and stops early only once the execution is proved
;; stopped with nothing left to capture. A timeout stops only the wait, never the execution.
(defn- wait-headless! [entry timeout owned?]
  (let [deadline (+ (System/currentTimeMillis) timeout)
        pending (fn [reason state] {:status "pending" :terminal? false :reason reason :execution-state state
                                    :task (:task entry) :pane-id nil})]
    (loop []
      (if-let [parsed (capture! entry)]
        (finish-capture! entry parsed owned?)
        (let [state (execution-state entry)
              remaining (- deadline (System/currentTimeMillis))]
          (cond
            ;; One more capture after the stop observation: a supervisor that published and
            ;; exited between the two reads is a result, not a lost run.
            (not (:live? state)) (if-let [parsed (capture! entry)]
                                   (finish-capture! entry parsed owned?)
                                   (pending "execution-stopped" state))
            (<= remaining 0) (pending "timeout" state)
            :else (do (Thread/sleep (min (poll-interval-ms) remaining)) (recur))))))))
(defn- wait-interactive! [entry timeout owned?]
  (let [deadline (+ (System/currentTimeMillis) timeout)]
    (loop []
      (if-let [parsed (capture! entry)] (finish-capture! entry parsed owned?)
          (let [remaining (- deadline (System/currentTimeMillis))]
            ;; A wait timeout is not a result: the child may still be working and publish
            ;; minutes later. Carry its live status so the caller can tell "still working"
            ;; from "gone" without a second manual `status` call -- the step whose omission
            ;; produced respawns that discarded finished work.
            (if (<= remaining 0) {:status "pending" :terminal? false :reason "timeout"
                                  :child-status (or (:agent_status
                                                     (try (herdr/status! (herdr/selected!) {:scope :agent :target (:child entry)})
                                                          (catch Exception _ nil)))
                                                    "unknown")
                                  :task (:task entry) :pane-id (:pane-id entry)}
                (let [outcome (herdr/wait-runtime! (herdr/selected!) (:child entry) remaining [])
                      ;; The wait outcome already carries the AgentInfo: no extra Herdr call.
                      _ (record-session! (:task entry) (get-in outcome [:value :result :agent :agent_session]))
                      current (capture! entry)]
                  (if current (finish-capture! entry current owned?)
                      (if (and (:ok outcome) (= "blocked" (get-in outcome [:value :result :agent :agent_status])))
                        {:status "blocked" :terminal? false :task (:task entry)
                         :pane-id (:pane-id entry)}
                        (let [remaining* (- deadline (System/currentTimeMillis))]
                          (when (pos? remaining*) (Thread/sleep (min (poll-interval-ms) remaining*)))
                          (recur)))))))))))
(defn wait-and-capture! [entry timeout owned?]
  (if (headless? entry)
    (wait-headless! entry timeout owned?)
    (wait-interactive! entry timeout owned?)))
(declare cleanup-failed-checkout!)
;; The ledger write comes first, so an interrupted cleanup still leaves a terminal entry that
;; `oh worktree list|remove` can finish by hand. The pane closes before the checkout is
;; inspected, which ends any agent that could still write into it.
(defn safe-cleanup! [entry phase]
  (ledger/update! (:task entry) assoc :status "failed" :failed-at (now) :failure-phase (name phase))
  (when (and (:pane-id entry) (#{"split" "rename" "start"} (name phase))) (try (herdr/close-runtime! (herdr/selected!) (:pane-id entry)) (catch Exception _)))
  (cleanup-failed-checkout! entry phase))
;; --- worktree checkout creation ------------------------------------------------------
;; "In flight" means genuinely unfinished, not merely unclosed: a round whose newest item
;; is a validated terminal result (COMPLETE/BLOCKED/FAILED) is done even if its pane was
;; never explicitly closed ("capture closes nothing" -- see `stream-state`), and the
;; publish-side discharge guard's own `outstanding-children` deliberately still counts that
;; case as outstanding *for closing purposes*. Reusing it here would match almost every
;; completed prior spawn of the same session as "in flight", which is not what a worker
;; concurrent with active work means. `newest-rounds` (defined below) keeps this to each
;; child lineage's current round, exactly as the discharge guard does. Must be called
;; before the new entry is written, or the new entry itself (unsealed, no `:closed-at`)
;; would immediately satisfy its own check.
(declare newest-rounds worktree-referenced-by-live-round?)
(defn- worktree-in-flight? [parent-session]
  (boolean (and parent-session
                (some #(and (= parent-session (:parent-session %))
                            (nil? (:closed-at %))
                            (not (:sealed? (stream-state %))))
                      (newest-rounds (ledger/entries))))))
(defn source-cwd [] (call-env/cwd))

(defn- with-file-lock [path f]
  (fs/create-dirs (fs/parent path))
  (with-open [channel (FileChannel/open
                       (Paths/get (str path) (make-array String 0))
                       (into-array StandardOpenOption
                                   [StandardOpenOption/CREATE StandardOpenOption/WRITE]))]
    ;; Closing the channel releases its lock; Babashka exposes FileChannel.close but not
    ;; FileLock.close. The kernel also releases it if the process exits unexpectedly, so no
    ;; stale-lock recovery is needed and no lock file is ever deleted.
    (.lock channel)
    (f)))

(defn- with-assignment-reservation-lock [f]
  (with-file-lock (fs/path (ledger/assignment-root) ".tmp" "herdr-orch" "reservation.lock") f))

;; --- per-child exclusion (task b96cb5da) ---------------------------------------------
;; `publish` creates its item file with `Files.createLink`, entirely outside `ledger/update!`,
;; so a check-then-act sequence in a lifecycle verb cannot see it. Without exclusion `close`
;; could record `:closed-at` (and take the pane) after `publish` passed `assert-publishable!`
;; but before it linked its item, and `continue` could write a successor round over the same
;; window. Closure is irreversible, so a re-check after the fact is too late.
;;
;; The lock is keyed by *child*, not by round: a publish against an old round and a
;; `continue` writing that round's successor are exactly the pair that must contend, and they
;; name different tasks. It lives under the ledger directory tree so an `ORCH_ASSIGNMENT_ROOT`
;; override relocates the contention set with the ledger it protects.
;;
;; Lock order, where two locks are held: child lock outside, assignment reservation lock
;; inside (`reserve-continuation!` is the only such site). No path takes them in the opposite
;; order, so the pair cannot deadlock. No path takes the same lock twice in one process, which
;; would throw `OverlappingFileLockException`.
(defn child-lock-path [child]
  (fs/path (ledger/directory) "locks" (str (ledger/safe-id child) ".lock")))
(defn- with-child-lock [child f]
  (when (str/blank? (str child))
    (fail "child lock requires a child name" {:child child}))
  (with-file-lock (child-lock-path child) f))

;; Every worktree git call targets the *source* cwd, never `ledger/assignment-root`: the
;; actual repository is wherever `oh` was launched from, and an `ORCH_ASSIGNMENT_ROOT`
;; override relocates only the ledger/RESULT/checkout *destination*, never which repository
;; HEAD, `status --porcelain`, and `worktree add` read from (task f49a63f5's constraint).
;; Listing must not let Git refresh the index as a side effect of status queries.
(def ^:dynamic *read-only-git?* false)
(defn- git! [dir & argv]
  (let [{:keys [exit out err]} @(call-env/process (into ["git"] argv)
                                               (cond-> {:dir dir :out :string :err :string}
                                                 *read-only-git?* (assoc :extra-env {"GIT_OPTIONAL_LOCKS" "0"})))]
    (if (zero? exit) (str/trim out)
        (fail (str "git " (str/join " " argv) " failed") {:dir dir :argv (vec argv) :exit exit :stderr (str/trim err)}))))
(defn head-sha [dir] (git! dir "rev-parse" "HEAD"))
;; One line per changed path, exactly as `git status --porcelain` emits it (status code
;; plus path); recorded verbatim on the ledger entry and surfaced in spawn output.
(defn dirty-paths [dir] (vec (remove str/blank? (str/split-lines (git! dir "status" "--porcelain")))))
;; Ignored paths are deliberately distinct from dirty paths: the parent can rescue dirty
;; work before removal, while ignored build or scratch data is reported but never blocks it.
(defn ignored-paths [dir]
  (->> (str/split-lines (git! dir "status" "--porcelain" "--ignored=matching"))
       (filter #(str/starts-with? % "!! "))
       vec))
;; Destination resolves under the assignment root, alongside every other per-task path
;; (`ledger/composed-persona-path`, `ledger/fresh-result`), never under the source cwd.
(defn managed-worktree-root [] (fs/path (ledger/assignment-root) ".tmp" "herdr-orch" "worktrees"))
(defn worktree-checkout-path [task] (str (fs/path (managed-worktree-root) task)))
(declare assert-managed-worktree-path!)
(def ^:private worktree-lock-reason "Managed by oh; use oh worktree remove")
(defn create-worktree! [dir path branch base]
  (assert-managed-worktree-path! nil path)
  (fs/create-dirs (fs/parent (fs/path path)))
  (git! dir "worktree" "add" "--lock" "--reason" worktree-lock-reason "-b" branch path base))

(defn- canonical-checkout! [label path]
  (when-not (and path (fs/directory? path))
    (fail (str label " is not an existing directory") {:path path}))
  (str (fs/real-path path)))

(defn- git-path! [dir & argv]
  (let [raw (apply git! dir argv)
        path (fs/path raw)]
    (str (fs/real-path (if (fs/absolute? path) path (fs/path dir path))))))

(defn- checkout-branch! [dir]
  (git! dir "symbolic-ref" "--quiet" "--short" "HEAD"))

(defn- assert-checkout-root! [path]
  (let [top (git-path! path "rev-parse" "--show-toplevel")]
    (when-not (= path top)
      (fail "worktree target must name the checkout root" {:path path :top-level top}))))

(defn- assert-same-repository! [source target]
  (let [source-common (git-path! source "rev-parse" "--git-common-dir")
        target-common (git-path! target "rev-parse" "--git-common-dir")]
    (when-not (= source-common target-common)
      (fail "worktree target belongs to a different git repository"
            {:source source :target target :source-common-dir source-common
             :target-common-dir target-common}))
    source-common))

(defn- existing-worktree-target! [source requested]
  (let [target (canonical-checkout! "worktree target" requested)
        source-root (git-path! source "rev-parse" "--show-toplevel")]
    (if (= source-root target)
      ;; An explicit source-root target means that root is the requested pane cwd. An
      ;; omitted target never enters this function and preserves the caller's original cwd.
      {:kind :shared :path target}
      (do
        (assert-checkout-root! target)
        (let [repository (assert-same-repository! source-root target)]
          {:kind :existing :path target
           :worktree {:path target :branch (checkout-branch! target)
                      :base (head-sha target) :repository repository}})))))

(defn- resolve-worktree-target! [task* requested in-flight? read-only?]
  (let [source (source-cwd)
        decision (core/resolve-worktree {:target requested :source source
                                         :in-flight? in-flight? :read-only? read-only?})]
    (case (:kind decision)
      :shared decision
      :existing (let [target (existing-worktree-target! source (:path decision))]
                  ;; A canonical path equal to the source is the explicit shared override;
                  ;; only non-shared reuse competes for one index and checkout. Reuse the
                  ;; teardown predicate unchanged so terminal, closed, and superseded rounds
                  ;; remain non-live under exactly one definition.
                  (when (and (= :existing (:kind target))
                             (worktree-referenced-by-live-round?
                              (get-in target [:worktree :path]) (ledger/entries)))
                    (fail "worktree target refused: a live round still references the checkout"
                          {:path (get-in target [:worktree :path])}))
                  (when (and (= :existing (:kind target)) read-only?)
                    (let [path (get-in target [:worktree :path])
                          dirty (dirty-paths path)]
                      (when (seq dirty)
                        (fail "worktree target refused: read-only child cannot use a dirty checkout"
                              {:path path :dirty dirty}))))
                  target)
      :new (let [task @task*
                 base (head-sha source)
                 path (worktree-checkout-path task)]
             {:kind :new :path path
              :worktree {:path path :branch (core/worktree-branch task) :base base
                         :repository (git-path! source "rev-parse" "--git-common-dir")}}))))
;; --- reconciliation object (task 47005e8f) -----------------------------------------
;; One identical shape rides on `collect`, `collect --any`, and `status`, because all
;; three already read the ledger entry a worktree round carries: no new tool call is ever
;; needed on the parent's side. Reported against the *recorded* `:base`, never the
;; parent's live HEAD -- the parent's own HEAD moving after spawn must change nothing here
;; (task f49a63f5/47005e8f's decision). Every git call below targets the *checkout*, not
;; the parent's source cwd, and is skipped entirely when the checkout directory is gone: a
;; missing directory (an operator removed it, or cleared `.tmp/`) is reported as `missing`
;; data, never an error the verb throws.
(defn- committed-paths [dir base tip owned?]
  (vec (remove str/blank?
               (str/split-lines (apply git! dir (concat ["diff" "--name-status"]
                                                        (when owned? ["--ignore-submodules=none"])
                                                        [base tip]))))))

(defn- git-nul [dir & argv]
  (let [{:keys [exit out err]} @(call-env/process (into ["git"] argv)
                                               (cond-> {:dir dir :out :string :err :string}
                                                 *read-only-git?* (assoc :extra-env {"GIT_OPTIONAL_LOCKS" "0"})))]
    (when-not (zero? exit)
      (fail "git path query failed" {:dir dir :argv argv :exit exit :stderr err}))
    (if (empty? out) [] (str/split out #"\u0000"))))

(declare resolve-worktree-path shell-quote assert-module-layout!)
;; Module identity is separate from the four-field top-level checkout witness.
(defn- git-option [dir & args]
  (let [{:keys [exit out err]} @(call-env/process (into ["git"] args) {:dir dir :out :string :err :string
                                                                     :extra-env {"GIT_OPTIONAL_LOCKS" "0"}})]
    (case (int exit) 0 (str/trim out) 1 nil
          (fail "git query failed" {:dir dir :argv args :exit exit :stderr err}))))

(defn- recorded-gitlinks [dir revision]
  (->> (git-nul dir "ls-tree" "-r" "-z" revision)
       (keep (fn [record]
               (when-let [[_ sha path] (re-matches #"160000 commit ([0-9a-f]+)\t([\s\S]+)" record)]
                 {:relative path :base sha}))) vec))

(defn- safe-module-path! [parent relative]
  (let [parts (str/split relative #"/")
        path (fs/path parent relative)]
    (when (or (str/blank? relative) (fs/absolute? relative)
              (some #{"" "." ".." ".git"} parts)
              (not= (fs/normalize (fs/absolutize path)) (resolve-worktree-path path)))
      (fail "unsafe module path" {:parent parent :relative relative}))
    (str path)))

(defn- module-definitions [dir revision]
  (let [links (recorded-gitlinks dir revision)
        definitions (when (seq links)
                      (git-nul dir "config" "--blob" (str revision ":.gitmodules") "--null"
                               "--get-regexp" "^submodule\\..*\\.path$"))
        names (into {} (map (fn [record]
                             (let [[key path] (str/split record #"\n" 2)]
                               [path (subs key 10 (- (count key) 5))])) definitions))]
    (mapv (fn [link]
            (let [name (get names (:relative link))]
              (when-not name (fail "gitlink has no recorded module definition" link))
              (assoc link :name name))) links)))

(defn- absolute-local-url [dir url]
  (if (or (fs/absolute? url) (str/includes? url ":")) url
      (str (fs/normalize (fs/absolutize (fs/path dir url))))))

(defn- parent-remote-url [dir]
  (let [branch (git-option dir "symbolic-ref" "--quiet" "--short" "HEAD")
        remote (or (when branch (git-option dir "config" "--get" (str "branch." branch ".remote"))) "origin")]
    (if (= "." remote) dir
        (absolute-local-url dir (or (git-option dir "config" "--get" (str "remote." remote ".url")) dir)))))

(defn- relative-module-url [parent url]
  (if-not (or (str/starts-with? url "./") (str/starts-with? url "../")) url
    ;; Git treats the parent remote as a directory, including scp-style remotes.
    (loop [base (str/replace parent #"/+$" "") tail url]
      (cond
        (str/starts-with? tail "./") (recur base (subs tail 2))
        (str/starts-with? tail "../")
        (let [slash (str/last-index-of base "/") colon (str/last-index-of base ":")]
          (when-not (or slash colon) (fail "cannot resolve relative module URL" {:parent parent :url url}))
          ;; Git's scp-style traversal uses "." after crossing the host boundary.
          (recur (if (str/ends-with? base ":") ".:" (subs base 0 (or slash (inc colon)))) (subs tail 3)))
        :else (str base (when-not (str/ends-with? base ":") "/") tail)))))

(defn- save-module! [task module]
  (ledger/update! task update :modules
                  (fn [modules]
                    (if (some #(= (:path module) (:path %)) modules)
                      (mapv #(if (= (:path module) (:path %)) module %) modules)
                      (conj (vec modules) module))))
  module)

(defn- repository-has-commit? [repository sha]
  (let [{:keys [exit]} @(call-env/process ["git" "cat-file" "-e" (str sha "^{commit}")]
                                        {:dir repository :out :string :err :string})]
    (zero? exit)))

(defn- fetch-module! [repository url sha]
  (let [ssh (or (call-env/getenv "GIT_SSH_COMMAND")
                (some-> (call-env/getenv "GIT_SSH") shell-quote)
                (git-option repository "config" "--get" "core.sshCommand") "ssh")
        {:keys [exit err]} @(call-env/process ["git" "fetch" "--no-recurse-submodules" "--" url sha]
                                            {:dir repository :out :string :err :string
                                             :extra-env {"GIT_TERMINAL_PROMPT" "0" "GCM_INTERACTIVE" "never"
                                                         "GIT_PROTOCOL_FROM_USER" "0" "GIT_SSH_COMMAND" (str ssh " -o BatchMode=yes")
                                                         "GIT_ASKPASS" "false" "SSH_ASKPASS" "false" "SSH_ASKPASS_REQUIRE" "never"}})]
    (when-not (and (zero? exit) (repository-has-commit? repository sha))
      (fail "module content could not be obtained before launch" {:repository repository :url url :base sha :exit exit :stderr err}))))

(defn- prepare-managed-modules! [task source]
  (when (seq (recorded-gitlinks source (get-in (ledger/read! task) [:worktree :base])))
    (ledger/update! task assoc :modules [] :module-owner task)
  (let [entry (ledger/read! task)
        lineage (:task entry)]
    (letfn [(prepare [source-dir parent repository revision remote-url]
              (doseq [{:keys [relative base name]} (module-definitions parent revision)]
                (let [path (safe-module-path! parent relative)
                      source-path (safe-module-path! source-dir relative)
                      store (safe-module-path! (str (fs/path repository "modules")) name)
                      source-checkout? (fs/exists? (fs/path source-dir ".git"))
                      source-store (when source-checkout?
                                     (let [raw (fs/path (git! source-dir "rev-parse" "--git-path" "modules"))
                                           root (resolve-worktree-path (if (fs/absolute? raw) raw (fs/path source-dir raw)))]
                                       (safe-module-path! (str root) name)))
                      source-common (when (fs/exists? (fs/path source-path ".git"))
                                      (let [root (git-path! source-path "rev-parse" "--show-toplevel")]
                                        (when-not (= root source-path) (fail "source module is not a checkout root" {:path source-path}))
                                        (git-path! source-path "rev-parse" "--git-common-dir")))
                      shared (or source-common (when (and source-store (fs/exists? source-store)) source-store)
                                 (str (resolve-worktree-path store)))
                      configured (git-option (if source-checkout? source-dir repository)
                                             "config" "--get" (str "submodule." name ".url"))
                      recorded (git-option parent "config" "--blob" (str revision ":.gitmodules") "--get" (str "submodule." name ".url"))
                      url (absolute-local-url source-dir
                                              (or configured (relative-module-url remote-url
                                                                                  (or recorded (fail "module URL is missing" {:path path})))))
                      branch (str "orch/" lineage "/module-" (ledger/stable-id path))
                      module {:path path :parent parent :relative relative :name name :base base
                              :repository shared :branch branch :url url :state "preparing"}]
                  (save-module! task module)
                  (with-file-lock (fs/path shared "herdr-orch.lock")
                    (fn []
                      (when-not (fs/exists? (fs/path shared "HEAD"))
                        (when-not (= #{"herdr-orch.lock"} (set (map fs/file-name (fs/list-dir shared))))
                          (fail "module repository creation refused: unknown partial store" module))
                        (git! shared "init" "--bare")
                        ;; Source initialisation must be able to attach core.worktree here.
                        (git! shared "config" "core.bare" "false")
                        (git! shared "config" "remote.origin.url" url))
                      (when-not (= shared (git-path! shared "rev-parse" "--git-common-dir"))
                        (fail "module repository identity mismatch" module))
                      (when-not (repository-has-commit? shared base) (fetch-module! shared url base))
                      (git! shared "worktree" "add" "--lock" "--reason" worktree-lock-reason "-b" branch path base)))
                  (save-module! task (assoc module :state "ready"))
                  (prepare source-path path shared base
                           (parent-remote-url (if source-common source-path shared))))))]
      (prepare (git-path! source "rev-parse" "--show-toplevel")
               (get-in entry [:worktree :path]) (get-in entry [:worktree :repository])
               (get-in entry [:worktree :base]) (parent-remote-url source))
      (doseq [module (assert-module-layout! (ledger/read! task) false)]
        (when-not (= (:base module) (:tip module))
          (fail "module preparation refused: checkout moved before launch" module)))))))

(defn- module-ignore-options [modules]
  (mapcat #(vector "-c" (str "submodule." % ".ignore=none")) (distinct (map :name modules))))

(defn- undeclared-paths [dir base tip scope modules]
  (let [committed (apply git-nul dir (concat ["diff" "--no-renames" "--name-only" "-z"]
                                             (when (some? modules) ["--ignore-submodules=none"])
                                             [base tip]))
        status (apply git-nul dir (concat (module-ignore-options modules)
                                          ["status" "--porcelain" "-z" "--untracked-files=all"]
                                          (when (some? modules) ["--ignore-submodules=none"])))
        dirty (loop [records status paths []]
                (if-let [record (first records)]
                  (let [rename? (or (#{\R \C} (nth record 0)) (#{\R \C} (nth record 1)))]
                    (recur (drop (if rename? 2 1) records)
                           (cond-> (conj paths (subs record 3)) rename? (conj (second records)))))
                  paths))]
    (->> (concat committed dirty)
         (remove (fn [path] (some #(cond (= % "./") true
                                            (str/ends-with? % "/") (str/starts-with? path %)
                                            :else (= path %)) scope)))
         distinct sort vec)))

(defn- bounded-diagnostic [e]
  (let [message (or (ex-message e) (str e))]
    (subs message 0 (min 500 (count message)))))

;; The scope report is advisory: its own failure must not discard the validated checkout's
;; core change sets, so it is caught here rather than by reconciliation's outer handler.
(defn- scope-report [checkout base tip scope modules]
  (try
    {:scope scope :undeclared (undeclared-paths checkout base tip scope modules)}
    (catch Exception e
      {:scope scope :undeclared nil :scope-diagnostic (bounded-diagnostic e)})))

(defn- inspect-reconciliation-worktree! [path repository]
  (let [checkout (canonical-checkout! "recorded worktree checkout" path)]
    (when-not (= checkout path)
      (fail "recorded worktree checkout identity does not match its canonical path"
            {:recorded path :canonical checkout}))
    (assert-checkout-root! checkout)
    (when repository
      (let [actual (git-path! checkout "rev-parse" "--git-common-dir")]
        (when-not (= repository actual)
          (fail "recorded worktree belongs to a different git repository"
                {:path checkout :recorded-repository repository
                 :actual-repository actual}))))
    checkout))

(declare module-reconciliation assert-module-layout! module-dirty-paths owned-modules)
(defn- checkout-reconciliation [entry]
  (when-let [{:keys [path branch base repository]} (:worktree entry)]
    (if-not (fs/exists? path)
      (cond-> {:base base :branch branch :tip nil :checkout-state "missing"
               :committed nil :dirty nil :ignored nil}
        (contains? entry :scope) (assoc :scope (:scope entry) :undeclared nil))
      (try
        (let [checkout (inspect-reconciliation-worktree! path repository)
              tip (head-sha checkout)]
          ;; Committed and dirty sets stay distinct -- their union is "changed files", but
          ;; the parent's action differs per set (merge the branch vs rescue/re-prompt a
          ;; child whose work is uncommitted) -- so they are never collapsed into one list.
          (cond-> {:base base :branch branch :tip tip :checkout-state "present"
                   :committed (committed-paths checkout base tip (contains? entry :modules))
                   :dirty (if (contains? entry :modules) (module-dirty-paths entry checkout) (dirty-paths checkout))
                   :ignored (ignored-paths checkout)}
            (contains? entry :scope) (merge (scope-report checkout base tip (:scope entry)
                                                        (when (contains? entry :modules) (owned-modules entry))))))
        (catch Exception e
          (cond-> {:base base :branch branch :tip nil :checkout-state "invalid"
                   :committed nil :dirty nil :ignored nil
                   :diagnostic (bounded-diagnostic e)}
            (contains? entry :scope) (assoc :scope (:scope entry) :undeclared nil)))))))
(declare ancestor-of-parent-head?)
(defn- branch-tip
  "Return the commit of local `branch` in `dir`, or nil when the branch does not exist."
  [dir branch]
  (let [{:keys [exit out err]} @(call-env/process ["git" "rev-parse" "--verify" "--quiet" (str "refs/heads/" branch "^{commit}")]
                                                 (cond-> {:dir dir :out :string :err :string}
                                                   *read-only-git?* (assoc :extra-env {"GIT_OPTIONAL_LOCKS" "0"})))]
    (case (int exit)
      0 (str/trim out)
      1 nil
      (fail "git rev-parse failed" {:dir dir :branch branch :exit exit :stderr (str/trim err)}))))
;; `--no-relative` overrides `diff.relative`, which would hide changes outside a caller's
;; subdirectory and let unintegrated work read as `empty`.
(defn- changed-path-set [dir from to]
  (set (git-nul dir "diff" "-z" "--name-only" "--no-relative" "--no-renames" "--ignore-submodules=none" from to)))
;; Judged from the branch ref against the caller's HEAD, so it holds for a missing checkout
;; and for every integration strategy: ancestry covers fast-forward and merge, and equal
;; content at each path the branch changed covers squash and cherry-pick. After a squash, a
;; later edit to one of those paths reads as `absent`, so a doubtful branch is kept.
(defn branch-integration
  "Return `{:integration v}` for `branch` against the HEAD of `dir`; v is one of
  empty, ancestor, content, absent, branch-missing or unknown (with a diagnostic).
  `:integration-tip` names the evaluated branch commit when the branch exists."
  [dir branch base]
  (try
    (if-let [tip (branch-tip dir branch)]
      (let [changed (changed-path-set dir base tip)]
        {:integration-tip tip
         :integration (cond (empty? changed) "empty"
                            (ancestor-of-parent-head? dir tip) "ancestor"
                            (not-any? (changed-path-set dir tip (head-sha dir)) changed) "content"
                            :else "absent")})
      {:integration "branch-missing"})
    (catch Exception e
      {:integration "unknown" :integration-diagnostic (bounded-diagnostic e)})))
(defn reconciliation [entry]
  (binding [*read-only-git?* true]
    (cond-> (checkout-reconciliation entry)
      (:worktree entry)
      (merge (select-keys (branch-integration (source-cwd) (get-in entry [:worktree :branch])
                                              (get-in entry [:worktree :base]))
                          [:integration :integration-diagnostic]))
      (contains? entry :modules)
      (assoc :modules (module-reconciliation entry)
             :module-diagnostic (try (assert-module-layout! entry true) nil
                                     (catch Exception e (bounded-diagnostic e)))))))
;; Attached only when the entry actually carries worktree identity: a shared-tree round
;; has nothing to reconcile, so its response carries no `:reconciliation` key at all,
;; exactly as it carries no `:worktree` field on the ledger entry itself.
(defn- with-reconciliation [entry value]
  (cond-> value (:worktree entry) (assoc :reconciliation (reconciliation entry))))
;; The ledger keeps the provenance a later reader needs: the source session, the boundary the
;; adapter actually selected for this launch, the fork file and the role it applied.
(defn- fork-provenance [created]
  {:source-session (get-in created [:source :path]) :source-session-id (get-in created [:source :sessionId])
   :source-sha256 (get-in created [:source :sha256]) :source-leaf (get-in created [:source :leafId])
   :boundary-entry (get-in created [:boundary :entryId]) :batch-entry (get-in created [:boundary :batchEntryId])
   :boundary-rule (get-in created [:boundary :rule]) :session-file (:sessionFile created) :session-id (:sessionId created)
   :marker-entry (get-in created [:marker :entryId]) :target-cwd (:targetCwd created)
   :role-source (get-in created [:role :source]) :runtime (:runtime created)})
;; Removes only the session this launch created; a source or foreign file is never touched, and
;; a failure here must not mask the launch error it follows.
(defn- discard-fork! [created]
  (when created
    (try (pi-adapter/run-op! (fork-adapter-file) "fork-discard"
                             {:sessionFile (:sessionFile created) :sessionId (:sessionId created) :source (select-keys (:source created) [:path])})
         (catch Exception _ nil))))
;; Display only: the root's tab reads `orch-<n>` beside its children's tabs, which carry
;; their labels. A failure is recorded on the round and never fails the spawn.
(defn- name-root-tab-for! [task]
  (ledger/update! task merge
                  (try {:root-tab (herdr/name-root-tab! (herdr/selected!))}
                       (catch Exception e {:root-tab-error (or (ex-message e) (str e))}))))

(defn- spawn-interactive! [persona opts waiting-policy]
  (herdr/preflight!)
  (let [;; Composition (extends, traits:, --trait) and its failure policy run in the
        ;; shared resolver before parent identity, config loading, task allocation, and
        ;; every pane/ledger mutation. `frontmatter` is the effective (post-extends-merge)
        ;; one. Config is loaded and schema-validated there too, before
        ;; `ledger/fresh-result`'s `fs/create-dirs`: malformed config must fail fast,
        ;; never after allocation has begun, as must an invalid `--effort`/`timeout:`.
        {:keys [context composition role-absent label-persona inherited fork-source ident kind model effort config placement retro spawns timeout requested-target
                model-effective model-canonical model-route model-args]} (resolve-launch persona opts)
        fork? (= "fork" context)
        _ (when fork? (pi-adapter/run-op! (fork-adapter-file) "fork-capability" {}))
        fork-created (atom nil)
        persona-name label-persona
        ;; `%read-only` is the one reliable write-policy signal already carried by
        ;; packaged read-only personas. It affects only implicit target creation and,
        ;; for a non-shared entry, publication's mechanical dirt refusal.
        read-only? (contains? (set (:traits composition)) "read-only")
        ;; Potentially blocking input and external inspection happen before reservation.
        ;; The lock protects only target decision and bounded local entry construction.
        assignment (task-text opts)
        scope (scope-option opts)
        caller-persona (own-persona)
        parent-label (:label (herdr/status! (herdr/selected!) {:scope :terminal :target (:parent-pane ident)}))
        bin (launcher-bin)
        ;; The OS file lock serialises target decision and ledger reservation across
        ;; processes sharing this assignment root. It is released by the kernel on a
        ;; crash and before checkout creation or pane mutation begins.
        reservation
        (with-assignment-reservation-lock
          (fn []
            ;; The delayed UUID lets an explicit existing target complete canonicalisation,
            ;; repository, dirt, and live-reference validation before task allocation.
            (let [task* (delay (ledger/fresh-task))
                  target (resolve-worktree-target!
                          task* requested-target
                          (and (nil? requested-target)
                               (worktree-in-flight? (:parent-session ident)))
                          read-only?)
                  _ (assert-scoped-target! scope target)
                  task @task*
                  composition (materialize-persona! composition task persona-name)
                  persona-path (:persona-path composition)
                  result (ledger/fresh-result task)
                  index (ledger/allocate-index! (:parent-session ident) persona-name)
                  ;; Nested labels compose for any spawning persona, gated on the spawner's
                  ;; own injected HERDR_ORCH_PERSONA (display metadata only -- depth is
                  ;; enforced by enforce-spawns!, never by label parsing).
                  label (core/child-label {:parent-label (when caller-persona parent-label)
                                           :parent-persona caller-persona :persona persona-name
                                           :index index :model model})
                  name (child-name persona-name task)
                  ;; For existing/new targets this identity is complete before the first
                  ;; ledger write. Checkout and pane mutation happen only after unlock.
                  worktree (:worktree target)
                  ;; The pane cwd is the child's work root, recorded before the pane
                  ;; exists so publication and capture resolve every relative artifact
                  ;; against the same publisher-owned value (task ed6d67bf).
                  entry (cond-> {:task task :result result :work-root (:path target)
                                 :child name :pane-id nil
                                 :label label :index index :persona persona-name :persona-path persona-path
                                 :context context :execution "interactive"
                                 :kind kind :model model
                                 ;; The same translation `preview!` reports, recorded so the
                                 ;; parent sees the native args the child received without a
                                 ;; separate `--print-prompt` turn. `start!` below reads them back.
                                 :model-canonical model-canonical
                                 :model-args model-args
                                 :effort-args (core/effort-args config kind (:effort effort))
                                 :parent-session (:parent-session ident)
                                 :parent-pane (:parent-pane ident)
                                 :waiting-policy waiting-policy
                                 :retro (:retro retro) :retro-source (:retro-source retro)
                                 :spawns (:spawns spawns) :spawns-source (:spawns-source spawns)
                                 :timeout (:timeout timeout) :timeout-source (:timeout-source timeout)
                                 :effort (:effort effort) :effort-source (:effort-source effort)
                                 :placement placement :status "allocating" :created-at (now)}
                          model-route (assoc :model-route model-route)
                          worktree (assoc :worktree worktree)
                          scope (assoc :scope scope)
                          (and worktree read-only?) (assoc :read-only true)
                          ;; Launch provenance: the base persona (when `extends:`
                          ;; resolved one) and the effective trait sources, so preview
                          ;; and the ledger agree and `continue` can carry them forward.
                          (:base-persona composition) (assoc :base-persona (:base-persona composition))
                          (seq (:traits composition)) (assoc :traits (:traits composition) :trait-sources (:trait-sources composition))
                          ;; `:persona` above is only the display/index token for a
                          ;; persona-less launch; `:role-absent` records that no role
                          ;; exists, and a named launch snapshots its effective role text
                          ;; so a later fork inherits the content this child ran with,
                          ;; not whatever the definition says by then.
                          role-absent (assoc :role-absent true)
                          (not role-absent) (assoc :role-snapshot (core/role-snapshot persona-name (:persona-text composition))))]
              ;; Persist before releasing the reservation and before the first checkout
              ;; or pane mutation, so every partial failure remains recoverable.
              (ledger/write! entry)
              {:target target :entry entry :worktree worktree :assignment assignment
               :bin bin :name name :persona-path persona-path})))
        {:keys [target entry worktree assignment bin name persona-path]} reservation
        task (:task entry)
        result (:result entry)
        label (:label entry)]
    (try
      ;; A newly managed checkout is created (and, on failure, labelled and left
      ;; recoverable) before any pane mutation. Existing and shared targets are already
      ;; present and never run `git worktree add`.
      (when (= :new (:kind target))
        (try (create-worktree! (source-cwd) (:path worktree) (:branch worktree) (:base worktree))
             (prepare-managed-modules! task (source-cwd))
             (catch Exception e (safe-cleanup! (ledger/read! task) :worktree) (throw e))))
      ;; No waiting policy is injected: it lives on the ledger entry alone (see
      ;; `publish!`), so a child continued into another round can never publish under
      ;; its spawn-time policy. Nothing lifecycle-related reaches the child's env.
      ;; The fork file is created once the selected checkout exists, because its session
      ;; header, not the pane cwd, fixes the child's runtime working directory. Its
      ;; selected boundary is recorded on the entry before any pane exists.
      (when fork?
        (reset! fork-created
                (pi-adapter/run-op! (fork-adapter-file) "fork-create"
                                    (cond-> {:sourceSession fork-source :targetCwd (:work-root entry)}
                                      persona (assoc :overlay {:persona persona :text (:persona-text composition)})
                                      inherited (assoc :callerRole {:named true :snapshot (select-keys inherited [:persona :text :sha256])}))))
        (ledger/update! task assoc :fork (fork-provenance @fork-created)))
      (let [child-cwd (:work-root entry)
            env (cond-> {"HERDR_ORCH_CHILD" name "HERDR_ORCH_TASK" task
                         "HERDR_ORCH_RESULT" result "HERDR_ORCH_BIN" bin
                         ;; The same immutable value the entry records, so a child can
                         ;; resolve its own artifact paths without asking the parent.
                         "HERDR_ORCH_WORK_ROOT" (:work-root entry)
                         "HERDR_ORCH_PERSONA" persona-name
                         "HERDR_ORCH_SPAWNS" (str/join " " (:spawns spawns))
                         ;; Unlike HERDR_ORCH_MODEL, always present: `resolve-effort`
                         ;; always resolves to a level (default "medium"), so this
                         ;; child's own spawns can always inherit it (`parent-effort`).
                         "HERDR_ORCH_EFFORT" (:effort effort)
                         ;; Protocol routing state is uniform. Target selection changes
                         ;; only cwd and never the child's environment shape.
                         "ORCH_ASSIGNMENT_ROOT" (ledger/assignment-root)}
                  ;; This child's own model, so its grandchildren inherit from it exactly
                  ;; as it inherited from here (`parent-model`). Absent when unresolved,
                  ;; leaving a grandchild on the harness default rather than a stale value.
                  ;; The routed canonical ID, never the alias: a same-kind grandchild
                  ;; inherits a concrete model and does not route again.
                  (child-path) (assoc "PATH" (child-path))
                  model (assoc "HERDR_ORCH_MODEL" model-effective)
                  ;; The launch pool bounds a Pi child's quota recovery, which may then move
                  ;; down that pool's ranks. Without it, recovery keeps the model.
                  (and (= kind "pi") (core/pool? config (:alias model-route)))
                  (assoc "HERDR_ORCH_MODEL_POOL" (:alias model-route))
                  role-absent (assoc "HERDR_ORCH_ANONYMOUS" "1"))
            ;; Tab placement skips caller-rect!/direction entirely: a tab needs neither.
            pane-placement (herdr/place! (herdr/selected!) {:mode (keyword placement) :cwd child-cwd :label label :env env :focus false})
            persisted (ledger/update! task assoc :pane-id (:pane_id pane-placement) :tab-id (:tab-id pane-placement) :status "split")
            ;; Best-effort, exactly like `record-session!`: never fails a spawn. This is
            ;; the identity witness `close` falls back to when a resume has released the
            ;; child's agent name (task ca6fecef) -- the pane's shell is the *parent* of
            ;; whatever agent occupies it, so it survives that agent dying and a fresh
            ;; one starting in the same pane, unlike the name Herdr releases on exit.
            ;; Recorded now, on the bare freshly-split shell, rather than after `start!`:
            ;; the value is identical either way (it is the shell, never the foreground
            ;; process), so there is no reason to wait.
            _ (try (when-let [target (:pane-id persisted)]
                     (when-let [pid (:shell_pid (herdr/status! (herdr/selected!) {:scope :process :target target}))]
                       (ledger/update! task assoc :shell-pid pid)))
                   (catch Exception _ nil))]
        (try
          (let [renamed (when-let [target (:pane-id persisted)]
                          (herdr/place! (herdr/selected!) {:target target :label label}))]
            (when (and (:pane-id persisted) (not= label (:label renamed)))
              (fail "Herdr did not apply child pane label" {:expected label :actual (:label renamed)}))
            (ledger/update! task assoc :status "renamed")
            (let [native (concat (when (and (= kind "pi")
                                            (quota-credentials/pi-account? (core/provider-prefix model-effective)))
                                   ["-e" (account-loader-file)])
                                 (:model-args entry)
                                 (:effort-args entry)
                                 (core/harness-extra-args config kind)
                                 (when persona-path (core/persona-args kind persona-path))
                                 (when fork? ["--session" (:sessionFile @fork-created)]))]
              (let [prompt (prompt-text {:spawns (:spawns spawns) :persona-path persona-path :role-absent role-absent :fork? fork? :kind kind :task task :result result :waiting-policy waiting-policy :assignment assignment :prompt-extra (one opts :prompt-extra) :retro-skill (:retro-skill retro) :worktree worktree})
                    launched (herdr/launch! (herdr/selected!) {:name name :kind kind :pane (:pane-id persisted)
                                                             :native-args native :prompt prompt :placement pane-placement})]
                (when-let [target (:pane_id launched)]
                  (ledger/update! task (fn [current]
                                         (cond-> (assoc current :pane-id target)
                                           (contains? launched :tab-id) (assoc :tab-id (:tab-id launched))))))
                (when-let [pid (:shell_pid launched)]
                  (ledger/update! task assoc :shell-pid pid))
                (when-some [tab-naming (not-empty (select-keys launched [:tab-name :tab-name-error :keep-error]))]
                  (ledger/update! task merge tab-naming))
                (record-session! task (:agent_session launched))
                (ledger/update! task assoc :status "started" :started-at (now))
                (when-not (:prompt-delivered? launched)
                  (herdr/prompt-runtime! (herdr/selected!) name prompt {}))
                (when-not caller-persona (name-root-tab-for! task))
                ;; The prompted entry is the spawn's result.
                (ledger/update! task assoc :status "prompted" :prompted-at (now)))))
          (catch Exception e
            (safe-cleanup! (ledger/read! task) :start)
            (throw e))))
      (catch Exception e
        (let [current (ledger/read! task)]
          (when (not= "failed" (:status current)) (safe-cleanup! current :split)))
        (discard-fork! @fork-created)
        ;; Routine listings hide the failed round, so the error names it and its checkout
        ;; outcome: the caller can retry at once or inspect what was retained.
        (let [cleanup (:checkout-cleanup (ledger/read! task))]
          (throw (ex-info (or (ex-message e) (str e))
                          (cond-> (merge {:task task} (ex-data e))
                            cleanup (assoc :checkout-cleanup cleanup))
                          e)))))))
;; --- headless measurement launch -----------------------------------------------------
;; The supervisor runs the same bb runtime and classpath as this process, so it loads exactly
;; the namespaces this launch validated with.
(defn- supervisor-command [& args]
  (let [bb (or (.orElse (.command (.info (java.lang.ProcessHandle/current))) nil) "bb")
        cp (or (classpath/get-classpath) (fail "the measurement supervisor needs this process's classpath" {}))]
    (into [bb "-cp" cp "-m" "herdr-orch.supervisor"] args)))
(defn- shell-quote [s] (str "'" (str/replace (str s) "'" "'\\''") "'"))
;; Detached before `start` acknowledges: a new session (setsid), stdin closed, stdout/stderr in
;; evidence files, and no Herdr routing in its environment, so neither the invoking tool call,
;; its process group nor the root's pane identity reaches it. Detachment is verified from
;; /proc (session and group led by the supervisor itself) rather than assumed from the command.
(defn- start-supervisor! [run-file evidence-dir]
  (let [env (-> (into {} (remove (fn [[k _]] (or (str/starts-with? k "HERDR_") (str/starts-with? k "ORCH_")))) (call-env/env-map))
                (assoc "ORCH_ASSIGNMENT_ROOT" (ledger/assignment-root)))
        proc (call-env/process (into ["setsid"] (supervisor-command "supervise" run-file))
                              {:env env :dir evidence-dir :in (io/file "/dev/null")
                               :out (io/file (str (fs/path evidence-dir "supervisor.out")))
                               :err (io/file (str (fs/path evidence-dir "supervisor.err")))})
        pid (.pid ^Process (:proc proc))
        stderr (str (fs/path evidence-dir "supervisor.err"))
        own-sid (:sid (measurement/process-identity (.pid (java.lang.ProcessHandle/current))))
        deadline (+ (System/currentTimeMillis) 10000)]
    (loop []
      (let [identity (measurement/process-identity pid)]
        (cond
          (and identity (measurement/identity-alive? identity) (= pid (:sid identity) (:pgid identity)) (not= own-sid (:sid identity)))
          identity
          (or (not (measurement/identity-alive? identity)) (< deadline (System/currentTimeMillis)))
          (do (process/destroy-tree proc)
              (fail (str "the measurement supervisor did not start in its own session; see " stderr)
                    {:pid pid :identity identity :stderr stderr}))
          :else (do (Thread/sleep 20) (recur)))))))
;; Visibility only: a failure here is recorded, never a launch failure, and the monitor holds
;; no handle on the supervisor or the subject. The pane identity (including its shell) is
;; recorded before the monitor runs, so `close` can tell this pane from a later occupant.
(defn- attach-monitor! [entry placement]
  (let [task (:task entry)
        label (str (:label entry) "-monitor")]
    (try
      (let [pane (if (= "tab" placement)
                   (herdr/raw :tab-create! {:cwd (:work-root entry) :label label :env {} :focus false})
                   (herdr/raw :split! {:direction (core/direction (herdr/raw :caller-rect!)) :cwd (:work-root entry) :env {}}))
            pane-id (:pane_id pane)
            shell-pid (try (:shell_pid (herdr/status! (herdr/selected!) {:scope :process :target pane-id})) (catch Exception _ nil))]
        (ledger/update! task assoc :monitor {:pane-id pane-id :tab-id (:tab-id pane) :shell-pid shell-pid :placement placement})
        (try (herdr/place! (herdr/selected!) {:target pane-id :label label}) (catch Exception _ nil))
        (herdr/raw :pane-run! pane-id (str/join " " (map shell-quote (supervisor-command "monitor" (get-in entry [:measurement :evidence-dir])))))
        (ledger/read! task))
      (catch Exception e
        (ledger/update! task assoc :monitor-error (.getMessage e))))))
(defn- adapter-directory [] (str (fs/path (skill-directory) "scripts" "pi")))
;; The launcher writes only over the status it wrote last, so a round that a lifecycle verb
;; retired or closed while the launcher was delayed is never resurrected by its later writes.
(defn- advance-launch! [task from & kvs]
  (ledger/update! task (fn [current]
                         (when-not (and (= from (:status current)) (nil? (:closed-at current)))
                           (throw (ex-info "measurement launch stopped: the round was retired or closed during launch"
                                           {:task task :status (:status current) :closed-at (:closed-at current)
                                            :launch-retired true})))
                         (apply assoc current kvs))))
(defn- spawn-measurement! [opts waiting-policy]
  (herdr/require-tui!)
  (herdr/preflight!)
  (let [{:keys [resolved treatment ident kind model effort model-canonical model-route model-args effort-args monitor timeout requested-target]} (resolve-measurement opts)
        _ (when-let [refusal (measurement/detach-refusal (measurement/platform))]
            (fail refusal {:platform (measurement/platform)}))
        assignment (task-text opts)
        scope (scope-option opts)
        persona-name core/anonymous-persona
        {:keys [target entry]}
        (with-assignment-reservation-lock
          (fn []
            (let [task* (delay (ledger/fresh-task))
                  target (resolve-worktree-target! task* requested-target
                                                   (and (nil? requested-target) (worktree-in-flight? (:parent-session ident)))
                                                   false)
                  _ (assert-scoped-target! scope target)
                  ;; A present checkout is checked before any allocation; a new one after creation.
                  _ (when-not (= :new (:kind target)) (measurement/check-expected-outputs! resolved (:path target)))
                  task @task*
                  index (ledger/allocate-index! (:parent-session ident) persona-name)
                  entry (cond-> {:task task :result (ledger/fresh-result task) :work-root (:path target)
                                 :child (child-name persona-name task) :pane-id nil
                                 :label (core/child-label {:persona persona-name :index index :model model})
                                 :index index :persona persona-name :persona-path nil :role-absent true
                                 :context "measurement" :execution "headless"
                                 :kind kind :model model :model-canonical model-canonical
                                 :model-args model-args :effort-args effort-args
                                 :effort (:effort effort) :effort-source (:effort-source effort)
                                 :timeout (:timeout timeout) :timeout-source (:timeout-source timeout)
                                 :parent-session (:parent-session ident) :parent-pane (:parent-pane ident)
                                 :waiting-policy waiting-policy
                                 :measurement (assoc (measurement-inputs resolved treatment)
                                                     :evidence-dir (measurement-evidence-dir task)
                                                     :assignment-sha256 (core/sha256 assignment))
                                 :launcher (measurement/process-identity (.pid (java.lang.ProcessHandle/current)))
                                 :status "allocating" :created-at (now)}
                          model-route (assoc :model-route model-route)
                          (:worktree target) (assoc :worktree (:worktree target))
                          scope (assoc :scope scope))]
              (ledger/write! entry)
              {:target target :entry entry})))
        task (:task entry)
        evidence-dir (get-in entry [:measurement :evidence-dir])]
    (try
      (when (= :new (:kind target))
        (try
          (create-worktree! (source-cwd) (get-in target [:worktree :path]) (get-in target [:worktree :branch]) (get-in target [:worktree :base]))
          (prepare-managed-modules! task (source-cwd))
          (measurement/check-expected-outputs! resolved (:work-root entry))
          (catch Exception e (safe-cleanup! (ledger/read! task) :worktree) (throw e))))
      ;; The adapter helper freezes the inputs and builds the subject argv; the supervisor runs
      ;; that argv unchanged and builds the subject env from its own routing-free environment.
      (let [spec (measurement/launch-spec {:resolved resolved :task task :assignment assignment :evidence-dir evidence-dir
                                           :adapter-dir (adapter-directory) :model-args model-args :effort-args effort-args
                                           :parent-env {} :pi-bin (pi-adapter/pi-bin)})
            run-file (str (fs/path evidence-dir "run.json"))]
        (spit run-file (json/generate-string {:task task :argv (:argv spec) :work-root (:work-root entry) :evidence-dir evidence-dir
                                              :manifest-path (:manifest-path spec) :adapter-evidence-dir (:adapter-evidence-dir spec)
                                              :hard-timeout-ms (:hard-timeout-ms resolved) :expected-outputs (:expected-outputs resolved)
                                              :acknowledgement-window-ms acknowledgement-window-ms}))
        (advance-launch! task "allocating" :status "launching")
        ;; Recording the verified identity is the acknowledgement the supervisor waits for
        ;; before it launches the subject. A refused acknowledgement leaves that supervisor
        ;; to give up after its window without launching one.
        (let [supervisor (start-supervisor! run-file evidence-dir)
              entry (advance-launch! task "launching" :supervisor supervisor :status "running" :started-at (now))]
          (if monitor (attach-monitor! entry monitor) entry)))
      (catch Exception e
        ;; A round retired or closed by someone else stays as they left it.
        (when-not (or (:launch-retired (ex-data e)) (= "failed" (:status (ledger/read! task))))
          (safe-cleanup! (ledger/read! task) :launch))
        (throw e)))))
;; The effective target persona decides authority: an explicit overlay, else the role a fork
;; inherits, else none (which a delegated caller may never launch, so a measurement below root
;; is refused here too).
(defn spawn! [persona opts waiting-policy]
  (let [{:keys [context]} (context-policy persona opts)]
    (enforce-spawns! (or persona (:persona (inherited-role context persona))) opts)
    (cond (one opts :print-prompt) (preview! persona opts waiting-policy)
          (= "measurement" context) (spawn-measurement! opts waiting-policy)
          :else (spawn-interactive! persona opts waiting-policy))))
;; --- advisory parent push ----------------------------------------------------------
;; Under `non-blocking` the parent has nothing to block on, so a committed publish pushes
;; one advisory `agent prompt` naming the child, the task, and the `collect` command to
;; run. Two gates must both hold, on whichever `AgentInfo` was observed *last*:
;;   1. `agent_status` is `idle` or `done` — never hijack an active turn, and never a
;;      `blocked` parent, whose prompt text would land in an approval UI;
;;   2. the probe's `agent_session` value equals the ledger's `:parent-session` — panes
;;      outlive agent sessions, so status alone would let a delayed child prompt an
;;      unrelated replacement agent occupying the reused pane. This is the same ownership
;;      boundary `close-task!` enforces for pane closure. A parent whose session cannot be
;;      observed fails the gate by construction (nil never equals a recorded identity),
;;      which is the safe direction: the ledger's `:parent-session` is never nil.
;; Never `--wait` (that path can return `agent_prompt_stalled`), and never under the
;; `blocking` policy, where the parent is already in its own wait loop.
;; Declared artifacts are rendered as portable Markdown file links so a parent whose child
;; pane has already closed can still open them. These come from the child's *declared*
;; envelope body: publish only ever checked path shape, never existence, so the list is
;; explicitly advisory and only `collect`'s existence-validated `artifact-links` are
;; evidence. An empty list adds no section at all rather than an empty one.
;; Publication is already committed when this renders, so one unrenderable artifact must
;; never cost the parent its whole notification. A declared path that cannot be resolved
;; against the work root cannot be degraded to *raw* text either: a NUL byte would then reach
;; the `agent prompt` argv and fail the submission itself. So the item is dropped and
;; counted — the RESULT envelope remains the authoritative declared list. Each link is
;; resolved against the publisher-owned work root, so the parent reads an absolute path even
;; though the child declared a relative one.
(defn artifact-advisory [work-root artifacts]
  (when (seq artifacts)
    (let [items (keep (fn [artifact]
                        (try (str "- " (core/artifact-link work-root (str artifact)))
                             (catch Exception _ nil)))
                      artifacts)
          dropped (- (count artifacts) (count items))]
      (str "\nDeclared artifacts (advisory — pending validation by `collect`):\n"
           (str/join "\n" (cond-> (vec items)
                            (pos? dropped)
                            (conj (str "- (" dropped " declared artifact path(s) not renderable as a link; see the RESULT envelope)"))))))))
;; Names the whole remaining sequence, not just the capture: since capture closes nothing,
;; a parent told only to `collect` leaves a pane standing every time it acts on this push.
(defn push-text [bin child task status work-root artifacts]
  (str "Subagent " child " published a " status " result for task " task
       ". Capture it with `" bin " task collect " task "`, then close or continue it:"
       " `" bin " task close " task "` or `" bin " task continue " task " --task '<next assignment>'`."
       " Advisory only: the validated RESULT file remains the sole completion signal."
       (artifact-advisory work-root artifacts)))
(defn settled-parent? [status] (contains? #{"idle" "done"} status))
(defn push-decision [entry agent]
  (cond
    ;; A Pi parent runs the herdr-orch extension's result-directory watcher, which steers
    ;; the item in without any Herdr observation of its session; a push would only queue a
    ;; duplicate behind that turn (measured: 0.4 s to 3 s idle presentation).
    (= "pi" (:agent agent)) {:push "skipped" :reason "watcher"}
    (not= (:parent-session entry) (get-in agent [:agent_session :value])) {:push "skipped" :reason "session-mismatch"}
    (settled-parent? (:agent_status agent)) {:push "send"}
    (= "blocked" (:agent_status agent)) {:push "skipped" :reason "parent-blocked"}
    :else {:push "wait" :reason "parent-unsettled" :parent-status (:agent_status agent)}))
;; Publication is already committed when this runs, so every outcome — sent, skipped with
;; a reason, timed out, or a herdr error — is only *reported*: nothing here may change the
;; publish status or exit code. Each herdr call therefore carries its own reason (a failed
;; `agent prompt` may have delivered text partially, which is not the same operator fact as
;; a parent that was never contacted), with a last-resort catch behind them.
;; `:parent-pane` is never nil on an entry this CLI wrote: both writers take it from
;; `parent-identity`, whose `agent get` must have succeeded for the caller to get this far
;; (`spawn!` additionally dereferences it in `pane get` before allocating anything). A
;; hand-edited ledger file that omits it is not a supported input -- this surface keeps no
;; legacy path anywhere -- and degrades to the `push-failed` catch below rather than
;; needing a branch of its own.
(defn notify-parent-now! [entry {:keys [child task status timeout work-root artifacts]}]
  (try
    (let [pane (:parent-pane entry)
          send! (fn [extra]
                  (try (herdr/prompt-runtime! (herdr/selected!) pane (push-text (launcher-bin) child task status work-root artifacts) {})
                       (merge {:push "sent" :parent-pane pane} extra)
                       (catch Exception e {:push "error" :parent-pane pane :reason "prompt-failed" :message (.getMessage e)})))
          probe (try {:agent (herdr/status! (herdr/selected!) {:scope :agent :target pane})} (catch Exception e {:error (.getMessage e)}))]
      (if (:error probe)
        {:push "error" :parent-pane pane :reason "probe-failed" :message (:error probe)}
        (let [decision (push-decision entry (:agent probe))]
          (case (:push decision)
            "send" (send! nil)
            ;; `:waited` records only that a settle wait preceded the outcome — never that
            ;; the parent settled, which the post-wait re-check may still reject.
            "wait" (let [outcome (herdr/wait-runtime! (herdr/selected!) pane timeout ["idle" "done"])
                         observed (get-in outcome [:value :result :agent])
                         code (get-in outcome [:error :response :error :code])
                         ;; Re-checked on the freshly observed AgentInfo. `agent wait` pins
                         ;; the resolved occupant, so a *replacement* cannot satisfy the wait
                         ;; itself; the re-check guards the unguarded gap between this wait
                         ;; returning and the `agent prompt` submission below.
                         after (when observed (push-decision entry observed))]
                     (cond
                       (and (not (:ok outcome)) (= "timeout" code)) {:push "timed-out" :parent-pane pane :timeout-ms timeout :parent-status (:parent-status decision)}
                       (not (:ok outcome)) {:push "error" :parent-pane pane :reason (or code "wait-failed") :waited true}
                       (nil? after) {:push "skipped" :reason "parent-unobserved" :parent-pane pane :waited true}
                       (= "send" (:push after)) (send! {:waited true})
                       :else (assoc after :push "skipped" :parent-pane pane :waited true)))
            (assoc decision :parent-pane pane)))))
    (catch Exception e {:push "error" :reason "push-failed" :message (.getMessage e)})))
;; The settle wait can last the whole notify timeout, and it used to be paid by the child's
;; own `publish` call (measured 24 s on a busy parent). Only the probe runs here: a Pi
;; parent is skipped at once, and any other parent's wait and prompt run in a process that
;; outlives this one. That process is `oh task notify-detached --spec <file>`, the same
;; launcher and environment, so it resolves the same runtime as this call would have.
(defn notify-parent! [entry {:keys [item-path] :as request}]
  (let [pane (:parent-pane entry)
        probe (try {:agent (herdr/status! (herdr/selected!) {:scope :agent :target pane})} (catch Exception e {:error (.getMessage e)}))
        decision (if (:error probe)
                   {:push "error" :parent-pane pane :reason "probe-failed" :message (:error probe)}
                   (assoc (push-decision entry (:agent probe)) :parent-pane pane))
        outcome (if (contains? #{"send" "wait"} (:push decision))
                  (let [spec (str (fs/path (fs/parent item-path) (str (fs/file-name item-path) ".push-spec." (UUID/randomUUID) ".json")))
                        bin (launcher-bin)]
                    (spit spec (json/generate-string {:entry (select-keys entry [:parent-pane :parent-session :task :child])
                                                       :request (dissoc request :item-path) :item-path item-path}))
                    (try
                      (let [argv (cond-> [bin "task" "notify-detached" "--spec" spec]
                                   (and (= "Linux" (System/getProperty "os.name")) (call-env/which "setsid")) (->> (into ["setsid"])))]
                        (call-env/process argv {:out :write :out-file (fs/file (str spec ".log")) :err :out :in nil})
                        {:push "detached" :parent-pane pane :parent-status (:parent-status decision)})
                      (catch Exception e {:push "error" :parent-pane pane :reason "detach-failed" :message (.getMessage e)})))
                  decision)]
    (write-push-outcome! item-path outcome)
    outcome))
;; The detached half: runs the synchronous push and records its outcome, then exits. The
;; spec file is consumed and removed; a missing spec is a usage error, not a push outcome.
(defn notify-detached! [opts]
  (let [spec-path (or (one opts :spec) (usage-error "notify-detached requires --spec PATH" {}))
        spec (json/parse-string (slurp spec-path) true)
        outcome (notify-parent-now! (:entry spec) (assoc (:request spec) :timeout (long (or (get-in spec [:request :timeout]) default-notify-timeout-ms))))]
    (write-push-outcome! (:item-path spec) (assoc outcome :detached true))
    (fs/delete-if-exists spec-path)
    (fs/delete-if-exists (str spec-path ".log"))
    outcome))
(defn publication-body [opts]
  (if-let [path (one opts :from-file)]
    (let [body (json/parse-string (slurp path) true)]
      {:status (:status body) :summary (:summary body) :artifacts (vec (:artifacts body)) :findings (vec (:findings body)) :next (:next body) :process (vec (:process body))})
    {:status (one opts :status) :summary (one opts :summary) :artifacts (all opts :artifact) :findings (all opts :finding) :next (one opts :next) :process (all opts :process)}))
;; --- child-side identity resolution -------------------------------------------------
;; `--task` overrides the injected `HERDR_ORCH_TASK`, so a child continued into a further
;; round publishes against that round's own entry without a respawned environment.
;; `HERDR_ORCH_CHILD` is what a `--task` can never reach past: the name is stable across a
;; child's rounds and every entry records it, so a mistyped uuid can only ever name another
;; round of the caller's own child, never a sibling's assignment.
(defn task-identity [opts]
  (let [env call-env/getenv]
    {:child (or (env "HERDR_ORCH_CHILD") (fail "missing HERDR_ORCH_CHILD" {}))
     :task (or (one opts :task) (env "HERDR_ORCH_TASK") (fail "missing HERDR_ORCH_TASK" {}))}))
;; Forward declarations for the ledger rules `publish!` shares with `close --settled`
;; (`newest-rounds`), for the same reason `prune!` forward-declares `live-agents`. The
;; `stale-identity-hint` that lived here died with the one-shot publish: a stale identity now
;; surfaces as the superseded-round refusal, which names the successor itself (`:newer-task`
;; in `assert-publishable!`), so the hint's remedy is expressed by the refusal it precedes.
(declare assert-children-discharged! newest-round)
(defn- link-publication! [result item text]
  (let [target (ledger/item-path result item)
        temp (str target "." (UUID/randomUUID) ".tmp")]
    (fs/create-dirs (fs/parent target))
    (try
      (spit temp text)
      (Files/createLink (Paths/get target (make-array String 0))
                        (Paths/get temp (make-array String 0)))
      {:item item :result target}
      (finally (fs/delete-if-exists temp)))))
(defn- assert-stream-capacity! [result]
  (let [items (bounded-result-items result)
        limit (max-stream-items)]
    (when (<= limit (count items))
      (fail "result stream exceeds item limit"
            {:result result :limit limit :count (count items)}))
    items))

(defn- append-publication! [result text]
  (let [items (assert-stream-capacity! result)]
    (loop [item (inc (or (some->> items (map :item) seq (apply max)) 0))]
      (let [outcome (try {:published (link-publication! result item text)}
                         (catch FileAlreadyExistsException _ {:exists true}))]
        (if (:exists outcome) (recur (inc item)) (:published outcome))))))
(defn- waiting-elapsed-ms [item]
  (try
    (let [elapsed (- (System/currentTimeMillis)
                     (.toMillis (fs/last-modified-time (:result item))))]
      (when (<= 0 elapsed) elapsed))
    (catch Exception _ nil)))
(defn- assert-publishable! [entry]
  (when entry
    (let [state (stream-state* entry)
          newest (newest-round (ledger/entries) (:child entry))]
      ;; Superseded wins over sealed: a stale identity's own round is usually sealed too
      ;; (its terminal item is what allowed the continuation), and only the superseded
      ;; refusal carries the actionable remedy -- retry with `--task <:newer-task>`.
      (when (and newest (not= (:task entry) (:task newest)))
        (fail "publish refused: round is superseded" {:task (:task entry) :newer-task (:task newest)}))
      (when-let [{:keys [item error]} (first (:read-errors state))]
        (fail "publish refused: result item cannot be read"
              {:task (:task entry) :item item :cause (.getMessage error)}))
      (when (:sealed? state)
        (fail "publish refused: round is sealed" {:task (:task entry)}))
      (when (:closed-at entry)
        (fail "publish refused: round is closed" {:task (:task entry) :closed-at (:closed-at entry)}))
      state)))
(defn- throttled-waiting [entry status state]
  (when (and entry (= "WAITING" status))
    (let [previous (last (:published state))
          elapsed (some-> previous waiting-elapsed-ms)
          interval (waiting-interval-min-ms)]
      (when (and elapsed (< elapsed interval))
        {:status "throttled" :task (:task entry) :result (:result entry)
         :previous-item (:item previous) :retry-after-ms (- interval elapsed)}))))

(defn- index-dirty? [dir]
  (let [{:keys [exit err]} @(call-env/process ["git" "diff" "--cached" "--ignore-submodules=none" "--quiet" "--"]
                                             {:dir dir :out :string :err :string})]
    (case (int exit)
      0 false
      1 true
      (fail "git diff --cached --quiet failed"
            {:dir dir :exit exit :stderr (str/trim err)}))))

(defn- inspect-checkpoint-worktree! [entry]
  (let [{:keys [path branch base repository] :as identity} (:worktree entry)
        _ (when-not (and (= #{:path :branch :base :repository} (set (keys identity)))
                         (every? some? [path branch base repository]))
            (fail "checkpoint publication requires complete worktree identity"
                  {:task (:task entry) :required [:path :branch :base :repository]
                   :present (vec (keys identity))}))
        checkout (canonical-checkout! "recorded worktree checkout" path)]
    (when-not (= checkout path)
      (fail "recorded worktree checkout identity does not match its canonical path"
            {:recorded path :canonical checkout}))
    (assert-checkout-root! checkout)
    (let [actual (git-path! checkout "rev-parse" "--git-common-dir")]
      (when-not (= repository actual)
        (fail "recorded worktree belongs to a different git repository"
              {:path checkout :recorded-repository repository :actual-repository actual})))
    (git! checkout "rev-parse" "--verify" (str base "^{commit}"))
    (let [actual-branch (checkout-branch! checkout)]
      (when-not (= branch actual-branch)
        (fail "recorded worktree branch does not match the checkout's attached branch"
              {:path checkout :recorded-branch branch :actual-branch actual-branch})))
    {:path checkout :tip (head-sha checkout)}))

(defn- owned-modules [entry]
  (if (:module-owner entry)
    (:modules (ledger/read! (:module-owner entry)))
    (:modules entry)))

(defn- module-postorder [entry]
  (sort-by (fn [module] [(- (count (fs/components (:path module)))) (:path module)]) (owned-modules entry)))

(defn- registered-worktree [repository path]
  (some (fn [record]
          (when (= (str "worktree " path) (first record))
            {:branch (some #(when (str/starts-with? % "branch refs/heads/") (subs % 18)) record)
             :lock (some #(when (or (= "locked" %) (str/starts-with? % "locked ")) %) record)}))
        (partition-by empty? (git-nul repository "worktree" "list" "--porcelain" "-z"))))

(defn- assert-owned-lock! [registration path]
  (when-let [lock (:lock registration)]
    (when-not (= lock (str "locked " worktree-lock-reason))
      (fail "module lifecycle refused: foreign lock" {:path path :lock lock}))))

(defn- private-module-store [path]
  (let [raw (fs/path (git! path "rev-parse" "--git-path" "modules"))
        store (if (fs/absolute? raw) raw (fs/path path raw))]
    (when (fs/exists? store) (str (fs/canonicalize store)))))

(defn- empty-module-directory? [path]
  (or (not (fs/exists? path)) (and (fs/directory? path) (empty? (fs/list-dir path)))))

;; Recovery ignores only a subtree whose containing gitlink still matches. Its
;; own checkout and dirt are checked separately by the full inventory preflight.
(defn- module-dirty-paths [entry path]
  (let [links (into {} (map (juxt :relative :base) (recorded-gitlinks path "HEAD")))
        modules (owned-modules entry)
        recovering (filter #(#{"removing" "removed"} (:state %)) modules)
        removed (filter (fn [module]
                          (and (= path (:parent module))
                               (some #(fs/starts-with? (fs/path (:path %)) (fs/path (:path module))) recovering)))
                        modules)]
    (doseq [module removed]
      (when-not (= (get links (:relative module))
                   (if (fs/exists? (fs/path (:path module) ".git")) (head-sha (:path module))
                       (or (:tip module) (:base module))))
        (fail "module removal recovery refused: containing gitlink changed" module))
      (when-not (= (get links (:relative module)) (git! path "rev-parse" "--verify" (str ":" (:relative module))))
        (fail "module removal recovery refused: indexed gitlink changed" module)))
    (vec (remove str/blank?
                 (str/split-lines
                  (apply git! path (concat (module-ignore-options modules)
                                          ["status" "--porcelain" "--ignore-submodules=none" "--" "."]
                                          (map #(str ":(top,literal,exclude)" (:relative %)) removed))))))))

(defn- inspect-owned-module! [entry module removal?]
  (let [{:keys [path parent relative repository branch state]} module
        root (get-in entry [:worktree :path])
        parents (conj (set (map :path (owned-modules entry))) root)]
    (when-not (and (parents parent) (not= path parent)
                   (fs/starts-with? (fs/path path) (fs/path root))
                   (= path (safe-module-path! parent relative)))
      (fail "module lifecycle refused: invalid inventory path" module))
    (let [registration (when (fs/directory? repository) (registered-worktree repository path))
          absent? (empty-module-directory? path)]
      (assert-owned-lock! registration path)
      (cond
        (and removal? (#{"preparing" "removing" "removed"} state) absent? (nil? registration))
        (assoc module :checkout-state "missing" :tip (when (fs/directory? repository) (git-option repository "rev-parse" "--verify" "--quiet" (str "refs/heads/" branch))))

        (and removal? (#{"preparing" "removing"} state) absent? registration (= branch (:branch registration)))
        (let [tip (git! repository "rev-parse" (str "refs/heads/" branch))]
          (when (and (= "preparing" state) (not= tip (:base module)))
            (fail "module preparation recovery refused: branch moved" module))
          (assoc module :checkout-state "missing" :tip tip))

        :else
        (do
          (when (or (= "removed" state) (not= branch (:branch registration)))
            (fail "module lifecycle refused: missing or replaced registration" module))
          (let [{:keys [tip]} (inspect-checkpoint-worktree! (assoc entry :worktree (select-keys module [:path :repository :branch :base])))
                git-dir (git-path! path "rev-parse" "--absolute-git-dir")]
            (when-not (fs/starts-with? (fs/path git-dir) (fs/path repository "worktrees"))
              (fail "module lifecycle refused: not a linked module worktree" module))
            (when-let [store (private-module-store path)]
              (fail "module lifecycle refused: unexpected private module store" {:path path :module-store store}))
            (assoc module :checkout-state "present" :tip tip :dirty (module-dirty-paths entry path) :ignored (ignored-paths path))))))))

(defn- assert-module-layout! [entry removal?]
  (let [modules (owned-modules entry)
        root (get-in entry [:worktree :path])
        partial? (and removal? (= "failed" (:status entry)))]
    (doseq [parent (cons root (map :path modules)) :when (fs/exists? (fs/path parent ".git"))]
      (doseq [untracked (git-nul parent "ls-files" "--others" "--exclude-standard" "-z")]
        (when (fs/exists? (fs/path parent untracked ".git"))
          (fail "module lifecycle refused: unrecorded repository" {:path parent :untracked untracked})))
      (let [base (if (= parent root) (get-in entry [:worktree :base])
                     (:base (first (filter #(= parent (:path %)) modules))))]
        (when-not (str/blank? (git! parent "diff" base "--" ".gitmodules"))
          (fail "module lifecycle refused: module definitions changed" {:path parent})))
      (when-let [store (private-module-store parent)]
        (fail "module lifecycle refused: unexpected private module store" {:path parent :module-store store}))
      (let [expected (set (map :relative (filter #(= parent (:parent %)) modules)))
            head-paths (set (map :relative (recorded-gitlinks parent "HEAD")))
            index-paths (->> (git-nul parent "ls-files" "--stage" "-z")
                             (keep #(second (re-matches #"160000 [0-9a-f]+ [0-3]\t([\s\S]+)" %))) set)]
        (when-not (and (= head-paths index-paths)
                       (if partial? (every? head-paths expected) (= expected head-paths)))
          (fail "module lifecycle refused: unrecorded or changed module topology"
                {:path parent :expected expected :head head-paths :index index-paths}))
        (when partial?
          (doseq [relative (remove expected head-paths)]
            (when-not (empty-module-directory? (safe-module-path! parent relative))
              (fail "module lifecycle refused: unrecorded module content" {:path parent :relative relative}))))))
    (mapv #(inspect-owned-module! entry % removal?) modules)))

(defn- module-reconciliation [entry]
  (mapv (fn [module]
          (try
            (inspect-owned-module! entry module true)
            (catch Exception e
              (assoc module :checkout-state (if (fs/exists? (fs/path (:path module) ".git")) "invalid" "missing")
                     :diagnostic (bounded-diagnostic e)))))
        (owned-modules entry)))

(defn- retain-module-tip! [entry module tip]
  ;; Every published revision gets its own ref: a later branch reset cannot collect it.
  (git! (:repository module) "update-ref"
        (str "refs/herdr-orch/" (or (:module-owner entry) (:task entry)) "/"
             (ledger/stable-id (:path module)) "/" tip) tip)
  (save-module! (or (:module-owner entry) (:task entry)) (assoc module :tip tip :state "ready")))

(defn- verify-owned-checkpoints! [entry]
  (let [modules (owned-modules entry)]
    (when (seq modules)
      (doseq [module modules]
        (let [actual (inspect-owned-module! entry module false)]
          (when-not (= (:tip module) (:tip actual))
            (fail "checkpoint publication refused: owned module moved after checkpoint"
                  {:path (:path module) :checkpoint (:tip module) :tip (:tip actual)}))))
      (doseq [parent (cons (get-in entry [:worktree :path]) (map :path modules))]
        (let [links (into {} (map (juxt :relative :base) (recorded-gitlinks parent "HEAD")))]
          (doseq [module modules :when (= parent (:parent module))]
            (when-not (= (:tip module) (get links (:relative module)))
              (fail "checkpoint publication refused: containing commit omitted an owned module tip"
                    {:path parent :module (:relative module) :expected (:tip module)
                     :recorded (get links (:relative module))}))))))))

(defn- checkpoint-one! [entry path status]
  (let [children (filter #(= path (:parent %)) (owned-modules entry))]
    (doseq [module children]
      (when-not (= (:tip module) (:tip (inspect-owned-module! entry module false)))
        (fail "checkpoint refused: owned child has no current completed checkpoint" module)))
    (git! path "add" "-A")
    ;; Explicit gitlinks prevent ignore settings from omitting completed child work.
    (doseq [module children]
      (git! path "update-index" "--cacheinfo" "160000" (:tip module) (:relative module)))
    (when (index-dirty? path)
      (git! path "commit" "-m" (str "herdr-orch checkpoint " (:task entry) " " status)))
    (head-sha path)))

(defn- checkpoint-worktree! [entry status]
  (let [{:keys [path tip]} (inspect-checkpoint-worktree! entry)
        modules (when (contains? entry :modules) (assert-module-layout! entry false))
        dirty (into (if (contains? entry :modules) (module-dirty-paths entry path) (dirty-paths path))
                    (mapcat :dirty modules))]
    (when (and (:read-only entry) (seq dirty))
      (fail "publication refused: read-only child left changes in its checkout"
            {:task (:task entry) :path path :dirty dirty :checkpoint tip
             :finding "read-only child left changes in its checkout"}))
    (when (seq modules)
      (assert-owned-lock! (registered-worktree (get-in entry [:worktree :repository]) path) path))
    (doseq [module (module-postorder entry)]
      (inspect-owned-module! entry module false)
      (retain-module-tip! entry module (if (:read-only entry) (head-sha (:path module))
                                          (checkpoint-one! entry (:path module) status))))
    (when-not (:read-only entry)
      (inspect-checkpoint-worktree! entry)
      (checkpoint-one! entry path status))
    (inspect-checkpoint-worktree! entry)
    (verify-owned-checkpoints! entry)
    (head-sha path)))
;; Closeout restoration: the pre-stream publish raised a best-effort "Subagent publish failed"
;; operator toast on every failed publication, and the stream rewrite dropped it without a
;; recorded decision -- leaving a refusal (sealed, superseded, closed, undischarged children,
;; validation) visible only inside the child's own pane. It is restored here, at the single
;; wrapper every ledger-backed and manual publish shares; the toast is best-effort and never
;; masks or changes the underlying failure.
(defn- publish-failure-toast! [child task e]
  (try (herdr/notify-runtime! (herdr/selected!) "Subagent publish failed"
                      (str "child=" child " pane=" (or (:parent-pane (herdr/identity! (herdr/selected!) {:local? true})) "unknown")
                           " task=" task " error=" (.getMessage e)))
       (catch Exception _ nil)))
(defn- publish-round! [opts child task]
  (let [env call-env/getenv
        entry (try (ledger/read! task) (catch Exception _ nil))
        _ (when (and (one opts :task) (nil? entry))
            (fail "--task names no ledger entry" {:task task :child child}))
        _ (when (and entry (not= child (:child entry)))
            (fail "child identity mismatch: the named assignment belongs to another child"
                  {:task task :child child :entry-child (:child entry)}))
        _ (when (and entry (headless? entry))
            (fail "publish refused: a headless measurement round is published only by its supervisor" {:task task}))
        result (or (:result entry) (env "HERDR_ORCH_RESULT")
                   (fail "missing HERDR_ORCH_RESULT" {}))
        ;; Publisher-owned, exactly like `:result`: the ledger entry the parent wrote at spawn
        ;; is authoritative, and the injected variable serves only the ledger-less hand-driven
        ;; publish. A child cannot author or override it, and every `ARTIFACTS` entry is
        ;; relative to it (task ed6d67bf).
        work-root (or (:work-root entry) (env "HERDR_ORCH_WORK_ROOT")
                      (fail "missing HERDR_ORCH_WORK_ROOT" {}))
        policy (:waiting-policy entry)
        body (publication-body opts)
        ;; Validate the authored body before any git mutation. The authoritative checkpoint
        ;; is added only after every refusal below passes and the checkout has been inspected.
        ;; `core/envelope` owns artifact shape, so an absolute or escaping entry refuses here.
        _ (core/envelope (merge {:child child :task task :result result :work-root work-root} body))
        ;; Every refusal and the item creation are one critical section under this child's
        ;; lock, so `close` and `continue` cannot interleave between them (task b96cb5da).
        ;; The entry is re-read inside the lock: the copy read above predates the lock and
        ;; can already be stale -- a lifecycle verb may have written `:closed-at`, or a
        ;; successor round, while this process waited. Only `:result`, `:work-root`,
        ;; `:waiting-policy` and `:parent-pane` are read from the outer copy, and each is
        ;; immutable for a round.
        committed (with-child-lock child
                    (fn []
                      ;; A ledger-backed round is still ledger-backed inside the lock, so a
                      ;; failed re-read throws instead of degrading to the bare-item path.
                      ;; A hand-driven publish had no entry to begin with and gains none here.
                      (let [entry (when entry (ledger/read! task))
                            state (assert-publishable! entry)]
                        (if-let [throttled (throttled-waiting entry (:status body) state)]
                          throttled
                          (let [released-children (assert-children-discharged! child)
                                ;; Capacity is a permanent refusal for this stream configuration, so it must
                                ;; precede mechanical checkpoint mutation. `append-publication!` reuses the
                                ;; same predicate to retain its own boundary check.
                                _ (when entry (assert-stream-capacity! result))
                                checkpoint (when (:worktree entry)
                                             (checkpoint-worktree! entry (:status body)))
                                text (core/envelope (cond-> (merge {:child child :task task :result result :work-root work-root} body)
                                                      checkpoint (assoc :checkpoint checkpoint)))
                                item (if entry
                                       (append-publication! result text)
                                       (link-publication! result 1 text))]
                            (cond-> {:published item}
                              checkpoint (assoc :checkpoint checkpoint)
                              (seq released-children) (assoc :released-children released-children)))))))]
    (if-not (:published committed)
      ;; The WAITING throttle is the one non-refusal outcome the critical section returns
      ;; unchanged; it publishes nothing, so it needs no post-lock work.
      committed
      ;; Publication is committed before notification, and the lock is released first:
      ;; notification can wait on the parent for the whole notify timeout, and it must not
      ;; block this child's own lifecycle verbs. Notification failure is observable but
      ;; never turns a committed publication into a retryable failure.
      (let [{:keys [checkpoint released-children]} committed
            item (:published committed)
            notification (when (= policy "non-blocking")
                           (try (herdr/notify-runtime! (herdr/selected!) (str "Subagent " child " published")
                                              (str "child=" child " task=" task " result=" (:result item)))
                                (catch Exception e {:notification-error (.getMessage e)})))
            ;; WAITING reports are intentionally toast-only. Terminal reports retain the
            ;; existing non-blocking advisory push; ledger-less fallback stays silent.
            push (when (and (= policy "non-blocking")
                            (core/terminal-status? (:status body)))
                   (notify-parent! entry {:child child :task task :status (:status body)
                                          :work-root work-root :artifacts (:artifacts body)
                                          :item-path (ledger/item-path (:result item) (:item item))
                                          :timeout (parse-notify-timeout (one opts :notify-timeout))}))]
        (cond-> {:task task :result (:result item) :status (:status body) :item (:item item)}
          checkpoint (assoc :checkpoint checkpoint)
          (core/findings-overflow? (:findings body)) (assoc :findings-overflow true)
          notification (assoc :notification notification)
          push (assoc :parent-push push)
          (seq released-children) (assoc :released-children released-children))))))
(defn publish! [opts]
  (let [{:keys [child task]} (task-identity opts)]
    (try (publish-round! opts child task)
         (catch Exception e (publish-failure-toast! child task e) (throw e)))))
;; The supervisor's publication: the same child lock, stream, seal, capacity, checkpoint and
;; envelope rules as `publish-round!`, bound to the execution identity the launcher recorded
;; rather than to an injected child environment or the root's pane. It never resolves Herdr
;; identity, and open sibling rounds are not its children, so no discharge check applies: one
;; sample's result cannot wait on another's. `self` is the caller's own process identity.
(defn publish-execution! [task body self]
  (let [child (:child (ledger/read! task))]
    (with-child-lock child
      (fn []
        (let [entry (ledger/read! task)
              recorded (:supervisor entry)]
          (when-not (headless? entry)
            (fail "execution publication refused: the round is not a headless measurement" {:task task}))
          (when-not (and recorded (= (select-keys recorded [:pid :start]) (select-keys self [:pid :start]))
                         (measurement/identity-alive? self))
            (fail "execution publication refused: the caller is not this run's recorded supervisor"
                  {:task task :recorded (select-keys recorded [:pid :start]) :caller (select-keys self [:pid :start])}))
          (assert-publishable! entry)
          (assert-stream-capacity! (:result entry))
          ;; As in `publish-round!`, the body is validated before the checkpoint can mutate
          ;; the checkout, so a refused body leaves no checkpoint commit behind.
          (let [fields (merge {:child child :task task :result (:result entry) :work-root (:work-root entry)} body)
                _ (core/envelope fields)
                checkpoint (when (:worktree entry) (checkpoint-worktree! entry (:status body)))
                text (core/envelope (cond-> fields checkpoint (assoc :checkpoint checkpoint)))
                item (append-publication! (:result entry) text)]
            (cond-> {:task task :result (:result item) :status (:status body) :item (:item item)}
              checkpoint (assoc :checkpoint checkpoint))))))))
(defn collect! [task opts]
  (let [entry (ledger/read! task) owned? (caller-owns? entry)]
    (with-reconciliation entry
      (if (:wait opts) (wait-and-capture! entry (round-timeout entry opts) owned?)
          (if-let [parsed (capture! entry)]
            (finish-capture! entry parsed owned?)
            {:status "pending" :terminal? false :task task :pane-id (:pane-id entry)})))))
;; --- explicit stale-entry pruning ---------------------------------------------------
;; Remedies the one known `collect --any` gap (contract.md section 'Fan-in' "Known limitation"):
;; a `run`/`start` killed between `ledger/write!` and its cleanup leaves a same-session,
;; uncaptured, non-`failed` entry that no `RESULT` will ever complete and whose named
;; child can never reappear in `agent list` — yet it satisfies the `--any` candidate
;; predicate forever. This command is the only way to clear one, by full ledger task id,
;; scoped to the caller's own session and proven stale rather than merely old.
;; Ownership reuses `parent-identity` (never `caller-owns?`'s permissive fallback, which
;; exists only so a foreign `collect` can still capture-with-retained-pane): pruning is
;; destructive, so an unresolvable caller identity must refuse exactly like a genuine
;; foreign session, never merely retain something. `:parent-session` is documented as
;; never nil on an entry this CLI wrote, but a hand-edited or legacy-format ledger file
;; could still omit it, so both sides are required non-nil below rather than trusting
;; that invariant to make a bare `not=` safe against a nil-vs-nil coincidence.
(defn- caller-parent-session []
  (try (:parent-session (parent-identity)) (catch Exception _ nil)))
;; `live-agents` is defined below (it belongs next to `any-candidates`/`collect-any!`,
;; its only other caller); this forward declaration lets `prune!` reuse it unchanged.
(declare live-agents)
;; `pane-alive?`/`pane-shell-pid!` are defined below, next to `released-name-close`, their
;; other caller; forward-declared so `assert-children-discharged!`'s release classification
;; (below) can share `close`'s own evidence for a name-absent round instead of a weaker one.
(declare pane-alive? pane-shell-pid!)
;; The staleness proof `prune` applies, shared verbatim with `orphans --prune` so the
;; foreign-owner path cannot drift into a weaker bar. Ownership is *not* part of it: that
;; is the one condition `orphans` deliberately overrides, and it is checked separately by
;; each caller. Returns nil when the entry is provably stale, or a [message data] refusal.
;;
;; `index-fn` is a thunk, not a value: the listing must run *after* the cheap ledger checks.
;; Calling it earlier lets a child that publishes inside the `agent list` window trip the
;; published-item check here instead of the final re-validation, which reports the race as
;; an ordinary stale refusal and loses the distinction the mutation guard exists to draw.
;; A headless round is stale only once its owned execution is proved stopped: a dead
;; supervisor is not enough while any member of its session still runs the subject tree.
(defn- execution-stop-refusal [entry]
  (let [state (execution-state entry)]
    (when (:live? state)
      [(if (= "launching" (:state state))
         "the measurement is still launching"
         "the measurement execution is still running: its supervisor or an owned session member is alive")
       {:task (:task entry) :execution-state state}])))
;; The reason names what the retained evidence shows: a supervisor that ran to the end but
;; could not publish wrote `publication-error.json`, one that never launched a subject left no
;; acknowledged identity, and any other stop without a result lost its supervisor.
(defn- prune-reason [entry]
  (cond (not (headless? entry)) "missing-agent"
        (evidence-json entry "publication-error.json") "publication-failed"
        (= "not-started" (:state (execution-state entry))) "not-started"
        :else "supervisor-lost"))
(defn- stale-round-refusal [entry index-fn]
  (let [task (:task entry)]
    (cond
      (:captured-at entry) ["assignment already captured" {:task task}]
      (contains? #{"failed" "invalid"} (:status entry))
      ["assignment is already terminal" {:task task :status (:status entry)}]
      (seq (:published (stream-state entry))) ["a published RESULT item already exists" {:task task}]
      (headless? entry) (execution-stop-refusal entry)
      :else
      ;; `nil` means the listing itself is unusable, so liveness is unknown: only a listing
      ;; that positively omits this child's name is proof of absence.
      (let [index (index-fn)]
        (cond
          (nil? index) ["agent list is unusable; liveness is unknown" {:task task}]
          (contains? index (:child entry)) ["named child is present in agent list" {:task task :child (:child entry)}]
          :else nil)))))

(defn prune! [task]
  (when-not task (usage-error "prune requires a full task uuid" {}))
  (let [entry (ledger/read! task)
        caller (caller-parent-session)
        recorded (:parent-session entry)]
    ;; Both sides must be non-nil, not merely equal: a bare `not=` would let a caller
    ;; whose own identity is unresolvable (nil) own an entry whose `:parent-session` is
    ;; also nil (a hand-edited or legacy-format ledger file), since nil = nil. Pruning is
    ;; destructive, so that nil-vs-nil coincidence must never grant ownership.
    (when-not (and caller recorded (= caller recorded))
      (fail "prune refused: caller session does not own this ledger entry" {:task task}))
    ;; Reuses `live-agents` (same name-keyed classification `--any` uses) rather than a
    ;; second liveness scan.
    (when-let [[message data] (stale-round-refusal entry live-agents)]
      (fail (str "prune refused: " message) data))
    ;; The `agent list` call above can itself race a child publishing and exiting inside
    ;; its subprocess window — the same hazard `collect-any!` re-polls to avoid (see its
    ;; comment above `capture-first`). So the final mutation re-validates the *freshest*
    ;; ledger state inside `ledger/update!`'s own function, not the `entry` snapshot taken
    ;; before the listing, and refuses rather than overwriting a capture or a RESULT that
    ;; appeared during the check. Never closes `:pane-id` — it may be stale, reused, or
    ;; already gone; this command only ever touches the ledger JSON.
    ;; Evidence files are never removed: a pruned supervisor-lost run stays diagnosable.
    (ledger/update! task (fn [current]
                           (cond
                             (or (:captured-at current) (seq (:published (stream-state current))))
                             (fail "prune refused: assignment was captured or published during the liveness check" {:task task})
                             (and (headless? current) (execution-stop-refusal current))
                             (fail "prune refused: the measurement execution started running during the liveness check" {:task task})
                             :else
                             (assoc current :status "failed" :failure-phase "orphaned" :pruned-at (now) :prune-reason (prune-reason current)))))))
;; --- explicit pane closure -----------------------------------------------------------
;; Capture closes nothing, so this verb is the whole closure path: explicit, guarded, and
;; auditable. It owns the settle wait (`ORCH_SETTLE_CLOSE_MS`) that capture used to spend on
;; every collect, and spends it only when an operator has actually asked for a close.
;;
;; The evidence bar is a live observation matching *both* the entry's `:child` name and its
;; `:pane-id`. A released name proves only that the name is free: the recorded pane may host
;; an unrelated replacement agent or a user's own shell, which is precisely why `prune!`
;; refuses to close a pruned entry's pane. Name absence is therefore `gone`, not a close.
;;
;; Ownership is `prune!`'s rule exactly -- both `:parent-session`s non-nil and equal -- with
;; no exception for a dead owner, deliberately. An entry whose owning session has gone is
;; therefore unclosable through this verb, and its pane is an operator cleanup (section 'Close' in
;; contract.md), the same remedy `prune` already prescribes for another session's stale entry.
;;
;; Two mechanisms were considered and both rejected on evidence. Testing whether the recorded
;; `:parent-session` transcript path still exists does not work at all: pi keeps session
;; transcripts on disk indefinitely, so the file outlives the agent and the test never fires
;; (measured on an orphaned child whose parent had been dead for minutes). Inferring death
;; from `agent list` is buildable -- every listed agent does carry its `agent_session` -- but
;; not sound: absence from one listing proves only that the session is not attached right now,
;; exactly as a child's absence proves only that its name was released, and the recorded value
;; falls back to a bare `pane_id` when Herdr tracks no session for the caller, which no session
;; set can ever contain. Either mistake closes a live foreign parent's child. A guard that
;; never fires and a guard that fires wrongly are both worse than a documented gap.
;; `ledger/entries` is sorted by `:created-at`, so the last entry naming a child is that
;; child's current round -- the only round whose `:pane-id` may be acted on. Continuation
;; lineage needs no traversal of `:continues`: the child name is stable across rounds.
;; A terminal `failed` round is skipped, exactly as `any-candidates` already skips it: an
;; allocation that never reached its pane (a spawn cleaned up by `safe-cleanup!`, a
;; continuation whose prompt threw) is not a claim on anything, and leaving it "newest"
;; would wedge the child -- `close` would refuse it as uncaptured and refuse the real round
;; as stale, with no verb able to retire either.
(defn- live-round? [entry] (not= "failed" (:status entry)))
(defn- newest-round [entries child]
  (last (filter #(and (= child (:child %)) (live-round? %)) entries)))
;; Every child's current round and nothing else, which is the only round whose `:pane-id` is
;; a claim on a pane. Shared by `close --settled` and the publish-side discharge guard,
;; because a rule this subtle must not be spelled twice: an older captured round of a child
;; whose newest round was closed carries no `:closed-at` of its own -- `close` writes that on
;; the round it took -- so treating one as outstanding would be a permanent false positive.
(defn- newest-rounds [entries]
  (->> entries (group-by :child) vals (map #(filterv live-round? %)) (keep last)))
;; --- publish-side ownership discharge -------------------------------------------------
;; "Whoever spawns a child closes it" was prose only, and the ledger already holds the
;; answer: the measured consequence was a leaked grandchild pane whose remedy was to *ask* a
;; delegating child to close its scout and then assert it had. `publish` refuses instead, so
;; the rule is mechanical -- a delegating child cannot publish while it still owns an open
;; round -- and its own COMPLETE result is the proof its children were dealt with.
;;
;; "Own" is the same both-non-nil rule `prune` and `close` use, so an unresolvable caller
;; identity owns nothing and this guard cannot fire on it. That is deliberately the open
;; direction: a validated terminal item is the sole completion signal, so a guard that
;; cannot attribute a child must not be able to strand a finished result. The caller's own
;; child name is excluded too -- an entry naming this very child is its own round, never a
;; child of it.
;;
;; Outstanding means the round is still actionable *by this caller*: uncaptured (collect it,
;; or `prune` it if the spawn died), or captured with a pane and no `:closed-at`. A captured
;; round whose child has vanished from a positively-usable listing is *released* only when
;; `close`'s own fallback could not reclaim it either: the pane itself is gone, or its
;; `:shell-pid` no longer matches -- `close` then reports `gone` and mutates nothing, and
;; `prune` refuses a captured entry, so no verb can close it and blocking on it would be a
;; dead end rather than a lever. A round whose pane is still live and whose `:shell-pid`
;; still matches is instead classified *blocking*, exactly as `close`'s shell_pid fallback
;; (task ca6fecef) would still reclaim it: publishing past it would recreate the leak this
;; guard exists to prevent. That discharge is reported, not silent, because a released round
;; means a pane was left behind. An unusable listing proves nothing, so nothing is
;; discharged from one.
(defn- bin-hint [] (try (launcher-bin) (catch Exception _ "oh")))
(defn- outstanding-children [caller own-child entries]
  (filterv (fn [entry]
             (let [state (stream-state entry)]
               (and caller (:parent-session entry) (= caller (:parent-session entry))
                    (not= own-child (:child entry))
                    ;; A closed round is no longer live -- including an uncaptured round
                    ;; retired by `close --abandon` (task 08fba41e), which can never be
                    ;; published to again -- but an unsealed resident child remains open
                    ;; even after each published WAITING item was captured.
                    (nil? (:closed-at entry))
                    (or (not (stream-captured? state))
                        (not (:sealed? state))
                        (:pane-id entry)))))
           (newest-rounds entries)))
;; The same evidence `close`'s shell_pid fallback (task ca6fecef) uses for a name-absent
;; round: a live pane whose recorded `:shell-pid` still matches is a round `close` could
;; still reclaim, so it is never released here either -- see `released-name-close`.
(defn- pane-reclaimable? [entry]
  (boolean (and (:pane-id entry) (pane-alive? (:pane-id entry))
               (let [recorded (:shell-pid entry) live (pane-shell-pid! (:pane-id entry))]
                 (and recorded live (= recorded live))))))
(defn assert-children-discharged! [own-child]
  (when-let [outstanding (seq (outstanding-children (caller-parent-session) own-child (ledger/entries)))]
    (let [index (live-agents)
          ;; `stream-captured?`, never the `:captured-at` head (closeout finding: the head is
          ;; set by *any* capture, so a vanished child with a captured WAITING item and an
          ;; unconsumed terminal item read as discharged while that terminal sat unconsumed).
          ;; A partially consumed stream stays blocking: `collect` needs no live child.
          released (when index (filterv #(and (stream-captured? (stream-state %))
                                              (not (contains? index (:child %)))
                                              (not (pane-reclaimable? %)))
                                        outstanding))
          blocking (vec (remove (set released) outstanding))]
      (when (seq blocking)
        (fail (str "publish refused: you still own " (count blocking) " open child assignment(s). Capture each with `"
                   (bin-hint) " task collect <full-task-uuid>` and then close it with `" (bin-hint)
                   " task close <full-task-uuid>` (or `" (bin-hint) " task prune <full-task-uuid>` for a spawn that never started) before publishing.")
              {:children (mapv (fn [entry] {:task (:task entry) :child (:child entry) :pane-id (:pane-id entry)
                                            :state (if (stream-captured? (stream-state entry)) "captured-unclosed" "uncaptured")})
                               blocking)}))
      (when (seq released) (mapv :task released)))))
(defn- assert-closable! [entry entries]
  (let [task (:task entry) child (:child entry)
        caller (caller-parent-session) recorded (:parent-session entry)]
    (when-not (and caller recorded (= caller recorded))
      (fail "close refused: caller session does not own this ledger entry" {:task task}))
    (when-not (stream-captured? (stream-state entry))
      (fail "close refused: assignment is not captured" {:task task}))
    (when (:closed-at entry)
      (fail "close refused: this round's pane was already closed" {:task task :closed-at (:closed-at entry)}))
    (when-not (:pane-id entry)
      (fail "close refused: entry records no pane" {:task task}))
    (let [newest (newest-round entries child)]
      (when-not (= task (:task newest))
        (fail (if (:captured-at newest)
                "close refused: a newer round exists for this child"
                "close refused: an uncaptured newer round names this child")
              {:task task :child child :newest (:task newest)})))))
(defn- close-mutation! [task child pane-id & [{:keys [abandon?]}]]
  ;; The listing can race a further round being written, so the freshest ledger state is
  ;; re-validated inside the mutation, mirroring `prune!`'s race re-check. `herdr/close!`
  ;; runs inside it too: `ledger/update!` writes nothing if its function throws, so a
  ;; failed close can never leave a `:closed-at` recording a closure that never happened.
  ;; The unconsumed-items re-check closes the time-of-check/time-of-use window the settle
  ;; wait opens (closeout finding): `assert-closable!` proved every item captured *before*
  ;; the wait, and an item published during it would otherwise be closed past and stranded.
  ;; That re-check is only sound under the child lock (task b96cb5da): `publish` links its
  ;; item outside `ledger/update!`, so without exclusion an item could still be created
  ;; between this re-check and the `:closed-at` write. The slow settle wait and the agent
  ;; listing stay outside the lock; only re-validation, `herdr/close!`, and the ledger write
  ;; are inside it. That hold is not bounded by a timeout: `herdr/invoke` derefs the
  ;; `herdr pane close` subprocess without one, so a concurrent publish for this child
  ;; blocks for as long as that call takes.
  (let [updated (with-child-lock child
                  (fn []
                    (ledger/update! task
                                    (fn [current]
                                      (when (:closed-at current) (fail "close refused: already closed" {:task task}))
                                      (when (seq (unconsumed-items current))
                                        (fail "close refused: an item was published during the settle wait" {:task task}))
                                      (when-not (= task (:task (newest-round (ledger/entries) child)))
                                        (fail "close refused: a newer round appeared during the settle wait" {:task task :child child}))
                                      (when-not abandon? (herdr/close-runtime! (herdr/selected!) (:pane-id current)))
                                      (cond-> (assoc current :closed-at (now))
                                        abandon? (assoc :pane-abandoned true))))))]
    (cond-> {:status (if abandon? "abandoned" "closed") :task task :child child :pane-id pane-id :closed-at (:closed-at updated)}
      abandon? (assoc :reason "pane-left-to-operator"))))
(defn- pane-alive? [pane] (try (boolean (herdr/status! (herdr/selected!) {:scope :terminal :target pane})) (catch Exception _ false)))
;; `pane-alive?` answers a *two*-way question with a `catch`-all, so every failure -- an
;; unreachable server, a malformed request, a daemon mid-restart -- reads as `false`, the
;; same as a pane that is provably gone. Where absence is merely one branch of a decision
;; that is about to mutate the ledger, that conflation fails open: only `pane_not_found`
;; is positive evidence that a pane is absent. This three-way read keeps the unusable case
;; separate so the caller can refuse it (contract.md section 'Close': an unreadable inspection is
;; unusable evidence and fails closed).
(defn- pane-absence [pane]
  (try (if (herdr/status! (herdr/selected!) {:scope :terminal :target pane}) :present :unknown)
       (catch Exception e
         (if (= "pane_not_found" (get-in (ex-data e) [:response :error :code])) :absent :unknown))))
(defn- pane-process-info! [pane] (try (herdr/status! (herdr/selected!) {:scope :process :target pane}) (catch Exception _ nil)))
(defn- pane-shell-pid! [pane] (:shell_pid (pane-process-info! pane)))
;; A foreground process group that differs from the pane's own shell means something is
;; actively running there *right now* -- an operator's build, tail, or REPL, invisible to
;; `agent list`, which only ever knows agents. Measured directly (herdr 0.8.0): an idle
;; pane's `process_info` reports `foreground_process_group_id` equal to `shell_pid` (the
;; shell itself is the foreground process); a busy one reports the running command's own
;; group. Without this check, a crashed child's pane with no listed occupant at all -- the
;; non-agent foreground process is invisible to `agent list`, so `occupant` below is `nil`
;; -- and a `:shell-pid` that still matches (the shell never changed) would fall straight
;; through to `close-mutation!` and take a pane the operator is actively using: the
;; destructive regression this guards against. It costs no extra Herdr call: `info` below
;; is the same `process_info` read the shell_pid witness already made.
(defn- pane-busy-foreground? [info]
  (let [shell (:shell_pid info) fg (:foreground_process_group_id info)]
    (boolean (and shell fg (not= shell fg)))))
;; A resumed process releases its herdr agent name, so the ordinary name-and-pane match
;; can never see it again -- `agent list` shows, at best, a bare re-started agent at the
;; same pane, under no name at all or a different one. `gone` used to conflate two facts
;; that need telling apart: the pane is genuinely absent (leave it alone), and the pane is
;; still live but the name was released (a remedy exists). This is the split: a vanished
;; pane is reported `pane-absent`; a live one falls back to the shell_pid witness recorded
;; at spawn (task ca6fecef) -- the pane's shell outlives the agent that occupied it, so a
;; match means this is still the shell we provisioned for this round, which is exactly the
;; granularity a decision to take the pane needs. The fallback never relaxes the ownership
;; or newest-round guards `assert-closable!` already applied before this ever runs, and it
;; never fires when the name *is* present -- see `close-observed!` below.
(defn- released-name-close [entry agents]
  (let [task (:task entry) child (:child entry) pane (:pane-id entry)]
    (if-not (pane-alive? pane)
      {:status "gone" :reason "pane-absent" :task task :child child :pane-id pane}
      (let [occupant (some #(when (= pane (:pane_id %)) %) agents)]
        (if (and occupant (not (contains? #{"idle" "done"} (:agent_status occupant))))
          {:status "retained" :reason "unsettled" :task task :child child :pane-id pane :agent-status (:agent_status occupant)}
          (let [info (pane-process-info! pane)]
            (cond
              (pane-busy-foreground? info)
              {:status "retained" :reason "unsettled" :task task :child child :pane-id pane}
              (let [recorded (:shell-pid entry) live (:shell_pid info)]
                (and recorded live (= recorded live)))
              (close-mutation! task child pane)
              :else
              {:status "gone" :reason "name-released" :task task :child child :pane-id pane
               :remedy (str "the agent name was released and the pane's shell no longer matches what this round provisioned, "
                            "so neither `close` nor `orphans --close` can confirm it; inspect the pane manually "
                            "(`herdr pane get " pane "`) before deciding whether to close it directly")})))))))
(defn- close-observed! [entry {:keys [index agents]}]
  (let [task (:task entry) child (:child entry) agent (get index child)]
    (cond
      (nil? agent) (released-name-close entry agents)
      (not= (:pane-id entry) (:pane_id agent))
      (fail "close refused: the recorded pane is not this child's pane"
            {:task task :child child :recorded (:pane-id entry) :observed (:pane_id agent)})
      (not (contains? #{"idle" "done"} (:agent_status agent)))
      {:status "retained" :reason "unsettled" :task task :child child :pane-id (:pane-id entry) :agent-status (:agent_status agent)}
      :else (close-mutation! task child (:pane-id entry)))))
;; Bounded settle wait, then exactly one positively-usable listing. Shared by `close` and
;; `continue` because both act immediately after a capture, where the child is routinely
;; still `working` -- the same race that once forced a settle wait into capture itself, and
;; the reason a bare probe would find almost every freshly captured child unsettled.
;; The wait's outcome is never consulted: settled, timed out, or errored, the listing
;; decides. Deliberately the bare `herdr/wait!` and not `wait-settled!`, whose `--until idle
;; --until done` would burn the whole budget on a blocked child the listing refuses anyway.
;;
;; `close`/`continue` need the raw listing too, not merely the name index `live-agents`
;; builds -- a resumed child can occupy its pane with no name at all (task ca6fecef),
;; which that name-only index drops entirely -- so both are captured from the one call
;; this already makes, rather than a second `agent list` just to see nameless entries.
(defn- agents-snapshot []
  (try (when-let [agents (herdr/status! (herdr/selected!) {:scope :agents})]
         {:agents agents :index (into {} (keep #(when-let [name (:name %)] [name %])) agents)})
       (catch Exception _ nil)))
(defn- settle-and-list! [verb entry]
  (try (herdr/wait-runtime! (herdr/selected!) (:child entry) (settle-close-ms) []) (catch Exception _ nil))
  (or (agents-snapshot) (fail (str verb " refused: agent list is unusable; liveness is unknown") {:task (:task entry)})))
(defn- settle-then-close! [entry]
  (close-observed! entry (settle-and-list! "close" entry)))
;; --- no-publication retirement (task 08fba41e) ---------------------------------------
;; The measured deadlock: a newest round whose child published nothing and has since
;; stopped or settled. `close` refuses it as uncaptured, `prune` refuses it while the name
;; is listed, `collect --any` polls it forever, and the only recovery was `poke`, which
;; *resumes* the child -- the opposite of retiring it. This path retires such a round on
;; evidence and nothing else: it sends no prompt, no keys, no signal, closes no pane,
;; removes no checkout, fabricates no RESULT, and deletes no file.
;;
;; The evidence bar is one positively-usable `agent list`, with no settle wait: a wait is
;; harmless but pointless here, because a child that is still `working` is refused rather
;; than waited for. A *named* observation must match the recorded pane and report
;; `idle`/`done`; `blocked` names the operator's remedy (dismiss the dialog or stop the
;; child, then retry once a permitted state is proved); `working`/`unknown` refuse. A
;; released name alone proves only that the name is free, so it falls back to the same
;; shell_pid witness `close` uses: the pane is gone (process gone with it), or the pane's
;; shell still matches what this round provisioned *and* nothing but that shell is in its
;; foreground. A mismatched shell, a busy foreground, or an unreadable `process_info` is
;; unusable evidence and fails closed. Names are re-read as `:child`, never rebuilt.
(defn- observed-agent-status-refusal [task child status]
  (case status
    "blocked" (fail (str "close --abandon refused: the child is blocked at an approval or question dialog. "
                         "Abandonment sends no input: dismiss the dialog or stop the child manually, "
                         "then retry once the child is observed idle/done or its process has stopped.")
                    {:task task :child child :agent-status status})
    (fail (str "close --abandon refused: the child is " status "; retry after it settles to idle/done or its process stops")
          {:task task :child child :agent-status status})))
(defn- stopped-process-evidence! [entry agents]
  (let [task (:task entry) child (:child entry) pane (:pane-id entry)
        absence (pane-absence pane)]
    (when (= :unknown absence)
      (fail (str "close --abandon refused: the pane could not be inspected, so a stopped child cannot be proved; "
                 "only a `pane_not_found` lookup proves the pane is gone. Inspect the pane manually "
                 "(`herdr pane get " pane "`) and retry once Herdr answers.")
            {:task task :child child :pane-id pane}))
    (if (= :absent absence)
      {:kind "pane-absent"}
      (let [occupant (some #(when (= pane (:pane_id %)) %) agents)
            info (pane-process-info! pane)]
        (cond
          (and occupant (not (contains? #{"idle" "done"} (:agent_status occupant))))
          (observed-agent-status-refusal task child (:agent_status occupant))
          (nil? info)
          (fail "close --abandon refused: the agent name was released and the pane's process info is unreadable; liveness is unknown"
                {:task task :child child :pane-id pane})
          (pane-busy-foreground? info)
          (fail "close --abandon refused: the agent name was released but the pane's foreground is busy, so the child process may still be running"
                {:task task :child child :pane-id pane :foreground (:foreground_process_group_id info) :shell (:shell_pid info)})
          (let [recorded (:shell-pid entry) live (:shell_pid info)] (and recorded live (= recorded live)))
          {:kind "shell-idle" :shell-pid (:shell_pid info)}
          :else
          (fail (str "close --abandon refused: the agent name was released and the pane's shell no longer matches what this round provisioned, "
                     "so a stopped child cannot be proved; inspect the pane manually (`herdr pane get " pane "`)")
                {:task task :child child :pane-id pane :recorded-shell-pid (:shell-pid entry) :live-shell-pid (:shell_pid info)}))))))
(defn- abandonment-evidence! [entry]
  (let [task (:task entry) child (:child entry)
        {:keys [index agents]} (or (agents-snapshot) (fail "close --abandon refused: agent list is unusable; liveness is unknown" {:task task}))
        agent (get index child)]
    (cond
      (nil? agent) (stopped-process-evidence! entry agents)
      (not= (:pane-id entry) (:pane_id agent))
      (fail "close --abandon refused: the recorded pane is not this child's pane"
            {:task task :child child :recorded (:pane-id entry) :observed (:pane_id agent)})
      (contains? #{"idle" "done"} (:agent_status agent)) {:kind "settled" :agent-status (:agent_status agent)}
      :else (observed-agent-status-refusal task child (:agent_status agent)))))
(defn- assert-abandonable-unpublished! [entry entries]
  (let [task (:task entry) child (:child entry)
        caller (caller-parent-session) recorded (:parent-session entry)]
    (when-not (and caller recorded (= caller recorded))
      (fail "close refused: caller session does not own this ledger entry" {:task task}))
    (when (:closed-at entry)
      (fail "close refused: this round's pane was already closed" {:task task :closed-at (:closed-at entry)}))
    (when-not (:pane-id entry)
      (fail "close refused: entry records no pane" {:task task}))
    (when (= "failed" (:status entry))
      (fail "close --abandon refused: this round is already terminal" {:task task :status (:status entry)}))
    ;; An item that exists is the child's testimony and is never discarded: collect it,
    ;; then take the captured path. This is the same rule the lock-time re-check applies.
    (when (seq (:published (stream-state entry)))
      (fail (str "close --abandon refused: this round has a published item; capture it with `" (bin-hint)
                 " task collect " task "` first") {:task task}))
    (let [newest (newest-round entries child)]
      (when-not (= task (:task newest))
        (fail "close refused: a newer round exists for this child; recovery addresses the newest round"
              {:task task :child child :newest (:task newest)})))))
(defn- abandon-unpublished! [entry]
  (let [task (:task entry) child (:child entry) pane (:pane-id entry)
        evidence (abandonment-evidence! entry)
        ;; Publication contends for this same lock (section 'Ledger and completion'). Whichever
        ;; side takes it first wins: an item that landed before us is preserved and refused
        ;; here; a `:closed-at` written by us makes `assert-publishable!` refuse a later
        ;; publish without creating an item.
        updated (with-child-lock child
                  (fn []
                    (ledger/update! task
                                    (fn [current]
                                      (when (:closed-at current) (fail "close refused: already closed" {:task task}))
                                      (when (seq (:published (stream-state current)))
                                        (fail (str "close --abandon refused: a publication won the race; capture it with `" (bin-hint)
                                                   " task collect " task "`") {:task task}))
                                      (when-not (= task (:task (newest-round (ledger/entries) child)))
                                        (fail "close refused: a newer round appeared during the liveness check" {:task task :child child}))
                                      (assoc current :closed-at (now) :pane-abandoned true
                                             :abandoned-unpublished true :abandonment-evidence evidence)))))]
    {:status "abandoned" :task task :child child :pane-id pane :closed-at (:closed-at updated)
     :reason "pane-left-to-operator" :publication "none" :evidence evidence
     :pane-owner "operator"
     :note (str "The pane " pane " and any checkout remain in place and are now the operator's to dispose of; "
                "TASK, ledger and artifact files are retained. Nothing was sent to the child.")}))
;; `--abandon` retires the ledger round without touching the pane. For a captured entry
;; whose pane cannot be confirmed free, it runs the whole of `assert-closable!` first, so
;; it grants no authority the ordinary path lacks -- same ownership, capture, newest-round
;; and not-already-closed bars -- and skips only the liveness observation, which is
;; precisely the step that cannot conclude for a stuck round. For a round with *no
;; publication at all* it takes `abandon-unpublished!` instead, which demands liveness
;; evidence rather than skipping it. The pane is the operator's to dispose of either way;
;; what this recovers is the entry, which otherwise outlives it in `close --settled` and
;; `orphans` forever (task c04a4e67) or deadlocks its parent's publication (task 08fba41e).
;; --- measurement closure ---------------------------------------------------------------
;; Closing a measurement retires its round and its optional monitor; it never stops anything.
;; The bar is a captured terminal result and an owned execution proved stopped. The monitor is
;; closed only while its pane still holds the shell recorded at launch with nothing else in its
;; foreground, so a replaced or busy occupant is reported and left alone.
(defn- monitor-decision [{:keys [pane-id shell-pid]}]
  (if-not (pane-alive? pane-id)
    {:status "gone" :pane-id pane-id}
    (let [info (pane-process-info! pane-id)]
      (cond (not (and shell-pid (= shell-pid (:shell_pid info)))) {:status "replaced" :pane-id pane-id}
            (pane-busy-foreground? info) {:status "retained" :reason "busy" :pane-id pane-id}
            :else {:status "closed" :pane-id pane-id}))))
(defn- close-measurement! [entry owner-check?]
  (let [task (:task entry) child (:child entry)
        caller (caller-parent-session) recorded (:parent-session entry)
        state (stream-state entry)]
    (when (and owner-check? (not (and caller recorded (= caller recorded))))
      (fail "close refused: caller session does not own this ledger entry" {:task task}))
    (when (:closed-at entry)
      (fail "close refused: this round was already closed" {:task task :closed-at (:closed-at entry)}))
    (when-not (and (stream-captured? state) (:sealed? state))
      (fail "close refused: the measurement's terminal result is not captured" {:task task}))
    (let [execution (execution-state entry)]
      (when (:live? execution)
        (fail "close refused: the measurement execution is still running" {:task task :execution-state execution})))
    (let [monitor (some-> (:monitor entry) monitor-decision)
          updated (with-child-lock child
                    (fn []
                      (ledger/update! task
                                      (fn [current]
                                        (when (:closed-at current) (fail "close refused: already closed" {:task task}))
                                        (when (seq (unconsumed-items current))
                                          (fail "close refused: an item was published during the check" {:task task}))
                                        (when (= "closed" (:status monitor)) (herdr/close-runtime! (herdr/selected!) (:pane-id monitor)))
                                        (cond-> (assoc current :closed-at (now))
                                          monitor (assoc :monitor-closure monitor))))))]
      (cond-> {:status "closed" :task task :child child :closed-at (:closed-at updated)}
        monitor (assoc :monitor monitor)))))
(defn close-task! [task opts]
  (when-not task (usage-error "close requires a full task uuid" {}))
  (let [entry (ledger/read! task) entries (ledger/entries)]
    (cond
      (and (headless? entry) (one opts :abandon))
      (fail "close --abandon does not apply to a measurement; prune a supervisor-lost run instead" {:task task})
      (headless? entry) (close-measurement! entry true)
      (not (one opts :abandon)) (do (assert-closable! entry entries) (settle-then-close! entry))
      (stream-captured? (stream-state entry))
      (do (assert-closable! entry entries)
          (close-mutation! (:task entry) (:child entry) (:pane-id entry) {:abandon? true}))
      :else (do (assert-abandonable-unpublished! entry entries) (abandon-unpublished! entry)))))
;; The sweep's candidate filter *is* its guard, and it is the same rule `assert-closable!`
;; applies one entry at a time: owned (strictly -- a bulk sweep grants no dead-owner
;; recovery), captured, not already closed, with a pane, and the newest round for its child.
;; Considering only the newest round per child is what makes "at most one close attempt per
;; child" structural rather than a counter. `invalid` captures are excluded: that status
;; means the envelope needs manual intervention, and a sweep must not quietly take away the
;; pane an operator would use to deal with it.
(defn close-settled! []
  (let [caller (or (caller-parent-session) (fail "close --settled refused: caller session is unresolvable" {}))]
    (->> (ledger/entries)
         ;; Terminal `failed` rounds are dropped first, for the same reason `newest-round`
         ;; skips them: an allocation that never reached its pane (a cleaned-up spawn, a
         ;; continuation whose prompt threw) is not a claim on anything, and letting one
         ;; count as "newest" would silently exclude a child whose real round is closable.
         ;; The newest surviving round per child is chosen *before* any further filtering, so
         ;; a child whose current round is uncaptured, foreign, or already closed drops out
         ;; entirely rather than falling back to an older round that names the same pane.
         newest-rounds
         (filter #(and (= caller (:parent-session %))
                       (stream-captured? (stream-state %)) (or (:pane-id %) (headless? %))
                       (nil? (:closed-at %)) (not= "invalid" (:status %))))
         (sort-by :created-at)
         ;; One refusal must not abandon the rest of the sweep, so each child's outcome --
         ;; including a refusal, named in full -- is reported in the array instead.
         (mapv (fn [entry]
                 (try (if (headless? entry) (close-measurement! entry true) (settle-then-close! entry))
                      (catch Exception e {:status "refused" :task (:task entry) :child (:child entry)
                                          :reason (.getMessage e) :detail (ex-data e)})))))))
;; --- retro candidate harvest ----------------------------------------------------------
;; Sixteen `PROCESS` candidates accumulated across six children in one session, tracked only
;; by re-reading six captures -- and they die with the session unless a retro routes them.
;; The ledger already holds every one on its entry's `:envelope`, so this is a read: scope by
;; the caller's own `:parent-session` (the ledger is repo-wide, and another session's
;; testimony is not this retro's input), deduplicate, and keep every source.
;;
;; A candidate two children raised independently is stronger evidence than one that appeared
;; once, so dedup collapses the *text* while keeping the list of children and tasks that
;; raised it rather than the first only. `:truncated` surfaces an entry whose `PROCESS`
;; section overflowed the five-item cap at validation, because that entry's testimony is
;; knowably incomplete.
;;
;; Strictly read-only, by design: it routes nothing, persists nothing, and writes no ledger
;; field. The parent still owns verification, deduplication of *meaning*, approval, and
;; persistence -- this only removes the re-reading.
(defn harvest! []
  (let [caller (or (caller-parent-session) (fail "harvest refused: caller session is unresolvable" {}))
        items (->> (ledger/entries)
                   (filter #(= caller (:parent-session %)))
                   (mapcat (fn [entry]
                             (keep (fn [item]
                                     (when-not (str/blank? (str item))
                                       {:candidate (str/trim (str item)) :child (:child entry) :task (:task entry)
                                        :truncated (boolean (:process-overflow entry))}))
                                   (get-in entry [:envelope :process]))))
                   vec)]
    ;; First-seen order is spawn order, because `ledger/entries` is sorted by `:created-at`.
    (mapv (fn [text]
            (let [sources (filterv #(= text (:candidate %)) items)]
              (cond-> {:candidate text :sources (mapv #(select-keys % [:child :task]) sources)}
                (some :truncated sources) (assoc :truncated true))))
          (distinct (map :candidate items)))))
(defn harvest-text [candidates]
  (if-not (seq candidates)
    "none"
    (str/join "\n"
              (map (fn [{:keys [candidate sources truncated]}]
                     (str "- " candidate
                          " [" (str/join "; " (map #(str (:child %) " " (:task %)) sources)) "]"
                          (when truncated " (source PROCESS section was truncated at five items)")))
                   candidates))))
;; --- orphan cleanup -------------------------------------------------------------------
;; Ownership is absolute and gains no dead-owner exception, so a captured child whose owning
;; session has ended cannot be closed by `close` at all. That left a documented two-step
;; manual recipe -- `agent list`, then `pane close <pane-id>` -- whose second step closes on a
;; recorded pane id alone, which is weaker evidence than any verb here accepts and exactly
;; what the `gone` outcome exists to refuse. This verb is that recipe with `close`'s own live
;; child-and-pane match applied to it, and with the operator supplying the authority the
;; protocol cannot infer: name absence still closes nothing (`gone`), a pane the child no
;; longer occupies is still a refusal, and an unsettled child is still retained.
;;
;; The authority really is the operator's, because "not this session" is not "dead": a
;; concurrently delegating session's captured, unclosed child is indistinguishable from a
;; true orphan here, and no available signal separates them (see section 'Close' in contract.md).
;; So listing is the default, `--close` must be asked for, and the two are one verb
;; precisely so the list is read before the sweep.
;; Closeout fix (P1): root-only, mirroring `continue`'s guard and gated on the identical
;; `:below-root?` predicate. Below root, every sibling and every ancestor session's captured
;; children look equally "foreign" -- a delegated child cannot tell root's own children from
;; a genuine orphan -- so it could otherwise list and, under `--close`, sweep and close any
;; captured, settled sibling whose child name and pane id still match, which is authority
;; only the operator has. Refused before the first ledger read, not merely before `--close`'s
;; mutation: the listing itself leaks that same visibility, and the contract already has the
;; operator take closing authority straight from the list.
;; Every session value and pane a usable `agent list` reports, or nil when the listing is
;; unusable. A recorded owner is either a session value or, when Herdr tracked no session for
;; it, a bare pane id, so both are collected.
(defn- attached-owners []
  (try (when-let [agents (herdr/status! (herdr/selected!) {:scope :agents})]
         (into #{} (mapcat #(remove nil? [(get-in % [:agent_session :value]) (:pane_id %)])) agents))
       (catch Exception _ nil)))
(defn orphans! [opts]
  (when-let [persona (own-persona)]
    (fail "orphans is root-only: a delegated child cannot manage another session's captured children" {:own-persona persona}))
  (let [close? (boolean (one opts :close))
        prune? (boolean (one opts :prune))
        _ (when (and close? prune?)
            (usage-error "orphans takes --close or --prune, not both" {}))
        ;; Closeout fix (P3): refused before the first ledger read for *either* form, not
        ;; only `--close`. The plain listing's candidate filter is `(not= caller
        ;; (:parent-session %))`; with `caller` nil (identity unresolvable even at root --
        ;; e.g. the caller's own `agent get` failed) every entry with a non-nil
        ;; `:parent-session` satisfies that, including root's *own* captured children, so a
        ;; degraded listing would present them as orphans. The contract already has the
        ;; operator take closing authority straight from this list -- annotating the
        ;; degradation was the other admissible fix, but a list an operator might act on by
        ;; reading it (with or without `--close`) should not exist misleadingly.
        caller (or (caller-parent-session) (fail "orphans refused: caller session is unresolvable" {}))
        ;; `--prune` takes the mirror set of the listing/`--close` set: uncaptured rounds
        ;; rather than captured ones. A foreign session's stale entry was previously an
        ;; uncontrolled manual recipe (delete the ledger JSON after eyeballing `agent list`),
        ;; which is the same weak-evidence step `orphans` already replaced for panes.
        ;; A captured measurement has no child pane whose live occupant `--close` could match,
        ;; so the operator's authority alone does not admit one: its execution must be stopped
        ;; and its recorded owner attached to no agent in a usable `agent list`. The listing is
        ;; made only when such a round exists, and an unusable one admits none. Absence proves
        ;; only that the owner is not attached now (see `close`'s ownership comment); that is
        ;; enough here because the close stops nothing and writes only `:closed-at`, and the
        ;; only pane it may close is a monitor still holding its recorded idle shell.
        attached (delay (attached-owners))
        ended-measurement? #(and (:sealed? (stream-state %)) (not (:live? (execution-state %)))
                                 (some-> @attached (contains? (:parent-session %)) not))
        candidates (->> (ledger/entries)
                        newest-rounds
                        (filter #(and (nil? (:closed-at %)) (:parent-session %)
                                      (not= caller (:parent-session %))
                                      (if prune?
                                        (not (stream-captured? (stream-state %)))
                                        (and (stream-captured? (stream-state %))
                                             (if (headless? %) (ended-measurement? %) (:pane-id %))))))
                        (sort-by :created-at)
                        vec)]
    (cond
      prune?
      ;; Ownership is the single condition the operator overrides. Every other part of
      ;; `prune`'s proof applies unchanged, including the final re-validation inside
      ;; `ledger/update!` that refuses capture, publication or a live execution appearing
      ;; during the listing.
      (mapv (fn [entry]
              (let [task (:task entry)]
                (if-let [[message data] (stale-round-refusal entry live-agents)]
                  {:status "refused" :task task :child (:child entry) :reason message :detail data}
                  (do (ledger/update! task
                                      (fn [current]
                                        (cond
                                          (or (:captured-at current) (seq (:published (stream-state current))))
                                          (fail "orphans --prune refused: assignment was captured or published during the liveness check"
                                                {:task task})
                                          (and (headless? current) (execution-stop-refusal current))
                                          (fail "orphans --prune refused: the measurement execution started running during the liveness check"
                                                {:task task})
                                          :else
                                          (assoc current :status "failed" :failure-phase "orphaned"
                                                 :pruned-at (now) :prune-reason (prune-reason current)
                                                 :pruned-by "orphans"))))
                      {:status "pruned" :task task :child (:child entry)
                       :parent-session (:parent-session entry)}))))
            candidates)

      (not close?)
      (mapv #(select-keys % [:task :child :pane-id :tab-id :label :status :captured-at :parent-session]) candidates)

      :else
      ;; One refusal must not abandon the rest of the sweep, exactly as in `close --settled`.
      ;; A measurement's orphan eligibility stands in for ownership, so `close-measurement!`
      ;; skips only its owner check and keeps its capture, execution and monitor guards.
      (mapv (fn [entry]
              (try (if (headless? entry) (close-measurement! entry false) (settle-then-close! entry))
                   (catch Exception e {:status "refused" :task (:task entry) :child (:child entry)
                                       :reason (.getMessage e) :detail (ex-data e)})))
            candidates))))
;; --- explicit teardown: `oh worktree list|remove` (task 4962846f) --------------------
;; Removal takes the checkout and keeps the branch unless `--branch` asks for it (see
;; branch retirement below). `git worktree remove` leaves the branch and its commits
;; intact, so removing a checkout can never destroy committed work. Tip ancestry against the parent's *live* HEAD is reported
;; as information only, never a gate: an "unmerged" gate would need an ancestry predicate
;; against a moving parent ref, and squash or cherry-pick integration never satisfies it,
;; so it would refuse forever after ordinary integration (see the change-record's
;; "Teardown" decision).
;;
;; The hard guards are managed-root containment, dirt, and liveness. Ownership follows `prune!`/`close`'s rule
;; exactly -- both `:parent-session`s non-nil and equal -- so an unresolvable caller owns
;; nothing, and a hand-edited or legacy-format entry whose own `:parent-session` is nil is
;; never granted ownership by a nil-vs-nil coincidence.
;; `caller` is passed explicitly so ownership resolution stays separate from the guard and
;; `worktree-remove!` can refuse an unresolvable caller without granting nil-vs-nil ownership.
(defn- assert-worktree-owned! [verb caller entry]
  (let [task (:task entry) recorded (:parent-session entry)]
    (when-not (and caller recorded (= caller recorded))
      (fail (str verb " refused: caller session does not own this ledger entry") {:task task}))))
;; Resolve every existing ancestor before comparison. A missing checkout is still reported
;; as missing, but a symlink in its ancestry cannot disguise an outside destination.
(defn resolve-worktree-path [path]
  (loop [candidate (fs/normalize (fs/absolutize (fs/path path))) suffix ()]
    (if (fs/exists? candidate)
      (reduce (fn [resolved segment] (fs/path resolved segment))
              (fs/real-path candidate) suffix)
      (recur (fs/parent candidate) (conj suffix (fs/file-name candidate))))))
;; This predicate takes an already-resolved path so later worktree-target interfaces can
;; apply the same containment rule without coupling it to their argument handling.
(defn within-managed-worktree-root? [resolved-path]
  (fs/starts-with? resolved-path (resolve-worktree-path (managed-worktree-root))))
(defn- assert-managed-worktree-path! [task path]
  (let [resolved-path (resolve-worktree-path path)]
    (when-not (within-managed-worktree-root? resolved-path)
      (fail "worktree remove refused: recorded checkout is outside the managed root"
            {:task task :path path :resolved-path (str resolved-path)
             :managed-root (str (resolve-worktree-path (managed-worktree-root)))}))))
(defn- worktree-of [verb entry]
  (or (:worktree entry) (fail (str verb " refused: this task recorded no worktree") {:task (:task entry)})))
;; "References the checkout" reuses `worktree-in-flight?`'s own "genuinely unfinished, not
;; merely unclosed" predicate (see its comment above), scoped by checkout path instead of
;; parent-session: unclosed *and* unsealed. A round whose stream already carries a
;; validated terminal item (COMPLETE/BLOCKED/FAILED) is done with the checkout even before
;; an operator runs `close` on its pane -- closing and tearing down a checkout are
;; independent actions, and coupling removal to `close` would force an ordering neither
;; the design record nor `close`'s own "never touches a checkout" guarantee requires. Once
;; explicitly closed (or `--abandon`ed), a round is never live either, regardless of seal
;; state. `newest-rounds` scopes this to each child's *current* round only, exactly as
;; `close --settled`/`assert-children-discharged!` do, so a superseded continuation round
;; can never wedge removal forever, and a round that failed before it ever claimed a live
;; occupant is already excluded from `newest-rounds` by its own `live-round?` filter --
;; exactly the recovery path task f49a63f5 built for: a checkout that a failed launch
;; retained (see `cleanup-failed-checkout!`) stays removable.
;; A measurement also references its checkout while its owned execution still runs, even once
;; its result is sealed.
(defn- worktree-referenced-by-live-round? [path entries]
  (boolean (some #(and (= path (get-in % [:worktree :path]))
                       (nil? (:closed-at %))
                       (or (not (:sealed? (stream-state %)))
                           (and (headless? %) (:live? (execution-state %)))))
                 (newest-rounds entries))))
;; Every entry naming a given `:child` still carries its lineage's one checkout unchanged
;; (`continue!`'s whitelist), so the *last* entry for a child -- unfiltered, unlike
;; `newest-rounds` -- is the current view of it, including a terminal `failed` round whose
;; checkout was never removed. `newest-rounds`'s own `live-round?` filter would drop that
;; round from the listing entirely, hiding exactly the checkout the recovery path exists
;; to surface.
(defn- newest-entry-per-child [entries]
  (->> entries (group-by :child) vals (map last)))
(defn- unledgered-worktrees [entries]
  (let [recorded (set (keep #(some-> (get-in % [:worktree :path]) resolve-worktree-path) entries))]
    (->> (git-nul (source-cwd) "worktree" "list" "--porcelain" "-z")
         (keep #(when (str/starts-with? % "worktree ") (subs % 9)))
         (filter #(let [resolved (resolve-worktree-path %)]
                    (and (within-managed-worktree-root? resolved) (not (recorded resolved)))))
         sort vec)))

(defn worktree-list!
  ([] (worktree-list! {}))
  ([opts]
   (if (:all opts)
     (binding [*read-only-git?* true]
       ;; ledger/entries ensures its directory, which a read-only listing must not do.
       (if-not (fs/directory? (ledger/directory))
         {:entries [] :unledgered []}
         (let [entries (ledger/entries)]
           {:entries (->> entries newest-entry-per-child (filter :worktree) (sort-by :created-at)
                          (mapv (fn [entry]
                                  (let [rec (reconciliation entry)]
                                    {:task (:task entry) :child (:child entry)
                                     :pane-id (:pane-id entry) :child-session (:child-session entry)
                                     :worktree (:worktree entry) :reconciliation rec
                                     :display (core/worktree-display rec)}))))
            :unledgered (unledgered-worktrees entries)})))
     (let [caller (or (caller-parent-session) (fail "worktree list refused: caller session is unresolvable" {}))]
       (->> (ledger/entries)
            newest-entry-per-child
            (filter #(and (= caller (:parent-session %)) (:worktree %)))
            (sort-by :created-at)
            (mapv (fn [entry]
                    (-> (select-keys entry [:task :child :status])
                        (assoc :worktree (:worktree entry) :reconciliation (reconciliation entry))))))))))
;; `git merge-base --is-ancestor` exits 0 (ancestor) or 1 (not); anything else -- a bad
;; object name, a corrupt repository -- is a real error, never silently read as "not an
;; ancestor".
(defn- ancestor-of-parent-head? [dir tip]
  (let [{:keys [exit err]} @(call-env/process ["git" "merge-base" "--is-ancestor" tip (head-sha dir)] {:dir dir :out :string :err :string})]
    (case (int exit)
      0 true
      1 false
      (fail "git merge-base --is-ancestor failed" {:dir dir :tip tip :exit exit :stderr (str/trim err)}))))
(defn- worktree-lock [dir path]
  (let [records (partition-by empty? (git-nul dir "worktree" "list" "--porcelain" "-z"))
        resolved (resolve-worktree-path path)]
    (some (fn [record]
            (let [header (first record)]
              (when (and (str/starts-with? header "worktree ")
                         (= resolved (resolve-worktree-path (subs header 9))))
                (some #(when (or (= % "locked") (str/starts-with? % "locked ")) %) record))))
          records)))

(defn- unlock-worktree! [dir path]
  (when-let [lock (worktree-lock dir path)]
    (when-not (= lock (str "locked " worktree-lock-reason))
      (fail (str "worktree removal refused: foreign lock: " lock) {:path path :lock lock}))
    (git! dir "worktree" "unlock" path)
    true))

(defn- remove-managed-worktree! [dir path]
  (let [locked? (unlock-worktree! dir path)]
    (try
      (git! dir "worktree" "remove" path)
      (catch Exception e
        (when locked?
          (try (git! dir "worktree" "lock" "--reason" worktree-lock-reason path)
               (catch Exception lock-error
                 (throw (ex-info "worktree removal and re-lock failed" {:path path :lock-error (ex-message lock-error)} e)))))
        (throw e)))))

;; Legacy/unowned module topology has no teardown inventory. Git offers only `--force`,
;; which would also delete submodule commits that exist only in the checkout's own
;; module store. Refuse first, before the unlock, and name what the operator must check.
;; The store keeps the refusal alive after `submodule deinit`, so both are reported.
(defn- submodule-blockers [path]
  (let [initialised (->> (str/split-lines (git! path "submodule" "status" "--recursive"))
                         (remove #(or (str/blank? %) (str/starts-with? % "-")))
                         (mapv str/trim))
        raw (fs/path (git! path "rev-parse" "--git-path" "modules"))
        store (if (fs/absolute? raw) raw (fs/path path raw))
        store (when (fs/exists? store) (str (fs/canonicalize store)))]
    (when (or (seq initialised) store)
      (cond-> {:submodules initialised} store (assoc :module-store store)))))

(defn- module-integration [entry modules]
  (let [root (get-in entry [:worktree :path])]
    (loop [remaining (sort-by #(count (fs/components (:path %))) modules)
           revisions {root {:repository (get-in entry [:worktree :repository]) :revision (head-sha (source-cwd))}}
           results []]
      (if-let [{:keys [parent relative path repository tip] :as module} (first remaining)]
        (let [containing (get revisions parent)
              recorded (when (and (:revision containing)
                                  (repository-has-commit? (:repository containing) (:revision containing)))
                         (some #(when (= relative (:relative %)) (:base %))
                               (recorded-gitlinks (:repository containing) (:revision containing))))
              integrated? (when (and tip recorded (repository-has-commit? repository recorded))
                            (let [{:keys [exit err]} @(call-env/process ["git" "merge-base" "--is-ancestor" tip recorded]
                                                                       {:dir repository :out :string :err :string})]
                              (case (int exit) 0 true 1 false
                                    (fail "module ancestry query failed" {:path path :stderr err :exit exit}))))]
          (recur (rest remaining) (assoc revisions path {:repository repository :revision recorded})
                 (conj results (assoc module :parent-gitlink recorded :result-present-in-parent (boolean integrated?)))))
        results))))

(defn- remove-owned-modules! [entry cleanup?]
  (let [{:keys [path repository]} (:worktree entry)
        owner (or (:module-owner entry) (:task entry))
        modules (assert-module-layout! entry true)]
    (assert-owned-lock! (registered-worktree repository path) path)
    (when (fs/exists? path) (inspect-checkpoint-worktree! entry))
    ;; The entire inventory passes before the first unlock. Recheck each checkout at
    ;; its mutation boundary: an external writer can invalidate an earlier preflight.
    (doseq [module modules]
      (when (or (seq (:dirty module))
                (and cleanup? (or (seq (:ignored module))
                                 (and (:tip module) (not= (:base module) (:tip module))))))
        (fail "module removal refused: checkout contains work" module)))
    (let [results (if cleanup? modules (module-integration entry modules))]
      (doseq [module (module-postorder entry)]
        (let [current (inspect-owned-module! entry module true)]
          (when (or (seq (:dirty current)) (and cleanup? (seq (:ignored current))))
            (fail "module removal refused: checkout changed after preflight" current))
          (save-module! owner (assoc module :state "removing"))
          (when (and (fs/directory? (:repository module))
                     (registered-worktree (:repository module) (:path module)))
            (remove-managed-worktree! (:repository module) (:path module)))
          ;; Git treats a missing gitlink directory as dirt. Its containing checkout
          ;; can be removed normally once an empty directory replaces the removed tree.
          (when (fs/exists? (fs/path (:parent module) ".git"))
            (fs/create-dirs (:path module)))
          (save-module! owner (assoc module :state "removed" :tip (:tip current)))))
      (when (fs/exists? path)
        (inspect-checkpoint-worktree! entry)
        (let [dirty (module-dirty-paths entry path) ignored (ignored-paths path)]
          (when (or (seq dirty) (and cleanup? (seq ignored)))
            (fail "worktree removal refused: checkout changed after module removal" {:path path :dirty dirty :ignored ignored}))))
      results)))

;; --- branch retirement (`worktree remove --branch`) ---------------------------------------
;; Deletion needs proof that no work is lost: the top-level branch only when its work is in
;; the caller's HEAD, and a module branch only when its tip is protected by a retained
;; module ref or is its recorded base. `update-ref -d` with the evaluated tip refuses a
;; branch that moved after the check; it does not check worktrees, so that is done here.
(def ^:private retirable-integrations #{"empty" "ancestor" "content"})
(defn- branch-checkouts
  "Return the worktree paths of the repository at `dir` that have local `branch` checked out."
  [dir branch]
  (let [target (str "branch refs/heads/" branch)]
    (->> (partition-by empty? (git-nul dir "worktree" "list" "--porcelain" "-z"))
         (keep (fn [record] (when (and (str/starts-with? (first record) "worktree ") (some #{target} record))
                              (subs (first record) 9))))
         vec)))
(defn- assert-branch-retirable! [entry path branch base]
  (when-not (str/starts-with? (str branch) "orch/")
    (fail "worktree remove --branch refused: the recorded branch is not a managed orch/* branch" {:task (:task entry) :branch branch}))
  ;; Inside the recorded checkout, HEAD is the branch tip, so any branch reads `ancestor`.
  (when (fs/starts-with? (resolve-worktree-path (source-cwd)) (resolve-worktree-path path))
    (fail "worktree remove --branch refused: the caller is inside the recorded checkout; run it from the checkout that integrates the branch"
          {:task (:task entry) :cwd (source-cwd) :path path}))
  (let [{:keys [integration integration-tip] :as report} (branch-integration (source-cwd) branch base)]
    (when-not (retirable-integrations integration)
      (fail (str "worktree remove --branch refused: branch integration is " integration
                 "; integrate the branch, or delete it explicitly with git")
            (merge {:task (:task entry) :branch branch} report)))
    (when-let [others (seq (remove #(= (resolve-worktree-path %) (resolve-worktree-path path))
                                   (branch-checkouts (source-cwd) branch)))]
      (fail "worktree remove --branch refused: another worktree has the branch checked out"
            {:task (:task entry) :branch branch :checkouts (vec others)}))
    integration-tip))
(defn- delete-branch! [dir branch tip]
  (when-let [checkouts (seq (branch-checkouts dir branch))]
    (fail "branch deletion refused: a worktree has the branch checked out" {:branch branch :checkouts (vec checkouts)}))
  (let [{:keys [exit err]} @(call-env/process ["git" "update-ref" "-d" (str "refs/heads/" branch) tip]
                                             {:dir dir :out :string :err :string})]
    (when-not (zero? exit)
      (fail "branch deletion refused: the branch moved after its integration was evaluated"
            {:branch branch :evaluated-tip tip :stderr (str/trim err)}))))
(defn- module-branch-references [entry {:keys [repository branch]}]
  (vec (for [other (ledger/entries)
             :when (not= (:child other) (:child entry))
             :when (or (= [repository branch] [(get-in other [:worktree :repository]) (get-in other [:worktree :branch])])
                       (some #(= [repository branch] [(:repository %) (:branch %)]) (:modules other)))]
         (:task other))))
(defn- retire-module-branch! [entry module]
  (let [{:keys [repository branch base path]} module
        report {:path path :branch branch}]
    (try
      (let [tip (when (fs/directory? repository) (branch-tip repository branch))
            protected? (fn [] (or (= tip base)
                                  (seq (git! repository "for-each-ref" "--points-at" tip
                                             (str "refs/herdr-orch/" (or (:module-owner entry) (:task entry)) "/")))))]
        (cond
          (nil? tip) (assoc report :status "missing")
          (not (protected?)) (assoc report :status "retained" :reason "unprotected-tip" :tip tip)
          :else
          (let [checkouts (branch-checkouts repository branch)
                references (module-branch-references entry module)]
            (cond
              (seq checkouts) (assoc report :status "retained" :reason "checked-out" :tip tip :checkouts checkouts)
              (seq references) (assoc report :status "retained" :reason "ledger-reference" :tip tip :tasks references)
              :else (do (delete-branch! repository branch tip) (assoc report :status "deleted" :tip tip))))))
      (catch Exception e (assoc report :status "retained" :reason "error" :diagnostic (bounded-diagnostic e))))))

(declare remove-checkout!)
(defn worktree-remove!
  ([task] (worktree-remove! task {}))
  ([task {:keys [branch?]}]
   (when-not task (usage-error "worktree remove requires a full task uuid" {}))
   (let [entry (ledger/read! task)]
     (assert-worktree-owned! "worktree remove" (caller-parent-session) entry)
     (let [{:keys [path branch base]} (worktree-of "worktree remove" entry)]
       (assert-managed-worktree-path! task path)
       (when (worktree-referenced-by-live-round? path (ledger/entries))
         (fail "worktree remove refused: a live round of this session still references the checkout" {:task task :path path}))
       (let [tip (when branch? (assert-branch-retirable! entry path branch base))
             removed (remove-checkout! task entry path branch base)]
         (if-not branch?
           removed
           (do (try (delete-branch! (source-cwd) branch tip)
                    (catch Exception e
                      (fail (str "worktree remove --branch: the checkout is " (:status removed)
                                 " but the branch was kept: " (ex-message e))
                            (merge {:task task :checkout removed} (ex-data e)))))
               (cond-> (assoc removed :branch-retirement {:status "deleted" :branch branch :tip tip})
                 (contains? entry :modules)
                 (assoc :module-branches (mapv #(retire-module-branch! entry %) (owned-modules entry)))))))))))

(defn- remove-checkout! [task entry path branch base]
      (if-not (fs/exists? path)
        (do (if (contains? entry :modules)
              (do (remove-owned-modules! entry false)
                  (when (registered-worktree (get-in entry [:worktree :repository]) path)
                    (remove-managed-worktree! (source-cwd) path)))
              (unlock-worktree! (source-cwd) path))
            {:status "missing" :task task :child (:child entry) :path path :branch branch :base base})
        (let [dirty (if (contains? entry :modules) (module-dirty-paths entry path) (dirty-paths path))
              ignored (ignored-paths path)]
          (when (seq dirty)
            (fail "worktree remove refused: checkout is dirty" {:task task :path path :dirty dirty :ignored ignored}))
          (when-let [blockers (when-not (contains? entry :modules) (submodule-blockers path))]
            (fail (str "worktree remove refused: checkout has submodules; keep any submodule commit that exists only here, "
                       "then run `git -C <path> submodule deinit --all`, delete the module store, and remove again")
                  (merge {:task task :path path} blockers)))
          (let [tip (head-sha path) ancestor? (ancestor-of-parent-head? (source-cwd) tip)
                modules (when (contains? entry :modules) (remove-owned-modules! entry false))]
            (remove-managed-worktree! (source-cwd) path)
            (cond-> {:status "removed" :task task :child (:child entry) :path path :branch branch :base base
                     :tip tip :tip-is-ancestor-of-parent-head ancestor? :ignored ignored}
              (contains? entry :modules) (assoc :modules modules))))))
;; --- failed-launch checkout cleanup --------------------------------------------------
;; A delegated launch that fails before its child takes the assignment leaves nothing to
;; integrate, so a retry should start clean. Only a pristine checkout that this round
;; created qualifies: the path and branch that `--worktree new` derives from this task,
;; inside the managed root, attached to that branch at the recorded base, with no dirty or
;; ignored paths and no live reference. Anything else is retained and reported, never
;; forced, and `worktree list|remove` stays the manual path. The branch is always retained,
;; as for `worktree remove`. A measurement launch is excluded: its supervisor can outlive
;; the failure and still own the checkout.
(def ^:private checkout-cleanup-phases #{"worktree" "split" "rename" "start"})
(defn- failed-checkout-retention [entry]
  (let [{:keys [path branch base]} (:worktree entry)
        task (:task entry)]
    (if-not (and (= path (worktree-checkout-path task))
                 (= branch (core/worktree-branch task))
                 (within-managed-worktree-root? (resolve-worktree-path path)))
      {:status "retained" :reason "not-created-by-round"}
      (let [rec (reconciliation entry)]
        (cond
          ;; Cleanup unlocks a missing registration, so the live-reference guard comes first.
          (= "missing" (:checkout-state rec)) (if (worktree-referenced-by-live-round? path (ledger/entries))
                                                  {:status "retained" :reason "live-reference"}
                                                  {:status "missing"})
          (= "invalid" (:checkout-state rec)) {:status "retained" :reason "invalid" :diagnostic (:diagnostic rec)}
          (not= branch (checkout-branch! path)) {:status "retained" :reason "branch-mismatch"}
          (not= base (:tip rec)) {:status "retained" :reason "committed" :tip (:tip rec)}
          (seq (:dirty rec)) {:status "retained" :reason "dirty" :dirty (:dirty rec)}
          (seq (:ignored rec)) {:status "retained" :reason "ignored" :ignored (:ignored rec)}
          (worktree-referenced-by-live-round? path (ledger/entries)) {:status "retained" :reason "live-reference"})))))
;; Never throws: the launch failure that triggered it is the error the caller must see.
(defn cleanup-failed-checkout! [entry phase]
  (when (and (:worktree entry) (checkout-cleanup-phases (name phase)))
    (let [outcome (try (let [retention (failed-checkout-retention entry)
                             path (get-in entry [:worktree :path])]
                         (if retention
                           (do (when (= "missing" (:status retention))
                                 (unlock-worktree! (source-cwd) path))
                               retention)
                           (do (when (contains? entry :modules) (remove-owned-modules! entry true))
                               (remove-managed-worktree! (source-cwd) path)
                               {:status "removed"})))
                       (catch Exception e {:status "retained" :reason "error" :diagnostic (bounded-diagnostic e)}))]
      (try (ledger/update! (:task entry) assoc :checkout-cleanup outcome) (catch Exception _))
      outcome)))
(defn worktree! [op opts positional]
  ;; A manual arity check, not `require-positionals`: that helper is defined later in
  ;; this file (next to `help-text`), and this dispatcher sits beside `orphans!` above it
  ;; -- referencing it here would fail to compile as an unresolved forward reference.
  (case op
    "list" (do (when (seq positional) (usage-error "worktree list takes no arguments" {:arguments positional})) (worktree-list! opts))
    "remove" (worktree-remove! (first positional) {:branch? (:branch opts)})
    (usage-error "unknown worktree command" {:command op})))
;; --- retention ------------------------------------------------------------------------
;; Nothing retired a captured ledger entry: `prune` only retires an entry proved *stale*, so
;; a captured one lived forever (measured 2026-08-07 in this repository's own assignment root:
;; 32 entries, 5 parent sessions, 127 677 bytes, none removable by any verb).
;;
;; Deletion and the audit trail pull in opposite directions, and the argument settles it
;; rather than a TTL. An old entry is the *only* route to a finished child's transcript --
;; `:child-session` outlives the pane -- and the only thing that makes a task UUID cited in a
;; commit, record, or task body resolve at all; age says nothing about either. So this
;; retires *bulk*, not entries: compaction, and specifically the one field whose size is
;; unbounded. `:envelope :text` is the whole raw result file repeated inside the entry
;; (40 384 of those 127 677 bytes, 32%, and 50% of the `:envelope` maps themselves), while
;; every field that survives is a single line or a capped list -- so a compacted entry is
;; bounded in size where an uncompacted one is not. Entry *count* is deliberately not bounded:
;; that is the audit trail itself.
;;
;; Nothing durable is lost. The dropped text is a duplicate of two things that both survive:
;; the parsed envelope fields beside it (status, summary, findings, process, artifacts, next)
;; and the `RESULT` file it was parsed from, which no verb deletes -- all 32 captured entries'
;; result files were still on disk when this was measured. `collect` never re-returns a
;; consumed item (a fully-consumed round reports `pending`), so post-compaction the raw text
;; is read from those retained item files directly. The one honest caveat is
;; that `RESULT` lives in gitignored scratch (`.tmp/`): an operator who clears that tree loses
;; the raw text for good, while every parsed field on the entry remains. Recorded in
;; contract.md section 'Retention' rather than traded away silently.
;;
;; Age-plus-closed *deletion* was the admissible alternative and is rejected: it retires
;; exactly the entries worth keeping, since the ones old enough to qualify are the ones whose
;; panes and transcripts are already gone and whose UUIDs have had the longest time to be
;; cited somewhere durable.
;;
;; Only a round that is out of play may be compacted -- one carrying `:closed-at`, or a
;; terminal `failed` round -- and only by its owner, under the same both-non-nil
;; `:parent-session` rule `prune` and `close` apply, because a shared assignment root means
;; one session's cleanup must never touch another's state. There is deliberately no automatic
;; sweep on spawn, capture, or session end: retirement is an explicit action, like every other
;; destructive verb here.
(defn- compactable? [entry]
  (and (nil? (:compacted-at entry))
       (or (:closed-at entry) (= "failed" (:status entry)))))
(defn- compacted-entry [entry]
  (cond-> (assoc entry :compacted-at (now))
    (map? (:envelope entry)) (update :envelope dissoc :text)
    (seq (:items entry)) (update :items
                                 #(mapv (fn [item]
                                          (cond-> item
                                            (map? (:envelope item))
                                            (update :envelope dissoc :text)))
                                        %))))
(defn- entry-bytes [entry] (count (json/generate-string entry)))
(defn- compact-entry! [entry]
  (let [task (:task entry) before (entry-bytes entry)]
    ;; The final mutation re-validates the freshest ledger state inside `ledger/update!`,
    ;; mirroring `prune!`'s and `close`'s race re-check: a round reopened by a `continue`, or
    ;; compacted by a concurrent sweep, must refuse rather than be written over.
    (let [updated (ledger/update! task (fn [current]
                                         (when-not (compactable? current)
                                           (fail "compact refused: this round is no longer compactable"
                                                 {:task task :compacted-at (:compacted-at current) :status (:status current)}))
                                         (compacted-entry current)))]
      {:status "compacted" :task task :child (:child updated)
       :reclaimed-bytes (- before (entry-bytes updated)) :compacted-at (:compacted-at updated)})))
(defn- assert-compactable! [entry]
  (let [task (:task entry) caller (caller-parent-session) recorded (:parent-session entry)]
    (when-not (and caller recorded (= caller recorded))
      (fail "compact refused: caller session does not own this ledger entry" {:task task}))
    (when (:compacted-at entry)
      (fail "compact refused: this round is already compacted" {:task task :compacted-at (:compacted-at entry)}))
    (when-not (or (:closed-at entry) (= "failed" (:status entry)))
      (fail "compact refused: this round is still in play; compaction retires a closed or terminal round only"
            {:task task :status (:status entry)}))))
(defn compact! [task opts]
  (let [closed? (boolean (one opts :closed))]
    (when (and closed? task) (usage-error "compact --closed takes no task argument" {:task task}))
    (if-not closed?
      (do (when-not task (usage-error "compact requires a full task uuid, or --closed" {}))
          (let [entry (ledger/read! task)]
            (assert-compactable! entry)
            (compact-entry! entry)))
      (let [caller (or (caller-parent-session) (fail "compact --closed refused: caller session is unresolvable" {}))]
        (->> (ledger/entries)
             (filter #(and (= caller (:parent-session %)) (compactable? %)))
             (sort-by :created-at)
             ;; One failure must not abandon the rest of the sweep, exactly as elsewhere.
             (mapv (fn [entry]
                     (try (compact-entry! entry)
                          (catch Exception e {:status "refused" :task (:task entry) :child (:child entry)
                                              :reason (.getMessage e) :detail (ex-data e)})))))))))
;; --- capture-then-close --------------------------------------------------------------
;; The retain decision needs the published result first, which is why no capture closes --
;; but for an ephemeral scout or reviewer the parent already knows at spawn that it will
;; close, and paying two calls for it was measured six times in one session. `collect
;; --close` is that one call, and it weakens nothing: closure runs through `close-task!`
;; unchanged, so every guard, the settle wait, and all three outcomes apply, and the
;; outcome is reported under its own `:close` key *beside* the capture rather than replacing
;; or degrading it. A refusal is reported in the same shape `close --settled` uses for a
;; per-child refusal, because a loud close failure must never cost the parent the validated
;; result it just captured.
;;
;; Closure is attempted only for a capture carrying a validated envelope status: `pending`
;; and `blocked` captured nothing to close, and an `invalid` capture is excluded for exactly
;; the reason `close --settled` excludes it -- that status means the envelope needs manual
;; intervention, and the pane is what an operator would use to deal with it. Both cases
;; report `skipped` with a reason rather than nothing at all: silence would leave a caller
;; unable to tell a declined closure from one that never ran.
(def ^:private closable-capture-statuses #{"COMPLETE" "BLOCKED" "FAILED"})
(defn- capture-close! [captured]
  (let [task (:task captured) status (:status captured)]
    (if-not (and task (closable-capture-statuses status))
      {:status "skipped" :reason (if (= "invalid" status) "invalid-capture" "nothing-captured") :task task}
      ;; Never `--abandon`: retiring a round without taking its pane is an explicit operator
      ;; decision, not something a capture-time flag may take on the operator's behalf.
      (try (close-task! task {})
           (catch Exception e {:status "refused" :task task :reason (.getMessage e) :detail (ex-data e)})))))
(defn- collect-with-closure! [opts captured]
  (cond-> captured
    (and (one opts :close) (map? captured)) (assoc :close (capture-close! captured))))
;; --- follow-on rounds ---------------------------------------------------------------
;; A settled child keeps its context, so `continue` assigns it another round in place rather
;; than paying for a fresh spawn to rebuild what it already knows. The child stays entirely
;; lifecycle-agnostic: it is never told it was continued or retained, only that it has a new
;; assignment under a new TASK, with the one command it must run written out in full.
;;
;; The prompt carries assignment content and that command -- nothing the CLI could have
;; guaranteed itself. The round's identity is interpolated (never "publish under your new
;; task"), the round's policy decides the WAITING clause mechanically, and `publish!` reads
;; the same policy off the same entry, so prompt wording cannot diverge from behaviour.
;;
;; The revalidation clause is the one instruction that cannot be mechanised: a long
;; residency's real risk is anchoring on its own earlier conclusions, and only the child can
;; re-check them.
(defn continuation-prompt [{:keys [assignment task result waiting-policy worktree kind]}]
  (str "Follow-on round in the role you already hold. Task: " assignment "\n\n"
       "This is a new assignment, not a revision of your last one: Herdr assigned TASK=" task " and RESULT=" result ". "
       "Revalidate every prior finding and every mutable baseline against current source before restating it; a claim you have not re-checked this round does not carry forward. "
       "When finished, publish exactly once with `$HERDR_ORCH_BIN task publish --task " task " --status COMPLETE --summary \"...\"`; do not send result text to the parent PTY. "
       ;; Every publication instruction the round emits must carry `--task`, not only the
       ;; COMPLETE one: a continued child's injected `HERDR_ORCH_TASK` still names its
       ;; original, already-published round, so a bare `--status BLOCKED` cannot publish at
       ;; all -- the failure path would break exactly when it is needed.
       "If you cannot finish — an unrecoverable failure after reasonable retries, or a genuine blocking dependency — publish once with `--task " task " --status BLOCKED` (dependency) or `--task " task " --status FAILED` (unrecoverable), summarising work completed vs remaining; never stop silently or publish a second envelope after recovering. "
       publication-guidance
       (checkpoint-guidance worktree)
       (history-compaction-guidance kind task)
       (waiting-instruction waiting-policy task)))

;; `poke` re-issues the publication instruction to a settled child that finished its work
;; without publishing, or wrote prose to RESULT instead of an envelope. It is the recovery
;; verb for the measured case where a parent otherwise adopts unvalidated pane text or pays
;; twice by respawning. It creates no round, allocates nothing, and touches no pane: the
;; only mutation is the prompt itself, so a refused poke leaves the round exactly as it was.
(defn poke-prompt [task result worktree]
  (str "Your round is not published. Herdr assigned TASK=" task " and RESULT=" result ". "
       "Publish now with `$HERDR_ORCH_BIN task publish --task " task
       " --status COMPLETE --summary \"...\"`, or `--status BLOCKED`/`--status FAILED` if you cannot finish. "
       "A report written to the result path is not a publication: the envelope is the only result the parent reads. "
       publication-guidance
       (checkpoint-guidance worktree)))

;; A round is past recovery once a *terminal* status has been captured for it. Capture alone
;; is the wrong bar, which is the mirror image of `continue` read too literally: an `invalid`
;; capture and a captured `WAITING`-only round are both captured and both still unpublished,
;; and those are two of the three measured cases this verb exists for. Reading the captured
;; records rather than `stream-state`'s `:sealed?` also covers a pre-stream entry, whose head
;; carries `:status` with no `:envelope` beside it.
(defn- terminally-captured? [entry]
  (boolean (some #(core/terminal-status? (:status %)) (captured-items entry))))

;; Apply every ledger and stream guard before the settle wait. Apply them again after it.
;; The settle wait stays outside the child lock because it can last 45 seconds.
;; After the wait, take the child lock and re-read the entry. Keep the lock through the
;; prompt and poke-count update. This serialises the final check-to-prompt gap with `publish`.
(defn- assert-pokeable! [entry entries]
  (let [task (:task entry) child (:child entry)]
    (when (terminally-captured? entry)
      (fail "poke refused: this round already published a terminal envelope"
            {:task task :status (:status entry)}))
    (when-let [items (seq (unconsumed-items entry))]
      (fail "poke refused: an item is published but not captured; collect it before you poke"
            {:task task :items (mapv :item items)}))
    (when (:closed-at entry)
      (fail "poke refused: this child's pane was already closed" {:task task :closed-at (:closed-at entry)}))
    (when-not (= task (:task (newest-round entries child)))
      (fail "poke refused: a newer round exists for this child"
            {:task task :child child :newest (:task (newest-round entries child))}))))

(defn poke! [task]
  (when-not task (usage-error "poke requires a full task uuid" {}))
  (let [entry (ledger/read! task)
        child (:child entry)]
    ;; A measurement has no conversation to prompt; its supervisor alone publishes.
    (when (headless? entry)
      (fail "poke refused: a measurement round has no agent to prompt; its supervisor publishes the result" {:task task}))
    (herdr/preflight!)
    (let [ident (try (parent-identity) (catch Exception _ nil))
          caller (:parent-session ident)
          recorded (:parent-session entry)]
      (when-not (and caller recorded (= caller recorded))
        (fail "poke refused: caller session does not own this ledger entry" {:task task}))
      (assert-pokeable! entry (vec (ledger/entries)))
      ;; Same live evidence bar as `close` and `continue`: name and pane must both match and
      ;; the child must be settled, or the prompt lands in an approval UI instead of a turn.
      (let [{:keys [index]} (settle-and-list! "poke" entry)
            agent (or (get index child) (fail "poke refused: the child is absent from the agent list" {:task task :child child}))]
        (with-child-lock
         child
         (fn []
           (let [current (ledger/read! task)]
             (assert-pokeable! current (vec (ledger/entries)))
             (when-not (= (:pane-id current) (:pane_id agent))
               (fail "poke refused: the recorded pane is not this child's pane"
                     {:task task :child child :recorded (:pane-id current) :observed (:pane_id agent)}))
             (when-not (contains? #{"idle" "done"} (:agent_status agent))
               (fail "poke refused: the child is not settled" {:task task :child child :agent-status (:agent_status agent)}))
             (herdr/prompt-runtime! (herdr/selected!) child (poke-prompt task (:result current) (:worktree current)) {})
             (ledger/update! task update :pokes (fnil inc 0))
             {:status "poked" :task task :child child :pane-id (:pane-id current)
              :pokes (inc (or (:pokes current) 0))})))))))

;; Two locks: this child's own lock outside (so a concurrent `publish` by this child cannot
;; interleave with the re-validation below -- task b96cb5da), and the assignment reservation
;; lock inside (so an explicit existing-target start cannot reserve the same checkout).
;; The child lock is the outer one deliberately: holding the repository-wide reservation lock
;; while waiting on one child's publication would stall every unrelated spawn behind it.
(defn- reserve-continuation! [prior-task child ident caller waiting-policy]
  (with-child-lock child
   (fn []
    (with-assignment-reservation-lock
     (fn []
      (let [entry (ledger/read! prior-task)
            entries (vec (ledger/entries))
            state (stream-state entry)
            newest (newest-round entries child)
            worktree-path (get-in entry [:worktree :path])
            other-entries (remove #(= prior-task (:task %)) entries)]
        ;; Repeat every mutable ledger guard after the settle wait and under the same lock
        ;; used by explicit starts. Whichever contender writes first becomes visible to the
        ;; other's guard before that contender can reserve its own round.
        (when (seq (unconsumed-items entry))
          (fail "continue refused: an item was published during the settle wait"
                {:task prior-task}))
        (when-not (and (stream-captured? state)
                       (not (contains? #{"failed" "invalid"} (:status entry))))
          (fail "continue refused: the prior round changed while settling"
                {:task prior-task :status (:status entry)}))
        (when (:closed-at entry)
          (fail "continue refused: this child's pane was closed while settling"
                {:task prior-task :closed-at (:closed-at entry)}))
        (when-not (= prior-task (:task newest))
          (fail "continue refused: a newer round exists for this child"
                {:task prior-task :child child :newest (:task newest)}))
        (when (and worktree-path
                   (worktree-referenced-by-live-round? worktree-path other-entries))
          (fail "continue refused: another live round references this checkout"
                {:task prior-task :child child :path worktree-path}))
        (let [task (ledger/fresh-task)
              result (ledger/fresh-result task)
              next-entry (merge
                          ;; `:work-root` is lineage identity like `:worktree`: the pane never
                          ;; moves, so every round of this child resolves artifacts against
                          ;; the one value the spawn selected.
                          (select-keys entry
                                       [:child :pane-id :tab-id :label :index :persona :persona-path
                                        :base-persona :traits :trait-sources
                                        :kind :model :model-canonical :model-route :model-args :effort-args
                                        :retro :retro-source :spawns :spawns-source
                                        :timeout :timeout-source :effort :effort-source :placement :shell-pid
                                        :work-root :worktree :modules :module-owner :read-only :scope
                                        :context :execution :role-absent :role-snapshot :fork])
                          {:task task :result result :continues prior-task
                           :parent-session caller :parent-pane (:parent-pane ident)
                           :waiting-policy waiting-policy :status "continuing"
                           :created-at (now)})]
          (ledger/write! next-entry)
          next-entry)))))))

(defn continue! [prior-task opts]
  (when (contains? opts :scope) (usage-error "continue does not accept --scope" {}))
  (when-not prior-task (usage-error "continue requires a full task uuid" {}))
  ;; Root-only, and refused before preflight, ledger allocation, and any pane mutation: a
  ;; delegated child deciding to keep its own children resident is exactly the hidden
  ;; lifecycle this design removes, so a denied continue creates nothing at all.
  (when-let [persona (own-persona)]
    (fail "continue is root-only: a delegated child cannot assign follow-on rounds" {:own-persona persona}))
  (let [assignment (task-text opts)
        waiting-policy (if (one opts :wait) "blocking" "non-blocking")
        entry (ledger/read! prior-task)
        child (:child entry)
        entries (vec (ledger/entries))]
    ;; Each sample is a fresh run of frozen inputs; a follow-on round would change the context.
    (when (headless? entry)
      (fail "continue refused: a measurement round cannot be continued; start a new measurement" {:task prior-task}))
    (herdr/preflight!)
    (let [ident (try (parent-identity) (catch Exception _ nil))
          caller (:parent-session ident)
          recorded (:parent-session entry)]
      (when-not (and caller recorded (= caller recorded))
        (fail "continue refused: caller session does not own this ledger entry" {:task prior-task}))
      ;; A validated envelope, so the parent has actually read a result before deciding to
      ;; continue. `invalid`, `failed`, pruned, and uncaptured entries all fall out of this
      ;; one check; `BLOCKED` is admitted deliberately -- resuming a blocked child needs a
      ;; fresh task anyway, and this is that verb.
      (when-not (and (stream-captured? (stream-state entry))
                     (not (contains? #{"failed" "invalid"} (:status entry))))
        (fail "continue refused: the prior round is not captured with a validated envelope"
              {:task prior-task :status (:status entry)}))
      (when (:closed-at entry)
        (fail "continue refused: this child's pane was already closed" {:task prior-task :closed-at (:closed-at entry)}))
      ;; `live-round?` excludes a terminal `failed` round here for the same reason
      ;; `newest-round` does: a continuation whose prompt threw is retired, not open, and
      ;; must not block the retry that recovers from it.
      (when-let [open (seq (filter #(and (= child (:child %))
                                          (not (stream-captured? (stream-state %)))
                                          (live-round? %))
                                   entries))]
        (fail "continue refused: an uncaptured round already names this child"
              {:task prior-task :child child :open (mapv :task open)}))
      (when-not (= prior-task (:task (newest-round entries child)))
        (fail "continue refused: a newer round exists for this child"
              {:task prior-task :child child :newest (:task (newest-round entries child))}))
      ;; Same live evidence bar as `close`: the name and the pane must both match, and the
      ;; child must be settled -- prompt text delivered to a `blocked` agent lands in its
      ;; approval UI rather than starting a round.
      (let [{:keys [index]} (settle-and-list! "continue" entry)
            agent (or (get index child) (fail "continue refused: the child is absent from the agent list" {:task prior-task :child child}))]
        (when-not (= (:pane-id entry) (:pane_id agent))
          (fail "continue refused: the recorded pane is not this child's pane"
                {:task prior-task :child child :recorded (:pane-id entry) :observed (:pane_id agent)}))
        (when-not (contains? #{"idle" "done"} (:agent_status agent))
          (fail "continue refused: the child is not settled" {:task prior-task :child child :agent-status (:agent_status agent)}))
        ;; Slow settling and every Herdr call stay outside the reservation. The helper
        ;; re-reads and re-validates mutable ledger state, then writes the successor while
        ;; explicit starts are excluded by the same assignment-root lock.
        (let [{:keys [task result worktree kind]}
              (reserve-continuation! prior-task child ident caller waiting-policy)]
          ;; The entry must survive a failed prompt (a failed `agent prompt` may still have
          ;; delivered text, so deleting it could orphan a working child), but it must not
          ;; survive as `continuing`: that status is uncaptured, non-terminal, and newest,
          ;; which refuses `close` and `continue` on both rounds, refuses `prune` while the
          ;; child is live, and stays a `collect --any` candidate forever. Retiring it the
          ;; way `safe-cleanup!` retires a dead spawn makes the round recoverable -- retry
          ;; the `continue`, or `close` the prior round. No pane is touched: unlike a spawn
          ;; failure, the pane here predates this verb and belongs to a healthy child.
          (try
            (herdr/prompt-runtime! (herdr/selected!) child (continuation-prompt {:assignment assignment :task task :result result :waiting-policy waiting-policy :worktree worktree :kind kind}) {})
            (catch Exception e
              (ledger/update! task assoc :status "failed" :failed-at (now) :failure-phase "continue-prompt")
              (throw e)))
          (ledger/update! task assoc :status "prompted" :prompted-at (now))
          (let [written (ledger/read! task)]
            (if (one opts :wait)
              (wait-and-capture! written (round-timeout written opts) true)
              written)))))))
;; Capture candidacy is deliberately narrower than wait candidacy: a round is capturable
;; only with an unconsumed item, while a live unsealed round with no item is still worth
;; polling. Both sets stay session-scoped and exclude terminal spawn failures.
;; `ledger/entries` is sorted by `:created-at`, so poll order is spawn order.
;; `parent-session` is a loop invariant, so it is checked by the caller rather than per
;; entry: an unresolvable caller identity must not slurp and parse every ledger file for a
;; guaranteed-empty result.
(defn- stream-snapshot [entries parent-session]
  (->> entries
       (filter #(= parent-session (:parent-session %)))
       (mapv #(assoc % :stream-state (stream-state* %)))))
(defn- any-candidates [snapshot]
  (vec (filter #(and (seq (unconsumed-stream-items (:stream-state %)))
                     (not= "failed" (:status %)))
               snapshot)))
(defn- wait-candidates [snapshot]
  (vec (filter #(and (not= "failed" (:status %))
                     (nil? (:closed-at %))
                     (not (:sealed? (:stream-state %))))
               snapshot)))
(defn- capture-first [candidates]
  (some (fn [entry]
          (when-let [parsed (capture! entry (:stream-state entry))]
            [entry parsed]))
        candidates))
(defn- remaining-candidates [candidates captured-entry parsed]
  (count (filter (fn [entry]
                   (let [items (unconsumed-stream-items (:stream-state entry))]
                     (if (= (:task entry) (:task captured-entry))
                       (some #(not= (:item parsed) (:item %)) items)
                       (seq items))))
                 candidates)))
;; One `agent list` per tick classifies every candidate's liveness, instead of one
;; `agent get` per child. `nil` means the listing itself failed: liveness is unknown, so
;; neither short-circuit may fire and the loop keeps polling to its budget. Agents are
;; indexed by `name` (the ledger's `:child`), which Herdr clears when an agent exits —
;; exactly the vanished case. Deliberately no `pane_id` fallback: a real listing contains
;; nameless entries for manually started agents, so falling back to the pane would keep an
;; exited child "live" forever and make `no-live-children` unreachable.
;; `when-let` on the raw listing matters: `(into {} … nil)` would yield a truthy `{}` and
;; silently classify every candidate as vanished on an exit-0 payload with no `agents` key.
;; A genuine empty listing is `[]`, which is truthy, so zero live agents still short-circuits.
(defn live-agents []
  (try (when-let [agents (herdr/status! (herdr/selected!) {:scope :agents})]
         (into {} (keep #(when-let [name (:name %)] [name %])) agents))
       (catch Exception _ nil)))
;; `agent wait` takes a single target, so N children cannot be awaited in one call:
;; `--any` polls result files each tick instead of blocking in `herdr/wait!`, sleeping
;; `min(poll-interval, remaining-budget)` so the total timeout is never overshot by a
;; full interval. Candidates are same-session by construction, so a capture is always
;; owned and `capture!`/`finish-capture!` are reused unchanged. No pane is closed here, or
;; on any other capture path: the fan-in's whole cost is bounded by its own poll budget.
(defn collect-any! [opts]
  (let [session (try (:parent-session (parent-identity)) (catch Exception _ nil))
        ;; Without `--wait` the budget is zero: one poll, then the same `timeout` outcome.
        deadline (+ (System/currentTimeMillis)
                    (if (one opts :wait) (round-timeout nil opts) 0))]
    ;; Distinct from `no-candidates`: nothing can be scoped without a caller identity, and
    ;; reporting an empty fan-out would hide the misconfiguration. Non-final, like every
    ;; other `pending`, and non-throwing to match `collect`, which never runs `preflight!`.
    (if-not session
      {:status "pending" :reason "unknown-caller"}
      (loop []
        (let [entries (ledger/entries)
              ;; Preserve the no-entry fast path: nothing can be a candidate until this
              ;; session owns an entry, so no liveness subprocess is useful yet.
              scoped? (some #(= session (:parent-session %)) entries)]
          (if-not scoped?
            {:status "pending" :reason "no-candidates"}
            ;; `agent list` and the headless execution reads are the liveness boundary. The one
            ;; snapshot taken immediately afterward carries both candidate sets and capture
            ;; decisions for this tick, so a child or supervisor that publishes and exits
            ;; after its liveness read has its item in that snapshot.
            (let [index (live-agents)
                  headless-live (into #{} (comp (filter #(and (= session (:parent-session %)) (headless? %)
                                                              (not= "failed" (:status %)) (nil? (:closed-at %))))
                                                (filter #(:live? (execution-state %)))
                                                (map :task))
                                      entries)
                  snapshot (stream-snapshot entries session)
                  candidates (any-candidates snapshot)
                  waiters (wait-candidates snapshot)
                  captured (fn [[entry parsed]]
                             (with-reconciliation entry
                               (assoc (finish-capture! entry parsed true)
                                      :remaining (remaining-candidates candidates entry parsed))))]
              (if (and (empty? candidates) (empty? waiters))
                {:status "pending" :reason "no-candidates"}
                (if-let [hit (capture-first candidates)]
                  (captured hit)
                  (let [live (when index (filterv #(if (headless? %) (contains? headless-live (:task %)) (contains? index (:child %))) waiters))
                        blocked (when index
                                  (filterv #(= "blocked" (:agent_status (get index (:child %)))) live))]
                    (cond
                      (and index (empty? live)) {:status "pending" :reason "no-live-children"}
                      (and index (seq live) (= (count live) (count blocked)))
                      {:status "blocked" :tasks (mapv :task blocked)}
                      :else (let [remaining (- deadline (System/currentTimeMillis))]
                              (if (<= remaining 0)
                                {:status "pending" :reason "timeout"}
                                (do (Thread/sleep (min (poll-interval-ms) remaining))
                                    (recur))))))))))))
)))
;; `agent!` is made unconditionally regardless of whether `:child-session` is already
;; recorded, so gating `record-session!` on its absence discarded an observation this call
;; already paid for, for free -- see `finish-capture!`'s identical fix.
(defn- live-interactive [entry]
  (let [agent (try (herdr/status! (herdr/selected!) {:scope :agent :target (:child entry)}) (catch Exception _ nil))
        entry (or (record-session! (:task entry) (:agent_session agent)) entry)]
    (with-reconciliation entry (assoc entry :live-agent agent
                                      :context (core/entry-context entry) :execution (core/entry-execution entry)))))
;; A measurement reports its execution from process identity and its monitor separately: a
;; closed or replaced monitor says nothing about the execution, and no agent is probed.
(defn- live-headless [entry]
  (with-reconciliation entry
    (cond-> (assoc entry :context (core/entry-context entry) :execution "headless" :execution-state (execution-state entry))
      (:monitor entry) (assoc-in [:monitor :live?] (pane-alive? (get-in entry [:monitor :pane-id]))))))
(defn live [entry]
  (if (headless? entry) (live-headless entry) (live-interactive entry)))
;; --- agent-facing output shaping ----------------------------------------------------
;; Two independent knobs on the read verbs (`collect`, `status`, `list`, `harvest`), because
;; the parent pays for every byte of them and both defaults were wrong for an agent reader.
;; `--format text` renders the acted-on fields as lines instead of JSON, and the raw
;; envelope `text` -- a byte-for-byte repeat of the parsed fields sitting beside them, and
;; the single largest field in a capture -- becomes opt-in behind `--raw` instead of always
;; present. Nothing durable is discarded by opting out: the blob stays on the ledger entry,
;; the `RESULT` file it was parsed from is never deleted, and `--raw` reproduces it verbatim.
(def output-formats #{"json" "text"})
(defn output-format [opts]
  (let [value (or (one opts :format) "json")]
    (when-not (output-formats value) (usage-error "--format must be json or text" {:format value}))
    value))
;; Drops the duplicate blob wherever a read verb can carry it: at the top level of a
;; capture (`core/parse-envelope`'s `:text`) and nested under a ledger entry's `:envelope`.
(defn- without-raw-text [value]
  (cond
    (sequential? value) (mapv without-raw-text value)
    (map? value) (cond-> (dissoc value :text)
                   (map? (:envelope value)) (update :envelope dissoc :text))
    :else value))
(defn- text-field [label value]
  (when-not (str/blank? (str value)) (str label ": " value)))
(defn- text-list [label items]
  (when (seq items) (str label ":\n" (str/join "\n" (map #(str "- " %) items)))))
(defn- text-lines [& parts] (str/join "\n" (remove nil? parts)))
;; A capture and its non-final outcomes (`pending`, `blocked`, `invalid`) alike: the fields a
;; parent acts on, in envelope order. Existence-validated `:artifact-links` are preferred
;; over the declared paths, exactly as the JSON form's weighting does. TERMINAL renders the
;; JSON `:terminal?` (closeout finding: the acceptance criterion "the capture result states
;; terminality explicitly" was met for JSON only), so a WAITING capture is unambiguously
;; non-final in this rendering too.
(defn capture-text [result]
  (text-lines (text-field "STATUS" (:status result))
              (text-field "TERMINAL" (:terminal? result))
              (text-field "TASK" (:task result))
              (text-field "CHILD" (:child result))
              (text-field "REASON" (:reason result))
              (text-field "OWNERSHIP" (:ownership result))
              (text-field "SUMMARY" (:summary result))
              (text-field "CHECKPOINT" (:checkpoint result))
              (text-list "ARTIFACTS" (or (:artifact-links result) (:artifacts result)))
              (text-list "FINDINGS" (:findings result))
              (text-field "NEXT" (:next result))
              (text-list "PROCESS" (:process result))
              (text-field "REMAINING" (:remaining result))
              (text-field "CLOSE" (some-> (:close result) :status))))
;; One tab-separated line per entry: the task id first because it is the only field a
;; caller can act on, then the five the assignment names. Deliberately not the whole entry
;; -- `--full` retains the complete JSON view without making routine listings carry
;; every historical envelope.
(defn entry-text [entry]
  (str/join "\t" [(:task entry) (:child entry) (or (:pane-id entry) "-") (:status entry)
                  (if (:captured-at entry) "captured" "uncaptured")
                  (if (:closed-at entry) "closed" "open")]))
;; "none", never an empty string: an empty rendering is indistinguishable from a failed one.
(defn entries-text [entries] (if (seq entries) (str/join "\n" (map entry-text entries)) "none"))
(defn ledger-text [value] (if (sequential? value) (entries-text value) (entry-text value)))
(defn present [opts value render]
  (let [format (output-format opts)
        value (cond-> value (not (one opts :raw)) without-raw-text)]
    (if (= "text" format) (render value) value)))
;; `--help` is the documented non-JSON exception: it prints usage and exits 0 for any
;; command, so `oh task run --help` never returns "option requires a value".
(defn help-request? [group op args]
  (let [flags (boolean-flags-for group op)]
    (boolean (or (#{"--help" "-h" "help"} group)
                 ;; Mirror option-map's consumption so opaque assignment text that happens
                 ;; to be `--help` is never mistaken for a help request.
                 (loop [xs (cons op args)]
                   (when-let [x (first xs)]
                     (cond (#{"--help" "-h"} x) true
                           (flags x) (recur (next xs))
                           (str/starts-with? x "--") (recur (nnext xs))
                           :else (recur (next xs)))))))))
;; Per-command signatures. The global `usage` lists which commands exist; this lists how
;; to call one, because a group listing cannot show positional arity and a caller who
;; guesses wrong pays a failed invocation. Keep each line true to the `require-positionals`
;; arity and flag reads in the handler directly below it.
(def signatures
  {"pane" ["split [--pane PANE] [--direction right|down] [--cwd DIR] [--env KEY=VALUE]* [--focus]"
           "run <pane> <command>"
           "read <pane> [--source visible|recent|recent-unwrapped|detection] [--lines N] [--format text|ansi]"
           "wait-output <pane> (--match TEXT | --regex PATTERN) [--source S] [--lines N] [--timeout MS] [--raw]"
           "send-text <pane> <text>"
           "send-keys <pane> <key> [<key>...]"
           "close <pane>"
           "list [--workspace ID]"
           "current"
           "get <pane>"
           "layout <pane>"
           "rename <pane> <label>"]
   "tab" ["create [--workspace ID] [--cwd DIR] [--label TEXT] [--env KEY=VALUE]* [--focus]"
          "list [--workspace ID]"
          "focus <tab>"]
   "ws" ["create [--cwd DIR] [--label TEXT] [--env KEY=VALUE]* [--focus]"
         "list"
         "focus <workspace>"]
   "agent" ["start <name> --kind KIND --pane PANE [--native ARG]*"
            "prompt <target> <text> [--wait [--until STATE]* [--timeout MS]]"
            "wait <target> [--timeout MS] [--until STATE]*"
            "read <target> [--source S] [--lines N] [--format text|ansi]"
            "send-keys <target> <key> [<key>...]"
            "focus <target>"
            "rename <target> (<name> | --clear)"
            "list"
            "get <target>"]
   "task" ["run [<persona>] (--task TEXT | --task-file PATH | stdin) [--context fresh|fork|measurement] [--measurement-config PATH] [--model MODEL] [--effort LEVEL] [--timeout MS] [--tab] [--split (measurement only)] [--spawns NAMES|none] [--retro|--no-retro] [--trait NAME]* [--prompt-extra TEXT] [--print-prompt] [--worktree <path>|new] [--scope PATH]*"
           "start [<persona>] (--task TEXT | --task-file PATH | stdin) [same options as run]"
           "collect <full-task-uuid> [--wait] [--timeout MS] [--close] [--format json|text] [--raw]"
           "collect --any [--wait] [--timeout MS] [--close] [--format json|text] [--raw]"
           "status [--include-failed] [--full] [--format json|text] [--raw]"
           "status <full-task-uuid> [--format json|text] [--raw]"
           "list [--include-failed] [--full] [--format json|text] [--raw]"
           "publish --status COMPLETE|BLOCKED|FAILED|WAITING --summary TEXT [--artifact RELATIVE-PATH]* [--finding TEXT]* [--next TEXT] [--process TEXT]* [--from-file PATH] [--task UUID] [--notify-timeout MS]"
           "notify-detached --spec PATH"
           "prune <full-task-uuid>"
           "poke <full-task-uuid>"
           "continue <full-task-uuid> (--task TEXT | --task-file PATH | stdin) [--wait] [--timeout MS]"
           "close <full-task-uuid> [--abandon]"
           "close --settled"
           "orphans [--close | --prune]"
           "compact <full-task-uuid>"
           "compact --closed"
           "harvest [--format json|text]"]
   "worktree" ["list [--all] [--format json]"
               "remove <full-task-uuid> [--branch]"]
   "spawn" ["spawn \"<shell command>\""]
   "roster" ["roster [--format json|markdown|org] [--section all|personas|traits|models|workflows] [--detail]"]
   "route" ["route --request PATH [--cached-only]"]
   "usage" ["usage [--provider NAME]* [--harness pi|claude|codex] [--fresh] [--format json|markdown|text|status] [--detail]"]})
;; Derived from the signatures above rather than restated, so help and validation cannot
;; disagree. Flat on purpose: it exists to catch typos, and per-group scoping would
;; reintroduce a second list to keep in step. Boolean-ness is *not* derivable here
;; (`[--format text|ansi]` reads the same as a value-less flag), so `boolean-flags` stays.
(def known-options
  (set (map #(keyword (subs % 2)) (re-seq #"--[a-z][a-z0-9-]*" (str/join " " (mapcat val signatures))))))
(defn help-text
  "Global usage, one group's signatures, or a single command's signature."
  [group op]
  (if-let [lines (and group (signatures group))]
    (let [prefix (if (#{"spawn" "roster" "usage" "route"} group) "oh " (str "oh " group " "))
          matching (when (and op (not (str/starts-with? op "-")))
                     (seq (filter #(or (= op (first (str/split % #" ")))
                                       ;; `spawn`'s only signature repeats the group name.
                                       (= group "spawn"))
                                  lines)))]
      (str/join "\n" (map #(str prefix %) (or matching lines))))
    usage))
(defn require-positionals [items n description]
  (when-not (= n (count items))
    (usage-error (str description " requires " n " argument" (when (not= n 1) "s"))
          {:arguments items}))
  items)
(defn parse-env [values]
  (into {}
        (map (fn [value]
               (let [[key val] (str/split value #"=" 2)]
                 (when (or (str/blank? key) (nil? val))
                   (usage-error "--env must be KEY=VALUE" {:value value}))
                 [key val])))
        values))
(defn current-cwd [] (call-env/cwd))
(defn raw-pane! [op opts positional]
  (case op
    ;; An explicit `--pane` is the split's source *and* the pane whose geometry infers an
    ;; omitted direction. `--focus` is honoured here only; delegation never passes it.
    "split" (let [pane (one opts :pane)]
              (herdr/raw :split! {:pane pane :direction (or (one opts :direction) (core/direction (herdr/raw :caller-rect! pane)))
                             :cwd (or (one opts :cwd) (current-cwd)) :env (parse-env (all opts :env)) :focus (boolean (one opts :focus))}))
    "run" (let [[pane command] (require-positionals positional 2 "pane run")] (herdr/raw :pane-run! pane command))
    "read" (let [[pane] (require-positionals positional 1 "pane read")] (herdr/raw :pane-read! pane {:source (one opts :source) :lines (one opts :lines) :format (one opts :format)}))
    "wait-output" (let [[pane] (require-positionals positional 1 "pane wait-output")
                         match (one opts :match) regex (one opts :regex)]
                     (when (= (boolean match) (boolean regex))
                       (usage-error "pane wait-output requires exactly one of --match or --regex" {}))
                     (herdr/raw :pane-wait-output! pane (assoc {:source (one opts :source) :lines (one opts :lines) :timeout (one opts :timeout) :raw (one opts :raw)} (if regex :regex :match) (or regex match))))
    "send-text" (let [[pane text] (require-positionals positional 2 "pane send-text")] (herdr/raw :pane-send-text! pane text))
    "send-keys" (let [[pane & keys] positional]
                  (when (or (nil? pane) (empty? keys)) (usage-error "pane send-keys requires a pane and at least one key" {}))
                  (herdr/raw :pane-send-keys! pane keys))
    "close" (let [[pane] (require-positionals positional 1 "pane close")] (herdr/raw :close! pane))
    "list" (do (require-positionals positional 0 "pane list")
                 (let [items (herdr/raw :pane-list! (one opts :workspace))]
                   (herdr/raw :render-panes items (:pane_id (herdr/raw :current-pane!)))))
    "current" (do (require-positionals positional 0 "pane current") (herdr/raw :current-pane!))
    "get" (let [[pane] (require-positionals positional 1 "pane get")] (herdr/raw :pane! pane))
    "layout" (let [[pane] (require-positionals positional 1 "pane layout")] (herdr/raw :pane-layout! pane))
    "rename" (let [[pane label] (require-positionals positional 2 "pane rename")] (herdr/raw :rename! pane label))
    (usage-error "unknown pane command" {:command op})))
(defn raw-tab! [op opts positional]
  (case op
    "create" (do (require-positionals positional 0 "tab create")
                  (herdr/raw :tab-create! {:workspace (one opts :workspace) :cwd (or (one opts :cwd) (current-cwd))
                                      :label (one opts :label) :env (parse-env (all opts :env)) :focus (boolean (one opts :focus))}))
    "list" (do (require-positionals positional 0 "tab list") (herdr/raw :tab-list! (one opts :workspace)))
    "focus" (let [[tab] (require-positionals positional 1 "tab focus")] (herdr/raw :tab-focus! tab))
    (usage-error "unknown tab command" {:command op})))
(defn raw-workspace! [op opts positional]
  (case op
    "create" (do (require-positionals positional 0 "ws create")
                  (herdr/raw :workspace-create! {:cwd (or (one opts :cwd) (current-cwd)) :label (one opts :label)
                                            :env (parse-env (all opts :env)) :focus (boolean (one opts :focus))}))
    "list" (do (require-positionals positional 0 "ws list") (herdr/raw :workspace-list!))
    "focus" (let [[workspace] (require-positionals positional 1 "ws focus")] (herdr/raw :workspace-focus! workspace))
    (usage-error "unknown ws command" {:command op})))
(defn raw-agent! [op opts positional]
  (case op
    ;; The kind is validated as nonblank only: installed Herdr owns the kind set, and a
    ;; local allow-list would refuse a kind the runtime accepts (`qwen`, `letta`, `muse`).
    "start" (let [[name] (require-positionals positional 1 "agent start") kind (one opts :kind) pane (or (one opts :pane) (usage-error "agent start requires --pane" {}))]
              (when (str/blank? kind) (usage-error "agent start requires a nonblank --kind" {:kind kind}))
              (herdr/launch! (herdr/selected!) {:name name :kind kind :pane pane :native-args (:native opts)}))
    ;; `--until`/`--timeout` are wait-only: without `--wait` they are refused rather than
    ;; silently dropped or silently promoted into a wait the caller did not ask for.
    "prompt" (let [[target text] (require-positionals positional 2 "agent prompt")
                   wait? (boolean (one opts :wait)) until (all opts :until) timeout (one opts :timeout)]
               (when (and (not wait?) (or (seq until) timeout))
                 (usage-error "agent prompt --until and --timeout require --wait" {:until until :timeout timeout}))
               (herdr/prompt-runtime! (herdr/selected!) target text {:wait wait? :until until :timeout (some->> timeout (core/timeout-value! "--timeout" nil))}))
    "wait" (let [[target] (require-positionals positional 1 "agent wait")] (herdr/wait-runtime! (herdr/selected!) target (Long/parseLong (or (one opts :timeout) "600000")) (all opts :until)))
    "read" (let [[target] (require-positionals positional 1 "agent read")] (herdr/read-runtime! (herdr/selected!) target {:source (one opts :source) :lines (one opts :lines) :format (one opts :format)}))
    "send-keys" (let [[target & keys] positional]
                  (when (or (nil? target) (empty? keys)) (usage-error "agent send-keys requires a target and at least one key" {}))
                  (herdr/raw :agent-send-keys! target keys))
    "focus" (let [[target] (require-positionals positional 1 "agent focus")] (herdr/raw :agent-focus! target))
    "rename" (let [[target name] positional clear? (boolean (one opts :clear))]
               (when (or (nil? target) (and (not clear?) (nil? name)) (and clear? name))
                 (usage-error "agent rename requires <target> <name> or <target> --clear" {}))
               (herdr/raw :agent-rename! target name clear?))
    "list" (do (require-positionals positional 0 "agent list") (herdr/raw :render-agents (herdr/raw :agents)))
    "get" (let [[target] (require-positionals positional 1 "agent get")] (herdr/status! (herdr/selected!) {:scope :agent :target target}))
    (usage-error "unknown agent command" {:command op})))
(defn- listing-entries [opts]
  (let [entries (ledger/entries)]
    (if (one opts :include-failed)
      entries
      (filterv #(not= "failed" (:status %)) entries))))

(defn- compact-list-entry [entry]
  {:task (:task entry) :child (:child entry) :pane-id (:pane-id entry)
   :status (:status entry) :captured-at (:captured-at entry)
   :summary (get-in entry [:envelope :summary])})

(defn- task-listing [opts]
  (let [format (output-format opts)
        entries (listing-entries opts)
        full? (or (one opts :full) (one opts :raw) (= "text" format))
        value (if full? (mapv live entries) (mapv compact-list-entry entries))
        output (present opts value entries-text)]
    (if (string? output)
      output
      (with-meta output (cond-> {:counts (frequencies (map :status entries))}
                          (seq entries) (assoc :help ["oh task status <full-task-uuid>"]))))))

(defn- home-view []
  (let [root (ledger/assignment-root)
        directory (fs/path root ".tmp" "herdr-orch" "ledger")
        pane (some-> (:parent-pane (herdr/identity! (herdr/selected!) {:local? true})) str/trim not-empty)
        entries (if (fs/directory? directory)
                  (->> (fs/glob directory "*.json")
                       (map #(json/parse-string (slurp (str %)) true))
                       (filter #(and (not= "failed" (:status %))
                                     (or (nil? pane) (= pane (:parent-pane %)) (= pane (:pane-id %)))))
                       (sort-by (juxt :created-at :task))
                       reverse vec)
                  [])
        limit 10
        shown (mapv #(update (compact-list-entry %) :summary
                             (fn [s] (when s (if (< 240 (count s)) (str (subs s 0 237) "...") s))))
                    (take limit entries))]
    (with-meta
      {:bin (launcher-bin) :description "Inspect and delegate coding-agent assignments"
       :root root :scope (if pane "caller-pane" "assignment-root") :pane-id pane
       :state (cond (not (fs/directory? directory)) "no-ledger"
                    (empty? entries) "no-assignments" :else "recorded")
       :count (count entries) :shown (count shown) :limit limit
       :truncated (< limit (count entries)) :tasks shown}
      {:counts (frequencies (map :status entries))
       :help (cond-> ["oh task status <full-task-uuid>" "oh --help"]
               (< limit (count entries)) (conj "oh task list"))})))

(defn- collection-hint [value]
  (if (and (map? value) (:task value)
           (#{"pending" "WAITING" "prompted"} (:status value)))
    (vary-meta value assoc :help ["oh task collect <full-task-uuid> --wait"])
    value))

(defn task! [op opts positional]
  (case op
    "run" (let [entry (spawn! (first positional) opts "blocking")]
            (if (:preview entry) entry (collection-hint (wait-and-capture! entry (round-timeout entry opts) true))))
    "start" (collection-hint (spawn! (first positional) opts "non-blocking"))
    "collect" (let [any? (boolean (one opts :any))]
                (when (and any? (first positional)) (usage-error "collect --any takes no task argument" {:task (first positional)}))
                (collection-hint (present opts (collect-with-closure! opts (if any? (collect-any! opts) (collect! (first positional) opts))) capture-text)))
    "status" (let [task (first positional)]
               (when (and task (one opts :include-failed))
                 (usage-error "--include-failed is only valid without a task ID" {:task task}))
               (if task
                 (present opts (live (ledger/read! task)) ledger-text)
                 (task-listing opts)))
    "list" (task-listing opts)
    "publish" (publish! opts)
    "notify-detached" (notify-detached! opts)
    "prune" (prune! (first positional))
    "poke" (poke! (first positional))
    "continue" (continue! (first positional) opts)
    "orphans" (do (require-positionals positional 0 "task orphans") (orphans! opts))
    "compact" (compact! (first positional) opts)
    "harvest" (do (require-positionals positional 0 "task harvest") (present opts (harvest!) harvest-text))
    "close" (let [settled? (boolean (one opts :settled))]
              (when (and settled? (first positional)) (usage-error "close --settled takes no task argument" {:task (first positional)}))
              ;; Never silently ignored: a sweep that abandoned panes in bulk is authority
              ;; nobody asked for, and an accepted-but-dropped flag reads as though it acted.
              (when (and settled? (one opts :abandon))
                (usage-error "close --settled does not take --abandon; abandon one round at a time" {}))
              (if settled? (close-settled!) (close-task! (first positional) opts)))
    (usage-error "unknown task command" {:command op})))
;; --- roster -------------------------------------------------------------------------
;; Persona fields come from the spawn resolvers so discovery cannot disagree with a spawn.
;; Workflow entries are ordinary skill metadata, not spawn policy. A persona that fails
;; composition is listed with its error instead
;; of failing the whole listing: one broken override must not hide the rest of the roster.
;; Never contacts Herdr, so it needs neither `HERDR_ENV` nor a running server.
(def layer-names ["project" "home" "packaged"])
(defn- roster-persona [config directories persona]
  (let [path (core/resolve-persona (fn [p] (fs/exists? p)) directories persona)
        source (some (fn [[s d]] (when (= path (str d "/" persona ".md")) s)) (map vector layer-names directories))
        entry {:name persona :source source :path path}]
    (try
      (let [text (slurp path)
            {:keys [frontmatter traits base-persona]} (trait-interpolation persona path text [])
            model (:model frontmatter)]
        (cond-> (assoc entry
                       ;; `description` is never inherited through `extends`.
                       :description (:description (core/parse-frontmatter text))
                       :model model
                       ;; A pool has no single canonical ID; the router picks one at spawn.
                       :model-canonical (when-not (core/pool? config model) (some->> model (core/canonical-model config)))
                       :kind (:kind frontmatter)
                       :spawns (:spawns (core/resolve-spawns {:persona persona :frontmatter frontmatter
                                                              :resolve-persona #(core/resolve-persona (fn [p] (fs/exists? p)) directories %)}))
                       :traits traits
                       :retro (:retro (retro-policy persona {} frontmatter))
                       :timeout (:timeout (timeout-policy persona {} frontmatter)))
          base-persona (assoc :extends base-persona)))
      (catch Exception e (assoc entry :error (.getMessage e))))))
;; A layer offers `<name>.md` and `<name>/prompt.md`, the two candidate shapes the resolver
;; probes. A directory without `prompt.md` (a gate-only probe directory) is not a trait, and a
;; name outside the token grammar can never be selected, so neither is listed.
(defn- layer-trait-names [{:keys [directory]}]
  (if (fs/directory? directory)
    (keep (fn [p]
            (let [file-name (str (fs/file-name p))]
              (cond (and (fs/regular-file? p) (str/ends-with? file-name ".md")) (str (fs/strip-ext file-name))
                    (fs/regular-file? (fs/path p "prompt.md")) file-name)))
          (fs/list-dir directory))
    []))
(defn- roster-traits [personas]
  (let [directories (trait-directories)]
    (->> directories
         (mapcat layer-trait-names)
         (filter traits/tokenizable-name?)
         distinct sort
         (keep #(traits/resolve-trait (fn [p] (fs/exists? p)) directories %))
         (mapv (fn [{:keys [trait source path]}]
                 {:name trait :source source :path path
                  :description (try (:description (core/parse-frontmatter (slurp path))) (catch Exception _ nil))
                  :selected-by (vec (keep #(when (some #{trait} (:traits %)) (:name %)) personas))})))))
;; One row per canonical ID, carrying every string alias that names it and its per-kind
;; spellings. Shortest alias first, so a short name such as `opus` leads its row. A pool
;; names no single ID: `roster-pools` lists its ranked candidates instead, and each
;; candidate's canonical ID still gets a row.
(defn- roster-models [config]
  (let [string-aliases (:aliases config)
        by-canonical (group-by val string-aliases)
        candidates (mapcat #(map (comp (partial core/canonical-model config) :model) (:models %)) (vals (:pools config)))]
    (mapv (fn [id] {:canonical id
                    :aliases (vec (sort-by (juxt count identity) (map key (by-canonical id))))
                    :kinds (into (sorted-map) (get-in config [:models id]))})
          (sort (distinct (concat (keys (:models config)) (vals string-aliases) candidates))))))
;; One entry per pool: ranked pools first by rank, then unranked pools by name. Candidates
;; lowest rank first and in config order within a rank.
(defn- roster-pools [config]
  (vec (for [[pool {:keys [rank models]}] (sort-by (fn [[k v]] [(nil? (:rank v)) (:rank v) k]) (:pools config))
             :let [candidates models]]
         {:pool pool :rank rank
          :candidates (mapv (fn [{:keys [model rank]}]
                              (let [canonical (core/canonical-model config model)]
                                {:rank rank :model model :canonical canonical :provider (core/provider-prefix canonical)}))
                            (sort-by :rank candidates))})))
(defn roster-listing []
  (let [merged (config)
        directories (persona-directories)
        personas (mapv #(roster-persona merged directories %) (available-personas))
        skill-roots (workflows/directories (ledger/assignment-root) (home-directory)
                                          (fs/parent (skill-directory)))]
    {:personas personas
     :traits (roster-traits personas)
     :models (roster-models merged)
     :pools (roster-pools merged)
     ;; Settings the Herdr Pi extension reads, so it never parses config.edn itself.
     :pi {:default-model-pool (true? (get-in merged [:pi :default-model-pool]))}
     :workflows (workflows/discover skill-roots)
     :harnesses (vec (sort (map name (keys (:harnesses merged)))))
     :layers {:personas (mapv (fn [s d] {:source s :directory (str d)}) layer-names directories)
              :traits (mapv #(select-keys % [:source :directory]) (trait-directories))
              :workflows skill-roots}}))
;; Human renderings of `roster-listing`. One renderer serves the pi `/oh` command (Markdown)
;; and the generated listings in README.org (org), so the two cannot drift apart. The
;; compact form omits paths and per-run policy; `--detail` adds them. A single section is
;; one list or one table with no heading, which is what an org babel result can replace
;; cleanly on re-evaluation.
(def roster-formats #{"json" "markdown" "org"})
(def roster-sections ["all" "personas" "traits" "models" "workflows"])
(def ^:private roster-markup
  {"markdown" {:bold #(str "**" % "**") :code #(str "`" % "`") :heading #(str "## " %)}
   ;; A line starting `*Title*` is bold text, not an org heading: a heading needs `* `.
   "org" {:bold #(str "*" % "*") :code #(str "=" % "=") :heading #(str "*" % "*")}})
(defn- duration-text [ms] (if (zero? (mod ms 60000)) (str (quot ms 60000) " min") (str ms " ms")))
(defn- source-note [{:keys [code]} source path detail?]
  (cond (and detail? path) (str (or source "?") ": " (code path))
        ;; Packaged is the default, so the compact form flags only another layer.
        (and source (not= source "packaged")) (str source " layer")))
(defn- persona-lines [{:keys [bold code] :as markup} personas detail?]
  (if (empty? personas)
    ["No personas found."]
    (mapcat (fn [{:keys [error path description model kind spawns traits timeout retro source] :as persona}]
              (if error
                [(str "- " (bold (:name persona)) " -- " (bold "error:") " " error
                      (when (and detail? path) (str " (" (code path) ")")))]
                (let [facts [(or model "inherits parent model")
                             (when kind (str "kind " kind))
                             (when-let [base (:extends persona)] (str "extends " base))
                             (when (seq spawns) (str "spawns " (str/join ", " spawns)))
                             (when (seq traits) (str "traits " (str/join " " (map code traits))))
                             (when (and detail? timeout) (str "timeout " (duration-text timeout)))
                             (when (and detail? (some? retro)) (str "retro " (if retro "on" "off")))
                             (source-note markup source path detail?)]]
                  (cond-> [(str "- " (bold (:name persona)) " -- " (str/join "; " (remove nil? facts)))]
                    description (conj (str "  " description))))))
            personas)))
(defn- trait-lines [{:keys [code] :as markup} traits detail?]
  (if (empty? traits)
    ["No traits found."]
    (mapv (fn [{:keys [source path description selected-by] :as trait}]
            (str "- " (code (:name trait)) " -- "
                 (str/join "; " (remove nil? [description
                                              (if (seq selected-by) (str "selected by " (str/join ", " selected-by)) "no persona selects it")
                                              (source-note markup source path detail?)]))))
          traits)))
(defn- workflow-lines [{:keys [code]} workflows detail?]
  (if (empty? workflows)
    ["No workflow skills found."]
    (mapv (fn [{:keys [name description source path]}]
            (str "- " (code name) " -- " description
                 (when detail? (str "; " source ": " (code path)))))
          workflows)))
;; Cells are padded the way org aligns a table, so org's own realignment is a no-op and a
;; regenerated README result is byte-stable. Markdown needs at least three rule dashes.
(defn- table-lines [format rows]
  (let [minimum (if (= format "org") 1 3)
        widths (apply map (fn [& cells] (apply max minimum (map count cells))) rows)
        pad (fn [cell width] (str cell (str/join (repeat (- width (count cell)) " "))))
        row (fn [cells] (str "| " (str/join " | " (map pad cells widths)) " |"))
        rule (if (= format "org")
               (str "|" (str/join "+" (map #(str/join (repeat (+ 2 %) "-")) widths)) "|")
               (str "| " (str/join " | " (map #(str/join (repeat % "-")) widths)) " |"))]
    (into [(row (first rows)) rule] (map row (rest rows)))))
(defn- pool-lines [{:keys [code]} pools detail?]
  (mapv (fn [{:keys [pool rank candidates]}]
          (str "- " (code pool) (when rank (str " (rank " rank ")")) " -- "
               (str/join "; " (map (fn [{:keys [rank model canonical]}]
                                     (str "rank " rank " " (code model) (when (and detail? (not= model canonical)) (str " (" canonical ")"))))
                                   candidates))))
        pools))
(defn- model-lines [format {:keys [models harnesses pools]} detail?]
  (let [kinds (if (seq harnesses) harnesses ["pi"])
        table (if (empty? models)
                ["No models configured."]
                (table-lines format
                             (cons (cons "Aliases" kinds)
                                   (map (fn [{:keys [canonical aliases] :as model}]
                                          (let [shown (if detail? aliases (take 2 aliases))]
                                            ;; A kind absent from a row receives the canonical ID unchanged.
                                            (cons (if (seq shown) (str/join ", " shown) "--")
                                                  (map #(get (:kinds model) (keyword %) canonical) kinds))))
                                        models))))]
    ;; Pools follow the table only when configured, so a config without them renders as before.
    (if (seq pools)
      (into (conj table "" "Pools (lowest rank is preferred):" "")
            (pool-lines (roster-markup format) pools detail?))
      table)))
(defn- layer-lines [{:keys [code]} layers]
  (let [chain (fn [entries] (str/join " > " (map #(str (:source %) " " (code (:directory %))) entries)))]
    [(str "- Personas: " (chain (:personas layers)))
     (str "- Traits: " (chain (:traits layers)))
     (str "- Workflows: " (chain (:workflows layers)))]))
(defn roster-text [listing format section detail?]
  (let [markup (roster-markup format)
        block (fn [part]
                (case part
                  "personas" ["Personas" (persona-lines markup (:personas listing) detail?)]
                  "traits" ["Traits" (trait-lines markup (:traits listing) detail?)]
                  "models" ["Models" (model-lines format listing detail?)]
                  "workflows" ["Workflows" (workflow-lines markup (:workflows listing) detail?)]
                  "layers" ["Resolution layers (highest first)" (layer-lines markup (:layers listing))]))]
    (if (= section "all")
      (str/join "\n\n" (map (fn [part]
                              (let [[title lines] (block part)]
                                (str ((:heading markup) title) "\n\n" (str/join "\n" lines))))
                            (cond-> ["personas" "traits" "models" "workflows"] detail? (conj "layers"))))
      (str/join "\n" (second (block section))))))
(defn roster! [opts positional]
  (require-positionals positional 0 "roster")
  (let [format (or (one opts :format) "json") section (one opts :section) detail? (boolean (one opts :detail))]
    (when-not (roster-formats format) (usage-error "--format must be json, markdown, or org" {:format format}))
    (when (and section (not (some #{section} roster-sections)))
      (usage-error (str "--section must be one of " (str/join ", " roster-sections)) {:section section}))
    (when (and (= format "json") (or section detail?))
      (usage-error "--section and --detail apply only to markdown or org output" {}))
    (let [listing (roster-listing)]
      (if (= format "json") listing (roster-text listing format (or section "all") detail?)))))
;; --- usage --------------------------------------------------------------------------------
;; Render only the collector's allowlisted evidence, never subprocess text.
(def usage-formats #{"json" "markdown" "text" "status"})
(def ^:private status-window-labels {"session" "s" "weekly" "w" "monthly" "m"})
(defn- status-window-label
  "Kind suffix, or for an `unknown` kind its length (`30d`, `5h`), so a plan whose
  only window has no recognised kind still shows its use."
  [{:keys [kind windowSeconds]}]
  (or (status-window-labels kind)
      (when (and (= "unknown" kind) (pos-int? windowSeconds))
        (if (zero? (mod windowSeconds 86400))
          (str (quot windowSeconds 86400) "d")
          (str (Math/round (/ windowSeconds 3600.0)) "h")))))
(defn usage-status
  "One plain line for a terminal status bar such as Herdr's `tab_bar_right`.
  Local providers are omitted. A provider with session, weekly, monthly, or
  unknown-kind windows of known length shows each window's used percentage, as the
  vendors report it, labelled by kind or length, with `~` when stale;
  otherwise it shows `exp?`, `auth?`, `rl?` or `err?` from its state, or `?` when
  fresh evidence has no such window. `exp?` separates an expired access token,
  which the harness refreshes at its next use, from a credential that cannot work
  without a new login; the collector itself never refreshes."
  [result]
  (let [rows (remove :local (:providers result))
        window-text (fn [{:keys [percentUsed] :as window} stale?]
                      (str (Math/round (double percentUsed)) "%" (status-window-label window) (when stale? "~")))
        row-text (fn [{:keys [localProvider state windows reason]}]
                   (let [stale? (or (:stale state) (= "stale" (:status state)))
                         shown (filter #(and (status-window-label %) (some? (:percentUsed %))) windows)]
                     (str localProvider " "
                          (cond
                            (and (seq shown) (#{"fresh" "stale"} (:status state)))
                            (str/join " " (map #(window-text % stale?) shown))
                            (and (= "auth_required" (:status state)) (= "expired-credentials" reason)) "exp?"
                            (= "auth_required" (:status state)) "auth?"
                            (= "rate_limited" (:status state)) "rl?"
                            (#{"fresh" "stale"} (:status state)) "?"
                            :else "err?"))))]
    (cond
      (empty? rows) "quota: none"
      :else (str/join " | " (map row-text rows)))))
(defn- reset-time
  "An ISO instant as `yyyy-MM-dd HH:mm UTC`, or the input when it does not parse."
  [s]
  (try (.format (java.time.format.DateTimeFormatter/ofPattern "yyyy-MM-dd HH:mm 'UTC'")
                (.atZone (java.time.Instant/parse s) java.time.ZoneOffset/UTC))
       (catch Exception _ s)))
(defn usage-tree
  "Readable multi-line text: one heading per provider with its state, then one
  `- name :: value` line per effective scope, window, reason and quota provider."
  [result]
  (if (empty? (:providers result))
    "No providers configured."
    (str/join
     "\n\n"
     (for [{:keys [localProvider provider state windows quotaSemantics reason local]} (:providers result)]
       (str/join
        "\n"
        (concat
         [(str localProvider " (" (if local "local" (str (:status state) (when (:stale state) ", stale"))) ")")]
         (for [{:keys [scope status effectivePercentRemaining boundedBy]} (:effectiveAvailability quotaSemantics)]
           (str "- " scope " :: "
                (cond (not (and (= "known" status) (some? effectivePercentRemaining))) "remaining unknown"
                      (zero? effectivePercentRemaining) "exhausted"
                      :else (str effectivePercentRemaining "% remaining"))
                (when (seq boundedBy) (str ", bounded by " (str/join ", " boundedBy)))))
         (for [{:keys [id kind percentUsed resetsAt]} windows]
           (str "- window " id " (" kind ") :: "
                (if (some? percentUsed) (str percentUsed "% used") "use unknown")
                (when resetsAt (str ", resets " (reset-time resetsAt)))))
         (when reason [(str "- reason :: " reason)])
         (when provider [(str "- quota provider :: " provider)])))))))
(defn usage-markdown [result detail?]
  (let [bold #(str "**" % "**")
        scope-text (fn [{:keys [scope status effectivePercentRemaining boundedBy]}]
                     (str scope " "
                          (if (and (= "known" status) (some? effectivePercentRemaining))
                            (if (zero? effectivePercentRemaining) "exhausted" (str effectivePercentRemaining "% remaining"))
                            "remaining unknown")
                          (when (and detail? (seq boundedBy))
                            (str " (bounded by " (str/join ", " boundedBy) ")"))))]
    (if (empty? (:providers result))
      "No providers configured."
      (str/join "\n"
                (for [{:keys [localProvider provider state windows quotaSemantics reason]} (:providers result)
                      :let [scopes (:effectiveAvailability quotaSemantics)
                            known-scopes (filter #(= "known" (:status %)) scopes)]]
                  (str "- " (bold localProvider) " -- " (:status state)
                       "; " (if (seq known-scopes)
                               (str/join "; " (map scope-text scopes))
                               "remaining unknown")
                       (when reason (str "; reason: " reason))
                       (when (and detail? provider) (str "; quota provider: " provider))
                       (when (and detail? (seq windows))
                         (str "; windows: "
                              (str/join ", " (for [{:keys [id percentUsed resetsAt]} windows]
                                               (str id (when (some? percentUsed) (str " " percentUsed "% used"))
                                                    (when resetsAt (str ", resets " resetsAt)))))))))))))
(defn usage! [opts positional]
  (require-positionals positional 0 "usage")
  (let [format (or (one opts :format) "json") detail? (boolean (one opts :detail))
        names (vec (distinct (all opts :provider)))
        harness (or (one opts :harness) "pi")
        config (config)
        configured (set (keys (:providers config)))]
    (when-not (#{"pi" "claude" "codex"} harness) (usage-error "--harness must be pi, claude, or codex" {}))
    (when-not (usage-formats format) (usage-error "--format must be json, markdown, text, or status" {:format format}))
    (when (and detail? (not= format "markdown")) (usage-error "--detail applies only to markdown output" {}))
    ;; Validated before any credential read or fetch.
    (when-let [unknown (seq (remove #(if (quota-credentials/pi-account? %)
                                        (and (= harness "pi")
                                             (= "claude" (get-in config [:providers "anthropic" :quota-provider])))
                                        (configured %))
                                   names))]
      (usage-error (str "unknown provider: " (str/join ", " unknown)) {:unknown (vec unknown) :available (vec (sort configured))}))
    (let [result (usage-mod/usage-for config {:providers (seq names) :harness (keyword harness) :fresh (boolean (one opts :fresh))})]
      (case format
        "json" result
        "status" (usage-status result)
        "text" (usage-tree result)
        (usage-markdown result detail?)))))
(defn spawn-command! [opts positional]
  (let [[command] (require-positionals positional 1 "spawn")]
    (when (some #{command} (available-personas))
      (usage-error "spawn only runs shell commands; use `oh task run <persona>` for delegation" {:persona command}))
    (let [pane (herdr/raw :tab-create! {:cwd (or (one opts :cwd) (current-cwd)) :label (or (one opts :label) "spawn") :env {} :focus false})]
      (herdr/raw :pane-run! (:pane_id pane) command)
      {:pane-id (:pane_id pane) :tab-id (:tab-id pane)})))
(defn route! [opts positional]
  (require-positionals positional 0 "route")
  (when-not (and (contains? opts :request)
                 (every? #{:request :cached-only} (keys (dissoc opts :_))))
    (usage-error "route requires --request PATH and optionally --cached-only" {}))
  (let [path (one opts :request)
        _ (when-not (and (fs/regular-file? path) (<= (fs/size path) 1048576))
            (usage-error "route request must be a file of at most 1 MiB" {}))
        request (try (json/parse-string (slurp path) true)
                     (catch Exception _ (usage-error "invalid routing request JSON" {})))
        _ (routing/validate! request)
        config (config)
        candidates (routing/candidates config "pi" (:model request))
        cached-only? (boolean (one opts :cached-only))
        evidence (if (seq candidates)
                   (usage-mod/usage-for config {:providers (vec (distinct (map :provider candidates)))
                                                :harness :pi :cached-only cached-only?})
                   {:providers []})
        result (routing/select-route config "pi" request evidence)]
    (cond-> result cached-only? (assoc :forecast true))))

;; A measurement subject carries a task-bound marker and no routing authority. Every command
;; except help refuses it before any code falls back to the root or focused-pane identity.
(def subject-env "HERDR_ORCH_SUBJECT")
(defn- refuse-subject! [group op]
  (when-let [task (call-env/getenv subject-env)]
    (fail "refused: a measurement subject cannot run orchestration commands"
          {:command (str/join " " (remove nil? [group op])) :subject-task task})))
(defn execute [argv]
  (herdr/call-context
   (fn []
    (let [[group op & args] argv]
    (if (help-request? group op args)
      (help-text group op)
      (let [_ (refuse-subject! group op)
            _ (herdr/gate!)
            parse-args (if (#{"spawn" "roster" "usage" "route"} group) (cons op args) args)
            opts (option-map parse-args (boolean-flags-for group op) known-options)
            positional (:_ opts)]
        (case group
          nil (if (empty? argv) (home-view) (usage-error "unknown oh command" {:command group}))
          "pane" (raw-pane! op opts positional)
          "tab" (raw-tab! op opts positional)
          "ws" (raw-workspace! op opts positional)
          "agent" (raw-agent! op opts positional)
          "task" (task! op opts positional)
          "worktree" (worktree! op opts positional)
          "spawn" (spawn-command! opts positional)
          "roster" (roster! opts positional)
          "usage" (usage! opts positional)
          "route" (route! opts positional)
          (usage-error "unknown oh command" {:command group}))))))))
;; `run` is the whole call except the process exit, so an in-process caller (a unit test)
;; gets the same output and exit code as the `oh` process.
(defn run
  "Run one `oh` call. Returns `{:exit code :out text}`: the printed result or JSON
  envelope, exit 0 on success, 2 for a usage error and 1 for any other failure."
  [argv]
  (try (let [result (execute argv)]
         {:exit 0 :out (if (string? result) result (core/json-envelope true result))})
       (catch Exception e
         (let [usage? (= :usage (:error-kind (ex-data e)))
               [group op] argv
               error (cond-> {:message (.getMessage e) :data (ex-data e)}
                       usage? (with-meta {:help [(help-text group op)]}))]
           {:exit (if usage? 2 1) :out (core/json-envelope false error)}))))
(defn -main [& argv]
  (let [{:keys [exit out]} (run argv)]
    (println out)
    (when-not (zero? exit) (System/exit exit))))
