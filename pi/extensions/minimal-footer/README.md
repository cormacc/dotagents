# minimal-footer

A compact footer that replaces pi's default footer. It is a fork of [`@ogulcancelik/pi-minimal-footer`](https://github.com/ogulcancelik/pi-extensions) 0.1.15 (MIT, [LICENSE](LICENSE)), with two changes:

- **One status line.** The text that other extensions set with `ctx.ui.setStatus()` (for example `throughput`'s tok/s and TTFT, and `spark`'s start progress) joins the main line after the context gauge, ordered by status key, instead of a line of its own. On a narrow terminal the segments wrap.
- **Quota from herdr-orch.** The subscription line comes from `oh usage --format json` ([contract](../../../skills/herdr-orch/scripts/docs/contract.md#usage)), not from the upstream per-provider quota fetchers. The line follows the current model's pi provider ID (`anthropic`, `openai-codex`, ...), which `oh` reports as `localProvider`, and shows the account-wide windows (for example `5h` and `Week`) with their reset times. A row that `oh` did not fetch fresh shows dimmed, as `<provider> (stale)`. Providers without a subscription row, such as `spark`, show no quota line.

## Layout

```
~/dotfiles > main * > claude-opus-5-5 > high > ctx ━━━──────── 23% 46k/200k > 41 tok/s (med 38) · TTFT 1.2s (med 1.1s)
Claude > 5h ━━──────── 14% 2h41m > Week ─────────── 4% 3d
```

## Quota polling

The footer runs `oh usage` from `$HOME` at session start, on a model change and every 60 seconds, one run at a time. It leaves Herdr's terminal variables (`HC_*`, `HERDR_*`) out of `oh`'s environment: `oh`'s caller gate refuses variables that no process ancestor hosts (for example in a pi started from tmux inside a Herdr pane), and quota needs no terminal. A failed run keeps the last answer on screen. `oh` caches each provider (300 s for Anthropic, 60 s for Codex) behind a lock, so many pi instances still cost one provider request per TTL.

## Configuration

Environment variables (all optional):

| Variable | Description | Default |
| --- | --- | --- |
| `PI_MINIMAL_FOOTER_SHOW_CWD` | Show the working directory | `1` |
| `PI_MINIMAL_FOOTER_SHOW_BRANCH` | Show the git branch, dirty state and ahead/behind counts | `1` |
| `PI_MINIMAL_FOOTER_SHOW_PROVIDER` | Show `provider/model-id` instead of the short model ID | `0` |
| `PI_MINIMAL_FOOTER_OH` | Path to `oh` | `~/.agents/skills/herdr-orch/scripts/oh` |

False values: `0`, `false`, `no`, `off` (any case). Without an executable `oh`, the footer shows no quota line.

## Dependencies

- The herdr-orch skill's `oh` and Babashka, for the quota line.

## Tests

`./test.sh` checks the parsing of the `oh usage` envelope.

## Merging upstream

Upstream changes to the context gauge, git state and layout apply to `index.ts`. Its quota fetchers, shared usage cache and auth helpers are not in this fork.
