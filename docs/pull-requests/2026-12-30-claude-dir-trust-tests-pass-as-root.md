<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# test(dag-executor): dir-trust tests pass as root

## Overview

Two tests in `dir_trust_test.clj` failed when run as root: 3 of the file's 39
assertions. Both assumed that the process running them is not root. Each now
uses a uid other than root's where the case needs one, so they pass for any
user and check the same rules.

## Motivation

`trusted?` passes any directory that uid 0 owns, and run as root, every
directory the test makes is root's:

- `test-a-root-is-checked-against-this-processs-uid` makes a root, then checks it
  with `process-uid` redefined to another uid and expects `:untrusted`. Run as
  root, the root's owner is uid 0, which `trusted?` passes, so `check-root`
  returned `:trusted`.
- `test-a-made-entry-is-trusted-only-as-a-directory-this-uid-owns` checks the
  file-system root `/` against the process uid and expects `:not-own-dir`. Run
  as root, that uid owns `/`, so `check-made-dir` returned `:trusted`.

The rule is right in both cases: root can change any directory anyway, so a
directory root owns adds no other user who can. The tests' setup did not build
the case each one names. CI runs as a normal user and stayed green. A test run as root, as in a root
container, fails both for any change that runs the dag-executor tests. One
automated change that hit these failures answered them by changing
`check-root` itself, which is security code, instead of the tests.

## Changes in Detail

| File | Change |
|------|--------|
| `components/dag-executor/test/ai/miniforge/dag_executor/protocols/impl/runtime/oci_cli/dir_trust_test.clj` | The root-uid test gives the root it made to `own` when root owns it, inside its `try` so the `finally` still deletes it. The `/` case passes `own` instead of the process uid. A one-line comment on each says why |
| `docs/pull-requests/2026-12-30-claude-dir-trust-tests-pass-as-root.md` | This doc |

## Testing Plan

Each run is `dir-trust-test` (7 tests, 39 assertions) alone, as root:

- [x] New test: 0 failures.
- [x] Main's test: 3 failures, 2 in the root-uid test and the `/` case.
- [x] With `trusted?` changed to pass a directory any uid owns: 5 failures,
  2 in the root-uid test and 3 in the rule-table test.
- [x] clj-kondo: 0 errors, 0 warnings. `bb lint:stratum-files`: no findings.
  cljfmt: no changes.

Not run here as a normal user: this box's dependency cache can be read only by
root. As a normal user, the made root is that user's, so the `when` does nothing. The `/` case gets the same
result from `own` as from the process uid, since root owns `/`. CI's Test job
runs these tests as a normal user.

## Deployment Plan

None. Test-only change.

## Related Issues/PRs

The same kind of change for other tests is documented in
`docs/pull-requests/2026-12-23-claude-role-file-tests-as-root.md` and
`docs/pull-requests/2026-12-24-claude-owner-lock-test-as-root.md`.

## Checklist

- [x] No test skipped or disabled
- [x] Same assertions as before
- [x] Passes as root
