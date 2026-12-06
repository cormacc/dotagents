import assert from "node:assert/strict";
import { withoutNoModelsWarning } from "./support/rpc.ts";

const warning =
  "Warning: No models available. Use /login to log into a provider via OAuth or API key. See:\n" +
  "  /nix/store/x-pi/docs/providers.md\n" +
  "  /nix/store/x-pi/docs/models.md\n";

assert.equal(withoutNoModelsWarning(warning), "", "the installed-Pi warning block is removed");
assert.equal(withoutNoModelsWarning(`${warning}Error: boom\n`), "Error: boom\n", "later stderr text is kept");
assert.equal(withoutNoModelsWarning("Error: boom\n"), "Error: boom\n", "other stderr text is kept");
assert.equal(withoutNoModelsWarning(""), "");
console.log("ok - withoutNoModelsWarning removes only the no-models warning");
