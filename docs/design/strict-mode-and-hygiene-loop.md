<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# Strict mode and the hygiene loop

## The problem

The policy gate blocks on what a change wrote. Two kinds of violation therefore never
block:

1. Code that got past the gates once. It is old code from then on.
2. Code that a rule forbids only since the rule was added or changed.

Both grow with a codebase and with its rules. A strict gate answers the first for a
repository that starts clean. It does not answer the second: a file that nobody changes
is never judged again. So both a strict mode and a loop over the whole repository are
needed.

## What exists

1. The governance setting `:policy-judge/finding-scope` has two values. Under both, a
   finding outside the functions a change edits is a warning.
2. The policy gates run in verify and review. Their warnings are saved with the run, and
   no later step reads them. The PR shows only the reviewer's own.
3. `mf scan --semantic` asks the model about 5 files per rule. Of the 9 rules the gate
   acts on, 8 have no file pattern. For those the 5 files are the first that Git lists:
   in this repository, `.calva`, `.claude` and `.clj-kondo` files.
4. The judge's answers are kept for the length of a run, by rule and file content.

## The design

### Finding scope

| Value | A finding blocks when it is |
|---|---|
| `:edited-lines` (default) | about a line the change wrote or touched |
| `:edited-forms` | anywhere in a function the change edits |
| `:changed-files` (new) | anywhere in a file the change touches |

`:changed-files` is strict mode. A finding that the judge grades minor stays a warning
under all three.

The setting is per operator today, in `~/.miniforge/config.edn`. A repository can also
ask for one, as `:repo/finding-scope` in its `.miniforge/config.edn`. The stricter of
the two applies, so a repository can tighten the gate and never loosen it. The gate reads
the file at the commit the task started from, as it does for linters, so a task cannot
change its own check. `mf init` turns strict mode on in a repository without a commit.

### Warnings in the PR

Release adds a section with the policy gates' warnings to every PR body, also to one that a
releaser agent wrote. GitHub refuses a body of more than 65,536 characters, so release cuts
a longer one and says so in it.

### The ledger

The ledger holds the judge's verdicts for a repository, on the operator's machine. A
verdict belongs to one file content and to what the judge was asked about one rule: the
rule's text and the instructions around it. When either changes, the file is due again for
that rule. This is how a changed rule reaches old code.

Runs add their verdicts to the ledger. The gate never reads it: a local run's agent can
write to the operator's home directory, and a stored verdict must not pass a change.

### The scan

`mf scan --semantic` judges the files that are due, up to a limit per pass, and reports
every finding the ledger holds for the current files. It uses the rules the gate acts on,
so a repository the scan finds clean is ready for strict mode. It says how many files are
still due. The ledger names each file by its path from the repository's root, as a run
does, whichever directory the scan is given.

The files that were sent to the judge longest ago go first, and those never sent before
them. A file the judge fails for stays due and goes to the back, so a few files that always
fail cannot keep the scan from the rest.

### The hygiene pass

`mf hygiene` runs the scan, picks the rule with the most findings, and prints the fix it
would make for a few files. With `--fix` it starts a normal run for it, which goes through
all gates and opens a PR. It starts none while an earlier hygiene PR is open or another
pass is fixing the same repository on that machine, and it does not try a finding twice
until the file or the rule changes. It leaves out files that differ from the commit the run
starts from: HEAD for a local run, `main` on origin for a governed one. The report works for
any path, `--fix` only from the root of the repository it fixes. One call is one pass, so
cron can drive it.

## Cost

A judge call sends the rules, 67 KB of text, and one file. At 4 bytes per token and the
prices in `llm/cost-table.edn` for `claude-sonnet-4-6`, that is about 0.06 USD per file
with no prompt caching. The 5,269 Clojure files in this repository's components, bases and
projects come to roughly 300 USD, once. After that a pass pays only for files and rules
that changed. A change of the judge's own instructions makes every file due, and so costs a
full pass again.

The limits are settings with low defaults: 25 files per pass, 5 files per PR, 1 open PR.
Fixing is off by default.

## Limits

1. The judge misses some violations, so an empty report is not proof.
2. The ledger and the lock are per machine. Two machines that scan the same repository both
   pay, and two that fix it at the same time can each open a PR. A CI runner that starts
   clean each time must keep the ledger between passes.
3. Files of 50 KB or more are not judged, by the gate or the scan. The scan counts them.

## Order of work

1. `strict-finding-scope`, then `repo-finding-scope`
2. `policy-warnings-in-pr`
3. `verdict-ledger`, then `scan-judges-the-repo` and `run-verdicts-in-ledger`
4. `hygiene-pass`
