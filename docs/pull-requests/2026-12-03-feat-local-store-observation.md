<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# feat: observe explicitly selected protected local storage

## Overview

Infrastructure foundation for #2555, branched from main after #2587.
Select an existing native storage observer by explicit profile and owning OS.

## Motivation

Qualification needs read-only backend evidence bound to one protected inode.
Separate that observation from live pin ownership and disposable qualification.
This decomposition keeps the qualification race fix and regression within its PR budget.

## Changes in detail

Observe only canonical protected POSIX directories. Capture identity before protection checks;
confirm it before and after backend observation. Unknown profiles and the wrong OS refuse
without invoking a native observer. No new component interface is exposed.

## Testing plan

Exercise profile refusal, canonical-path admission, identity replacement during
observation, and actual macOS APFS observation in the four-runtime native packet.
Check strict lint, inferred strata, Poly and exact namespace examples serially.

Validation: the native packet passed 76 tests/330 assertions in both JVM products,
source Babashka, and a fresh isolated package. The new suite passed 6 tests/13 assertions in each context.
Late identity capture, unconditional refusal, and omitted identity confirmation caused one, three, and one assertion
failures respectively.
Every control had zero errors in each runtime.
Removing the OS restriction causes two assertion failures and zero errors per runtime.
The foreign-profile fixture preserves both production registry keys and asserts no observer was invoked.
The local harness requires a positive qualified-APFS observation in every runtime.
Generic hosted tests instead require agreement with the native detector, including correct refusal on unsupported storage.
Four exact namespace examples passed in each context. Strict lint reported zero errors/warnings; inferred strata and
Poly passed.

## Deployment plan

Read-only host metadata only; no directory creation or permission repair.
This does not qualify persistence, acquire authority, run experiments, or admit restarts.

## Related issues/PRs

PR #2555 consumes this internal observer before acquiring its native root pin.

## Checklist

- [x] Native proofs and negative controls.
- [x] Actual post-hook adversarial standards review.
- [ ] Signed bounded commits, CI, and settled automatic/full review.
