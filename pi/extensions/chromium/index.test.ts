import assert from "node:assert/strict";
import test from "node:test";
import { spawn } from "node:child_process";
import { createServer, type Server } from "node:http";
import { once } from "node:events";
import { dirname, resolve } from "node:path";
import { fileURLToPath } from "node:url";
import puppeteer from "puppeteer-core";
import register, { evaluateCode } from "./index.ts";

const here = dirname(fileURLToPath(import.meta.url));

/** Runs `body` with PI_CHROMIUM_CDP set to `value`, or unset for undefined. */
async function withEndpoint<T>(value: string | undefined, body: () => Promise<T>): Promise<T> {
  const previous = process.env.PI_CHROMIUM_CDP;
  if (value === undefined) delete process.env.PI_CHROMIUM_CDP;
  else process.env.PI_CHROMIUM_CDP = value;
  try { return await body(); } finally {
    if (previous === undefined) delete process.env.PI_CHROMIUM_CDP;
    else process.env.PI_CHROMIUM_CDP = previous;
  }
}

function registerTools() {
  const tools = new Map<string, any>();
  let shutdown: () => Promise<void> = async () => {};
  register({
    registerTool: (tool: any) => tools.set(tool.name, tool),
    on: (event: string, handler: any) => { if (event === "session_shutdown") shutdown = handler; },
  } as any);
  return {
    tools,
    call: async (name: string, params = {}, ctx?: unknown) => tools.get(name).execute("test", params, undefined, undefined, ctx),
    shutdown: () => shutdown(),
  };
}

async function listen(handler: Parameters<typeof createServer>[1]): Promise<{ server: Server; port: number }> {
  const server = createServer(handler);
  server.listen(0, "127.0.0.1");
  await once(server, "listening");
  return { server, port: (server.address() as { port: number }).port };
}

async function closedPort(): Promise<number> {
  const { server, port } = await listen(() => {});
  await new Promise(resolve => server.close(resolve));
  return port;
}

function fixture() {
  const calls: string[] = [];
  const connections: any[] = [];
  function makeFrame(label: string, parent: any = null): any {
    return {
      detached: false,
      url: () => `https://${label}.example/`,
      title: async () => label,
      goto: async (url: string) => { calls.push(`${label}:goto:${url}`); },
      evaluate: async () => { calls.push(`${label}:evaluate`); return label; },
      $eval: async () => { calls.push(`${label}:inspect`); return label; },
      waitForSelector: async () => {},
      parentFrame: () => parent,
    };
  }
  function makePage(tabId: string): any {
    const main = makeFrame(tabId);
    const child = makeFrame(`${tabId}-child`, main);
    return {
      tabId, main, child, closed: false,
      url: main.url,
      title: main.title,
      mainFrame: () => main,
      frames: () => [main, child],
      isClosed() { return this.closed; },
      cookies: async (url: string) => { calls.push(`${tabId}:cookies:${url}`); return []; },
      setViewport: async (viewport: any) => { calls.push(`${tabId}:viewport:${JSON.stringify(viewport)}`); },
      createCDPSession: async () => ({
        send: async (method: string) => method === "Target.getTargetInfo"
          ? { targetInfo: { targetId: tabId } }
          : { windowId: 1 },
        detach: async () => {},
      }),
    };
  }
  const first = makePage("first");
  const other = makePage("other");
  let pages = [first, other];
  const browser = {
    connected: true,
    version: async () => "test",
    pages: async () => pages,
    newPage: async () => { const page = makePage("created"); pages.push(page); return page; },
    disconnect: async () => {},
  };
  const original = puppeteer.connect;
  puppeteer.connect = async (options: any) => { connections.push(options); return browser as any; };
  const { tools, call, shutdown } = registerTools();
  return {
    first, other, calls, connections, tools, makeFrame, call, browser,
    setPages: (value: any[]) => { pages = value; },
    close: async () => { await shutdown(); puppeteer.connect = original; },
  };
}

function value(result: any): string {
  return result.content[0].text.split("\n").slice(1).join("\n");
}

test("browser_eval code is an expression or a function body", async () => {
  for (const [code, expected] of [
    ["1 + 1", 2],
    ["await Promise.resolve(3);\n", 3],
    ["1 + 1 // comment", 2],
    ["(() => { const a = 1; return a; })();", 1],
    ["return 1 + 1", 2],
    ["const a = await Promise.resolve(1); return a;", 1],
    ["const a = 1; a", undefined],
  ] as const) assert.equal(await evaluateCode(code), expected, code);
  assert.throws(() => evaluateCode("const = 1"), SyntaxError);
  const runs = globalThis as { evalRuns?: number };
  runs.evalRuns = 0;
  await assert.rejects(evaluateCode("(globalThis.evalRuns++, JSON.parse('{'))"), SyntaxError);
  assert.equal(runs.evalRuns, 1, "a SyntaxError at run time does not run the code again");
  delete runs.evalRuns;
});

test("navigation returns a stable target and subsequent calls ignore page ordering and new tabs", async () => {
  const f = fixture();
  try {
    const nav = await f.call("browser_nav", { url: "https://chosen.example/", tabId: "first" });
    assert.equal(nav.details.target.tabId, "first");
    assert.ok(nav.details.target.frameId);
    assert.deepEqual(f.calls, ["first:goto:https://chosen.example/"]);
    for (const order of [[f.other, f.first], [f.first, f.other]]) {
      f.setPages(order);
      const result = await f.call("browser_eval", { code: "document.title" });
      assert.equal(value(result), "first");
      assert.deepEqual(result.details.target, nav.details.target);
    }
  } finally { await f.close(); }
});

test("initial ambiguity fails without URLs; a sole tab can be selected implicitly", async () => {
  const f = fixture();
  try {
    await assert.rejects(f.call("browser_eval", { code: "document.title" }), /No tab selected/);
    assert.deepEqual(f.calls, []);
    f.setPages([f.first]);
    const chosen = await f.call("browser_eval", { code: "document.title" });
    assert.equal(chosen.details.target.tabId, "first");
    f.setPages([f.first, f.other]);
    assert.equal(value(await f.call("browser_eval", { code: "document.title" })), "first");
  } finally { await f.close(); }
});

test("closed and invalid tab targets fail without fallback, including after enumeration", async () => {
  const f = fixture();
  try {
    await f.call("browser_eval", { tabId: "first", code: "document.title" });
    f.first.closed = true;
    await f.call("browser_tabs");
    const before = [...f.calls];
    await assert.rejects(f.call("browser_eval", { code: "document.title" }), /Tab target is closed or missing: first/);
    await assert.rejects(f.call("browser_nav", { tabId: "missing", url: "https://write.example/" }), /Tab target is closed or missing: missing/);
    assert.deepEqual(f.calls, before);
    assert.equal(value(await f.call("browser_eval", { tabId: "other", code: "document.title" })), "other");
  } finally { await f.close(); }
});

test("tab enumeration omits URLs by default and exposes frames only for the chosen tab", async () => {
  const f = fixture();
  try {
    const all = await f.call("browser_tabs");
    assert.equal(all.details.windowMap[1].length, 2);
    assert.match(JSON.stringify(all), /first/);
    assert.doesNotMatch(JSON.stringify(all), /https:\/\//);
    assert.equal(all.details.target, null);
    await assert.rejects(f.call("browser_eval", { code: "document.title" }), /No tab selected/);
    const scoped = await f.call("browser_tabs", { tabId: "first" });
    assert.equal(scoped.details.windowMap[1].length, 1);
    assert.equal(scoped.details.frames.length, 2);
    assert.match(JSON.stringify(scoped), /https:\/\/first-child.example/);
    assert.doesNotMatch(JSON.stringify(scoped), /other/);
    assert.equal(scoped.details.frames[0].frameId, scoped.details.target.frameId);
    assert.equal(scoped.details.frames[1].parentFrameId, scoped.details.target.frameId);
    const again = await f.call("browser_tabs", { tabId: "first" });
    assert.deepEqual(again.details, scoped.details);
    assert.deepEqual((await f.call("browser_eval", { code: "document.title" })).details.target, scoped.details.target);
  } finally { await f.close(); }
});

test("all DOM actions and cookies use the selected frame and explicit tabId resets to main", async () => {
  const f = fixture();
  try {
    const scoped = await f.call("browser_tabs", { tabId: "first" });
    const frameId = scoped.details.frames[1].frameId;
    const selected = { tabId: "first", frameId };
    assert.equal(value(await f.call("browser_eval", { ...selected, code: "document.title" })), "first-child");
    for (const [tool, params] of [
      ["browser_inspect", { selector: "h1" }],
      ["browser_pick", { message: "Pick" }],
      ["browser_cookies", {}],
      ["browser_nav", { url: "https://child-next.example/" }],
    ] as const) {
      assert.deepEqual((await f.call(tool, params)).details.target, selected);
    }
    assert.ok(f.calls.includes("first-child:inspect"));
    assert.ok(f.calls.includes("first:cookies:https://first-child.example/"));
    assert.ok(f.calls.includes("first-child:goto:https://child-next.example/"));
    assert.equal(value(await f.call("browser_eval", { tabId: "first", code: "document.title" })), "first");
    assert.equal(value(await f.call("browser_eval", { code: "document.title" })), "first");
  } finally { await f.close(); }
});

test("invalid, wrong-tab and detached frame handles never bind to another frame", async () => {
  const f = fixture();
  try {
    const scoped = await f.call("browser_tabs", { tabId: "first" });
    const frameId = scoped.details.frames[1].frameId;
    await f.call("browser_eval", { frameId, code: "document.title" });
    const before = [...f.calls];
    await assert.rejects(f.call("browser_eval", { tabId: "other", frameId, code: "document.title" }), /Frame target is detached or missing/);
    await assert.rejects(f.call("browser_eval", { frameId: "invalid", code: "document.title" }), /Frame target is detached or missing/);
    f.first.child.detached = true;
    await assert.rejects(f.call("browser_eval", { code: "document.title" }), /Frame target is detached or missing/);
    f.first.child = f.makeFrame("first-child", f.first.main);
    f.first.frames = () => [f.first.main, f.first.child];
    await assert.rejects(f.call("browser_eval", { code: "document.title" }), /Frame target is detached or missing/);
    assert.deepEqual(f.calls, before);
    assert.equal(value(await f.call("browser_eval", { tabId: "first", code: "document.title" })), "first");
  } finally { await f.close(); }
});

test("newTab selects the new main frame and rejects conflicting target IDs before creation", async () => {
  const f = fixture();
  try {
    await assert.rejects(f.call("browser_nav", { newTab: true, tabId: "first", url: "https://new.example/" }), /newTab cannot be combined/);
    await assert.rejects(f.call("browser_nav", { newTab: true, frameId: "invalid", url: "https://new.example/" }), /newTab cannot be combined/);
    const nav = await f.call("browser_nav", { newTab: true, url: "https://new.example/" });
    assert.equal(nav.details.target.tabId, "created");
    assert.deepEqual(f.calls, ["created:goto:https://new.example/"]);
    assert.equal(value(await f.call("browser_eval", { code: "document.title" })), "created");
  } finally { await f.close(); }
});

test("every browser tool declares sequential execution and targeting parameters", async () => {
  const f = fixture();
  try {
    assert.equal(f.tools.size, 8);
    for (const tool of f.tools.values()) {
      assert.equal(tool.executionMode, "sequential", tool.name);
      assert.ok(tool.parameters.properties.tabId, tool.name);
      if (tool.name !== "browser_tabs") assert.ok(tool.parameters.properties.frameId, tool.name);
    }
  } finally { await f.close(); }
});

test("the CDP endpoint defaults to localhost:9222 and an http setting selects HTTP discovery there", async () => {
  for (const [setting, browserURL] of [
    [undefined, "http://localhost:9222"],
    ["", "http://localhost:9222"],
    ["http://127.0.0.1:9333", "http://127.0.0.1:9333"],
    ["http://127.0.0.1:9333/", "http://127.0.0.1:9333"],
  ] as const) {
    await withEndpoint(setting, async () => {
      const f = fixture();
      try {
        await f.call("browser_tabs");
        assert.deepEqual(f.connections, [{ browserURL, defaultViewport: null }], String(setting));
      } finally { await f.close(); }
    });
  }
});

test("a ws setting connects directly through the browser WebSocket", async () => {
  await withEndpoint("ws://127.0.0.1:9333/devtools/browser/abc", async () => {
    const f = fixture();
    try {
      await f.call("browser_tabs");
      assert.deepEqual(f.connections, [{ browserWSEndpoint: "ws://127.0.0.1:9333/devtools/browser/abc", defaultViewport: null }]);
    } finally { await f.close(); }
  });
});

test("a malformed endpoint setting fails before connecting and names the setting", async () => {
  for (const setting of ["localhost:9222", "ftp://localhost:9222", "not a url"]) {
    await withEndpoint(setting, async () => {
      const f = fixture();
      try {
        await assert.rejects(f.call("browser_tabs"), (error: Error) => {
          assert.match(error.message, /PI_CHROMIUM_CDP must be an http\(s\):\/\/ or ws\(s\):\/\/ URL/);
          assert.ok(error.message.includes(`"${setting}"`), error.message);
          return true;
        });
        assert.deepEqual(f.connections, []);
      } finally { await f.close(); }
    });
  }
});

test("a closed port names the endpoint, says no browser listens, and names browser-start.js and the setting", async () => {
  const port = await closedPort();
  for (const scheme of ["http", "ws"]) {
    const endpoint = scheme === "http" ? `http://127.0.0.1:${port}` : `ws://127.0.0.1:${port}/devtools/browser`;
    await withEndpoint(endpoint, async () => {
      const t = registerTools();
      try {
        await assert.rejects(t.call("browser_tabs"), (error: Error) => {
          assert.match(error.message, new RegExp(`No browser listens on 127\\.0\\.0\\.1:${port}`));
          assert.ok(error.message.includes(endpoint), error.message);
          assert.match(error.message, /browser-start\.js/);
          assert.match(error.message, /set PI_CHROMIUM_CDP/);
          return true;
        });
      } finally { await t.shutdown(); }
    });
  }
});

test("an open port without HTTP discovery tries the WebSocket fallback, then names the status, chrome://inspect mode and both fixes", async () => {
  const requests: string[] = [];
  const { server, port } = await listen((req, res) => { requests.push(req.url!); res.statusCode = 404; res.end(); });
  server.on("upgrade", (req, socket) => { requests.push(`upgrade ${req.url}`); socket.destroy(); });
  try {
    await withEndpoint(`http://127.0.0.1:${port}`, async () => {
      const t = registerTools();
      try {
        await assert.rejects(t.call("browser_tabs"), (error: Error) => {
          assert.match(error.message, new RegExp(`Port 127\\.0\\.0\\.1:${port} is open, but GET /json/version returned 404`));
          assert.match(error.message, /chrome:\/\/inspect/);
          assert.match(error.message, /Accept the Chrome prompt/);
          assert.match(error.message, new RegExp(`set PI_CHROMIUM_CDP to the browser WebSocket URL \\(ws://127\\.0\\.0\\.1:${port}/devtools/browser/`));
          assert.match(error.message, new RegExp(`WebSocket fallback ws://127\\.0\\.0\\.1:${port}/devtools/browser also failed`));
          assert.doesNotMatch(error.message, /No browser listens/);
          return true;
        });
        assert.ok(requests.includes("/json/version"), JSON.stringify(requests));
        assert.ok(requests.includes("upgrade /devtools/browser"), JSON.stringify(requests));
      } finally { await t.shutdown(); }
    });
  } finally { server.close(); }
});

test("an http endpoint without HTTP discovery connects through the bare browser WebSocket path", async () => {
  const { server, port } = await listen((_req, res) => { res.statusCode = 404; res.end(); });
  try {
    await withEndpoint(`http://127.0.0.1:${port}`, async () => {
      const f = fixture();
      const succeed = puppeteer.connect;
      // Puppeteer's HTTP discovery fails on the 404; the direct WebSocket succeeds.
      puppeteer.connect = async (options: any) => {
        if (options.browserURL) { f.connections.push(options); throw new Error("Failed to fetch browser webSocket URL: 404"); }
        return succeed(options);
      };
      const ui: string[] = [];
      const ctx = {
        hasUI: true,
        ui: {
          notify: (text: string, type: string) => ui.push(`notify ${type}: ${text}`),
          setStatus: (key: string, text: string | undefined) => ui.push(`status ${key}: ${text}`),
        },
      };
      try {
        const result = await f.call("browser_tabs", {}, ctx);
        assert.match(result.content[0].text, /first/);
        assert.equal(ui.length, 3, JSON.stringify(ui));
        assert.match(ui[0], new RegExp(`^notify warning: Chrome asks to allow remote debugging \\(ws://127\\.0\\.0\\.1:${port}/devtools/browser\\)\\. Accept the prompt in Chrome within 60 s`));
        assert.deepEqual(ui.slice(1), ["status chromium: Accept the Chrome remote-debugging prompt", "status chromium: undefined"]);
        assert.deepEqual(f.connections, [
          { browserURL: `http://127.0.0.1:${port}`, defaultViewport: null },
          { browserWSEndpoint: `ws://127.0.0.1:${port}/devtools/browser`, defaultViewport: null },
        ]);
      } finally { await f.close(); }
    });
  } finally { server.close(); }
});

test("an open connection is reused, a closed one is replaced, and concurrent calls share one connection attempt", async () => {
  const f = fixture();
  try {
    await f.call("browser_tabs");
    await f.call("browser_tabs");
    assert.equal(f.connections.length, 1, "open connection reused");
    f.browser.connected = false;
    await f.call("browser_tabs");
    assert.equal(f.connections.length, 2, "closed connection replaced");
    f.browser.connected = false;
    const succeed = puppeteer.connect;
    let release!: () => void;
    const gate = new Promise<void>(resolve => { release = resolve; });
    puppeteer.connect = async (options: any) => { const browser = await succeed(options); await gate; (browser as any).connected = true; return browser; };
    const both = Promise.all([f.call("browser_tabs"), f.call("browser_tabs")]);
    release();
    await both;
    assert.equal(f.connections.length, 3, "concurrent calls made one connection");
  } finally { await f.close(); }
});

test("a failed connection with working HTTP discovery does not try the WebSocket fallback", async () => {
  const { server, port } = await listen((_req, res) => { res.end("{}"); });
  try {
    await withEndpoint(`http://127.0.0.1:${port}`, async () => {
      const f = fixture();
      puppeteer.connect = async (options: any) => { f.connections.push(options); throw new Error("protocol mismatch"); };
      try {
        await assert.rejects(f.call("browser_tabs"), /HTTP discovery works .* protocol mismatch/);
        assert.equal(f.connections.length, 1);
      } finally { await f.close(); }
    });
  } finally { server.close(); }
});

test("browser_viewport applies and clears the override on the selected tab and rejects mixed or partial parameters", async () => {
  const f = fixture();
  try {
    for (const params of [
      { clear: true, width: 400 },
      { clear: true, deviceScaleFactor: 2 },
      { width: 400 },
      { height: 300 },
      {},
    ]) {
      await assert.rejects(f.call("browser_viewport", { tabId: "first", ...params }), /clear: true|width and height/, JSON.stringify(params));
    }
    assert.deepEqual(f.calls, []);
    const set = await f.call("browser_viewport", { tabId: "first", width: 400, height: 300, deviceScaleFactor: 2 });
    assert.deepEqual(set.details.viewport, { width: 400, height: 300, deviceScaleFactor: 2, isMobile: false });
    assert.equal(set.details.target.tabId, "first");
    const cleared = await f.call("browser_viewport", { clear: true });
    assert.equal(cleared.details.viewport, null);
    assert.deepEqual(f.calls, [
      `first:viewport:${JSON.stringify({ width: 400, height: 300, deviceScaleFactor: 2, isMobile: false })}`,
      "first:viewport:null",
    ]);
  } finally { await f.close(); }
});

/** Runs browser-start.js with a fixed endpoint and collects its exit status and output. */
async function browserStart(endpoint: string) {
  const child = spawn(process.execPath, [resolve(here, "../../skills/chromium/browser-start.js")], {
    env: { ...process.env, PI_CHROMIUM_CDP: endpoint },
    stdio: ["ignore", "pipe", "pipe"],
  });
  let output = "";
  child.stdout.on("data", chunk => { output += chunk; });
  child.stderr.on("data", chunk => { output += chunk; });
  const [code] = await once(child, "exit");
  return { code, output };
}

test("browser-start.js treats a listening port without discovery as occupied and reuses a discovery-enabled one", { timeout: 20000 }, async () => {
  let status = 404;
  const { server, port } = await listen((req, res) => {
    res.statusCode = req.url === "/json/version" ? status : 404;
    res.end(status === 200 ? "{}" : "");
  });
  try {
    const occupied = await browserStart(`http://127.0.0.1:${port}`);
    assert.notEqual(occupied.code, 0, occupied.output);
    assert.match(occupied.output, new RegExp(`Port ${port} is occupied`));
    assert.match(occupied.output, /chrome:\/\/inspect/);
    assert.doesNotMatch(occupied.output, /Browser started|No Chrome/);
    status = 200;
    const running = await browserStart(`http://127.0.0.1:${port}`);
    assert.equal(running.code, 0, running.output);
    assert.match(running.output, new RegExp(`already running on :${port}`));
    const malformed = await browserStart("ftp://127.0.0.1:1");
    assert.notEqual(malformed.code, 0, malformed.output);
    assert.match(malformed.output, /PI_CHROMIUM_CDP must be/);
  } finally { server.close(); }
});
