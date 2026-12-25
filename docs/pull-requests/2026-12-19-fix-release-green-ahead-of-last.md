<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# fix(release): release a green commit that is newer than the last release

## Layer

1. `.github/workflows/release.yml` and `docs/RELEASE.md` only. No product code.

## Overview

Before: a continuous release went out only when the commit CI tested was still the tip of `main`, or the tip's own CI
had already passed. On a busy `main` the tip almost always had CI still running, so green commits were skipped. On
December 19, 2026, two releases shipped by 03:43 UTC and then six hours of green commits shipped nothing.

After: a green commit ships whenever it is newer than the newest release, even while newer merges are still in CI.
When the tip's CI has already passed, the tip ships instead. Older code still never ships after newer code.

## Motivation

The operator wants a release on every green merge. `main`'s CI takes 40 to 60 minutes and merges land every few
minutes, so waiting for the tip starved releases until merges paused.

## Changes in Detail

1. **Decide whether to release**: for `workflow_run`, the candidate is main's tip when the tip's newest CI push run
   has passed, and otherwise the commit this CI run tested. It no longer skips because the tip moved on.
2. **Newer than the last release**: the step finds the newest whole `vYYYY.MM.DD.N` tag (version sort, the annotated
   tag's `^{}` line naming its commit) and compares that commit with the candidate through the compare API. Only
   `ahead`, meaning the release's commit is an ancestor of the candidate, proceeds. `identical`, `behind` and
   `diverged` skip.
3. **Fail closed**: a tag lookup or comparison that fails stops the run with an error, as the tag check already did.
4. **Unchanged**: the release-blocker label, the already-tagged skip, the CI check, version numbering and concurrency.
5. **Docs**: `docs/RELEASE.md` replaces "Newest commit only" with "Newer than the last release".

## Behavior Changes

1. On a busy `main`, each green CI run on a commit newer than the last release publishes a release, so releases follow
   CI by about an hour rather than waiting for a pause in merges.
2. A green commit older than the newest release, such as one whose CI finished after a newer commit's, is skipped.

## Known Limits

1. Releases are serialized, so a busy `main` can still queue one release behind another; a waiting run is replaced
   by a newer one, as before.
2. A release whose build fails, for example on a Maven Central rate limit, is not retried; the next green commit's
   run releases.

## Testing Plan

1. The workflow parses as YAML, and `bash -n` passes on the step.
2. The step, run with stubbed `gh` and `git`, releases the tested commit when it is the tip or the tip's CI is still
   running, releases a green tip in its place, skips a commit older than the newest release, skips a tagged commit and
   an open blocker, fails when the tags cannot be read, and releases when no tag exists. It picks `v2026.12.19.10` over
   `v2026.12.19.9` and uses the annotated tag's commit.
3. Against the real repository, the newest tag lookup gives `v2026.12.19.2` and its commit, and the compare API gives
   `identical` for main's tip, which is that commit.

Not tested: a real `workflow_run` delivery, which only a merge to `main` produces.

## Deployment Plan

Merge. The next green CI run on `main` uses the new rule.

## Related Issues/PRs

1. PR #3081, which added continuous release.
2. Release runs on December 19, 2026 that skipped green commits because a newer commit's CI was still running.

## Checklist

- [x] A green commit newer than the last release ships while newer merges are in CI
- [x] A commit older than the newest release never ships
- [x] Lookup failures stop the run
- [ ] Verified by a release run on a busy `main`
