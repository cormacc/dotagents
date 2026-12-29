# Chromium extension

Controls an existing Chromium instance through Chrome DevTools Protocol (CDP).
Chromium must be reachable at `http://localhost:9222`, normally by starting it
with `--remote-debugging-port=9222`, or at the endpoint in `PI_CHROMIUM_CDP`.

## Connection

The environment variable `PI_CHROMIUM_CDP` sets the CDP endpoint as a URL. Unset or empty selects `http://localhost:9222`. An `http://` or `https://` URL selects HTTP discovery (`GET /json/version`) at that host and port. A `ws://` or `wss://` URL connects directly to that browser WebSocket, for example `ws://127.0.0.1:9222/devtools/browser/<id>`, and makes no HTTP request. Any other value fails with an error that names the setting. The extension reads the setting at each connection, so a change applies at the next reconnect. The chromium skill's `browser-start.js` takes its port from the same setting.

Chrome with remote debugging enabled from chrome://inspect lets the extension drive the user's own browser, with its logged-in sessions and open tabs. In this mode Chrome serves no HTTP discovery (`/json/version` and `/json/list` return 404) and asks the user to accept a prompt for each new CDP connection. The setting survives a Chrome restart. Chrome can listen on 9222 or on a port of its own choice (in tests, a second Chrome chose another port while 9222 was busy). The port is the first line of `DevToolsActivePort` in the browser's profile directory. With the default endpoint, or `PI_CHROMIUM_CDP=http://localhost:<port>` for another port, the extension tries the bare browser WebSocket `ws://<host>:<port>/devtools/browser` when HTTP discovery fails on an open port. That path needs no browser ID. While it waits, up to 60 seconds, for the user to accept the prompt, the extension shows a pi notification and a footer status.

To keep prompts to one for each pi session, the extension keeps its connection open and reuses it for all browser tools; concurrent calls share one connection attempt. A new prompt appears after an extension reload, a new pi session, a Chrome restart, or a lost connection, and for each other pi session that uses the browser.

When a connection fails, a TCP probe and the `/json/version` status select the error:

- Port closed :: the error says that no browser listens on the endpoint, and names `browser-start.js` and `PI_CHROMIUM_CDP`.
- Port open, no HTTP discovery, WebSocket fallback failed :: the error names the `/json/version` status, the fallback failure and chrome://inspect mode. A Chrome with remote debugging enabled from chrome://inspect listens without HTTP discovery. Accept the Chrome prompt, or set `PI_CHROMIUM_CDP` to the browser WebSocket URL.
- Discovery works, connection fails :: usually a puppeteer-core that is too old for the running Chrome; see [#Keep puppeteer-core in step with Chrome](#keep-puppeteer-core-in-step-with-chrome).

## Tools

The tools are registered with `exposure: "deferred"` in the `browser` namespace: they are not declared to the model until `tool_search` loads them, for example with the query `browser screenshot`. Most sessions use no browser, so this keeps about 1,800 schema tokens out of every request. `pi/settings.json` enables `tool_search`. The break-even measurement is in [../../../design/log/2026-12-10-harness-improvements-from-jev-note.org](../../../design/log/2026-12-10-harness-improvements-from-jev-note.org).

- `browser_nav`: navigate the selected tab/frame, or open and select a new tab with `newTab: true`.
- `browser_eval`: evaluate asynchronous JavaScript in the selected frame, including cross-origin frames. The code is one expression, or statements that `return` a value.
- `browser_tabs`: list stable tab IDs grouped by browser window; supply `tabId` to select its main frame and enumerate its frames.
- `browser_screenshot`: capture the selected tab viewport or iframe element, optionally after navigation or a selector wait in that frame. Its verification guideline applies to browser-rendered web UI changes, not terminal UI changes.
- `browser_inspect`: query rendered text, explicit raw text, HTML, attributes, counts, visibility, or existence in the selected frame.
- `browser_cookies`: list cookies for the selected frame's URL.
- `browser_pick`: show an overlay inside the selected frame so the user can select DOM elements.
- `browser_viewport`: emulate a viewport (`width`, `height`, optional `deviceScaleFactor`, default 1, and `mobile`, default false) on the selected target's tab through `Emulation.setDeviceMetricsOverride`, or remove the override with `clear: true`. `width` and `height` are both required unless `clear` is set, and `clear` cannot be combined with them. The override applies to the whole tab, stays across navigation, and affects all browser tools on that tab until it is cleared, the tab closes, or the connection is replaced. The result reports the applied metrics in `details.viewport` (`null` after clear).

A layout check at several sizes is a sequence of `browser_viewport` and `browser_screenshot` (or `browser_eval`) calls, for example in one codemode script:

```json
{"tool":"browser_viewport","arguments":{"width":390,"height":844,"deviceScaleFactor":2,"mobile":true}}
{"tool":"browser_screenshot","arguments":{"waitFor":"main"}}
{"tool":"browser_viewport","arguments":{"width":1280,"height":800}}
{"tool":"browser_screenshot","arguments":{"waitFor":"main"}}
{"tool":"browser_viewport","arguments":{"clear":true}}
```

There are no slash commands or default keybindings. The extension has no custom
Pi TUI component; `browser_pick` instead needs a visible browser page and a
user who can interact with its in-page overlay.

## Inspection

`browser_inspect` queries the first CSS match in the selected frame; `count` counts all matches. The default `action: "text"` returns trimmed HTML `innerText`, with rendered line breaks rather than DOM source text. It excludes normal script/style bodies and hidden descendants. With `waitFor: false`, hidden roots and descendants of `display: none` or `content-visibility: hidden` ancestors return an empty string instead of raw text. Non-HTML elements without `innerText` return an empty string; there is no automatic raw-text fallback. This follows rendered-text semantics, not screenshot pixel visibility (for example, opacity and off-screen position do not remove text).

Use `action: "raw"` explicitly for trimmed `textContent`, including script/style bodies and hidden data. Use `waitFor: false` when inspecting a hidden element: the default visible-selector wait also applies to raw extraction. `html`, `attr`, `count`, `visible` and `exists` retain their existing meanings; `attr` requires `attribute`.

Every inspection result string is limited to 12,000 UTF-16 code units, including the appended marker `\n[truncated: result limited to 12000 characters]` when shortened. This cap also applies to `html` and `attr`. Narrow the selector to obtain a smaller result. The target header is outside this limit. Other browser tools are not covered by this cap.

The result has one text content block containing the target header followed by the bounded result. `details` contains `{target, selector, action, result, truncated}`: `result` is always a string (also for counts and booleans), `action` is the resolved action, and `truncated` is a boolean. No unbounded copy is retained in `details`.

```json
{"tool":"browser_inspect","arguments":{"selector":"main"}}
{"tool":"browser_inspect","arguments":{"selector":"script[type='application/json']","action":"raw","waitFor":false}}
```

## Targeting

The implementation in [index.ts](index.ts) and [targets.ts](targets.ts) owns the targeting contract. Every action accepts optional `tabId` and `frameId` parameters and returns the chosen IDs in its text and `details.target`.

- `tabId` is the CDP page target ID, stable for the lifetime of that tab. It is not a tab index or a window ID.
- `frameId` is an opaque handle to a live Puppeteer frame. It is not a CSS selector, URL, name or CDP iframe target ID. Handles stay valid while that frame object lives, including navigation; detached or replaced frames and connection replacement invalidate them. Re-enumerate after reconnecting or reloading the extension.
- Omit both IDs to reuse the exact selection. Tab ordering, focus changes and new tabs do not change it. On the first action, one open tab can be selected implicitly; multiple tabs require an explicit choice.
- An explicit `tabId` without `frameId` selects that tab's main frame. A `frameId` alone uses the selected tab. A frame handle from another tab is rejected.
- Closed tabs and missing frames fail without fallback. Select a live target explicitly to recover. `newTab: true` cannot be combined with target IDs.
- Calls use sequential execution because they share selection state. Use explicit IDs when switching between targets.

`browser_tabs({})` lists tab IDs and titles without URL fields; it does not change the selection. `browser_tabs({tabId})` selects that tab's main frame and returns only that tab's URLs and frames. Each frame entry has `frameId`, `parentFrameId`, `url` and `main`. Target metadata contains only IDs, never a snapshot of other tabs.

Example call sequence (replace placeholders with IDs returned by the tools):

```json
{"tool":"browser_nav","arguments":{"url":"http://localhost:8080/","newTab":true}}
{"tool":"browser_tabs","arguments":{"tabId":"<returned tabId>"}}
{"tool":"browser_inspect","arguments":{"tabId":"<returned tabId>","frameId":"<child frameId>","selector":"h1"}}
{"tool":"browser_eval","arguments":{"code":"document.title"}}
```

The last call runs in the child frame. Optional `url` parameters on inspection and screenshot calls navigate that frame, not its parent tab. Screenshots capture the whole iframe element for a child target; cookies are scoped to that frame's URL.

## Tests

```bash
bash pi/extensions/chromium/test.sh
CHROMIUM=$(command -v chromium) bash pi/extensions/chromium/test.sh
```

Run from the repository root after installing the locked Node dependencies. The runner type-checks the extension and executes routing regressions plus an installed-Pi RPC loading check. `scripts/check.sh` includes this runner. Set `CHROMIUM` to enable the live test, which starts a disposable headless browser and local HTTP server, verifies an out-of-process cross-origin iframe, and exercises frame actions and stale-target rejection. It also checks rendered versus raw inspection beside script/style/hidden siblings, hidden roots, result-string contracts, and output boundaries below, at and above the limit. A second live test connects through a `ws://` `PI_CHROMIUM_CDP` endpoint and checks `browser_viewport` size, device scale factor, screenshot size, persistence across navigation, isolation from another tab, and clear. The live tests do not use the browser on port 9222. The routing regressions also cover the endpoint setting, both connection errors (against a closed port and a local 404 server), the WebSocket fallback (attempted, successful, and skipped when discovery works), and `browser-start.js` against a 404 server. Screenshots remain under repository-root `.tmp/` for visual inspection; the disposable profile is removed.

## Dependencies

Runtime dependency: `puppeteer-core`, pinned to an exact version. The extension uses Pi-hosted `@earendil-works/pi-coding-agent`, `@earendil-works/pi-ai`, `@earendil-works/pi-tui`, and TypeBox 1.x (`typebox`) APIs.

The pin is exact because a range does not track new releases here. Home Manager activation reinstalls only when `package.json` changes, and it ignores the lockfile, so a range resolves once on each host when the manifest changes. Hosts then differ, and none of them follows later releases. Bump the pin at each compatibility review, and when the symptom below appears.

### Keep puppeteer-core in step with Chrome

`puppeteer-core` must understand the running Chrome's target model. When Chrome
is much newer than the pinned puppeteer, `puppeteer.connect()` hangs and every
`browser_*` tool fails with `Connection timeout` (the 5 s race in
`ensureBrowser`), even though `curl http://localhost:9222/json/version` and raw
CDP still work.

Symptom-to-fix: if the CDP HTTP endpoint responds but the tools time out, the
puppeteer-core version is too old for this Chrome. Bump it:

```sh
npm install --save-exact puppeteer-core@latest   # then reload the extension / restart pi
```

Observed once: `puppeteer-core@23.11.1` could not connect to `Chrome/153` (connect never resolved); `@25.12.0` connected in ~34 ms. Each puppeteer-core release names the Chrome version it targets in `PUPPETEER_REVISIONS`.

## Compatibility review

Last review: 2026-10-29, against pi 1.4.0.

- `puppeteer-core` 25.16.0. It targets Chrome 156.0.8078.47.
- Chromium 155.0.8059.84 (Nix, running on port 9222): `puppeteer.connect()` succeeded and listed the open pages. The installed `chromium` 156.0.8078.47 was not running, so the review did not exercise it.
- Checks: type-check against the pi 1.4.0 declarations, and `pi --mode rpc` load with empty stderr.
