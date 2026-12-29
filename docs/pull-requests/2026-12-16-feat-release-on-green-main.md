<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# feat(release): release every green push to main

## Layer

1. `.github/workflows/release.yml` and `docs/RELEASE.md` only. No product code.

## Overview

Before: a release went out only when someone ran `bb release`, pushed a `v*` tag or dispatched the workflow. After the
April 2026 releases none did until December 14, and more than 2,000 merged PRs waited.

After: every push to `main` whose CI run passes is released, by the same workflow, gate and jobs as a hand release. A
`release-blocker` issue label pauses it.

## Motivation

The operator wants releases on every green merge, with an updater in `mf` (a separate PR) keeping installs current.
Releases saved up for milestones let fixes, security fixes included, wait weeks to reach users.

## Changes in Detail

1. **Trigger**: `workflow_run` on the `CI` workflow's completion, for `main`. The `gate` job skips (and so does every
   job after it) unless that run passed and was a push.
2. **Released commit**: for `workflow_run`, `github.sha` is main's newest commit, which can be later than the one CI
   tested. The gate's `SHA` is `github.event.workflow_run.head_sha || github.sha`, and its new `sha` output is what
   every later job checks out and tags. Tag pushes and dispatches still release `github.sha`.
3. **Decide whether to release**: a new last gate step. Tag pushes and dispatches always proceed. A continuous release
   skips, without failing, when an open issue has the `release-blocker` label (or the lookup fails) or when a `v*` tag
   already names the commit. The label lookup uses the issues list, not search, which lags behind a new label. It
   releases only main's tip: when main has moved past the tested commit, it releases the tip instead if the tip's own CI
   push run has passed, and otherwise leaves the release to the tip's run. So an older commit whose CI finished late
   never ships after newer code, and a stale run that displaced a waiting release still releases the tip. `version`
   runs only when the gate's `proceed` output is `true`.
4. **Version**: for `workflow_run`, the day's next DateVer (UTC), one past the highest whole `vYYYY.MM.DD.N` tag of the
   day, read in base 10 so a tag ending in `.08` does not count as octal, matching `release/next-datever`.
5. **Concurrency**: one `release` group without cancelling, so a waiting run is replaced by a newer one and a burst of
   merges releases only its newest green commit. A run the gate will skip (CI failed, or CI ran for anything but a push
   to `main`, such as a pull request from a branch named `main`) gets its own group, so it cannot displace a waiting
   release.
6. **Homebrew and Scoop**: their `if` accepts `workflow_run`; the Homebrew job reads `bb.edn` at the released commit.
7. **Docs**: `docs/RELEASE.md` describes continuous release, pausing, and when to release by hand.

## Behavior Changes

1. Each green push to `main` publishes a GitHub release and updates the Homebrew formula and Scoop manifest, about
   three minutes after CI passes.
2. A failed CI run on `main` starts a release run that skips at the gate.

## Known Limits

1. A tag push or dispatch that is waiting behind a running release can be replaced by a continuous release that starts
   later. The newer commit is released instead and the tag stays without a GitHub release.
2. The new steps are bash, not bb tasks (rule 740), for the reason PR #3056 gives: the `gate` and `version` jobs install
   no toolchain, and adding bb and Clojure to them would add a download to every release.
3. Continuous release skips the manual checks in `docs/RELEASE.md` (dogfooding, known P0/P1 bugs). The
   `release-blocker` label is the way to hold releases when either fails.
4. Every green merge is a release, documentation-only merges included.
5. Only main's tip is released. If the tip's CI fails, the green commits before it do not ship until the next green
   push.

## Testing Plan

1. The workflow parses as YAML; `on` has `push`, `workflow_dispatch` and `workflow_run`.
2. The version snippet was run against the real tags: 2026.12.14 gives `2026.12.14.2` (the annotated tag's `^{}`
   line is ignored), 2026.12.16 gives `2026.12.16.2`, and 2026.12.17 gives `2026.12.17.1`.
3. The already-released check finds `v2026.12.16.1` for its commit and nothing for an unknown SHA.
4. The `release-blocker` issues lookup returns 0 on this repo today, and the tip lookup returns main's newest commit.
5. The version arithmetic gives 9 after `.08` and 1 with no tag that day.
6. The decide step, run with stubbed `gh` and `git`, releases the tested commit when it is the tip, releases a green
   tip in place of an older commit, and skips when the tip's CI is running or failed, the tip is tagged, or a blocker
   is open.

Not tested: a real `workflow_run` delivery, which only a merge to `main` produces. The first green merge after this one
is that run.

## Deployment Plan

Merge. The next green push to `main` is the first continuous release. To hold releases, open an issue with the
`release-blocker` label (create the label first).

## Related Issues/PRs

1. PR #3056, which lets a release with long notes publish.
2. Release run 49265168621, the failed v2026.12.14.1 release.

## Checklist

- [x] A green push to `main` releases the commit CI tested
- [x] Pull request and failed CI runs release nothing
- [x] A `release-blocker` issue pauses continuous releases
- [ ] Verified by the first continuous release run
