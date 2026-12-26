<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# fix(dag-executor): a capsule's git credential is a string token or none

## Overview

`git-credentials/git-auth` used whatever `config/resolve-token` returned
as the token of the capsule's git credential. The profile's token comes
back as `profile.edn` holds it, so a number there became the token, and
its text went into the clone's `Authorization: Basic` header.

`git-auth` now uses only a string. Anything else resolved for the host,
an anomaly from config or another value, is a `:git-token-invalid` error
whose catalog text (`:oci/git-token-invalid`) names the host kind, never
the value. Config's anomaly is kept as the error's `:anomaly`.
`bootstrap-workspace!` fails with that error before it runs any command
in the capsule, so the clone is refused. The capsule is then removed, as
for any failed bootstrap. `git-credential-env`, where the header is
built, builds it only from a string token.

Persist, restore and release's in-capsule fetch and push resolve the
token again when they reach the remote. A refusal there fails the
command with the same error: no git command runs without its
credential. `execute!` with `:git-credentials?`, a pushing
`persist-workspace!` and `restore-workspace!` return it before any git
command.

## Motivation

A later config PR makes `load-profile` return an `:invalid-input`
anomaly for a profile whose `:tokens` hold something other than a
non-blank string, and `resolve-token` return that anomaly. Before it
does, each caller of `resolve-token` must refuse a non-string, or the
anomaly's text would become the token. On main the callers are this
one and, in PR #3368, the release's `resolve-github-token`, which gets
the same rule there. This PR also fixes the defect on main today, where
a number from `profile.edn` becomes the token.

## Changes in Detail

| File | Change |
|------|--------|
| `oci_cli/git_credentials.clj` | `git-auth` returns `{:user :token}` for a string token, nil for none, or the `:git-token-invalid` error. `git-credential-env` builds no env without a string token. |
| `oci_cli/capsule_git.clj` | `bootstrap-workspace!` returns a refused token's error before running `git --version` or the clone. `remote-credential-env`, for persist, restore and release's in-capsule fetch and push, returns that error. `refused-credential` (new) gives a caller the error when the call needs a credential, and forces the lookup only then. |
| `oci_cli.clj` | `execute!` with `:git-credentials?`, `persist-workspace!` when it pushes, and `restore-workspace!` return `refused-credential`'s error before any git command. A persist with `:push? false` still resolves no token. |
| `runtime/messages/en-US.edn` | `:oci/git-token-invalid`: the git command is refused and does not run. |
| `oci_cli_test.clj` | `git-auth-test`, renamed `test-a-remote-credential-is-a-string-token-for-its-host-or-none`, gains the refusal cases. New tests: the bootstrap refusal, and one each for `execute!`, persist and restore refusing a token a later resolution refuses. |

### Known limits

`git-credential-env`'s string check covers a case `git-auth` already
refuses. It keeps the rule where the header is built.

### Review fixes

Copilot's review of d147ea5d4a:

1. Thread 5057758645: `:oci/git-token-invalid` said the clone does not
   use the token. The error also fails a credentialed `execute!`, a
   pushing persist and restore, and nothing runs in any of them. The text
   now says the git command is refused and does not run.
2. Thread 5057758667: the PR description's Known limits and Deployment
   Plan still described persist, restore, fetch and push running without
   a credential. The description now matches this document.

## Testing Plan

Run with a temporary `MINIFORGE_HOME`, and with git configured as CI's
is: no system config and no `init.defaultBranch`.

1. `test-a-remote-credential-is-a-string-token-for-its-host-or-none`,
   formerly `git-auth-test`: a number and an anomaly from `resolve-git-token`
   each give `:git-token-invalid` with the catalog text, the value
   nowhere in the result, and config's anomaly as `:anomaly` when there
   is one. `git-credential-env` with a number token gives `{}`.
2. `test-a-bootstrap-refuses-a-token-that-is-not-a-string` (new): the
   bootstrap returns `:git-token-invalid` and runs no
   command.
3. `test-a-refused-token-fails-a-credentialed-command-before-it-runs`,
   `test-a-refused-token-fails-persist-before-any-git-command` and
   `test-a-refused-token-fails-restore-before-any-git-command` (new):
   with a recorded remote whose token resolves to a number, `execute!`
   with `:git-credentials?`, a pushing persist and restore each return
   `:git-token-invalid` without the value, and the container is asked
   to run or inspect nothing.
4. The namespaces that touch git credentials: `oci-cli-test`,
   `oci-cli-fake-runtime-test`, `oci-cli-safe-workdir-test`,
   `session-mount-test` and `oci-cli-security-gate-test`.
5. Mutants, each must be caught: `git-auth` using any truthy token, as
   on main; `git-auth` adding the value to its refusal text;
   `git-credential-env` building a header from any token. Source
   mutants: the bootstrap's check for a refused token removed;
   `remote-credential-env` giving a refused token no credential (`{}`);
   each of the three callers' checks removed; and `refused-credential`
   forcing the lookup when no credential is needed, which
   `persist-without-push-resolves-no-token-test` must catch.
6. clj-kondo reports nothing on the changed files, and
   `bb lint:stratum-files` passes on them.

Results: the 5 namespaces ran 123 tests, 546 assertions, 0 failures.
The three new tests take under 1 ms each, so they stay component tests.
The three var mutants were caught with 9, 4 and 1 failures, and the
source mutant with 2.

After the callers fail closed: the 5 namespaces ran 125 tests, 547
assertions, 0 failures. The three new tests take under 1 ms each. Each
source mutant was caught: `remote-credential-env` giving `{}`, 3 failed
assertions, one in each new test; each caller's check removed, 1 in its
own test; `refused-credential` forcing the lookup when no credential is
needed, 1 in `persist-without-push-resolves-no-token-test`. clj-kondo: 0
errors, 0 warnings. `bb lint:stratum-files` passes; it moved the new
tests to a Layer 2 after their Layer 1 helpers.

The new and changed tests follow `testing/standards.mdc`:
`test-<behavior>` names and `given … → …` strings. `git-auth-test`,
which this PR changes, is renamed, and its earlier cases' strings are
reworded to the same form; their assertions are unchanged.

## Deployment Plan

None. A string token, a credential in the URL, and no token behave as
before. A profile whose token is not a string now fails the governed
run's capsule bootstrap with `:git-token-invalid`, where it used to
clone with that value as the token. A token refused by a later
resolution fails that command with the same error. A pushing persist
then makes no local checkpoint either. Its work stays only in the
capsule's workspace, a tmpfs unless a mount covers the workdir, and is
lost when release removes the container.

## Related Issues/PRs

1. PR #3368: the release's `resolve-github-token` uses only a string
   token by the same rule.
2. A config PR, after this one and PR #3368 merge: `validate-profile`
   checks each `:tokens` value, and `load-profile` and `resolve-token`
   return an anomaly for a profile that fails.

## Checklist

1. [x] User-facing text in the message catalog.
2. [x] The refusal is a typed error, returned, not thrown.
3. [x] The error names the host kind, never the value.
4. [x] Results recorded above.
