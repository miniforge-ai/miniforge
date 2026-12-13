<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# feat(semantic-analyzer): the judge reports every place a rule is broken

## Overview

The policy gate's LLM judge is now told to return one violation map for
each place a rule is broken, not one example of it. Both judge prompts
(single-rule and batched) carry the same instruction, with its reason: the
author fixes everything the judge returns in one pass, so a place it leaves
out costs the change another full round.

The change is two sentences of prompt text and a test that both system
prompts carry them. Nothing else in the gate changes.

## Motivation

Finding 52, the policy-verify drip-feed, persists after #2697 (the judge
grades its findings). In dogfood run 52 (`phase-transition-graph-validator`,
base dc0fea9cf), both stratum-0 tasks ended with "Exceeded 5 redirects".
Their tests passed in every verify round from round 2 or 3 onward; the
denials were policy-verify. Several of them named code that an earlier
round's finding of the same rule had left out:

1. Validator task, round 1: `no-dead-code` named `terminal?` and `all-ns`.
   `check-retry-bounds`, a copy of `check-cycles`, was already in the
   round 1 commit (4a6896afb); round 2 named it.
2. Validator task, round 1: `exceptions-as-data` named 2 of the file's 4
   `try`/`catch` sites.
3. Validator task, round 5: `validation-boundaries` named 2 coercions. The
   same commit (735417e59) had 5 `map?` edge guards of the same kind;
   round 6 named those and ended the task.
4. Graph-builder task, round 3: `result-handling` named an edge map built
   by hand 3 times. All 3 were in the round 1 and round 2 commits, and the
   round 3 diff did not touch them.
5. Graph-builder task, round 6 (its last): `validation-boundaries` named
   `(not (map? input))`, a line present and unflagged since round 1.

The judge reads the whole changed file each round and appears to report a
sample of each rule's violations. The prompt never asked it for all of
them.

## How this PR was made

1. Traced each run 52 denial to the task commit it judged, using the task
   worktrees and bundles, and checked whether the named code existed in
   earlier rounds' commits.
2. Checked the judge pipeline for a cap on findings per rule
   (`semantic-analyzer` parsing and selection, the gate's policy-pack
   evaluation, demotion and scope). There is none, so the gap is in what
   the prompt asks for.
3. Added the instruction to both system prompts and a test for it.

## Changes in Detail

1. `components/semantic-analyzer/resources/semantic_analyzer/judge-prompt.edn`:
   `:system` and `:batched-system` each gain one paragraph after the
   output-format line: report every violation, one map per place, not one
   example, because a place left out costs the change another round.
2. `components/semantic-analyzer/test/ai/miniforge/semantic_analyzer/prompts_test.clj`:
   a new `testing` block asserts both system prompts carry the instruction.

## What this does not change

The judge still reads a whole new file each round, so it can still report
code in a later round that it passed in an earlier one (item 5 above is
partly that). Making verdicts stable across rounds, for example by
carrying a passed line forward, is a design change left to the operator.
The `policy-calibration` component keeps its own judge prompt for its
evaluation runs and is not touched.

## Testing Plan

1. `ai.miniforge.semantic-analyzer` test namespaces (changed-files, core,
   judge, parsing, prompts, selection): 21 tests, 107 assertions, 0
   failures.
2. The next dogfood run's policy-verify denials will show whether the first
   denial of each rule now lists every instance.

## Deployment Plan

Merges to main. The next run built from main uses the new prompt. No
configuration change.

## Related Issues/PRs

1. #2697: the judge grades its findings; a minor one does not block.
2. #2650: judge findings placed on the line they quote.

## Checklist

1. [x] Tests added and passing.
2. [x] No change outside the judge prompt and its test.
3. [x] PR doc added.
