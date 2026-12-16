<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# feat(phase-opsv): hand off native replica observation outside admission

## Overview

Use the provider handoff in the native replica trial. Admission owns
at most one start; the owned response is observed after admission
returns.

## Motivation

A pending HTTP response must not hold the admission scope. It must,
however, still count as unresolved work when the supervisor reports
whether a stop has settled.

## Changes in detail

Keep the existing forward authority checks. Count the replica attempt
from before the durable proposal through final audit. If stop wins
after proposal audit but before submission, the commit recheck records
a refusal without dispatch. Release the in-flight counter before
propagating failures to the existing cleanup. Preserve the distinction
between known refusal and a launch whose outcome is unconfirmed.
An authority exception before the launch callback records a
non-submission or authority-refusal diagnostic rather than asking
for reconciliation. Readiness and the authority recheck handle their
own arity errors before invoking the operation; a malformed caller
callback still returns invalid input.
The provider diagnostics are API surface class 1 (internal EDN).

## Testing plan

Use mocked transport and the retained transaction fixture to verify
the durable refusal, fatal-error propagation, and stop reporting at
proposal audit, after the grant recheck, during response observation,
and before final audit. Run both supported runtimes and normal gates.

## Deployment plan

Base: `main` after #2865 and #2867. This does not enable live
experiments, extend recovery authority, or implement N8 full stop.

## Related issues and PRs

- [#2865: provider response handoff](https://github.com/miniforge-ai/miniforge/pull/2865)
- [#2867: recovery accounting](https://github.com/miniforge-ai/miniforge/pull/2867)

## Checklist

- [x] Verify mocked provider order and transaction tracking on both runtimes.
- [ ] Pass hosted CI, both reviews, and the final merge checks.
