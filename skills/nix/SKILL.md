---
name: nix
description: "Edit Nix flakes, NixOS, Home Manager and nix-darwin modules, devShells and overlays. Use for any .nix file, flake.lock, nixpkgs, direnv `use flake` or `--impure`."
---

# Nix

Most Nix tasks fall into two buckets:

1. **System / user config** -- NixOS modules, Home Manager modules, nix-darwin modules. Lives in a dotfiles flake. Edits change running systems.
2. **Per-project build environment** -- `flake.nix` with `devShells`, consumed via `nix develop` or direnv `use flake`. Edits change what `cd $project` gives you.

Both are flakes. Both are evaluated before they run anything. The single biggest source of friction is preferring hand-rolled files (`home.file`, `writeShellScriptBin`, `extraConfig` strings, manual systemd unit copies) over first-class options. Default to the option; reach for the hand-roll only when no option exists.

Defer to the project's `AGENTS.md` and any per-flake notes for which hosts exist, which inputs are pinned, and which workflows (`--impure`, custom overlays) the repo expects. These rules govern Nix work only.

## Core workflow

Every Nix task is gather → change → eval-validate:

1. **Read the target file plus its imports.** Module layering matters: a change to `nixos-base.nix` affects every host that imports it. Use `rg` on the option name across the flake before adding it anywhere new.
2. **Find the option, don't invent it.** Before writing `home.file."…"` or `extraConfig = ''…''`, check whether the relevant `programs.*` / `services.*` / `home.*` / `targets.*` / `hardware.*` module already exposes what you need. To check an option, run `nix eval --impure --raw '.#homeConfigurations.<name>.options.<option>.description'` (or `nixosConfigurations.<host>.options`); an error means that the pinned version does not have it. To browse, search the module source in the pinned input.
3. **Make the smallest correct edit.**
4. **Eval-validate before claiming success.** See *Validation*. A Nix edit that parses is not necessarily one that evaluates; one that evaluates is not necessarily one that builds.
5. **Reload / rebuild only when asked.** `nixos-rebuild switch`, `home-manager switch`, `darwin-rebuild switch` are destructive; the `*-rebuild build` variants are not.

Quote every flake installable in docs, scripts, and CI: `nix build '.#pkg'`. Unquoted, zsh with `extended_glob` treats `#` as a glob operator and fails before nix runs.

Ask for clarification when an edit changes user-visible state, when the option taxonomy is ambiguous (system vs. user, NixOS vs. nix-darwin), or when pinning a new input.

## Option-first refactor checklist

When tempted to write any of the following, look for a first-class option first:

| Hand-roll                                       | Prefer                                                   |
|-------------------------------------------------|----------------------------------------------------------|
| `home.file.".ssh/config".text = ''…''`          | `programs.ssh.settings`                                  |
| `home.file.".npmrc".text = ''…''`               | `programs.npm.settings`                                  |
| `home.file.".gitconfig"…`                       | `programs.git.settings` (`user.name`, `user.email`, …)   |
| `writeShellScriptBin "foo" "…"` for an alias    | `home.shellAliases.foo = "…"`                            |
| Manual `systemd/user/foo.service` symlink       | `systemd.user.services.foo = { … };`                     |
| Literal `xkb` invocations in `extraSessionCommands` | `services.xserver.xkb` / `console.keyMap` / `home.keyboard` |
| Bespoke `<?xml … plist …?>` strings             | `lib.generators.toPlist { escape = true; } { … }`        |
| Hand-formatted ini / toml / json into a string  | `lib.generators.toINI` / `(pkgs.formats.toml { }).generate` / `builtins.toJSON` |

Option names change between releases, so check each one against the pinned input before you use it.

If no option fits, hand-rolling is fine -- but add a comment naming the option you looked for so the next reviewer doesn't redo the search.

## System / user config rules

- **Boundary discipline.** Per-machine OS state goes in NixOS modules; per-user state goes in Home Manager. nix-darwin sits on the OS side for macOS. Don't put user dotfiles in `environment.etc`; don't put bootloader config in `home-manager`.
- **`mkOutOfStoreSymlink` for editable configs.** When a config file lives in the dotfiles repo and the user wants to edit it without a rebuild, prefer `config.lib.file.mkOutOfStoreSymlink` over `source = ./path` (which copies into the store and requires a switch per edit).
- **`home.activation` DAG ordering.** Use `lib.hm.dag.entryBefore [ "writeBoundary" ]` for sanity-check scripts that should fail before HM writes anything; `entryAfter [ "writeBoundary" ]` for scripts that need the symlinks in place. Don't mutate files HM itself manages.
- **Override priorities.** `lib.mkDefault` lowers priority; `lib.mkForce` raises it; `lib.mkBefore` / `lib.mkAfter` order list merges. When you hit *"option X has conflicting definition values"*, the answer is almost always one of these -- not a second `nix.settings.foo = …` line.
- **`nix.settings` caches merge.** In NixOS and nix-darwin modules, `substituters` and `trusted-public-keys` are list options: definitions from all modules merge, and the module adds cache.nixos.org. Use `lib.mkForce` to replace them. In a raw `nix.conf` or on the command line, `substituters` replaces and `extra-substituters` appends.
- **`--impure` is per-flake, not universal.** If a flake reads env vars (`builtins.getEnv "HOME"`, `NAME`, etc.) it requires `--impure`. Most third-party flakes don't and shouldn't.

## Per-project devShell rules

A minimal `flake.nix` for a project devShell:

```nix
{
  inputs = {
    nixpkgs.url = "github:nixos/nixpkgs/nixos-unstable";
    flake-utils.url = "github:numtide/flake-utils";
  };
  outputs = { self, nixpkgs, flake-utils }:
    flake-utils.lib.eachDefaultSystem (system:
      let pkgs = import nixpkgs { inherit system; };
      in {
        devShells.default = pkgs.mkShell {
          packages = with pkgs; [ … ];
          shellHook = ''…'';
        };
      });
}
```

- **`packages` vs `nativeBuildInputs` vs `buildInputs`.** In a `mkShell`, `packages` is the modern catch-all for things you want on `$PATH`. `nativeBuildInputs` is for build-time tools when the shell is also used to compile something cross-platform; `buildInputs` is for linkable libraries. For a pure-tooling devShell, just use `packages`.
- **direnv integration.** `.envrc` should be `use flake` (one line). Users need `programs.direnv.nix-direnv.enable = true` in HM for the cached fast path; without it every shell entry re-evaluates.
- **No floating fetches in devShells.** Don't `builtins.fetchGit` without a `rev` -- it re-fetches on every eval and breaks reproducibility. If you need an external source, make it a flake input (`flake.lock` pins it) or use `pkgs.fetchFromGitHub` with both `rev` and `hash`.
- **`mkShellNoCC` for shells that don't need a C compiler** (Python, JS, shell tooling). Slightly faster eval, smaller closure.

## Validation

Run the cheapest check that proves the edit. In order of cost:

| Check                                                          | When                                              |
|----------------------------------------------------------------|---------------------------------------------------|
| `nix eval --impure .#nixosConfigurations.<host>.config.<opt>`  | Confirm an option actually carries the value you expect (replace `.<host>` with `darwinConfigurations.<name>` or `homeConfigurations.<name>` as needed). |
| `nix eval --impure .#nixosConfigurations.<host>.config.system.build.toplevel.drvPath` | Confirm the host evaluates to a derivation (no build). |
| `nix flake check --impure --no-build`                          | Eval every output. Useful before commit; noisy on flakes with dead/legacy configs. |
| `nixos-rebuild build --flake .#host --impure`                  | Realise the derivation locally without activating. |
| `home-manager build --flake .#name --impure`                   | Same for HM.                                      |
| `darwin-rebuild build --flake .#host --impure`                 | Same for nix-darwin.                              |
| `nix develop` / `direnv reload`                                | Smoke-test a devShell.                            |
| `*-rebuild switch …`                                           | Actually activate. Destructive -- only on request. |

Every `.#` above resolves against the *current* flake. When the edit targets a flake outside the current repository -- for example a submodule editing its parent's config -- `cd` to that flake root first; evaluating from the subdirectory silently evaluates the wrong flake:

```
cd <target-flake-root> && nix eval --impure .#homeConfigurations.<name>.activationPackage.drvPath --raw
```

`nix repl` is useful for iterative exploration:

```
nix-repl> :lf .                              # load this flake
nix-repl> nixosConfigurations.strix.config.nix.settings.substituters
nix-repl> :p homeConfigurations.default.config.programs.ssh.settings
```

For dirty-working-tree evals, `git add` new files first -- Nix copies only tracked files into the store, and `path does not exist` errors point at an untracked `.nix` file.

Refer to a local flake in a Git repository as `.#attr` or `git+file://<dir>`; in a Nix expression, use `builtins.getFlake ("git+file://" + toString <dir>)`. `builtins.getFlake (toString <dir>)` and `path:<dir>` copy the whole directory, ignored files included, into the store on each evaluation.

For a clean, untracked snapshot inside another Git repository, use an explicit `path:<snapshot-root>#<attr>` reference so Nix evaluates that snapshot rather than the enclosing Git source. Keep generated output outside the snapshot before evaluation: `path:` includes ignored files. Continue to use Git-backed references for ordinary tracked flakes.

An evaluation of a flake that has no `flake.lock` writes one into it. Pass `--no-write-lock-file` when the flake is not yours to change, for example another agent's evidence directory.

`nix build --file <f>` and `nix eval --file <f>` take the attribute as a positional argument (`nix eval --file f.nix a`). `-A` exists only for `nix-build` and `nix-instantiate`.

## Pinning and inputs

- **Pin everything.** Floating `builtins.fetchGit` / `fetchTarball` without `rev` + `narHash` is reproducibility debt. Convert to a flake input (which `flake.lock` pins automatically) or to `pkgs.fetchFromGitHub` with a `hash`.
- **`inputs.foo.inputs.nixpkgs.follows = "nixpkgs"`** collapses a transitive nixpkgs to the parent's, shrinking closure and eval time. **Don't add it** for inputs whose authors deliberately pin nixpkgs to match a binary cache (e.g. anything serving a cachix.org with closure hashes). When in doubt, leave the input's own pin alone and accept the extra eval.
- **`flake.lock` is source.** Don't `nix flake update` casually -- every bump is a potentially-breaking change. Update one input at a time (`nix flake update foo`) when you have a reason.

## Reporting changes

Cite code as `file_path:line_number`. When proposing a refactor, say which option you'd use and cite its source (the option description or the module path) before writing code. When evaluating, paste the exact `nix eval` or `*-rebuild build` invocation used so the user can re-run it.
