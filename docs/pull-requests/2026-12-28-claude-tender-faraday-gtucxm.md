<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# style: format Clojure with cljfmt in pre-commit and CI

## Overview

Nothing formatted Clojure in this repository: no pre-commit step, no CI job (#3542 made the guidelines say so). This
PR adds cljfmt. `bb pre-commit` formats the staged Clojure files, CI fails when any tracked Clojure file is not
formatted, and one commit formats the whole tree so that check starts green.

**Base branch**: `main` (`f40d702`). **Depends on**: nothing.

The commits, meant to be read separately:

1. `feat(fmt)`: the cljfmt tasks, their configuration and tests.
2. `build`: the `bb` tasks, the pre-commit step, the CI step and the docs.
3. `style`: the output of `bb fmt:clj:all`, whitespace only.
4. `docs(pull-requests)`: this file.
5. The later `fix(fmt)` and `docs` commits: Copilot's review findings, described under commit 1 below. A partially
   staged file's staged content is checked, not its working tree; tracked paths are read with `git ls-files -z`; a
   staged rename is formatted under its new path; a failed git listing fails the task; re-staging takes paths
   literally.

The operator asked for the change as one PR. It also cannot be split along `pr-layering` (dewey 722) lines and merge
in order: with commit 2 and without commit 3, CI's new check fails on every PR; with commit 3 and without the check,
nothing keeps the tree formatted. The PR is over the 600-line PR budget because of commit 3, and its description
carries the override.

## Motivation

The operator decided to adopt cljfmt (follow-up to #3542). Without a formatter, indentation drifted. With the
configuration below, cljfmt changes 1345 of the 5543 tracked Clojure files, nearly all of it indentation. Of the
12,742 lines it replaces, 12,551 come back with only their indentation changed, and 17 lose a trailing space or a
space before a closing bracket. The other 174 are in hunks that also remove a blank line or move a closing bracket up
to the line before, and come back as 166 lines.

## Changes in Detail

### Commit 1: cljfmt tasks (`tasks/fmt.clj`)

- `fmt/clj-staged` formats the staged Clojure and Babashka sources and re-stages them. A file that also has unstaged
  changes is not fixed, because fixing it would rewrite the working-tree file and re-staging it would commit the
  changes left out; `lint/stratum-staged` does not fix one either. `fmt/copy-index` copies its staged content out of
  the index (`git checkout-index`) into a temporary directory, and cljfmt checks the copy, so the check covers what
  the commit holds. An unformatted one fails the commit.
- The staged listing stays line-separated, so it matches `lint/unstaged-files`. A path git quotes there (non-ASCII
  characters) is skipped by the hook and caught by CI: `fmt/tracked-files` reads `git ls-files -z`. Reading only the
  staged listing NUL-separated would mistake a quoted partially staged path for a fully staged one, and fixing and
  re-staging it would commit its unstaged changes.
- Merge commits are not exempt, unlike `bb commit-budget` and `bb lint:stratum`. Those exemptions keep incoming
  files that were already gated from blocking a merge. CI keeps `main` formatted, so incoming files pass cljfmt
  unchanged; what it changes in a merge is the branch's own lines, in files both sides changed.
- `fmt/staged-files` lists renames too (`--diff-filter=ACMR`), by their new path, so a file renamed and edited in
  one commit is formatted. The hook's prose check already lists renames the same way. `bb fmt:md` shares the listing,
  so it now formats a renamed Markdown file as well. `lint.clj` keeps its own listing, which leaves renames out
  (`--diff-filter=ACM`), so clj-kondo and stratum-lint still skip a renamed file; that predates this PR.
- `fmt/staged-files` and `fmt/tracked-files` run git with `p/shell`, which throws when git fails. With `p/sh`, a
  failed listing (an unreadable index) read as no files, and `bb fmt:clj:check` passed having checked nothing.
- `lint/unstaged-files`, which tells a partially staged file from a fully staged one, now throws when git fails too.
  An empty listing would have passed every partially staged file off as fully staged, so `fmt/clj-staged` would fix
  and re-stage it and commit its unstaged changes. `lint/stratum-staged` reads the same listing and is covered the
  same way.
- `fmt/restage` runs `git --literal-pathspecs add`. A plain `git add -- a[1].clj` reads the path as a glob, which
  also matches `a1.clj`, and stages that file's unstaged changes. `fmt/md-staged` now re-stages through
  `fmt/restage` too, in place of its own `git add` per file. `stratum.clj`'s re-stage still uses a plain
  `git add --`; that predates this PR.
- `fmt/clj-all` runs cljfmt's `:check` or `:fix` over every tracked Clojure file.
- `fmt/clj-sources` selects paths by cljfmt's own default file pattern (`.clj`, `.cljs`, `.cljc`, `.cljx`, `.bb`)
  outside `.clj-kondo/imports/`, which holds the clj-kondo configs libraries ship.
- `fmt/cljfmt` runs the release pinned in `tasks/fmt/cljfmt.edn` (cljfmt 0.16.6), started with that file in place of
  the workspace's `bb.edn` and with `--deps-root /`, the way stratum-lint's pinned tool starts. cljfmt needs nothing
  of the workspace and, once resolved, starts without Java.
- `fmt/run-batched` passes paths 200 at a time, which keeps every command line under Windows' limit.
- Its messages are in the bb-task catalog (`tasks/config/bb-tasks/messages/system.edn`, `:fmt/*`).
- `.cljfmt.edn` keeps cljfmt's defaults and adds `:extra-indents` for `try+`, `let-ok`, `when-let-ok` and the test
  guards `when-docker`, `when-task-runner`, `when-clojure-image` and `when-k8s`, indenting them like `try`, `let`,
  `when-let` and `when`. Editors that format with cljfmt read the same file.
- `development/test/fmt_test.clj` pins the file selection, the NUL-separated tracked listing, a staged rename's new
  path (in a temporary repository), that a failed git listing throws, that re-staging `a[1].clj` leaves `a1.clj`
  unstaged, the batching, the
  fix-or-check split, that the index copy holds the staged content and not the working tree's (in a temporary
  repository), the failing exit, and that the pinned cljfmt reads `.cljfmt.edn` (a `try+`/`let-ok` sample passes the
  check only with it).

How the configuration was chosen. These measurements were taken on `main` at `303de88`.

- With cljfmt's defaults, 1625 files and about 17,500 lines changed. The largest causes were `try+` bodies (1199
  lines) and `let-ok` bodies (510 lines), which the defaults indent as function arguments. The `:extra-indents` above
  bring this down to 1345 files.
- On an 800-file sample, community argument indentation changed 238 files and 1793 lines. `cursive` changed 580
  files and 6785 lines, and `zprint` 578 files and 6653 lines. The default, community, stays.

### Commit 2: wiring (`bb.edn`, `.github/workflows/ci.yml`, docs)

- New tasks: `bb fmt:clj` (staged), `bb fmt:clj:all` (fix every tracked file) and `bb fmt:clj:check` (CI).
- `bb pre-commit` runs `fmt:clj` after `lint:stratum`, so the layout stratum-lint regroups is formatted too.
- CI's Lint job runs `bb fmt:clj:check` and uploads `cljfmt.log` with the other lint logs.
- Docs:
  - `docs/development-guidelines.md`: its Enforcement section lists the new pre-commit step and the CI check, in place
    of "no pre-commit step or CI job runs cljfmt".
  - `CONTRIBUTING.md`: its Code Style section names cljfmt.
  - `agents.md`: its task list names `bb fmt:clj`.

### Commit 3: the reformat

The output of `bb fmt:clj:all` and nothing else: 1345 files, 12,734 insertions and 12,742 deletions. Only Clojure and
`.bb` files changed; no `.cljs` file needed a change. Eight files lose a line: in six cljfmt removed a doubled blank
line, in two it moved closing brackets that stood on their own line up to the line before. Every other file keeps
its line count. No added line ends in whitespace. `bb fmt:clj:check` passes on the
result.

### Not in this PR

- **A `:format/formatters` entry for the implement phase's `:format` gate.** The gate starts the declared command in
  the task's checkout within a time limit. A cljfmt not yet resolved there starts Java and downloads from Clojars
  first. The `:lint` gate's commands are held to starting without Java (`development/test/lint_gate_commands_test.clj`).
  So declaring cljfmt there is a separate change. The guidelines still say this repository declares no formatter.
- **stratum-lint's autofix of the reformatted files** (see below).
- **`bb fmt:md` and partially staged Markdown.** `fmt/md-staged` fixes and re-stages every staged Markdown file,
  including one with unstaged changes, which it then commits. That predates this PR; it is a separate change to
  `bb fmt:md`'s behavior.

## Pre-commit on the reformat commit

Every commit but 3 passed `bb pre-commit`, run by hand because this clone has no hooks installed.

Commit 3 ran each `bb pre-commit` step separately: `commit-budget` (overridden, with the rationale in
`MINIFORGE_COMMIT_BUDGET_OVERRIDE`), `poly:check`, `lint:clj`, `fmt:clj`, `fmt:md`, `test:precommit` and
`test:graalvm`, all passing. The one step left out is `lint:stratum`, which runs `--fix` over every fully staged
`.clj`/`.cljc` file and re-stages it. On `main` its fix already regroups 135 of these files, and 74 have findings it cannot
fix (73 SL003, 1 SL007). Running it here would have put that regrouping, which is not formatting, into this PR, and
failed on findings that exist on `main`. Run over the 1343 `.clj`/`.cljc` files of commit 3, and over the same files
before the reformat, stratum-lint rewrites the same 135 files and reports the same 74 findings. The reformat
changes nothing it checks.

## Testing Plan

Behavior: commit 3 is whitespace only, checked file by file against its parent in three ways.

1. **Stripped text.** With spaces, tabs and line breaks removed, all 1345 files are identical before and after.
2. **Reader forms.** Each file was read with the Clojure reader before and after, with `*read-eval*` off, reader
   conditionals preserved, unknown tags read as tagged literals, aliases resolved to themselves, and metadata
   printed. The printed forms are identical for all 1345 files, once gensym numbers are normalized. This covers
   strings, characters and regexes, whose whitespace check 1 cannot see. A control with one space added inside a
   docstring was reported as a difference.
3. **stratum-lint**, as above.

The new code:

- `fmt-test` (11 tests), `lint-test` and `task-messages-test` pass, including the run of the real pinned cljfmt.
- `bb test:dev` ran 190 tests. Three failed in this session's container for reasons outside this PR: two because the
  JVM's locale was not UTF-8, so paths with non-ASCII names could not be made, and one because
  `ssh-keygen` was not installed. Run again with `LC_ALL=C.UTF-8` and `ssh-keygen` installed, their namespaces pass.
- cljfmt reads a file with CRLF line endings, passes it when formatted, and keeps CRLF when it fixes one, so the
  CRLF note in `docs/platform-support.md` needs no change.
- `bb pre-commit` (commits 1 and 2) runs the new `fmt:clj` step on the staged task and test files and leaves them
  unchanged.
- `bb fmt:clj:check` fails on `main` (1345 files) and passes on this PR's head.

CI runs the rest: on this PR, `bb test:since-stable` tests every brick the reformat changed and the bricks that
depend on them.

## Deployment Plan

Merges to main. After it merges:

- A branch that predates it conflicts wherever it changed lines the reformat also touched. Running `bb fmt:clj:all`
  on the branch and committing that before merging `main` limits conflicts to those lines. That commit may need the
  commit-budget override.
- A PR that adds unformatted Clojure fails CI's Lint job until `bb fmt:clj:all` (or the pre-commit hook) formats it.
- `git blame` can skip the reformat with a `.git-blame-ignore-revs` entry for this PR's squash commit, which exists
  only after the merge.

## Related Issues/PRs

- #3542: the guidelines said nothing runs cljfmt.
- miniforge-ai/miniforge-standards#165: pre-commit-discipline's test claim.

## Checklist

- [x] cljfmt tasks with tests
- [x] Pre-commit step and CI check
- [x] Docs updated: development guidelines, CONTRIBUTING, agents.md
- [x] Reformat verified whitespace-only (stripped text, reader forms, stratum-lint)
- [x] `bb pre-commit` passes on commits 1 and 2; commit 3 ran every step except `lint:stratum` (see above)
- [x] PR doc
- [ ] CI green
- [ ] Copilot review addressed
