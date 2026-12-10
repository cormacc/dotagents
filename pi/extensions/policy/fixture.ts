/**
 * Test fixture: a home directory with ~/.ssh, a superproject with a submodule,
 * and a directory outside both.
 */

import { execFileSync } from "node:child_process";
import { mkdirSync, mkdtempSync, realpathSync, writeFileSync } from "node:fs";
import { dirname, join } from "node:path";
import { fileURLToPath } from "node:url";

const here = dirname(fileURLToPath(import.meta.url));

// The fixture must not depend on the user's Git configuration (signing, hooks, identity).
const gitEnv = { ...process.env, GIT_CONFIG_GLOBAL: "/dev/null", GIT_CONFIG_NOSYSTEM: "1" };
export function git(cwd: string, ...args: string[]) {
  execFileSync("git", ["-c", "user.name=t", "-c", "user.email=t@t", "-c", "protocol.file.allow=always", ...args], {
    cwd, env: gitEnv, stdio: "pipe",
  });
}
export function put(root: string, rel: string, text = rel) {
  mkdirSync(dirname(join(root, rel)), { recursive: true });
  writeFileSync(join(root, rel), text);
}
function repo(root: string, files: string[]) {
  mkdirSync(root, { recursive: true });
  git(root, "init", "-q", "-b", "main");
  for (const f of files) put(root, f);
  git(root, "add", "-A");
  git(root, "commit", "-q", "-m", "fixture");
}

export interface Fixture {
  base: string;
  home: string;
  outside: string;
  superRoot: string;
  sub: string;
}

export function fixture(prefix: string): Fixture {
  const scratch = join(here, "..", "..", "..", ".tmp");
  mkdirSync(scratch, { recursive: true });
  const base = realpathSync(mkdtempSync(join(scratch, prefix)));
  const home = join(base, "home");
  put(home, ".ssh/config", "Host x\n");
  const outside = join(base, "outside");
  put(outside, "o.txt", "outside\n");
  const subSource = join(base, "sub-source");
  repo(subSource, ["f.txt"]);
  const superRoot = join(base, "super");
  repo(superRoot, ["f.txt", ".env", ".envrc"]);
  git(superRoot, "submodule", "add", "-q", subSource, "sub");
  git(superRoot, "commit", "-q", "-m", "submodule");
  return { base, home, outside, superRoot, sub: join(superRoot, "sub") };
}
