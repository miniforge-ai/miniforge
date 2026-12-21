<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# fix(verify): a run that failed outside any test names its compile errors

## Overview

When the test command exits non-zero and no test in its output failed,
verify's summary now lists the compile errors the output names, each with
its file, line and cause. Before, the summary said only that the run failed
outside any test, "for example, a brick that did not compile", and gave no
file. Because the listed errors are test output, `leave-verify` never reads
them as a rate limit or a timeout.

## Motivation

In Linux dogfood run 60, the implementer wrote
`(is (not (thrown? Exception ...)))` in a new test file. `thrown?` only
works directly under `is`, so the namespace does not compile. `poly test`
reported it on one line:

```text
Couldn't run test statement for the miniforge project: ... Cause:
java.lang.reflect.InvocationTargetException; Syntax error compiling at
(ai/miniforge/evidence_bundle/behavioral_evidence_test.clj:196:14).;
java.lang.RuntimeException: Unable to resolve symbol: thrown? in this context
```

Poly counts the failure only in its roll-up line
(`Test results: 0 passes, 0 failures, 1 errors.`), which the per-namespace
summary pattern skips on purpose, so verify read the run as an uncounted
exit. The `:tests-pass` denial the implementer received was:

```clojure
{:type :verify-error
 :message "The test command exited with code 1, but no test in its output failed, so the run failed outside any test (for example, a brick that did not compile)"
 :failures []}
```

With no file or line to go on, the implementer did not find the error. Three
verify rounds (about 32 minutes) failed on the same form, which moved from
line 156 to line 196 and then to line 189.

## Changes in Detail

1. `components/phase-software-factory/src/ai/miniforge/phase_software_factory/verify/output_config.clj`:
   `compile-error-pattern` matches Clojure's `Syntax error ... at (f.clj:L:C).`
   (the location is required) as one group, and as a second the cause
   printed after it on the same line, up to a color code or the line's end.
   The text before the location (200 characters) and the location (1,000)
   are bounded, so a long line that repeats `Syntax error` with no location
   costs linear work. `form-trailer-pattern` matches the `{:form (do ...)}`
   map poly ends the line with: the statement it ran, not part of the
   cause. That map is the data of the exception poly throws for a statement
   it could not run, whose message `poly-form-error-marker` holds
   (`Error while evaluating form`). `max-compile-errors` caps the list at 5.
2. `components/phase-software-factory/src/ai/miniforge/phase_software_factory/verify/compile_error.clj`
   (new): `listed` returns each distinct error once, rendered as the error
   and its cause. It is a namespace of its own because reading a line takes
   two helper layers below it, which in `output.clj` would push the parsers
   to a fourth layer.
   - Poly's trailing form is removed only on a line holding poly's
     exception message. On any other line a `{:form ...}` ending is the
     cause's own and is kept, as is a `:form` map inside the cause.
   - The check is the exception message, not the
     `Couldn't run test statement` prefix: poly prints each such exception
     twice, once after that prefix and once as the first line of its stack
     trace, with the same trailer. In the Linux dogfood checkpoints every
     recorded copy holds the message. Keyed on the prefix, the stack-trace
     copy would keep its trailer and list the error a second time.
   - A copy without a cause, as the compiler's own stack trace prints it,
     is dropped when a copy of the same error has one.
3. `components/phase-software-factory/src/ai/miniforge/phase_software_factory/verify/output.clj`:
   - `parse-clojure` and `parse-no-tests` pass the errors
     `compile-error/listed` returns to `uncounted-exit-result`, which
     records them as `:compile-errors`.
   - `uncounted-exit-message` appends them to the exit message under a
     `:verify/compile-errors` heading, cut at the existing 2,000-character
     preview limit. With no compile error in the output, the message is
     unchanged.
4. `components/phase-software-factory/src/ai/miniforge/phase_software_factory/verify.clj`:
   - `enter-verify` sets the `:compile-errors?` metric when the summary
     lists compile errors, unless the run timed out (a timed-out run's
     summary is the timeout message).
   - `leave-verify` treats `:compile-errors?` like the parse-error and
     output-capture flags: the message holds test output, so it is not
     matched against the rate-limit pattern or the timeout text. Without
     this, an error at line 429, in a file named for rate limits, or with a
     cause that says "timed out" would end the workflow instead of sending
     it back to implement.
5. `components/phase-software-factory/resources/config/phase/messages/en-US.edn`:
   new `:verify/compile-errors` heading.
6. `components/phase-software-factory/test/ai/miniforge/phase_software_factory/verify_failure_modes_test.clj`:
   - a `poly-compile-error` fixture in the shape poly prints (the
     statement, then its exception), and a run with the error line twice,
     a stack-trace copy and the roll-up line; the summary names the file,
     line and cause once.
   - text with no compiler location lists nothing; a cause holding braces
     and semicolons is kept whole; a cause holding its own `{:form ...}`
     map, inside it or at its end, is kept whole on a plain compiler line,
     on poly's line, and on the first line of poly's stack trace with a
     trailer longer than the preview limit; a 72,000-character
     line repeating `Syntax error here` lists nothing; two causes at one
     location, one a prefix of the other, are both listed; a long cause is
     cut at the preview limit.
   - an error at line 429 and a cause that says "timed out" redirect to
     implement; a timed-out run with a compile error in its output is still
     a timeout.
   - the existing `verify-reports-the-exit-of-an-uncounted-run-test` still
     pins the bare exit message for an uncounted exit with no compile error.

## What this does not change

1. How runs are counted: an uncounted exit is still one error, and no test
   is reported as failed.
2. Output with no clojure.test summary at all still goes through the
   unparseable-output path, which already includes a preview of the output.
3. Errors in other formats (an `Execution error` at run time, a clojure CLI
   cause printed on the next line) are not matched; the location of a
   two-line compile error is still named.
4. A run that timed out still ends with the `:verify/timeout` verdict.
5. When a failed run records no execution error, the DAG task executor's
   `extract-sub-workflow-error` can take verify's message as the task's
   error, and `dag_resilience/rate-limit-error?` scans that message again
   without verify's judgement. That path predates this change and applies
   to the counted-failure summary too. Both shipped workflows send a
   failed verify back to implement. #2806 fixes it in the workflow
   component.

## Testing Plan

1. `clojure -M:dev:test` on `verify-failure-modes-test`,
   `verify-gate-validation-test`, `verify-test` and
   `verify-output-limit-test`: 48 tests, 195 assertions, 0 failures,
   0 errors. Against the source without this change, 12 assertions fail:
   three listing cases, the six `:form` cases (three for each cause), the
   two redirect verdicts, and the names test, whose rendering changed. The
   no-location, long-line and timed-out cases pass both ways. Against the
   previous head of this PR, which removed the trailer on every line, the
   plain compiler line whose cause ends in `{:form (do (demo/call))}` fails.
2. The pattern on run 60's recorded verify output (502k characters) finds
   the error three times, two with its cause and one without, in about 5 ms
   under babashka; `compile-error/listed` keeps the one with its cause. On a line
   repeating `Syntax error here` with no location, the earlier unbounded
   pattern took about 170 ms at 18k characters and 3 s at 72k; the bounded
   one takes under 25 ms at 72k.
3. clj-kondo and stratum-lint on the changed files: clean.

## Deployment Plan

No configuration change. Takes effect on the next verify run.

## Related Issues/PRs

1. #2628 added the uncounted-exit message this extends.
2. #2806 carries verify's rate-limit judgement to the DAG, which reads a
   failed task's message again.

## Checklist

1. [x] Tests added and passing.
2. [x] Message added to the catalog.
3. [x] PR doc added.
