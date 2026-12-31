(ns org-tasks.editor
  "Editor/launcher abstraction for the org-tasks TUI.

  Resolves *which* editor to open task sources in and builds the right argv for
  it, so the launcher can be made configurable later (emacsclient, Vim, VS
  Code, …) without touching call sites. Emacs is the default and gets
  daemon-ensure parity with the pi tasks extension.

  Selection order (first non-blank wins):
    1. explicit `:editor` opt
    2. `OT_EDITOR` env var
    3. `EDITOR` env var
    4. `emacsclient` (default)"
  (:require [babashka.process :as process]
            [clojure.string :as str]))

(def ^:dynamic *getenv*
  "Indirection for environment lookup so tests can validate editor resolution
  without mutating the process environment."
  (fn [k] (System/getenv k)))

(defn detect-kind
  "Classify an editor binary into a launch convention keyword."
  [binary]
  (let [base (-> (str binary) (str/split #"[/\\]") last str/lower-case)]
    (cond
      (re-find #"emacs" base)         :emacs
      (re-find #"code|codium|cursor" base) :vscode
      (re-find #"n?vim|^vi$" base)    :vim
      :else                           :generic)))

(defn resolve-editor
  "Return `{:binary :kind}` for the configured editor."
  [opts]
  (let [binary (or (not-empty (:editor opts))
                   (not-empty (*getenv* "OT_EDITOR"))
                   (not-empty (*getenv* "EDITOR"))
                   "emacsclient")]
    {:binary binary :kind (detect-kind binary)}))

(defn argv
  "Build the argv that opens PATH at LINE for the given editor spec."
  [{:keys [binary kind]} path line]
  (let [line (or line 1)]
    (case kind
      ;; emacsclient against a daemon: `-n` returns immediately so the TUI is
      ;; not blocked waiting for the buffer to be closed.
      :emacs  [binary "-n" (str "+" line) path]
      :vscode [binary "--goto" (str path ":" line)]
      ;; vim/nvim and most $EDITORs honour the `+LINE file` convention.
      [binary (str "+" line) path])))

(defn terminal-argv
  "The argv that edits PATH at LINE in the current terminal, until the user quits
  it. Emacs starts its server when none runs."
  [{:keys [binary kind] :as editor} path line]
  (if (= :emacs kind)
    (if (str/includes? (str/lower-case (str (last (str/split binary #"/")))) "client")
      [binary "-t" "-a" "" (str "+" (or line 1)) path]
      [binary "-nw" (str "+" (or line 1)) path])
    (argv editor path line)))

(defn- window-elisp
  "Opens PATH at LINE in a graphical frame of the server, and is nil without one: the
  server can also have terminal frames, one of them the selected. The timer lets
  emacsclient return before Emacs asks the user something about the file."
  [path line]
  (pr-str
   (list 'let (list (list 'frame '(car (seq-filter
                                        (lambda (f) (and (display-graphic-p f)
                                                         (not (frame-parameter f (quote parent-frame)))))
                                        (cons (selected-frame) (frame-list))))))
         (list 'when 'frame
               (list 'run-at-time 0 nil
                     '(quote (lambda (frame path line)
                               (select-frame-set-input-focus frame)
                               (find-file path)
                               (widen)
                               (goto-char (point-min))
                               (forward-line (- line 1))
                               (when (derived-mode-p (quote org-mode))
                                 (org-fold-show-context))))
                     'frame (str path) (or line 1))
               't))))

(defn- open-emacs-window! [path line]
  (let [client (or (not-empty (*getenv* "EMACSCLIENT_BINARY")) "emacsclient")
        ;; Without a server, `false` fails instead of an ALTERNATE_EDITOR that starts one.
        run (try (process/process [client "-a" "false" "--eval" (window-elisp path line)] {:out :string :err :string})
                 (catch java.io.IOException _ nil))
        {:keys [exit out]} (when run (deref run 5000 nil))]
    (boolean (and (= 0 exit) (not= "nil" (str/trim out))))))

(defn open-window!
  "Open PATH at LINE in an editor window that is open already, and return if there was
  one. `OT_EDITOR` decides which editor. Without it, a graphical Emacs frame goes
  before `EDITOR`, which often names a terminal editor for other programs."
  [opts path line]
  (let [{:keys [kind] :as editor} (resolve-editor opts)
        chosen? (or (not-empty (:editor opts)) (not-empty (*getenv* "OT_EDITOR")))]
    (boolean
     (or (when (or (= :emacs kind) (not chosen?))
           (open-emacs-window! path line))
         (when (= :vscode kind)
           (zero? (:exit (apply process/shell {:continue true :out :string :err :string}
                                (argv editor path line)))))))))

(defn- emacs-server-up? [client]
  (try
    (zero? (:exit (process/shell {:continue true :out :string :err :string}
                                 client "-e" "t")))
    (catch Throwable _ false)))

(defn ensure-emacs-server!
  "Probe the Emacs server; start `emacs --daemon` and poll if it is not yet
  reachable. Returns true when the server answers. Mirrors the pi tasks
  extension's `ensureEmacsServer`."
  ([]
   (ensure-emacs-server!
    (or (not-empty (*getenv* "EMACSCLIENT_BINARY")) "emacsclient")
    (or (not-empty (*getenv* "EMACS_BINARY")) "emacs")))
  ([client daemon]
   (or (emacs-server-up? client)
       (do
         (try
           (process/shell {:continue true :out :string :err :string} daemon "--daemon")
           (catch Throwable _ nil))
         (loop [i 0]
           (cond
             (emacs-server-up? client) true
             (< i 10) (do (Thread/sleep 300) (recur (inc i)))
             :else false))))))

(defn open!
  "Open PATH at LINE in the resolved editor. For the Emacs kind, ensure a
  server/daemon is reachable first. Returns nil on success or an error message
  string on failure."
  [opts path line]
  (let [{:keys [kind] :as spec} (resolve-editor opts)]
    (try
      (when (= :emacs kind)
        (when-not (ensure-emacs-server!)
          (throw (ex-info "Could not reach or start Emacs server" {}))))
      (let [[cmd & args] (argv spec path line)]
        (apply process/shell {:continue true :out :inherit :err :inherit} cmd args))
      nil
      (catch Throwable e (.getMessage e)))))
