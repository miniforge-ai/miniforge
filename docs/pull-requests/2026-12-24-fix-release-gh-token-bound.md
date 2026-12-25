<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# fix(phase-software-factory): bound the release's `gh auth token` lookup

## Overview

The release phase resolves the GitHub token its PR operations use
(`release-publish/resolve-github-token`). Its last fallback ran
`gh auth token` through `clojure.java.shell/sh`, which has no timeout.
A gh that stalls, on a keyring prompt or a hung credential store, held
the release phase with it, whatever the run's deadline.

The fallback chain is now `config/resolve-token :github`, the chain the
capsule's git credentials already use (`oci-cli.git-credentials`). Its
`gh auth token` lookup gives up after 10 s, kills gh's process tree, and
counts a timeout or an interrupt as no token.

## Motivation

A sweep of the blocking calls in a governed run, done for PR #3338,
found this lookup with no bound. It is a defect on main with or without
a run deadline, so it is its own PR off main rather than part of the
deadline PRs.

## Changes in Detail

| File | Change |
|------|--------|
| `release_publish.clj` | `resolve-github-token` takes the execution context's token first, as before, then `config/resolve-token :github`. The `clojure.java.shell` and `clojure.string` requires go. |
| `phase-software-factory/deps.edn` | Adds `ai.miniforge/config`, which the component now calls. |
| `release_publish_test.clj` | New `the-github-token-comes-from-the-run-else-the-config-chain-test`. |

### Behaviour change

The order was: the context's token, `MINIFORGE_GIT_TOKEN`, `GH_TOKEN`,
then `gh auth token`. It is now: the context's token,
`MINIFORGE_GIT_TOKEN`, the profile's GitHub token (`:tokens :github` in
`<miniforge-home>/profile.edn`), `GH_TOKEN`, then `gh auth token`. The
profile's token is new to this lookup. The old docstring said the order
mirrored the capsule's git credentials, which use `config/resolve-token`
and so already read the profile. A user with a profile token now opens
the release's PR with the same token its push uses. A user without one
sees no change, except that a stalled gh no longer blocks the phase.

## Testing Plan

Run with a temporary `MINIFORGE_HOME`:

1. `the-github-token-comes-from-the-run-else-the-config-chain-test`
   (new): with `config/resolve-token` stubbed, the execution opts' token
   and the context's token are used without asking it, and otherwise
   its result for `:github` is.
2. `release-publish-test` and `config.profile-test`, which covers
   `gh-cli-token`'s 10 s bound, its bounded stdout read and its
   interrupt.
3. Source mutant: `resolve-github-token` falling back to `GH_TOKEN`
   alone, without the config chain. The new test must fail.
4. clj-kondo reports nothing on the changed files, and
   `bb lint:stratum-files` passes on them.

Results: the two namespaces ran 19 tests and 39 assertions, with 0
failures and 0 errors. The new test takes under 1 ms. The source mutant
failed 2 assertions. The `gh-cli-token` tests that take 100 ms or more
are on main and unchanged.

## Deployment Plan

None.

## Related Issues/PRs

1. PR #3338 (`fix/nested-run-deadline`): the deadline sweep done for it
   found the unbounded lookup.
2. `config.profile/gh-cli-token`: the bounded lookup this uses.

## Checklist

- [x] Apache 2.0 header on the PR doc
- [x] No new user-facing text
- [x] `bb lint:stratum-files` passes without warn mode
- [x] clj-kondo clean on changed files
- [x] New test takes under 100 ms
