;;; pi-review.el --- Annotate a diff or a file with FIX/DISCUSS notes for pi -*- lexical-binding: t; -*-

;; This file is part of the dotagents pi emacsclient extension.

;;; Commentary:

;; The pi `/review' command writes a notes file, then calls
;; `pi-review-start' in the Emacs server on the machine where pi runs.
;; The user annotates the Magit diff (or a file) and finishes or cancels;
;; this file records the outcome in the notes file's
;; `#+PI_REVIEW_STATUS:' keyword, which pi watches.  Pi parses the notes
;; and builds the prompt, so this file only writes structured notes.
;; The notes-file format is in the extension README, section "Review
;; notes file".
;;
;; Magit is needed for the diff scopes only.  `pi-review--location-at-point'
;; is the only code that reads Magit sections, so that a Magit change fails
;; its ERT tests instead of a review.

;;; Code:

(require 'cl-lib)
(require 'eieio)
(require 'subr-x)

(declare-function magit-current-section "magit-section")
(declare-function magit-map-sections "magit-section")
(declare-function magit-diff-setup-buffer "magit-diff")
(defvar magit-display-buffer-function)
(defvar magit-root-section)

(defgroup pi-review nil
  "Review a diff or a file in Emacs and send the notes to pi."
  :group 'tools)

(defface pi-review-fix-face
  '((t :inherit warning :underline t))
  "Face for lines that carry a FIX note.")

(defface pi-review-discuss-face
  '((t :inherit font-lock-doc-face :underline t))
  "Face for lines that carry a DISCUSS note.")

(defvar pi-review--session nil
  "Plist of the active review: :root :scope :notes :review :frame.
Only one review is active at a time, because pi waits for one notes file.")

(defconst pi-review--heading-re
  "^\\* \\(FIX\\|DISCUSS\\)[ \t]+\\(.+?\\)[ \t]*$"
  "A note heading in the notes buffer.")

(defconst pi-review--location-re
  "\\`\\(.+?\\)\\(?::\\([0-9]+\\)\\(?:-\\([0-9]+\\)\\)?\\)?\\(?: (\\(added\\|deleted\\))\\)?\\'"
  "A note location; the same grammar as review-notes.ts.")

;;;; Git helpers

(defun pi-review--git (root &rest args)
  "Run git ARGS in ROOT; return (EXIT . trimmed-stdout)."
  (let ((default-directory (file-name-as-directory root)))
    (with-temp-buffer
      (let ((exit (apply #'process-file "git" nil (list t nil) nil args)))
        (cons exit (string-trim (buffer-string)))))))

(defun pi-review--default-branch (root)
  "Return the default branch ref of ROOT, or nil."
  (let ((remote-head (pi-review--git root "symbolic-ref" "--quiet" "--short"
                                     "refs/remotes/origin/HEAD")))
    (if (and (zerop (car remote-head)) (not (string-empty-p (cdr remote-head))))
        (cdr remote-head)
      (cl-find-if (lambda (ref)
                    (zerop (car (pi-review--git root "rev-parse" "--verify" "--quiet" ref))))
                  '("main" "master")))))

(defun pi-review--scope-base (root scope)
  "Return (FROM . TO) for diff SCOPE in ROOT; TO nil means the working tree.
Return nil when the scope has no base, such as a root commit."
  (pcase scope
    ("git-diff" (cons "HEAD" nil))
    ("last-commit"
     (when (zerop (car (pi-review--git root "rev-parse" "--verify" "--quiet" "HEAD~1")))
       (cons "HEAD~1" "HEAD")))
    ("branch"
     (when-let* ((branch (pi-review--default-branch root))
                 (base (pi-review--git root "merge-base" branch "HEAD"))
                 ((zerop (car base))))
       (cons (cdr base) nil)))
    (_ (user-error "Unknown review scope: %s" scope))))

(defun pi-review--diff-empty-p (root base)
  "Non-nil when the diff for BASE, from `pi-review--scope-base', is empty."
  (zerop (car (apply #'pi-review--git root "diff" "--quiet"
                     (delq nil (list (car base) (cdr base)))))))

;;;; Notes buffer

(defun pi-review--escape-body (body)
  "Escape BODY lines that Org would read as a heading, as in source blocks."
  (replace-regexp-in-string "^\\(,*\\*\\)" ",\\1" (string-trim-right body)))

(defun pi-review--format-location (loc)
  "Format LOC, a plist from `pi-review--location-at-point', as a heading location."
  (let ((path (plist-get loc :path))
        (start (plist-get loc :start))
        (end (plist-get loc :end))
        (side (plist-get loc :side)))
    (concat path
            (when start
              (if (and end (/= end start)) (format ":%d-%d" start end) (format ":%d" start)))
            (when side (format " (%s)" side)))))

(defun pi-review--notes-buffer ()
  "Return the live notes buffer, or signal a `user-error'."
  (let ((buffer (plist-get pi-review--session :notes)))
    (unless (buffer-live-p buffer) (user-error "No active pi review"))
    buffer))

(defun pi-review--set-status (status)
  "Write STATUS into the notes buffer's `#+PI_REVIEW_STATUS:' keyword."
  (save-excursion
    (goto-char (point-min))
    (if (re-search-forward "^#\\+PI_REVIEW_STATUS:.*$" nil t)
        (replace-match (concat "#+PI_REVIEW_STATUS: " status) t t)
      (goto-char (point-min))
      (insert "#+PI_REVIEW_STATUS: " status "\n"))))

(defun pi-review--save-notes ()
  "Save the notes buffer without prompts."
  (with-current-buffer (pi-review--notes-buffer)
    (let ((inhibit-message t)) (save-buffer))))

(defun pi-review--append-note (intent location body)
  "Append a note with INTENT at LOCATION and BODY, save, and refresh markers."
  (with-current-buffer (pi-review--notes-buffer)
    (save-excursion
      (goto-char (point-max))
      (unless (bolp) (insert "\n"))
      (insert "* " intent " " location "\n")
      (let ((text (pi-review--escape-body (or body ""))))
        (unless (string-empty-p text) (insert text "\n")))))
  (pi-review--save-notes)
  (pi-review--refresh-markers))

(defun pi-review--notes ()
  "Return the notes in the notes buffer as plists.
Each plist has :intent :path :start :end :side."
  (let (notes)
    (with-current-buffer (pi-review--notes-buffer)
      (save-excursion
        (goto-char (point-min))
        (while (re-search-forward pi-review--heading-re nil t)
          (let ((intent (match-string-no-properties 1))
                (location (match-string-no-properties 2)))
            (unless (equal location "REVIEW")
              (when (string-match pi-review--location-re location)
                (let ((start (match-string 2 location)))
                  (push (list :intent intent
                              :path (match-string 1 location)
                              :start (and start (string-to-number start))
                              :end (and start (string-to-number
                                               (or (match-string 3 location) start)))
                              :side (match-string 4 location))
                        notes))))))))
    (nreverse notes)))

;;;; Location adapter

(defun pi-review--hunk-header-start (section)
  "Return the old and new start lines of hunk SECTION as (OLD . NEW)."
  (save-excursion
    (goto-char (oref section start))
    (when (looking-at "^@@+ -\\([0-9]+\\)\\(?:,[0-9]+\\)? \\+\\([0-9]+\\)")
      (cons (string-to-number (match-string 1)) (string-to-number (match-string 2))))))

(defun pi-review--hunk-line-at (section pos)
  "Return (SIDE . LINE) for the diff line at POS in hunk SECTION.
SIDE is \"added\" or \"deleted\"; return nil for a header or context line."
  (let ((starts (pi-review--hunk-header-start section))
        (target (save-excursion (goto-char pos) (line-beginning-position))))
    (when (and starts (> target (oref section start)))
      (save-excursion
        (goto-char (oref section start))
        (forward-line 1)
        (let ((old (car starts)) (new (cdr starts)) result)
          (while (and (not result) (< (point) (oref section end)))
            (let ((char (char-after)))
              (if (= (point) target)
                  (setq result (pcase char
                                 (?+ (cons "added" new))
                                 (?- (cons "deleted" old))
                                 (_ 'context)))
                (pcase char
                  (?+ (cl-incf new))
                  (?- (cl-incf old))
                  (?\s (cl-incf new) (cl-incf old)))
                (forward-line 1))))
          (and (consp result) result))))))

(defun pi-review--diff-section-at (pos)
  "Return the Magit section at POS, or nil."
  (save-excursion
    (goto-char pos)
    (and (fboundp 'magit-current-section) (magit-current-section))))

(defun pi-review--diff-file (hunk side)
  "Return the file path of HUNK for SIDE.
A deleted line in a renamed file uses the old path."
  (let ((file (oref hunk parent)))
    (or (and (equal side "deleted") (oref file source))
        (oref file value))))

(defun pi-review--diff-location-at (pos)
  "Return (:path :start :side) for the diff line at POS, or nil."
  (let ((section (pi-review--diff-section-at pos)))
    (when (and section (eq (oref section type) 'hunk))
      (when-let* ((line (pi-review--hunk-line-at section pos)))
        (list :path (pi-review--diff-file section (car line))
              :start (cdr line) :end (cdr line) :side (car line))))))

(defun pi-review--relative-path (file)
  "Return FILE relative to the review root, or absolute when it is outside."
  (let* ((root (file-name-as-directory (expand-file-name (plist-get pi-review--session :root))))
         (file (expand-file-name file)))
    (if (string-prefix-p root file) (file-relative-name file root) file)))

(defun pi-review--location-at-point ()
  "Return the review location at point as a plist, or nil.
In a Magit diff the plist has :path :start :end :side; with an active region
both ends must be lines on the same side of the same file.  In a file buffer
it has :path :start :end.  Header and context lines give nil."
  (cond
   ((derived-mode-p 'magit-diff-mode)
    (if (use-region-p)
        (let* ((beg (pi-review--diff-location-at (region-beginning)))
               (end-pos (save-excursion
                          (goto-char (region-end))
                          (if (and (bolp) (> (point) (region-beginning))) (1- (point)) (point))))
               (end (pi-review--diff-location-at end-pos)))
          (when (and beg end
                     (equal (plist-get beg :side) (plist-get end :side))
                     (equal (plist-get beg :path) (plist-get end :path)))
            (plist-put (copy-sequence beg) :end (plist-get end :start))))
      (pi-review--diff-location-at (point))))
   (buffer-file-name
    (let ((path (pi-review--relative-path buffer-file-name)))
      (if (use-region-p)
          (let ((start (line-number-at-pos (region-beginning)))
                (end (line-number-at-pos (save-excursion
                                           (goto-char (region-end))
                                           (if (and (bolp) (> (point) (region-beginning)))
                                               (1- (point))
                                             (point))))))
            (list :path path :start start :end end))
        (let ((line (line-number-at-pos)))
          (list :path path :start line :end line)))))))

(defun pi-review--file-at-point ()
  "Return the reviewed file path at point, or nil."
  (cond
   ((derived-mode-p 'magit-diff-mode)
    (let ((section (pi-review--diff-section-at (point))))
      (while (and section (not (eq (oref section type) 'file)))
        (setq section (oref section parent)))
      (and section (oref section value))))
   (buffer-file-name (pi-review--relative-path buffer-file-name))))

;;;; Markers

(defun pi-review--clear-markers (buffer)
  "Remove pi-review overlays from BUFFER."
  (when (buffer-live-p buffer)
    (with-current-buffer buffer
      (remove-overlays (point-min) (point-max) 'pi-review t))))

(defun pi-review--mark-line (pos intent)
  "Put an INTENT marker overlay on the line at POS."
  (save-excursion
    (goto-char pos)
    (let ((ov (make-overlay (line-beginning-position) (line-end-position))))
      (overlay-put ov 'pi-review t)
      (overlay-put ov 'pi-review-intent intent)
      (overlay-put ov 'face (if (equal intent "FIX") 'pi-review-fix-face 'pi-review-discuss-face))
      (overlay-put ov 'before-string
                   (propertize (if (equal intent "FIX") "F " "D ") 'face 'bold)))))

(defun pi-review--diff-line-positions ()
  "Return a hash from (PATH SIDE LINE) to a buffer position in a Magit diff."
  (let ((table (make-hash-table :test #'equal)))
    (when (bound-and-true-p magit-root-section)
      (magit-map-sections
       (lambda (section)
         (when (eq (oref section type) 'hunk)
           (save-excursion
             (goto-char (oref section start))
             (forward-line 1)
             (while (< (point) (oref section end))
               (when-let* ((line (pi-review--hunk-line-at section (point))))
                 (puthash (list (pi-review--diff-file section (car line)) (car line) (cdr line))
                          (point) table))
               (forward-line 1)))))))
    table))

(defun pi-review--refresh-markers ()
  "Make the markers in the reviewed buffer match the notes buffer."
  (let ((buffer (plist-get pi-review--session :review)))
    (when (and (buffer-live-p buffer) (buffer-live-p (plist-get pi-review--session :notes)))
      (let ((notes (pi-review--notes)))
        (with-current-buffer buffer
          (pi-review--clear-markers buffer)
          (if (derived-mode-p 'magit-diff-mode)
              (let ((positions (pi-review--diff-line-positions)))
                (dolist (note notes)
                  (when (and (plist-get note :start) (plist-get note :side))
                    (cl-loop for line from (plist-get note :start) to (plist-get note :end)
                             for pos = (gethash (list (plist-get note :path) (plist-get note :side) line)
                                                positions)
                             when pos do (pi-review--mark-line pos (plist-get note :intent))))))
            (when buffer-file-name
              (let ((path (pi-review--relative-path buffer-file-name)))
                (dolist (note notes)
                  (when (and (plist-get note :start) (not (plist-get note :side))
                             (equal (plist-get note :path) path))
                    (save-excursion
                      (goto-char (point-min))
                      (forward-line (1- (plist-get note :start)))
                      (cl-loop for line from (plist-get note :start) to (plist-get note :end)
                               do (pi-review--mark-line (point) (plist-get note :intent))
                               (forward-line 1)))))))))))))

(defun pi-review--after-magit-refresh ()
  "Restore markers after Magit redraws the reviewed diff."
  (when (and pi-review--session (eq (current-buffer) (plist-get pi-review--session :review)))
    (pi-review--refresh-markers)))

;;;; Commands

(defun pi-review--read-body (intent &optional initial)
  "Read a note body for INTENT from the minibuffer, starting with INITIAL."
  (read-string (format "%s note: " intent) initial))

(defun pi-review--line-note (intent body)
  "Add a line note with INTENT and BODY at point."
  (let ((loc (pi-review--location-at-point)))
    (unless loc
      (user-error "No reviewable line at point: use an added, removed or file line"))
    (pi-review--append-note intent (pi-review--format-location loc)
                            (or body (pi-review--read-body intent)))))

(defun pi-review-fix (&optional body)
  "Add a FIX note with BODY for the line or region at point."
  (interactive)
  (pi-review--line-note "FIX" body))

(defun pi-review-discuss (&optional body)
  "Add a DISCUSS note with BODY for the line or region at point."
  (interactive)
  (pi-review--line-note "DISCUSS" body))

(defun pi-review-file-note (&optional intent body)
  "Add a file note with INTENT (default FIX) and BODY for the file at point."
  (interactive (list (completing-read "Intent: " '("FIX" "DISCUSS") nil t nil nil "FIX")))
  (let ((path (pi-review--file-at-point))
        (intent (or intent "FIX")))
    (unless path (user-error "No reviewed file at point"))
    (pi-review--append-note intent path (or body (pi-review--read-body intent)))))

(defun pi-review--review-note-region ()
  "Return (HEADING-START BODY-START END INTENT) of the review-wide note, or nil."
  (with-current-buffer (pi-review--notes-buffer)
    (save-excursion
      (goto-char (point-min))
      (when (re-search-forward "^\\* \\(FIX\\|DISCUSS\\)[ \t]+REVIEW[ \t]*$" nil t)
        (let ((heading (match-beginning 0))
              (intent (match-string-no-properties 1))
              (body (min (point-max) (1+ (match-end 0)))))
          (list heading body
                (if (re-search-forward "^\\* " nil t) (match-beginning 0) (point-max))
                intent))))))

(defun pi-review-change-note (&optional intent body)
  "Write the review-wide note with INTENT (default FIX) and BODY.
A second call edits the existing note instead of adding another."
  (interactive
   (let* ((existing (pi-review--review-note-region))
          (intent (completing-read "Intent: " '("FIX" "DISCUSS") nil t nil nil
                                   (or (nth 3 existing) "FIX")))
          (initial (when existing
                     (with-current-buffer (pi-review--notes-buffer)
                       (string-trim-right (buffer-substring-no-properties
                                           (nth 1 existing) (nth 2 existing)))))))
     (list intent (pi-review--read-body intent initial))))
  (let ((intent (or intent "FIX"))
        (existing (pi-review--review-note-region)))
    (if (not existing)
        (pi-review--append-note intent "REVIEW" body)
      (with-current-buffer (pi-review--notes-buffer)
        (save-excursion
          (delete-region (nth 0 existing) (nth 2 existing))
          (goto-char (nth 0 existing))
          (insert "* " intent " REVIEW\n")
          (let ((text (pi-review--escape-body (or body ""))))
            (unless (string-empty-p text) (insert text "\n")))))
      (pi-review--save-notes)
      (pi-review--refresh-markers))))

(defun pi-review-toggle-intent ()
  "Swap FIX and DISCUSS on the notes heading at or above point."
  (interactive)
  (unless (eq (current-buffer) (plist-get pi-review--session :notes))
    (user-error "Toggle intent from the notes buffer"))
  (save-excursion
    (end-of-line)
    (unless (re-search-backward pi-review--heading-re nil t)
      (user-error "No note heading at point"))
    (let ((intent (match-string 1)))
      (replace-match (if (equal intent "FIX") "DISCUSS" "FIX") t t nil 1)))
  (pi-review--save-notes)
  (pi-review--refresh-markers))

(defun pi-review--end (status &optional keep-notes)
  "Write STATUS, save the notes file, and tear down the review.
KEEP-NOTES non-nil leaves the notes buffer live, for a caller that is
already killing it."
  (let* ((session pi-review--session)
         (notes (plist-get session :notes))
         (frame (plist-get session :frame)))
    (when (buffer-live-p notes)
      (with-current-buffer notes
        (pi-review--set-status status)
        (let ((inhibit-message t)) (save-buffer))))
    (setq pi-review--session nil)
    (pi-review--clear-markers (plist-get session :review))
    (when (buffer-live-p (plist-get session :review))
      (with-current-buffer (plist-get session :review) (pi-review-mode -1)))
    (when (buffer-live-p notes)
      (with-current-buffer notes
        (remove-hook 'kill-buffer-hook #'pi-review--on-kill-notes t)
        (remove-hook 'after-save-hook #'pi-review--refresh-markers t)
        (pi-review-notes-mode -1))
      (unless keep-notes (kill-buffer notes)))
    ;; Close the frame that pi opened for this review, unless it is the last one.
    (when (and (frame-live-p frame) (frame-parameter frame 'pi-review)
               (cdr (frame-list)))
      (delete-frame frame))))

(defun pi-review-finish ()
  "Finish the review: pi stages a prompt from the notes."
  (interactive)
  (pi-review--notes-buffer)
  (pi-review--end "done"))

(defun pi-review-cancel ()
  "Cancel the review: pi leaves its editor unchanged."
  (interactive)
  (pi-review--notes-buffer)
  (pi-review--end "cancelled"))

(defun pi-review-abandon (file)
  "Mark the notes FILE cancelled when its review could not start.
A host that cannot read the result of `pi-review-start' (a Herdr tab)
calls this, so that pi stops waiting."
  (with-temp-buffer
    (insert-file-contents file)
    (goto-char (point-min))
    (if (re-search-forward "^#\\+PI_REVIEW_STATUS:.*$" nil t)
        (replace-match "#+PI_REVIEW_STATUS: cancelled" t t)
      (insert "#+PI_REVIEW_STATUS: cancelled\n"))
    (let ((inhibit-message t)) (write-region nil nil file))))

(defun pi-review--on-kill-notes ()
  "Cancel the review when its notes buffer is killed unfinished."
  (when (and pi-review--session (eq (current-buffer) (plist-get pi-review--session :notes)))
    (pi-review--end "cancelled" t)))

(defun pi-review--on-delete-frame (frame)
  "Cancel the review when its FRAME is closed unfinished."
  (when (and pi-review--session (eq frame (plist-get pi-review--session :frame)))
    (set-frame-parameter frame 'pi-review nil)
    (pi-review--end "cancelled")))

(add-hook 'delete-frame-functions #'pi-review--on-delete-frame)

;;;; Modes

(defvar pi-review-command-map
  (let ((map (make-sparse-keymap)))
    (define-key map "f" #'pi-review-fix)
    (define-key map "d" #'pi-review-discuss)
    (define-key map "F" #'pi-review-file-note)
    (define-key map "c" #'pi-review-change-note)
    (define-key map "t" #'pi-review-toggle-intent)
    (define-key map "q" #'pi-review-finish)
    (define-key map "k" #'pi-review-cancel)
    map)
  "Review commands; bound under \\`C-c r' in review and notes buffers.")

(defvar pi-review-mode-map
  (let ((map (make-sparse-keymap)))
    (define-key map (kbd "C-c r") pi-review-command-map)
    map)
  "Keymap for `pi-review-mode'.")

(define-minor-mode pi-review-mode
  "Minor mode for the buffer under review: add FIX and DISCUSS notes."
  :lighter " Review"
  :keymap pi-review-mode-map)

(defvar pi-review-notes-mode-map
  (let ((map (make-sparse-keymap)))
    (define-key map (kbd "C-c C-c") #'pi-review-finish)
    (define-key map (kbd "C-c C-k") #'pi-review-cancel)
    (define-key map (kbd "C-c r") pi-review-command-map)
    map)
  "Keymap for `pi-review-notes-mode'.")

(define-minor-mode pi-review-notes-mode
  "Minor mode for the review notes buffer: finish or cancel the review."
  :lighter " Notes"
  :keymap pi-review-notes-mode-map)

;;;; Entry point

(defun pi-review--open-review-buffer (root scope)
  "Show the buffer for SCOPE in ROOT in the selected window and return it.
Return :empty for a diff scope with no changes."
  (if (string-prefix-p "file:" scope)
      (let ((file (expand-file-name (substring scope 5) root)))
        (unless (file-exists-p file) (user-error "No such file: %s" file))
        (let ((switch-to-buffer-obey-display-actions nil))
          (switch-to-buffer (find-file-noselect file) nil t))
        (current-buffer))
    (let ((base (pi-review--scope-base root scope)))
      (if (or (null base) (pi-review--diff-empty-p root base))
          :empty
        (unless (require 'magit nil t) (user-error "The diff scopes need Magit"))
        ;; The overriding action beats `display-buffer-alist' rules, such as a
        ;; side window for Magit buffers, which the notes split cannot divide.
        (let ((default-directory (file-name-as-directory root))
              (display-buffer-overriding-action '(display-buffer-same-window))
              (magit-display-buffer-function
               (lambda (buffer) (display-buffer buffer '(display-buffer-same-window)))))
          (magit-diff-setup-buffer (if (cdr base) (concat (car base) ".." (cdr base)) (car base))
                                   nil nil nil 'committed)
          (current-buffer))))))

(defun pi-review-start (root scope file)
  "Start a review of SCOPE in ROOT with notes in FILE, in the selected frame.
SCOPE is \"git-diff\", \"last-commit\", \"branch\" or \"file:PATH\".  Return
:started when the review is shown, or :empty, without showing a buffer, when
a diff scope has no changes."
  (when (and pi-review--session (buffer-live-p (plist-get pi-review--session :notes)))
    (pi-review--end "cancelled"))
  (setq pi-review--session (list :root (expand-file-name root) :scope scope))
  (condition-case err
      (pi-review--start root scope file)
    (error (pi-review--abort-start)
           (signal (car err) (cdr err)))))

(defun pi-review--abort-start ()
  "Undo a review that failed to start, without writing its notes file."
  (let ((notes (plist-get pi-review--session :notes))
        (review (plist-get pi-review--session :review)))
    (setq pi-review--session nil)
    (set-frame-parameter nil 'pi-review nil)
    (when (buffer-live-p review)
      (with-current-buffer review
        (pi-review--clear-markers review)
        (pi-review-mode -1)))
    (when (buffer-live-p notes)
      (with-current-buffer notes
        (remove-hook 'kill-buffer-hook #'pi-review--on-kill-notes t)
        (set-buffer-modified-p nil))
      (kill-buffer notes))))

(defun pi-review--start (root scope file)
  "Body of `pi-review-start' for ROOT, SCOPE and FILE."
  (delete-other-windows)
  (let ((review (pi-review--open-review-buffer root scope)))
    (if (eq review :empty)
        (progn (setq pi-review--session nil) :empty)
      (let ((notes (find-file-noselect file)))
        (setq pi-review--session
              (list :root (expand-file-name root) :scope scope
                    :notes notes :review review :frame (selected-frame)))
        (with-current-buffer notes
          (pi-review-notes-mode 1)
          ;; Hand edits to the notes reach the markers when the buffer is saved.
          (add-hook 'after-save-hook #'pi-review--refresh-markers nil t)
          (add-hook 'kill-buffer-hook #'pi-review--on-kill-notes nil t))
        (with-current-buffer review (pi-review-mode 1))
        (set-frame-parameter nil 'pi-review t)
        (let ((window (split-window-below (- (max 6 (/ (window-total-height) 3))))))
          (set-window-buffer window notes))
        (pi-review--refresh-markers)
        :started))))

(with-eval-after-load 'magit-mode
  (add-hook 'magit-refresh-buffer-hook #'pi-review--after-magit-refresh))

(provide 'pi-review)
;;; pi-review.el ends here
