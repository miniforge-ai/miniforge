<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# feat(pr-lifecycle): fix-helpers' rules for the helper commands a git config names

## Overview

PR 5 of 27 that replace PR #2263. Its base is main. Adds `fix-helpers`, a library that says whether the fix loop may
run with a git config entry set to a value, `fix-helper-paths`, which says where the files a helper names are, and
`fix-helper-rules`, which reads and checks the rules' data. A program key names a command git runs; its value is
refused when it can run code from the PR's checkout. Nothing calls the library yet. PR 6 (`fix/pr-fix-helper-files`)
adds the programs git runs without a config key, and PR 9 (`fix/pr-fix-helper-wiring`) makes the fix loop's config
check refuse what it names.

## Motivation

The fix loop runs git with the monitor's credentials in a checkout an agent session just wrote. Git runs commands the
config names: a filter's `clean` on `git add`, `core.sshCommand` and credential helpers on push, `gpg.program` on a
signed commit. If such a command is a file in the checkout, or an interpreter that loads code from it, the session
chooses what runs with those credentials. A check of the config values alone does not see this:
`filter.x.clean=sh scripts/filter.sh` stays the same value after the session rewrites `scripts/filter.sh`. PR #2263
added this check; this PR is its rule layer, split out to keep each PR under 600 lines.

## Changes in Detail

1. `config/pr-lifecycle/fix-helpers.edn` holds the data the rules treat as running code they cannot see: the
   interpreters and launchers (the shells sh, bash, dash, zsh, ksh, ksh93, mksh, oksh, ash, yash, posh, csh, tcsh and
   fish; busybox; python, pypy, micropython, jython, node, nodejs, deno, bun, perl, ruby, jruby, php, lua, luajit,
   Rscript, pwsh, tclsh, wish, awk, sed, expect, osascript, java and go; and env, nice, nohup, timeout and xargs), the
   code options (one dash with `c`, `e`, `m`, `r`, `I`, `M`, `p`, `s`, `i`, `f`, `E` or `l` among its letters, and
   `--eval`, `--require`, `--import`, `--loader`, `--experimental-loader`, `--print`, `--rcfile`, `--init-file`,
   `--interactive`, `--file`, `--exec`, `--load`, `--include`), the stdin roots `/dev` and `/proc`, and the project
   runners, refused whatever their arguments because they read their project's code or config from the directory they
   run in: bb, clojure, clj, lein, npm, npx, yarn, pnpm, corepack, deno, bun, cargo, mvn, gradle, ant, sbt, rake,
   bundle, composer, mix, dotnet, just, task, poetry, pipenv, uv, tox, nox, make and gmake. `-f` and `--file` name the
   program's file (awk, sed, expect, php, Rscript), `-` included; `-l` and `--include` load a module or source file
   that lua and gawk look for in the directory they run in. It also holds git's config options, `-c`, `--config-env`
   and `--exec-path`, refused after a word that is git. `fix-helper-rules` reads the file once (`helper-rules`) and
   checks it against `HelperRules`, a malli schema (`checked-rules`): every key and no other, each list a vector of
   non-blank strings. A file that does not fit throws, so no check runs with a part of the rules.
2. Word rules (`fix-helpers`, Layer 0):
   1. `program-key?`: the keys that name a program. Filter `clean`, `smudge` and `process`; `core.sshCommand`,
      `core.askPass`, `core.fsmonitor`, `core.gitProxy`, `core.editor`, `core.pager`, `sequence.editor`, `pager.*`
      and `interactive.diffFilter`; `gpg.program`, `gpg.*.program` and `gpg.ssh.defaultKeyCommand`; credential
      helpers, URL-scoped ones included; `diff.external`, diff `textconv` and `command`; merge drivers; a remote's
      `receivepack` and `uploadpack`, and `uploadpack.packObjectsHook`; a configured hook's command
      (`hook.*.command` and `hook.command`); `alias.*`. A subsection may hold any character, a line separator such
      as U+2028 included.
   2. `ext-transport?`: a remote URL, push URL or insteadOf base on the `ext::` transport, matched the same way.
   3. `switch-value?`: a git boolean in `core.fsmonitor` or `pager.*`, which is not a command.
   4. `shell-syntax?`: `$`, a backtick, `;`, `|`, `&`, `(`, `)`, `<`, `>`, a newline, quotes, a backslash, glob
      characters and braces, after git's leading `!` is removed.
   5. `words`, `path-word?` (a word that starts with `~` or holds a `/`), `option-value` (a `-x` or `--opt=` prefix
      removed), `interpreter?`, `code-option?` and `option-of?` (an option alone or joined to its value by `=`).
3. Paths (`fix-helper-paths`), a namespace of its own so that each file stays within three strata:
   1. `expand-home` (`~`, not `~user`), `real-path` (`toRealPath`), `under?` and `owner-executable?`.
   2. `walked-paths`: every path an absolute path passes through as written, one per name, with `..` taken as the
      parent of the path before it and no link followed.
   3. `inside?`: a path, `~` expanded and taken from the worktree when relative, is inside when a path it passes
      through as written resolves to the worktree, a git dir or a path below one. A link in the worktree to a file
      outside, a path that leaves the worktree through such a link with `..`, a file not there yet and every relative
      path are inside: git can replace or add them after the check. A change of case is resolved by the file system.
   4. `program-path` finds a program as git does. A credential helper that is neither a `!` command nor an absolute
      path resolves only as `git-credential-<name>`, since git runs `git credential-<name>`. An absolute path
      resolves as it is, a path with a `/` from the worktree, where git runs helpers, and a bare name from git's
      exec path, then PATH. A name resolves to the first regular file this process may execute, which the shell
      runs, and only when that is also the first file with its owner execute bit, which git's own lookup runs. A
      file both skip therefore does not hide a later one, and a name the two lookups would resolve to different
      files resolves to nothing. While PATH or the exec path is unsafe, no bare name resolves.
4. Resolution (`fix-helpers`, `context` in Layer 0 and the rest in Layer 1):
   1. `context` reads the worktree's real path, its git dirs, the home directory, PATH and git's exec path. It sets
      `:unsafe-path?` when a PATH entry is empty or relative, which git and its helpers resolve in the worktree they
      run in, or is inside the worktree or a git dir (`inside?`), whether or not it exists, and `:unsafe-exec-path?`
      by the same rule for the exec path.
   2. `interpreter-refused?`: for each word of the command that is an interpreter or launcher, by its name as written
      or as resolved, the command is refused when a later word is a code option or a lone `-`, when no later word
      names a script, or when a later word that is not an option is not an absolute path to a file outside the
      worktree and its git dirs, as written and as resolved (`inside?`), or is under the stdin roots. Git gives a
      filter the file on stdin, so a missing script, `sh -s`, `-i`, `-` and `/dev/stdin` all run the file. Every word
      is checked, so a launcher, listed or not, is checked with the interpreter it runs: `stdbuf -o0 python3 -m mod`
      and `env /bin/sh` are refused.
   3. `inside-word?`: the candidates of a word are the word as written, without an option prefix and after an `=`,
      each also without a leading `!`. A candidate that is absolute or starts with `~`, or is a relative path that is
      neither an option nor holds an `=`, is inside as `inside?` decides, whether or not it exists. Any other is
      inside when the worktree has an entry of that name, a link included.
   4. `git-option-refused?`: a word that is git, by its name as written or as resolved, followed by `-c` or
      `--config-env`, which set a config key and so a program key, or `--exec-path`, which sets where that git runs
      its own programs from.
5. `refused?` (Layer 2) combines them for one config key and value: an `ext::` transport and an alias named
   `credential-*`, which git runs when it finds no `git-credential-<name>`, are refused. A program key's value is
   refused when it holds shell syntax, when its program resolves to no file or to one inside the worktree or a git
   dir, when the program is named by a path that `inside?` holds for, so every relative path, when
   `interpreter-refused?` or `git-option-refused?` holds, when any word is a project runner, by its name as written
   or as resolved, or when another word names a path inside them (`inside-word?`). An alias counts only as a `!`
   command. A blank value and a git boolean where git takes one run nothing and are not refused.

## Testing Plan

1. `fix-helpers-test` builds a temp layout of files that stand in for PATH, git's exec path and the home directory.
   1. `test-each-way-around-the-helper-check-is-refused`: shell syntax, an unresolved program, a link into the
      worktree, a word naming a worktree file, an interpreter with a code option, a stdin script or no script, a
      launcher in front of one, an alias, a credential helper's name, an `ext::` URL, an `ext::` push URL or
      pushInsteadOf base, a script that is a link to `/dev/stdin`, a `~user` word, and a worktree file named by each
      program key not covered elsewhere (filter `smudge`, `core.askPass`, `core.gitProxy`, `core.fsmonitor`,
      `gpg.program`, `gpg.ssh.defaultKeyCommand`, `diff.external`, a diff `command`, a merge driver, a remote's
      `receivepack` and `uploadpack`), git given `-c` as an alias's program or as a later word, an interpreter with no
      script behind a launcher (`env <dir>/sh`), a hook command, named or not, and keys whose subsection holds U+2028
      (a filter, a remote URL, an `ext::` insteadOf base), are each refused.
   2. `test-each-listed-rule-refuses-a-helper`: each shell character alone, each code option and each interpreter of the
      rules with a script outside the checkout, `lua -lmod` and `gawk --file=-` with one, each project runner (make
      and gmake among them) with a script outside the checkout, and git with each of its config options, alone or
      joined to a value, are refused. The test names every entry itself, so
      dropping one from the rules fails it.
   3. `test-a-path-is-inside-by-where-it-is-written`: a program or a word whose path passes through the worktree or a
      git dir as written is refused: a relative program (`bin/x`) and an absolute one, each a link in the worktree
      to a file outside; a path that leaves the worktree through a link there with `..`; a file not there yet, in the
      worktree, in a git dir, through `~` or after `--file=`; a relative path; a bare word naming a link in the
      worktree; a worktree file behind `!` after an `=`. So are an interpreter's script reached through a link in the
      worktree, and a bare name while a PATH entry or the exec path in the worktree does not exist yet.
   4. `test-programs-outside-the-checkout-are-accepted`: programs and scripts outside the checkout, a program whose
      `..` stays outside, a path outside joined to an option (`-i<path>`, `-oIdentityFile=~/...`), git with no config
      option, a blank value and a git boolean are accepted.
   5. `test-the-rules-file-is-checked-against-its-schema`: the shipped rules load, and rules with a key left out, an
      unknown key, a name list that is not a vector, or a blank name each throw.
   6. `test-an-unsafe-path-refuses-bare-names`: an empty, relative or in-worktree PATH entry refuses every bare name;
      an absolute program is still accepted.
   7. `test-a-file-the-path-lookup-skips-hides-nothing`: a file without execute permission, which the shell and git
      skip, and a directory hide neither a later link into the worktree nor a later program, and a name the two
      lookups resolve to different files resolves to none. `test-git-reads-the-owner-execute-bit`: a file counts for
      git's lookup only with its owner execute bit.
2. `fix-helpers-test` on the JVM, with `*warn-on-reflection*` on and no warning in `fix-helpers` or
   `fix-helper-paths`: 8 tests, 253 assertions, no failures or errors. Six passes in one JVM, each even pass in
   reverse order. The slowest test, `test-each-listed-rule-refuses-a-helper`, took 127 ms in the first pass, which
   includes the namespace's first read of its rules and cold file-system calls, then 150, 80, 133, 87 and 45 ms, a
   median of 87 ms, on a shared host under load; no other test's later passes went over 69 ms. Under babashka: 8
   tests, 253 assertions passed.
3. Mutation check (each mutant loaded over the real namespace, then the test that should catch it run), 40 mutants,
   all killed, run on this PR's first three commits, before its pre-push review fixes, which only add refusals, test
   vectors and the tests' names; the merge of main changes neither `fix_helpers.clj` nor its test: shell syntax not
   refused (H1); ~ not expanded (H2); paths normalized, not resolved (H3); an unresolved program accepted (H4); no
   git-credential- prefix (H5); exec path not searched (H6); empty or relative PATH entries allowed (H7); a PATH entry
   in the worktree allowed (H8); other words not checked (H9); option prefix not stripped (H10); editor and pager keys
   under core dropped (H11a); `sequence.editor`, `pager.*` and `interactive.diffFilter` dropped (H11b); URL-scoped
   credential helpers dropped (H11c); uploadpack.packObjectsHook dropped (H11d); ext:: transport not refused (H12);
   git booleans read as commands (H14); git dirs not roots (H15); a sibling with the worktree's name as prefix is
   inside (H16); -s not a code option (S1); -i not a code option (S2); the - script operand accepted (S3); a script
   under the stdin roots accepted (S4); --interactive accepted (S5); a credential helper falls back to the bare name
   (C1); an alias named credential-* not refused (C2); aliases not program keys (C3); a git-command alias read as a
   program (C4); interpreters not recognised (I1); code options not refused (I2); interpreter arguments need not be
   absolute (I3); the resolved program's name not matched (I4); xargs not a launcher (I5); option clusters not
   searched for code letters (I6); long code options not refused (I7); only the first word searched for an interpreter
   (I9); words after a launcher resolved as written only (I10); an interpreter with no script accepted (I8); the
   shell's lookup takes a file it cannot execute (X2); the shell's and git's picks need not agree (X3); git's lookup
   takes any file (X4). From the pre-push review, 11 mutants, all killed, run under babashka on this PR's head, with
   the restored namespace's 6 tests and 189 assertions passing: project runners not refused (HR1); bb not a project
   runner (HR2); an interpreter (HR3) or a code option letter (HR4) dropped from the rules; `<` not shell syntax
   (HR5); `gpg.program` (HR6) or a remote's `uploadpack` (HR7) not a program key; a push URL not an `ext::` transport
   (HR8); a script under the stdin roots by its real path not refused (HR9); `~user` taken as a relative path (HR10);
   a directory on PATH taken as the program (HR11). After the security review and Copilot's first review, 49 mutants,
   all killed, run under babashka on this PR's head, with the restored namespace's 8 tests and 253 assertions passing:
   HR1 to HR9 and HR11 again; a path checked as itself only, not as each path it passes through (SR1); `..`
   normalized before the walk (SR2); a program's path as written not checked (SR3); an interpreter's script checked
   by its real path only (SR4); a path word inside only when it exists (SR5); a PATH entry checked by its real path
   only (SR6); the exec path not checked for bare names (SR7); a leading `!` kept (SR8); a bare word's entry followed
   through a link (SR9); git's config options not refused (SR10), not matched when joined to a value by `=` (SR11), or
   checked only when git is the program (SR12); `--config-env` dropped (SR13); csh, tcsh, fish, pypy, luajit or
   busybox dropped (SR14 to SR19); an option or `=` word read as a relative path (SR20); make and gmake interpreters,
   not project runners (CR1); the code option letters `l`, `f` or `E` (CR2) or the long options `file`, `exec`, `load`
   or `include` (CR3) dropped; hook commands not program keys (CR4), or only named ones (CR5); program keys (CR6),
   remote URL keys (CR7) or `ext::` insteadOf keys (CR8) matched without DOTALL; only the first interpreter checked
   (CR9); the rules not checked against `HelperRules` (SC1), its map left open (SC2), the interpreters allowed any
   value (SC3), blank names allowed (SC4), `:fix-helpers/git-options` optional (SC5).

## Size

MINIFORGE_PR_BUDGET_OVERRIDE: 630/600 reportable lines, 381 source and 249 test. The schema of fix-helpers.edn, which
config-as-data requires of every config file and this PR adds the file, takes it past 600; split out, the file would
land on main without one.

1. The rules as first opened, 464 lines.
2. The security review's fixes, 120: paths judged as written (`fix-helper-paths`), git's config options, and more
   shells and runtimes.
3. Copilot's first review, 9: every interpreter checked, hook commands, keys with a line separator, make as a project
   runner, and more code options (most of that change is in the EDN, which the budget does not count).
4. The schema, 37: `fix-helper-rules` (`HelperRules`, `checked-rules`, `helper-rules`, moved from `fix-helpers` so
   that each file stays within three strata) and its test.

## Deployment Plan

No migration and no behavior change: nothing calls `fix-helpers` until PR 9.

## Security Considerations

The rules read the file system and run no program. They decide what git would run from the config and the environment
as they are when checked; later PRs compare the config before the push (PR 7) and before staging and the commit (PR
7b) and digests the files the helpers run (PR 9), so a change after the check is refused there. The rules cover where
the program is and what its words name, not what the program does once it runs.

## Known Limits

1. The shell's and git's lookups differ only for a file another user owns or when the monitor runs as root; such a
   name resolves to nothing and is refused, which can refuse a config that would have been safe.
2. `~user` is not resolved, so a word that uses it counts as inside the worktree and is refused.
3. The interpreter and project-runner lists name the programs known to run code from their arguments or from the
   directory they run in.
4. A relative word with a `/` is refused even when the program reads it as a name or a URL, not a path, since it
   names a path in the worktree whether or not that path exists.
5. The pre-push review listed mutants this PR leaves standing that only refuse more: the `!` exclusion in
   `credential-lookup?`, the absolute-path exclusion for credential helpers, the `--opt=` branch of
   `option-value`. Taking `~user` as a relative path (HR10) no longer changes a result, since a relative path is
   inside; it is left out of the second run. The case-change vector (`/REPO/`) tests case folding only on a
   case-insensitive file system such as macOS's; on Linux it is refused because the path does not exist. The
   `/dev/stdin` link resolves under `/dev` on macOS; on Linux a pipe on stdin may not resolve, and the vector is then
   refused as unresolved.

## Related Issues/PRs

Part of a stack of 27 PRs that replaces PR #2263 (`fix/pr-monitor-cli-wiring`), which was over the 600-line PR budget.
The code comes from PR #2263's last head, 5cded3c14, with review fixes added. This is PR 5. Every PR below it has
merged except PR 4h (#3406), which this PR does not depend on, so its base is main. PR 6 comes next.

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
11. PR 4d, `fix/pr-fix-verified-objects`: the fix's recheck reads only objects whose bytes hash to their id (#3295,
    merged).
12. PR 4g, `fix/pr-fix-push-checked-objects`: the fix's push sends only the objects the recheck hashed (#3298, merged).
13. PR 4e, `fix/pr-fix-push-lease`: the fix's push carries a lease on the base's id, so origin takes it only at the
    base (#3300, merged).
14. PR 4f0, `fix/event-sink-interrupted-write`: an event published on an interrupted thread keeps its file
    (#3349, merged).
15. PR 4f, `fix/pr-fix-bounded-git`: run-bounded kills its child on an interrupt and returns the interrupt as data
    (#3303, merged).
16. PR 4i, `fix/pr-fix-git-deadline`: the fix path's local git calls run with a deadline (#3309, merged).
17. PR 4h, `fix/pr-fix-bounded-gates`: the gates' git and pr-lifecycle's gh calls run with a deadline (#3406).
18. PR 5, `fix/pr-fix-helper-rules`: fix-helpers: rules for the helper commands a config names (library) (this
    PR).
19. PR 6, `fix/pr-fix-helper-files`: fix-helpers: implicit programs, remote helpers and the files they read (library).
20. PR 7, `fix/pr-fix-config-guard`: a git config snapshot, compared after each session and before the push.
21. PR 7b, `fix/pr-fix-config-guard-gates`: the git config compared again before a later session, the gates, staging,
    the commit and the gates' read of it.
22. PR 8, `fix/pr-fix-config-approval`: approved config, quarantine and admission; a new monitor approves its config.
23. PR 9, `fix/pr-fix-helper-wiring`: helpers that run checkout files are refused; the files helpers run are digested.
24. PR 10, `fix/pr-fix-monitor-guard`: the monitor's fix guard: the PR's branch at its head, a clean tree, a fix lock.
25. PR 11, `fix/pr-fix-reply-commit`: a fix's reply names the pushed commit.
26. PR 12, `fix/pr-fix-monitor-agent`: the CLI's monitor generate-fn (pr-monitor-agent), called by nothing yet.
27. PR 13, `fix/pr-fix-cli-wiring`: `mf pr monitor` uses that generate-fn, with trusted authors and --approve-config.

## Checklist

- [x] New assertions fail without the code under test (mutation check)
- [x] Stratum lint, clj-kondo, commit and PR budgets pass
- [ ] Copilot review comments answered
