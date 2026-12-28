<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# fix(repo-index): the scanner's git clears every repository variable and reads no replacement objects

## Overview

repo-index's scanner runs `git ls-tree HEAD` and `git rev-parse HEAD^{tree}` to list a checkout's files. It cleared
only GIT_DIR, GIT_WORK_TREE and GIT_INDEX_FILE from the environment git starts from, and git read replacement
objects. The scanner now clears all 16 repository variables and runs both commands with `--no-replace-objects`.
The list comes from a new leaf component, `git-env`, which release-executor now uses for the same list.

## Motivation

1. A git hook exports repository variables. A git that inherits GIT_COMMON_DIR or GIT_OBJECT_DIRECTORY reads
   another repository's refs or objects, so the scan lists that repository's tree or fails. The scanner cleared 3
   of the 16 names (`git rev-parse --local-env-vars` prints 15 on a current git; git 2.11 through 2.39 also list
   GIT_INTERNAL_SUPER_PREFIX).
2. A `refs/replace` ref makes git read another commit's objects for an id, so the scan listed the replacement's
   tree under HEAD's id. An inherited GIT_REPLACE_REF_BASE moves the namespace git reads replacements from.
3. The review of #3365, which refuses a host worktree with a replacement ref before it builds a governed run's
   context pack, asked for this fix in repo-index (threads PRRT_kwDOQ8eOgc7JKi0j and PRRT_kwDOQ8eOgc7JKi1r). Both
   gaps are on main.
4. repo-index does not depend on release-executor, which holds the full list. A leaf component with no
   dependencies gives every brick the same list; a second PR moves the other copies to it.

## Changes in Detail

The first commit moves the list and changes no behavior. The second is the fix.

1. New component `components/git-env`, with no dependencies:
   1. `interface.clj`: `repository-env-vars`, the 16 names, moved from `release-executor.shell` with their
      docstring, and `without-repository-env`, which returns an environment (a map, or `System/getenv`) as a map
      without them. Its namespace, `ai.miniforge.git-env.interface`, is its own. API surface class 1 (internal
      domain boundary, rule API-001), as its namespace docstring says: it is pure data and a pure function for
      bricks of this workspace, with no wire format.
   2. `core.clj` holds the list and the function; `interface.clj` holds their contract docstrings and passes
      through to `core`, as `languages/clojure`'s interface pattern requires (no implementation in
      `interface.clj`). This split came after Copilot's review of 55fb338ed2 (thread PRRT_kwDOQ8eOgc7JY7Xv).
   3. `interface_test.clj` (below).
2. `release-executor`: `shell.clj` drops its `repository-env-vars` and `without-repository-env` and calls
   `git-env/without-repository-env`. `interface.clj` re-exports git-env's two definitions under the same names,
   so its callers are unchanged. `deps.edn` gains git-env. `git_env_test.clj` and
   `projects/miniforge/test/.../release_executor/push_objects_integration_test.clj`, which called
   `shell/without-repository-env`, call git-env's function. The stratum autofix moved `local-git-env` from layer 2
   to layer 1: the function it calls is no longer in the file.
3. Wiring: the root `deps.edn` (dev and test paths, and both local-deps lists), the `deps.edn` of
   `projects/miniforge`, `projects/miniforge-core` and `projects/miniforge-tui`, and `bb.edn`'s `miniforge` task,
   whose paths load release-executor and repo-index under babashka.
4. `repo-index`, the fix: `scanner_git.clj`'s `run-git-command` starts git from `process-env` without
   `git-env/repository-env-vars`, and puts `--no-replace-objects` before every command's arguments. `process-env`
   (layer 0, new) is `System/getenv`, a function so tests can supply one. `blob-entries` and `tree-sha` pass
   their arguments without the leading `git`. `deps.edn` gains git-env. The stratum autofix moved
   `run-git-command` to layer 1, since it calls `process-env`, and `blob-entries` and `tree-sha` to layer 2. Its
   `try`/`catch Exception` is main's, moved with it.
5. With a replacement ref for HEAD, the scan now lists HEAD's own tree, which is what a checkout made before the
   ref existed holds. A checkout made while the replacement was active holds the replacement's files instead;
   the scan reads those files' line counts from disk under HEAD's paths.
6. After Copilot's review on #3365 (thread PRRT_kwDOQ8eOgc7JX8lC): `scan` read `HEAD^{tree}` and then listed
   `HEAD` in a second git command. A HEAD that moved between them, and back before a caller checked it again,
   gave an index whose files came from another tree than the id it records. `blob-entries` now takes the tree
   id and lists that tree (`git ls-tree -r -z --long <tree>`), and `scan` passes it the id `tree-sha` read.

## Testing Plan

1. `components/git-env` `interface_test`:
   1. Every name the installed git prints for `git rev-parse --local-env-vars` is in the list, and the list has
      16 distinct names.
   2. `without-repository-env`, given every listed variable plus PATH, GIT_SSH_COMMAND, GIT_CONFIG_GLOBAL and
      GIT_AUTHOR_NAME, keeps the four, from a map and from a `java.util.Map`.
2. New `projects/miniforge/test/ai/miniforge/repo_index/scanner_git_env_integration_test.clj`, with real git in
   temp repositories made with `init --template=`, hooks off, deleted after:
   1. With GIT_DIR, GIT_COMMON_DIR or GIT_OBJECT_DIRECTORY naming another repository in the scanner's
      environment: the index lists the given repository's files and tree.
   2. With a `refs/replace` ref for HEAD, which a plain `git ls-tree HEAD` follows: the index lists HEAD's own
      files. With that ref under `refs/other/` and GIT_REPLACE_REF_BASE=refs/other/ inherited: the same.
   3. With HEAD checked out to another commit right after `tree-sha` reads its id: the index records that id
      and lists that tree's files, not the new HEAD's.
3. Mutants, each run against both new test namespaces:
   1. R1: the scanner clears only the three names it cleared before.
   2. R2: no `--no-replace-objects`.
   3. R3: both.
   4. G1: the list without GIT_COMMON_DIR.
   5. T1: `blob-entries` lists `HEAD` again, not the tree it is given.
4. The tests of the bricks that use the list: release-executor's 19 namespaces and its
   `push-objects-integration-test`, repo-index's 6, pr-lifecycle's fix-loop, bounded-git and policy-eval-responder
   tests, phase-software-factory's release-scan-git-env, task-base and release-resume-base tests, and the cli base's
   rule-source and catalog publication tests, which reach the list through release-executor's interface. git-env,
   repo-index and release-executor also run on their own component classpaths, since their `deps.edn` files
   changed.
5. `bb check:bb-classpaths`, which loads the entry namespaces of every bb task that declares paths.
6. `poly check`, stratum-lint, clj-kondo.

### Results

On main ddba4adb29 with this change:

1. All of the above in one JVM: 549 tests, 13,069 assertions, 0 failures.
2. On their own classpaths (`clojure -M:test` in the component): git-env 2 tests, 5 assertions; repo-index 66
   tests, 242 assertions; release-executor 341 tests, 1,168 assertions; 0 failures.
3. Each test's fastest of three runs: git-env's two take 0.1 ms and 17 ms, so they stay with the component. The
   integration tests take 593 ms and 637 ms, so they are in `projects/miniforge/test`.
4. Mutants, against the two new test namespaces: R1 fails 4 assertions, R2 1, R3 6 and G1 4. With the source
   restored, 0 failures.
5. `poly check`: exit 0. Its one warning, 207 for `model-gateway` in the miniforge project, is on main too.
6. `bb check:bb-classpaths` passes. With `components/git-env/src` taken out of the `miniforge` task's paths, it
   fails to load the task's entry namespace.
7. stratum-lint: no finding after the relabels in Changes items 2 and 4. clj-kondo: no error or warning.
8. After Copilot's review of 9070180a79, with Changes item 6 and the API class, on the tree merged with main
   76e56f1ea0:
   1. Item 4's tests, with the test namespaces of agent, compliance-scanner, context-pack and workflow that use
      repo-index: 619 tests, 13,560 assertions, 0 failures. repo-index on its own classpath: 66 tests, 242
      assertions.
   2. The new integration test takes 424 ms and runs real git.
   3. Mutants: R1 fails 4 assertions, R2 1, R3 6, G1 4 and T1 1. With the source restored, 0 failures.
   4. `poly check`: exit 0; warning 207 is main's. stratum-lint: no finding, and its autofix changed nothing.
      clj-kondo: no error or warning.
9. After Copilot's review of 55fb338ed2, with git-env split into `core` and its interface, on the branch merged
   with main f8f2676c9b:
   1. Item 8.1's tests with #3525's `dag_one_task_test`, `dag_one_task_config_test` and
      `dag_combined_output_integration_test`: 658 tests, 13,767 assertions, 0 failures. git-env on its own
      classpath: 2 tests, 5 assertions.
   2. Mutants, with G1 now in `core.clj`: R1 fails 4 assertions, R2 1, R3 6, G1 4 and T1 1. G1 now fails
      `without-repository-env`'s test, since the interface's list keeps the value it read when it loaded. With
      the source restored, 0 failures.
   3. `bb check:bb-classpaths` passes. `poly check`: exit 0; warning 207 is main's. stratum-lint: no finding,
      and its autofix changed nothing. clj-kondo: no error or warning.

## Deployment Plan

Nothing needs setting. repo-index's scan ignores a repository variable it inherits, and reads HEAD's own tree
when a replacement ref exists. release-executor's behavior is unchanged.

Known limit, on main before this PR and unchanged by it: the scanner's git still runs with no deadline.

## Related Issues/PRs

1. #3365's review (threads PRRT_kwDOQ8eOgc7JKi0j and PRRT_kwDOQ8eOgc7JKi1r) asked for this fix.
2. A second PR, planned next, moves the other copies of the list to git-env: bb-test-runner's `stable_derived`
   and semantic-analyzer's `selection`. It compares each copy with git-env's list first. agent's copy, in
   `artifact_session/cli_config`, went with #3545.

## Checklist

- [x] The scanner's git clears every name `git rev-parse --local-env-vars` prints
- [x] The scanner's git reads no replacement objects
- [x] One list, in a leaf component, used by release-executor and repo-index
- [x] release-executor's interface unchanged
- [x] bb loads git-env through the `miniforge` task's paths
- [ ] Copilot review
