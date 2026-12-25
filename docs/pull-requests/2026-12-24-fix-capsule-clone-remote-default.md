<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# fix(dag-executor): a capsule with no branch named clones the remote's default

## Overview

`capsule-git/bootstrap-workspace!` cloned `(get env-config :branch "main")`
into a governed run's capsule. With no `:branch`, it now clones with no
`--branch`, so the remote's HEAD decides, and reads the branch the clone
checked out back as the result's `:base-branch`
(`git for-each-ref --format=%(if)%(HEAD)%(then)%(refname:lstrip=2)%(end) refs/heads/`,
which prints the checked-out branch's exact name, and nothing when no
branch is checked out). A run that names a branch clones it as before.

If the lookup succeeds and finds no branch checked out, the bootstrap
fails with `:capsule-default-branch-unresolved` and the catalog text
`:oci/default-branch-unresolved`, which names the repository. That
happens when the remote's HEAD is detached at a commit no branch points
to, or names a branch the remote does not have. A lookup that fails,
such as when the container stops after cloning, is returned as it is.
As with any failed bootstrap, the container is removed.

The error names the repository by host and path only (`repo-name`), in
its text and its `:repo` data. `git-remote` already strips userinfo
from http(s) URLs, but not from an `ssh://user:password@` URL, and no
URL's query or fragment, which can hold a token.

## Motivation

A governed run of a repository whose default branch is not "main"
cloned "main" into its capsule. It failed when the remote has no
"main", and cloned the wrong branch when it has one. The workflow PR
`fix/run-default-branch` resolves the default before acquisition and
passes it as `:branch`. It cannot when the run's `:repo-path` is not a
git repository, so the literal was still reached there. This PR removes
the literal instead of guessing a name.

The capsule clones every branch, so asking the clone which branch it
checked out costs one local git command and no network.

## Changes in Detail

| File | Change |
|------|--------|
| `oci_cli/capsule_git.clj` | `clone-command`: `--branch` only when a branch is named. `checked-out-branch-command`: the `for-each-ref` lookup. `cloned-base-branch`: the named branch, else the lookup's error unchanged, else the branch the clone checked out, else the typed error. `repo-name`: a URL's host and path, for the error. `bootstrap-workspace!` uses them and no longer defaults to "main". |
| `runtime/messages/en-US.edn` | `:oci/default-branch-unresolved`. |
| `capsule_clone_default_branch_test.clj` (new) | Five tests of the functions. |
| `oci_cli_test.clj` | `bootstrap-workspace-returns-the-url-it-cloned-test`'s stubbed runtime answers `for-each-ref` with "main", since its clone names no branch. |
| `projects/miniforge/test/.../capsule_clone_default_branch_integration_test.clj` (new) | Five tests against real repositories, with git run from an environment without `GIT_*` variables and with no global or system config. |

What a remote's HEAD does to a clone with no `--branch`, checked with
git 2.54:

1. HEAD on a branch, such as `develop`: the clone is on `develop`, and
   `:base-branch` is "develop".
2. HEAD detached at a commit that is a branch's tip: git checks out
   that branch, so the clone is on it, and `:base-branch` names it.
3. HEAD detached at a commit no branch points to: the clone is detached
   at that commit, the lookup prints nothing, and the bootstrap fails
   with the typed error.
4. HEAD naming a branch the remote does not have: the clone's HEAD is
   unborn, the lookup prints nothing, and the bootstrap fails with the
   typed error. `symbolic-ref` printed the missing name, and reading its
   sha then failed with a generic error.
5. A tag with the default branch's name: the lookup prints the branch's
   name. `symbolic-ref --short` printed `heads/develop` for this.

## Testing Plan

Run with a temporary `MINIFORGE_HOME`, and with git configured as CI's
is: no system config and no `init.defaultBranch`.

1. `capsule-clone-default-branch-test` (new): `clone-command` has
   `--branch` only for a named branch; the lookup is the `for-each-ref`
   command; `cloned-base-branch` returns the named branch, a failed
   lookup's error unchanged, the cloned branch, or, for an empty lookup,
   the typed error with the catalog text. The error names an https,
   ssh (with a password), query-carrying, scp-style or local-path
   repository by host and path, and no password or token appears in
   it.
2. `capsule-clone-default-branch-integration-test` (new, under
   `projects/miniforge/test`, since it runs real git). The container is
   replaced by the host: `container/exec-in-container` runs each command
   here, and no credential is resolved.
   1. A remote on `develop` and no `:branch`: the clone is on
      `develop`, with `:base-branch` "develop" and `:base-sha` develop's
      sha. With `:branch` "feature": the clone is on `feature`.
   2. A remote whose HEAD is detached at a commit no branch points to:
      the typed error, with the catalog text naming the repository.
   3. A bare remote whose HEAD is detached at develop's tip: the clone
      is on `develop`, and `:base-branch` is "develop".
   4. A remote with a tag named `develop`: `:base-branch` is "develop",
      at the branch's sha.
   5. A bare remote whose HEAD names a missing branch: the typed error,
      naming the repository.
3. The OCI executor's existing tests that call `bootstrap-workspace!`:
   `oci-cli-fake-runtime-test`, `oci-cli-test`,
   `oci-cli-security-gate-test` and `session-mount-test`.
4. Mutants, each a replaced function that must be caught:
   `clone-command` cloning "main" when no branch is named,
   `cloned-base-branch` returning "main" when none is named, and
   `cloned-base-branch` accepting a detached clone as "HEAD", and
   `repo-name` returning the URL unchanged. A source mutant restores
   `(get env-config :branch "main")`. For the review fixes:
   `cloned-base-branch` turning a failed lookup into the typed error,
   and the lookup going back to `symbolic-ref --quiet --short HEAD`.
5. clj-kondo reports nothing on the changed files, and
   `bb lint:stratum-files` passes on them.

Results: the namespaces of items 1 to 3, 123 tests and 532 assertions,
0 failures, 0 errors. The first run had 6 failures, both from test
fixtures, which are fixed. `bootstrap-workspace-returns-the-url-it-cloned-test`
stubbed every git command's output as empty, so its clone, made with
no branch, had no base branch; the stub then answered `symbolic-ref`, now the `for-each-ref` lookup, with
"main". The detached-HEAD case detached the remote at `develop~1`,
which is `feature`'s tip, so the clone checked out `feature`; it now
commits on the detached HEAD first, so no branch points to it. All
three mutants were caught (7 failed assertions and 2 errors, 9, and 6),
and the source mutant failed 6 assertions with 2 errors. The new
component tests take under 1 ms and the three integration tests 547 to
771 ms.

After `repo-name` was added, the same namespaces ran 124 tests and 549
assertions, 0 failures, 0 errors. The four var mutants, `repo-name`
returning the URL included, were caught (7 failures and 2 errors, 21,
18 and 14), and the source mutant failed 6 assertions with 2 errors.
The integration tests took 371 to 586 ms.

After the review fixes, only the namespaces the fixes touch ran:
`capsule-clone-default-branch-test`, `oci-cli-test` and
`capsule-clone-default-branch-integration-test`, 85 tests and 299
assertions, 0 failures, 0 errors. The other namespaces of item 3 do
not stub the branch lookup and were not rerun; CI runs them. Both new mutants were caught:
a swallowed lookup error, 1 failed assertion; `symbolic-ref` back, 6.
The component tests take under 1 ms and the five integration tests 301
to 580 ms.

### Review fixes

Copilot's review of f04ed25ee:

1. Thread 5055987188: a failed lookup became the "name a branch" error.
   `cloned-base-branch` now returns a failed lookup as it is, and the
   typed error only for a lookup that succeeds with no branch.
2. Thread 5055987204: `symbolic-ref --short` printed `heads/develop`
   when a tag shares the name, and the name of a missing branch when the
   remote's HEAD names one. The lookup is now the `for-each-ref` command
   Copilot gave, checked with git 2.54 in both cases, which the
   integration tests cover.
3. Thread 5055987223: the integration tests ran git with the caller's
   environment. A fixture binds `shell/with-sh-env` to the process
   environment without `GIT_*` variables, with `GIT_CONFIG_GLOBAL`
   `/dev/null` and `GIT_CONFIG_NOSYSTEM` 1, for fixture setup and for
   the host adapter.

## Deployment Plan

A run that names its branch is unchanged. A governed run that names
none now clones the remote's default rather than "main".

Merge order:

1. PR #3361 merges first. With this PR's nil branch it fails closed
   (`:merge-parent-invalid`), so nothing merges at the wrong base in
   between.
2. This PR then merges main and, in `bootstrap-workspace!`, passes
   `merge-parents!` the branch the clone read back, the `:base-branch`
   the result reports, in place of #3361's `(assoc env-config :branch
   branch)`. That commit adds tests of a no-branch run with two parents:
   the merge runs when the first parent is the remote's default, and the
   refusal names the default branch when it is another.
3. `fix/run-default-branch` merges after this PR: it takes a governed
   run's branch from the `:base-branch` this PR reports.

## Related Issues/PRs

1. `fix/run-default-branch`: the workflow resolves a run's default
   branch and passes it as `:branch`. Its doc lists this literal among
   the "main" defaults left.
2. `fix/worktree-base-fail-closed`: the worktree executor's base.
3. N11 §4.2: the capsule's workspace bootstrap.
4. PR #3361, open: `bootstrap-workspace!` calls `merge-parents!` with
   `(assoc env-config :branch branch)`, where `branch` was "main" when
   the run named none. After this PR `branch` is nil then, and #3361
   fails closed with `:merge-parent-invalid`, so nothing merges at the
   wrong base. #3361 merges first; this PR then merges main and passes
   `merge-parents!` the branch the clone read back, the `:base-branch`
   the result reports, with tests of a no-branch run with two parents.

## Checklist

1. [x] Apache header on the new Clojure files.
2. [x] User-facing text in the message catalog.
3. [x] Failure returned as a typed error, not thrown.
4. [x] Real-git test under `projects/miniforge/test`.
5. [x] Results recorded above.
