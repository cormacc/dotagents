#!/usr/bin/env bash
# Builds the fixture for the eval case of this name in the current, empty directory.
set -euo pipefail
git init -q -b main
git config user.name fixture
git config user.email fixture@example.org
mkdir greeter
printf 'import type { ExtensionAPI } from "@earendil-works/pi-coding-agent";\n\nexport default function (pi: ExtensionAPI) {\n  pi.on("session_start", async (_event, ctx) => {\n    ctx.ui.notify("greeter loaded", "info");\n  });\n}\n' > greeter/index.ts
printf '# greeter\n\nShows a notice when a session starts.\n' > greeter/README.md
git add -A
git commit -qm fixture
