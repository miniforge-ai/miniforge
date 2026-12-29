<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# fix(cli): pr respond refuses a fork's PR before checkout

## Overview

`mf pr respond <url>` now checks, before it checks anything out, whether the PR's branch is in another repository. A
fork's PR is refused, and so is a PR that `gh pr view` cannot answer for. A PR whose branch is in this repository goes
on as before.

## Motivation

`pr respond` runs local only, in the operator's checkout, and its fix run uses that checkout's content on the host:

1. Implement in the `:comment-fix` workflow runs the `:lint` gate, which runs the `:lint/linters` commands
   `.miniforge/config.edn` declares, read at the task's base commit. Here the base is the PR's own head.
2. `phase.agent-behavior` loads `.miniforge/config.edn` (its repo layer over the user's config) and `.miniforge/packs/`
   from the working directory, which is the checkout, into the agent's guidance.
3. The agent CLI reads the checkout's project settings.

A review comment from a trusted author (`classifier/trusted-author?`) on a fork's PR was enough for a run to use all
three. Found by the independent review of #3270. A PR whose branch is in this repository was pushed by someone with
write access.

## Changes in Detail

1. `cli.main.commands.pr/gh-pr-cross-repository` (new): `gh pr view <number> --json isCrossRepository`, as true,
   false, or nil when gh fails or answers neither. It names the PR by number, as `checkout-pr!` does, so it asks about
   the PR that would be checked out.
2. `pr-respond-cmd` refuses with exit 1 unless that answer is false, before `checkout-pr!`.
3. Two catalog messages, `:pr/respond-fork-refused` and `:pr/respond-fork-unknown`.
4. `workflow-runner.execution-mode-test`'s `respond` helper stubs the new lookup as false, so its local-mode case
   reaches its stubbed checkout without running `gh`.

## Behavior Changes

1. `mf pr respond` on a fork's PR prints the refusal, checks nothing out and exits 1.
2. When gh cannot say, it does the same, with a message that says so.
3. A PR from this repository makes one more `gh pr view` call and is otherwise unchanged.

## Known Limits

1. A PR from this repository can still declare lint commands and packs the run uses. Its author has write access.
2. `pr respond` takes the PR number from the URL and checks out that number in the current repository, as before. A
   URL for another repository is not compared with it.

## Testing Plan

1. `cli.main.commands.pr-respond-test/a-fork-pr-is-refused-before-checkout-test`, with `sh!` stubbed:
   1. gh answers true: refused, `gh pr checkout` never runs, exit 1.
   2. gh fails, or answers `null`: refused with the "could not tell" message, no checkout, exit 1.
   3. gh answers false: the run goes on to `gh pr checkout 7`.

## Results

1. Under babashka: the new test and the `pr` command, exit-code and messages tests, 35 tests, 0 failures; with the
   stub, `execution-mode-test` and the new test, 4 tests, 0 failures. CI's first run failed `execution-mode-test`,
   which ran a real `gh pr view`; the stub fixes it.
2. Mutants, each failing the test: M1, refused only on true (4 failures); M2, no check (6 failures).

## Deployment Plan

No configuration or migration. Ships in the next release.

## Related Issues/PRs

1. #3270: keeps agent context reads inside the worktree.

## Checklist

1. [x] Apache 2.0 header on the new Clojure file.
2. [x] Messages in the catalog.
3. [x] Test with mutants.
