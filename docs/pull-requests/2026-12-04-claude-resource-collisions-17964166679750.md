<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# feat(tasks): CI check for resource paths shipped by two bricks

## Overview

`io/resource` returns the first copy of a path on the classpath and hides
the rest. When two bricks ship a file at the same resource path, any
project with both reads one copy between them, chosen by classpath order.
The loaders that read config and message catalogs (`config`'s
`read-config-resource-or`, `messages`' `load-catalog`, and
`phase-software-factory`'s `phase-config`) all take the first match, so the
brick whose copy loses silently reads the other brick's data. Nothing in
lint, `poly check` or the test suites reports it.

`bb check:resource-collisions` lists the resources directories that the
root `deps.edn`'s `:paths` and `:dev` alias put on the classpath (112 on
`main`), maps the files git tracks under them to relative resource paths,
and fails on any path shipped by more than one directory. It runs in the CI
lint job, next to `check:bb-classpaths`.

## Motivation

In the Linux dogfood loop's run of `phase-transition-graph-validator`, the
first DAG task added two files to the `phase` component:

- `components/phase/resources/config/phase/defaults.edn`
- `components/phase/resources/config/phase/messages/system.edn`

`phase-software-factory` already ships both paths. On the dev classpath
`components/phase/resources` comes first, so on the task's head
`phase-software-factory`'s `phase-config/defaults-for :verify` returned
`{}`: every phase lost its configured defaults. The two `system.edn`
catalogs share the `:phase/system` section key, so whichever loses has its
keys render as bare names. None of lint, `pre-verify-lint`, the test suite,
`policy-verify` or the review agent reported it; the reviewer praised
moving the values into `config/phase/defaults.edn`.

The check fails on that head, naming both paths and both directories, and
passes on `main`.

## Changes in Detail

1. **`tasks/resource_collisions.clj`.**
   - `resource-roots` reads the classpath entries named `resources` from
     `:paths` and the `:dev` alias, without a leading `./` or trailing `/`.
     Spelled with either, an entry would match no file git lists, and its
     directory would go unchecked.
   - `tracked-files` lists the files git tracks under them (`git ls-files
     -z`), so untracked scratch files cannot fail the check. With no
     resources directory it returns an error instead of running `git
     ls-files` with no path, which would list the whole repository.
   - `shipped-paths` maps each file to its relative path and directory.
     A directory name must be followed by `/`, so
     `components/a/resources-extra` is not under `components/a/resources`.
   - `findings` reports a path shipped by more than one directory unless
     `allowed-duplicates` pins it to exactly those directories, and a pin
     on a path no longer shipped twice as stale.
   - `check-all!` prints the findings and returns the exit code.
2. **`allowed-duplicates`** pins the three duplicates on `main`:
   - `config/workflow/state-profiles/registry.edn`
     (`workflow-financial-etl`, `workflow-software-factory`):
     `workflow/state_profile.clj` reads every copy through
     `getResources` and merges them.
   - `error-patterns/backend-setup.edn` and `error-patterns/external.edn`
     (`agent-runtime`, `failure-classifier`): copies kept in sync by
     hand, as failure-classifier's `external.edn` says. The `external.edn`
     copies differ only in comments today.

   A further directory shipping a pinned path is still a collision.
3. **`bb.edn`.** `check:resource-collisions` calls `check-all!` and exits
   with its code.
4. **`.github/workflows/ci.yml`.** The lint job runs it and uploads its log
   with the other lint logs.

Limits and choices:

- Only resources directories are read. A file under a `src` directory at
  a resource's path would also collide; no tracked file does today.
  Namespace collisions are `poly`'s to report.
- Test classpaths (`:test` alias) are not read.
- The check reads the `:dev` alias, which lists every brick. Two bricks
  that never share a project (alternative implementations of one
  interface) would still be reported; none exist today, and a pin covers
  that case.
- The report prints raw strings, as every `tasks/*.clj` check does; bb
  tasks have no message catalog.
- `allowed-duplicates` is a `def` in the task, as `commit-budget` keeps its
  path exclusions: it changes only with the repository's own files.

## Testing Plan

1. **`resource-collisions-test`** (development tests).
   - `resource-roots` keeps only the `resources` entries of `:paths` and
     `:dev`, once each, normalizes `./dir/` to `dir`, and ignores the
     `:test` alias.
   - `shipped-paths` maps files under each directory, and ignores files
     under a source directory or a sibling whose name only starts with the
     directory's.
   - `findings`: an unpinned duplicate is a collision, an exact pin passes,
     a further directory on a pinned path is a collision, and pins on paths
     no longer shipped twice are stale.
   - `check-all!` over scratch git repos: two directories tracking one path
     exit 1 and are both named; distinct paths exit 0; an untracked copy of
     a tracked resource exits 0; a classpath with no resources directory
     exits 1.
2. Each of these changes to the check fails a test: dropping the `/` after
   a directory name, accepting any pin regardless of its directories,
   removing the empty-roots guard, and listing untracked files too
   (`git ls-files --cached --others`).
3. `bb check:resource-collisions` passes on this branch and fails on the
   dogfood task's head with both collisions.

## Deployment Plan

CI-only. No runtime, configuration or data change.

## Related Issues/PRs

- Sibling CI check: `bb check:bb-classpaths`
  (`components/bb-task-classpath`).
- Linux dogfood loop findings, run of `phase-transition-graph-validator`
  on b909773.

## Checklist

- [x] Tests pin each rule and fail under mutation
- [x] Passes on `main`; fails on the dogfood head that motivated it
- [x] Commit and PR budgets checked
