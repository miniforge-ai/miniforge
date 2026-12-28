<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# fix(dag-executor): a credentialed OCI command checks the workspace git config first

## Overview

In an OCI capsule, the OCI executor now checks the workspace's git
config before a command that runs with a credential, and runs that
command with fixed settings. Credentialed commands refuse a workspace
config with keys outside the allowlist, and run with submodule
recursion, other protocols and outside config turned off.

A command is credentialed when its opts carry `:git-credentials?` (the
executor adds the recorded remote's credential) or `:credential-env?`
(the caller put one in `:env`). `executor/credentialed?` reads both.
The follow-up, PR #3440, has the release set `:credential-env?` on
each command it gives an `:env`.

Before such a command, `execute!` refuses an env that sets `GIT_DIR`,
`GIT_COMMON_DIR` or `GIT_CONFIG_SYSTEM` (`selector-env-failure`), since
git would then read another config than the one checked. It then checks
the capsule's git version on every such command: `git --version`, run
with the listing's opts (`capsule-config/version-argv`), must name git
2.31 or newer, else the command is refused as `:git-too-old`; a read
that exits non-zero or names no version is refused as
`:git-version-unreadable`, a read the deadline or an interrupt stopped
returns that stop, and one that did not run its error
(`git-version-failure`). It then runs
`git config --list --show-scope -z` in the workspace, within the call's
deadline, with only the env of `capsule-git-config.edn` and not the
command's own. `capsule-config/workspace-config-failure` reads the
listing and returns, in place of the command:

1. a `:workspace-config-refused` error when a scope the capsule can
   write (local, worktree, global) sets a key outside the allowlist;
   when origin's URL is not the one URL the workspace was cloned from;
   when a branch's remote is not origin; when the listing exits non-zero
   or is not in git's `-z` form; or when the executor recorded no clone
   URL for the capsule.
   The error's `:reason` is `:entries`, `:unreadable`, `:malformed` or
   `:no-remote`. Its text and data name each entry's scope and key,
   never a value, and never hold the listing's output. A key that holds
   a URL is named with its userinfo replaced by `***`
   (`host-git-guard/redact-credentials`).
2. the listing's exit code with no output, when the call's deadline or
   an interrupt stopped the listing, so the caller sees the stop as for
   any command. A listing the deadline stopped keeps `:timed-out? true`.
   An exit code of 124 without that marker is the listing's own, and is
   refused as `:unreadable`.
3. the listing's own error, when it did not run.

A command that passes runs with `capsule-config/locked-env`: the lock
entries of `capsule-git-config.edn`, numbered after the command's own
so they apply last. They turn off submodule recursion, fsmonitor
(`core.fsmonitor` false) and the submodule summary
(`status.submoduleSummary` false), make status and diff ignore
submodules by default (`diff.ignoreSubmodules` all), and turn off every
protocol but https and the clone URL's own, a remote helper's included.
They reach the gits the command starts through its env, a submodule's
included. Its env turns off outside config (`GIT_CONFIG_GLOBAL=/dev/null`,
`GIT_SSH_COMMAND="ssh -F /dev/null"`, and `GH_CONFIG_DIR` at a path that
does not exist) and git tracing, and sets `PATH` to root-owned
directories only, so the listing and the command do not use the PATH
the task sets.

The allowlist, the locks and the env are data in one place,
`capsule-git-config.edn`, checked against a Malli schema when it loads
(`capsule-config-rules`). The allowlist holds what `git clone` and the
bootstrap's `git config user.*` write: `core.repositoryformatversion`,
`core.filemode`, `core.bare`, `core.logallrefupdates`,
`remote.origin.url`, `remote.origin.fetch`, `user.email`, `user.name`,
and `branch.<name>.remote` and `branch.<name>.merge`. The system and
command scopes are not checked: the capsule runs as uid 1000 on a
read-only root, and the command scope is the executor's own env.

An OCI acquire also checks its paths before anything runs
(`path-roots/path-refusal`, from `launch/acquire-by-deadline`). Its
workdir, and the container path of each caller mount, read-only ones
included, must be one of the roots or under one: `:path-roots` in
`capsule-git-config.edn` (`/workspace`, `/tmp`, `/mnt`) and the
capsule's HOME. A path must be absolute, with no `.` or `..` segment
and no `:` or `,`, and is compared by segment, so `/workspace2` is not
under `/workspace`. Any other path is refused as
`:capsule-path-refused`, naming the path and the roots, and no runtime
command runs.

Main's PR #3379 refuses a token that is not a string. For a command
with `:git-credentials?`, `execute!` returns that `:git-token-invalid`
error first, before the listing runs (`refused-credential`). A command
whose token is accepted then gets the check.

This PR also takes out what the branch first added for the same path:
`sandbox.git-env/hook-free-env`, its tests and the task-image git
version guard. The release's `exec!` is back to main's.

## Motivation

Copilot's review of PR #3368 (thread 5055286457) pointed at the
release's credentialed capsule git commands. The first version of this
PR set `core.hooksPath=/dev/null` on them. This version checks the
workspace config in the executor, so every credentialed OCI command
gets the check, whichever caller runs it.

## Changes in Detail

| File | Change |
|------|--------|
| `runtime/capsule-git-config.edn` (new) | The allowlist, the trusted scopes, the locks, the protocols, the refused selector variables, the env, `PATH` included, and the path roots. |
| `runtime/oci_cli/capsule_config_rules.clj` (new) | Reads capsule-git-config.edn and checks it against its Malli schema (`checked`). |
| `runtime/oci_cli/capsule_config.clj` (new) | `listing-argv`, `parse-listing`, `version-argv`, `listing-opts`, `stopped-listing`, `git-version-failure`, `selector-env-failure`, `workspace-config-failure`, `locked-env`. |
| `runtime/oci_cli/path_roots.clj` (new) | `path-segments`, `under-a-root?` and `path-refusal`. |
| `runtime/oci_cli/launch.clj` | `acquire-by-deadline` returns `path-refusal`'s error before the body runs. |
| `runtime/oci_cli.clj` | `execute!` refuses a selector env, then checks the git version, then runs the listing and the check before a credentialed command, after #3379's token refusal. |
| `runtime/oci_cli/git_version.clj` | New `at-least?`; `below?` and it read the version through one private `version`. |
| `protocols/executor.clj` | `credentialed?`; `execute!`'s docstring names `:credential-env?`. |
| `runtime/oci_cli/git_credentials.clj` | `git-config-env` is public, for `lock-entries`. |
| `runtime/messages/en-US.edn` | Catalog text for each refusal. |
| `oci_cli_capsule_config_test.clj` (new) | The parse, the allowlist, the URL check, the locks and the wiring. |
| `oci_cli_path_roots_test.clj` (new) | Acquires with each refused path, through `acquire-environment!` on a stand-in runtime CLI. |
| `acquire_path_roots_integration_test.clj` (new, project test) | Acquires with each accepted path, the same way. |
| `oci_cli_test_support.clj` | `after-clean-listing` answers the git version read and the listing for tests of a credentialed command. |
| `oci_cli_test.clj`, `oci_cli_safe_workdir_test.clj`, `oci_cli_fake_runtime_test.clj` | See below. |
| `environment_deadline_integration_test.clj` (project test) | `execute-with-credentials` answers the listing. |
| `capsule_path_integration_test.clj` (new, project test) | On Podman, in each task image: a git placed first in the capsule's `PATH` is not run by the listing or by a credentialed command. |
| `release_executor/sandbox/git_env.clj`, `image_git_version_test.clj`, `hook_free_env_integration_test.clj` | Removed. |
| `release_executor/sandbox/commands.clj`, `sandbox_test.clj`, `core_pipeline_test.clj` | Back to main's. |

Tests of a credentialed command now answer the listing. These keep
their names because their only change is that wrap, or a recorded
remote in place of none: `execute-git-credentials-test`,
`execute-turns-git-tracing-off-for-a-callers-header-test`,
`credential-env-forces-git-trace-redaction-test`,
`credentialed-exec-overrides-keyword-keyed-trace-settings-test`,
`credentialed-exec-keeps-a-multi-line-container-git-config-test` and
`execute-with-credentials`.

These change what they assert, since the locks now come last, and take
the testing standard's names:

1. `test-a-callers-git-config-follows-the-credential-and-precedes-the-locks`
   (was `execute-git-credentials-keeps-callers-git-config-test`).
2. `test-a-numeric-git-config-count-is-read-as-its-text` (was
   `execute-reads-a-numeric-git-config-count-test`).
3. `test-the-credential-env-follows-the-containers-git-config` (was
   `credential-env-follows-the-containers-git-config-test`).
4. `test-a-callers-keyword-keyed-git-config-reaches-a-credentialed-command`
   (was `execute-git-credentials-keeps-keyword-keyed-git-config-test`).
5. `test-a-commands-own-git-config-follows-the-containers` keeps its
   name and gains a case for a credentialed command.

### Bounds

1. The worktree executor runs in unisolated host mode, on the user's
   own checkout, and is unchanged.
2. The Kubernetes executor is unchanged here. PR #3440 has it refuse a
   credentialed command.
3. The config check covers the commands run through `execute!`; the
   path check covers the OCI executor's acquire.

### Size

The PR has 1078 reportable lines, over the 600 budget. It had 577
before review. The fix for Copilot's thread 5058763981 added
`stopped-listing` and its tests (621). The fixes for threads
5059902830, 5059902858 and 5059902869, and the config's schema, added
92. The trusted `PATH` and its tests, for thread 5061819885, added 99.
The merge with main 20dee4998b added 3: `oci_cli_test_support.clj`
holds this PR's `after-clean-listing` and main's capture-limit helpers,
and `oci_cli_test.clj` refers to both. The git version check, for
thread 5071641626, added 101, 43 of them tests. The fixes for threads
5079096716 and 5079096652 took it to 1078; their commit counts 170, 90
of them tests.
It is one change: the config check, its locks, and a test for each
config it refuses, with the review fixes. Moving the tests or the review
fixes to another PR would leave this one's code untested or with the
findings open.

MINIFORGE_PR_BUDGET_OVERRIDE: a config check, a path check and their tests; review fixes and a merge took it to 1078.

## Testing Plan

Run with a temporary `MINIFORGE_HOME` and a CI-like git config
(`GIT_CONFIG_NOSYSTEM=1`, `GIT_CONFIG_GLOBAL` set to a file).

1. `oci-cli-capsule-config-test` (new): a cloned workspace's config
   passes. Each entry outside the allowlist, in each scope the capsule
   can write, is refused, naming its scope and key. No refusal holds a
   planted value. Origin missing, different or set twice is refused. A
   non-zero listing, a malformed one, no clone URL, a listing the
   deadline or an interrupt stopped, and a listing that did not run each
   give their result. The listing
   runs without the command's env. The locks come last, allow https
   alone, and allow an SSH or local clone's own transport. Through
   `execute!`: a refused config runs only the listing, with either
   flag; a clean one runs the command with the locks; a command with
   neither flag runs alone.
2. The changed tests above, and the rest of `oci-cli-test`,
   `oci-cli-safe-workdir-test`, `oci-cli-fake-runtime-test` and
   `environment-deadline-integration-test`.
3. Mutants, each must be caught: the allowlist open, the origin check
   off, every protocol allowed, the listing given the command's env, a
   timed-out listing refused, `execute!` never checking, and
   `credentialed?` reading only `:git-credentials?`.
4. clj-kondo reports nothing on the changed files, and
   `bb lint:stratum-files` passes on them.

Results on this PR's tree:

1. Items 1 and 2: 296 tests, 1089 assertions, 0 failures, 0 errors.
   Each `oci-cli-capsule-config-test` test takes 4 ms or less.
2. A first run, with two CPUs shown to the JVM, had one error, in main's
   unchanged `the-deadline-holds-without-a-writable-tmpdir-test`: its
   child had not written its pid file by the short deadline. With every
   CPU shown to the JVM, the run above passed.
3. Mutants, all caught. `credentialed?` reading only `:git-credentials?`:
   6 failures, on this tree. The other six ran on the tree that also holds
   PR #3440's changes, where the check's code and its test are
   the same: the allowlist open, 55 failures and 17 errors; the origin
   check off, 2; every protocol allowed, 3; the listing given the
   command's env, 2; a timed-out listing refused, 1; `execute!` never
   checking, 8.
4. clj-kondo: 0 errors, 0 warnings. `bb lint:stratum-files` passes and
   changes no file.
5. After the merge of main f1f06d68fb, which brought #3379's token
   refusal: the namespaces of items 1 and 2 ran 297 tests and 1092
   assertions. Two failed, both in main's
   `a-sleep-without-fractions-rounds-up-to-whole-seconds-test`: with two
   CPUs shown to the JVM, the host's 1000 ms bound stopped the
   supervised command first. With every CPU shown,
   `environment-deadline-integration-test` ran 24 tests and 72
   assertions with 0 failures. A mutant that runs the listing before
   the token refusal failed 1 assertion, in #3379's
   `test-a-refused-token-fails-a-credentialed-command-before-it-runs`.

### Acquire paths and a key's userinfo

Copilot's review of 956ef63a6b:

1. Thread 5079096716: a refused key that holds a URL, such as
   `credential.https://user:secret@example.test.helper`, is named with
   its userinfo replaced by `***`, in `:findings` and the message.
2. Thread 5079096652: an acquire's workdir and caller mount paths must
   be under the path roots, as the Overview says.

Tests:

1. `test-a-refused-key-names-its-url-without-the-userinfo` (new,
   `oci-cli-capsule-config-test`): the key above is refused, named
   `credential.https://***@example.test.helper` in the finding and the
   message, and `secret` is nowhere in the result.
2. Through `acquire-environment!` on a stand-in runtime CLI, in
   `oci-cli-path-roots-test` (new) unless named otherwise:
   1. `test-a-workdir-under-no-root-launches-nothing`: the workdirs
      `/usr/local/bin`, `/usr/local`, `/usr/bin/x`, `/etc`, `/usr/lib`,
      `/`, a relative one, `/workspace/../etc`, `/workspace/./sub`,
      `/workspace2`, one with `:` and one with `,` are each refused,
      with the catalog text, and no runtime command runs.
   2. `test-a-caller-mount-under-no-root-launches-nothing`: a trusted
      writable mount at `/bin` and a read-only one at `/usr/local/bin`
      are each refused, and no runtime command runs.
   3. `test-a-path-under-a-root-goes-on-to-the-runtime`, in the project
      test `acquire-path-roots-integration-test` (new): `/workspace`,
      `/workspace//sub/`, `/tmp`, no workdir, and a mount under `/mnt`
      reach the runtime.
   4. `test-a-root-matches-whole-segments`: `/workspace2` and `/` are
      not under `/workspace`.

Results: `oci-cli-test` 80, `oci-cli-security-gate-test` 37,
`executor-test` 26, `environment-deadline-integration-test` 24,
`oci-cli-capsule-config-test` 22, `oci-cli-image-test` 20,
`host-git-guard-test` 18, `capsule-merge-test` 15,
`oci-cli-fake-runtime-test` 9, `session-mount-test` 7,
`oci-cli-path-roots-test` 4, `oci-cli-safe-workdir-test` 3,
`oci-cli-git-version-test` 2 and `capsule-path-integration-test` 1 ran
268 tests and 1545 assertions, with 0 failures and 0 errors, every CPU
shown to the JVM. The accepted-path test took 1219 ms, warm best of
three, so it moved to the project test above. After the move,
`oci-cli-path-roots-test` 3, `acquire-path-roots-integration-test` 1
and `oci-cli-capsule-config-test` 22 ran 26 tests and 245 assertions,
0 failures, 0 errors. Warm best of three: the project test 1260 ms,
the workdir test 9 ms, the others 2 ms or less. Mutants, each caught
and restored: the redaction dropped, 3 failures in the key test; the
root compared as a string prefix, 4 in the workdir and segment tests;
the mount check dropped, 6 in the mount test; the `..` check dropped,
3 in the workdir test; every path refused, 10 in the project test.

### The git version

Copilot's review of eb598a7288:

1. Thread 5071641626: each credentialed `execute!` reads the capsule's
   git version before the listing and refuses the command below 2.31,
   or when the version cannot be read. An exec with no credential runs
   no version read.

Tests, in `oci-cli-capsule-config-test`:

1. `test-a-credentialed-command-runs-only-on-git-2-31-or-newer` (new):
   git 2.30.9 with either flag is refused as `:git-too-old`; output
   with no version and a non-zero exit as `:git-version-unreadable`; a
   read that did not run gives its error; a read the deadline stopped
   gives that stop with none of its output. In each, only the read
   ran. Git 2.31.0 goes on to the listing and the command.
2. The tests through `execute!` expect the version read before the
   listing, with the listing's opts.

Results: `oci-cli-test` 80, `oci-cli-security-gate-test` 37,
`executor-test` 26, `environment-deadline-integration-test` 24,
`oci-cli-capsule-config-test` 21, `capsule-merge-test` 15,
`oci-cli-fake-runtime-test` 9, `oci-cli-safe-workdir-test` 3,
`oci-cli-git-version-test` 2 and `capsule-path-integration-test` 1 ran
218 tests and 1097 assertions, with 0 failures and 0 errors. The new
test takes 1 ms. Five mutants were each caught and restored: the
version check dropped, the comparison flipped, an unreadable version
passed, a non-zero version exit passed, and a stopped version read
refused as unreadable.

### Three more locks

`capsule-git-config.edn`'s `:locks` gain `core.fsmonitor` false,
`diff.ignoreSubmodules` all and `status.submoduleSummary` false.
`test-a-credentialed-command-runs-with-fsmonitor-and-submodule-status-off`
(new, `oci-cli-capsule-config-test`) checks that a credentialed
command's locked env sets all three.

Results: `oci-cli-capsule-config-test`, `oci-cli-test` and
`oci-cli-fake-runtime-test` ran 100 tests and 447 assertions, 0
failures, 0 errors; the new test takes under 1 ms. A mutant that drops
each of the three locks from the file failed the new test once each.

### A stopped listing

`capsule-config/stopped-listing` (new) gives what `execute!` returns
when the call's deadline or an interrupt stopped the listing: the exit
code with empty stdout and stderr, and `:timed-out? true` when the
deadline stopped it. `workspace-config-failure` checks it before any
refusal. Before this change, a timed-out listing lost `:timed-out?`,
and an interrupted one (exit 130) was refused as `:unreadable`, so
`sandbox/commands.clj` could not mark it `:interrupted?`. The
listing's stdout, stderr and `:captured` are not kept.

Tests, in `oci-cli-capsule-config-test`:

1. `test-a-stopped-listing-returns-the-stop-without-its-output` (new):
   a timed-out listing gives exit 124 and `:timed-out?`, an interrupted
   one exit 130, neither with a planted value; a timed-out listing with
   no recorded clone URL gives the stop.
2. `test-a-stopped-listing-stops-the-credentialed-command` (new): through
   `execute!`, each stop is returned and only the listing runs.
3. `test-a-listing-that-cannot-be-read-refuses-the-command`: its timeout
   case now checks that exit 124 without the marker is refused as
   `:unreadable`.

Results: `oci-cli-capsule-config-test` (13 tests), `oci-cli-test` (80),
`oci-cli-safe-workdir-test` (3), `oci-cli-fake-runtime-test` (9) and the
release's `sandbox-test` (46) ran 151 tests and 609 assertions, 0
failures, 0 errors. Each `oci-cli-capsule-config-test` test takes 2 ms or
less. Mutants, each caught: the marker dropped, 3 failures; the
interrupt stop dropped, 3; the timeout read from the exit code alone, 1.

After the merge of main 730ebcdb06, with every CPU shown to the JVM:
those five namespaces plus `capsule-merge-test`, `core-pipeline-test`,
`core-sandbox-test`, `pr-body-test`,
`environment-deadline-integration-test` and
`kubernetes-job-creation-test` ran 301 tests and 1246 assertions, 0
failures, 0 errors.

### ssh, selector variables, other protocols, and the schema

Copilot's review of 9e64acb0e0, and a rules review against
`config-as-data`:

1. Thread 5059902830: `capsule-git-config.edn`'s `:env` sets
   `GIT_SSH_COMMAND` to `ssh -F /dev/null`, for the listing and the
   command. With `-F`, ssh reads no user or system config file. The
   value is merged after the caller's env, and git prefers it to
   `core.sshCommand`.
2. Thread 5059902858: `:selector-env` lists `GIT_DIR`,
   `GIT_COMMON_DIR` and `GIT_CONFIG_SYSTEM`. Each makes git read another
   repository's config, or another system config, than the listing
   checks. `selector-env-failure` refuses a credentialed command whose
   env sets one, before the listing, as `:workspace-config-refused` with
   `:reason :selector-env`. The error names the variables, not their
   values. `GIT_CONFIG_PARAMETERS` and the `GIT_CONFIG_*` entries are
   command scope, which the check trusts as the caller's own;
   `GIT_CONFIG_NOSYSTEM` only drops the system config.
3. Thread 5059902869: `lock-entries` also emits protocol.<name>.allow
   for the clone URL's own protocol when `:protocols` does not list it,
   so an `ftp://` clone gets `protocol.ftp.allow` always. `url-protocol`
   read a remote-helper address, `<helper>::<address>`, as ssh, since
   its scp-like branch matched `<helper>:`. It now gives the helper's
   name, which is the name git checks.
4. `config-as-data` requires a schema for each EDN config.
   `capsule-config-rules` reads the file through
   `config/load-config-resource` and checks it against a closed Malli
   map; a mismatch throws, naming the resource. `capsule_config.clj`
   would use four layers with the loader in it (SL003), so the loader
   is its own namespace.

Checked by hand:

1. In both task images, as uid 1000 with a `~/.ssh/config` whose
   `ProxyCommand` writes its env, `git ls-remote ssh://127.0.0.1:1/x`
   with `GH_TOKEN` set ran it under plain ssh, and did not run it with
   `GIT_SSH_COMMAND="ssh -F /dev/null"`.
2. With git 2.54 and `protocol.allow=never`, `git ls-remote` of an
   `ftp://` and a `persistent-https::` address stopped at "transport
   not allowed" with the old entries, and passed the protocol check with
   the new ones.

Tests, in `oci-cli-capsule-config-test`:

1. `test-the-packaged-config-is-checked-against-its-schema` (new): the
   packaged file loads; one missing a rule, or with a misspelled key,
   throws.
2. `test-a-remote-helper-address-takes-the-helper-s-protocol` (new).
3. `test-an-env-that-selects-another-repository-is-refused` (new): each
   variable refused, named, its value not held; an env with none passes.
4. `test-a-clone-protocol-the-file-does-not-list-stays-allowed` (new):
   an `ftp://` and a helper clone get their protocol, and ssh stays
   never.
5. `test-a-credentialed-command-runs-ssh-with-no-config-file` (new): a
   caller's `GIT_SSH_COMMAND` is replaced.
6. `test-a-selector-env-stops-the-command-before-the-listing` (new):
   through `execute!`, neither the listing nor the command runs.

Results, after the merge of main 4aedcdd063 (#3332 and #3449), with
every CPU shown to the JVM and podman on PATH:
`oci-cli-capsule-config-test` (19 tests), `oci-cli-test` (80),
`oci-cli-safe-workdir-test` (3), `oci-cli-fake-runtime-test` (9),
`oci-cli-security-gate-test` (37), `session-mount-test` (7),
`environment-deadline-integration-test` (24),
`keep-alive-path-integration-test` (1),
`task-image-healthcheck-integration-test` (1), and the release's
`sandbox-test` (46), `git-test` (31) and `pr-lookup-test` (4) ran 262
tests and 1276 assertions, 0 failures, 0 errors. Each
`oci-cli-capsule-config-test` test takes 1 ms or less. Mutants, each
caught: no `GIT_SSH_COMMAND` in the file, 1 failure;
`selector-env-failure` finding nothing, 11; no entry for the clone's
own protocol, 2; no helper branch in `url-protocol`, 4; no schema
check, 2.

The merge of main conflicted in `oci_cli.clj`'s ns: #3332 drops
`with-acquisition-timeout` from the acquisition refer, and this PR adds
the capsule-config refer. The merge keeps both changes.

### The trusted PATH

Copilot's review of 505ea25897:

1. Thread 5061819885: `capsule-git-config.edn`'s `:env` sets `PATH` to
   `/usr/local/sbin:/usr/local/bin:/usr/sbin:/usr/bin:/sbin:/bin`, for
   the listing and the credentialed command. Both run under the
   in-container supervisor, so its `sh` is found there too, as are git,
   ssh (through `GIT_SSH_COMMAND`) and gh. The value is merged after the
   caller's env, and the exec's env sets it over the capsule's own.

Checked by hand, in both task images as uid 1000: each of those
directories that exists is root-owned and not writable, and so are
`sh`, `git`, `ssh` and `gh` as they resolve (`gh` is only in
task-runner-clojure, at `/usr/local/bin/gh`). task-runner has no
`/usr/local/sbin`, and `/usr/local` is not writable. The images' own
`PATH` also names `/opt/miniforge/bin` and, in task-runner-clojure,
`/opt/java/openjdk/bin`; both are root-owned and not writable, and the
trusted `PATH` leaves them out, since none of these programs is there.
An image that keeps git, ssh or gh only outside these directories
cannot run a credentialed command.

Tests:

1. `test-the-listing-and-a-credentialed-command-find-programs-only-on-the-trusted-path`
   (new, `oci-cli-capsule-config-test`): a command env whose `PATH`
   starts with a workspace directory still gives the listing and the
   command the trusted `PATH`.
2. `test-a-git-planted-first-in-the-capsule-path-is-never-run` (new,
   project test): on Podman, in each task image, a capsule whose `PATH`
   starts with a directory holding a git that prints a clean listing.
   A credentialed command in a clean workspace runs with the image's
   git, and one in a workspace that sets `core.hooksPath` is refused;
   that git never runs.
3. Mutant: no `PATH` in the file.
4. `test-the-credential-env-follows-the-containers-git-config`
   (`oci-cli-test`) now expects the rules' `PATH` in the credentialed
   command's env, not the container's.

Results: `oci-cli-test` 80, `release-executor.sandbox-test` 46,
`oci-cli-security-gate-test` 37, `release-executor.git-test` 31,
`environment-deadline-integration-test` 24,
`oci-cli-capsule-config-test` 20, `oci-cli-fake-runtime-test` 9,
`session-mount-test` 7, `release-executor.pr-lookup-test` 4,
`oci-cli-safe-workdir-test` 3, `task-image-healthcheck-integration-test`
1, `keep-alive-path-integration-test` 1 and
`capsule-path-integration-test` 1: 264 tests, 0 failures, 0 errors,
with `oci-cli-test` run again after item 4's change (80 tests, 278
assertions). The first run failed item 4's test once, on the `PATH`
it asserted was absent. The Podman test takes 6548 ms over both images
and leaves no `mf-capsule-path-` container; the unit test under 1 ms.
The mutant was caught by both new tests, 8 failures.

On the merge with main 20dee4998b: `oci-cli-test` 80,
`release-executor.sandbox-test` 48, `oci-cli-security-gate-test` 37,
`release-executor.git-test` 32, `environment-deadline-integration-test`
24, `oci-cli-capsule-config-test` 20, `oci-cli-fake-runtime-test` 9,
`session-mount-test` 7, `release-executor.pr-lookup-test` 6,
`oci-cli-safe-workdir-test` 3, `keep-alive-path-integration-test` 1 and
`task-image-healthcheck-integration-test` 1: 268 tests, 1333
assertions, 0 failures, 0 errors. No test in this set needs a task
image.

## Deployment Plan

No configuration change. A credentialed command in an OCI capsule now
runs only after its workspace config passes the check.

## Related Issues/PRs

1. PR #3368: Copilot's thread 5055286457 on it.
2. PR #3440, branch `fix/release-credential-env`, stacked on this one:
   the release sets `:credential-env?`, and the Kubernetes executor
   refuses a credentialed command.
3. PR #3444, branch `fix/capsule-persist-config-check`, stacked on
   PR #3440: the dag executor's persist and restore run their
   credentialed git through the same config check, from one shared
   helper.
4. PR #3405, merged: the Kubernetes executor refuses a task with a
   repository to clone. PR #3440 also changes `kubernetes.clj` and the
   runtime catalog, and keeps both refusals and both catalog entries.
5. PR #3379, merged and merged here from main: a refused git token
   fails the command before any git command runs.

## Checklist

1. [x] Apache header on the new Clojure files.
2. [x] Catalog text for each refusal.
3. [x] stratum-lint passes on the changed files without warn mode.
4. [x] The new component tests take under 100 ms; the accepted-path
   acquire test, 1260 ms, is a project test.
5. [x] Results recorded above.
