<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# fix: agent context reads stay inside the worktree

## Overview

`mf pr respond <url>` runs `gh pr checkout` on the PR, a fork's included, and reads files from that checkout into
the fix agent's prompt. Three readers followed a symlink the PR commits. A fork PR adding
`x -> ~/.aws/credentials` and a maintainer's review comment on `x` would put that host file in the prompt, which goes
to the LLM provider and which the agent could write back into the PR. This PR makes each reader refuse a file whose
real path leaves the worktree. A committed link to a FIFO also stalled the repo-index scan, which opened every
indexed file to count its lines; the index now leaves links out.

## Motivation

Found while tracing explore's file reads for the governed capsule work (#3265). Not reproduced end to end with a fork;
each reader's behavior is shown by the tests below. Review comments are already filtered to OWNER, MEMBER and
COLLABORATOR authors (`classifier/trusted-author?`), and GitHub attaches a review comment to a file in the PR's diff.
Neither stops a link the PR author commits.

## Changes in Detail

1. `phase.file-context/file-within-root` (new): the file at a relative path under the worktree, at its real path, or
   nil when it is missing, the path is absolute, or its real path (`..` segments and symlinks resolved) is outside the
   worktree's real path. `read-file-limited`, and so `load-files-in-scope`, read only through it. Explore, implement's
   files-in-scope fallback and the `:comment-fix` implement phase use `load-files-in-scope`.
2. `pr-lifecycle.responder-fix/read-file-content`, which `gather-context` uses for each comment group's file, reads
   through `policy-eval.fs/safe-worktree-path`, the confinement the fix loop already uses for its writes. It refuses
   a link anywhere on the path, a `..` segment, an absolute path and git metadata.
3. `repo-index.scanner-git/parse-ls-tree-line` drops entries with mode `120000` (symbolic links). The index, the
   search index and `get-file` (which reads only indexed paths) no longer include links, so implement's context
   pack does not read through one, and the scan's `count-lines` never opens a link's target.
4. The first commit splits `repo-index.scanner` into `scanner-git` (`blob-entries`, `tree-sha`),
   `scanner-classify` (`detect-language`, `generated-by-path?`, the scanner config read once in a delay) and
   `scanner` (`count-lines`, `enrich-blob-entry`, `scan`), with no change in behavior. `scanner.clj` used 7 strata
   on main, over SL003's 3, so stratum-lint refused any commit that touched it. Only `scan` is used outside it.

## Behavior Changes

1. Explore and implement no longer load a file in scope whose real path is outside the worktree, including a symlink
   to a shared directory outside it. A link that stays inside the worktree still loads.
2. `mf pr respond` gives the fix agent no pre-read content for a commented path that is or passes through a link,
   even one inside the worktree. The agent's own tools are unchanged.
3. The repo index, its repo map and its search leave out every committed symlink, inside the tree or not. A link
   to a FIFO or device no longer stalls the scan.

## Known Limits

1. A local run is not isolated: the agent CLI's own tools can still read host files. This PR closes the reads
   miniforge does on the agent's behalf, not the agent's.
2. repo-index reads indexed paths from the working tree. A regular file in HEAD that is replaced by a link after
   checkout is read through the link. In `mf pr respond` only the agent run that follows could make that change.
3. `implement-context/load-files-from-capsule` runs `cat` in the capsule and is not confined to the capsule's
   checkout. The guard in #3265 refuses implement in a governed run; the governed follow-up confines it.

## Testing Plan

1. `phase.file-context-test/reads-stay-in-the-worktree-test`: a worktree beside a directory holding a secret. A file
   and a link inside the tree load. A link to the secret, a path through a link to its directory, `../outside/...` and
   the secret's absolute path give nil, and `load-files-in-scope` keeps only the two files in the tree.
2. `pr-lifecycle.responder-fix-read-test/gather-context-reads-only-files-in-the-worktree-test`: in a git worktree, a
   comment group on `a.clj` gets its content; groups on a link to the secret, a `..` path and the absolute path get
   none.
3. `repo-index.build-index-test/a-committed-symlink-is-not-indexed-test`: a repo commits `a.txt` and a link to a file
   outside it. The index holds only `a.txt`, `get-file` gives nil for the link, and a search for the secret's text
   finds nothing. A second case commits a link to a FIFO outside the repo; the scan returns within 30 s (it waits
   forever on main) and indexes only `a.txt`. The existing test's commit there now passes `-c commit.gpgsign=false`, as
   the new one does, so a
   signing setup in the user's global config is not invoked.

## Results

1. Under babashka, after the split: the repo-index suite without `build-index-test` (which commits, and on main
   would invoke a signing setup), 64 tests, 0 failures.
2. Under babashka, after the fix: `file-context-test`, `responder-fix-read-test`, `responder-test` and the whole
   repo-index suite, 82 tests, 0 failures, 0 errors.
3. Mutants, each failing its test: M1, no containment check in `file-within-root` (4 failures); M2,
   `read-file-content` slurps the joined path (2 failures); M3, links indexed (4 failures, the FIFO case timing
   out).

## Deployment Plan

No configuration or migration. Ships in the next release.

## Related Issues/PRs

1. #3265: the governed capsule wiring, whose trace of explore's reads found this.

## Checklist

1. [x] Apache 2.0 header on the new Clojure files.
2. [x] Tests for each reader, with mutants.
3. [x] No new dependencies.
