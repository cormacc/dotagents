# Evidence log entries

The log is `<tier-root>/RETROLOG.org`, at the root of the repository that owns the rule.

- Group each log entry under a dated session heading, then under a sub-heading that repeats the rule's instruction-file heading, so a reader can map evidence back to the rule. When one entry supports several rules, name each heading in the sub-heading, separated by ` / `.
- Give each new log entry a property drawer: `:KIND:` is `rule` when the evidence supports a new or changed rule, `miss` when an existing rule did not prevent the failure, `rejected` for a proposed rule or fix that the user declined, or `wide-run` for the interval marker of a wide retro (`:WINDOW:` replaces `:PREVENTS:` and `:SIGNAL_SOURCE:`; see [`retro`](../../retro/references/wide-scope.md)); `:PREVENTS:` names the failure that the rule should prevent; `:SIGNAL_SOURCE:` names the harness and model that produced the signal, as `<harness>/<model>`. Each `rule` entry also has `:SIGNAL:`, which states what a later session or the tree shows when the rule works. Do not add these properties to older entries.
- File a `:KIND: rejected` entry under the heading that the declined rule would have taken, with the user's reason paraphrased. A later retro drops a candidate that matches it unless the candidate's evidence is newer.
- Before you propose a change for a miss, search the log for the rule's heading text (`rg -n '<heading text>' <tier-root>/RETROLOG.org`) and read the matching entries. When the log already holds a miss for the rule, propose a change to the rule's mechanism or incentive, not a restated or additional rule.
- Before an edit narrows, merges or removes an instruction-file rule, search the log in the same way and read the entries, so that the edit does not discard the failure that the rule prevents.
- Keep evidence for a rule that was later removed or narrowed, and say so in the entry. A later capture then knows the case was already seen.
- Link the log from an instruction file only when the rule is not actionable without the history. A bare rule needs no link.
