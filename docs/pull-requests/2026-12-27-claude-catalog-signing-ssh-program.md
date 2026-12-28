<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# fix(catalog): the bundle signature check uses ssh-keygen

## Overview

`verify-bundle!` reads a worker commit's signature with `git log --format=%H:%G?:%GS`. Git checks an SSH signature
with the program that `gpg.ssh.program` names. The command took that setting from the host's Git configuration. A
host that signs its own commits through another program could then get `B` for a good signature. The check now
passes `-c gpg.ssh.program=ssh-keygen`.

Base branch: `main`.

## Motivation

- On a Linux host whose global Git configuration sets `gpg.ssh.program` to a signing helper, `catalog_workflow_test`
  fails. Its test `test-disposable-worker-signs-after-key-deletion-and-cleans-up-on-load-failure` stops at
  `oss_operations.clj:50` with `:catalog/invalid-input`, because `%G?` is `B`.
- The same bundle reads `G:factory@miniforge.ai` when the check uses `ssh-keygen`, either named with `-c` or with no
  global configuration.
- CI passes because `ubuntu-latest` names no program, and `oss-improvement.yml` runs the trusted jobs there. A
  developer machine or another runner that signs commits through a helper fails the test.
- The program that checks the signature decides whether a worker's commit is trusted. It should not come from the
  host's configuration.

## Changes in Detail

| File | Change |
|------|--------|
| `tasks/oss_operations.clj` | `verify-bundle!` passes `-c gpg.ssh.program=ssh-keygen` to the `git log` that reads the signature. |
| `development/test/catalog_workflow_test.clj` | The test's bundle checks run with `GIT_CONFIG_GLOBAL` set to a file whose `gpg.ssh.program` names a program that does not exist. |

- The trusted repository in the test sets no `gpg.format`, and the check still reads the SSH signature. Git takes the
  format from the signature, so the check needs no `gpg.format`.
- The test sets the file through a `with-redefs` of `process/shell` around `verify-bundle!` only. The worker's own
  commit and `git verify-commit` keep the test's existing isolated configuration.
- Layer 0 of the test file gains the configuration text, `unusable-signer-config`, and the shell wrapper,
  `under-global-config`. The worker-signing test now calls them, so stratum-lint moves it to Layer 1. Inside the moved
  test, four lines differ from main. They are the new `host-config` and `host-shell` bindings, the changed `verify!`
  binding, and the `spit` of the configuration file.

## Testing Plan

- With the fix, `catalog_workflow_test` runs 10 tests and 143 assertions with no failures.
- With the new test and main's `verify-bundle!`, the worker-signing test errors with `:catalog/invalid-input` at
  `oss_operations.clj:50`. The test sets its own `GIT_CONFIG_GLOBAL`, so it fails this way on any host.
- Checked by hand with Git 2.43.0 on a fresh trusted repository:
  - With a global configuration that names a signing helper, `%G?` is `B`.
  - With a global configuration that names a missing program, `%G?` is `B`.
  - With `-c gpg.ssh.program=ssh-keygen` added, both read `G:factory@miniforge.ai`.
- The pre-commit hook passed for the commit.

## Deployment Plan

None. The trusted jobs already check with `ssh-keygen` on `ubuntu-latest`.

## Related Issues/PRs

`verify-bundle!` and this test came in with #3215.

## Checklist

- [x] The test fails without the fix on every host, and passes with it
- [x] `bb pre-commit` passes (no `--no-verify`)
- [ ] CI green
- [ ] Copilot review addressed
