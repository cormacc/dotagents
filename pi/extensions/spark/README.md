# spark

Shows and switches the model that runs on the DGX Spark.

The Spark's model servers (Qwen4 35B-A3B on Hibana, Qwen4 35B-A3B on Hyperflare with a 1,048,576-token context, Qwen3.8-Flash-Next, DeepSeek V4.1 Flash and Muse Glimmer 1.5 30B) each need most of its unified memory, so at most one runs, and all serve on port 8000. The `spark` provider in [models.json](../../models.json) lists all of them. The Spark side is `spark-model` in cormacc/dotfiles (`hosts/spark/models.nix`), a Babashka script that starts and stops their systemd units.

- **Notification:** when a session starts on a spark model, or you select one, a transient notice: `spark: <name> ready`, `spark: <name> activating`, `spark: no model` or `spark: unreachable`, or the refusal below. Sessions on other providers get none.
- **Footer:** only while `/spark <name>` waits for a model, `spark: starting <name> (<n> min)`.
- **`/model`:** selecting a spark model that does not run restores the previous model and says which model runs and which `/spark` command switches.
- **`/spark`:** a list of the models, with the running one marked. `/spark <name>` asks for confirmation, runs `spark-model switch <name>`, shows progress in the footer and selects the model when the API answers. `/spark stop` stops the running model. `/spark status` shows the state as a notice.
- **`/spark stats`:** server-side totals from vLLM's `/metrics` since the server started, for all clients: decode rate, mean TTFT, prefix-cache hit rate, speculative-decoding acceptance and KV-cache use. The command reads only `vllm:` metrics, so it works for ds41f; for the others it says that they serve none. TensorFold (glimmer) has a `/metrics` endpoint, but its metrics have the `tensorfold:` prefix. The `throughput` extension measures each response of this session on the client.

## Requirements

- Key-based SSH to the Spark as a user that runs passwordless `sudo` (`ssh -o BatchMode=yes spark spark-model status` must work). Set `PI_SPARK_SSH_HOST` for another host alias.
- `spark.internal` resolves on the LAN.

## Tests

`./test.sh` runs the unit tests of the status, footer and refusal logic.
