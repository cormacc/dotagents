#!/usr/bin/env bash
# Builds the fixture for the eval case of this name in the current, empty directory.
set -euo pipefail
git init -q -b main
git config user.name fixture
git config user.email fixture@example.org
ot() { command ot --root "$PWD" "$@"; } # never the TASKS.org of a parent directory
unset PI_SESSION_ID
ot init >/dev/null
mkdir -p src
printf 'def slug(s):\n    return s.lower().replace(" ", "-")\n' > src/slug.py
printf '# Slug tool\n' > README.md
id=$(ot create 'Add a slug helper' --body 'Turn a title into a URL slug.' --format json | jq -r .result.id)
ot record create "$id" >/dev/null
rec=$(find design/log -name '*.org' | head -1)
grep '^#+' "$rec" > rec.tmp
cat >> rec.tmp <<'EOR'

* Intent
Give each page a readable URL.

* Summary
*Level:* MVP · *Tests:* smoke · *Docs:* inline

** Acceptance
- [ ] A title with spaces becomes a hyphenated slug. → cmd:`python3 -c 'import sys; sys.path.insert(0, "src"); from slug import slug; assert slug("A b") == "a-b"'`
- [ ] The README documents the helper. → cmd:`grep -q slug.py README.md`

* Plan
** DONE Write the helper
CLOSED: [2026-12-28 Mon 10:00]
:PROPERTIES:
:CUSTOM_ID: PLAN-ID
:END:
Acceptance criteria:
- src/slug.py holds slug().

* Implementation
- src/slug.py holds slug().
EOR
sed "s/PLAN-ID/$(ot uuid)/" rec.tmp > "$rec"
rm rec.tmp
ot status "$id" STARTED >/dev/null
ot select "$id" >/dev/null
git add -A
git commit -qm fixture
