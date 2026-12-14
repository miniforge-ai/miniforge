<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# fix(verify): a failed run with no test summary leads with its exit code

## Summary

- When the test command exits non-zero and prints no test summary that
  verify reads, verify's message now starts "The test command exited with
  code N and printed no test summary that verify can read", followed by the
  output preview as before. It used to start "Test output could not be
  parsed".
- Output from a run that exited 0 keeps the old wording.
- The result is still marked `:parse-error?`, so `leave-verify` still never
  reads the quoted output as a rate limit or a timeout.
- The heading tells the reader that the run failed before there were tests
  to count, so the cause is in the output below it, not in verify.

## Motivation

A test runner can stop before any test runs and print why. `bb test` does
this when a brick's tests are run by no project (#2655), and a source file
the reader rejects stops the run too. In Linux dogfood run 56, a task created
`components/trace-context` without wiring it into a project. `bb test`
printed its report naming `components/trace-context` and how to wire it
in, and exited 1. Verify headed that
report "Test output could not be parsed". The report was in the preview and
the agent fixed the wiring, but the heading points at a fault in verify's
parser rather than in the change. Run 35's reader error was headed the same
way (`docs/pull-requests/2026-12-08-claude-syntax-gate-reads-changed-files.md`).

The heading is still right for output that verify cannot read from a run
that passed: exit 0 with no summary it recognizes.

## Changes

| File/Area | Change |
|-----------|--------|
| `verify/output.clj` | `parse-unsummarized` takes the exit code and keeps it on the parse-error result. New Layer 0 `unsummarized-headline` picks the heading: the exit-code message for a non-zero exit, `:verify/output-unparseable` for exit 0 or no code. `parse-error-message` uses it. `parse-test-output` passes the exit code through. |
| `messages/en-US.edn` | New `:verify/exited-unsummarized`. |
| `verify_failure_modes_test.clj` | Fixture `untested-bricks-report`, the text bb-test-runner prints for an untested brick; test `verify-leads-a-failed-run-with-no-summary-with-its-exit-test` covers the non-zero heading and the `:parse-error?` metric, exit 0, and output mentioning 429 still sending the run back to implement. |

The new message makes no claim about whether a test failed. Verify reads
clojure.test and cargo summaries only, so a run of another runner that
exits non-zero reaches this path with test failures in a format verify does
not read; the message says only what verify knows.

## What this does not change

1. Output with failure headers and no summary is still counted from its
   headers.
2. Runs with a summary (counted failures, an uncounted non-zero exit,
   `nothing to test`) take their existing paths and messages. The
   `:parse-error?` branch of `verify-failure-message` comes before the
   uncounted-exit branch, so the new `:exit-code` on a parse-error result
   does not route it there.
3. The preview and its length bound are unchanged.
4. Results built with `:parse-error?` and no exit code (as the existing
   enter-verify tests stub them) keep the old heading.

## Testing

- `clojure -M:dev:test` on `verify-failure-modes-test`,
  `verify-gate-validation-test`, `verify-test`, `verify-output-limit-test`,
  `verify-interrupt-test` and `verify-registration-test`: 54 tests,
  211 assertions, 0 failures.
- Against main's `output.clj` with this test file and message: 1 failure,
  the non-zero heading. The exit-0 and 429 cases pass both ways; they guard
  behaviour this change must keep.
- clj-kondo and stratum-lint on the changed files: clean.

## Checklist

### Required

- [x] Tests pass for the changed namespaces (above); CI runs `bb test`
- [x] Pre-commit validation passes (no `--no-verify`)
- [x] No commented-out tests
- [x] No giant functions
- [x] Functions are small and composable
- [x] New behavior has tests

### Best Practices

- [x] Code follows development guidelines
- [x] Linting passes on the changed files
- [x] README/docs updated if needed (no user-facing docs name this message)
- [x] PR doc created in `docs/pull-requests/2026-12-11-claude-verify-unsummarized-exit.md`
- [x] Focused PR

## Related

- Related to #2655 (the `bb test` untested-brick check whose report this heads)
- Related to #2628 (the uncounted-exit message for runs with a summary)
- Related to #2803 (compile errors named for an uncounted run)
