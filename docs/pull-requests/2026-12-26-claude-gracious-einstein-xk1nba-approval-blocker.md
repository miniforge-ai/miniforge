<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# fix(reviewer): an approval that lists a blocking issue requests changes

## Overview

A reviewer reply of `:approved` or `:conditionally-approved` that lists an in-scope `:blocking` issue now becomes
`:changes-requested`, so the review phase sends the blocker back to the implementer instead of passing the change.
Findings on files outside the review's scope stay advisory, as before.

## Motivation

The reviewer prompt defines `:blocking` as "Must be fixed before approval", and the reviewer already turns a
rejection whose issues are all warnings into a conditional approval (#3252). The inverse case was not handled:

1. `reviewer.clj` took the LLM's decision as `supported-decision` unless the rejection was warnings-only.
   `gates/merge-gate-overrides` only downgrades an LLM approval when a gate fails. An `:approved` reply with an
   in-scope `:blocking` issue therefore produced a final `:approved` review whose `:review/blocking-issues` listed the
   blocker.
2. The review phase reads the decision, not the issues: `review_convergence/compute-review-decision` treats a review
   as blocked only when `:review/decision` is `:rejected` or `:changes-requested`. The approved review completed the
   phase.

On `main`, the new end-to-end tests below get `:approved` and `:conditionally-approved` back for such replies. #2719
made the reviewer judge every file a task writes; without this fix, a blocking finding there still passes when the
reviewer approves beside it.

## Changes in Detail

1. `reviewer/llm_response.clj`: new `blocking-approval?`. It is true when the decision is `:approved` or
   `:conditionally-approved` and the review's in-scope issues hold a `:blocking` one.
2. `reviewer.clj`: `supported-decision` is `:changes-requested` when `blocking-approval?` holds. It is checked on the
   final in-scope issues, so it covers an enumeration retry that comes back approving with a blocker too. Gate
   overrides apply after it as before: a gate rejection still wins.
3. `prompts/reviewer.edn` Decision Rules: one sentence saying such an approval is treated as `:changes-requested`,
   next to the existing warnings-only sentence.

## Behavior notes

- A blocker the reviewer files without a `:file` is kept in scope (`scope/in-scope-issue?`), so an approval beside it
  also requests changes.
- A reviewer that grades a pre-existing problem `:blocking` in `:review/issues` and approves will now trigger a
  repair. The prompt already sends pre-existing findings to `:review/out-of-scope-observations`, and the phase's
  stagnation and no-progress limits still bound the repair loop.

## Testing Plan

- `reviewer_test/test-reviewer-approval-listing-a-blocker-requests-changes`: for both approving decisions, a reply
  with one `:blocking` issue gives `:changes-requested`, keeps the blocker string and makes one LLM call.
- `reviewer_test/test-reviewer-approval-of-a-dag-write-with-a-blocker-requests-changes`: a DAG review (as
  `build-review-task` builds it) that approves with a blocker in a file the task wrote outside its plan gives
  `:changes-requested`; the same blocker in a file the task left alone leaves the approval standing.
- `llm_response_test/test-only-an-approval-listing-a-blocker-is-overridden` covers the predicate, and
  `prompts_test` pins the new prompt sentence.
- On `main`'s source, the two end-to-end tests fail 3 assertions (`:approved` and `:conditionally-approved` where
  `:changes-requested` is expected). With the fix, the reviewer, response, prompts, scope, gates, decision and issues
  test namespaces pass: 97 tests, 464 assertions.

## Deployment Plan

Merge after the four merge gates pass. A reviewer run that approves while listing a blocker now redirects to repair.

## Related Issues/PRs

- #2719: reviewer judges every file a task changes (option (a)); its doc's follow-up note now points here.
- #3410: records blocking findings on unchanged files on the PR (option (c)); its doc's follow-up note now points here.
- #3252: a rejection with warnings only is a conditional approval, the inverse rule.

## Checklist

- [x] Regression tests fail on `main` and pass with the fix
- [x] Prompt text matches the code's rule, pinned by a test
- [x] No stratum override; `llm_response.clj` stays within its layer budget
