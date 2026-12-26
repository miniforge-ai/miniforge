<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->
# fix(pr-lifecycle): a review's checkout runs only programs the operator's git config names

**Branch:** `fix/review-worktree-operator-programs`
**Base:** `main`

## Overview

`mf pr review` and `mf pr review-monitor` check a PR out in a worktree of its own. The
programs that git starts for that, such as a file filter, now come only from the
operator's config, which is git's global or system config. The diff that the review
reads is git's own, whatever diff program the config names.

## Motivation

The worktree was made with git's hooks off (#3219). Git takes other programs from its
config, hooks among them, and looks up a relative path in the files of the worktree.
A rebase got a check for this in #3468.

The scanner reads the output of `git diff`. With `diff.external` set, as for a tool that
prints a diff for people, it scanned that tool's output instead of the change.

## Changes in Detail

| File | Change |
|------|--------|
| `pr_lifecycle/review_scheduler.clj` | `fetch-pr-head!` and `add-pr-worktree!` ask `origin-config/checked`, the check of #3468. An error has the code `:review-config-refused`. |
| `compliance_scanner/scan_diff_plan.clj` | `git-diff` passes `--no-ext-diff`, `--no-textconv` and `--submodule=short`. A diff inside a submodule would run the programs of the submodule's own config. |
| `pr_review/rule_source.clj` | `changed-files` reads the PR's commits as stored. |
| `pr_worktree_integration_test.clj`, `scan_diff_integration_test.clj` | New, on real local repositories. |

1. `add-pr-worktree!` checks the config, adds the worktree without files, checks the
   config there, and only then writes the files. An `includeIf "gitdir:…"` can include a file for the new
   worktree alone, so a check in the operator's checkout does not see it.
2. The git calls of the review start without the variables that name another
   repository, such as `GIT_DIR`. The check reads the config that way, so the command
   it is for must too.
3. The fetch leaves submodules alone. Each has a config of its own, which is not checked,
   and the review reads none of their files.
4. Those variables include `GIT_NO_REPLACE_OBJECTS`, so the review sets it itself: the
   checkout, the list of changed files and the scanner's diff read the PR's commit as
   stored, not a local replacement (`refs/replace/`) of it.
5. A refused review leaves no worktree: `with-pr-worktree` already removes one that
   could not be made.

### Known Limits

1. A clone whose own config names a program, such as a `core.sshCommand` set without
   `--global`, is refused. The message names the setting and says to use `includeIf` in
   the global config, which can still limit it to one repository.
2. Config passed in the environment, with `GIT_CONFIG_COUNT`, does not reach the review's
   git calls any more. A rebase and a release leave it out too.
3. The scanner's git calls still take the caller's whole environment, as before.

## Testing Plan

1. `pr_worktree_integration_test`: a filter, a config-defined hook, a program that sends
   origin's commits, and an included file that applies to the new worktree alone. Each
   stops the review, no program runs and no worktree is left. A filter in the global
   config runs. A program that a submodule's config names does not run, and a worktree is
   not added under a config that is refused. With a local replacement of the PR's commit,
   the files, the changed paths and the diff are still the PR's. These tests fail on the
   code before this change. Another holds the environment: with `GIT_DIR`,
   `GIT_WORK_TREE` and `GIT_CONFIG_COUNT` set, the review keeps to its repository.
2. `scan_diff_integration_test`: with each of `diff.external`, `diff.<name>.command` and
   `diff.<name>.textconv` set, the diff has the file's own lines. A changed submodule
   shows as its two commits. It fails without the three options.
3. Seventeen deliberate breakages of the change each fail a test.
4. These ran under Babashka. CI runs them on the JVM.

## Deployment Plan

None.

## Related Issues/PRs

1. #3468 made the check. #3059 is the issue about hooks that a PR brings.

## Checklist

- [x] Adversarial review of the full diff
- [x] Rules review against `standards/miniforge`
- [x] Tests added
