<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# feat(phase-opsv): hand off native replica observation outside admission

## Overview

Use the provider handoff in the native replica trial. Admission owns
at most one start; the owned response is observed after admission
returns. The public replica and baseline-restoration callbacks keep
their synchronous observed-result contract.

## Motivation

A pending HTTP response must not hold the admission scope. It must
still count as unresolved work when the supervisor reports whether a
stop has settled. A stop that defeats the last local launch guard sends
no PATCH. Recheck the run and supervisor fences after HTTP request
preparation, immediately before start. Once the transport owns the
request, a stop revokes the grant and does not recall the request or
declare the effect settled.

## Changes in detail

Preflight refusals retain a specific reason: unverified baseline or
proposal, rejected provider configuration or binding, interruption, or
unexpected preflight failure. Each refusal goes from proposed to failed
without a committing event or PATCH. No provider secrets or exception
text are copied into the failure message.

Read the durable grant before taking the host publication permit.
Inside the permit, compare the fresh policy, check the remaining grant
lifetime and the local fence, then submit once. Never wait for HTTP
under the permit. Use the trusted context reader and publisher from
the same source for this run.

Use the shared forward counter from #3136 to track the replica attempt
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

The claimed proposal and provider settings are checked before entering
dispatch. A refusal or interruption during that preflight is a failed
trial, not an uncertain PATCH. Restore interruption after journaling and
grant cleanup. Never apply that classification to a transport start.
PR #3135 provides the distinct diagnostic for known non-submission.

## Testing plan

Use mocked transport and retained transactions to verify durable
refusal and fatal-error propagation. Check stop reporting at proposal
audit, after the grant recheck, during response observation, and
before final audit. Assert that admission has returned when response
observation begins. A separate worker must return from stop while the
reply is still pending. Then one reply is released and the effect
settles. A separate test verifies restoration's callback can
inspect the observed result. Run both supported runtimes and normal gates.

Simulate both a policy change and grant expiry during the last revocation read, both at admission and again
after HTTP preparation. Require a retained failure with no PATCH. The grant window
does not shorten the deadline for observing an already submitted request.

## Deployment plan

Stack on #3136 for the publication permit and transaction tracking.
This does not enable live experiments, extend recovery authority,
or implement N8 full stop.

## Related issues and PRs

- [#3103: grant lifetime during final storage reads](https://github.com/miniforge-ai/miniforge/pull/3103)

- [#2865: provider response handoff](https://github.com/miniforge-ai/miniforge/pull/2865)
- [#2867: recovery accounting](https://github.com/miniforge-ai/miniforge/pull/2867)

## Checklist

- [x] Verify mocked provider order and transaction tracking on both runtimes.
- [ ] Pass hosted CI, both reviews, and the final merge checks.
