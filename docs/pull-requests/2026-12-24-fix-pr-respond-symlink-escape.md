<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# fix: agent context reads stay inside the worktree

## Overview

`mf pr respond <url>` runs `gh pr checkout` on the PR, a fork's included, and implement reads files from that
checkout into the fix agent's prompt. The repo index and `phase.file-context` followed a symlink the PR commits. A
fork PR adding `x -> /home/<user>/.aws/credentials` (a link's target is not `~`-expanded) and a maintainer's review
comment on `x` would put that host file in the prompt, which goes to the LLM provider and which the agent could write
back into the PR. This PR keeps those reads, and the responder's own pre-read, inside the worktree.

## Motivation

Found while tracing explore's file reads for the governed capsule work (#3265). Not reproduced end to end with a fork;
each reader's behavior is shown by the tests below. Review comments are already filtered to OWNER, MEMBER and
COLLABORATOR authors (`classifier/trusted-author?`), and GitHub attaches a review comment to a file in the PR's diff.
Neither stops a link the PR author commits.

## Changes in Detail

1. `phase.file-context/file-within-root` (new): the file at a relative path under the worktree, at its real path, or
   nil when it is missing, the path is absolute, or its real path (`..` segments and symlinks resolved) is outside the
   worktree's real path. `read-file-limited`, and so `load-files-in-scope`, read only through it. Explore uses
   `load-files-in-scope`, and implement does when the repo index does not build.
2. `repo-index.scanner/scan` checks each path HEAD lists on disk before it reads it (`skip-reason`). A path that is,
   or passes through, a symbolic link, or has an empty, `.` or `..` segment, is left out of `:files` and listed in
   the new `:files-skipped` as `{:path :reason}`. This covers:
   1. a committed link;
   2. a committed directory a link replaced on disk. On a case-insensitive filesystem a tree holding `B/x` and a link
      `b` checks out as the link alone, while HEAD still lists `B/x` as a regular file;
   3. any working tree that differs from HEAD when the scan runs.
3. `repo-index.scanner-git/blob-entries` lists with `git ls-tree -z`, so each path is taken as stored. Without `-z` git
   C-quotes an unusual name (`a"b` prints as `"a\"b"`), and the quoted string can be the name of another entry, such as
   a link, on disk.
4. `compliance-scanner.scan-diff-plan/git-diff-name-only` lists with `git diff --name-only -z` too, so an incremental
   scan's changed paths match the index's. On main a changed file with a name git quotes was never scanned: its
   quoted name could not be read from disk. With the index raw and the diff quoted, it would match no entry.
5. `compliance-scanner.scan/symlinked-files` also reads the index's `:files-skipped`, so `mf scan` and `mf pr review`
   still list a committed link as skipped. `:files-scanned` now counts the filtered index.
6. `pr-lifecycle.responder-fix/read-file-content`, which `gather-context` uses for each comment group's file, reads
   through `policy-eval.fs/safe-worktree-path`, the confinement the fix loop already uses for its writes. It refuses a
   link anywhere on the path, a `..` segment, an absolute path and git metadata. On main this content reaches no
   prompt: `build-fix-spec` puts it in `:task/existing-files`, which `spec->workflow-input` does not carry into the
   workflow. The change keeps the read confined for when it is carried.
7. The first commit splits `repo-index.scanner` into `scanner-git` (`blob-entries`, `tree-sha`), `scanner-classify`
   (`detect-language`, `generated-by-path?`, the scanner config read once in a delay) and `scanner` (`count-lines`,
   `enrich-blob-entry`, `scan`), with no change in behavior. `scanner.clj` used 7 strata on main, over SL003's 3, so
   stratum-lint refused any commit that touched it. Only `scan` is used outside it.

## Behavior Changes

1. The repo index, and so implement's context pack, the repo map and the lexical search, leave out every path that is
   or passes through a symlink on disk, inside the tree or not.
2. Explore, and implement when the index does not build, no longer load a file in scope whose real path is outside the
   worktree. A link that stays inside the worktree still loads there.
3. The responder's pre-read gives nothing for a commented path that is or passes through a link, even one inside the
   worktree.
4. `mf scan` and `mf pr review` list skipped links as before, and an incremental scan now scans a changed file whose
   name git would quote.

## Known Limits

1. A local run is not isolated: the agent CLI's own tools can still read host files. This PR closes the reads
   miniforge does on the agent's behalf, not the agent's.
2. The index checks the disk when it is built. A link put in place after that, which in `mf pr respond` only the agent
   run could do, is followed by a later `get-file` or search of the same index.
3. `implement-context/load-files-from-capsule` runs `cat` in the capsule and is not confined to the capsule's checkout.
   The guard in #3265, still open, refuses implement in a governed run; the governed follow-up confines it.

## Testing Plan

1. `phase.file-context-test/reads-stay-in-the-worktree-test`: a worktree beside a directory holding a secret. A file
   and a link inside the tree load. A link to the secret, a path through a link to its directory, `../outside/...` and
   the secret's absolute path give nil, and `load-files-in-scope` keeps only the two files in the tree.
2. `pr-lifecycle.responder-fix-read-test/gather-context-reads-only-files-in-the-worktree-test`: in a git worktree, a
   comment group on `a.clj` gets its content; groups on a link to the secret, a `..` path and the absolute path get
   none.
3. `repo-index.build-index-test/a-committed-symlink-is-not-indexed-test`, four cases, each checking that neither
   `get-file` nor a search returns the secret's text:
   1. a committed link to a file outside the repo is left out and listed in `:files-skipped`;
   2. a file `a"b` beside a link named `"a\"b"`, its C-quoted name, keeps its own name and is read as itself;
   3. a committed `d/f.txt` whose directory is replaced on disk by a link to an outside directory is left out and
      listed;
   4. a file `x` beside a link `x` keeps its trailing space as the last entry: `run-git-command` trims the whole
      output, and with `-z` the final NUL ends it, so no space is trimmed.
4. The existing scan test's commit passes `-c commit.gpgsign=false`, as the new ones do, so a signing setup in the
   user's global config is not invoked.
5. `compliance-scanner.scan-test/scan-repo-detects-210-in-temp-dir` gains a case: a committed file named `q"é.clj`
   is a changed path under its own name and its violation is found.
6. `compliance-scanner.symlink-test/linked-files-are-skipped-not-scanned-test` (unchanged) still sees both linked
   files skipped and one file scanned.

## Results

1. Under babashka, after the split: the repo-index suite without `build-index-test` (which commits, and on main would
   invoke a signing setup), 64 tests, 0 failures.
2. Under babashka, after the fix: `file-context-test`, `responder-fix-read-test`, `responder-test` and the repo-index
   suite, 82 tests, 0 failures; the compliance-scanner suite, 177 tests, 0 failures.
3. Mutants, each failing its test: M1, no containment check in `file-within-root` (4 failures); M2,
   `read-file-content` slurps the joined path (2); M3, no
   link check in `skip-reason` (10); M4, the link check on the
   last segment only (4); M5, main's `ls-tree` listing and parser (1, the quoted case's name); M6, `symlinked-files`
   without `:files-skipped` (2); M7, the listing trimmed after its final NUL is dropped (2); M8, main's
   `git diff --name-only` listing (2).
4. An independent review reproduced the case-insensitive bypass against this PR's first version on macOS, through
   `git worktree add`: `get-file` on `B/credentials` returned the outside file. On the current head the same tree's
   index holds only `a.txt`, and `get-file` and search return nothing.

## Deployment Plan

No configuration or migration. Ships in the next release.

## Related Issues/PRs

1. #3265: the governed capsule wiring, whose trace of explore's reads found this.

## Checklist

1. [x] Apache 2.0 header on the new Clojure files.
2. [x] Tests for each reader and each bypass, with mutants.
3. [x] No new dependencies.
