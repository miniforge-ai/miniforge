<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# fix(compliance-scanner): the PR doc and report writes go through no symbolic link

## Overview

`execute!` writes one PR doc per rule under `docs/pull-requests/` in the scanned repo. The write made
the parent directories and followed every link on the way. The scanned repo's tree is untrusted, so a
link at `docs`, `docs/pull-requests` or the doc's own path sent the write outside the repo. The doc's
file name was also built from the rule's `category` and `title` with no check, so a `/` or `..` in
either could climb out of `docs/pull-requests/`.

PR #2025 added a guard for the patched files: `patch-file!` refuses a linked file. The PR doc write
skipped it. This PR puts that write behind the same guard, and a refused doc stops its rule before the
commit. The delta report and work spec writers (`.miniforge/compliance-report.edn`,
`docs/compliance/<date>-compliance-delta.md`) had the same gap and now use the same write.

## Motivation

An automated security review flagged the PR doc write after #2025 merged. The gap predates #2025. The
report writers turned up in the self-review of this change.

## Layer

Domain: `compliance-scanner` only. Base branch: `main`.

## Changes in Detail

1. `symlink.clj`: `create-in-repo!` writes a new or existing file under a repo root.
   1. Before making any directory it refuses a path that is absolute or has a `..` component, and a
      path that is, or sits under, a link (`symlinked?`, the check `patch-file!` uses).
   2. After making the directories it checks that the file's directory is where it sits under the
      root's real path. Then it opens the file with `CREATE` and `NOFOLLOW_LINKS`.
   3. A link found by any check gives the same `refusal` the patched files get. A path that leaves the
      root gives an `:invalid-input` anomaly with reason `:outside-repo`. Any other I/O error gives a
      `:fault`.
2. `execute_pr_doc.clj`:
   1. `write-pr-doc!` writes through `create-in-repo!` and returns the path written or the anomaly.
   2. `pr-doc-filename` reduces `category` and `title` to `[a-z0-9-]` (`file-name-segment`). The file
      name is one segment directly under `docs/pull-requests/`, with no separator, no `..` and no
      leading dot.
3. `execute.clj`, per rule:
   1. The PR doc path is checked (`symlink/create-refusal`) before any file is patched. A refused path
      joins the rule's `:files-refused`, and nothing is patched, so nothing needs undoing.
   2. The doc is written before the commit (`write-rule-pr-doc!`). If that write still refuses, as when
      a link appears after the check, each patched file is written back to the text read before its
      patch (`restore-patched!`, through `symlink/write-in-repo!`). Git is not used, so no file name is
      read as a pathspec.
   3. A file not restored is refused, with a `:rollback-failed` anomaly, and `execute!` runs no later
      rule, which could commit that fix.
   4. A refused doc means no add, commit, push or `gh pr create`. The rule counts no fix and is not
      listed in `:prs`.
4. `execute.clj`, `execute!`: a repo whose tracked files hold uncommitted changes
   (`execute-git/clean-tree?`, `git status --porcelain --untracked-files=no`) gets no fix, and
   `:files-refused` holds one `:conflict` anomaly with reason `:dirty-tree`. Each rule detaches HEAD at
   `origin/main` and stages its patched files, so an uncommitted change would ride onto a rule branch and
   into its commit. Untracked files are left out: the workflow's plan phase writes its report and work
   spec into the repo just before execute.
5. `report.clj`: `write-report!` and `write-work-spec!` write through `create-in-repo!`. Each returns
   the path written, as before, or the anomaly. `compliance-run!` returns the first writer's anomaly in
   place of the plan.
6. Messages: `:execute/symlink-refused` now reads "not read or written", since it also covers the PR
   doc. `:execute/outside-repo-refused`, `:execute/dirty-tree-refused` and `:execute/rollback-failed`
   are new.

## Behavior Changes

1. A rule whose PR doc path goes through a link opens no PR. The CLI prints the refusal with the other
   refused files.
2. PR doc names drop characters outside `[a-z0-9-]` from the category and a leading `-` from the title
   part. A Dewey category such as `210` is unchanged.
3. The report writers return a `:fault` anomaly for an I/O error where they threw before.
4. `execute!` refuses a working tree with uncommitted changes to tracked files, and `mf scan --execute`
   prints the refusal. Before, those changes were carried across the rule branches and could be
   committed with a fix.

## Known Limits

1. The repo root itself is not checked for a link, as in `symlinked?`: a repo may sit under a linked
   directory such as `/tmp` on macOS. The root is chosen by the operator, not by the scanned content.
2. The checks and the open are separate steps, and the JVM has no `openat`. A link put in place after
   the first check can lead `createDirectories` to make empty directories outside the repo before the
   recheck refuses the write. A directory swapped for a link between the recheck and the open is still
   followed. `read-in-repo` and `write-in-repo!` document the same limit.
3. On a case-insensitive file system, a repo whose `docs/pull-requests` differs only in case (such as
   `Docs/`) has its PR doc refused, since the real path differs. Patched files are checked the same way.
4. The workflow's `compliance-plan` phase ignores what the report writers return. PR #2956 fixes that
   in `workflow-compliance-scanner`; it is split out to keep this PR under the line budget.
5. The dirty-tree check skips untracked files, because the plan phase writes its report and work spec
   into the repo before execute. An untracked file at a rule's PR doc path is overwritten and committed
   on the rule's branch, and the next checkout of `origin/main` deletes it from the tree. A plan made
   from another HEAD can name an untracked file, which meets the same end. The byte restore covers
   neither. #2963 tracks the fix, left out to keep this PR under the line budget. A rerun on the same day, in a repo
   that tracks that day's `docs/compliance/` work
   spec, is refused as dirty once the plan phase rewrites it.
6. A rule whose commit fails leaves its fix and PR doc in the tree, which the next rule's checkout
   carries. That predates this PR; the dirty-tree check runs once, before the first rule.
7. `git/branch-slug` still puts the raw category in the branch name. Git refuses a branch name with
   `..` or `:`, so this cannot write a file, but such a rule's git commands fail. Not changed here.

## Testing Plan

Each fixture is a temp directory holding `repo/` and `outside/` (`repo_write_fixtures.clj`). Every link
points into it. Git and `gh` are recorded, not run.

`create_in_repo_test.clj`, on `create-in-repo!` itself:

1. A plain path is written, with its directories made.
2. `docs/pull-requests` linked, `docs` linked, and the file itself linked to a file outside: each is
   refused with reason `:symlink`, and nothing is made or changed under `outside/`.
3. With `symlinked?` stubbed to miss, as a race would: a linked `docs/pull-requests` is refused by the
   real-path recheck, and a linked file by the no-follow open. Nothing changes under `outside/`.
4. `docs/../../made/x.md` and an absolute path are refused with reason `:outside-repo`, and no
   directory or file is made in the repo or outside it.

`pr_doc_refusal_test.clj`, through `execute!`:

1. `pr-doc-filename-is-one-segment-test`: categories and titles holding `/`, `\`, `..` and a leading
   dot give one segment under `docs/pull-requests/`.
2. `a-linked-pr-doc-path-opens-no-pr-test`: the three links above. Each case: nothing changes under
   `outside/`, the doc is listed under `:files-refused` with reason `:symlink`, `:prs` is empty, nothing
   is counted, and no file write, git or `gh` call is made.
3. `a-doc-refused-after-patching-restores-the-files-test`: with `symlinked?` stubbed to miss, the rule
   patches `[ab].clj` and `:(literal)regular.clj`, then the doc write refuses. Both files get their text
   back; `a.clj`, `b.clj` and `regular.clj`, which those names match as pathspecs, are untouched; no git
   call is made.
4. `a-fix-not-undone-ends-the-run-test`: the restore write refuses. The file, the doc and a
   `:rollback-failed` anomaly are refused, and the second rule's file is never patched.
5. `a-dirty-tree-gets-no-fix-test`: `clean-tree?` false gives one `:dirty-tree` refusal, no write and no
   git call.
6. `clean-tree-reads-tracked-changes-only-test`: `clean-tree?` on a clean status, a changed tracked
   file, and a failed `git status`, and the arguments it passes.
7. `a-rule-whose-category-and-title-climb-writes-its-doc-in-the-repo-test`: a category that would climb
   to `outside/` without the reduction. Nothing is written outside, the doc lands in
   `docs/pull-requests/`, and the PR opens. This case commits, since its doc path is safe once reduced.

`report_write_test.clj`: `.miniforge` and `docs/compliance` linked outside; each writer returns the
refusal and writes nothing outside, and `compliance-run!` returns the refusal in place of the plan.

`execute_test.clj`: `skipped-patches-are-not-counted-as-fixed-test` compares the whole `patch-tasks!`
result, so it now expects each patched file's text from before its patch (`:original`).

### Results

All `compliance-scanner` and `workflow-compliance-scanner` test namespaces, plus the cli's `scan-test`:
195 tests, 838 assertions, 0 failures, 0 errors. `execute-repo-config-test` runs `execute!` against a
real repo with a bare origin, so `clean-tree?` is checked there against real `git status` on a clean
tree.

### Mutants

Each mutant was applied in memory and `create-in-repo-test`, `pr-doc-refusal-test`,
`report-write-test`, `symlink-test`, `execute-test`, `pr-review-test` and `execute-repo-config-test`
were run (baseline: 43 tests, 184 assertions, all passing). G5a to G5c ran later against only
`pr-doc-refusal-test` and `symlink-test`, the tests that cover the file name (baseline: 11 tests, 84
assertions, all passing). Each was killed:

1. G1, the link check before any directory is made, removed: 5 failures.
2. G2, the parent real-path recheck removed: 7 failures.
3. G3, `NOFOLLOW_LINKS` dropped from the create open: 2 failures.
4. G4, the check for a path that leaves the root removed: 2 failures, 1 error.
5. G5a, the category not reduced to a segment: 5 failures.
6. G5b, the title not reduced to a segment: 13 failures.
7. G5c, the segment keeping `.` and `/`: 6 failures.
8. G6, the PR opened although the doc was refused: 1 failure.
9. G7, the doc refusal left out of `:files-refused`: 5 failures.
10. E1, the doc path not checked before patching: 3 failures.
11. E2, the patched files not restored after a late refusal: 4 failures.
12. E3, a file not restored left out of `:files-refused`: 1 failure.
13. H1, the run going on after a fix was not undone: 2 failures.
14. H2, no `:rollback-failed` anomaly after a fix was not undone: 2 failures.
15. D1, a dirty tree not refused: 3 failures.
16. D2, `clean-tree?` ignoring a failed `git status`: 1 failure.
17. D3, `clean-tree?` ignoring changed tracked files: 1 failure.
18. R1, the report writers spitting through links again: 6 failures.
19. R2, `compliance-run!` returning the plan after a refused write: 2 failures.

## Deployment Plan

None.

## Related Issues/PRs

1. #2025: the guard for patched files this PR extends.
2. #2956: the workflow's plan phase fails when these writers refuse.
3. #2963: count untracked files in the dirty-tree check.

## Checklist

- [x] Every component of the PR doc path is checked for a link before any directory is made
- [x] The open does not follow a final link, and the parent's real path is checked after it is made
- [x] The file name is one safe segment
- [x] A refused doc stops its rule's commit, push and PR, and is reported in `:files-refused`
- [x] The doc path is checked before patching; a later refusal restores the files without git, and a
      failed restore stops the run
- [x] A dirty tree gets no fix
- [x] The report writers use the same write
- [x] One mutant per guard, each killed
