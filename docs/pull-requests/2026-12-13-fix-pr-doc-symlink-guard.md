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
3. `execute.clj`: the PR doc is written before the commit (`write-rule-pr-doc!`). When it is not
   written, its anomaly joins the rule's `:files-refused`, the patched files are checked out again
   (`discard-patches!`), and no add, commit, push or `gh pr create` runs. The rule counts no fix and is
   not listed in `:prs`. Without the checkout, its patches would ride, uncommitted, onto the next rule's
   branch.
4. `report.clj`: `write-report!` and `write-work-spec!` write through `create-in-repo!`. Each returns
   the path written, as before, or the anomaly. `compliance-run!` returns the first writer's anomaly in
   place of the plan.
5. Messages: `:execute/symlink-refused` now reads "not read or written", since it also covers the PR
   doc. `:execute/outside-repo-refused` is new.

## Behavior Changes

1. A rule whose PR doc path goes through a link opens no PR. The CLI prints the refusal with the other
   refused files.
2. PR doc names drop characters outside `[a-z0-9-]` from the category and a leading `-` from the title
   part. A Dewey category such as `210` is unchanged.
3. The report writers return a `:fault` anomaly for an I/O error where they threw before.

## Known Limits

1. The repo root itself is not checked for a link, as in `symlinked?`: a repo may sit under a linked
   directory such as `/tmp` on macOS. The root is chosen by the operator, not by the scanned content.
2. The checks and the open are separate steps, and the JVM has no `openat`. A link put in place after
   the first check can lead `createDirectories` to make empty directories outside the repo before the
   recheck refuses the write. A directory swapped for a link between the recheck and the open is still
   followed. `read-in-repo` and `write-in-repo!` document the same limit.
3. On a case-insensitive file system, a repo whose `docs/pull-requests` differs only in case (such as
   `Docs/`) has its PR doc refused, since the real path differs. Patched files are checked the same way.
4. The workflow's `compliance-plan` phase ignores what the report writers return. A refused report is
   not written, but the phase does not fail. Changing that belongs to `workflow-compliance-scanner`.
5. `discard-patches!` checks the patched files out from the index. Like the rest of `execute!`, which
   detaches HEAD at `origin/main` before each rule, it assumes the working tree held no other change to
   those files.
6. `git/branch-slug` still puts the raw category in the branch name. Git refuses a branch name with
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
   is counted, and the only git call is the checkout of the patched file. No commit is made.
3. `a-rule-whose-category-and-title-climb-writes-its-doc-in-the-repo-test`: a category that would climb
   to `outside/` without the reduction. Nothing is written outside, the doc lands in
   `docs/pull-requests/`, and the PR opens. This case commits, since its doc path is safe once reduced.

`report_write_test.clj`: `.miniforge` and `docs/compliance` linked outside; each writer returns the
refusal and writes nothing outside, and `compliance-run!` returns the refusal in place of the plan.

### Results

All `compliance-scanner` and `workflow-compliance-scanner` test namespaces, plus the cli's `scan-test`:
191 tests, 824 assertions, 0 failures, 0 errors.

### Mutants

Each mutant was applied in memory and the four new test namespaces plus `symlink-test`,
`execute-test` and `pr-review-test` were run (baseline: 38 tests, 167 assertions, all passing). Each
was killed:

1. G1, the link check before any directory is made, removed: 2 failures.
2. G2, the parent real-path recheck removed: 2 failures.
3. G3, `NOFOLLOW_LINKS` dropped from the create open: 2 failures.
4. G4, the check for a path that leaves the root removed: 2 failures, 1 error.
5. G5a, the category not reduced to a segment: 5 failures.
6. G5b, the title not reduced to a segment: 11 failures.
7. G5c, the segment keeping `.` and `/`: 6 failures.
8. G6, the PR opened although the doc was refused: 9 failures.
9. G7, the doc refusal left out of `:files-refused`: 3 failures.
10. G8, the patched files not checked out again: 3 failures.
11. R1, the report writers spitting through links again: 6 failures.
12. R2, `compliance-run!` returning the plan after a refused write: 2 failures.

## Deployment Plan

None.

## Related Issues/PRs

1. #2025: the guard for patched files this PR extends.

## Checklist

- [x] Every component of the PR doc path is checked for a link before any directory is made
- [x] The open does not follow a final link, and the parent's real path is checked after it is made
- [x] The file name is one safe segment
- [x] A refused doc stops its rule's commit, push and PR, and is reported in `:files-refused`
- [x] The report writers use the same write
- [x] One mutant per guard, each killed
