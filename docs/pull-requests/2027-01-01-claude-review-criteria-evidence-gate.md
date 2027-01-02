<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# feat(agent): block a spec-level approval whose evidence does not hold

## Overview

The review of a spec's whole change now cites evidence for each of the
spec's acceptance criteria. The checker from #3788 reads each citation
against the file it cites. For a file the change touched, that is the
change's copy; for one it left alone, it is the repository's. An approval
whose citations do not hold is asked for once more. If the second answer fails too, the approval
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
- **Which changes.** `evidence-gate/asks-evidence?` is true when the
  task is flagged, has criteria, and the change touched a file. A spec
  found already done changes nothing, so no citation could hold. Such runs
  keep the check from #3266 that the named tests ran. The prompt and the
  gate both use this one test, so a review is never told to block on
  evidence the gate will not check.
- **The prompt.** A review that `asks-evidence?` accepts numbers the
  criteria. It asks for `:review/criteria-evidence`, with one entry per
  criterion: a live use of the new code, a `deftest`, or a changed file.
- **The gate.** `evidence-gate/findings` returns nothing unless
  `asks-evidence?` holds and the decision is an approval.
- **One retry.** An approval whose evidence fails gets one retry, in the
  slot the enumeration retry uses. That retry follows a rejection that
  lists no blockers, and this one follows an approval, so only one runs.
  It takes the enumeration retry's turn limit. The retry prompt lists each
  failed criterion and why.
- **The verdict.** The retried review is read as the first one is. A
  rejection that lists only warnings and nits is a conditional approval,
  so a retry that answers that way, with evidence that holds, stands. If
  the retry's evidence still fails, the decision becomes
  `:changes-requested`, and each finding joins the review's issues as a
  blocking one. Those issues are the repair feedback the implementer gets,
  so a blocked approval is sent back for repair rather than ending the
  review. A retry with no valid decision is dropped, and the first review
  stands.
- **Criteria met before the change.** A spec can be partly done already:
  the logging works, and only its docs need changing. The evidence for
  such a criterion is in a file the change left alone, cited by
  `:behavior` or `:code`. A `:file` citation still has to name a file the
  change added or edited, not one it left alone or deleted. The gate reads a file the change left alone from
  the run's worktree, through `file-artifacts/rehydrate-files`, which
  refuses paths that leave the worktree. `evidence-gate/left-alone-root`
  takes the worktree from `:execution/worktree-path` or `:worktree-path`,
  as the review phase does. A governed run's change is in the capsule's
  checkout, and its host worktree holds the base. So the gate reads no
  such file there, and a citation of one does not hold. The gate first
  puts each cited path, and each path the change records, in its normal
  form, with `/` between its parts on every platform. So `./a.clj` and
  `b/../a.clj` both name `a.clj`, and another path to a changed file is
  read from the change. The gate
  checks the size of each file the change left alone before reading it,
  and reads at most 4 MiB of them in all. It measures the file the path leads to, the one
  the read opens, so a path through `..` counts as the file it reaches.
  A file that would take the total past that limit is left unread, and
  so is a path that cannot be resolved. A citation of either does not
  hold.
  The checker reads those files as #3838 made it: a `:behavior`
  citation there may not name a var or method a changed file defines.
- **Gate blockers.** When a deterministic gate blocks, the change is
  rejected whatever its evidence, so neither the check nor the retry runs.
- **No backend.** With no LLM backend the reviewer falls back to its
  gates alone, and that review cites no evidence. When it `asks-evidence?`,
  an approval from the gates becomes `:changes-requested`, with one
  blocking issue per criterion. The findings also become the review's
  issues, as on the LLM path. Review convergence then has feedback to send
  back for repair, so it does not end the review as `:exhausted`. A review
  not asked for evidence keeps the gates' decision.
- **Telemetry.** The retry logs `:reviewer/criteria-evidence-retry` with
  its finding count. `:reviewer/review-complete` carries
  `:criteria-evidence-findings`.

## Changes in Detail

| File | Change |
|------|--------|
| `components/phase-software-factory/src/ai/miniforge/phase_software_factory/task_criteria.clj` | `spec-criteria?` tells the spec's criteria from a DAG task's |
| `components/phase-software-factory/src/ai/miniforge/phase_software_factory/review_task.clj` | `build-review-task` flags the reviewer's task with `:task/criteria-evidence?` |
| `components/agent/resources/prompts/reviewer.edn` | A flagged review numbers its criteria and gets an evidence section, which lets a criterion met before the change cite a file the change left alone, by `:behavior` or `:code`. New `:prompt/evidence-retry-template` |
| `components/agent/src/ai/miniforge/agent/reviewer/prompts.clj` | `cite_evidence` template flag, set by `evidence-gate/asks-evidence?`. `evidence-retry-prompt`, sharing a private builder with `enumeration-retry-prompt` |
| `components/agent/src/ai/miniforge/agent/reviewer/evidence_gate.clj` | New. `asks-evidence?` says which reviews cite evidence; `findings` turns the checker's findings into text, reading a cited file the change left alone from the worktree, up to 4 MiB of such files in all; `left-alone-root` is that worktree, and none in governed mode; `blocking-issues` makes that text review issues; `cited-evidence` reads a review's evidence list, each path in its normal form |
| `components/agent/src/ai/miniforge/agent/reviewer/source_text.clj` | `spans` takes each part of a quote at its first place after the part before, so a quote with many `...` cannot stall the gate |
| `components/agent/resources/config/agent/messages/en-US.edn` | The finding text and one reason per checker problem. A cited file missing from both the change and the repository, or left unread for the size limit, has its own reason, as do a `:file` citation of a file the change left alone or deleted and a var the change defines cited from such a file |
| `components/agent/src/ai/miniforge/agent/reviewer/combine.clj` | A split review keeps every session's evidence |
| `components/agent/src/ai/miniforge/agent/reviewer/llm_response.clj` | `approval-decisions` is public. New `supported-decision`, the decision a review's own findings support |
| `components/agent/src/ai/miniforge/agent/reviewer.clj` | Checks the evidence against `left-alone-root`, runs the retry, and blocks an approval whose evidence still fails, adding the findings to the review's issues. The retry function takes its prompt, so both retries share it. Both the first review and a retry get the warnings-only reading. The gate-only review, with no backend, is held to the gate as well |
| `components/agent/test/ai/miniforge/agent/reviewer/evidence_gate_test.clj` | New. Which reviews are asked for evidence, which the gate checks, the text of its findings, and catalog text for every checker problem. A criterion met by a file in a temporary worktree holds; a path out of the worktree is not read, and neither is a file past the size limit, whether cited directly, through a directory the worktree lacks, or by its absolute path. A governed run reads no file from its host worktree; another path to a changed file is read from the change |
| `components/agent/test/ai/miniforge/agent/reviewer/source_text_test.clj` | A quote that cannot match a text of one repeated letter is found to match nothing within 5 seconds |
| `components/agent/test/ai/miniforge/agent/reviewer_test.clj` | An evidenced approval stands. A failed one is asked for again, and blocks if it fails twice, with each finding once in the review's issues. An approval citing a file the change left alone stands when the run's worktree has it, under either worktree key, and blocks in a governed run. A retry that rejects on a blocker decides; one that rejects with only warnings and evidence that holds is a conditional approval. Split sessions keep their evidence. With no backend, a review asked for evidence requests changes with one blocker that is also a review issue, and one not asked for it is approved |
| `components/agent/test/ai/miniforge/agent/reviewer/prompts_test.clj` | The evidence section for the spec's review and not a DAG task's, and the retry prompt. The gate tests cover which reviews `asks-evidence?` accepts |
| `components/phase-software-factory/test/ai/miniforge/phase_software_factory/task_criteria_test.clj` | Only the spec-level review is asked for evidence |
| `components/agent/test/ai/miniforge/agent/usage_unavailable_marker_test.clj` | Calls the retry function with its new arguments, and drops a malformed review as the enumeration retry does |
| `docs/pull-requests/2027-01-01-claude-review-criteria-evidence-gate.md` | This doc |

## Behavior change outside the evidence gate

The enumeration retry also gets the warnings-only reading now. Before, a
retry whose only blocking issues fell outside the review's scope, leaving
warnings in scope, gave `:changes-requested` with no blocker. It now
gives a conditional approval, as the first review already did for the same
answer. This follows #3252: warnings never block.

## What this leaves out

The gate takes the checker's limits from #3788 and #3838. It cannot catch new code
whose only caller is itself called only by tests. Nor can it catch tests
that stub a call so the behavior under test never runs.

The quote search takes each part at its first place and never tries a
later one. So a stretch that starts in a `;` comment, inside an earlier
match that crossed the comment, is no longer found. In a Clojure file
that stretch is comment text, where the checker accepts no use.

The checker's limits on files the change left alone come from #3838:
it matches names, not resolved vars.

A governed run cannot show a criterion met before the change, since the
gate reads no file the change left alone there. Its review blocks a
partly done spec until the gate can read the capsule's checkout.

The tests run on Linux, where a path's parts are already split by `/`, so
no test shows the normal form on Windows.

The size limit is checked before the read. A file that grows between the
check and the read is read whole.

The reviewer cites evidence, so a reviewer can still cite a real caller
for a criterion that caller does not meet. The gate checks that each
citation is live code in the change. It cannot check that the code does
what the criterion says.

A deleted file has no content in the change, so a `:file` citation of it
is refused. A criterion that asks for a removal is cited instead by a file
the change edited, such as a former caller. A change that only deletes
files cannot show such a criterion met. The checker reads a file by its
content, not its action, so it also treats a file the change emptied, or
added empty, as deleted.

## Testing

- Commit 1: the prompt, reviewer and task-criteria tests pass, 71 tests
  with 362 assertions and 0 failures.
- Commit 2: the gate, reviewer and response-parsing tests pass, 67 tests
  with 333 assertions and 0 failures.
- Commit 3: the gate, reviewer, prompt, response-parsing and
  usage-marker tests pass, 98 tests with 511 assertions and 0 failures.
- Commit 4: the same five namespaces pass, 99 tests with 518 assertions
  and 0 failures.
- Two changes to `reviewer.clj` each fail the test meant to catch them.
  When a retried review no longer decides over the warnings-only reading,
  the warnings-only test fails. When failed evidence no longer blocks, the
  test of two approvals with no evidence fails.
- Each fix in commit 4 fails a test when undone. With `reviewer.clj` at
  commit 3, the warnings-only retry with evidence that holds requests
  changes. With `prompts.clj` at commit 3, a change that touched no file
  gets the evidence section. When `asks-evidence?` ignores changed files,
  two gate tests fail.
- Commit 5: the gate, checker, reviewer, prompt, response-parsing and
  usage-marker tests pass, 109 tests with 558 assertions and 0 failures.
- Each fix in commit 5 fails a test when undone. When the findings stay
  out of the review's issues, the two-failed-approvals test fails. When
  the gate reads cited files from the change alone, the worktree tests in
  the gate and reviewer tests fail. Without the changed-var guard, the
  checker's unchanged-file test fails.
- Commit 6: the gate, checker, reviewer, prompt and usage-marker tests
  pass, 97 tests with 494 assertions and 0 failures.
- The new tests of commit 6 fail on commit 5's code, 5 failures in 97
  tests. A `:file` citation of a file the change left alone passes.
  A keyword citation is refused, and a var defined inside a `do` is not
  guarded. The reviewer test under `:worktree-path` asks for evidence
  again and then requests changes.
- Commit 7: the same five test namespaces pass, 97 tests with 494
  assertions and 0 failures.
- The checker tests of commit 7 fail on commit 6's code, 2 failures in 8
  tests. A var defined only in `clojure.core/comment` is guarded, and a
  var defined in a splicing reader conditional inside a `do` is not.
- Commit 8: the same five test namespaces pass, 97 tests with 495
  assertions and 0 failures.
- With commit 7's `:file` check put back, the checker tests fail, 1
  failure in 8 tests. A `:file` citation of a file the change deleted
  passes.
- Commit 9: the checker, source-forms, gate, reviewer, prompt and
  usage-marker tests pass, 100 tests with 534 assertions and 0 failures.
- Each part of commit 9's fix fails the checker tests when undone, 1
  failure in 8 tests each. Without `defined-methods`, a use of an
  `extend-type` method is not guarded. Without reading a definition's
  initializer, a `defn` inside a `def` is not guarded. With any head that
  starts with def counted inside a definition, a var only passed to
  `(default-of ...)` is guarded.
- Commit 10: the same six namespaces pass, 101 tests with 536
  assertions and 0 failures. With the no-backend fix undone, the new
  reviewer test fails: a flagged review with no backend is approved with
  no blocker.
- Commit 11: the same six namespaces pass, 101 tests with 536
  assertions and 0 failures. With the `:issues` option removed from the
  no-backend branch, the reviewer test fails. The flagged review requests
  changes with one blocker but has no review issue.
- Commit 12: the same six namespaces pass, 101 tests with 537
  assertions and 0 failures. With the read limit removed, the gate test
  errors: the file past the limit is read, the citation holds, and no
  finding comes back.
- Commit 13: the gate, checker, prompt and reviewer tests pass, 85
  tests with 433 assertions and 0 failures. With the limit measured on
  the path as cited, the gate test fails once. There, a file past the
  limit is read when cited through a directory the worktree lacks. With
  the file built by `io/file`, the gate test errors on the absolute
  path, which `io/file` refuses. With the read limit removed, the gate
  test fails twice, on the direct path and on the detour.
- Commit 14 follows the merge of main that brought in #3838. The gate,
  reviewer, checker, prompt and usage-marker tests pass, 99 tests with
  535 assertions and 0 failures.
- Each part of commit 14's fix fails a test when undone. With a governed
  run read like any other, the gate and reviewer tests fail 3 times.
  Without the normal form, the gate tests fail twice.
- Commit 15 puts the paths the change records in the same normal form as
  the citations. The gate, reviewer, checker, prompt and usage-marker
  tests pass, 99 tests with 537 assertions and 0 failures. With the
  change's paths left as recorded, the gate test fails twice. The two
  failures are a changed source file and a changed document, each
  recorded with a leading `./`.
- Commit 16 bounds the search for a quoted line. The six namespaces
  above, with the source-text tests, pass: 102 tests with 552
  assertions and 0 failures. With the old search, the new source-text
  test fails: its search of 200 letters is still running at 5 seconds.
  On 80,000 random texts and quotes, the old and new searches return the
  same stretches.
- clj-kondo, cljfmt and stratum-lint report nothing on the changed files.
