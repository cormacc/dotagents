#!/usr/bin/env bash
# Builds the fixture for the eval case of this name in the current, empty directory.
set -euo pipefail
git init -q -b main
git config user.name fixture
git config user.email fixture@example.org
printf '{ config, pkgs, ... }:\n{\n  home.username = "sam";\n  home.homeDirectory = "/home/sam";\n  home.stateVersion = "25.11";\n  programs.bash.enable = true;\n}\n' > home.nix
git add -A
git commit -qm fixture
