<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# fix(gate): :lint gives a linter only files it can rewrite in place

## Overview

The `:lint` gate now gives each declared linter only the changed paths that name a regular file with one link at
that very path in the checkout, the check the `:format` gate already applies to formatters. A linter of the whole
repository is given a deleted path only while nothing is there and no directory on its way is a link. Both gates
name the changed paths they leave out.

## Motivation

A declared linter can rewrite what it is given. This repository declares stratum-lint as
`bb --config tasks/lint/bb.edn lint:stratum-files`, and `tasks/stratum.clj` `lint-files!` runs `--fix` over the
files, then the plain check. The `:lint` gate passed every changed path through. A change that added a symbolic
link to a file outside the checkout, a hard link to one, a link to an unchanged tracked file, or a file whose name
is not valid UTF-8 could make the gate rewrite a file the change never touched. A `:scope :repository` linter was
also given deleted paths, and a path deleted because its directory became a link names a file through that link.

## Changes in Detail

1. **`lint.path-check`, shared by both gates.** The `:format` gate's `in-place-files-script`,
   `replacement-char` and `in-place-paths` move here, as `in-place-script`, `replacement-char` and `in-place`.
   The script is unchanged. It runs where the checkout is (host or capsule) and fails closed. A path holding U+FFFD,
   or one that does not come back from the script exactly as given, is dropped. `absent-script` and `absent` check
   deleted paths. `left-out-entry` builds the gate entry that names the paths left out.
2. **`:lint` filters changed paths.** `lint.check/checked-changes` lists the changed and deleted paths, then
   checks them: changed paths with `path-check/in-place`, and deleted paths with `path-check/absent`, only when a
   `:scope :repository` linter is declared. The check runs through `git-change/run`, so when it cannot run or fails,
   the `:lint` gate denies as for any git read that gave no answer (`:lint-git-unfinished`, from
   `git-change/failing-closed`). The `:lint-unlisted-changes` error under it is marked `:check/from-failed-read`, as
   before, and `:lint/no-changes` now names the check as a possible cause.
3. **A linter of the whole repository keeps its run decision.** Its run still depends on the changed and deleted
   paths it names, before the check. It is given only those that pass, possibly none. Since it checks the whole
   repository, the paths only decide that it runs. A linter of the changed files runs only when it is given a path.
4. **What the implementer is told.** A changed path that a linter of the changed files covers but was not given
   produces a `:lint-left-out` warning naming it. With `:lint/required? true` it denies instead
   (`:lint/required-left-out`), since the declaration requires every covered change to be linted. A path that only
   a `:scope :repository` linter covers is not named, as that linter checks it either way. The `:format` gate now
   warns the same way (`:format-left-out`) instead of leaving such paths out silently. Warnings reach the
   implementer's next attempt and the reviewer, as other gate warnings do.
5. **The base-tree rerun needs no filter.** `lint.base/base-has?` keeps only paths the base commit holds as
   regular files (`ls-tree` mode `100…`). A path through a directory that is a link in the base is not listed. The
   export is a fresh `checkout-index` tree, which has no hard links and no link from the change.
6. **`declaration/repository-linter?`** names the `:scope :repository` test that `lint.check` and the left-out
   entry share.
7. **`docs/configuration.md`** ("Repository linters and formatters") states what neither gate gives a command,
   what a `:scope :repository` linter is given, and that what it reads beyond those paths is up to its command.

The three new gate messages tell the implementer which changed files no command was given and why. They also tell it
what to do when the lint is required: make each a regular file with one link and an ASCII name, or leave it out
of this change.

Rejected alternative: copying the format check into `lint.check`. It would have duplicated the script and the
echo-back filter, which would then drift.

## Behavior Changes

- A change whose only covered paths are left out no longer runs a linter of the changed files. Before this change,
  the linter ran on those paths.
- Under `:lint/required? true`, a changed symbolic link, hard-linked file or undecodable name with a covered
  extension now denies.
- When there is no path to check, `path-check` no longer starts the script. Before, an empty `:format` path list
  still ran the script, and a failure there denied. Now the gate passes, because no path was given to a command.

## Testing Plan

- New `lint/path_check_test.clj`, on the host and in the capsule (`git-fixture/capsule-ctx`), with a linter that
  rewrites its files: changed symbolic and hard links and a link to an unchanged file, for both scopes; a changed
  name no UTF-8 text can carry beside an unchanged `src/<U+FFFD>.clj`; a failing `find` denies; a linter of the whole
  repository is not given paths deleted through a linked `src/`, even one whose missing directory it would make; it
  still runs when only a new link changed; the left-out warning, and the denial under `:lint/required? true`.
- `format_test`: the linked-path test asserts the `:format-left-out` warning.
- On main, with this branch's test files: 20 tests, 102 assertions, 26 failures. Every new `:lint` test fails, and
  so does the format warning assertion.
- The gate suite under `LC_ALL=C.UTF-8`, with `lint-gate-commands-test` and `agent.prompts-test`: 440 tests, 1993
  assertions, 0 failures. `lint.path-check-test`, `format-test` and `lint.check-test` also pass under `LC_ALL=C`.
- Project integration tests `gate.lint-integration-test` and
  `phase-software-factory.lint-redirect-integration-test`: 6 tests, 23 assertions, 0 failures.
- `in-place-script` and `absent-script` run under dash and busybox 1.36 `sh`, `realpath` and `find` over links,
  hard links, dangling links, names starting with `-`, and deleted paths under linked and missing directories. Both
  shells give the same output.
- stratum-lint and clj-kondo report nothing on the changed files.

## Deployment Plan

No configuration change. A repository whose changes add links or hard links with a linted extension now gets a
warning, or with `:lint/required? true` a denial, where its linter used to be given them.

## Related Issues/PRs

- miniforge-ai/miniforge#3459, which added the `:format` gate and its link check.
- miniforge-ai/miniforge#3482, which added `:scope :repository`.

## Checklist

- [x] `:lint` gives no linter a link, a hard-linked file, or a path text could not carry unchanged
- [x] Shared check in `lint.path-check`; `:format` uses it, with no copy left
- [x] Deleted paths for a linter of the whole repository checked; its run decision unchanged
- [x] Left-out paths named by both gates; denied under `:lint/required? true`
- [x] `docs/configuration.md` updated
- [x] Each new test shown failing on main
