<!--
  Title: Miniforge.ai
  Copyright 2025-2027 Christopher Lester. Licensed under Apache 2.0.
-->

# feat(phase-opsv): validate protected recovery observations

## Overview

Internal class 1 boundary for N7 §5.5 and §6.3. Establish what a
retained load or baseline observation proves before the recovery
runner relies on it.

## Motivation

A submitted stop does not establish termination. Nor does a report ID
alone prove the workflow acknowledged the right observation in time.
A plan with altered contents could otherwise reuse a claimed digest.

## Changes in Detail

Read each published report uncached. Match the protected contents,
workflow and current evidence acknowledgment. Compare the original
artifact reference and recomputed plan hash. Check the comparison
reference and the binding or comparison pin for the report kind.

Poll observations only. Check the time before and after each call,
preserve the last observation on timeout and return refusals directly.
Defer interrupts for the caller to restore. Propagate fatal errors even
through wrappers. Ordinary I/O failures remain unresolved.

## Testing Plan

Use locally retained load and baseline observations with simulated HTTP.
Change only the plan reference, comparison or workflow binding. Each case
reproduced a false acceptance before the fix. Reject altered output,
malformed acknowledgments and missing references. Cover late success,
admission refusal, interrupted steps and fatal errors on Java and Babashka.

## Deployment Plan

No runner activation, new permissions, live traffic or storage changes.
The observation deadline prevents late success. It cannot recall an
already dispatched provider request.

## Related Issues/PRs

Builds on [load evidence](https://github.com/miniforge-ai/miniforge/pull/3832)
and [acknowledgment checks](https://github.com/miniforge-ai/miniforge/pull/3833).
Requires no new mutation API from #2499.

## Checklist

- [ ] Validate both runtimes and failure paths.
- [ ] Verify applicable standards and scope.
- [ ] Pass hosted CI and both current-head reviews.
