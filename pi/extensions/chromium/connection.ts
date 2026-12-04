import { connect as netConnect } from "node:net";
import type { Browser, ConnectOptions } from "puppeteer-core";

export const ENDPOINT_ENV = "PI_CHROMIUM_CDP";
export const DEFAULT_ENDPOINT = "http://localhost:9222";
const PROBE_TIMEOUT = 1000;

export interface Endpoint {
  url: URL;
  /** http selects HTTP discovery (`browserURL`); ws selects a direct browser WebSocket. */
  kind: "http" | "ws";
  host: string;
  port: number;
}

/** Reads the CDP endpoint setting; an unset or empty value selects the default. */
export function parseEndpoint(value: string | undefined = process.env[ENDPOINT_ENV]): Endpoint {
  const raw = value || DEFAULT_ENDPOINT;
  let url: URL | null = null;
  try { url = new URL(raw); } catch {}
  const kinds: Record<string, Endpoint["kind"]> = { "http:": "http", "https:": "http", "ws:": "ws", "wss:": "ws" };
  const kind = url ? kinds[url.protocol] : undefined;
  if (!url || !kind || !url.hostname) {
    throw new Error(`${ENDPOINT_ENV} must be an http(s):// or ws(s):// URL, for example ${DEFAULT_ENDPOINT}; got "${raw}".`);
  }
  const secure = url.protocol === "https:" || url.protocol === "wss:";
  return {
    url,
    kind,
    // net.connect takes a bare IPv6 address, not the bracketed URL form.
    host: url.hostname.replace(/^\[(.*)\]$/, "$1"),
    port: Number(url.port) || (secure ? 443 : 80),
  };
}

export function connectOptions(endpoint: Endpoint): ConnectOptions {
  return endpoint.kind === "ws"
    ? { browserWSEndpoint: endpoint.url.href, defaultViewport: null }
    : { browserURL: endpoint.url.href.replace(/\/$/, ""), defaultViewport: null };
}

/** True when something accepts a TCP connection; says nothing about CDP. */
export function portOpen(host: string, port: number, timeout = PROBE_TIMEOUT): Promise<boolean> {
  return new Promise(resolve => {
    const socket = netConnect({ host, port });
    const finish = (open: boolean) => { socket.destroy(); resolve(open); };
    socket.setTimeout(timeout, () => finish(false));
    socket.once("connect", () => finish(true));
    socket.once("error", () => finish(false));
  });
}

/** Status of GET /json/version: a number, or a short reason when no HTTP response arrived. */
export async function discoveryStatus(endpoint: Endpoint, timeout = PROBE_TIMEOUT * 2): Promise<number | string> {
  const scheme = endpoint.url.protocol === "https:" || endpoint.url.protocol === "wss:" ? "https:" : "http:";
  const url = new URL("/json/version", `${scheme}//${endpoint.url.host}`);
  try {
    const response = await fetch(url, { signal: AbortSignal.timeout(timeout) });
    await response.body?.cancel();
    return response.status;
  } catch (error) {
    return `no HTTP response (${(error as Error).cause ?? (error as Error).message})`;
  }
}

function where(endpoint: Endpoint): string {
  return `${endpoint.url.href} (${ENDPOINT_ENV}${process.env[ENDPOINT_ENV] ? "" : " unset, default"})`;
}

/**
 * Browser WebSocket for an http endpoint whose port serves no HTTP discovery.
 * Chrome with remote debugging enabled from chrome://inspect accepts the bare
 * `/devtools/browser` path, without the browser GUID.
 */
export function fallbackEndpoint(endpoint: Endpoint): string {
  const scheme = endpoint.url.protocol === "https:" ? "wss:" : "ws:";
  return `${scheme}//${endpoint.url.host}/devtools/browser`;
}

function message(cause: unknown): string {
  return cause instanceof Error ? cause.message : String(cause);
}

interface Probe {
  open: boolean;
  /** Set only for an open http endpoint. */
  status?: number | string;
}

/**
 * The TCP probe runs first so that a closed port and a port without HTTP
 * discovery get different fixes, independent of Puppeteer's error text.
 */
async function probe(endpoint: Endpoint): Promise<Probe> {
  const open = await portOpen(endpoint.host, endpoint.port);
  return open && endpoint.kind === "http" ? { open, status: await discoveryStatus(endpoint) } : { open };
}

/** Explains a failed connection from the probe result and, if tried, the fallback failure. */
function explain(endpoint: Endpoint, cause: unknown, { open, status }: Probe, fallback?: { url: string; cause: unknown }): Error {
  if (!open) {
    return new Error(
      `No browser listens on ${endpoint.host}:${endpoint.port}, from CDP endpoint ${where(endpoint)}. ` +
      `Start one with the chromium skill's browser-start.js, or set ${ENDPOINT_ENV} to the endpoint of a running browser.`,
    );
  }
  if (endpoint.kind === "ws") {
    return new Error(
      `Port ${endpoint.host}:${endpoint.port} is open, but the browser WebSocket ${where(endpoint)} refused the CDP connection: ${message(cause)}. ` +
      `If remote debugging was enabled from chrome://inspect, accept the Chrome prompt, then retry.`,
    );
  }
  if (status !== 200) {
    const tried = fallback ? `The WebSocket fallback ${fallback.url} also failed: ${message(fallback.cause)}. ` : "";
    return new Error(
      `Port ${endpoint.host}:${endpoint.port} is open, but GET /json/version returned ${status}, from CDP endpoint ${where(endpoint)}. ` +
      tried +
      `Chrome with remote debugging enabled from chrome://inspect serves no HTTP discovery and asks the user to confirm a connection. ` +
      `Accept the Chrome prompt, or set ${ENDPOINT_ENV} to the browser WebSocket URL (ws://${endpoint.url.host}/devtools/browser/<id>). ` +
      `To use a separate browser instead, start it on a free port with browser-start.js and set ${ENDPOINT_ENV} to that port.`,
    );
  }
  return new Error(
    `HTTP discovery works at ${where(endpoint)}, but the CDP connection failed: ${message(cause)}. ` +
    `A connection timeout here usually means puppeteer-core is too old for this Chrome; see the chromium extension README section 'Keep puppeteer-core in step with Chrome'.`,
  );
}

/**
 * Resolves with the connection or rejects after `timeout` ms. A connection that
 * completes after the timeout is disconnected, so that it does not leak.
 */
async function within(connecting: Promise<Browser>, timeout: number): Promise<Browser> {
  let timer: ReturnType<typeof setTimeout> | undefined;
  try {
    return await Promise.race([
      connecting,
      new Promise<never>((_, reject) => {
        timer = setTimeout(() => {
          connecting.then(browser => browser.disconnect(), () => {});
          reject(new Error("Connection timeout"));
        }, timeout);
      }),
    ]);
  } finally {
    clearTimeout(timer);
  }
}

export interface ConnectSettings {
  /** Limit for the configured endpoint, in ms. */
  timeout: number;
  /** Limit for the WebSocket fallback, in ms; long enough for a person to accept Chrome's prompt. */
  fallbackTimeout: number;
  /** Called before the fallback attempt; `done` is called when that attempt ends. */
  onFallback?: (url: string) => { done(): void } | void;
}

/**
 * Connects to `endpoint`. When an http endpoint's port is open without HTTP
 * discovery, tries the bare browser WebSocket path, because Chrome with remote
 * debugging enabled from chrome://inspect asks the user to confirm each
 * connection there. On failure, throws the diagnosed error.
 */
export async function connectBrowser(
  endpoint: Endpoint,
  connect: (options: ConnectOptions) => Promise<Browser>,
  { timeout, fallbackTimeout, onFallback }: ConnectSettings,
): Promise<Browser> {
  try {
    return await within(connect(connectOptions(endpoint)), timeout);
  } catch (error) {
    const result = await probe(endpoint);
    if (!result.open || endpoint.kind !== "http" || result.status === 200) throw explain(endpoint, error, result);
    const url = fallbackEndpoint(endpoint);
    const pending = onFallback?.(url);
    try {
      return await within(connect({ browserWSEndpoint: url, defaultViewport: null }), fallbackTimeout);
    } catch (fallbackError) {
      throw explain(endpoint, error, result, { url, cause: fallbackError });
    } finally {
      pending?.done();
    }
  }
}
