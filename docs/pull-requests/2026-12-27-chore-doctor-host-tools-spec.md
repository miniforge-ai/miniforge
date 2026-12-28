<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# chore(work): a spec for mf doctor naming an old git and a missing ripgrep

## Overview

A new work spec, `work/doctor-git-option-and-ripgrep.spec.edn`. `mf doctor`
gets two optional checks: that git knows `--no-lazy-fetch`, and that `rg` is
on `PATH`.

## Motivation

Two dogfood runs on a Linux host with git 2.43 failed in their verify phase
on miniforge's own tests. `mf doctor` has no check that fails for that host.

1. `release-executor.git/push-commit!` gives git the global option
   `--no-lazy-fetch` (`store-args`). The PR fix loop and
   `pr-lifecycle.branch-rebase` push with it. Git has the option from 2.45:
   the 2.45.0 release notes name it, and the 2.44.0 notes do not. On the
   host, `git --no-lazy-fetch version` exits 129 and prints
   `unknown option: --no-lazy-fetch`.
2. `shell-grep` in the MCP context server runs `rg`. With no `rg` on `PATH`,
   `context_grep` answers "No matches found." for files not in its cache.
3. Run `3e390a29` had neither. Its verify phase reported 34 test failures,
   among them the `context_grep` tests and the fix loop's push tests. The
   implement turn that followed used 1,539,693 tokens.
4. Run `4bca7708` had `rg` on `PATH`. Its verify phase reported 28 test
   failures. The ones it listed are the push and git-environment tests.

A check in `mf doctor` lets the operator see both before a run starts.

## Changes in Detail

1. `work/doctor-git-option-and-ripgrep.spec.edn`: the new spec. Tier medium,
   theme `dogfood-resilience`.
2. `work/QUEUE.md`: regenerated, with one new row.

The spec makes both checks optional. A run that opens no PR pushes no fix,
and a search of cached files needs no ripgrep. So `mf doctor` still exits 0
when only they fail, and each failed check says what does not work without
the tool.

## Testing Plan

1. The spec file reads as EDN and holds every key the work-spec rule
   requires.
2. `bb work:queue` lists it under `dogfood-resilience` at tier medium.
3. Each statement about the code was checked against `main`:
   `command-check-specs`, `command-spec`, `command-outcome`, `finish-check`,
   `store-args`, `push-commit!`, `push-branch!` and `shell-grep`.
4. The event log of run `3e390a29` was read for the count of test failures
   and the token count.
5. `bb miniforge doctor` was run on the host. It lists git 2.43.0 as passing
   and has no row for ripgrep.

## Deployment Plan

No deployment steps. Only a work spec and the queue change.

## Related Issues/PRs

1. [#3584](https://github.com/miniforge-ai/miniforge/pull/3584) changes when
   `context_grep` runs ripgrep. The spec's check does not depend on it.
2. [#3594](https://github.com/miniforge-ai/miniforge/pull/3594) carries the
   change that run `4bca7708` wrote.

## Checklist

1. The spec names functions, not line numbers.
2. Each acceptance criterion is one test.
3. `work/QUEUE.md` is regenerated.
