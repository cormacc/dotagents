# Draft issue: a submodule's main checkout is treated as a linked worktree

Target: herdr-app (bundled `sheet-side` and `worktree` mods). Status: draft for the owner to file. Not filed.

## Title

Submodule checkout is shown and handled as a linked worktree

## Body

**Version:** herdr-app 0.1.20, Linux; git 2.56.1.

Three shipped mods decide that a folder is a linked worktree by comparing `git rev-parse --git-common-dir` with `<show-toplevel>/.git`:

- `mods/sheet-side/spaces.js` (Git read for a space): ``linked: repo !== `${top}/.git` ``
- `mods/sheet-side/menus.js` (space menu): ``common === `${top}/.git` ? "main" : "linked" ``
- `mods/worktree/main.js` (`main` is the common directory without `/.git`): `linked: main !== top.out`

That holds only when the git directory is `<top>/.git`. In the main checkout of a submodule, the git directory is under the superproject, so the test says "linked":

```console
$ cd ~/dotfiles/agents          # main checkout of a submodule
$ git rev-parse --path-format=absolute --show-toplevel
/home/cormacc/dotfiles/agents
$ git rev-parse --path-format=absolute --git-common-dir
/home/cormacc/dotfiles/.git/modules/agents
$ git rev-parse --absolute-git-dir
/home/cormacc/dotfiles/.git/modules/agents
```

The same applies to a checkout made with `git clone --separate-git-dir` or with `GIT_DIR` set.

**Effects seen in code (not all exercised):**

- Spaces: the submodule's main checkout is not a "main" for its repository, so its linked worktrees do not nest under it, and the checkout itself can nest under another space of the same repository.
- Space menu: "Remove worktree" is offered for the main checkout. We did not run it; `git worktree remove` would run with the superproject's `.git/modules/<name>` folder as `-C`.
- Worktree dialog: the repository's "main" is a git directory, not a checkout.

**Suggested fix:** compare the git directory with the common directory. A linked worktree is the only case in which they differ:

```js
const [gitDir, common] = await both(
  exec("git", ["rev-parse", "--absolute-git-dir"], { cwd, on }),
  exec("git", ["rev-parse", "--path-format=absolute", "--git-common-dir"], { cwd, on }),
);
const linked = gitDir.stdout.trim() !== common.stdout.trim();
```

For the main checkout's path (the `worktree` dialog's `main`), keep the `/.git` rule when the common directory ends in `/.git`. Otherwise read `git --git-dir=<common> config core.worktree` and resolve it against the common directory: in this submodule it is `../../../agents`, which gives `/home/cormacc/dotfiles/agents`. Do not use `git --git-dir=<common> rev-parse --show-toplevel`: without `core.worktree` it prints the current folder. Do not use `git worktree list --porcelain`: in this submodule its first entry is `/home/cormacc/dotfiles/.git/modules/agents`, the git directory.

We used this comparison in a personal fork of the 0.1.15 `spaces` mod. It nested submodule worktrees under their main checkout correctly, with no change for ordinary repositories.
