<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# fix(gate): an unchanged file keeps its policy verdict for the whole run

## Overview

The policy gates now keep the LLM judge's verdicts for the length of a run. A
file that has not changed since an earlier round or phase keeps the verdict it
had, rule by rule, and only rules it has not been judged by are asked about.

## Motivation

N4 §3.1.1 requires a check to give the same output for the same input. A judge
asked the same question twice can answer differently. In a dogfood run on
2026-12-14 the first `:verify` round failed on a broken test. `:policy-verify`
passed, with nothing blocking in `workflow_runner.clj`. The retry changed one
line of that test and nothing else. The second round judged the unchanged
`workflow_runner.clj` again and this time blocked on a `"main"` literal that the
run had not written. The round was lost, and with it one of the run's five
redirects.

The review phase has the same problem: `:policy-review` judges the files
`:policy-verify` has just passed, with eight of its nine rules the same.

## Changes in Detail

1. `semantic-analyzer`: `analyze-rules-on-files` takes a `:verdicts` atom. Each
   answer is kept per rule, file path and file content.
   1. A rule with a kept verdict is not asked about again, and its findings are
      reported as before. With no other rule left for the file there is no LLM
      call.
   2. A failed call, an answer that cannot be read and a passed deadline are not
      verdicts. They are not kept, so the next round asks again. The loop keeps
      an answer only once it has accepted it, so a call cut off at the deadline
      keeps nothing, even if it answers later.
   3. Editing a file, or a rule, makes it a new question.
   4. A kept verdict is never replaced: the first answer stands. A call that
      answers, fails, throws or is cut off at the deadline after another call
      kept a verdict on the same file and rule reports the kept one, so a result
      matches what the run keeps. Its other rules keep their own answer or
      failure.
   5. A judge call whose backend throws an exception, such as a CLI that cannot
      start, is a failed call: a `:call-failed` failure for each rule it asked
      about, as for `:success false`. Before, the exception ended the whole
      batch, and the gate reported a `:semantic-error` for every rule, kept
      passes included. An Error, and an interrupt of the judge or of the thread
      waiting on it, still propagates and stops the batch.
2. `gate`: the judge the policy gates build gets the run's
   `:execution/judge-verdicts`. A judge batch that throws, such as on an
   interrupt, is remembered for that gate evaluation like a result: each rule's
   check rethrows it, and the judge is not asked again for the next rule.
3. `workflow`: a run's context starts with an empty `:execution/judge-verdicts`.
   It is not in checkpoints, so a resumed run judges its files anew, and can
   still get another answer. It is not in the run's result either:
   `context/returned-context` drops it, since it holds every file revision the
   gates judged, and `--output edn` prints the result. The runner's
   `extract-output` and the configurable runner's `run-configurable-workflow`
   both return through it.

What blocks does not change: the rules, the grades and the limit to edited forms
are as they were.

This does not settle a file that a retry does edit. The judge reads the whole
file again and may report something it missed before.

## Testing Plan

1. `analyze-rules-on-files-keeps-its-verdicts-test` covers a kept pass, a kept
   finding, an edited file, a rule not asked about before, a finding tagged with
   no rule, a judge that failed or threw, a passed deadline, a call that
   answers, fails, throws or outlasts the deadline after another call kept a
   verdict, an interrupted backend that stops the batch before the next file,
   and an Error that propagates.
2. `a-call-cut-off-at-the-deadline-keeps-no-verdict-test` has a judge call
   ignore its cancellation and answer after the deadline: nothing is kept, and
   the next round asks again.
3. `keep-verdicts-keeps-the-first-answer-test` checks that a second answer
   about the same file does not replace the first, and gets the first back; that
   a failure on a kept rule returns the kept verdict and leaves the other
   failures; and that a violation tagged with no rule stays.
4. `unchanged-file-keeps-its-verdict-test` runs the gates with a judge that
   finds something from its second call on: a second verify round still passes,
   and review blocks only on the rule verify does not have.
   `interrupted-judge-is-not-asked-again-test` interrupts the judge while it
   judges for two rules: one call is made, and both rules block.
5. `judge-verdicts-belong-to-one-run-test` checks that new and resumed runs
   start with their own empty store and that a checkpoint does not hold it.
   `run-pipeline-returns-execution-output-test` checks that the result does not
   hold it either, and `run-configurable-workflow-test` checks the same for a
   configurable run that completes, runs out of phases, or names a missing
   phase.
6. Undoing each change on its own fails at least one of these tests.
7. With the shipped standards pack and a stub judge, verify asks about 8 rules,
   a second verify round asks about none, and review asks about 1.

## Deployment Plan

Ships with the next release. No setting or migration: a run's verdict store starts empty and ends with the run.

## Related Issues/PRs

1. #3204: the policy judge's finding scope setting. Dogfood run 7 waits for both.
2. #3243 (merged): base code inside an edited form does not block.

## Checklist

1. [x] Verdicts kept per rule, file path and content; the first answer stands.
2. [x] A failed, thrown, unreadable or late call keeps nothing and reports a verdict kept meanwhile.
3. [x] The store is not in checkpoints or in the run's result.
