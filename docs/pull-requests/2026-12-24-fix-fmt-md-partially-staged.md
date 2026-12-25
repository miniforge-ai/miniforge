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

It also stops the commit when either git listing fails, naming the
command and git's error: before, a failed listing's empty output read
as no files. Both listings run with `-z`, so git quotes no name and a
file such as `résumé.md` is checked; before, its quoted name did not
end in `.md` and the file was skipped. Re-staging passes each name as
a literal pathspec (`git --literal-pathspecs add -- <files>`), so
`notes[1].md` stages that file and not `notes1.md`'s unstaged changes
as well.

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
| `tasks/fmt.clj` | `md-staged` reads the files with unstaged changes (`unstaged-files`). If a staged Markdown file is among them, `refuse-partially-staged!` names the files and exits 1 before any file is formatted. Otherwise `format-and-restage!` runs the existing wrap and fix, then one `git --literal-pathspecs add --` of the files. Every git call goes through `git!`, which stops the commit when git fails; the listings run with `-z` (`names`). `staged-by-ext` is folded into `md-staged`, which keeps the file at three layers. Its text moved to the message catalog. |
| `tasks/config/bb-tasks/messages/system.edn` | Five `:fmt/` messages. The old text's emoji are dropped (ui-restraint UI-012). |
| `development/test/task_messages_test.clj` | `fmt.clj` joins the task files that route all their text through the catalog. |
| `development/test/fmt_test.clj` (new) | `md-staged`'s dispatch. |
| `development/test/fmt_git_test.clj` (new) | `bb fmt:md` run by bb in a scratch repository. |

Files under `test-resources/` or `fixtures/` are still skipped before
the check, so an unstaged change to a fixture stops nothing.

`unstaged-files` is `lint/unstaged-files`'s `git diff --name-only`,
with `-z` and an exit check. `fmt` keeps its own copy, as it already
does for `staged-files`, so that `bb fmt:md` does not load `lint` and
the stratum-lint policy it requires.

`fmt_git_test` is in `development/test`, beside `fmt_test`, although
each case takes longer than 100 ms. The Polylith placement rule sorts
brick tests between `components/<name>/test` and `projects/<name>/test`;
`tasks/*.clj` belongs to no brick or project, no project's test
classpath has `tasks/`, and `development/test` is where the task tests
run, `commit_budget_test`'s scratch-repository cases among them.

## Testing Plan

Run with a temporary `MINIFORGE_HOME`:

1. `fmt-test` (new), one test per case: fully staged files are
   formatted, and a Clojure file among them is left out; a staged file
   with unstaged changes is refused and nothing is formatted; an
   unstaged change to a file not staged stops nothing; a fixture is
   neither formatted nor refused; with no staged Markdown nothing runs.
   Its dispatch helper now stubs `staged-files`, as `staged-by-ext` is
   gone; the test names are unchanged.
2. `fmt-git-test` (new), each case running `bb fmt:md` in a scratch
   repository with its own empty git config:
   1. `résumé.md` staged with an unstaged change: exit 1, the file
      named, and the index (`git ls-files -s`) and the file as they
      were.
   2. A directory that is not a repository: exit 1, and the failed
      `git diff --cached` command named.
   3. `notes[1].md` staged whole and `notes1.md` with an unstaged
      change, with a `markdownlint` stub that changes nothing on PATH:
      exit 0, `notes[1].md` the only staged file, and `notes1.md`'s
      change still unstaged.
3. `task-messages-test`: every `:fmt/` key is in the catalog and
   `fmt.clj` prints no string literal.
4. Mutants, each must fail a test: the listing's exit unchecked;
   the listings without `-z`; the add without `--literal-pathspecs`;
   the refusal without its exit; `md-staged` formatting a partially
   staged file; `fmt.clj` printing a literal string.
5. clj-kondo reports nothing on the changed files, and
   `bb lint:stratum-files` passes on them.

Results: `fmt-test`, `fmt-git-test` and `task-messages-test` ran 11
tests, 65 assertions, 0 failures, 0 errors. Each of the six mutants of
item 4 failed a test, in the order listed: 2 failures; 3 failures; 2
failures; 1 failure; 4 failures; 2 failures. The `fmt-git-test` cases
take 187 ms to 644 ms; the others take 91 ms or less. clj-kondo: 0
errors, 0 warnings. `bb lint:stratum-files`: clean.

## Deployment Plan

None. A commit that stages part of a Markdown file now fails in the
pre-commit hook, with the files named.

## Related Issues/PRs

1. PR #277: the wrap step.
2. PR #1459: the same guard for `bb lint:stratum`.
3. Copilot's threads 5056172809, 5056172837 and 5056172845 on this PR.

## Checklist

1. [x] Apache header on the new file.
2. [x] New text in the message catalog.
3. [x] Results recorded above.
