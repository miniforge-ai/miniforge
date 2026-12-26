<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# fix: the push of a resolved conflict checks where it goes, as a rebase does

## Overview

The push of a resolved merge conflict now makes the checks that the rebase of a stale PR
makes before its push (#3468). The code for them, and the code that asks origin for a
branch, moves out of the rebase, so that other pushes can use it.

## Motivation

Part of #2944. The push of a resolved conflict goes through `checked-push/push!`. #3437
pushes the commit that opens a PR through the same function. Both pushes need the checks
that the rebase has.

## Layer

Application: the `pr-lifecycle` component.

## Changes in Detail

1. `checked_push.clj`: `push!` runs a new function, `check-origin`, before it runs git,
   after the fix gates, and right before git pushes. A process at work in the checkout can
   change the config in between. `check-origin` makes the rebase's checks: the config names
   no program, no transport helper runs that the operator's config does not allow, and no
   group of remotes is named `origin`. A push to a repository on the same machine needs
   that config to allow it too. `store-push/push!` takes the last check as `:before-push`,
   which the fix loop does not give.
2. This push runs with `push.negotiate`, which the rebase's does not. To negotiate, git
   starts a fetch, for which it applies URL rewrites to the push address once more. So
   `check-origin` also asks git for that address (`origin-config/negotiation-approved`).
3. The push's git options are now the fix path's, with the empty `fetch.bundleURI`.
4. `checkout_config.clj`, `origin_config.clj` and `remote_address.clj` move out of the
   `branch_rebase` folder. What they check for a rebase is unchanged.
5. Their refusal has a code of its own, `:git-program-refused`, which was `:rebase-failed`.
   Its four messages move to `:checkout-config/*` and no longer speak of a rebase.
6. `origin_tip.clj` is new: `named` and `fetched` were the rebase's private `remote-tip` and
   `base-tip`, and still check the config before each lookup and fetch.
7. `branch-ref` and `commit-of` move from the rebase's `replay.clj` to `fix_stage.clj`,
   which `origin_tip.clj` can use without the rebase.
8. The PR doc of #3468 names a second case in which a rebase in a partial clone fails.

## Testing Plan

1. `conflict_resolution_push_integration_test.clj`: five changes to the checkout's config,
   made before the gates, while they run, or while the push's store is made. A stub
   program shows whether git ran it. It runs only when the global config allows it. A
   bundle in the config leaves no refs.
2. `branch_rebase_integration_test.clj`: the rebase's 30 tests cover the code that moved.
   Only the refusal's code changed in them.
3. `git_repo_fixtures.clj` has the fixtures that both files now use.

## Deployment Plan

Merge to main. An origin that is a path or a `file://` address needs `protocol.file.allow`
in the global config before miniforge pushes the resolution of a conflict there. A setting
of the repository's own config that names a program must move to the global config, as for
a rebase. Nothing else changes for an origin on GitHub.

## Related Issues/PRs

1. #2944: the issue this is part of.
2. #3422: the rebase.
3. #3437: the first push of a PR, which will use this code.
4. #3468: the checks.

## Checklist

- [x] Added or updated tests.
- [x] The refusals name the setting to change.
