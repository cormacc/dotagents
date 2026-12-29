---
name: chromium
description: "Drive a real Chromium browser: click and fill pages, take screenshots, check layout at several sizes, inspect the DOM and cookies, or let the user pick an element. Use to test or debug a web front end, or for a page that needs JavaScript or the user's login. Not for reading a public page or web search."
---

# Chromium Browser Tools

The `browser_*` tools are deferred: before the first browser call, call `tool_search` with a query such as `browser screenshot` to load them. They connect to the CDP endpoint in `PI_CHROMIUM_CDP`, default `http://localhost:9222`.

- The default endpoint can be the user's own browser, with their logged-in sessions and open tabs. For work that does not need those sessions, prefer a separate browser (see [#Starting the browser](#starting-the-browser)).
- The extension reads `PI_CHROMIUM_CDP` from the pi process, so an `export` in a Bash call has no effect. To change it, ask the user to restart pi with `PI_CHROMIUM_CDP=<url>`.
- A connection error names its fix. If the first call times out on Chrome's permission prompt, ask the user to watch for the prompt, then retry. Do not write your own CDP driver. Connection modes: [../../extensions/chromium/README.md#Connection](../../extensions/chromium/README.md#connection).

## Stable targets

Choose a tab before acting: use `browser_nav` with `newTab: true` to open a new one, or use `browser_tabs` to obtain a stable `tabId`. Unscoped enumeration lists IDs and titles without URL fields. Supply `tabId` to enumerate only that tab's frames and URLs; this also selects its main frame.

All action tools accept `tabId` and `frameId` and return the chosen target. For a cross-origin iframe, pass its opaque `frameId` from `browser_tabs({tabId})` to `browser_inspect` or `browser_eval`; do not traverse it through the parent DOM. Omit both IDs to reuse the exact selected frame. An explicit `tabId` without `frameId` resets to its main frame. With multiple tabs and no selection, choose explicitly rather than relying on focus or ordering.

Closed tabs and missing frames fail without fallback. Select a live tab and re-enumerate frames to recover. Frame handles must be re-enumerated after a reconnect or extension reload. `newTab: true` cannot be combined with target IDs. Full contract: [../../extensions/chromium/README.md#Targeting](../../extensions/chromium/README.md#targeting).

## Workflow

1. **Investigate first**: use `browser_eval` on the chosen target to understand the page before acting:
   ```javascript
   (function() {
     return {
       title: document.title,
       forms: document.forms.length,
       buttons: document.querySelectorAll('button').length,
       inputs: document.querySelectorAll('input').length,
       mainContent: document.body.innerHTML.slice(0, 3000)
     };
   })()
   ```

2. **Target specific elements** based on what you find, then interact.

3. **Use `browser_inspect`** for text, attributes and visibility, `browser_eval` for structure and interaction, and `browser_screenshot` for layout and appearance, and after each UI change.

4. **Use `browser_pick`** when the user wants to select elements visually, or when
   the page structure is ambiguous.

## Tool behaviour that the schemas do not state

- `browser_viewport` stays in force on its tab across navigation until you clear it. For a layout check at several sizes, call `browser_viewport` then `browser_screenshot` for each size in one codemode script, then `browser_viewport` with `clear: true`.
- `browser_inspect` returns rendered text, without script and style bodies or hidden data; use `action: "raw"` for DOM source text. Results are bounded and report truncation.

## Starting the browser

The start script (Linux, macOS and Windows) uses port 9222, or the port in `PI_CHROMIUM_CDP`. It reuses a browser that serves CDP discovery on the port, and exits with an "occupied" error when the port listens without discovery, as with a Chrome in chrome://inspect mode. For a separate browser then, set `PI_CHROMIUM_CDP=http://localhost:<free port>` for the script, and ask the user to restart pi with the same value.

```bash
node browser-start.js             # Start with a clean profile
node browser-start.js --profile   # Copy your default profile (cookies, logins)
```

## Using browser_eval

`browser_eval` takes one expression. Wrap statements in an IIFE with no trailing semicolon, and batch related interactions in one call:

```javascript
(function() {
  ["btn1", "btn2"].forEach(id => document.getElementById(id).click());
  return document.querySelector("#status").textContent;
})()
```

Wait for a condition, not a time. Pass `waitFor` to `browser_inspect` or `browser_screenshot`, or poll with a deadline:

```javascript
(async () => {
  const deadline = Date.now() + 5000;
  while (Date.now() < deadline) {
    if (document.querySelector(".saved")) return "saved";
    await new Promise(r => setTimeout(r, 50));
  }
  return "timed out";
})()
```
