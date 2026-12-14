<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# fix(cli): close seven ways past the pr review rule-source check

## Overview

PR #2958 makes `pr review` refuse a PR that changes the rules it is reviewed against
(`rule-source/pr-rules-refusal`). Copilot's reviews of #2958 found six ways past that check. This PR
closes them. It is stacked on #2958, to keep that PR under the line budget; its base is #2958's
branch.

1. A bundled pack (`--pack <name>`) is read from the classpath. When the CLI runs from source, as
   `bb miniforge` does, that file is `components/policy-pack/resources/policy_pack/packs/<name>.pack.edn`
   inside the repo under review. The check took the pack's name as its path, so a PR could change the
   pack the review reads.
2. A rule file or directory under the standards directory can be a link to a file elsewhere in the
   repo. A PR could change the link's target without changing the standards directory.
3. The list of changed paths came from `git diff --name-only`. It listed a rename by its new path only,
   so a rule moved out of the standards directory went unseen. It quoted file names with unusual
   characters, so they never matched the rule path. And it hid a submodule re-pin when `.gitmodules`
   marks the submodule `ignore = all`, which a PR can set.
4. The URL flow passes the working directory as the repo path, and it can be a subdirectory of the
   checkout. Run from `checkout/app` with `--standards ../rules`, the rules read as outside the repo,
   so nothing was checked.
5. On Windows a relative path prints with backslashes, and git lists changed paths with `/`, so no
   changed path matched the rule path.
6. The git calls inherited `GIT_DIR` and the other variables that bind git to one repository. A git
   hook exports them, and `:dir` does not override them, so the check could read the hook's repository.

Reviewing those fixes found a seventh: changed paths were compared with the rule path by case. On a
case-insensitive filesystem, such as macOS's default, a PR's `Standards/miniforge/x.mdc` is checked out
into `standards/miniforge` and read as a rule, but did not match it.

## Motivation

Copilot review threads on #2958. The check those threads concern was added by #2958, after an
automated security review flagged that a PR could weaken the rules it is reviewed against.

## Layer

Application: the `cli` base only. Base branch: `fix/pr-review-empty-standards` (#2958).

## Changes in Detail

1. `scan/options.clj`: `bundled-pack-url` looks up a bundled pack's classpath URL; `resolve-pack` uses
   it. The new `pack-source` returns the file `resolve-pack` reads: the path when it exists, else the
   bundled pack's file when its URL is a `file:` URL. A pack inside a jar returns nil: the PR cannot
   change it. Like `resolve-pack`, it tries the filesystem first, so a file that shadows a bundled
   pack of its name is the file checked.
2. `pr_review.clj`: `run-pr-review!` passes `pack-source` of a named pack to the rule-source check, in
   place of the name.
3. `pr_review/rule_source.clj`:
   1. `linked-descendant` returns the first link under the rule path. `pr-rules-refusal` refuses
      when there is one, wherever the rule path lies, with a new message naming the link. Nothing in
      `standards/miniforge` is a link.
   2. `changed-files` runs `git diff --name-only --no-renames --ignore-submodules=none -z`, splits on
      NUL, and drops only empty entries. A rename now lists its old path, a re-pinned submodule is
      listed whatever `.gitmodules` says, and names arrive unquoted.
   3. `pr-rules-refusal` takes a nil path, as for a pack in a jar, and checks nothing.
   4. `touches?` compares a changed path with the rule path without case.
   5. `worktree-root` joins the repo path, as written, with `git rev-parse --show-cdup`.
      `pr-rules-refusal` compares the rule path with that root and lists changes there, and refuses
      when git finds no worktree.
   6. `git-path` replaces the platform's separator with `/`; `repo-relative` returns that form.
   7. Both git calls run with `release/local-git-env`, this process's environment without the
      repository variables. The `cli` base already depends on `release-executor`.
4. Messages: `:pr/review-rules-linked`, `:pr/review-repo-unknown`.

## Behavior Changes

1. `pr review --pack <name>`, run from source, refuses a PR that changes that bundled pack's file.
2. `pr review` refuses standards that hold a link, with a message naming it. Replace the link with the
   file it points to.
3. `pr review` now refuses a PR that moves a rule out of the standards directory, changes a rule whose
   name git quotes, or re-pins a standards submodule marked `ignore = all`.
4. A PR that changes a path differing from the rule path only by case is refused, on any filesystem.
5. A review run from a subdirectory checks rules anywhere in the worktree.
6. A review whose repo path is in no git worktree is refused. Before, it was refused only when the rules
   lay under that path.

## Known Limits

1. The link check also refuses standards outside the repo that hold a link, though a link there may
   point outside the repo too. Telling the two apart means resolving each link; refusing all of them is
   simpler, and no shipped standards use links.
2. Paths are compared without case but not Unicode-normalized. A rule path with non-ASCII letters could
   be reached under another spelling on macOS. The default path is ASCII.
3. A bare `--pack` name resolves to a file of that name in the working directory before the bundled
   pack. A PR that adds or changes such a file in the repo is refused, but one already on the base
   branch still shadows the bundled pack without a message, for `scan` too. Changing the order changes
   `scan` for users, so #2968 proposes it.
4. The Windows fix is tested through `git-path` with a backslash separator. On macOS and Linux the
   separator is `/`, so a test cannot show that `repo-relative` calls it; that call was checked by
   reading.
5. #2958's own Known Limits still apply.

## Testing Plan

`rule_source_test.clj`, on a real repository (`rule_source_fixtures.clj`, whose `write!` now deletes a
path given nil content):

1. `a-changed-path-touches-the-rule-path-test` gains `Standards/Miniforge/x.mdc`, which touches
   `standards/miniforge`.
2. `a-review-of-a-pr-that-changes-its-rules-is-refused-test` gains four cases: a rule moved out of the
   standards directory, a rule file whose name holds a `"` (git quotes such names whatever
   `core.quotePath` says), a bundled pack whose `bundled-pack-url` is a file in the repo, and a file
   the PR adds under a bundled pack's name, which `resolve-pack` reads in place of that pack.
3. `a-review-of-a-pr-that-re-pins-an-ignored-submodule-is-refused-test`: the standards path is a
   gitlink that `.gitmodules` marks `ignore = all`, and the PR re-pins it.
4. `a-review-of-rules-holding-a-link-is-refused-test`: a linked rule file and a linked directory under
   the standards directory, each pointing at a file the PR changes.
5. `a-bundled-pack-in-a-jar-is-not-checked-test`: `pack-source` returns nil for a `jar:` URL, and
   `pr-rules-refusal` checks nothing for a nil path.
6. `a-rule-path-is-compared-in-git-form-test`: `git-path` turns `standards\miniforge\x.mdc`, split
   on a backslash, into `standards/miniforge/x.mdc`.
7. `a-review-run-from-a-subdirectory-checks-the-whole-worktree-test`: run from `app` with
   `--standards app/../rules`, a PR that changes `rules/a.mdc` is refused. A repo path outside any
   worktree is refused.
8. `a-review-run-from-a-git-hook-reads-the-pr-repository-test`: a git child started without `:env`
   gets a hook's `GIT_DIR`, `GIT_WORK_TREE` and `GIT_INDEX_FILE`, pointing at another repository. A
   PR that changes its named pack is still refused.
9. `a-review-of-a-pr-that-leaves-its-rules-runs-test`: rules outside the worktree are not checked, now
   in a real repository whose PR changes its own rules.
10. `pr_review_test.clj` and `default_standards_test.clj` passed a path that does not exist, or a
    temp directory that is not a git repository, as the review's repo. Both now pass an empty git
    repository (`rule-source-fixtures/with-empty-repo`), since a repo path in no worktree is refused.

### Results

The full `cli` test suite (106 namespaces): 712 tests, 2781 assertions, 0 failures, 0 errors.

### Mutants

Each mutant was applied in memory and `rule-source-test`, `default-standards-test` and `pr-review-test` were run
(baseline: 27 tests, 174 assertions, all passing). Each was killed:

1. T2a, the review checks a bundled pack's name, not its file: 2 failures.
2. T2b, a pack in a jar treated as a file: 1 error.
3. T3, a link under the rules not refused: 4 failures.
4. T4a, renames detected: 2 failures.
5. T4b, submodule ignore settings honored: 2 failures.
6. T4c, names read quoted, one per line: 2 failures.
7. T5, case compared: 1 failure.
8. T6, a bundled pack read before a file of its name: 4 failures.
9. U1, the repo path taken as the worktree root: 2 failures.
10. U2, no refusal when git finds no worktree: 1 error.
11. U3, a Windows path kept with backslashes: 1 failure.
12. U4, git diff inherits the repository variables: 1 failure.
13. U5, git rev-parse inherits the repository variables: 2 failures.

## Deployment Plan

None.

## Related Issues/PRs

1. #2958: the rule-source check this PR extends.
2. #2924: read the URL flow's rules from a source the PR cannot change.
3. #2968: resolve a bare `--pack` name against the bundled packs first.

## Checklist

- [x] A bundled pack read from the repo is checked; one in a jar is not
- [x] A link under the standards directory is refused
- [x] Renames, quoted names and an ignored submodule re-pin are listed as changes
- [x] A changed path is matched to the rule path without case
- [x] The rule path is compared with the worktree root, in git's form, by a git that ignores a hook's
      repository variables
- [x] One mutant per check, each killed
