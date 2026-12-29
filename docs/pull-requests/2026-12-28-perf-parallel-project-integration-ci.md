<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# Run project integration tests alongside Polylith

## Overview

Keep the Test check and split its work across four isolated Linux runners.
The local integration command still runs all discovered projects by default.

## Motivation

In [run 51886167221](https://github.com/miniforge-ai/miniforge/actions/runs/51886167221/job/160416963372),
the stable-derived step took 15:27 and the independent project tests took 49:59 after it.
The PR changed one component. The tested merge also contained seven main commits
since the latest reachable stable tag, `stable-ci-20261226-353dfdf04232`.
Polylith selected four projects. Its selection never limits the project integration suite.

## Changes in Detail

- Keep stable-derived PR selection and full main Polylith coverage on a dedicated runner.
- Separate OPSV, authority (execution grants, file durability, control plane), and all remaining integrations.
  The first two groups each accounted for about 18 minutes in the sample run.
  New namespace families enter the remaining group automatically. Its shorter runtime leaves room
  for development, compatibility, provider and checkpoint checks.
- Preserve project aliases, task image setup, explicit provider and checkpoint checks and per-run logs.
  Each matrix member has a distinct dependency cache and log artifact.
- Structure checks the matrix against discovery before starting any suites, independent of the development tests.
- Do not cancel sibling suites on failure. The aggregate Test job rejects any non-success before Build or tagging.

## Testing Plan

- [x] Compare the workflow matrix with full discovery by project and namespace, including duplicate and missing coverage.
- [x] Check launcher behavior, cache isolation, invalid selections, formatting, strata and clj-kondo.
- [x] [The first parallel run](https://github.com/miniforge-ai/miniforge/actions/runs/52400146014)
  finished in 28:33. Its three integration steps took 22:08, 24:38 and 14:21.
  Their logs matched all 298 expected namespaces in order (1,527 tests).
  Polylith selected no projects on this tooling change; product PR timings will differ.

## Deployment Plan

The workflow applies to the next eligible run. Four runners may use more total minutes;
compare elapsed time and queue time separately. Revert the PR to restore serial execution.
No product deployment or storage migration is required.

## Related Issues/PRs

[PR #3072](https://github.com/miniforge-ai/miniforge/pull/3072) provided the timing sample.

## Checklist

- [x] Local full-suite command retained; no tests removed.
- [x] Developer guidance updated.
- [ ] Hosted checks and both Copilot reviews green.
