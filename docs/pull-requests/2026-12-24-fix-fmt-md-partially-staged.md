<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# fix(tasks): fmt:md stops a commit of a partially staged Markdown file

## Overview

`bb fmt:md`, part of the pre-commit hook, wraps long lines in each
staged Markdown file, runs `markdownlint --fix` on it, and runs
`git add` on it. All three act on the working-tree file, so a file
staged in part, as after `git add -p`, was committed whole, unstaged
changes included.

`fmt:md` now stops the commit when a staged Markdown file has unstaged
changes, and names the files. Fully staged files are formatted and
re-staged as before.

## Motivation

The hook staged work the author had left out on purpose, with no
message. `bb lint:stratum` solved the same problem for Clojure files in
PR #1459: it lint-checks a partially staged file instead of fixing and
re-staging it.

Formatting only the staged content would need the staged blob written
to a temporary file, formatted there and written back to the index.
`.markdownlintignore` matches paths, so it would no longer apply, and
the working-tree file would then differ from the index by the
formatting as well. Stopping the commit is simpler, and the author can
stage the file whole or move the unstaged part aside.

## Changes in Detail

| File | Change |
|------|--------|
| `tasks/fmt.clj` | `md-staged` reads the files with unstaged changes (`unstaged-files`). If a staged Markdown file is among them, `refuse-partially-staged!` names the files and exits 1 before any file is formatted. Otherwise `format-and-restage!` runs the existing wrap, fix and `git add`. Its text moved to the message catalog. |
| `tasks/config/bb-tasks/messages/system.edn` | Four `:fmt/` messages. The old text's emoji are dropped (ui-restraint UI-012). |
| `development/test/task_messages_test.clj` | `fmt.clj` joins the task files that route all their text through the catalog. |
| `development/test/fmt_test.clj` (new) | `md-staged`'s dispatch. |

Files under `test-resources/` or `fixtures/` are still skipped before
the check, so an unstaged change to a fixture stops nothing.

`unstaged-files` is the same `git diff --name-only` as
`lint/unstaged-files`. `fmt` keeps its own copy, as it already does for
`staged-files`, so that `bb fmt:md` does not load `lint` and the
stratum-lint policy it requires.

## Testing Plan

Run under Babashka with a temporary `MINIFORGE_HOME`:

1. `fmt-test` (new), one test per case: fully staged files are
   formatted; a staged file with unstaged changes is refused and
   nothing is formatted; an unstaged change to a file not staged stops
   nothing; a fixture is neither formatted nor refused; with no staged
   Markdown nothing runs.
2. `task-messages-test`: every `:fmt/` key is in the catalog and
   `fmt.clj` prints no string literal.
3. Mutants, each must fail a test: `md-staged` as on main, formatting
   every staged file; `md-staged` checking fixtures for unstaged
   changes; `fmt.clj` printing a literal string.
4. In a new repository, `fmt/md-staged` with a Markdown file staged in
   part, then staged whole.
5. clj-kondo reports nothing on the changed files, and
   `bb lint:stratum-files` passes on them.

Results:

1. `fmt-test` and `task-messages-test` ran 8 tests with 54 assertions,
   0 failures and 0 errors.
2. The three mutants failed 1, 1 and 2 assertions.
3. In the new repository, the file staged in part stopped the run with
   exit 1, the file named, and left the index and working tree as they
   were. Staged whole, it was formatted and the run exited 0.
4. clj-kondo: 0 errors, 0 warnings. `bb lint:stratum-files`: clean.

## Deployment Plan

None. A commit that stages part of a Markdown file now fails in the
pre-commit hook, with the files named.

## Related Issues/PRs

1. PR #277: the wrap step.
2. PR #1459: the same guard for `bb lint:stratum`.

## Checklist

1. [x] Apache header on the new file.
2. [x] New text in the message catalog.
3. [x] Results recorded above.
