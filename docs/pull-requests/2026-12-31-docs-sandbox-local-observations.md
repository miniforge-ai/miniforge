<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# docs(sandbox) — Record separate local and synthetic observations

## Overview

[Read the trial summary](../sandbox/evidence/2026-12-31/README.md).
The local inventory has four passing checks and 57 unrun checks.

## Motivation

An operator reviewing the local service needs to see which actions
were exercised against a real runtime and which used test doubles.

## Changes in Detail

Keep two immutable N6 reports, their checksums and an account of prior
failures. References are opaque. Private records stay outside the repo.
No API or deployment behavior changes.

## Testing Plan

Compare both reports with their protected records using the lifecycle
verifiers. Confirm that changed bytes fail. Check the status counts,
digest list and links. Run the report and local evidence tests.

## Deployment Plan

Documentation only. Keep the protected evidence after rollback. If a
correction is needed, preserve the original and add a superseding record.
Do not use these reports to enable a provider or release.

## Related Issues/PRs

- [Local service](https://github.com/miniforge-ai/miniforge/issues/3167)
- [Reproducible data](https://github.com/miniforge-ai/miniforge/issues/3166)

## Checklist

- [x] Distinguish targets and preserve the denominator.
- [x] Keep failures visible and protected records private.
- [x] Check exact report bytes and resolve documentation links.
