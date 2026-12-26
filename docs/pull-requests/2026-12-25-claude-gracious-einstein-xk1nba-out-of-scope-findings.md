<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# feat(release): record blocking findings on unchanged files on the PR

## Overview

A PR now lists the reviewer's blocking findings on files the task did not change, under their own heading in the
review section. Before this, those findings stopped at the review artifact: nothing downstream read
`:review/out-of-scope-observations`.

## Motivation

This is option (c) of the dogfood run 32 report. #2719 took option (a): the reviewer judges every file a task
changes, so a blocking finding on a task's own write now blocks. What stays out of scope is a finding on a file the
task did not change. The verdict still ignores those, as #1037 intends. But a blocking one can still matter to whoever
merges, for example a caller in an untouched file that the change breaks. Until now no PR, doc or attention item
showed it.

## Changes in Detail

1. `phase-software-factory/release_state.clj`: new `blocking-observations` keeps the `:blocking` entries of the review's
   `:review/out-of-scope-observations`. `build-workflow-state` puts them on the `:review` artifact it hands the release
   executor, next to the known issues it already carries. A review with blocking observations and no known issues
   now produces that artifact too. Warning and nit observations are not carried.
2. `release-executor/metadata.clj`: `format-known-issues` becomes `format-review-findings`, which takes the review
   artifact and renders each finding list in `review-finding-lists` order: known issues, then blocking findings on
   unchanged files. `known-issue-text` is renamed `finding-text`, since it now renders both. `format-review-summary`
   also renders a review that holds only out-of-scope findings.
3. `release-executor/core.clj`: `format-review-decision` calls `format-review-findings`. It feeds both the committed
   `docs/pull-requests/` file and the fallback PR body.
4. Message catalog: new `:pr/out-of-scope-findings-header`. `:pr/known-issue-item` is renamed
   `:pr/review-finding-item`, since it formats items in both lists.
5. Test fixtures: `release-executor/review_fixtures.clj` holds `blocking-finding`, shared by `metadata_test` and
   `pr_body_test`.

Two commits, to stay under the commit budget: the renderer (items 2–5), then the release phase (item 1) with this
doc.

### What the new section lets the reader do

The heading "Blocking findings in unchanged files" lists each finding as `file:line` plus its description. It says
the findings did not block the PR and asks for each to be checked before merging. A reader sees defects the reviewer
found outside the change without opening the review artifact.

### Where it appears

- The committed PR doc, whenever the release opens a PR or reuses an unmerged one: `step-generate-pr-doc` renders
  `format-review-decision`.
- The PR body, on both release paths. The fallback metadata's body renders `format-review-summary`. The releaser
  agent's prompt and schema do not ask for `:release/pr-body`, so its output normally has none and `step-update-pr-body`
  posts `render-pr-body-fallback`: the agent's description, then a review section from `format-review-decision`.

Correction (2026-12-26): this section first said a body written by the releaser agent has no review section. That
was wrong; the follow-up PR `2026-12-26-claude-gracious-einstein-xk1nba-agent-body-findings.md` traces the path and
pins it with a test.

### Behavior change

A PR whose review reported blocking findings on unchanged files now shows them. A PR without such findings renders
exactly as before. Release readiness and the review verdict are unchanged.

## Stratum budget

`release-executor/core.clj` (6 layers), `metadata.clj` (6) and `pr_body_test.clj` (4) exceed the layer budget (SL003)
on `main` with the same counts. The commit adds no layer: `format-review-findings` stays at stratum 2 because its new
list table is a Layer 0 value. The renderer commit ran with `MINIFORGE_STRATUM_BUDGET_MODE=warn`; the release-phase
commit needed no override.

## Testing Plan

- `release_test/release-carries-blocking-out-of-scope-observations-test`: a review with only out-of-scope findings
  carries its blocking one to the release `:review` artifact and drops a warning. Non-blocking observations alone add
  no artifact.
- `metadata_test`: `format-review-findings` renders the out-of-scope list after the known issues, on its own, and as
  nil for a review with no findings. Fallback metadata renders a review section holding only out-of-scope findings.
  The three existing `format-known-issues` tests move to the new signature.
- `pr_body_test/step-update-pr-body-records-out-of-scope-findings-test`: the fallback PR body lists both lists.
- With the source change reverted, the release and PR-body tests fail (5 failures). `metadata_test` does not compile,
  because `format-review-findings` does not exist on `main`.
- Branch: `metadata_test`, `metadata_comprehensive_test`, `pr_body_test` and `release_test` pass (134 tests, 290
  assertions). Across all release-executor tests plus the phase-software-factory release and review tests: 509 tests,
  18 failures. The 18 are in `git_env_test`, `release_file_scan_test`, `release_committed_work_test` and
  `release_checking_commits_test`, and they fail the same way on `main` in this container. Its git is 2.43.0, which
  rejects `--no-lazy-fetch`.

## Deployment Plan

Merge after the four merge gates pass. The next dogfood run whose review reports a blocking finding on an unchanged
file should show it in that PR's doc.

## Related Issues/PRs

- #2719: reviewer judges every file a task changes (option (a)).
- #1037, #1039: the scope-bound verdict, unchanged here.
- Follow-up candidate: a reviewer reply of `:approved` that lists a `:blocking` issue still approves. Fixed later;
  see `2026-12-26-claude-gracious-einstein-xk1nba-approval-blocker.md`.

## Checklist

- [x] Regression tests fail on the previous code
- [x] Catalog text added for the new heading; no other locale catalog exists for release-executor
- [x] Stratum budget exception disclosed
- [ ] Four merge gates on the current head
