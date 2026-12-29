<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# fix(pr-lifecycle): a refused fix names the secrets gate's commit ids as found

## Overview

`fix-loop/check-fix` redacts each failed fix gate's error on its own. The secrets gate's error is written from its
locations, with each file name redacted and each commit id as the gate found it; any other gate's message is
redacted whole, as before.

## Motivation

`check-fix` redacted the whole refusal message. The secrets gate names a line found in history by its commit's first
12 characters. When those are all digits and pass the Luhn check, the payment-card rule in `redaction/redact` took
them for a card number and replaced them, so the refusal named `settings.txt:1 ([REDACTED])`. A 12-character hex
prefix is all digits about 1 time in 281, and such a prefix passes the Luhn check 1 time in 10: about 1 id in
2,800. `fix-loop-head-test/gates-measure-from-the-recorded-head-test` checks the id in the message, so it failed on
those runs.

## Changes in Detail

1. `gate.no-secrets/detected-message` (new): the text of a `:secrets-detected` error for its locations, each
   `{:file :line :commit}`. `check-no-secrets` builds its error's message with it, so that text is unchanged.
   `gate/secrets-detected-message` exposes it.
2. `pr-lifecycle.fix-gate-message/error-text` (new): one failed gate error's text. A `:secrets-detected` error with
   locations is written by `gate/secrets-detected-message`, with each location's `:file` redacted and its commit id
   left as found. Any other error's `:message` is redacted whole: the syntax gate repeats what the reader could not
   read.
3. `fix-loop/check-fix`: the `:fix/gates-failed` message joins `error-text` of each failed gate's errors. The
   template and the gate names are catalog text, so the joined message is not redacted again. `fix-loop` no longer
   requires the redaction interface.

## Testing Plan

1. `fix-gate-message-test` (new):
   1. `test-a-secrets-error-keeps-its-commit-ids-and-redacts-its-file-names`: a location committed with an id whose
      first 12 characters, `123456789015`, pass the Luhn check, which `redaction/redact` alone replaces, and a file
      named with an access key's shape: the text names `settings.txt:1 (123456789015)` and has the file name redacted.
   2. `test-another-gate-error-is-redacted-whole`: a syntax error repeating the access key has it replaced by the
      marker; an error with no message gives nil.
2. `fix-loop-test/test-a-refused-fix-names-the-commit-id-and-redacts-what-the-gates-repeat` (new, `gate/check-gates`
   redefined): the refusal is `:fix-rejected`, names both gates and `settings.txt:1 (123456789015)`, and holds the
   syntax error with the access key replaced.
3. Under babashka: the two namespaces, 32 tests, 150 assertions, 0 failures, 0 errors. The gate component's 45 test
   namespaces with pr-lifecycle's 12 fix and conflict namespaces: 545 tests, 2549 assertions, 6 failures and 1 error,
   the same rows as with main's gate sources on this macOS host (`format-test` and `path-check-test`'s no-path rows,
   and Babashka's refusal to construct a `StackOverflowError`). `fix-loop-head-test` does not load under babashka and
   runs on the JVM.
4. Under babashka, 6 mutants, all killed: the secrets text redacted whole (killed by the unit test and by
   `check-fix`'s), another gate's message left unredacted (both tests), the file names left unredacted, and
   `check-fix` joining the gates' messages as given.
5. JVM, `*warn-on-reflection*` on and no warning in the changed namespaces: the two namespaces, 32 tests, 150
   assertions on the first pass and 192 tests, 900 assertions over six passes, 0 failures, 0 errors; each new test's
   best warm pass took under 1 ms. `fix-loop-head-test`, `conflict-resolution-test`, `gate.no-secrets-test`,
   `gate.interface-test` and the project's `fix-objects-integration-test` and
   `conflict-resolution-push-integration-test`: 118 tests, 390 assertions, 0 failures, 0 errors.

## Size

102 reportable lines from main (d1bab827c0), under the 600-line budget: 50 source, 52 test, in one commit.

## Deployment Plan

No migration. A refused fix's message changes where redacting the whole message matched text outside a file name
or another gate's message, as with a card-shaped commit id.

## Security Considerations

Each gate error is redacted before it reaches the refusal or the log: another gate's message whole, and the secrets
error's file names. The secrets error's line numbers and commit ids are what git gives and its template is catalog
text, so they are left as written. The secrets error names locations, never the matched value.

## Related Issues/PRs

None.

## Checklist

- [x] New assertions fail without the code under test (mutation check)
- [x] Stratum lint, clj-kondo, commit and PR budgets pass
- [ ] Copilot review comments answered
