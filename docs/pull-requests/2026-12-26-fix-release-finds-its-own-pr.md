<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# fix(release-executor): a release finds only its own PR

## Overview

Before it opens a PR, a release looks for the one its branch already has. That lookup now takes a PR only when its
head is in the repository origin pushes to.

## Motivation

`gh pr list --head` matches the branch name alone, so it also lists a PR from another fork's branch of the same
name. The lookup did not read which repository a PR came from.

## Changes in Detail

1. `pr_lookup.clj`: `lookup-argv` also asks for the head's owner and whether it is a fork, and has no limit, so
   other PRs cannot push the release's own off the list. `parse-lookup` takes the head and keeps only its PRs.
   `from-head?` is the test `open-url` already made, now shared by both.
2. `git.clj` and `sandbox.clj`: `find-pr!` reads origin's push URLs first (`look-up-head`), as `create-pr!` does.
   A lookup stopped there is the result, and gh does not run.

## Known Limits

1. With no owner in the push URLs, or several, only a PR from the base repository counts.
2. `catalog/github.clj`'s `find-pr` reads one PR by branch name. Adoption checks the head repository, so it takes no
   other PR, but it can miss its own.

## Testing Plan

1. `release_retry_test`: with another fork's PR on the branch name, open, closed or merged, the release opens its own
   and a retry finds it. A fork's merged PR does not stand for an empty release.
2. `pr_lookup_test`, `sandbox_test`, `git_test`: the owner decides, in either mode.

## Deployment Plan

None. A release that starts after the merge has the change.

## Related Issues/PRs

1. #3449 added the owner check for a PR opened from a branch given by name, which this extends to the first lookup.
2. #3368 changes the same namespaces, and merges cleanly with this.

## Checklist

- [x] Tests added; the release, sandbox and host tests seen to fail without the change
- [ ] Full suite on CI
