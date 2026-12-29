#!/usr/bin/env bash
# Builds the fixture for the eval case of this name in the current, empty directory.
set -euo pipefail
git init -q -b main
git config user.name fixture
git config user.email fixture@example.org
printf 'def purge(items, dry_run=False):\n    removed = [i for i in items if i.get("expired")]\n    for i in removed:\n        items.remove(i)\n    return removed\n' > purge.py
printf 'import unittest\nfrom purge import purge\n\n\nclass PurgeTest(unittest.TestCase):\n    def test_purge_removes_expired(self):\n        items = [{"id": 1, "expired": True}]\n        purge(items)\n        self.assertEqual(items, [])\n' > test_purge.py
git add -A
git commit -qm fixture
git checkout -qb feature
printf 'def purge(items, dry_run=False):\n    removed = [i for i in items if i.get("expired")]\n    if not dry_run:\n        for i in removed:\n            items.remove(i)\n    return removed\n' > purge.py
printf '\n    def test_dry_run_keeps_items(self):\n        items = [{"id": 1, "expired": False}]\n        purge(items, dry_run=True)\n        self.assertEqual(len(items), 1)\n' >> test_purge.py
printf '.tmp/\n__pycache__/\n' > .gitignore
git add -A
git commit -qm 'feat: honour dry_run in purge'
