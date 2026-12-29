# Eval workflow

Reference for the test/grade/review loop used by `skill-creator`. Load when
running the test cases or interpreting benchmark output.

Contents: [#Layout](#layout); [#Claude trigger-eval isolation](#claude-trigger-eval-isolation); then the numbered steps: spawn, draft assertions, capture timing, grade and review, and iterate.

## Layout

Put results in `<repository-root>/.tmp/<skill-name>-workspace/`, outside every
skills directory: a harness can discover a snapshot there as a second skill.
Within the workspace, organise by iteration (`iteration-1/`, `iteration-2/`,
…) and within that, each test case gets a directory (`eval-0/`, `eval-1/`,
…). Create directories as you go, not upfront.

## Claude trigger-eval isolation

This applies only to `--harness claude`; the default pi harness is not affected. The vendored `scripts/run_eval.py` Claude path writes each candidate into the same project `.claude/commands/` directory. Unique filenames do not isolate discovery: concurrent queries can see another query's candidate. Until the runner provides isolated discovery roots, pass `--num-workers 1` to `scripts.run_eval` or `scripts.run_loop`, and run only one trigger-eval process per project root. This is a serial workaround, not a fix for concurrent processes or unrelated candidate files already in that directory. It does not change the paired task-output evaluation below.

## Step 1: Spawn all runs in the same turn

For each test case, spawn two subagents in the same turn -- one with the skill, one without. Don't spawn with-skill first and come back for baselines later.

Each configuration and repetition needs its own `run-N/` directory. Start with `run-1/`; use `run-2/`, `run-3/`, and so on for repeated runs. The aggregator discovers grades only at `configuration/run-N/grading.json`.

```text
<workspace>/iteration-<N>/eval-<ID>/
├── eval_metadata.json
├── with_skill/run-1/
│   ├── outputs/
│   ├── timing.json
│   └── grading.json
└── without_skill/run-1/
    ├── outputs/
    ├── timing.json
    └── grading.json
```

**With-skill run:**

```text
Execute this task:
- Skill path: <path-to-skill>
- Task: <eval prompt>
- Input files: <eval files if any, or "none">
- Save outputs to: <workspace>/iteration-<N>/eval-<ID>/with_skill/run-1/outputs/
- Outputs to save: <what the user cares about -- the .docx, the final CSV, etc.>
```

**Baseline run** (same prompt; baseline depends on context):
- *New skill* -- no skill at all. Save to `without_skill/run-1/outputs/`.
- *Improving an existing skill* -- the previous version. Snapshot first (`cp -r <skill-path> <workspace>/skill-snapshot/`), then point the baseline subagent at the snapshot. Save to `old_skill/run-1/outputs/`.

Write `eval_metadata.json` for each test case (assertions empty for now).
Give each eval a descriptive name and use it as the directory name. If this
iteration changes prompts, write fresh metadata files — don't assume they
carry over.

```json
{
  "eval_id": 0,
  "eval_name": "descriptive-name-here",
  "prompt": "The user's task prompt",
  "assertions": []
}
```

## Step 2: While runs are in progress, draft assertions

Don't just wait. Draft objective assertions and explain them to the user.
If `evals/evals.json` already has `expectations`, review and explain those.

Good assertions are objectively verifiable with descriptive names that read
clearly in the viewer. Subjective qualities (writing style, design) belong
in human review, not assertions.

Once drafted, update `assertions` in `eval_metadata.json` and `expectations` in
`evals/evals.json`. Tell the
user what they'll see in the viewer (qualitative outputs + quantitative
benchmark).

## Step 3: As runs complete, capture timing

When the harness reports tokens and duration for a run, save them at once to `configuration/run-N/timing.json`. Otherwise omit the file; do not estimate.

```json
{
  "total_tokens": 84852,
  "duration_ms": 23332,
  "total_duration_seconds": 23.3
}
```

## Step 4: Grade, aggregate, launch the viewer

Put the outputs in front of the user before you judge them yourself or
revise the skill. Your own reading of the outputs comes second.

1. **Grade.** Spawn a grader subagent (or grade inline) using `agents/grader.md`. Save results to `configuration/run-N/grading.json` per run. The `expectations` array must use `text`, `passed`, `evidence` (not `name`/`met`/`details`) — the viewer depends on these exact fields. For programmatic checks, write a script and run it.

2. **Aggregate:**
   ```bash
   python -m scripts.aggregate_benchmark <workspace>/iteration-N --skill-name <name>
   expected_runs=12 # replace with evals x configurations x repetitions
   actual_runs="$(jq '.runs | length' <workspace>/iteration-N/benchmark.json)"
   test "$actual_runs" -gt 0 && test "$actual_runs" -eq "$expected_runs" || {
     printf 'Aggregator discovered %s runs; expected %s\n' "$actual_runs" "$expected_runs" >&2
     exit 1
   }
   jq '[.runs | group_by(.configuration)[] | {configuration: .[0].configuration, discovered_runs: length}]' <workspace>/iteration-N/benchmark.json
   ```
   Produces `benchmark.json` and `benchmark.md`. Do not interpret the aggregate until the non-empty count equals the intended number and the per-configuration counts are plausible. Put each `with_skill` row before its baseline counterpart. See `references/schemas.md` for the schema if generating manually.

3. **Analyst pass.** Read the benchmark and surface patterns the aggregate
   hides — non-discriminating assertions, high-variance evals, time/token
   tradeoffs. See `agents/analyzer.md`.

4. **Launch the viewer.** Always `generate_review.py` — don't write custom
   HTML:
   ```bash
   nohup python <skill-creator-path>/eval-viewer/generate_review.py \
     <workspace>/iteration-N \
     --skill-name "my-skill" \
     --benchmark <workspace>/iteration-N/benchmark.json \
     > /dev/null 2>&1 &
   VIEWER_PID=$!
   ```
   For iteration 2+, also pass `--previous-workspace <workspace>/iteration-<N-1>`.

   **Headless:** pass `--static <output_path>` to write a standalone HTML
   file. Feedback downloads as `feedback.json`; copy it into the workspace
   for the next iteration.

5. **Tell the user** where to look:
   - **Outputs** shows one test case at a time: the prompt, the output files
     (rendered inline where possible), the previous iteration's output and
     grades (collapsed), and a feedback box that saves as the user types.
   - **Benchmark** shows pass rate, time, and tokens per configuration, with
     per-eval breakdowns and analyst notes.
   - The user moves with prev/next or the arrow keys, then clicks "Submit
     All Reviews" to write `feedback.json`.

## Step 5: Read the feedback

When the user says they're done, read `feedback.json`:

```json
{
  "reviews": [
    {"run_id": "eval-0-with_skill", "feedback": "the chart is missing axis labels", "timestamp": "..."},
    {"run_id": "eval-1-with_skill", "feedback": "", "timestamp": "..."}
  ],
  "status": "complete"
}
```

Empty feedback means that test case looked fine; focus improvements where
the user had specific complaints. Kill the viewer:

```bash
kill $VIEWER_PID 2>/dev/null
```

## Iteration

1. Apply improvements to the skill.
2. Rerun all test cases into `iteration-<N+1>/`, including baselines. For
   new skills the baseline is `without_skill`; for improvements pick the
   most informative baseline (usually previous iteration, sometimes the
   original).
3. Launch the viewer with `--previous-workspace` pointing at the previous
   iteration.
4. Wait for review, read feedback, improve, repeat.

Stop when: user is happy, all feedback is empty, or progress stalls.

For rigorous A/B between two versions, see `agents/comparator.md` +
`agents/analyzer.md` — gives an independent agent two outputs blind and
judges quality. Optional; human review is usually enough.
