;;; pi-review-test.el --- ERT tests for pi-review.el -*- lexical-binding: t; -*-

;;; Commentary:

;; Run with test-pi-review.sh, which puts Magit on the load path when it
;; can find it.  Tests that need Magit are skipped, and named, without it.

;;; Code:

(require 'ert)
(require 'cl-lib)
(require 'pi-review)

(defvar pi-review-test--have-magit (require 'magit nil t))

(defun pi-review-test--git (dir &rest args)
  "Run git ARGS in DIR and signal on failure."
  (let ((default-directory (file-name-as-directory dir))
        (process-environment (append '("GIT_AUTHOR_NAME=t" "GIT_AUTHOR_EMAIL=t@example.com"
                                       "GIT_COMMITTER_NAME=t" "GIT_COMMITTER_EMAIL=t@example.com"
                                       "GIT_CONFIG_GLOBAL=/dev/null" "GIT_CONFIG_NOSYSTEM=1")
                                     process-environment)))
    (with-temp-buffer
      (unless (zerop (apply #'process-file "git" nil t nil args))
        (error "git %S failed: %s" args (buffer-string))))))

(defun pi-review-test--write (dir file content)
  (with-temp-file (expand-file-name file dir) (insert content)))

(defun pi-review-test--repo (&optional clean)
  "Return a temporary repository; unless CLEAN, with staged working-tree changes.
The changes modify a.txt, rename old.txt to new.txt with an edit, and add added.txt."
  (let ((dir (make-temp-file "pi-review-test-" t)))
    (pi-review-test--git dir "init" "-q" "-b" "main")
    (pi-review-test--write dir "a.txt" "one\ntwo\nthree\nfour\nfive\n")
    (pi-review-test--write dir "old.txt" "alpha\nbeta\ngamma\ndelta\nepsilon\nzeta\n")
    (pi-review-test--git dir "add" "-A")
    (pi-review-test--git dir "commit" "-q" "-m" "init")
    (unless clean
      (pi-review-test--write dir "a.txt" "one\nTWO-A\nTWO-B\nthree\nfive\n")
      (pi-review-test--git dir "mv" "old.txt" "new.txt")
      (pi-review-test--write dir "new.txt" "alpha\nbeta\nGAMMA\ndelta\nepsilon\nzeta\n")
      (pi-review-test--write dir "added.txt" "fresh\n")
      (pi-review-test--git dir "add" "-A"))
    dir))

(defun pi-review-test--notes-file (dir)
  (let ((file (expand-file-name "notes.org" (make-temp-file "pi-review-notes-" t))))
    (with-temp-file file
      (insert "#+PI_REVIEW_ROOT: " dir "\n#+PI_REVIEW_SCOPE: git-diff\n#+PI_REVIEW_STATUS: pending\n"))
    file))

(defun pi-review-test--read (file)
  (with-temp-buffer (insert-file-contents file) (buffer-string)))

(defmacro pi-review-test--with-review (spec &rest body)
  "Start a review per SPEC (DIR NOTES SCOPE &optional CLEAN) and run BODY.
DIR and NOTES are bound; the review and its buffers are removed afterwards."
  (declare (indent 1))
  (let ((dir (nth 0 spec)) (notes (nth 1 spec)) (scope (nth 2 spec)) (clean (nth 3 spec)))
    `(let* ((,dir (pi-review-test--repo ,clean))
            (,notes (pi-review-test--notes-file ,dir))
            (result (pi-review-start ,dir ,scope ,notes)))
       (unwind-protect
           (progn (ignore result) ,@body)
         (when pi-review--session
           (let ((review (plist-get pi-review--session :review)))
             (pi-review--end "cancelled")
             (when (buffer-live-p review) (kill-buffer review))))
         (dolist (b (buffer-list))
           (when (string-prefix-p (file-name-as-directory ,dir)
                                  (or (buffer-local-value 'default-directory b) ""))
             (kill-buffer b)))
         (delete-directory ,dir t)
         (delete-directory (file-name-directory ,notes) t)))))

(defun pi-review-test--goto (regexp)
  "Move point to the start of the first line in the review buffer matching REGEXP."
  (set-buffer (plist-get pi-review--session :review))
  (goto-char (point-min))
  (unless (re-search-forward regexp nil t) (error "No line matches %s" regexp))
  (goto-char (line-beginning-position)))

;;;; Diff scope

(ert-deftest pi-review-start-shows-diff-and-notes ()
  (skip-unless pi-review-test--have-magit)
  (pi-review-test--with-review (dir notes "git-diff")
    (should (eq result :started))
    (should (with-current-buffer (plist-get pi-review--session :review)
              (derived-mode-p 'magit-diff-mode)))
    (should (equal (mapcar #'window-buffer (window-list))
                   (list (plist-get pi-review--session :review)
                         (plist-get pi-review--session :notes))))
    (should (with-current-buffer (plist-get pi-review--session :notes) pi-review-notes-mode))))

(ert-deftest pi-review-start-ignores-a-side-window-rule-for-magit ()
  ;; A user rule that puts Magit diffs in a side window made the notes split
  ;; fail with "Cannot split side window".
  (skip-unless pi-review-test--have-magit)
  (let ((display-buffer-alist
         '(((derived-mode . magit-diff-mode) (display-buffer-in-side-window) (side . right)))))
    (pi-review-test--with-review (dir notes "git-diff")
      (should (eq result :started))
      (should-not (window-parameter (get-buffer-window (plist-get pi-review--session :review)) 'window-side))
      (should (equal (mapcar #'window-buffer (window-list))
                     (list (plist-get pi-review--session :review)
                           (plist-get pi-review--session :notes)))))))

(ert-deftest pi-review-failed-start-leaves-no-session-or-notes-buffer ()
  (let* ((dir (pi-review-test--repo))
         (notes (pi-review-test--notes-file dir))
         (before (pi-review-test--read notes)))
    (unwind-protect
        (progn
          (cl-letf (((symbol-function 'split-window-below)
                     (lambda (&rest _) (error "Cannot split side window or parent of side window"))))
            (should-error (pi-review-start dir "file:a.txt" notes)))
          (should (null pi-review--session))
          (should-not (get-file-buffer notes))
          (should (string= before (pi-review-test--read notes)))
          (pi-review-abandon notes)
          (should (string-match-p "^#\\+PI_REVIEW_STATUS: cancelled$" (pi-review-test--read notes))))
      (dolist (b (buffer-list))
        (when (string-prefix-p (file-name-as-directory dir)
                               (or (buffer-local-value 'default-directory b) ""))
          (kill-buffer b)))
      (delete-directory dir t)
      (delete-directory (file-name-directory notes) t))))

(ert-deftest pi-review-empty-diff-shows-nothing ()
  (skip-unless pi-review-test--have-magit)
  (delete-other-windows)
  (let ((before (window-buffer)))
    (pi-review-test--with-review (dir notes "git-diff" t)
      (should (eq result :empty))
      (should (null pi-review--session))
      (should (equal (list before) (mapcar #'window-buffer (window-list)))))))

(ert-deftest pi-review-location-for-added-removed-context-and-headers ()
  (skip-unless pi-review-test--have-magit)
  (pi-review-test--with-review (dir notes "git-diff")
    (pi-review-test--goto "^\\+TWO-B$")
    (should (equal (pi-review--location-at-point) '(:path "a.txt" :start 3 :end 3 :side "added")))
    (pi-review-test--goto "^-four$")
    (should (equal (pi-review--location-at-point) '(:path "a.txt" :start 4 :end 4 :side "deleted")))
    (pi-review-test--goto "^ three$")
    (should (null (pi-review--location-at-point)))
    (should-error (pi-review-fix "x") :type 'user-error)
    (pi-review-test--goto "^@@ ")
    (should (null (pi-review--location-at-point)))
    (pi-review-test--goto "a\\.txt$")
    (should (null (pi-review--location-at-point)))
    (should-error (pi-review-discuss "x") :type 'user-error)))

(ert-deftest pi-review-location-in-a-rename-and-an-added-file ()
  (skip-unless pi-review-test--have-magit)
  (pi-review-test--with-review (dir notes "git-diff")
    (pi-review-test--goto "^\\+GAMMA$")
    (should (equal (pi-review--location-at-point) '(:path "new.txt" :start 3 :end 3 :side "added")))
    (pi-review-test--goto "^-gamma$")
    (should (equal (pi-review--location-at-point) '(:path "old.txt" :start 3 :end 3 :side "deleted")))
    (pi-review-test--goto "^\\+fresh$")
    (should (equal (pi-review--location-at-point) '(:path "added.txt" :start 1 :end 1 :side "added")))))

(ert-deftest pi-review-region-gives-a-range-on-one-side ()
  (skip-unless pi-review-test--have-magit)
  (pi-review-test--with-review (dir notes "git-diff")
    (transient-mark-mode 1)
    (pi-review-test--goto "^\\+TWO-A$")
    (set-mark (point))
    (forward-line 2)                    ; region ends at the start of the line after +TWO-B
    (activate-mark)
    (should (equal (pi-review--location-at-point) '(:path "a.txt" :start 2 :end 3 :side "added")))
    (pi-review-test--goto "^-two$")
    (set-mark (point))
    (pi-review-test--goto "^\\+TWO-A$")
    (end-of-line)
    (activate-mark)
    ;; A region across sides is refused.
    (should (null (pi-review--location-at-point)))
    (deactivate-mark)))

(ert-deftest pi-review-notes-markers-toggle-and-change-note ()
  (skip-unless pi-review-test--have-magit)
  (pi-review-test--with-review (dir notes "git-diff")
    (pi-review-test--goto "^\\+TWO-A$")
    (pi-review-fix "Rename\n* starred line")
    (pi-review-test--goto "^-four$")
    (pi-review-discuss "Why?")
    (pi-review-test--goto "^\\+GAMMA$")
    (pi-review-file-note "DISCUSS" "Split?")
    (pi-review-change-note "FIX" "Add tests")
    (pi-review-change-note "DISCUSS" "Overall?")
    (let ((text (pi-review-test--read notes)))
      (should (string-match-p "^\\* FIX a\\.txt:2 (added)\nRename\n,\\* starred line\n" text))
      (should (string-match-p "^\\* DISCUSS a\\.txt:4 (deleted)\nWhy\\?\n" text))
      (should (string-match-p "^\\* DISCUSS new\\.txt\nSplit\\?\n" text))
      (should (string-match-p "^\\* DISCUSS REVIEW\nOverall\\?\n" text))
      (should-not (string-match-p "REVIEW\nAdd tests" text))
      (should (= 1 (cl-count-if (lambda (l) (string-match-p "REVIEW$" l)) (split-string text "\n")))))
    (let ((marks (lambda ()
                   (with-current-buffer (plist-get pi-review--session :review)
                     (sort (mapcar (lambda (ov)
                                     (list (buffer-substring-no-properties (overlay-start ov) (overlay-end ov))
                                           (overlay-get ov 'pi-review-intent)))
                                   (cl-remove-if-not (lambda (ov) (overlay-get ov 'pi-review))
                                                     (overlays-in (point-min) (point-max))))
                           (lambda (a b) (string< (car a) (car b))))))))
      (should (equal (funcall marks) '(("+TWO-A" "FIX") ("-four" "DISCUSS"))))
      (with-current-buffer (plist-get pi-review--session :notes)
        (goto-char (point-min))
        (re-search-forward "^Rename$")
        (pi-review-toggle-intent))
      (should (string-match-p "^\\* DISCUSS a\\.txt:2 (added)$" (pi-review-test--read notes)))
      (should (equal (funcall marks) '(("+TWO-A" "DISCUSS") ("-four" "DISCUSS"))))
      (should-error (pi-review-toggle-intent) :type 'user-error))))

;;;; File scope

(ert-deftest pi-review-file-scope-locations-and-markers ()
  (pi-review-test--with-review (dir notes "file:a.txt")
    (should (eq result :started))
    (with-current-buffer (plist-get pi-review--session :review)
      (should (equal (file-name-nondirectory buffer-file-name) "a.txt"))
      (goto-char (point-min))
      (forward-line 1)
      (should (equal (pi-review--location-at-point) '(:path "a.txt" :start 2 :end 2)))
      (transient-mark-mode 1)
      (set-mark (point))
      (forward-line 2)
      (activate-mark)
      (should (equal (pi-review--location-at-point) '(:path "a.txt" :start 2 :end 3)))
      (pi-review-fix "Range")
      (deactivate-mark)
      (should (string-match-p "^\\* FIX a\\.txt:2-3\nRange\n" (pi-review-test--read notes)))
      (should (= 2 (cl-count-if (lambda (ov) (overlay-get ov 'pi-review))
                                (overlays-in (point-min) (point-max))))))))

;;;; Finish, cancel and kill

(ert-deftest pi-review-finish-cancel-and-kill-write-the-status ()
  (dolist (case '((pi-review-finish . "done")
                  (pi-review-cancel . "cancelled")
                  (kill . "cancelled")))
    (pi-review-test--with-review (dir notes "file:a.txt")
      (if (eq (car case) 'kill)
          (kill-buffer (plist-get pi-review--session :notes))
        (funcall (car case)))
      (should (null pi-review--session))
      (should (string-match-p (concat "^#\\+PI_REVIEW_STATUS: " (cdr case) "$")
                              (pi-review-test--read notes)))
      (should-not (string-match-p "pending" (pi-review-test--read notes))))))

(ert-deftest pi-review-abandon-marks-the-notes-file-cancelled ()
  (let ((file (make-temp-file "pi-review-abandon-" nil ".org")))
    (unwind-protect
        (progn
          (with-temp-file file
            (insert "#+PI_REVIEW_ROOT: /r\n#+PI_REVIEW_SCOPE: git-diff\n#+PI_REVIEW_STATUS: pending\n\n"))
          (pi-review-abandon file)
          (should (string= "#+PI_REVIEW_ROOT: /r\n#+PI_REVIEW_SCOPE: git-diff\n#+PI_REVIEW_STATUS: cancelled\n\n"
                           (pi-review-test--read file)))
          (with-temp-file file (insert "no keyword\n"))
          (pi-review-abandon file)
          (should (string-match-p "^#\\+PI_REVIEW_STATUS: cancelled$" (pi-review-test--read file))))
      (delete-file file))))

(provide 'pi-review-test)
;;; pi-review-test.el ends here
