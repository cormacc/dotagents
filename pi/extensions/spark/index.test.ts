#!/usr/bin/env tsx
import { readFileSync } from "node:fs";
import { footer, metricsReport, nameOf, parseMetrics, parseStatus, refusal, type SparkStatus } from "./index.ts";

function assert(condition: unknown, message: string): asserts condition {
  if (!condition) throw new Error(message);
}

// The shape that hosts/spark/spark-model.clj prints for `status`.
const json = JSON.stringify({
  models: [
    { name: "ds41f", unit: "spark-ds41f.service", state: "activating" },
    { name: "flashnext", unit: "podman-flashnext-hibana.service", state: "inactive" },
    { name: "qwen4", unit: "podman-qwen4-hibana.service", state: "failed" },
  ],
  active: "ds41f",
});
const parsed = parseStatus(json);
assert(parsed.active === "ds41f" && parsed.state === "activating", `parse: ${JSON.stringify(parsed)}`);
console.log("ok - status JSON gives the active model and its unit state");

assert(nameOf("deepseek-v4.1-flash") === "ds41f" && nameOf("Qwen4-35B-A3B") === "qwen4" && nameOf("Qwen4-35B-A3B-flare") === "hyperflare" && nameOf("muse-glimmer-1.5-30b") === "glimmer", "nameOf maps ids");
assert(nameOf("other") === undefined, "nameOf ignores unknown ids");
console.log("ok - model ids map to spark-model names");

const starting: SparkStatus = { ...parsed, ready: false };
const ready: SparkStatus = { active: "ds41f", state: "active", ready: true };
// Port 8000 can answer while the oneshot unit is still activating.
const httpEarly: SparkStatus = { active: "ds41f", state: "activating", ready: true };
assert(footer(starting) === "spark: ds41f activating", footer(starting));
assert(footer(httpEarly) === "spark: ds41f activating", footer(httpEarly));
assert(footer(ready) === "spark: ds41f ready", footer(ready));
assert(footer({ active: null, ready: false }) === "spark: no model", "idle footer");
assert(footer({ active: null, ready: false, error: "timeout" }) === "spark: unreachable", "error footer");
console.log("ok - footer distinguishes ready, starting, idle and unreachable");

assert(refusal("ds41f", ready) === undefined, "the running model is accepted");
assert(refusal("ds41f", starting) === undefined, "the starting model is accepted");
const other = refusal("qwen4", ready);
assert(other?.includes("running ds41f") && other.includes('"/spark qwen4"'), `other: ${other}`);
const idle = refusal("qwen4", { active: null, ready: false });
assert(idle?.includes("no model") && idle.includes('"/spark qwen4"'), `idle: ${idle}`);
assert(refusal("qwen4", { active: null, ready: false, error: "x" }) === undefined, "unknown status does not block");
console.log("ok - refusal names the running model and the /spark command");

const sampleMetrics = [
  "# HELP vllm:prompt_tokens_total x",
  'vllm:prompt_tokens_total{engine="0",model_name="m"} 1000.0',
  'vllm:request_success_total{finished_reason="stop"} 3.0',
  'vllm:request_success_total{finished_reason="length"} 1.0',
  'vllm:prompt_tokens_created{engine="0"} 1.79e+09',
  'vllm:request_generation_tokens_sum{engine="0"} 340.0',
  'vllm:request_decode_time_seconds_sum{engine="0"} 20.0',
  'vllm:spec_decode_num_drafts_total{engine="0"} 100.0',
  'vllm:spec_decode_num_draft_tokens_total{engine="0"} 300.0',
  'vllm:spec_decode_num_accepted_tokens_total{engine="0"} 150.0',
].join("\n");
const pm = parseMetrics(sampleMetrics);
assert(pm.get("request_success_total") === 4, "labels are summed");
assert(!pm.has("prompt_tokens_created"), "_created series are skipped");
const rep = metricsReport(pm, "ds41f");
assert(rep.includes("4 done") && rep.includes("decode: 17.0 tok/s"), rep);
assert(rep.includes("50.0% of drafts accepted, 2.50 tokens per step") && rep.includes("KV cache in use: –"), rep);
console.log("ok - vLLM metrics parse and report");

// A live capture from ds41f, when present, must give every line a number.
const live = process.env.SPARK_METRICS_FILE;
if (live) {
  const lr = metricsReport(parseMetrics(readFileSync(live, "utf8")), "ds41f");
  console.log(lr);
  assert(!lr.includes("NaN"), lr);
}
