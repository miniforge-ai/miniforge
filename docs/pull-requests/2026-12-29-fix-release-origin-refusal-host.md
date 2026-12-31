<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# fix(release-executor): a host push to origin runs only when origin's push target reads as one configured URL

## Layer

`release-executor`: the host push path in `git` and the reads in `push-auth`, on main after #3708. This PR covers
host pushes.

## Overview

Before each host push to origin (`push-branch!`, `push-commit!`, `force-push!`), its token retry, and the ls-remote
that stands in for a push (`remote-branch-sha!`), the release now reads where `git push origin` goes and refuses the
command when:

1. git config sets `remotes.origin`, a remote group named origin, which a push by name can go to in place of origin's
   URL, by git version;
2. origin has no configured URL (`remote.origin.url` unset, or its last value empty);
3. a URL the push goes to, after insteadOf and pushInsteadOf, holds a `%`;
4. a read fails, or is stopped at its deadline or interrupted.

A refused command does not run. Its result is a failure with `:refusal` naming the case (`:origin-group`,
`:origin-unconfigured`, `:origin-percent-encoded`, `:origin-config-unread`) and a message from the catalog. A
refusal on a read stopped at its deadline or interrupted also keeps that read's `:timed-out?` or `:interrupted?` and
its anomaly. This applies with and without a token.

An origin with only `remote.origin.pushurl` set, and no `remote.origin.url`, is refused as `:origin-unconfigured`,
although git 2.48.1 and 2.54.0 both push to that URL: the release asks for origin's URL to be set.

## Motivation

The token check before a push reads origin's URLs with `git remote get-url`, and that read does not follow a remote
group: git can resolve `git push origin` through `remotes.origin` when it is set, while `get-url` and `ls-remote`
read origin's URL. The push therefore first reads `remotes.origin` and `remote.origin.url` together, and then the
URLs the push uses, so it goes ahead only when origin names one configured URL.

## Changes

1. `push-auth`: `origin-target-argv` (one `git config --get-regexp` of `remote.origin.url` and `remotes.origin`),
   `push-url-argv`, `origin-target-refusal`, `push-url-refusal`, `push-target-refusal` (the push URLs are read only
   after the keys allow the push; it returns the message key with the read it refused on) and `origin-refusal`,
   which keeps a stopped read's `:timed-out?`, `:interrupted?` and `:anomaly`. Four catalog messages, `:push/origin-group`,
   `:push/origin-unconfigured`, `:push/origin-config-unread` and `:push/origin-percent-encoded`.
2. `git/config-reader`: one memoized reader per check, running each read as `git <git-args> ...` under
   `config-list-timeout-ms`, so the refusal and the token plan judge the same reads, of the config as it stood when
   read. The push's own `git-args` reach the reads.
3. `git/origin-token-plan` gives `{:refuse k}` first; without a token it makes only those reads, and with one the
   token plan's reads follow as before.
4. `with-https-token-fallback!` checks before the push and again before the retry; a refused first check returns the
   refusal with no retry. `remote-branch-sha!` runs the check first, before it compares origin's fetch and push URLs,
   and `ls-remote-branch-sha!` uses the same reader, so the check's reads are not run again.
5. `pr-lookup/push-url-argv` is now an alias of `push-auth/push-url-argv`.

## Testing

1. `push-target-test` (new): the key read's lines, case, an empty last URL, a value holding a newline, failed and
   stopped reads, and the push URLs read only after the keys allow the push.
2. `push-target-host-test` (new): each host command refused by the reads does not run; one allowed runs after both
   reads, with one push-URL read; the reads carry the command's `git-args`; the token retry runs only after a second
   check allows it, and a first check that refuses is the result even when a second would allow the push; an
   interrupted read refuses the command with `:interrupted?` and the interrupt stays pending; a timed-out read gives
   `:timed-out?`, and the other refusals carry no stop flag; `remote-branch-sha!` with no origin, or a push URL holding
   a `%` that differs from the fetch URL, gives the refusal after only the check's reads.
3. `push-target-integration-test` (new, projects/miniforge/test): fresh `git init` repositories, real git config, and
   each host push and ls-remote. A remote group named origin (another remote, only origin, another case, a group from
   an included file), origin with no URL, and a push URL or a pushInsteadOf rewrite holding a `%` each refuse the
   push, and neither remote moves. A group with another name leaves the push alone. The group rows check the refusal,
   which reads the config whatever git's version, not where git would send the push.
4. `git-test`, `push-token-check-test` and `withheld-token-env-test`: their git stubs answer the new read with an origin
   URL and no group. `git-test`, `interrupt-integration-test` and `bounded-git-integration-test`: `remote-branch-sha!`
   stops at a stopped read of the check as at a stopped `get-url`. `branch-rebase-integration-test`: with a group named
   origin, the read of origin's tip is refused, and the hook does not run.
5. Mutants, each caught: group lines ignored; the read naming only the URL key; a stopped read not reported as
   unread; the retry not checked again; the reads dropping `git-args`; a reader not shared within one check; a
   refused first check going on to the retry; a refusal dropping a stopped read's flags; a refusal adding a stop flag
   to a read that was not stopped; `remote-branch-sha!` comparing URLs before the check.

### Size

680 reportable lines, over the 600 budget. The first 597 are the refusal and its tests. The rest are two fixes from
review of this PR: a refusal on a stopped read keeps the read's stop flags, and `remote-branch-sha!` gives the
refusal before it compares URLs. Each has its own rows. Splitting them into a later PR would ship the refusal
without them.

MINIFORGE_PR_BUDGET_OVERRIDE: two review fixes to the refusal this PR adds (stop flags kept, remote-branch-sha! checks
first), with their tests; the refusal is not complete without them.
