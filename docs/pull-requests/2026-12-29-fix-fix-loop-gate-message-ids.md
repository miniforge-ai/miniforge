<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# fix(gate): the secrets gate names a commit by its full id

## Overview

The secrets gate names a line found in history by its commit's full id, not by the id's first 12 characters. A
message that names the id can then be redacted whole and still name the commit.

## Motivation

The secrets gate named a line found in history by the first 12 characters of its commit's id. The payment-card rule in
`redaction/redact` matches 12 to 19 digits, with spaces or hyphens between them allowed, that have no letter, digit or
hyphen on either side and pass the Luhn check. A 12-character id that is all digits and passes the Luhn check has that
shape, so wherever the gate's message was redacted the id was replaced: `fix-loop/check-fix`'s refusal named
`settings.txt:1 ([REDACTED])`, and so did every log entry that carried the message, since the logger redacts each entry
whole. A 12-character hex prefix is all digits about 1 time in 281, and such a prefix passes the Luhn check 1 time in
10: about 1 id in 2,800. `fix-loop-head-test/gates-measure-from-the-recorded-head-test` checks the id in the message, so
it failed on those runs.

A full id is 40 characters (SHA-1) or 64 (SHA-256). Its digits run into letters, or, when it is all digits, it is
longer than 19 digits, so the card rule does not match it.

## Changes in Detail

1. `gate.no-secrets/location-text`: a location found in history is `file:line (<full commit id>)`. Its docstring
   gives the reason.
2. No other source changes. `fix-loop/check-fix` redacts its whole refusal message, as before.

## Testing Plan

1. `gate.no-secrets-test/test-a-finding-in-history-names-its-commit-by-a-full-id-redaction-keeps` (new): for a
   40-character id whose first 12 characters, `123456789015`, pass the Luhn check, and for an all-digit 40- and
   64-character id with the same start, the location names the whole id and `redaction/redact` leaves it unchanged.
   `settings.txt:1 (123456789015)`, the 12-character form, is redacted.
2. `gate.no-secrets-test/a-credential-committed-then-removed-is-found-test` and
   `fix-loop-head-test/gates-measure-from-the-recorded-head-test` expect the full id in the message.
3. `fix-loop-test/test-a-refused-fix-names-the-commit-id-and-redacts-what-the-gates-repeat` (new, `gate/check-gates`
   redefined): a secrets error naming a full id that starts with `123456789015`, and a syntax error repeating an
   access key. The refusal is `:fix-rejected`, names both gates and the whole id, and has the access key replaced by
   the marker.
4. Under babashka: `gate.no-secrets-test` and `fix-loop-test`, 56 tests, 197 assertions, 0 failures, 0 errors. The
   gate component's 46 test namespaces with pr-lifecycle's 11 fix and conflict namespaces: 548 tests, 2559 passing
   assertions, 6 failures and 1 error. These are the rows #3644 reports on this macOS host, from tests this PR does
   not change: `format-test` and `path-check-test`'s no-path rows, and Babashka's refusal to construct a
   `StackOverflowError`. `fix-loop-head-test` does not load under babashka and runs on the JVM.
5. Under babashka, 3 mutants, all killed: the 12-character id restored (killed by the new unit test and by the history
   test), and `check-fix`'s message left unredacted.
6. JVM, `*warn-on-reflection*` on and no warning in the changed namespaces: `gate.no-secrets-test` and
   `fix-loop-test`, 56 tests, 197 assertions on the first pass and 336 tests, 1182 assertions over six passes, 0
   failures, 0 errors; each new test's best warm pass took under 1 ms. `fix-loop-head-test`, `gate.interface-test`,
   the project's `gate.no-secrets-failed-read-integration-test` and `gate.git-change-integration-test`, and the tests
   of `phase-software-factory.implement`, `policy-pack.interface`, `workflow.gate-denied-persist` and `loop.gates`,
   which read gate errors: 169 tests, 757 assertions, 0 failures, 0 errors.

## Size

41 reportable lines from main (00ec77d4c9), under the 600-line budget: 8 source, 33 test. The first commit's 102
lines, and its per-error redaction in `check-fix`, were taken back by the second.

## Deployment Plan

No migration. A secrets finding in history names its commit's full id.

## Security Considerations

`check-fix` redacts its whole refusal message, as before. The secrets gate names locations, never the matched value.

## Related Issues/PRs

None.

## Checklist

- [x] New assertions fail without the code under test (mutation check)
- [x] Stratum lint, clj-kondo, commit and PR budgets pass
- [ ] Copilot review comments answered
