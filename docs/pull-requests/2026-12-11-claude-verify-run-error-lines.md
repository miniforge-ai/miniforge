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
file.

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

With no file or line to go on, the implementer did not find the error. Two
verify rounds (about 21 minutes) failed on the same form, which moved from
line 156 to line 196 between them.

## Changes in Detail

1. `components/phase-software-factory/src/ai/miniforge/phase_software_factory/verify/output_config.clj`:
   `compile-error-pattern` matches Clojure's `Syntax error ... at (f.clj:L:C).`
   and the cause printed after it on the same line; `max-compile-errors`
   caps the list at 5.
2. `components/phase-software-factory/src/ai/miniforge/phase_software_factory/verify/output.clj`:
   - `compile-errors` returns each distinct match once. A stack trace's copy
     that names the location without the cause is dropped in favor of the
     copy with it.
   - `uncounted-exit-message` appends the compile errors to the exit
     message under a `:verify/compile-errors` heading, and
     `verify-failure-message` uses it for an uncounted exit. With no
     compile error in the output, the message is unchanged.
3. `components/phase-software-factory/resources/config/phase/messages/en-US.edn`:
   new `:verify/compile-errors` heading.
4. `components/phase-software-factory/test/ai/miniforge/phase_software_factory/verify_failure_modes_test.clj`:
   a fixture in the shape poly printed in run 60 (the error line twice, a
   stack-trace copy, the roll-up line), and a test that the summary names
   the file, line and cause once. The existing
   `verify-reports-the-exit-of-an-uncounted-run-test` still pins the bare
   exit message for an uncounted exit with no compile error.

## What this does not change

1. How runs are counted: an uncounted exit is still one error, and no test
   is reported as failed.
2. Output with no clojure.test summary at all still goes through the
   unparseable-output path, which already includes a preview of the output.
3. Errors in other formats (an `Execution error` at run time, a clojure CLI
   cause printed on the next line) are not matched; the location of a
   two-line compile error is still named.

## Testing Plan

1. `clojure -M:dev:test` on `verify-failure-modes-test`,
   `verify-gate-validation-test`, `verify-test` and
   `verify-output-limit-test`: 46 tests, 179 assertions, 0 failures,
   0 errors.
2. The pattern on run 60's recorded verify output (502k characters) returns
   the one error, with its cause, in under a millisecond.
3. clj-kondo and stratum-lint on the changed files: clean.

## Deployment Plan

No configuration change. Takes effect on the next verify run.

## Related Issues/PRs

1. #2628 added the uncounted-exit message this extends.

## Checklist

1. [x] Tests added and passing.
2. [x] Message added to the catalog.
3. [x] PR doc added.
