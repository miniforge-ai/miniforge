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
stored login for that host, as the scope step's docstring says. A host release with no token of its own is marked the
same way unless origin and every remote URL are on github.com.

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
6. A host release with no token of its own reads origin's URL and `git remote -v` even with no PR to open, and is
   marked unless both show only github.com. With no token and no PR, a read that fails or is stopped marks the state
   and does not fail the release. With a PR and no token, the `git remote -v` read is new and a stopped one marks
   the state. Every failure the step already had (a token or a PR with a stopped read of origin's URL, a stopped
   listing with a token, a `%` in origin, a moved or unknown repository, a target repository in the sandbox or not
   matching, a refused or unusable token) is unchanged. A sandbox release reads and marks as before: the mark is
   read only by host calls.
7. A github.com release with no token whose remotes are all on github.com leaves the environment as it is.
8. `step-check-gh-auth` gives `:gh/auth-login-host-hint-on-host` on the host for a host other than github.com: the
   stored login from `gh auth login --hostname <host>`, which a ghe.com subdomain needs, or for a GitHub Enterprise
   Server host `GH_HOST` with `GH_ENTERPRISE_TOKEN`. A sandbox release keeps `:gh/auth-login-host-hint`.
9. Docs: `docs/configuration.md` and `docs/user-guide/configuration.md` say that on the host release ignores
   `GH_TOKEN` and `GITHUB_TOKEN` unless origin and every remote are on github.com, and uses gh's stored login for
   the host. `GH_ENTERPRISE_TOKEN` is left as it is.

## Testing

1. `withheld-token-env-test` (new): every host call kind with the withheld mark runs with both variables blank; a
   withheld push that fails is not retried; with no token nothing sets either variable; the scope step marks an
   origin on another host, with or without a token, and a remote on another host, and marks neither github.com case;
   `step-push` passes the mark; a host release with no token is marked for a ghe.com origin, a second remote on
   another host and a stopped or interrupted read, and not when everything is on github.com, with and without a PR,
   and both fetches run with both variables blank when it is marked.
2. `github-token-scope-test`: the gh login check for a ghe.com, GHES, ssh.github.com and refused-token origin, and for
   a remote on another host, now expects both variables blank; with no token and no PR, a host release reads origin
   and is marked, and a sandbox release reads nothing and is not marked. A failed login check on the host gives the
   host hint for a GHES and a ghe.com origin; the sandbox keeps its hint.
3. Mutants, each caught: the env function ignoring the mark; the gh login check, each fetch, the push and the
   ls-remote dropping the mark; either scope branch not marking; `host-token` ignoring the mark; the tokenless early
   return restored on the host; the `git remote -v` read skipped without a token; a stopped read left unmarked; a
   PR release with no token and a remote on another host left unmarked; the host given the sandbox's login hint, and
   the sandbox given the host's. A withheld push
   that fails is not retried whichever value the retry test reads, because the token plan gives a retry
   environment only for a token string.
