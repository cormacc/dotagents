import test from "node:test";
import assert from "node:assert/strict";
import { readFileSync, mkdtempSync, mkdirSync, writeFileSync, symlinkSync, rmSync } from "node:fs";
import { spawnSync } from "node:child_process";
import { resolve, join } from "node:path";

const layout = JSON.parse(readFileSync("herdr-app/layouts/herdr-orch.json", "utf8"));
const wiringPath = process.env.HERDR_APP_WIRING;
const leaves = ["mods/herdr-orch", "mods/system", "mods/org-tasks", "mods/emacs-magit", "mods/emacs-plan", "layouts/herdr-orch.json", "AGENTS.local.md"];
// Each local mod with its number of blocks: the task widget, its board and its button.
const localMods = [["org-tasks", 3], ["herdr-orch", 1], ["system", 1]];

// Every mod the layout names, including pane header mods inside a tab block.
const mods = value => {
  const found = [];
  const walk = node => {
    if (Array.isArray(node)) node.forEach(walk);
    else if (node && typeof node === "object") {
      if (typeof node.mod === "string") found.push(node.mod);
      Object.values(node).forEach(walk);
    }
  };
  walk(value);
  return found;
};

// The layout is shipped `main` plus the local blocks (scripts/herdr-app-layout.bb).
function validateLayout(value) {
  const work = value.children.find(x => x.id === "work");
  // The task widget sits at the foot of the work column; its id is the
  // `layout.toggle` target that the README's key binding names.
  const ids = work.children.map(x => x.id);
  assert.deepEqual(ids.slice(ids.indexOf("work-body")), ["work-body", "org-tasks", "work-bottom"]);
  const sidebar = value.children.find(x => x.id === "sidebar");
  const side = sidebar.children.map(x => x.id);
  assert.deepEqual(side.slice(side.indexOf("sidebar-lists")), ["sidebar-lists", "system", "herdr-orch", "sidebar-footer"]);
  const used = mods(value);
  for (const name of ["sheet-side", "sheet-tabs", "sheet-pane", "files", "changes"])
    assert.ok(used.includes(name), name);
  // The tabs keep the row's free width and the window drag; the board is beside the panes.
  const row = work.children.find(x => x.id === "tab-row");
  assert.deepEqual(row.children.map(x => [x.id, x.window_drag]), [["tabs", true], ["org-kanban-button", true]]);
  const sheet = work.children.find(x => x.id === "work-body").children.find(x => x.id === "sheet");
  const board = sheet.children.findIndex(x => x.id === "org-kanban");
  assert.deepEqual([sheet.children[board - 1].id, sheet.children[board + 1].id], ["main", "panel"]);
  assert.equal(sheet.children[board].hidden, true);
  // One block per local mod part: a docked copy would repeat one.
  for (const [name, count] of localMods)
    assert.equal(used.filter(m => m === name).length, count, name);
  assert.deepEqual(value.cloned_from?.name, "main");
}

// One `herdrAppLeaves` list drives both the links and the activation guard.
function leafList(value) {
  const block = value.match(/herdrAppLeaves = \[([\s\S]*?)\];/);
  assert.ok(block, "herdrAppLeaves list");
  return [...block[1].matchAll(/"([^"]+)"/g)].map(m => m[1]);
}

function validateWiring(value) {
  assert.deepEqual(leafList(value).toSorted(), leaves.toSorted(), "leaf list");
  assert.ok(value.includes('herdrAppConfig = "${config.home.homeDirectory}/.config/herdr-app";'), "app config");
  assert.match(value, /lib\.nameValuePair "\$\{herdrAppConfig\}\/\$\{leaf\}" \(link "\$\{agentsRoot\}\/herdr-app\/\$\{leaf\}"\)\)\s+herdrAppLeaves/, "leaf links");
  assert.match(value, /check_herdr_leaf app "\$\{herdrAppConfig\}\/\$\{leaf\}" "\$\{agentsRoot\}\/herdr-app\/\$\{leaf\}"\s+''\) herdrAppLeaves/, "leaf guard");
  assert.ok(value.includes('lib.hm.dag.entryBefore [ "writeBoundary" ]'));
  // keys.json is linked on every platform, from that platform's key table.
  const keys = ['"${config.home.homeDirectory}/.config/herdr-app/keys.json"', '"${agentsRoot}/herdr-app/keys.${herdrAppKeysPlatform}.json"'];
  assert.ok(value.includes('herdrAppKeysPlatform = if pkgs.stdenv.hostPlatform.isDarwin then "darwin" else "linux";'), "keys platform");
  assert.ok(value.includes(`${keys[0]} = link ${keys[1]};`), "keys link");
  assert.ok(value.includes('keys="${herdrAppConfig}/keys.json"') && value.includes(`check_herdr_leaf app "$keys" ${keys[1]}`), "keys guard");
}

test("each platform has a key table that binds the org-tasks actions", () => {
  for (const platform of ["darwin", "linux"]) {
    const actions = Object.values(JSON.parse(readFileSync(`herdr-app/keys.${platform}.json`, "utf8")).global);
    for (const action of ["org-tasks.select", "org-tasks.pin", "layout.toggle:org-tasks", "layout.toggle:org-kanban"])
      assert.ok(actions.includes(action), `${platform}: ${action}`);
  }
});

test("platform pin chords dispatch the mod action without replacing select or app defaults", () => {
  const darwin = JSON.parse(readFileSync("herdr-app/keys.darwin.json", "utf8")).global;
  const linux = JSON.parse(readFileSync("herdr-app/keys.linux.json", "utf8")).global;
  assert.equal(darwin["cmd-alt-t"], "org-tasks.pin");
  assert.equal(linux["ctrl-alt-p"], "org-tasks.pin");
  assert.equal(darwin["cmd-alt-k"], "layout.toggle:org-kanban");
  assert.equal(linux["ctrl-alt-shift-k"], "layout.toggle:org-kanban");
  assert.equal(linux["alt-k"], "pane.go:up");
  assert.equal(darwin["cmd-shift-t"], "org-tasks.select");
  assert.equal(linux["ctrl-alt-t"], "org-tasks.select");
  assert.equal(linux["ctrl-shift-t"], "tab.new");
  assert.equal(linux["ctrl-shift-o"], "pane.split:right");
});

test("layout validator rejects a missing sidebar widget", () => {
  validateLayout(layout);
  const bad = structuredClone(layout);
  const sidebar = bad.children.find(x => x.id === "sidebar");
  sidebar.children = sidebar.children.filter(x => x.id !== "system");
  assert.throws(() => validateLayout(bad));
});

test("layout validator rejects a docked second copy of a local mod", () => {
  const bad = structuredClone(layout);
  bad.children.find(x => x.id === "work").children.push({ id: "b1", type: "block", content: { mod: "org-tasks" } });
  assert.throws(() => validateLayout(bad));
});

test("every local mod keeps place none, so the app docks no copy into the tracked layout", () => {
  for (const name of [...localMods.map(([name]) => name), "emacs-magit", "emacs-plan"])
    assert.equal(JSON.parse(readFileSync(`herdr-app/mods/${name}/mod.json`, "utf8")).place, "none", name);
});

test("layout validator rejects a missing task widget", () => {
  const bad = structuredClone(layout);
  const work = bad.children.find(x => x.id === "work");
  work.children = work.children.filter(x => x.id !== "org-tasks");
  assert.throws(() => validateLayout(bad));
});

test("parent wiring validators reject missing leaf", { skip: wiringPath === undefined }, () => {
  const wiring = readFileSync(wiringPath, "utf8");
  validateWiring(wiring);
  assert.throws(() => validateWiring(wiring.replace('"mods/system"', '"mods/other"')));
  assert.throws(() => validateWiring(wiring.replace('check_herdr_leaf app "${herdrAppConfig}/${leaf}"', 'true "${herdrAppConfig}/${leaf}"')));
  assert.throws(() => validateWiring(wiring.replace('herdr-app/keys.${herdrAppKeysPlatform}.json";', 'herdr-app/keys.json";')));
  assert.throws(() => validateWiring(wiring.replace('else "linux";', 'else "darwin";')));
});

test("collision guard rejects foreign files, directories and dangling links", { skip: wiringPath === undefined }, () => {
  const wiring = readFileSync(wiringPath, "utf8");
  const match = wiring.match(/check_herdr_leaf\(\) \{([\s\S]*?)\n        \}/);
  assert.ok(match);
  const dir = mkdtempSync(resolve(".tmp/herdr-leaves-"));
  const fn = `check_herdr_leaf() {${match[1]}\n}`
    .replaceAll('${pkgs.coreutils}/bin/readlink', 'readlink')
    .replaceAll('${builtins.storeDir}', dir);
  try {
    const source = join(dir, "source"), target = join(dir, "target");
    writeFileSync(source, "same");
    const check = () => spawnSync("bash", ["-c", `${fn}\ncheck_herdr_leaf app "$1" "$2"`, "guard", target, source], { encoding: "utf8" });
    assert.equal(check().status, 0);
    writeFileSync(target, "same");
    assert.equal(check().status, 1);
    rmSync(target);
    mkdirSync(target);
    assert.equal(check().status, 1);
    rmSync(target, { recursive: true });
    symlinkSync(join(dir, "missing"), target);
    assert.equal(check().status, 1);
    rmSync(target);
    symlinkSync(source, target);
    assert.equal(check().status, 1);
    rmSync(target);
    const generation = join(dir, "fixture-home-manager-files");
    mkdirSync(generation);
    symlinkSync(source, join(generation, "entry"));
    symlinkSync(join(generation, "entry"), target);
    assert.equal(check().status, 0);
    const alias = join(dir, "alias");
    symlinkSync(dir, alias);
    assert.equal(spawnSync("bash", ["-c", `${fn}\ncheck_herdr_leaf app "$1" "$2"`, "guard", target, join(alias, "source")]).status, 0);
    for (const failedPath of [target, source]) {
      for (const outcome of ["return 1", "return 0"]) {
        const override = `readlink() { if [ "$1" = -f ] && [ "$2" = "$FAIL_PATH" ]; then ${outcome}; fi; command readlink "$@"; }`;
        assert.equal(spawnSync("bash", ["-c", `${override}\n${fn}\ncheck_herdr_leaf app "$1" "$2"`, "guard", target, source], { env: { ...process.env, FAIL_PATH: failedPath } }).status, 1);
      }
    }
    rmSync(source);
    assert.equal(check().status, 1);
    assert.equal(spawnSync("bash", ["-c", `${fn}\ncheck_herdr_leaf app "$1" "$2"`, "guard", target, ""]).status, 1);
  } finally {
    rmSync(dir, { recursive: true, force: true });
  }
});

test("the command palette lists the org-tasks and quota actions", () => {
  const palette = name => JSON.parse(readFileSync(`herdr-app/mods/${name}/mod.json`, "utf8")).palette ?? [];
  const entries = [...palette("org-tasks"), ...palette("herdr-orch")].map(e => [e.command, e.args?.id ?? null]);
  for (const want of [["org-tasks.select", null], ["org-tasks.pin", null], ["layout.toggle", "org-tasks"], ["layout.toggle", "org-kanban"], ["herdr-orch.menu", null], ["herdr-orch.refresh", null]])
    assert.ok(entries.some(e => e[0] === want[0] && e[1] === want[1]), want.join(" "));
  for (const e of [...palette("org-tasks"), ...palette("herdr-orch")]) assert.ok(e.title, "each entry has a title");
});
