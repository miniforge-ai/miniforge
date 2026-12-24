<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# fix(gate): lint findings the base commit already reports do not block

## Overview

The `:lint` gate runs the repository's declared linters over the files a
change touches and denies on any failure, including findings the task's base
commit already had in those files. This PR makes those findings warnings.
When a linter fails, the gate runs it again over the base's copy of the same
files and compares the two outputs.

- A finding is its path and message, without line and column, which an edit
  above it moves.
- The base excuses each of its findings once: a finding the base reports N
  times excuses at most N of the change's.
- Every other line the linter prints, such as a summary or a tool failure,
  must be one the base run printed too, with its numbers ignored.
- When every finding is excused and every other line matched, the linter's
  entry is a `:lint-base-findings` warning, and the gate passes.
- Otherwise the denial shows only the findings the base lacks, followed by
  the base's own findings on those files, labelled as such.

## Motivation

In a dogfood run, a task added tests to an existing test file and was sent
back for findings that main already had in that file, until it ran out of
redirects. The operator's call: a gate finding counts against a task only
when the task made it worse than main. The policy judge and the reviewer got
that rule in the previous two PRs. This PR gives the lint gate the same rule.

## Changes in Detail

| File | Change |
|------|--------|
| `gate/lint/base.clj` (new) | Exports the base tree, runs the linter there, and decides each failing linter's entry. |
| `gate/lint/check.clj` | `linter-entry` replaces `linter-error`. A failing run goes to `lint.base/outcome`. `declared-result` shares one base export across the linters and returns the warnings beside the errors. |
| `gate/lint/finding.clj` | `cut`, the per-denial output limit, is public, so the warning and the base's findings in a denial are cut the same way. |
| `gate/messages/en-US.edn` | `:lint/base-findings` (the warning) and `:lint/base-had` (the base's findings in a denial). |
| `tasks/stratum.clj` | `bb lint:stratum-files`, the gate's stratum-lint command, prints the fix step's output only when the fix fails. A successful fix printed `rewrote <path>`, which the base run would not print. When a signal ends stratum-lint it now exits with that signal's code rather than the tool-error code 2, so the gate sees a run that did not end on its own; on any tool failure the check also says it could not run. |

How the base is read:

- The base is the commit the gate already measures the change from and
  reads its declaration at (`git-change/resolve-base` over
  `base-candidates`).
- The export writes the base tree under a new private temp directory,
  through an index of its own, so the checkout's index and files are not
  touched. It runs where the checkout is: on the host, or in the capsule
  through the executor for a governed run. It is removed when the check
  ends.
- The export runs only when a linter fails with at least one finding on a
  file the base holds as a regular file. A symlink in the base is not the
  file the change wrote, and a linter would read its target, so it is left
  out.
- Each linter runs in the export with the same command as on the change.
- Only the base run's findings on files it was given excuse anything. A
  linter that walks a directory and reports a path the base holds as a
  symlink excuses nothing for that path.
- The warning, and the base's findings in a denial, are cut to the
  per-denial output limit. A governed run's output arrives uncapped. In a
  denial, the findings the base lacks come first, and the base's own take
  what the limit leaves.

What still denies:

- a finding the base lacks, or one more of a finding the base has;
- a finding on a file the base did not have, or had as a symlink;
- any other line the base run did not print, numbers aside: a finding on a
  path the linter was not given, or a tool failure with no position, such as
  a file it could not check;
- a linter run that timed out or did not end on its own, on either side,
  including one a signal ended, such as an out-of-memory kill: a process
  killed that way exits 128 plus the signal, after printing only part of
  its output. `bb lint:stratum-files` keeps that exit for the stratum-lint
  process it runs, so a kill there denies too;
- a failure that prints no finding at all.

Known limits:

- A changed count in a message is a different finding. An SL003 layer count
  that goes from 5 to 4 still denies, although the change improved it.
- A finding the change removed and added back in the same file is excused.
- clj-kondo prints warnings beside errors. In a file whose base has kondo
  errors, a new kondo warning denies along with them.
- The export holds only tracked files: no submodule contents, caches or
  installed dependencies. A linter that needs them in the base run fails
  there without the same findings, so nothing is excused and the change's
  findings deny as before.
- The comparison costs one export of the base tree, about 1.5 s for this
  repository's 7,800 files, plus one more run of each failing linter.
- The change's linter runs from the change's tree and the base's from the
  base's. When the two differ, a finding they word differently is not
  excused. Pinning the tool to one tree is a separate question.
- A line only the change's run prints, and that is not a finding, denies:
  for example a notice a linter prints the first time it fetches itself.
  The next round, with the tool in place, compares cleanly.
- Two lines that differ only in their numbers match. A summary such as
  `errors: 3` matches the base's `errors: 2`; the findings themselves still
  compare one by one.

## Testing Plan

- `lint/base_test`:
  - `line-key` reads path and message, leaves out position, accepts the
    `./` form, and reads another path's finding or a summary line as its
    text with numbers as N;
  - `split-by-base` excuses each base finding once;
  - the export holds the base's copy of a changed file, leaves the checkout
    unchanged, is deleted by `remove!`, and is nil for an unreadable commit;
  - `with-base-tree` exports only when the delay is read;
  - a governed run exports and removes through the executor.
- `lint/check_test`, with a stand-in linter that reports each line holding
  `bad` and ends with a summary whose number changes each run:
  - moving a finding the base has passes with a warning, and the export is
    gone afterwards;
  - one more of a finding the base has, and a new file with one, deny; the
    denial leaves out the base's finding and shows it as the base's;
  - a finding on a path the linter was not given denies;
  - a failure with no position, beside findings the base has, denies;
  - a linter killed by SIGKILL after printing only a finding the base has
    denies, with exit 137;
  - a symlink turned into an over-budget file, beside a file whose base copy
    makes the linter scan `src/`, denies;
  - through an executor, 2,000 base findings are cut to the limit in the
    warning, and in a denial that still shows the one finding the base
    lacks.
  - a governed run runs the base's linter through the executor, in the
    exported tree;
  - the existing cases, including a symlink the change turned into an
    over-budget file, still deny.
- Mutations, each failing a test: excusing a finding the base has once for
  every copy; counting a base symlink as the file; keying the base run's
  findings by every changed file; allowing any kept line that is not a
  finding; leaving out either cut; comparing lines with their numbers;
  comparing a run a signal ended.
- `tasks/stratum_lint_files_test` (`bb test:stratum-lint-files`, not run in
  CI): a fix that succeeds prints no `rewrote` line. It fails when the
  gate's entry point prints the fix step's output. A stratum-lint check
  that SIGKILL ends after printing a finding exits 137 and says the check
  could not run. A stand-in `bb` on `PATH` plays stratum-lint. That test
  fails when the wrapper maps the signal to exit 2, and when it leaves the
  line out.
- Both test namespaces build real git repos, like the other `:lint` gate
  tests beside them, so they sit with the component's git tests rather than
  under `projects/` (dewey 310 places tests over 100 ms there).

## Deployment Plan

No configuration or migration. The next `:lint` check whose linter fails on
files the base already holds compares against the base.

## Related Issues/PRs

- The policy judge counts a finding only when the change touched the code it
  quotes, and the reviewer sees the change against its base (the previous two
  PRs in this series).

## Checklist

- [x] Tests for the new namespace and the gate's new outcomes
- [x] clj-kondo and stratum lint clean on changed files
- [x] Each commit within the commit budget
- [x] The two new messages let the agent and the operator see which findings
  the base already had and why they did not block (dewey 060, UI-030)
