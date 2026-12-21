<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# ci: tag each green main commit stable for poly

## Overview

Main CI now tags every pushed commit whose run passed every job as a
Polylith stable point. Pull requests test only the projects changed or
affected since the newest stable tag, so their scope shrinks to their own
change.

This follows Polylith's
[tagging guide](https://github.com/polyfy/polylith/blob/master/doc/tagging.adoc),
as the product owner decided on 2026-12-13. N1 §4.2.2 forbade a stable tag on
every merge, so this PR amends it.

## Motivation

Pull requests run `bb test`, which asks poly for the projects changed or
affected `since:stable`. Poly takes the newest stable tag reachable from
HEAD. Nothing wrote one on main after May, so every pull request tested
everything:

1. The anchor was `stable/2026-05-26-policy-enforcement` (f451fd9cf),
   2,206 commits behind main.
2. Every pull request's scope was all 10 projects. #2722 changed only
   `dag-executor`, and its test step still ran 9 projects for 16 minutes.
3. Anchored at current main, #2782, an `audit-sink` change, scopes to
   `agent-environments` and `development` only.

`bb stable` and `bb release` write stable tags, but only when someone
runs them by hand. The `ci.yml` comment already called main pushes the
stable-tag authority; no step acted on it.

## Layer

Infrastructure: a CI job and the bb task it runs.

## Changes in Detail

1. `tasks/ci_stable_tag.clj` (new namespace `ci-stable-tag`): pure
   functions.
   1. `tag-name`: `stable-ci-YYYYMMDD-` plus the commit id's first 12
      digits.
   2. `tagged-objects`: what each stable tag points at, read from
      `git ls-remote --tags`, peeled commits of annotated tags included.
   3. `plan`: an error for a value that is not a full commit id, a skip
      when a stable tag already points at the commit, else the tag and its
      message.
2. `tasks/release.clj`: `tag-ci-commit!` lists origin's tags, follows the
   plan, then writes an annotated tag as the Actions bot and pushes only
   that tag.
3. `bb.edn`: `stable:ci-tag` runs it for `GITHUB_SHA` and `GITHUB_RUN_ID`,
   exiting non-zero on an error.
4. `.github/workflows/ci.yml`: a `stable-tag` job runs `bb stable:ci-tag`.
   It needs the six other jobs and runs on pushes to main only.
5. `docs/development-guidelines.md`: the CI section names the new tag.
6. `workspace.edn`: the guide's patterns, `^stable-.*` and `^v[0-9].*`. Poly
   0.2.21 applies each with `re-find` to the names on a tagged commit, branches
   included. The old `stable/*` matched any name containing "stable", such as
   this PR's branch.
7. `bb-test-runner` and `tagged-objects` read only `stable-` tags as stable, as
   poly now does. The last `stable/` tag on main dates from May. The newest
   `stable-` tag is on 785ebd15b.
8. `bb stable` runs `bb poly:check` and `bb compile` before the tests
   (`failed-stable-check`). The guide counts both as part of stable, and the
   task ran only the tests. Those load only the code they require.
   `bb compile` now compiles the workspace. Before, it compiled only
   `tools/poly-test-runner/src`, the one source path on the `:poly` classpath,
   so CI's Build job never compiled a component or base.
   1. `compile_bricks.clj` (new): `compile-all` compiles the source of every
      component and base, and `development/src`, on the `:dev` classpath. All
      162 directories are on it.
   2. `tasks/build.clj`: `bb compile` runs `build/compile-all` for the test
      runner, then `compile-bricks/compile-all`.
   3. It is a new file because `build.clj` has seven layers. Rule 210 allows
      three, so the commit hook refuses any edit to it until it is split.
      `build/compile-all`'s docstring still says it compiles all code.
9. N1 §4.2.2, now 0.10.0-draft:
   1. Defines stable by the guide's conditions and requires the CI tag.
   2. Moves dogfooding and the P0/P1 check from stable tags to release tags.
      `docs/RELEASE.md` lists them as steps before `bb release`.
   3. The approval is recorded in `SPEC_INDEX.md`.
10. `standards/miniforge` moves from ab861d1 to 3227f7a, two commits. One is
    rule 210's matching amendment. The other is PLATFORM-4273's Python strata
    rule (miniforge-ai/miniforge-standards#155). `bb standards:pack` regenerated
    the pack. It still holds 63 rules, and only those two rules' text changed.

## How CI meets the guide

| Guide | Job on a push to main |
|-------|-----------------------|
| All code compiles | Build: `bb compile`, every component and base, `development/src` and the test runner |
| All tests pass | Test: `test:poly`, `test:integration`, `test:dev` and `test:graalvm`, plus Windows and the minimum Babashka |
| `poly check` succeeds | Structure |
| CI uses its own tag pattern | `stable-ci-YYYYMMDD-<commit>` |

## Design

1. One new tag per green commit, never moved. A single moving tag would
   need a force push, and clones that have it keep the old commit. A plain
   `git fetch` leaves it, and `git fetch --tags` fails with "would clobber
   existing tag".
2. The `stable-` start keeps the name inside workspace.edn's `^stable-.*`
   pattern and bb-test-runner's `stable-*` glob.
3. The `ci-` part keeps it apart from `stable-YYYYMMDD`, which
   `release/cut!` deletes and re-creates on release days.
4. The job's `if` has no status function, so it implies `success()`. It
   runs only when every needed job passed. The task runs no tests.
5. A commit that already has a stable tag is skipped, so a re-run or an
   earlier tag made by hand writes nothing.
6. The job sets `continue-on-error`. A failed tag leaves the code as
   tested, and must not turn the run red: `bb release`'s gate reads the
   run's conclusion. A missing tag only widens later pull request scope.
7. Only this job gets `contents: write`; the workflow default stays
   `read`. Tags pushed with the workflow token start no workflow, and
   `release.yml` reacts to `v*` tags only.
8. Runs can finish out of order. A late tag on an older commit does not
   win: poly walks `git log` from HEAD and takes the first tagged commit.
9. Cost: one tag per green main push. Last week's rate was 163 commits,
   about 23 a day. Pruning old tags means deleting them, which this PR
   leaves out.
10. Out of scope: the "Project integration tests" step runs every
    project's integration tests whatever the tag says. On #2722 that was
    about 15 of the job's 35 minutes.

## Testing Plan

1. `development/test/ci_stable_tag_test.clj` covers each function:
   1. The tag name, checked against workspace.edn's live pattern and
      `stable-tags-present?`.
   2. Annotated, lightweight and release tags in `ls-remote` output.
   3. The plan's error, skip and tag outcomes.
   4. Names poly's pattern must not match: a branch, an old `stable/` tag, and
      `unstable-…`.
   5. `failed-stable-check` with `bb` stubbed: the three checks run in order, and
      the first failure stops and is named.
   6. `tag-ci-commit!` with `git` stubbed: a failed listing or a tagged
      commit runs no git command. Otherwise one annotated tag, then a push
      of that tag alone.
2. With the existing release tests and `bb-test-runner`'s stable-scope tests:
   31 tests, 89 assertions, all passing.
3. Thirteen in-memory mutations of the two task files at 2b80bc4fb, all caught:
   1. A prefix outside the globs, or the bare `stable-` of `cut!`.
   2. A seven-digit commit suffix, or no date.
   3. Any tag counting as stable, or only peeled lines counting.
   4. No skip, no commit id check, or upper-case ids accepted.
   5. A failed listing ignored.
   6. No bot identity, a lightweight tag, or `push --tags`.
4. Ten file mutations of the guide changes, all caught: the pattern without
   `^` or as `stable/*`; `stable/` read as stable in the glob, the prefix check
   or the tagged commits; and `bb stable` without `poly check`, `compile` or
   the tests, running on after a failure, or ignoring one.
5. `development/test/compile_bricks_test.clj`: 3 tests, 6 assertions, all
   passing.
   1. The directories are each component's and base's `src` and
      `development/src`, not a brick of resources alone. Each is on the `:dev`
      classpath.
   2. The compile gets all of them, on that classpath.
   3. `bb compile`, its commands stubbed, runs both halves.
   4. Eight file mutations, all caught: components, bases or development source
      left out, resources listed, the default classpath, the directories not
      passed, and either half of `bb compile` skipped.
6. `bb compile` for real compiles all 162 and exits 0. It took 118 seconds in all
   on a loaded machine. With a broken namespace added that nothing loads, it
   names the file and exits 1.
7. `clojure -M:poly info` with the new pattern gives
   "stable since: 785ebd1 | stable-20261211".
8. Under bb 1.12.217 against the real remote, the plan skips 785ebd15b,
   which `stable-20261211` already points at. For an untagged commit it
   gives `stable-ci-20261211-…`. Only the plan ran; nothing was pushed.
9. Not run: the job itself, which runs only on pushes to main. Its first
   run is this PR's merge commit.

## Deployment Plan

After merge, check the merge commit's main run. "Tag stable" should pass,
and a `stable-ci-*` tag should point at that commit. Until then,
`stable-20261211`, pushed by hand on 785ebd15b, keeps the anchor recent.

## Related Issues/PRs

1. #2722 and #2782 are the scope measurements above.
2. miniforge-ai/miniforge-standards#156 amends rule 210 the same way.

## Checklist

- [x] Pure naming and planning, tested
- [x] `bb compile`, and so the Build job, compiles the workspace's source
- [x] Git calls tested with stubs
- [x] CI job gated on every other job
- [x] A failed tag cannot turn main red
- [x] N1 §4.2.2 amended, with the approval recorded
- [x] Standard 210 amended (miniforge-ai/miniforge-standards#156) and pinned
- [ ] First run on main (after merge)
