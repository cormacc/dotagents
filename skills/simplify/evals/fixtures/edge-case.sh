#!/usr/bin/env bash
# Builds the fixture for the eval case of this name in the current, empty directory.
set -euo pipefail
git init -q -b main
git config user.name fixture
git config user.email fixture@example.org
printf '# Import tool\n\nOne person runs this script by hand on exports from several vendors.\n' > README.md
printf 'def parse_ids(text):\n    ids = []\n    for part in text.split(","):\n        part = part.strip()\n        if part == "":\n            continue\n        ids.append(int(part))\n    return ids\n' > ids.py
git add -A
git commit -qm fixture
