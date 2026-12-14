<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# fix(cli): pr review and scan refuse rules that are missing or come from the PR

## Overview

With no `--pack`, `pr review` and `scan` compile their rules from a standards directory, by default
`standards/miniforge`. The command refused a named `--standards` path that is not a directory, but a
missing default stayed silent. A missing, empty or rule-less directory gave a run with no rule and no
finding, reported as a pass. Two common ways in:

1. A checkout where the `standards/miniforge` submodule is not populated. CI clones and new worktrees
   start that way.
2. In the URL flow, `pr review` reads the standards from the PR's own checkout, so a PR that deletes or
   empties the directory is reviewed against nothing.

This PR makes both commands refuse, print the refusal, and scan or post nothing.

A PR could also keep some rules and loosen or remove others in its own checkout. `pr review` now
refuses when its rule source lies in the repo under review and the PR changes it. This PR does not
take the rules from the base ref instead: that changes how the URL flow checks out the PR, and is
tracked in #2924.

The same review found that `scan --semantic` passed rules its judge never completed. PR #2954 fixes
that, split out to keep this PR under the line budget.

## Motivation

An automated security review flagged this after #2025 merged. The gap predates #2025.

## Layer

Application: the `cli` base only. Base branch: `main`.

## Changes in Detail

1. `scan/options.clj`: `standards-dir-refusal` takes the directory a scan with no pack compiles, the
   default included. It returns `standards-refusal`'s anomaly when the path is not a directory, and a
   new `:anomalies.scan/standards-empty` anomaly when the directory compiles to no rule and refuses no
   file, as an empty directory or one with no `.mdc` file does. A directory whose files all fail to
   compile, or that fails as a whole, is left to the scan, which already refuses it and names each
   failure.
2. `pr_review.clj`: `run-pr-review!` calls `standards-dir-refusal` when no `:pack` is given
   (`no-pack-standards-refusal`), after the cheaper checks. A refusal is printed and returned, and
   nothing is scanned or posted. A named pack needs no standards directory.
3. `pr_review_monitor.clj`: `pr review-monitor` makes the same check before it lists any PR, and exits
   1 on a refusal. Its pass prints each review's refusal and moves on to the next PR, so without this a
   pass in which every review was refused exited 0.
4. `scan.clj`: `mf scan` had the same silent default. `run-scan` now applies the same check when its
   options hold no pack (no `--pack` and no repo-config packs), through a small `standards-refusal`
   helper. With a pack it keeps checking only a named `--standards` path. `scan-cmd` does not print the
   new refusal a second time.
5. `pr_review/rule_source.clj` (new): `pr-rules-refusal` takes the review's rule source, the pack
   when one is named, else the standards path. When that path lies in the repo under review, as written
   or with links resolved, it lists the files the PR's own commits change
   (`git diff --name-only <base>...HEAD`). If one of them is the rule path, lies under it, or is a
   directory above it, the review is refused with a message naming the path and the changed file. When
   git cannot list the changes, the review cannot tell, and is refused too. A rule source outside the
   repo is not checked, and no git runs. `run-pr-review!` makes this check last.
6. Messages: `:scan/standards-empty`, `:pr/review-rules-in-pr` and `:pr/review-changes-unknown`.

## Behavior Changes

1. `pr review`, `pr review-monitor` and `scan`, run with no pack where the standards are missing or
   define no rule, now exit 1 with a message naming the path. The monitor does so before it lists any
   PR. Before, they reported no findings. For `scan` the refusal stops the whole run, linters and the
   semantic pass included. Pass `--standards <dir>` or `--pack <pack>`, or populate the submodule.
2. `pr review` refuses a PR that changes its own rule source: in the URL flow, any change under
   `standards/miniforge` (a submodule re-pin included) or to a pack file named by a relative path. To
   review such a PR, name rules outside its checkout with `--standards` or `--pack`.
3. The review compiles the standards twice: once for this check and once in the scan. The scan's
   compile is where per-file refusals are reported, so the check does not replace it.

## Known Limits

1. The URL flow still reads its rules from the PR's checkout; it refuses rather than reviewing a PR
   that changes them. Reviewing such a PR against the base's rules is #2924.
2. The PR's changes are listed against the local base ref, such as `origin/main`. When that ref is
   stale, changes the base made since can be listed as the PR's, and the review is refused. Fetching
   the base fixes it.
3. `pr review <url>` checks the default only after `gh pr checkout`, so a refused review has still
   switched the checkout to the PR branch. The pre-checkout check covers only a named path and a pack,
   as before.
4. The default path resolves against the working directory, not `--repo`, as before.
5. The compliance-scanner workflow's scan phase (`workflow-compliance-scanner`) defaults to
   `.standards`, and `compliance-scanner/scan` treats a missing standards directory as a scan with no
   rule. That phase has the same silent default and is not changed here: it is a different component.
6. Copilot found three ways past the rule-source check: a bundled pack is read from the classpath,
   which in development mode lies in the repo, but the check took the pack's name as its path; a rule
   file under the standards directory can link to a file elsewhere in the repo; and the changed-path
   list dropped the old path of a rename, quoted unusual file names, and hid a submodule re-pin marked
   `ignore = all`. The PR stacked on this one fixes all three, to keep this PR under the line budget.

## Testing Plan

`default_standards_test.clj` points the default at a temp directory it owns, so the checkout's own
standards are never read:

1. `a-review-with-no-pack-refuses-a-default-that-defines-no-rule-test`: a missing default, an empty
   default directory, and one holding files but no `.mdc`. Each returns the refusal, prints the path,
   and scans and posts nothing.
2. `a-review-runs-with-rules-or-a-named-pack-test`: a default with one rule is scanned, and a named
   pack is scanned with no standards directory at all.
3. `standards-whose-files-fail-to-compile-are-left-to-the-scan-test`: a directory whose one file fails
   to compile, and one that fails as a whole, are not refused as empty.
4. `a-scan-with-no-pack-refuses-a-default-that-defines-no-rule-test`: the same three defaults exit 1
   with the refusal printed once and no scan. With a named pack a missing default is not refused, and a
   default with one rule is scanned.
5. `a-review-monitor-with-no-pack-exits-1-on-a-default-that-defines-no-rule-test`: the same three
   defaults make `pr review-monitor` exit 1 with the path printed, and no PR is listed. A default with
   one rule, or a named pack with no default, lists the PRs.

`rule_source_test.clj` builds a real repository (`rule_source_fixtures.clj`): a base commit holding
the rules, and a PR commit. Git runs with no `GIT_*` variable inherited, and every link points inside
the repository.

1. `a-changed-path-touches-the-rule-path-test`: a changed path equal to the rule path, under it, or a
   directory above it touches it; a sibling with a shared prefix does not.
2. `a-review-of-a-pr-that-changes-its-rules-is-refused-test`: the PR changes a file under the
   standards directory, the named pack, the target of a linked standards directory, or the link itself.
   Each is refused with the path and file named, and nothing is scanned.
3. `a-review-of-a-pr-that-leaves-its-rules-runs-test`: a PR that changes other files, or only the
   standards a named pack replaces, is scanned. A change the base made after the PR branched is not the
   PR's. Rules outside the repo are not checked, and no git runs.
4. `a-review-that-cannot-list-the-pr-changes-is-refused-test`: an unknown base ref.

`pr_review_test.clj` named no standards in several tests and so depended on the checkout's submodule.
A `:once` fixture now points the default at a temp directory holding one rule. Three of its tests used
the system temp directory as the repo. That directory holds the fixture's standards, so the new check
ran git there and refused; they now use an empty temp directory of their own (`empty-repo`).

### Results

`pr-review-test`, `default-standards-test`, `rule-source-test`, `scan-test`, `command-exit-code-test` and
`messages-test`: 51 tests, 390 assertions, 0 failures, 0 errors.

After the `pr review-monitor` fix, the full `cli` test suite (106 namespaces): 706 tests, 2757
assertions, 0 failures, 0 errors.

### Mutants

Each mutant was applied in memory and `default-standards-test`, `pr-review-test`, `scan-test` and
`rule-source-test` were run (baseline: 40 tests, 365 assertions, all passing). Each was killed:

1. S1, the not-a-directory check dropped from `standards-dir-refusal`: 10 failures.
2. S2, the no-rule check never firing: 12 failures.
3. S3, the rule count ignored: 24 failures.
4. S4, refused files ignored: 1 failure.
5. S5, a directory that fails as a whole counted as empty: 4 failures.
6. R1, the review checking the default even with a named pack: 2 failures.
7. R2, the review skipping the default check: 9 failures.
8. C1, a scan with no pack checking only a named path: 9 failures.
9. C2, a scan with a pack checking the default: 9 failures.
10. C3, `scan-cmd` printing the empty refusal a second time: 2 failures.
11. P1, a change under the rule path not touching it: 5 failures.
12. P2, a changed directory above the rule path not touching it: 1 failure.
13. P3, the rule path as written not compared: 2 failures.
14. P4, the rule path with links resolved not compared: 2 failures.
15. P5, a two-dot diff listing the base's later changes as the PR's: 1 failure.
16. P6, a git failure counted as no change: 2 failures.
17. P7, rules outside the repo checked too: 9 failures, 7 errors.
18. P8, the review skipping the rule-source check: 10 failures.
19. P9, the review checking the standards path even with a pack: 3 failures.
20. T1, `pr review-monitor` skipping the no-pack standards check, run against `default-standards-test`
    (baseline: 5 tests, 35 assertions): 9 failures.

## Deployment Plan

None. Operators who ran `scan` or `pr review` with no standards and no pack now get exit 1 and should
pass `--standards` or `--pack`.

## Related Issues/PRs

1. #2924: read the URL flow's rules from a source the PR cannot change.
2. #2954: `scan --semantic` refuses rules its judge did not complete.
3. #2025: the PR after which the security review ran.

## Checklist

- [x] With no pack, a missing or rule-less standards directory refuses the review and the scan
- [x] A named pack still runs with no standards directory
- [x] Messages go through the catalog
- [x] One mutant per check, each killed
- [x] A PR that changes its own rule source is refused
- [x] Follow-up issue for a trusted rule source opened
