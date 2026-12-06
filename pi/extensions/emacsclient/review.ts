/**
 * The /review command: annotate a diff or a file in Emacs (pi-review.el),
 * then stage the resulting prompt in pi's editor.
 *
 * Every side effect goes through `ReviewDeps`, so tests drive the whole flow
 * with fakes. The command never sends the prompt: it only calls setEditorText.
 */

import { escapeElispString } from "./elisp.ts";
import type { EmacsclientOptions, EmacsclientResult } from "./emacsclient.ts";
import { composeReviewPrompt, parseNotes, type ReviewStatus } from "./review-notes.ts";

export const DIFF_SCOPES = ["git-diff", "last-commit", "branch"] as const;
export type DiffScope = (typeof DIFF_SCOPES)[number];

type Exec = EmacsclientOptions["exec"];

export interface ReviewDeps {
  /** Runs git; `cwd` is passed as `git -C`. */
  exec: Exec;
  ensureServer: () => Promise<boolean>;
  eval: (elisp: string) => Promise<EmacsclientResult>;
  /** Opens a GUI frame that evaluates `elisp`; resolves to the printed result. */
  openFrame: (elisp: string) => Promise<EmacsclientResult>;
  /** Absolute path of pi-review.el. */
  elispPath: string;
  /** Creates a private directory for one notes file and returns its path. */
  makeTempDir: () => Promise<string>;
  writeFile: (path: string, content: string) => Promise<void>;
  readFile: (path: string) => Promise<string>;
  removeDir: (path: string) => Promise<void>;
  /** Resolves when the file's status is final, or with "aborted" when `signal` aborts. */
  waitForStatus: (path: string, signal: AbortSignal) => Promise<ReviewStatus | "aborted">;
  /** True when a GUI frame can open: a display server, or macOS. */
  hasDisplay: () => boolean;
  fileExists: (path: string) => Promise<boolean>;
  /**
   * Herdr host: when present, the review opens in an Emacs terminal tab on
   * this machine instead of a GUI frame, so it needs no display.
   */
  herdrTab?: HerdrTabHost;
}

export interface HerdrTabHost {
  /** Opens a tab whose Emacs terminal frame evaluates `elisp`; resolves before the elisp runs. */
  open: (elisp: string) => Promise<EmacsclientResult>;
  /** Gives focus back to pi's own tab. */
  focusPi: () => Promise<void>;
}

export interface ReviewUi {
  notify(message: string, type?: "info" | "warning" | "error"): void;
  setEditorText(text: string): void;
}

export type ReviewOutcome =
  | "staged"
  | "empty-notes"
  | "cancelled"
  | "aborted"
  | "empty-scope"
  | "no-server"
  | "no-display"
  | "error";

async function git(deps: ReviewDeps, cwd: string, ...args: string[]) {
  const result = await deps.exec("git", ["-C", cwd, ...args]);
  return { ok: result.code === 0, out: result.stdout.trim() };
}

/** The default branch: origin/HEAD, else main, else master. */
export async function defaultBranch(deps: ReviewDeps, root: string): Promise<string | null> {
  const remote = await git(deps, root, "symbolic-ref", "--quiet", "--short", "refs/remotes/origin/HEAD");
  if (remote.ok && remote.out) return remote.out;
  for (const ref of ["main", "master"]) {
    if ((await git(deps, root, "rev-parse", "--verify", "--quiet", ref)).ok) return ref;
  }
  return null;
}

/** `git diff --quiet` arguments for a scope, or null when the scope has no base. */
async function scopeDiffArgs(deps: ReviewDeps, root: string, scope: DiffScope): Promise<string[] | null> {
  if (scope === "git-diff") return ["HEAD"];
  if (scope === "last-commit") {
    return (await git(deps, root, "rev-parse", "--verify", "--quiet", "HEAD~1")).ok ? ["HEAD~1", "HEAD"] : null;
  }
  const branch = await defaultBranch(deps, root);
  if (!branch) return null;
  const base = await git(deps, root, "merge-base", branch, "HEAD");
  return base.ok ? [base.out] : null;
}

/** True when the scope has changes; mirrors pi-review--diff-empty-p. */
export async function scopeHasChanges(deps: ReviewDeps, root: string, scope: DiffScope): Promise<boolean> {
  const args = await scopeDiffArgs(deps, root, scope);
  if (!args) return false;
  return !(await git(deps, root, "diff", "--quiet", ...args)).ok;
}

/** git-diff when the tree is dirty, else branch when it differs from the default branch, else last-commit. */
export async function defaultScope(deps: ReviewDeps, root: string): Promise<DiffScope> {
  if ((await git(deps, root, "status", "--porcelain")).out !== "") return "git-diff";
  if (await scopeHasChanges(deps, root, "branch")) return "branch";
  return "last-commit";
}

function joinPath(dir: string, file: string): string {
  return file.startsWith("/") ? file : `${dir.replace(/\/$/, "")}/${file}`;
}

function relativeTo(root: string, path: string): string {
  const prefix = root.endsWith("/") ? root : `${root}/`;
  return path.startsWith(prefix) ? path.slice(prefix.length) : path;
}

export function notesHeader(root: string, scope: string): string {
  return `#+PI_REVIEW_ROOT: ${root}\n#+PI_REVIEW_SCOPE: ${scope}\n#+PI_REVIEW_STATUS: pending\n\n`;
}

export function startElisp(elispPath: string, root: string, scope: string, notesFile: string): string {
  const s = escapeElispString;
  return `(progn
  (unless (featurep 'pi-review) (load "${s(elispPath)}" nil t))
  (let ((result (pi-review-start "${s(root)}" "${s(scope)}" "${s(notesFile)}")))
    (when (eq result :empty) (delete-frame))
    (select-frame-set-input-focus (selected-frame))
    result))`;
}

/**
 * Elisp for the Herdr tab host. `emacs-tab` returns before the frame evaluates
 * this, so pi cannot read the result: an empty scope or a start error marks the
 * notes file cancelled, which ends pi's wait.
 */
export function tabStartElisp(elispPath: string, root: string, scope: string, notesFile: string): string {
  const s = escapeElispString;
  return `(progn
  (unless (featurep 'pi-review) (load "${s(elispPath)}" nil t))
  (condition-case err
      (when (eq (pi-review-start "${s(root)}" "${s(scope)}" "${s(notesFile)}") :empty)
        (pi-review-abandon "${s(notesFile)}")
        (delete-frame))
    (error (pi-review-abandon "${s(notesFile)}")
           (message "pi-review: %s" (error-message-string err)))))`;
}

/** Argument completions: the diff scopes, then files below the prefix's directory. */
export function scopeCompletions(prefix: string, files: string[]): { value: string; label: string; description?: string }[] {
  const scopes = DIFF_SCOPES.filter((s) => s.startsWith(prefix)).map((s) => ({
    value: s,
    label: s,
    description: s === "git-diff" ? "uncommitted changes against HEAD"
      : s === "last-commit" ? "HEAD~1..HEAD"
      : "merge-base of the default branch to the working tree",
  }));
  const paths = files.filter((f) => f.startsWith(prefix)).slice(0, 50).map((f) => ({ value: f, label: f }));
  return [...scopes, ...paths];
}

/**
 * Run one review. `signal` stops the wait; the Emacs side is then cancelled
 * best-effort. The notes file is always deleted.
 */
export async function runReview(
  args: string,
  cwd: string,
  ui: ReviewUi,
  deps: ReviewDeps,
  signal: AbortSignal,
): Promise<ReviewOutcome> {
  const top = await git(deps, cwd, "rev-parse", "--show-toplevel");
  const root = top.ok ? top.out : cwd;
  const arg = args.trim();

  let scope: string;
  if ((DIFF_SCOPES as readonly string[]).includes(arg) || arg === "") {
    if (!top.ok) {
      ui.notify("/review: the diff scopes need a git repository; pass a file instead.", "error");
      return "error";
    }
    const diffScope = (arg || (await defaultScope(deps, root))) as DiffScope;
    if (!(await scopeHasChanges(deps, root, diffScope))) {
      ui.notify(`/review: no changes in scope ${diffScope}.`, "info");
      return "empty-scope";
    }
    scope = diffScope;
  } else {
    const file = joinPath(cwd, arg);
    if (!(await deps.fileExists(file))) {
      ui.notify(`/review: no such file or scope: ${arg}`, "error");
      return "error";
    }
    scope = `file:${relativeTo(root, file)}`;
  }

  if (!deps.herdrTab && !deps.hasDisplay()) {
    ui.notify("/review: no graphical display for the Emacs review frame.", "error");
    return "no-display";
  }
  if (!(await deps.ensureServer())) {
    ui.notify("/review: no reachable Emacs server.", "error");
    return "no-server";
  }

  const dir = await deps.makeTempDir();
  const notesFile = `${dir}/notes.org`;
  try {
    await deps.writeFile(notesFile, notesHeader(root, scope));
    const opened = deps.herdrTab
      ? await deps.herdrTab.open(tabStartElisp(deps.elispPath, root, scope, notesFile))
      : await deps.openFrame(startElisp(deps.elispPath, root, scope, notesFile));
    if (!opened.success) {
      ui.notify(`/review: Emacs could not open the review: ${opened.error ?? "unknown error"}`, "error");
      return "error";
    }
    if (opened.data === ":empty") {
      ui.notify(`/review: no changes in scope ${scope}.`, "info");
      return "empty-scope";
    }

    const status = await deps.waitForStatus(notesFile, signal);
    if (status === "aborted") {
      await deps.eval("(when (fboundp 'pi-review-cancel) (ignore-errors (pi-review-cancel)))");
    }
    // The review tab closes on finish or cancel; Herdr does not return focus to pi's tab.
    await deps.herdrTab?.focusPi().catch(() => undefined);
    if (status === "aborted") {
      ui.notify("/review: stopped waiting; the review was cancelled.", "info");
      return "aborted";
    }
    if (status !== "done") {
      ui.notify("/review: review cancelled.", "info");
      return "cancelled";
    }
    const prompt = composeReviewPrompt(parseNotes(await deps.readFile(notesFile)));
    if (!prompt) {
      ui.notify("/review: review finished with no notes.", "info");
      return "empty-notes";
    }
    ui.setEditorText(prompt);
    ui.notify("/review: review prompt staged in the editor.", "info");
    return "staged";
  } finally {
    await deps.removeDir(dir).catch(() => undefined);
  }
}

/** Poll the notes file for a final status. No timeout: only `signal` ends the wait early. */
export function pollForStatus(
  readFile: (path: string) => Promise<string>,
  intervalMs = 500,
): (path: string, signal: AbortSignal) => Promise<ReviewStatus | "aborted"> {
  return (path, signal) =>
    new Promise((resolve) => {
      let timer: ReturnType<typeof setTimeout> | undefined;
      const onAbort = () => {
        if (timer) clearTimeout(timer);
        resolve("aborted");
      };
      if (signal.aborted) return resolve("aborted");
      signal.addEventListener("abort", onAbort, { once: true });
      const tick = async () => {
        if (signal.aborted) return;
        // A save can replace the file; a failed read is retried on the next tick.
        const status = parseNotes(await readFile(path).catch(() => "")).status;
        if (signal.aborted) return;
        if (status === "done" || status === "cancelled") {
          signal.removeEventListener("abort", onAbort);
          resolve(status);
        } else {
          timer = setTimeout(tick, intervalMs);
        }
      };
      tick().catch(() => undefined);
    });
}
