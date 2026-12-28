<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# test(release): pin review findings in the PR body the releaser agent writes

## Overview

No behavior change. A test now pins what was already true: a PR whose summary the releaser agent wrote still gets
the review section, including the "Blocking findings in unchanged files" list from #3410. The #3410 PR doc said the
opposite, and this corrects it.

## Motivation

The #3410 doc listed a follow-up: "add the review findings to the releaser agent's PR body". Tracing the path shows
nothing to add:

1. The releaser agent's prompt (`agent/resources/prompts/releaser.edn`) and its `ReleaseArtifact` schema
   (`agent/releaser.clj`) name `:release/pr-description` and never `:release/pr-body`.
   `metadata/invoke-releaser` uses the agent's output as the release metadata unchanged.
2. `step-create-pr` opens the PR with the metadata's `:release/pr-body`, which is nil there, so the PR starts with
   only the provenance block.
3. `pr-body-needs-update?` is true for a nil body. `step-update-pr-body` then posts `render-pr-body-fallback`: the
   agent's description verbatim (it opens with `## Summary`), then Files Changed, Test Results and a Review section
   from `format-review-decision`. That section holds the findings list.
4. `prepared-release` keeps `:workflow-data`, and `publication/publish-committed-release` runs `step-update-pr-body`
   after `step-create-pr`, so the review artifacts reach the publish step.

A scratch run of `step-generate-metadata` with a stub agent, then `step-update-pr-body`, posted a body with the
agent's summary, the review decision and the findings list. No existing test checked that: the tests that inspect
the posted body build release metadata by hand, with `:release/pr-body` set to a string or to blank.

## Changes in Detail

1. `step_update_pr_body_test/agent-written-body-records-review-findings-test`: runs `core/step-generate-metadata`
   with a releaser that returns the agent's output shape, then `pipeline/step-update-pr-body`. It asserts that the
   posted body keeps the agent's summary and lists a blocking finding on an unchanged file. New factories:
   `agent-release-output` and `releaser-returning` (Layer 0), and the scenario `agent-release-state` (Layer 1). The
   namespace docstring now names this path.
2. `step_update_pr_body_test/step-update-pr-body-skips-when-agent-body-present-test` is renamed
   `step-update-pr-body-skips-when-body-present-test`. Its description said "a real agent :release/pr-body"; the
   agent is never asked for one. It now says that the fallback metadata sets one. The assertion is unchanged.
3. The #3410 PR doc (`2026-12-25-claude-gracious-einstein-xk1nba-out-of-scope-findings.md`): "Where it appears" now
   names both PR-body paths and records the correction, and the follow-up list drops the item.

## Residual case

The agent's EDN reply is read as an open map, so an agent that adds `:release/pr-body` unprompted keeps that body,
and step-update-pr-body skips it with no review section. Neither the prompt nor any test produces that shape.

Seen while tracing, not changed: the agent's description already has a `## Files Changed` section, which the prompt
requires, and `render-pr-body-fallback` appends a second one. Agent-written PR bodies therefore list the files twice.
Fixed later; see `2026-12-28-claude-gracious-einstein-xk1nba-files-changed-once.md`.

## Stratum budget

`step_update_pr_body_test.clj` keeps its 3 layers: the factories are Layer 0, the scenario Layer 1 and the test Layer 2.
No stratum override. The first commit put these tests in `pr_body_test.clj` under
`MINIFORGE_STRATUM_BUDGET_MODE=warn`, before #3401 moved that file's `step-update-pr-body` tests here; the merge of
`main` took #3401's `pr_body_test.clj`, and the next commit ports the tests.

## Testing Plan

- `step_update_pr_body_test` and `pr_body_test`: 15 tests, 30 assertions, all passing.
- Mutation check: with `agent-release-output` changed to also return `:release/pr-body`, the new test fails 4
  assertions, the first with "the agent's PR is given the fallback render". Restored, it passes.
- The new test passes on `main`'s source as well: it pins current behavior rather than a fix.

## Deployment Plan

Merge after the four merge gates pass. Test and doc only; no runtime change.

## Related Issues/PRs

- #3410: records blocking findings on unchanged files on the PR (option (c)); its doc is corrected here.
- #2719: reviewer judges every file a task changes (option (a)).

## Checklist

- [x] Test covers the agent path and fails when the agent returns its own body
- [x] Incorrect claim in the #3410 PR doc corrected
- [x] Stratum budget: no override in the final head; the first commit's override disclosed
