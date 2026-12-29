# Instruction metrics

From the root of the repository that holds the files, compare repository-relative instruction files against a Git revision without making source copies:

```sh
bb <skill-dir>/scripts/compare-instructions.bb --ref HEAD -- home/AGENTS.md skills/self-improvement/SKILL.md
```

The JSON report includes per-file and total before, after and delta values for newline counts, UTF-16 character counts, and estimated tokens. Lines use `wc -l` semantics. Tokens use Pi's text heuristic, `ceil(characters / 4)`, rounded per file and then summed for totals; they are not tokenizer measurements. The report records the resolved baseline commit. Paths must be repository-relative and exist both at that commit and in the working tree; missing inputs fail rather than becoming zero counts. Run the fixtures with `bb <skill-dir>/scripts/test-compare-instructions.bb`.
