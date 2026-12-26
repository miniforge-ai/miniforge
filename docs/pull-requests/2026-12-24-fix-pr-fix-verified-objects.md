<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# fix(pr-lifecycle): the fix's recheck reads only objects whose bytes hash to their id

## Overview

PR 4d of 24 that replace PR #2263. It follows PR 4c (`fix/pr-fix-pinned-objects`, #3288), which pins what a commit id
names for the fix's push and reads; PR 4c is merged, so this PR's base is main. The fix loop's check of its fix commit
(`fix-head/unpushable-commits` and `fix-head/commit-files`) now reads every commit, tree and blob through
`fix-objects/read-object`, which hashes the bytes `git cat-file --batch` returns and keeps them only when they hash to
the id asked for, SHA-1 or SHA-256. It parses the commit and tree objects itself (`git-object`), walks the base and
fix trees itself (`fix-objects/tree-changes`), and passes the base's file texts it read into the second gate run, so
the gates measure the fix from checked bytes, not from what git shows at the base.

Main releases on every green push, so this PR ships alone; it keeps main's exposure the same or narrows it: the fix
loop's check refuses commits whose objects do not match their ids, and the push itself is unchanged.

## Motivation

PR 4b's Known Limits names the gap: `cat-file` and `diff-tree` do not check that stored content hashes to its id, and
a push's receiving side does. A process the session left running that writes `.git/objects` can store other bytes
under an id, so the second gate run reads one thing and the remote gets another. Two ways were shown on real git:

1. Variant A, a planted pack. A pack holds other bytes under base's blob id, and the fix blob as a delta on them. Git
   here shows the fix blob without the credential; the remote rebuilds the delta on its own copy of base's blob and
   gets the credential.
2. Variant B, a forged base object. Base's blob of a changed file, base's root tree, or base's commit object,
   rewritten so that the credential line looks unchanged (the secrets gate reads only new lines) or the file looks
   untouched.

The check does not rely on `git fsck` or `rev-list --verify-objects`: `rev-list --verify-objects` exits 0 on a hash
mismatch, so the check hashes the bytes it reads itself.

## Changes in Detail

1. `git-object` (new, pure): `object-id` computes an id from type and content (`digest-algorithms`: 40 hex digits is
   SHA-1, 64 is SHA-256); `batch-record` takes one `cat-file --batch` record apart and requires the length it states
   and its closing newline; `tree-records` reads a tree's entries (mode, name as bytes and as UTF-8 text, raw id);
   `commit-links` reads a commit's tree from its first line and its parents from the lines right after it, hex in
   either case, as `git commit-tree` writes them (Known Limits 6); `id-algorithm` names the digest of a full lowercase
   id; `canonical-mode` reads an entry's mode as git does, so 100664 is 100644 and 040000 is 40000, and only a mode's
   last 6 digits count, which hold the bits git reads. It also holds the modes, the object type names and the reserved
   names a tree entry is checked against.
2. `fix-objects` (new):
   1. `read-object` runs `git cat-file --batch` (`batch-output`) for one id, with PR 4c's `release/pinned-object-args`
      and `pinned-object-env` and `git-dir/hooks-disabled-args`, and returns the content only when git reports the
      object stored as the type asked for and its bytes, hashed as an object of that type, give back the id. The type
      is part of the hash, so a tag stored where a tree is named, or a blob where a commit is, is refused too. A
      blob's bytes stored under a tree header hash to the blob's id, but git reports a tree, and the push would send a
      tree, so they are refused as well.
   2. `read-commit` and `blob-text` read a commit's links and a blob's text through it.
   3. `tree-changes` compares the base and fix trees entry by entry (`entry-changes`) and walks each changed tree. It
      lists each added or changed file (modes 100644, 100755 and 120000) with the blob base holds at that path, if
      any. Names are compared by their bytes, and base's modes as git reads them (`base-entry`): an entry old git
      wrote under 100664 matches the fix tree's copy, which git rewrote as 100644. An entry whose mode and id equal
      base's is left out, and so is a deleted one. Each entry is read by the id its tree names, so two entries of one
      name are both listed. It returns nil, so the commit is unreadable, when a tree cannot be read and checked,
      base's tree holds two entries of one name (`unique-names?`; git writes no such tree and its fsck refuses one),
      so a fix entry has no one base entry to be measured from, or a changed entry is neither a file nor a tree (a
      gitlink, or a mode git does not write), or its name is not valid UTF-8, holds a `/`, or is empty, `.` or `..`.
3. `fix-head/commit-files` returns `{:files :base-texts}`: the fix commit's added and changed files, and the text base
   holds at each of their paths, every object read and checked. Nil when one cannot be. It no longer calls
   `diff-tree` or `cat-file blob`. `fix-head/unpushable-commits` reads the fix commit's parents from its checked bytes
   (`fix-objects/read-commit`), so a commit object rewritten to name base as its parent is refused.
4. `fix-loop/check-fix` takes the base texts and puts them in the gate context as `:execution/base-texts`; the second
   gate run passes `commit-files`' map, the first passes nil. `gate.git-change/base-text` answers from that map when
   the context holds it, nil for a path it does not hold, so the secrets gate's old version of a file is the one the
   fix loop checked. The map is read once, by `commit-files`, before the gates run, so a base object forged after that
   read does not change what the gates measure the commit's files from; the secrets gate's own reads through git are
   under Known Limits 3.

## Testing Plan

1. `fix-objects-integration-test/base-forged-after-commit-files-does-not-hide-a-credential-test`, through
   `run-fix-loop`: after the first gate run the fix file is rewritten with the credential, and once `commit-files` has
   read the commit, base's blob of that file is rewritten to hold the credential too, so git shows it as unchanged.
   The fix is refused as `:fix-commit-rejected` and origin is unchanged.
2. `a-forged-commit-does-not-hide-its-parent-test`: the fix commit sits on an intruder commit that adds the
   credential; its object is rewritten to name base as its parent. Git shows base as the parent; `unpushable-commits`
   refuses it. It also refuses a commit on base with the intruder as a second parent, and one whose second parent line
   is in uppercase hex, which git reads as a parent.
3. `a-sha256-repository-is-read-and-checked-test`: in a SHA-256 repository, `commit-files` reads the fix's file and
   base's text, `unpushable-commits` passes the commit, and a rewritten base blob makes the commit unreadable.
4. `a-planted-pack-entry-does-not-hide-a-credential-test` (variant A): git shows the fix blob without the credential,
   a plain push gives the remote the credential, and `commit-files` returns nil.
5. `a-forged-base-object-does-not-hide-a-credential-test` (variant B): with base's blob rewritten to hold the
   credential, `check-fix` reading base through git passes the fix, and `commit-files` returns nil; with base's root
   tree rewritten to name the fix blob, or base's commit object rewritten to name such a tree, git's `diff-tree` lists
   no change, and `commit-files` returns nil.
6. The tree walk, in three tests:
   1. `commit-files-lists-what-a-fix-changes-test`: a fix that only deletes a file gives no files and no base texts; a
      file changed in a directory is read with base's text; a directory replaced by a file and a file by a directory
      are each listed with no base text.
   2. `commit-files-reads-base-under-modes-git-no-longer-writes-test`: base entries stored under 100664 and 040000 are
      compared as git reads them, so an entry the fix leaves alone is not listed and base's text of a changed file
      next to one is read; so is a base entry whose 22-digit mode overflows a long, which git reads as 100644, whether
      the fix leaves it alone or changes it.
   3. `commit-files-refuses-an-entry-it-does-not-take-test`: a changed entry named `..`, `.`, empty or `x/y` makes the
      commit unreadable, and so does one whose name is not UTF-8 and holds the blob base holds under another name that
      is not UTF-8 either (both decode to the same text), a changed entry stored with mode 100664, which git reads as
      100644, a changed directory entry that names a tag of a tree holding the credential, which git's `diff-tree`
      reads through, and a base tree holding two entries named `fix.txt`, which git's fsck reports as
      `duplicateEntries`.
7. `git-object-test/batch-record-takes-one-whole-record-test`: a record's type and content; nil for a `missing` line,
   a record longer or shorter than its stated size (one longer by a byte and still ending in a newline among them),
   one that does not end in a newline, and a negative or unreadable size.
8. `an-added-file-s-base-forged-after-commit-files-test`, through `run-fix-loop`: the fix adds `src/new.txt`; after
   the first gate run the file is rewritten with the credential, and once `commit-files` has read the commit, base's
   `src` tree is rewritten to hold `new.txt` with the credential. The empty base texts `commit-files` read still reach
   the gates, so the fix is refused and origin is unchanged.
9. `a-forged-fix-tree-or-commit-is-not-read-test`: the fix commit's root tree, or the fix commit object, rewritten so
   that git shows a clean blob at a fix file whose id holds the credential: `commit-files` returns nil. It also
   does when the fix blob's object is stored under a tree header with its bytes unchanged, which git reports as a tree.
10. `gate.git-change-integration-test/base-text-answers-from-the-caller-s-base-texts-test`: the map's text, not git's,
   and nil for a path the map does not hold.
11. Placement: every test this PR adds that builds a git repository takes over 100 ms, so it is a project test under
   `projects/miniforge/test`, which `bb test:integration` runs, as the Polylith rule's test placement asks. That is
   `pr-lifecycle.fix-objects-integration-test` with its fixtures (`fix-objects-fixtures`), and
   `gate.git-change-integration-test`. Under babashka each of their tests takes 0.2 to 2.2 seconds on this machine,
   more under load. The batch record test reads no repository and stays in the brick, in
   `pr-lifecycle.git-object-test`. The fixtures build on PR 4c's `git-repo-fixtures`, whose `repo!` now takes an
   object format, so the SHA-256 case shares its setup. The five brick tests this PR changes are main's, adjusted to
   `commit-files`' map and the refusal's message key.
12. Under babashka, 127 namespaces from the components this stack touches: nearly all of `pr-lifecycle`'s, `gate`'s
    and `release-executor`'s test namespaces, and a selection from `dag-executor`, `cli`, `phase-software-factory` and
    `workflow`; 4 of them are test support namespaces. 1675 tests, 7290 passing. The 3 failures and 3 errors fail the
    same way on main under babashka: `fix-loop-head-test/a-fix-whose-gate-throws-is-taken-back-test` cannot build a
    `StackOverflowError` there, and four `gate.format-test` `repair-format-*` tests, one of which fails two
    assertions. On the JVM, the 9 brick test namespaces of the changed code (`git-object-test`, `fix-loop-head-test`,
    `fix-loop-stage-test`, `fix-loop-test`, `controller-test`, `policy-eval-responder-test`, and gate's
    `git-change-test`, `no-secrets-test` and `syntax-test`): 198 tests, 681 assertions; and through
    `-M:test:integration`, this PR's two project namespaces and PR 4c's three, whose fixtures it changes: 20 tests,
    119 assertions. No failures or errors.
13. Mutation check (each mutant loaded over the real namespace, then the test that should catch it run, the project
   tests from `projects/miniforge/test`), under babashka, all 33 killed. There are 33 runs of 31 distinct edits; OV2
   and OV10 repeat OV1's and OV9's edits against a second test. An object read without the hash check (OV1, OV2); a
   base text that cannot be read taken as none (OV3); a base tree that cannot be read taken as empty (OV4); the fix
   commit's parents read through git (OV5); the second gate run without the base texts (OV6); the gate reading base
   through git despite the map (OV7); a 64-digit id hashed as SHA-1 (OV8); a changed entry that is neither a file nor
   a tree skipped (OV9, OV10); unchanged entries listed (OV11); a changed tree not walked (OV12); names compared as
   text (OV13); a changed entry with a name that is not one file's taken (OV14), or one holding `/` (OV15), or `..`
   (OV16); uppercase hex ids not read (OV17); only the first parent read (OV18); a batch record taken without its
   closing newline (OV19), or with a negative size (OV20), or one longer than its stated size (OV23); a name that is
   not UTF-8 decoded with replacements (OV21); empty base texts not passed to the gates (OV22); base's entry taken as
   a file whatever its mode (OV24); an empty or `.` name taken (OV25); base's modes compared as stored (OV26); base's
   tree read through git's view of its commit (OV27); a mode parsed from all its digits (OV28); the fix tree read
   without the hash check (OV29); the fix commit's tree read through git's view of the commit (OV30); a directory
   entry read through a tag to the tree it names, as git reads it, with the hash check left out (OV31): the hash check
   alone already refuses the tag, since a tag's bytes hashed as a tree do not give the tag's id; the type git reports
   not checked (OV32); a base tree with two entries of one name walked (OV33).

## Deployment Plan

No migration. The fix loop refuses, as `:fix-commit-rejected`, a fix commit whose objects do not hash to their ids,
whose changed tree entries name an object of another type (a tree entry naming a tag, for example, which PR 4c read
through and the push then failed on), whose objects git reports under another type than the one named, whose base tree
holds two entries of one name, or whose changed entries carry a mode git does not write or a name that is not one
file's (not UTF-8, holding a `/`, or empty, `.` or `..`). The refusal's text now reads "the files commit {sha}
changes, or base's copies of them, cannot be read, do not match their ids, or include an entry the fix check does not
take (a submodule, a mode git does not write, or a name git does not write or that is not UTF-8)". A fix commit whose
own object does not hash to its id is refused as `:fix-head-moved`. Each object read starts one `git cat-file --batch`
process: three for the base and fix commits, and two for each changed tree or file that base also holds (one for an
added one).

## Security Considerations

In the default local mode the session runs with the user's own rights; see PR 4 and PR 4b. This PR narrows what a
process the session left running can change in what is pushed, within the boundary under Known Limits: the gates now
read the bytes the commit's ids name, for the fix's files and for the base texts they measure from. The push does not
change: forged bytes can still reach origin as an object no ref reaches (Known Limits 5), which PR 4g closes.

## Known Limits

The threat boundary is PR 4c's: a process the session left running that survived the process-group kill, runs as the
same user, and writes the repository (the worktree, the git dir, objects included, and the repository's config). Out
of scope: a process that also races the push itself, and one that changes the user's global or system git config,
credentials or the remote. Forged objects are inside the boundary.

1. Git's fast-forward check before the push reads stored commit objects: a commit stored under base's id with
   origin's new tip added as a parent gets a plain push past it, and the push then replaces another author's commit on
   origin. This PR does not change that check. PR 4g (`fix/pr-fix-push-checked-objects`) closes this case: the push
   reads only checked copies of base's commit and its parents, where origin's new tip is absent, so git refuses the push
   ("fetch first"). PR 4e (`fix/pr-fix-push-lease`) pushes with a lease on base's id, for a remote branch deleted or
   moved meanwhile.
2. A fix commit whose object fails the check is refused as `:fix-head-moved`, naming only the fix commit: git's own
   walk from base checks the tip's hash and fails, so `unpushable-commits` returns `[sha]`, and the commits under it
   are not listed.
3. The gates' other reads still go through git: `changed-paths`, the syntax gate's list of the checkout's changed
   files, the secrets gate's walk of the commits since the base and its diff of the checkout against the base. A
   forged object these reads see cannot hide a file from the second gate run, which checks every file the commit
   changes, read from checked objects. Some forgeries still make one of them fail, which refuses the fix: git checks a
   root tree's hash when `git diff` compares it with the index or the checkout, as `changed-paths` does, though not in
   `diff-tree` or between two commits, so a base root tree forged after `commit-files` makes the syntax gate refuse the
   fix. The commit step builds the fix commit through git from the index; `commit-files` then reads what
   it built.
4. `blob-text` decodes a blob as UTF-8, as git's output was decoded before, so a byte sequence that is not UTF-8
   reaches the gates replaced.
5. The push itself still sends what `pack-objects` reads from the shared object store, as on main. `pack-objects`
   finds the objects origin already has by walking base's trees there, without hash checks. A process that forges one
   of base's trees after the check, so that it no longer lists an unchanged subtree or file, and also forges that
   object's bytes, makes the push send those bytes. Origin stores them under the id they hash to, as an object no ref
   reaches, and accepts the push, since it already holds the object the fix commit names. The branch's content on
   origin is right; origin also holds the forged bytes, a credential among them. Checked with plain git against a
   local bare remote, and through `run-fix-loop` with the forgery made right after `commit-files`. A forged object
   origin does not already hold by id is rejected instead (`missing necessary objects`). PR 4g
   (`fix/pr-fix-push-checked-objects`) pushes from an object directory that holds only the objects the recheck
   hashed.
6. `commit-links` reads a commit as `git commit-tree` writes it. On bytes it does not write, git can read other
   parents: for a last line `parent <base>` with no newline git reads none, and a parent line after the first that
   ends in a carriage return makes git reject the commit, while `commit-links` reads base as the parent in both. The
   fix commit's bytes are the ones the fix loop's `commit-tree` wrote, checked against its id, and in both cases the
   push fails.

## Related Issues/PRs

Part of a stack of 24 PRs that replaces PR #2263 (`fix/pr-monitor-cli-wiring`), which was over the 600-line PR budget.
The code comes from PR #2263's last head, with review fixes added. This is PR 4d; PR 4c (#3288) is merged, so it is
based on main.

1. PR 0, `refactor/pr-fix-recovery-strata`: the hook's stratum autofix of submission_recovery.clj, alone (#2832,
   merged).
2. PR 1, `fix/pr-fix-agent-config-files`: agent CLI config files restored byte for byte, never through a link (#2824,
   merged).
3. PR 1b, `fix/pr-fix-cursor-launch-dir`: Cursor runs only where a session installed its allowlist; calls outside a
   session refuse it (#2837, merged).
4. PR 1c, `fix/pr-fix-tester-workdir`: the tester's agent CLI starts in the task worktree (#2932, merged).
5. PR 2, `fix/pr-fix-agent-role-files`: role files put back after a session; the caller's check after each session
   (#2828, merged).
6. PR 2b, `fix/pr-fix-session-check-once`: the session check runs once per session and any result stops the turn; no
   curator for it (#2842, merged).
7. PR 3, `fix/pr-fix-gates-and-head`: fix gates read the PR worktree; a session that moves HEAD is refused (#2830,
   merged).
8. PR 4, `fix/pr-fix-commit-tree`: the fix commit built with commit-tree, and HEAD moved to it by compare-and-swap
   (#3277, merged).
9. PR 4b, `fix/pr-fix-push-checked-id`: the fix commit checked, then pushed by its id (#3286, merged).
10. PR 4c, `fix/pr-fix-pinned-objects`: the fix's push and reads pin what a commit id names; the fix path's git
    refuses ext (#3288, merged).
11. PR 4d, `fix/pr-fix-verified-objects`: the fix's recheck reads only objects whose bytes hash to their id (this PR).
12. PR 4g, `fix/pr-fix-push-checked-objects`: the fix's push sends only the objects the recheck hashed.
13. PR 4e, `fix/pr-fix-push-lease`: the fix's push carries a lease on the base's id, so origin takes it only at the
    base.
14. PR 4f, `fix/pr-fix-bounded-git`: the fix path's local git calls run with a deadline.
15. PR 5, `fix/pr-fix-helper-rules`: fix-helpers: rules for the helper commands a config names (library).
16. PR 6, `fix/pr-fix-helper-files`: fix-helpers: implicit programs, remote helpers and the files they read (library).
17. PR 7, `fix/pr-fix-config-guard`: a git config snapshot, compared after each session and before the push.
18. PR 7b, `fix/pr-fix-config-guard-gates`: the git config compared again before a later session, the gates, staging,
    the commit and the gates' read of it.
19. PR 8, `fix/pr-fix-config-approval`: approved config, quarantine and admission; a new monitor approves its config.
20. PR 9, `fix/pr-fix-helper-wiring`: helpers that run checkout files are refused; the files helpers run are digested.
21. PR 10, `fix/pr-fix-monitor-guard`: the monitor's fix guard: the PR's branch at its head, a clean tree, a fix lock.
22. PR 11, `fix/pr-fix-reply-commit`: a fix's reply names the pushed commit.
23. PR 12, `fix/pr-fix-monitor-agent`: the CLI's monitor generate-fn (pr-monitor-agent), called by nothing yet.
24. PR 13, `fix/pr-fix-cli-wiring`: `mf pr monitor` uses that generate-fn, with trusted authors and --approve-config.

## Checklist

- [x] New assertions fail on PR 4c, run with this PR's `git-object` so the fixtures load: there `commit-files` returns
  the forged files and the vector shape, `unpushable-commits` passes the forged commit, `check-fix` takes no base
  texts, and the loop-level tests push the credential. These pass on PR 4c too:
  1. the checks of what git itself shows or does (git shows base holding the credential, the clean blob or tree, no
     change to `fix.txt`, the tag's file, the regular-file mode, the parents `rev-list` reads, and a plain push
     giving the remote the credential);
  2. in `a-forged-commit-does-not-hide-its-parent-test`, the refusals of the intruder as parent, as second parent and
     in uppercase hex, which guard against a regression; only the forged commit passes on PR 4c;
  3. the empty name in `commit-files-refuses-an-entry-it-does-not-take-test`, which git refuses too;
  4. in the SHA-256 case, the id algorithm and `unpushable-commits` passing the commit;
  5. the batch record test, whose namespace is new in this PR;
  6. git's own copy of base, with no map, in the base-text test.
- [x] Stratum lint, clj-kondo, commit and PR budgets pass, the PR budget with the override below
- [ ] Copilot review comments answered

MINIFORGE_PR_BUDGET_OVERRIDE: 1177/600 lines; the checked reads, the tree walk and the base texts passed to the gates
close the forged-object gap only together, and 691 of the lines are tests and test fixtures, most of them the fixtures
that forge loose objects and packs and the tests that use them.
