<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# feat: anchor disposable storage probes to retained directory identity

## Overview

Provide a bounded, fixed-program local probe runner for qualification in #2555.
Pinning a root does not bind pathname-based probe I/O to that inode.

## Layer and dependencies

Infrastructure foundation after codec #2575 and integration-test placement #2587.
The concrete next consumer is #2555; #2530 consumes its qualified handles.
This class-1 trusted-host boundary does not accept arbitrary workload commands.

## Motivation

An admitted root can be substituted during probes and restored before confirmation.
Qualification must not accept a retained root that was never tested.

## Changes in detail

Use an identity-checked directory descriptor as the probe process working directory.
Only packaged probe entrypoints and explicitly selected installed runtimes execute.
Probes use relative scratch paths; sibling runtime exclusion remains mandatory.
Keep the existing read-only directory-pin helper unchanged.
Bound execution and cleanup; refuse uncertain outcomes or unconfirmed termination.

The generic checker proves only disposable publication and lock primitives.
The separate qualifying checker always includes the explicitly selected native backing profile.
It verifies that profile inside the retained-directory child before publication and locks.
Unsupported profiles refuse; generic primitive success is not storage qualification.

## Testing plan

Reproduce the after-admission A-to-B-to-A race on #2555 before integrating this runner.
Verify descriptor-bound relative I/O under directory replacement on JVM and Babashka.
Test mismatch refusal, disposable publication, cross-runtime locks, cleanup, and timeouts.
Check both JVM compositions, stock Babashka, and a fresh packaged CLI serially.

Baseline before adding the qualifying checker: the native packet ran 76 tests/330 assertions in each of those
four contexts. Both JVM products passed all 43 component tests/275 assertions;
the new pure request tests passed 2/14 in each Babashka context. Seventeen exact
namespace examples passed in every context, including a hot-runtime path swap.

Six deliberate faults each produced assertion failures with zero errors in all four contexts.
Omitting native cwd binding produced three failures; leaking host printer bindings produced one.
Omitting request validation produced seven; omitting budget validation produced five.
Omitting native cleanup and using absolute directory confirmation each produced one.
The timeout fixture still reaps its worker after the deliberate cleanup fault.
Strict lint reported zero errors/warnings; inferred strata and Poly check passed.

## Deployment plan

Local qualification probes only. No workload execution or live infrastructure actions.
No permanent policy apply, recovery authority, or full-stop enforcement is added.

## Related issues/PRs

Foundation for #2555 finding4793860321; downstream authority-file protection and #2530.

## Checklist

- [ ] Final composed cross-runtime proofs and fault controls.
- [ ] Actual post-hook standards and adversarial owner review.
- [ ] Bounded signed commits, current-head CI and settled automatic/full reviews.
