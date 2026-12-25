<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# fix(release-executor): every credentialed capsule git command runs with hooks off

## Overview

The release's capsule commands that ask the executor for git
credentials (`:git-credentials? true`) are its pushes, its force pushes
after writing the PR doc, its fetches and its `ls-remote`. When the
executor resolved a credential for the recorded remote, the command ran
with `core.hooksPath=/dev/null` (dag-executor's
`git-credential-config`). When none resolved, it ran without that
setting.

Now `sandbox.commands/exec!` adds `core.hooksPath=/dev/null` to every
command that asks for git credentials, whether or not one resolves. The
entry is one more `GIT_CONFIG_KEY_n` / `GIT_CONFIG_VALUE_n`, numbered
after any the command's env already holds (`git-env/hook-free-env`), so
the push retry's token entries keep their place. With an env of nil,
as a fetch with no token has, the entry is index 0 and the count 1.

The OCI executor (`with-git-credentials`) keeps the command's entries
beside its own. With a resolved credential, the credential's entries
come first and the command's follow, renumbered after them
(`combine-git-env`). With none, the command's entries are numbered after
the container's. Either way the command's index 0 is moved, not
overwritten. Two of main's dag-executor tests check this with a command
entry at index 0, the place `hook-free-env` puts its entry in an env
with none:

1. `execute-git-credentials-keeps-callers-git-config-test`
   (`oci_cli_test.clj`): with a credential, the command's entry is kept
   and is last, and the credential's `core.hooksPath` entry is there
   too.
2. `test-a-commands-own-git-config-follows-the-containers`
   (`oci_cli_safe_workdir_test.clj`): with no credential, the command's
   entries move to indexes 1 and 2, after the container's one entry.

## Motivation

Copilot's review of PR #3368 (thread 5055286457) pointed at this path.
It is main's code: PR #3368 adds a source for the release's token, not
this path.

## Changes in Detail

| File | Change |
|------|--------|
| `release_executor/sandbox/git_env.clj` (new) | `hook-free-env`. Its own namespace, so `exec!`'s namespace keeps its layers. |
| `release_executor/sandbox/commands.clj` | `exec!` applies `hook-free-env` when opts ask for `:git-credentials?`. |
| `sandbox_test.clj` | New `credentialed-commands-run-with-hooks-off-test`. |
| `core_pipeline_test.clj` | New `pr-doc-force-pushes-run-with-hooks-off-test`. |
| `hook_free_env_integration_test.clj` (new, project test) | A real `git push` with the env runs no hook. |
| `image_git_version_test.clj` (new) | A guard on the git of each task image a release push runs in, read from its Dockerfile's base. |

The change is in `exec!` rather than at each push because the force
pushes are in `release_executor/core.clj`, which is over the stratum
layer budget on main (SL003, 6 layers): any edit there fails
stratum-lint until it is split. Every capsule push the release makes
asks for git credentials, so `exec!` covers each of them.

### What relied on hooks

1. The capsule's workspace is a clone that `bootstrap-workspace!`
   makes. A clone sets no `core.hooksPath`, and git's template hooks are
   `.sample` files, which do not run. The task images' global config
   sets only `user.email`, `user.name` and `init.defaultBranch`. So a
   fresh workspace has no hooks for a push to run.
2. The catalog publisher calls `publish-committed-release` with no
   executor, so its push runs on the host, which this PR does not
   change. `publication-test` asserts that a sandbox publication runs
   no `--no-verify` and no `git commit`; the command text is unchanged.
3. The repository's own `.githooks` holds only `pre-commit`.

Nothing found relies on a capsule push running repository hooks.

### Bounds

1. Host-mode pushes are unchanged: the worktree is on the user's
   machine and its hooks are the user's own.
2. Git 2.54 runs hooks defined in config (`hook.<name>.command` and
   `hook.<name>.event`), which `core.hooksPath` does not turn off. No
   image that runs a release push has that git. Measured with
   `git --version` in the task images built from this repository's
   Dockerfiles: `task-runner` (Alpine 3.19) has git 2.43.7, and
   `task-runner-clojure` (Ubuntu 26.04.1, the pinned `eclipse-temurin`
   base) has git 2.53.0. The default image is bare Alpine, with no git,
   so no release push runs there. In git 2.53.0, `pre-push` and
   `reference-transaction` hooks defined that way did not run on a
   push; in git 2.54.0 on the host they ran, with
   `core.hooksPath=/dev/null` set too. Git 2.54 has no setting that
   turns off every hook defined in config: its `git-config` and
   `git-hook` documentation list only `hook.<name>.command`,
   `hook.<name>.event` and `hook.<name>.enabled`, which is per name.
   `push --no-verify` skips `pre-push` only, and the release does not
   use it. The host push refuses a repository config that defines such
   a hook (`config-hooks-failure`).

   `image-git-version-test` guards this. For each task-runner image it
   reads the Dockerfile's last `FROM` and looks the base up in a table
   of the git each base gave, measured with `git --version` in an image
   built from it. A base's distribution release fixes the git version
   its package manager installs, so a rebuild on the same base keeps
   it. The test fails when a base is not in the table, so a changed
   base must be measured, and when a recorded version is 2.54 or later.
   That failure names the two ways to close the gap:
   `hook.<name>.enabled=false` for each name the workspace's config
   defines, or a refusal like `config-hooks-failure`. It reads the pins
   rather than running the images because CI builds no task image.
3. A command that asks for no git credential gets no entry. Every
   capsule push in the release asks for one.

## Testing Plan

Run with a temporary `MINIFORGE_HOME` and a CI-like git config
(`GIT_CONFIG_NOSYSTEM=1`, `GIT_CONFIG_GLOBAL` set to a file).

1. `credentialed-commands-run-with-hooks-off-test` (new):
   `push-branch!` asking for credentials has hooks off on its first
   push, with the token kept, and on its retry, numbered after the
   token's three entries. A credentialed fetch and `ls-remote` with no
   token get the entry. A push that asks for no credential gets none.
   `hook-free-env` numbers its entry after the env's own.
2. `pr-doc-force-pushes-run-with-hooks-off-test` (new): the force pushes
   of `step-write-pr-doc` and `step-generate-pr-doc` ask for credentials
   and carry the token and the entry.
3. `a-push-with-the-hook-free-env-runs-no-hook-test` (new, project
   test): in a real repository with marker `pre-push` and
   `reference-transaction` hooks, in `.git/hooks` and in a directory the
   repository's `core.hooksPath` names, a push without the env runs the
   pre-push hook and is stopped by it. With the env, alone or after an
   entry of the env's own, no hook runs and the push lands.
4. `each-push-image-runs-git-before-config-hooks-test` (new): both task
   images' bases are in the table, and their git is before 2.54. The
   version check reads "2.53.0" as before 2.54 and "2.54.0" and "3.0.0"
   as not.
5. All 17 release-executor test namespaces.
6. Mutants, each must be caught: `hook-free-env` numbering from 0,
   `hook-free-env` returning the env unchanged, and a source mutant in
   which `exec!` never adds the entry. For the guard: the clojure
   image's base recorded at git 2.54.0, no base recorded, and the
   version check never reporting config hooks.
7. The two dag-executor tests named in the overview are main's and this
   PR does not change their code; CI runs them.
8. clj-kondo reports nothing on the changed files, and
   `bb lint:stratum-files` passes on them.

Results: the 17 namespaces and the project test ran 332 tests and 1081
assertions, with 0 failures and 0 errors. Both var mutants were caught:
numbering from 0, 2 failed assertions; the env returned unchanged, 19.
The source mutant failed 6. The two new component tests take under
1 ms. The project test takes 3149 ms: it makes a repository and pushes
three times. The image guard ran 1 test with 8 assertions and no
failures, in 2 ms; its three mutants failed 1, 2 and 2 assertions.

## Deployment Plan

No configuration change. A capsule command that asks for git
credentials now runs no workspace hook, whether or not the executor
resolves a credential for it.

## Related Issues/PRs

1. PR #3368: Copilot's thread 5055286457 on it.
2. `fix/git-token-string-only`: the capsule's git credential is used
   only when it is a string.

## Checklist

1. [x] Apache header on the new Clojure files.
2. [x] No user-facing text added.
3. [x] stratum-lint passes on the changed files without warn mode.
4. [x] The tests of 100 ms or more are under `projects/miniforge/test`.
5. [ ] Results recorded above.
