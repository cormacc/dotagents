/**
 * Throughput: measures each model response on the client, so a model that
 * feels slow can be checked against numbers, for every provider.
 *
 * - TTFT: from the provider request to the first streamed content delta.
 *   It includes the network, the provider's queue and prefill.
 * - Decode: output tokens after the first delta, divided by the time from the
 *   first delta to the end.
 * - Hidden reasoning: when the provider reports reasoning tokens but streams
 *   no thinking text, those tokens were generated before the first delta. They
 *   are left out of the decode rate and inflate TTFT; the record is flagged.
 *
 * The footer shows the last response and the session median for the current
 * model; /throughput shows the session per model. Records stay in memory.
 */

import type { ExtensionAPI, ExtensionContext } from "@earendil-works/pi-coding-agent";

/** Shorter responses give a decode rate dominated by chunking jitter. */
const MIN_DECODE_TOKENS = 16;
const MIN_DECODE_MS = 300;

export interface Sample {
  model: string;
  input: number;
  cacheRead: number;
  output: number;
  ttftMs: number;
  /** Tokens per second; undefined when the response was too short to measure. */
  decode?: number;
  /** Output tokens per second over the whole request. */
  overall: number;
  hiddenReasoning: boolean;
}

export interface Timing {
  requestAt: number;
  firstDeltaAt: number;
  endAt: number;
  thinkingStreamed: boolean;
}

interface UsageLike {
  input: number;
  output: number;
  cacheRead: number;
  reasoning?: number;
}

export function sample(model: string, usage: UsageLike, t: Timing): Sample {
  const hiddenReasoning = !t.thinkingStreamed && (usage.reasoning ?? 0) > 0;
  const streamed = usage.output - (hiddenReasoning ? usage.reasoning! : 0);
  const decodeMs = t.endAt - t.firstDeltaAt;
  const decode =
    streamed >= MIN_DECODE_TOKENS && decodeMs >= MIN_DECODE_MS ? ((streamed - 1) * 1000) / decodeMs : undefined;
  return {
    model,
    input: usage.input,
    cacheRead: usage.cacheRead,
    output: usage.output,
    ttftMs: t.firstDeltaAt - t.requestAt,
    decode,
    overall: (usage.output * 1000) / Math.max(1, t.endAt - t.requestAt),
    hiddenReasoning,
  };
}

export function median(xs: number[]): number | undefined {
  if (xs.length === 0) return undefined;
  const s = [...xs].sort((a, b) => a - b);
  const m = s.length >> 1;
  return s.length % 2 ? s[m] : (s[m - 1] + s[m]) / 2;
}

const rate = (x?: number) => (x === undefined ? "–" : x >= 100 ? x.toFixed(0) : x.toFixed(1));
const secs = (ms?: number) => (ms === undefined ? "–" : `${(ms / 1000).toFixed(1)}s`);

/** Footer text for the newest sample of a model and that model's medians. */
export function footer(samples: Sample[]): string | undefined {
  const last = samples.at(-1);
  if (!last) return undefined;
  const dec = median(samples.flatMap((s) => (s.decode === undefined ? [] : [s.decode])));
  const ttft = median(samples.map((s) => s.ttftMs));
  return `${rate(last.decode)} tok/s (med ${rate(dec)}) · TTFT ${secs(last.ttftMs)} (med ${secs(ttft)})`;
}

export function report(samples: Sample[]): string {
  if (samples.length === 0) return "throughput: no responses measured in this session";
  const byModel = Map.groupBy(samples, (s) => s.model);
  const lines = ["throughput (this session; decode and TTFT are medians):"];
  for (const [model, ss] of byModel) {
    const dec = ss.flatMap((s) => (s.decode === undefined ? [] : [s.decode]));
    const hidden = ss.filter((s) => s.hiddenReasoning).length;
    const sum = (f: (s: Sample) => number) => ss.reduce((a, s) => a + f(s), 0);
    lines.push(
      `${model}: ${ss.length} resp · decode ${rate(median(dec))} tok/s (${dec.length} measured) · ` +
        `TTFT ${secs(median(ss.map((s) => s.ttftMs)))} · overall ${rate(median(ss.map((s) => s.overall)))} tok/s · ` +
        `in ${sum((s) => s.input + s.cacheRead)} (cached ${sum((s) => s.cacheRead)}) · out ${sum((s) => s.output)}` +
        (hidden ? ` · ${hidden} with hidden reasoning (in TTFT, not in decode)` : ""),
    );
  }
  return lines.join("\n");
}

const key = (m: { provider: string; id: string }) => `${m.provider}/${m.id}`;

export default function (pi: ExtensionAPI) {
  let samples: Sample[] = [];
  let requestAt: number | undefined;
  let firstDeltaAt: number | undefined;
  let thinkingStreamed = false;

  function show(ctx: ExtensionContext) {
    const model = ctx.model && key(ctx.model);
    ctx.ui.setStatus("throughput", model ? footer(samples.filter((s) => s.model === model)) : undefined);
  }

  pi.on("session_start", async (_event, ctx) => {
    samples = [];
    show(ctx);
  });

  // A retried request fires this again, so TTFT counts from the last attempt.
  pi.on("before_provider_request", () => {
    requestAt = Date.now();
    firstDeltaAt = undefined;
    thinkingStreamed = false;
  });

  pi.on("message_update", async (event) => {
    const t = event.assistantMessageEvent.type;
    if (!t.endsWith("_delta")) return;
    firstDeltaAt ??= Date.now();
    if (t === "thinking_delta") thinkingStreamed = true;
  });

  pi.on("message_end", async (event, ctx) => {
    const m = event.message;
    if (m.role !== "assistant") return;
    const t0 = requestAt;
    const t1 = firstDeltaAt;
    requestAt = firstDeltaAt = undefined;
    if (t0 === undefined || t1 === undefined || m.stopReason === "error" || m.stopReason === "aborted") return;
    samples.push(sample(key({ provider: m.provider, id: m.model }), m.usage, { requestAt: t0, firstDeltaAt: t1, endAt: Date.now(), thinkingStreamed }));
    show(ctx);
  });

  pi.on("model_select", async (_event, ctx) => show(ctx));

  pi.registerCommand("throughput", {
    description: "Show response throughput (decode tok/s, TTFT) for each model in this session",
    handler: async (_args, ctx) => ctx.ui.notify(report(samples), "info"),
  });
}
