<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# fix(compliance-scanner): count untracked files in the dirty-tree check

## Overview

PR #2943 makes `compliance-scanner/execute!` refuse a dirty tree before any rule runs
(`execute-git/clean-tree?`). That check leaves out untracked files, because the workflow's plan phase
writes its report and work spec into the repo before execute runs. The run can still overwrite an
untracked file and then lose it:

1. An untracked file at a rule's PR doc path, `docs/pull-requests/<date>-fix-<category>-<title>.md`,
   is overwritten and committed on the rule's branch. The next rule's checkout of `origin/main`
   deletes it from the tree. A failed run earlier the same day leaves such a file.
2. `execute!` patches whatever files its plan names. A plan made from another HEAD can name a file
   that is untracked in this tree. That file is committed with its fix and deleted the same way.

The byte restore in #2943 covers only patched files, and only when a PR doc is refused after
patching, so it covers neither case. This PR counts untracked files as dirty, leaving out the plan
phase's own outputs. Changes to tracked files are checked everywhere, as before, and the rule's commit
takes only its own paths, so a staged change cannot ride along in its PR. A commit git refuses is
undone like a refused PR doc: before, the run pushed the rule's branch with no commit on it and
reported the failed `gh pr create` as a PR, and the patched files stayed modified for the next rule.
After a commit, the push was not checked either, and a `gh pr create` that prints no URL, as for a PR
that already exists or a branch that was never pushed, gave `:pr-url ""`, which `execute!` counted as
a PR, since "" is truthy. A `gh` that did not start threw out of `execute!`, leaving the checkout on the
pushed branch. All are now refusals. The scanned repo names the files a rule patches,
and `git add` took them with no `--`, so a file named `-f` forced in an ignored file the plan named.
Both `git add` and `git commit` read a name such as `*` as a pattern, which could stage or commit
other files. Both now take each name as a literal path. After a failed commit, the PR doc was
checked out from HEAD, or deleted when that checkout failed. An index lock fails it too, so a doc HEAD
tracks could be deleted. An ignored file already at the doc path passed the clean check, was
overwritten, refused by `git add`, then deleted. Now a file HEAD does not track at that path refuses
the rule before any write, and a failed commit writes the doc's earlier text back, deleting the doc
only when the run created it.

A plan from the scan itself does not name untracked files. Content-scan rules read the files
`repo-index/build-index` lists from `git ls-tree -r HEAD`, and the exceptions-as-data walk is never
auto-fixable. A stale plan still can, and an ignored file passes the clean check: when the same rule
patched `.gitignore` so it stopped ignoring that file, `git add` took the file, the PR pushed it, and the
return to the start branch deleted it. Now a planned file HEAD does not track is refused before it is
read.

The run now reads the files it writes back exactly. Before, a file whose bytes are not UTF-8 was read
with each bad byte replaced, and the patch, or a restore after a failed commit, wrote the replacements
back. Now such a PR doc refuses its rule before any write, and such a file to patch is refused and not
written, as a linked file is.

The run also opens no path under the repo that is not a regular file. A FIFO at the PR doc path, which
an ignored path lets past the clean-tree check, made the run wait forever on the rule branch: at
`doc-before`'s read in this PR, and at the doc write on `main`. Such a path is now refused before any
open.

MINIFORGE_PR_BUDGET_OVERRIDE: the diff passes 600 lines with the fixes for four Copilot findings from
merge-gate reviews: on 2bbf73a41, the files execute writes back were read with a lenient UTF-8 decode;
on 7c0f241a9, a FIFO at the PR doc path hung the run; on 635eff9f9, an ignored file a stale plan named
was committed and then deleted; on 0dbda1b47, a `gh` that did not start left the checkout on the
pushed branch. It also fixes a delete guard that 741647009, in
this PR, added and that a fresh review found to fail open on a stat error, and `patch-file!`'s own read,
which the merge-gate review of a0578efe7 found still lenient. Each fix changes the restore paths this PR
adds and cannot land apart from them.

## Motivation

Issue #2963, found while tracing #2943's dirty-tree check. It was left out of #2943 to keep that PR
under the line budget.

## Layer

Domain: the `compliance-scanner` component only. It builds on #2943, merged to `main` as 58c5eb3b5.

## Changes in Detail

1. `execute_git.clj`: `clean-tree?` runs two checks, and the tree is clean when both print nothing:
   1. `git status --porcelain --untracked-files=no`, #2943's check of tracked files, staged or not,
      unfiltered.
   2. `git status --porcelain --untracked-files=normal -- ':(exclude).miniforge' ':(exclude)docs/compliance'`.
      Its tracked lines repeat the first check's, so only its untracked lines add to it.
      `--untracked-files=normal` is explicit, so a `status.showUntrackedFiles=no` config cannot turn the
      check off. `.miniforge/` and `docs/compliance/` hold the plan phase's report and work spec.
   `in-head?` is new: `git cat-file -e HEAD:<path>`. `reset-to-origin-main!` checks out with
   `--no-overwrite-ignore`, since git otherwise overwrites a file the current branch ignores at a path
   origin/main tracks. It and `create-rule-branch!` return true when git checked out.
2. `execute.clj`: `commit-and-open-pr!` is split in two:
   1. `commit-rule!` stages and commits with `-- <patched files> <PR doc>`, so only those paths are
      committed, whatever else is staged. Both git calls take the global `--literal-pathspecs`, and
      `git add` now takes `--` too, so a file named `-f` is not an option, and one named `*` or
      `:(literal)n.clj` is not a pattern or pathspec magic. It returns `:committed`. When `git add` or
      `git commit` exits non-zero, it resets the index to HEAD and returns `:failed`, or `:index-left`
      when that reset fails too.
   2. `push-and-open-pr!` pushes and opens the PR, and runs only after a commit. When git does not
      push the branch, it returns a `:push-failed` anomaly and does not run `gh`. When `gh pr create`
      prints no URL, or `gh` does not start (`shell/sh` throws an `IOException`, as when `gh` is not
      installed), it returns a `:pr-failed` anomaly naming the branch it pushed, which stays on the
      remote. The start failure is returned, not thrown, so `execute!` still returns to where it
      started. Either takes the PR's place: `fix-and-pr-for-rule!` adds it to `:files-refused` and
      counts nothing, and the outcome has no `:pr-url`, so `execute!`'s `filterv :pr-url` leaves it out
      of `:prs`.
   Before patching, `fix-and-pr-for-rule!` reads the text at the PR doc path (`doc-before`). A file
   there that HEAD does not track, which after a clean tree is one git ignores, refuses the rule
   (`doc-exists-refusal`), as does one that cannot be read. It handles a failed `commit-rule!` as it
   handles a PR doc refused after patching: `commit-refusal` joins `:files-refused` and each patched
   file is restored (`restore-patched!`). `restore-doc!` then writes the doc path's earlier text back,
   or deletes the doc when the path held nothing; it writes rather than checks out, so the index does
   not affect it. `restore-doc!` also runs after a failed doc write, which can leave a truncated doc,
   and deletes only when `symlink/create-refusal` finds no link on the path, since a delete follows a
   linked `docs` or `docs/pull-requests`, and no directory on the path is a file
   (`symlink/under-a-file?`): `deleteIfExists` raises for a path under a file named `docs`, and any
   other failed delete gives the anomaly. A file
   or doc not restored, or `:index-left`, adds the `rollback-refusal` on which `execute!` stops
   (`halts?`). When git does not check out origin/main or the rule's branch, `checkout-refusal` is the
   rule's only refusal and nothing is patched; `:reset-failed`, for origin/main, ends the run too. The
   `dirty-refusal` and `execute!` docstrings name untracked files. `patch-tasks!` refuses a planned file
   HEAD does not track (`git/in-head?`) before reading it, with a `:conflict` of
   `{:reason :not-in-head}`, built in place: a helper would add a fourth layer to `execute.clj`. The test harnesses that
   record git calls take HEAD to track every file.
3. `symlink.clj`: `read-exact-in-repo` is new. It reads as `read-in-repo` does, through no link, but
   with a UTF-8 decoder that reports malformed or unmappable bytes, which give a `:fault` with
   `{:reason :not-utf8}` (`io-anomaly`, `not-utf8-fault`).
   `read-in-repo` still replaces such bytes, for the scan and the semantic judge, which write nothing
   back. In `execute.clj`, `doc-before` and the `:original` read in `patch-tasks!` use
   `read-exact-in-repo`. A PR doc that is not UTF-8 refuses the rule before any write; a file to patch
   that is not UTF-8 is refused and not written, and the rule's other files are fixed. In
   `execute_patch.clj`, `patch-file!` reads with `read-exact-in-repo` too, since it writes its text
   back: a file whose bytes stop being UTF-8 after the `:original` read is refused, not written with
   each bad byte replaced.
4. `symlink.clj`: `irregular?` is new: the path exists and is neither a regular file nor a link,
   checked with `NOFOLLOW_LINKS`. `create-refusal`, `read-in-repo`, `read-exact-in-repo` and
   `write-in-repo!` check it after the link checks and before any open, and give `not-regular-refusal`
   (`:invalid-input`, `{:reason :not-regular}`). In `fix-and-pr-for-rule!`, `create-refusal` runs
   before `doc-before`, so a FIFO at the PR doc path refuses the rule before it is opened.
   `write-nofollow!` returns nil. `under-a-file?`, for `restore-doc!`, is true when a directory on the
   path is a regular file; a stat that fails is not a file.
5. Messages: `:execute/dirty-tree-refused` names untracked files; `:execute/commit-failed`,
   `:execute/push-failed`, `:execute/pr-failed`, `:execute/pr-not-started` and
   `:execute/doc-exists-refused` are new;
   `:execute/rollback-failed` names no single cause, since a failed commit gives it too.
   `:execute/checkout-failed`, `:execute/untracked-refused`, `:file/not-utf8` and `:file/not-regular`
   are new. `:execute/commit-failed` gives an index lock, not an ignored file, as its example.

## Behavior Changes

1. `execute!` refuses a repo holding an untracked file outside `.miniforge/` and `docs/compliance/`,
   and runs no rule. Commit, stash (`git stash -u`) or ignore the file first.
2. A rule whose fix git does not commit opens no PR, pushes nothing, and leaves its files as they were,
   with a `:commit-failed` refusal.
3. A rule whose branch git does not push is a `:push-failed` refusal, and its fix stays committed on
   the local branch. A rule whose PR `gh pr create` does not open, or whose `gh` does not start, is a
   `:pr-failed` refusal, and its branch stays pushed; delete it or open the PR by hand. Neither is a PR, and neither
   counts its fixes.
4. A rule whose PR doc path holds a file HEAD does not track, such as an ignored file, is a
   `:doc-exists` refusal, and no file is patched. Move the file first.
5. A file the start branch ignores, at a path origin/main tracks, ends the run with a `:reset-failed`
   refusal before any file is patched, where git overwrote it before. Move the file first.
6. A PR doc write refused because a link appeared on its path after the check ends the run with a
   `:rollback-failed` refusal: the doc path cannot be restored through that link. `:files-refused`
   names the doc's `:symlink` refusal twice, once for the write and once for the restore.
7. A PR doc at the rule's path whose bytes are not UTF-8 is a `:not-utf8` refusal, and no file is
   patched. A file to patch whose bytes are not UTF-8 is a `:not-utf8` refusal and is not written.
   Before, a patched file was written back and committed with each bad byte replaced by U+FFFD.
8. Something at the rule's PR doc path that is not a regular file, such as a FIFO or a directory, is a
   `:not-regular` refusal, and no file is patched. Before, a FIFO there made the run wait forever on the
   rule branch, and a directory was an `:io-error` refusal. Any other read or write of such a path, the
   scan's included, is a `:not-regular` refusal, and the path is not opened.
9. A planned file HEAD does not track, such as one git ignores, is a `:not-in-head` refusal and is not
   patched; the rule's other files are fixed and its PR opens. On `main`, `git add` refused an ignored
   file unless the same rule's `.gitignore` patch stopped ignoring it; then the file was committed,
   pushed in the PR, and deleted from the tree by the return to the start branch.

## Known Limits

1. Ignored files do not appear in `git status`, so the clean check does not see them. A plan naming
   one is refused at that file (`:not-in-head`), so a plan cannot fix a file HEAD does not track. A plan
   from the scan names only tracked files.
2. Untracked files under `.miniforge/` and `docs/compliance/` are not checked. Neither directory holds a
   file the scan fixes, and the run writes no PR doc there.
3. The scan and the semantic judge read a file that is not UTF-8 with each bad byte replaced, so a
   content rule can match or miss text next to one. Neither writes the text back.
4. The check for a regular file runs before the open, so a FIFO put in place between the two still
   makes the open wait. That needs local write access to the working tree, since git cannot track a
   FIFO.

## Testing Plan

1. `pr_doc_refusal_test.clj`, `clean-tree-reads-changed-and-untracked-files-test`: a tracked change
   (`M regular.clj`) in the first check and an untracked entry (`?? new.clj`) in the second are each
   dirty, a failed `git status` is dirty, and the two calls carry their flags and exclusions.
2. `execute_repo_config_test.clj`, `test-execute-refuses-a-dirty-tree`, on a real repository with a
   bare origin:
   1. The file the plan fixes is untracked: the run is refused as `:dirty-tree`, opens no PR, and the
      file keeps its text.
   2. An untracked file sits at the rule's PR doc path: the same.
   3. A new file staged under `.miniforge/`, or an unstaged edit to a tracked file under
      `docs/compliance/`: the same.
   4. A staged `notes.txt`, with `clean-tree?` stubbed to pass it: the PR opens, and no commit holds
      `notes.txt`.
   5. Only the plan phase's report and work spec are untracked: the fix runs and opens its PR.
3. `execute_repo_config_test.clj`, `test-execute-refuses-a-file-head-does-not-track`, on a real
   repository whose `.gitignore` lists `ignored.clj`:
   1. A plan naming `ignored.clj` ends with one `:not-in-head` refusal, no PR, no new commit, no branch
      on the origin, a clean `git status --untracked-files=all`, and the file's text unchanged.
   2. One rule patching `.gitignore` so it no longer lists `ignored.clj`, and `ignored.clj`: one
      `:not-in-head` refusal, and the PR opens with `.gitignore` and its doc only. `ignored.clj` stays
      untracked and keeps its text.
4. `pr_doc_refusal_test.clj`, `a-fix-git-does-not-commit-is-undone-test`, with git stubbed so `git add`
   fails: both rules' files are put back, their PR docs deleted, nothing pushed, and each rule refused.
   With the restore refused too, the run ends after the first rule with a `:rollback-failed` refusal.
   The git stubs here and in `symlink_test.clj` now return a result map, as `git!` does.
5. `pr_doc_refusal_test.clj`, `a-pr-gh-does-not-open-is-refused-test`, with `gh` stubbed to print no
   URL: one `:pr-failed` refusal naming the pushed branch, no PR, nothing counted, and the push made.
   With git stubbed so the push fails: one `:push-failed` refusal naming the branch, no PR, nothing
   counted, and `gh` not run. With `shell/sh` stubbed to throw an `IOException`, as for a `gh` that
   does not start: one `:pr-failed` refusal whose message gives the error, nothing counted, and
   `git/return-to!` called once.
6. `execute_repo_config_test.clj`, `test-execute-reads-each-rule-file-name-as-a-path`, on a real
   repository holding tracked files named `-f`, `*`, `:(literal)n.clj`, `n.clj` and `notes.txt`, an
   ignored `ignored.clj` and an untracked plan report:
   1. With `notes.txt` staged and `clean-tree?` stubbed to pass it, a rule patching `-f`, `*` and
      `:(literal)n.clj` opens its PR, whose branch changes those three and the PR doc only, and
      afterwards only `notes.txt` is staged.
   2. A rule patching `-f` and `ignored.clj` refuses `ignored.clj` as `:not-in-head` and opens its PR
      with `-f` and the PR doc, so `-f` was staged as a file, not read as `--force`. `ignored.clj` stays
      untracked.
   `a-fix-git-does-not-commit-is-undone-test`'s git stub, and `execute-refuses-linked-files-test` in
   `symlink_test.clj` where it finds the `add` call, look for the subcommand after the new global
   option.
7. `pr_doc_refusal_test.clj`, with git stubbed so `git add` fails:
   1. `an-index-git-does-not-reset-ends-the-run-test`: with `git reset` failing too, the run ends after
      the first rule with a `:rollback-failed` refusal.
   2. `a-pr-doc-head-tracks-is-put-back-after-a-failed-commit-test`: a doc at the path that HEAD tracks
      gets its text back, not deleted. With that write refused, the run ends with `:rollback-failed`.
8. `pr_doc_refusal_test.clj`, `a-pr-doc-path-that-cannot-be-read-is-refused-before-patching-test`: a
   directory at the doc path is refused as `:not-regular`, and no file is patched or staged.
9. `execute_repo_config_test.clj`, `test-execute-refuses-a-pr-doc-path-head-does-not-track`, on a real
   repository that ignores `docs/pull-requests/`: an existing doc at the path is refused as
   `:doc-exists`, keeps its bytes, and the rule's file is not patched.
10. `pr_doc_refusal_test.clj`:
    1. `a-pr-doc-path-linked-before-its-delete-ends-the-run-test`: the git stub replaces
       `docs/pull-requests` with a link while the commit fails. The same-named file outside keeps its
       text, and the run ends with `:rollback-failed` before the later rule.
    2. `a-pr-doc-write-that-fails-part-way-is-undone-test`: the doc writer writes part of the doc and
       returns an `:io-error`. A doc the run created is deleted, one HEAD tracks gets its text back,
       and the patched file is restored.
    3. `a-failed-checkout-patches-nothing-test`: a failed reset to origin/main ends the run with
       `:reset-failed`, a failed branch checkout refuses each rule as `:branch-failed`, and neither
       patches a file or runs git.
11. `execute_repo_config_test.clj`, `test-execute-keeps-an-ignored-file-origin-main-tracks`, on a real
    repository whose `work` branch ignores a doc that origin/main tracks: the run is refused as
    `:reset-failed`, the ignored doc keeps its text, and the repo stays on `work`, unpatched.
12. `pr_doc_refusal_test.clj`, `a-file-that-is-not-utf-8-is-refused-with-its-bytes-test`, with `git add`
    failing: a Latin-1 PR doc that HEAD tracks, then a Latin-1 file to patch, are each refused as
    `:not-utf8` and keep their bytes. `patch-file!` itself, called on the Latin-1 file as after a
    change since the run read it, gives `:not-utf8` and keeps its bytes.
13. `pr_doc_refusal_test.clj`, `a-file-named-docs-refuses-each-rule-and-the-run-goes-on-test`: with a
    file at `docs`, each rule's doc write is one `:io-error` refusal, its patched file is restored, and
    the run goes on to the next rule.
14. `symlink_test.clj`, `a-fifo-is-refused-and-never-opened-test`: `read-in-repo`,
    `read-exact-in-repo`, `write-in-repo!`, `create-in-repo!` and `create-refusal`, each given its own
    FIFO, are each a `:not-regular` refusal.
15. `pr_doc_refusal_test.clj`, `a-fifo-at-the-pr-doc-path-is-refused-before-any-open-test`: a FIFO at
    the doc path is refused as `:not-regular`, and no file is patched or staged. This test and the one
    before run under `repo-write-fixtures/within-deadline` and are skipped where there is no `mkfifo`.
    A call that has not returned in 10 seconds fails, and the FIFO is then opened at both ends and
    deleted, which ends the waiting open.
16. `pr_doc_refusal_test.clj`, `a-pr-doc-whose-delete-fails-ends-the-run-test`: `git add` fails after
    search permission is taken off `docs/pull-requests`, and in a second run off `docs`, so the doc can
    be neither stat'd nor deleted.
    The refusals are `:io-error`, `:commit-failed` and `:rollback-failed`. The test is skipped where
    the permission is not enforced, as for root.

### Results

All `compliance-scanner` and `workflow-compliance-scanner` test namespaces, plus the cli's `scan-test`
and `scan-execute-test`, and the semantic analyzer's `judge-test`: 229 tests, 1011 assertions, 0 failures, 0 errors.

After `patch-file!`'s read was made exact and planned files HEAD does not track were refused, the
`compliance-scanner` suite under Babashka: 175 tests, 652 assertions, 0 failures, 0 errors. After
the merge of main with #3255 and the `gh` start refusal: 177 tests, 665 assertions, 0 failures,
0 errors.

### Mutants

Each mutant was applied in memory and `pr-doc-refusal-test`, `execute-repo-config-test` and `symlink-test` were run
(baseline: 32 tests, 187 assertions, all passing). Each was killed:

1. D1, tracked changes filtered with the plan outputs: 6 failures.
2. D2, untracked files not counted: 7 failures, 1 error.
3. D3, plan outputs not left out: 5 failures.
4. D4, the rule's commit takes the whole index: 3 failures.
5. C1, a failed commit taken as done: 22 failures.
6. C2, the files not put back after a failed commit: 12 failures.
7. C3, a doc the run created left after a failed commit: 5 failures.
8. C4, the index not reset after a failed commit: 2 failures.
9. E1, an untracked doc at the path overwritten: 1 failure.
10. E2, a doc HEAD tracks deleted, not written back: 1 failure, 2 errors.
11. E3, an index git did not reset taken as reset: 1 failure.
12. E4, a doc not put back does not end the run: 4 failures.
13. E5, an unreadable doc path not refused: 1 failure, 1 error.
14. P2, a failed push taken as done: 4 failures.
15. P1, a blank PR URL counted as a PR: 2 failures, 1 error.
16. L1, the add reads names as patterns: 1 failure.
17. L2, the commit reads names as patterns: 2 failures.
18. L3, the add reads a name as an option: 2 failures.
19. L4, the commit reads a name as an option: 2 failures, 1 error.
20. R1, the doc delete runs through a link: 1 failure, 1 error.
21. R2, the doc not put back after a failed write: 2 failures.
22. K1, the reset overwrites a file the branch ignores: 2 failures, 1 error.
23. K2, a failed reset not refused: 3 failures, 1 error.
24. K3, a failed reset does not end the run: 1 failure.
25. K4, a failed branch checkout not refused: 1 failure.
26. U1, the exact read replaces bytes that are not UTF-8: 4 failures.
27. U2, bytes that are not UTF-8 reported as an I/O error: 2 failures.
28. U3, the PR doc read for its restore replaces bytes: 2 failures.
29. U4, a file read for its restore replaces bytes: 2 failures.
30. F1, nothing is checked for a regular file: 8 failures.
31. F2, the write's check dropped, the read's kept: 2 failures.
32. F3, the exact read opens what is not a regular file: 1 failure.
33. F4, the write-back opens what is not a regular file: 1 failure.
34. F5, the scan's read opens what is not a regular file: 1 failure.
35. U5, the delete runs where no file is: 1 failure.
36. U6, a doc that cannot be stat'd is taken as gone: 2 failures.
37. U7, a doc under a directory that cannot be searched is taken as gone: 1 failure.
38. U8, only the doc's own directory is checked for a file: 1 failure.
39. U9, `patch-file!` reads leniently, run under Babashka on disk: 2 failures in `pr-doc-refusal-test`, 4 in
    `symlink-test`.
40. H1, no HEAD check on a planned file, run under Babashka on disk: 4 failures and 2 errors in
    `execute-repo-config-test`.
41. P3, a `gh` start failure not caught (the catch narrowed to `FileNotFoundException`), run under
    Babashka: 1 error in `a-pr-gh-does-not-open-is-refused-test`.

## Deployment Plan

None.

## Related Issues/PRs

1. #2963: the issue this fixes.
2. #2943 (merged): the dirty-tree check and byte restore this extends.

## Checklist

- [x] An untracked file the run would write refuses the run
- [x] The plan phase's own outputs do not
- [x] Tracked changes are checked unfiltered, and the rule's commit takes only its own paths
- [x] A failed commit is undone and refused, with nothing pushed
- [x] A branch git did not push, or a PR `gh` did not open, is refused, not counted
- [x] A rule's file names reach git as literal paths, never as options or patterns
- [x] A file HEAD does not track at the PR doc path is refused before any write
- [x] A failed commit puts the PR doc path back as it was, and a failed restore or index reset ends the run
- [x] A checkout that git refuses, as over an ignored file, patches nothing
- [x] A file the run writes back that is not UTF-8 is refused, with its bytes kept
- [x] A path that is not a regular file, such as a FIFO, is refused before any open
- [x] One mutant per change, each killed
