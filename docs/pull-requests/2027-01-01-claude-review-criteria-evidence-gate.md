<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# feat(agent): block a spec-level approval whose evidence does not hold

## Overview

The review of a spec's whole change now cites evidence for each of the
spec's acceptance criteria. The checker from #3788 reads each citation
against the files the change touched. An approval whose citations do not
hold is asked for once more. If the second answer fails too, the approval
becomes a request for changes, with one blocking issue per criterion.

## Motivation

In several dogfood runs, the run-level review called spec criteria met
that were not. Sometimes only tests called the new code, so the system
never ran it. The reviewer prompt already asked for a non-test caller, but
nothing checked the answer. #3788 added the checker; this PR asks for the
citations and acts on the checker's findings.

## How it works

- **Which reviews.** The review phase flags its reviewer task with
  `:task/criteria-evidence?` when the criteria are the spec's. A DAG
  task's review input always carries `:task/acceptance-criteria`, the
  task's own criteria, so a DAG task is asked for no evidence.
- **The prompt.** A flagged review numbers the criteria. It asks for
  `:review/criteria-evidence`, with one entry per criterion: a live use of
  the new code, a `deftest`, or a changed file.
- **The gate.** `evidence-gate/findings` returns nothing when the task
  asks for no evidence or has no criteria. It also returns nothing when the
  decision is not an approval, or when the change touched no file. A spec
  found already done changes nothing, so no citation could hold. Such runs
  keep the check from #3266 that the named tests ran.
- **One retry.** An approval whose evidence fails gets one retry, in the
  slot the enumeration retry uses. That retry follows a rejection that
  lists no blockers, and this one follows an approval, so only one runs.
  It takes the enumeration retry's turn limit. The retry prompt lists each
  failed criterion and why.
- **The verdict.** The retried review stands on its own decision. If its
  evidence still fails, the decision becomes `:changes-requested`, and each
  finding joins the blocking issues. A warnings-only rejection counts as a
  conditional approval, so its evidence is checked too.
- **Gate blockers.** When a deterministic gate blocks, the change is
  rejected whatever its evidence, so neither the check nor the retry runs.
- **Telemetry.** The retry logs `:reviewer/criteria-evidence-retry` with
  its finding count. `:reviewer/review-complete` carries
  `:criteria-evidence-findings`.

## Changes in Detail

| File | Change |
|------|--------|
| `components/phase-software-factory/src/ai/miniforge/phase_software_factory/task_criteria.clj` | `spec-criteria?` tells the spec's criteria from a DAG task's |
| `components/phase-software-factory/src/ai/miniforge/phase_software_factory/review_task.clj` | `build-review-task` flags the reviewer's task with `:task/criteria-evidence?` |
| `components/agent/resources/prompts/reviewer.edn` | A flagged review numbers its criteria and gets an evidence section. New `:prompt/evidence-retry-template` |
| `components/agent/src/ai/miniforge/agent/reviewer/prompts.clj` | `cite_evidence` template flag. `evidence-retry-prompt`, sharing a private builder with `enumeration-retry-prompt` |
| `components/agent/src/ai/miniforge/agent/reviewer/evidence_gate.clj` | New. `findings` turns the checker's findings into blocking issues; `cited-evidence` reads a review's evidence list |
| `components/agent/resources/config/agent/messages/en-US.edn` | The finding text and one reason per checker problem |
| `components/agent/src/ai/miniforge/agent/reviewer/combine.clj` | A split review keeps every session's evidence |
| `components/agent/src/ai/miniforge/agent/reviewer/llm_response.clj` | `approval-decisions` is public. New `supported-decision`, the decision a review's own findings support |
| `components/agent/src/ai/miniforge/agent/reviewer.clj` | Checks the evidence, runs the retry, and blocks an approval whose evidence still fails. The retry function takes its prompt, so both retries share it |
| `components/agent/test/ai/miniforge/agent/reviewer/evidence_gate_test.clj` | New. Which reviews the gate checks, the text of its findings, and catalog text for every checker problem |
| `components/agent/test/ai/miniforge/agent/reviewer_test.clj` | An evidenced approval stands. A failed one is asked for again, and blocks if it fails twice. A retry overrides the warnings-only reading. Split sessions keep their evidence |
| `components/agent/test/ai/miniforge/agent/reviewer/prompts_test.clj` | The evidence section and the retry prompt |
| `components/phase-software-factory/test/ai/miniforge/phase_software_factory/task_criteria_test.clj` | Only the spec-level review is asked for evidence |
| `components/agent/test/ai/miniforge/agent/usage_unavailable_marker_test.clj` | Calls the retry function with its new arguments |
| `docs/pull-requests/2027-01-01-claude-review-criteria-evidence-gate.md` | This doc |

## What this leaves out

The gate takes the checker's limits from #3788. It cannot catch new code
whose only caller is itself called only by tests. Nor can it catch tests
that stub a call so the behavior under test never runs.

The reviewer cites evidence, so a reviewer can still cite a real caller
for a criterion that caller does not meet. The gate checks that each
citation is live code in the change. It cannot check that the code does
what the criterion says.

## Testing

- Commit 1: the prompt, reviewer and task-criteria tests pass, 71 tests
  with 362 assertions and 0 failures.
- Commit 2: the gate, reviewer and response-parsing tests pass, 67 tests
  with 333 assertions and 0 failures.
- Commit 3: the gate, reviewer, prompt, response-parsing and
  usage-marker tests pass, 98 tests with 511 assertions and 0 failures.
- Two changes to `reviewer.clj` each fail the test meant to catch them.
  When a retried review no longer decides over the warnings-only reading,
  the warnings-only test fails. When failed evidence no longer blocks, the
  test of two approvals with no evidence fails.
- clj-kondo, cljfmt and stratum-lint report nothing on the changed files.
