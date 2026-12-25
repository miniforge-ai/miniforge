<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# feat(phase-opsv): hand off native load stop and cleanup responses

## Overview

Observe owned load deadline PATCH and cleanup DELETE responses outside
provider admission. This remains API surface class 1 (internal EDN).

## Motivation

Load recovery uses separately issued authority and exact worker identity.
After submission, waiting for acknowledgement should not extend admission.

## Changes in detail

Keep the existing fresh reconstruction, ownership and quiescence checks,
issued-grant pin and accepted response statuses. Use a shared one-shot
HTTP handoff. An acknowledgement does not prove quiescence, absence,
or recovery verification; ambiguous outcomes stay unresolved.

## Testing plan

Exercise the real durable effect coordinator with mocked provider inputs.
Check that both response observers run after admission returns and that
timeouts cancel the owned transport without permitting a second write.
Run both runtimes under the normal serialized validation policy.

## Deployment plan

Base: `feat/opsv-native-load-creation-handoff` until #3072 merges. Keep
child-only changes and rerun all checks on retarget. No live recovery,
change to recovery permission, or durable full-stop route is enabled.

## Related issues and PRs

- Depends on [#3072: inert load creation handoff](https://github.com/miniforge-ai/miniforge/pull/3072)

## Checklist

- [ ] Verify both runtimes and normal local gates.
- [ ] Pass hosted CI and both reviews on the final target.
