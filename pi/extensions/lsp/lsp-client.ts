import { spawn, type ChildProcess } from "node:child_process";
import { readFile } from "node:fs/promises";
import { resolve } from "node:path";
import { fileURLToPath, pathToFileURL } from "node:url";
import type { IndexingTracker } from "./languages";

export interface LspServerConfig {
  command: string;
  args: string[];
  rootUri: string;
  settings?: unknown;
}

interface LspMessage {
  jsonrpc: "2.0";
  id?: number;
  method?: string;
  params?: unknown;
  result?: unknown;
  error?: { code: number; message: string; data?: unknown };
}

interface PendingRequest {
  resolve: (value: unknown) => void;
  reject: (error: Error) => void;
  timeout: ReturnType<typeof setTimeout>;
}

export class LspClient {
  private process: ChildProcess | null = null;
  private nextId = 1;
  private pending = new Map<number, PendingRequest>();
  private buffer = Buffer.alloc(0);
  private initialized = false;
  private language: string;
  private configs: LspServerConfig[];
  private config: LspServerConfig | null = null;
  /** Open document URI to the language ID it was opened with. */
  private openDocuments = new Map<string, string>();
  /** Open document URI to the text last sent to the server. */
  private openText = new Map<string, string>();
  private languagePlugins: Record<
    string,
    { languageIdForPath: (filePath: string) => string | null }
  >;

  openDocumentCount(): number {
    return this.openDocuments.size;
  }

  getOpenDocumentPaths(): string[] {
    return [...this.openDocuments.keys()].map((uri) => {
      try {
        return fileURLToPath(uri);
      } catch {
        return uri;
      }
    });
  }
  private diagnostics = new Map<string, unknown[]>();
  private diagnosticsReceivedUris = new Set<string>();
  /** Open document URI to the version last sent to the server. */
  private openVersion = new Map<string, number>();
  /**
   * Set when the server versions its publications. Such a server's unversioned
   * publication (clangd's empty list on didClose) does not describe an open revision.
   */
  private diagnosticsVersioned = false;
  private diagnosticWaiters = new Map<
    string,
    Array<{
      resolve: () => void;
      timer: ReturnType<typeof setTimeout>;
    }>
  >();
  private indexingDone = false;
  /** Re-evaluated after each tracker update. */
  private trackerListeners = new Set<() => void>();
  private indexingWaiters: Array<{
    resolve: () => void;
    timer: ReturnType<typeof setTimeout>;
  }> = [];

  constructor(
    language: string,
    configs: LspServerConfig[],
    languagePlugins: Record<
      string,
      { languageIdForPath: (filePath: string) => string | null }
    >,
    private indexingTracker?: IndexingTracker,
  ) {
    this.language = language;
    this.configs = configs;
    this.languagePlugins = languagePlugins;
  }

  async start(): Promise<void> {
    if (this.process && this.initialized) return;

    let lastError: Error | null = null;
    for (const config of this.configs) {
      try {
        await this.startWithConfig(config);
        return;
      } catch (error) {
        lastError = error instanceof Error ? error : new Error(String(error));
        await this.stop().catch(() => {});
      }
    }

    throw new Error(
      `Unable to start ${this.language} LSP server. Last error: ${lastError?.message ?? "unknown error"}`,
    );
  }

  private clearPendingRequest(id: number): PendingRequest | undefined {
    const pending = this.pending.get(id);
    if (!pending) return undefined;
    this.pending.delete(id);
    clearTimeout(pending.timeout);
    return pending;
  }

  private rejectAllPending(error: Error): void {
    for (const id of this.pending.keys()) {
      const pending = this.clearPendingRequest(id);
      pending?.reject(error);
    }
  }

  async stop(): Promise<void> {
    if (!this.process) {
      this.initialized = false;
      this.config = null;
      this.buffer = Buffer.alloc(0);
      this.rejectAllPending(new Error("LSP server stopped"));
      this.clearIndexingWaiters();
      return;
    }

    if (this.initialized) {
      try {
        await this.request("shutdown", null);
        this.notify("exit", null);
      } catch {}
    }

    this.process.kill();
    this.process = null;
    this.initialized = false;
    this.config = null;
    this.openDocuments.clear();
    this.openText.clear();
    this.openVersion.clear();
    this.diagnostics.clear();
    this.diagnosticsReceivedUris.clear();
    this.buffer = Buffer.alloc(0);
    this.clearIndexingWaiters();
  }

  private async startWithConfig(config: LspServerConfig): Promise<void> {
    this.config = config;
    this.buffer = Buffer.alloc(0);

    this.process = spawn(config.command, config.args, {
      stdio: ["pipe", "pipe", "pipe"],
    });

    this.process.stdout?.on("data", (data: Buffer) => this.onData(data));

    let stderr = "";
    this.process.stderr?.on("data", (data: Buffer) => {
      stderr += data.toString();
    });

    this.process.on("error", (error) => {
      this.rejectAllPending(
        error instanceof Error ? error : new Error(String(error)),
      );
    });

    this.process.on("exit", (code) => {
      this.process = null;
      this.initialized = false;
      this.rejectAllPending(
        new Error(
          `LSP server exited with code ${code}${stderr.trim() ? `: ${stderr.trim()}` : ""}`,
        ),
      );
    });

    await this.initialize();
  }

  private async initialize(): Promise<void> {
    if (!this.config) throw new Error("No LSP config selected");

    await this.request("initialize", {
      processId: process.pid,
      capabilities: {
        textDocument: {
          definition: {},
          references: {},
          rename: { prepareSupport: true },
          documentSymbol: {
            hierarchicalDocumentSymbolSupport: true,
          },
          completion: {
            completionItem: {
              snippetSupport: false,
              documentationFormat: ["markdown", "plaintext"],
            },
          },
          publishDiagnostics: {},
        },
        workspace: {
          symbol: {},
          workspaceFolders: true,
        },
        window: {
          workDoneProgress: true,
        },
      },
      rootUri: this.config.rootUri,
      workspaceFolders: [{ uri: this.config.rootUri, name: "workspace" }],
    });

    this.notify("initialized", {});
    if (this.config.settings !== undefined) {
      this.notify("workspace/didChangeConfiguration", {
        settings: this.config.settings,
      });
    }
    this.initialized = true;
  }

  private onData(data: Buffer): void {
    this.buffer = Buffer.concat([this.buffer, data]);

    while (true) {
      const headerEnd = this.buffer.indexOf("\r\n\r\n");
      if (headerEnd === -1) break;

      const header = this.buffer.subarray(0, headerEnd).toString("utf8");
      const match = header.match(/Content-Length:\s*(\d+)/i);
      if (!match) {
        this.buffer = this.buffer.subarray(headerEnd + 4);
        continue;
      }

      const contentLength = parseInt(match[1], 10);
      const bodyStart = headerEnd + 4;
      if (this.buffer.length < bodyStart + contentLength) break;

      const body = this.buffer.subarray(bodyStart, bodyStart + contentLength);
      this.buffer = this.buffer.subarray(bodyStart + contentLength);

      try {
        const msg: LspMessage = JSON.parse(body.toString("utf8"));
        this.handleMessage(msg);
      } catch {}
    }
  }

  private handleMessage(msg: LspMessage): void {
    // Forward to indexing tracker first
    if (this.indexingTracker) {
      this.indexingTracker.handleMessage(msg);
      if (!this.indexingDone && this.indexingTracker.isDone()) {
        this.indexingDone = true;
        for (const w of this.indexingWaiters) {
          clearTimeout(w.timer);
          w.resolve();
        }
        this.indexingWaiters = [];
      }
      for (const listener of [...this.trackerListeners]) listener();
    }

    if (msg.method === "textDocument/publishDiagnostics") {
      const params = msg.params as { uri: string; version?: number; diagnostics: unknown[] };
      if (params.version !== undefined) this.diagnosticsVersioned = true;
      const current =
        params.version === undefined
          ? !this.diagnosticsVersioned
          : params.version === this.openVersion.get(params.uri);
      if (!current) return;
      this.diagnostics.set(params.uri, params.diagnostics);
      if (!this.diagnosticsReceivedUris.has(params.uri)) {
        this.diagnosticsReceivedUris.add(params.uri);
        const waiters = this.diagnosticWaiters.get(params.uri);
        if (waiters) {
          this.diagnosticWaiters.delete(params.uri);
          for (const w of waiters) {
            clearTimeout(w.timer);
            w.resolve();
          }
        }
      }
      return;
    }

    if (
      msg.method === "window/workDoneProgress/create" &&
      msg.id !== undefined
    ) {
      this.send({ jsonrpc: "2.0", id: msg.id, result: null });
      return;
    }

    if (msg.id !== undefined && !msg.method) {
      const pending = this.clearPendingRequest(msg.id);
      if (!pending) return;

      if (msg.error) {
        pending.reject(
          new Error(`LSP error ${msg.error.code}: ${msg.error.message}`),
        );
      } else {
        pending.resolve(msg.result);
      }
    }
  }

  private send(msg: LspMessage): void {
    if (!this.process?.stdin?.writable) {
      throw new Error("LSP server not running");
    }
    const body = JSON.stringify(msg);
    const header = `Content-Length: ${Buffer.byteLength(body, "utf8")}\r\n\r\n`;
    this.process.stdin.write(header + body);
  }

  private request(
    method: string,
    params: unknown,
    signal?: AbortSignal,
  ): Promise<unknown> {
    return new Promise((resolve, reject) => {
      if (signal?.aborted) {
        reject(new Error("Aborted"));
        return;
      }

      const id = this.nextId++;
      const timeout = setTimeout(() => {
        const pending = this.clearPendingRequest(id);
        if (!pending) return;
        signal?.removeEventListener("abort", onAbort);
        pending.reject(
          new Error(`LSP request "${method}" timed out after 120s`),
        );
      }, 120000);

      const onAbort = () => {
        const pending = this.clearPendingRequest(id);
        if (!pending) return;
        clearTimeout(timeout);
        pending.reject(new Error("Aborted"));
      };

      signal?.addEventListener("abort", onAbort, { once: true });
      this.pending.set(id, { resolve, reject, timeout });

      try {
        this.send({ jsonrpc: "2.0", id, method, params });
      } catch (error) {
        const pending = this.clearPendingRequest(id);
        if (!pending) return;
        signal?.removeEventListener("abort", onAbort);
        clearTimeout(timeout);
        pending.reject(
          error instanceof Error ? error : new Error(String(error)),
        );
      }
    });
  }

  private notify(method: string, params: unknown): void {
    this.send({ jsonrpc: "2.0", method, params });
  }

  /**
   * Open a document once. An explicit `languageId` that differs from the ID the
   * document was opened with reopens it, because a shared server (clangd) can
   * receive one header as C in one request and as C++ in the next. A document
   * whose file changed on disk is also reopened, so that positions and edit
   * ranges address the current text.
   */
  async ensureDocumentOpen(filePath: string, languageId?: string): Promise<string> {
    const absPath = resolve(filePath);
    const uri = pathToFileURL(absPath).href;
    const openId = this.openDocuments.get(uri);

    if (openId !== undefined && (languageId === undefined || languageId === openId)) {
      const current = await readFile(absPath, "utf8");
      if (current === this.openText.get(uri)) return uri;
    }
    if (openId !== undefined) return this.refreshDocument(absPath, languageId);

    const content = await readFile(absPath, "utf8");
    const id = languageId ?? this.getLanguageId(absPath);
    this.notify("textDocument/didOpen", {
      textDocument: {
        uri,
        languageId: id,
        version: 1,
        text: content,
      },
    });
    this.openDocuments.set(uri, id);
    this.openText.set(uri, content);
    this.openVersion.set(uri, 1);
    return uri;
  }

  openDocumentText(filePath: string): string | undefined {
    return this.openText.get(pathToFileURL(resolve(filePath)).href);
  }

  openDocumentLanguageId(filePath: string): string | undefined {
    return this.openDocuments.get(pathToFileURL(resolve(filePath)).href);
  }

  async refreshDocument(filePath: string, languageId?: string): Promise<string> {
    const absPath = resolve(filePath);
    const uri = pathToFileURL(absPath).href;
    const content = await readFile(absPath, "utf8");
    const id =
      languageId ?? this.openDocuments.get(uri) ?? this.getLanguageId(absPath);

    if (this.openDocuments.has(uri)) {
      this.notify("textDocument/didClose", {
        textDocument: { uri },
      });
    }

    const version = Date.now();
    this.diagnostics.delete(uri);
    this.diagnosticsReceivedUris.delete(uri);
    this.notify("textDocument/didOpen", {
      textDocument: {
        uri,
        languageId: id,
        version,
        text: content,
      },
    });
    this.openDocuments.set(uri, id);
    this.openText.set(uri, content);
    this.openVersion.set(uri, version);
    return uri;
  }

  private getLanguageId(filePath: string): string {
    const own = this.languagePlugins[this.language];
    for (const plugin of [own, ...Object.values(this.languagePlugins)]) {
      if (!plugin) continue;
      const id = plugin.languageIdForPath(filePath);
      if (id) return id;
    }
    return this.language;
  }

  async definition(
    filePath: string,
    line: number,
    character: number,
    signal?: AbortSignal,
  ): Promise<unknown> {
    const uri = await this.ensureDocumentOpen(filePath);
    return this.request(
      "textDocument/definition",
      {
        textDocument: { uri },
        position: { line, character },
      },
      signal,
    );
  }

  async references(
    filePath: string,
    line: number,
    character: number,
    includeDeclaration = true,
    signal?: AbortSignal,
  ): Promise<unknown> {
    const uri = await this.ensureDocumentOpen(filePath);
    return this.request(
      "textDocument/references",
      {
        textDocument: { uri },
        position: { line, character },
        context: { includeDeclaration },
      },
      signal,
    );
  }

  async rename(
    filePath: string,
    line: number,
    character: number,
    newName: string,
    signal?: AbortSignal,
  ): Promise<unknown> {
    const uri = await this.ensureDocumentOpen(filePath);
    return this.request(
      "textDocument/rename",
      {
        textDocument: { uri },
        position: { line, character },
        newName,
      },
      signal,
    );
  }

  async documentSymbols(
    filePath: string,
    signal?: AbortSignal,
  ): Promise<unknown> {
    const uri = await this.ensureDocumentOpen(filePath);
    return this.request(
      "textDocument/documentSymbol",
      {
        textDocument: { uri },
      },
      signal,
    );
  }

  async workspaceSymbol(query: string, signal?: AbortSignal): Promise<unknown> {
    return this.request("workspace/symbol", { query }, signal);
  }

  async completion(
    filePath: string,
    line: number,
    character: number,
    signal?: AbortSignal,
  ): Promise<unknown> {
    const uri = await this.ensureDocumentOpen(filePath);
    return this.request(
      "textDocument/completion",
      {
        textDocument: { uri },
        position: { line, character },
      },
      signal,
    );
  }

  /** Returns null when the server publishes nothing for the reopened document in time. */
  async getDiagnostics(
    filePath: string,
    signal?: AbortSignal,
    timeoutMs = 15000,
  ): Promise<unknown[] | null> {
    const absPath = resolve(filePath);
    const uri = pathToFileURL(absPath).href;
    await this.refreshDocument(filePath);
    await this.waitForDocumentDiagnostics(uri, timeoutMs, signal);
    return this.diagnostics.get(uri) ?? null;
  }

  isRunning(): boolean {
    return this.process !== null && this.initialized;
  }

  private clearIndexingWaiters(): void {
    this.indexingDone = false;
    for (const w of this.indexingWaiters) {
      clearTimeout(w.timer);
      w.resolve();
    }
    this.indexingWaiters = [];
  }

  async waitForIndexing(
    timeoutMs = 30000,
    signal?: AbortSignal,
  ): Promise<void> {
    if (!this.indexingTracker || this.indexingDone) return;

    return waitOnce(timeoutMs, signal, (waiter) => this.indexingWaiters.push(waiter));
  }

  /**
   * For servers that start indexing only when a document opens (clangd): wait
   * up to `graceMs` for indexing to begin, then up to `timeoutMs` for it to
   * finish. Returns at once without a tracker.
   */
  async waitForIndexingAfterOpen(
    graceMs: number,
    timeoutMs = 30000,
    signal?: AbortSignal,
  ): Promise<void> {
    const tracker = this.indexingTracker;
    if (!tracker) return;
    const begun = await this.waitForTracker(() => !tracker.isDone(), graceMs, signal);
    if (begun) await this.waitForTracker(() => tracker.isDone(), timeoutMs, signal);
  }

  /** Resolve true when `predicate` holds after a tracker update, false at the timeout. */
  private waitForTracker(
    predicate: () => boolean,
    timeoutMs: number,
    signal?: AbortSignal,
  ): Promise<boolean> {
    if (signal?.aborted) return Promise.reject(new Error("Aborted"));
    if (predicate()) return Promise.resolve(true);
    return new Promise<boolean>((resolve, reject) => {
      const finish = (fn: () => void) => {
        clearTimeout(timer);
        this.trackerListeners.delete(listener);
        signal?.removeEventListener("abort", onAbort);
        fn();
      };
      const listener = () => {
        if (predicate()) finish(() => resolve(true));
      };
      const onAbort = () => finish(() => reject(new Error("Aborted")));
      const timer = setTimeout(() => finish(() => resolve(false)), timeoutMs);
      this.trackerListeners.add(listener);
      signal?.addEventListener("abort", onAbort, { once: true });
    });
  }

  private async waitForDocumentDiagnostics(
    uri: string,
    timeoutMs = 15000,
    signal?: AbortSignal,
  ): Promise<void> {
    if (this.diagnosticsReceivedUris.has(uri)) return;

    return waitOnce(timeoutMs, signal, (waiter) => {
      const waiters = this.diagnosticWaiters.get(uri) ?? [];
      waiters.push(waiter);
      this.diagnosticWaiters.set(uri, waiters);
    });
  }
}

/**
 * Resolves at the timeout or when the registered waiter's `resolve` runs,
 * whichever comes first. Rejects on abort.
 */
function waitOnce(
  timeoutMs: number,
  signal: AbortSignal | undefined,
  register: (waiter: { resolve: () => void; timer: ReturnType<typeof setTimeout> }) => void,
): Promise<void> {
  return new Promise<void>((resolve, reject) => {
    let settled = false;
    const settle = (fn: () => void) => {
      if (settled) return;
      settled = true;
      clearTimeout(timer);
      signal?.removeEventListener("abort", onAbort);
      fn();
    };
    const onAbort = () => settle(() => reject(new Error("Aborted")));
    signal?.addEventListener("abort", onAbort, { once: true });
    const timer = setTimeout(() => settle(resolve), timeoutMs);
    register({ resolve: () => settle(resolve), timer });
  });
}
