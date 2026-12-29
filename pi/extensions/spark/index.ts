/**
 * Spark: the model servers on the DGX Spark share port 8000 and at most one
 * runs (cormacc/dotfiles hosts/spark/models.nix). The `spark` provider in
 * models.json lists all of them; this extension reports which one runs when a
 * session uses one, refuses a /model selection of another, and switches with
 * /spark. It sets a footer status only while a model starts. The Spark side is
 * `spark-model` over SSH, which only starts and stops systemd units, so
 * readiness is read here from the API.
 */

import type { ExtensionAPI, ExtensionContext } from "@earendil-works/pi-coding-agent";

export const PROVIDER = "spark";
const SSH_HOST = process.env.PI_SPARK_SSH_HOST ?? "spark";
const API = "http://spark.internal:8000/v1";
const POLL_MS = 10_000;
// A first DeepSeek start after an image change fills the JIT cache (24 min
// measured; the recipe allows 45).
const START_LIMIT_MS = 60 * 60_000;

/** spark-model name -> pi model id in models.json. */
export const MODELS: Record<string, string> = {
  qwen4: "Qwen4-35B-A3B",
  flashnext: "Qwen3.8-Flash-Next",
  ds41f: "deepseek-v4.1-flash",
  hyperflare: "Qwen4-35B-A3B-flare",
  glimmer: "muse-glimmer-1.5-30b",
};

export interface SparkStatus {
  /** spark-model name of the unit that is not inactive or failed. */
  active: string | null;
  /** systemd ActiveState of that unit. */
  state?: string;
  /** The API on port 8000 answers /models. */
  ready: boolean;
  /** Why the status is unknown: SSH failed or returned no JSON. */
  error?: string;
}

/** Sums each vLLM metric over its label sets; skips the *_created series. */
export function parseMetrics(text: string): Map<string, number> {
  const m = new Map<string, number>();
  for (const line of text.split("\n")) {
    const r = /^vllm:(\w+)(?:\{[^}]*\})?\s+(\S+)$/.exec(line);
    if (r && !r[1].endsWith("_created")) m.set(r[1], (m.get(r[1]) ?? 0) + Number(r[2]));
  }
  return m;
}

/** Server-side totals since the server started, for every client. */
export function metricsReport(m: Map<string, number>, name: string): string {
  const g = (k: string) => m.get(k) ?? 0;
  const ratio = (a: number, b: number) => (b > 0 ? a / b : undefined);
  const fmt = (x: number | undefined, d = 1, unit = "") => (x === undefined ? "–" : `${x.toFixed(d)}${unit}`);
  const pct = (x?: number) => fmt(x === undefined ? undefined : x * 100, 1, "%");
  return [
    `spark ${name}, vLLM since server start (all clients):`,
    `requests: ${g("request_success_total")} done, ${g("num_requests_running")} running, ${g("num_requests_waiting")} waiting`,
    `decode: ${fmt(ratio(g("request_generation_tokens_sum"), g("request_decode_time_seconds_sum")), 1, " tok/s")} ` +
      `(${g("request_generation_tokens_sum")} tokens in ${fmt(g("request_decode_time_seconds_sum"), 0, " s")})`,
    `TTFT: ${fmt(ratio(g("time_to_first_token_seconds_sum"), g("time_to_first_token_seconds_count")), 1, " s")} mean`,
    `prompt: ${g("prompt_tokens_total")} tokens, prefix cache hits ${pct(ratio(g("prefix_cache_hits_total"), g("prefix_cache_queries_total")))}`,
    `speculative decoding: ${pct(ratio(g("spec_decode_num_accepted_tokens_total"), g("spec_decode_num_draft_tokens_total")))} of drafts accepted, ` +
      `${fmt(ratio(g("spec_decode_num_drafts_total") + g("spec_decode_num_accepted_tokens_total"), g("spec_decode_num_drafts_total")), 2)} tokens per step`,
    `KV cache in use: ${pct(m.get("kv_cache_usage_perc"))}`,
  ].join("\n");
}

export function nameOf(modelId: string): string | undefined {
  return Object.keys(MODELS).find((n) => MODELS[n] === modelId);
}

export function parseStatus(json: string): Pick<SparkStatus, "active" | "state"> {
  const s = JSON.parse(json) as { active: string | null; models: { name: string; state: string }[] };
  return { active: s.active, state: s.models.find((m) => m.name === s.active)?.state };
}

export function footer(s: SparkStatus): string {
  if (s.error) return "spark: unreachable";
  if (!s.active) return "spark: no model";
  return `spark: ${s.active} ${s.ready && s.state === "active" ? "ready" : (s.state ?? "starting")}`;
}

/** Why `name` cannot be used now, or undefined when it is the running model. */
export function refusal(name: string, s: SparkStatus): string | undefined {
  if (s.error || s.active === name) return undefined;
  if (!s.active) return `spark runs no model. Run "/spark ${name}" to start ${name}.`;
  return `spark is running ${s.active}. To use ${name}, run "/spark ${name}": it shuts down ${s.active} and starts ${name}.`;
}

export default function (pi: ExtensionAPI) {
  let reverting = false;
  let poll: AbortController | undefined;
  // A probe can outlive its session (`pi -p` ends sooner), and a stale ctx throws on any use.
  let live = false;

  async function remote(args: string[], timeout = 15_000) {
    return pi.exec("ssh", ["-o", "BatchMode=yes", "-o", "ConnectTimeout=5", SSH_HOST, "spark-model", ...args], { timeout });
  }

  async function probe(): Promise<SparkStatus> {
    const [ssh, ready] = await Promise.all([
      remote(["status"]),
      fetch(`${API}/models`, { signal: AbortSignal.timeout(3000) }).then((r) => r.ok, () => false),
    ]);
    if (ssh.code !== 0) return { active: null, ready, error: (ssh.stderr || ssh.stdout).trim() || `ssh exit ${ssh.code}` };
    try {
      return { ...parseStatus(ssh.stdout), ready };
    } catch (e) {
      return { active: null, ready, error: `spark-model status: ${(e as Error).message}` };
    }
  }

  /** Reports the Spark's state for the session's model; a refusal says more, so it wins. */
  function report(ctx: ExtensionContext, name: string, s: SparkStatus) {
    const why = refusal(name, s);
    if (why) ctx.ui.notify(why, "warning");
    else ctx.ui.notify(footer(s), s.error ? "warning" : "info");
  }

  async function useModel(ctx: ExtensionContext, name: string) {
    const model = ctx.modelRegistry.find(PROVIDER, MODELS[name]);
    if (model && !(await pi.setModel(model))) ctx.ui.notify(`spark: cannot select ${MODELS[name]}`, "error");
  }

  /** Polls until `name` serves, fails or the limit passes; one poll at a time. */
  async function awaitReady(ctx: ExtensionContext, name: string) {
    poll?.abort();
    const ac = (poll = new AbortController());
    const started = Date.now();
    let seen = false;
    while (!ac.signal.aborted && Date.now() - started < START_LIMIT_MS) {
      await new Promise((r) => setTimeout(r, POLL_MS));
      if (ac.signal.aborted) return;
      const s = await probe();
      if (ac.signal.aborted) return;
      const mins = Math.floor((Date.now() - started) / 60_000);
      if (s.active === name) seen = true;
      if (s.active === name && s.state === "active" && s.ready) {
        ctx.ui.setStatus("spark", undefined);
        ctx.ui.notify(`spark: ${name} is ready after ${mins} min`, "info");
        await useModel(ctx, name);
        return;
      }
      // The start job is queued behind the stop of the old server, so allow
      // a few polls before the unit shows.
      if (seen && s.active !== name && !s.error) {
        ctx.ui.setStatus("spark", undefined);
        ctx.ui.notify(`spark: ${name} stopped while it started (journalctl on spark has the log)`, "error");
        return;
      }
      ctx.ui.setStatus("spark", `spark: starting ${name} (${mins} min)`);
    }
    if (ac.signal.aborted) return;
    ctx.ui.setStatus("spark", undefined);
    ctx.ui.notify(`spark: ${name} is not ready after ${START_LIMIT_MS / 60_000} min`, "error");
  }

  pi.on("session_start", async (_event, ctx) => {
    live = true;
    const name = ctx.model?.provider === PROVIDER ? nameOf(ctx.model.id) : undefined;
    if (!name) return;
    void probe().then((s) => {
      if (live) report(ctx, name, s);
    });
  });

  pi.on("session_shutdown", async () => {
    live = false;
    poll?.abort();
  });

  pi.on("model_select", async (event, ctx) => {
    if (reverting || event.model.provider !== PROVIDER) return;
    const name = nameOf(event.model.id);
    if (!name) return;
    const s = await probe();
    if (!live) return;
    report(ctx, name, s);
    if (!refusal(name, s) || !event.previousModel) return;
    reverting = true;
    try {
      await pi.setModel(event.previousModel);
    } finally {
      reverting = false;
    }
  });

  pi.registerCommand("spark", {
    description: "Show or switch the model that runs on the DGX Spark: /spark [status | stats | stop | <name>]",
    getArgumentCompletions: (prefix: string) =>
      ["status", "stats", "stop", ...Object.keys(MODELS)].filter((v) => v.startsWith(prefix)).map((v) => ({ value: v, label: v })),
    handler: async (args, ctx) => {
      let arg = args.trim();
      const s = await probe();
      if (s.error) {
        ctx.ui.notify(`spark: cannot read status over SSH (${SSH_HOST}): ${s.error}`, "error");
        return;
      }
      if (!arg) {
        const labels = Object.keys(MODELS).map((n) => `${n}  ${MODELS[n]}${n === s.active ? `  (${s.state})` : ""}`);
        const choice = await ctx.ui.select(`spark: ${footer(s).slice(7)}`, [...labels, "stop"]);
        if (!choice) return;
        arg = choice.split(/\s+/)[0];
      }
      if (arg === "stats") {
        if (!s.active) {
          ctx.ui.notify("spark: no model runs", "info");
          return;
        }
        const res = await fetch(`${API.replace(/\/v1$/, "")}/metrics`, { signal: AbortSignal.timeout(3000) }).catch(() => undefined);
        const m = res?.ok ? parseMetrics(await res.text()) : new Map<string, number>();
        ctx.ui.notify(m.size ? metricsReport(m, s.active) : `spark: ${s.active} serves no vLLM /metrics`, "info");
        return;
      }
      if (arg === "status") {
        ctx.ui.notify(footer(s), "info");
        return;
      }
      if (arg === "stop") {
        if (!s.active || !(await ctx.ui.confirm("Stop spark?", `This shuts down ${s.active}.`))) return;
        poll?.abort();
        ctx.ui.setStatus("spark", undefined);
        const r = await remote(["stop"]);
        ctx.ui.notify(r.code === 0 ? `spark: stopping ${s.active}` : `spark-model stop: ${r.stderr.trim()}`, r.code === 0 ? "info" : "error");
        return;
      }
      if (!MODELS[arg]) {
        ctx.ui.notify(`spark: unknown model "${arg}". Models: ${Object.keys(MODELS).join(", ")}`, "error");
        return;
      }
      if (s.active === arg) {
        if (s.state === "active" && s.ready) await useModel(ctx, arg);
        else void awaitReady(ctx, arg);
        return;
      }
      if (s.active && !(await ctx.ui.confirm(`Switch spark to ${arg}?`, `This shuts down ${s.active} and starts ${arg}.`))) return;
      const r = await remote(["switch", arg]);
      if (r.code !== 0) {
        ctx.ui.notify(`spark-model switch ${arg}: ${(r.stderr || r.stdout).trim()}`, "error");
        return;
      }
      ctx.ui.notify(`spark: starting ${arg}. The footer shows progress; pi selects ${MODELS[arg]} when it is ready.`, "info");
      void awaitReady(ctx, arg);
    },
  });
}
