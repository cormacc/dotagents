# Meter extension

Appends one status line to each tool result, so that the model sees where the session stands and can decide for itself when to prune or compact its context:

```
[meter] turn 12 · context 48.3k of 1.00M tokens · session input 1.21M (cached 1.10M), output 14.2k · elapsed 6m12s
```

- **turn** :: assistant messages on the current branch.
- **context** :: `ctx.getContextUsage()` against the model's context window.
- **session input / output** :: summed provider usage on the current branch; input includes cache reads and writes.
- **elapsed** :: time since the session header timestamp.

The line states facts and prescribes nothing. It goes on the newest tool result, which no earlier request contains, so the provider's prompt cache for earlier turns is unchanged.

## Loading

Opt-in only. The directory has no `index.ts`, so Pi does not auto-discover it, and `pi/settings.json` does not list it. Load it for one run:

```
pi -e ~/.pi/agent/extensions/meter/meter.ts
```

It exists for the experiment in `TASKS.org` task `d5aadd08` ("Experiment: does the meter replace the 150k compaction rule?"): Pi does not give Claude Opus models their context size, and only Sonnet 4.5 and Haiku 4.5 get it from the API (Anthropic docs, 'Context windows', section 'Context awareness'). `test.sh` runs the suite; `scripts/check.sh` runs every extension `test.sh`. It has no slash commands, keybindings or dependencies outside Pi.

## Test

`meter.test.ts` checks the totals and the line format, then drives the installed Pi in RPC mode with a dummy model that echoes the tool result it receives. A control run without the extension shows no meter line.

```
source pi/extensions/test/support/locked-tools.sh && "$TSX" pi/extensions/meter/meter.test.ts
```
