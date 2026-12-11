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

## Design

1. One new tag per green commit, never moved. A single moving tag would
   need a force push, and clones that have it keep the old commit. A plain
   `git fetch` leaves it, and `git fetch --tags` fails with "would clobber
   existing tag".
2. The `stable-` start keeps the name inside workspace.edn's `stable/*`
   pattern, which poly reads as a regex. It also matches bb-test-runner's
   `stable-*` glob.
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
   4. `tag-ci-commit!` with `git` stubbed: a failed listing or a tagged
      commit runs no git command. Otherwise one annotated tag, then a push
      of that tag alone.
2. With the existing release tests: 9 tests, 46 assertions, all passing.
3. Thirteen in-memory mutations of the two task files, all caught:
   1. A prefix outside the globs, or the bare `stable-` of `cut!`.
   2. A seven-digit commit suffix, or no date.
   3. Any tag counting as stable, or only peeled lines counting.
   4. No skip, no commit id check, or upper-case ids accepted.
   5. A failed listing ignored.
   6. No bot identity, a lightweight tag, or `push --tags`.
4. Under bb 1.12.217 against the real remote, the plan skips 785ebd15b,
   which `stable-20261211` already points at. For an untagged commit it
   gives `stable-ci-20261211-…`. Only the plan ran; nothing was pushed.
5. Not run: the job itself, which runs only on pushes to main. Its first
   run is this PR's merge commit.

## Deployment Plan

After merge, check the merge commit's main run. "Tag stable" should pass,
and a `stable-ci-*` tag should point at that commit. Until then,
`stable-20261211`, pushed by hand on 785ebd15b, keeps the anchor recent.

## Related Issues/PRs

1. #2722 and #2782 are the scope measurements above.

## Checklist

- [x] Pure naming and planning, tested
- [x] Git calls tested with stubs
- [x] CI job gated on every other job
- [x] A failed tag cannot turn main red
- [ ] First run on main (after merge)
