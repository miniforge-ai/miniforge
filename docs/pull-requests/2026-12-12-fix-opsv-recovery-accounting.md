<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# fix(phase-opsv): account for in-flight baseline recovery

## Overview

Keep an active, independently authorized restoration visible to local run
control until its retained transaction settles or remains uncertain.

## Motivation

Ordinary stop can permit approved recovery while forward admission stays
closed. Reporting only forward work led to a false settled snapshot while
the retained restoration was still committing.

## Changes in Detail

Application layer. Track the existing baseline restoration transaction without
borrowing the forward fence or issuing authority. Retryable retirement and the
start of recovery use the same registration lock. A retired handle cannot
admit new local recovery work. Stop reports local activity, not confirmation
that an external effect completed or was recalled.

## Testing Plan

On Java and Babashka, prove the false-settled negative control, then verify
the corrected stop report, retirement racing with active recovery, refusal
after retirement, and accounting cleanup after errors. Use mock transport.
Use a latch at retirement's locked recheck to exercise the window after a
zero-work snapshot; prove removing the recheck invalidates the test.

## Deployment Plan

Base: current `main`. Depends on merged #2864 for the transport observation test
seam, not #2865. No change to provider dispatch, recovery authority, native
activation, or durable full-stop behavior. No cluster action.

## Related Issues/PRs

- [#2864: Kubernetes handoff preparation](https://github.com/miniforge-ai/miniforge/pull/2864)
- [N7 §5.5: temporary experiments and recovery](../../specs/normative/N7-Operational-Policy-Synthesis.md)
- [N8 §3.5: full stop](../../specs/normative/N8-observability-control-interface.md#35-full-stop)

## Checklist

- [ ] Focused Java and Babashka regressions.
- [ ] Normal hooks, hosted CI, and both Copilot reviews.
