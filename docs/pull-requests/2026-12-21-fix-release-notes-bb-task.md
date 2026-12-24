<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# fix(release): measure the release notes in a bb task, not inline shell

## Layer

1. `tasks/release_notes.clj`, a bb task, with its tests and catalog messages.
2. `.github/workflows/release.yml`: the `release` job installs bb and calls the task.

## Overview

PR #3056 added a `Check the generated notes fit` step to the `release` job: inline bash that asks the generate-notes
API how long the release notes would be, compares the length with a limit, and writes step outputs. Rule 740
(`bb-over-shell`) allows a CI `run:` step to install bb or call a bb task, not to hold that logic. Copilot flagged it on
that PR (thread 4915395266), which merged with the step inline. This moves the logic into `bb release:notes-fit`, with
unit tests, and the step only calls it.

## Motivation

Rule 740: CI shell carries no orchestration or policy. The inline step had no tests; the task has unit tests, and its
printed line and the Changes line come from the bb task message catalog (rule 050).

## Changes in Detail

1. New `release:notes-fit` task (`tasks/release_notes.clj`). It measures the generated notes for `TAG` and appends
   `fits` and `changes` (the release body's Changes line) to `GITHUB_OUTPUT`. Only when the notes do not fit does it
   read the latest published release's tag, for the Changes line's link, so a lookup that stalls cannot hold back
   notes that fit. The limit (120000 characters), the comparison link and the commit-list link are as in PR #3056.
2. A failed measurement counts as "does not fit", and a failed lookup of the last release counts as none, as in #3056.
   A last release that is the tag itself (a rerun after the tag was published) also counts as none, so the link is the
   tag's commits and not an empty `tag...tag` comparison.
3. The `release` job gains two steps: read `.github/tool-versions.json`, then install the pinned bb. The install is a
   `run:` step that downloads the pinned archive from babashka's release and checks it against the sha256 pinned next to
   the version in `.github/tool-versions.json` (`babashka-linux-amd64-static-sha256`), not against a checksum from the
   same release, which could be replaced together with the archive. It is not `setup-clojure`: the runner downloads a
   job's actions before any step runs, where `continue-on-error` cannot catch a failure. `Check the generated notes fit`
   runs `bb release:notes-fit`. The tag is pushed before these
   steps, so none of the
   three may stop the job: each has `continue-on-error`, the install and the task have a 5-minute timeout, the install
   runs only when the versions were read, and the task only when bb installed. When any of them fails or times out, the
   outputs are empty, the notes are left out, and the Changes line links the tag's commits.
4. Create Release's Changes line is now the task's `changes` output, with that commits link as the fallback.
5. Messages follow rule 050. The Changes line is release-page text, so its two messages go in a new user-locale
   catalog, `tasks/config/bb-tasks/messages/en-US.edn`, read by a new `task-messages/user-t`. The printed measurement
   line stays in `system.edn`. `task-messages-test` now checks both catalogs: every key a task calls with `msg/t` or
   `msg/user-t` is in that translator's catalog, and every entry in each has a caller. `release_notes.clj` joins its
   migrated tasks.

## Behavior Changes

1. None when the task runs: the same outputs and Changes text as the step PR #3056 added. When bb cannot be installed
   or the task fails, the release goes out without the notes, linking the tag's commits.
2. The step's log line gives the last release as "not looked up" when the notes fit.

## Known Limits

1. The release job now installs bb and resolves `bb.edn`'s dependencies on its first run. If that fails, the release
   goes out without notes even when they would fit (point 1 above).
2. Generate-notes is still called twice when the notes fit: once to measure and once by the release action.
3. The pinned sha256 has to change with the babashka version. A version bump without it fails the check, and the
   release goes out with the commit-list link. The Windows build still checks its babashka and deps.clj downloads
   against the `.sha256` from the same release; that predates this PR.
4. The job's other `run:` steps (asset preparation, the tag pin) are still inline shell. Moving them is a separate
   change.

## Testing Plan

1. `release-notes-test` and `task-messages-test` under babashka: 9 tests, 56 assertions, 0 failures. Mutants, each
   failing them: the limit compared with `<`, an unmeasured length counted as fitting, the comparison link replaced by
   the commit list, the count left unparsed, the release text read with `msg/t`, `user-t` reading the system catalog,
   a rerun's tag compared with itself, the last release looked up when the notes fit, and `fits` written before the
   lookup. `check!` writes both outputs in one append, its last step, so a task that throws or is stopped before then
   leaves them empty, and the release falls back to no notes and the commit-list link. The test has the lookup throw
   and checks the output file is empty.
2. `bb release:notes-fit` against the real API, `GITHUB_OUTPUT` pointed at a temporary file:
   1. `TAG=v2026.12.20.1` (2026-12-21): 4744 characters, `fits=true`, last release not looked up,
      `changes=See the release notes below for details.`
   2. `TAG=v2026.12.14.1`, run on 2026-12-14, when v2026.04.26.1 was the last release: 286619 characters,
      `fits=false`, a comparison link from v2026.04.26.1.
   3. A repository that does not exist (2026-12-14): both calls fail, the task exits 0 with `fits=false` and the
     commit-list link.
3. The install step's script, run locally with `curl` stubbed to copy a local fake archive. With that archive's sha256
   as the pin, it puts the archive's `bb` on `GITHUB_PATH`. With the archive changed, `sha256sum -c` fails, the script
   exits 1, and nothing is written to `GITHUB_PATH`. With no pin, it exits 1 before downloading. The pinned value
   equals both GitHub's asset digest for `babashka-1.13.229-linux-amd64-static.tar.gz` and the release's `.sha256`
   file, both read through the API. The real archive was not downloaded.
4. The workflow parses as YAML. clj-kondo reports nothing on the changed Clojure files.

Not tested: the three steps' `continue-on-error`, `if` and `timeout-minutes`, and the action's use of the outputs,
which only a release run exercises. The workflow was parsed to check each step's settings.
Releases run on every green push to main (#3081), so the first one after this merges is that run.

## Deployment Plan

No configuration. The next release run uses the task.

## Related Issues/PRs

1. #3056, which added the inline step, and its thread 4915395266.

## Checklist

- [x] The notes check runs as a bb task with unit tests
- [ ] Verified by the next release run
