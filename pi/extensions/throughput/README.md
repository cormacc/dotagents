# throughput

Measures the speed of each model response on the client, for every provider, so that a model that feels slow can be checked against numbers.

- **Footer:** for the current model, the last response and the session median: `17.2 tok/s (med 16.8) · TTFT 4.1s (med 3.0s)`.
- **`/throughput`:** for each model in the session: responses, median decode rate and TTFT, median overall rate, input (with cached) and output tokens.

## What the numbers mean

- **TTFT:** from the provider request to the first streamed content delta. It includes the network, the provider's queue and prefill.
- **Decode:** output tokens after the first delta, divided by the time from the first delta to the end. Responses with fewer than 16 output tokens or less than 300 ms of streaming give no decode rate.
- **Overall:** output tokens divided by the whole request time.
- **Hidden reasoning:** when a provider reports reasoning tokens but streams no thinking text, the model generated them before the first delta. They are left out of the decode rate, TTFT includes their time, and `/throughput` counts these responses.

Records are kept in memory for the session only. Errors and aborted responses are not recorded. For server-side data from the DGX Spark (vLLM), see `/spark stats` in [../spark](../spark/README.md).

## Tests

`./test.sh` runs the unit tests of the rate, median, footer and report logic.
