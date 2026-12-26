<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# fix(tasks): the pre-commit hook lints and formats renamed files

## Overview

The pre-commit hook's lint and format steps listed staged files with `git diff --cached --name-only
--diff-filter=ACM`. `git diff` detects renames by default, so a staged rename shows as `R` and was left out. A
file renamed and edited in the same commit was never linted or formatted by the hook. Both steps now take their
list from one function, `staged/files`, which adds `R` and lists a rename under its new name. It reads the paths
NUL-separated (`-z`), so a name git would otherwise quote, such as `café.clj`, is matched by its extension. The
list of paths with unstaged changes is read the same way, so the stratum step's partly staged check matches a
rename's name in both lists. The Markdown step now only checks a file with unstaged changes, as the stratum step
does, instead of fixing it and staging the whole file.

## Motivation

A commit that moved two test-support files as renames left them out of the hook's clj-kondo run. Run with
`--cache true`, clj-kondo then checked their callers against the files' old cached analysis and reported a false
arity error, which failed an unrelated merge commit. A renamed file with a real lint error would have passed the
hook the same way. CI lints from a fresh cache, so it was not affected.

## Changes in Detail

1. `tasks/staged.clj`, new: `staged/files`, the staged paths that are added, copied, modified or renamed, the new
   name for a rename. Deleted paths stay out, since there is no file to check. With `-z`, git does not quote a
   path with a non-ASCII letter, a tab or a `"`, so the path keeps its own extension. `staged/unstaged`, the
   paths with changes left unstaged, reads them through the same `staged/names`.
2. `tasks/lint.clj` and `tasks/fmt.clj`: their identical `staged-files` functions are removed, and each
   `staged-by-ext` calls `staged/files`. `lint/unstaged-files` calls `staged/unstaged`. With `-z` on the staged
   list alone, a staged rename to `café.clj` with an unstaged edit was listed staged as `café.clj` but unstaged
   as `"caf\303\251.clj"`, so `stratum-staged` took it as fully staged and would have restaged the unstaged edit
   after its autofix.
3. `tasks/fmt.clj`, `md-staged`: it restaged every Markdown file it formatted with `git add`, which also staged
   changes left unstaged. Listing renames as well would have done that to a renamed, partly staged file too. It
   now splits the files by `staged/unstaged`. A fully staged file is wrapped, fixed and restaged (`fix-md!`). A
   partly staged one is only checked (`check-md-only!`): its staged content, `git show :<path>`, goes to
   `markdownlint --stdin` with the repository's lint config, so the check reads what the commit holds, not the
   working tree. A finding fails the commit with a message naming the file, to stage it fully or fix the staged
   content by hand. The two messages are in the task catalog.

## Testing Plan

1. `development/test/staged_test.clj`, `test-a-renamed-file-is-checked-under-its-new-name`: in a scratch
   repository under java.io.tmpdir, with the `GIT_*` environment dropped and empty config scopes, it stages two
   renames with an edit, one of them to `café.clj`, plus an added file, a modified file and a deleted file. It runs
   the zero-arity `staged/files` in its own bb process in that repository and expects the two new names as they
   are, the added and the modified file only, and no unstaged path. After a further edit to `café.clj`,
   `staged/unstaged` lists `café.clj`.
2. Mutants, each failing that test:
   1. The old filter, `--diff-filter=ACM`: the renames are missing.
   2. No `-z`, split on lines: `café.clj` comes back as `"caf\303\251.clj"`.
   3. The unstaged list read without `-z`: it holds `"caf\303\251.clj"`, not `café.clj`.
3. `test-markdown-with-unstaged-changes-is-checked-not-restaged`: with a stub `markdownlint` on PATH that logs
   its calls, it stages a Markdown file and leaves a further edit unstaged, and stages a second file fully. After
   `fmt/md-staged`, the first file's staged content is unchanged and its edit is still unstaged. The stub was
   called with `--stdin` for it and `--fix` only for the second file. Then a finding is staged and removed by an
   unstaged edit: the stub fails on the staged content, the step exits 1, and nothing more is staged.
4. Mutants, each failing that test: every file fixed and restaged (3 failures), a finding that does not fail the
   commit (1), and the working-tree file linted instead of the staged content (2).
5. `lint-test` passes unchanged. `bb lint:clj`, `bb fmt:md`, `bb lint:stratum-files` and `bb commit-budget` run
   over this change's own staged files.

## Deployment Plan

Developer tooling only. The next commit that stages a rename has the renamed file linted and formatted.

## Related Issues/PRs

None.

## Checklist

- [x] Apache header on every Clojure source
- [x] Test for the change, with a mutant that fails it
