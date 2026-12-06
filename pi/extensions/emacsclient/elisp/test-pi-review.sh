#!/usr/bin/env bash
# Runs the pi-review ERT suite in emacs --batch.
#
# Magit is not in a bare Emacs. Set PI_REVIEW_LOAD_PATH (colon-separated
# directories) to supply it; otherwise this script adds the package build
# directories of a local elpaca or package.el install when they exist. Without
# Magit, the Magit tests are skipped and ERT names them.
set -euo pipefail

cd "$(dirname "$0")"

args=()
add_dir() { [[ -d "$1" ]] && args+=(-L "$1"); return 0; }

if [[ -n "${PI_REVIEW_LOAD_PATH:-}" ]]; then
  IFS=: read -r -a dirs <<<"$PI_REVIEW_LOAD_PATH"
  for d in "${dirs[@]}"; do add_dir "$d"; done
else
  for base in "$HOME/.config/emacs/elpaca/builds" "$HOME/.emacs.d/elpaca/builds" \
              "$HOME/.config/emacs/elpa" "$HOME/.emacs.d/elpa"; do
    [[ -d "$base" ]] || continue
    for d in "$base"/*/; do add_dir "$d"; done
  done
fi

exec emacs --batch -Q "${args[@]}" -L . -l pi-review-test.el -f ert-run-tests-batch-and-exit
