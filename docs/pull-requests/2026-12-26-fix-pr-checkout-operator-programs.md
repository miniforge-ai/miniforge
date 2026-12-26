<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->
# fix(cli): a PR checkout runs only programs the operator's git config names

**Branch:** `fix/pr-checkout-operator-programs`
**Base:** `main`

## Overview

`pr-checkout` checks out a PR and pushes to it for `mf pr respond` and
`mf pr policy-respond`. The programs that git starts for it, such as a file filter or
an ssh command, now come only from the operator's config, which is git's global or
system config. A rebase has the same rule since #3468.

## Motivation

`pr-checkout` turns git's hooks off. Git takes other programs from its config too. When
the repository's own config names one, `pr-checkout` cannot tell whose file git would
run: a relative path is looked up in the files that the checkout writes.

## Changes in Detail

| File | Change |
|------|--------|
| `pr_checkout/command.clj` | `safe-config?` asks `checked-git-config`, which covers the check for hooks that was there. It also refuses an `includeIf "onbranch:…"` in the repository's own config. |
| `pr_lifecycle/interface.clj` | Two new names: `checked-git-config`, which is the check of #3468, and `branch-includes`. |
| `branch_rebase/checkout_config.clj` | `branch-includes` finds those includes in the settings that were checked. |
| `messages/en-US.edn` | The reasons. The texts of the check itself are those of #3468, which #3534 rewords for callers other than a rebase. |
| `pr_checkout_fixture.clj` | The clone's stand-in for ssh moves from its own config to a global one. No other global or system config is read. |
| `pr_checkout_integration_test.clj` | A test of the new rule. It replaces two cases of a hook on one branch alone. Three others that used `onbranch` for config git does not read now use `gitdir`. |

`safe-config?` runs before the first git command that reaches origin, after each
checkout, and before a push. That has not changed.

### Decisions

1. **The checkout is refused, not run without the setting.** Without its filter, git
   would write a file with the wrong text.
2. **Any such setting is refused, whatever its value.** That includes a
   `core.sshCommand` or a Git LFS filter that someone set for one repository. The
   message names the setting, and says to put it in the global config, where `includeIf`
   can still limit it to a repository.
3. **An `includeIf "onbranch:…"` is refused, whatever its file says.** Git lists what such
   a file sets only while that branch is checked out, so it cannot be checked before the
   checkout. One in the global config is accepted.
4. **A program in the global or system config runs, whatever its path.** That config is
   the operator's.

## Testing Plan

1. `test-git-runs-only-the-operator-s-programs` runs on real local repositories. Six
   settings in the repository's own config each stop the checkout, with and without a
   local branch of the PR's name. No program runs, and no branch is made or moves. A
   filter in the global config does run. A setting made after the checkout stops the
   push. On the code before this change, the test fails.
2. All 18 tests of `pr_checkout_integration_test` pass under Babashka. CI runs them on the
   JVM.
3. Nine deliberate breakages of the new check, and of the places that call it, each fail
   a test.

## Deployment Plan

None. A clone whose own config names a program, for example a `core.sshCommand` set
without `--global`, gets a message that says where to put it.

## Related Issues/PRs

1. #3059 is the issue.
2. #3468 made the check, for the rebase.
3. #3465 and #3475 are the two commands.

## Checklist

- [x] Adversarial review of the full diff
- [x] Rules review against `standards/miniforge`
- [x] Tests added
