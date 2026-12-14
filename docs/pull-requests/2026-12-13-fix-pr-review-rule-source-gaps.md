<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# fix(cli): pr review refuses rules the PR can change through links, renames, case, subdirectories or a bundled pack

## Overview

PR #2958 makes `pr review` refuse a PR that changes the rules it is reviewed against
(`rule-source/pr-rules-refusal`). Copilot's reviews of #2958 found six ways a PR could still change
those rules unseen. This PR closes them. It was stacked on #2958 to keep that PR under the
line budget; #2958 has merged, and this PR now targets `main`.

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

Copilot's first review of this PR found five more:

1. The standards were compiled before the link check ran, and compiling follows links. Two links back to
   the standards directory make that walk grow without end, so a PR could stall the review instead of
   being refused.
2. When the repo path is a link, such as `/tmp/app-link -> /checkout/app`, joining git's `../` to the
   link's spelling gives `/tmp`, not `/checkout`. Rules at `/checkout/rules` then read as outside the
   worktree.
3. Folding case in the JVM's default locale breaks the case-insensitive match: in Turkish,
   `standards/MINIFORGE` folds to `standards/mınıforge`.
4. With `rules -> selector -> strict`, a PR that repoints `selector` at another directory changes the
   rules, but neither `rules` nor the directory the rules now resolve to is a path the PR changes.
5. A bundled pack read from a jar was not checked, but the jar can lie in the repo under review.

Its second review found that the pack was read before the rule-source check ran. A PR can replace the
pack with a link to `/dev/zero`, and the read never ends. The same held for the standards, compiled
before the check, and for the command's check before checkout: the URL flow leaves the PR checked out,
so the next review's check reads that PR's tree.

Its third review found that a PR could delete a file named for a bundled pack, such as
`kubernetes-1.0.0`, that the base held. `resolve-pack` then reads the bundled pack, and the check saw
only the bundled file, which the PR did not change.
Its fourth found that `pr review --url` with `--repo` but no `--base` checked the pack for links in
`--repo`, while it reviewed the working directory. Its fifth found that on a case-insensitive
filesystem, a path spelled in another case than the worktree's, such as `/users/u/repo/p.edn` for
`/Users/u/repo`, put a link in the worktree outside it for the link check, which then followed it.

## Motivation

Copilot review threads on #2958. The check those threads concern was added by #2958, after an
automated security review flagged that a PR could weaken the rules it is reviewed against.

## Layer

Application: the `cli` base only. Base branch: `main`.

## Changes in Detail

1. `scan/options.clj`: `bundled-pack-url` looks up a bundled pack's classpath URL; `resolve-pack` uses
   it. The new `pack-source` returns the file `resolve-pack` reads: the path when it exists, else the
   bundled pack's file when its URL is a `file:` URL, or the jar that holds it when its URL is a
   `jar:file:` URL, since that jar can lie in the repo under review. A pack with no local file returns
   nil. Like `resolve-pack`, it tries the filesystem first, so a file that shadows a bundled pack of its
   name is the file checked.
2. `pr_review.clj`: `run-pr-review!` passes both the named pack's path as given and its
   `pack-source` to the rule-source check, in place of the name. The path as given catches a PR that
   deletes a file named for a bundled pack. That check now runs before `resolve-pack` reads the pack
   and before the standards are compiled. `pack-source` reads no contents.
3. `pr_review/rule_source.clj`:
   1. `linked-descendant` returns the first link under the rule path. `pr-rules-refusal` refuses
      when there is one, wherever the rule path lies, with a new message naming the link. Nothing in
      `standards/miniforge` is a link.
   2. `changed-files` runs `git diff --name-only --no-renames --ignore-submodules=none -z`, splits on
      NUL, and drops only empty entries. A rename now lists its old path, a re-pinned submodule is
      listed whatever `.gitmodules` says, and names arrive unquoted.
   3. `pr-rules-refusal` takes a nil path, as for a pack with no local file, and checks nothing.
   4. `touches?` compares a changed path with the rule path without case, folding case with
      `Locale/ROOT` so the match holds in any default locale.
   5. `worktree-roots` finds the top of the worktree that holds the repo path with
      `git rev-parse --show-cdup` (see 9). `pr-rules-refusal` compares the rule path with it and lists
      changes there, and refuses when git finds no worktree.
   6. `git-path` replaces the platform's separator with `/`; `repo-relative` returns that form.
   7. Both git calls run with `release/local-git-env`, this process's environment without the
      repository variables. The `cli` base already depends on `release-executor`.
   8. `linked-refusal`, the refusal for a link under the rule path, is its own function.
      `no-pack-standards-refusal` in `pr_review.clj` runs it before compiling the standards, for
      `run-pr-review!` and for `pr review-monitor`'s check before it lists any PR.
   9. `worktree-roots` returns `[physical written]`: the physical top, from the repo path with its
      links resolved joined with `--show-cdup`, and the top spelled from the repo path, kept only when
      it resolves to the physical one, as `/var/x` does to `/private/var/x` on macOS. `repo-relative`
      compares the written rule path with the written top and the resolved rule path with the physical
      top.
   10. `linked-ancestor` resolves the rule path one name at a time, as the filesystem does, and returns
       the first link inside the worktree it goes through, the rule path itself included. Links above
       the worktree are followed. It stops after 40 links. Whether a link lies in the worktree is
       judged by its directory's real path, in the filesystem's own case, plus its own name.
       `pr-rules-refusal` refuses on that link after the change check, whether or not the rule path
       lies in the worktree.
   11. `through-link-refusal` builds the refusal for `linked-ancestor`'s link. `link-refusal` is the
       links half of `pr-rules-refusal`, for a check made before the PR's changes are known.
4. `pr.clj`: `pr review`'s check before checkout runs `link-refusal` on the pack's file, before
   `pack-refusal` reads it. It looks in the tree the review reads, chosen as the command chooses its
   flow: the `--repo` worktree when `--base` is given too, else the working directory
   (`working-dir`). With `--url` and `--repo` but no `--base`, it had looked in `--repo` while the
   URL flow reviewed the working directory, so a link there went unchecked. `pr review-monitor`'s
   check is unchanged: it reads the operator's base repo, and each PR is reviewed in its own worktree,
   so no PR's tree is checked out there.
5. Messages: `:pr/review-rules-linked`, `:pr/review-repo-unknown`, `:pr/review-rules-through-link`.

## Behavior Changes

1. `pr review --pack <name>`, run from source, refuses a PR that changes that bundled pack's file.
2. `pr review` refuses standards that hold a link, with a message naming it. Replace the link with the
   file it points to.
3. `pr review` now refuses a PR that moves a rule out of the standards directory, changes a rule whose
   name git quotes, or re-pins a standards submodule marked `ignore = all`.
4. A PR that changes a path differing from the rule path only by case is refused, on any filesystem.
5. A review run from a subdirectory checks rules anywhere in the worktree.
6. A review whose repo path is in no git worktree is refused. Before, it was refused only when the rules
   lay under that path. A bundled pack read from a jar is now checked too, so this holds for it.
7. `pr review` and `pr review-monitor` refuse standards that hold a link before compiling them. A link
   loop is refused at once instead of stalling.
8. A review whose repo path is a link to its checkout, or to a directory in it, checks the rules against
   that checkout.
9. Rules reached through a link inside the worktree are refused, even when the PR changes nothing. Name
   the directory the link points to.
10. A PR that changes the jar a bundled pack is read from is refused.
11. A pack or standards path the review refuses as the PR's is no longer read first. `pr review`
    refuses a pack file reached through a link in the worktree before checkout, too.
12. A PR that deletes a file named for a bundled pack, which `--pack` would have read, is refused.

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
5. A link inside the worktree on the way to the rules is refused even when the base branch put it there
   and nothing in the PR touches it. Telling a PR's link from the base's needs the base tree, which is
   #2924's work.
6. `linked-ancestor` resolves names from the path's root with `Path.getRoot`. Windows drive and UNC
   roots were not tested.
7. A bundled pack whose URL is neither `file:` nor `jar:file:`, such as a jar inside a jar, is not
   checked: no local file holds it.
8. `mf scan --standards <dir>` compiles a directory the user names with the same link-following walk, so
   a link loop stalls it. That is the user's own input, not the PR's. #2982 proposes a walk that does
   not follow links.
9. `mf scan` reads the packs a repo's config names with no link check, so a scanned repo can make a scan
   read a device through a link. This PR covers the review only.
10. #2958's own Known Limits still apply.

## Testing Plan

`rule_source_test.clj`, on a real repository (`rule_source_fixtures.clj`, whose `write!` now deletes a
path given nil content):

1. `a-changed-path-touches-the-rule-path-test` gains `Standards/Miniforge/x.mdc`, which touches
   `standards/miniforge`.
2. `a-review-of-a-pr-that-changes-its-rules-is-refused-test` gains five cases: a rule moved out of the
   standards directory, a rule file whose name holds a `"` (git quotes such names whatever
   `core.quotePath` says), a bundled pack whose `bundled-pack-url` is a file in the repo, a file the
   PR adds under a bundled pack's name, which `resolve-pack` reads in place of that pack, and such a
   file on the base that the PR deletes, so that `resolve-pack` reads the bundled pack.
3. `a-review-of-a-pr-that-re-pins-an-ignored-submodule-is-refused-test`: the standards path is a
   gitlink that `.gitmodules` marks `ignore = all`, and the PR re-pins it.
4. `a-review-of-rules-holding-a-link-is-refused-test`: a linked rule file and a linked directory under
   the standards directory, each pointing at a file the PR changes.
5. `a-bundled-pack-in-a-jar-is-checked-by-its-jar-test`: `pack-source` returns the jar's path for a
   `jar:file:` URL. A jar in the repo that the PR changes is refused, and one outside the repo is not.
   A jar with no local file returns nil, and `pr-rules-refusal` checks nothing for a nil path.
   `a-pack-file-is-the-source-before-a-bundled-pack-of-its-name-test`: with a bundled pack of the same
   name available, `resolve-pack` reads the file and `pack-source` names it, so the check before
   checkout looks for links on the file that is read.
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
    `pr-review-exits-1-on-a-refusal-from-the-review-test` did so too once the check moved before the
    pack read: its temp directory was refused before the parse error the test checks.
11. `a-review-of-rules-whose-links-loop-is-refused-before-they-compile-test`: standards holding
    `x -> .` and `y -> .` are refused within 10 seconds, naming a link. The test then deletes the links
    and waits for the review to end, so a review still walking them cannot outlast the test and undo a
    later test's redefinitions.
12. `default_standards_test.clj`: `pr review-monitor` with such a default exits 1 within 10 seconds and
    lists no PR, with the same cleanup.
13. `a-changed-path-touches-the-rule-path-test`: with the default locale set to Turkish, and restored
    after, `standards/MINIFORGE/x.mdc` touches `standards/miniforge`.
14. `a-review-run-through-a-link-finds-the-worktree-it-names-test`: `worktree-roots` of a link to the
    checkout's `app` returns the checkout's physical top and no written top; run through the link, a
    PR that changes `rules/a.mdc` is refused.
15. `a-review-of-rules-reached-through-a-link-in-the-worktree-is-refused-test`: with
    `std -> selector -> strict`, a PR that repoints `selector` at `loose` is refused, naming `std`.
16. `rules-the-pr-links-elsewhere-are-refused-before-they-are-read-test`: a pack the PR replaces with a
    link, a pack reached through a link on the base, and standards the PR adds as a link are refused,
    with `resolve-pack` and `standards-dir-refusal` stubbed to count calls. No call is made. For the
    two packs, `pr review --repo` exits 1 before checkout, with no call either, and so does
    `pr review --url` with a `--repo` outside the PR's worktree and no `--base`, run from that
    worktree (`working-dir` stubbed). The links point at a
    small file the test owns, not `/dev/zero`, so a check that ran late reads a bounded file.
17. `a-link-named-in-another-case-is-in-the-worktree-test`: with `Repo/p.edn` a link to a file
    outside `Repo`, `linked-ancestor` walking `rEPO/p.edn` returns that link. It runs only where the
    filesystem is case-insensitive, checked by whether `rEPO` exists: it ran on macOS, and CI on
    Linux skips it, where the bypass cannot happen.

### Results

The full `cli` test suite (109 namespaces): 729 tests, 2852 assertions, 0 failures, 0 errors.

### Mutants

Each mutant was applied in memory and `rule-source-test`, `default-standards-test` and `pr-review-test` were run
(baseline: 33 tests, 209 assertions, all passing). Each was killed:

1. T2a, the review checks a bundled pack's name, not its file: 2 failures.
2. J1, a bundled pack in a jar not checked: 3 failures.
3. T3, a link under the rules not refused: 6 failures, 1 error.
4. L1, the standards compiled before the link check: 1 failure.
5. T4a, renames detected: 2 failures.
6. T4b, submodule ignore settings honored: 2 failures.
7. T4c, names read quoted, one per line: 2 failures.
8. T5, case compared: 2 failures.
9. T7, case folded in the default locale: 1 failure.
10. T6, a bundled pack read before a file of its name: 1 failure.
11. U1, the repo path taken as the worktree root: 4 failures, 1 error.
12. P1, the worktree top spelled from a linked repo path: 48 failures, 1 error.
13. P2, the written top kept when it names another directory: 1 failure.
14. U2, no refusal when git finds no worktree: 1 error.
15. U3, a Windows path kept with backslashes: 1 failure.
16. U4, git diff inherits the repository variables: 1 failure.
17. U5, git rev-parse inherits the repository variables: 2 failures.
18. A1, a link on the way to the rules not refused: 7 failures.
19. A2, a link above the worktree refused too: 41 failures.
20. R1, the pack read before the rule-source check: 6 failures.
21. R2, the standards compiled before the rule-source check: 1 failure.
22. R3, the check before checkout reads the pack before its links: 7 failures.
23. R4, the pack's path as given not checked, only the file it resolves to: 2 failures.
24. G1, the check before checkout looks in --repo when the URL flow reviews the working directory: 4 failures.
25. C1, a link placed in or out of the worktree by its path as spelled: 1 failure.

## Deployment Plan

None.

## Related Issues/PRs

1. #2958: the rule-source check this PR extends.
2. #2924: read the URL flow's rules from a source the PR cannot change.
3. #2968: resolve a bare `--pack` name against the bundled packs first.
4. #2982: compile standards without following links.

## Checklist

- [x] A bundled pack read from the repo, or from a jar in it, is checked, and so is a file of its
      name that the PR deletes
- [x] A link under the standards directory is refused, before the standards compile
- [x] A link in the worktree on the way to the rules is refused, in the tree the command reviews,
      however the path's case is spelled
- [x] Renames, quoted names and an ignored submodule re-pin are listed as changes
- [x] A changed path is matched to the rule path without case, in any locale
- [x] The rule path is compared with the worktree's physical root, in git's form, by a git that ignores
      a hook's repository variables
- [x] One mutant per check, each killed
