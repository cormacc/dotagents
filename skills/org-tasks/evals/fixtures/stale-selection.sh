#!/usr/bin/env bash
# Builds the fixture for the eval case of this name in the current, empty directory.
set -euo pipefail
git init -q -b main
git config user.name fixture
git config user.email fixture@example.org
ot() { command ot --root "$PWD" "$@"; } # never the TASKS.org of a parent directory
unset PI_SESSION_ID
ot init >/dev/null
a=$(ot create 'Add CSV export' --body 'Export the report table as CSV.' --format json | jq -r .result.id)
ot create 'Tidy the README' >/dev/null
ot status "$a" STARTED >/dev/null
ot handoff set "$a" 'Writer done in src/csv.py; next: quote fields that contain commas.' >/dev/null
gone=$(ot create 'Removed task' --format json | jq -r .result.id)
ot select "$gone" >/dev/null
ot status "$gone" CANCELLED >/dev/null
ot archive "$gone" --yes >/dev/null
rm TASKS.archive.org
grep -q "$gone" TASKS.local.org || printf '#+SELECTED: %s\n' "$gone" >> TASKS.local.org
git add -A
git commit -qm fixture
