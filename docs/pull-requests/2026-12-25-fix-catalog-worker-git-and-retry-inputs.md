<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# fix(catalog): check Git support and isolate worker retry inputs

## Overview

Check that Git can read the worker checkout with lazy fetching disabled.
Pass proposal evidence to one catalog invocation. Keep retry inputs out of
the baseline's test processes.

## Motivation

The [AgentTrace retry](https://github.com/miniforge-ai/miniforge/actions/runs/51846696378/job/160290174612)
ran Git 2.39.5 inside the container. It rejected the release executor's
`--no-lazy-fetch` option. The host used Git 2.56.1. The worker also passed
its retry ID and proposal to the baseline's interruption test. That test
rejected the unrelated proposal before it could interrupt the factory.

## Changes in detail

- Pin the official Node 24 image on Debian trixie in the validated EDN
  policy. During setup, ask Git to resolve HEAD with the required option.
- Check both retry identifiers before configuring signing. Pass them as
  arguments to `catalog execute` only when a proposal is present.
- Remove both variables from the child environment. Keep the signing
  socket and existing model access. The CLI still verifies retry history,
  commit signature, parent, branch tip, paths and patch size.

## Testing plan

With the retry variables set, the original catalog suite failed both
interruption assertions. The revised suite passed 102 assertions in
21 tests under Babashka. Ten isolation tests passed 90 assertions.
A separate child process check found only the expected signing socket
among the three variables. Local Git 2.48.1 accepted the new probe.
Verify the pinned image, Git push tests and signing on hosted Linux.

## Deployment plan

Use the manual probe on main before a paid retry. Leave recurring
implementation off until independent verification and adoption.
A failed setup stops the job before model execution. Revert this change
if the replacement image fails the existing isolation checks.

## Related issues and PRs

[#3398](https://github.com/miniforge-ai/miniforge/pull/3398) added the
Unicode and search checks. This change keeps those checks and the same
mounts, permissions and private linter.

## Checklist

- [ ] Verify the hosted worker against the reviewed commit.
- [ ] Confirm the main probe leaves the ledger unchanged.
