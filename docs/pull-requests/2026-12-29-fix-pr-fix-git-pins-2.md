<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# fix(pr-lifecycle): the gate a fix loop git command passes, and the pins it runs with

## Overview

Adds `fix-gate/gate`, which a fix loop git command passes before it runs. It runs the helper check on a cleaned
environment, then, for a command that reaches the PR repository, the address check on the same listing. It returns
the address, global options and environment to run that command with. Part of the stack that replaces PR #2263. It
branches from main. The gate is the first caller of `fix-helpers/check` and `fix-target/check`; nothing calls the gate
yet. A later PR of this stack runs each fix loop git command through it.

## Motivation

A fix loop git command runs with the config the helper check judged, in an environment built from the same start:
the clean environment drops the variables the check's listing does not show. Keys that name a program and that a
global option or a variable overrides on every command are pinned that way, so they need no allowlist entry. A
command that reaches the repository may use only the transport of the address the check returned.

## Changes in Detail

1. `release-executor` interface: exports `trace-env-var?`, git's tracing variables.
2. `fix-git-env` (new): `clean-env` drops `release/repository-env-vars`, the trace variables, GIT_SSL_NO_VERIFY,
   GIT_EXEC_PATH, GIT_SSH, GIT_EXTERNAL_DIFF, GIT_PROXY_COMMAND, SSH_ASKPASS and each GIT_CONFIG_KEY_<n> and
   GIT_CONFIG_VALUE_<n>. GIT_CONFIG_GLOBAL, GIT_CONFIG_SYSTEM, HOME and XDG_CONFIG_HOME stay; they choose the config
   files, the same for the listing and the command. The proxy variables (http_proxy, https_proxy, ALL_PROXY,
   NO_PROXY) stay too: they come from the operator's environment, and the gate judges the worktree's config. A proxy
   the config sets, `http.proxy` or `http.<url>.proxy`, is refused by the address check.
3. `fix-git-pins` (new):
   1. `pinned-args`: `fix-stage/fix-git-args`, then `--no-pager`, `submodule.recurse=false`,
      `push.recurseSubmodules=no`, `fetch.recurseSubmodules=false`, `gc.auto=0` and `maintenance.auto=false`.
   2. `pinned-env [scheme ssh-path]`: `release/pinned-object-env`; GIT_ASKPASS empty, GIT_EDITOR and
      GIT_SEQUENCE_EDITOR `:`, GIT_PAGER `cat`, GIT_NO_LAZY_FETCH=1 (git fetches no object a partial clone lacks, for
      any command the gate passes, a push included) and GIT_TERMINAL_PROMPT=0; and
      GIT_ALLOW_PROTOCOL set to the address's transport alone, or empty for a command that reaches no repository,
      which git reads as every transport refused, whatever `protocol.<name>.allow` says. For an ssh address also
      GIT_SSH_COMMAND, the ssh program with `-F /dev/null -o BatchMode=yes`, and GIT_SSH_VARIANT=ssh, which git
      reads before `ssh.variant`. With `-F /dev/null` the ssh command reads no ssh config file, so `~/.ssh/config`
      does not apply to it; ssh's default identities, its agent and `known_hosts` do. Limit: an operator whose ssh
      access to the PR repository depends on `~/.ssh/config`, such as a host alias, an IdentityFile or a ProxyJump,
      will need another way to give it once a caller runs its git commands through the gate. Nothing calls the gate
      yet.
4. `fix-helpers/check` returns dag/ok `{:listing :context :exec-path}` where it returned nil: the listing it judged,
   the path context it judged it in, and git's exec path. Its git reads (`git-out`) pass `:ignore-defaults-env?` to
   `bounded-git/run`, so git starts from the clean environment alone and an `:extra-env` bound in
   `babashka.process/*defaults*`, such as GIT_DIR or PATH, is not merged over it.
5. `fix-gate` (new): `gate [worktree-path git-env url direction]`, direction `:fetch`, `:push` or `:local`:
   1. `clean-env` of `git-env`, the environment both the helper check and the command use.
   2. The helper check, then for `:fetch` and `:push` `fix-target/check` on the same listing. `:local`, a command
      that reaches no repository, takes no address check and no transport.
   3. dag/ok `{:url :args :env}`: the address the check returned, which is the url rules' rewrite of `url` and not
      `url` itself; `pinned-args`; and the clean environment with `pinned-env` for the address's transport.
   4. For an ssh address, ssh is the program `fix-helper-paths/program-path` finds in the check's context. With none
      found that the worktree and its git dirs cannot replace, the address is refused (`:fix/target-no-ssh`).
   5. The docstring says to run the command with the three values as given, right after the gate, and with
      `release/run-bounded`'s `:ignore-defaults-env?`, as the check's own git runs.
6. `config/pr-lifecycle/fix-helpers.edn`: a `:pinned` exemption names what pins it under `:by`: a `-c` key
   (`:config`), a variable (`:env`) or a global option (`:arg`). `core.askPass` (GIT_ASKPASS), `core.editor`
   (GIT_EDITOR), `sequence.editor` (GIT_SEQUENCE_EDITOR), `core.pager` and `pager.<cmd>` (`--no-pager`) move to
   `:pinned`. `core.sshCommand` stays judged: GIT_SSH_COMMAND is set only for an ssh address, and GIT_ALLOW_PROTOCOL
   keeps ssh from running for any other.
7. `config/pr-lifecycle/messages/system.edn`: `:fix/target-no-ssh`.

## Testing Plan

1. `fix-git-pins-test`:
   1. `test-the-clean-environment-drops-what-the-listing-does-not-show`: 14 dropped names beside PATH, HOME,
      GIT_CONFIG_GLOBAL, https_proxy and GIT_EDITOR, which stay.
   2. `test-the-pins-allow-one-transport-and-replace-each-program`: https, ssh at a path holding a quote, and no
      transport; and the pinned options in order.
2. `fix-gate-test`, with the helper check and the ssh lookup stubbed:
   `test-the-gate-gives-the-checked-address-the-pins-and-the-clean-environment`. An insteadOf that rewrites the URL
   to another form of the same repository gives that rewrite as `:url`. The check gets the clean environment, and the
   command gets it with the https pins. `:local` gives no address and an empty GIT_ALLOW_PROTOCOL, with an http
   setting the address check refuses. A helper refusal passes through; a rewrite to another host is refused. An ssh
   address gets GIT_SSH_COMMAND for the ssh found, and is refused with none.
3. `fix-helper-rules-test`: a `:by` of two kinds or another kind, and a `:by` on a never-read key, throw. Each
   `:config` pin is set with `-c` in `pinned-args`, each `:arg` pin is in it, and each `:env` pin is in `pinned-env`
   for https, ssh, file and no transport. `fix-helper-match-test`: the newly pinned keys are not judged,
   `core.sshCommand` and `core.gitProxy` are. `fix-helpers-test` and `fix-helpers-integration-test`: the check's ok
   result, and refusal examples on `core.sshCommand`, which stays judged, in place of `core.pager`. The rules schema
   test also refuses a `:by` that holds a `-c` key beside a variable.
4. `fix-gate-integration-test` (miniforge project, real git, no network):
   1. `test-the-fix-loop-git-commands-run-under-the-gate`: with a file remote the operator allows, ls-remote, fetch
      and push succeed under the `:fetch` and `:push` triples, at the address given; write-tree, commit-tree,
      update-ref, diff-tree and cat-file under the `:local` triple.
   2. `test-a-program-the-config-plants-does-not-run-under-the-pins`: core.askPass, core.editor, sequence.editor and
      core.pager set to a marker script, and `protocol.mfprobe.allow=always` with a `git-remote-mfprobe` marker
      script on PATH. The gate passes; `git var` gives `:` for both editors and `cat` for the pager, also with
      `--no-pager` alone or GIT_PAGER alone; a credential fill and an `mfprobe::` ls-remote fail; no marker. Without
      the pins the askpass runs.
   3. `test-an-ssh-address-runs-the-ssh-the-gate-found`: an ssh address, an ssh script first on PATH outside the
      worktree, and GIT_SSH and GIT_SSH_COMMAND naming a marker script. ls-remote under the `:fetch` triple runs that
      ssh, its first arguments `-F /dev/null -o BatchMode=yes`, and not the marker.
   4. `test-a-config-that-moves-the-command-is-refused`: a remote named by the address, an insteadOf or a
      pushInsteadOf to another repository, and an http proxy, each refused for the direction it moves.
   5. `test-a-partial-clone-fetches-no-missing-object-under-the-pins`: a blob:none clone is refused by the `:fetch`
      gate; under the `:local` triple a read of a missing blob fails and leaves it missing, also with
      GIT_ALLOW_PROTOCOL set to `file`; without the pins git fetches it.
   6. `test-a-fetch-under-the-pins-enters-no-submodule`: a populated submodule whose config names a marker script as
      its remote's upload-pack, with `fetchRecurseSubmodules` set true in the repository's config, and in another run
      in `.gitmodules`. The `:fetch` triple's fetch of the PR remote succeeds and runs no marker; the same fetch
      without `submodule.recurse=false` and `fetch.recurseSubmodules=false` enters the submodule and runs it.
   7. `test-the-gate-judges-the-worktree-whatever-the-process-defaults-bind`: core.sshCommand set in the worktree's
      config, and `babashka.process/*defaults*` binding GIT_DIR to another repository's git dir and PATH in
      `:extra-env`. The `:fetch` gate still refuses the worktree's core.sshCommand.
   8. `test-a-command-without-a-gate-triple-starts-no-git`: the tests' `run` helper throws, starting no git, when the
      triple is a refusal's nil `:data` or lacks `:env`, so a failed gate assertion cannot run git with the host's
      environment.
5. Under bb: the eight unit namespaces (`fix-git-pins`, `fix-gate`, `fix-helper-rules`, `fix-helpers`,
   `fix-helper-match`, `fix-helper-paths`, `fix-target`, `fix-target-url`), 49 tests and 445 assertions; the three
   project namespaces (`fix-gate-integration`, `fix-helpers-integration`, `fix-target-integration`), 13 tests and 137
   assertions; 0 failures, 0 errors. clj-kondo reports 0 errors; cljfmt and stratum lint pass.
6. Mutants, 29 of 29 killed:
   1. The clean environment keeping GIT_SSL_NO_VERIFY, the trace variables, GIT_CONFIG_KEY_<n> or the repository
      variables (4).
   2. `pinned-args` without `--no-pager`; `pinned-env` without GIT_NO_LAZY_FETCH, GIT_ASKPASS, GIT_PAGER or
      GIT_EDITOR, with no GIT_ALLOW_PROTOCOL, with GIT_SSH_COMMAND for every transport, or with an ssh command that
      reads a config file (8). The lazy fetch, askpass, pager, editor, `--no-pager` and ssh mutants are killed by the
      project tests against real git.
   3. The gate checking or running on the raw environment, giving the URL in place of the checked address, checking
      the address for `:local`, giving no ssh refusal, or giving the https pins to an ssh address (6).
   4. The helper check returning no listing on success (1); a `:by` schema open to other keys, for each kind (3);
      core.askpass not pinned, and an editor or the pager pinned by another variable or option (3).
   5. `pinned-args` without both submodule recursion options, killed by the project submodule test (1).
   6. `git-out` without `:ignore-defaults-env?`, killed by the project defaults test (1).
   7. The `run` helper's triple guard removed, or not requiring `:env` (2).
7. On the JVM, the eight component and three project namespaces, `*warn-on-reflection*` on and no warning in the
   fix-loop namespaces: six passes in one JVM, each even pass in reverse order, 372 tests, 3492 assertions, 0
   failures, 0 errors. The slowest component test's best warm pass was 15 ms
   (`test-a-path-the-shell-would-not-read-as-written-is-refused`); the new component tests took 0 ms. The seven
   `fix-gate-integration-test` tests took 413 ms to 2214 ms at their best warm pass, over the 100 ms a brick test may
   take, so they are project tests.

## Size

542 reportable lines, under the 600-line budget: 167 source, 375 test, counted from main. Eight commits, of 122 lines
(`fix-git-env`, `fix-git-pins` and their test), 195 (the check's result, `fix-gate`, its message and tests), 40 (the
`:by` pins, the helper config and their tests), 126 (the project gate test), 1 (a schema test row), 32 (the
submodule test), 31 (the process defaults option and its test) and 11 (the test helper's triple guard), two merges
of main, and this doc.

## Deployment Plan

No migration. Nothing calls `gate` yet. The helper check no longer refuses a value of a key that moved to
`:pinned`; the gate's pins override each one, and nothing but the gate calls the check.

## Security Considerations

The gate runs only the helper check's three git reads, on the clean environment, with no `:extra-env` from the
process defaults. Its refusals name keys, scopes,
origins, a transport, a host or a port, never a value or a URL.

## Related Issues/PRs

Part of the stack that replaces PR #2263 (`fix/pr-monitor-cli-wiring`), which was over the 600-line PR budget.
It builds on the helper allowlist (#3626) and the address check (#3630, #3679, #3693), all merged.

## Checklist

- [x] New assertions fail without the code under test (mutation check)
- [x] Stratum lint, clj-kondo, commit and PR budgets pass
- [ ] Copilot review comments answered
