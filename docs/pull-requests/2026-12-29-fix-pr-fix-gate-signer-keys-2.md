<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# fix(pr-lifecycle): the fix gate judges signer keys only for a command that can sign

## Overview

The helper check behind `fix-gate/gate` now judges a config key only for the directions whose commands can read it.
The signer keys (gpg.program, gpg.openpgp.program, gpg.x509.program, gpg.ssh.program and gpg.ssh.defaultKeyCommand)
are judged for a :local command and not for a :fetch or a :push. The gate's pinned options turn off push signing, so
a push under the gate starts no signer whatever the config says. For a :local command, which can sign, the gate also
refuses a gpg home, or a gpg configuration file in it, that the worktree or a git dir can change.

Part of the stack that replaces PR #2263. Stacked on #3701 (`fix/pr-fix-git-pins-2`), which is not merged yet; this
PR targets that branch.

## Motivation

The allowlist approves only gpg, gpg2, gpgsm and ssh-keygen as signers. A machine whose global config names another
signer, such as a signing agent's own program for gpg.ssh.program, had every fix loop command refused, an ls-remote
and a push included. Neither starts a signer once push signing is pinned off.

A command that signs runs gpg or gpgsm, which read their options from the gpg home. An option there can name a
program gpg starts, such as `keyboxd-program` in `common.conf`. The helper check reads git's config, not these
files.

## Changes in Detail

1. `config/pr-lifecycle/fix-helpers.edn`: three `:never-read` entries with `:directions [:fetch :push]`:
   `gpg\.program`, `gpg\.(openpgp|x509|ssh)\.program` and `gpg\.ssh\.defaultkeycommand`. Their comment names the
   `push.gpgSign=false` pin of `fix-git-pins/pinned-args`, on which the :push exemption rests. The file's header says
   what `:directions` means.
2. `fix-helper-rules`:
   1. `HelperRules`: a `:never-read` entry may carry `:directions`, a non-empty vector of `:fetch`, `:push` and
      `:local`. No other reason takes it.
   2. `for-direction` (new): the rules with only the exempt entries that hold for a direction: those with no
      `:directions`, and those whose `:directions` name it.
3. `fix-helpers/check` takes the command's direction and judges the listing under `for-direction`'s rules.
4. `fix-git-pins/pinned-args` adds `-c push.gpgSign=false`. A `--signed` or `--signed=if-asked` option on the
   command line wins over that config, so the caller of the gate's triple adds no signing option to its push; the
   docstring says so, and a project test shows both cases.
5. `fix-gpg-home` (new):
   1. `home`: the gpg home for an environment, as gpg finds it: GNUPGHOME when set and not empty, else `.gnupg` in
      HOME. A leading `~/` is HOME; a relative home stays relative, as gpg takes it from the directory it runs in,
      which for the fix loop's git is the worktree. `check` refuses a relative home, since `inside?` counts a
      relative path as inside, so none is passed on.
      Nil when neither GNUPGHOME nor HOME is set and not empty, or a `~/` home has no HOME: gpg then takes the home
      from the password database, which the JVM's `user.home` need not match.
   2. `conf-paths`: the entries of the home named `common.conf`, or the `.conf` file of gpg, gpgsm, gpg-agent,
      dirmngr, scdaemon, keyboxd or tpm2daemon, each also in a `-<version>` form, matched in any case, since on a
      case-insensitive file system gpg's open of `gpg.conf` reads a `GPG.CONF`. `:unlisted` for a directory that
      cannot be listed, such as an execute-only one, whose files gpg can still open by name.
   3. `check`: dag/ok of the home when neither it nor one of those files is `fix-helper-paths/inside?` the worktree
      or a git dir, links followed; a missing home outside them passes. Else `dag/err :fix-gpg-home-refused`, its
      `:problem` `:inside` naming the path from the worktree and none of its content (`:fix/gpg-home-inside`),
      `:no-home` (`:fix/gpg-home-unknown`) or `:unlisted` (`:fix/gpg-home-unlisted`).
6. `fix-gate/gate` passes its direction to the helper check, and for :local runs `fix-gpg-home/check` on the clean
   environment the command runs with, with the helper check's path context, and sets the command's GNUPGHOME to the
   home the check judged, so gpg reads that directory.

The commands that run under :fetch are `git ls-remote` and `git fetch`. Neither starts a signer or a signature
verifier, and the pinned options set `fetch.recurseSubmodules=false`, so no nested fetch runs.

## Testing Plan

1. `fix-helper-rules-test`:
   1. `test-the-allowlist-file-is-checked-against-its-schema`: three more malformed files throw: `:directions` on a
      pinned key, an empty `:directions`, and an unknown direction.
   2. `test-a-signer-key-is-judged-only-for-a-command-that-can-sign` (new): with the shipped file, each of the five
      signer keys is judged for :local and not for :fetch or :push; gpg.mfprobe.program and credential.helper are
      judged for all three.
2. `fix-git-pins-test/test-the-pins-allow-one-transport-and-replace-each-program`: the pinned options end with
   `push.gpgSign=false`; each key the shipped file exempts for :push is a gpg key, and the pin is present.
3. `fix-gpg-home-test` (new, no gpg runs):
   1. `test-the-gpg-home-is-found-as-gpg-finds-it`: GNUPGHOME, an empty or unset GNUPGHOME, `~/`, a relative
      GNUPGHOME, GNUPGHOME without HOME; nil for no GNUPGHOME with an empty or unset HOME, and for `~/` without HOME.
   2. `test-a-gpg-home-or-conf-file-the-worktree-can-change-is-refused`: a home in the worktree, existing or not, HOME
      in the worktree, a relative home and a home linked into the worktree are refused; each of the ten conf names
      tested and two case variants (`GPG.CONF`, `Common.Conf-2`), linked from a home outside into the worktree or the
      git dir, is refused; plain conf files outside, a
      missing home outside and a linked `pubring.kbx` pass, the first giving its home. The refusal names the path from
      the worktree and not the file's content.
   3. `test-a-gpg-home-the-check-cannot-know-or-list-is-refused` (new): no GNUPGHOME and no HOME is refused as
      `:no-home`; an execute-only home outside is refused as `:unlisted`, naming it. The second row asserts nothing
      when the process runs as root, which can list the directory, as the test's `:doc` says.
4. `fix-gate-test`: the stubbed check takes the direction. For :local the gate runs the gpg home check on the clean
   environment, returns its refusal, and on success sets GNUPGHOME to the home it gives; for :fetch and :push it does
   not run it and sets no GNUPGHOME.
5. `fix-helpers-test`, `fix-helpers-integration-test`: the existing check calls pass `:local`, which judges what the
   check judged before.
6. `fix-gate-integration-test` (miniforge project, real git):
   1. `test-a-signer-the-config-names-runs-for-no-fetch-and-is-judged-for-a-local-command` (new): gpg.program and
      gpg.ssh.program set to a marker script with gpg.format ssh. The :fetch and :push gates pass; an ls-remote and a
      fetch leave no marker; the :local gate refuses both keys.
   2. `test-a-push-under-the-pins-starts-no-signer` (new): push.gpgSign true and gpg.program a marker script, with a
      remote that takes signed pushes. A push under the :push triple succeeds and leaves no marker; with `--signed`
      on the command line, or without the pin, the marker runs.
   3. `test-a-signer-reads-the-gpg-home-the-gate-checks` (new): runs only where gpg 2.4 or later is on PATH, links
      that gpg into the first directory of the gate's PATH so it runs the gpg it checked, and
      asserts nothing elsewhere, as its `:doc` says. With a gpg home outside the worktree whose `common.conf` names a
      recording script as keyboxd, the :local gate passes and a signed `commit-tree` under its triple runs the script
      with that home as `--homedir`. With the same home in the worktree the :local gate refuses it, naming `.gh`. gpg
      runs with GNUPGHOME and HOME in the test's temp dir, and its config names the script as keyboxd, gpg-agent and
      dirmngr, so gpg starts none of them and no process is left. It takes about 9 s, which gpg spends waiting for the
      keyboxd socket the script never makes, and its signed `commit-tree` runs under `bounded-git`'s 60 s bound, which
      fails the test if reached. No mutant ran for the bound, since one would hang for 60 s.
7. Under Babashka, the fix component test namespaces but `fix-loop-head-test`, which needs the JVM: 107 tests, 743
   assertions, 0 failures.
8. Under Babashka, 26 mutants, all killed, with the restored tests passing (20 tests, 151 assertions): the exemption
   applied to :local; widened to all `gpg.*` keys; an exemption with directions never holding; gpg.program's
   exemption without :fetch; an empty `:directions` accepted; the gate checking every command as :local; the check
   ignoring the direction; the push signing pin removed (killed by the unit and the project test); the gate skipping
   the gpg home check (killed by the unit and the real-gpg test); the gpg home check on the environment before
   cleaning; GNUPGHOME ignored (unit and real-gpg test); an empty GNUPGHOME taken; an empty HOME taken; `~/` not
   expanded; the conf files not judged; the `-<version>` forms not judged; scdaemon.conf not judged; the refusal
   naming the absolute path; conf names matched in one case only; no HOME falling back to `user.home` (killed by
   the home and the check test); an unlisted home taken as empty; GNUPGHOME not set for :local.
9. On the JVM, nine component and three project namespaces, `*warn-on-reflection*` on and no warning in the
   pr-lifecycle namespaces: six passes in one JVM, 414 tests, 3912 assertions, 0 failures, 0 errors. The new
   component tests took 0 ms, 1 ms and 15 ms at their best warm pass. The three new project tests took 418 ms, 693 ms
   and 9937 ms; the last waits for gpg's keyboxd connection to time out.

## Size

394 reportable lines, under the 600-line budget: 147 source, 247 test, counted from #3701's head. Six commits, of
150 lines (the directions, the push signing pin and their tests), 153 (`fix-gpg-home`, the gate's call and their unit
tests), 40 (the real-gpg project test), 5 (that test's bound) and 110 (the unknown and unlisted home refusals, any-case
conf names, the GNUPGHOME pin and the test's gpg link) and 2 (a test's `:doc`), three merges of #3701's branch, and
this doc.

## Deployment Plan

No migration. Nothing in src calls the gate yet.

## Security Considerations

The exemption covers only the five signer keys and only for :fetch and :push, and rests on the gate's own
`push.gpgSign=false` pin. A :local command still judges the signer keys, and its gpg home and conf files.

Limits:

1. The check judges the home and conf file paths at the time of the check, as the helper check judges the config.
2. It judges where the files are, not what they say; a home outside the worktree and git dirs is the operator's.
3. It judges dirmngr.conf and scdaemon.conf with the rest. Whether dirmngr or scdaemon start during a sign was not
   traced.
4. With neither GNUPGHOME nor HOME in the environment, gpg takes the home from the password database, which this
   process cannot read as gpg does, so the check refuses the command.

## Related Issues/PRs

Part of the stack that replaces PR #2263 (`fix/pr-monitor-cli-wiring`), which was over the 600-line PR budget.
Stacked on #3701 (`fix/pr-fix-git-pins-2`). When #3701 merges, this PR's base moves to main and main is merged in.

## Checklist

- [x] New assertions fail without the code under test (mutation check)
- [x] Stratum lint, clj-kondo, commit and PR budgets pass
- [ ] Copilot review comments answered
