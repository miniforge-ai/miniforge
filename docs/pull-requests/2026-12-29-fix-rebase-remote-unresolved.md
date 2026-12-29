<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# fix(pr-lifecycle): a rebase refuses a remote git finds no address for

## Overview

`origin-config/checked` asks git for the address it fetches each remote from: origin, and each remote the checkout's
settings name. It now also refuses a remote for which git gives no address. A read of the address that fails or
stops at its bound is refused, as before.

## Motivation

`checked` reads each address with `git ls-remote --get-url -- <remote>`, which applies the config's url rewrites and
reads a remote's own file under `.git/remotes`. When git finds no address for a remote, that command answers with the
remote's name, and git uses the name as the address: a path, unless the name is itself an address. `checked` refuses
that answer. A remote that has settings but no url, a partial clone that names a remote with no settings, and a
checkout with no origin all give it, as does a remote whose name is an address, such as an `extensions.partialClone`
value or a `remote.<name>.*` subsection that is a URL.

## Changes in Detail

1. `branch-rebase.origin-config/fetch-address` (new): runs `git ls-remote --get-url -- <remote>` in the checkout,
   under the fix path's deadline (`bounded-git/run`).
   1. Git's answer with its final line break removed, and nothing else trimmed, is the address.
   2. An address that is the remote's name, or empty, is refused: `:rebase-failed`, with `:rebase/remote-unresolved`
      naming the remote and the checkout. A name that is itself an address is refused too. The message names the
      remote without the user and password an address can hold (`checkout-config/without-userinfo`, which this PR
      makes public), redacted.
   3. A read that exits nonzero, or stops at its deadline, is refused with git's error, redacted, as before.
2. `fetch-addresses` asks `fetch-address` for each remote. The transport-helper check reads the address as git prints
   it, where it read it trimmed.
3. `config/pr-lifecycle/messages/system.edn`: `:rebase/remote-unresolved`, which says git would use the remote's name as
   the address, and to give the remote a url; a remote other than origin can instead be removed, with any
   `extensions.partialClone` setting that names it. Origin is always checked, so removing it does not help.

## Testing Plan

1. `branch-rebase-integration-test/test-a-remote-git-finds-no-address-for-is-refused` (new, projects/miniforge/test,
   real git): origin with no settings, origin with settings but no url, origin whose url is `origin`, a partial clone
   whose `extensions.partialClone` names a remote with no settings, and a promisor with no url. Then addresses as names:
   `extensions.partialClone` set to an https URL with a user and password, or with a token as its user and no colon, a
   `remote.<url>.promisor` key whose subsection is a URL with a user and password, and `extensions.partialClone` set to
   a URL with a GitHub token in its path. Each refuses the rebase with `:rebase-failed`, naming the remote without its
   user and password, redacted, and the message holds none of them and gives the remedy that keeps origin; origin's
   branch and the checkout are as they were.
2. `branch-rebase-integration-test/test-an-address-git-does-not-give-stops-the-rebase` (new, `bounded-git/run`
   redefined for `ls-remote`): an answer stopped at its deadline refuses with git's error; an empty answer refuses
   naming origin. Each stops at that first answer, and origin is as it was.
3. Changed tests:
   1. `settings-that-cannot-be-read-stop-the-rebase-test` fails git's run itself (`bounded-git/run`), where it failed
      `fix-stage/git-result`, which `fetch-address` does not call. Its rows are unchanged.
   2. `the-replay-has-the-repositorys-object-format-test` gives its repository an origin, itself, since `checked`
      refuses a checkout with none.
4. Under babashka: `branch-rebase-integration-test`, 32 tests, 246 assertions, 0 failures, 0 errors. Pr-lifecycle's
   component and project test namespaces, 67 of 68 loaded: 657 tests, 3672 assertions, 0 failures and 1 error, a
   Babashka row of `gh-output-test`, a test this PR does not change. `fix-loop-head-test` does not load under babashka and
   runs on the JVM.
5. Under babashka, 7 mutants, all killed: the name and empty answers taken as addresses (killed by both new tests), a
   failed or stopped read taken as an answer (killed by the stub test and by the failed-read row), and the refused
   remote named with its user and password, or not redacted (killed by the address rows), and the message's former
   remedy, remove its settings (killed by the new test).
6. On the JVM, before the remedy text, `branch-rebase-integration-test`, six passes in one JVM: 32 tests and 237
   assertions on the first pass, 192 tests and 1422 assertions in all, 0 failures, 0 errors. The new tests' best warm
   passes were 8292 ms and 913 ms, so both are project tests. Pr-lifecycle's 68 component and project test namespaces:
   693 tests, 3828 assertions, 0 failures, 0 errors.

## Size

86 reportable lines from main (67efd83b76), under the 600-line budget: 28 source, 58 test. Three commits change
code, of 69, 36 and 3 lines.

## Deployment Plan

No migration. A rebase stops, naming the remote, when git finds no address for origin or for a remote the checkout's
settings name. An address from the operator's global config, or a remote's file under `.git/remotes`, is read as
before.

## Security Considerations

The check's refusals now include a remote git gives no address. A failed or stopped read refuses, as before.

## Related Issues/PRs

None.

## Checklist

- [x] New assertions fail without the code under test (mutation check)
- [x] Stratum lint, clj-kondo, commit and PR budgets pass
- [ ] Copilot review comments answered
