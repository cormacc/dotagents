#!/usr/bin/env bash
# Builds the fixture for the eval case of this name in the current, empty directory.
set -euo pipefail
git init -q -b main
git config user.name fixture
git config user.email fixture@example.org
printf 'def total(xs):\n    return sum(xs)\n' > totals.py
printf 'timeout = 30\nretries = 1\n' > settings.toml
printf '# App\n' > README.md
git add -A
git commit -qm fixture
printf 'def total(xs):\n    return sum(x for x in xs if x is not None)\n' > totals.py
printf 'timeout = 30\nretries = 5\n' > settings.toml
printf 'scratch\n' > notes.txt
