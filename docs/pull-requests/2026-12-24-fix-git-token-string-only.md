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
| `oci_cli/capsule_git.clj` | `bootstrap-workspace!` returns a refused token's error before running `git --version` or the clone. `remote-credential-env`, for persist, restore and release's in-capsule fetch and push, gives a refused token no credential. |
| `runtime/messages/en-US.edn` | `:oci/git-token-invalid`. |
| `oci_cli_test.clj` | `git-auth-test`, renamed `test-a-remote-credential-is-a-string-token-for-its-host-or-none`, gains the refusal cases. Two new tests: the bootstrap refusal, and persist with a refused token. |

### Known limits

Persist, restore and the in-capsule fetch and push resolve the token
again when they reach the remote. If it turned invalid after the clone,
for example because `profile.edn` was edited during the run, those
commands run with no credential rather than failing with the error. No
header carries the value either way. A capsule cannot get past its
bootstrap with a refused token, so this needs a change to the profile
during the run.

The filter in `remote-credential-env` and the string check in
`git-credential-env` cover the same case: the error map has no
`:token`. The check in `git-credential-env` keeps the rule where the
header is built.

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
3. `test-a-refused-token-gives-later-remote-calls-no-credential` (new):
   persist with a refused token sends no `Authorization` header on any
   call.
4. The namespaces that touch git credentials: `oci-cli-test`,
   `oci-cli-fake-runtime-test`, `oci-cli-safe-workdir-test`,
   `session-mount-test` and `oci-cli-security-gate-test`.
5. Mutants, each must be caught: `git-auth` using any truthy token, as
   on main; `git-auth` adding the value to its refusal text;
   `git-credential-env` building a header from any token. A source
   mutant removes the bootstrap's check for a refused token.
6. clj-kondo reports nothing on the changed files, and
   `bb lint:stratum-files` passes on them.

Results: the 5 namespaces ran 123 tests, 546 assertions, 0 failures.
The three new tests take under 1 ms each, so they stay component tests.
The three var mutants were caught with 9, 4 and 1 failures, and the
source mutant with 2.

The new and changed tests follow `testing/standards.mdc`:
`test-<behavior>` names and `given … → …` strings. `git-auth-test`,
which this PR changes, is renamed, and its earlier cases' strings are
reworded to the same form; their assertions are unchanged.

## Deployment Plan

None. A string token, a credential in the URL, and no token behave as
before. A profile whose token is not a string now fails the governed
run's capsule bootstrap with `:git-token-invalid`, where it used to
clone with that value as the token.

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
4. [ ] Results recorded above.
