<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# fix(release): publish a release when the generated notes are too long

## Layer

1. `.github/workflows/release.yml`, the `release` job only.

## Overview

The release workflow for v2026.12.14.1 built every binary, then failed to create the GitHub release. GitHub refused the
body: "body is too long (maximum is 125000 characters)". The Homebrew and Scoop jobs were skipped, so nothing was
published.

## Motivation

`softprops/action-gh-release` was run with `generate_release_notes: true`. GitHub's generated notes list every PR merged
since the last published release, and that was v2026.04.26.1, eight months earlier. For v2026.12.14.1 the notes alone
were 286619 characters. The job retried three times and failed each time.

## Changes in Detail

1. A new step, `Check the generated notes fit`, runs after the tag is pinned. It asks the generate-notes API for the
   notes the release would get and measures them, and reads the latest published release's tag.
2. The notes are kept when they are at most 120000 characters, which leaves room for the template (about 3000
   characters). Otherwise `generate_release_notes` is false, and the `Changes` section links the comparison between the
   last release and the new tag. With no earlier release it links the tag's commit list.
3. A failed measurement (a 502, for example) counts as "does not fit". The release is published with the link rather
   than failing on a call that only sizes the notes. A failed lookup of the last release leaves it empty, so an error
   body is never put in the link.

## Behavior Changes

1. A release after a long gap is published, with a comparison link in place of the PR list. A release with notes that
   fit is unchanged.

## Known Limits

1. The v2026.12.14.1 tag stays without a GitHub release. The fixed workflow only runs on a new commit, so the next
   release is v2026.12.14.2 from main after this merges. Deleting the old tag is left to the operator.
2. The generate-notes API is now called twice when the notes fit: once to measure and once by the action.
3. Rule 740 (bb over shell) wants a CI `run:` step to only call a bb task. The new step is bash, like the job's tag
   pin step above it, because the `release` job installs no bb or Clojure, and adding them for one API call would add a
   toolchain download to every release. Moving the release job's steps into bb tasks, as `tasks/release_gate.clj`
   already holds the gate's rule, is a separate change.

## Testing Plan

1. The step's script, taken from the workflow with a YAML parser, was run against the real API with
   `GITHUB_OUTPUT` pointed at a temporary file:
   1. `TAG=v2026.12.14.1`: 286619 characters, `fits=false`, `previous=v2026.04.26.1`.
   2. `TAG=v2026.04.26.1`: 15519 characters, `fits=true`.
   3. A repository that does not exist: both calls fail, the step exits 0 with `fits=false` and an empty `previous`.
2. The workflow file parses as YAML, and the `Create Release` step reads `fits` from the new step's id.

Not tested: the `body` expression and the action's handling of a false `generate_release_notes`, which only a release
run exercises. The next release, v2026.12.14.2, is that run.

## Deployment Plan

After merge and a green main CI run, cut v2026.12.14.2 with `bb release`.

## Related Issues/PRs

1. Release run 49265168621, the failure this fixes.

## Checklist

- [x] A release whose notes do not fit is published with a comparison link
- [x] A failed measurement does not stop the release
- [ ] Verified by the next release run
