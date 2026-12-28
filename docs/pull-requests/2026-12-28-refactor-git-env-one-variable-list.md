<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# refactor(git-env): bb-test-runner and semantic-analyzer read git-env's list of repository variables

## Overview

bb-test-runner's `stable_derived` and semantic-analyzer's `selection` each kept a private copy of the 16 variables
that bind git to one repository. Both now read `git-env/repository-env-vars`, the list release-executor and
repo-index already use, and the copies are removed. Behavior does not change: each copy equals git-env's list, name
for name and in order.

## Motivation

1. #3569 added the `git-env` component so that every brick that starts git drops the same variables. Its doc
   named this PR as the one that moves the other copies to it.
2. A copy can fall behind when git adds a name. One list means one place to change.

## Changes in Detail

1. `components/bb-test-runner/src/ai/miniforge/bb_test_runner/stable_derived.clj`:
   1. `git-local-env-vars` is removed. `sanitize-git-worktree-env` still runs `(apply dissoc env ...)`, now over
      `git-env/repository-env-vars`, so an argument that is not a map gives what it gave before.
   2. The stratum autofix moved `sanitize-git-worktree-env` from layer 1 to layer 0, since it no longer uses a
      definition in its own file. The namespace docstring's layer list says so.
2. `components/semantic-analyzer/src/ai/miniforge/semantic_analyzer/selection.clj`: `repository-env-vars` is
   removed. `tracked-paths` runs `(apply dissoc inherited git-env/repository-env-vars)`, and its docstring keeps the
   reason the removed definition gave.
3. Both namespaces require `ai.miniforge.git-env.interface`, not its implementation namespace.
4. `ai.miniforge/git-env` is added to `components/bb-test-runner/deps.edn`, `components/semantic-analyzer/deps.edn`
   and `projects/bb-utils/deps.edn`. The projects that include either component, each checked:
   1. `projects/bb-utils` (bb-test-runner): it lacked git-env and gains it. The workspace `bb.edn` depends on
      this project, so babashka gets git-env through it.
   2. `projects/miniforge`, `projects/miniforge-core` and `projects/miniforge-tui` (semantic-analyzer): each
      already has git-env.
   3. The root `deps.edn`: its `:dev` and `:test` aliases include both components and git-env.
   4. The `miniforge` task in `bb.edn`: its paths include both components and `components/git-env/src`.

## Testing Plan

1. Equality, on main 0674a64f7b, before the change: the vector in `stable_derived.clj` and the one in
   `selection.clj` each equal `ai.miniforge.git-env.core/repository-env-vars`, 16 names in the same order. Each
   vector was read from the main source with the Clojure reader and compared with `=`.
2. JVM, root `-M:dev:test`, all test namespaces of bb-test-runner, semantic-analyzer and git-env (16 namespaces):
   87 tests, 338 assertions, no failure.
3. Mutant: drop GIT_DIR from git-env's list, in memory, then reload `ai.miniforge.git-env.interface`. Three tests
   fail: `test-sanitize-git-worktree-env-strips-worktree-vars` and
   `test-sanitize-git-worktree-env-drops-every-variable-the-installed-git-lists` in bb-test-runner, and
   `select-files-for-rule-inherited-git-env-test` in semantic-analyzer. So both namespaces read git-env's list.
   With the source restored, 0 failures.
4. `projects/bb-utils`, `clojure -M:test --dir ../../components/bb-test-runner/test`: 50 tests, 124 assertions, no
   failure. This resolves git-env through the project's own deps.
5. Babashka, from the workspace `bb.edn`: `stable_derived_test`, 21 tests, 33 assertions, no failure.
6. `poly check`: no error; warning 207, model-gateway unused in the miniforge project, is main's.
   `bb check:bb-classpaths` passes.
7. clj-kondo: no finding. stratum-lint: no finding after the relabel in Changes item 1.2.

No test is added: the change replaces each list with an equal one, and the mutant shows the existing tests read
the shared list.

## Deployment Plan

Nothing needs setting. The first babashka task after the merge resolves its classpath again, once: babashka's
classpath cache lists `components/bb-test-runner/deps.edn` among the files it checks, and that file changed.

## Related Issues/PRs

1. #3569 added `git-env` and moved repo-index and release-executor to it.

## Checklist

- [x] Each removed copy equals git-env's list
- [x] Both namespaces require `ai.miniforge.git-env.interface`
- [x] Every project that includes either component has git-env
- [x] Tests pass on the JVM, in the bb-utils project, and under babashka
- [ ] Copilot review
