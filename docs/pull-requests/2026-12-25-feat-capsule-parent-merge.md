<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# feat(dag-executor): merge a task's parent branches inside its capsule

## Overview

A governed capsule's workspace bootstrap can now merge a DAG task's parent branches. env-config's
`:workspace/merge-parents` lists every parent in order as `{:branch :commit-sha}`, the commit that parent's task
pushed. The clone checks out the first parent, as `:branch`. `capsule-merge/merge-parents!` checks that each
parent is at its commit, then merges the other parents' commits into the workspace, in the capsule, with no
credential. The workspace's base commit is then the merge commit.

Nothing calls this yet. A second PR, in `workflow`, passes the parents for a governed task with more than one
parent. Until then, such a task still stops with `branch-unresolvable` (#3351's known limit).

## Motivation

The DAG's merge of several parents (`dag_merge*.clj` in `workflow`) runs on the host. It reads each parent's
branch from the host repository, merges them in a temporary host worktree, and on a conflict runs an
implementer agent in that worktree. In governed mode the parents' work exists only on the remote, pushed from
their capsules, so the host has no such branches. And the host must not handle content a capsule made:

1. Host hooks. The host merge runs `git -C <host repo>` with the operator's git config. `worktree add` runs the
   host's post-checkout hook and `merge --no-verify` still runs post-merge (`--no-verify` skips only
   pre-merge-commit and commit-msg), so the operator's hook programs run over the capsule-made tree.
2. In-tree attributes. A `.gitattributes` file in that tree picks which merge driver, filter (smudge and clean)
   and diff driver git uses for each path. The programs behind those names come from the host's git config, such
   as a git-lfs filter, which fetches objects over the network. So content a capsule wrote chooses which
   host-configured programs run on the host.

In the capsule, neither applies. The task images (`Dockerfile.task-runner`, `Dockerfile.task-runner-clojure`) set
only `user.email`, `user.name` and `init.defaultBranch`, and install no git-lfs. So `.gitattributes` can pick only
git's built-in drivers. The merge also turns hooks off.

## Changes in Detail

1. New `oci_cli/capsule_merge.clj`, `merge-parents!`, in this order:
   1. Refuse, before any command runs, a list it cannot use: a value that is not a list (a keyword, a number, a
      string, or a set or map, which has no order), fewer than two parents, an entry that is not a map, a branch
      that is not a plain name (git's ref-name rules: no `~`, `^`, `:`, `@{`, `..`, leading `-` or `/`, trailing `/`,
      `.` or
      `.lock`, space or control character, and no component that starts with `.` or ends in `.lock`; not `HEAD`
      or `@`, which would name the remote's default branch), a commit that is not a full id, or a first parent
      that is not the checked-out `:branch`. The error is `:merge-parent-invalid`, and none of these throws.
      `valid-parent?` checks for a map before it destructures the entry. Destructuring reads a seq of keys and
      values as a map, so `(:branch "b" :commit-sha "<id>")` used to pass, with nil read back as its branch and
      commit, and a seq of odd length threw.
   2. Check the capsule's git. `git --version` older than 2.33 is `:merge-git-too-old`, which names the version.
      git accepts `-s ort` from 2.30 (`all_strategy[]` in `builtin/merge.c` at v2.30.0), but 2.33 is the release
      that declared ort ready for general use, and the host's merge uses ort too. Output it cannot parse passes,
      as the credential check's does; git's own merge then fails closed. The 2.33 floor sits beside the 2.31
      credential floor in the new `oci_cli/git_version.clj` (`floors`), whose parser `credential-git-check` now
      uses as well. The check runs before every merge, with or without a credential: bootstrap checks git's
      version only when it has a credential.
   3. Check each parent's commit: the first against the workspace's HEAD, the rest against
      `refs/remotes/origin/<branch>`. The clone fetched every branch: it has `--branch` but no `--depth` or
      `--single-branch`, so no fetch and no credential are needed. A parent with no ref is
      `:merge-parent-unresolvable`. A parent at another commit, as when its task's last push failed after an
      earlier one landed, is `:merge-parent-stale`, which names the branch and both commits. A ref counts as
      absent only when `rev-parse --verify --quiet` exits 1 with nothing on stderr. Any other failure of a check,
      such as an exec into a stopped container (exit 125) or one cut off at its deadline, is
      `:merge-parent-check-failed`. It carries the command, the exit code and the stderr, with credentials masked
      by `container/sanitize-token`, which is now public. In each case nothing is merged.
   4. Merge those commits: ort for one other parent, octopus for more. It runs `git -c core.hooksPath=/dev/null
      merge` with the host merge's pinned flags (`--no-edit --no-gpg-sign --no-verify --no-ff`) and
      `--no-verify-signatures`. The env is `LC_ALL=C`, so git's messages are in English, and no credential is
      passed. The commit message is `:workspace/merge-message` and a line naming each parent and its commit.
   5. Map a failed merge to an error. These cases were checked against git 2.54 output:
      1. Unmerged index entries (`ls-files --unmerged -z`): `:merge-conflict`, with the paths in
         `:merge/conflicts`. This covers ort and an octopus conflict on its last head.
      2. Octopus with no unmerged entries and "Automated merge did not work": `:merge-conflict`. When a head
         before the last conflicts, octopus exits 2 and leaves no unmerged entries. The paths come from its
         "ERROR: content conflict in" lines.
      3. "refusing to merge unrelated histories": `:merge-unrelated-histories`.
      4. Anything else: `:merge-failed`, with git's exit code and output.

      Each error carries the merge's output with credentials masked (`sanitize-token`), as a check's stderr is. A
      merge exec into a stopped container returns the runtime's diagnostic, which can name the credential. The
      error is still read from the output as git gave it.
2. `capsule_git.clj`, `bootstrap-workspace!`: runs `merge-parents!` after the clone and the `--local` `user.email`
   and `user.name` config, so the merge commit's author and committer are the workspace's own identity. It passes
   the branch the clone checked out, `main` when `:branch` is not given, as the merge's first parent. It then
   reads `:base-sha`, which is the merge commit, and returns `:merged-parents`. Parents with no `repo-url` to
   clone are `:merge-parents-without-repo`, not the no-op a workspace with nothing to clone gets. On any error,
   acquisition removes the container, as it does for every bootstrap failure (`removing-unless-ok`). The clone
   and the two identity commands run before the parent list is checked. They use no parent value, only
   `:branch`. Whether parents were given at all is `capsule-merge/parents-given?`: any value but nil or an empty
   list, so a value that is not a list is refused rather than skipped or thrown on. The error data carries the
   value as given.
3. `kubernetes.clj`, `acquire-environment!`: its Job does not merge parents, so a task with
   `:workspace/merge-parents` is refused with `:merge-parents-unsupported`, before any call to the cluster. It is
   not run on one parent. It uses `parents-given?` too.
4. Messages for each error and for the commit message are in the runtime catalog (`runtime/messages/en-US.edn`).

## Testing Plan

1. JVM, `components/dag-executor`, new `capsule_merge_test`, with a stubbed `exec-in-container` that records
   each command and its options:
   1. Two parents: ort, hooks off, the pinned flags, the second parent's commit, a message naming both parents,
      and `LC_ALL=C` as the only env on every command.
   2. Three parents: octopus, with both other commits.
   3. No parents: nothing runs.
   4. Each list it cannot use is refused with no command run: a keyword, a number, a string, a map and a set as
      the list; one parent; a first parent that is not `:branch`; a parent that is not a map, including a seq of
      keys and values, one of odd length, and a seq holding a map; 18 bad branch names and 6 bad commit ids.
   5. A parent with no ref is unresolvable. The error names it, and nothing is merged.
   6. A parent at another commit, and a checked-out first parent at another commit: each is stale. The error
      names the branch and both commits, and nothing is merged.
   7. A git older than 2.33 is refused naming its version, and no other command runs; 2.33, a newer git, and
      output that is not a version merge. A `git --version`, a rev-parse of HEAD or of a parent that fails as a
      stopped container does, and a rev-parse that exits 1 with stderr are each `:merge-parent-check-failed` with
      the command, exit and masked stderr, and nothing is merged.
   8. Seven git outcomes, each with its error and conflict paths. They include octopus with no unmerged entries,
      and octopus's failure text under a single-parent merge, which stays `:merge-failed`. A merge that fails as an
      exec into a stopped container does, its diagnostic naming a credential: `:merge-failed`, its output kept with
      the credential masked.
   9. Bootstrap: the clone has no `--depth`, `--single-branch`, `--shallow-*` or `--filter`. The merge runs after
      the clone and both identity commands. `:base-sha` is the merge commit. A conflict comes back as the
      bootstrap's error. Parents with no `repo-url`, or a value that is not a list, are an error carrying the
      value and run nothing. With no `:branch`, the merge
      takes the clone's default, `main`, as its first parent.
2. `kubernetes_job_creation_test`: a task with parents to merge, or a value that is not a list, is refused before
   any provider call.
3. New `oci_cli_git_version_test`: git just below each floor is below it and git at it is not; output that is not
   a version is not below; `credential-git-check` passes 2.31.0 and refuses 2.30.9.
4. The existing namespaces that drive bootstrap and acquisition: `oci_cli_test`, `oci_cli_security_gate_test`
   (which covers removing the container when bootstrap fails), `oci_cli_fake_runtime_test` and
   `oci_cli_container_test`. Results are under Results below.
5. stratum-lint check, then `--fix` on a copy: no finding, and `--fix` changes nothing. clj-kondo: no error or
   warning.

### Results

1. `capsule_merge_test`, `kubernetes_job_creation_test`, `oci_cli_test`, `oci_cli_security_gate_test`,
   `oci_cli_fake_runtime_test` and `oci_cli_container_test`: 134 tests, 673 assertions, no failure. The slowest
   test in these namespaces is an existing Kubernetes one at 24.4 ms, warm; each new test is under 20 ms.
2. Mutants, each run against `capsule_merge_test` and `kubernetes_job_creation_test` (20 tests), and each fails
   tests:
   1. The stale check removed: 6 failures and 2 errors.
   2. Octopus with no unmerged entries not treated as a conflict: 2 failures.
   3. The merge run before the identity commands: 1 failure.
   4. The Kubernetes refusal removed: 1 error.
   5. A `--single-branch` clone: 1 failure.
   6. `HEAD` and `@` accepted as branches: 4 failures, out of 21 tests after the review fixes.
   7. The component rules (a leading `.`, a `.lock` component) dropped: 8 failures.
   8. Bootstrap passing the original env-config, not the cloned branch, to the merge: 2 failures.
3. stratum-lint and clj-kondo: as in item 5 above. The pre-commit hook passed on each of the three commits.
4. After the review of a940a034d:
   1. `capsule_merge_test` and `oci_cli_git_version_test`: 15 tests, 156 assertions, no failure. With the
      namespaces in item 4 and `kubernetes_job_creation_test`: 138 tests, 716 assertions, no failure. Each
      `capsule_merge_test` test is under 16 ms, warm.
   2. Mutants, each run against the two namespaces (15 tests), and each fails tests:
      1. No version check before the merge: 8 failures and 1 error.
      2. A merge floor of 2.32: 4 failures.
      3. The credential check reading the merge floor: 1 failure.
      4. Every failed rev-parse read as a missing ref: 12 failures and 3 errors.
      5. A missing ref on exit 1 whatever its stderr: 4 failures and 1 error.
      6. The stderr not masked: 3 failures.
      7. A `git --version` that fails to run let through: 5 failures and 1 error.
   3. stratum-lint check, then `--fix` on a copy: no finding in the source; the new test namespace takes its
      layer 1 label. clj-kondo: no error or warning.

5. After Copilot's overview of b95aefd25e:
   1. `capsule_merge_test`, `kubernetes_job_creation_test`, `oci_cli_test`, `oci_cli_security_gate_test`,
      `oci_cli_fake_runtime_test`, `oci_cli_container_test` and `oci_cli_git_version_test`: 138 tests, 736
      assertions, no failure. The refusal test, with its new cases, takes 31.5 ms, warm; the Kubernetes refusal
      test 19.0 ms.
   2. Mutants, each run against `capsule_merge_test` and `kubernetes_job_creation_test` (13 tests), and each fails
      tests:
      1. `valid-parent?` destructuring before its `map?` check: 2 failures and 1 error.
      2. No `sequential?` check on the list: 1 error.
   3. stratum-lint check, then `--fix` on a copy: no finding. clj-kondo: no error or warning.

6. After Copilot's review of a13410aadc (a failed merge's output was not masked):
   1. `capsule_merge_test` and `oci_cli_test`: 89 tests, 431 assertions, no failure. The new masking test takes
      0.4 ms, warm; every `capsule_merge_test` test is under 20 ms.
   2. Mutant, run against `capsule_merge_test` (14 tests): the merge failure's output not masked, 2 failures.
   3. stratum-lint check, then `--fix` on a copy: no finding. clj-kondo: no error or warning.

## Size

MINIFORGE_PR_BUDGET_OVERRIDE: 621/600 reportable lines. The PR was at 585 when Copilot's overview of b95aefd25e
said that merge parents in another shape could throw or reach container commands instead of being refused. The
trace confirmed it in this PR's own validation: a value that is not a list, or an entry that is a seq of odd length,
threw; an entry that is a seq of keys and values passed, and its nil branch reached a `git rev-parse` in the
capsule. The fix and its test cases are the 24 lines over 585. Copilot's review of a13410aadc then found that a
failed merge's output reached the error unmasked; masking it, with its test, is the 12 lines over 609. Both change
code this PR adds, so they land with it.

## Deployment Plan

No behaviour change until the workflow passes `:workspace/merge-parents`. With none, bootstrap runs the same
commands as before, and the Kubernetes executor's checks are unchanged.

## Related Issues/PRs

1. #3351 passes a governed run's execution mode, executor and repository to each DAG task, and states the
   multi-parent limit this work removes.
2. The next PR, in `workflow`, passes each governed multi-parent task's parents with the commit each pushed, and
   maps these errors to the DAG's multi-parent anomalies. Before it, another PR makes a governed task whose work
   is not on the remote at its end fail rather than report done.

## Checklist

- [x] The merge runs in the capsule, with hooks off and no credential
- [x] Each parent is checked against the commit its task pushed before anything is merged
- [x] An octopus conflict with no unmerged entries is a conflict, not a generic failure
- [x] The merge commit takes the identity bootstrap sets
- [x] Kubernetes refuses a task it cannot merge for
- [x] A failed merge's output is kept with credentials masked
- [ ] Every Copilot finding fixed or answered
