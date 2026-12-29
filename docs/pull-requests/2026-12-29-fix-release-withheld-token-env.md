<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# fix(release-executor): a host release that withholds its token runs gh and git without GH_TOKEN

## Layer

`release-executor`: the scope step, the host env of gh and git calls, and the configuration docs.

## Overview

The scope step keeps the release's GitHub token only when origin and every remote URL are on github.com. When it
withholds the token, every later host gh and git call (gh auth status, gh pr list, view, create and edit, the two
fetches of origin, the pushes and the ls-remote) now runs with `GH_TOKEN` and `GITHUB_TOKEN` blank. gh then uses its
stored login for that host, as the scope step's docstring says.

## Motivation

gh reads `GH_TOKEN` and `GITHUB_TOKEN` from the environment for github.com and for ghe.com hosts. Dropping the token
from the release's state left both variables as the process had them.

## Changes

1. `push-auth/withheld`: the value a host call gets as its token argument once the scope step withheld the token.
2. `push-auth/host-token-env`: the one function that gives a host call's token environment: `withheld-token-env`
   for `withheld`, `token-env` for a token, nil for nil. `git/gh-shell-opts` reads through it, so every gh call, the
   fetches, the pushes and the ls-remote do.
3. `push-auth/carried-token`: the token string an argument carries, nil for `withheld`, so the push's token plan
   and retry see no token.
4. `core/withhold` marks the state `:github-token-withheld?` when the scope step drops the token, for either reason.
   `core/host-token` gives `withheld` for a marked state, else its `:github-token`, and every host call in
   `core` and `pipeline` takes its token from it.
5. `git/create-branch!` and `git/fetch-branch!` take an optional token argument. A fetch carries only the withheld
   mark (`fetch-token`), never the release's token.
6. A github.com release with no token of its own leaves the environment as it is.
7. Docs: `docs/configuration.md` and `docs/user-guide/configuration.md` say that for such an origin release ignores
   `GH_TOKEN` and `GITHUB_TOKEN` on the host and uses gh's stored login for the host. `GH_ENTERPRISE_TOKEN` is left
   as it is.

## Testing

1. `withheld-token-env-test` (new): every host call kind with the withheld mark runs with both variables blank; a
   withheld push that fails is not retried; with no token nothing sets either variable; the scope step marks an
   origin on another host, with or without a token, and a remote on another host, and marks neither github.com case;
   `step-push` passes the mark.
2. `github-token-scope-test`: the gh login check for a ghe.com, GHES, ssh.github.com and refused-token origin, and for
   a remote on another host, now expects both variables blank.
3. Mutants, each caught: the env function ignoring the mark; the gh login check, each fetch, the push and the
   ls-remote dropping the mark; either scope branch not marking; `host-token` ignoring the mark. A withheld push
   that fails is not retried whichever value the retry test reads, because the token plan gives a retry
   environment only for a token string.
