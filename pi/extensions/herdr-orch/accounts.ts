import type { Provider } from "@earendil-works/pi-ai";
import { builtinProviders } from "@earendil-works/pi-ai/providers/all";
import { getAgentDir, type ExtensionAPI, type ExtensionCommandContext } from "@earendil-works/pi-coding-agent";
import { readFileSync } from "node:fs";
import { join } from "node:path";
import { privateBrowserOAuth } from "./private-browser.ts";

// Pi provider IDs may contain hyphens (`openai-codex`), so the base is the text before the
// final `-<N>` and must be a provider whose accounts this module can build.
const BASES = new Set(["anthropic"]);
const ACCOUNT = /^(.+)-[1-9][0-9]*$/;
const NUMBER = /^[1-9][0-9]*$/;

/** An Anthropic account identity `anthropic-<N>`: N is a positive integer without leading zeros. */
export function accountId(number: string): string {
  if (!NUMBER.test(number)) throw new Error("Account number must be a positive integer without leading zeros");
  return `anthropic-${number}`;
}

/** Return the supported base provider of a `<provider>-<N>` account identity, else undefined. */
export function accountBase(id: string): string | undefined {
  const base = ACCOUNT.exec(id)?.[1];
  return base !== undefined && BASES.has(base) ? base : undefined;
}

export function isAccountId(id: string): boolean {
  return accountBase(id) !== undefined;
}

/**
 * Models from Pi's cached remote catalog for the base provider. Pi overlays this catalog on
 * its built-in `anthropic` provider only, so without it an account lacks models released
 * after the installed Pi. The file format is Pi-internal: any read or shape failure yields
 * no models, which leaves the account on the built-in list.
 */
function cachedCatalogModels(base: string, storePath = join(getAgentDir(), "models-store.json")): any[] {
  try {
    const models = JSON.parse(readFileSync(storePath, "utf8"))?.[base]?.models;
    return Array.isArray(models) ? models.filter(model => model && typeof model.id === "string" && model.provider === base) : [];
  } catch {
    return [];
  }
}

/** Built-in models first; a catalog entry only adds an ID that the built-in list lacks. */
function withCatalog<T extends { id: string; type?: string }>(builtin: readonly T[], catalog: any[], chatOnly: boolean): T[] {
  const ids = new Set(builtin.map(model => model.id));
  return [...builtin, ...catalog.filter(model => !ids.has(model.id) && (!chatOnly || model.type === undefined || model.type === "chat"))];
}

type AnthropicStream = Provider<"anthropic-messages">["streamSimple"];

/** The built-in Anthropic provider. pi aliases only `@earendil-works/pi-ai/providers/all` for extensions, so
 * `providers/anthropic` resolves only where a dev `node_modules` happens to sit above this file. */
function anthropicProvider(): Provider<"anthropic-messages"> {
  const provider = builtinProviders().find((p) => p.id === "anthropic");
  if (!provider) throw new Error("pi-ai has no built-in anthropic provider");
  return provider as Provider<"anthropic-messages">;
}

/** Use native OAuth with private browser login and, if supplied, a shared streaming wrapper. */
export function accountProvider(id: string, getStreamWrapper?: () => AnthropicStream | undefined): Provider<"anthropic-messages"> {
  if (!isAccountId(id)) throw new Error("Invalid Anthropic account identity");
  const base = anthropicProvider();
  const catalog = cachedCatalogModels(accountBase(id)!);
  return {
    ...base,
    id,
    name: id,
    auth: { oauth: base.auth.oauth && privateBrowserOAuth(base.auth.oauth) },
    streamSimple(model, context, options) {
      const wrap = getStreamWrapper?.();
      return wrap ? wrap(model, context, options) : base.streamSimple(model, context, options);
    },
    getModels: () => withCatalog(base.getModels(), catalog, true).map((model) => ({ ...model, provider: id })),
    getAllModels: () => withCatalog(base.getModels(), catalog, false).map((model) => ({ ...model, provider: id })),
  };
}

/** Discover only the supported namespace; credentials stay in Pi's existing auth.json. */
export function storedAccountIds(authPath = join(getAgentDir(), "auth.json")): string[] {
  let data: unknown;
  try {
    data = JSON.parse(readFileSync(authPath, "utf8").replace(/^\uFEFF/, ""));
  } catch (error) {
    if ((error as NodeJS.ErrnoException).code === "ENOENT") return [];
    throw new Error("Cannot read Pi auth.json for account discovery");
  }
  if (!data || typeof data !== "object" || Array.isArray(data)) throw new Error("Invalid Pi auth.json");
  return Object.keys(data).filter(isAccountId).sort();
}

type AccountRegistrationAPI = Pick<ExtensionAPI, "on" | "registerProvider">;

function registerAccountProviders(pi: AccountRegistrationAPI) {
  let registry: ExtensionCommandContext["modelRegistry"] | undefined;
  pi.on("session_start", (_event, ctx) => { registry = ctx.modelRegistry; });
  const getStreamWrapper = () => {
    // Use only the transport callback, not registry streaming, which resolves auth again.
    // Look it up per request so extension load order does not affect discovery.
    const config = registry?.getRegisteredProviderConfig("anthropic");
    return config?.api === "anthropic-messages" ? config.streamSimple : undefined;
  };
  const registered = new Set<string>();
  const add = (id: string) => {
    if (registered.has(id)) return;
    pi.registerProvider(accountProvider(id, getStreamWrapper));
    registered.add(id);
  };
  for (const id of storedAccountIds()) add(id);
  return { registered, add };
}

export function registerStoredAccounts(pi: AccountRegistrationAPI): Set<string> {
  return registerAccountProviders(pi).registered;
}

export type SubcommandHandler = (args: string, ctx: ExtensionCommandContext) => Promise<void>;

const ACCOUNT_USAGE = "Use /oh account add [N] to register anthropic-<N>, then /login to sign in, /model to select this session's account, or /logout to remove its credential.";

/** Register stored accounts and return the `/oh account` handler, which `/oh` dispatches. */
export function registerAccounts(pi: ExtensionAPI): SubcommandHandler {
  const { registered, add } = registerAccountProviders(pi);
  return async (args, ctx) => {
    if (!ctx.hasUI) return;
    const parts = args.trim().split(/\s+/).filter(Boolean);
    if (parts.length === 0) {
      // A registered identity can lack a credential until /login, so the listing marks it.
      let stored: Set<string> | undefined;
      try { stored = new Set(storedAccountIds()); } catch { stored = undefined; }
      const rows = [...registered].sort().map((id) => stored === undefined || stored.has(id) ? id : `${id} (no credential: use /login)`);
      ctx.ui.notify(`${rows.length ? `Registered accounts: ${rows.join(", ")}.` : "No registered accounts."} ${ACCOUNT_USAGE}`, "info");
      return;
    }
    if (parts.length > 2 || parts[0] !== "add") {
      ctx.ui.notify(ACCOUNT_USAGE, "info");
      return;
    }
    try {
      let n = 1;
      while (registered.has(accountId(String(n)))) n++;
      const id = parts.length === 2 ? accountId(parts[1]) : accountId(String(n));
      add(id);
      ctx.ui.notify(`Registered ${id}. Use /login and choose ${id}, then /model and choose ${id}/<model>. /logout removes only the chosen account's credential.`, "info");
    } catch {
      ctx.ui.notify("Account registration failed. Use a positive account number without leading zeros, such as /oh account add 2.", "error");
    }
  };
}
